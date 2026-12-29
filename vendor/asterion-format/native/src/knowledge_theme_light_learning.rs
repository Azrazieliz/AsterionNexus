//! Independent display-illumination calibration for one existing authored
//! K03 image-plane relation. The generated result is a candidate observation,
//! never the teaching target. Actual separately reserved original regions
//! determine whether a measured attained ratio is preferable. No authored
//! ratio, atom, material, contact, physical scene or version is changed.
use super::{Budget,Result,Value,json,operative,hash,number};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
const SCHEMA:&str="asterion.k03-independent-light-calibration/1";
fn escape(v:&str)->String{v.replace('~',"~0").replace('/',"~1")}
fn interval(v:&Value)->Result<[f64;2]>{let row=v.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: authored ratio interval")?;let a=number(&row[0])?;let z=number(&row[1])?;
    if !(0.<=a&&a<=z&&z>0.){return Err("E_RANGE: authored illumination interval".into());}Ok([a,z])}
fn bounds(v:&Value)->Result<[f64;4]>{let r=v.as_array().filter(|r|r.len()==4).ok_or("E_SHAPE: exact image-plane support")?;
    let x=[number(&r[0])?,number(&r[1])?,number(&r[2])?,number(&r[3])?];if x.iter().any(|a|!(0. ..=1.).contains(a))||x[0]>=x[2]||x[1]>=x[3]{return Err("E_SHAPE: normalized image-plane support".into());}Ok(x)}
fn disjoint(a:[f64;4],z:[f64;4])->bool{a[2]<=z[0]||z[2]<=a[0]||a[3]<=z[1]||z[3]<=a[1]}
fn ratio(row:&Value,a:[f64;4],z:[f64;4])->Result<f64>{
    let w=row["width"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual raster width")?;
    let h=row["height"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual raster height")?;
    let image_box=|r:[f64;4]|[(r[0]*w as f64).floor(),(r[1]*h as f64).floor(),(r[2]*w as f64).ceil(),(r[3]*h as f64).ceil()];
    if row["coverage"]!="complete-original-region-pixels"||!disjoint(a,z)||!disjoint(image_box(a),image_box(z)){return Err("E_EVIDENCE: independently observed disjoint original pixel regions".into());}
    let mean=|part:&str,rect:[f64;4]|->Result<f64>{let r=&row[part];if bounds(&r["bounds"])?!=rect{return Err("E_EVIDENCE: actual reserved region bounds".into());}
        let x=(rect[2]*w as f64).ceil()as u64-(rect[0]*w as f64).floor()as u64;
        let y=(rect[3]*h as f64).ceil()as u64-(rect[1]*h as f64).floor()as u64;
        let total=x.checked_mul(y).ok_or("E_LIMIT: exact region support extent")?;
        if r["pixels"].as_u64()!=Some(total){return Err("E_EVIDENCE: incomplete region area".into());}
        let count=r["visible"].as_u64().filter(|v|*v>0&&*v<=total).ok_or("E_UNOBSERVED: no visible source support")?;
        let sum=r["lumaCodeSum"].as_u64().filter(|v|*v>0&&count.checked_mul(2550000).is_some_and(|max|*v<=max)).ok_or("E_NUMERIC: valid exact display code measurement")?;
        Ok(sum as f64/count as f64)};
    let value=mean("from",a)?/mean("to",z)?;if !value.is_finite()||value<=0.{return Err("E_NUMERIC: observed display ratio".into());}Ok(value)
}
fn err(x:f64,target:f64)->f64{libm::log(x/target).abs()}
pub(super) fn changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,b:&mut Budget<'_>)->Result<Value>{
    if profile!="K03"{return Err("E_SCOPE: K03 light calibration only".into());}
    if let Some(batch)=input["observations"].as_array(){
        let mut fields=BTreeSet::new();let mut result=Vec::new();for row in batch{
            b.branch()?;if row.get("observations").is_some()||["knowledgeNamespace","knowledgeRevision","receiptSha256","constructionClosure"].iter().any(|key|row[*key]!=input[*key]){
                return Err("E_SCOPE: same exact Theme and downstream observation batch".into());}
            for change in changes(profile,knowledge,row,evidence,b)?.as_array().ok_or("E_TYPE: light calibration changes")?{
                if !fields.insert(operative::field(change,"field")?.to_owned()){return Err("E_CONFLICT: duplicate editable calibration field".into());}
                result.push(change.clone());
            }
        }return Ok(json!(result));
    }
    let ns=operative::field(input,"knowledgeNamespace")?;let rev=operative::field(input,"knowledgeRevision")?;
    let receipt=hash(&input["receiptSha256"])?;let output=hash(&input["outputSha256"])?;
    let _=hash(&input["publicationProofSha256"])?;let _=hash(&input["constructionClosure"])?;
    let allowed=evidence.as_array().ok_or("E_EVIDENCE: exact observation roots")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    if !allowed.contains(receipt)||!allowed.contains(output){return Err("E_EVIDENCE: exact retained output and receipt") .into();}
    let field=operative::field(input,"field")?;let def=knowledge["editableFields"].get(field).ok_or("E_SCOPE: signed editable light calibration")?;
    let learn=&def["measurementLearning"];let policy=&learn["productionWitness"];
    if def["authority"]!=ns||learn["kind"]!="theme-relation"||learn["units"]!="display-luma-ratio"||policy["schema"]!=SCHEMA||
        policy["controlRole"]!="independent-held-out"||policy["application"]!="authored-image-plane-light-ratio"{return Err("E_SCOPE: owned Theme calibration policy".into());}
    let version=operative::field(policy,"version")?;let id=operative::field(policy,"relationId")?;
    if input["version"]!=version{return Err("E_SCOPE: exact selected Theme variant") .into();}
    let from=operative::field(policy,"from")?;let to=operative::field(policy,"to")?;
    let range=interval(&policy["authoredRange"])?;
    let pointer=format!("/versions/{}/composition/lightCalibration/{}",escape(version),escape(id));
    if def["pointer"]!=pointer{return Err("E_SCOPE: calibrated preference may not overwrite authored Theme data".into());}
    let composition=&knowledge["versions"][version]["composition"];
    let effect_id=id.strip_prefix("atom-effect-").ok_or("E_REFERENT: actual authored atom scene effect")?;
    let effect=&composition["sceneRealization"]["effects"][effect_id];
    if effect["kind"]!="light-ratio"||effect["from"]["regionId"]!=from||effect["to"]["regionId"]!=to||interval(&effect["ratio"])?!=range||
        effect["from"]["binding"]["scope"]!="image-plane"||effect["to"]["binding"]["scope"]!="image-plane"{
        return Err("E_SCOPE: calibration is not the exact signed authored disjoint plane relationship".into());}
    let current=knowledge.pointer(&pointer).ok_or("E_REFERENT: actual owned light calibration field")?;
    let history=current["measurements"].as_array().ok_or("E_TYPE: retained light calibration history")?;
    let margin=number(&policy["minimumLogImprovement"])?;let drift=number(&policy["maximumLogTransferDrift"])?;
    if margin<=0.||drift<0.{return Err("E_NUMERIC: signed independent calibration tolerance") .into();}
    let teaching=policy["teachingRoots"].as_array().ok_or("E_EVIDENCE: teaching original roster")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    if teaching.is_empty(){return Err("E_EVIDENCE: actual independent teaching roster".into());}
    let mut controls=BTreeMap::new();for row in policy["controls"].as_array().ok_or("E_TYPE: signed independent references")?{
        let sha=hash(&row["sha256"])?;if sha==output||teaching.contains(sha)||!allowed.contains(sha)||controls.insert(sha,row).is_some(){return Err("E_EVIDENCE: disjoint independent reference originals".into());}
    }
    if controls.len()<2{return Err("E_EVIDENCE: more than one independent held-out work".into());}
    let registered=&input["registration"];let source=&registered["source"];
    if registered["schema"]!="asterion.artwork-theme-relative-light-field/1"||registered["state"]!="registered"||
        source["profile"]!="K03"||source["namespace"]!=ns||source["revision"]!=rev||source["version"]!=version||
        registered["simultaneousDifferenceConstraints"]!=true||registered["actualDisplayRatiosObserved"]!=true||registered["rawSourcePixelsPasted"]!=false||
        registered["physicalRadianceEstablished"]!=false||registered["artisticAcceptance"]!="unreviewed"||registered["changedProjectionPixels"].as_u64().is_none_or(|v|v==0)||
        input["phaseNoObservedRegression"]!=true{return Err("E_EVIDENCE: actual nonregressing selected downstream light registration") .into();}
    let rows=registered["relations"].as_array().ok_or("E_EVIDENCE: actual registered relation observations")?;
    for row in rows{if number(&row["afterResidual"])? > number(&row["beforeResidual"])?+1e-12{return Err("E_EVIDENCE: authored light relation regressed".into());}}
    let mut matches=rows.iter().filter(|row|row["id"]==id);let actual=matches.next().ok_or("E_UNOBSERVED: selected authored light relation not actually registered")?;
    if matches.next().is_some()||actual["from"]!=from||actual["to"]!=to||interval(&actual["authoredRange"])?!=range{return Err("E_EVIDENCE: exact relation endpoints and authored ratio".into());}
    let before=number(&actual["beforeRatio"])?;let after=number(&actual["afterRatio"])?;
    if before<=0.||after<=0.||after<range[0]||after>range[1]{return Ok(json!([]));}
    let previous_errors=input["phaseBeforeErrors"].as_object().ok_or("E_EVIDENCE: selected parent scene observations")?;
    let next_errors=input["phaseAfterErrors"].as_object().ok_or("E_EVIDENCE: selected successor scene observations")?;
    let final_errors=input["finalErrors"].as_object().ok_or("E_EVIDENCE: retained final scene observations")?;
    let filter=|key:&str|key.starts_with("relation/theme/")||key.starts_with("shape/theme/");
    let previous_keys=previous_errors.keys().filter(|key|filter(key)).collect::<BTreeSet<_>>();
    let next_keys=next_errors.keys().filter(|key|filter(key)).collect::<BTreeSet<_>>();
    let final_keys=final_errors.keys().filter(|key|filter(key)).collect::<BTreeSet<_>>();
    if previous_keys.is_empty()||previous_keys!=next_keys||next_keys!=final_keys{return Err("E_EVIDENCE: changed authored observation frontier".into());}
    for key in previous_keys{let parent=number(previous_errors.get(key).ok_or("E_EVIDENCE: parent observation")?)?;let next=number(next_errors.get(key).ok_or("E_EVIDENCE: successor observation")?)?;
        let final_value=number(final_errors.get(key).ok_or("E_EVIDENCE: final observation")?)?;if next>parent+1e-12||final_value>next+1e-12{return Ok(json!([]));}}
    let wire=operative::field(input,"projectionWire")?;b.charge(wire.len()as u64,0)?;
    if format!("{:x}",Sha256::digest(wire.as_bytes()))!=hash(&source["projectionSha256"])?{return Err("E_EVIDENCE: exact produced authored projection") .into();}
    let projection:Value=serde_json::from_str(wire)?;
    if projection["schema"]!="asterion.theme-raster-observation/1"{return Err("E_TYPE: exact Theme observation declaration".into());}
    let mut matching=projection["relations"].as_array().ok_or("E_TYPE: actual projected relations")?.iter().filter(|row|row["id"]==id);
    let projected=matching.next().ok_or("E_REFERENT: exact projected illumination relation")?;
    if matching.next().is_some()||projected["kind"]!="light-ratio"||projected["from"]!=from||projected["to"]!=to||interval(&projected["ratio"])?!=range{return Err("E_EVIDENCE: actual solved projection changed authored relation".into());}
    let region=|id:&str|->Result<[f64;4]>{let mut matching=projection["regions"].as_array().ok_or("E_SHAPE: actual projected region roster")?.iter().filter(|row|row["id"]==id);
        let r=matching.next().ok_or("E_REFERENT: actual region projection")?;if matching.next().is_some()||r["scope"]!="image-plane"{return Err("E_EVIDENCE: independent image-plane region support") .into();}bounds(&r["bounds"])};
    let actual_source=&input["outputObservation"];if actual_source["sha256"]!=output{return Err("E_EVIDENCE: exact independently opened final output") .into();}
    let candidate=ratio(actual_source,region(from)?,region(to)?)?;
    if candidate<range[0]||candidate>range[1]||err(candidate,after)>drift{return Ok(json!([]));}
    let prior=projected["learnedPreferredRatio"].as_f64().filter(|v|*v>0.&&*v>=range[0]&&*v<=range[1]&&current["estimate"]["preferredRatio"].as_f64()==Some(*v)).unwrap_or(before);
    let mut seen=BTreeSet::new();let mut comparisons=Vec::new();let mut improves=false;
    for obs in input["controlObservations"].as_array().ok_or("E_EVIDENCE: exact independent source observations")?{
        b.branch()?;let sha=hash(&obs["sha256"])?;let declared=controls.get(sha).ok_or("E_SCOPE: not a reserved reference")?;
        if !seen.insert(sha){return Err("E_EVIDENCE: duplicate independent references".into());}
        let reference=ratio(obs,bounds(&declared["fromBounds"])?,bounds(&declared["toBounds"])?)?;
        if reference<range[0]||reference>range[1]{return Ok(json!([]));}
        let old=err(prior,reference);let new=err(candidate,reference);
        if new>old+1e-12||err(after,reference)>err(before,reference)+1e-12{return Ok(json!([]));}
        improves|=old-new>=margin;
        comparisons.push(json!({"sha256":sha,"referenceRatio":reference,"priorResidual":old,"measuredResidual":new,"registeredBeforeResidual":err(before,reference),"registeredAfterResidual":err(after,reference)}));
    }
    if seen.len()!=controls.len()||!improves{return Ok(json!([]));}
    let policy_digest=operative::digest("k03-independent-light-calibration-policy/1",policy)?;
    let observation=operative::digest("k03-independent-light-calibration-observation/1",&json!([ns,version,id,policy_digest,output,comparisons]))?;
    if history.iter().any(|row|row["id"]==observation){return Ok(json!([]));}
    let mut replacement=current.clone();let mut retained=history.clone();retained.push(json!({"id":observation,"outputSha256":output,"receiptSha256":receipt,"publicationProofSha256":input["publicationProofSha256"],
        "constructionClosure":input["constructionClosure"],"sourceRevision":rev,"policyDigest":policy_digest,"observedRatio":candidate,"registeredBeforeRatio":before,"registeredAfterRatio":after,"controls":comparisons,"qualityAccepted":false}));
    replacement["measurements"]=json!(retained);
    replacement["estimate"]=json!({"schema":SCHEMA,"comparisonPolicy":"independent-display-ratio-nonregression/1","relationId":id,"from":from,"to":to,"authoredRange":range,
        "preferredRatio":candidate,"priorRatio":prior,"policyDigest":policy_digest,"sourceWorks":seen.len(),"observedIndependentNonRegression":true,"qualityAccepted":false});
    Ok(json!([{"field":field,"expected":current,"replacement":replacement}]))
}

#[cfg(test)]
mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn scenario()->(Value,Value,Value){
        let output="1".repeat(64);let first="2".repeat(64);let second="3".repeat(64);let receipt="4".repeat(64);
        let a=json!([0.,0.,0.5,1.]);let z=json!([0.5,0.,1.,1.]);let id="atom-effect-illumination";
        let pair=|sha:&str,num:u64,den:u64|json!({"sha256":sha,"width":4,"height":2,"coverage":"complete-original-region-pixels",
            "from":{"bounds":a,"pixels":4,"visible":4,"lumaCodeSum":num},"to":{"bounds":z,"pixels":4,"visible":4,"lumaCodeSum":den}});
        let region=|name:&str,bounds:&Value|json!({"id":name,"scope":"image-plane","bounds":bounds});
        let relation=json!({"id":id,"kind":"light-ratio","from":"lit","to":"reflected","ratio":[1.,3.]});
        let projection=json!({"schema":"asterion.theme-raster-observation/1","regions":[region("lit",&a),region("reflected",&z)],"relations":[relation]});
        let wire=serde_json::to_string(&projection).unwrap();let projection_sha=format!("{:x}",Sha256::digest(wire.as_bytes()));
        let k=json!({"versions":{"default":{"composition":{"sceneRealization":{"effects":{"illumination":{"kind":"light-ratio","ratio":[1.,3.],
            "from":{"regionId":"lit","binding":{"scope":"image-plane"}},"to":{"regionId":"reflected","binding":{"scope":"image-plane"}}}}},
            "lightCalibration":{(id):{"estimate":null,"measurements":[]}}}}},"editableFields":{"light":{"authority":"owner","pointer":format!("/versions/default/composition/lightCalibration/{id}"),
            "measurementLearning":{"kind":"theme-relation","units":"display-luma-ratio","productionWitness":{"schema":SCHEMA,"controlRole":"independent-held-out","application":"authored-image-plane-light-ratio",
                "version":"default","relationId":id,"from":"lit","to":"reflected","authoredRange":[1.,3.],"minimumLogImprovement":0.01,"maximumLogTransferDrift":0.2,"teachingRoots":["5".repeat(64)],
                "controls":[{"sha256":first,"fromBounds":a,"toBounds":z},{"sha256":second,"fromBounds":a,"toBounds":z}]}}}}});
        let input=json!({"schema":SCHEMA,"field":"light","knowledgeNamespace":"owner","knowledgeRevision":"current","version":"default","outputSha256":output,"receiptSha256":receipt,
            "publicationProofSha256":"6".repeat(64),"constructionClosure":"7".repeat(64),"projectionWire":wire,
            "registration":{"schema":"asterion.artwork-theme-relative-light-field/1","state":"registered","source":{"profile":"K03","namespace":"owner","revision":"current","version":"default","projectionSha256":projection_sha},
                "simultaneousDifferenceConstraints":true,"actualDisplayRatiosObserved":true,"rawSourcePixelsPasted":false,"physicalRadianceEstablished":false,"artisticAcceptance":"unreviewed","changedProjectionPixels":4,
                "relations":[{"id":id,"from":"lit","to":"reflected","authoredRange":[1.,3.],"beforeRatio":0.8,"afterRatio":2.,"beforeResidual":0.2,"afterResidual":0.}]},
            "phaseNoObservedRegression":true,"phaseBeforeErrors":{"relation/theme/light":0.2,"relation/theme/contact":0.},"phaseAfterErrors":{"relation/theme/light":0.,"relation/theme/contact":0.},"finalErrors":{"relation/theme/light":0.,"relation/theme/contact":0.},
            "outputObservation":pair(&output,4000000,2000000),"controlObservations":[pair(&first,4400000,2000000),pair(&second,5000000,2000000)]});
        (k,input,json!([output,first,second,receipt]))
    }
    #[test]fn a_real_attained_ratio_must_improve_independent_sources_without_touching_authored_interval(){
        let(k,mut input,e)=scenario();let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let result=changes("K03",&k,&input,&e,&mut b).unwrap();assert_eq!(result[0]["field"],"light");
        assert_eq!(result[0]["replacement"]["estimate"]["preferredRatio"],2.0);
        assert_eq!(result[0]["replacement"]["estimate"]["authoredRange"],json!([1.,3.]));
        let mut next=k.clone();next["versions"]["default"]["composition"]["lightCalibration"]["atom-effect-illumination"]=result[0]["replacement"].clone();
        assert_eq!(changes("K03",&next,&input,&e,&mut b).unwrap(),json!([]));
        input["phaseAfterErrors"]["relation/theme/contact"]=json!(0.01);assert_eq!(changes("K03",&k,&input,&e,&mut b).unwrap(),json!([]));
        input["phaseAfterErrors"]["relation/theme/contact"]=json!(0.);input["controlObservations"][0]["from"]["lumaCodeSum"]=json!(2000000);
        assert_eq!(changes("K03",&k,&input,&e,&mut b).unwrap(),json!([]));
    }
}
