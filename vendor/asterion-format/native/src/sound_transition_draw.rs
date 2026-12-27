//! Causal original acoustic transition diversity. Draw only from the
//! acquired category logits and observed Knowledge prior. No note sequence,
//! melody, reference waveform, or hidden future is represented.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use crate::owned_sound_corpus::future_plan;
pub(super) const POLICY:&str=future_plan::ORIGINAL_DRAW_POLICY;
fn sha(v:&str)->bool{v.len()==64&&v.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c))}
fn bits(v:f64)->String{format!("{:016x}",v.to_bits())}
fn read(v:&Value)->Result<f64>{
    let s=v.as_str().filter(|s|s.len()==16&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))).ok_or("E_TYPE: original transition exact logit")?;
    let n=f64::from_bits(u64::from_str_radix(s,16)?);
    if !n.is_finite(){return Err("E_NUMERIC: original transition logit".into())}Ok(n)
}
pub(super) fn choose(rows:&[(char,f64)],prior:Option<([f64;9],f64)>,reference:Option<char>,
    root:&str,position:u64,history:&str,prefix:&str)->Result<(char,f64,Value)>{
    choose_with_ensemble(rows,prior,reference,root,position,history,prefix,None)
}
pub(super) fn choose_with_ensemble(rows:&[(char,f64)],prior:Option<([f64;9],f64)>,reference:Option<char>,
    root:&str,position:u64,history:&str,prefix:&str,ensemble:Option<[f64;9]>)->Result<(char,f64,Value)>{
    let _=future_plan::choose(rows)?;
    if !sha(root)||!sha(history)||!sha(prefix){return Err("E_TYPE: original transition causal identity".into())}
    let top=rows.iter().map(|(_,v)|*v).fold(f64::NEG_INFINITY,f64::max);
    let mut mass=[0.;9];let mut adjusted=[0.;9];
    let mut native=[0.;9];
    for(i,&(label,logit))in rows.iter().enumerate(){
        native[i]=libm::exp(logit-top);
        let prior=prior.map(|(shift,strength)|shift[i]*strength).unwrap_or(0.);
        let reprise=reference.map(|c|future_plan::distance(c,label)).transpose()?.unwrap_or(0);
        adjusted[i]=logit+prior-std::f64::consts::LN_2*f64::from(reprise)+ensemble.map(|v|v[i]).unwrap_or(0.);
        if !adjusted[i].is_finite(){return Err("E_NUMERIC: original acoustic transition prior".into())}
    }
    let high=adjusted.iter().copied().fold(f64::NEG_INFINITY,f64::max);
    for i in 0..9{
        // No category with unrepresentable original learned mass may be
        // promoted by a bounded stylistic preference.
        if native[i]>0.{mass[i]=libm::exp(adjusted[i]-high);}
    }
    let sum=mass.iter().sum::<f64>();let native_sum=native.iter().sum::<f64>();
    let mut hash=Sha256::new();hash.update(POLICY.as_bytes());hash.update(root.as_bytes());hash.update(position.to_le_bytes());
    hash.update(history.as_bytes());hash.update(prefix.as_bytes());
    let hashed=hash.finalize();let draw=u64::from_le_bytes(hashed[..8].try_into()?)>>11;
    let point=(draw as f64/(1u64<<53)as f64)*sum;let mut accum=0.;
    let i=mass.iter().enumerate().filter(|(_,v)|**v>0.).find_map(|(i,v)|{accum+=v;(point<accum).then_some(i)})
        .or_else(||mass.iter().rposition(|v|*v>0.)).ok_or("E_NUMERIC: original transition conditional mass")?;
    let receipt=json!({"policy":POLICY,"drawBits":format!("{draw:014x}"),"nativeLogits":rows.iter().map(|(_,v)|bits(*v)).collect::<Vec<_>>(),
        "adjustedMassBits":bits(mass[i]/sum),"nativeMassBits":bits(native[i]/native_sum),
        "usesFutureTarget":false,"independentMusicalQualityAccepted":false});
    Ok((rows[i].0,native[i]/native_sum,receipt))
}
pub(super) fn verify(plan:&Value,root:&str,position:u64,prior:Option<([f64;9],f64)>,reference:Option<char>)->Result<()>{
    verify_with_ensemble(plan,root,position,prior,reference,None)
}
pub(super) fn verify_with_ensemble(plan:&Value,root:&str,position:u64,prior:Option<([f64;9],f64)>,reference:Option<char>,ensemble:Option<[f64;9]>)->Result<()>{
    let draw=&plan["transitionDraw"];
    let logits=draw["nativeLogits"].as_array().filter(|v|v.len()==9).ok_or("E_TYPE: original transition roll logits")?;
    let rows=logits.iter().zip(future_plan::LABELS).map(|(v,c)|Ok((*c as char,read(v)?))).collect::<Result<Vec<_>>>()?;
    let history=plan["historyStateDigest"].as_str().ok_or("E_TYPE: original transition history")?;
    let prefix=plan["prefixDigest"].as_str().ok_or("E_TYPE: original transition prefix")?;
    let(label,support,actual)=choose_with_ensemble(&rows,prior,reference,root,position,history,prefix,ensemble)?;
    if actual!=*draw||plan["category"]!=label.to_string()||plan["relativeCategorySupport"].as_f64().is_none_or(|v|(v-support).abs()>1e-12){
        return Err("E_INTEGRITY: retained original acoustic transition selection".into())
    }
    Ok(())
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_seeded_transition_preserves_original_probability_and_observed_priors()->Result<()>{
        let rows=future_plan::LABELS.iter().map(|c|(*c as char,if *c==b'h'{-10000.}else{0.})).collect::<Vec<_>>();
        let h="b".repeat(64);let p="c".repeat(64);
        let mut counts=std::collections::BTreeMap::new();
        for seed in 0..128{let root=format!("{seed:064x}");
            let chosen=choose(&rows,None,None,&root,2400,&h,&p)?;
            assert_eq!(chosen,choose(&rows,None,None,&root,2400,&h,&p)?);
            assert_ne!(chosen.0,'h');assert!((chosen.1-0.125).abs()<1e-12);*counts.entry(chosen.0).or_insert(0)+=1;
        }
        assert_eq!(counts.len(),8);
        let prior=Some(([0.,0.,0.,0.,0.,2.,0.,0.,0.],1.));let root="a".repeat(64);
        let chosen=choose(&rows,prior,Some('f'),&root,2400,&h,&p)?;
        let mut plan=json!({"historyStateDigest":h,"prefixDigest":p,"category":chosen.0.to_string(),"relativeCategorySupport":chosen.1,"transitionDraw":chosen.2});
        verify(&plan,&root,2400,prior,Some('f'))?;
        plan["transitionDraw"]["drawBits"]=json!("0".repeat(14));assert!(verify(&plan,&root,2400,prior,Some('f')).is_err());Ok(())
    }
    #[test]fn ensemble_changes_acquired_draw_without_changing_original_mass()->Result<()>{
        let rows=future_plan::LABELS.iter().map(|c|(*c as char,0.)).collect::<Vec<_>>();
        let h="b".repeat(64);let p="c".repeat(64);let offset=[1.,1.,1.,0.,0.,0.,-1.,-1.,-1.];
        let mut totals=[0usize;3];let mut neutral=[0usize;3];
        for seed in 0..256{
            let root=format!("{seed:064x}");let old=choose(&rows,None,None,&root,2400,&h,&p)?;
            neutral[(old.0 as u8-b'a')as usize/3]+=1;
            let chosen=choose_with_ensemble(&rows,None,None,&root,2400,&h,&p,Some(offset))?;
            assert!((chosen.1-1./9.).abs()<1e-12);
            totals[(chosen.0 as u8-b'a')as usize/3]+=1;
            let plan=json!({"historyStateDigest":h,"prefixDigest":p,"category":chosen.0.to_string(),
                "relativeCategorySupport":chosen.1,"transitionDraw":chosen.2});
            verify_with_ensemble(&plan,&root,2400,None,None,Some(offset))?;
        }
        assert!(totals[0]>neutral[0]&&totals[2]<neutral[2]);
        Ok(())
    }

}
