//! Optional audio specialists are acquired graph residuals, not named
//! metadata. A global selection is mirrored through every owning head.
//! Resource preference is provisional; actual kernel admission remains
//! authoritative and cannot claim artistic competence.
use super::*;
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const POLICY:&str="asterion.audio-specialist-route/1";
#[path="audio_specialist_index.rs"] mod index;

pub(crate) fn graph(program:&Value)->&Value{
    for key in ["field","forward","encoder"]{if program[key]["nodes"].is_array(){return &program[key]}}
    program
}
pub(crate) fn declared(graph:&Value)->Result<BTreeSet<String>>{
    let mut ids=BTreeSet::new();
    for row in graph["nodes"].as_array().ok_or("E_MODEL: actual audio head graph")?{
        if let Some(value)=row["attrs"].get("optionalSpecialist"){
            let id=value.as_str().filter(|v|!v.is_empty()&&v.len()<=128&&v.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')))
                .ok_or("E_TYPE: optional audio specialist identity")?;
            if row["op"]!="add"||row["inputs"].as_array().is_none_or(|v|v.len()!=2){
                return Err("E_MODEL: optional audio specialist must be a learned residual".into())
            }
            ids.insert(id.to_owned());
        }
    }
    Ok(ids)
}
#[derive(Clone,Copy,Default)]struct Cost{elements:u64,work:u64,workspace:u64}
fn elements(shape:&Value)->Result<u64>{
    shape.as_array().ok_or("E_MODEL: audio specialist shape")?.iter().try_fold(1u64,|n,v|{
        n.checked_mul(v.as_u64().filter(|v|*v>0).ok_or("E_SHAPE: audio specialist axis")?).ok_or_else(||"E_LIMIT: audio specialist tensor extent".into())
    })
}
/// Additional computation above the actual pruned base. Account only
/// reachable added operators/weights, with per-head invocation multipliers.
fn cost(base:&Value,next:&Value,multiplier:u64,b:&mut Budget<'_>)->Result<Cost>{
    let base_params=base["parameters"].as_object().ok_or("E_MODEL: audio base parameters")?;
    let params=next["parameters"].as_object().ok_or("E_MODEL: audio route parameters")?;
    let base_nodes=base["nodes"].as_array().ok_or("E_MODEL: audio base nodes")?;
    let nodes=next["nodes"].as_array().ok_or("E_MODEL: audio route nodes")?;
    let before=base_nodes.iter().filter_map(|n|n["id"].as_str()).collect::<BTreeSet<_>>();
    let mut total=Cost::default();let mut largest=0u64;let mut activation=0u64;
    let mut shape=BTreeMap::<&str,&Value>::new();
    for (name,row) in next["inputs"].as_object().ok_or("E_MODEL: audio inputs")?.iter().chain(params){
        shape.insert(name,&row["shape"]);
    }
    for (name,row) in params{b.charge(1,0)?;if base_params.contains_key(name){continue}
        let n=elements(&row["shape"])?;
        total.elements=total.elements.checked_add(n).ok_or("E_LIMIT: acquired audio capacity")?;
        largest=largest.max(n);
    }
    for row in nodes{
        b.charge(1,0)?;let id=operative::field(row,"id")?;let n=elements(&row["shape"])?;
        if !before.contains(id){
            let mut work=n;
            let args=row["inputs"].as_array().ok_or("E_MODEL: optional audio operator operands")?;
            if row["op"]=="linear"{
                let weight=args.get(1).and_then(Value::as_str).and_then(|v|shape.get(v)).ok_or("E_MODEL: audio linear weight shape")?;
                work=work.checked_mul(weight[1].as_u64().ok_or("E_MODEL: audio linear contraction")?).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: audio linear work")?;
            }else if row["op"]=="attention"{
                let q=args.first().and_then(Value::as_str).and_then(|v|shape.get(v)).ok_or("E_MODEL: audio attention input shape")?;
                let positions=q[1].as_u64().ok_or("E_MODEL: audio attention positions")?;
                work=work.checked_mul(positions).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: optional audio attention work")?;
            }else if matches!(row["op"].as_str(),Some("conv"|"conv_transpose")){
                let weight=args.get(1).and_then(Value::as_str).and_then(|v|shape.get(v)).ok_or("E_MODEL: audio convolution weight shape")?;
                let fan=weight.as_array().ok_or("E_MODEL: audio convolution rank")?.iter().skip(1).try_fold(1u64,|a,v|
                    a.checked_mul(v.as_u64().ok_or("E_MODEL: audio convolution extent")?).ok_or("E_LIMIT: audio convolution fan"))?;
                work=work.checked_mul(fan).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: audio convolution work")?;
            }else{work=work.checked_mul(12).ok_or("E_LIMIT: audio optional element work")?;}
            total.work=total.work.checked_add(work).ok_or("E_LIMIT: audio route work")?;
            activation=activation.max(n);
        }
        shape.insert(id,&row["shape"]);
    }
    total.work=total.work.checked_mul(multiplier).ok_or("E_LIMIT: repeated audio specialist work")?;
    total.workspace=largest.checked_mul(8).and_then(|v|v.checked_add(activation.checked_mul(16)?)).ok_or("E_LIMIT: audio optional operator workspace")?;
    Ok(total)
}
fn reduced(graph:&Value,active:&BTreeSet<String>,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let (routed,report)=crate::owned_inference::route_specialists(graph,&json!(active),&mut numeric,b.cancellation())?;
    b.charge(numeric.work,0)?;
    let reached=declared(&routed)?;
    if &reached!=active{return Err("E_INTEGRITY: selected audio residual is not on the reachable output path".into())}
    Ok((routed,report))
}
/// Select a coherent subset under the actual current resource preference.
/// No artificial maximum count; explicit later work may use any admitted
/// route and the native kernels retain final resource checks.
fn select_legacy(revision:&str,heads:&BTreeMap<String,(Value,u64)>,working:u64,b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut known=BTreeMap::new();let mut all=BTreeSet::new();let mut bases=BTreeMap::new();
    for(name,(program,_))in heads{
        let graph=graph(program);let ids=declared(graph)?;
        if ids.is_empty(){continue}
        all.extend(ids.iter().cloned());bases.insert(name.clone(),reduced(graph,&BTreeSet::new(),b)?.0);
        known.insert(name.clone(),ids);
    }
    if all.is_empty(){return Ok(None)}
    let mut selected=BTreeSet::new();
    // Optional branches are an addition above the required base. A
    // conservative dynamic preference leaves the majority of live grants
    // to the base model and its actual streamed/paged intermediates.
    let workspace_limit=working/3;let work_limit=b.limits.work.saturating_sub(b.work)/3;
    let mut packet=BTreeMap::new();
    for id in all{
        let mut next=selected.clone();next.insert(id);
        let mut grouped_work=BTreeMap::<&str,u64>::new();let mut workspace=0u64;let mut rows=BTreeMap::new();
        for(name,ids)in &known{
            let active=ids.intersection(&next).cloned().collect::<BTreeSet<_>>();
            let (routed,report)=reduced(graph(&heads[name].0),&active,b)?;
            let estimate=cost(&bases[name],&routed,heads[name].1,b)?;
            // Source/no-source, scored/free and forecast aliases are
            // alternative executions of the same head role, not concurrent
            // numerical work within one creative operation.
            let group=cost_group(name);
            let entry=grouped_work.entry(group).or_insert(0);*entry=(*entry).max(estimate.work);
            workspace=workspace.max(estimate.workspace);
            rows.insert(name.clone(),json!({"selected":active,"activeParameterElements":report["activeParameterElements"],
                "totalParameterElements":report["totalParameterElements"],"optionalParameterElements":estimate.elements,
                "optionalWorkEstimate":estimate.work,"optionalOperatorWorkspaceEstimate":estimate.workspace}));
        }
        let work=grouped_work.values().fold(0u64,|a,n|a.saturating_add(*n));
        if workspace<=workspace_limit&&work<=work_limit{selected=next;packet=rows;}
    }
    if packet.is_empty(){
        for(name,ids)in &known{
            let (_,report)=reduced(graph(&heads[name].0),&BTreeSet::new(),b)?;
            packet.insert(name.clone(),json!({"selected":[],"activeParameterElements":report["activeParameterElements"],
                "totalParameterElements":report["totalParameterElements"],"optionalParameterElements":0,
                "optionalWorkEstimate":0,"optionalOperatorWorkspaceEstimate":0,"declaredCount":ids.len()}));
        }
    }
    Ok(Some(json!({"policy":POLICY,"revision":revision,"selected":selected,"heads":packet,
        "provisionalResourcePreference":true,"parameterResidencyVerified":false,"competenceVerified":false})))
}
fn cost_group(name:&str)->&str{match name{
    "flow"|"flow-source"|"flow-continuation"=>"waveform-flow",
    "performance"|"singing-performance"=>"vocal-performance",
    "context"|"whole-form-context"=>"context",
    "long-form"|"acoustic-form-likelihood"|"acoustic-form-hierarchy-likelihood"|
    "acoustic-transition-forecast"|"acoustic-macro-forecast"|"acoustic-macro-language-forecast"=>"acoustic-form",
    "score-context"|"causal-history-score-context"|"rhythmic-clock-score-context"|"harmonic-goal-score-context"|"timbre-goal-score-context"=>"sound-context",
    other=>other
}}
/// Compile costs once for the actual graph edges. The final chosen route
/// is independently pruned and checked, including any unusual shared
/// dependencies; legacy exhaustive resource planning remains a fallback.
pub(crate) fn select(revision:&str,heads:&BTreeMap<String,(Value,u64)>,working:u64,b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut known=BTreeMap::new();let mut all=BTreeSet::new();let mut bases=BTreeMap::new();
    for(name,(program,_))in heads{
        let graph=graph(program);let ids=declared(graph)?;if ids.is_empty(){continue;}
        all.extend(ids.iter().cloned());bases.insert(name.clone(),reduced(graph,&BTreeSet::new(),b)?.0);known.insert(name.clone(),ids);
    }
    if all.is_empty(){return Ok(None)}
    let workspace_limit=working/3;let work_limit=b.limits.work.saturating_sub(b.work)/3;
    let mut indexes=BTreeMap::new();let mut held=0u64;
    let metadata_grant=b.limits.memory_bytes/4;
    for name in known.keys(){
        let indexed=match b.with_memory_cap(metadata_grant.saturating_sub(held),|b|
            index::Index::build(graph(&heads[name].0),&bases[name],heads[name].1,b)){
            Ok(index)=>index,
            Err(error) if error.to_string().contains("E_RESOURCE_EXHAUSTED")=>return select_legacy(revision,heads,working,b),
            Err(error)=>return Err(error)
        };
        let Some(next)=held.checked_add(indexed.byte_extent()).filter(|n|*n<=metadata_grant)else{return select_legacy(revision,heads,working,b);};held=next;
        indexes.insert(name.clone(),indexed);
    }
    let mut selected=BTreeSet::new();
    for id in all{
        b.branch()?;let mut grouped=BTreeMap::<&str,u64>::new();let mut workspace=0;
        for(name,index)in &indexes{
            let estimate=index.estimate(&id,b)?;let cost=grouped.entry(cost_group(name)).or_default();*cost=(*cost).max(estimate.work);
            workspace=workspace.max(estimate.workspace);
        }
        if workspace<=workspace_limit&&grouped.values().fold(0u64,|a,n|a.saturating_add(*n))<=work_limit{
            for index in indexes.values_mut(){index.commit(&id,b)?;}selected.insert(id);
        }
    }
    let mut packet=BTreeMap::new();
    for(name,ids)in &known{
        let active=ids.intersection(&selected).cloned().collect::<BTreeSet<_>>();
        let(routed,report)=reduced(graph(&heads[name].0),&active,b)?;
        let actual=cost(&bases[name],&routed,heads[name].1,b)?;let expected=indexes[name].retained()?;
        if actual.elements!=expected.elements||actual.work!=expected.work||actual.workspace!=expected.workspace{
            // A future topology with conditional shared dependencies may
            // not be additive. Reconstruct the genuine route exactly.
            return select_legacy(revision,heads,working,b);
        }
        let mut row=json!({"selected":active,"activeParameterElements":report["activeParameterElements"],
            "totalParameterElements":report["totalParameterElements"],"optionalParameterElements":actual.elements,
            "optionalWorkEstimate":actual.work,"optionalOperatorWorkspaceEstimate":actual.workspace});
        if selected.is_empty(){row["declaredCount"]=json!(ids.len());}
        packet.insert(name.clone(),row);
    }
    Ok(Some(json!({"policy":POLICY,"revision":revision,"selected":selected,"heads":packet,
        "provisionalResourcePreference":true,"parameterResidencyVerified":false,"competenceVerified":false})))
}
pub(crate) fn for_head(route:&Value,revision:&str,name:&str,graph:&Value)->Result<Option<Value>>{
    if route.is_null(){return Ok(None)}
    if route["policy"]!=POLICY||route["revision"]!=revision||route["competenceVerified"]!=false{return Err("E_INTEGRITY: exact acquired audio route revision".into())}
    let ids=declared(graph)?;
    let rows=route["selected"].as_array().ok_or("E_TYPE: global audio specialist selection")?;
    let chosen=rows.iter().map(|v|v.as_str().map(str::to_owned).ok_or("E_TYPE: selected audio identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if rows.len()!=chosen.len(){return Err("E_CONFLICT: repeated selected audio identity".into())}
    if ids.is_empty(){return Ok(None)}
    let expected=json!(ids.intersection(&chosen).cloned().collect::<BTreeSet<_>>());
    if route["heads"][name]["selected"]!=expected{return Err("E_INTEGRITY: mirrored audio head route differs from global selection".into())}
    Ok(Some(expected))
}
pub(crate) fn receipt(route:&Value,name:&str,actual:&Value)->Result<()>{
    if actual["schema"]!="asterion.explicit-specialist-route/1"||actual["active"]!=route["heads"][name]["selected"]||
        actual["activeParameterElements"]!=route["heads"][name]["activeParameterElements"]||
        actual["totalParameterElements"]!=route["heads"][name]["totalParameterElements"]||actual["competenceVerified"]!=false{
        return Err("E_INTEGRITY: actual numeric audio route differs from selected head".into())
    }Ok(())
}
/// Tensor kernels accept the legacy flat tensor ports or routed envelope.
/// Sequence codecs retain flat named context ports plus controls.
pub(crate) fn routed_boundary(boundary:&mut Value,actual:&Value)->Result<()>{
    if declared(actual)?.is_empty(){return Ok(())}
    let ports=actual["inputs"].as_object().ok_or("E_MODEL: routed audio boundary inputs")?;
    boundary["preconditions"]=json!(ports.keys().map(|name|json!({"op":"or","terms":[
        {"op":"present","value":{"path":format!("/{name}")}},
        {"op":"present","value":{"path":format!("/tensors/{name}")}}]})).collect::<Vec<_>>());
    Ok(())
}

#[cfg(test)]
mod indexed_route_fixtures{
    use super::*;
    #[test]fn indexed_route_reuses_actual_graph_and_matches_exhaustive_resource_planner()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut nodes=Vec::<Value>::new();let mut parameters=serde_json::Map::new();let mut last="x".to_owned();
        for i in 0..96{
            let hidden=format!("hidden-{i}");let output=format!("residual-{i}");let weight=format!("weight-{i}");
            parameters.insert(weight.clone(),json!({"shape":[64,64],"dtype":"f32le"}));
            nodes.push(json!({"id":hidden,"op":"linear","inputs":[last,weight],"shape":[1,4,64],"attrs":{}}));
            nodes.push(json!({"id":output,"op":"add","inputs":[last,hidden],"shape":[1,4,64],"attrs":{"optionalSpecialist":format!("specialty-{i:03}")}}));
            last=output;
        }
        let graph=json!({"version":1,"origin":"asterion-developed","inputs":{"x":{"shape":[1,4,64]}},"outputs":{"result":last},"nodes":nodes,"parameters":parameters});
        let heads=BTreeMap::from([("flow".into(),(graph.clone(),2)),("flow-continuation".into(),(graph,3))]);
        let limits=crate::operative::Limits{work:20_000_000,memory_bytes:128<<20,..Default::default()};
        let mut slow=Budget::new(limits.clone(),&cancel);let reference=select_legacy("rev",&heads,32<<20,&mut slow)?.unwrap();
        let mut fast=Budget::new(limits,&cancel);let indexed=select("rev",&heads,32<<20,&mut fast)?.unwrap();
        assert_eq!(indexed,reference);assert!(!indexed["selected"].as_array().unwrap().is_empty());
        assert!(fast.work<slow.work/4);
        Ok(())
    }
}
