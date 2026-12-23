#![recursion_limit = "512"]
use asterion_store::{host,Package,persistence::hash};
use serde_json::{json,Value};
use std::path::Path;
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn obj(id:&str,ty:&str,v:Value)->Value{json!({"id":id,"type":ty,"refs":[],"authority":"fixed","value":v})}
fn make(root:&Path,id:&str,w:f32,input:&str,output:&str)->(std::path::PathBuf,String){
    let p=root.join(format!("{id}.astmodel"));let bytes=root.join(format!("{id}.bin"));std::fs::write(&bytes,w.to_le_bytes()).unwrap();
    let h=host::open(p.to_str().unwrap(),&json!({"create":{"id":id,"profile":"model"},"edit":true})).unwrap();
    let init=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&init),"resources":[{"name":"weights","path":bytes}],"objects":[
        obj("W","model:tensor",json!({"version":1,"resource":"weights","shape":[1,1],"dtype":"f32le","sha256":hash(&w.to_le_bytes())})),
        obj("graph","model:graph",json!({"version":1,"backend":"tensor-graph/reference-cpu-v1",
            "inputs":{"x":{"interface":input,"shape":[1,1],"dtype":"f32le"}},"parameters":{"W":format!("{id}/W")},
            "nodes":[{"id":"linear","op":"linear","inputs":["x","W"]}],
            "outputs":{"y":{"interface":output,"shape":[1,1],"dtype":"f32le","source":"linear"}}}))
    ]}));
    host::close(h);(p,rev(&state).to_owned())
}
fn cond(port:&str,x:i64)->Value{json!({"interface":port,"shape":[1,1],"dtype":"f32le","values":[x]})}
#[test]
fn shared_activations_and_non_destructive_graph_composition(){
    let dir=tempfile::tempdir().unwrap();
    let (a,ap)=make(dir.path(),"First",2.,"features/v1","latent/v1");
    let (b,bp)=make(dir.path(),"Second",3.,"latent/v1","score/v1");
    let root=dir.path().join("Combined.astmodel");
    let h=host::open(root.to_str().unwrap(),&json!({"create":{"id":"Combined","profile":"model"},"edit":true,"dependencies":[a,b]})).unwrap();
    let init=ask(h,json!({"method":"inspect"}));let replacement=dir.path().join("replace.bin");std::fs::write(&replacement,4f32.to_le_bytes()).unwrap();
    let state=ask(h,json!({"method":"author","expected":rev(&init),"embedded":[{"path":a,"revision":ap,"link":true},{"path":b,"revision":bp,"link":true}],
        "resources":[{"name":"replacement","path":replacement}],
        "objects":[obj("replacement","model:tensor",json!({"version":1,"resource":"replacement","shape":[1,1],"dtype":"f32le","sha256":hash(&4f32.to_le_bytes())}))]}));
    let q=json!({"method":"modelCompose","expected":rev(&state),"id":"chain","left":"First/graph","right":"Second/graph",
        "connections":{"x":"y"},"keepLeftOutputs":true,
        "checks":[{"conditioning":{"L.x":cond("features/v1",4)},"expected":{"L.y":[8],"R.y":[24]},"toleranceMicros":0}]});
    let mut bad=q.clone();bad["connections"]["x"]=json!("missing");assert!(host::request(h,&bad).is_err());
    let mut bad=q.clone();bad["checks"][0]["expected"]["R.y"]=json!([23]);assert!(host::request(h,&bad).is_err());
    let mut preview=q.clone();preview["previewOnly"]=json!(true);
    assert_eq!(ask(h,preview)["committed"],false);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],rev(&state));
    let merged=ask(h,q.clone());assert_eq!(merged["committed"],true);
    let first=ask(h,json!({"method":"modelRunCached","address":"First/graph","conditioning":{"x":cond("features/v1",4)}}));
    assert_eq!(first["cacheHits"],0);
    let chain=json!({"method":"modelRunCached","address":"Combined/chain","conditioning":{"L.x":cond("features/v1",4)}});
    let run=ask(h,chain.clone());assert_eq!(run["outputs"]["R.y"]["values"][0].as_f64(),Some(24.));assert_eq!(run["cacheHits"],1);
    let again=ask(h,chain.clone());assert_eq!(again["cacheHits"],2);assert_eq!(again["executedWork"],0);
    let surgery=json!({"method":"modelReconstruct","expected":rev(&merged),"id":"different","source":"Combined/chain",
        "replaceParameters":{"R.W":"Combined/replacement"},
        "checks":[{"conditioning":{"L.x":cond("features/v1",4)},"expected":{"L.y":[8],"R.y":[32]},"toleranceMicros":0}]});
    let next=ask(h,surgery.clone());assert_eq!(next["committed"],true);
    let run=ask(h,json!({"method":"modelRunCached","address":"Combined/different","conditioning":{"L.x":cond("features/v1",4)}}));
    assert_eq!(run["outputs"]["R.y"]["values"][0].as_f64(),Some(32.));assert_eq!(run["cacheHits"],1);
    assert_eq!(ask(h,chain)["outputs"]["R.y"]["values"][0].as_f64(),Some(24.));
    assert!(host::request(h,&surgery).is_err());
    assert!(ask(h,json!({"method":"modelCacheStats"}))["hits"].as_u64().unwrap()>=4);
    assert_eq!(ask(h,json!({"method":"modelCacheClear"}))["entries"],0);
    host::close(h);
    let h=host::open(root.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(h,json!({"method":"modelRun","address":"Combined/different","conditioning":{"L.x":cond("features/v1",4)}}))["outputs"]["R.y"]["values"][0].as_f64(),Some(32.));
    host::close(h);assert_eq!(Package::open(a).unwrap().head("main").unwrap(),ap);assert_eq!(Package::open(b).unwrap().head("main").unwrap(),bp);
}
