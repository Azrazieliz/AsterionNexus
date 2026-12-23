//! Future native acceptance tests. Do not execute during code-only phase.
use asterion_store::knowledge_native::{taxonomy_traverse,taxonomy_narrow};
use serde_json::{json,Value};

fn snapshot()->Value{json!({"namespace":"taxonomy","revision":"revision","data":{"taxonomy":{
    "families":{"HC":{"scope":"subject"},"ET":{"scope":"subject"},"EA":{"scope":"subject","dependencies":["ET"]},
    "ZA":{"scope":"subject","order":9},"ZB":{"scope":"subject","order":1,"dependencies":["ZA"]},
    "SA":{"scope":"subject"},"SP":{"scope":"subject","dependencies":["SA"]},
    "FR":{"scope":"image"},"EN":{"scope":"image"}},
    "terms":{"HC001":{"family":"HC"},"HC002":{"family":"HC"},"ET001":{"family":"ET"}},
    "candidates":{"CH000001":{"attributes":{"HC":{"status":"known","values":["HC002"]}}},
    "CH000002":{"attributes":{"HC":{"status":"unknown"}}}}
}}})}

fn families(v:&Value)->Vec<&str>{v["rows"].as_array().unwrap().iter().map(|v|v["family"].as_str().unwrap()).collect()}

#[test]
fn traversal_respects_registered_slots_and_scope(){
    let s=snapshot();
    assert_eq!(families(&taxonomy_traverse(&s,&json!({"subject":"one","observations":{}})).unwrap()),vec!["HC","ET","EA","ZA","ZB","SA","SP"]);
    assert_eq!(families(&taxonomy_traverse(&s,&json!({"subject":null,"observations":{}})).unwrap()),vec!["FR","EN"]);
    assert_eq!(families(&taxonomy_traverse(&s,&json!({"subject":null,"sceneryOnly":true,"observations":{}})).unwrap()),vec!["EN","FR"]);
    let mut broken=s.clone();broken["data"]["taxonomy"]["families"]["HC"]["dependencies"]=json!(["EA"]);
    assert!(taxonomy_traverse(&broken,&json!({"subject":"one","observations":{}})).is_err());
}
#[test]
fn narrowing_never_eliminates_from_deferred_or_unbound_receipts(){
    let mut s=snapshot();
    s["verificationReceipts"]=json!({"proof":{"state":"verified","subject":"one","family":"HC","kind":"exact-incompatibility"}});
    let mut q=json!({"subject":"one","observations":{"HC":{"subject":"one","status":"deferred-review","values":["HC001"]}}});
    let result=taxonomy_narrow(&s,&q).unwrap();assert_eq!(result["candidates"].as_array().unwrap().len(),2);
    q["observations"]["HC"]=json!({"subject":"one","status":"accepted","values":["HC001"],"source":"asset","support":"mask","visibility":"visible","applicability":"applicable","evidenceGroup":"one","exclusionProof":"proof"});
    assert_eq!(taxonomy_narrow(&s,&q).unwrap()["candidates"].as_array().unwrap().len(),2);
    q["observations"]["HC"]["values"]=json!(["ET001"]);
    assert!(taxonomy_narrow(&s,&q).is_err());
    q["observations"]["HC"]["values"]=json!([]);
    assert!(taxonomy_narrow(&s,&q).is_err());
}
