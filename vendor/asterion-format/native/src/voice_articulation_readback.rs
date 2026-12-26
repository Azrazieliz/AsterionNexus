//! Independent observation path within the same acquired E06 edition. This
//! consumes only actual acoustic-alignment logits computed from rendered PCM.
//! Target phones enter the evaluator, never the acquired observer. Self-model
//! agreement is a comparative production signal, not independent human truth.
use crate::Result;
use serde_json::{json,Value};
pub(super) const POLICY:&str="asterion.voice-acoustic-articulation-readback/1";
fn log_add(a:f64,z:f64)->f64{
    if a==f64::NEG_INFINITY{return z}if z==f64::NEG_INFINITY{return a}
    let top=a.max(z);top+libm::log1p(libm::exp(a.min(z)-top))
}
fn edit(a:&[usize],z:&[usize],charge:&dyn Fn(u64)->Result<()>)->Result<usize>{
    let mut previous=(0..=z.len()).collect::<Vec<_>>();let mut next=vec![0;z.len()+1];
    for(i,&x)in a.iter().enumerate(){charge((z.len()as u64+1)*8)?;next[0]=i+1;
        for(j,&y)in z.iter().enumerate(){next[j+1]=(previous[j+1]+1).min(next[j]+1).min(previous[j]+usize::from(x!=y));}
        std::mem::swap(&mut previous,&mut next);
    }Ok(previous[z.len()])
}
/// Same blank-0 CTC and observed frame clock as the native training objective,
/// but no gradient, full posterior lattice, or future target is executed.
/// A two-row log-sum recurrence retains exact sequence evidence at O(phones)
/// working memory. Greedy phone edit distance detects repeated and omitted
/// phones independently of the intended timeline-conditioned fit score.
pub(super) fn evaluate(logits:&Value,valid:usize,phones:&[usize],charge:&dyn Fn(u64)->Result<()>)->Result<Option<Value>>{
    let frames=logits["shape"][1].as_u64().and_then(|n|usize::try_from(n).ok()).ok_or("E_MODEL: observed Voice frame extent")?;
    let classes=logits["shape"][2].as_u64().and_then(|n|usize::try_from(n).ok()).filter(|n|*n>1).ok_or("E_MODEL: observed Voice phone classes")?;
    let count=frames.checked_mul(classes).ok_or("E_LIMIT: observed Voice logits")?;
    let values=logits["values"].as_array().filter(|v|v.len()==count&&logits["shape"]==json!([1,frames,classes]))
        .ok_or("E_SHAPE: actual acoustic alignment logits")?;
    if phones.is_empty()||phones.iter().any(|id|*id==0||*id>=classes)||valid==0||valid>frames{return Err("E_EVIDENCE: exact articulation readback target and clock".into())}
    let required=phones.len()+phones.windows(2).filter(|p|p[0]==p[1]).count();
    if valid<required{return Ok(None)} // unresolved, not an invented phone error
    let n=phones.len().checked_mul(2).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: CTC readback states")?;
    let label=|s:usize|if s%2==0{0}else{phones[s/2]};
    let mut a=vec![f64::NEG_INFINITY;n];a[0]=0.;let mut z=a.clone();
    let mut greedy=Vec::new();let mut last=0;
    let mut row=vec![0f64;classes];
    for values in values[..valid*classes].chunks_exact(classes){
        charge(classes as u64*12+n as u64*12)?;
        let mut maximum=f64::NEG_INFINITY;let mut best=0;
        for(i,v)in values.iter().enumerate(){let v=v.as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: actual Voice logits")?;row[i]=v;if v>maximum{maximum=v;best=i;}}
        if best!=0&&best!=last{greedy.push(best);}last=best;
        let normalizer=maximum+libm::log(row.iter().map(|v|libm::exp(v-maximum)).sum::<f64>());
        for s in 0..n{
            let id=label(s);let mut p=a[s];if s>0{p=log_add(p,a[s-1]);}
            if s>1&&id!=0&&id!=label(s-2){p=log_add(p,a[s-2]);}
            z[s]=p+row[id]-normalizer;
        }
        std::mem::swap(&mut a,&mut z);
    }
    let likelihood=log_add(a[n-1],a[n-2]);
    if !likelihood.is_finite(){return Ok(None)}
    let distance=edit(phones,&greedy,charge)?;
    Ok(Some(json!({"ctcNll":(-likelihood/phones.len()as f64).max(0.),"phoneEditDistance":distance,
        "targetPhones":phones.len(),"observedPhones":greedy.len(),"validAcousticFrames":valid,
        "claimsIndependentIntelligibility":false,"claimsIdentity":false})))
}
/// A different take cannot displace an observed baseline through better
/// envelope or pitch alone while losing observed phonetic evidence. Unresolved
/// candidate observation cannot masquerade as an improvement. If no baseline
/// observation is present the existing performance policy is preserved.
pub(super) fn comparison(a:Option<&Value>,z:Option<&Value>)->(bool,bool){
    let Some(a)=a else{return (true,false)};
    let Some(z)=z else{return (false,false)};
    if a["policy"]!=POLICY||z["policy"]!=POLICY||a["targetDigest"]!=z["targetDigest"]||a["observer"]!=z["observer"]||
        a["validAcousticFrames"]!=z["validAcousticFrames"]||a["targetPhones"]!=z["targetPhones"]{return(false,false)}
    let Some((ae,ze))=a["phoneEditDistance"].as_u64().zip(z["phoneEditDistance"].as_u64())else{return(false,false)};
    let Some((al,zl))=a["ctcNll"].as_f64().zip(z["ctcNll"].as_f64())else{return(false,false)};
    let acceptable=ze<=ae&&zl<=al+1e-6;
    (acceptable,acceptable&&(ze<ae||zl+1e-6<al))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn ordered_phone_evidence_distinguishes_omission_repetition_and_unobserved_padding()->Result<()>{
    let fixture=|ids:&[usize]|{let mut v=vec![-4.;ids.len()*4];for(i,&k)in ids.iter().enumerate(){v[i*4+k]=4.;}json!({"shape":[1,ids.len(),4],"values":v})};
    let target=[1,1,2];let good=fixture(&[1,0,1,2,0,3]);let missing=fixture(&[1,1,0,2,0,3]);
    let a=evaluate(&good,5,&target,&|_|Ok(()))?.unwrap();let z=evaluate(&missing,5,&target,&|_|Ok(()))?.unwrap();
    assert_eq!(a["phoneEditDistance"],0);assert_eq!(z["phoneEditDistance"],1);assert!(a["ctcNll"].as_f64().unwrap()<z["ctcNll"].as_f64().unwrap());
    assert_eq!(evaluate(&good,5,&target,&|_|Ok(()))?,evaluate(&fixture(&[1,0,1,2,0,1]),5,&target,&|_|Ok(()))?);
    assert!(evaluate(&good,3,&target,&|_|Ok(()))?.is_none());
    let bind=|mut v:Value|{v["policy"]=json!(POLICY);v["targetDigest"]=json!("t");v["observer"]=json!("o");v};
    assert_eq!(comparison(Some(&bind(z.clone())),Some(&bind(a.clone()))),(true,true));
    assert_eq!(comparison(Some(&bind(a)),Some(&bind(z))),(false,false));
    Ok(())
 }
}
