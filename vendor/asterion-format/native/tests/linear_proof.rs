use asterion_store::host;
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn exact_linear_entailment_and_countermodels_scale_beyond_small_examples(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Reasoning.astk");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Reasoning","profile":"knowledge"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let names=(0..128).map(|i|format!("x{i}")).collect::<Vec<_>>();
    let mut assumptions=vec![];let mut terms=serde_json::Map::new();let mut numerators=serde_json::Map::new();let mut weights=vec![];
    for name in &names{
        let mut upper=serde_json::Map::new();upper.insert(name.clone(),json!(1));
        let mut lower=serde_json::Map::new();lower.insert(name.clone(),json!(-1));
        weights.push(json!({"premise":assumptions.len(),"weight":1}));
        assumptions.push(json!({"terms":upper,"bound":10}));
        assumptions.push(json!({"terms":lower,"bound":-1}));
        terms.insert(name.clone(),json!(1));numerators.insert(name.clone(),json!(3));
    }
    let value=json!({"version":1,"variables":names,"assumptions":assumptions,
        "conclusion":{"terms":terms,"bound":1280},"certificate":{"scale":1,"multipliers":weights},
        "witness":{"denominator":2,"numerators":numerators}});
    let object=|id:&str,v:Value|json!({"id":id,"type":"theory:linear-certificate","refs":[],"value":v});
    let mut conditional=value.clone();conditional.as_object_mut().unwrap().remove("witness");
    let mut invalid=value.clone();invalid["certificate"]["multipliers"][0]["weight"]=json!(2);
    let mut counter=value.clone();let witness=counter.as_object_mut().unwrap().remove("witness").unwrap();
    counter.as_object_mut().unwrap().remove("certificate");counter["conclusion"]["bound"]=json!(127);counter["countermodel"]=witness;
    let state=ask(h,json!({"method":"author","expected":base["revision"],"objects":[object("Theorem",value),object("Conditional",conditional),
        object("Invalid",invalid),object("Counter",counter),object("Scaled",json!({"version":1,"variables":["x"],
        "assumptions":[{"terms":{"x":2},"bound":8}],"conclusion":{"terms":{"x":1},"bound":4},
        "certificate":{"scale":2,"multipliers":[{"premise":0,"weight":1}]},
        "witness":{"denominator":1,"numerators":{"x":0}}}))]}));
    let theorem=ask(h,json!({"method":"proof","id":"Theorem"}));
    assert_eq!(theorem["state"],"proven");assert_eq!(theorem["variables"],128);assert_eq!(theorem["assumptions"],256);
    assert_eq!(theorem["combinedBound"],"1280");
    assert_eq!(ask(h,json!({"method":"proof","id":"Conditional"}))["state"],"conditional-entailment");
    assert!(host::request(h,&json!({"method":"proof","id":"Invalid"})).is_err());
    assert_eq!(ask(h,json!({"method":"proof","id":"Counter"}))["state"],"disproven");
    assert_eq!(ask(h,json!({"method":"proof","id":"Scaled"}))["state"],"proven");
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
}
