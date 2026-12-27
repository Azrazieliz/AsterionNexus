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
            if let Some(local)=result.get("artworkLocalizedReconstruction"){b.reserve(crate::native_program::value_bytes(local,b.max_bytes,0)?)?;observed["artworkLocalizedReconstruction"]=local.clone();}
            self.steps.push(observed);
        }
        Ok(())
    }
    /// Numerical work and wall duration of the committed optimizer call.
    /// Original preparation/I/O outside this call is not attributed here;
    /// costs guide opportunity ordering, not a held-out quality claim.
    pub(super) fn cost(&mut self,step:u64,work:u64,elapsed:u64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let Some(row)=self.steps.last_mut().filter(|row|row["step"]==step)else{return Ok(())};
        if b.max_work.saturating_sub(b.work)<1||b.max_bytes.saturating_sub(b.live_bytes)<128{return Ok(());}
        b.charge(1,c)?;b.reserve(128)?;
        row["numericalWorkUnits"]=json!(work);row["numericalElapsedNanoseconds"]=json!(elapsed);Ok(())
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
/// Compare only the same actual prepared view, objective and original
/// evidence. Different original/augmentation losses cannot establish progress
/// or stagnation. The deterministic diagnostic cohort is sized by this
/// invocation's metadata grant; it never limits eligible training sources.
const MATCHED_SCHEMA:&str="asterion.matched-teaching-cadence/1";
pub(crate) fn merge_matched(previous:&Value,stages:&Value,steps:&Value,course:&str,b:&mut operative::Budget<'_>)->Result<Value>{
    merge_matched_mode(previous,stages,steps,course,false,b)
}
pub(crate) fn merge_matched_mode(previous:&Value,stages:&Value,steps:&Value,course:&str,growth:bool,b:&mut operative::Budget<'_>)->Result<Value>{
    if steps["schema"]!="asterion.native-teaching-step-observations/1"||steps["independentQualityVerified"]!=false||
        stages["schema"]!="asterion.native-teaching-observations/1"{return Err("E_INTEGRITY: exact matched teaching observations".into());}
    let capacity=matched_capacity(b);
    let mut cohort=matched_roster(previous,capacity,b)?;
    let stage_roster=stages["stages"].as_object().ok_or("E_TYPE: actual matched teaching stage roster")?;
    for row in steps["steps"].as_array().ok_or("E_TYPE: actual matched teaching steps")?{
        b.branch()?;let name=operative::field(row,"stage")?;
        let graph=stage_roster.get(name).filter(|r|r["mixedObjective"]==false&&r["objective"]==row["objective"]);
        let Some(graph)=graph else{continue};let graph=operative::field(graph,"graph")?;
        let Some(view)=row["preparedViewDigest"].as_str().filter(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))else{continue};
        let loss=row["loss"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: matched actual teaching loss")?;
        let step=row["step"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: matched optimizer step")?;
        if capacity==0{continue;}
        let identity=operative::digest_metered("native-matched-teaching-view/1",&json!({"stage":name,"graph":graph,"objective":row["objective"],"view":view,"originals":row["evidence"]}),&mut |n|b.charge(n,0))?;
        // A future optional growth experiment must distinguish actual
        // distinct original sets and distinct teaching courses. The original
        // exact view identity and legacy diagnostic remain unchanged.
        let originals=if growth{
            let source=row["evidence"].as_array().ok_or("E_EVIDENCE: matched original set")?.iter().map(|v|v.as_str().ok_or("E_EVIDENCE: matched original identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
            Some(operative::digest_metered("native-matched-teaching-original-set/1",&json!(source),&mut |n|b.charge(n,0))?)
        }else{None};
        if let Some(prior)=cohort.get_mut(&identity){
            // Duplicate delivery of a committed slice cannot fabricate an
            // additional paired observation. A signed course advances steps.
            if prior["lastCourse"]==course&&prior["lastStep"].as_u64().is_some_and(|v|v>=step){continue;}
            if let Some(originals)=originals{
                if prior.get("growthFirstCourse").is_none(){prior["growthFirstCourse"]=json!(course);prior["growthFirstLoss"]=json!(loss);}
                prior["growthOriginalSet"]=json!(originals);
            }
            prior["lastLoss"]=json!(loss);prior["lastStep"]=json!(step);prior["lastCourse"]=json!(course);
            prior["observations"]=json!(prior["observations"].as_u64().ok_or("E_TYPE: prior matched count")?.checked_add(1).ok_or("E_LIMIT: matched observations")?);
        }else{
            if cohort.len()==capacity{let last=cohort.keys().next_back().cloned().ok_or("E_INVARIANT: retained diagnostic roster")?;if last<identity{continue;}cohort.remove(&last);}
            let mut matched=json!({"graph":graph,"firstLoss":loss,"lastLoss":loss,"lastStep":step,"lastCourse":course,"observations":1});
            if let Some(originals)=originals{matched["growthFirstCourse"]=json!(course);matched["growthFirstLoss"]=json!(loss);matched["growthOriginalSet"]=json!(originals);}
            cohort.insert(identity,matched);
        }
    }
    Ok(matched_record(cohort))
}
fn matched_capacity(b:&operative::Budget<'_>)->usize{
    // This is a diagnostic metadata lease, not a limit on training.
    let room=b.limits.memory_bytes.min(b.limits.output_bytes)/8192;
    usize::try_from(room.min(b.limits.work.saturating_sub(b.work)/4096).min(b.limits.branches.saturating_sub(b.branches)/8)).unwrap_or(usize::MAX)
}
fn matched_roster(previous:&Value,capacity:usize,b:&mut operative::Budget<'_>)->Result<serde_json::Map<String,Value>>{
    if previous["schema"]!=MATCHED_SCHEMA{return Ok(serde_json::Map::new());}
    let mut rows=serde_json::Map::new();
    for (key,row) in previous["views"].as_object().ok_or("E_TYPE: retained matched teaching cohort")?.iter().take(capacity){b.branch()?;rows.insert(key.clone(),row.clone());}Ok(rows)
}
fn matched_record(cohort:serde_json::Map<String,Value>)->Value{json!({"schema":MATCHED_SCHEMA,"views":cohort,"independentQualityVerified":false,"selection":"deterministic-resource-sized-exact-view-cohort"})}
/// A verified predecessor supplies its actual evidence under the new grant.
pub(crate) fn inherit_matched(previous:&Value,b:&mut operative::Budget<'_>)->Result<Value>{Ok(matched_record(matched_roster(previous,matched_capacity(b),b)?))}
/// Signed same-view changes are diagnostic training evidence only. Two or
/// more genuinely distinct matched views avoid choosing a new large branch
/// solely because one repeated training sample fluctuated.
pub(crate) fn matched_difficulty(cadence:&Value,roles:&BTreeSet<&str>)->Option<f64>{
    if cadence["schema"]!=MATCHED_SCHEMA||cadence["independentQualityVerified"]!=false{return None;}
    let mut sum=0.0;let mut count=0u64;
    for row in cadence["views"].as_object()?.values(){
        if row["observations"].as_u64().unwrap_or(0)<2||!row["graph"].as_str().is_some_and(|g|roles.contains(g)){continue;}
        let (Some(a),Some(z))=(row["firstLoss"].as_f64(),row["lastLoss"].as_f64())else{continue};
        if !a.is_finite()||!z.is_finite(){continue;}
        let scale=a.abs().max(z.abs()).max(1e-12);let (a,z)=(a/scale,z/scale);
        sum+=(z-a)/(z.abs()+a.abs()+1e-12);count+=1;
    }
    (count>=2).then(||sum/count as f64)
}
/// An optional small new specialist is an experiment, not a reward for
/// allocated bytes. Require measured non-improvement on distinct exact
/// original sets across different committed courses. Zero loss, improving
/// views, unmeasured routes and duplicate crops alone cannot trigger growth.
/// This diagnostic never establishes independent production deficiency.
pub(crate) fn growth_opportunity(cadence:&Value,roles:&BTreeSet<&str>)->Option<(usize,f64)>{
    if cadence["schema"]!=MATCHED_SCHEMA||cadence["independentQualityVerified"]!=false{return None;}
    let mut cases=BTreeMap::<&str,f64>::new();
    for row in cadence["views"].as_object()?.values(){
        if !row["graph"].as_str().is_some_and(|g|roles.contains(g))||row["growthFirstCourse"]==row["lastCourse"]{continue;}
        let (Some(before),Some(after),Some(source))=(row["growthFirstLoss"].as_f64(),row["lastLoss"].as_f64(),row["growthOriginalSet"].as_str())else{continue};
        if !before.is_finite()||!after.is_finite()||before<0.0||after<0.0||source.len()!=64{continue;}
        let score=if before==0.0{-1.0}else{let ratio=(after/before).min(1e100);(ratio-1.0)/(ratio+1.0)};
        cases.entry(source).and_modify(|v|*v=v.min(score)).or_insert(score);
    }
    cases.retain(|_,score|*score>=0.0);
    (cases.len()>=2).then(||(cases.len(),cases.values().sum::<f64>()/cases.len() as f64))
}
use std::collections::BTreeSet;

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn optional_growth_requires_distinct_originals_and_nonimprovement_across_courses(){
        let row=|source:char,before:f64,after:f64,first:&str,last:&str|json!({"graph":"codec","growthOriginalSet":source.to_string().repeat(64),"growthFirstLoss":before,"lastLoss":after,"growthFirstCourse":first,"lastCourse":last});
        let mut views=serde_json::Map::new();let roles=BTreeSet::from(["codec"]);
        views.insert("a".into(),row('a',2.,2.,"first","second"));
        views.insert("duplicate".into(),row('a',3.,4.,"first","second"));
        assert!(growth_opportunity(&matched_record(views.clone()),&roles).is_none());
        views.insert("b".into(),row('b',7.,7.,"first","first"));assert!(growth_opportunity(&matched_record(views.clone()),&roles).is_none());
        views.insert("b".into(),row('b',7.,7.,"first","second"));assert_eq!(growth_opportunity(&matched_record(views.clone()),&roles).unwrap().0,2);
        views.insert("b-improving".into(),row('b',7.,3.,"first","second"));assert!(growth_opportunity(&matched_record(views.clone()),&roles).is_none());
        views.insert("b-improving".into(),row('b',0.,0.,"first","second"));assert!(growth_opportunity(&matched_record(views),&roles).is_none());
    }
    #[test]fn matched_difficulty_never_confuses_unfamiliar_or_revised_view_with_progress()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=operative::Budget::new(operative::Limits::default(),&cancel);
        let stages=json!({"schema":"asterion.native-teaching-observations/1","stages":{"s":{"graph":"codec","objective":"a","mixedObjective":false}}});
        let row=|step:u64,view:char,evidence:&str,loss:f64|json!({"step":step,"stage":"s","objective":"a","evidence":[evidence],"preparedViewDigest":view.to_string().repeat(64),"loss":loss});
        let batch=|steps:Vec<Value>|json!({"schema":"asterion.native-teaching-step-observations/1","independentQualityVerified":false,"steps":steps});
        let roles=BTreeSet::from(["codec"]);
        let first=merge_matched(&Value::Null,&stages,&batch(vec![row(1,'a',"original-a",10.0),row(2,'b',"original-b",20.0)]),"course-a",&mut b)?;
        let unrelated=merge_matched(&first,&stages,&batch(vec![row(3,'a',"different-source",0.1),row(4,'c',"original-b",0.1)]),"course-a",&mut b)?;
        assert_eq!(matched_difficulty(&unrelated,&roles),None);
        let resumed=inherit_matched(&unrelated,&mut b)?;
        let second=merge_matched(&resumed,&stages,&batch(vec![row(1,'a',"original-a",5.0),row(2,'b',"original-b",10.0)]),"course-b",&mut b)?;
        assert!((matched_difficulty(&second,&roles).unwrap()+1.0/3.0).abs()<1e-10);
        let repeated=merge_matched(&second,&stages,&batch(vec![row(1,'a',"original-a",0.0),row(2,'b',"original-b",0.0)]),"course-b",&mut b)?;
        assert_eq!(matched_difficulty(&second,&roles),matched_difficulty(&repeated,&roles));
        assert!(matched_difficulty(&second,&BTreeSet::from(["other"])).is_none());Ok(())
    }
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
