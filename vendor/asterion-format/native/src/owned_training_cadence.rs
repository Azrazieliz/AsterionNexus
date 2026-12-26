//! Compact actual teaching observations. A training loss is not independent
//! quality, and different domains do not share comparable raw loss units.
//! Keep exact per-objective observations to guide later selective acquisition
//! without treating a numerical update as acquired professional competence.
use crate::{owned_inference::Budget,operative,Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

struct Stage{graph:String,objective:String,observed:u64,updates:u64,first:f64,last:f64,mean:f64,best:f64,mixed:bool}
#[derive(Default)]
pub(super) struct SliceCadence{stages:BTreeMap<String,Stage>,steps:Vec<Value>}
impl SliceCadence{
    pub(super) fn observe(&mut self,stage:&Value,result:&Value,updated:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let name=operative::field(stage,"name")?;let graph=operative::field(stage,"graph")?;
        let objective=operative::field(result,"objective")?;
        let loss=result["loss"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: actual teaching loss observation")?;
        b.charge(1,c)?;
        if !self.stages.contains_key(name){b.reserve(512+name.len()as u64+graph.len()as u64+objective.len()as u64)?;}
        let row=self.stages.entry(name.to_owned()).or_insert_with(||Stage{graph:graph.to_owned(),objective:objective.to_owned(),
            observed:0,updates:0,first:loss,last:loss,mean:loss,best:loss,mixed:false});
        if row.graph!=graph||row.objective!=objective{row.mixed=true;}
        row.observed=row.observed.checked_add(1).ok_or("E_LIMIT: actual teaching observations")?;
        if updated&&!result["optimizerSkipped"].as_bool().unwrap_or(false){
            row.updates=row.updates.checked_add(1).ok_or("E_LIMIT: actual teaching optimizer steps")?;
            if row.updates==1{row.first=loss;row.mean=loss;row.best=loss;}
            else{let mean=row.mean+(loss-row.mean)/row.updates as f64;
                if mean.is_finite(){row.mean=mean;}else{row.mixed=true;}
                row.best=row.best.min(loss);}
            row.last=loss;
            // Each committed optimizer step is an actual source observation.
            // Retaining only the last step of a resource-admitted slice
            // otherwise silently drops different originals and objectives.
            let step=result["step"].as_u64().filter(|n|*n>0).ok_or("E_INTEGRITY: teaching step ordinal")?;
            if self.steps.last().is_some_and(|last|last["step"].as_u64().is_none_or(|v|v>=step)){
                return Err("E_INTEGRITY: unordered actual teaching steps".into());
            }
            let evidence=result["evidence"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual teaching originals")?;
            let cost=evidence.iter().try_fold(1024u64,|sum,value|sum.checked_add(value.as_str().ok_or("E_EVIDENCE: teaching original identity")?.len()as u64+128).ok_or("E_LIMIT: teaching evidence receipt"))?;
            b.reserve(cost)?;b.charge(evidence.len()as u64,c)?;
            let mut observed=json!({"step":step,"stage":name,"loss":loss,"objective":objective,"evidence":evidence});
            if let Some(view)=result.get("preparedViewDigest"){observed["preparedViewDigest"]=view.clone();}
            self.steps.push(observed);
        }
        Ok(())
    }
    pub(super) fn evidence_receipt(&self)->Value{
        json!({"schema":"asterion.native-teaching-step-observations/1","steps":self.steps,"independentQualityVerified":false})
    }
    pub(super) fn receipt(&self)->Value{
        let rows=self.stages.iter().map(|(name,s)|(name.clone(),json!({
            "graph":s.graph,"objective":s.objective,"observations":s.observed,"optimizerSteps":s.updates,
            "firstLoss":s.first,"lastLoss":s.last,"meanLoss":s.mean,"lowestLoss":s.best,
            "mixedObjective":s.mixed}))).collect::<serde_json::Map<_,_>>();
        json!({"schema":"asterion.native-teaching-observations/1","stages":rows,"independentQualityVerified":false})
    }
}
/// A signed ordinary corpus checkpoint can retain these compact sufficient
/// statistics across numerical slices. Never mix distinct objective identities.
pub(crate) fn merge(previous:&Value,slice:&Value,b:&mut operative::Budget<'_>)->Result<Value>{
    if slice["schema"]!="asterion.native-teaching-observations/1"||slice["independentQualityVerified"]!=false{
        return Err("E_INTEGRITY: exact native teaching slice observation".into());
    }
    let mut result=previous["stages"].as_object().cloned().unwrap_or_default();
    for(name,actual)in slice["stages"].as_object().ok_or("E_TYPE: actual teaching stages")?{
        b.branch()?;let observed=actual["observations"].as_u64().ok_or("E_TYPE: teaching observation count")?;
        let updates=actual["optimizerSteps"].as_u64().filter(|n|*n<=observed).ok_or("E_TYPE: actual optimizer observation count")?;
        // Pure forward checks must never look like optimization progress.
        if updates==0{continue;}
        let graph=operative::field(actual,"graph")?;let objective=operative::field(actual,"objective")?;
        let first=actual["firstLoss"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: initial observed loss")?;
        let last=actual["lastLoss"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: recent observed loss")?;
        let recent=actual["meanLoss"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: mean observed loss")?;
        let mut row=json!({"graph":graph,"objective":objective,"optimizerSteps":updates,"firstLoss":first,
            "recentLoss":recent,"lastLoss":last,"mixedObjective":actual["mixedObjective"],"sourceSliceCount":1});
        if let Some(old)=result.get(name).filter(|row|row["graph"]==graph&&row["objective"]==objective){
            row["optimizerSteps"]=json!(old["optimizerSteps"].as_u64().unwrap_or(0).checked_add(updates).ok_or("E_LIMIT: cumulative teaching updates")?);
            row["sourceSliceCount"]=json!(old["sourceSliceCount"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: teaching slice count")?);
            row["firstLoss"]=old["firstLoss"].clone();
            row["mixedObjective"]=json!(old["mixedObjective"]==true||actual["mixedObjective"]==true);
        }
        result.insert(name.clone(),row);
    }
    Ok(json!({"schema":"asterion.cumulative-teaching-cadence/1","stages":result,"independentQualityVerified":false}))
}
/// Bounded, dimensionless difficulty of the same actually taught role.
/// It reflects a sampled learning trajectory, not held-out generalization.
/// Missing/mixed or one-off evidence cannot steer future specialist growth.
pub(crate) fn difficulty(cadence:&Value,roles:&BTreeSet<&str>)->Option<f64>{
    if cadence["schema"]!="asterion.cumulative-teaching-cadence/1"||cadence["independentQualityVerified"]!=false{return None}
    let mut sum=0.0;let mut count=0u64;
    for row in cadence["stages"].as_object()?.values(){
        if row["mixedObjective"]==true||row["optimizerSteps"].as_u64().unwrap_or(0)<2||
            !row["graph"].as_str().is_some_and(|name|roles.contains(name)){continue}
        let (Some(a),Some(z))=(row["firstLoss"].as_f64(),row["recentLoss"].as_f64())else{continue};
        if !a.is_finite()||!z.is_finite(){continue;}
        let scale=a.abs().max(z.abs()).max(1e-12);
        let (a,z)=(a/scale,z/scale);
        let score=(z-a)/(z.abs()+a.abs()+1e-12);
        sum+=score;count+=1;
    }
    (count>0).then(||sum/count as f64)
}
use std::collections::BTreeSet;

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn retains_all_updated_originals_in_actual_slice_order()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let stage=json!({"name":"step-a","graph":"codec"});
        let mut slice=SliceCadence::default();
        for (step,root,updated) in [(2,"original-a",true),(3,"original-b",false),(4,"original-c",true)]{
            let value=json!({"step":step,"objective":"objective-a","loss":0.5,"evidence":[root],"preparedViewDigest":format!("view-{step}")});
            slice.observe(&stage,&value,updated,&mut b,&cancel)?;
        }
        let receipt=slice.evidence_receipt();
        assert_eq!(receipt["steps"].as_array().unwrap().len(),2);
        assert_eq!(receipt["steps"][0]["evidence"][0],"original-a");
        assert_eq!(receipt["steps"][1]["evidence"][0],"original-c");
        assert_eq!(receipt["steps"][1]["preparedViewDigest"],"view-4");
        assert_eq!(slice.receipt()["stages"]["step-a"]["observations"],3);
        assert_eq!(slice.receipt()["stages"]["step-a"]["optimizerSteps"],2);
        Ok(())
    }
}
