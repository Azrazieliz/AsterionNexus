#![recursion_limit = "512"]
use asterion_store::{host,persistence::hash};
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn long_context_uses_peak_liveness_not_total_intermediates(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Long.asterion");
    let file=dir.path().join("features.bin");
    let n=4096*1024usize;let shape=json!([4096,1024]);
    // FP16 source expands to a real 16-MiB decoded activation.
    let mut raw=vec![0u8;n*2];for x in raw.chunks_exact_mut(2){x.copy_from_slice(&0x3c00u16.to_le_bytes());}
    std::fs::write(&file,&raw).unwrap();
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Long"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let graph=json!({"id":"network","type":"model:graph","refs":[],"value":{
        "version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":{"interface":"features/v1","shape":shape,"dtype":"f32le"}},
        "parameters":{},"nodes":[
            {"id":"a","op":"add","inputs":["x","x"]},
            {"id":"b","op":"add","inputs":["a","a"]},
            {"id":"c","op":"add","inputs":["b","b"]},
            {"id":"d","op":"add","inputs":["c","c"]}],
        "outputs":{"y":{"interface":"features/v1","shape":shape,"dtype":"f32le","source":"d"}}}});
    let state=ask(h,json!({"method":"author","expected":base["revision"],"resources":[{"name":"features","path":file}],
        "objects":[{"id":"Input","type":"model:tensor","refs":[],"value":{"version":1,"resource":"features","shape":shape,
            "dtype":"f16le","interface":"features/v1","sha256":hash(&raw)}},graph]}));
    let g=ask(h,json!({"method":"modelGraph","address":"Long/network"}));
    assert_eq!(g["referenceExecution"]["required"]["decodedValueBytes"],83_886_080);
    assert_eq!(g["referenceExecution"]["required"]["peakLiveValueBytes"],33_554_432);
    assert_eq!(g["referenceExecution"]["withinBudgets"],false);
    assert_eq!(g["referenceExecution"]["withinBinaryExecutionBudgets"],true);
    let tight=json!({"liveValueBytes":16_777_216,"workUnits":100_000_000});
    let plan=ask(h,json!({"method":"modelGraph","address":"Long/network","executionBudget":tight}));
    assert_eq!(plan["requestedBinaryExecution"]["withinBudgets"],false);
    assert!(plan["requestedBinaryExecution"]["exceeded"].as_array().unwrap().iter().any(|e|e["metric"]=="peakLiveValueBytes"));
    let q=json!({"method":"modelMaterialize","expected":state["revision"],"address":"Long/network",
        "id":"Result","conditioning":{"x":{"tensor":"Long/Input"}}});
    let mut denied=q.clone();denied["executionBudget"]=tight;
    assert!(host::request(h,&denied).is_err());
    let mut denied=q.clone();denied["executionBudget"]=json!({"workUnits":1000});
    assert!(host::request(h,&denied).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    let result=ask(h,q);
    assert_eq!(result["peakLiveValueBytes"],33_554_432);
    assert_eq!(result["retainedOutputBytes"],16_777_216);
    assert_eq!(result["work"],16_777_216);
    let expected=(0..n).flat_map(|_|16f32.to_le_bytes()).collect::<Vec<_>>();
    assert_eq!(result["outputs"]["y"]["sha256"],hash(&expected));
    assert_eq!(ask(h,json!({"method":"tensorVerify","address":"Long/Result.Output.y"}))["wholeTensorDigestVerified"],true);
    assert_eq!(host::range(h,"Result.Output.y",16_777_208,16_777_216).unwrap(),expected[16_777_208..]);
    host::close(h);
}
