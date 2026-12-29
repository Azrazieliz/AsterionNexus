//! Competitive measured Character appearance variation. Existing canonical
//! identity/graph, stable regions, relation obligations and original-scale
//! geometric atlas are incumbent invariants. Newly independently confirmed
//! positive views may refine their observed variation, never invent a named
//! form. Withheld same-identity and distinct independently confirmed other
//! identity controls remain outside both appearance and survey fitting.
use super::*;
use std::collections::BTreeMap;
use crate::neutral::Digest;
const SCHEMA:&str="asterion.k01-confirmed-appearance-comparison/1";
fn hash(v:&Value)->Result<&str>{let s=v.as_str().ok_or("E_EVIDENCE: exact Character observation digest")?;let _:Digest=s.parse()?;Ok(s)}
fn base_id(s:&str)->&str{s.split('-').next().unwrap_or(s)}
fn model(rule:&Value)->Result<Appearance>{parse(rule)}
/// Preserve exact canonical graph/region set and authored relation support.
/// A candidate's statistical spread is the only adjustable aspect of the
/// base graph. Retain the incumbent geometry charts byte-for-byte; only
/// measured original-resolution appearance intervals may expand or narrow.
pub(super) fn preserve_variation(incumbent:&Value,candidate:&mut Value,b:&mut Budget<'_>)->Result<bool>{
    let prior=model(incumbent)?;let mut next=model(candidate)?;
    if prior.identity!=next.identity||incumbent["model"]["graph"]!=candidate["model"]["graph"]{return Ok(false);}
    for i in 0..prior.stable.len(){b.branch()?;if !prior.stable[i]||!next.stable[i]{next.spread[i]=prior.spread[i];}}
    next.stable=prior.stable.clone();
    let observed_contrasts=next.contrasts.clone();
    next.contrasts=prior.contrasts.as_ref().map(|old|old.iter().map(|edge|observed_contrasts.as_ref().and_then(|r|r.iter().find(|e|e.pair==edge.pair&&e.support>=edge.support)).cloned().unwrap_or_else(||edge.clone())).collect());
    candidate["model"]=serde_json::to_value(next)?;
    let old=&incumbent["regional"];let proposed=&candidate["regional"];
    if old.is_object()&&proposed.is_object(){
        let old_sources=old["sources"].as_array().ok_or("E_EVIDENCE: incumbent Character source roster")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
        let new_sources=proposed["sources"].as_array().ok_or("E_EVIDENCE: candidate Character source roster")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
        if !old_sources.is_subset(&new_sources){return Ok(false);}
        // Geometry charts are separate evidence and cannot be displaced by
        // a more permissive appearance interval. Future independently
        // admitted geometry improvement is a separate comparison.
        let chart=old["chart"].clone();candidate["regional"]["chart"]=chart;
    }else if old.is_object(){candidate["regional"]=old.clone();}
    else if candidate.get("regional").is_some(){candidate.as_object_mut().ok_or("E_TYPE: Character appearance condition")?.remove("regional");}
    Ok(true)
}
fn project(row:&Value,b:&mut Budget<'_>)->Result<Value>{
    let text=row["rgba"].as_str().filter(|v|v.len()==32*32*8).ok_or("E_SHAPE: exact retained appearance projection")?;
    b.charge(text.len()as u64*8,0)?;let mut pixels=Vec::with_capacity(text.len()/2);
    for pair in text.as_bytes().chunks_exact(2){pixels.push(u8::from_str_radix(std::str::from_utf8(pair)?,16)?);}
    let mut samples=Vec::with_capacity(pixels.len());for channel in 0..4{for pixel in pixels.chunks_exact(4){samples.push(pixel[channel]as f64/127.5-1.);}}
    Ok(json!({"shape":[1,4,32,32],"values":samples}))
}
/// Use identical native K01 comparison metrics, never an added artistic or
/// multi-feature score. Counts are individual actual observed residuals;
/// both models have the same canonical obligations. Geometry chart is held
/// unchanged, and original-resolution interval support is checked separately.
fn base_residuals(condition:&Value,view:&Value,b:&mut Budget<'_>)->Result<BTreeMap<String,u64>>{
    let tensor=project(view,b)?;let comparison=compare(&tensor,&json!([condition]),b)?;
    let out=comparison["comparisons"].as_array().and_then(|r|r.first()).ok_or("E_EVIDENCE: actual Character comparison")?;
    let mut metrics=BTreeMap::new();
    let count=|v:&Value|v.as_u64().ok_or("E_EVIDENCE: actual observed comparison count");
    metrics.insert("missing-stable-regions".into(),out["missing"].as_array().ok_or("E_EVIDENCE: actual stable region observations")?.len()as u64);
    metrics.insert("outside-observed-spread".into(),count(&out["outsideMedianSpread"])?);
    metrics.insert("disrupted-contacts".into(),count(&out["disruptedContacts"])?);
    if let Some(r)=out.get("contrastEvidence"){
        metrics.insert("observed-contrast-disagreement".into(),count(&r["disagreeing"])?);
        metrics.insert("unresolved-contrast".into(),count(&r["unresolved"])?);
    }
    let geometry=&out["geometry"];
    for key in ["disagreements","reflected"]{if let Some(v)=geometry[key].as_u64(){metrics.insert(format!("geometry-{key}"),v);}}
    if let Some(r)=geometry["nonReciprocalOrMissing"].as_array(){metrics.insert("geometry-unresolved".into(),r.len()as u64);}
    Ok(metrics)
}
fn survey_residuals(condition:&Value,survey:&Value,b:&mut Budget<'_>)->Result<BTreeMap<String,u64>>{
    let mut metrics=BTreeMap::new();let region=&condition["regional"];
    if region.is_null(){return Ok(metrics);}
    let actual=fingerprint(survey)?;let intervals:Vec<[f64;2]>=serde_json::from_value(region["intervals"].clone())?;
    if intervals.len()!=actual.len()||intervals.iter().any(|r|r[0]>r[1]||!r[0].is_finite()||!r[1].is_finite()){
        return Err("E_INTEGRITY: exact complete Character interval roster".into());}
    b.charge(actual.len()as u64*8,0)?;
    metrics.insert("original-regional-outside-intervals".into(),actual.iter().zip(intervals).filter(|(v,r)|!(r[0]..=r[1]).contains(*v)).count()as u64);
    Ok(metrics)
}
fn compare_case(incumbent:&Value,candidate:&Value,view:Option<&Value>,survey:Option<&Value>,positive:bool,b:&mut Budget<'_>)->Result<(bool,bool,Value)>{
    let mut actual=BTreeMap::new();let mut proposed=BTreeMap::new();
    if let Some(view)=view{actual.extend(base_residuals(incumbent,view,b)?);proposed.extend(base_residuals(candidate,view,b)?);}
    if let Some(survey)=survey{actual.extend(survey_residuals(incumbent,survey,b)?);proposed.extend(survey_residuals(candidate,survey,b)?);}
    if actual.is_empty()||actual.keys().ne(proposed.keys()){return Err("E_EVIDENCE: comparison observation frontier changed".into());}
    let safe=actual.iter().all(|(k,v)|if positive{proposed[k]<=*v}else{proposed[k]>=*v});
    let gain=actual.iter().any(|(k,v)|if positive{proposed[k]<*v}else{proposed[k]>*v});
    Ok((safe,gain,json!({"before":actual,"after":proposed,"positiveIdentityObservation":positive,"nonRegression":safe,"measurablyImproved":gain})))
}
fn verify_control<'a>(control:&'a Value,identity:&str,series:&str)->Result<(&'a str,bool)>{
    let proof=&control["proof"];let sha=hash(&proof["sha"])?;let _=hash(&proof["receiptProof"])?;
    if proof["ownerConfirmed"]!=true||control["original"]["sha256"]!=sha||control["survey"]["sha256"]!=sha||proof["series"]!=series{return Err("E_EVIDENCE: exact independently reviewed Character source identity") .into();}
    let id=crate::operative::field(proof,"character")?;
    match proof["characterStudyRole"].as_str(){Some("heldout-positive") if id==identity=>Ok((sha,true)),Some("heldout-negative") if base_id(id)!=base_id(identity)=>Ok((sha,false)),
        _=>Err("E_EVIDENCE: exact withheld same or distinct canonical Character") .into()}
}
pub(super) fn evaluate(incumbent:&Value,candidate:&Value,previous:&Value,input:&Value,authority:&str,revision:&str,source_sha:&str,b:&mut Budget<'_>)->Result<Value>{
    let proof=input["characterStudyEvidence"].as_array().ok_or("E_EVIDENCE: independently confirmed Character study roster")?;
    let controls=input["characterStudyControls"].as_array().ok_or("E_EVIDENCE: separate withheld original controls")?;
    let old_controls=previous["evaluation"]["characterVariationControls"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    let mut all_old=BTreeSet::new();let mut held=BTreeSet::new();
    for key in ["originals","surveys"]{for row in previous[key].as_array().into_iter().flatten(){all_old.insert(hash(&row["sha256"])?);}}
    for row in old_controls{held.insert(hash(&row["proof"]["sha"])?);}
    let mut teaching=BTreeSet::new();let mut used=BTreeSet::new();let mut positive=0usize;let mut distinct_negative=BTreeSet::new();
    let first=proof.iter().find(|p|p["characterStudyRole"]=="teaching-positive").ok_or("E_EVIDENCE: independently confirmed teaching roster")?;
    let identity=crate::operative::field(first,"character")?;let series=crate::operative::field(first,"series")?;
    for row in proof{
        b.branch()?;let sha=hash(&row["sha"])?;let _=hash(&row["receiptProof"])?;
        if row["ownerConfirmed"]!=true||row["series"]!=series||!used.insert(sha)||all_old.contains(sha)||held.contains(sha){return Err("E_EVIDENCE: new independently confirmed distinct Character roster") .into();}
        let id=crate::operative::field(row,"character")?;
        match row["characterStudyRole"].as_str(){
            Some("teaching-positive") if id==identity=>{teaching.insert(sha);},
            Some("heldout-positive") if id==identity=>{let pin=&row["downstreamK01"];if pin["namespace"]!=authority||pin["revision"]!=revision||pin["sha256"]!=source_sha{
                return Err("E_EVIDENCE: withheld positive requires actual downstream use of exact incumbent K01".into());}positive+=1;},
            Some("heldout-negative") if base_id(id)!=base_id(identity)=>{if !distinct_negative.insert(base_id(id)){return Err("E_EVIDENCE: distinct independently confirmed alternative Characters") .into();}},
            _=>return Err("E_EVIDENCE: exact Character study role".into())
        }
    }
    if teaching.len()<2||positive==0||distinct_negative.len()<2||controls.len()!=positive+distinct_negative.len(){return Err("E_EVIDENCE: independent positive and alternative comparison population".into());}
    let mut fitted=BTreeSet::new();for key in ["originals","surveys"]{for row in input[key].as_array().into_iter().flatten(){let sha=hash(&row["sha256"])?;
        if !all_old.contains(sha)&&!teaching.contains(sha){return Err("E_EVIDENCE: independent withheld source entered appearance fitting".into());}fitted.insert(sha);}}
    if !teaching.is_subset(&fitted)||!held.is_disjoint(&fitted){return Err("E_EVIDENCE: teaching coverage or prior withheld source custody changed".into());}
    let mut seen=BTreeSet::new();for control in controls{
        let (sha,_)=verify_control(control,identity,series)?;
        if !seen.insert(sha)||fitted.contains(sha)||!proof.iter().any(|row|row==&control["proof"]){return Err("E_EVIDENCE: withheld exact source record altered".into());}
    }
    let mut records=Vec::new();let mut safe=true;let mut gain=false;
    // Prior actual observations are a non-regression fence, not independent
    // test labels. All retained projections and full original surveys must
    // remain at least as supported on each comparable native metric.
    let prev_surveys=previous["surveys"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    for row in previous["originals"].as_array().into_iter().flatten(){
        b.branch()?;let sha=hash(&row["sha256"])?;let survey=prev_surveys.iter().find(|v|v["sha256"]==sha);
        let (pass,_,mut comparison)=compare_case(incumbent,candidate,Some(row),survey,true,b)?;safe&=pass;
        comparison["sha256"]=json!(sha);comparison["role"]=json!("retained-prior-observation");records.push(comparison);
    }
    for survey in prev_surveys{if incumbent["regional"].is_null(){continue;}let sha=hash(&survey["sha256"])?;if previous["originals"].as_array().is_some_and(|rows|rows.iter().any(|r|r["sha256"]==sha)){continue;}
        let (pass,_,mut comparison)=compare_case(incumbent,candidate,None,Some(survey),true,b)?;safe&=pass;
        comparison["sha256"]=json!(sha);comparison["role"]=json!("retained-original-regional-observation");records.push(comparison);}
    for (role,pool) in [("prior-withheld",old_controls),("new-withheld",controls.as_slice())]{
        for control in pool{
            b.branch()?;let (sha,positive)=verify_control(control,identity,series)?;
            if fitted.contains(sha){return Err("E_EVIDENCE: withheld source reused as teaching".into());}
            let (pass,improved,mut comparison)=compare_case(incumbent,candidate,Some(&control["original"]),Some(&control["survey"]),positive,b)?;
            safe&=pass;gain|=role=="new-withheld"&&positive&&improved;
            comparison["sha256"]=json!(sha);comparison["role"]=json!(role);records.push(comparison);
        }
    }
    // No new identity or canonical form; these are actual source-bound
    // region and appearance observations. A changed candidate is selected
    // only after independent heldout positive gain AND no old positive or
    // distinct-character support regression.
    Ok(json!({"schema":SCHEMA,"retainedPrimaryGraph":true,"retainedGeometricAtlas":true,"noRegression":safe,"independentPositiveGain":gain,
        "selectedByMeasuredComparison":safe&&gain,"teachingRoots":teaching,"heldoutRoots":seen,"comparisons":records,
        "identityEstablished":false,"canonicalFormAdded":false,"independentRecognitionAcceptance":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn withheld_label_must_be_owner_confirmed_and_distinct(){
        let sha="a".repeat(64);let receipt="b".repeat(64);
        let mut row=json!({"proof":{"sha":sha,"receiptProof":receipt,"ownerConfirmed":true,
            "series":"series","character":"CH01","characterStudyRole":"heldout-positive"},
            "original":{"sha256":sha},"survey":{"sha256":sha}});
        assert!(verify_control(&row,"CH01","series").unwrap().1);
        row["proof"]["ownerConfirmed"]=json!(false);
        assert!(verify_control(&row,"CH01","series").is_err());
        row["proof"]["ownerConfirmed"]=json!(true);
        row["proof"]["characterStudyRole"]=json!("heldout-negative");
        row["proof"]["character"]=json!("CH01-form");
        assert!(verify_control(&row,"CH01","series").is_err());
        row["proof"]["character"]=json!("CH02");
        assert!(!verify_control(&row,"CH01","series").unwrap().1);
    }
}
