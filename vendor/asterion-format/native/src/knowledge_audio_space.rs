//! Independently observed K05 width relation. Only the aggregate side/mid
//! energy ratio and the correction that improved a withheld pair survive.
//! No timing, source audio, stereo trajectory, or notes can be recovered.
use super::{Budget,Result,Value,json};
pub(super) const POLICY:&str="asterion.artist-stereo-width/1";
#[derive(Default)]
pub(super) struct Survey{mid:f64,side:f64,count:u64}
impl Survey{
    pub(super) fn add(&mut self,l:f64,r:f64){
        self.mid+=(0.5*(l+r)).powi(2);self.side+=(0.5*(l-r)).powi(2);self.count+=1;
    }
    pub(super) fn ratio(&self)->Option<f64>{
        if self.count==0||self.mid.min(self.side)<self.count as f64*1e-9{return None}
        let value=0.5*libm::log(self.side/self.mid);
        value.is_finite().then_some(value)
    }
}
fn prior_offset(prior:&Value)->Result<Option<f64>>{
    if prior.get("spatialPolicy").is_none(){return Ok(None)}
    if prior["spatialPolicy"]!=POLICY{return Err("E_TYPE: K05 stereo width law".into())}
    Ok(Some(prior["sideOffset"].as_f64().filter(|v|(-0.69..=0.69).contains(v)).ok_or("E_RANGE: K05 stereo width offset")?))
}
pub(crate) fn fit(rows:&[Option<f64>],prior:&Value,model:&mut Value,report:&mut Value)->Result<()>{
    let previous=prior_offset(prior)?;
    let mut selected=previous;
    if rows.len()>=6&&rows.len()%2==0{
        if let Some(values)=rows.iter().copied().collect::<Option<Vec<_>>>(){
            let mut changes=values.chunks_exact(2).map(|p|p[1]-p[0]).collect::<Vec<_>>();
            let held=changes.pop().unwrap();
            let minimum=changes.iter().copied().fold(f64::INFINITY,f64::min);
            let maximum=changes.iter().copied().fold(f64::NEG_INFINITY,f64::max);
            if maximum-minimum<=0.69&&(minimum>0.05&&held>0.05||maximum< -0.05&&held< -0.05){
                changes.sort_by(f64::total_cmp);
                let proposed=(0.5*(changes[changes.len()/2]+changes[(changes.len()-1)/2])).clamp(-0.69,0.69);
                // Exact linear mid/side gain changes log amplitude ratio
                // by its log gain, before any playback headroom constraint.
                let old_error=(held-previous.unwrap_or(0.)).abs();
                let new_error=(held-proposed).abs();
                if new_error+1e-6<old_error{
                    selected=Some(proposed);
                    report["stereoWidth"]=json!({"policy":POLICY,"independentTeachingPairs":changes.len(),"selectionPairLogDifference":held,
                        "baselineError":old_error,"selectedUnclippedError":new_error,"actualPlaybackMayLimitWidening":true});
                }
            }
        }
    }
    if let Some(offset)=selected{
        model["spatialPolicy"]=json!(POLICY);model["sideOffset"]=json!(offset);
    }
    Ok(())
}
/// One common gain preserves the entire new mid signal and its exact
/// side/mid ratio; no spatial data is copied from the original. Widening
/// can only use existing headroom, avoiding newly clipped stereo peaks.
pub(super) fn apply(values:&mut [Value],frames:usize,channels:usize,model:&Value,strength:f64,b:&mut Budget<'_>)->Result<()>{
    let Some(offset)=prior_offset(model)? else{return Ok(())};
    if channels!=2||strength==0.||offset==0.{return Ok(())}
    let work=(frames as u64).checked_mul(60).ok_or("E_LIMIT: stereo width work")?;
    if work>b.limits.work.saturating_sub(b.work){return Ok(())}
    b.charge(work,0)?;
    let (left,right)=values.split_at_mut(frames);
    let mut gain=libm::exp(strength*offset);
    let pair=|l:&Value,r:&Value|->Result<(f64,f64)>{
        Ok((l.as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: stereo left")?,r.as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: stereo right")?))
    };
    if gain>1.{
        for (i,(l,r)) in left.iter().zip(right.iter()).enumerate(){
            if i%4096==0{b.check()?}
            let (l,r)=pair(l,r)?;let mid=0.5*(l+r);let side=0.5*(l-r);
            if side.abs()>1e-12{
                let available=l.abs().max(r.abs()).max(1.)-mid.abs();
                gain=gain.min((available/side.abs()).max(1.));
            }
        }
    }
    if gain==1.{return Ok(())}
    for (i,(l,r)) in left.iter_mut().zip(right.iter_mut()).enumerate(){
        if i%4096==0{b.check()?}
        let (a,z)=pair(l,r)?;let mid=0.5*(a+z);let side=0.5*(a-z)*gain;
        *l=json!((mid+side)as f32);*r=json!((mid-side)as f32);
    }
    Ok(())
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn distinct_pair_fit_requires_independent_improvement()->Result<()>{
        let mut model=json!({});let mut report=json!({});
        fit(&[Some(0.),Some(0.3),Some(-1.),Some(-0.6),Some(-0.2),Some(0.15)],&json!({}),&mut model,&mut report)?;
        assert!((model["sideOffset"].as_f64().unwrap()-0.35).abs()<1e-12);
        assert!(report["stereoWidth"]["selectedUnclippedError"].as_f64().unwrap()<1e-12);
        let mut other=json!({});fit(&[Some(0.),Some(0.3),Some(-1.),Some(-0.6),Some(-0.2),Some(-0.55)],&json!({}),&mut other,&mut json!({}))?;
        assert!(other.get("sideOffset").is_none());Ok(())
    }
}
