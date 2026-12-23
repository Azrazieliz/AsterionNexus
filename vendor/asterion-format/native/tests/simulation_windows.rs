use asterion_store::host;
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn long_simulations_resume_exact_source_and_replay_independent_windows(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Dynamics.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Dynamics"},"edit":true})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let authored=ask(h,json!({"method":"author","expected":start["revision"],"objects":[
        {"id":"factor","type":"core:data","authority":"editable","refs":[],"value":2},
        {"id":"system","type":"simulation:system","authority":"fixed","refs":[],"value":{
            "initial":0,"maxTicks":1000000,"transition":"Dynamics/step"}}]}));
    let source=ask(h,json!({"method":"compileAdd","expected":authored["revision"],"source":
        "asterion 2; package Dynamics intelligence; export fn step(state:int,tick:int) -> int = state + read(Dynamics/factor);"}));
    let first=ask(h,json!({"method":"simulationAdvance","expected":source["revision"],"id":"First",
        "address":"Dynamics/system","ticks":3000}));
    assert_eq!(first["window"]["state"],6000);
    assert_eq!(first["window"]["sourceRevision"],source["revision"]);
    let edited=ask(h,json!({"method":"edit","expected":first["revision"],"id":"factor","value":9}));
    let second=ask(h,json!({"method":"simulationAdvance","expected":edited["revision"],"id":"Second",
        "address":"Dynamics/system","from":"First","ticks":1500}));
    assert_eq!(second["window"]["start"],3000);assert_eq!(second["window"]["end"],4500);
    assert_eq!(second["window"]["state"],9000);
    assert_eq!(second["window"]["startChain"],first["window"]["chain"]);
    assert_eq!(second["window"]["sourceRevision"],source["revision"]);
    assert_eq!(ask(h,json!({"method":"simulationVerify","id":"Second"}))["verified"],true);
    let stale=json!({"method":"simulationAdvance","expected":edited["revision"],"id":"Stale",
        "address":"Dynamics/system","from":"Second","ticks":1});
    assert!(host::request(h,&stale).is_err());
    let mut forged=ask(h,json!({"method":"object","id":"Second"}));forged["id"]=json!("Forged");forged["value"]["state"]=json!(7);
    let state=ask(h,json!({"method":"author","expected":second["revision"],"objects":[forged]}));
    assert!(host::request(h,&json!({"method":"simulationVerify","id":"Forged"})).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(h,json!({"method":"simulationVerify","id":"Second"}))["verified"],true);
    assert_eq!(ask(h,json!({"method":"object","id":"factor"}))["value"],9);
    host::close(h);
}
