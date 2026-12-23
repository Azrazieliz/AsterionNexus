//! Private full-file E08 observation. The only producer operands are a signed
//! interpreted instruction, original image lease, exact selected roster and a
//! fixed seed. Score complete instance sets from the retained raw output; do
//! not ask the producer to choose which proposed regions count.
use super::*;

struct Grid<'a>{
    rows:&'a [Value],
    width:usize,
    ids:BTreeSet<u8>,
}

fn grid<'a>(target:&'a Value,b:&mut Budget<'_>)->Result<Grid<'a>>{
    let rows=target["grid"].as_array().filter(|r|r.len()>=2).ok_or("E_SHAPE: complete visible instance grid")?;
    let width=rows[0].as_str().filter(|s|s.len()>=2).ok_or("E_SHAPE: foreground and background cells")?.len();
    let mut ids=BTreeSet::new();
    let mut background=false;
    for row in rows{
        let cells=row.as_str().filter(|s|s.len()==width).ok_or("E_SHAPE: full equal-width visible support")?;
        b.charge(width as u64,0)?;
        for c in cells.bytes(){
            match c{
                b'0'=>background=true,
                b'1'..=b'9'|b'A'..=b'Z'=>{ids.insert(c);},
                _=>return Err("E_TYPE: label every cell independently".into())
            }
        }
    }
    let expected=operative::field(target,"identity")?;
    let valid=match operative::field(target,"condition")?{
        "known-appearance"=>ids.len()==1&&!expected.trim().is_empty()&&expected!="-",
        "unknown-appearance"|"spatial-single"=>ids.len()==1&&expected=="-",
        "multiple-instances"|"spatial-group"=>ids.len()>=2&&expected=="-",
        "mixed-roster"=>ids.len()>=2&&!expected.trim().is_empty()&&expected!="-",
        "empty-scene"|"spatial-empty"=>ids.is_empty()&&expected=="-",
        _=>false
    };
    if !valid||!background{return Err("E_EVIDENCE: label every visible instance, background and appearance status".into())}
    Ok(Grid{rows,width,ids})
}

fn positive(v:&Value)->Result<u64>{
    Ok(v.as_u64().filter(|n|*n>0).ok_or("E_SHAPE: positive instance extent")?)
}

/// Empty originals are *observed* negatives, not unlabeled foreground.
/// The ordinary assignment counts every unmatched slot. Also protect the
/// strongest response at each site so an extra quiet query cannot dilute
/// a concentrated false alarm. These are uncalibrated scores, not identities.
fn empty_support(values:&Value,slots:u64,area:u64,b:&mut Budget<'_>)->Result<(f64,f64)>{
    let count=slots.checked_mul(area).filter(|n|*n>0).ok_or("E_LIMIT: empty scene support extent")?;
    let values=values.as_array().filter(|v|v.len()as u64==count).ok_or("E_SHAPE: complete empty scene support")?;
    let plane=usize::try_from(area)?;
    let mut peak=0f64;
    let mut energy=0f64;
    for cell in 0..plane{
        let mut strongest=f64::NEG_INFINITY;
        for region in values.chunks_exact(plane){
            b.charge(4,0)?;
            strongest=strongest.max(region[cell].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: empty scene score")?);
        }
        b.charge(28,0)?;
        let score=if strongest>=0.{1./(1.+libm::exp(-strongest))}else{
            let z=libm::exp(strongest);z/(1.+z)
        };
        peak=peak.max(score);
        energy+=(score*score-energy)/(cell+1)as f64;
    }
    Ok((peak,energy))
}

impl NativeSession{
    pub(crate) fn phone_identification_structure(&self,b:&mut Budget<'_>)->Result<String>{
        let perception=self.phone_structure("E08",b)?;
        let m=&self.source.reader.manifest().manifest;
        let id=m.exports.get("produce/identification").ok_or("E_INCOMPLETE: signed observer")?.object.to_string();
        let operation=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: observer operation")?;
        let program=self.source.record("objects",operative::field(&operation["payload"],"program")?,b)?
            .ok_or("E_INCOMPLETE: observer program")?;
        let export=operative::digest_metered("identification-program/1",&program["payload"],&mut |n|b.charge(n,0))?;
        operative::digest_metered("phone-identification-architecture/1",&json!([perception,export,operation["payload"]["contract"]]),&mut |n|b.charge(n,0))
    }

    pub(crate) fn phone_identification_admit(row:&Value,b:&mut Budget<'_>)->Result<()>{
        let _=grid(&row["target"],b)?;
        let input=&row["original"];
        if row["source"]!=input["sha256"]||!matches!(input["mime"].as_str(),Some("image/png"|"image/jpeg"|"image/webp")){
            return Err("E_INTEGRITY: original Identification media binding".into())
        }
        positive(&input["width"])?;
        positive(&input["height"])?;
        positive(&input["size"])?;
        Ok(())
    }

    pub(crate) fn phone_identification(&mut self,q:&Value,path:&Path,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q["expected"]!=self.source.revision()||q["producerNamespace"]!=self.source.namespace()||
            !self.source.reader.preserved_sha256().is_some_and(|sha|q["producerSha256"]==sha.to_string()){
            return Err("E_STALE: exact Identification producer required".into())
        }
        let layout=self.identification_evidence(&json!({"expected":q["expected"],"mode":"inspect"}),b,cancel.clone())?;
        let source=&q["original"];
        let input=self.import_resource(&json!({"path":path,"mime":source["mime"],"filename":"original",
            "purpose":"host-selected production input","maximumBytes":layout["maximumBytes"],
            "expectedBytes":source["size"],"expectedSha256":source["sha256"]}),b,&cancel)?;
        if input["sha256"]!=source["sha256"]{return Err("E_INTEGRITY: leased file differs from sealed original".into())}
        let roster=q.get("visualKnowledge").cloned().unwrap_or_else(||json!([]));
        if matches!(q["target"]["condition"].as_str(),Some("spatial-single"|"spatial-group"|"spatial-empty"))&&
            roster.as_array().is_none_or(|v|!v.is_empty()){
            return Err("E_SCOPE: spatial observation does not authorize comparison operators".into())
        }
        let result=self.identification_evidence(&json!({"expected":q["expected"],"mode":"observe",
            "original":input,"brief":q["case"]["brief"],"knowledge":roster}),b,cancel)?;
        let construction=operative::field(&result,"construction")?;
        let record=self.generated.get(construction).ok_or("E_INCOMPLETE: retained Identification result")?;
        let payload=&record["payload"];
        let output=operative::digest_metered("phone-executed-identification/1",payload,&mut |n|b.charge(n,0))?;
        let target=&q["target"];
        let Grid{rows,width,ids}=grid(target,b)?;
        let t=ids.len()as u64;
        let shape=&payload["observations"]["mask_logits"]["shape"];
        let p=positive(&shape[1])?;
        let area=positive(&shape[2])?.checked_mul(positive(&shape[3])?).ok_or("E_LIMIT: prediction plane")?;
        let labels=(rows.len()as u64).checked_mul(width as u64).and_then(|n|n.checked_mul(t)).ok_or("E_LIMIT: reference masks")?;
        let n=p.checked_add(t).ok_or("E_LIMIT: instance inventory")?;
        let elements=n.checked_mul(area).and_then(|v|v.checked_add(labels)).ok_or("E_LIMIT: whole projected support")?;
        let pair_count=t.checked_mul(t.saturating_sub(1)).ok_or("E_LIMIT: independent pair count")?/2;
        let checks=n.checked_mul(n).and_then(|v|v.checked_add(pair_count.checked_mul(5)?)).ok_or("E_LIMIT: complete assignment")?;
        let spec=json!({"schema":"asterion.independent-measurement/1","metric":"visible-support-and-roster",
            "observationScope":"original-coordinate visible masks and all pair relations; no hidden depth, calibration or identity",
            "kind":"exact","measure":"recognition-instance-relations","actual":"/native_state/steps/0/result","truth":"",
            "sourceSha256Pointer":"/native_state/steps/0/result/pixels/sourceSha256",
            "maskCalibration":null,"scorePolicy":"unvalidated-logit-sigmoid",
            "correspondence":"complete-minimum-upper-brier-dummy-assignment","quantity":"instance-and-pair-geometry",
            "maximumLoss":1.0,"maximumElements":elements,"maximumChecks":checks});
        let workspace=crate::native_independent_metrics::workspace(&spec)?;
        let evidence=crate::native_program::value_bytes(payload,b.limits.memory_bytes,0)?;
        let held=labels.checked_mul(96).and_then(|v|v.checked_add(evidence)).and_then(|v|v.checked_add(65536))
            .ok_or("E_LIMIT: measured output and independent target")?;
        let cap=b.limits.memory_bytes.checked_sub(held).filter(|v|*v>=workspace).ok_or("E_RESOURCE_EXHAUSTED: observed support workspace")?;
        let _hold=self.reserve_external(held.checked_add(workspace).ok_or("E_LIMIT: observation allowance")?)?;
        b.charge(labels.saturating_add(evidence.div_ceil(16)),0)?;
        let mut instances=Vec::new();
        for id in ids{
            let mut mask=Vec::new();
            mask.try_reserve_exact(rows.len().checked_mul(width).ok_or("E_LIMIT: mask grid")?)?;
            for row in rows{
                b.check()?;
                mask.extend(operative_row(row)?.bytes().map(|c|Value::Bool(c==id)));
            }
            let mut witness=json!({"id":char::from(id).to_string()});
            witness["mask"]=Value::Array(mask);
            instances.push(witness);
        }
        let mut request=json!({"metric":"visible-support-and-roster","evidence":source["sha256"],
            "independent_group":q["independentGroup"],"stratum":target["condition"],
            "candidate":{"native_state":{"steps":[{"result":payload}]}},
            "truth":{"schema":"asterion.independent-visible-instance-masks/1","supportDomain":"visible-image-support",
                "sourceSha256":source["sha256"],"sourceExtent":[source["height"],source["width"]],
                "complete":true,"maskShape":[rows.len(),width]}});
        request["truth"]["instances"]=Value::Array(instances);
        let measured=b.with_memory_cap(cap,|b|crate::native_independent_metrics::measure(&spec,&request,b))?;
        let details=&measured["measurementDetail"];
        let unmatched=details["unmatchedReferenceInstances"].as_array().ok_or("E_INCOMPLETE: complete instance mapping")?.len();
        if details["predictedSlots"]!=p||details["referenceInstances"]!=t||details["usesProducerRelationalReports"]!=false||
            details["sourceSha256"]!=source["sha256"]||details["identityAccuracyObserved"]!=false{
            return Err("E_EVIDENCE: independent source-bound visible observation required".into())
        }
        let support=result["appearanceSupport"].as_array().ok_or("E_INCOMPLETE: observed roster")?;
        let expected=&target["identity"];
        let miss=usize::from(expected!="-"&&!support.contains(expected));
        // Historical multi-instance scenes label only geometry. Mixed-roster
        // originals have exactly one known *frame-level* appearance, never
        // an inferred identity for a slot. All other subjects are unknown.
        let wrong=if target["condition"]=="multiple-instances"{0}else{support.iter().filter(|s|*s!=expected).count()};
        let mut dimensions=[0f64;5];
        let mut worst=0f64;
        for item in details["assignments"].as_array().ok_or("E_INCOMPLETE: support assignment")?{
            worst=worst.max(number(&item["sourcePixelBrierBounds"][1])?);
        }
        let pairs=details["pairGeometry"].as_array().ok_or("E_INCOMPLETE: all visible pair observations")?;
        if pairs.len()as u64!=pair_count{return Err("E_INCOMPLETE: missing pair observations".into())}
        for pair in pairs{
            if pair["state"]=="missing-required-instance"{dimensions=[1.;5];continue}
            let axes=pair["dimensions"].as_array().filter(|v|v.len()==5).ok_or("E_INCOMPLETE: pair relation axes")?;
            for (index,axis) in axes.iter().enumerate(){
                dimensions[index]=dimensions[index].max(number(&axis["normalizedErrorBounds"][1])?);
            }
        }
        let mut errors=json!({"verifiedExport":1,"visibleUpper":measured["lossBounds"][1],"visibleLower":measured["lossBounds"][0],
            "brierUpper":details["instanceBrierBounds"][1],"worstAssignment":worst,
            "unassigned":unmatched,"appearanceMiss":miss,"unsupportedAppearance":wrong,
            "overlap":dimensions[0],"leftContained":dimensions[1],"rightContained":dimensions[2],
            "displacementX":dimensions[3],"displacementY":dimensions[4],"completeInstances":t});
        if t==0{
            if details["unmatchedPredictedSlots"].as_array().is_none_or(|v|v.len()as u64!=p){
                return Err("E_INCOMPLETE: negative observation omitted a predicted slot".into())
            }
            let (peak,energy)=empty_support(&payload["observations"]["mask_logits"]["values"],p,area,b)?;
            errors["emptyPeak"]=json!(peak);
            errors["emptyEnergy"]=json!(energy);
        }
        Ok(json!({"revision":self.source.revision(),"outputDigest":output,"errors":errors,
            "independentMeasurement":operative::digest_metered("phone-instance-measurement/1",&measured,&mut |n|b.charge(n,0))?,
            "canonicalWrite":false,"qualityAccepted":false}))
    }
}
fn operative_row(value:&Value)->Result<&str>{
    Ok(value.as_str().ok_or("E_TYPE: independent visible cell row")?)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn visible_masks_never_supply_an_identity_guess(){
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&stop);
        let mut target=json!({"condition":"known-appearance","identity":"CH-1","grid":["0110","0110"]});
        assert!(grid(&target,&mut b).is_ok());
        target["condition"]=json!("unknown-appearance");
        assert!(grid(&target,&mut b).is_err());
        target["identity"]=json!("-");
        assert!(grid(&target,&mut b).is_ok());
        target["grid"]=json!(["01?0","0110"]);
        assert!(grid(&target,&mut b).is_err());
        target["condition"]=json!("multiple-instances");
        target["grid"]=json!(["0110","0000"]);
        assert!(grid(&target,&mut b).is_err());
        target["grid"]=json!(["0110","0220"]);
        assert_eq!(grid(&target,&mut b).unwrap().ids.len(),2);
        target["condition"]=json!("mixed-roster");
        assert!(grid(&target,&mut b).is_err());
        target["identity"]=json!("CH-1");
        assert_eq!(grid(&target,&mut b).unwrap().ids.len(),2);
        target["condition"]=json!("empty-scene");
        target["identity"]=json!("-");
        assert!(grid(&target,&mut b).is_err());
        target["grid"]=json!(["00","00"]);
        assert!(grid(&target,&mut b).unwrap().ids.is_empty());
    }
    #[test] fn no_roster_needs_explicit_cardinality_and_cannot_name_subjects(){
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&stop);
        for (condition,row,n) in [("spatial-empty","00",0),("spatial-single","01",1),("spatial-group","12",2)]{
            let mut target=json!({"condition":condition,"grid":["00",row],"identity":"-"});
            assert_eq!(grid(&target,&mut b).unwrap().ids.len(),n);
            target["identity"]=json!("CH-1");
            assert!(grid(&target,&mut b).is_err());
        }
    }
    #[test] fn quiet_slots_cannot_hide_a_concentrated_false_alarm(){
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&stop);
        let single=empty_support(&json!([-2.,3.,-4.]),1,3,&mut b).unwrap();
        let extra=empty_support(&json!([-8.,-9.,-7.,-2.,3.,-4.]),2,3,&mut b).unwrap();
        assert_eq!(single,extra);
        assert!(single.0>0.95&&single.1>0.30);
        assert!(empty_support(&json!([-2.,3.]),2,2,&mut b).is_err());
    }
}
