use asterion_store::{host,Package};
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn multi_domain_constraints_optimize_and_preserve_explicit_gaps(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Design.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Design"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"compileAdd","expected":base["revision"],"source":"asterion 2; package Design intelligence; export fn valid(x:int,y:int,budget:int) -> bool = x + y < budget; export fn score(x:int,y:int,budget:int) -> int = x * y; export fn invalid(x:int,y:int,budget:int) -> bool = at(vector(x),y) < budget;"}));
    let problem=json!({"version":1,"domains":{"x":{"min":1,"max":4},"y":[1,2,3,4]},
        "constraints":[{"entry":"Design/valid"}],"objectives":[{"entry":"Design/score","direction":"max"}]});
    let q=json!({"method":"constraintSolve","problem":problem,"inputs":{"budget":6}});
    let r=ask(h,q.clone());assert_eq!(r["status"],"optimal-in-domain");assert_eq!(r["tested"],16);
    assert_eq!(r["solutions"][0]["scores"],json!([6]));
    assert_eq!(ask(h,q)["evidence"],r["evidence"]);
    let impossible=ask(h,json!({"method":"constraintSolve","problem":problem,"inputs":{"budget":2}}));
    assert_eq!(impossible["status"],"infeasible-in-domain");
    let mut unknown=problem.clone();unknown["constraints"]=json!([{"entry":"Design/invalid"}]);
    let r=ask(h,json!({"method":"constraintSolve","problem":unknown,"inputs":{"budget":6}}));
    assert_eq!(r["status"],"unresolved");assert_eq!(r["unresolved"],16);
    let authored=ask(h,json!({"method":"author","expected":state["revision"],"objects":[
        {"id":"search","type":"core:search","refs":[],"value":problem},
        {"id":"tool","type":"core:tool","refs":[],"value":{"version":1,"title":"Optimize structure","capability":"compute.search","entry":"Design/search"}}
    ]}));
    let tool=ask(h,json!({"method":"invokeTool","id":"tool","inputs":{"budget":6}}));
    assert_eq!(tool["computation"]["result"]["status"],"optimal-in-domain");
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),authored["revision"].as_str().unwrap());
    assert!(host::request(h,&json!({"method":"constraintSolve","problem":problem,"inputs":{"budget":6,"x":1}})).is_err());
    host::close(h);
}

#[test]
fn large_domains_are_lazily_addressed_without_claiming_global_proof(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("LargeSearch.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"LargeSearch"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"compileAdd","expected":base["revision"],"source":
        "asterion 2; package LargeSearch intelligence; export fn valid(x:int,y:int,budget:int) -> bool = x + y < budget; export fn score(x:int,y:int,budget:int) -> int = x * y;"}));
    let problem=json!({"version":1,"domains":{"x":{"min":1,"max":1000000},"y":[1,2]},
        "constraints":[{"entry":"LargeSearch/valid"}],"objectives":[{"entry":"LargeSearch/score","direction":"max"}]});
    let inputs=json!({"budget":2000000});
    assert!(host::request(h,&json!({"method":"constraintSolve","problem":problem,"inputs":inputs})).is_err());
    let first=ask(h,json!({"method":"constraintSolvePage","expected":state["revision"],"problem":problem,
        "inputs":inputs,"start":0,"count":4}));
    assert_eq!(first["coverage"],json!({"start":0,"end":4,"totalCandidates":2000000,"complete":false}));
    assert_eq!(first["status"],"partial-window");assert_eq!(first["windowStatus"],"optimal-in-domain");
    assert_eq!(first["solutions"][0]["assignment"],json!({"x":2,"y":2}));
    let cursor=&first["next"];
    let next=json!({"method":"constraintSolvePage","expected":cursor["expected"],"problemHash":cursor["problemHash"],
        "problem":problem,"inputs":inputs,"start":cursor["start"],"count":cursor["count"]});
    let second=ask(h,next.clone());
    assert_eq!(second["coverage"]["start"],4);
    assert_eq!(second["solutions"][0]["assignment"],json!({"x":4,"y":2}));
    assert_eq!(ask(h,next)["evidence"],second["evidence"]);
    // Access a remote interval without constructing or traversing all earlier candidates.
    let last=ask(h,json!({"method":"constraintSolvePage","expected":state["revision"],"problemHash":first["problem"],
        "problem":problem,"inputs":inputs,"start":1999996,"count":4}));
    assert_eq!(last["coverage"],json!({"start":1999996,"end":2000000,"totalCandidates":2000000,"complete":false}));
    assert_eq!(last["status"],"partial-window");assert!(last["next"].is_null());
    assert_eq!(last["solutions"][0]["assignment"],json!({"x":1000000,"y":2}));
    assert!(host::request(h,&json!({"method":"constraintSolvePage","expected":state["revision"],"problemHash":first["problem"],
        "problem":problem,"inputs":{"budget":1},"start":4,"count":4})).is_err());
    assert!(host::request(h,&json!({"method":"constraintSolvePage","expected":base["revision"],"problem":problem,"inputs":inputs,
        "start":0,"count":4})).is_err());
    assert!(host::request(h,&json!({"method":"constraintSolvePage","expected":state["revision"],"problem":problem,
        "inputs":inputs,"start":4,"count":4})).is_err());
    let mut small=problem.clone();small["domains"]["x"]["max"]=json!(3);
    let whole=ask(h,json!({"method":"constraintSolve","problem":small,"inputs":inputs}));
    let single=ask(h,json!({"method":"constraintSolvePage","expected":state["revision"],"problem":small,
        "inputs":inputs,"start":0,"count":6}));
    assert_eq!(single["coverage"]["complete"],true);assert_eq!(single["status"],whole["status"]);
    assert_eq!(single["solutions"],whole["solutions"]);assert_eq!(single["evidence"],whole["evidence"]);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
}

#[test]
fn independently_collected_windows_establish_global_finite_optimum(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Partition.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Partition"},"edit":true})).unwrap();
    let base=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"compileAdd","expected":base["revision"],"source":
        "asterion 2; package Partition intelligence; export fn valid(x:int) -> bool = x < 4999; export fn score(x:int) -> int = x;"}));
    let problem=json!({"version":1,"domains":{"x":{"min":0,"max":4999}},
        "constraints":[{"entry":"Partition/valid"}],"objectives":[{"entry":"Partition/score","direction":"max"}],"limit":3});
    let inputs=json!({});
    let first=ask(h,json!({"method":"constraintSolvePage","expected":state["revision"],"problem":problem,"inputs":inputs,"start":0,"count":4096}));
    let second=ask(h,json!({"method":"constraintSolvePage","expected":state["revision"],"problem":problem,"inputs":inputs,
        "problemHash":first["problem"],"start":4096,"count":904}));
    let q=json!({"method":"constraintCollect","expected":state["revision"],"problem":problem,"inputs":inputs,
        "problemHash":first["problem"],"windows":[
        {"start":4096,"count":904,"evidence":second["evidence"]},{"start":0,"count":4096,"evidence":first["evidence"]}]});
    let mut bad=q.clone();bad["windows"][0]["start"]=json!(4095);
    assert!(host::request(h,&bad).is_err());
    let mut bad=q.clone();bad["windows"][1]["evidence"]=json!("0".repeat(64));
    assert!(host::request(h,&bad).is_err());
    let result=ask(h,q);
    assert_eq!(result["verified"],true);assert_eq!(result["status"],"optimal-in-domain");
    assert_eq!(result["tested"],5000);assert_eq!(result["feasible"],4999);assert_eq!(result["rejected"],1);
    assert_eq!(result["solutions"][0]["assignment"]["x"],4998);
    assert_eq!(result["solutions"][2]["assignment"]["x"],4996);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);
    host::close(h);
}
