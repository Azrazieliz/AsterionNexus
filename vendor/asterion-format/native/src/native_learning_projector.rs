//! Exact retained D17 induction -> ordinary same-file owned D18 projector.
use super::*;

pub(super) const PROJECTOR:&str="creator.contact.project-affine-rows";
const CONTRACT:&str="asterion.creator.contact-project-affine-rows/1";
const D18_CHECK:&str="native-d18-alternative-projector";
const KKT:&str="native-weighted-projection-optimality";

fn frozen<'a>(plan:&'a Value,key:&str,count:usize)->Result<Option<&'a Value>>{
    match plan.get(key){
        None=>Ok(None),
        Some(x)if x.as_object().is_some_and(|o|o.len()==count)=>Ok(Some(x)),
        _=>Err("E_EVIDENCE: exact independently frozen learned projector scope".into()),
    }
}
pub(super) fn requires_d18(plan:&Value)->bool{
    plan["releasePolicy"]["exact_checks"].as_array().is_some_and(|keys|keys.iter().any(|key|key==D18_CHECK))
}

pub(super) fn check_plan(plan:&Value)->Result<()>{
    if let Some(scope)=frozen(plan,"workedD17ProjectorBridge",2)?{
        if plan.get("workedD17").is_none(){return Err("E_EVIDENCE: shared projector only wraps actual independently measured D17 induction".into());}
        binding(scope)?;
    }
    let d18=frozen(plan,"d18InducedProjector",4)?;
    if requires_d18(plan)!=d18.is_some(){
        return Err("E_EVIDENCE: D18 review must bind the actual prior signed D17 learned projector, not a numerically similar export".into());
    }
    if let Some(scope)=d18{
        let (operation,_)=binding(scope)?;
        identifier(operative::field(scope,"d17Cycle")?)?;
        Digest::from_str(operative::field(scope,"d17StateDigest")?)?;
        if !plan["releasePolicy"]["exact_checks"].as_array().is_some_and(|keys|keys.iter().any(|key|key==KKT)){
            return Err("E_EVIDENCE: D18 must retain independently measured actual use of the learned D17 law".into());
        }
        for phase in ["development","sealed"]{
            if plan[phase]["cases"].as_array().is_none_or(|rows|!rows.iter().any(|case|
                case["operation"]==operation&&case.get("projectionOptimality").is_some_and(Value::is_object)&&
                case.get("candidateDomainRejection").is_none())){
                return Err("E_EVIDENCE: exact original learned D17 output must operate on both D18 arms in development and protected replay".into());
            }
        }
    }
    Ok(())
}

fn binding(scope:&Value)->Result<(&str,&str)>{
    let operation=operative::field(scope,"learnedOperation")?;
    let archive=operative::field(scope,"archiveObject")?;
    if operation.is_empty()||operation.len()>256||operation==PROJECTOR||operation=="asterion.profile"||SemanticId::from_str(archive)?.to_string()!=archive{
        return Err("E_EVIDENCE: distinct exact archived D17 operator and its retained induction record".into());
    }
    Ok((operation,archive))
}

fn constant(value:Value)->Value{json!({"op":"const","value":value})}
fn replace_row(value:&mut Value,namespace:&str,count:&mut usize,b:&mut Budget<'_>,depth:u32)->Result<()>{
    b.branch()?;
    if depth>b.limits.depth.min(96){return Err("E_LIMIT: exact learned projector adapter depth".into());}
    if value["op"]=="const"{return Ok(());}
    if value["op"]=="linear.rowProjection"{
        *count+=1;
        if *count!=1||value["rankTolerance"]!=1e-10||value["residualTolerance"]!=1e-12||value.get("adaptiveSchur").is_some(){
            return Err("E_EVIDENCE: exact pure D17 affine closure must have one original stable row solve".into());
        }
        let matrix=value["rows"].take();let rhs=value["right"].take();
        let weights=value.as_object_mut().ok_or("E_TYPE: actual learned row solver")?.remove("weightMatrix").unwrap_or_else(||constant(Value::Null));
        *value=json!({"op":"get","path":"/result","value":{"op":"native.invoke","request":{"op":"record","fields":{
            "namespace":constant(json!(namespace)),"revision":constant(json!("self")),
            "operation":constant(json!(PROJECTOR)),"expectedContract":constant(json!(CONTRACT)),
            "inputs":{"op":"record","fields":{"matrix":matrix,"rightHand":rhs,"weightMatrix":weights}}}}}});
        return Ok(());
    }
    if let Some(obj)=value.as_object_mut(){for v in obj.values_mut(){replace_row(v,namespace,count,b,depth+1)?;}}
    else if let Some(rows)=value.as_array_mut(){for v in rows{replace_row(v,namespace,count,b,depth+1)?;}}
    Ok(())
}
fn delegate_learned_row(body:&mut Value,namespace:&str,b:&mut Budget<'_>)->Result<()>{
    let mut count=0;replace_row(body,namespace,&mut count,b,0)?;
    if count!=1{return Err("E_EVIDENCE: cannot substitute an unrelated D17 operator with no shared solve".into());}
    Ok(())
}
fn adapter(pure:&Value,archive:&str,namespace:&str,b:&mut Budget<'_>)->Result<Value>{
    use crate::native_program::mechanism_induction::expanded_induced_body;
    if pure["induction"]["schema"]!="asterion.induced-mechanism/1"||
        pure["induction"]["abstractions"]["factorizationPerformedOncePerInvocation"]!=true||
        pure["functions"].as_object().is_none_or(|rows|!rows.is_empty())||
        pure["induction"]["constructionReplays"].as_array().is_none_or(Vec::is_empty){
        return Err("E_EVIDENCE: actual shared retained D17 affine induction required".into());
    }
    let mut body=expanded_induced_body(pure,b)?;
    if pure["body"]!=body{return Err("E_INTEGRITY: learned operator does not retain its exact shared native expression".into());}
    delegate_learned_row(&mut body,namespace,b)?;
    let mut result=pure.clone();
    let map=result.as_object_mut().ok_or("E_TYPE: actual archived affine program")?;
    map.remove("induction");
    result["body"]=body;
    result["retainedAffineInduction"]=json!({"object":archive,"expandedBodyDigest":pure["induction"]["expandedBodyDigest"],
        "operativeProjector":PROJECTOR,"operativeContract":CONTRACT});
    Ok(result)
}

fn export_program(source:&PackageSnapshot,operation:&str,b:&mut Budget<'_>)->Result<(String,String,Value,Value)>{
    let export=source.reader.manifest().manifest.exports.get(operation).ok_or("E_UNAVAILABLE: actual signed shared projector export")?;
    let id=export.object.to_string();
    let row=source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: actual file-owned projector mechanism")?;
    let program=operative::field(&row["payload"],"program")?.to_owned();
    let program_row=source.record("objects",&program,b)?.ok_or("E_INCOMPLETE: actual signed projector program object")?;
    if row["payload"]["contract"]["effects"]!=json!([])||program_row["id"]!=program||program_row["type"]!="owned:native-program"{
        return Err("E_EVIDENCE: actual pure signed file-owned projector contract and typed program".into());
    }
    Ok((id,program,row,program_row))
}

pub(super) fn materialize_d17(session:&NativeSession,plan:&Value,native:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let Some(scope)=frozen(plan,"workedD17ProjectorBridge",2)?else{return Ok(None);};
    let (operation,archive)=binding(scope)?;
    if SemanticId::from_str(archive)?.namespace.to_string()!=session.source.namespace()||
        session.source.record("objects",archive,b)?.is_some()||native["records"]["objects"].get(archive).is_some(){
        return Err("E_CONFLICT: exact unused independently enrolled owner-local archival identity required".into());
    }
    let (projector_id,_,mechanism,stable)=export_program(&session.source,PROJECTOR,b)?;
    let mut stable_body=stable["payload"]["body"].clone();
    if mechanism["payload"]["contract"]["id"]!=CONTRACT||toggle_stable(&mut stable_body,b,0)?!=2||
        native["exports"].get(PROJECTOR).is_some()||native["records"]["mechanisms"].get(&projector_id).is_some()||
        native["records"]["objects"].get(operative::field(&stable,"id")?).is_some(){
        return Err("E_EVIDENCE: D17 adapter must use its already signed native stable helper unchanged".into());
    }
    let export=&native["exports"][operation];let owned_id=operative::field(export,"object")?;
    let actual=native.pointer("/construction/inducedMechanisms").and_then(Value::as_array)
        .and_then(|rows|rows.iter().find(|row|row["mechanism"]==owned_id))
        .ok_or("E_EVIDENCE: D17 bridge cannot substitute an authored lookalike for its operative learned export")?;
    let program=operative::field(actual,"program")?;
    let pure=&native["records"]["objects"][program];
    let row=&native["records"]["mechanisms"][owned_id];
    if row["payload"]["program"]!=program||pure["id"]!=program||
        pure["type"]!="owned:native-program"||pure["payload"]["induction"]!=actual["witness"]{
        return Err("E_INTEGRITY: measured E09 candidate does not bind the exact signed dispatch program".into());
    }
    let bytes=crate::native_program::value_bytes(native,b.limits.memory_bytes/4,0)?;
    b.charge(bytes.div_ceil(8)+1,0)?;
    let mut edited=native.clone();
    let mut retained=pure.clone();retained["id"]=json!(archive);
    edited["records"]["objects"][archive]=retained;
    edited["records"]["objects"][program]["payload"]=adapter(&pure["payload"],archive,session.source.namespace(),b)?;
    let roots=edited["exports"][operation]["closureRoots"].as_array_mut().ok_or("E_EVIDENCE: exact learned wrapper operative roots")?;
    roots.push(json!({"table":"objects","id":archive}));
    roots.push(json!({"table":"mechanisms","id":projector_id}));
    Ok(Some(edited))
}

fn toggle_stable(value:&mut Value,b:&mut Budget<'_>,depth:u32)->Result<usize>{
    b.branch()?;
    if depth>b.limits.depth.min(96){return Err("E_LIMIT: exact stable helper expression depth".into());}
    if value["op"]=="const"{return Ok(0);}
    if value["op"]=="linear.rowProjection"{
        if value["adaptiveSchur"]!=false||value["rankTolerance"]!=1e-10||value["residualTolerance"]!=1e-12{
            return Err("E_EVIDENCE: actual stable D17 low-level helper is not the fixed rank-aware projection".into());
        }
        value["adaptiveSchur"]=json!(true);return Ok(1);
    }
    let mut count=0;
    if let Some(obj)=value.as_object_mut(){for v in obj.values_mut(){count+=toggle_stable(v,b,depth+1)?;}}
    else if let Some(rows)=value.as_array_mut(){for v in rows{count+=toggle_stable(v,b,depth+1)?;}}
    Ok(count)
}

fn portable_binding(source:&PackageSnapshot,operation:&str,archive:&Value,helper:&Value,program:&Value,b:&mut Budget<'_>)->Result<()>{
    use crate::neutral::{closure::Closure,identity::DependencyClass};
    let closure=source.reader.manifest().manifest.exports.get(operation)
        .ok_or("E_UNAVAILABLE: actual learned portable export")?.closure;
    let limit=b.limits.memory_bytes/8;
    let chunk=source.reader.get_bounded(closure,limit,b.cancellation())?;
    b.charge((chunk.bytes.len()as u64).div_ceil(16)+1,chunk.bytes.len()as u64)?;
    if chunk.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: actual learned export closure kind".into());}
    let closure=Closure::from_bytes_bounded(&chunk.bytes,limit)?;
    for (record,kind) in [(archive,ChunkKind::OBJECT),(helper,ChunkKind::MECHANISM),(program,ChunkKind::OBJECT)]{
        let extent=crate::native_program::value_bytes(record,limit,0)?;
        b.charge(extent.div_ceil(16)+1,0)?;
        let bytes=cbor::encode(&native_value(record)?,Default::default())?;
        let expected=Digest::chunk(kind,&bytes);
        if !closure.roots.iter().any(|edge|edge.class==DependencyClass::Operative&&edge.target.digest==expected&&edge.target.kind==kind){
            return Err("E_INTEGRITY: learned portable export does not retain its exact archival law and current referenced helper bytes".into());
        }
    }
    Ok(())
}

fn exact_program_ref(program:&Value,b:&mut Budget<'_>)->Result<crate::neutral::closure::ChunkRef>{
    let extent=crate::native_program::value_bytes(program,b.limits.memory_bytes/8,0)?;
    b.charge(extent.div_ceil(16)+1,0)?;
    let bytes=cbor::encode(&native_value(program)?,Default::default())?;
    Ok(crate::neutral::closure::ChunkRef{digest:Digest::chunk(ChunkKind::OBJECT,&bytes),kind:ChunkKind::OBJECT,raw_bytes:bytes.len()as u64})
}

fn retarget_edges(closure:&mut crate::neutral::closure::Closure,prior:crate::neutral::closure::ChunkRef,
    next:crate::neutral::closure::ChunkRef,b:&mut Budget<'_>)->Result<bool>{
    use crate::neutral::identity::DependencyClass;
    let mut changed=false;
    for edge in &mut closure.roots{
        b.branch()?;
        if edge.target.digest!=prior.digest{continue;}
        if edge.target!=prior{return Err("E_INTEGRITY: wrong typed reference to exact predecessor projector bytes".into());}
        // Operative edges name the currently invoked code. Historical and
        // evidence edges deliberately keep the original immutable bytes.
        if edge.class==DependencyClass::Operative{edge.target=next;changed=true;}
    }
    Ok(changed)
}

fn updated_export_closure(source:&PackageSnapshot,name:&str,digest:Digest,prior:crate::neutral::closure::ChunkRef,
    next:crate::neutral::closure::ChunkRef,b:&mut Budget<'_>)->Result<Option<Vec<u8>>>{
    use crate::neutral::closure::Closure;
    let limit=b.limits.memory_bytes/8;
    let chunk=source.reader.get_bounded(digest,limit/4,b.cancellation())?;
    b.charge((chunk.bytes.len()as u64).div_ceil(16)+1,chunk.bytes.len()as u64)?;
    if chunk.kind!=ChunkKind::CLOSURE{return Err("E_INTEGRITY: signed D18 export closure kind".into());}
    let mut closure=Closure::from_bytes_bounded(&chunk.bytes,limit)?;
    if closure.operation!=name{return Err("E_INTEGRITY: signed D18 export closure operation mismatch".into());}
    if !retarget_edges(&mut closure,prior,next,b)?{return Ok(None);}
    Ok(Some(closure.bytes()?))
}

fn export_descriptor(prior:&crate::neutral::identity::Export,closure:Digest)->Result<Value>{
    Ok(json!({"object":prior.object.to_string(),"contract":prior.contract.to_string(),"policy":projection(&prior.policy)?,
        "closure":closure.to_string()}))
}

pub(super) fn propose_d18(session:&NativeSession,plan:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if !requires_d18(plan){return Ok(None);}
    let scope=frozen(plan,"d18InducedProjector",4)?.ok_or("E_EVIDENCE: actual D17 predecessor binding required")?;
    let (operation,archive)=binding(scope)?;
    let owner=session.source.namespace();
    let profile=session.source.reader.manifest().manifest.profile.ok_or("E_UNAVAILABLE: signed E09 source profile")?.to_string();
    if profile!="E09"{return Err("E_AUTHORITY: D18 may amend only the owning E09 file".into());}
    let profile_export=session.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_UNAVAILABLE: signed owning D18 profile")?;
    let identity=profile_export.object.to_string();
    let profile_row=session.source.record("objects",&identity,b)?.ok_or("E_UNAVAILABLE: actual owning D18 profile record")?;
    let (_,program,_,mut stable)=export_program(&session.source,PROJECTOR,b)?;
    let learned=export_program(&session.source,operation,b)?.3;
    let retained=session.source.record("objects",archive,b)?.ok_or("E_UNAVAILABLE: actual discovered D17 ancestor")?;
    if adapter(&retained["payload"],archive,owner,b)?!=learned["payload"]{
        return Err("E_EVIDENCE: D18 can propose only the exact existing operative D17 adapter and archive".into());
    }
    let prior=exact_program_ref(&stable,b)?;
    if toggle_stable(&mut stable["payload"]["body"],b,0)?!=2{
        return Err("E_EVIDENCE: exact two actual weighted and unweighted implementation calls required".into());
    }
    let next=exact_program_ref(&stable,b)?;
    let mut exports=serde_json::Map::new();let mut closure_chunks=Vec::new();let mut retained=0u64;
    let mut primary_changed=false;let mut linked_changed=false;
    for (name,export) in &session.source.reader.manifest().manifest.exports{
        b.branch()?;
        if let Some(bytes)=updated_export_closure(&session.source,name,export.closure,prior,next,b)?{
            use sha2::{Digest as _,Sha256};
            retained=retained.checked_add((bytes.len()as u64).saturating_mul(64)).and_then(|n|n.checked_add(4096))
                .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact D18 affected export closure storage")?;
            b.charge((bytes.len()as u64).div_ceil(8)+1,0)?;
            let digest=Digest::chunk(ChunkKind::CLOSURE,&bytes);
            let sum=format!("{:x}",Sha256::digest(&bytes));
            closure_chunks.push(json!({"kind":ChunkKind::CLOSURE.0,"bytes":bytes,
                "expectedSha256":sum,"expectedDigest":digest.to_string()}));
            exports.insert(name.clone(),export_descriptor(export,digest)?);
            primary_changed|=name==PROJECTOR;linked_changed|=name==operation;
        }
    }
    if !primary_changed||!linked_changed{
        return Err("E_INTEGRITY: exact D17 helper and operative learned export must physically depend on the replaced program".into());
    }
    // The ordinary candidate materializer needs the profile descriptor even
    // when its closure does not depend on the replaced program.
    if !exports.contains_key("asterion.profile"){
        exports.insert("asterion.profile".into(),export_descriptor(profile_export,profile_export.closure)?);
    }
    let profile_payload=&profile_row["payload"];
    let result=json!({"result":{"sourceRevision":session.source.revision(),"canonicalWrite":false,"acquisitionPerformed":false,
        "state":"unaccepted-same-owned-projector-substitution",
        "nativeCandidate":{"portableClosure":true,"namespace":owner,"derivative":profile,"profile_id":identity,
            "content":profile_payload["content"],"data":profile_payload["data"],"operations":profile_payload["operations"],
            "records":{"objects":{(identity.clone()):profile_row,(program):stable},"assertions":{},"relations":{},"mechanisms":{}},
            "exports":exports,"chunks":closure_chunks,"ownedRoots":[],"assetTransfers":[]}}});
    b.output(&result)?;Ok(Some(result))
}

pub(super) fn d18_candidate(session:&NativeSession,configuration:&Value,plan:&Value,state:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if !requires_d18(plan){return Ok(None);}
    let scope=frozen(plan,"d18InducedProjector",4)?.ok_or("E_EVIDENCE: actual D17 predecessor required before D18 can evaluate")?;
    let (operation,archive)=binding(scope)?;
    let owner=session.source.namespace();
    let prior=Work::open(configuration,operative::field(scope,"d17Cycle")?,false)?;
    let accepted=prior.load_pin(operative::field(scope,"d17StateDigest")?,owner,&session.trust,b)?;
    let evidence=&accepted["review"]["review"];let witness=&evidence["body"];
    let issuer=operative::field(evidence,"issuer")?;
    if issuer==owner||accepted["plan"]["evaluatorNamespace"]!=issuer||evidence["domain"]!="independent-review"||
        evidence["digest"]!=operative::digest("independent-review",witness)?||
        accepted["review"]["reviewDigest"]!=operative::digest("evaluator-record",evidence)?||
        witness["decision"]["status"]!="eligible_for_authorized_atomic_promotion"||
        witness["namespace"]!=owner||accepted["phase"]!="published"||accepted["publication"]["published"]!=true||
        accepted["publication"]["revision"]!=state["baseline"]||witness["candidate"]!=state["baseline"]||
        accepted["plan"]["workedD17ProjectorBridge"]!=json!({"learnedOperation":operation,"archiveObject":archive}){
        return Err("E_EVIDENCE: D18 predecessor did not retain the same independently accepted D17 operative bridge".into());
    }
    verify_statement(&session.trust,issuer,"independent-review",witness,&evidence["proof"])?;
    drop(accepted);
    let (old,_old)=session.cycle_child(&session.path,operative::field(state,"baseline")?,configuration,b)?;
    let candidate=&state["candidate"];
    let path=if matches!(state["phase"].as_str(),Some("published"|"rolled-back")){session.path.as_path()}
        else{Path::new(operative::field(candidate,"candidateFile")?)};
    let (new,_new)=session.cycle_child(path,operative::field(candidate,"revision")?,configuration,b)?;
    if old.source.namespace()!=owner||new.source.namespace()!=owner||
        new.source.reader.commit().manifest_digest.to_string()!=candidate["manifestChunk"]{
        return Err("E_INTEGRITY: exact D18 old/new signed package identity".into());
    }
    let pure=old.source.record("objects",archive,b)?.ok_or("E_EVIDENCE: independently accepted D17 archive has no actual retained body")?;
    if new.source.record("objects",archive,b)?.as_ref()!=Some(&pure){
        return Err("E_INTEGRITY: D18 changed the retained original learned law or evidence".into());
    }
    let derived=adapter(&pure["payload"],archive,owner,b)?;
    let (learned,_,wrapper_record,wrapper_program)=export_program(&old.source,operation,b)?;
    let (new_learned,_,new_wrapper_record,new_wrapper_program)=export_program(&new.source,operation,b)?;
    if wrapper_program["payload"]!=derived||learned!=new_learned||wrapper_record!=new_wrapper_record||wrapper_program!=new_wrapper_program{
        return Err("E_INTEGRITY: D18 must preserve the exact operative learned D17 wrapper and its measured contract".into());
    }
    let (helper,helper_program,helper_record,mut stable)=export_program(&old.source,PROJECTOR,b)?;
    let (new_helper,new_program,new_record,repaired)=export_program(&new.source,PROJECTOR,b)?;
    portable_binding(&old.source,operation,&pure,&helper_record,&stable,b)?;
    portable_binding(&new.source,operation,&pure,&new_record,&repaired,b)?;
    let prior_program=exact_program_ref(&stable,b)?;
    let next_program=exact_program_ref(&repaired,b)?;
    if helper_record["payload"]["contract"]["id"]!=CONTRACT||helper!=new_helper||helper_program!=new_program||helper_record!=new_record||
        toggle_stable(&mut stable["payload"]["body"],b,0)?!=2||stable!=repaired||
        state["writes"]!=json!([helper_program]){
        return Err("E_EVIDENCE: D18 actual candidate may replace only the same owned D17 row solver with its guarded alternative".into());
    }
    let oldm=&old.source.reader.manifest().manifest;let newm=&new.source.reader.manifest().manifest;
    if oldm.genesis!=newm.genesis||oldm.profile!=newm.profile||oldm.dependencies!=newm.dependencies||
        oldm.exports.len()!=newm.exports.len()||oldm.semantic_roots.iter().any(|(table,root)|table!="objects"&&newm.semantic_roots.get(table)!=Some(root))||
        newm.semantic_roots.iter().any(|(table,root)|table!="objects"&&oldm.semantic_roots.get(table)!=Some(root)){
        return Err("E_INTEGRITY: D18 exact helper substitution changed unrelated signed package authority".into());
    }
    for (name,prior) in &oldm.exports{
        b.branch()?;
        let next=newm.exports.get(name).ok_or("E_INTEGRITY: D18 lost an existing signed export")?;
        let expected=match updated_export_closure(&old.source,name,prior.closure,prior_program,next_program,b)?{
            Some(bytes)=>{
                b.charge((bytes.len()as u64).div_ceil(8)+1,0)?;
                let digest=Digest::chunk(ChunkKind::CLOSURE,&bytes);
                let actual=new.source.reader.get_bounded(digest,b.limits.memory_bytes/32,b.cancellation())?;
                b.charge((actual.bytes.len()as u64).div_ceil(16)+1,actual.bytes.len()as u64)?;
                if actual.kind!=ChunkKind::CLOSURE||actual.bytes!=bytes{
                    return Err("E_INTEGRITY: exact replaced dependency closure did not physically reopen".into());
                }
                digest
            },
            None=>prior.closure,
        };
        if prior.object!=next.object||prior.contract!=next.contract||prior.policy!=next.policy||next.closure!=expected{
            return Err("E_INTEGRITY: D18 changed more than the exact operative predecessor program references".into());
        }
    }
    Ok(Some(task_cache::projection_target_delta(oldm,newm,b)?))
}

pub(super) fn verify_case(session:&NativeSession,plan:&Value,operation:&str,inputs:&Value,actual:&Result<Value>,b:&mut Budget<'_>)->Result<()>{
    let bridge=plan.get("workedD17ProjectorBridge").or_else(||plan.get("d18InducedProjector"));
    let Some(bridge)=bridge else{return Ok(());};
    let (learned,archive)=binding(bridge)?;
    if learned!=operation{return Ok(());}
    let stored=session.source.record("objects",archive,b)?.ok_or("E_EVIDENCE: actual learned operative call omitted its retained independent original")?;
    let pure=&stored["payload"];
    let expected=crate::native_program::execute(pure,inputs,b,&mut |_,_,_,_|Err(
        "E_EFFECT: retained learned numerical induction must stay host-free".into()));
    let agrees=match (&expected,actual){
        (Ok(expected),Ok(actual))=>crate::native_program::mechanism_induction::independent_output_match(
            &pure["induction"]["measurementScope"]["outputs"],expected,&actual["result"],b)?,
        (Err(expected),Err(actual))=>crate::native_program::owned_predicate_marker(expected.as_ref()).is_some_and(|marker|
            crate::native_program::owned_predicate_marker(actual.as_ref())==Some(marker)),
        _=>false,
    };
    if !agrees{return Err("E_EVIDENCE: actual operative delegated learned law disagrees with its retained independently measured pure induction".into());}
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn delegated_row_is_exact_and_leaves_forms_and_metadata_unchanged()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let rows=json!({"op":"input","path":"/A"});
        let rhs=json!({"op":"input","path":"/b"});
        let weights=json!({"op":"input","path":"/W"});
        let solve=json!({"op":"linear.rowProjection","rows":rows,"right":rhs,"weightMatrix":weights,
            "rankTolerance":1e-10,"residualTolerance":1e-12});
        let metadata=constant(json!({"units":"m","example":solve,"evidence":"retain unchanged"}));
        let guard=constant(json!(true));
        let mut edited=json!({"op":"record","fields":{"metadata":metadata,
            "actual":{"op":"assert","condition":guard,"code":"D17-actual","value":solve}}});
        delegate_learned_row(&mut edited,"owning-e09",&mut b)?;
        let expected=json!({"op":"record","fields":{"metadata":metadata,
            "actual":{"op":"assert","condition":guard,"code":"D17-actual",
            "value":{"op":"get","path":"/result","value":{"op":"native.invoke","request":{"op":"record","fields":{
                "namespace":constant(json!("owning-e09")),"revision":constant(json!("self")),
                "operation":constant(json!(PROJECTOR)),"expectedContract":constant(json!(CONTRACT)),
                "inputs":{"op":"record","fields":{"matrix":rows,"rightHand":rhs,"weightMatrix":weights}}
            }}}}}}});
        assert_eq!(edited,expected);
        assert!(delegate_learned_row(&mut metadata.clone(),"owning-e09",&mut b).is_err());
        let mut duplicate=json!({"op":"record","fields":{"first":solve,"second":solve}});
        assert!(delegate_learned_row(&mut duplicate,"owning-e09",&mut b).is_err());
        let mut unrelated=solve.clone(); unrelated["rankTolerance"]=json!(1e-4);
        assert!(delegate_learned_row(&mut unrelated,"owning-e09",&mut b).is_err());
        Ok(())
    }

    #[test]
    fn exact_closure_retarget_keeps_replay_and_original_scopes()->Result<()>{
        use crate::neutral::{closure::{ChunkRef,Closure,Edge},identity::DependencyClass};
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let reference=|bytes:&[u8]|ChunkRef{digest:Digest::chunk(ChunkKind::OBJECT,bytes),
            kind:ChunkKind::OBJECT,raw_bytes:bytes.len()as u64};
        let old=reference(b"old");let new=reference(b"new");let untouched=reference(b"original evidence");
        let operative=|target,scope:&str|Edge{target,class:DependencyClass::Operative,scope:scope.into()};
        let replay=Edge{target:old,class:DependencyClass::Replay,scope:"unchanged history".into()};
        let evidence=Edge{target:untouched,class:DependencyClass::Evidence,scope:"other original".into()};
        let mut closure=Closure{operation:"asterion.profile".into(),roots:vec![
            operative(old,"independent scope"),replay.clone(),operative(old,"second scope"),evidence.clone()]};
        assert!(retarget_edges(&mut closure,old,new,&mut b)?);
        assert_eq!(closure.roots,vec![operative(new,"independent scope"),replay,operative(new,"second scope"),evidence]);
        assert!(!retarget_edges(&mut closure,old,new,&mut b)?);
        Ok(())
    }
}
