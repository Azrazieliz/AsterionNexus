//! Future scoped graph regressions; no execution is authorized in code-only.
use super::*;
use crate::operative::{Budget,Limits};
use std::sync::atomic::AtomicBool;

fn case()->(Value,Value){
    let canonical=json!({"role":"part","quantities":{"position":{"value":0.0,"uncertainty":1.0,"units":"m","frame":"observed"}}});
    let observed=json!({"role":"part","quantities":{"position":{"value":100000000.0,"uncertainty":1.0,"units":"m","frame":"observed"}}});
    let snapshot=json!({"namespace":"deferred-test-owner","revision":"deferred-test-revision","character":{"graph":{
        "nodes":{"c1":canonical,"c2":canonical},"relations":{"direction":{"type":"direction","ports":{"from":"c2","to":"c1"}}},"closedRelationTypes":["direction"]}}});
    let request=json!({"observed":{"nodes":{"o1":observed,"o2":observed},
        "relations":{"edge":{"type":"direction","ports":{"from":"o1","to":"o2"}}}},
        "unmatchedCost":1e17,"relationMismatchCost":1.0,"maximumSearchWork":1000});
    (snapshot,request)
}
#[test]
fn a_small_relation_cost_cannot_disappear_beside_large_unary_costs()->Result<()>{
    let(snapshot,request)=case();let cancel=AtomicBool::new(false);
    let mut limits=Limits::default();limits.work=64_000_000;limits.memory_bytes=64<<20;
    let mut budget=Budget::new(limits,&cancel);let result=character_graph_match_bounded(&snapshot,&request,false,&mut budget)?;
    assert_eq!(result["numericTolerance"],0.0);assert_eq!(result["globalOptimumWithinTolerance"],true);
    assert_eq!(result["relations"][0]["state"],"corresponds");
    assert_eq!(result["assignments"][0]["canonical"],"c2");assert_eq!(result["assignments"][1]["canonical"],"c1");
    assert_eq!(result["bestCost"],2e16);assert_eq!(result["identityEstablished"],false);
    assert!(result["exactCost"]["mantissaHex"].is_string());assert!(budget.work>0);Ok(())
}
#[test]
fn actual_graph_work_memory_and_cancellation_grants_are_enforced(){
    let(snapshot,request)=case();let cancel=AtomicBool::new(false);
    let mut limits=Limits::default();limits.work=1;
    let mut budget=Budget::new(limits,&cancel);
    let error=character_graph_match_bounded(&snapshot,&request,false,&mut budget).unwrap_err();
    assert!(error.to_string().starts_with("E_RESOURCE_EXHAUSTED:"));assert!(budget.work<=1);
    let mut limits=Limits::default();limits.memory_bytes=4096;
    let mut budget=Budget::new(limits,&cancel);
    assert!(character_graph_match_bounded(&snapshot,&request,false,&mut budget).is_err());
    let stopped=AtomicBool::new(true);let mut budget=Budget::new(Limits::default(),&stopped);
    let error=character_graph_match_bounded(&snapshot,&request,false,&mut budget).unwrap_err();
    assert!(error.to_string().starts_with("E_CANCELLED:"));assert_eq!(budget.work,0);
}
#[test]
fn parallel_native_relation_alternatives_use_the_minimum_supported_cost()->Result<()>{
    let snapshot=json!({"namespace":"deferred-owner","revision":"deferred-revision","character":{"graph":{
        "nodes":{"c":{"role":"part"}},"relations":{
            "a":{"type":"relation","ports":{"subject":"c"},"quantities":{"x":{"value":10.0,"units":"m","frame":"art"}}},
            "z":{"type":"relation","ports":{"subject":"c"},"quantities":{"x":{"value":0.0,"units":"m","frame":"art"}}}},"closedRelationTypes":["relation"]}}});
    let request=json!({"observed":{"nodes":{"o":{"role":"part"}},"relations":{
        "observed":{"type":"relation","ports":{"subject":"o"},"quantities":{"x":{"value":0.0,"uncertainty":1.0,"units":"m","frame":"art"}}}}},
        "unmatchedCost":1000.0,"relationMismatchCost":1.0,"maximumSearchWork":100});
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(Limits::default(),&cancel);
    let result=character_graph_match_bounded(&snapshot,&request,false,&mut budget)?;
    assert_eq!(result["relations"][0]["canonical"],"z");assert_eq!(result["bestCost"],0.0);Ok(())
}
