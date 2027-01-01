//! One finite post-activation circuit, reserved when the case sheet is
//! signed. This is neither a new experiment nor a source of supervision.
//! Never export scores, answers, media, per-case losses or new certificates.
use super::*;

const DOMAIN:&str="phone-retired-production/1";
const INTENT:&str="phone-retired-production-intent/1";
pub(super) const MATCHED:&str="retired-production-matrix/1";
const EDGE:&str="phone-retired-production-matrix/1";
const START:&str="phone-retired-production-matrix-intent/1";

fn checked(a:&Authority,path:&str,domain:&str,b:&mut Budget<'_>)->Result<Value>{
    let file=a.root.join(path);
    if !file.symlink_metadata()?.is_file(){return Err("E_PERMISSION: isolated monitor receipt".into())}
    let signed=operative::transactions::read_json_bounded(&file,65536,b)?;
    b.charge(6_400_000,0)?;
    a.verify(&signed,domain)
}

fn proof(body:&Value,cached:bool)->Result<Next>{
    let digest=operative::digest(DOMAIN,body)?;
    let status=operative::field(body,"status")?;
    if !matches!(status,"unchanged"|"changed"|"regression"|"interrupted"|"incomplete"){
        return Err("E_INTEGRITY: invalid historical observation status".into())
    }
    let at=&body["intent"];
    Ok(Next::Progress(json!({"schema":"asterion.retired-production/1","allocation":at["allocation"],
        "certificate":at["certificate"],"candidateSha256":at["candidateSha256"],"index":at["index"],
        "receipt":digest,"historical":true,"status":status,"cached":cached,"published":false})))
}

fn result(q:&Value,a:&Authority,allocation:&Allocation,contract:&Contract,row:&Value,slot:usize,
          control:bool,b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<&'static str>{
    let sensor=modalities::instrument(&contract.profile,true)?;
    let stride=width(q);
    let side=if slot%stride<stride/2{"baseline"}else{"candidate"};
    let (baseline,errors)=trial(a,allocation,contract,row,slot,side,b)?;
    if !baseline.completed{return Err("E_INCOMPLETE: missing retained production arm".into())}
    let digest=baseline.output_digests.get(sensor.role).ok_or("E_INCOMPLETE: historical delivered output")?;
    let previous=if sensor.profile=="E09"{
        // Only a verified arm may supply this file. There is NO fallback to
        // minting a fresh namespace if a historical file is missing.
        let name=format!("arm-{}-{slot}.json",allocation.id);
        let mut arm=checked(a,&name,"phone-observed-arm",b)?;
        if arm["allocation"]!=allocation.id||arm["index"]!=slot||arm["side"]!=side||
            arm["observation"]["outputDigest"]!=digest.as_str(){
            return Err("E_STALE: historical issued Knowledge".into())
        }
        Some(arm["observation"]["downstream"]["issued"].take())
    }else{None};
    let observed=observe(q,a,&allocation.id,slot,row,side,b,flag,previous.as_ref())?;
    let revision=if side=="baseline"{&contract.baseline}else{&contract.candidate};
    let direct=!contract.dependencies_before.contains_key("E07")&&!contract.dependencies_after.contains_key("E07");
    let (field,role)=if direct&&matches!(contract.profile.as_str(),"E01"|"E02"|"E03"|"E04"|"E05"){("directInput","asterion.specialist.direct-input")}
        else if direct&&contract.profile=="E06"{("directInput","asterion.voice.direct-input")}
        else if direct&&contract.profile=="E08"{("directInput","asterion.identification.direct-input")}
        else if direct&&contract.profile=="E09"{("directInput","asterion.creator.direct-input")}else{("resolvedInput","asterion.request.resolve")};
    if observed["revision"]!=revision.as_str()||observed["canonicalWrite"]!=false||observed["qualityAccepted"]!=false||
        observed[field]!=baseline.output_digests.get(role).ok_or("E_INCOMPLETE: historical production input")?.as_str(){
        return Err("E_INTEGRITY: different revision, interpretation or side effects".into())
    }
    modalities::check_export(row,&observed)?;
    let now=&observed["errors"];
    let current=modalities::loss(&sensor,now,row)?;
    let old=*baseline.losses.get(sensor.metric).ok_or("E_INCOMPLETE: historical measurement")?;
    let delivered=operative::field(&observed,"outputDigest")?;
    modalities::physical(delivered)?;
    if control{
        // Never compare the accepted pair against a moving anchor. Even
        // equal means can conceal a shifted placement or timing axis.
        return Ok(if delivered==digest.as_str()&&current==old&& &errors==now{"unchanged"}else{"control-drift"})
    }
    // A control change destroys comparability; do not count that against
    // the producer. A harmless representation change alone is not a loss.
    if sensor.profile=="E09"&&errors["fixedComparators"]!=now["fixedComparators"]{
        return Ok("incomplete")
    }
    let protected=modalities::preserve(&sensor,&errors,now)?;
    Ok(verdict(protected,current,old,delivered==digest.as_str()))
}

fn verdict(protected:bool,current:f64,old:f64,identical:bool)->&'static str{
    if !protected||current>old{"regression"}else if identical&&current==old{"unchanged"}else{"changed"}
}

pub(super) fn replay(q:&Value,check:&Value,a:&Authority,allocation:&Allocation,rows:&[Value],
                     b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<Next>{
    let id=&allocation.id;
    let certificate=allocation.competence_profile.as_deref().ok_or("E_PENDING: historical qualification required")?;
    let contract=allocation.competence.as_ref().ok_or("E_INCOMPLETE: missing activated contract")?;
    let index=usize::try_from(check["index"].as_u64().ok_or("E_TYPE: production history cursor")?)?;
    let row=rows.get(index).ok_or("E_SCOPE: end of approved production monitoring")?;
    if allocation.state!="reviewed"||allocation.exposure_digest.is_none()||allocation.review_digest.is_none()||
        !(q["productionMonitor"]=="retired-production/1"||q["productionMonitor"]==MATCHED)||contract.activation!="whole_revision"||
        q["profile"]!=contract.profile||check["allocation"]!=id.as_str()||check["certificate"]!=certificate||
        check["candidateSha256"]!=contract.candidate_sha256||q["target"]["candidateSha256"]!=contract.candidate_sha256||
        q["target"]["candidate"]!=contract.candidate||
        q["edition"]["candidate"]["dependencies"]!=serde_json::to_value(&contract.dependencies_after)?{
        return Err("E_PERMISSION: approved exact activated production comparison required".into())
    }
    let stride=width(q);
    let expected=if contract.dependency_changed(){4}else{2};
    if stride!=expected{return Err("E_STALE: changed comparison closure".into())}
    if q["productionMonitor"]==MATCHED{
        if q["productionMatrix"]!="sealed-matched-axes/1"||
            !allocation.policy.exact_checks.contains(crate::native_competence::MATRIX)||
            q["target"]["baselineSha256"]!=contract.baseline_sha256||q["target"]["baseline"]!=contract.baseline||
            q["edition"]["baseline"]["dependencies"]!=serde_json::to_value(&contract.dependencies_before)?{
            return Err("E_PERMISSION: original matched production controls required".into())
        }
        return matched(q,check,a,allocation,contract,row,index,stride,certificate,b,flag)
    }
    if check.get("arm").is_some()||check.get("arms").is_some()||check.get("prefix").is_some(){
        return Err("E_PERMISSION: single accepted arm grant only".into())
    }
    let slot=index.checked_mul(stride).and_then(|v|v.checked_add(stride-1)).ok_or("E_LIMIT: historical arm index")?;
    let name=|i|format!("production-replay-{id}-{i}.json");
    let previous=if index==0{Value::Null}else{
        let prior=checked(a,&name(index-1),DOMAIN,b)?;
        if prior["intent"]["allocation"]!=id.as_str()||prior["intent"]["certificate"]!=certificate||
            prior["intent"]["index"]!=index-1||prior["status"]=="regression"{
            return Err("E_SCOPE: changed or stopped historical sequence".into())
        }
        json!(operative::digest(DOMAIN,&prior)?)
    };
    if check["previous"]!=previous{return Err("E_INTEGRITY: historical sequence is not continuous".into())}
    let intent=json!({"allocation":id,"certificate":certificate,"candidateSha256":contract.candidate_sha256,
        "index":index,"slot":slot,"previous":previous,"historical":true});
    let filename=name(index);
    if a.root.join(&filename).try_exists()?{
        let body=checked(a,&filename,DOMAIN,b)?;
        if body["intent"]!=intent{return Err("E_STALE: different historical production check".into())}
        return proof(&body,true)
    }
    let started=format!("production-intent-{id}-{index}.json");
    let status=if a.root.join(&started).try_exists()?{
        if checked(a,&started,INTENT,b)?!=intent{return Err("E_STALE: historical intent changed".into())}
        "interrupted"
    }else{
        b.charge(6_400_000,0)?;
        a.new_file(&started,&a.envelope(INTENT,&intent)?,b)?;
        let outcome=result(q,a,allocation,contract,row,slot,false,b,flag);
        b.check()?;
        // A missing observation is not positive evidence of a regression
        // OR preservation. Terminalize that attempted slot without retry.
        outcome.unwrap_or("incomplete")
    };
    let body=json!({"intent":intent,"status":status,"resources":b.receipt()});
    b.charge(6_400_000,0)?;
    a.new_file(&filename,&a.envelope(DOMAIN,&body)?,b)?;
    proof(&body,false)
}

// An individual control is not a diagnosis. Never disclose intermediate
// outcomes to Android. A failure anywhere in the control chain invalidates
// both preservation AND regression claims, even on a stronger candidate.
fn combined(prior:&str,observation:&str)->Result<&'static str>{
    if !matches!(prior,"unchanged"|"control-drift"|"incomplete"|"interrupted"){
        return Err("E_INTEGRITY: invalid matched prefix".into())
    }
    if prior=="interrupted"||observation=="interrupted"{return Ok("interrupted")}
    if prior=="incomplete"||observation=="incomplete"{return Ok("incomplete")}
    if prior=="control-drift"||observation=="control-drift"{return Ok("control-drift")}
    match observation{
        "unchanged"=>Ok("unchanged"),"changed"=>Ok("changed"),"regression"=>Ok("regression"),
        _=>Err("E_INTEGRITY: invalid matched observation".into())
    }
}

/// One call per originally authorized slot, one immutable signed intent and
/// terminal edge per slot. The next edge checks its immediate predecessor;
/// the first also checks the previous row's terminal status. A lost Android
/// cursor can recover any prefix without re-executing a started operation.
fn matched(q:&Value,check:&Value,a:&Authority,allocation:&Allocation,contract:&Contract,row:&Value,
           index:usize,stride:usize,certificate:&str,b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<Next>{
    let id=&allocation.id;
    let arm=usize::try_from(check["arm"].as_u64().ok_or("E_TYPE: matched arm ordinal")?)?;
    if arm>=stride||check["arms"]!=stride||check.get("prefix").is_none()||check.get("previous").is_none(){
        return Err("E_SCOPE: exact matched arm and chain required".into())
    }
    let slot=index.checked_mul(stride).and_then(|v|v.checked_add(arm)).ok_or("E_LIMIT: matched slot")?;
    let name=|n:usize|format!("production-matrix-replay-{id}-{n}.json");
    let mut previous=Value::Null;
    let mut prefix=Value::Null;
    let mut controls="unchanged".to_owned();
    if slot>0{
        let prior=checked(a,&name(slot-1),EDGE,b)?;
        let at=&prior["intent"];
        if at["allocation"]!=id.as_str()||at["certificate"]!=certificate||at["candidateSha256"]!=contract.candidate_sha256||
            at["slot"]!=slot-1||at["index"]!=(slot-1)/stride||at["arm"]!=(slot-1)%stride||at["arms"]!=stride||
            at["historical"]!=true||prior["status"]=="regression"{
            return Err("E_SCOPE: changed or stopped matched replay chain".into())
        }
        let digest=json!(operative::digest(EDGE,&prior)?);
        if arm==0{
            previous=digest;
        }else{
            previous=at["previous"].clone();
            prefix=digest;
            controls=operative::field(&prior,"status")?.to_owned();
            combined(&controls,"unchanged")?;
        }
    }
    if check["previous"]!=previous||check["prefix"]!=prefix{
        return Err("E_INTEGRITY: discontinuous matched replay".into())
    }
    let control=arm+1<stride;
    let side=if arm<stride/2{"baseline"}else{"candidate"};
    let intent=json!({"allocation":id,"certificate":certificate,"candidateSha256":contract.candidate_sha256,
        "index":index,"slot":slot,"arm":arm,"arms":stride,"historical":true,
        "producer":q["target"][side],"dependencies":dependencies(slot,stride),
        "previous":previous,"prefix":prefix});
    let filename=name(slot);
    let cached=a.root.join(&filename).try_exists()?;
    let body=if cached{
        let signed=checked(a,&filename,EDGE,b)?;
        if signed["intent"]!=intent{return Err("E_STALE: changed matched replay".into())}
        signed
    }else{
        let started=format!("production-matrix-intent-{id}-{slot}.json");
        let observation=if a.root.join(&started).try_exists()?{
            if checked(a,&started,START,b)?!=intent{return Err("E_STALE: changed matched intent".into())}
            "interrupted"
        }else{
            b.charge(6_400_000,0)?;
            a.new_file(&started,&a.envelope(START,&intent)?,b)?;
            let attempted=result(q,a,allocation,contract,row,slot,control,b,flag);
            b.check()?;
            attempted.unwrap_or("incomplete")
        };
        let status=combined(&controls,observation)?;
        let body=json!({"intent":intent,"status":status,"resources":b.receipt()});
        b.charge(6_400_000,0)?;
        a.new_file(&filename,&a.envelope(EDGE,&body)?,b)?;
        body
    };
    let status=if control{"continuing"}else{operative::field(&body,"status")?};
    Ok(Next::Progress(json!({"schema":"asterion.retired-production-matrix/1","allocation":id,
        "certificate":certificate,"candidateSha256":contract.candidate_sha256,"index":index,
        "arm":arm,"arms":stride,"receipt":operative::digest(EDGE,&body)?,"historical":true,
        "status":status,"cached":cached,"published":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test] fn changed_bytes_do_not_equal_measured_regression(){
        assert_eq!(verdict(true,0.3,0.3,false),"changed");
        assert_eq!(verdict(true,0.1,0.3,false),"changed");
        assert_eq!(verdict(false,0.2,0.3,false),"regression");
        assert_eq!(verdict(true,0.4,0.3,false),"regression");
        assert_eq!(verdict(true,0.3,0.3,true),"unchanged");
    }
    #[test] fn every_matched_control_must_reproduce_before_either_verdict(){
        for outcome in ["regression","unchanged","changed"]{
            assert_eq!(combined("unchanged",outcome).unwrap(),outcome);
            for failure in ["interrupted","incomplete","control-drift"]{
                let first=combined("unchanged",failure).unwrap();
                let next=combined(first,"unchanged").unwrap();
                assert_eq!(combined(next,outcome).unwrap(),failure);
            }
        }
        assert!(combined("regression","unchanged").is_err());
        assert!(combined("changed","unchanged").is_err());
        assert!(combined("unchanged","unsupported").is_err());
    }
}
