//! An ordinary generated image is not its own independent teaching label.
//! For an explicitly enrolled K04 field recompute one original-coordinate
//! contour measurement from full native output/control raster surveys. The
//! control is independently reserved by the signed field owner, must not
//! share teaching roots or decoded coverage, and never supplies a value to
//! the learning history. Only the measured output can become evidence of
//! that particular field after agreement with the separate control.
use super::{Budget,Result,Value,json,operative,hash};
use std::collections::BTreeSet;

const SCHEMA:&str="asterion.k04-production-raster-witness/1";
const METRIC:&str="cell-luma-gradient-energy";
const UNIT:&str="normalized-luma-code-gradient-energy";

fn measurement(survey:&Value,root:&str,b:&mut Budget<'_>)->Result<([u64;2],Vec<f64>)>{
    if survey["schema"]!="asterion.raster-survey/1"||survey["sha256"]!=root{return Err("E_EVIDENCE: exact complete source raster survey".into());}
    let _:crate::neutral::Digest=operative::field(survey,"coverageDigest")?.parse()?;
    let width=survey["width"].as_u64().filter(|n|*n>=4).ok_or("E_SHAPE: witnessed raster width")?;
    let height=survey["height"].as_u64().filter(|n|*n>=4).ok_or("E_SHAPE: witnessed raster height")?;
    let edge=survey["edge"].as_u64().filter(|n|*n>0).ok_or("E_SHAPE: witnessed raster partition")?;
    if width.checked_mul(height)!=survey["covered"].as_u64()||
        width.div_ceil(edge).checked_mul(height.div_ceil(edge))!=survey["windows"].as_u64(){
        return Err("E_EVIDENCE: incomplete witnessed original pixels".into());
    }
    let rows=survey["cells"].as_array().filter(|v|v.len()==16).ok_or("E_SHAPE: complete witnessed raster cells")?;
    let mut values=Vec::with_capacity(rows.len());
    for cell in rows{
        b.charge(32,0)?;
        let cell=cell.as_array().filter(|r|r.len()==14).ok_or("E_SHAPE: native raster cell measurements")?;
        if cell[0].as_f64().is_none_or(|v|!(0. ..=1.).contains(&v)||v==0.){return Err("E_EVIDENCE: raster cell has no observed visible support".into());}
        let mut sum=0.;
        for value in &cell[10..14]{sum+=value.as_f64().filter(|v|(0. ..=2.).contains(v)).ok_or("E_NUMERIC: contour gradient energy")?;}
        if sum>2.+1e-12{return Err("E_NUMERIC: native contour gradient domain".into());}
        values.push(sum.min(2.));
    }
    Ok(([width,height],values))
}

fn binding_matches(value:&Value,namespace:&str,revision:&str,sha:&str,depth:u32,b:&mut Budget<'_>)->Result<bool>{
    b.branch()?;
    if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: witness Knowledge binding nesting".into());}
    match value{
        Value::Object(rows)=>{
            if value["profile"]=="K04"&&value["namespace"]==namespace&&value["revision"]==revision&&
                (value["sha256"]==sha||value["sha"]==sha){return Ok(true);}
            for item in rows.values(){if binding_matches(item,namespace,revision,sha,depth+1,b)?{return Ok(true);}}
        },
        Value::Array(rows)=>for item in rows{if binding_matches(item,namespace,revision,sha,depth+1,b)?{return Ok(true);}},
        _=>{},
    }
    Ok(false)
}
fn selected(receipt:&Value,namespace:&str,revision:&str,sha:&str,b:&mut Budget<'_>)->Result<bool>{
    let native=&receipt["nativeResult"];
    for name in ["knowledge","artworkKnowledgeEvidence","rules","knowledgeEvidence","knowledgePins","knowledgeSelections"]{
        if binding_matches(&native[name],namespace,revision,sha,0,b)?{return Ok(true);}
    }
    for studio in ["geometryStudio","animationStudio","soundStudio","voiceStudio","writingStudio","signedTask"]{
        for name in ["knowledge","knowledgeEvidence","knowledgePins"]{
            if binding_matches(&native[studio][name],namespace,revision,sha,0,b)?{return Ok(true);}
        }
    }
    Ok(false)
}

pub(super) fn measure(profile:&str,knowledge:&Value,input:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    if profile!="K04"||!matches!(input["sourceProfile"].as_str(),Some("E01"|"E02")){return Ok(vec![]);}
    let Some(witnesses)=input["outputWitnesses"].as_array()else{return Ok(vec![])};
    let namespace=operative::field(input,"knowledgeNamespace")?;
    let revision=operative::field(input,"knowledgeRevision")?;
    let knowledge_sha=hash(&input["knowledgeSha256"])?;
    let receipt_sha=hash(&input["receiptSha256"])?;
    let receipt=&input["receipt"];
    if receipt["schema"]!="nexus.generated-content/1"||receipt["profile"]!=input["sourceProfile"]||
        !selected(receipt,namespace,revision,knowledge_sha,b)?{return Ok(vec![]);}
    let fields=knowledge["editableFields"].as_object().ok_or("E_SCOPE: signed measurable Knowledge fields")?;
    let files=receipt["files"].as_array().ok_or("E_EVIDENCE: retained production files")?;
    let mut observations=Vec::new();let mut seen=BTreeSet::new();
    for witness in witnesses{
        b.branch()?;
        let field=operative::field(witness,"field")?;
        let Some(definition)=fields.get(field)else{continue};
        let rule=&definition["measurementLearning"];
        let declaration=&rule["productionWitness"];
        if definition["authority"]!=namespace||rule["kind"]!="style-contour"||rule["units"]!=UNIT||
            declaration["schema"]!=SCHEMA||declaration["metric"]!=METRIC||declaration["controlRole"]!="independent-held-out"||
            witness["schema"]!=SCHEMA{continue;}
        let control=hash(&declaration["controlSha256"])?;
        let output=hash(&witness["output"]["sha256"])?;
        if control==output||witness["control"]["sha256"]!=control||witness["receiptSha256"]!=receipt_sha||
            !files.iter().any(|file|file["sha256"]==output&&file["mime"]=="image/png"){continue;}
        let teaching=declaration["teachingRoots"].as_array().ok_or("E_EVIDENCE: signed independent teaching provenance")?
            .iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
        if teaching.is_empty()||teaching.contains(control)||teaching.contains(output){continue;}
        let tolerance=declaration["maximumAbsoluteDifference"].as_f64().filter(|v|(0. ..=2.).contains(v))
            .ok_or("E_NUMERIC: file-owned contour witness tolerance")?;
        let (size,values)=measurement(&witness["output"],output,b)?;
        let (control_size,reference)=measurement(&witness["control"],control,b)?;
        if size!=control_size||witness["output"]["edge"]!=witness["control"]["edge"]||
            witness["output"]["coverageDigest"]==witness["control"]["coverageDigest"]{continue;}
        let worst=values.iter().zip(reference).map(|(x,y)|(x-y).abs()).fold(0.,f64::max);
        if worst>tolerance||!seen.insert((field,output)){continue;}
        // No independently measured control value is handed to learning;
        // it remains a verification witness only. Its immutable source and
        // coverage evidence are retained alongside the output measurement.
        let work=operative::digest("knowledge-study-source-work/1",&json!([output]))?;
        observations.push(json!({"namespace":namespace,"revision":revision,"field":field,
            "kind":"style-contour","units":UNIT,"state":"independently-measured","sourceSha256":output,
            "work":work,"sourceRoots":[output,control],"teachingRoots":[output],"sample":METRIC,"value":values,
            "productionWitness":{"schema":SCHEMA,"receiptSha256":receipt_sha,"outputCoverage":witness["output"]["coverageDigest"],
                "controlSha256":control,"controlCoverage":witness["control"]["coverageDigest"],
                "maximumObservedDifference":worst,"qualityAccepted":false}}));
    }
    Ok(observations)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn survey(sha:&str,coverage:&str,energy:f64)->Value{
        let cell=json!([1.,0.,0.,0.,0.,0.,0.,0.,0.,0.,energy,0.,0.,0.]);
        json!({"schema":"asterion.raster-survey/1","sha256":sha,"width":16,"height":16,"covered":256,
            "coverageDigest":coverage,"edge":8,"windows":4,"cells":vec![cell;16]})
    }
    #[test]fn exact_retained_control_checks_output_without_teaching_control(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let source="1".repeat(64);let output="2".repeat(64);let control="3".repeat(64);let prior="4".repeat(64);let receipt="5".repeat(64);
        let k=json!({"editableFields":{"contour":{"authority":"owner","measurementLearning":{"kind":"style-contour","units":UNIT,
            "productionWitness":{"schema":SCHEMA,"metric":METRIC,"controlRole":"independent-held-out","controlSha256":control,
            "teachingRoots":[prior],"maximumAbsoluteDifference":0.1}}}}});
        let mut input=json!({"sourceProfile":"E01","knowledgeNamespace":"owner","knowledgeRevision":"rev","knowledgeSha256":source,
            "receiptSha256":receipt,"receipt":{"schema":"nexus.generated-content/1","profile":"E01",
            "files":[{"sha256":output,"mime":"image/png"}],"nativeResult":{"knowledgePins":[{"profile":"K04","namespace":"owner","revision":"rev","sha256":source}]}},
            "outputWitnesses":[{"schema":SCHEMA,"field":"contour","receiptSha256":receipt,"output":survey(&output,&"6".repeat(64),0.2),
            "control":survey(&control,&"7".repeat(64),0.21)}]});
        let rows=measure("K04",&k,&input,&mut b).unwrap();assert_eq!(rows.len(),1);
        assert_eq!(rows[0]["value"],json!(vec![0.2;16]));assert_eq!(rows[0]["teachingRoots"],json!([output]));
        assert_eq!(rows[0]["productionWitness"]["qualityAccepted"],false);
        let mut domain=k.clone();
        domain["contour"]=json!({"estimate":vec![0.0;16],"measurements":[]});
        domain["editableFields"]["contour"]["pointer"]=json!("/contour");
        input["schema"]=json!("nexus.knowledge-production-observation/1");
        // Exercise the real measured-domain update, not merely a report.
        let delta=super::super::changes("K04",&domain,&input,&json!([receipt]),&mut b).unwrap();
        assert_eq!(delta[0]["replacement"]["estimate"],json!(vec![0.2;16]));
        assert_eq!(delta[0]["replacement"]["measurements"][0]["teachingRoots"],json!([output]));
        domain["contour"]=delta[0]["replacement"].clone();
        assert_eq!(super::super::changes("K04",&domain,&input,&json!([receipt]),&mut b).unwrap(),json!([]));
        // A producer-provided pre-labelled measurement cannot bypass the
        // separately enrolled witness even if its raw receipt is valid.
        input["receipt"]["nativeResult"]["knowledgeMeasurements"]=json!(rows);
        let witnesses=input["outputWitnesses"].clone();
        input["outputWitnesses"]=json!([]);
        let mut fresh=domain.clone();fresh["contour"]=json!({"estimate":vec![0.0;16],"measurements":[]});
        assert_eq!(super::super::changes("K04",&fresh,&input,&json!([receipt]),&mut b).unwrap(),json!([]));
        input["outputWitnesses"]=witnesses;
        input["outputWitnesses"][0]["control"]["coverageDigest"]=json!("6".repeat(64));
        assert!(measure("K04",&k,&input,&mut b).unwrap().is_empty());
        input["outputWitnesses"][0]["control"]=survey(&control,&"7".repeat(64),0.9);
        assert!(measure("K04",&k,&input,&mut b).unwrap().is_empty());
        input["outputWitnesses"][0]["control"]=survey(&control,&"7".repeat(64),0.21);
        input["receipt"]["nativeResult"]["knowledgePins"][0]["revision"]=json!("different");
        assert!(measure("K04",&k,&input,&mut b).unwrap().is_empty());
    }
}
