//! Exact linear inequality entailment/countermodel kernel.
//! Certificate verification, not general proof discovery.
use crate::{canonical,persistence::{hash,ident},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::{AtomicBool,Ordering};
const SAFE:i64=9_007_199_254_740_991;
type Row=(Vec<(usize,i128)>,i128);
fn check(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn integer(v:&Value)->Result<i128>{
    Ok(i128::from(v.as_i64().filter(|n|(-SAFE..=SAFE).contains(n)).ok_or("E_PROOF: exact integer")?))
}
fn positive(v:&Value)->Result<i128>{
    let n=integer(v)?;if n<=0{return Err("E_PROOF: positive scale or weight required".into());}Ok(n)
}
fn add(a:i128,b:i128)->Result<i128>{a.checked_add(b).ok_or_else(||"E_LIMIT: exact proof accumulator".into())}
fn mul(a:i128,b:i128)->Result<i128>{a.checked_mul(b).ok_or_else(||"E_LIMIT: exact proof product".into())}
fn row(v:&Value,variables:&BTreeMap<String,usize>)->Result<Row>{
    let terms=v["terms"].as_object().filter(|m|m.len()<=variables.len()).ok_or("E_PROOF: linear terms")?;
    let mut result=vec![];
    for(k,v)in terms{
        let i=*variables.get(k).ok_or("E_PROOF: unknown variable")?;
        let n=integer(v)?;if n!=0{result.push((i,n));}
    }
    Ok((result,integer(&v["bound"])?))
}
fn point(v:&Value,variables:&BTreeMap<String,usize>)->Result<(Vec<i128>,i128)>{
    let denominator=positive(&v["denominator"])?;
    let ns=v["numerators"].as_object().filter(|m|m.len()==variables.len()).ok_or("E_PROOF: witness variables")?;
    let mut result=vec![0;variables.len()];
    for(k,v)in ns{
        let i=*variables.get(k).ok_or("E_PROOF: witness variable")?;result[i]=integer(v)?;
    }
    Ok((result,denominator))
}
fn satisfies(row:&Row,p:&(Vec<i128>,i128))->Result<bool>{
    let mut lhs=0i128;
    for &(i,n) in &row.0{lhs=add(lhs,mul(n,p.0[i])?)?;}
    Ok(lhs<=mul(row.1,p.1)?)
}
pub(crate) fn verify(object:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    let v=&object["value"];
    if object["type"]!="theory:linear-certificate"||v["version"]!=1{return Err("E_PROOF: linear certificate profile".into());}
    let names=v["variables"].as_array().filter(|a|(1..=256).contains(&a.len())).ok_or("E_LIMIT: linear variables")?;
    let mut variables=BTreeMap::new();
    for (i,n) in names.iter().enumerate(){
        let n=n.as_str().filter(|n|ident(n)).ok_or("E_PROOF: variable name")?;
        if variables.insert(n.to_owned(),i).is_some(){return Err("E_PROOF: duplicate variable".into());}
    }
    let raw=v["assumptions"].as_array().filter(|a|a.len()<=4096).ok_or("E_LIMIT: linear assumptions")?;
    let mut assumptions=vec![];
    for a in raw{check(c)?;assumptions.push(row(a,&variables)?);}
    let target=row(&v["conclusion"],&variables)?;
    let pin=hash(canonical(object)?.as_bytes());
    if let Some(counter)=v.get("countermodel"){
        if v.get("certificate").is_some()||v.get("witness").is_some(){return Err("E_PROOF: ambiguous certificate or countermodel".into());}
        let p=point(counter,&variables)?;
        for a in &assumptions{check(c)?;if !satisfies(a,&p)?{return Err("E_PROOF: countermodel violates assumptions".into());}}
        if satisfies(&target,&p)?{return Err("E_PROOF: countermodel does not violate conclusion".into());}
        return Ok(json!({"state":"disproven","kernel":"linear-entailment/1","objectHash":pin,"countermodel":counter,
            "variables":variables.len(),"assumptions":assumptions.len(),"scope":"exact rational countermodel for the stated real linear inequality"}));
    }
    let cert=&v["certificate"];let scale=positive(&cert["scale"])?;
    let multipliers=cert["multipliers"].as_array().filter(|a|a.len()<=assumptions.len()).ok_or("E_PROOF: multiplier extent")?;
    let mut seen=BTreeSet::new();let mut coefficients=vec![0i128;variables.len()];let mut bound=0i128;
    for entry in multipliers{
        check(c)?;
        let i=usize::try_from(entry["premise"].as_u64().ok_or("E_PROOF: premise index")?)?;
        if !seen.insert(i){return Err("E_PROOF: duplicate premise multiplier".into());}
        let weight=positive(&entry["weight"])?;
        let a=assumptions.get(i).ok_or("E_PROOF: premise index")?;
        for &(j,n) in &a.0{coefficients[j]=add(coefficients[j],mul(weight,n)?)?;}
        bound=add(bound,mul(weight,a.1)?)?;
    }
    let mut expected=vec![0i128;variables.len()];
    for &(i,n) in &target.0{expected[i]=mul(scale,n)?;}
    if coefficients!=expected||bound>mul(scale,target.1)?{
        return Err("E_PROOF: linear certificate does not entail conclusion".into());
    }
    let consistent=if let Some(w)=v.get("witness"){
        let p=point(w,&variables)?;
        for a in &assumptions{check(c)?;if !satisfies(a,&p)?{return Err("E_PROOF: witness violates assumptions".into());}}
        true
    }else{assumptions.is_empty()};
    check(c)?;
    Ok(json!({"state":if consistent{"proven"}else{"conditional-entailment"},"kernel":"linear-entailment/1",
        "objectHash":pin,"assumptionsConsistent":consistent,"variables":variables.len(),"assumptions":assumptions.len(),
        "usedPremises":seen.len(),"combinedBound":bound.to_string(),"targetScaledBound":mul(scale,target.1)?.to_string(),
        "conclusion":v["conclusion"],"scope":"exact nonnegative linear combination over real variables; no general proof discovery"}))
}
