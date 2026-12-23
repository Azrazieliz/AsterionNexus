//! Optional operational knowledge contracts over the existing neutral object store.
//!
//! These contracts do not redefine a knowledge package or introduce a second
//! composition system. They bind independently pinned, typed facets to existing
//! executable operations and retain the complete source authority in receipts.
//! A successful computation is deliberately not an artistic qualification.
use crate::{
    canonical,
    execution_budget::ExecutionBudget,
    executor::Environment,
    persistence::{hash, ident, Delta},
    session::{string, Session},
    Result,
};
use serde_json::{json, Map, Value};
use std::{collections::BTreeSet, path::Path, sync::atomic::{AtomicBool, Ordering}};
#[path = "knowledge_budget.rs"]
pub(crate) mod memory_budget;

fn check(cancel: &AtomicBool) -> Result<()> {
    if cancel.load(Ordering::Relaxed) { Err("E_CANCELLED".into()) } else { Ok(()) }
}
fn bounded_map<'a>(v: &'a Value, max: usize, what: &str) -> Result<&'a Map<String, Value>> {
    v.as_object().filter(|m| m.len() <= max)
        .ok_or_else(|| format!("E_KNOWLEDGE: {what} must be a bounded object").into())
}
fn label<'a>(v: &'a Value, key: &str) -> Result<&'a str> {
    let s = string(v, key)?;
    if s.trim().is_empty() || s.len() > 1024 { return Err("E_LIMIT: empty or oversized knowledge label".into()); }
    Ok(s)
}
fn owner(address: &str) -> Result<&str> {
    let (p, id) = address.split_once('/').ok_or("E_SCOPE: knowledge address")?;
    if !ident(p) || !ident(id) { return Err("E_SCOPE: knowledge address".into()); }
    Ok(p)
}
fn pointer<'a>(v: &'a Value) -> Result<&'a str> {
    let path = v.get("path").map_or(Some("/value"), Value::as_str)
        .ok_or("E_KNOWLEDGE: facet path")?;
    if path.len() > 4096 || !(path == "/value" || path.starts_with("/value/")) {
        return Err("E_SCOPE: facet path must select authoritative value content".into());
    }
    // Reject malformed RFC 6901 escapes instead of silently selecting a different key.
    for token in path.split('/').skip(1) {
        let mut chars = token.chars();
        while let Some(c) = chars.next() {
            if c == '~' && !matches!(chars.next(), Some('0' | '1')) {
                return Err("E_KNOWLEDGE: invalid JSON pointer escape".into());
            }
        }
    }
    Ok(path)
}
fn pin(env: &Environment<'_>, caller: &str, address: &str) -> Result<(Value, Value)> {
    let object = env.resolve(caller, address)?;
    let p = owner(address)?;
    let (_, revision, manifest) = env.snapshot(p)?;
    let id = address.split_once('/').ok_or("E_SCOPE")?.1;
    Ok((json!({"address":address,"package":p,"revision":revision,
        "objectHash":manifest["objects"][id],"type":object["type"],
        "authority":object.get("authority").cloned().unwrap_or(Value::Null)}), object))
}
fn exported(env: &Environment<'_>, address: &str) -> Result<()> {
    let (p, id) = address.split_once('/').ok_or("E_SCOPE")?;
    if !env.snapshot(p)?.2["entrypoints"].as_array().is_some_and(|a| a.iter().any(|v| v == id)) {
        return Err("E_SCOPE: knowledge execution requires a declared export".into());
    }
    Ok(())
}

/// A checked description, preserving all authored domain knowledge, references,
/// opaque extensions and source hashes. No mandatory artistic ontology is imposed.
pub(crate) fn describe(env: &Environment<'_>, caller: &str, address: &str,
    verify: bool, cancel: &AtomicBool, limit:usize) -> Result<Value> {
    check(cancel)?;
    let (contract_pin, object) = pin(env, caller, address)?;
    if object["type"] != "knowledge:contract" || object["value"]["version"] != 1 {
        return Err("E_CAPABILITY: operational knowledge contract version".into());
    }
    let value = &object["value"];
    label(&value["subject"], "domain")?;
    label(&value["subject"], "title")?;
    let package = owner(address)?;
    let mut description=json!({"contract":contract_pin,"subject":null,"facets":{},"operations":{},"authoredKnowledge":null,
        "qualification":{"storage":"verified-selected-object-content","operational":"declared-interfaces-checked",
            "reconstruction":"not-assessed","generalization":"not-assessed","modification":"not-assessed",
            "composition":"not-yet-executed","quality":"not-assessed","ownerAcceptance":"not-established"}});
    let mut retained=memory_budget::Budget::new(limit,cancel);
    retained.charge(&description,false)?;
    retained.replace(&Value::Null,&value["subject"],false)?;
    description["subject"]=value["subject"].clone();
    retained.replace(&Value::Null,value,false)?;
    description["authoredKnowledge"]=value.clone();
    let mut facets = Map::new();
    for (name, facet) in bounded_map(&value["facets"], 512, "facets")? {
        check(cancel)?;
        if !ident(name) { return Err("E_KNOWLEDGE: facet identity".into()); }
        let interface = label(facet, "interface")?;
        let target = string(facet, "target")?;
        let (source, target_object) = pin(env, package, target)?;
        if target_object["type"] != facet["type"] || !facet["type"].is_string() {
            return Err(format!("E_TYPE: knowledge facet {name}").into());
        }
        let path = pointer(facet)?;
        target_object.pointer(path).ok_or("E_DEFINITION: knowledge facet path")?;
        if facet.get("required").is_some_and(|v| !v.is_boolean()) {
            return Err("E_TYPE: required facet flag".into());
        }
        memory_budget::size(facet,retained.remaining(),false,cancel)?;
        let storage = if target_object["type"] == "core:binary" {
            // Opaque binary contracts may themselves contain rich metadata.
            // Bound it before BinarySpan::open/describe duplicate its value.
            memory_budget::size(&target_object["value"]["contract"],retained.remaining(),false,cancel)?;
            let span = crate::component_binary::BinarySpan::open(env, package, target)?;
            if span.interface != interface {
                return Err("E_TYPE: binary facet semantic interface".into());
            }
            if verify { span.verify(cancel)? } else { span.describe() }
        } else { json!({"objectDigestVerified":true,"resourceVerification":"not-requested-by-this-facet"}) };
        let info=json!({"interface":interface,"source":source,"path":path,
            "required":facet.get("required").unwrap_or(&Value::Bool(true)),
            "declaration":facet,"storage":storage});
        retained.field(name,&info,!facets.is_empty(),false)?;
        facets.insert(name.clone(),info);
    }
    let mut operations = Map::new();
    if let Some(items) = value.get("operations") {
        for (name, declaration) in bounded_map(items, 256, "operations")? {
            check(cancel)?;
            if !ident(name) { return Err("E_KNOWLEDGE: operation identity".into()); }
            memory_budget::size(declaration,retained.remaining(),false,cancel)?;
            label(declaration, "interface")?;
            let entry = string(declaration, "target")?;
            let (source, operation) = pin(env, package, entry)?;
            if !matches!(operation["type"].as_str(), Some("core:operator" | "component:wasm" | "model:graph" | "core:pipeline")) {
                return Err("E_TYPE: knowledge operation target".into());
            }
            let info=json!({"source":source,"declaration":declaration,
                "execution":"not-invoked","domainCompetence":"not-established-by-declaration"});
            retained.field(name,&info,!operations.is_empty(),false)?;
            operations.insert(name.clone(),info);
        }
    }
    description["facets"]=Value::Object(facets);
    description["operations"]=Value::Object(operations);
    Ok(description)
}

struct Composition {
    description: Value,
    operation: String,
    kind: String,
    inputs: Map<String, Value>,
    checks: Vec<Value>,
}
fn compose(s: &Session, q: &Value, cancel: &AtomicBool, budget:&ExecutionBudget, prepare_inputs:bool) -> Result<Composition> {
    check(cancel)?;
    let env = s.env()?;
    let address = string(q, "address")?;
    let (plan_pin, object) = pin(&env, env.root_id(), address)?;
    // A composition is a root-authored selection. An imported package cannot
    // silently borrow the root's independent authorities.
    if owner(address)? != env.root_id() { return Err("E_SCOPE: composition belongs to the selected root".into()); }
    if object["type"] != "knowledge:composition" || object["value"]["version"] != 1 {
        return Err("E_CAPABILITY: knowledge composition version".into());
    }
    let value = &object["value"];
    let execution = &value["execution"];
    let kind = string(execution, "kind")?.to_owned();
    let operation = string(execution, "target")?.to_owned();
    let (operation_pin, executable) = pin(&env, env.root_id(), &operation)?;
    match kind.as_str() {
        "core" if executable["type"] == "core:operator" => { exported(&env, &operation)?; },
        "hybrid" if executable["type"] == "core:pipeline" && owner(&operation)? == env.root_id() => {},
        _ => return Err("E_CAPABILITY: knowledge execution contract".into()),
    }
    let floating=kind=="hybrid";
    let mut description=json!({"composition":plan_pin,"revision":s.revision,"members":{},
        "bindings":{},"execution":operation_pin,"losses":[],
        "sourceAuthorityPreserved":true,"semanticBindingsChecked":true,
        "fidelity":"requires-domain-evaluation","ownerAcceptance":"not-established"});
    let mut retained=memory_budget::Budget::new(budget.max_value_bytes,cancel);
    retained.charge(&description,false)?;
    let runtime_inputs=q.get("inputs").map(|v|bounded_map(v,256,"runtime inputs")).transpose()?;
    let mut inputs=Map::new();
    if let Some(value)=q.get("inputs"){memory_budget::size(value,budget.max_value_bytes,floating,cancel)?;}
    if prepare_inputs{
        retained.charge(&json!({}),false)?;
        for (name,value) in runtime_inputs.into_iter().flatten(){
            retained.field(name,value,!inputs.is_empty(),floating)?;
            inputs.insert(name.clone(),value.clone());
        }
    }
    let mut members = Map::new();
    let mut required = BTreeSet::new();
    for (name, member) in bounded_map(&value["members"], 128, "members")? {
        if !ident(name) { return Err("E_KNOWLEDGE: member identity".into()); }
        let contract = describe(&env, env.root_id(), string(member, "contract")?, q["verifyResources"] == true, cancel,retained.remaining())?;
        retained.field(name,&contract,!members.is_empty(),false)?;
        for (facet, info) in contract["facets"].as_object().ok_or("E_KNOWLEDGE")? {
            if info["required"] == true { required.insert((name.clone(), facet.clone())); }
        }
        members.insert(name.clone(), contract);
    }
    let mut bindings = Map::new();
    let mut used = BTreeSet::new();
    for (parameter, binding) in bounded_map(&value["bindings"], 512, "bindings")? {
        check(cancel)?;
        if !ident(parameter) || runtime_inputs.is_some_and(|m|m.contains_key(parameter)) {
            return Err("E_AUTHORITY: a runtime input cannot replace a knowledge binding".into());
        }
        let member = string(binding, "member")?;
        let facet = string(binding, "facet")?;
        let contract = members.get(member).ok_or("E_DEFINITION: knowledge member")?;
        let info = contract["facets"].get(facet).ok_or("E_DEFINITION: knowledge facet")?;
        if binding["interface"] != info["interface"] || binding["type"] != info["source"]["type"] {
            return Err(format!("E_TYPE: incompatible semantic binding {parameter}").into());
        }
        let source_address = string(&info["source"], "address")?;
        let source_path = string(info, "path")?;
        let delivery = string(binding, "delivery")?;
        if !matches!(delivery,"value"|"object"|"reference"){
            return Err("E_CAPABILITY: knowledge delivery must be value, object or reference".into());
        }
        let binding_info=json!({"member":member,"facet":facet,"interface":info["interface"],
            "source":info["source"],"path":source_path,"delivery":delivery,"contract":contract["contract"]});
        retained.field(parameter,&binding_info,!bindings.is_empty(),false)?;
        // Metadata inspection already validated the source in describe(). It
        // must not materialize hundreds of unused copies of authoritative data.
        if prepare_inputs{
            let payload=if delivery=="reference"{
                let reference=json!({"interface":info["interface"],"source":info["source"],"path":source_path,
                    "contract":contract["contract"],"facet":facet});
                retained.field(parameter,&reference,!inputs.is_empty(),floating)?;reference
            }else{
                let contract_owner=string(&contract["contract"],"package")?;
                let source_object=env.resolve(contract_owner,source_address)?;
                if delivery=="object"{
                    retained.field(parameter,&source_object,!inputs.is_empty(),floating)?;source_object
                }else{
                    let value=source_object.pointer(source_path).ok_or("E_DEFINITION: bound facet")?;
                    retained.field(parameter,value,!inputs.is_empty(),floating)?;value.clone()
                }
            };
            inputs.insert(parameter.clone(),payload);
        }
        used.insert((member.to_owned(), facet.to_owned()));
        bindings.insert(parameter.clone(),binding_info);
    }
    let empty=json!([]);
    let losses_value=value.get("losses").unwrap_or(&empty);
    let losses=losses_value.as_array().filter(|a|a.len()<=512).ok_or("E_LIMIT: declared composition losses")?;
    let mut declared_losses = BTreeSet::new();
    for loss in losses {
        let pair = (string(loss, "member")?.to_owned(), string(loss, "facet")?.to_owned());
        label(loss, "reason")?;
        if !required.contains(&pair) || used.contains(&pair) || !declared_losses.insert(pair) {
            return Err("E_KNOWLEDGE: loss must identify a distinct omitted required facet".into());
        }
    }
    let missing: Vec<_> = required.difference(&used).filter(|p| !declared_losses.contains(*p)).collect();
    if !missing.is_empty() {
        return Err(format!("E_KNOWLEDGE_GAP: required facets are unbound: {missing:?}").into());
    }
    retained.replace(&empty,losses_value,false)?;
    description["losses"]=losses_value.clone();
    let checks_value=value.get("checks").unwrap_or(&empty);
    let checks=checks_value.as_array().filter(|a|a.len()<=64).ok_or("E_LIMIT: knowledge evaluation checks")?;
    for evaluator in checks {
        label(evaluator, "claim")?;
        let entry = string(evaluator, "entry")?;
        let (_, definition) = pin(&env, env.root_id(), entry)?;
        if definition["type"] != "core:operator" || !evaluator.get("equals").is_some() {
            return Err("E_TYPE: knowledge evaluator contract".into());
        }
        exported(&env, entry)?;
        if evaluator.get("independent").is_some_and(|v| !v.is_boolean()) {
            return Err("E_TYPE: independent evaluator flag".into());
        }
        if evaluator.get("independent").unwrap_or(&Value::Bool(true)) == true && owner(entry)? == owner(&operation)? {
            return Err("E_EVIDENCE: an independent evaluator must have a separately pinned package identity".into());
        }
        if !ident(string(evaluator, "resultParameter")?) {
            return Err("E_TYPE: evaluation result parameter".into());
        }
    }
    let checks=if prepare_inputs{retained.charge(checks_value,false)?;checks.clone()}else{Vec::new()};
    description["members"]=Value::Object(members);
    description["bindings"]=Value::Object(bindings);
    Ok(Composition {description,operation,kind,inputs,checks})
}

pub(crate) fn request(s: &mut Session, q: &Value, cancel: &AtomicBool) -> Result<Value> {
    match string(q, "method")? {
        "knowledgeDescribe" => {
            let budget=ExecutionBudget::from_request(q.get("executionBudget"))?;
            let env = s.env()?;
            describe(&env, env.root_id(), string(q, "address")?, q["verifyResources"] == true, cancel,budget.max_value_bytes)
        },
        "knowledgeCompose" => {
            let budget=ExecutionBudget::from_request(q.get("executionBudget"))?;
            Ok(compose(s,q,cancel,&budget,false)?.description)
        },
        "knowledgeApply" => apply(s, q, cancel),
        "knowledgeReplay" => replay(s, q, cancel),
        _ => Err("E_CAPABILITY: knowledge request".into()),
    }
}

fn apply(s: &mut Session, q: &Value, cancel: &AtomicBool) -> Result<Value> {
    check(cancel)?;
    if string(q, "expected")? != s.revision { return Err("E_CONFLICT: stale knowledge operation".into()); }
    let persist = q.get("id").map(|v| v.as_str().ok_or("E_TYPE: result identity")).transpose()?;
    if let Some(id) = persist {
        s.require_root_write()?;
        if !ident(id) || s.manifest["objects"].get(id).is_some() { return Err("E_COLLISION: knowledge result".into()); }
    }
    let budget = ExecutionBudget::from_request(q.get("executionBudget"))?;
    let seed = u32::try_from(q.get("seed").map_or(Some(0), Value::as_u64).ok_or("E_TYPE: seed")?)?;
    let plan = compose(s,q,cancel,&budget,true)?;
    let receipt = if plan.kind == "hybrid" {
        if q.get("executionBudget").is_some() {
            return Err("E_CAPABILITY: hybrid pipeline has its separately declared execution budget".into());
        }
        crate::model_graph::request(s, &json!({"method":"hybridRun","address":plan.operation,"inputs":plan.inputs}), cancel)?
    } else {
        let env = s.env()?;
        env.run_export_budget(env.root_id(), &plan.operation, &Value::Object(plan.inputs), seed, s.wasm, cancel, &budget)?
    };
    let result = if plan.kind == "hybrid" {
        receipt["result"].get("core").cloned().ok_or("E_CAPABILITY: knowledge result requires an explicit canonical output conversion")?
    } else { receipt["result"].clone() };
    canonical(&result)?;
    let mut evaluations = Vec::new();
    let mut total_steps = if plan.kind=="hybrid" {
        receipt["stages"].as_array().ok_or("E_EVIDENCE: hybrid stage receipts")?.iter()
            .map(|stage|stage["receipt"]["steps"].as_u64().unwrap_or(0)).sum()
    } else { receipt["steps"].as_u64().ok_or("E_EVIDENCE: execution steps")? };
    let mut evaluation_steps=0u64;
    // Native model receipts contain finite FP32 results. Runtime JSON retains
    // those values; only durable canonical evidence needs explicit bit encoding.
    let mut receipt_bytes = serde_json::to_vec(&receipt)?.len();
    {
        let env = s.env()?;
        for spec in &plan.checks {
            check(cancel)?;
            let entry = string(spec, "entry")?;
            let mut args = spec.get("inputs").map(|v| bounded_map(v, 256, "evaluation inputs").cloned()).transpose()?.unwrap_or_default();
            let result_parameter = string(spec, "resultParameter")?;
            if !ident(result_parameter) || args.insert(result_parameter.into(), result.clone()).is_some() {
                return Err("E_EVIDENCE: evaluator cannot override the actual result".into());
            }
            // Hybrid producer stages retain their published pipeline budget.
            // Its independent evaluators share a separate core allowance.
            let consumed=if plan.kind=="hybrid" {evaluation_steps} else {total_steps};
            let remaining=u64::from(budget.max_steps).checked_sub(consumed)
                .ok_or("E_LIMIT: aggregate knowledge execution steps")? as u32;
            let r = env.run_export_remaining(env.root_id(), entry, &Value::Object(args), seed, false, cancel, &budget,remaining)?;
            let steps=r["steps"].as_u64().ok_or("E_EVIDENCE: evaluation step receipt")?;
            total_steps=total_steps.checked_add(steps).ok_or("E_LIMIT: aggregate knowledge execution steps")?;
            evaluation_steps=evaluation_steps.checked_add(steps).ok_or("E_LIMIT: aggregate evaluation steps")?;
            receipt_bytes = receipt_bytes.checked_add(canonical(&r)?.len())
                .filter(|n| *n <= budget.max_value_bytes).ok_or("E_LIMIT: aggregate knowledge receipt bytes")?;
            if r["result"] != spec["equals"] {
                return Err(format!("E_EVIDENCE: failed knowledge check: {}", string(spec,"claim")?).into());
            }
            let (source, _) = pin(&env, env.root_id(), entry)?;
            evaluations.push(json!({"claim":spec["claim"],"classification":"computational-verification",
                "evaluator":source,"independentPackage":owner(entry)? != owner(&plan.operation)?,"receipt":r,
                "ownerAcceptance":"not-established"}));
        }
    }
    let mut invocation = json!({"method":"knowledgeApply","expected":s.revision,"address":q["address"]});
    for key in ["inputs","seed","executionBudget","verifyResources"] {
        if let Some(value) = q.get(key) { invocation[key] = value.clone(); }
    }
    let mut output = json!({"composition":plan.description,"execution":receipt,"result":result,"invocation":invocation,
        "evaluations":evaluations,"committed":false,"ownerAcceptance":"not-established",
        "aggregateCoreSteps":total_steps});
    if plan.kind=="hybrid" {
        output["coreEvaluationSteps"]=json!(evaluation_steps);
        output["budgetScope"]=json!("producer pipeline profile plus shared independent-evaluation core allowance");
    }
    let (encoded,encoding)=crate::receipt_codec::encode(&output,budget.max_value_bytes,cancel)?;
    check(cancel)?;
    if let Some(id) = persist {
        check(cancel)?;
        let input_revision = s.revision.clone();
        let mut result_value=json!({"version":1,"inputRevision":input_revision,"receiptHash":hash(canonical(&encoded)?.as_bytes()),"receipt":encoded});
        if let Some(encoding)=encoding {result_value["receiptEncoding"]=json!(encoding);}
        let objects = [json!({"id":id,"type":"knowledge:result","authority":"fixed","refs":[],"value":result_value})];
        check(cancel)?;
        let rev = s.package.commit(&s.branch, &input_revision, "knowledge-application", Delta {objects:&objects,..Default::default()})?;
        s.root = rev.clone(); s.switch(&rev)?;
        output["committed"] = json!(true); output["revision"] = json!(rev);
        output["resultAddress"] = json!(format!("{}/{}", string(&s.manifest,"id")?, id));
    }
    if persist.is_none() {check(cancel)?;}
    Ok(output)
}

fn replay_grant(invocation:&Value,ceiling:&ExecutionBudget)->Result<()> {
    let requested=ExecutionBudget::from_request(invocation.get("executionBudget"))?;
    for(name,requested,available)in [
        ("maxSteps",u64::from(requested.max_steps),u64::from(ceiling.max_steps)),
        ("maxValueBytes",requested.max_value_bytes as u64,ceiling.max_value_bytes as u64),
        ("maxDepth",requested.max_depth as u64,ceiling.max_depth as u64),
        ("wasm.memoryBytes",requested.wasm.memory_bytes as u64,ceiling.wasm.memory_bytes as u64),
        ("wasm.moduleBytes",requested.wasm.module_bytes as u64,ceiling.wasm.module_bytes as u64),
        ("wasm.fuel",requested.wasm.fuel,ceiling.wasm.fuel),
        ("wasm.metadataBytes",requested.wasm.metadata_bytes as u64,ceiling.wasm.metadata_bytes as u64),
        ("wasm.inputBytes",requested.wasm.input_bytes as u64,ceiling.wasm.input_bytes as u64),
        ("wasm.outputBytes",requested.wasm.output_bytes as u64,ceiling.wasm.output_bytes as u64),
    ] {
        if requested>available {
            return Err(format!("E_PERMISSION: knowledge replay {name} requires a current host execution budget grant").into());
        }
    }
    Ok(())
}

fn replay(s: &Session, q: &Value, cancel: &AtomicBool) -> Result<Value> {
    check(cancel)?;
    let ceiling=ExecutionBudget::from_request(q.get("executionBudget"))?;
    let object = s.package.object(&s.revision, string(q,"id")?)?;
    if object["type"] != "knowledge:result" || object["value"]["version"] != 1 || object["authority"] != "fixed" {
        return Err("E_TYPE: stored knowledge execution result".into());
    }
    let evidence = &object["value"];
    memory_budget::size(&evidence["receipt"],ceiling.max_value_bytes,false,cancel)?;
    let expected_hash = hash(canonical(&evidence["receipt"])?.as_bytes());
    check(cancel)?;
    if evidence["receiptHash"] != expected_hash {
        return Err("E_INTEGRITY: knowledge receipt digest".into());
    }
    let encoding=evidence.get("receiptEncoding").map(|v|v.as_str().ok_or("E_EVIDENCE: receipt encoding")).transpose()?;
    let decoded=crate::receipt_codec::decode(&evidence["receipt"],encoding,ceiling.max_value_bytes,cancel)?;
    let invocation = &decoded["invocation"];
    if invocation["expected"] != evidence["inputRevision"] || invocation.get("id").is_some() {
        return Err("E_EVIDENCE: knowledge replay invocation".into());
    }
    // A verified digest authenticates stored bytes, not a current host grant.
    // Retain the recorded configuration for exact replay, but never increase
    // the caller's current execution ceilings from an authored receipt.
    replay_grant(invocation,&ceiling)?;
    // Reopen the same store at the exact input revision; never switch or mutate
    // the reader's selected state and never grant remembered capabilities.
    let path = s.package.0.path().ok_or("E_IO: knowledge source path")?;
    let dependencies = s.dependencies.iter().map(|p| p.0.path()
        .map(std::path::PathBuf::from).ok_or("E_IO: knowledge dependency path"))
        .collect::<std::result::Result<Vec<_>,_>>()?;
    let mut historical = Session::open(Path::new(path), &dependencies, false, s.wasm)?;
    historical.switch(string(evidence,"inputRevision")?)?;
    let observed = apply(&mut historical, invocation, cancel)?;
    let (encoded_observed,observed_encoding)=crate::receipt_codec::encode(&observed,ceiling.max_value_bytes,cancel)?;
    if encoded_observed != evidence["receipt"] || observed_encoding!=encoding {
        return Err("E_EVIDENCE: knowledge replay differs from the complete recorded receipt".into());
    }
    check(cancel)?;
    Ok(json!({"verified":true,"receiptHash":expected_hash,"inputRevision":evidence["inputRevision"],
        "selectedRevision":s.revision,"classification":"deterministic-replay","ownerAcceptance":"not-established"}))
}
