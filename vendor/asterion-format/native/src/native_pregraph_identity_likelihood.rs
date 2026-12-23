//! Candidate-conditioned likelihoods for one jointly observed canonical cue group.
//! This is an independently assessed numerical fit, not a recognition decision.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const POLICY:&str="asterion.pregraph-group-likelihood-policy/1";
const CASE:&str="asterion.d14-pregraph-candidate-case/1";
const PHASES:[&str;3]=["fit","selection","evaluation"];

fn text(v:&Value)->Result<&str>{
    v.as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or_else(||"E_TYPE: bounded evidence identity".into())
}
fn sha(v:&Value)->Result<&str>{
    let s=text(v)?;
    if s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){Ok(s)}
    else{Err("E_INTEGRITY: exact SHA-256 pin required".into())}
}
fn n(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact positive bound")?)?)}
fn unit(v:&Value)->Result<f64>{
    v.as_f64().filter(|p|0.<*p&&*p<1.).ok_or_else(||"E_TYPE: probability bound must be inside (0,1)".into())
}
fn pin(value:&Value,mechanism:bool)->Result<&str>{
    let owner=text(&value["namespace"])?;
    sha(&value["revision"])?;
    if mechanism{text(&value["mechanism"])?;}
    if value.as_object().is_none_or(|o|o.len()!=(if mechanism{3}else{2})){
        return Err("E_TYPE: exact recognition evidence revision scope".into());
    }
    Ok(owner)
}
fn rate(cells:&[[usize;2];3],total:&[[usize;2];3],phase:usize,class:usize)->f64{
    cells[phase][class]as f64/total[phase][class]as f64
}

pub(super) fn fit(rows:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if policy["schema"]!=POLICY{return Err("E_TYPE: exact grouped candidate likelihood policy".into())}
    let producer=pin(&policy["producer"],true)?;
    let taxonomy=pin(&policy["taxonomy"],false)?;
    let reviewer=pin(&policy["reviewer"],false)?;
    if producer==taxonomy||producer==reviewer||taxonomy==reviewer{
        return Err("E_AUTHORITY: producer, K07 and independent reviewer must be distinct".into());
    }
    let maximum_rows=n(&policy["maximumCases"])?;
    let maximum_patterns=n(&policy["maximumPatterns"])?;
    let minimum=[n(&policy["minimumClassWorks"]["fit"])?,n(&policy["minimumClassWorks"]["selection"])?,
        n(&policy["minimumClassWorks"]["evaluation"])?];
    let alpha=unit(&policy["simultaneousErrorProbability"])?;
    let tolerance=unit(&policy["maximumConditionalError"])?;
    let families=policy["orderedFamilies"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: ordered calibrated subject families")?;
    let inputs=rows.as_array().filter(|v|!v.is_empty()&&v.len()<=maximum_rows).ok_or("E_EVIDENCE: bounded signed cases")?;
    if maximum_patterns==0||maximum_patterns>maximum_rows||minimum.iter().any(|&v|v==0||v>maximum_rows)||
       families.len()>n(&policy["maximumFamilies"])?{
        return Err("E_RANGE: bounded categorical group and independent class support".into());
    }
    b.reserve(u64::try_from(families.len())?.checked_mul(512).ok_or("E_LIMIT: family index memory")?)?;
    let mut scoped=BTreeMap::new();
    for (index,family) in families.iter().enumerate(){
        b.charge(1,c)?;
        if scoped.insert(text(&family["family"])?,(index,sha(&family["calibration"])?)).is_some(){
            return Err("E_SCOPE: duplicate group family".into());
        }
    }

    let mut work=BTreeSet::new();
    let mut originals=BTreeSet::new();
    let mut adjudications=BTreeSet::new();
    let mut apertures=BTreeSet::new();
    let mut records=BTreeSet::new();
    let mut evidence_groups=BTreeSet::new();
    let mut patterns=BTreeMap::<Vec<bool>,[[usize;2];3]>::new();
    let mut totals=[[0usize;2];3];
    for input in inputs{
        b.charge(8,c)?;
        let case=&input["case"];
        let partition=text(&input["partition"])?;
        let phase=PHASES.iter().position(|name|*name==partition).ok_or("E_EVIDENCE: frozen disjoint fitting partitions")?;
        if case["schema"]!=CASE||case["bound"]!=true||case["cueGroupsAdditive"]!=false||
            case["posteriorAsserted"]!=false||case["exclusionAuthority"]!=false||
            case["producer"]!=policy["producer"]||case["taxonomy"]!=policy["taxonomy"]||
            input["reviewer"]!=policy["reviewer"]{
            return Err("E_EVIDENCE: actual pinned same-aperture candidate observation required".into());
        }
        let ch=text(&case["candidate"])?;
        if !ch.strip_prefix("CH").is_some_and(|s|!s.is_empty()&&s.len()<=18&&s.bytes().all(|b|b.is_ascii_digit())){
            return Err("E_IDENTITY: candidate-conditioned fitted cases require canonical identities".into());
        }
        let label=if case["label"].as_bool().ok_or("E_EVIDENCE: blind independent identity outcome")?{1}else{0};
        b.reserve(1024)?;
        if !work.insert(sha(&case["work"])?)||!originals.insert(sha(&case["originalSha256"])?)||
           !adjudications.insert(sha(&case["reviewEvidence"])?)||!apertures.insert(sha(&case["jointSubjectAperture"])?)||
           !records.insert(sha(&input["signedRecordDigest"])?){
            return Err("E_EVIDENCE: reused original, work, subject aperture or independent adjudication".into());
        }
        let cues=case["orderedJointPattern"].as_array().ok_or("E_EVIDENCE: actual canonical cue group")?;
        let groups=case["sourceEvidenceGroups"].as_object().ok_or("E_EVIDENCE: exact cue lineage groups")?;
        if cues.len()!=groups.len()||cues.is_empty()||cues.len()>n(&policy["maximumFamilies"])?{
            return Err("E_SCOPE: bounded grouped cue lineage and roster".into());
        }
        let case_bytes=u64::try_from(cues.len())?.checked_mul(512).ok_or("E_LIMIT: grouped case working set")?;
        b.reserve(case_bytes)?;
        let mut complete=Vec::new();
        let mut local_families=BTreeSet::new();
        let mut local_groups=BTreeSet::new();
        for cue in cues{
            b.charge(1,c)?;
            let family=text(&cue["family"])?;
            if !local_families.insert(family){return Err("E_EVIDENCE: repeated family in one subject group".into())}
            local_groups.insert(text(groups.get(family).ok_or("E_EVIDENCE: unbound family lineage")?)?);
            if let Some(&(index,calibration))=scoped.get(family){
                if index!=complete.len()||sha(&cue["calibration"])?!=calibration{
                    return Err("E_SCOPE: selected families or cue calibration differs from exact K07 order".into());
                }
                complete.push(match text(&cue["comparison"])?{
                    "supported-alternative"=>true,
                    "unresolved-disagreement"=>false,
                    _=>return Err("E_EVIDENCE: unsupported observations do not constitute contradictions".into()),
                });
            }
        }
        for group in local_groups{
            b.charge(1,c)?;b.reserve(256)?;
            if !evidence_groups.insert(group){return Err("E_EVIDENCE: shared cue lineage between supposedly independent works".into())}
        }
        if complete.len()!=families.len(){
            return Err("E_EVIDENCE: absent or occluded cues are not complete observations in this fitted scope".into());
        }
        if !patterns.contains_key(&complete){
            if patterns.len()==maximum_patterns{return Err("E_RESOURCE_EXHAUSTED: grouped contingency roster".into())}
            b.reserve(u64::try_from(complete.len())?.checked_add(512).ok_or("E_LIMIT: contingency cell")?)?;
        }
        patterns.entry(complete).or_default()[phase][label]+=1;
        b.release(case_bytes);
        totals[phase][label]+=1;
    }
    if totals.iter().zip(minimum).any(|(actual,minimum)|actual.iter().any(|n|*n<minimum)){
        return Ok(json!({"state":"unresolved","reason":"independent-positive-negative-source-works-insufficient",
            "canonicalWrite":false}));
    }
    // A union bound over the declared maximum of joint patterns, both classes
    // and both held-out phases. Each probability uses its own class denominator.
    let radius=|phase:usize,label:usize|{
        ( (8.*maximum_patterns as f64/alpha).ln()/(2.*totals[phase][label]as f64)).sqrt()
    };
    let supported=|counts:&[[usize;2];3],phase:usize,label:usize|{
        let p=rate(counts,&totals,0,label);
        let held=rate(counts,&totals,phase,label);
        let error=(p-held).abs()+radius(phase,label);
        (p, error)
    };
    let mut accepted=Vec::new();
    for(pattern,counts)in patterns{
        b.charge(16,c)?;
        // Freeze cells by independent selection. Final evaluation cannot choose
        // a different set of cells or salvage a failed selected region.
        if !(0..2).all(|label|{
            let (p,e)=supported(&counts,1,label);
            p>e&&e<=tolerance
        }){
            continue;
        }
        let (negative,negative_error)=supported(&counts,2,0);
        let (positive,positive_error)=supported(&counts,2,1);
        if !(negative>negative_error&&positive>positive_error&&negative_error<=tolerance&&positive_error<=tolerance){
            return Ok(json!({"state":"unresolved","reason":"frozen-joint-pattern-failed-independent-evaluation",
                "canonicalWrite":false}));
        }
        b.reserve(u64::try_from(pattern.len())?.checked_mul(16).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: fitted likelihood row")?)?;
        accepted.push(json!({"orderedPattern":pattern,"pGivenIndependentMatch":positive,
            "pGivenIndependentNonmatch":negative,"matchErrorUpperBound":positive_error,"nonmatchErrorUpperBound":negative_error,
            "logLikelihoodRatio":positive.ln()-negative.ln(),
            "logRatioLowerBound":(positive-positive_error).ln()-(negative+negative_error).min(1.).ln(),
            "logRatioUpperBound":(positive+positive_error).min(1.).ln()-(negative-negative_error).ln()}));
    }
    if accepted.is_empty(){return Ok(json!({"state":"unresolved","reason":"no-joint-pattern-passed-independent-selection",
        "canonicalWrite":false}));}
    let provenance_bytes=u64::try_from(inputs.len())?.checked_mul(2048).ok_or("E_LIMIT: grouped provenance serialization")?;
    b.charge(provenance_bytes,c)?;
    b.reserve(provenance_bytes)?;
    let evidence=crate::operative::digest("pregraph-group-admitted-work-reviews",&json!({
        "work":work,"originals":originals,"adjudications":adjudications,"apertures":apertures,"signedRecords":records}))?;
    b.release(provenance_bytes);
    let model=json!({"schema":"asterion.pregraph-group-likelihood-fit/1","policy":policy,"patterns":accepted,
        "workCounts":totals,"classOrder":["independent-nonmatch","independent-match"],"evidenceDigest":evidence,
        "posteriorAsserted":false,"canonicalWrite":false,"operatingSupport":"exact-complete-group-and-reviewed-cohort-only"});
    let (_,bytes)=crate::native_program::canonical_extent(&model,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let digest_work=bytes.checked_mul(2).ok_or("E_LIMIT: fitted likelihood digest work")?;
    let digest_memory=digest_work.checked_add(8192).ok_or("E_LIMIT: fitted likelihood digest memory")?;
    b.charge(digest_work,c)?;
    b.reserve(digest_memory)?;
    let revision=crate::operative::digest("pregraph-group-likelihood-fit",&model)?;
    b.release(digest_memory);
    Ok(json!({"state":"fitted","revision":revision,"calibration":model,"canonicalWrite":false,"promoted":false}))
}

fn validate_fit(fitted:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let model=&fitted["calibration"];
    let revision=sha(&fitted["revision"])?;
    let (_,bytes)=crate::native_program::canonical_extent(model,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let digest_work=bytes.checked_mul(2).ok_or("E_LIMIT: grouped likelihood pin work")?;
    let digest_memory=digest_work.checked_add(8192).ok_or("E_LIMIT: grouped likelihood pin memory")?;
    b.charge(digest_work,c)?;
    b.reserve(digest_memory)?;
    if fitted["state"]!="fitted"||fitted["promoted"]!=false||
        model["schema"]!="asterion.pregraph-group-likelihood-fit/1"||model["policy"]["schema"]!=POLICY||
        model["posteriorAsserted"]!=false||model["canonicalWrite"]!=false||
        model["operatingSupport"]!="exact-complete-group-and-reviewed-cohort-only"||
        crate::operative::digest("pregraph-group-likelihood-fit",model)?!=revision{
        return Err("E_INTEGRITY: exact approved independently evaluated grouped likelihood required".into());
    }
    b.release(digest_memory);
    Ok(())
}

pub(super) fn predict(observed:&Value,fitted:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    validate_fit(fitted,b,c)?;
    predict_scoped(observed,fitted,b,c)
}

fn predict_scoped(observed:&Value,fitted:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let model=&fitted["calibration"];
    let policy=&model["policy"];
    let revision=sha(&fitted["revision"])?;
    let unavailable=|reason:&str| Ok(json!({"state":"unavailable","reason":reason,"fitRevision":revision,
        "logLikelihoodRatio":Value::Null,"logRatioLowerBound":Value::Null,"logRatioUpperBound":Value::Null,
        "canonicalWrite":false,"exclusionAuthority":false,"posteriorAsserted":false,"identityAsserted":false}));
    if observed["producer"]!=policy["producer"]||observed["taxonomy"]!=policy["taxonomy"]{
        return unavailable("observation-outside-exact-e08-k07-scope");
    }
    let families=policy["orderedFamilies"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact fitted families")?;
    let Some(cues)=observed["orderedJointPattern"].as_array().filter(|v|v.len()==families.len())else{
        return unavailable("incomplete-supported-cue-group")
    };
    let count=u64::try_from(cues.len())?;
    b.charge(count,c)?;
    b.reserve(count.checked_mul(32).ok_or("E_LIMIT: grouped likelihood query")?)?;
    let mut pattern=Vec::with_capacity(cues.len());
    for (cue,family) in cues.iter().zip(families){
        if cue["family"]!=family["family"]||cue["calibration"]!=family["calibration"]{
            return unavailable("observation-outside-exact-cue-calibration-scope");
        }
        pattern.push(match cue["comparison"].as_str(){
            Some("supported-alternative")=>true,Some("unresolved-disagreement")=>false,
            _=>return unavailable("unsupported-cue-is-not-a-contradiction"),
        });
    }
    let expected=json!(pattern);
    let cells=model["patterns"].as_array().filter(|v|!v.is_empty()&&v.len()<=n(&policy["maximumPatterns"]).unwrap_or(0))
        .ok_or("E_INTEGRITY: exact fitted group support")?;
    b.charge(u64::try_from(cells.len())?.checked_mul(count+1).ok_or("E_LIMIT: joint pattern lookup")?,c)?;
    let mut matches=cells.iter().filter(|c|c["orderedPattern"]==expected);
    let Some(row)=matches.next()else{return unavailable("outside-independently-evaluated-group-patterns")};
    if matches.next().is_some(){return Err("E_INTEGRITY: duplicate fitted group pattern".into())}
    let number=|key:&str|row[key].as_f64().filter(|v|v.is_finite()).ok_or("E_INTEGRITY: invalid fitted ratio bound");
    let estimate=number("logLikelihoodRatio")?;
    let lower=number("logRatioLowerBound")?;
    let upper=number("logRatioUpperBound")?;
    if !(lower<=estimate&&estimate<=upper){return Err("E_INTEGRITY: unordered fitted ratio interval".into())}
    Ok(json!({"state":"scored-within-exact-group-scope","reason":Value::Null,"fitRevision":revision,
        "logLikelihoodRatio":estimate,"logRatioLowerBound":lower,"logRatioUpperBound":upper,
        "canonicalWrite":false,"exclusionAuthority":false,"posteriorAsserted":false,"identityAsserted":false}))
}

/// Score exactly one receiver-bounded page. The signed carrier fit is
/// verified once; no graph scores or canonical attributes are changed.
pub(super) fn predict_page(page:&Value,fitted:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if page["schema"]!="asterion.pregraph-group-live-page/1"{
        return Err("E_TYPE: actual pregraph candidate page".into());
    }
    let candidates=page["comparison"]["candidates"].as_array().ok_or("E_TYPE: compared canonical candidates")?;
    let limit=n(&page["pageLimit"])?;
    if limit==0||candidates.len()>limit{return Err("E_RANGE: E08 bounded grouped candidate page".into());}
    let bytes=u64::try_from(candidates.len())?.checked_mul(4096).ok_or("E_LIMIT: grouped candidate-page output")?;
    b.reserve(bytes)?;
    validate_fit(fitted,b,c)?;
    let policy=&fitted["calibration"]["policy"];
    let families=policy["orderedFamilies"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: fitted ordered cue group")?;
    if families.len()>n(&policy["maximumFamilies"])?{
        return Err("E_LIMIT: grouped fit family roster exceeds the signed operating bound".into());
    }
    for family in families{b.charge(1,c)?;text(&family["family"])?;sha(&family["calibration"])?;}
    let family_bytes=u64::try_from(families.len())?.checked_mul(2048).ok_or("E_LIMIT: grouped candidate workspace")?;
    b.reserve(family_bytes)?;
    let subject=&page["subject"];
    let who=sha(&subject["identity"])?;
    let scoped=page["producer"]==policy["producer"]&&page["taxonomy"]==policy["taxonomy"];
    let producer=pin(&page["producer"],true)?;
    let carrier=pin(&page["carrier"],false)?;
    let taxonomy=pin(&page["taxonomy"],false)?;
    if carrier==producer||carrier==taxonomy||page["comparison"]["subject"]!=who{
        return Err("E_AUTHORITY: independent grouped fit carrier and subject scope required".into());
    }
    let mut scores=Vec::new();scores.try_reserve_exact(candidates.len())?;
    for candidate in candidates{
        b.charge(1,c)?;
        let identity=text(&candidate["identity"])?;
        let mut pattern=Vec::new();pattern.try_reserve_exact(families.len())?;
        if scoped{
            let mut aperture:Option<&Value>=None;
            let cues=candidate["evidence"].as_array().ok_or("E_TYPE: canonical candidate comparison evidence")?;
            for fitted_family in families{
                let family=text(&fitted_family["family"])?;
                let calibration=sha(&fitted_family["calibration"])?;
                let rows=u64::try_from(cues.len())?;
                b.charge(rows.checked_mul(32).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: grouped candidate family work")?,c)?;
                let mut same=cues.iter().filter(|cue|cue["family"]==family);
                let Some(cue)=same.next()else{break;};
                if same.next().is_some(){break;}
                let observed=&cue["observed"];
                let canonical=&cue["canonical"];
                let source_observed=&subject["observations"][family];
                let support=&observed["support"];
                let Some(terms)=observed["values"].as_array().filter(|v|!v.is_empty())else{break;};
                let Some(canonical_terms)=canonical["values"].as_array().filter(|v|!v.is_empty())else{break;};
                if observed["status"]!="accepted"||observed["visibility"]!="visible"||observed["applicability"]!="applicable"
                    ||canonical["status"]!="known"||canonical["applicability"]!="applicable"
                    ||canonical["evidence"].as_array().is_none_or(|v|v.is_empty())||observed["subject"]!=who
                    ||observed["source"]!=subject["source"]||observed["calibration"]!=calibration
                    ||support["epistemic"]!="inferred-observation"||support["mask"].as_array().is_none_or(|v|v.is_empty())
                    ||support["probability"].as_f64().is_none_or(|p|!(0.0..=1.0).contains(&p))
                    ||sha(&observed["evidenceGroup"]).is_err(){break;}
                // Value equality includes the complete same-source mask and
                // all original provenance; meter this actual tree walk.
                let cells=crate::native_program::canonical_extent(observed,b.max_bytes.saturating_sub(b.live_bytes),0)?.0;
                let other_cells=crate::native_program::canonical_extent(source_observed,b.max_bytes.saturating_sub(b.live_bytes),0)?.0;
                let overlap_work=u64::try_from(terms.len())?.checked_mul(u64::try_from(canonical_terms.len())?)
                    .and_then(|n|n.checked_mul(256)).ok_or("E_LIMIT: grouped cue term comparison")?;
                b.charge(cells.checked_add(other_cells).and_then(|n|n.checked_add(overlap_work))
                    .ok_or("E_LIMIT: grouped source evidence comparison")?,c)?;
                if observed!=source_observed{break;}
                if let Some(first)=aperture{
                    if &support["mask"]!=first{break;}
                }else{aperture=Some(&support["mask"]);}
                let state=if terms.iter().any(|term|canonical_terms.contains(term)){
                    "supported-alternative"
                }else{"unresolved-disagreement"};
                if cue["state"]!=state||(state=="unresolved-disagreement"&&cue["rangeOverlap"]==true){break;}
                pattern.push(json!({"family":family,"comparison":state,"calibration":calibration}));
            }
        }
        let observation=json!({"producer":page["producer"],"taxonomy":page["taxonomy"],"orderedJointPattern":pattern});
        let temporary=u64::try_from(families.len())?.checked_mul(32).ok_or("E_LIMIT: grouped row bound")?;
        let prior=b.live_bytes;
        let mut score=predict_scoped(&observation,fitted,b,c)?;
        let used=b.live_bytes.checked_sub(prior).ok_or("E_INTERNAL: grouped numerical accounting")?;
        if used>temporary{return Err("E_INTERNAL: grouped numerical working set".into());}
        b.release(used);
        score["candidate"]=json!(identity);
        scores.push(score);
    }
    Ok(Value::Array(scores))
}

#[cfg(test)]
mod authored_regression {
    use super::*;

    #[test]
    fn exact_group_fit_is_conditional_not_a_pairwise_posterior_and_rejects_repeated_work(){
        let producer=json!({"namespace":"e08","revision":"a".repeat(64),"mechanism":"identify/task/source"});
        let taxonomy=json!({"namespace":"k07","revision":"b".repeat(64)});
        let reviewer=json!({"namespace":"review","revision":"c".repeat(64)});
        let calibration="d".repeat(64);
        let policy=json!({"schema":POLICY,"producer":producer,"taxonomy":taxonomy,"reviewer":reviewer,
            "orderedFamilies":[{"family":"HC","calibration":calibration},{"family":"EC","calibration":calibration}],
            "maximumCases":1536,"maximumPatterns":2,"maximumFamilies":2,"minimumClassWorks":{
                "fit":256,"selection":256,"evaluation":256},"simultaneousErrorProbability":0.05,"maximumConditionalError":0.2});
        let mut rows=Vec::new();
        for phase in PHASES{
            for label in [false,true]{
                for i in 0..256{
                    let id=(rows.len()+1)*10;
                    let code=|field|format!("{:064x}",id+field);
                    let supported=if label{i<192}else{i<64};
                    let comparison=if supported{"supported-alternative"}else{"unresolved-disagreement"};
                    rows.push(json!({"partition":phase,"reviewer":reviewer,"signedRecordDigest":code(0),
                        "case":{"schema":CASE,"bound":true,"cueGroupsAdditive":false,"posteriorAsserted":false,"exclusionAuthority":false,
                        "producer":producer,"taxonomy":taxonomy,"candidate":"CH000001","label":label,
                        "work":code(1),"originalSha256":code(2),"reviewEvidence":code(3),"jointSubjectAperture":code(4),
                        "sourceEvidenceGroups":{"HC":code(5),"EC":code(5)},
                        "orderedJointPattern":[{"family":"HC","comparison":comparison,"calibration":calibration},
                                               {"family":"EC","comparison":comparison,"calibration":calibration}]}}));
                }
            }
        }
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<27,20_000_000);
        let fitted=fit(&json!(&rows),&policy,&mut budget,&cancel).unwrap();
        assert_eq!(fitted["state"],"fitted");
        let p=&fitted["calibration"]["patterns"][1];
        assert_eq!(p["orderedPattern"],json!([true,true]));
        assert_eq!(p["pGivenIndependentMatch"],0.75);
        assert_eq!(p["pGivenIndependentNonmatch"],0.25);
        assert_eq!(fitted["calibration"]["posteriorAsserted"],false);
        let mut probe=json!({"producer":producer,"taxonomy":taxonomy,"orderedJointPattern":[
            {"family":"HC","comparison":"supported-alternative","calibration":calibration},
            {"family":"EC","comparison":"supported-alternative","calibration":calibration}]});
        let scored=predict(&probe,&fitted,&mut budget,&cancel).unwrap();
        assert_eq!(scored["state"],"scored-within-exact-group-scope");
        assert_eq!(scored["identityAsserted"],false);
        assert!(scored["logRatioLowerBound"].as_f64().unwrap()>0.);
        probe["orderedJointPattern"]=json!([]);
        assert_eq!(predict(&probe,&fitted,&mut budget,&cancel).unwrap()["logLikelihoodRatio"],Value::Null);
        let who="e".repeat(64);
        let source=json!({"object":"original","sha256":"f".repeat(64)});
        let observed=|family:&str|json!({"family":family,"status":"accepted","applicability":"applicable","visibility":"visible",
            "values":["test-term"],"subject":who,"source":source,"calibration":calibration,"evidenceGroup":"a".repeat(64),
            "support":{"epistemic":"inferred-observation","probability":0.9,"mask":[true,true]}}); 
        let evidence=|family:&str|json!({"family":family,"observed":observed(family),"state":"supported-alternative",
            "canonical":{"status":"known","applicability":"applicable","values":["test-term"],"evidence":["canonical"]}});
        let mut unknown=evidence("EC");
        unknown["observed"]["visibility"]=json!("not-visible");
        let mut page=json!({"schema":"asterion.pregraph-group-live-page/1","pageLimit":2,"producer":producer,
            "taxonomy":taxonomy,"carrier":{"namespace":"approved-carrier","revision":"1".repeat(64)},
            "subject":{"identity":who,"source":source,"observations":{"HC":observed("HC"),"EC":observed("EC")}},
            "comparison":{"subject":who,"candidates":[{"identity":"CH000001","evidence":[evidence("HC"),evidence("EC")]},
                {"identity":"CH000002","evidence":[evidence("HC"),unknown]}]}});
        let scores=predict_page(&page,&fitted,&mut budget,&cancel).unwrap();
        assert_eq!(scores[0]["candidate"],"CH000001");
        assert_eq!(scores[0]["state"],"scored-within-exact-group-scope");
        assert_eq!(scores[1]["candidate"],"CH000002");
        assert!(scores[1]["logLikelihoodRatio"].is_null());
        let mut ranged=page.clone();
        let cue=&mut ranged["comparison"]["candidates"][0]["evidence"][1];
        cue["rangeOverlap"]=json!(true);cue["state"]=json!("supported-range-overlap");
        cue["canonical"]["values"]=Value::Null;
        let unavailable=predict_page(&ranged,&fitted,&mut budget,&cancel).unwrap();
        assert_eq!(unavailable[0]["reason"],"incomplete-supported-cue-group");
        let cue=&mut ranged["comparison"]["candidates"][0]["evidence"][1];
        cue["canonical"]["values"]=json!(["other-term"]);cue["state"]=json!("unresolved-disagreement");
        assert_eq!(predict_page(&ranged,&fitted,&mut budget,&cancel).unwrap()[0]["reason"],"incomplete-supported-cue-group");
        page["producer"]["revision"]=json!("2".repeat(64));
        assert!(predict_page(&page,&fitted,&mut budget,&cancel).unwrap()[0]["logLikelihoodRatio"].is_null());
        page["carrier"]["namespace"]=json!("e08");
        assert!(predict_page(&page,&fitted,&mut budget,&cancel).is_err());
        let previous=rows[0]["case"]["work"].clone();
        rows[1]["case"]["work"]=previous;
        let mut retry=Budget::new(1<<27,20_000_000);
        assert!(fit(&json!(&rows),&policy,&mut retry,&cancel).unwrap_err().to_string().contains("reused original"));
    }
}
