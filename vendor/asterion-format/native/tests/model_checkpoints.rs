#![recursion_limit = "512"]
use asterion_store::{canonical,host,persistence::hash,Package};
use serde_json::{json,Value};
use std::path::Path;
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn obj(id:&str,ty:&str,v:Value,editable:bool)->Value{json!({"id":id,"type":ty,"refs":[],"authority":if editable{"editable"}else{"fixed"},"value":v})}
fn tensor(id:&str,offset:usize,raw:&[u8],editable:bool)->Value{obj(id,"model:tensor",json!({"version":1,"resource":"initial","offset":offset,"shape":[1,1],"dtype":"f32le","sha256":hash(raw)}),editable)}
fn row(x:i64,y:i64)->Value{json!({"conditioning":{"feature":{"interface":"feature/v1","shape":[1,1],"dtype":"f32le","values":[x]}},"target":[y]})}
fn update(dir:&Path,name:&str,v:f32)->Value{
    let bytes=v.to_le_bytes();let p=dir.join(format!("{name}.bin"));std::fs::write(&p,bytes).unwrap();
    json!({"path":p,"sha256":hash(&bytes)})
}
#[test]
fn checkpoint_validates_independently_and_commits_only_selected_group(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Training.astmodel");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Training","profile":"model"},"edit":true})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let initial=dir.path().join("initial.bin");let mut raw=vec![];for v in [1f32,1.,0.]{raw.extend(v.to_le_bytes());}
    std::fs::write(&initial,&raw).unwrap();
    let graph=obj("network","model:graph",json!({"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"feature":{"interface":"feature/v1","shape":[1,1],"dtype":"f32le"}},
        "parameters":{"W":"Training/W","F":"Training/F"},
        "nodes":[{"id":"linear","op":"linear","inputs":["feature","W"]},{"id":"out","op":"multiply","inputs":["linear","F"]}],
        "outputs":{"prediction":{"interface":"prediction/v1","shape":[1,1],"dtype":"f32le","source":"out"}}}),false);
    let data=json!({"version":1,"scale":1000,"output":"prediction","train":[row(1000,2000),row(2000,4000)],"holdout":[row(3000,6000)]});
    let experiment=hash(b"authorized test recipe");
    let state=obj("state","model:state",json!({"version":1,"graph":"Training/network","graphHash":hash(canonical(&graph).unwrap().as_bytes()),
        "step":0,"seed":37,"dataset":hash(canonical(&data).unwrap().as_bytes()),"experiment":experiment,"groups":[
            {"name":"weight","trainable":true,"members":["W"],"optimizer":{"algorithm":"sgd-momentum/v1","slots":{"W":{"momentum":"Training/momentum"}}}},
            {"name":"fixed","trainable":false,"members":["F"]}]}),true);
    let ready=ask(h,json!({"method":"author","expected":rev(&start),"resources":[{"name":"initial","path":initial}],
        "objects":[tensor("W",0,&raw[0..4],true),tensor("F",4,&raw[4..8],false),tensor("momentum",8,&raw[8..12],true),graph,state]}));
    let mut u=update(dir.path(),"weight",2.);u["parameter"]=json!("W");
    let mut m=update(dir.path(),"momentum",0.5);m["parameter"]=json!("W");m["slot"]=json!("momentum");
    let req=json!({"method":"modelCheckpoint","expected":rev(&ready),"address":"Training/state","group":"weight","steps":3,
        "dataset":data,"evidence":{"backend":"test-proposed-weights","experiment":experiment,"seed":37},"updates":[u],"slots":[m]});
    let mut bad=req.clone();bad["updates"][0]["parameter"]=json!("F");
    assert!(host::request(h,&bad).is_err());
    let mut bad=req.clone();bad["updates"][0]["sha256"]=json!(hash(b"wrong"));
    assert!(host::request(h,&bad).is_err());
    let mut bad=req.clone();let x=update(dir.path(),"regress",4.);bad["updates"][0]["path"]=x["path"].clone();bad["updates"][0]["sha256"]=x["sha256"].clone();
    assert!(host::request(h,&bad).is_err());
    let mut bad=req.clone();bad["dataset"]["holdout"][0]=bad["dataset"]["train"][0].clone();
    assert!(host::request(h,&bad).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],rev(&ready));
    let done=ask(h,req.clone());assert_eq!(done["step"],3);assert_eq!(done["evaluation"]["trainAfter"],0);assert_eq!(done["evaluation"]["holdoutAfter"],0);
    assert!(host::request(h,&req).is_err());
    assert_eq!(ask(h,json!({"method":"modelState","address":"Training/state"}))["state"]["groups"][0]["step"],3);
    let run=ask(h,json!({"method":"modelRun","address":"Training/network","conditioning":{"feature":{"interface":"feature/v1","shape":[1,1],"dtype":"f32le","values":[4]}}}));
    assert_eq!(run["outputs"]["prediction"]["values"][0].as_f64(),Some(8.));
    assert_eq!(ask(h,json!({"method":"tensorVerify","address":"Training/momentum"}))["wholeTensorDigestVerified"],true);
    host::close(h);
    let p=Package::open(&path).unwrap();assert_eq!(p.head("main").unwrap(),rev(&done));
    assert_eq!(p.object(rev(&ready),"F").unwrap(),p.object(rev(&done),"F").unwrap());
    assert_ne!(p.object(rev(&ready),"W").unwrap(),p.object(rev(&done),"W").unwrap());
    assert_eq!(p.object(rev(&ready),"state").unwrap()["value"]["step"],0);
    assert_eq!(p.object(rev(&done),done["checkpoint"].as_str().unwrap()).unwrap()["value"]["from"],rev(&ready));
}
