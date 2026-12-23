use asterion_store::{host,Package};
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap()}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn frozen_reference_upgrade_is_explicit_and_evaluated(){
    let dir=tempfile::tempdir().unwrap();
    let lib=dir.path().join("Library.astk");
    let libh=host::open(lib.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Library","profile":"knowledge"}})).unwrap();
    let root=ask(libh,json!({"method":"inspect"}));
    let old=ask(libh,json!({"method":"semanticModify","expected":rev(&root),"source":
        "asterion 2; package Library knowledge; export fn helper(x:int) -> int = x * 2; export fn multiply(x:int) -> int = call(Library/helper,x=x);"}));
    let new=ask(libh,json!({"method":"semanticModify","expected":rev(&old),"source":
        "asterion 2; package Library knowledge; export fn helper(x:int) -> int = x * 3;","replace":["helper"]}));
    host::close(libh);
    let path=dir.path().join("Study.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Study"},"dependencies":[lib.to_str().unwrap()]})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let source=format!("asterion 2; package Study intelligence; use Library at \"{}\"; export fn calc(x:int) -> int = call(Library/multiply,x=x);",rev(&old));
    let authored=ask(h,json!({"method":"semanticModify","expected":rev(&initial),"source":source}));
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/calc","inputs":{"x":4}}))["result"],8);
    let mut update=json!({"method":"semanticPreview","expected":rev(&authored),"dependencyUpdates":[
        {"package":"Library","from":rev(&old),"to":rev(&new),"allowChanged":["helper"]}],
        "postconditions":[{"entry":"Study/calc","inputs":{"x":4},"equals":12}]});
    let mut rejected=update.clone();rejected["dependencyUpdates"][0]["allowChanged"]=json!([]);
    assert!(host::request(h,&rejected).is_err());
    let preview=ask(h,update.clone());assert_eq!(preview["committed"],false);
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/calc","inputs":{"x":4}}))["result"],8);
    update["method"]=json!("semanticModify");update["preview"]=preview["preview"].clone();
    let applied=ask(h,update);
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/calc","inputs":{"x":4}}))["result"],12);
    assert_eq!(Package::open(&lib).unwrap().head("main").unwrap(),rev(&new));
    ask(h,json!({"method":"undo","expected":rev(&applied)}));
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/calc","inputs":{"x":4}}))["result"],8);
    host::close(h);
}
#[test]
fn controlled_language_and_experiment_and_representation_are_operational(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Experiment.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Experiment"}})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let authored=ask(h,json!({"method":"author","expected":rev(&initial),"home":"page","objects":[
        {"id":"rate","type":"core:data","refs":[],"authority":"editable","value":2},
        {"id":"page","type":"core:representation","refs":[],"authority":"editable","value":{"kind":"publication","title":"Experiment","blocks":[
            {"kind":"binding","source":"Experiment/rate","label":"Rate of motion","editable":true}]}}
    ]}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&authored),"source":
        "asterion 2; package Experiment intelligence; export fn a(x:int,y:int) -> int = x * read(Experiment/rate); export fn b(x:int,y:int) -> int = x+y;"}));
    let preview=ask(h,json!({"method":"contextCommand","expected":rev(&compiled),"text":"increase Rate of motion by 3","previewOnly":true}));
    assert_eq!(preview["after"],5);assert_eq!(ask(h,json!({"method":"object","id":"rate"}))["value"],2);
    let applied=ask(h,json!({"method":"contextCommand","expected":rev(&compiled),"text":"increase Rate of motion by 3"}));
    assert_eq!(applied["after"],5);
    assert!(host::request(h,&json!({"method":"contextCommand","expected":rev(&applied["modification"]),"text":"set missing to 1"})).is_err());
    let report=ask(h,json!({"method":"controlledExperiment","entries":["Experiment/a","Experiment/b"],"cases":[
        {"inputs":{"x":1,"y":1},"expected":5},{"inputs":{"x":1,"y":2},"expected":5},{"inputs":{"x":2,"y":1},"expected":10}
    ]}));
    assert_eq!(report["results"][0]["matches"],3);
    assert_eq!(report["results"][1]["counterexamples"],3);
    let pairs=report["results"][0]["oneVariablePairs"].as_array().unwrap();
    assert_eq!(pairs.iter().find(|p|p["variable"]=="y").unwrap()["sameOutputPairs"],1);
    let projection=ask(h,json!({"method":"representationPlan","id":"summary","source":"Experiment/rate","projection":"scalar","title":"Current rate"}));
    assert_eq!(projection["committed"],false);
    let state=ask(h,json!({"method":"inspect"}));
    ask(h,json!({"method":"author","expected":rev(&state),"objects":[projection["object"]]}));
    ask(h,json!({"method":"select","id":"summary"}));
    assert_eq!(host::frame(h,640,420).unwrap().len(),640*420*4);
    host::close(h);
}
