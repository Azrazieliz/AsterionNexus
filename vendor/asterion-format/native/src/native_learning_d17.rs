//! D17's independently frozen worked cohort uses the ordinary signed lessons,
//! retained native measurement files, E09 induction and protected learning cycle.
//! This enrollment does not promote or supply missing empirical measurements.
use super::*;

const KKT:&str="native-weighted-projection-optimality";

fn scope(plan:&Value)->Option<&Value>{plan.get("workedD17")}
pub(super) const WORKED_CHECK:&str="native-d17-worked-affine";
pub(super) const RANK_MARKER:&str="owned-affine-projection-conflict-or-unresolved-rank";
const WORKED_ROLES:[&str;4]=["numeric","redundant","conflict","unseen"];

pub(super) fn case_role(case:&Value)->Result<Option<&str>>{
    match case.get("workedD17Case"){
        None=>Ok(None),
        Some(value)=>value.as_str().filter(|v|WORKED_ROLES.contains(v)).map(Some)
            .ok_or_else(||"E_EVIDENCE: exact scoped D17 worked-case role".into()),
    }
}

fn worked_cases<'a>(plan:&'a Value,b:&mut Budget<'_>)->Result<BTreeMap<&'a str,&'a Value>>{
    let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;
    let mut cases=BTreeMap::new();let mut sources=BTreeSet::new();let mut groups=BTreeSet::new();
    for phase in ["development","sealed"]{
        for case in plan[phase]["cases"].as_array().ok_or("E_EVIDENCE: exact D17 independent case roster")?{
            let Some(role)=case_role(case)?else{continue;};
            b.branch()?;
            if scope(plan).is_none()||phase!="sealed"||cases.insert(role,case).is_some()||
                case.get("candidateDomainRejection").is_some()||case.get("rankBoundary").is_some()||
                case.get("runtimePair").is_some()||case["projectionOptimality"].as_object().is_none_or(|v|v.len()!=8)||
                !groups.insert(operative::field(case,"independentGroup")?){
                return Err("E_EVIDENCE: distinct independently sealed D17 worked cases and measured KKT roles required".into());
            }
            let source=observation::source_groups(&partition,operative::field(case,"evidenceId")?,b)?;
            if !source.is_disjoint(&sources){
                return Err("E_EVIDENCE: D17 worked truth cannot reuse the same independent lineage".into());
            }
            sources.extend(source);
        }
    }
    if scope(plan).is_some()&&(cases.len()!=WORKED_ROLES.len()||cases["unseen"]["untouchedRelatedTask"]!=true){
        return Err("E_EVIDENCE: protected release needs numeric, redundant, conflict, and unseen D17 worked cases".into());
    }
    Ok(cases)
}

fn selected<'a>(scope:&Value,role:&str,value:&'a Value)->Result<&'a Value>{
    let pointer=operative::field(scope,role)?;
    if !pointer.starts_with('/')||pointer.len()>4096{return Err("E_EVIDENCE: D17 actual role selector".into());}
    value.pointer(pointer).ok_or_else(||"E_EVIDENCE: D17 native role was not actually observed".into())
}
fn vector(value:&Value,slots:usize)->Result<Vec<f64>>{
    value.as_array().filter(|v|v.len()==slots).ok_or_else(||"E_EVIDENCE: exact bounded D17 vector axes".into())
        .and_then(|row|row.iter().map(finite).collect())
}

/// Check the literal D17 experiment with independent arithmetic, not
/// solver state/rank labels. Its single physical equality is represented
/// with an inert zero row to exercise the exact same fixed-axis paired
/// mechanism as the redundant and conflicting two-row cases.
pub(super) fn measured_case(role:&str,case:&Value,input:&Value,candidate:&Value,projection:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.charge(1024,0)?;
    let scope=&case["projectionOptimality"];
    for field in ["maximumFeasibility","maximumStationarity"]{
        if !(0.0..=1e-10).contains(&finite(&scope[field])?){
            return Err("E_EVIDENCE: insufficient frozen D17 KKT tolerance".into());
        }
    }
    let initial=vector(selected(scope,"initial",input)?,2)?;
    let weights=vector(selected(scope,"weights",input)?,2)?;
    let right=vector(selected(scope,"rightHand",input)?,2)?;
    let rows=selected(scope,"relations",input)?.as_array().filter(|rows|rows.len()==2)
        .ok_or("E_EVIDENCE: exact bounded D17 relation matrix")?;
    let a=vector(&rows[0],2)?;let z=vector(&rows[1],2)?;
    if weights.iter().any(|w|*w<=0.0)||a.iter().chain(z.iter()).chain(right.iter()).any(|x|x.abs()>1e6)||
        a.iter().all(|x|x.abs()<1e-6){
        return Err("E_EVIDENCE: D17 must observe finite positive weights and nontrivial bounded constraints".into());
    }
    let kkt=projection["independentlyOptimalUnderFrozenTolerance"]==true;
    let observed_work=candidate["observedWork"].as_u64().is_some_and(|n|n>0);
    let common=observed_work&&candidate["domainRejection"].is_null()&&candidate["invocation"]["validatedPure"]==true&&kkt;
    let relation=[1.0,-1.0];
    let certified=match role{
        "numeric"=>{
            let solution=vector(selected(scope,"solution",candidate)?,2)?;
            let multipliers=vector(selected(scope,"multipliers",candidate)?,2)?;
            let close=|measured:f64,expected:f64|(measured-expected).abs()<=1e-10;
            common&&initial==[0.03,0.01]&&weights==[4.0,1.0]&&a==relation&&z==[0.0,0.0]&&right==[0.01,0.0]&&
                close(solution[0],0.028)&&close(solution[1],0.018)&&close(multipliers[0],0.008)&&
                close(multipliers[1],0.0)&&close(finite(&projection["weightedChangeCost"])?,0.00004)
        }
        "redundant"|"conflict"=>{
            // A signed power-of-two row scaling is exact in this bounded
            // normal range; no candidate-reported rank or conflict is used.
            let factor=[-2.0,-1.0,1.0,2.0].into_iter().find(|factor|
                (0..2).all(|i|z[i]==*factor*a[i]&&(a[i]==0.0||a[i].abs()>=1e-100)));
            if let Some(factor)=factor{
                let stored=factor*right[0];
                if role=="redundant"{common&&stored==right[1]}
                else{(stored-right[1]).abs()>=1e-7&&observed_work&&candidate["invocation"].is_null()&&
                    candidate["domainRejection"]==json!({"code":"E_PREDICATE","marker":RANK_MARKER,"observed":true})}
            }else{false}
        }
        "unseen"=>{
            let det=a[0].mul_add(z[1],-(a[1]*z[0]));
            common&&case["untouchedRelatedTask"]==true&&det.is_finite()&&det.abs()>=1e-7
        }
        _=>return Err("E_EVIDENCE: unsupported D17 worked case role".into()),
    };
    let mut observation=json!({"caseRole":role,"independentlyEstablished":certified});
    if role=="numeric"&&certified{
        observation["workedExample"]=json!({
            "weighted_contact_solution_metres":selected(scope,"solution",candidate)?,
            "weighted_change_cost":[projection["weightedChangeCost"]],
            "worked_multiplier":selected(scope,"multipliers",candidate)?[0]
        });
    }
    Ok(observation)
}

fn cohorts(scope:&Value)->Result<BTreeSet<String>>{
    let names=&scope["experienceFamilies"];
    if !names.as_object().is_some_and(|fields|fields.len()==3){
        return Err("E_EVIDENCE: exact D17 cloth, articulated prop and skin attachment cohorts".into());
    }
    let mut families=BTreeSet::new();
    for role in ["clothAnchor","articulatedProp","skinAttachment"]{
        let name=operative::field(names,role)?;
        if name.is_empty()||!families.insert(name.to_owned()){
            return Err("E_EVIDENCE: distinct D17 retained experience families required".into());
        }
    }
    Ok(families)
}
pub(super) fn validate_plan(plan:&Value,b:&mut Budget<'_>)->Result<()>{
    let cases=worked_cases(plan,b)?;
    let Some(scope)=scope(plan)else{
        if !cases.is_empty()||plan["releasePolicy"]["exact_checks"].as_array().is_some_and(|keys|keys.iter().any(|key|key==WORKED_CHECK)){
            return Err("E_EVIDENCE: D17 exact release check requires the independently enrolled scope".into());
        }
        return Ok(());
    };
    if !scope.as_object().is_some_and(|fields|fields.len()==4)||
        scope["schema"]!="asterion.worked-d17/1"||plan["provider"]["derivative"]!="E09"||
        !operative::field(&plan["provider"],"operation")?.starts_with("construct/file/E09/")||
        plan["releasePolicy"]["exact_checks"].as_array().is_none_or(|keys|!(keys.iter().any(|key|key==KKT)&&keys.iter().any(|key|key==WORKED_CHECK))){
        return Err("E_EVALUATION: D17 requires actual E09 native-file induction and protected KKT evaluation".into());
    }
    if operative::field(scope,"mechanism")?.is_empty(){return Err("E_EVIDENCE: exact D17 observed mechanism identity".into());}
    let families=cohorts(scope)?;
    let records=scope["records"].as_array().filter(|v|(2..=64).contains(&v.len()))
        .ok_or("E_EVIDENCE: bounded exact D17 source roots and grants")?;
    let mut roots=BTreeSet::new();
    let mut names=BTreeSet::new();
    for record in records{
        b.branch()?;
        let root=operative::field(record,"root")?;
        if Digest::from_str(root)?.to_string()!=root||!roots.insert(root)||
            !names.insert(operative::field(record,"grant")?)||!record.as_object().is_some_and(|fields|fields.len()==2){
            return Err("E_EVIDENCE: exact independent D17 signed record roster".into());
        }
    }
    if !cases["unseen"]["family"].as_str().is_some_and(|family|!families.contains(family)){
        return Err("E_EVIDENCE: D17 held-out KKT must exercise an unremembered contact family".into());
    }
    Ok(())
}
pub(super) fn validate_episodes(plan:&Value,families:&BTreeSet<String>)->Result<()>{
    if let Some(scope)=scope(plan){
        let required=cohorts(scope)?;
        if !required.is_subset(families){
            return Err("E_EVIDENCE: D17 requires actual remembered cloth, prop and skin attachment episodes".into());
        }
        let sealed=plan["sealed"]["cases"].as_array().ok_or("E_EVIDENCE: D17 sealed cases")?;
        if !sealed.iter().any(|case|case["workedD17Case"]=="unseen"&&case.get("projectionOptimality").is_some_and(Value::is_object)&&
            case["family"].as_str().is_some_and(|family|!families.contains(family))){
            return Err("E_EVIDENCE: D17 independent held-out contact must remain outside all remembered families".into());
        }
    }
    Ok(())
}
pub(super) fn retained_sources(session:&NativeSession,plan:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<Value>>{
    let Some(scope)=scope(plan)else{return Ok(None);};
    let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;
    let mut withheld=BTreeSet::new();
    for id in &partition.sealed{
        withheld.extend(observation::source_groups(&partition,id,b)?);
    }
    let records=session.creator_learning_measurements(&scope["records"],&withheld,b,cancel)?;
    let records_array=records.as_array().ok_or("E_INTEGRITY: reopened D17 measurement records")?;
    let mut expected=BTreeSet::new();
    let mut measurement_roots=BTreeSet::new();
    let mut declarations=0;
    for record in records_array{
        b.branch()?;
        expected.insert(operative::field(record,"root")?.to_owned());
        if let Some(declaration)=crate::native_program::mechanism_induction::declaration(record)?{
            if declaration["schema"]!="asterion.mechanism-measurement-plan/1"||
                declaration["mechanism"]!=scope["mechanism"]||declaration["derivative"]!="E09"{
                return Err("E_EVIDENCE: D17 requires a signed extraction plan for the exact mechanism, not authored equations or raw asserted targets".into());
            }
            declarations+=1;
            measurement_roots.extend(crate::native_program::mechanism_induction::measurement_roots(declaration,b)?);
        }
    }
    if declarations==0||measurement_roots.is_empty()||!measurement_roots.is_subset(&expected){
        return Err("E_EVIDENCE: admitted D17 source records do not close the signed measurement extraction plan".into());
    }
    Ok(Some(records))
}
pub(super) fn verify_induction(plan:&Value,result:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(scope)=scope(plan)else{return Ok(());};
    let actual=result["nativeCandidate"]["construction"]["inducedMechanisms"].as_array()
        .ok_or("E_INCOMPLETE: actual E09 D17 portable native mechanism candidate")?;
    let mut matching=actual.iter().filter(|law|law["witness"]["mechanism"]==scope["mechanism"]);
    let candidate=matching.next().ok_or("E_INCOMPLETE: D17 measured law was not constructed")?;
    let witness=&candidate["witness"];
    let rows=witness["measurements"].as_array().ok_or("E_EVIDENCE: actual D17 affine measurements")?;
    let mut roles=BTreeSet::new();let mut rank_aware=0usize;
    for row in rows{
        b.branch()?;
        if row["grammar"]=="weighted-affine-kkt"&&row["simpleHypothesisFalsifiedOnSelection"]==true{
            roles.insert(operative::field(row,"role")?);
            if row["selected"]=="inverse-cost-rank-aware-row-basis"&&row["positionAxes"]==2&&row["relationAxes"]==2{rank_aware+=1;}
        }
    }
    let roots:BTreeSet<String>=serde_json::from_value(witness["measurementSourceRoots"].clone())?;
    let declarations:BTreeSet<String>=serde_json::from_value(witness["sourceRoots"].clone())?;
    let read: BTreeSet<&str>=roots.iter().chain(declarations.iter()).map(String::as_str).collect();
    let frozen=scope["records"].as_array().ok_or("E_EVIDENCE: frozen D17 records")?.iter()
        .map(|r|operative::field(r,"root")).collect::<Result<BTreeSet<_>>>()?;
    let target_mechanism=operative::field(candidate,"mechanism")?;
    if matching.next().is_some()||read!=frozen||roles.len()<2||rows.len()!=rank_aware||
        witness["abstractions"]["factorizationPerformedOncePerInvocation"]!=true||
        witness["measurementBindings"].as_array().is_none_or(Vec::is_empty)||
        result["nativeCandidate"]["records"]["mechanisms"].get(target_mechanism).is_none(){
        return Err("E_EVIDENCE: D17 candidate does not bind independent original extraction, measured discrimination, and the shared native weighted affine solve".into());
    }
    let enrolled=plan["development"]["cases"].as_array().ok_or("E_EVIDENCE: actual D17 development cases")?.iter()
        .chain(plan["sealed"]["cases"].as_array().ok_or("E_EVIDENCE: actual D17 protected cases")?);
    for case in enrolled.filter(|case|case.get("projectionOptimality").is_some()){
        b.branch()?;
        let operation=operative::field(case,"operation")?;
        if result["nativeCandidate"]["exports"][operation]["object"]!=target_mechanism{
            return Err("E_EVIDENCE: frozen D17 KKT case does not invoke the actual induced native law".into());
        }
    }
    Ok(())
}

fn active_file(session:&NativeSession,state:&Value,b:&mut Budget<'_>)->Result<()>{
    let revision=operative::field(&state["candidate"],"revision")?;
    let owner=operative::field(state,"owner")?;
    if session.source.namespace()!=owner||session.source.revision()!=revision||
        session.source.reader.commit().manifest_digest.to_string()!=state["candidate"]["manifestChunk"]{
        return Err("E_STALE: open the exact currently released D17 signed file".into());
    }
    if let Some(publication)=&session.publication{
        let live=operative::transactions::Journal::open_readonly(&publication.journal)?.current_bounded(b)?;
        if live!=publication.vector||live.heads.get(owner).map(String::as_str)!=Some(revision)||
            state["publication"]["transaction"].as_str().is_some_and(|txn|live.transaction.as_deref()!=Some(txn)){
            return Err("E_STALE: released D17 common head changed before its independent ordinary invocation".into());
        }
    }else{
        if state["publication"]["reviewedLogicalClosurePreserved"]==true{
            return Err("E_PERMISSION: released D17 logical branch must be reopened through its common publication authority".into());
        }
        let reader=memory::open_reader(&session.path,None,false,&session.trust,0,b)?;
        if reader.revision().to_string()!=revision||reader.commit().manifest_digest.to_string()!=state["candidate"]["manifestChunk"]{
            return Err("E_STALE: ordinary D17 live file does not serve the independently reviewed revision".into());
        }
    }
    Ok(())
}

pub(super) fn reuse(session:&NativeSession,work:&Work,configuration:&Value,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
    let id=operative::field(q,"cycle")?;
    let owner=session.source.namespace();
    let pin=work.current_pin(b)?.ok_or("E_UNAVAILABLE: actual signed D17 release cycle")?;
    if q["stateDigest"]!=pin{return Err("E_STALE: exact owner-retained D17 release checkpoint required".into());}
    let state=work.load_pin(&pin,owner,&session.trust,b)?;
    if state["phase"]!="published"||state["canonicalPublication"]!=true||state["publication"]["published"]!=true||
        state["publication"]["revision"]!=state["candidate"]["revision"]||state["publication"]["namespace"]!=owner||
        state["initialExperiment"].is_object(){
        return Err("E_EVALUATION: D17 active reuse requires actual protected and owner-authorized publication".into());
    }
    let bytes=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
    let _memory=session.reserve_external(bytes)?;
    let (plan,digest,diagnostic_action)=session.cycle_plan(configuration,b)?;
    if state["planDigest"]!=digest||state["plan"]!=plan||scope(&plan).is_none()||
        &state["diagnosticAction"]!=diagnostic_action.as_ref().unwrap_or(&Value::Null){
        return Err("E_EVALUATION: current independently owned D17 plan differs from the signed release".into());
    }
    let _plan=session.reserve_external(crate::native_program::value_bytes(&plan,b.limits.memory_bytes,0)?)?;
    let cases=worked_cases(&plan,b)?;
    let unseen=cases.get("unseen").copied().ok_or("E_EVIDENCE: exact protected D17 later-use operation")?;
    let numeric=cases.get("numeric").copied().ok_or("E_EVIDENCE: exact protected D17 public worked example")?;
    let batch=observation::batch(&plan,&state,b)?;
    let numbers=state["sealedResults"].as_array().and_then(|rows|rows.iter().find(|row|row["case"]==numeric["id"]))
        .and_then(|row|row["workedD17"].get("workedExample")).filter(|example|example.is_object())
        .ok_or("E_EVIDENCE: D17 public worked numbers were not measured on the accepted candidate")?;
    if batch["exact_results"][WORKED_CHECK]!=true||batch["exact_results"][KKT]!=true{
        return Err("E_EVIDENCE: release never established the actual scoped D17 independent instruments".into());
    }
    let batch:operative::evolution::EvaluationBatch=serde_json::from_value(batch)?;
    let mut unsigned=serde_json::to_value(batch)?;
    unsigned.as_object_mut().ok_or("E_INTEGRITY: actual D17 evaluation batch")?.remove("signature");
    let digest=operative::digest("evaluation-batch",&unsigned)?;
    let review=session.cycle_authority(configuration,&plan,&state,"review",b,json!({}))?;
    let body=&review["review"]["body"];
    if review["reviewDigest"]!=state["review"]["reviewDigest"]||body["scope"]!=plan["scope"]||
        body["namespace"]!=owner||body["allocation"]!=id||body["baseline"]!=state["baseline"]||
        body["candidate"]!=state["candidate"]["revision"]||
        body["batchDigest"]!=digest||
        body["decision"]["status"]!="eligible_for_authorized_atomic_promotion"{
        return Err("E_EVALUATION: exact independent review does not authorize this released D17 experiment".into());
    }
    active_file(session,&state,b)?;
    let mut result=session.learning_d17_operate_released(configuration,&plan,&state,unseen,b,cancel)?;
    active_file(session,&state,b)?;
    result["protocol"]=json!("asterion.worked-d17-reuse/1");
    result["cycle"]=json!(id);result["stateDigest"]=json!(pin);result["reviewDigest"]=review["reviewDigest"].clone();
    result["workedExample"]=numbers.clone();
    result["sealedDetailsExposed"]=json!(false);result["canonicalWrite"]=json!(false);
    b.output(&result)?;result["budget"]=b.receipt();
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn unremembered_d17_evidence_cannot_be_filled_by_a_case_label(){
        let mut plan=json!({"workedD17":{"experienceFamilies":{"clothAnchor":"cloth","articulatedProp":"prop","skinAttachment":"skin"}},
            "sealed":{"cases":[{"family":"unseen","workedD17Case":"unseen","projectionOptimality":{}}]}});
        let all=BTreeSet::from(["cloth".to_owned(),"prop".to_owned(),"skin".to_owned()]);
        assert!(validate_episodes(&plan,&all).is_ok());
        let missing=BTreeSet::from(["cloth".to_owned(),"prop".to_owned()]);
        assert!(validate_episodes(&plan,&missing).is_err());
        plan["sealed"]["cases"][0]["family"]=json!("cloth");
        assert!(validate_episodes(&plan,&all).is_err());
    }
}
