//! Explicit attenuation for the retained host construction entry points.
//! Nested callers reuse their exact meter; a requested slice never resets
//! spent work, reads, storage, branches, cancellation or shared read grants.
use super::*;

pub(super) fn limits(q:&Value)->Result<operative::Limits>{
    Ok(q.get("budget").map(|v|<operative::Limits as serde::Deserialize>::deserialize(v)).transpose()?.unwrap_or_else(operative::Limits::signed_construction))
}
pub(super) fn run<'a>(q:&Value,budget:&mut operative::Budget<'a>,operation:impl FnOnce(&mut operative::Budget<'a>)->Result<Value>)->Result<Value>{
    run_report(q,budget,None,operation)
}
pub(super) fn run_report<'a>(q:&Value,budget:&mut operative::Budget<'a>,effect:Option<crate::host::WireEffect>,
    operation:impl FnOnce(&mut operative::Budget<'a>)->Result<Value>)->Result<Value>{

    let requested=limits(q)?;let saved=budget.limits.clone();
    let cap=|spent:u64,requested:u64,maximum:u64|spent.saturating_add(requested).min(maximum);
    budget.limits=operative::Limits{work:cap(budget.work,requested.work,saved.work),read_bytes:cap(budget.read_bytes,requested.read_bytes,saved.read_bytes),
        output_bytes:cap(budget.output_bytes,requested.output_bytes,saved.output_bytes),branches:cap(budget.branches,requested.branches,saved.branches),
        memory_bytes:requested.memory_bytes.min(saved.memory_bytes),depth:requested.depth.min(saved.depth)};
    let result=(||{
        let request=crate::native_program::value_bytes(q,budget.limits.memory_bytes/8,0)?;
        budget.charge(request.div_ceil(16)+1,0)?;
        // The request, copied record table, admission snapshot and canonical
        // encoding can coexist. Retained file state is reserved separately.
        budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(request.checked_mul(8).ok_or("E_LIMIT: construction request workspace")?)
            .filter(|n|*n>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: construction request and native workspace")?;
        crate::host::report_completed_operation(q,effect,budget,operation,|mut result,budget|{
            result["budget"]=budget.receipt();Ok(result)
        })
    })();
    budget.limits=saved;result
}
pub(super) fn key(q:&Value,budget:&mut operative::Budget<'_>)->Result<SigningKey>{
    budget.charge(neutral::identity::SIGNATURE_WORK,33)?;
    let mut raw=Vec::new();std::fs::File::open(operative::field(q,"signingKeyFile")?)?.take(33).read_to_end(&mut raw)?;
    if raw.len()!=32{raw.fill(0);return Err("E_AUTHORITY: private signing capability extent".into());}
    let key=SigningKey::from_bytes(raw.as_slice().try_into()?);raw.fill(0);Ok(key)
}
