//! Optional owner diagnostic over successive full PNG frames of a
//! *completed* cut. Reuse the signed E08 observation path. Keep one prior
//! mask/feature basis inside the native session; never export a latent,
//! close a canonical identity decision, train or contribute to qualification.
use super::*;
use crate::native_program::assignment;
use sha2::{Digest as _,Sha256};

const SCHEMA:&str="asterion.e08-cut-observation/1";
const LIMIT:&str="E_LIMIT: E08 cut observation";
fn demand(v:bool)->Result<()>{if v{Ok(())}else{Err("E_INTEGRITY: E08 cut or observation clock mismatch".into())}}
fn digest(v:&Value,key:&str)->Result<String>{
    let s=operative::field(v,key)?;
    demand(s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()&&!c.is_ascii_uppercase()))?;
    Ok(s.to_owned())
}
fn integer(v:&Value)->Result<usize>{
    Ok(usize::try_from(v.as_u64().filter(|n|*n>0&&*n<=i32::MAX as u64).ok_or("E_SHAPE: E08 cut size")?)?)
}
fn scalar(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: E08 cut sample".into())}

struct Region{
    query:usize,mass:usize,x:f64,y:f64,mask:Vec<u64>,unit:Vec<f64>
}
pub(super) struct Frame{
    context:String,source:String,ordinal:u64,shape:[usize;4],hash:String,regions:Vec<Region>,
}
impl Frame{
    pub(super) fn resident(&self)->Result<u64>{
        let mut total=self.regions.capacity().checked_mul(std::mem::size_of::<Region>()).and_then(|n|n.checked_add(2048)).ok_or(LIMIT)?;
        for r in &self.regions{
            total=total.checked_add(r.mask.capacity().checked_add(r.unit.capacity()).and_then(|n|n.checked_mul(8)).ok_or(LIMIT)?).ok_or(LIMIT)?;
        }
        Ok(u64::try_from(total)?)
    }
    fn read(session:&NativeSession,v:&Value,context:String,source:String,ordinal:u64,b:&mut Budget<'_>)->Result<(Self,memory::Reservation)>{
        let masks=&v["observations"]["mask_logits"];
        let features=&v["observations"]["features"];
        let m=masks["shape"].as_array().filter(|a|a.len()==4&&a[0]==1).ok_or("E_SHAPE: E08 mask clock")?;
        let f=features["shape"].as_array().filter(|a|a.len()==3&&a[0]==1&&a[1]==m[1]).ok_or("E_SHAPE: E08 query features")?;
        let (q,h,w,d)=(integer(&m[1])?,integer(&m[2])?,integer(&m[3])?,integer(&f[2])?);
        let plane=w.checked_mul(h).ok_or(LIMIT)?;
        let bits=plane.div_ceil(64);
        let required=bits.checked_add(d).and_then(|n|n.checked_mul(8)).and_then(|n|n.checked_add(256))
            .and_then(|n|n.checked_mul(q)).and_then(|n|n.checked_add(65536)).ok_or(LIMIT)?;
        demand(required as u64<=b.limits.memory_bytes)?;
        let reservation=session.reserve_external(required as u64)?;
        let mask=masks["values"].as_array().ok_or("E_SHAPE: E08 mask scores")?;
        let feature=features["values"].as_array().ok_or("E_SHAPE: E08 feature values")?;
        demand(mask.len()==plane.checked_mul(q).ok_or(LIMIT)?&&feature.len()==d.checked_mul(q).ok_or(LIMIT)?)?;
        let mut regions=Vec::new();regions.try_reserve_exact(q)?;
        let shape=[q,h,w,d];
        let mut hash=Sha256::new();
        hash.update(SCHEMA.as_bytes());hash.update(context.as_bytes());hash.update(source.as_bytes());hash.update(ordinal.to_le_bytes());
        for n in shape{hash.update((n as u64).to_le_bytes());}
        for i in 0..q{
            b.check()?;b.charge((plane as u64).checked_mul(96).and_then(|n|n.checked_add((d as u64).checked_mul(96)?)).ok_or(LIMIT)?,0)?;
            let mut grid=Vec::new();grid.try_reserve_exact(bits)?;grid.resize(bits,0u64);
            let (mut mass,mut x,mut y)=(0usize,0.,0.);
            for (k,value) in mask[i*plane..(i+1)*plane].iter().enumerate(){
                if k%4096==0{b.check()?;}
                let score=scalar(value)?;
                hash.update(score.to_le_bytes());
                // Strictly positive, uncalibrated logits. A zero field is
                // not a full-frame identification.
                if score>0.{
                    grid[k/64]|=1u64<<(k%64);mass+=1;
                    x+=(k%w)as f64+0.5;y+=(k/w)as f64+0.5;
                }
            }
            let mut unit=Vec::new();unit.try_reserve_exact(d)?;
            let mut norm=0.;
            for (k,value) in feature[i*d..(i+1)*d].iter().enumerate(){
                if k%4096==0{b.check()?;}
                let raw=scalar(value)?;
                hash.update(raw.to_le_bytes());
                norm=libm::hypot(norm,raw);
                unit.push(raw);
            }
            if mass==0{continue}
            demand(norm.is_finite())?;
            if norm>0.{for v in &mut unit{*v/=norm;}}
            regions.push(Region{query:i,mass,x:x/(mass as f64*w as f64),y:y/(mass as f64*h as f64),mask:grid,unit});
        }
        let frame=Self{context,source,ordinal,shape,hash:format!("{:x}",hash.finalize()),regions};
        demand(frame.resident()?<=required as u64)?;
        Ok((frame,reservation))
    }
}

#[derive(Clone,Copy)]
struct Pair{similarity:f64,overlap:f64,cosine:f64,dx:f64,dy:f64}
fn compare(a:&Region,z:&Region,b:&mut Budget<'_>)->Result<Pair>{
    demand(a.mask.len()==z.mask.len()&&a.unit.len()==z.unit.len())?;
    b.charge(((a.mask.len()+a.unit.len())as u64).checked_mul(32).ok_or(LIMIT)?,0)?;
    let mut common=0;
    for (k,(&u,&v)) in a.mask.iter().zip(&z.mask).enumerate(){
        if k%4096==0{b.check()?;}
        common+=(u&v).count_ones()as usize;
    }
    let overlap=common as f64/(a.mass-common+z.mass)as f64;
    let mut cosine=0.;
    for (k,(&u,&v)) in a.unit.iter().zip(&z.unit).enumerate(){
        if k%4096==0{b.check()?;}
        cosine+=u*v;
    }
    demand(cosine.is_finite())?;
    let cosine=cosine.clamp(-1.,1.);
    Ok(Pair{similarity:overlap*cosine.max(0.),overlap,cosine,dx:z.x-a.x,dy:z.y-a.y})
}

// Maximum-support one-to-one association, not query index equality.
// Zero-benefit edges in the padded assignment are discarded: neither
// coincident boundaries nor a shared activation alone imply a match.
fn associate(session:&NativeSession,prior:&Frame,current:&Frame,b:&mut Budget<'_>)->Result<Value>{
    demand(prior.context==current.context&&prior.shape==current.shape&&current.ordinal==prior.ordinal+1)?;
    let a=&prior.regions;
    let z=&current.regions;
    let n=a.len().max(z.len());
    let mut matched=0usize;let mut sum=0.;let mut peak=0_f64;
    let mut weakest=Value::Null;
    if !a.is_empty()&&!z.is_empty(){
        let held=n.checked_mul(n).and_then(|k|k.checked_mul(96)).and_then(|k|k.checked_add(n.checked_mul(256)?))
            .and_then(|k|k.checked_add(8192)).ok_or(LIMIT)? as u64;
        if held>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: complete frame assignment".into())}
        let _matrix=session.reserve_external(held)?;
        let mut costs=Vec::new();costs.try_reserve_exact(n)?;
        for i in 0..n{
            b.check()?;b.charge(n as u64*8,0)?;
            let mut row=Vec::new();row.try_reserve_exact(n)?;
            for j in 0..n{
                let support=if i<a.len()&&j<z.len(){compare(&a[i],&z[j],b)?.similarity}else{0.};
                row.push(json!(1.-support));
            }
            costs.push(Value::Array(row));
        }
        let matrix=Value::Array(costs);
        let r=assignment::requirements(&matrix,b)?;
        if r.memory>b.limits.memory_bytes-held{return Err("E_RESOURCE_EXHAUSTED: exact frame assignment".into())}
        let _work=session.reserve_external(r.memory)?;
        b.charge(r.work,0)?;
        let answer=assignment::solve(&matrix,&r,b)?;
        let mut low=2.;
        for (i,&j) in answer.columns.iter().take(a.len()).enumerate(){
            if j>=z.len(){continue}
            let pair=compare(&a[i],&z[j],b)?;
            if pair.similarity<=0.{continue}
            matched+=1;sum+=pair.similarity;
            peak=peak.max(libm::hypot(pair.dx,pair.dy));
            if pair.similarity<low{
                low=pair.similarity;
                weakest=json!({"before":a[i].query,"after":z[j].query,"iou":pair.overlap,"cosine":pair.cosine,
                    "from":[a[i].x,a[i].y],"to":[z[j].x,z[j].y]});
            }
        }
    }
    Ok(json!({"previous":prior.source,"oldRegions":a.len(),"links":matched,"lost":a.len()-matched,
        "new":z.len()-matched,"support":if n==0{None}else{Some((sum/n as f64).clamp(0.,1.))},
        "peakShift":if matched==0{None}else{Some(peak)},"weakest":weakest}))
}

impl NativeSession{
    pub(super) fn identification_frame(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        // Isolate these provisional observations from all retained Studio
        // results. This path cannot evict another caller's live output.
        if self.edit||self.output_only||q["mode"]!="observe"||q["original"]["mime"]!="image/png"||
            !self.generated.is_empty()||!self.artifacts.is_empty()||!self.output_views.is_empty()||
            self.incoming.len()!=1{
            return Err("E_SCOPE: dedicated current E08 frame session and one leased original required".into())
        }
        let clock=&q["timeline"];
        let scope=digest(clock,"scope")?;
        let ordinal=clock["frame"].as_u64().filter(|n|*n<i32::MAX as u64).ok_or("E_CLOCK: E08 frame")?;
        let fps=integer(&clock["fps"])?;
        let count=integer(&clock["frames"])?;
        let source=digest(&q["original"],"sha256")?;
        let (w,h)=(integer(&clock["width"])?,integer(&clock["height"])?);
        demand(clock["schema"]==SCHEMA&&fps<=65535&&ordinal<count as u64&&
            clock.as_object().is_some_and(|o|o.len()==7+usize::from(self.cut_frame.is_some())))?;
        let rules=operative::digest_metered("e08-cut-operators/1",&q["knowledge"],&mut |n|b.charge(n,0))?;
        let brief=operative::digest_metered("e08-cut-brief/1",&q["brief"],&mut |n|b.charge(n,0))?;
        let context=operative::digest_metered("e08-caption-clock/1",&json!([scope,self.source.namespace(),self.source.revision(),
            brief,w,h,fps,count,rules]),&mut |n|b.charge(n,0))?;
        if let Some(prior)=&self.cut_frame{
            demand(prior.context==context&&prior.ordinal+1==ordinal&&clock["previous"]==prior.source)?;
        }else{demand(clock.get("previous").is_none())?;}
        let produced=self.identification_evidence(q,b,cancel)?;
        let id=operative::field(&produced,"construction")?;
        let record=self.generated.get(id).ok_or("E_INCOMPLETE: exact E08 construction")?;
        let payload=&record["payload"];
        self.retained_output_right(id,payload,"local")?;
        demand(payload["pixels"]["shape"]==json!([1,4,h,w])&&produced["sourceSha256"]==source&&
            produced["qualityAccepted"]==false&&produced["canonicalWrite"]==false)?;
        let (current,_retained)=Frame::read(self,payload,context,source,ordinal,b)?;
        let support=produced["appearanceSupport"].as_array().ok_or("E_SHAPE: E08 appearance summary")?.len();
        // Only this call's transient records can be here. The parent
        // original is released by nativeReleaseInput after this response.
        self.generated=Default::default();
        self.artifacts=Default::default();
        drop(produced);
        let room=b.limits.memory_bytes.checked_sub(current.resident()?).ok_or("E_RESOURCE_EXHAUSTED: E08 frame")?;
        let pair=b.with_memory_cap(room,|b|self.cut_frame.as_ref().map(|prior|associate(self,prior,&current,b)).transpose())?;
        let result=json!({"schema":SCHEMA,"scope":scope,"frame":ordinal,"fps":fps,"frames":count,"width":w,"height":h,
            "namespace":self.source.namespace(),"revision":self.source.revision(),"sourceSha256":current.source,
            "observationShape":current.shape,"regions":current.regions.len(),"observationSha256":current.hash,
            "appearanceSupport":support,"pair":pair,"canonicalWrite":false,"qualityAccepted":false});
        b.output(&result)?;b.check()?;
        self.cut_frame=Some(Box::new(current));
        Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn both_appearance_and_intersection_are_required(){
        let example=|i,mask,value|Region{query:i,mass:1,x:0.5,y:0.5,unit:vec![value],mask:vec![mask]};
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let p=example(0,1,1.);
        assert_eq!(compare(&p,&example(4,1,1.),&mut b).unwrap().similarity,1.);
        assert_eq!(compare(&p,&example(0,2,1.),&mut b).unwrap().similarity,0.);
        assert_eq!(compare(&p,&example(0,1,-1.),&mut b).unwrap().similarity,0.);
    }
}
