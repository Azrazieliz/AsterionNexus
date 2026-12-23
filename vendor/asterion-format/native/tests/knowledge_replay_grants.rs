//! Stored, correctly hashed evidence cannot grant execution resources. Exact
//! historical configurations are retained when the current host admits them.
use asterion_store::{canonical,host,persistence::{hash,Delta},Package};
use serde_json::{json,Value};

fn object(id:&str,ty:&str,value:Value)->Value {
    json!({"id":id,"type":ty,"value":value,"refs":[],"authority":"fixed"})
}
#[test]
fn replay_requires_current_grants_without_rewriting_historical_receipts() {
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Grant.asterion");
    let objects=vec![object("run","core:operator",json!({"inputs":{},"output":"int",
        "requires":[],"ensures":[],"body":{"op":"lit","value":7}})),
        object("Composition","knowledge:composition",json!({"version":1,"members":{},"bindings":{},
            "execution":{"kind":"core","target":"Grant/run"}}))];
    let revision=Package::create(&path,"Grant","intelligence","replay-grant-regression",Delta{
        objects:&objects,entrypoints:Some(json!(["run"])),..Default::default()}).unwrap();
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"presentation":false})).unwrap();
    let saved=host::request(h,&json!({"method":"knowledgeApply","address":"Grant/Composition",
        "expected":revision,"executionBudget":{"maxSteps":20_000},"id":"Original"})).unwrap();
    let original=host::request(h,&json!({"method":"object","id":"Original"})).unwrap();
    let denied=host::request(h,&json!({"method":"knowledgeReplay","id":"Original"})).unwrap_err().to_string();
    assert!(denied.contains("E_PERMISSION: knowledge replay maxSteps"),"{denied}");
    let replayed=host::request(h,&json!({"method":"knowledgeReplay","id":"Original",
        "executionBudget":{"maxSteps":20_000}})).unwrap();
    assert_eq!(replayed["verified"],true);
    assert_eq!(replayed["receiptHash"],original["value"]["receiptHash"]);

    // A package author can recompute hashes. That does not turn a stored
    // 10-million-step request into a current default 10-thousand-step grant.
    let mut forged=original.clone();forged["id"]=json!("Rehashed");
    forged["value"]["receipt"]["invocation"]["executionBudget"]["maxSteps"]=json!(10_000_000);
    forged["value"]["receipt"]["execution"]["configuration"]["maxSteps"]=json!(10_000_000);
    forged["value"]["receiptHash"]=json!(hash(canonical(&forged["value"]["receipt"]).unwrap().as_bytes()));
    let authored=host::request(h,&json!({"method":"author","expected":saved["revision"],"objects":[forged]})).unwrap();
    for grant in [json!({}),json!({"maxSteps":20_000})] {
        let denied=host::request(h,&json!({"method":"knowledgeReplay","id":"Rehashed","executionBudget":grant}))
            .unwrap_err().to_string();
        assert!(denied.contains("E_PERMISSION: knowledge replay maxSteps"),"{denied}");
    }
    assert_eq!(host::request(h,&json!({"method":"knowledgeReplay","id":"Rehashed",
        "executionBudget":{"maxSteps":10_000_000}})).unwrap()["verified"],true);
    assert_eq!(host::request(h,&json!({"method":"object","id":"Original"})).unwrap(),original);
    assert_eq!(host::request(h,&json!({"method":"inspect"})).unwrap()["revision"],authored["revision"]);
    host::close(h);
}
