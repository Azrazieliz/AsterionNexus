//! Independent template identity, structural rebinding, resource integrity, and rollback.
use asterion_store::{host,Package};
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn template_creates_new_root_and_preserves_source(){
    let dir=tempfile::tempdir().unwrap();
    let original=dir.path().join("source.asterion");let copy=dir.path().join("fresh.asterion");
    let bytes=dir.path().join("resource.bin");std::fs::write(&bytes,b"template resource").unwrap();
    let h=host::open(original.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Original"}})).unwrap();
    let blank=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&blank),"home":"page","resources":[{"name":"bytes","path":bytes}],"objects":[
        {"id":"rate","type":"core:data","authority":"editable","refs":[],"value":3},
        {"id":"note","type":"core:data","refs":[{"relation":"observes","type":"core:data","target":"Original/rate"}],"value":"Original/rate"},
        {"id":"page","type":"core:representation","authority":"editable","refs":[],"value":{"kind":"publication","title":"Reusable study","blocks":[
            {"kind":"paragraph","text":"Original/rate"},{"kind":"binding","source":"Original/rate","label":"Rate","editable":true},
            {"kind":"tool","source":"Original/tool","label":"Run study","inputs":{"x":2}}]}},
        {"id":"tool","type":"core:tool","refs":[],"value":{"version":1,"capability":"compute.core","entry":"Original/twice","title":"Run study"}}
    ]}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&state),"source":"asterion 2; package Original intelligence; export fn twice(x:int) -> int = x * read(Original/rate);"}));
    let source_pin=rev(&compiled);
    assert!(host::request(h,&json!({"method":"instantiateTemplate","expected":rev(&blank),"id":"Fresh","path":copy})).is_err());
    assert!(!copy.exists());
    assert!(host::request(h,&json!({"method":"instantiateTemplate","expected":source_pin,"id":"Original","path":copy})).is_err());
    assert!(!copy.exists());
    let created=ask(h,json!({"method":"instantiateTemplate","expected":source_pin,"id":"Fresh","path":copy}));
    assert_ne!(rev(&created),source_pin);
    assert!(host::request(h,&json!({"method":"instantiateTemplate","expected":source_pin,"id":"Other","path":copy})).is_err());
    assert_eq!(rev(&ask(h,json!({"method":"inspect"}))),source_pin);
    let fresh=host::open(copy.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let state=ask(fresh,json!({"method":"inspect"}));
    assert_eq!(state["manifest"]["id"],"Fresh");
    assert_eq!(state["manifest"]["parent"],Value::Null);
    assert_eq!(state["manifest"]["metadata"]["studio"]["home"],"Fresh/page");
    assert_eq!(state["manifest"]["metadata"]["templateOrigin"]["revision"],source_pin);
    assert_eq!(ask(fresh,json!({"method":"object","id":"note"}))["value"],"Original/rate");
    assert_eq!(ask(fresh,json!({"method":"object","id":"note"}))["refs"][0]["target"],"Fresh/rate");
    assert_eq!(ask(fresh,json!({"method":"run","entry":"Fresh/twice","inputs":{"x":2}}))["result"],6);
    assert_eq!(host::range(fresh,"bytes",0,17).unwrap(),b"template resource");
    assert!(Package::open(&copy).unwrap().manifest(source_pin).is_err());
    let changed=ask(fresh,json!({"method":"semanticModify","expected":rev(&created),"changes":[{"target":"rate","path":"/value","value":7}]}));
    assert_eq!(ask(fresh,json!({"method":"run","entry":"Fresh/twice","inputs":{"x":2}}))["result"],14);
    assert_eq!(ask(h,json!({"method":"run","entry":"Original/twice","inputs":{"x":2}}))["result"],6);
    ask(fresh,json!({"method":"undo","expected":rev(&changed)}));
    assert_eq!(ask(fresh,json!({"method":"run","entry":"Fresh/twice","inputs":{"x":2}}))["result"],6);
    host::close(fresh);host::close(h);
}
#[test]
fn unsupported_template_does_not_publish_destination(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("source.asterion");let target=dir.path().join("new.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Source"}})).unwrap();
    let blank=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&blank),"objects":[{"id":"opaque","type":"custom:opaque","refs":[],"value":{}}]}));
    assert!(host::request(h,&json!({"method":"instantiateTemplate","expected":rev(&state),"id":"New","path":target})).is_err());
    assert!(!target.exists());host::close(h);
}
