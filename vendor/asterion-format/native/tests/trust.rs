use asterion_store::host;
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap()}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
#[test]
fn signed_revision_and_authenticated_sealed_object(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Private.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Private"}})).unwrap();
    let enc=ask(h,json!({"method":"generateKey","kind":"encryption"}));
    let pubkey=ask(h,json!({"method":"generateKey","kind":"publisher"}));
    let initial=ask(h,json!({"method":"inspect"}));
    let sealed=ask(h,json!({"method":"sealValue","id":"letter","type":"core:data","value":{"text":"A confidential observation."},"key":enc["key"]}));
    assert!(!sealed.to_string().contains("confidential observation"));
    let authored=ask(h,json!({"method":"author","expected":rev(&initial),"objects":[sealed["object"]]}));
    let open=ask(h,json!({"method":"openSealed","id":"letter","key":enc["key"]}));
    assert_eq!(open["value"]["text"],"A confidential observation.");
    assert!(host::request(h,&json!({"method":"openSealed","id":"letter","key":"00".repeat(32)})).is_err());
    let sign=ask(h,json!({"method":"signRevision","publisher":"Test publisher","key":pubkey["privateKey"]}));
    assert_eq!(sign["message"]["revision"],rev(&authored));
    let verified=ask(h,json!({"method":"verifySignature","envelope":sign,"trustedPublicKey":pubkey["publicKey"]}));
    assert_eq!(verified["trustedPublisher"],true);
    let mut altered=sign.clone();altered["message"]["publisher"]=json!("Impostor");
    assert!(host::request(h,&json!({"method":"verifySignature","envelope":altered})).is_err());
    assert_eq!(ask(h,json!({"method":"verifySignature","envelope":sign}))["trustedPublisher"],false);
    host::close(h);
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(h,json!({"method":"openSealed","id":"letter","key":enc["key"]}))["value"]["text"],"A confidential observation.");
    assert!(host::request(h,&json!({"method":"sealValue","id":"letter","type":"core:data","key":enc["key"],"value":"replace"})).is_err());
    host::close(h);
}
#[test]
fn certificate_binds_to_exact_operator_and_rejects_stale_proof(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Proof.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"Proof"}})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&initial),"source":"asterion 2; package Proof intelligence; export fn square(x:int) -> int = x*x;"}));
    let m=ask(h,json!({"method":"inspect"}));let op=ask(h,json!({"method":"object","id":"square"}));
    let proof=json!({"variables":op["value"]["inputs"],"assumptions":[],"claim":{"op":"not","args":[{"op":"lt","args":[op["value"]["body"],{"op":"lit","value":0}]}]}});
    let authored=ask(h,json!({"method":"author","expected":rev(&compiled),"objects":[{"id":"certificate","type":"core:certificate","refs":[],"value":{
        "profile":"integer-sign-output/1","target":"Proof/square","operatorHash":m["manifest"]["objects"]["square"],"proof":proof}}]}));
    assert_eq!(ask(h,json!({"method":"certifiedRun","id":"certificate","inputs":{"x":-7}}))["execution"]["result"],49);
    ask(h,json!({"method":"semanticModify","expected":rev(&authored),"source":"asterion 2; package Proof intelligence; export fn square(x:int) -> int = x*x+1;","replace":["square"]}));
    assert!(host::request(h,&json!({"method":"verifyComponent","id":"certificate"})).is_err());
    host::close(h);
}
