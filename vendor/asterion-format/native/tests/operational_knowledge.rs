#![recursion_limit = "512"]
//! Semantic contracts are tested against independent authoritative packages,
//! actual computation, failed evaluation and immutable saved result state.
use asterion_store::{compiler, host, persistence::hash, Package};
use serde_json::{json, Value};
use std::path::Path;

fn ask(h: u64, q: Value) -> Value {
    host::request(h, &q).unwrap_or_else(|e| panic!("{q}: {e}"))
}
fn obj(id: &str, ty: &str, value: Value) -> Value {
    json!({"id":id,"type":ty,"value":value,"refs":[],"authority":"fixed"})
}
fn create(path: &Path, id: &str, profile: &str, objects: Vec<Value>) -> String {
    let h = host::open(path.to_str().unwrap(), &json!({"create":{"id":id,"profile":profile},"edit":true})).unwrap();
    let rev = ask(h, json!({"method":"inspect"}))["revision"].clone();
    let result = ask(h, json!({"method":"author","expected":rev,"objects":objects}));
    host::close(h);
    result["revision"].as_str().unwrap().into()
}
fn contract(package: &str, interface: &str) -> Value {
    obj("Knowledge", "knowledge:contract", json!({"version":1,
        "subject":{"domain":"scientific.measurement","title":package},
        "facets":{"data":{"interface":interface,"target":format!("{package}/Data"),"type":"core:data","required":true}}}))
}

#[test]
fn independent_typed_knowledge_applies_evaluates_reopens_and_preserves_sources() {
    let dir = tempfile::tempdir().unwrap();
    let samples = dir.path().join("Samples.astk");
    let samples_pin = create(&samples,"Samples","knowledge",vec![
        obj("Data","core:data",json!([1,2,3])),contract("Samples","measurement/raw-v1")]);
    let calibration = dir.path().join("Calibration.astk");
    let calibration_pin = create(&calibration,"Calibration","knowledge",vec![
        obj("Data","core:data",json!({"gain":3,"offset":2,"unit":"mK"})),contract("Calibration","measurement/calibration-v1")]);
    let method = dir.path().join("CalibrationMethod.asterion");
    let method_pin = compiler::compile(
        "asterion 2; package CalibrationMethod intelligence; export fn apply(samples:list,calibration:json,ambient:int) -> list = map(samples,x => x * field(calibration,\"gain\") + field(calibration,\"offset\") + ambient);",
        &method,&[]).unwrap();
    let evaluator = dir.path().join("IndependentChecks.astmodel");
    let evaluator_pin = compiler::compile(
        "asterion 2; package IndependentChecks model; export fn check(candidate:list) -> bool = candidate == vector(8,11,14); export fn trap(candidate:list) -> int = quot(1,at(candidate,0)-8);",
        &evaluator,&[]).unwrap();
    let path = dir.path().join("Application.asterion");
    let h = host::open(path.to_str().unwrap(),&json!({"create":{"id":"Application"},"edit":true})).unwrap();
    let initial = ask(h,json!({"method":"inspect"}))["revision"].clone();
    let plan = obj("Composition","knowledge:composition",json!({"version":1,
        "members":{"observations":{"contract":"Samples/Knowledge"},"calibration":{"contract":"Calibration/Knowledge"}},
        "bindings":{
            "samples":{"member":"observations","facet":"data","interface":"measurement/raw-v1","type":"core:data","delivery":"value"},
            "calibration":{"member":"calibration","facet":"data","interface":"measurement/calibration-v1","type":"core:data","delivery":"value"}},
        "execution":{"kind":"core","target":"CalibrationMethod/apply"},
        "checks":[{"entry":"IndependentChecks/check","resultParameter":"candidate","equals":true,
            "claim":"Calibration agrees with independently supplied reference outcomes"}]}));
    let mut budget_trap=plan.clone();budget_trap["id"]=json!("BudgetTrap");
    budget_trap["value"]["checks"][0]["entry"]=json!("IndependentChecks/trap");
    budget_trap["value"]["checks"][0]["equals"]=json!(1);
    let tool=obj("Calibrate","core:tool",json!({"version":1,"title":"Apply pinned knowledge",
        "capability":"compute.knowledge","entry":"Application/Composition"}));
    let workspace=obj("Workspace","core:representation",json!({"kind":"workspace","version":1,"title":"Independent knowledge application",
        "sections":[{"id":"apply","title":"Application","layout":{"id":"layout","type":"column","children":[
            {"id":"execute","type":"tool","title":"Apply calibration","source":"Application/Calibrate","inputs":{"ambient":3}},
            {"id":"result","type":"viewport","title":"Calibrated observations","projection":"text","from":"execute"}]}}]}));
    let ready = ask(h,json!({"method":"author","expected":initial,"objects":[plan,budget_trap,tool,workspace],"embedded":[
        {"path":samples,"revision":samples_pin,"link":true},
        {"path":calibration,"revision":calibration_pin,"link":true},
        {"path":method,"revision":method_pin,"link":true},
        {"path":evaluator,"revision":evaluator_pin,"link":true}]}))["revision"].clone();
    let composed = ask(h,json!({"method":"knowledgeCompose","address":"Application/Composition","inputs":{"ambient":3}}));
    assert_eq!(composed["bindings"]["samples"]["source"]["revision"],samples_pin);
    assert_eq!(composed["bindings"]["calibration"]["source"]["revision"],calibration_pin);
    assert_eq!(composed["ownerAcceptance"],"not-established");
    let request = json!({"method":"knowledgeApply","expected":ready,"address":"Application/Composition","inputs":{"ambient":3}});
    let a = ask(h,request.clone());
    let b = ask(h,request.clone());
    assert_eq!(a,b);
    assert_eq!(a["result"],json!([8,11,14]));
    assert_eq!(a["evaluations"][0]["evaluator"]["revision"],evaluator_pin);
    assert_eq!(a["evaluations"][0]["independentPackage"],true);
    assert_eq!(a["evaluations"][0]["classification"],"computational-verification");
    assert_eq!(a["ownerAcceptance"],"not-established");
    // The producer exhausts the containing allowance. The evaluator's division
    // by zero must never execute; rejecting only after it runs is too late.
    let mut exhausted=request.clone();exhausted["address"]=json!("Application/BudgetTrap");
    exhausted["executionBudget"]=json!({"maxSteps":a["execution"]["steps"]});
    exhausted["id"]=json!("MustNotPublish");
    assert!(host::request(h,&exhausted).unwrap_err().to_string().contains("E_LIMIT"));
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],ready);
    let tool_result=ask(h,json!({"method":"invokeTool","id":"Calibrate","inputs":{"ambient":3}}));
    assert_eq!(tool_result["computation"]["result"],a["result"]);
    assert_eq!(tool_result["computation"]["execution"]["composition"],a["composition"]);
    assert_eq!(tool_result["computation"]["execution"]["evaluations"],a["evaluations"]);
    assert!(host::request(h,&json!({"method":"invokeTool","id":"Calibrate","inputs":{"ambient":3,"samples":[]}}))
        .unwrap_err().to_string().contains("E_AUTHORITY"));
    ask(h,json!({"method":"select","id":"Workspace"}));
    ask(h,json!({"method":"presentation","mode":"read"}));
    let surface=ask(h,json!({"method":"workspaceRun","expected":ready,"node":"execute"}));
    assert_eq!(surface["result"],a["result"]);
    assert_eq!(surface["execution"]["computation"]["execution"]["evaluations"],a["evaluations"]);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],ready);
    let mut invalid = request.clone(); invalid["inputs"]["ambient"] = json!(4);invalid["id"]=json!("Rejected");
    assert!(host::request(h,&invalid).unwrap_err().to_string().contains("E_EVIDENCE"));
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],ready);
    let mut overriding = request.clone(); overriding["inputs"]["samples"]=json!([1,2,3]);
    assert!(host::request(h,&overriding).unwrap_err().to_string().contains("E_AUTHORITY"));
    let mut persisted = request; persisted["id"] = json!("AcceptedComputation");
    let saved = ask(h,persisted);
    assert_eq!(saved["committed"],true);
    let saved_revision = saved["revision"].clone();
    assert!(host::request(h,&invalid).unwrap_err().to_string().contains("E_CONFLICT"));
    host::close(h);
    let h = host::open(path.to_str().unwrap(),&json!({})).unwrap();
    let result = ask(h,json!({"method":"object","id":"AcceptedComputation"}));
    assert_eq!(result["authority"],"fixed");
    assert_eq!(result["value"]["receipt"]["result"],json!([8,11,14]));
    assert_eq!(result["value"]["receiptHash"],hash(asterion_store::canonical(&result["value"]["receipt"]).unwrap().as_bytes()));
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],saved_revision);
    assert_eq!(ask(h,json!({"method":"verify"}))["verified"],true);
    let replayed=ask(h,json!({"method":"knowledgeReplay","id":"AcceptedComputation"}));
    assert_eq!(replayed["verified"],true);
    assert_eq!(replayed["inputRevision"],ready);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],saved_revision);
    host::close(h);
    for (p,pin) in [(&samples,&samples_pin),(&calibration,&calibration_pin),(&method,&method_pin),(&evaluator,&evaluator_pin)] {
        assert_eq!(Package::open(p).unwrap().head("main").unwrap(),*pin);
    }
}

#[test]
fn required_facets_cannot_disappear_or_change_interface_silently() {
    let dir = tempfile::tempdir().unwrap();
    let knowledge = dir.path().join("Source.astk");
    let pin = create(&knowledge,"Source","knowledge",vec![obj("Data","core:data",json!(7)),contract("Source","typed/value-v1")]);
    let path = dir.path().join("Root.asterion");
    compiler::compile("asterion 2; package Root intelligence; export fn apply(x:int) -> int = x + 1;",&path,&[]).unwrap();
    let h = host::open(path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let initial = ask(h,json!({"method":"inspect"}))["revision"].clone();
    let prototype = json!({"version":1,"members":{"source":{"contract":"Source/Knowledge"}},
        "bindings":{},"execution":{"kind":"core","target":"Root/apply"}});
    let mut explicit_loss = prototype.clone();
    explicit_loss["losses"] = json!([{"member":"source","facet":"data","reason":"Deliberately omit the source for this control experiment"}]);
    let mut wrong_interface = prototype.clone();
    wrong_interface["bindings"] = json!({"x":{"member":"source","facet":"data","interface":"unrelated/value-v1","type":"core:data","delivery":"value"}});
    let mut self_evaluated = prototype.clone();self_evaluated["losses"]=explicit_loss["losses"].clone();
    self_evaluated["checks"]=json!([{"entry":"Root/apply","resultParameter":"x","equals":1,"claim":"Self evaluation"}]);
    ask(h,json!({"method":"author","expected":initial,"embedded":[{"path":knowledge,"revision":pin,"link":true}],
        "objects":[obj("Missing","knowledge:composition",prototype),obj("Loss","knowledge:composition",explicit_loss),
            obj("Wrong","knowledge:composition",wrong_interface),obj("Self","knowledge:composition",self_evaluated)]}));
    for (id,code) in [("Missing","E_KNOWLEDGE_GAP"),("Wrong","E_TYPE"),("Self","E_EVIDENCE")] {
        assert!(host::request(h,&json!({"method":"knowledgeCompose","address":format!("Root/{id}")})).unwrap_err().to_string().contains(code));
    }
    let loss = ask(h,json!({"method":"knowledgeCompose","address":"Root/Loss","inputs":{"x":4}}));
    assert_eq!(loss["losses"].as_array().unwrap().len(),1);
    assert_eq!(loss["fidelity"],"requires-domain-evaluation");
    let d = ask(h,json!({"method":"knowledgeDescribe","address":"Source/Knowledge"}));
    assert_eq!(d["qualification"]["reconstruction"],"not-assessed");
    assert_eq!(d["qualification"]["quality"],"not-assessed");
    host::close(h);
}

#[test]
fn full_binary_asset_bytes_survive_knowledge_composition_and_unknown_facets_remain_inspectable() {
    let dir = tempfile::tempdir().unwrap();
    let asset = dir.path().join("Original.asta");
    let raw = (0..3_145_811usize).map(|i| (i.wrapping_mul(73)%251) as u8).collect::<Vec<_>>();
    let input = dir.path().join("original.bin");std::fs::write(&input,&raw).unwrap();
    let h = host::open(asset.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Original","profile":"asset"}})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}))["revision"].clone();
    let state=ask(h,json!({"method":"author","expected":initial,"resources":[{"name":"original","path":input}],"objects":[
        obj("Bytes","core:binary",json!({"version":1,"resource":"original","byteLength":raw.len(),"sha256":hash(&raw),
            "interface":"source/archive-v1","contract":{"schema":"archive/original-v1","interpretation":"preserve exact source bytes"}}))]}));
    host::close(h);
    let knowledge=dir.path().join("Archive.astk");
    let h=host::open(knowledge.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Archive","profile":"knowledge"}})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}))["revision"].clone();
    ask(h,json!({"method":"author","expected":initial,"embedded":[{"path":asset,"revision":state["revision"],"link":true}],"objects":[
        obj("Knowledge","knowledge:contract",json!({"version":1,"subject":{"domain":"historical.archive","title":"Original evidence archive"},
            "facets":{"original":{"interface":"source/archive-v1","type":"core:binary","target":"Original/Bytes"}}})),
        obj("Future","knowledge:contract",json!({"version":99,"opaque":{"future":"must remain inspectable"}}))]}));
    let d=ask(h,json!({"method":"knowledgeDescribe","address":"Archive/Knowledge","verifyResources":true}));
    assert_eq!(d["facets"]["original"]["storage"]["byteLength"],raw.len());
    assert_eq!(d["facets"]["original"]["storage"]["wholeSpanDigestVerified"],true);
    assert_eq!(d["qualification"]["generalization"],"not-assessed");
    assert!(host::request(h,&json!({"method":"knowledgeDescribe","address":"Archive/Future"})).is_err());
    assert_eq!(ask(h,json!({"method":"object","id":"Future"}))["value"]["opaque"]["future"],"must remain inspectable");
    assert_eq!(ask(h,json!({"method":"verify"}))["verified"],true);
    host::close(h);
}

#[test]
fn hybrid_model_floats_save_losslessly_and_replay_through_portable_knowledge() {
    let dir=tempfile::tempdir().unwrap();
    let network=dir.path().join("Perception.astmodel");
    let port=json!({"interface":"perception/features-v1","shape":[2],"dtype":"f32le"});
    let pin=create(&network,"Perception","model",vec![obj("Network","model:graph",json!({
        "version":1,"backend":"tensor-graph/reference-cpu-v1","inputs":{"features":port},"parameters":{},
        "nodes":[{"id":"activated","op":"relu","inputs":["features"]}],
        "outputs":{"features":{"interface":"perception/features-v1","shape":[2],"dtype":"f32le","source":"activated"}}}))]);
    let checker=dir.path().join("Assessment.astk");
    let check_pin=compiler::compile("asterion 2; package Assessment knowledge; export fn valid(value:int) -> bool = value == 30;",&checker,&[]).unwrap();
    let path=dir.path().join("Hybrid.asterion");
    compiler::compile("asterion 2; package Hybrid intelligence; export fn finish(score:list) -> int = at(score,0) + at(score,1);",&path,&[]).unwrap();
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}))["revision"].clone();
    let ready=ask(h,json!({"method":"author","expected":initial,"embedded":[
        {"path":network,"revision":pin,"link":true},{"path":checker,"revision":check_pin,"link":true}],"objects":[
        obj("Pipeline","core:pipeline",json!({"version":1,"inputs":["features"],"stages":[
            {"id":"network","kind":"model","graph":"Perception/Network","bindings":{"features":{"input":"features"}}},
            {"id":"finish","kind":"core","entry":"Hybrid/finish","bindings":{"score":{"stage":"network","output":"features","interface":"perception/features-v1","shape":[2],"fixedPoint":100}}}
        ],"output":"finish"})),
        obj("Composition","knowledge:composition",json!({"version":1,"members":{},"bindings":{},
            "execution":{"kind":"hybrid","target":"Hybrid/Pipeline"},
            "checks":[{"entry":"Assessment/valid","resultParameter":"value","equals":true,"claim":"Independent fixed-point result check"}]}))
    ]}))["revision"].clone();
    let output=ask(h,json!({"method":"knowledgeApply","expected":ready,"address":"Hybrid/Composition","id":"Evidence",
        "inputs":{"features":{"interface":"perception/features-v1","shape":[2],"dtype":"f32le","values":[-0.0,0.3]}}}));
    assert_eq!(output["result"],30);assert_eq!(output["committed"],true);
    assert_eq!(output["execution"]["stages"][0]["receipt"]["outputs"]["features"]["values"][1].as_f64().unwrap(),0.3f32 as f64);
    let core_steps=output["execution"]["stages"][1]["receipt"]["steps"].as_u64().unwrap();
    let check_steps=output["evaluations"][0]["receipt"]["steps"].as_u64().unwrap();
    assert_eq!(output["aggregateCoreSteps"],core_steps+check_steps);assert_eq!(output["coreEvaluationSteps"],check_steps);
    let persisted=ask(h,json!({"method":"object","id":"Evidence"}));
    assert_eq!(persisted["value"]["receiptEncoding"],"canonical-json-f64/1");
    asterion_store::canonical(&persisted).unwrap();
    assert!(persisted["value"]["receipt"]["f64"].as_array().unwrap().len()>=4);
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(h,json!({"method":"knowledgeReplay","id":"Evidence"}))["verified"],true);
    assert_eq!(ask(h,json!({"method":"verify"}))["verified"],true);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],output["revision"]);
    host::close(h);
    assert_eq!(Package::open(&network).unwrap().head("main").unwrap(),pin);
    assert_eq!(Package::open(&checker).unwrap().head("main").unwrap(),check_pin);
}
