//! Scoped reusable mathematical kernel result, never a reusable lease,
//! Wasm execution, clipping authorization, publication or historical result.
use super::*;
use operative::tasks::TaskReadBinding;
use sha2::{Digest as _,Sha256};

fn build_identity(b:&mut Budget<'_>)->Result<String>{
    static LIVE:std::sync::OnceLock<String>=std::sync::OnceLock::new();
    if let Some(value)=LIVE.get(){b.charge(1,0)?;return Ok(value.clone());}
    let mut hash=Sha256::new();
    for bytes in [include_bytes!("native_projection_cache.rs").as_slice(),include_bytes!("native_program.rs").as_slice(),
        include_bytes!("native_affine_row_projection.rs").as_slice(),include_bytes!("native_affine.rs").as_slice(),
        include_bytes!("../Cargo.lock").as_slice(),std::env::consts::ARCH.as_bytes(),std::env::consts::OS.as_bytes()]{
        b.charge((bytes.len()as u64).div_ceil(16)+1,0)?;hash.update((bytes.len()as u64).to_le_bytes());hash.update(bytes);
    }
    let value=format!("{:x}",hash.finalize());let _=LIVE.set(value.clone());Ok(value)
}

pub(super) fn exact_affine_body(adaptive:bool)->Value{
    let constant=|v:Value|json!({"op":"const","value":v});
    let input=|path:&str|json!({"op":"input","path":path});
    let none=constant(Value::Null);
    let weights=json!({"op":"get","value":input(""),"path":"/weightMatrix","default":none});
    let solver=json!({"op":"linear.rowProjection","rows":input("/matrix"),"right":input("/rightHand"),
        "rankTolerance":1e-10,"residualTolerance":1e-12,"adaptiveSchur":adaptive});
    let mut weighted=solver.clone();weighted["weightMatrix"]=weights.clone();
    let solve=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[weights,none]},
        "then":solver,"else":weighted});
    let mut fields=serde_json::Map::new();
    for (name,path) in [("state","/state"),("branch","/branch"),("solution","/solution"),("multipliers","/multipliers"),
        ("rank","/rank"),("redundant","/redundant"),("maximumResidual","/maximumResidual"),
        ("conditionWitness","/conditionWitness"),("conflictWitness","/witness")]{
        let mut get=json!({"op":"get","value":{"op":"var","name":"projected"},"path":path});
        if name!="state"{get["default"]=none.clone();}
        fields.insert(name.into(),get);
    }
    json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":{"op":"let","bindings":[{"name":"projected","value":solve}],"body":{"op":"record","fields":fields}}})
}

fn bounded_operands(value:&Value)->bool{
    let scalar=|x:&Value|x.as_f64().is_some_and(f64::is_finite);
    let row=|x:&Value,width:usize|x.as_array().is_some_and(|v|v.len()==width&&v.iter().all(scalar));
    let Some(matrix)=value["matrix"].as_array()else{return false;};
    let Some(width)=matrix.first().and_then(Value::as_array).map(Vec::len)else{return false;};
    (1..=16).contains(&matrix.len())&&(1..=16).contains(&width)&&matrix.iter().all(|v|row(v,width))&&
        row(&value["rightHand"],matrix.len())&&(value["weightMatrix"].is_null()||
            value["weightMatrix"].as_array().is_some_and(|w|w.len()==width&&w.iter().all(|v|row(v,width))))
}
fn solved(value:&Value)->bool{
    value["state"]=="solved"&&matches!(value["branch"].as_str(),Some("guarded-schur-cholesky"|"rank-aware-row-basis"))&&
        value.as_object().is_some_and(|row|row.len()==9)&&value["solution"].is_array()&&value["multipliers"].is_array()
}

#[derive(Default)]
struct Seen{used:bool,hit:bool,cold:Option<Value>,outer_agrees:bool}

pub(super) struct Execution{
    task:Arc<TaskReadBinding>,scope:Value,operands:String,seen:Mutex<Seen>,
}
impl Execution{
    pub(super) fn select(router:&NativeRouter,pin:&PackageSnapshot,head:&projection_head::HeadGuard,
        lease:&operative::leases::Lease,inputs:&Value,b:&mut Budget<'_>)->Result<Option<Arc<Self>>>{
        let Some(task)=router.task_read.as_ref().filter(|t|t.owned_by(&router.root,&router.root_revision))
            else{return Ok(None);};
        if !router.projection_cache_enabled||!lease.retention.contains("local")||
            b.limits.memory_bytes<32<<20||!bounded_operands(inputs)||
            crate::native_program::value_bytes(inputs,1<<20,0)?>65536{return Ok(None);}
        let namespace=pin.namespace();let operation=projection_head::PROJECTOR;
        let export=pin.reader.manifest().manifest.exports.get(operation).ok_or("E_INTEGRITY: active exact signed affine export")?;
        let source_key=task_cache::projection_export_key(namespace,operation,export,b)?;
        let scope=json!({"namespace":namespace,"revision":pin.revision(),"manifestChunk":pin.reader.commit().manifest_digest.to_string(),
            "target":source_key,"ownerFileKey":head.owner_file(),"mechanism":export.object.to_string(),
            "consumer":router.root,"consumerRevision":router.root_revision,
            "kernelBuild":build_identity(b)?});
        let operands=operative::digest("native-live-affine-task-operands/v1",inputs)?;
        Ok(Some(Arc::new(Self{task:task.clone(),scope,operands,seen:Mutex::new(Seen::default())})))
    }
    pub(super) fn matches_kernel(&self,router:&NativeRouter,mechanism:&str,program:&Value,inputs:&Value,b:&mut Budget<'_>)->Result<bool>{
        if self.scope["namespace"]!=router.root||self.scope["revision"]!=router.root_revision||self.scope["mechanism"]!=mechanism||
            !bounded_operands(inputs)||crate::native_program::value_bytes(program,256<<10,0)?>65536{
            return Ok(false);
        }
        b.charge(2048,0)?;
        if *program!=exact_affine_body(false)&&*program!=exact_affine_body(true){return Ok(false);}
        if operative::digest("native-live-affine-task-operands/v1",inputs)?!=self.operands{return Ok(false);}
        let mut seen=self.seen.lock().map_err(|_|"E_INTERNAL: live projector observation")?;
        if seen.used{return Ok(false);}
        seen.used=true;Ok(true)
    }
    pub(super) fn lookup(&self,b:&mut Budget<'_>)->Result<Option<Value>>{
        let value=self.task.retained_live_projection(&self.scope,&self.operands,b);
        b.check()?;
        let Some(value)=value.ok().flatten().filter(solved)else{return Ok(None);};
        self.seen.lock().map_err(|_|"E_INTERNAL: live projector retained observation")?.hit=true;
        Ok(Some(value))
    }
    pub(super) fn cold(&self,value:&Value,b:&mut Budget<'_>)->Result<()>{
        if solved(value)&&crate::native_program::value_bytes(value,1<<20,0)?<=65536{
            b.charge(256,0)?;
            self.seen.lock().map_err(|_|"E_INTERNAL: live projector native observation")?.cold=Some(value.clone());
        }
        Ok(())
    }
    pub(super) fn wrapper_result(&self,result:&Value)->Result<()>{
        let mut seen=self.seen.lock().map_err(|_|"E_INTERNAL: live projector wrapper observation")?;
        seen.outer_agrees=seen.cold.as_ref()==Some(result);Ok(())
    }
    pub(super) fn settled(&self,b:&mut Budget<'_>)->Result<()>{
        let mut seen=self.seen.lock().map_err(|_|"E_INTERNAL: live proven projector retention")?;
        if seen.hit||!seen.outer_agrees{return Ok(());}
        if let Some(value)=seen.cold.take(){self.task.retain_live_projection(&self.scope,&self.operands,&value,b)?;}
        Ok(())
    }
    pub(super) fn warm_witness(&self,b:&mut Budget<'_>)->Result<Option<Value>>{
        if !self.seen.lock().map_err(|_|"E_INTERNAL: live projector cache observation")?.hit{return Ok(None);}
        b.charge(512,0)?;
        let key=operative::digest("native-live-affine-task-projection/v1",
            &json!({"scope":self.scope,"input":self.operands}))?;
        Ok(Some(json!({"cacheKey":key,"targetKey":self.scope["target"],"operandsDigest":self.operands})))
    }
}

pub(super) fn transition_enabled(configuration:&Value)->bool{configuration["projectionCacheTransitionAuthorized"]==true}

fn owner_journal(session:&NativeSession)->Result<(&Path,operative::tasks::Policy)>{
    let host=session.task_runtime.as_ref().ok_or("E_PERMISSION: native owner cache journal capability missing")?;
    let journal=Path::new(operative::field(host,"journal")?);
    if !journal.is_absolute()||journal.canonicalize()?.as_path()!=journal||!journal.is_dir(){
        return Err("E_PERMISSION: projection transition requires the existing exact canonical native Task Journal".into());
    }
    Ok((journal,host.get("schedulerPolicy").map(|v|serde_json::from_value(v.clone())).transpose()?.unwrap_or_default()))
}

pub(super) fn transition(session:&NativeSession,_fence:&std::fs::File,phase:&str,from:&str,to:&str,delta:&Value,b:&mut Budget<'_>)->Result<Value>{
    let locked_path=&session.path;
    let owner=&session.source.reader.manifest().manifest;
    if session.publication.is_some()||session.signing.is_none()||owner.profile!=Some(Profile::Executable(9))||
        !locked_path.is_absolute()||locked_path.canonicalize()?.as_path()!=locked_path.as_path()||
        !matches!(phase,"promotion"|"rollback")||delta["namespace"]!=owner.namespace.to_string()||from==to{
        return Err("E_PERMISSION: exact standalone native owner projection transition".into());
    }
    let cap=edit::read_limits(b.limits.memory_bytes/2)?;
    // The stable fence excludes replacements; the committed inode read lock
    // also excludes an in-place rollback from a session without cache grants.
    let actual=crate::native_open::reader_current_locked(locked_path,cap,&session.trust,b)?;
    if actual.revision().to_string()!=to||actual.manifest().manifest.namespace!=owner.namespace||
        actual.manifest().manifest.genesis!=owner.genesis{
        return Err("E_STALE: native projection cache transition must follow the actual committed owner head".into());
    }
    let remaining=b.limits.memory_bytes.checked_sub(actual.resident_bytes()?).filter(|bytes|*bytes>=16<<20)
        .ok_or("E_RESOURCE_EXHAUSTED: active owner head and shared task cache transition")?;
    let owner_file=projection_head::owner_file_key(locked_path,owner.namespace,owner.genesis,b)?;
    let mut targets=BTreeSet::new();let mut successor_targets=BTreeSet::new();
    for row in delta["targets"].as_array().ok_or("E_INTEGRITY: exact native changed projection target roster")?{
        b.branch()?;targets.insert(operative::field(row,"oldKey")?.to_owned());
        successor_targets.insert(operative::field(row,"newKey")?.to_owned());
    }
    let(journal,policy)=owner_journal(session)?;
    let transition=b.with_memory_cap(remaining,|b|{
        let mut journal=operative::tasks::Journal::open(journal,policy,true,b)?;
        journal.apply_live_projection_transition(&json!({"ownerFileKey":owner_file,"namespace":owner.namespace.to_string(),
            "fromRevision":from,"toRevision":to,"phase":phase}),&targets,&successor_targets,b)
    });
    drop(actual);transition
}

pub(super) fn reopen_transition(session:&NativeSession,receipt:&Value,b:&mut Budget<'_>)->Result<Value>{
    let(journal,policy)=owner_journal(session)?;
    let journal=operative::tasks::Journal::open(journal,policy,false,b)?;
    let verified=journal.reopen_live_projection_transition(operative::field(receipt,"transition")?,b)?;
    if verified!=*receipt{return Err("E_INTEGRITY: signed learning projection transition differs from actual Task Journal".into());}
    Ok(verified)
}

pub(super) fn with_allowance<T>(parent:&mut Budget<'_>,action:impl FnOnce(&mut Budget<'_>)->Result<Option<T>>)->Result<Option<T>>{
    let mut cap=parent.limits.clone();
    cap.work=cap.work.saturating_sub(parent.work)/8;
    cap.read_bytes=cap.read_bytes.saturating_sub(parent.read_bytes)/8;
    cap.output_bytes=cap.output_bytes.saturating_sub(parent.output_bytes)/8;
    cap.memory_bytes/=2;
    if cap.work<32768||cap.memory_bytes<16<<20{return Ok(None);}
    let mut sub=if let Some(reads)=parent.read_meter(){Budget::with_reads(cap,parent.cancellation(),reads)}
        else{Budget::new(cap,parent.cancellation())};
    let result=action(&mut sub);
    let(work,reads,writes)=(sub.work,sub.read_bytes,sub.output_bytes);drop(sub);
    parent.record_observed(work,reads,parent.read_meter().is_some())?;
    parent.output_bytes=parent.output_bytes.checked_add(writes).filter(|n|*n<=parent.limits.output_bytes)
        .ok_or("E_RESOURCE_EXHAUSTED: exact projection cache output accounting")?;
    parent.check()?;
    Ok(result.ok().flatten())
}


#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn portable_projector_scope_is_structural_and_operand_bounds_are_exact(){
        let stable=exact_affine_body(false);let repaired=exact_affine_body(true);
        assert_ne!(stable,repaired);
        assert_eq!(stable["body"]["bindings"][0]["value"]["then"]["adaptiveSchur"],false);
        assert_eq!(repaired["body"]["bindings"][0]["value"]["else"]["adaptiveSchur"],true);
        assert!(bounded_operands(&json!({"matrix":[[1.,-1.]],"rightHand":[0.01],"weightMatrix":[[4.,0.],[0.,1.]]})));
        assert!(!bounded_operands(&json!({"matrix":[[1.,-1.]],"rightHand":[0.01],"weightMatrix":[[4.],[1.]]})));
        assert!(!bounded_operands(&json!({"matrix":[vec![0;17]],"rightHand":[0],"weightMatrix":null})));
    }
}
