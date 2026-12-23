//! Actual independent semantic conformance for temporary native cooperation.
//! The trusted host selects an already signed receiver requirement, source
//! lease and independently owned test suite. Only suite inputs reach the
//! source; expected observations and evaluator keys never enter its closure.
//! The bounded host call is the preliminary experiment, not an ordinary file
//! invocation exemption. Ordinary invocation still requires its exact witness.
use super::*;
use ed25519_dalek::{Signer,SigningKey};
use fs2::FileExt;
use std::fs::{File,OpenOptions};
use operative::contracts::{BindingWitness,Contract,Truth};

fn positive(q:&Value,key:&str)->Result<u64>{q[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_TYPE: positive conformance {key}").into())}
fn envelope(key:&SigningKey,issuer:&str,domain:&str,body:&Value)->Result<Value>{
    let digest=operative::digest(domain,body)?;
    let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
    Ok(json!({"issuer":issuer,"domain":domain,"body":body,"digest":digest,
        "proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())}}))
}
fn retained(path:&Path,domain:&str,issuer:&str,trust:&TrustedKeys,maximum:u64,b:&mut Budget<'_>)->Result<Value>{
    let value=operative::transactions::read_json_bounded(path,maximum,b)?;
    if value["issuer"]!=issuer||value["domain"]!=domain||value["digest"]!=operative::digest(domain,&value["body"])?{
        return Err("E_INTEGRITY: retained conformance observation envelope".into());
    }
    b.charge(100_000,0)?;verify_statement(trust,issuer,domain,&value["body"],&value["proof"])?;Ok(value)
}
fn retain(root:&Path,name:&str,value:&Value,maximum:u64,b:&mut Budget<'_>)->Result<()> {
    let held=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    if held.checked_mul(4).is_none_or(|bytes|bytes>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: conformance observation encoding workspace".into());}
    b.charge(held.checked_mul(4).ok_or("E_LIMIT: conformance record encoding")?,0)?;
    let bytes=operative::canonical(value)?;
    if bytes.len()as u64>maximum{return Err("E_RESOURCE_EXHAUSTED: actual retained conformance record extent".into());}
    b.output(value)?;operative::durable::create_immutable(&root.join(name),&bytes)
}

impl NativeSession{
    fn conformance_contract(&self,source:&PackageSnapshot,operation:&str,b:&mut Budget<'_>)->Result<(String,Contract)>{
        let export=source.reader.manifest().manifest.exports.get(operation).ok_or("E_CAPABILITY: conformance source needs its actual exported operation")?;
        let identity=export.object.to_string();let mechanism=source.record("mechanisms",&identity,b)?.ok_or("E_INCOMPLETE: actual offered native mechanism")?;
        let reference=source.reader.reference(export.contract)?;b.charge(reference.raw_bytes.div_ceil(16)+1,reference.raw_bytes)?;
        let actual=source.reader.get_bounded(reference.digest,b.limits.memory_bytes/8,b.cancellation())?;
        if actual.kind!=ChunkKind::NATIVE||decode_projection(&actual.bytes,b.limits.memory_bytes/4)?!=mechanism["payload"]["contract"]{
            return Err("E_INTEGRITY: exact offered signed contract".into());
        }
        let mut contract:Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
        if contract.owner_revision=="self"{contract.owner_revision=source.revision().into();}
        Ok((identity,contract))
    }
    fn conformance_call(&self,namespace:&str,revision:&str,operation:&str,inputs:&Value,seed:&Value,
            maximum:u64,lease:Option<&operative::leases::Lease>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let(mut router,_context)=self.host_router(&json!({}),b,cancel.clone())?;
        let maximum=maximum.min(router.resources.work);let memory=router.resources.memory_bytes;
        let before=b.work;let mut charge=LeaseCharge{book:self.leases.clone(),reservation:None};
        let observed=if let Some(lease)=lease{
            let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: conformance lease accounting")?;
            charge.reservation=Some(book.reserve_cost(&lease.id,self.source.namespace(),"invoke",router.observed_authority_time()?,maximum)?);
            Some(book.generation())
        }else{None};
        // This direct route is reachable only from this host-granted evaluator
        // operation. A source's nested invocations use the unchanged ordinary
        // router and cannot inherit any exemption, evaluator identity or key.
        let outcome=router.invoke_metered_work(namespace,revision,operation,inputs,Some(seed),cancel,maximum,memory,b);
        let used=match &outcome{
            Ok(_)=>b.work.checked_sub(before).ok_or("E_INVARIANT: conformance invocation settlement")?,
            Err(error)=>operative::sandbox::failed_work(error.as_ref()).map_or(maximum,|(work,_)|work),
        };
        // A recheck can still revoke result promotion, but it must not
        // change what this evaluator lease already spent.
        charge.finish(used)?;
        let result=outcome?;
        if let Some(lease)=lease{
            let book=self.leases.lock().map_err(|_|"E_INTERNAL: conformance lease recheck")?;
            book.authorize(&lease.id,self.source.namespace(),"invoke",router.observed_authority_time()?)?;
            if observed!=Some(book.generation()){return Err("E_REVOKED: conformance grant changed during actual execution".into());}
        }
        b.output(&result)?;Ok(result)
    }
    pub(super) fn conformance(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q["operation"]!="evaluate"||q["executionAuthorized"]!=true||q["evaluationGrant"]!=true||!self.compute||self.output_only{
            return Err("E_PERMISSION: separately authorized host conformance experiment required".into());
        }
        let maximum_cases=positive(q,"maximumCases")?;let maximum_record=positive(q,"maximumRecordBytes")?;
        let maximum_work=positive(q,"maximumInvocationWork")?;
        if maximum_cases>4096||maximum_record>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: bounded conformance experiment allocation".into());}
        let card=self.source.record("objects",operative::field(q,"object")?,b)?.ok_or("E_REFERENT: receiver's actual cooperation control")?;
        let slot_id=operative::field(q,"slot")?;
        let slots=card["payload"]["cooperationSlots"].as_array().ok_or("E_INCOMPLETE: signed receiver cooperation requirements")?;
        let matches=slots.iter().filter(|slot|slot["id"]==slot_id).collect::<Vec<_>>();
        if matches.len()!=1{return Err("E_AMBIGUOUS: exact signed cooperation slot required".into());}
        let parent_slot=matches[0];
        let slot=if let Some(name)=q["related"].as_str(){
            parent_slot["requiredRelatedContracts"].get(name).filter(|value|value.is_object()).ok_or("E_SCOPE: signed related cooperation requirement")?
        }else{parent_slot};
        let required:Contract=serde_json::from_value(slot["requiredContract"].clone())?;
        if required.owner_revision!="self"&&required.owner_revision!=self.source.revision(){return Err("E_STALE: receiver-owned conformance requirement revision".into());}
        if !required.effects.is_empty()||!required.inputs.values().any(|role|slot["semanticRole"]==role.semantic_id){
            return Err("E_INCOMPATIBLE: actual cooperation role and inference-only requirement".into());
        }
        // A declared requirement is connected only if an actual signed action
        // consumes this slot through its real input contract.
        let actions=card["payload"]["actions"].as_object().ok_or("E_INCOMPLETE: receiver cooperation actions")?;
        let mut connected=false;
        for action in actions.values(){
            b.charge(1,0)?;let name=action["operation"].as_str().or_else(||action.as_str()).ok_or("E_TYPE: receiver action operation")?;
            let(_,contract)=self.conformance_contract(&self.source,name,b)?;
            if contract.inputs.contains_key(slot_id){connected=true;}
            else if let Some(export)=self.source.reader.manifest().manifest.exports.get(name){
                let record=self.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual receiver action")?;
                if record["payload"]["requestContract"]["inputs"].get(slot_id).is_some(){connected=true;}
            }
        }
        if !connected{return Err("E_INCOMPLETE: cooperation requirement has no connected receiver input".into());}
        let selected=&q["source"];let namespace=operative::field(selected,"namespace")?;let revision=operative::field(selected,"revision")?;
        let operation=operative::field(selected,"operation")?;
        if namespace==self.source.namespace()||slot["operation"].as_str().is_some_and(|expected|expected!=operation){return Err("E_SCOPE: independent source export and exact declared operation".into());}
        let source=PackageSnapshot::new(self.source_at(namespace,revision)?);
        if let Some(expected)=slot["requiredProfile"].as_str(){
            if !source.reader.manifest().manifest.profile.is_some_and(|profile|profile.to_string()==expected){
                return Err("E_SCOPE: actual signed source derivative differs from the receiver cooperation slot".into());
            }
        }
        let(mechanism,offer)=self.conformance_contract(&source,operation,b)?;
        let(router,_router_memory)=self.host_router(q,b,cancel.clone())?;
        let policy_extent=router.foreign_policy_extent(namespace,revision,b.limits.memory_bytes)?;
        let _policy=self.reserve_external(policy_extent.checked_mul(12).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: conformance authority admission")?)?;
        b.charge(policy_extent.checked_mul(128).and_then(|work|work.checked_add(65536)).ok_or("E_LIMIT: conformance authority work")?,0)?;
        let lease=router.foreign_lease(namespace,revision,"invoke",&mechanism,maximum_work)?;
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: current conformance generation")?.generation();
        if selected["lease"]!=lease.id||selected["lease_epoch"].as_u64()!=Some(lease.epoch)||selected["generation"].as_u64()!=Some(generation){
            return Err("E_REVOKED: conformance selection differs from its actual active lease".into());
        }
        if !lease.retention.contains("local"){return Err("E_PERMISSION: conformance observations need explicit local retention".into());}
        if slot["requiresQuery"]==true&&!lease.operations.contains("query"){return Err("E_PERMISSION: this receiver must also query the source's native representations".into());}
        operative::contracts::compatible(&offer,&required,&lease.effects)?;
        let evaluator=&q["evaluator"];let evaluator_namespace=operative::field(evaluator,"namespace")?;let evaluator_revision=operative::field(evaluator,"revision")?;
        if evaluator_namespace==namespace||evaluator_namespace==self.source.namespace(){return Err("E_INDEPENDENCE: conformance evaluator must be separately owned from source and receiver".into());}
        let independent=PackageSnapshot::new(self.source_at(evaluator_namespace,evaluator_revision)?);
        let mut pending=vec![(evaluator_namespace.to_owned(),evaluator_revision.to_owned())];let mut visited=BTreeSet::new();
        while let Some((owner,pin))=pending.pop(){
            b.charge(1,0)?;if owner==namespace||owner==self.source.namespace(){return Err("E_INDEPENDENCE: conformance evaluator transitively depends on a file under examination".into());}
            if !visited.insert((owner.clone(),pin.clone())){continue;}
            if visited.len()>4096{return Err("E_RESOURCE_EXHAUSTED: independent evaluator dependency inspection".into());}
            let actual=self.source_at(&owner,&pin)?;
            for dependency in &actual.manifest().manifest.dependencies{pending.push((dependency.namespace.to_string(),dependency.revision.to_string()));}
        }
        let suite=independent.record("objects",operative::field(q,"suite")?,b)?.ok_or("E_UNAVAILABLE: independently owned conformance suite")?;
        let payload=&suite["payload"];
        if suite["type"]!="interop:conformance-suite"||payload["schema"]!="asterion.semantic-conformance-suite/1"||payload["requiredContract"]!=slot["requiredContract"]{
            return Err("E_INCOMPATIBLE: independently frozen suite differs from the receiver's actual requirement".into());
        }
        let cases=payload["cases"].as_array().filter(|cases|!cases.is_empty()&&cases.len()as u64<=maximum_cases).ok_or("E_RESOURCE_EXHAUSTED: complete bounded independent conformance cases")?;
        let retained_bytes=crate::native_program::value_bytes(&suite,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&card,b.limits.memory_bytes,0)?)
            .and_then(|bytes|bytes.checked_mul(3)).and_then(|bytes|bytes.checked_add(maximum_record.checked_mul(3)?)).ok_or("E_LIMIT: conformance retained inputs and observations")?;
        let _owned=self.reserve_external(retained_bytes)?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(retained_bytes).filter(|bytes|*bytes>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: conformance retained suite and invocation workspace")?;
        b.charge(33,33)?;let mut secret=Vec::new();File::open(operative::field(evaluator,"signingKeyFile")?)?.take(33).read_to_end(&mut secret)?;
        if secret.len()!=32{return Err("E_AUTHORITY: independent conformance signing key extent".into());}
        let key=SigningKey::from_bytes(secret.as_slice().try_into()?);secret.fill(0);
        let evaluator_id=NamespaceId::from_str(evaluator_namespace)?;
        if !self.trust.keys.get(&evaluator_id).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes()))||self.trust.revoked.contains(&key.verifying_key().to_bytes()){
            return Err("E_AUTHORITY: independently trusted conformance signer".into());
        }
        let root=PathBuf::from(operative::field(q,"journal")?);
        if !root.is_absolute()||root.canonicalize()?!=root{return Err("E_PATH: exact existing independent observation journal".into());}
        let lock=OpenOptions::new().read(true).write(true).create(true).truncate(false).open(root.join("LOCK"))?;
        FileExt::try_lock_exclusive(&lock)?;
        let context=json!({"schema":"asterion.semantic-conformance-context/1","receiver":{"namespace":self.source.namespace(),"revision":self.source.revision(),"object":q["object"],"slot":slot_id,"related":q["related"]},
            "source":{"namespace":namespace,"revision":revision,"operation":operation,"mechanism":mechanism,"manifestChunk":source.reader.manifest().chunk_digest()?.to_string()},
            "evaluator":{"namespace":evaluator_namespace,"revision":evaluator_revision,"suite":q["suite"],"suiteDigest":operative::digest("conformance-suite",&suite)?},
            "lease":lease.id,"leaseEpoch":lease.epoch,"generation":generation,"requirement":required.fingerprint()?,"offer":offer.fingerprint()?});
        let context_digest=operative::digest("conformance-context",&context)?;
        let mut evidence=BTreeSet::new();let mut checks=BTreeSet::new();let mut identifiers=BTreeSet::new();let mut complete=true;let mut observations=Vec::new();
        let mut observed_retention=Vec::new();
        for case in cases{
            b.check()?;b.branch()?;let id=operative::field(case,"id")?;
            if id.is_empty()||!identifiers.insert(id.to_owned()){return Err("E_IDENTITY: unique independent conformance case".into());}
            if operative::field(case,"independentGroup")?.is_empty()||operative::field(case,"stratum")?.is_empty()||case["truth"].is_null(){
                return Err("E_EVIDENCE: independently assigned source grouping, stratum and actual expected observations".into());
            }
            let proof_sources=case["evidence"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: actual independent conformance source evidence")?;
            for pin in proof_sources{
                Digest::from_str(operative::field(pin,"sha256")?)?;operative::field(pin,"source")?;operative::field(pin,"revision")?;
                if pin["rights"]["evaluate"]!=true||pin["partition"]!="conformance"{return Err("E_PERMISSION: independently assigned conformance evidence rights and partition".into());}
            }
            let case_checks=case["checks"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: actual independent conformance checks")?;
            let case_digest=operative::digest("conformance-case",case)?;let name=format!("case-{context_digest}-{case_digest}.json");
            let path=root.join(&name);
            let observed=if path.exists(){retained(&path,"conformance-observation",evaluator_namespace,&self.trust,maximum_record,b)?}
            else{
                let _: [u8;32]=serde_json::from_value(case["seed"].clone())?;
                operative::contracts::require_all(&required.preconditions,&case["inputs"],b)?;
                let actual=self.conformance_call(namespace,revision,operation,&case["inputs"],&case["seed"],maximum_work,Some(&lease),b,cancel.clone())?;
                let _actual=self.reserve_external(crate::native_program::value_bytes(&actual,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual conformance result retention")?)?;
                let mut postconditions=Vec::new();
                for condition in &required.postconditions{let verdict=operative::contracts::predicate(condition,&actual["result"],b)?;
                    postconditions.push(json!({"predicate":condition,"verdict":match verdict{Truth::True=>"true",Truth::False=>"false",Truth::Unknown=>"unknown"}}));}
                let mut measured=Vec::new();let mut case_ids=BTreeSet::new();
                for check in case_checks{
                    b.branch()?;let check_id=operative::field(check,"id")?;if check_id.is_empty()||!case_ids.insert(check_id){return Err("E_IDENTITY: unique independent case check".into());}
                    let metric=operative::field(check,"metric")?;let measurement_operation=operative::field(check,"operation")?;
                    let(measurement_id,contract)=self.conformance_contract(&independent,measurement_operation,b)?;
                    if !measurement_operation.starts_with("evaluation.measure/")||!contract.effects.is_empty()||contract.inputs.len()!=1||!contract.inputs.contains_key("observation")||!contract.outputs.contains_key("measurement"){
                        return Err("E_INDEPENDENCE: actual independent native measurement operation required".into());
                    }
                    let owned=independent.record("mechanisms",&measurement_id,b)?.ok_or("E_INCOMPLETE: independent measurement closure")?;
                    let program=independent.record("objects",operative::field(&owned["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: independently owned measurement program")?;
                    let body=&program["payload"]["body"]["fields"]["measurement"];
                    if body["op"]!="independent.measure"||body["spec"]["op"]!="const"||body["spec"]["value"]["kind"]!="exact"||
                        body["spec"]["value"]["metric"]!=metric||body["request"]!=json!({"op":"input","path":"/observation"}){
                        return Err("E_INDEPENDENCE: conformance requires a concrete owned measurement algorithm over the actual observation".into());
                    }
                    let request=json!({"observation":{"metric":metric,"evidence":case_digest,"independent_group":case["independentGroup"],
                        "stratum":case["stratum"],"candidate":actual["result"],"truth":case["truth"]}});
                    let result=self.conformance_call(evaluator_namespace,evaluator_revision,measurement_operation,&request,&case["seed"],maximum_work,None,b,cancel.clone())?;
                    let measurement=&result["result"]["measurement"];
                    if measurement["metric"]!=metric||measurement["evidence"]!=case_digest||measurement["kind"]!="exact"||
                        !matches!(measurement["verdict"].as_str(),Some("true"|"false"|"unknown")){
                        return Err("E_EVIDENCE: exact independent measurement result and scope".into());
                    }
                    measured.push(json!({"id":check_id,"operation":measurement_operation,"measurement":measurement,"receipt":result["receipt"]}));
                }
                let body=json!({"context":context_digest,"case":case_digest,"id":id,"actual":actual,"postconditions":postconditions,"checks":measured,
                    "independentEvidence":proof_sources,"truthDigest":operative::digest("conformance-truth",&case["truth"])?});
                b.charge(100_000,0)?;let value=envelope(&key,evaluator_namespace,"conformance-observation",&body)?;retain(&root,&name,&value,maximum_record,b)?;value
            };
            if observed["body"]["context"]!=context_digest||observed["body"]["case"]!=case_digest||observed["body"]["id"]!=id{
                return Err("E_STALE: retained independent experiment context differs".into());
            }
            let expected=case_checks.iter().map(|check|operative::field(check,"id").map(str::to_owned)).collect::<Result<BTreeSet<String>>>()?;
            let actual_checks=observed["body"]["checks"].as_array().ok_or("E_EVIDENCE: retained actual case checks")?;
            let actual_ids=actual_checks.iter().map(|check|operative::field(check,"id").map(str::to_owned)).collect::<Result<BTreeSet<String>>>()?;
            if actual_ids!=expected||actual_checks.len()!=expected.len(){return Err("E_INCOMPLETE: retained observation omits or duplicates a required check".into());}
            for check in actual_checks{
                let passed=check["measurement"]["verdict"]=="true";complete&=passed;
                if passed{checks.insert(operative::field(check,"id")?.to_owned());}
            }
            for condition in observed["body"]["postconditions"].as_array().ok_or("E_EVIDENCE: actual required postconditions")?{complete&=condition["verdict"]=="true";}
            let digest=operative::digest("conformance-observation-envelope",&observed)?;evidence.insert(digest.clone());
            let summary=json!({"case":id,"observation":digest,"checks":actual_checks});
            let bytes=crate::native_program::value_bytes(&summary,b.limits.memory_bytes,0)?.checked_mul(3).and_then(|bytes|bytes.checked_add(4096)).ok_or("E_LIMIT: retained conformance summaries")?;
            observed_retention.push(self.reserve_external(bytes)?);
            b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(bytes).filter(|bytes|*bytes>=65536).ok_or("E_RESOURCE_EXHAUSTED: conformance result accumulation")?;
            observations.push(summary);
        }
        complete&=required.reference_checks.is_subset(&checks);
        let current=router.foreign_lease(namespace,revision,"invoke",&mechanism,maximum_work)?;
        if current.fingerprint()?!=lease.fingerprint()?||self.leases.lock().map_err(|_|"E_INTERNAL: conformance final generation")?.generation()!=generation{
            return Err("E_REVOKED: conformance source authority changed before witness promotion".into());
        }
        let mut output=json!({"schema":"asterion.semantic-conformance-result/1","context":context,"contextDigest":context_digest,
            "complete":complete,"observations":observations,"checks":checks,"canonicalPublication":false,"receiverParametersModified":false,
            "generalQualityAcceptance":false,"scope":"only the exact signed requirement and independently frozen observed applicability"});
        if complete{
            let dependency_fingerprint=operative::digest("native-binding-dependencies",&json!({"source":revision,"consumer":self.source.revision(),"operation":operation,
                "requirement":required.fingerprint()?,"offer":offer.fingerprint()?,"leaseEpoch":lease.epoch}))?;
            let mut witness=BindingWitness{offer:offer.fingerprint()?,requirement:required.fingerprint()?,source_revision:revision.into(),
                evaluator_revision:evaluator_revision.into(),applicability:required.applicability.clone(),evidence,checks,
                dependency_fingerprint,epoch:lease.epoch,signature:String::new()};
            let mut body=serde_json::to_value(&witness)?;body.as_object_mut().ok_or("E_TYPE: actual conformance witness")?.remove("signature");
            b.charge(200_000,0)?;let signed=envelope(&key,evaluator_namespace,"conformance-witness",&body)?;witness.signature=serde_json::to_string(&signed["proof"])?;
            let declaration=json!({"requirement":required,"witness":witness,"evaluatorNamespace":evaluator_namespace});
            let witness_record=envelope(&key,evaluator_namespace,"conformance-binding",&json!({"context":context_digest,"declaration":declaration}))?;
            let name=format!("binding-{context_digest}.json");
            if root.join(&name).exists(){
                let old=retained(&root.join(&name),"conformance-binding",evaluator_namespace,&self.trust,maximum_record,b)?;
                if old!=witness_record{return Err("E_CONFLICT: exact observed conformance binding changed".into());}
            }else{retain(&root,&name,&witness_record,maximum_record,b)?;}
            output["binding"]=declaration.clone();
            if q["attach"]==true{
                let mut policy=router.foreign_policy(namespace,revision)?;policy["bindings"][operation]=declaration;
                output["attachment"]=self.attach_clip(&json!({"namespace":namespace,"revision":revision,
                    "manifestChunk":source.reader.manifest().chunk_digest()?.to_string(),"policy":policy}),cancel.clone())?;
                output["usableBinding"]=self.router(cancel).bind_foreign(namespace,revision,operation,&lease,b)?;
            }
        }
        FileExt::unlock(&lock)?;b.output(&output)?;output["budget"]=b.receipt();Ok(output)
    }
}
