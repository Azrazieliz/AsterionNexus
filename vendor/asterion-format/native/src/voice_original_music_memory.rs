//! Compact non-sequential musical evidence from the Voice producer's own
//! independently generated original score. No reference audio/score input,
//! no pitches or timing authored by this module, no note sequence storage.
use crate::Result;
use serde_json::{json,Value};
const MASS:u64=1024;
#[derive(Clone,Debug,Default)]
pub(super) struct Memory{pitch:[u64;12],interval:[u64;5],duration:[u64;5],phrases:u64,notes:u64}
#[derive(Clone,Debug)]
struct Observation{pitch:[u64;12],interval:[u64;5],duration:[u64;5],notes:u64}
fn rational(row:&Value)->Result<f64>{
    let n=row["numerator"].as_u64().ok_or("E_CLOCK: original musical observation")?;
    let d=row["denominator"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: original musical denominator")?;
    Ok(n as f64/d as f64)
}
fn normalize<const N:usize>(v:[f64;N])->[u64;N]{
    let total=v.iter().sum::<f64>();let mut out=[0;N];
    if total<=0.{return out}
    let mut rest=Vec::new();
    for (i,&x) in v.iter().enumerate(){let w=x/total*MASS as f64;out[i]=w.floor()as u64;rest.push((i,w-w.floor()));}
    let left=MASS-out.iter().sum::<u64>();
    rest.sort_by(|a,z|z.1.total_cmp(&a.1).then_with(||a.0.cmp(&z.0)));
    for &(i,_)in rest.iter().take(left as usize){out[i]+=1;}
    out
}
fn category(relative:f64)->usize {
    if relative< -1.25{0}else if relative< -0.35{1}else if relative<=0.35{2}else if relative<=1.25{3}else{4}
}
impl Observation{
    fn inspect(score:&Value)->Result<Self>{
        let rows=score["notes"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual original score memory")?;
        let mut chroma=[0.;12];let mut intervals=[0.;5];let mut duration=[0.;5];
        let mut preceding:Option<(f64,f64)>=None;let mut clocks=Vec::new();
        for n in rows{
            let hz=n["frequency_hz"].as_f64().filter(|x|x.is_finite()&&*x>0.).ok_or("E_CLOCK: original musical frequency")?;
            let width=rational(&n["duration"])?;let start=rational(&n["start"])?;
            if width<=0.{return Err("E_CLOCK: original musical duration".into())}
            // Fractional chroma is evidence, not pitch quantization. A
            // microtonal score can support adjacent classes proportionally.
            let semitone=12.*libm::log2(hz/440.);
            let class=semitone.rem_euclid(12.);let floor=class.floor();let i=(floor as usize)%12;let part=class-floor;
            chroma[i]+=width*(1.-part);chroma[(i+1)%12]+=width*part;
            if let Some((pitch,at))=preceding{
                let delta=semitone-pitch;
                intervals[category(delta/3.)]+=1.;
                // Includes actual planned rest gaps, not invented beat grid.
                if start>at{clocks.push(start-at);}
            }
            preceding=Some((semitone,start));
        }
        if clocks.len()>=2{
            let mut sorted=clocks.clone();sorted.sort_by(f64::total_cmp);
            let median=sorted[sorted.len()/2];
            for c in clocks{duration[category(libm::log2(c/median))]+=1.;}
        }
        Ok(Self{pitch:normalize(chroma),interval:normalize(intervals),duration:normalize(duration),notes:rows.len() as u64})
    }
}
fn sum<const N:usize>(a:&[u64;N])->Result<u64>{
    a.iter().try_fold(0u64,|n,x|n.checked_add(*x).ok_or_else(||"E_LIMIT: original musical memory mass".into()))
}
fn load<const N:usize>(v:&Value,max:u64)->Result<[u64;N]>{
    let a=v.as_array().filter(|a|a.len()==N).ok_or("E_INTEGRITY: original musical memory shape")?;
    let mut out=[0;N];
    for(i,x)in a.iter().enumerate(){out[i]=x.as_u64().ok_or("E_TYPE: original musical memory counts")?;}
    if sum(&out)?>max{return Err("E_INTEGRITY: original musical memory mass".into())}
    Ok(out)
}
fn merge<const N:usize>(a:&mut[u64;N],z:&[u64;N])->Result<()>{
    for(x,y)in a.iter_mut().zip(z){*x=x.checked_add(*y).ok_or("E_LIMIT: original musical cumulative evidence")?;}
    Ok(())
}
fn divergence<const N:usize>(a:&[u64;N],z:&[u64;N])->f64{
    let n=a.iter().map(|x|*x as f64).sum::<f64>();let m=z.iter().map(|x|*x as f64).sum::<f64>();
    if n<=0.||m<=0.{return 0.}
    // Jensen-Shannon distance on aggregate, noninvertible histograms. No
    // tonal key is imposed: uniform prior contains no directional support.
    let(mut d,mut entropy)=(0.,0.);
    for(&x,&y)in a.iter().zip(z){
        let p=x as f64/n;let q=y as f64/m;let mean=(p+q)*0.5;
        if p>0.{d+=0.5*p*libm::log2(p/mean);entropy-=p*libm::log2(p);}
        if q>0.{d+=0.5*q*libm::log2(q/mean);}
    }
    d.clamp(0.,1.)*(1.-entropy/libm::log2(N as f64)).clamp(0.,1.)
}
impl Memory{
    pub(super) fn open(v:&Value,through:u64)->Result<Self>{
        let max=through.checked_mul(MASS).ok_or("E_LIMIT: original musical memory extent")?;
        if v.as_object().is_none_or(|o|o.len()!=5)||v["phrases"]!=through{return Err("E_INTEGRITY: original musical memory extent".into())}
        let notes=v["notes"].as_u64().filter(|x|*x>=through).ok_or("E_INTEGRITY: original musical note support")?;
        let pitch=load(&v["pitch"],max)?;let interval=load(&v["interval"],max)?;let duration=load(&v["duration"],max)?;
        if sum(&pitch)?!=max||sum(&interval)?%MASS!=0||sum(&duration)?%MASS!=0{return Err("E_INTEGRITY: cumulative original musical evidence".into())}
        Ok(Self{pitch,interval,duration,phrases:through,notes})
    }
    pub(super) fn penalty(&self,score:&Value)->Result<f64>{
        let obs=Observation::inspect(score)?;
        // The learned complete-candidate likelihood remains the main
        // criterion. Sparse, ambiguous history naturally has little force.
        let support=(self.notes as f64/10.).min(1.);
        let p=divergence(&self.pitch,&obs.pitch);let i=divergence(&self.interval,&obs.interval);let d=divergence(&self.duration,&obs.duration);
        Ok(support*(0.20*p+0.08*i+0.08*d))
    }
    pub(super) fn updated(&self,score:&Value)->Result<Value>{
        let obs=Observation::inspect(score)?;let mut next=self.clone();
        merge(&mut next.pitch,&obs.pitch)?;merge(&mut next.interval,&obs.interval)?;merge(&mut next.duration,&obs.duration)?;
        next.phrases=next.phrases.checked_add(1).ok_or("E_LIMIT: original musical phrase count")?;
        next.notes=next.notes.checked_add(obs.notes).ok_or("E_LIMIT: original musical evidence count")?;
        Ok(json!({"pitch":next.pitch,"interval":next.interval,"duration":next.duration,"phrases":next.phrases,"notes":next.notes}))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    fn fixture(hz:f64,widths:&[u64])->Value{
        let mut start=0;
        json!({"notes":widths.iter().enumerate().map(|(i,n)|{
            let row=json!({"frequency_hz":hz*(1.+0.00001*i as f64),"start":{"numerator":start,"denominator":1000},"duration":{"numerator":n,"denominator":1000}});
            start+=n;row
        }).collect::<Vec<_>>()})
    }
    #[test]fn retained_register_independent_chroma_and_actual_rest_clock_do_not_store_score()->Result<()>{
        // Generic non-musical repeated constant-frequency evidence, no melody.
        let a=fixture(180.,&[17,34,19,38,20]);
        let b=fixture(360.,&[17,34,19,38,20]);
        let z=fixture(255.,&[23,23,23,23,23]);
        let m=Memory::default().updated(&a)?;
        assert_eq!(m.as_object().unwrap().len(),5);
        let memory=Memory::open(&m,1)?;
        assert!(memory.penalty(&b)?+0.01<memory.penalty(&z)?);
        assert_eq!(memory.updated(&b)?,Memory::open(&m,1)?.updated(&b)?);
        let next=memory.updated(&b)?;assert_eq!(next["phrases"],2);assert_eq!(next["notes"],10);
        assert!(Memory::open(&next,1).is_err());Ok(())
    }
}
