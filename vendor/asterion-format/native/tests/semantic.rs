use asterion_store::{host, Package};
use serde_json::{json,Value};

fn ask(h:u64,q:Value)->Value {host::request(h,&q).unwrap()}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn semantic_candidate_changes_behavior_and_preserves_authority() {
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Theory.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Theory"}})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let authored=ask(h,json!({"method":"author","expected":rev(&start),"objects":[
        {"id":"factor","type":"core:data","refs":[],"authority":"editable","value":{"n":2}},
        {"id":"fixed","type":"core:data","refs":[],"value":7},
        {"id":"view","type":"core:representation","refs":[],"value":{"kind":"curve","entry":"Theory/series","inputs":{"x":4}}}
    ]}));
    let added=ask(h,json!({"method":"semanticModify","expected":rev(&authored),
        "source":"asterion 2; package Theory intelligence; export fn scale(x:int) -> int = x * read(Theory/factor,\"n\"); export fn series(x:int) -> list = vector(0,call(Theory/scale,x=x),0);",
        "postconditions":[{"entry":"Theory/scale","inputs":{"x":4},"equals":8}]}));
    let at=rev(&added);
    assert_eq!(ask(h,json!({"method":"run","entry":"Theory/scale","inputs":{"x":4}}))["result"],8);
    let mut plan=json!({"method":"semanticPreview","expected":at,
        "changes":[{"target":"factor","path":"/value/n","before":2,"value":3}],
        "source":"asterion 2; package Theory intelligence; export fn scale(x:int) -> int = x * read(Theory/factor,\"n\") + 1;",
        "replace":["scale"],"preserve":["fixed","view"],
        "preconditions":[{"entry":"Theory/scale","inputs":{"x":4},"equals":8}],
        "postconditions":[{"entry":"Theory/scale","inputs":{"x":4},"equals":13}]});
    let preview=ask(h,plan.clone());
    assert_eq!(preview["committed"],false);
    assert!(preview["impact"]["recompute"].as_array().unwrap().contains(&json!("series")));
    assert!(preview["impact"]["recompute"].as_array().unwrap().contains(&json!("view")));
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],at);
    assert_eq!(ask(h,json!({"method":"run","entry":"Theory/scale","inputs":{"x":4}}))["result"],8);
    let mut invalid=plan.clone();invalid["postconditions"][0]["equals"]=json!(99);
    assert!(host::request(h,&invalid).is_err());
    assert!(host::request(h,&json!({"method":"semanticModify","expected":at,
        "changes":[{"target":"fixed","path":"/value","value":8}]})).is_err());
    plan["method"]=json!("semanticModify");plan["preview"]=preview["preview"].clone();
    let applied=ask(h,plan);
    assert_eq!(rev(&applied),rev(&preview));
    assert_eq!(ask(h,json!({"method":"run","entry":"Theory/series","inputs":{"x":4}}))["result"],json!([0,13,0]));
    let diff=ask(h,json!({"method":"semanticDiff","revision":at}));
    assert_eq!(diff["changes"].as_array().unwrap().len(),2);
    assert_eq!(ask(h,json!({"method":"object","id":"fixed"}))["value"],7);
    host::close(h);
    let reopened=host::open(path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    assert_eq!(ask(reopened,json!({"method":"run","entry":"Theory/scale","inputs":{"x":4}}))["result"],13);
    ask(reopened,json!({"method":"rollback","expected":rev(&applied),"target":at}));
    assert_eq!(ask(reopened,json!({"method":"run","entry":"Theory/scale","inputs":{"x":4}}))["result"],8);
    host::close(reopened);
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),at);
}
