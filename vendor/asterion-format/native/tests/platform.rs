use asterion_store::host;
use serde_json::{json,Value};
use std::{io::Write,process::{Command,Stdio}};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap()}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn create(path:&std::path::Path,id:&str)->u64{host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":id}})).unwrap()}
#[test]
fn separate_authors_merge_disjoint_fields_and_resolve_conflict(){
    let dir=tempfile::tempdir().unwrap();let local=dir.path().join("Shared.asterion");let remote=dir.path().join("Copy.asterion");
    let h=create(&local,"Shared");let start=ask(h,json!({"method":"inspect"}));
    let base=ask(h,json!({"method":"author","expected":rev(&start),"objects":[
        {"id":"data","type":"core:data","authority":"editable","refs":[],"value":{"a":1,"b":2,"c":3}}]}));
    ask(h,json!({"method":"saveAs","expected":rev(&base),"path":remote.to_str().unwrap()}));
    let r=host::open(remote.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let left=ask(h,json!({"method":"semanticModify","expected":rev(&base),"changes":[
        {"target":"data","path":"/value/a","value":10},{"target":"data","path":"/value/c","value":30}]}));
    let right=ask(r,json!({"method":"semanticModify","expected":rev(&base),"changes":[
        {"target":"data","path":"/value/b","value":20},{"target":"data","path":"/value/c","value":31}]}));
    host::close(r);
    let mut q=json!({"method":"mergePreview","base":rev(&base),"expected":rev(&left),
        "incomingPath":remote.to_str().unwrap(),"incomingRevision":rev(&right)});
    let report=ask(h,q.clone());assert_eq!(report["unresolved"],true);
    assert_eq!(report["plan"]["conflicts"][0]["path"],"/data/value/c");
    q["resolutions"]=json!({"/data/value/c":"incoming"});
    let preview=ask(h,q.clone());assert_eq!(preview["unresolved"],false);
    assert_eq!(ask(h,json!({"method":"object","id":"data"}))["value"],json!({"a":10,"b":2,"c":30}));
    q["preview"]=preview["preview"].clone();q["method"]=json!("mergeApply");
    let applied=ask(h,q);assert_eq!(applied["committed"],true);
    assert_eq!(ask(h,json!({"method":"object","id":"data"}))["value"],json!({"a":10,"b":20,"c":31}));
    assert_eq!(ask(h,json!({"method":"inspect"}))["manifest"]["metadata"]["collaboration"]["lastMerge"]["incoming"],rev(&right));
    let r=host::open(remote.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(r,json!({"method":"object","id":"data"}))["value"],json!({"a":1,"b":20,"c":31}));
    host::close(r);host::close(h);
}
#[test]
fn portable_work_shards_are_executed_in_separate_native_processes(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Worker.asterion");
    let h=create(&path,"Worker");let start=ask(h,json!({"method":"inspect"}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&start),"source":
        "asterion 2; package Worker intelligence; export fn square(x:int) -> int = x*x;"}));
    let planned=ask(h,json!({"method":"jobPlan","entry":"Worker/square","inputs":[{"x":1},{"x":2},{"x":3},{"x":4}],"shardSize":2}));
    let mut children=vec![];
    for (i,indices) in planned["shards"].as_array().unwrap().iter().enumerate(){
        let copy=dir.path().join(format!("Worker-{i}.asterion"));
        ask(h,json!({"method":"saveAs","expected":rev(&compiled),"path":copy.to_str().unwrap()}));
        let mut child=Command::new(env!("CARGO_BIN_EXE_asterion-store")).arg("rpc").arg(copy)
            .stdin(Stdio::piped()).stdout(Stdio::piped()).spawn().unwrap();
        writeln!(child.stdin.take().unwrap(),"{}",json!({"method":"jobExecute","ticket":planned["ticket"],"indices":indices})).unwrap();
        children.push(child);
    }
    let mut reports=vec![];
    for child in children{
        let output=child.wait_with_output().unwrap();
        assert!(output.status.success());
        let reply:Value=serde_json::from_slice(&output.stdout).unwrap();
        assert!(reply.get("ok").is_some(),"{reply}");
        reports.push(reply["ok"].clone());
    }
    let mut q=json!({"method":"jobCollect","ticket":planned["ticket"],"reports":reports});
    let result=ask(h,q.clone());assert_eq!(result["results"][3]["result"],16);
    q["reports"][0]["results"][0]["result"]=json!(99);
    assert!(host::request(h,&q).is_err());
    let profile=ask(h,json!({"method":"profileExecution","entry":"Worker/square","inputs":{"x":7},"repeats":3}));
    assert_eq!(profile["microseconds"].as_array().unwrap().len(),3);
    assert_eq!(profile["calls"]["Worker/square"],1);
    let input=json!((0..10000).map(|i|i*3).collect::<Vec<_>>());
    let compressed=ask(h,json!({"method":"compressValue","id":"series","value":input}));
    assert!(compressed["encodedBytes"].as_u64().unwrap()<compressed["originalBytes"].as_u64().unwrap()/10);
    ask(h,json!({"method":"author","expected":rev(&compiled),"objects":[compressed["object"]]}));
    assert_eq!(ask(h,json!({"method":"decompressValue","id":"series"}))["value"],input);
    host::close(h);
}
