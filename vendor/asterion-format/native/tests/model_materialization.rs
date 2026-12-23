#![recursion_limit = "512"]
use asterion_store::{host,Package,persistence::hash};
use serde_json::{json,Value};

fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn binary_graph_results_are_atomic_typed_and_reusable(){
    let dir=tempfile::tempdir().unwrap();
    let model=dir.path().join("BinaryOps.astmodel");
    let mh=host::open(model.to_str().unwrap(),&json!({"create":{"id":"BinaryOps","profile":"model"},"edit":true})).unwrap();
    let base=ask(mh,json!({"method":"inspect"}));
    let shape=json!([256,1024]);
    let graph=|id:&str,interface:&str|json!({"id":id,"type":"model:graph","authority":"fixed","refs":[],"value":{
        "version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":{"interface":interface,"shape":shape,"dtype":"f32le"}},
        "parameters":{},"nodes":[{"id":"sum","op":"add","inputs":["x","x"]}],
        "outputs":{"y":{"interface":"features/v1","shape":shape,"dtype":"f32le","source":"sum"}}}});
    let ms=ask(mh,json!({"method":"author","expected":base["revision"],"objects":[graph("double","features/v1"),graph("wrong","other/v1")]}));
    let model_pin=ms["revision"].as_str().unwrap().to_owned();host::close(mh);
    let path=dir.path().join("Binary.asterion");
    let input=dir.path().join("input.bin");
    let values=(0..256*1024).map(|i|(i%31)as f32-15.).collect::<Vec<_>>();
    let raw=values.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();
    std::fs::write(&input,&raw).unwrap();
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Binary"},"edit":true,"dependencies":[model]})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let ready=ask(h,json!({"method":"author","expected":base["revision"],
        "embedded":[{"path":model,"revision":model_pin,"link":true}],
        "resources":[{"name":"input","path":input}],"objects":[
            {"id":"Input","type":"model:tensor","authority":"fixed","refs":[],"value":{
                "version":1,"resource":"input","shape":shape,"dtype":"f32le","interface":"features/v1","sha256":hash(&raw)}}]}));
    let ready_pin=ready["revision"].as_str().unwrap().to_owned();
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let g=ask(h,json!({"method":"modelGraph","address":"BinaryOps/double"}));
    assert_eq!(g["referenceExecution"]["withinBudgets"],false);
    assert_eq!(g["referenceExecution"]["withinBinaryExecutionBudgets"],true);
    let q=json!({"method":"modelMaterialize","expected":ready_pin,"address":"BinaryOps/double","id":"First",
        "conditioning":{"x":{"tensor":"Binary/Input"}}});
    let mut wrong=q.clone();wrong["address"]=json!("BinaryOps/wrong");
    assert!(host::request(h,&wrong).is_err());
    let mut stale=q.clone();stale["expected"]=base["revision"].clone();assert!(host::request(h,&stale).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],ready_pin);
    let first=ask(h,q.clone());
    assert_eq!(first["committed"],true);
    assert_eq!(first["modelRevision"],model_pin);
    assert_eq!(first["outputs"]["y"]["byteLength"],1_048_576);
    let doubled=values.iter().flat_map(|x|(x*2.).to_le_bytes()).collect::<Vec<_>>();
    assert_eq!(first["outputs"]["y"]["sha256"],hash(&doubled));
    let mut collision=q;collision["expected"]=first["revision"].clone();
    assert!(host::request(h,&collision).is_err());
    let second=ask(h,json!({"method":"modelMaterialize","expected":first["revision"],"address":"BinaryOps/double",
        "id":"Second","conditioning":{"x":{"tensor":"Binary/First.Output.y"}}}));
    let quadrupled=values.iter().flat_map(|x|(x*4.).to_le_bytes()).collect::<Vec<_>>();
    assert_eq!(second["outputs"]["y"]["sha256"],hash(&quadrupled));
    assert_eq!(ask(h,json!({"method":"tensorVerify","address":"Binary/Second.Output.y"}))["wholeTensorDigestVerified"],true);
    let bytes=host::range(h,"Second.Output.y",0,1_048_576).unwrap();
    assert_eq!(bytes,quadrupled);
    let record=ask(h,json!({"method":"object","id":"Second"}));
    assert_eq!(record["value"]["receipt"]["inputs"]["x"]["sha256"],hash(&doubled));
    assert_eq!(record["value"]["receipt"]["inputRevision"],first["revision"]);
    host::close(h);
    let r=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(r,json!({"method":"tensorVerify","address":"Binary/Second.Output.y"}))["sha256"],hash(&quadrupled));
    assert!(host::request(r,&json!({"method":"modelMaterialize","expected":second["revision"],"address":"BinaryOps/double","id":"Denied","conditioning":{"x":{"tensor":"Binary/Input"}}})).is_err());
    assert_eq!(ask(r,json!({"method":"inspect"}))["revision"],second["revision"]);
    host::close(r);
    assert_eq!(Package::open(&model).unwrap().head("main").unwrap(),model_pin);
}
