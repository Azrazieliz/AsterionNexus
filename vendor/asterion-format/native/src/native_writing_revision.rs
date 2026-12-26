//! E07's corrective retake protects measured prior narrative observations.
//! Acquired claims are not author truth. If no comparable acquired parser
//! readback exists, exact non-whitespace literal equivalence is the only
//! independent preservation witness used for automatic selection.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

pub(super) fn preserve(before:&str,after:&str,old:Option<&Value>,new:Option<&Value>,b:&mut Budget<'_>)->Result<Value>{
    b.charge((before.len()as u64).saturating_add(after.len()as u64),0)?;
    if before.split_whitespace().eq(after.split_whitespace()){
        return Ok(json!({"preserved":true,"basis":"exact-unicode-token-sequence-whitespace-only-equivalence","semanticQualityEstablished":false}))
    }
    let(Some(a),Some(z))=(old,new)else{return Ok(json!({"preserved":false,"basis":"acquired-narrative-readback-unavailable"}))};
    if a["parserProgramDigest"]!=z["parserProgramDigest"]{return Ok(json!({"preserved":false,"basis":"acquired-parser-changed"}))}
    let read=|obs:&Value,b:&mut Budget<'_>|->Result<BTreeMap<String,Value>>{
        let mut records=BTreeMap::new();
        for r in obs["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            if !r["atom"].is_object(){continue}
            let record=json!({"atom":r["atom"],"commitment":r["commitment"],"speaker":r["speaker"]});
            let key=operative::digest_metered("writing-revision-scoped-observed-claim/1",&record,&mut|n|b.charge(n,0))?;
            records.insert(key,record);
        }Ok(records)
    };
    let initial=read(a,b)?;let revised=read(z,b)?;
    if initial.is_empty(){return Ok(json!({"preserved":false,"basis":"no-agreed-source-bound-narrative-claim"}))}
    let missing=initial.iter().filter(|(k,v)|revised.get(*k)!=Some(*v)).map(|(k,_)|k.clone()).collect::<Vec<_>>();
    let mut opposing=BTreeSet::new();
    for (key,value)in &initial{
        b.branch()?;let mut opposite=value.clone();
        let Some(negative)=opposite["atom"]["negative"].as_bool()else{continue};
        opposite["atom"]["negative"]=json!(!negative);
        let digest=operative::digest_metered("writing-revision-scoped-observed-claim/1",&opposite,&mut|n|b.charge(n,0))?;
        if !initial.contains_key(&digest)&&revised.get(&digest)==Some(&opposite){opposing.insert(key.clone());}
    }
    Ok(json!({"preserved":missing.is_empty()&&opposing.is_empty(),"basis":"same-acquired-parser-exact-scoped-agreed-claims",
        "initialClaims":initial.len(),"revisedClaims":revised.len(),"missingClaimDigests":missing,"newOppositeClaimDigests":opposing,
        "semanticQualityEstablished":false,"canonicalTruth":false}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn retake_preserves_exact_scoped_claims_or_literal_equivalence()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let claim=|negative:bool,scope:&str,speaker:Value|json!({"atom":{"predicate":"held-key","arguments":[{"entity":"雪","type":"person"}],"scope":scope,"negative":negative},
            "commitment":if speaker.is_null(){"asserted"}else{"quoted"},"speaker":speaker});
        let a=json!({"parserProgramDigest":"same","claims":[claim(false,"court",Value::Null),claim(true,"rumor",json!("Smith"))]});
        let mut good=a.clone();good["claims"][0]["span"]=json!([8,10]);
        assert_eq!(preserve("Snow took the key.","The key was taken by Snow.",Some(&a),Some(&good),&mut b)?["preserved"],true);
        let mut conflict=good.clone();conflict["claims"].as_array_mut().unwrap().push(claim(true,"court",Value::Null));
        assert_eq!(preserve("before","after",Some(&a),Some(&conflict),&mut b)?["preserved"],false);
        let dropped=json!({"parserProgramDigest":"same","claims":[claim(false,"court",Value::Null)]});
        assert_eq!(preserve("before","after",Some(&a),Some(&dropped),&mut b)?["preserved"],false);
        assert_eq!(preserve("雪 gate","雪\ngate",None,None,&mut b)?["preserved"],true);
        assert_eq!(preserve("雪 gate","雪 rose",None,None,&mut b)?["preserved"],false);
        assert_eq!(preserve("now here","nowhere",None,None,&mut b)?["preserved"],false);
        Ok(())
    }
}
