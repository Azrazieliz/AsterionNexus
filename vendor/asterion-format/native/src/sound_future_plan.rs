//! Source-observed transition control for a causal learned Sound planner.
//! It represents dynamics and spectral roughness, not a transcription,
//! recognizable notes, instrument identity or musical quality.
use crate::Result;
pub(crate) const POLICY:&str="asterion.sound-acoustic-forecast/1";
pub(crate) const LABELS:&[u8;9]=b"abcdefghi";

#[derive(Clone,Copy,Debug)]struct Moment{power:f64,rough:f64}
fn moment(data:&[f32],valid:&[f32],channels:usize,frames:usize,start:usize,count:usize,
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<Moment>>{
    if count<2||start.checked_add(count).is_none_or(|end|end>frames){return Ok(None)}
    let mut power=0.;let mut delta=0.;let mut edges=0usize;
    for ch in 0..channels{
        let at=ch*frames+start;
        if valid[at..at+count].iter().any(|v|*v!=1.){return Ok(None)}
        let data=&data[at..at+count];
        for &v in data{
            if !v.is_finite()||v.abs()>1.{return Err("E_EVIDENCE: forecast signed observed PCM".into())}
            power+=(v as f64).powi(2);
        }
        for pair in data.windows(2){delta+=(pair[1]as f64-pair[0]as f64).powi(2);edges+=1;}
        charge(count as u64*16)?;
    }
    let power=power/(channels*count) as f64;
    let rough=if power<=1e-20{0.}else{(delta/edges as f64/(4.*power)).clamp(0.,1.).sqrt()};
    Ok(Some(Moment{power,rough}))
}
/// Equal actual intervals around the projection's first novel sample. A
/// missing tail has no target; do not pad or construct an imagined label.
pub(crate) fn observed(data:&[f32],valid:&[f32],channels:usize,frames:usize,boundary:usize,span_limit:usize,
    charge:&dyn Fn(u64)->Result<()>)->Result<Option<char>>{
    if channels==0||frames.checked_mul(channels)!=Some(data.len())||valid.len()!=data.len(){
        return Err("E_SHAPE: acoustic forecast source".into())
    }
    let span=boundary.min(frames.saturating_sub(boundary)).min(span_limit);
    let (Some(a),Some(z))=(moment(data,valid,channels,frames,boundary-span,span,charge)?,
        moment(data,valid,channels,frames,boundary,span,charge)?)else{return Ok(None)};
    let rel=|x:f64,y:f64|if x+y<=1e-20{0.}else{(y-x)/(x+y)};
    let bucket=|change:f64|if change < -0.15{0}else if change>0.15{2}else{1};
    let label=bucket(rel(a.power.sqrt(),z.power.sqrt()))*3+bucket(rel(a.rough,z.rough));
    Ok(Some(LABELS[label]as char))
}
pub(crate) fn prefix(history:&str)->Result<String>{
    if !history.starts_with("F2:")||!history.is_ascii()||history.contains('\n')||history.contains('>'){
        return Err("E_EVIDENCE: actual observed hierarchy prefix".into());
    }
    Ok(format!("F3:{history}>"))
}
pub(crate) fn conditioned(history:&str,label:char,score:&str)->Result<String>{
    if !LABELS.contains(&(label as u8))||!label.is_ascii(){return Err("E_EVIDENCE: forecast control label".into())}
    let _=prefix(history)?;
    Ok(format!("H:{history}\nP:{label}\n{score}"))
}
/// Scores are from only the acquired next-token row, over exact admitted
/// category token identities. No arbitrary artistic content is generated.
pub(crate) fn choose(rows:&[(char,f64)])->Result<(char,f64)>{
    if rows.len()!=LABELS.len()||rows.iter().enumerate().any(|(i,(c,s))|*c!=LABELS[i]as char||!s.is_finite()){
        return Err("E_NUMERIC: complete acquired forecast logits".into())
    }
    let best=rows.iter().max_by(|a,z|a.1.total_cmp(&z.1).then_with(||z.0.cmp(&a.0))).unwrap();
    let denom=rows.iter().map(|(_,s)|libm::exp(s-best.1)).sum::<f64>();
    Ok((best.0,1./denom))
}
/// Ordered error in the two independently measured transition axes.
pub(crate) fn distance(predicted:char,observed:char)->Result<u8>{
    let index=|c:char|LABELS.iter().position(|v|*v as char==c).ok_or("E_EVIDENCE: forecast category");
    let a=index(predicted)?;let z=index(observed)?;
    Ok((a.div_euclid(3).abs_diff(z.div_euclid(3))+a.rem_euclid(3).abs_diff(z.rem_euclid(3))) as u8)
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn observed_future_target_differs_without_changing_causal_prefix()->Result<()>{
        let mut a=vec![0.1;24];a[12..].fill(0.8);
        let mut z=a.clone();z[12..].fill(0.01);
        let valid=vec![1.;24];
        let first=observed(&a,&valid,1,24,12,12,&|_|Ok(()))?.unwrap();
        let second=observed(&z,&valid,1,24,12,12,&|_|Ok(()))?.unwrap();
        assert_ne!(first,second);
        let history="F2:f0?0#R??@f";
        let p=prefix(history)?;
        assert_eq!(format!("{p}{first}").strip_suffix(first),Some(p.as_str()));
        assert_eq!(format!("{p}{second}").strip_suffix(second),Some(p.as_str()));
        let mut missed=valid;missed[23]=0.;
        assert!(observed(&a,&missed,1,24,12,12,&|_|Ok(()))?.is_none());
        let logits=LABELS.iter().map(|c|(*c as char,if *c==b'h'{3.}else{0.})).collect::<Vec<_>>();
        assert_eq!(choose(&logits)?.0,'h');assert_eq!(distance('h','h')?,0);assert_eq!(distance('a','i')?,4);Ok(())
    }
}
