//! Exact finite-slate categorical calibration over independent labeled works.
//! These are held-out calibrated outcome frequencies, never normalized
//! binary matching scores. Retained but lower-ranked, out-of-catalog and
//! unexamined identities are different statistical outcomes.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const POLICY:&str="asterion.identity-joint-band-policy/1";
const SLATE:&str="asterion.identity-candidate-band/1";
const MODEL:&str="asterion.identity-joint-band-calibration/1";
const CLASSES:[&str;5]=["best","runner","otherExamined","outsideCatalog","unexamined"];
const AXES:[&str;4]=["bestCostRate","runnerCostRate","knownnessProbability","examinedFraction"];

fn real(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: finite joint calibration operand".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: joint calibration count")?)?)}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or_else(||"E_TYPE: bounded joint calibration identifier".into())}
fn sha(s:&str)->bool{s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))}
fn hash(v:&Value)->Result<&str>{text(v).ok().filter(|v|sha(v)).ok_or_else(||"E_SCOPE: exact joint calibration digest".into())}
fn ch(v:&Value)->Result<&str>{
    text(v).ok().filter(|v|v.strip_prefix("CH").is_some_and(|id|!id.is_empty()&&id.len()<=18&&id.bytes().all(|b|b.is_ascii_digit())))
        .ok_or_else(||"E_AUTHORITY: exact enrolled canonical Character identifier".into())
}
fn object_keys(v:&Value,keys:&[&str])->bool{
    v.as_object().is_some_and(|m|m.len()==keys.len()&&keys.iter().all(|key|m.contains_key(*key)))
}

struct Policy<'a>{
    value:&'a Value,edges:[Vec<f64>;4],max_rows:usize,max_bands:usize,max_candidates:usize,
    minimum:[usize;3],alpha:f64,max_error:f64,
}
impl<'a> Policy<'a>{
    fn parse(value:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if value["schema"]!=POLICY||!object_keys(&value["producer"],&["namespace","revision","mechanism"])||
           !object_keys(&value["taxonomy"],&["namespace","revision"])||
           !object_keys(&value["boundaries"],&AXES)||
           !object_keys(&value["minimumWorks"],&["fit","selection","evaluation"]){
            return Err("E_TYPE: joint calibration must bind one producer, exact K07 and finite coefficient-free bands".into());
        }
        let owner=text(&value["producer"]["namespace"])?;
        let taxonomy=text(&value["taxonomy"]["namespace"])?;
        if owner==taxonomy{return Err("E_SCOPE: joint calibration producer and K07 are distinct".into());}
        hash(&value["producer"]["revision"])?;hash(&value["taxonomy"]["revision"])?;
        text(&value["producer"]["mechanism"])?;
        if let Some(proof)=value.get("completeCatalogProof").filter(|p|!p.is_null()){
            if !object_keys(proof,&["taxonomy","activeCount","activeIdentitySetDigest"])
                ||proof["taxonomy"]!=value["taxonomy"]||count(&proof["activeCount"])?<2{
                return Err("E_EVIDENCE: exact independently authorized whole-K07 roster proof".into());
            }
            hash(&proof["activeIdentitySetDigest"])?;
        }
        let max_rows=count(&value["maximumObservations"])?;let max_bands=count(&value["maximumBands"])?;
        let max_candidates=count(&value["maximumExaminedCandidates"])?;
        let minimum=[count(&value["minimumWorks"]["fit"])?,count(&value["minimumWorks"]["selection"])?,count(&value["minimumWorks"]["evaluation"])?];
        let alpha=real(&value["simultaneousErrorProbability"])?;let max_error=real(&value["maximumCalibrationError"])?;
        if max_bands==0||max_bands>max_rows||max_candidates<2||minimum.iter().any(|v|*v==0||*v>max_rows)||
            !(0.<alpha&&alpha<1.)||!(0.<max_error&&max_error<1.){
            return Err("E_RANGE: exact independently declared categorical support/risk bounds".into());
        }
        let mut edges=[Vec::new(),Vec::new(),Vec::new(),Vec::new()];
        for(index,axis)in AXES.iter().enumerate(){
            let values=value["boundaries"][*axis].as_array().ok_or("E_TYPE: joint feature bands")?;
            if values.len().checked_add(1).is_none_or(|bins|bins>max_bands){return Err("E_LIMIT: admitted band axes".into());}
            b.reserve(u64::try_from(values.len())?.checked_mul(16).ok_or("E_LIMIT: band coordinates")?)?;
            let mut last=None;
            for x in values{
                b.charge(1,c)?;let x=real(x)?;
                if x<0.||(index>=2&&x>1.)||last.is_some_and(|previous|x<=previous){return Err("E_RANGE: strict ordered joint bands".into());}
                edges[index].push(x);last=Some(x);
            }
        }
        Ok(Self{value,edges,max_rows,max_bands,max_candidates,minimum,alpha,max_error})
    }
}
type Band=[usize;6];

fn signaled(v:&Value,key:&str,b:&mut Budget,c:&AtomicBool,maximum:usize)->Result<BTreeSet<String>>{
    let values=v.as_array().filter(|values|!values.is_empty()&&values.len()<=maximum)
        .ok_or("E_EVIDENCE: exact nonempty bounded source evidence roster")?;
    let mut result=BTreeSet::new();
    for value in values{
        b.charge(1,c)?;
        let id=if key=="digest"{hash(value)?}else if key=="character"{ch(value)?}else{text(value)?};
        b.reserve(id.len()as u64+256)?;
        if !result.insert(id.to_owned()){return Err("E_EVIDENCE: duplicate joint evidence identity".into());}
    }
    Ok(result)
}

fn slate<'a>(value:&'a Value,policy:&Policy<'_>,b:&mut Budget,c:&AtomicBool)->Result<(Band,[&'a str;2],BTreeSet<String>)>{
    if value["schema"]!=SLATE||value["producer"]!=policy.value["producer"]||value["taxonomy"]!=policy.value["taxonomy"]||
       !object_keys(&value["features"],&AXES[..3]){
        return Err("E_STALE: joint slate must derive from the same exact fitted operative producer and K07".into());
    }
    let leaders=value["leadingExamined"].as_array().filter(|rows|rows.len()==2).ok_or("E_EVIDENCE: actual distinct two-leader slate")?;
    let first=ch(&leaders[0])?;let second=ch(&leaders[1])?;
    if first==second{return Err("E_IDENTITY: independently competing leaders must be distinct".into());}
    let examined=signaled(&value["examined"],"character",b,c,policy.max_candidates)?;
    if !examined.contains(first)||!examined.contains(second){return Err("E_EVIDENCE: leading candidates are not actually examined".into());}
    let total=count(&value["admittedCount"])?;
    if total<examined.len(){return Err("E_INTEGRITY: examined candidates exceed actual admission".into());}
    let complete=value["catalogTraversalComplete"].as_bool().ok_or("E_TYPE: actual catalog coverage status")?;
    let features=[real(&value["features"]["bestCostRate"])?,
        real(&value["features"]["runnerCostRate"])?,
        real(&value["features"]["knownnessProbability"])?,examined.len()as f64/total as f64];
    if features[..2].iter().any(|v|*v<0.)||!(0. ..=1.).contains(&features[2]){
        return Err("E_RANGE: actual raw relation/knownness measurements".into());
    }
    let mut key=[0;6];
    for(index,x)in features.iter().enumerate(){
        b.charge(usize::BITS as u64, c)?;
        key[index]=policy.edges[index].partition_point(|cut|cut<=x);
    }
    key[4]=if complete{1}else{0};
    let proof=&policy.value["completeCatalogProof"];
    // Full traversal or all admitted rows does not imply full catalog
    // examination: exact exclusions and unexpanded candidates may exist.
    // Structural zero is available only against the independently pinned
    // complete active K07 identity roster, matched to actual examined IDs.
    if complete&&examined.len()==total&&!proof.is_null()&&count(&proof["activeCount"])?==total{
        b.charge(u64::try_from(total)?.checked_mul(64).ok_or("E_LIMIT: exhausted identity digest work")?,c)?;
        let bytes=u64::try_from(total)?.checked_mul(256).ok_or("E_LIMIT: exhausted identity digest memory")?;
        b.reserve(bytes)?;
        let actual=crate::operative::digest("joint-active-catalog-identities",&json!({
            "taxonomy":value["taxonomy"],"activeIdentities":examined}))?;
        b.release(bytes);
        if proof["activeIdentitySetDigest"]==actual{key[5]=1;}
    }
    Ok((key,[first,second],examined))
}

fn phase(value:&Value)->Result<usize>{
    match text(value)?{"fit"=>Ok(0),"selection"=>Ok(1),"evaluation"=>Ok(2),_=>Err("E_EVIDENCE: separate joint calibration partitions".into())}
}
fn label(reference:&Value,leaders:[&str;2],examined:&BTreeSet<String>,exhausted:bool,policy:&Policy<'_>)->Result<usize>{
    if reference["taxonomy"]!=policy.value["taxonomy"]||reference["predictorScoresSupplied"]!=false||
        !reference["evidence"].as_array().is_some_and(|roots|!roots.is_empty()){
        return Err("E_EVIDENCE: independently adjudicated identifications must bind the actual taxonomy and blind reference evidence".into());
    }
    match text(&reference["catalogStatus"])?{
        "outside-catalog" if reference["identity"].is_null()=>Ok(3),
        "known-catalog"=>{
            let actual=ch(&reference["identity"])?;
            if actual==leaders[0]{Ok(0)}else if actual==leaders[1]{Ok(1)}
            else if examined.contains(actual){Ok(2)}
            else if exhausted{Err("E_EVIDENCE: exhausted candidate identity contradicts the independent known reference".into())}
            else{Ok(4)}
        }
        _=>Err("E_EVIDENCE: unsupported or ambiguous reference cannot create a fitted categorical label".into()),
    }
}

fn total(row:&[u64;5])->u64{row.iter().sum()}
fn proportions(row:&[u64;5])->[f64;5]{let total=total(row)as f64;std::array::from_fn(|i|row[i]as f64/total)}
fn reliability(row:&[u64;5],alpha:f64,bands:usize)->f64{
    // Simultaneous Hoeffding/union bound over both non-fit partitions, all
    // possible admitted bands and all mutually exclusive categorical slots.
    let trials=2.0*bands as f64*CLASSES.len()as f64;
    ((2.*trials/alpha).ln()/(2.*total(row)as f64)).sqrt()
}

pub(super) fn fit(observations:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let policy=Policy::parse(policy,b,c)?;
    let observations=observations.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=policy.max_rows)
        .ok_or("E_EVIDENCE: actual bounded joint-calibration source observations")?;
    let mut groups=BTreeSet::new();let mut roots=BTreeSet::new();let mut works=BTreeSet::new();
    let mut ids=BTreeSet::new();let mut bands=BTreeMap::<Band,[[u64;5];3]>::new();
    let mut independent_outcomes=[[0u64;5];3];let mut possible_unexamined=false;
    for row in observations{
        b.charge(8,c)?;
        let expected_owner=text(&row["predictionSource"])?;
        let adjudicator=text(&row["referenceSource"])?;
        let identity=text(&row["id"])?;
        let work=text(&row["sourceWork"])?;
        if expected_owner!=policy.value["producer"]["namespace"].as_str().ok_or("E_TYPE: joint prediction namespace")?||
            expected_owner==adjudicator||adjudicator==policy.value["taxonomy"]["namespace"].as_str().ok_or("E_TYPE: K07 namespace")?||
            !ids.insert(identity.to_owned())||!works.insert(work.to_owned()){
            return Err("E_EVIDENCE: independently owned blind reference and one joint sample per original work".into());
        }
        b.reserve(identity.len()as u64+work.len()as u64+512)?;
        let source_key=hash(&row["sourceBinding"])?;
        if row["slate"]["sourceBinding"]!=source_key||row["reference"]["sourceBinding"]!=source_key{
            return Err("E_EVIDENCE: exact same original/source aperture in prediction and independent reference".into());
        }
        for group in signaled(&row["sourceGroups"],"group",b,c,policy.max_rows)?{
            if !groups.insert(group){return Err("E_EVIDENCE: correlated source group reused in joint calibration".into());}
        }
        for root in signaled(&row["sourceRoots"],"digest",b,c,policy.max_rows)?{
            if !roots.insert(root){return Err("E_EVIDENCE: correlated original bytes reused in joint calibration".into());}
        }
        let phase=phase(&row["partition"])?;
        let prior=b.live_bytes;
        let(key,leaders,examined)=slate(&row["slate"],&policy,b,c)?;
        let label=label(&row["reference"],leaders,&examined,key[5]==1,&policy)?;
        drop(examined);
        b.release(b.live_bytes-prior);
        possible_unexamined|=key[5]==0;
        independent_outcomes[phase][label]+=1;
        if !bands.contains_key(&key){
            if bands.len()>=policy.max_bands{return Err("E_RESOURCE_EXHAUSTED: exact joint calibration band roster".into());}
            b.reserve(1024)?;
        }
        bands.entry(key).or_insert([[0;5];3])[phase][label]+=1;
    }
    // The acquired model must actually see open-set and unexamined cases in
    // every independent partition; otherwise no joint mass is certified.
    let missing_outcome=|row:&[u64;5]|row[3]==0||(possible_unexamined&&row[4]==0)||row[..3].iter().sum::<u64>()==0;
    if independent_outcomes[..2].iter().any(missing_outcome){
        return Ok(json!({"state":"unresolved","reason":"independent-joint-outcomes-not-covered","independent":false}));
    }
    let mut selected=Vec::new();
    for(key,counts)in bands{
        b.charge(48,c)?;
        if total(&counts[0])<policy.minimum[0]as u64||total(&counts[1])<policy.minimum[1]as u64{continue;}
        let fit=proportions(&counts[0]);let selection=proportions(&counts[1]);
        let s=reliability(&counts[1],policy.alpha,policy.max_bands);
        let selection_error=(0..5).map(|i|(selection[i]-fit[i]).abs()+s).fold(0.,f64::max);
        if selection_error>policy.max_error{continue;}
        b.reserve(1024)?;
        selected.push((key,counts,fit,selection_error));
    }
    if selected.is_empty(){
        return Ok(json!({"state":"unresolved","reason":"no-joint-band-passed-frozen-selection","independent":false}));
    }
    // This freezes the complete release candidate before any final scores
    // are inspected. Evaluation can reject the entire candidate, but cannot
    // tune it or choose a more favorable subset of the selected bands.
    let frozen=selected.iter().map(|(key,counts,fit,error)|
        json!({"band":key,"masses":fit,"fitWorks":total(&counts[0]),"selectionWorks":total(&counts[1]),
               "selectionErrorUpperBound":error})).collect::<Vec<_>>();
    b.reserve(u64::try_from(frozen.len())?.checked_mul(4096).ok_or("E_LIMIT: frozen categorical selection")?)?;
    let selected_digest=crate::operative::digest("joint-identity-band-selection",&json!({"policy":policy.value,"bands":frozen}))?;
    if missing_outcome(&independent_outcomes[2]){
        return Ok(json!({"state":"unresolved","reason":"frozen-joint-bands-lack-independent-outcome-support",
            "selectedBandDigest":selected_digest,"independent":false}));
    }
    let mut cells=Vec::new();
    for(key,counts,fit,selection_error)in selected{
        b.charge(48,c)?;
        if total(&counts[2])<policy.minimum[2]as u64{
            return Ok(json!({"state":"unresolved","reason":"frozen-joint-band-lacks-independent-evaluation-works",
                "selectedBandDigest":selected_digest,"independent":false}));
        }
        let evaluation=proportions(&counts[2]);
        let radius=reliability(&counts[2],policy.alpha,policy.max_bands);
        let evaluation_error=(0..5).map(|i|(evaluation[i]-fit[i]).abs()+radius).fold(0.,f64::max);
        if evaluation_error>policy.max_error{
            return Ok(json!({"state":"unresolved","reason":"frozen-joint-model-failed-final-reliability",
                "selectedBandDigest":selected_digest,"independent":false}));
        }
        b.reserve(4096)?;
        cells.push(json!({"band":key,"masses":fit,"fitWorks":total(&counts[0]),"selectionWorks":total(&counts[1]),
            "evaluationWorks":total(&counts[2]),"selectionErrorUpperBound":selection_error,
            "evaluationErrorUpperBound":evaluation_error}));
    }
    let body=json!({"schema":MODEL,"policy":policy.value,"classes":CLASSES,"cells":cells,"evidence":roots,
        "selectedBandDigest":selected_digest,"independent":true,"independentOutcomeCounts":independent_outcomes,"canonicalWrite":false});
    let revision=crate::operative::digest("joint-identity-band-calibration",&body)?;
    Ok(json!({"state":"fitted","revision":revision,"calibration":body,"independent":true,"canonicalWrite":false}))
}

pub(super) fn predict(observation:&Value,owned:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let model=&owned["calibration"];
    let revision=hash(&owned["revision"])?;
    let(_,encoded)=crate::native_program::canonical_extent(model,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let digest_work=encoded.checked_mul(2).ok_or("E_LIMIT: joint calibration pin work")?;
    b.charge(digest_work,c)?;
    b.reserve(digest_work.checked_add(8192).ok_or("E_LIMIT: joint calibration pin memory")?)?;
    if owned["state"]!="fitted"||model["schema"]!=MODEL||model["independent"]!=true||model["classes"]!=json!(CLASSES)||
        hash(&model["selectedBandDigest"]).is_err()||!model["evidence"].as_array().is_some_and(|v|!v.is_empty())||
        crate::operative::digest("joint-identity-band-calibration",model)?!=revision{
        return Err("E_UNCALIBRATED: exact authorized fitted joint calibration is required".into());
    }
    b.release(digest_work+8192);
    let policy=Policy::parse(&model["policy"],b,c)?;
    let(key,leaders,_)=slate(observation,&policy,b,c)?;
    let cells=model["cells"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=policy.max_bands)
        .ok_or("E_EVIDENCE: fitted joint band scope")?;
    let mut matches=cells.iter().filter(|cell|cell["band"]==json!(key));
    b.charge(u64::try_from(cells.len())?.checked_mul(8).ok_or("E_LIMIT: joint band scan")?,c)?;
    let Some(cell)=matches.next()else{
        return Ok(json!({"state":"unavailable","reason":"outside-independently-calibrated-joint-bands",
            "posterior":Value::Null,"calibration":revision,"canonicalWrite":false}));
    };
    if matches.next().is_some(){return Err("E_INTEGRITY: duplicate fitted joint band".into());}
    let masses=cell["masses"].as_array().filter(|rows|rows.len()==5).ok_or("E_INTEGRITY: fitted categorical masses")?;
    let masses=masses.iter().map(real).collect::<Result<Vec<_>>>()?;
    let bound=real(&cell["evaluationErrorUpperBound"])?;
    if masses.iter().any(|value|!(0. ..=1.).contains(value))||(masses.iter().sum::<f64>()-1.).abs()>1e-12||
        key[5]==1&&masses[4]!=0.||!(0. ..=policy.max_error).contains(&bound)||
        count(&cell["fitWorks"])?<policy.minimum[0]||count(&cell["selectionWorks"])?<policy.minimum[1]||
        count(&cell["evaluationWorks"])?<policy.minimum[2]{
        return Err("E_INTEGRITY: unsupported or inconsistent joint categorical fit".into());
    }
    Ok(json!({"state":"jointly-calibrated","scope":"held-out finite candidate band; not pairwise score normalization",
        "posterior":{"leaders":[{"identity":leaders[0],"probability":masses[0]},
                                {"identity":leaders[1],"probability":masses[1]}],
                    "otherExaminedProbability":masses[2],"outsideCatalogProbability":masses[3],
                    "unexaminedProbability":masses[4],
                    "unexaminedProbabilityUpperBound":if key[5]==1{0.}else{(masses[4]+bound).min(1.)},
                    "simultaneousPerClassCalibrationErrorUpperBound":bound},
        "calibration":revision,"candidateCoverageComplete":observation["catalogTraversalComplete"],
        "canonicalWrite":false}))
}

#[cfg(test)]
mod authored_regressions {
    use super::*;
    fn policy()->Value{
        json!({"schema":POLICY,"producer":{"namespace":"pinned-e08","revision":"a".repeat(64),"mechanism":"signed-band"},
            "taxonomy":{"namespace":"pinned-k07","revision":"b".repeat(64)},
            "boundaries":{"bestCostRate":[],"runnerCostRate":[],"knownnessProbability":[],"examinedFraction":[0.9]},
            "maximumObservations":900,"maximumBands":2,"maximumExaminedCandidates":7,
            "minimumWorks":{"fit":200,"selection":200,"evaluation":200},
            "simultaneousErrorProbability":0.1,"maximumCalibrationError":0.19})
    }
    fn slate_fixture(policy:&Value,source:String)->Value{
        json!({"schema":SLATE,"producer":policy["producer"],"taxonomy":policy["taxonomy"],"sourceBinding":source,
            "leadingExamined":["CH000001","CH000002"],"examined":["CH000002","CH000003","CH000001"],
            "catalogTraversalComplete":true,"admittedCount":3,
            "features":{"bestCostRate":0.01,"runnerCostRate":0.02,"knownnessProbability":0.7}})
    }
    fn dataset(policy:&Value)->Vec<Value>{
        ["fit","selection","evaluation"].iter().enumerate().flat_map(|(j,phase)|{
            (0..300).map(move |i|{
                let source=format!("{:064x}",1+j*300+i);
                let label=match i%10{0..=3=>json!("CH000001"),4=>json!("CH000002"),5=>json!("CH000003"),
                    6|7=>Value::Null,_=>json!("CH000004")};
                let status=if label.is_null(){"outside-catalog"}else{"known-catalog"};
                json!({"id":source,"sourceWork":source,"sourceBinding":source,"sourceGroups":[source],"sourceRoots":[source],
                    "predictionSource":"pinned-e08","referenceSource":"independent-adjudicator","partition":phase,
                    "slate":slate_fixture(policy,source.clone()),"reference":{"sourceBinding":source,"taxonomy":policy["taxonomy"],
                    "catalogStatus":status,"identity":label,"predictorScoresSupplied":false,"evidence":[source]}})
            })
        }).collect()
    }
    #[test]
    fn shortlisted_complete_traversal_does_not_forge_zero_unexamined_or_blend_outside_catalog(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<23);let policy=policy();
        let data=dataset(&policy);
        let calibration=fit(&json!(data),&policy,&mut b,&c).unwrap();
        assert_eq!(calibration["state"],"fitted");
        let probe=slate_fixture(&policy,"e".repeat(64));
        let result=predict(&probe,&calibration,&mut b,&c).unwrap();
        assert_eq!(result["posterior"]["outsideCatalogProbability"],0.2);
        assert_eq!(result["posterior"]["unexaminedProbability"],0.2);
        assert_eq!(result["posterior"]["otherExaminedProbability"],0.1);
        assert_eq!(result["posterior"]["leaders"][0]["probability"],0.4);
        let mut wrong=probe.clone();wrong["taxonomy"]["revision"]=json!("c".repeat(64));
        assert!(predict(&wrong,&calibration,&mut b,&c).is_err());
    }
    #[test]
    fn independent_evaluation_rejects_the_same_frozen_selection_and_cannot_reselect_bands(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<23);let policy=policy();
        let mut data=dataset(&policy);
        let stable=fit(&json!(data),&policy,&mut b,&c).unwrap();
        for row in &mut data[700..900]{
            row["reference"]["identity"]=Value::Null;row["reference"]["catalogStatus"]=json!("outside-catalog");
        }
        let rejected=fit(&json!(data),&policy,&mut b,&c).unwrap();
        assert_eq!(rejected["selectedBandDigest"],stable["calibration"]["selectedBandDigest"]);
        assert_eq!(rejected["state"],"unresolved");
        assert_eq!(rejected["reason"],"frozen-joint-model-failed-final-reliability");
    }
}
