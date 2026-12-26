//! Exact relational join of one candidate page and the already captured
//! selected Character handles. This only returns positions into the supplied
//! immutable list; it grants no authority and performs no identity inference.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeMap;
type Pin<'a>=(&'a str,&'a str,&'a str);
fn pin(value:&Value)->Result<Pin<'_>>{
    Ok((crate::operative::field(value,"namespace")?,crate::operative::field(value,"revision")?,crate::operative::field(value,"object")?))
}
fn reserve(held:&mut u64,bytes:u64,b:&Budget<'_>)->Result<()>{
    *held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: exact selected Character handle index")?;Ok(())
}
pub(super) fn positions(handles:&Value,candidates:&Value,b:&mut Budget<'_>)->Result<Value>{
    let handles=handles.as_array().ok_or("E_TYPE: captured Character handles")?;
    let candidates=candidates.as_array().ok_or("E_TYPE: actual Character candidate page")?;
    let mut held=0;reserve(&mut held,(candidates.len()as u64).checked_mul(192).ok_or("E_LIMIT: Character candidate page extent")?,b)?;
    let mut targets=BTreeMap::<Pin<'_>,Vec<usize>>::new();
    let mut result=vec![Vec::<u64>::new();candidates.len()];
    for(i,candidate)in candidates.iter().enumerate(){
        b.charge(1,0)?;
        let Some(link)=candidate.get("character").filter(|v|!v.is_null())else{continue;};
        let key=pin(link)?;
        let extent=(key.0.len()+key.1.len()+key.2.len())as u64;
        b.charge(extent.div_ceil(8)+1,0)?;
        reserve(&mut held,extent.checked_add(192).ok_or("E_LIMIT: Character pin key")?,b)?;
        targets.entry(key).or_default().push(i);
    }
    // No K01 links on this page: no roster traversal or profile read.
    if targets.is_empty(){return Ok(json!(result));}
    let lookup_depth=u64::from(usize::BITS-targets.len().max(1).leading_zeros());
    for(j,handle)in handles.iter().enumerate(){
        let key=pin(handle)?;
        b.charge(((key.0.len()+key.1.len()+key.2.len())as u64).div_ceil(8).checked_mul(lookup_depth).and_then(|n|n.checked_add(1))
            .ok_or("E_LIMIT: exact Character handle lookup work")?,0)?;
        if let Some(matches)=targets.get(&key){
            for &i in matches{b.charge(1,0)?;reserve(&mut held,96,b)?;result[i].try_reserve(1)?;result[i].push(j as u64);}
        }
    }
    // Preserve all duplicate matching handles and original roster order;
    // a duplicate stays ambiguous, never silently selects the first.
    Ok(json!(result))
}
#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn handle(index:usize,revision:&str)->Value{json!({"namespace":format!("n{index}"),"revision":revision,"object":format!("o{index}")})}
    #[test]fn page_join_preserves_ambiguous_missing_exact_and_duplicate_candidate_links(){
        let mut handles=(0..30000).map(|i|handle(i,"r")).collect::<Vec<_>>();
        handles.push(handle(7,"r"));handles.push(handle(8,"other"));
        let candidates=json!([{"character":handle(7,"r")},{"character":handle(8,"other")},
            {"character":null},{"character":handle(7,"r")},{"character":handle(2,"wrong")}]);
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,..Default::default()},&c);
        let actual=positions(&json!(handles),&candidates,&mut b).unwrap();
        assert_eq!(actual,json!([[7,30000],[30001],[],[7,30000],[]]));
        // Ledger counts a single roster scan, not 30,002 scans per page.
        assert!(b.work<300_000);
    }
}
