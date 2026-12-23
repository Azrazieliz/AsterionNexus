#![recursion_limit = "512"]
//! Release qualification: one content-defined portable file, not independent
//! demonstration applications. All displayed experiment data is obtained
//! through actual runtime requests and all external libraries are pinned.
use asterion_store::{host,scene,session::Session,Package,persistence::hash};
use serde_json::{json,Value};
use std::{path::PathBuf,sync::atomic::AtomicBool};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn obj(id:&str,ty:&str,value:Value,editable:bool)->Value{
    json!({"id":id,"type":ty,"refs":[],"authority":if editable{"editable"}else{"fixed"},"value":value})
}
#[test]
fn heterogeneous_portable_computational_workspace_qualification(){
    let dir=tempfile::tempdir().unwrap();
    let library=dir.path().join("LabRules.astk");
    let knowledge_pin=asterion_store::compiler::compile(
        "asterion 2; package LabRules knowledge; export fn effort(load:int,tick:int) -> int = load * tick;",
        &library,&[]).unwrap();
    let model=dir.path().join("LabNumerics.astmodel");
    let mh=host::open(model.to_str().unwrap(),&json!({"create":{"id":"LabNumerics","profile":"model"},"edit":true})).unwrap();
    let blank=ask(mh,json!({"method":"inspect"}));
    let shape=json!([256,1024]);
    let graph=obj("calibrate","model:graph",json!({
        "version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":{"interface":"lab/features","shape":shape,"dtype":"f32le"}},
        "parameters":{},"nodes":[{"id":"sum","op":"add","inputs":["x","x"]},
            {"id":"mean","op":"reduceMean","inputs":["sum"],"axis":-1}],
        "outputs":{"field":{"source":"sum","interface":"lab/features","shape":shape,"dtype":"f32le"},
            "mean":{"source":"mean","interface":"lab/means","shape":[256],"dtype":"f32le"}}}),false);
    let authored=ask(mh,json!({"method":"author","expected":rev(&blank),"objects":[graph]}));
    let model_pin=rev(&authored).to_owned();host::close(mh);
    let raw=(0..256*1024usize).flat_map(|i|((i%1024)as f32).to_le_bytes()).collect::<Vec<_>>();
    let input=dir.path().join("measurements.bin");std::fs::write(&input,&raw).unwrap();
    let path=dir.path().join("QualificationLab.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"QualificationLab"},"edit":true,
        "dependencies":[library,model]})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let source=format!("asterion 2; package QualificationLab intelligence; use LabRules at \"{knowledge_pin}\"; export fn step(state:int,tick:int) -> int = state + read(QualificationLab/rate); export fn feasible(x:int) -> bool = x < 4999; export fn score(x:int) -> int = x; export fn trace(rate:int,tick:int) -> list = vector(0,call(LabRules/effort,load=rate,tick=tick),0);");
    let authored=ask(h,json!({"method":"author","expected":rev(&initial),
        "embedded":[{"path":library,"revision":knowledge_pin,"link":true},{"path":model,"revision":model_pin,"link":true}],
        "resources":[{"name":"measurements","path":input}],"objects":[
            obj("rate","core:data",json!(3),true),
            obj("Input","model:tensor",json!({"version":1,"resource":"measurements","shape":shape,"dtype":"f32le",
                "interface":"lab/features","sha256":hash(&raw)}),false),
            obj("dynamics","simulation:system",json!({"initial":0,"maxTicks":1000000,"transition":"QualificationLab/step"}),false),
            obj("bound","theory:linear-certificate",json!({"version":1,"variables":["a","b"],
                "assumptions":[{"terms":{"a":1},"bound":100},{"terms":{"b":1},"bound":200}],
                "conclusion":{"terms":{"a":1,"b":1},"bound":300},
                "certificate":{"scale":1,"multipliers":[{"premise":0,"weight":1},{"premise":1,"weight":1}]},
                "witness":{"denominator":1,"numerators":{"a":1,"b":1}}}),false)
        ]}));
    let state=ask(h,json!({"method":"compileAdd","expected":rev(&authored),"source":source}));
    let materialized=ask(h,json!({"method":"modelMaterialize","expected":rev(&state),"address":"LabNumerics/calibrate",
        "id":"Calibration","conditioning":{"x":{"tensor":"QualificationLab/Input"}}}));
    assert_eq!(materialized["outputs"]["field"]["byteLength"],1_048_576);
    let mean=host::range(h,"Calibration.Output.mean",0,1024).unwrap();
    assert!(mean.chunks_exact(4).all(|x|f32::from_le_bytes(x.try_into().unwrap())==1023.));
    let first=ask(h,json!({"method":"simulationAdvance","expected":rev(&materialized),"address":"QualificationLab/dynamics",
        "id":"FirstWindow","ticks":3000}));
    let second=ask(h,json!({"method":"simulationAdvance","expected":rev(&first),"address":"QualificationLab/dynamics",
        "id":"SecondWindow","from":"FirstWindow","ticks":1500}));
    assert_eq!(second["window"]["state"],13500);
    assert_eq!(ask(h,json!({"method":"simulationVerify","id":"SecondWindow"}))["verified"],true);
    let theorem=ask(h,json!({"method":"proof","id":"bound"}));
    assert_eq!(theorem["state"],"proven");
    let problem=json!({"version":1,"domains":{"x":{"min":0,"max":4999}},
        "constraints":[{"entry":"QualificationLab/feasible"}],"objectives":[{"entry":"QualificationLab/score","direction":"max"}],"limit":4});
    let a=ask(h,json!({"method":"constraintSolvePage","expected":rev(&second),"problem":problem,"inputs":{},"start":0,"count":4096}));
    let b=ask(h,json!({"method":"constraintSolvePage","expected":rev(&second),"problemHash":a["problem"],
        "problem":problem,"inputs":{},"start":4096,"count":904}));
    let result=ask(h,json!({"method":"constraintCollect","expected":rev(&second),"problem":problem,"inputs":{},
        "problemHash":a["problem"],"windows":[{"start":0,"count":4096,"evidence":a["evidence"]},
            {"start":4096,"count":904,"evidence":b["evidence"]}]}));
    assert_eq!(result["status"],"optimal-in-domain");
    assert_eq!(result["solutions"][0]["assignment"]["x"],4998);
    let summary=obj("results","core:data",json!({
        "history":[0,first["window"]["state"],second["window"]["state"]],
        "candidates":result["tested"],"optimum":result["solutions"][0]["assignment"]["x"],
        "proof":theorem["state"],"tensorElements":262144,"searchReceipt":result}),false);
    let workspace=obj("workspace","core:representation",json!({"kind":"workspace","version":1,
        "title":"Integrated computational laboratory","navigation":"sidebar","sections":[
        {"id":"explore","title":"Experiment","layout":{"id":"root","type":"column","children":[
            {"id":"plot","type":"viewport","title":"Live load displacement","projection":"series","source":"QualificationLab/trace","live":true,
                "clock":"tick","bindings":{"rate":{"source":"QualificationLab/rate"}},"minHeight":330},
            {"id":"rateControl","type":"binding","title":"Load rate","source":"QualificationLab/rate","editable":true,"range":{"min":1,"max":20}},
            {"id":"clock","type":"timeline","title":"Experiment clock","duration":20,
                "stages":[{"title":"Initial","tick":0},{"title":"Midpoint","tick":10},{"title":"Final","tick":20}]}]}},
        {"id":"results","title":"Verified results","layout":{"id":"summary","type":"column","children":[
            {"id":"history","type":"viewport","title":"Persistent simulation checkpoints","projection":"series","source":"QualificationLab/results","path":"/value/history","minHeight":330},
            {"id":"count","type":"binding","title":"Verified candidates","source":"QualificationLab/results","path":"/value/candidates"},
            {"id":"best","type":"binding","title":"Optimal feasible value","source":"QualificationLab/results","path":"/value/optimum"},
            {"id":"proof","type":"binding","title":"Linear bound","source":"QualificationLab/results","path":"/value/proof"},
            {"id":"elements","type":"binding","title":"Calibrated tensor elements","source":"QualificationLab/results","path":"/value/tensorElements"}]}},
        {"id":"authority","title":"Authority","layout":{"id":"authorityText","type":"text","title":"Portable computational sources",
            "text":"This laboratory embeds independently pinned knowledge and numerical packages. The original source packages and prior revisions remain immutable."}}
        ]}),true);
    let published=ask(h,json!({"method":"author","expected":rev(&second),"home":"workspace","objects":[summary,workspace]}));
    host::close(h);
    let c=AtomicBool::new(false);
    let mut s=Session::open(&path,&[],true,false).unwrap();s.reading=true;s.reading_home().unwrap();
    assert_eq!(s.revision,rev(&published));
    s.request(&json!({"method":"workspaceActivate","node":"plot","expected":s.revision}),&c).unwrap();
    s.request(&json!({"method":"workspaceSeek","node":"clock","tick":10,"expected":s.revision}),&c).unwrap();
    let before=scene::render(&s,1200,820,&c).unwrap();assert!(before.diagnostic.is_none(),"{:?}",before.diagnostic);
    let changed=s.request(&json!({"method":"workspaceCommand","expected":s.revision,"text":"increase Load rate by 2"}),&c).unwrap();
    assert_eq!(s.request(&json!({"method":"run","entry":"QualificationLab/trace","inputs":{"rate":5,"tick":10}}),&c).unwrap()["result"],json!([0,50,0]));
    assert_eq!(s.request(&json!({"method":"simulationVerify","id":"SecondWindow"}),&c).unwrap()["verified"],true);
    assert!(s.request(&json!({"method":"workspaceCommand","expected":rev(&published),"text":"set Load rate to 1"}),&c).is_err());
    let after=scene::render(&s,1200,820,&c).unwrap();assert!(after.diagnostic.is_none(),"{:?}",after.diagnostic);
    assert_ne!(before.pixels.data(),after.pixels.data());
    assert_eq!(s.revision,rev(&changed));
    s.request(&json!({"method":"workspaceSection","section":1,"expected":s.revision}),&c).unwrap();
    if let Some(d)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let d=PathBuf::from(d);std::fs::create_dir_all(&d).unwrap();
        before.pixels.save_png(d.join("13-integrated-experiment-desktop.png")).unwrap();
        after.pixels.save_png(d.join("14-integrated-edited-desktop.png")).unwrap();
        for(w,h,name)in [(1200,820,"desktop"),(390,844,"phone")]{
            let frame=scene::render(&s,w,h,&c).unwrap();assert!(frame.diagnostic.is_none(),"{:?}",frame.diagnostic);
            frame.pixels.save_png(d.join(format!("15-integrated-results-{name}.png"))).unwrap();
        }
        // Duplicate the complete database only after closing the writable session.
        let pin=s.revision.clone();drop(s);
        let target=d.join("QualificationLab.asterion");
        let p=Package::open(&path).unwrap();p.duplicate(&target,&pin).unwrap();
        let portable=host::open(target.to_str().unwrap(),&json!({})).unwrap();
        assert_eq!(ask(portable,json!({"method":"tensorVerify","address":"QualificationLab/Calibration.Output.field"}))["wholeTensorDigestVerified"],true);
        assert_eq!(ask(portable,json!({"method":"simulationVerify","id":"SecondWindow"}))["verified"],true);
        assert_eq!(ask(portable,json!({"method":"proof","id":"bound"}))["state"],"proven");
        host::close(portable);
    }
    assert_eq!(Package::open(&library).unwrap().head("main").unwrap(),knowledge_pin);
    assert_eq!(Package::open(&model).unwrap().head("main").unwrap(),model_pin);
}
