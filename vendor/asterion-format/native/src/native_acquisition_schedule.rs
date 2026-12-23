//! Resource-admitted prefixes of an immutable native curriculum. Planning
//! uses the current host grant and previous committed observations; it never
//! edits the recipe, rewinds a cursor or counts prepared evidence as learning.
use super::*;
use crate::owned_training::AcquisitionSlice;

const OBSERVATION:&str="asterion.acquisition-resource-observation/1";

fn positive(value:&Value,key:&str)->Result<u64>{
    value[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_INTEGRITY: positive acquisition scheduling {key}").into())
}
pub(super) fn counters(b:&Budget<'_>)->[u64;3]{[b.work,b.read_bytes,b.output_bytes]}

/// No numerical operation is executed by this planner. Historical resource
/// measurements size the next admission only; every actual read, allocation,
/// write and arithmetic dispatch remains independently metered downstream.
pub(super) fn plan(recipe:&Value,checkpoint:&Value,progress:&Value,maximum_sample:u64,capture_ceiling:Option<u64>,b:&mut Budget<'_>)->Result<AcquisitionSlice>{
    if maximum_sample==0{return Err("E_MODEL: positive prepared-sample extent required for native scheduling".into());}
    let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: scheduling continuation step")?};
    let remaining=positive(recipe,"steps")?.checked_sub(start).filter(|n|*n>0).ok_or("E_STALE: exhausted acquisition curriculum")?;
    let declared=positive(recipe,"stepsPerCheckpoint")?.min(remaining);
    let stages=recipe["stages"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: resource-admitted curriculum stages")?;
    let mut names=0u64;
    for stage in stages{
        b.branch()?;
        let length=u64::try_from(operative::field(stage,"name")?.len())?
            .checked_add(u64::try_from(operative::field(stage,"corpus")?.len())?).ok_or("E_LIMIT: sampler identity size")?;
        names=names.max(length);
    }
    let prepared_limit=b.limits.memory_bytes/8;
    let evidence_limit=b.limits.memory_bytes/16;
    let alias=names.checked_add(512).ok_or("E_LIMIT: exact sample alias projection")?;
    let per_prepared=maximum_sample.checked_add(alias).ok_or("E_LIMIT: prepared window projection")?;
    let per_evidence=maximum_sample.checked_add(names).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: consumed occurrence projection")?;
    // At most one oversized *declaration* may be inspected: its measured
    // sample still has to fit the ordinary exact residency checks. A large
    // allowed sample ceiling does not reject a small actual next example.
    let memory_steps=(prepared_limit/per_prepared).min(evidence_limit/per_evidence).max(1);
    let available=[b.limits.work.saturating_sub(b.work),b.limits.read_bytes.saturating_sub(b.read_bytes),
        b.limits.output_bytes.saturating_sub(b.output_bytes)];
    let schedule_work=u64::try_from(stages.len())?.checked_add(8).ok_or("E_LIMIT: native schedule work")?;
    let mut admitted=declared.min(memory_steps).min(available[0]/schedule_work).min(capture_ceiling.unwrap_or(u64::MAX));
    let previous=&progress["resourceObservation"];
    let mut per_step=Value::Null;
    let reason=if previous.is_null(){
        // A first successful unit supplies an actual cost observation for
        // this owned topology. No invented FLOP model grants numerical work.
        admitted=admitted.min(1);"initial-resource-observation"
    }else{
        let from=previous["startStep"].as_u64().ok_or("E_INTEGRITY: committed resource observation start")?;
        let end=previous["endStep"].as_u64().ok_or("E_INTEGRITY: committed resource observation end")?;
        let count=end.checked_sub(from).filter(|n|*n>0).ok_or("E_INTEGRITY: nonempty committed resource observation")?;
        if checkpoint.is_null()||previous["schema"]!=OBSERVATION||end!=start||
            ["program","recipe","samples","sourceRevision"].into_iter().any(|key|previous[key]!=checkpoint[key]){
            return Err("E_INTEGRITY: scheduling observation is not the exact resumed numerical generation".into());
        }
        let mut costs=serde_json::Map::new();
        for (index,key) in ["work","readBytes","outputBytes"].into_iter().enumerate(){
            let used=previous[key].as_u64().ok_or("E_INTEGRITY: observed acquisition resource amount")?;
            let unit=used.div_ceil(count).max(1);
            // Preserve room for preparation, verification, source renewal and
            // signed publication. These are estimates, never authority to
            // exceed the actual enclosing grant or the storage write grant.
            admitted=admitted.min(available[index]/unit.saturating_mul(2));
            costs.insert(key.into(),json!(unit));
        }
        per_step=Value::Object(costs);"observed-resource-prefix"
    };
    if admitted==0{return Err("E_RESOURCE_EXHAUSTED: the current host grant cannot admit the next acquisition unit and its durable checkpoint".into());}
    AcquisitionSlice::admit(recipe,checkpoint,admitted,json!({"reason":reason,
        "available":{"work":available[0],"readBytes":available[1],"outputBytes":available[2],"memoryBytes":b.limits.memory_bytes},
        "maximumPreparedBytes":prepared_limit,"maximumConsumedEvidenceBytes":evidence_limit,
        "maximumSampleBytes":maximum_sample,"sourceAdmissionStepCeiling":capture_ceiling,"estimatedCostPerStep":per_step,
        "estimatesGrantNoAdditionalAuthority":true}))
}

/// Requirements may run under a different invocation grant from advance.
/// Its signed original-window admission is an additional upper bound, so a
/// more capable later invocation cannot silently select uncaptured sources.
pub(super) fn capture_ceiling(state:&Value)->Result<Option<u64>>{
    if state["requiredOriginalsPhase"]!="acquisition"||state["requiredOriginalsStep"]!=state["acquisitionCheckpoint"]["step"]{
        return Ok(None);
    }
    let Some(slice)=state.get("requiredAcquisitionSlice").filter(|v|!v.is_null())else{return Ok(None);};
    let start=if state["acquisitionCheckpoint"].is_null(){0}else{state["acquisitionCheckpoint"]["step"].as_u64().ok_or("E_INTEGRITY: captured sampler position")?};
    let steps=positive(slice,"steps")?;
    if slice["schema"]!="asterion.host-acquisition-slice/1"||slice["startStep"]!=start||
        slice["endStep"].as_u64()!=start.checked_add(steps){
        return Err("E_INTEGRITY: signed original-window acquisition prefix changed".into());
    }
    Ok(Some(steps))
}

pub(super) fn observation(slice:&AcquisitionSlice,result:&Value,before:[u64;3],b:&Budget<'_>)->Result<Value>{
    slice.verify_result(result)?;
    let now=counters(b);let mut used=[0u64;3];
    for index in 0..3{used[index]=now[index].checked_sub(before[index]).ok_or("E_INVARIANT: acquisition resource counters moved backwards")?;}
    let cp=&result["checkpoint"];
    Ok(json!({"schema":OBSERVATION,"startStep":slice.receipt()["startStep"],"endStep":cp["step"],
        "program":cp["program"],"recipe":cp["recipe"],"samples":cp["samples"],"sourceRevision":cp["sourceRevision"],
        "work":used[0],"readBytes":used[1],"outputBytes":used[2],"completedSteps":slice.steps()}))
}

/// Weighted cyclic sampling has a closed-form visit count. This binds the
/// persisted cursor to the actual numerical step, making coverage exact for
/// each immutable corpus occurrence without retaining the whole corpus.
pub(super) fn coverage(recipe:&Value,checkpoint:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Value>{
    let step=checkpoint["step"].as_u64().ok_or("E_INTEGRITY: actual numerical coverage step")?;
    let stages=recipe["stages"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_MODEL: coverage curriculum")?;
    let mut total=0u64;
    for stage in stages{b.branch()?;total=total.checked_add(positive(stage,"weight")?).ok_or("E_LIMIT: coverage schedule weight")?;}
    let cursors=checkpoint["cursors"].as_object().ok_or("E_INTEGRITY: complete committed sampling cursor roster")?;
    if cursors.len()!=stages.len()||counts.len()!=stages.len(){return Err("E_INTEGRITY: exact stage coverage roster".into());}
    let mut lower=0u64;let mut rows=Vec::new();let mut corpora=BTreeMap::<String,(u64,u64,u64)>::new();let mut names=BTreeSet::new();
    for stage in stages{
        b.branch()?;
        let name=operative::field(stage,"name")?;let corpus=operative::field(stage,"corpus")?;let weight=positive(stage,"weight")?;
        let visits=(step/total).checked_mul(weight).and_then(|n|n.checked_add((step%total).saturating_sub(lower).min(weight)))
            .ok_or("E_LIMIT: exact sampler visit count")?;
        if !names.insert(name)||cursors.get(name).and_then(Value::as_u64)!=Some(visits){return Err("E_INTEGRITY: committed cursor does not match the immutable weighted curriculum".into());}
        let count=*counts.get(name).filter(|n|**n>0).ok_or("E_INTEGRITY: admitted coverage corpus extent")?;
        rows.push(json!({"stage":name,"corpus":corpus,"availableOccurrences":count,"consumedOccurrences":visits,
            "distinctOccurrences":visits.min(count),"completePasses":visits/count,"nextOrdinal":visits%count}));
        let entry=corpora.entry(corpus.to_owned()).or_insert((count,0,0));
        if entry.0!=count{return Err("E_INTEGRITY: shared corpus stages disagree about their immutable extent".into());}
        entry.1=entry.1.checked_add(visits).ok_or("E_LIMIT: exact corpus occurrence coverage")?;
        entry.2=entry.2.max(visits.min(count));
        lower=lower.checked_add(weight).ok_or("E_LIMIT: coverage stage position")?;
    }
    let corpora=corpora.into_iter().map(|(name,(count,visits,distinct))|(name,json!({"availableOccurrences":count,
        "consumedOccurrences":visits,"distinctOccurrences":distinct}))).collect::<serde_json::Map<_,_>>();
    Ok(json!({"schema":"asterion.committed-corpus-coverage/1","step":step,"stages":rows,"corpora":corpora,
        "unit":"authenticated-corpus-occurrence","relatedSourceGroups":"retained-in-consumed-evidence-pages",
        "preparedButUnconsumedCounted":false,"independentQualityEstablished":false}))
}
