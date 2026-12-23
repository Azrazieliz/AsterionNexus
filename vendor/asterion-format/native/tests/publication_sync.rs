//! Atomic publication of an edited independent working copy.
use asterion_store::{host,Package};
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn publish_local_is_revision_cas_and_preserves_history(){
    let dir=tempfile::tempdir().unwrap();
    let target=dir.path().join("provider.asterion");let copy=dir.path().join("working.asterion");
    let h=host::open(target.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Record"}})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&initial),"objects":[
        {"id":"fixed","type":"core:data","refs":[],"value":11},
        {"id":"editable","type":"core:data","authority":"editable","refs":[],"value":3}
    ]}));
    let base=rev(&state);
    ask(h,json!({"method":"saveAs","expected":base,"path":copy}));
    let c=host::open(copy.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let resource=dir.path().join("bytes.bin");std::fs::write(&resource,b"new resource").unwrap();
    let edited=ask(c,json!({"method":"author","expected":base,"edits":[{"id":"editable","value":7}],"resources":[{"name":"bytes","path":resource}]}));
    let receipt=ask(c,json!({"method":"publishLocal","expected":rev(&edited),"base":base,"path":target}));
    assert_eq!(rev(&receipt),rev(&edited));
    assert_eq!(Package::open(&target).unwrap().head("main").unwrap(),rev(&edited));
    // Stale target and stale source are rejected, without destructive copying.
    assert!(host::request(c,&json!({"method":"publishLocal","expected":rev(&edited),"base":base,"path":target})).is_err());
    assert!(host::request(c,&json!({"method":"publishLocal","expected":base,"base":base,"path":target})).is_err());
    host::close(h);
    let reopened=host::open(target.to_str().unwrap(),&json!({"edit":true})).unwrap();
    assert_eq!(ask(reopened,json!({"method":"object","id":"editable"}))["value"],7);
    assert_eq!(ask(reopened,json!({"method":"object","id":"fixed"}))["value"],11);
    assert_eq!(host::range(reopened,"bytes",0,12).unwrap(),b"new resource");
    ask(reopened,json!({"method":"undo","expected":rev(&edited)}));
    assert_eq!(ask(reopened,json!({"method":"object","id":"editable"}))["value"],3);
    let conflict=ask(reopened,json!({"method":"edit","expected":base,"id":"editable","value":42}));
    assert!(host::request(c,&json!({"method":"publishLocal","expected":rev(&edited),"base":base,"path":target})).is_err());
    assert_eq!(Package::open(&target).unwrap().head("main").unwrap(),rev(&conflict));
    assert_eq!(ask(reopened,json!({"method":"object","id":"editable"}))["value"],42);
    host::close(reopened);host::close(c);
}

#[test]
fn rejects_restored_protected_history_before_import(){
    let dir=tempfile::tempdir().unwrap();
    let target=dir.path().join("target.asterion");let copy=dir.path().join("copy.asterion");
    let base=Package::create(&target,"Record","intelligence","initial",asterion_store::persistence::Delta{
        objects:&[json!({"id":"fixed","type":"core:data","refs":[],"value":11})],
        ..Default::default()
    }).unwrap();
    let destination=Package::open(&target).unwrap();
    destination.duplicate(&copy,&base).unwrap();
    let source=Package::open(&copy).unwrap();
    let tampered=source.revise("main",&base,&[json!({"id":"fixed","type":"core:data","refs":[],"value":99})],"tampered").unwrap();
    let restored=source.revise("main",&tampered,&[json!({"id":"fixed","type":"core:data","refs":[],"value":11})],"restored").unwrap();
    assert_eq!(source.object(&restored,"fixed").unwrap(),destination.object(&base,"fixed").unwrap());
    assert!(destination.publish_from(&source,&base,&restored,&std::sync::atomic::AtomicBool::new(false)).is_err());
    assert_eq!(destination.head("main").unwrap(),base);
    assert!(destination.manifest(&tampered).is_err());
}
