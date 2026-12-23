//! Host-retained work state for an owned mechanism inside a durable task.
//! A nested source can recover only the state its own exact mechanism wrote.
//! The parent receives no ability to forge or replace that continuation. Live
//! invocation leases are still checked before every nested call; retention is
//! computational history, not an authority grant or a quality assertion.
use super::*;

pub(super) struct Registry{
    scope:Value,
    entries:Mutex<BTreeMap<String,Value>>,
    maximum:u64,
}
fn extent(entries:&BTreeMap<String,Value>,maximum:u64)->Result<u64>{
    let mut total=4096u64;
    for(key,value)in entries{
        total=total.checked_add(crate::native_program::value_bytes(value,maximum,0)?)
            .and_then(|n|n.checked_add(key.capacity()as u64+256)).filter(|n|*n<=maximum)
            .ok_or("E_RESOURCE_EXHAUSTED: durable mechanism work-state registry")?;
    }Ok(total)
}
fn key(namespace:&str,revision:&str,mechanism:&str,context:&str)->Result<String>{
    operative::digest("task-owned-mechanism-work-state",&json!({"namespace":namespace,"revision":revision,"mechanism":mechanism,"context":context}))
}
impl Registry{
    pub(super) fn restore(host:&Value,call:&operative::tasks::StageCall,maximum:u64,b:&mut Budget<'_>)->Result<Self>{
        if maximum<65536{return Err("E_RESOURCE_EXHAUSTED: durable mechanism work-state reservation".into());}
        let scope=json!({"task":call.spec.id,"specification":call.spec_digest,"entry":call.spec.entry,
            "pins":call.spec.pins,"dependencies":call.dependency_fingerprints,"numericPolicy":call.spec.numeric_policy});
        let scope_bytes=crate::native_program::value_bytes(&scope,maximum,0)?;
        let mut entries=BTreeMap::new();
        if call.prior.stage>0{
            let policy=host.get("schedulerPolicy").map(|v|serde_json::from_value::<operative::tasks::Policy>(v.clone())).transpose()?.unwrap_or_default();
            let journal=operative::tasks::Journal::open(operative::field(host,"journal")?,policy,false,b)?;
            journal.validate_claim(call,b)?;
            let retained=journal.receipt(&call.spec.id,Some(call.prior.stage),None,b)?;
            let receipt=&retained["receipt"];let actual=&receipt["actual"];
            if retained["checkpoint"]!=call.checkpoint_digest||retained["stage"].as_u64()!=Some(call.prior.stage)||
                receipt["spec"]!=call.spec_digest||actual["namespace"]!=call.spec.entry.namespace||actual["revision"]!=call.spec.entry.revision||
                actual["mechanism"]!=call.spec.entry.mechanism{
                return Err("E_INTEGRITY: durable mechanism state was not produced by this exact task checkpoint".into());
            }
            if let Some(record)=actual.get("mechanismContinuations"){
                if record["schema"]!="asterion.task-mechanism-continuations/1"||record["scope"]!=scope{
                    return Err("E_STALE: retained mechanism state dependencies, sources or numerical policy changed".into());
                }
                let values=record["entries"].as_object().ok_or("E_INTEGRITY: retained mechanism state map")?;
                let encoded=crate::native_program::value_bytes(&record["entries"],maximum,0)?;
                if encoded.checked_add(scope_bytes).is_none_or(|n|n>maximum){return Err("E_RESOURCE_EXHAUSTED: restored mechanism state exceeds its current reservation".into());}
                for(token,value)in values{
                    let namespace=operative::field(value,"namespace")?;let revision=operative::field(value,"revision")?;
                    let mechanism=operative::field(value,"mechanism")?;let context=operative::field(value,"context")?;
                    if !call.spec.pins.iter().any(|pin|pin.namespace==namespace&&pin.revision==revision)||
                        SemanticId::from_str(mechanism)?.namespace.to_string()!=namespace||
                        key(namespace,revision,mechanism,context)?!=*token||value["state"].is_null(){
                        return Err("E_INTEGRITY: retained mechanism state owner or context mismatch".into());
                    }
                    entries.insert(token.clone(),value.clone());
                }
            }
        }
        let maximum=maximum.checked_sub(scope_bytes).ok_or("E_RESOURCE_EXHAUSTED: mechanism state scope")?;
        b.charge(extent(&entries,maximum)?.div_ceil(16)+1,0)?;
        Ok(Self{scope,entries:Mutex::new(entries),maximum})
    }
    pub(super) fn request(&self,namespace:&str,revision:&str,mechanism:&str,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        if !self.scope["pins"].as_array().is_some_and(|pins|pins.iter().any(|pin|pin["namespace"]==namespace&&pin["revision"]==revision)){
            return Err("E_PERMISSION: mechanism work state requires a captured task source pin".into());
        }
        let context=operative::field(q,"context")?;
        if context.len()!=64||!context.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)){
            return Err("E_TYPE: exact mechanism context digest required".into());
        }
        let token=key(namespace,revision,mechanism,context)?;
        let mut entries=self.entries.lock().map_err(|_|"E_INTERNAL: mechanism continuation lock")?;
        let result=match operative::field(q,"action")?{
            "read"=>{
                let state=entries.get(&token).map(|value|&value["state"]).unwrap_or(&Value::Null);
                let bytes=crate::native_program::value_bytes(state,b.limits.memory_bytes,0)?;
                if bytes.checked_mul(3).and_then(|n|n.checked_add(4096)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: retained mechanism state projection".into());}
                b.charge(bytes.div_ceil(16)+1,0)?;
                json!({"available":true,"authenticated":true,"context":context,"state":state,"source":"host-authenticated-task-work-state"})
            },
            "retain"=>{
                let state=q.get("state").ok_or("E_TYPE: explicit nullable mechanism work state")?;
                if state.is_null(){entries.remove(&token);}
                else{
                    let bytes=crate::native_program::value_bytes(state,b.limits.memory_bytes,0)?;
                    if bytes.checked_mul(3).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: mechanism work-state copy and receipt workspace".into());}
                    let record=json!({"namespace":namespace,"revision":revision,"mechanism":mechanism,"context":context,"state":state});
                    let old=entries.get_key_value(&token).map(|(key,value)|->Result<u64>{
                        crate::native_program::value_bytes(value,self.maximum,0)?.checked_add(key.capacity()as u64+256).ok_or_else(||"E_LIMIT: replaced mechanism state extent".into())
                    }).transpose()?.unwrap_or(0);
                    let admitted=extent(&entries,self.maximum)?.checked_sub(old).and_then(|n|n.checked_add(token.capacity()as u64+256))
                        .and_then(|n|n.checked_add(crate::native_program::value_bytes(&record,self.maximum,0).ok()?));
                    if admitted.is_none_or(|n|n>self.maximum){return Err("E_RESOURCE_EXHAUSTED: aggregate retained mechanism state grant".into());}
                    b.charge(bytes.div_ceil(16)+1,0)?;entries.insert(token,record);
                }
                json!({"available":true,"authenticated":true,"context":context,"retained":!state.is_null(),"publication":"next successful checkpoint only"})
            },
            _=>return Err("E_UNSUPPORTED: explicit read or retain mechanism continuation action required".into()),
        };
        b.output(&result)?;Ok(result)
    }
    pub(super) fn checkpoint(&self,b:&mut Budget<'_>)->Result<Value>{
        let entries=self.entries.lock().map_err(|_|"E_INTERNAL: mechanism continuation lock")?;
        let bytes=extent(&entries,self.maximum)?.checked_add(crate::native_program::value_bytes(&self.scope,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: mechanism continuation checkpoint")?;
        if bytes.checked_mul(3).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: mechanism continuation receipt encoding".into());}
        b.charge(bytes.div_ceil(16)+1,0)?;
        Ok(json!({"schema":"asterion.task-mechanism-continuations/1","scope":self.scope,"entries":*entries}))
    }
}

impl NativeRouter{
    pub(super) fn mechanism_continuation(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let Some(registry)=&self.mechanism_continuations else{
            // Ordinary one-shot calls still compute a bounded result. They
            // never treat an arbitrary supplied frontier as complete search.
            return Ok(json!({"available":false,"authenticated":false,"state":Value::Null,"context":q["context"]}));
        };
        let mechanism=self.mechanism.as_deref().ok_or("E_PERMISSION: continuation requires an actual owned mechanism invocation")?;
        registry.request(&self.root,&self.root_revision,mechanism,q,b)
    }
}

#[cfg(test)]
mod future_recovery_tests{
    // These exercise actual journal persistence and capability separation.
    // The isolated admission fixture does not establish derivative competence.
    use super::*;
    use operative::tasks::*;
    struct Boundary;
    impl Admission for Boundary{
        fn validate(&self,_:&TaskSpec,_:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
        fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,_:&mut Budget<'_>)->Result<()>{Err("fixture does not authorize rebase".into())}
        fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    }
    fn limits()->Limits{Limits{work:10_000_000,read_bytes:128<<20,output_bytes:32<<20,memory_bytes:256<<20,depth:128,branches:100_000}}
    fn specification()->TaskSpec{
        let namespace=NamespaceId([0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,1]);
        let mechanism=SemanticId{namespace,local:[0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,2]};let hash="ab".repeat(32);
        TaskSpec{protocol:"asterion.task/1".into(),id:"owned-work-recovery".into(),entry:Entry{namespace:namespace.to_string(),revision:hash.clone(),
            operation:"future-boundary".into(),mechanism:mechanism.to_string(),body:hash.clone(),contract:hash.clone(),closure:hash.clone()},
            request:json!({"fixture":"durable-work-only"}),context:json!({}),pins:vec![Pin{namespace:namespace.to_string(),revision:hash.clone(),manifest:hash.clone(),roots:BTreeSet::from([hash])}],
            streams:BTreeMap::from([("root".into(),SeedStream{seed:"17".repeat(32),counter:0})]),numeric_policy:json!("strict-reference-v1"),dependencies:vec![],priority:0,
            resources:Resources{work:1_000_000,memory_bytes:64<<20,read_bytes:8<<20,output_bytes:8<<20,wall_nanos:1_000_000_000,cpu_nanos:1_000_000_000},
            continuation_protocol:Some("asterion.continuation/1".into()),rebase:None}
    }
    fn outcome(call:&StageCall,registry:&Registry,b:&mut Budget<'_>)->Result<StageOutcome>{
        Ok(StageOutcome{status:StageStatus::Yielded,phase:"partial-owned-search".into(),native_state:json!({"candidate":"pending"}),continuation:json!({"next":1}),
            streams:call.advanced_streams("root")?,outputs:vec![],retained_artifacts:BTreeSet::new(),
            receipt:json!({"namespace":call.spec.entry.namespace,"revision":call.spec.entry.revision,"mechanism":call.spec.entry.mechanism,
                "mechanismContinuations":registry.checkpoint(b)?}),pure:true,work:32,read_bytes:0})
    }
    fn timing()->Timing{Timing{wall_nanos:1,thread_cpu_nanos:1,process_cpu_nanos:1,process_cpu_is_shared:true}}
    #[test]
    fn committed_owner_state_survives_restart_but_uncommitted_frontier_changes_do_not()->Result<()>{
        let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let spec=specification();
        let host=json!({"journal":directory.path().to_str().ok_or("fixture path")?});
        let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;journal.submit(spec.clone(),&Boundary,&mut b)?;
        let first=journal.claim_task("first-worker",&spec.id,&Boundary,&mut b)?.lease.ok_or("first claim")?;
        let registry=Registry::restore(&host,&first.call,1<<20,&mut b)?;let context="ce".repeat(32);
        registry.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,
            &json!({"action":"retain","context":context,"state":{"frontier":[2,7,9],"best":13}}),&mut b)?;
        journal.complete(&first,outcome(&first.call,&registry,&mut b)?,timing(),&Boundary,&mut b)?;drop(first);drop(registry);drop(journal);
        let mut reopened=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
        let second=reopened.claim_task("resumed-worker",&spec.id,&Boundary,&mut b)?.lease.ok_or("resumed claim")?;
        let registry=Registry::restore(&host,&second.call,1<<20,&mut b)?;
        let read=json!({"action":"read","context":context});
        assert_eq!(registry.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,&read,&mut b)?["state"]["frontier"],json!([2,7,9]));
        registry.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,
            &json!({"action":"retain","context":context,"state":{"frontier":[9],"best":11}}),&mut b)?;
        drop(second);drop(registry);reopened.recover_task(&spec.id,&Boundary,&mut b)?;
        let retried=reopened.claim_task("retry-worker",&spec.id,&Boundary,&mut b)?.lease.ok_or("retry claim")?;
        let restored=Registry::restore(&host,&retried.call,1<<20,&mut b)?;
        assert_eq!(restored.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,&read,&mut b)?["state"]["best"],13);
        let mut different=spec.entry.mechanism.parse::<SemanticId>()?;different.local[15]=3;
        assert!(restored.request(&spec.entry.namespace,&spec.entry.revision,&different.to_string(),&read,&mut b)?["state"].is_null());
        assert!(restored.request(&spec.entry.namespace,&"ba".repeat(32),&spec.entry.mechanism,&read,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn exhausted_registry_keeps_the_last_committed_scope_and_does_not_replace_another_owner()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let spec=specification();
        let registry=Registry{scope:json!({"pins":spec.pins}),entries:Mutex::new(BTreeMap::new()),maximum:16<<10};let context="de".repeat(32);
        registry.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,&json!({"action":"retain","context":context,"state":{"best":7}}),&mut b)?;
        let oversized=json!({"action":"retain","context":context,"state":{"frontier":"x".repeat(32<<10)}});
        assert!(registry.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,&oversized,&mut b).is_err());
        assert_eq!(registry.request(&spec.entry.namespace,&spec.entry.revision,&spec.entry.mechanism,&json!({"action":"read","context":context}),&mut b)?["state"]["best"],7);
        Ok(())
    }
}
