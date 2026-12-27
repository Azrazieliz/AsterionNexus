//! Source-grounded K02 procedure planning over a caller's actual task facts.
//! The acquired interpretation is not execution or semantic truth; missing
//! facts remain unknown. No score, content restriction, or inferred success.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};

const SCHEMA:&str="asterion.creator-authored-procedure-synthesis/3";
fn span(raw:&str,value:&Value,literal:&str)->Option<(usize,usize)>{
    let a=usize::try_from(value[0].as_u64()?).ok()?;let z=usize::try_from(value[1].as_u64()?).ok()?;
    (!literal.is_empty()&&a<z&&raw.get(a..z)==Some(literal)).then_some((a,z))
}
fn equal(actual:&Value,literal:&str)->Option<bool>{
    if let Some(s)=actual.as_str(){return Some(s==literal)}
    if let Some(n)=actual.as_f64(){return literal.parse::<f64>().ok().filter(|v|v.is_finite()).map(|v|n==v)}
    if let Some(v)=actual.as_bool(){return match literal{"true"=>Some(v),"false"=>Some(!v),_=>None}}
    None
}
fn predicate(raw:&str,case:&Value,facts:&Value)->Option<bool>{
    let condition=case["condition"].as_str()?;let guard=span(raw,&case["conditionSourceSpan"],condition)?;
    let binding=&case["conditionBinding"];
    let field=binding["field"].as_str()?;let operator=binding["operator"].as_str()?;let value=binding["value"].as_str()?;
    let mut fields=[span(raw,&binding["fieldSpan"],field)?,span(raw,&binding["operatorSpan"],operator)?,span(raw,&binding["valueSpan"],value)?];
    fields.sort_unstable();if fields.iter().any(|(a,z)|*a<guard.0||*z>guard.1)||fields.windows(2).any(|p|p[0].1>p[1].0){return None}
    let fact=facts.get(field)?;
    match operator{
        "equals"|"is"|"="=>equal(fact,value),
        "not-equals"|"!="=>equal(fact,value).map(|v|!v),
        "contains"|"includes"=>{
            let array=fact.as_array()?;
            let compared=array.iter().map(|v|equal(v,value)).collect::<Option<Vec<_>>>()?;
            Some(compared.into_iter().any(|v|v))
        },
        ">"|"<"|">="|"<="=>{
            let a=fact.as_f64()?;let z=value.parse::<f64>().ok().filter(|v|v.is_finite())?;
            Some(match operator{">"=>a>z,"<"=>a<z,">="=>a>=z,_=>a<=z})
        },
        _=>None,
    }
}
type Edge=(String,String);
fn read_edges(raw:&str,root:&str,anchor:&Value,ordering:&Value,case:Option<&Value>,b:&mut Budget<'_>)->Result<Option<BTreeSet<Edge>>>{
    let Some(rows)=ordering["strictEdges"].as_array()else{return Ok(None)};
    let mut edges=BTreeSet::new();
    for edge in rows{
        b.branch()?;
        let (Some(a),Some(z))=(edge["before"].as_str(),edge["after"].as_str())else{return Ok(None)};
        let witness=&edge["sourceWitness"];
        if witness["sourceRoot"]!=root||witness["procedureSpan"]!=*anchor||span(raw,&witness["beforeSpan"],a).is_none()||span(raw,&witness["afterSpan"],z).is_none(){return Ok(None)}
        if let Some(guard)=witness.get("conditionSpan"){
            let Some(case)=case else{return Ok(None)};
            if guard!=&case["conditionSourceSpan"]||witness["conditionBinding"]!=case["conditionBinding"]||
                span(raw,guard,case["condition"].as_str().unwrap_or("")).is_none(){return Ok(None)}
        }else if case.is_some(){continue} // already retained in unconditional graph
        b.charge((a.len()+z.len())as u64,0)?;
        edges.insert((a.into(),z.into()));
    }
    Ok(Some(edges))
}
pub(crate) fn plan(raw:&str,report:&Value,facts:&Value,completed:&Value,b:&mut Budget<'_>)->Result<Value>{
    if report["schema"]!=SCHEMA||report["canonicalTruth"]!=false||report["independentlyAccepted"]!=false||
        !facts.is_object()||!completed.is_array(){return Err("E_TYPE: exact acquired procedure and observed task state".into())}
    b.charge(raw.len()as u64,0)?;
    let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
    if report["sourceRoot"]!=root{return Err("E_INTEGRITY: exact acquired Methodology source changed".into())}
    let mut result=Vec::new();let mut retained=0u64;
    for procedure in report["procedures"].as_array().ok_or("E_TYPE: acquired procedure roster")?{
        b.branch()?;
        let Some(name)=procedure["procedure"].as_str()else{continue};
        let anchor=&procedure["procedureSourceSpan"];
        if span(raw,anchor,name).is_none(){continue}
        let Some(mut active)=read_edges(raw,&root,anchor,&procedure["ordering"],None,b)?else{continue};
        let mut statuses=Vec::new();let mut unresolved=false;
        for case in procedure["conditionalOrdering"].as_array().into_iter().flatten(){
            b.branch()?;
            let condition=case["condition"].as_str().unwrap_or("");
            if span(raw,&case["conditionSourceSpan"],condition).is_none(){unresolved=true;continue}
            let applied=predicate(raw,case,facts);
            let state=match applied{
                Some(true)=>match read_edges(raw,&root,anchor,&case["orderingIfApplicable"],Some(case),b)?{
                    Some(edges)=>{active.extend(edges);"applicable-under-observed-facts"},
                    None=>{unresolved=true;"unresolved-source-role"}
                },
                Some(false)=>"not-applicable-under-observed-facts",
                None=>{unresolved=true;"unknown-condition"}
            };
            statuses.push(json!({"condition":condition,"sourceSpan":case["conditionSourceSpan"],"state":state}));
        }
        let mut incoming=BTreeMap::<String,BTreeSet<String>>::new();let mut outgoing=incoming.clone();
        for (a,z) in &active{
            b.branch()?;incoming.entry(a.clone()).or_default();incoming.entry(z.clone()).or_default().insert(a.clone());
            outgoing.entry(a.clone()).or_default().insert(z.clone());
        }
        let completed_rows=completed.as_array().unwrap().iter().filter(|v|v["procedureSourceSpan"]==*anchor)
            .filter_map(|r|r["step"].as_str()).collect::<BTreeSet<_>>();
        let done=completed_rows.iter().filter(|s|incoming.contains_key(**s)).copied().collect::<BTreeSet<_>>();
        let mut ready=Vec::new();let mut blocked=BTreeMap::new();let mut completed_conflicts=Vec::new();
        for (step,needs) in &incoming{
            b.branch()?;
            let unmet=needs.iter().filter(|v|!done.contains(v.as_str())).collect::<Vec<_>>();
            if done.contains(step.as_str()){
                if !unmet.is_empty(){completed_conflicts.push(json!({"step":step,"unconfirmedPredecessors":unmet}));}
            }else if unmet.is_empty(){ready.push(step.clone())}else{blocked.insert(step.clone(),json!(unmet));}
        }
        // Independently identify cycles in the simultaneous active graph.
        let mut degrees=incoming.iter().map(|(k,v)|(k.clone(),v.len())).collect::<BTreeMap<_,_>>();
        let mut frontier=degrees.iter().filter(|(_,n)|**n==0).map(|(k,_)|k.clone()).collect::<BTreeSet<_>>();
        let mut layers=Vec::new();
        while !frontier.is_empty(){
            let current=std::mem::take(&mut frontier);
            for step in &current{for z in outgoing.get(step).into_iter().flatten(){
                b.branch()?;let n=degrees.get_mut(z).unwrap();*n-=1;if *n==0{frontier.insert(z.clone());}
            }}
            layers.push(current);
        }
        let blocked_cycles=degrees.iter().filter(|(_,n)|**n>0).map(|(v,_)|v).collect::<Vec<_>>();
        let value=json!({"procedure":name,"procedureSourceSpan":anchor,"strictEdges":active,
            "scheduleFrontiers":if blocked_cycles.is_empty(){json!(layers)}else{Value::Null},"cycleOrDependentSteps":blocked_cycles,
            "readyUnderKnownFacts":ready,"blockedByUnconfirmedPredecessors":blocked,"reportedCompleted":done,
            "reportedCompletionConflicts":completed_conflicts,"unknownReportedSteps":completed_rows.difference(&done).collect::<Vec<_>>(),
            "conditionStates":statuses,"unresolvedConditions":unresolved,
            "conditionalScheduleComplete":!unresolved&&blocked_cycles.is_empty(),"executionEstablished":false});
        let bytes=crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?;
        retained=retained.checked_add(bytes.checked_mul(3).ok_or("E_LIMIT: actual procedure plan extent")?).ok_or("E_LIMIT: actual procedure plan extent")?;
        if retained>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual procedure plan".into())}
        b.charge(bytes,0)?;result.push(value);
    }
    Ok(json!({"schema":"asterion.methodology-procedure-plan/1","sourceSha256":root,"procedures":result,
        "scope":"task-state","receiverModified":false,"canonicalTruth":false,"independentlyAccepted":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn simultaneously_applicable_exact_source_conditions_change_native_plan()->Result<()>{
        let raw="Method inspect prepare apply compare phase equals production genre contains fantasy";
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let source_span=|s:&str|{let a=raw.find(s).unwrap();json!([a,a+s.len()])};
        let edge=|a:&str,z:&str,guard:Option<(&str,Value)>|{
            let mut w=json!({"sourceRoot":root,"procedureSpan":source_span("Method"),"beforeSpan":source_span(a),"afterSpan":source_span(z)});
            if let Some((g,binding))=guard{w["conditionSpan"]=source_span(g);w["conditionBinding"]=binding;}
            json!({"before":a,"after":z,"sourceWitness":w})
        };
        let binding=|f:&str,o:&str,v:&str|json!({"field":f,"operator":o,"value":v,"fieldSpan":source_span(f),"operatorSpan":source_span(o),"valueSpan":source_span(v)});
        let first=binding("phase","equals","production");let second=binding("genre","contains","fantasy");
        let a="phase equals production";let z="genre contains fantasy";
        let report=json!({"schema":SCHEMA,"sourceRoot":root,"canonicalTruth":false,"independentlyAccepted":false,"procedures":[{
            "procedure":"Method","procedureSourceSpan":source_span("Method"),"ordering":{"strictEdges":[edge("inspect","prepare",None)]},
            "conditionalOrdering":[{"condition":a,"conditionSourceSpan":source_span(a),"conditionBinding":first,
                "orderingIfApplicable":{"strictEdges":[edge("prepare","apply",Some((a,first.clone())))]}},
                {"condition":z,"conditionSourceSpan":source_span(z),"conditionBinding":second,
                "orderingIfApplicable":{"strictEdges":[edge("apply","compare",Some((z,second.clone())))]}}]}]});
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(Default::default(),&cancel);
        let result=plan(raw,&report,&json!({"phase":"production","genre":["fantasy"]}),
            &json!([{"procedureSourceSpan":source_span("Method"),"step":"inspect"}]),&mut b)?;
        let row=&result["procedures"][0];
        assert_eq!(row["scheduleFrontiers"],json!([["inspect"],["prepare"],["apply"],["compare"]]));
        assert_eq!(row["readyUnderKnownFacts"],json!(["prepare"]));assert_eq!(row["unresolvedConditions"],false);
        let unknown=plan(raw,&report,&json!({"phase":"production"}),&json!([]),&mut b)?;
        assert_eq!(unknown["procedures"][0]["unresolvedConditions"],true);
        assert_eq!(unknown["procedures"][0]["scheduleFrontiers"],json!([["inspect"],["prepare"],["apply"]]));
        let mut inconsistent=report.clone();
        inconsistent["procedures"][0]["conditionalOrdering"][0]["conditionBinding"]["valueSpan"]=source_span("fantasy");
        let invalid=plan(raw,&inconsistent,&json!({"phase":"production","genre":["fantasy"]}),&json!([]),&mut b)?;
        assert_eq!(invalid["procedures"][0]["conditionStates"][0]["state"],"unknown-condition");
        Ok(())
    }
}
