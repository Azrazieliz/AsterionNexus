use asterion_store::host;
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap()}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn virtual_tool_inverse_and_selective_cache() {
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Lab.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Lab"}})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&start),"objects":[
        {"id":"factor","type":"core:data","refs":[],"authority":"editable","value":2},
        {"id":"note","type":"core:data","refs":[],"authority":"editable","value":"First"},
        {"id":"samples","type":"core:virtual","refs":[],"value":{"version":1,"count":1000000000,"entry":"Lab/generate","indexParameter":"index","inputs":{}}},
        {"id":"squareTool","type":"core:tool","refs":[],"value":{"version":1,"capability":"compute.core","title":"Square a value","entry":"Lab/square"}}
    ]}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&state),"source":
        "asterion 2; package Lab intelligence; export fn generate(index:int) -> int = index * read(Lab/factor); export fn square(x:int) -> int = x * x;"}));
    let desc=ask(h,json!({"method":"virtual","id":"samples"}));
    assert_eq!(desc["count"],1000000000);
    assert_eq!(desc["items"],json!([]));
    let page=ask(h,json!({"method":"virtual","id":"samples","start":100000,"limit":2}));
    assert_eq!(page["items"][0]["value"],200000);
    assert_eq!(page["items"][0]["cacheHit"],false);
    assert_eq!(ask(h,json!({"method":"virtual","id":"samples","start":100000,"limit":2}))["items"][0]["cacheHit"],true);
    let list=ask(h,json!({"method":"tools"}));
    assert_eq!(list["tools"][0]["title"],"Square a value");
    assert_eq!(ask(h,json!({"method":"invokeTool","id":"squareTool","inputs":{"x":7}}))["computation"]["result"],49);
    let inverse=ask(h,json!({"method":"inverse","entry":"Lab/square","parameter":"x","inputs":{},"min":-5,"max":5,"equals":9}));
    assert_eq!(inverse["status"],"multiple");
    assert_eq!(inverse["solutions"].as_array().unwrap().len(),2);
    let reference=ask(h,json!({"method":"objectRef","address":"Lab/factor"}));
    let note=ask(h,json!({"method":"semanticModify","expected":rev(&compiled),"changes":[{"target":"note","path":"/value","value":"Second"}]}));
    assert_eq!(ask(h,json!({"method":"virtual","id":"samples","start":100000,"limit":2}))["items"][0]["cacheHit"],true);
    let changed=ask(h,json!({"method":"semanticModify","expected":rev(&note),"changes":[{"target":"factor","path":"/value","value":3}]}));
    let again=ask(h,json!({"method":"virtual","id":"samples","start":100000,"limit":2}));
    assert_eq!(again["items"][0]["cacheHit"],false);
    assert_eq!(again["items"][0]["value"],300000);
    assert!(host::request(h,&json!({"method":"objectRef","address":"Lab/factor","hash":reference["hash"]})).is_err());
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(rev(&ask(h,json!({"method":"inspect"}))),rev(&changed));
    assert_eq!(ask(h,json!({"method":"invokeTool","id":"squareTool","inputs":{"x":8}}))["computation"]["result"],64);
    host::close(h);
}
