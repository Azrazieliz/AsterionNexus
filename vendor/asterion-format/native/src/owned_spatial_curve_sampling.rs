//! Error-driven projection of an actual authored channel into its signed
//! local-motion token budget. Dense source clocks formerly rejected by the
//! render acquisition grant are eligible without pretending to retain every
//! raster sample. Native targets use complete original key accessors; choose
//! actual high-residual phases instead of uniformly dropping gestures.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeSet,BinaryHeap},sync::atomic::AtomicBool};

#[derive(Clone,Copy)]struct Candidate{first:usize,last:usize,index:usize,error:f64}
impl PartialEq for Candidate{fn eq(&self,z:&Self)->bool{self.index==z.index&&self.error.total_cmp(&z.error)==Ordering::Equal}}
impl Eq for Candidate{}
impl PartialOrd for Candidate{fn partial_cmp(&self,z:&Self)->Option<Ordering>{Some(self.cmp(z))}}
impl Ord for Candidate{fn cmp(&self,z:&Self)->Ordering{
    self.error.total_cmp(&z.error).then_with(||z.index.cmp(&self.index))
}}
/// An actual clip can contain many more unique keys than fit a raster
/// projection. Choose disjoint ordered strata of real key ordinals, retain
/// both exact endpoints, and vary their interior representative on future
/// source visits. No full-source raster coverage is asserted.
pub(crate) fn render_clock(clock:&[f32],maximum:usize,visit:u64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f32>>{
    if maximum<2||clock.len()<2||clock.windows(2).any(|p|p[0]>=p[1]){
        return Err("E_CLOCK: exact authored clip projection needs increasing real endpoints".into());
    }
    if clock.len()<=maximum{return Ok(clock.to_vec());}
    b.reserve((maximum as u64).checked_mul(8).ok_or("E_LIMIT: dense authored render projection")?)?;
    let inner=clock.len()-2;let slots=maximum-2;
    let mut result=Vec::with_capacity(maximum);result.push(clock[0]);
    for i in 0..slots{
        b.charge(16,c)?;
        let a=usize::try_from(inner as u128*i as u128/slots as u128)?;
        let z=usize::try_from(inner as u128*(i+1) as u128/slots as u128)?;
        // Visit zero starts at the centre, then rotates through the actual
        // stratum. A stable source visit pins describe and window requests.
        let len=z-a;let offset=usize::try_from((len as u128/2+visit as u128)%len as u128)?;
        result.push(clock[1+a+offset]);
    }
    result.push(*clock.last().unwrap());Ok(result)
}

fn phases(times:&[f32],scheme:&str,start:f64,end:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f32>>{
    if !start.is_finite()||!end.is_finite()||end<=start||times.is_empty()||
        times.iter().any(|v|!v.is_finite())||times.windows(2).any(|r|r[0]>=r[1]){
        return Err("E_CLOCK: actual authored dense channel phase clock".into());
    }
    let factor=if scheme=="CUBICSPLINE"{4}else if scheme=="STEP"{3}else if scheme=="LINEAR"{1}
        else{return Err("E_TYPE: actual authored channel interpolation".into())};
    let size=times.len().checked_mul(factor).and_then(|v|v.checked_add(2)).ok_or("E_LIMIT: dense authored phase probes")?;
    b.reserve((size as u64).checked_mul(8).ok_or("E_LIMIT: dense authored probe workset")?)?;
    let mut result=vec![0f32,1f32];let span=end-start;
    let emit=|t:f64,out:&mut Vec<f32>|{
        if start<t&&t<end{let phase=((t-start)/span)as f32;if 0.<phase&&phase<1.{out.push(phase);}}
    };
    for (i,&time) in times.iter().enumerate(){
        b.charge(32,c)?;
        let time=f64::from(time);emit(time,&mut result);
        if i>0 {
            let previous=f64::from(times[i-1]);
            if scheme=="CUBICSPLINE"{
                let a=previous.max(start);let z=time.min(end);
                if z>a{for part in [0.25,0.5,0.75]{emit(a+(z-a)*part,&mut result);}}
            }else if scheme=="STEP"&&time>start&&time<end{
                // Continuous local curve wire cannot represent an exact
                // discontinuity. Include the closest portable phase before
                // the observed event, without changing its original clock.
                let at=((time-start)/span)as f32;
                if at>0.{
                    let before=f32::from_bits(at.to_bits()-1);
                    if before>0.&&before<1.&&start+span*f64::from(before)<time{result.push(before);}
                    if start+span*f64::from(at)<time{
                        let after=f32::from_bits(at.to_bits()+1);
                        if after>0.&&after<1.&&start+span*f64::from(after)>=time{result.push(after);}
                    }
                }
            }
        }
    }
    result.sort_by(f32::total_cmp);result.dedup_by(|a,z|*a==*z);Ok(result)
}
fn split<const N:usize>(samples:&[(f32,[f64;N])],first:usize,last:usize,
                         interpolation:&impl Fn([f64;N],[f64;N],f64)->Result<[f64;N]>,
                         error:&impl Fn([f64;N],[f64;N])->f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Candidate>>{
    if last<=first+1{return Ok(None);}
    let (a,x)=samples[first];let(z,y)=samples[last];
    let span=f64::from(z)-f64::from(a);if span<=0.{return Err("E_CLOCK: actual distinct projected motion phases".into());}
    let mut best=None::<Candidate>;
    for (i,&(t,observed)) in samples.iter().enumerate().take(last).skip(first+1){
        b.charge(48,c)?;
        let fitted=interpolation(x,y,(f64::from(t)-f64::from(a))/span)?;
        let loss=error(fitted,observed);
        if !loss.is_finite()||loss<0.{return Err("E_NUMERIC: actual local motion approximation error".into());}
        if best.as_ref().is_none_or(|v|loss>v.error){best=Some(Candidate{first,last,index:i,error:loss});}
    }
    Ok(best.filter(|v|v.error>0.))
}
/// Pick the worst remaining actual deviation in a priority queue. Each
/// subdivision preserves original endpoints and every previously selected
/// sample. Byte capacity, not an arbitrary sample minimum, governs how
/// many source-derived observations fit the signed receiver.
pub(crate) fn target<const N:usize>(times:&[f32],scheme:&str,start:f64,end:f64,requested:usize,capacity:usize,
    mut observe:impl FnMut(f64)->Result<[f64;N]>,
    interpolation:impl Fn([f64;N],[f64;N],f64)->Result<[f64;N]>,
    error:impl Fn([f64;N],[f64;N])->f64,rotation:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if requested<2{return Err("E_CLOCK: two actual local motion endpoints are required".into());}
    let phases=phases(times,scheme,start,end,b,c)?;
    b.reserve((phases.len() as u64).checked_mul(16+(N as u64)*8).ok_or("E_LIMIT: dense authored channel observations")?)?;
    let mut samples=Vec::with_capacity(phases.len());
    for phase in phases{
        b.charge(48,c)?;
        let value=observe(start+(end-start)*f64::from(phase))?;
        if value.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual dense local motion observation".into());}
        samples.push((phase,value));
    }
    b.reserve((requested.min(samples.len())as u64).checked_mul(240+(N as u64)*64).ok_or("E_LIMIT: adaptive authored curve selection")?)?;
    let last=samples.len()-1;let mut selected=BTreeSet::from([0,last]);let mut frontier=BinaryHeap::<Candidate>::new();
    if let Some(candidate)=split(&samples,0,last,&interpolation,&error,b,c)?{frontier.push(candidate);}
    let encode=|selected:&BTreeSet<usize>|->Result<Value>{
        let mut rows=Vec::with_capacity(selected.len());let mut previous=None::<[f64;N]>;
        for &i in selected{
            let(phase,mut value)=samples[i];
            if rotation&&previous.is_some_and(|p|p.iter().zip(value).map(|(x,y)|x*y).sum::<f64>()<0.){
                value=value.map(|v|-v);
            }
            previous=Some(value);
            let mut row=vec![serde_json::from_str::<Value>(&serde_json::to_string(&phase)?)?];
            for v in value{
                // serde_json::Value from plain f32 may stringify via f64;
                // use the actual shortest portable binary32 projection.
                let v=v as f32;if !v.is_finite(){return Err("E_NUMERIC: actual local motion portable target".into());}
                row.push(serde_json::from_str(&serde_json::to_string(&v)?)?);
            }
            rows.push(row);
        }
        Ok(json!({"keys":rows}))
    };
    let mut best=encode(&selected)?;
    if serde_json::to_string(&best)?.len().saturating_add(1)>capacity{
        return Err("E_EVIDENCE: actual adaptive two-key page exceeds signed token context".into());
    }
    while selected.len()<requested{
        let Some(candidate)=frontier.pop()else{break};
        selected.insert(candidate.index);
        let value=encode(&selected)?;
        if serde_json::to_string(&value)?.len().saturating_add(1)>capacity{
            // Earlier admitted source keys are preserved. Other intervals
            // may still fit even when this particular value uses more bytes.
            selected.remove(&candidate.index);continue;
        }
        best=value;
        for (a,z)in [(candidate.first,candidate.index),(candidate.index,candidate.last)]{
            if let Some(next)=split(&samples,a,z,&interpolation,&error,b,c)?{frontier.push(next);}
        }
    }
    Ok(best)
}

/// A source clip need not have an authored action name to teach local
/// motion. Produce only a short direction supported by its actual curve;
/// do not interpret a joint excursion as a named human action.
fn axis(v:[f64;3])->&'static str{
    let best=(0..3).max_by(|a,z|v[*a].abs().total_cmp(&v[*z].abs())).unwrap();
    let extent=v.iter().map(|x|x.abs()).sum::<f64>();
    if extent<=0.||v[best].abs()<=0.67*extent{return "combined local axes";}
    match (best,v[best]>=0.){(0,true)=>"positive local X",(0,false)=>"negative local X",
        (1,true)=>"positive local Y",(1,false)=>"negative local Y",(2,true)=>"positive local Z",_=>"negative local Z"}
}
pub(crate) fn rotation_direction(target:&Value)->Result<String>{
    use crate::owned_spatial_rotation as r;
    let keys=r::read_keys(target)?;let start=keys[0].1;
    let mut peak=[0.,0.,0.];let mut magnitude=0f64;let mut net=0f64;
    for (_,q) in keys{
        let mut delta=r::relative(start,q)?;
        if delta[3]<0.{delta=delta.map(|x|-x);}
        let norm=delta[..3].iter().fold(0f64,|sum,x|sum.hypot(*x));let angle=2.*norm.atan2(delta[3]);
        if angle>magnitude{magnitude=angle;peak=[delta[0],delta[1],delta[2]];}
        net=angle;
    }
    if magnitude<1e-5{return Ok("keep the local orientation steady".into());}
    let suffix=if net<1e-5_f64.max(magnitude*0.02){" and return to the start"}else{""};
    Ok(format!("turn through {}{suffix}",axis(peak)))
}
pub(crate) fn translation_direction(target:&Value)->Result<String>{
    use crate::owned_spatial_translation as t;
    let keys=t::read_keys(target)?;let start=keys[0].1;
    let mut peak=[0.,0.,0.];let mut magnitude=0f64;let mut net=0f64;
    for (_,p)in keys{
        let delta=std::array::from_fn::<_,3,_>(|i|p[i]-start[i]);
        let norm=delta.iter().fold(0f64,|sum,x|sum.hypot(*x));
        if norm>magnitude{magnitude=norm;peak=delta;}net=norm;
    }
    if magnitude<1e-5{return Ok("keep the local position steady".into());}
    let suffix=if net<1e-5_f64.max(magnitude*0.02){" and return to the start"}else{""};
    Ok(format!("travel toward {}{suffix}",axis(peak)))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn dense_render_projection_preserves_ends_and_visits_different_real_keys()->Result<()>{
        let mut b=Budget::new(1<<20,1<<20);let c=AtomicBool::new(false);
        let clock=(0..100).map(|i|i as f32/30.).collect::<Vec<_>>();
        let a=render_clock(&clock,8,0,&mut b,&c)?;let z=render_clock(&clock,8,1,&mut b,&c)?;
        assert_eq!(a.len(),8);assert_eq!((a[0],a[7]),(clock[0],clock[99]));assert_ne!(a,z);
        assert!(a.windows(2).all(|p|p[0]<p[1])&&a.iter().all(|t|clock.contains(t)));Ok(())
    }
    #[test]fn adaptive_target_retains_short_actual_motion_that_uniform_endpoints_miss()->Result<()>{
        let mut b=Budget::new(1<<20,1<<20);let c=AtomicBool::new(false);
        let times=[0f32,0.01,0.02,1.];
        let observe=|t:f64|->Result<[f64;1]>{let at=f64::from(times[1]);let past=f64::from(times[2]);
            Ok([if t<=at{t/at}else if t<=past{(past-t)/(past-at)}else{0.}])};
        let keys=target(&times,"LINEAR",0.,1.,4,256,observe,|a,z,t|Ok([a[0]*(1.-t)+z[0]*t]),
            |a,z|(a[0]-z[0]).abs(),false,&mut b,&c)?;
        assert_eq!(keys["keys"].as_array().unwrap().len(),4);
        assert!(keys["keys"].as_array().unwrap().iter().any(|row|row[1].as_f64().unwrap()>0.99));
        assert_eq!(keys["keys"][0][1],0.);assert_eq!(keys["keys"][3][1],0.);Ok(())
    }
}
