#![recursion_limit = "512"]
//! Numerical scale is distinct from the logical storage envelope.
use asterion_store::{host,persistence::hash};
use serde_json::{json,Value};

fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn tensor(id:&str,resource:&str,shape:Value,dtype:&str,bytes:&[u8])->Value{
    json!({"id":id,"type":"model:tensor","refs":[],"value":{"version":1,"resource":resource,
        "shape":shape,"dtype":dtype,"sha256":hash(bytes)}})
}
fn graph(id:&str,shape:Value,weight:&str,out:Value)->Value{
    json!({"id":id,"type":"model:graph","refs":[],"value":{
        "version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":{"interface":"matrix/input","shape":shape,"dtype":"f32le"}},
        "parameters":{"W":weight},"nodes":[{"id":"product","op":"matmul","inputs":["x","W"]}],
        "outputs":{"y":{"interface":"matrix/output","shape":out,"dtype":"f32le","source":"product"}}
    }})
}

#[test]
fn scaled_matmul_and_large_storage_are_separate_capabilities(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Scale.astmodel");
    let weights_path=dir.path().join("matrix.bin");
    let large_path=dir.path().join("large.bin");
    const N:usize=1024;
    let mut w=vec![0f32;N*N];
    for j in 0..N{w[j*N+j]=2.;w[((j+1)%N)*N+j]=3.;}
    let raw=w.iter().flat_map(|x|x.to_le_bytes()).collect::<Vec<_>>();
    std::fs::write(&weights_path,&raw).unwrap();
    // 32 MiB logical FP16 resource, with a different finite value in
    // every chunk. Verify its complete digest through the native reader.
    let mut large=vec![0u8;4096*4096*2];
    for (i,chunk) in large.chunks_mut(1<<20).enumerate(){
        for value in chunk.chunks_exact_mut(2){value.copy_from_slice(&(0x3c00u16+i as u16).to_le_bytes());}
    }
    std::fs::write(&large_path,&large).unwrap();
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Scale","profile":"model"},"edit":true})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":initial["revision"],
        "resources":[{"name":"weights","path":weights_path},{"name":"large","path":large_path}],
        "objects":[tensor("W","weights",json!([N,N]),"f32le",&raw),
            tensor("Large","large",json!([4096,4096]),"f16le",&large),
            graph("network",json!([2,3,N]),"Scale/W",json!([2,3,N])),
            graph("longContext",json!([4096,N]),"Scale/W",json!([4096,N])),
            graph("largeGraph",json!([4096]),"Scale/Large",json!([4096])),
            graph("wrong",json!([N-1]),"Scale/W",json!([N]))]}));
    let desc=ask(h,json!({"method":"modelGraph","address":"Scale/network"}));
    assert_eq!(desc["shapes"]["product"],json!([2,3,N]));
    assert_eq!(desc["referenceExecution"]["required"]["workUnits"],6*N*N);
    assert_eq!(desc["referenceExecution"]["withinBudgets"],true);
    let x=(0..6*N).map(|i|(i%31)as i64-15).collect::<Vec<_>>();
    let cond=json!({"x":{"interface":"matrix/input","shape":[2,3,N],"dtype":"f32le","values":x}});
    let result=ask(h,json!({"method":"modelRun","address":"Scale/network","conditioning":cond}));
    assert_eq!(result["work"],6*N*N);
    let actual=result["outputs"]["y"]["values"].as_array().unwrap();
    for batch in 0..6{for j in 0..N{
        let target=2*x[batch*N+j]+3*x[batch*N+(j+1)%N];
        assert_eq!(actual[batch*N+j].as_f64(),Some(target as f64));
    }}
    let verified=ask(h,json!({"method":"tensorVerify","address":"Scale/Large"}));
    assert_eq!(verified["shape"],json!([4096,4096]));
    assert_eq!(verified["byteLength"],33_554_432);
    assert_eq!(verified["wholeTensorDigestVerified"],true);
    assert_eq!(verified["referenceExecution"]["withinElementLimit"],false);
    let export=dir.path().join("exported.bin");
    let q=json!({"method":"tensorExport","address":"Scale/Large","expected":verified["revision"],
        "sha256":verified["sha256"],"maxBytes":33_554_432,"path":export});
    let mut denied=q.clone();denied["maxBytes"]=json!(1);
    assert!(host::request(h,&denied).is_err());assert!(!export.exists());
    denied=q.clone();denied["expected"]=initial["revision"].clone();
    assert!(host::request(h,&denied).is_err());assert!(!export.exists());
    assert_eq!(ask(h,q.clone())["tensor"]["wholeTensorDigestVerified"],true);
    assert_eq!(hash(&std::fs::read(&export).unwrap()),hash(&large));
    assert!(host::request(h,&q).is_err());
    let start=(1<<20)-4;let end=(1<<20)+4;
    let range=ask(h,json!({"method":"tensorRead","address":"Scale/Large","start":start,"end":end}));
    let expected=large[start..end].iter().map(|b|format!("{b:02x}")).collect::<String>();
    assert_eq!(range["bytes"],expected);
    let g=ask(h,json!({"method":"modelGraph","address":"Scale/largeGraph"}));
    assert_eq!(g["referenceExecution"]["required"]["tensorElements"],16_777_216);
    assert_eq!(g["referenceExecution"]["withinBudgets"],false);
    assert!(g["referenceExecution"]["exceeded"].as_array().unwrap().iter().any(|e|e["metric"]=="tensorElements"));
    let error=host::request(h,&json!({"method":"modelRun","address":"Scale/largeGraph","conditioning":{}})).unwrap_err();
    assert!(error.to_string().contains("reference graph tensor"));
    let long=ask(h,json!({"method":"modelGraph","address":"Scale/longContext"}));
    assert_eq!(long["referenceExecution"]["required"]["workUnits"],4_294_967_296u64);
    assert_eq!(long["referenceExecution"]["required"]["inlineOutputElements"],4_194_304);
    assert_eq!(long["referenceExecution"]["withinBudgets"],false);
    assert!(host::request(h,&json!({"method":"modelGraph","address":"Scale/wrong"})).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(h,json!({"method":"tensorDescribe","address":"Scale/Large"}))["sha256"],hash(&large));
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
}

#[test]
fn topology_above_reference_execution_limit_remains_typed_and_inspectable(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Topology.astmodel");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Topology","profile":"model"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let mut previous="x".to_string();let mut nodes=vec![];
    for i in 0..1024{
        let id=format!("layer{i}");
        nodes.push(json!({"id":id,"op":"identity","inputs":[previous]}));
        previous=id;
    }
    let definition=json!({"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":{"interface":"features/v1","shape":[8,64],"dtype":"f32le"}},
        "parameters":{},"nodes":nodes,
        "outputs":{"y":{"interface":"features/v1","shape":[8,64],"dtype":"f32le","source":previous}}});
    let state=ask(h,json!({"method":"author","expected":base["revision"],"objects":[
        {"id":"graph","type":"model:graph","refs":[],"value":definition}]}));
    let g=ask(h,json!({"method":"modelGraph","address":"Topology/graph"}));
    assert_eq!(g["nodes"].as_array().unwrap().len(),1024);
    assert_eq!(g["referenceExecution"]["required"]["nodes"],1024);
    assert_eq!(g["referenceExecution"]["required"]["workUnits"],524288);
    assert_eq!(g["referenceExecution"]["exceeded"],json!([{"metric":"nodes","required":1024,"limit":256}]));
    assert_eq!(g["referenceExecution"]["withinBudgets"],false);
    assert!(host::request(h,&json!({"method":"modelRun","address":"Topology/graph","conditioning":{}})).unwrap_err()
        .to_string().contains("reference graph topology"));
    assert_eq!(ask(h,json!({"method":"object","id":"graph"}))["value"],definition);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
}
