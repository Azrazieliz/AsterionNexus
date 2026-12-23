//! Direct reading-surface prose editing and recoverable contextual revisions.
use asterion_store::host;
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn edit_publication_without_object_navigation_and_undo_redo(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("notes.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Notes"}})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&start),"home":"publication","objects":[
        {"id":"publication","type":"core:representation","refs":[],"authority":"editable","value":{"kind":"publication","title":"Old study","blocks":[{"kind":"paragraph","text":"Old observation"},{"kind":"caption","text":"Old source"}]}},
        {"id":"fixed","type":"core:representation","refs":[],"authority":"fixed","value":{"kind":"publication","title":"Old authority","blocks":[]}},
        {"id":"unrelated","type":"core:data","refs":[],"value":"Old source"}
    ]}));
    host::frame(h,800,900).unwrap();
    let tree=ask(h,json!({"method":"accessibilityTree"}));
    let index=tree["nodes"].as_array().unwrap().iter().position(|n|n["label"]=="Old observation"&&n["actionable"]==true).expect("direct text selection");
    let selected=ask(h,json!({"method":"accessibilityAction","frame":tree["frame"],"index":index}));
    assert_eq!(selected["context"]["value"],"Old observation");
    let preview=ask(h,json!({"method":"contextPreview","expected":rev(&state),"value":"Old revised observation"}));
    assert_eq!(preview["committed"],false);
    let edited=ask(h,json!({"method":"contextModify","expected":rev(&state),"value":"Old revised observation","preview":preview["preview"]}));
    let replaced=ask(h,json!({"method":"contextCommand","expected":rev(&edited),"text":"replace \"Old\" with \"New\""}));
    assert_eq!(replaced["occurrences"],3);assert_eq!(replaced["protectedMatches"],1);
    let final_pin=rev(&replaced["modification"]);
    let object=ask(h,json!({"method":"object","id":"publication"}));
    assert_eq!(object["value"]["title"],"New study");
    assert_eq!(object["value"]["blocks"][0]["text"],"New revised observation");
    assert_eq!(ask(h,json!({"method":"object","id":"unrelated"}))["value"],"Old source");
    assert_eq!(ask(h,json!({"method":"object","id":"fixed"}))["value"]["title"],"Old authority");
    let undo=ask(h,json!({"method":"readerUndo","expected":final_pin}));
    assert_eq!(rev(&undo),rev(&edited));
    assert_eq!(ask(h,json!({"method":"readerUndo","expected":rev(&undo)}))["revision"],rev(&state));
    let redo=ask(h,json!({"method":"readerRedo","expected":rev(&state)}));
    assert_eq!(rev(&redo),rev(&edited));
    assert_eq!(ask(h,json!({"method":"readerRedo","expected":rev(&redo)}))["revision"],final_pin);
    assert!(host::request(h,&json!({"method":"contextSelect","part":"/refs","expected":final_pin})).is_err());
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert!(host::request(h,&json!({"method":"contextSelect","part":"/value/title","expected":final_pin})).is_err());
    host::close(h);
}

#[test]
fn reading_revision_changes_a_computational_rule_only_after_review(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Study.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Study"}})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&start),"home":"publication","objects":[
        {"id":"authority","type":"core:data","refs":[],"authority":"fixed","value":42},
        {"id":"refine","type":"core:revision","refs":[],"authority":"fixed","value":{"version":1,"title":"Use quadratic model","description":"Replace the linear rule with its quadratic alternative; keep the evidence unchanged.","plan":{
            "source":"asterion 2; package Study intelligence; export fn estimate(x:int) -> int = x * x;",
            "replace":["estimate"],"preserve":["authority"],
            "preconditions":[{"entry":"Study/estimate","inputs":{"x":3},"equals":6}],
            "postconditions":[{"entry":"Study/estimate","inputs":{"x":3},"equals":9}]}}},
        {"id":"publication","type":"core:representation","refs":[],"authority":"editable","value":{"kind":"publication","title":"Model comparison","blocks":[
            {"kind":"revision","source":"Study/refine"}]}}
    ]}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&state),"source":"asterion 2; package Study intelligence; export fn estimate(x:int) -> int = x * 2;"}));
    host::frame(h,800,900).unwrap();
    let tree=ask(h,json!({"method":"accessibilityTree"}));
    let index=tree["nodes"].as_array().unwrap().iter().position(|n|n["label"]=="Use quadratic model"&&n["actionable"]==true).expect("revision action");
    let preview=ask(h,json!({"method":"accessibilityAction","frame":tree["frame"],"index":index}));
    assert_eq!(preview["modification"]["committed"],false);
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/estimate","inputs":{"x":3}}))["result"],6);
    assert!(host::request(h,&json!({"method":"revisionApply","block":0,"expected":rev(&compiled),"preview":"wrong"})).is_err());
    ask(h,json!({"method":"revisionCancel","expected":rev(&compiled)}));
    assert!(host::request(h,&json!({"method":"revisionApply","block":0,"expected":rev(&compiled),"preview":preview["modification"]["preview"]})).is_err());
    let preview=ask(h,json!({"method":"contextCommand","expected":rev(&compiled),"text":"apply Use quadratic model"}));
    assert_eq!(preview["modification"]["committed"],false);
    host::frame(h,390,844).unwrap();
    let tree=ask(h,json!({"method":"accessibilityTree"}));
    let index=tree["nodes"].as_array().unwrap().iter().position(|n|n["label"]=="Apply reviewed revision"&&n["actionable"]==true).expect("review confirmation");
    let applied=ask(h,json!({"method":"accessibilityAction","frame":tree["frame"],"index":index}));
    assert_eq!(applied["modification"]["committed"],true);
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/estimate","inputs":{"x":3}}))["result"],9);
    assert_eq!(ask(h,json!({"method":"object","id":"authority"}))["value"],42);
    ask(h,json!({"method":"readerUndo","expected":rev(&applied["modification"])}));
    assert_eq!(ask(h,json!({"method":"run","entry":"Study/estimate","inputs":{"x":3}}))["result"],6);
    host::close(h);
}
