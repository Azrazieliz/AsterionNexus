//! A separate, prospective E04 control: two public drawings and an
//! independent held interval. No truth pixel between those drawings enters
//! a producer command. All frames, including window seams, are observed.
use super::*;
use sha2::{Digest as _,Sha256};

#[derive(Default)]
pub(super) struct Boundary{opening:Vec<u8>,closing:Vec<u8>,middle:Sha256}
impl Boundary{
    pub(super) fn record(&mut self,clock:&Clock<'_>,index:usize,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{
        b.charge(bytes.len()as u64*8,0)?;
        if index==0{self.opening=bytes.to_vec()}
        else if index+1==clock.total{self.closing=bytes.to_vec()}
        else{self.middle.update(bytes)}
        Ok(())
    }
    pub(super) fn validate(&self,stride:usize)->Result<()>{
        if self.opening.len()!=stride||self.closing.len()!=stride||
            !self.opening.chunks_exact(4).zip(self.closing.chunks_exact(4)).any(|(a,z)|distance(a,z)!=0){
            return Err("E_INCOMPLETE: two visibly different boundary drawings required".into())
        }
        Ok(())
    }
    pub(super) fn fingerprints(&self)->[String;3]{
        [format!("{:x}",Sha256::digest(&self.opening)),format!("{:x}",Sha256::digest(&self.closing)),
            format!("{:x}",self.middle.clone().finalize())]
    }
    fn public(&self)->Public<'_>{Public{opening:&self.opening,closing:&self.closing}}
}

#[derive(Clone,Copy)]
pub(super) struct Public<'a>{opening:&'a[u8],closing:&'a[u8]}
impl Public<'_>{
    pub(super) fn keys(&self,offset:usize,duration:usize,b:&mut Budget<'_>)->Result<Value>{
        let encode=|rgba:&[u8],b:&mut Budget<'_>|->Result<String>{
            const HEX:&[u8]=b"0123456789abcdef";
            let mut text=String::new();
            text.try_reserve_exact(rgba.len().checked_mul(2).ok_or("E_LIMIT: key extent")?)?;
            for chunk in rgba.chunks(65536){
                b.charge(chunk.len()as u64*12,0)?;
                for &v in chunk{text.push(HEX[(v>>4)as usize]as char);text.push(HEX[(v&15)as usize]as char);}
            }
            Ok(text)
        };
        Ok(json!({"from":encode(self.opening,b)?,"to":encode(self.closing,b)?,"offset":offset,"duration":duration}))
    }
}

// L1 in premultiplied RGBA. Hidden colours on fully transparent pixels
// cannot count as evidence of movement, while boundaries must be byte exact.
fn distance(a:&[u8],z:&[u8])->u64{
    let (aa,az)=(u64::from(a[3]),u64::from(z[3]));
    let mut value=aa.abs_diff(az)*255;
    for c in 0..3{value+=(u64::from(a[c])*aa).abs_diff(u64::from(z[c])*az);}
    value
}
fn dissolve(a:&[u8],z:&[u8],i:u64,end:u64)->[u8;4]{
    std::array::from_fn(|c|((u64::from(a[c])*(end-i)+u64::from(z[c])*i+end/2)/end)as u8)
}
#[derive(Default)]
struct Between{held:[f64;5],worst:f64,count:usize}
impl Between{
    fn at(&mut self,i:usize,clock:&Clock<'_>,actual:&[u8],truth:&[u8],pair:Public<'_>,b:&mut Budget<'_>)->Result<()>{
        let stride=clock.stride()?;
        if actual.len()!=stride||truth.len()!=stride||i>=clock.total{return Err("E_SHAPE: incomplete inbetween".into())}
        let end=clock.total-1;
        if i==0||i==end{
            if actual!=truth||truth!=(if i==0{pair.opening}else{pair.closing}){
                return Err("E_INTEGRITY: delivered drawing changed".into())
            }
            return Ok(())
        }
        let mut errors=[0u128;5];
        for row in 0..clock.height{
            b.charge(clock.width as u64*320,0)?;
            for x in 0..clock.width{
                let k=(row*clock.width+x)*4;
                let a=&pair.opening[k..k+4];let z=&pair.closing[k..k+4];
                let reference=&truth[k..k+4];
                let blend=dissolve(a,z,i as u64,end as u64);
                for (j,t) in [&actual[k..k+4],a,z,if i<=end-i{a}else{z},&blend[..]].into_iter().enumerate(){
                    errors[j]+=u128::from(distance(t,reference));
                }
            }
        }
        let normalized=errors.map(|v|v as f64/(stride as f64*65025.));
        self.worst=self.worst.max(normalized[0]);
        for (sum,value) in self.held.iter_mut().zip(normalized){*sum+=value;}
        self.count+=1;
        Ok(())
    }
    fn write(&self,clock:&Clock<'_>,errors:&mut Value)->Result<()>{
        if self.count==0||self.count!=clock.total-2{return Err("E_INCOMPLETE: every interior frame required".into())}
        errors["interiorFrames"]=json!(self.count);
        errors["interiorPixels"]=json!(self.held[0]/self.count as f64);
        errors["worstInterior"]=json!(self.worst);
        // Never award a pass for merely reproducing the two disclosed
        // drawings, holding the nearest one, or dissolving between them.
        errors["drawingControlMiss"]=json!(u8::from(self.held[1..].iter().any(|v|*v<=self.held[0])));
        Ok(())
    }
}

pub(super) fn observe(session:&NativeSession,q:&Value,clock:&Clock<'_>,file:std::fs::File,expected:Series,
    stage:&mut Option<publication::Stage>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Series,Value)>{
    let stride=clock.stride()?;
    expected.boundary.validate(stride)?;
    let pair=expected.boundary.public();
    let length=usize::try_from(file.metadata()?.len())?;
    if q["target"]["bytes"]!=length{return Err("E_INTEGRITY: changed APNG extent".into())}
    let mut windows=Windows::default();
    let mut current=Vec::<u8>::new();
    let mut within=0usize;
    let mut actual=Series::new(clock.total)?;
    let mut score=Between::default();
    let mut check=Sha256::new();
    // Split the actual remaining meter between the APNG decoder and the
    // simultaneously live Studio window. Reconcile both even on failure.
    let ceiling=b.limits.clone();
    let limit=ceiling.read_bytes.saturating_sub(b.read_bytes)/2;
    let work=ceiling.work.saturating_sub(b.work)/4;
    let memory=ceiling.memory_bytes/3;
    let mut source=Sealed{file,length,reads:0,limit};
    let mut numeric=crate::owned_inference::Budget::new(memory,work);
    let stop=b.cancellation();
    b.limits.work-=work;
    b.limits.read_bytes-=limit;
    let result=b.with_memory_cap(ceiling.memory_bytes-memory,|b|{
        visit_ordered_apng(&mut source,clock.grid(),clock.fps,&mut numeric,stop,|index,truth|{
            if within==current.len(){
                current=windows.next(session,q,clock,&clock.shots[0],index,Some(pair),b,cancel)?;
                within=0;
            }
            let next=within.checked_add(stride).ok_or("E_LIMIT: directed window offset")?;
            let shown=current.get(within..next).ok_or("E_INCOMPLETE: truncated delivered window")?;
            b.charge(stride as u64*8,0)?;
            check.update(truth);
            score.at(index,clock,shown,truth,pair,b)?;
            if let Some(writer)=stage.as_mut(){writer.push(clock,index,shown,b)?;}
            actual.push(clock,shown,b)?;
            within=next;
            Ok(())
        })
    });
    b.limits.work=ceiling.work;
    b.limits.read_bytes=ceiling.read_bytes;
    b.record_observed(numeric.work,source.reads,false)?;
    result?;
    verify_handle(&mut source,&q["target"],b)?;
    if within!=current.len()||check.finalize()!=expected.digest.clone().finalize(){
        return Err("E_INTEGRITY: frame coverage or private inbetween reference changed".into())
    }
    actual.tracker=Tracker::default();
    let mut errors=compare(&actual,&expected,clock,b)?;
    score.write(clock,&mut errors)?;
    let [first,last,_]=expected.boundary.fingerprints();
    errors["drawingInputs"]=json!(operative::digest("phone-director-drawing-inputs/1",
        &json!([clock.grid(),clock.fps,first,last]))?);
    Ok((actual,errors))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn invisible_changes_are_not_evidence_of_different_drawings(){
        assert_eq!(distance(&[255,0,0,0],&[0,255,0,0]),0);
        assert_ne!(distance(&[255,0,0,1],&[0,255,0,1]),0);
        assert_eq!(dissolve(&[0,1,0,255],&[255,1,255,255],1,2),[128,1,128,255]);
    }
    #[test]fn holding_or_dissolving_cannot_pass_even_with_exact_boundaries()->Result<()>{
        let clock=Clock{width:1,height:1,window:4,total:5,fps:24,shots:&[],cuts:vec![0],kind:"drawn-interval"};
        let mut errors=json!({});
        let mut held=Between{held:[1.,2.,2.,2.,1.],count:3,worst:0.5};
        held.write(&clock,&mut errors)?;
        assert_eq!(errors["drawingControlMiss"],1);
        held.held[0]=0.75;
        held.write(&clock,&mut errors)?;
        assert_eq!(errors["drawingControlMiss"],0);
        held.count-=1;
        assert!(held.write(&clock,&mut errors).is_err());
        Ok(())
    }
}
