#![recursion_limit = "512"]
use asterion_store::host;
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn operator_attributes_bind_cache_and_shapes(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Math.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Math"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let graph=|id:&str,perm:Value|json!({"id":id,"type":"model:graph","refs":[],"value":{
        "version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":{"interface":"matrix/v1","shape":[2,2],"dtype":"f32le"}},
        "parameters":{},"nodes":[{"id":"result","op":"transpose","inputs":["x"],"perm":perm}],
        "outputs":{"y":{"interface":"matrix/v1","shape":[2,2],"dtype":"f32le","source":"result"}}}});
    let state=ask(h,json!({"method":"author","expected":base["revision"],"objects":[
        graph("original",json!([0,1])),graph("swap",json!([1,0])),graph("invalid",json!([0,0]))]}));
    let cond=json!({"x":{"interface":"matrix/v1","shape":[2,2],"dtype":"f32le","values":[1,2,3,4]}});
    let a=ask(h,json!({"method":"modelRunCached","address":"Math/original","conditioning":cond}));
    assert_eq!(a["outputs"]["y"]["values"],json!([1.0,2.0,3.0,4.0]));
    let b=ask(h,json!({"method":"modelRunCached","address":"Math/swap","conditioning":cond}));
    assert_eq!(b["cacheHits"],0);
    assert_eq!(b["outputs"]["y"]["values"],json!([1.0,3.0,2.0,4.0]));
    let again=ask(h,json!({"method":"modelRunCached","address":"Math/swap","conditioning":cond}));
    assert_eq!(again["cacheHits"],1);
    assert!(host::request(h,&json!({"method":"modelGraph","address":"Math/invalid"})).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
}
