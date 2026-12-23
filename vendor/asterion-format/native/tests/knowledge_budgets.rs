//! Actual Rust heap high-water marks at the public host boundary catch payload
//! amplification before rejection. This does not claim to measure SQLite's C
//! allocator or bound the process's total resident memory.
use asterion_store::{host, persistence::{hash, Delta}, Package};
use serde_json::{json, Map, Value};
use std::{alloc::{GlobalAlloc, Layout, System}, path::Path,
    sync::atomic::{AtomicUsize, Ordering}};

struct TrackingAllocator;
static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

fn allocated(bytes: usize) {
    let live=LIVE.fetch_add(bytes,Ordering::Relaxed)+bytes;
    PEAK.fetch_max(live,Ordering::Relaxed);
}
unsafe impl GlobalAlloc for TrackingAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let p=unsafe { System.alloc(layout) };
        if !p.is_null() { allocated(layout.size()); } p
    }
    unsafe fn alloc_zeroed(&self, layout: Layout) -> *mut u8 {
        let p=unsafe { System.alloc_zeroed(layout) };
        if !p.is_null() { allocated(layout.size()); } p
    }
    unsafe fn dealloc(&self, p: *mut u8, layout: Layout) {
        LIVE.fetch_sub(layout.size(),Ordering::Relaxed);
        unsafe { System.dealloc(p,layout); }
    }
    unsafe fn realloc(&self, p: *mut u8, layout: Layout, new_size: usize) -> *mut u8 {
        let new=unsafe { System.realloc(p,layout,new_size) };
        if !new.is_null() {
            if new_size>=layout.size() { allocated(new_size-layout.size()); }
            else { LIVE.fetch_sub(layout.size()-new_size,Ordering::Relaxed); }
        } new
    }
}
#[global_allocator]
static ALLOCATOR: TrackingAllocator = TrackingAllocator;

fn measure<T>(f: impl FnOnce()->T)->(T,usize) {
    let baseline=LIVE.load(Ordering::Relaxed);
    PEAK.store(baseline,Ordering::Relaxed);
    let result=f();
    (result,PEAK.load(Ordering::Relaxed).saturating_sub(baseline))
}
fn object(id:&str,ty:&str,value:Value)->Value {
    json!({"id":id,"type":ty,"value":value,"refs":[],"authority":"fixed"})
}
fn repeated_values(path:&Path)->String {
    let mut bindings=Map::new();let mut inputs=Map::new();
    for i in 0..512 {
        let name=format!("v{i}");inputs.insert(name.clone(),json!("string"));
        bindings.insert(name,json!({"member":"source","facet":"data",
            "interface":"budget/value-v1","type":"core:data","delivery":"value"}));
    }
    let objects=vec![object("Data","core:data",json!("x".repeat(65_536))),
        object("Knowledge","knowledge:contract",json!({"version":1,
            "subject":{"domain":"budget.regression","title":"Bounded repeated source"},
            "facets":{"data":{"interface":"budget/value-v1","type":"core:data","target":"Budget/Data"}}})),
        object("run","core:operator",json!({"inputs":inputs,"output":"int",
            "body":{"op":"lit","value":0},"requires":[],"ensures":[]})),
        object("Composition","knowledge:composition",json!({"version":1,
            "members":{"source":{"contract":"Budget/Knowledge"}},"bindings":bindings,
            "execution":{"kind":"core","target":"Budget/run"}}))];
    Package::create(path,"Budget","intelligence","allocation-regression",Delta{
        objects:&objects,entrypoints:Some(json!(["run"])),..Default::default()}).unwrap()
}
fn repeated_binary_metadata(path:&Path)->String {
    let mut facets=Map::new();
    for i in 0..512 {
        facets.insert(format!("f{i}"),json!({"interface":"budget/binary-v1",
            "type":"core:binary","target":"Metadata/Bytes"}));
    }
    let raw=[7u8];let mut bytes=&raw[..];
    let objects=vec![object("Bytes","core:binary",json!({"version":1,
        "interface":"budget/binary-v1","resource":"data","byteLength":1,"sha256":hash(&raw),
        "contract":{"schema":"budget/opaque-v1","authored": "m".repeat(32_768)}})),
        object("Knowledge","knowledge:contract",json!({"version":1,
            "subject":{"domain":"budget.regression","title":"Bounded repeated binary metadata"},
            "facets":facets}))];
    Package::create(path,"Metadata","knowledge","allocation-regression",Delta{
        objects:&objects,resources:vec![("data",&mut bytes)],..Default::default()}).unwrap()
}
fn repeated_model_receipts(path:&Path)->String {
    let port=json!({"interface":"budget/features-v1","dtype":"f32le","shape":[32_768]});
    let mut stages=(0..8).map(|i|json!({"id":format!("m{i}"),"kind":"model","graph":"Numerical/Graph",
        "bindings":{"features":{"input":"features"}}})).collect::<Vec<_>>();
    stages.push(json!({"id":"finish","kind":"core","entry":"Numerical/run","bindings":{"score":{
        "stage":"m7","output":"features","interface":"budget/features-v1","shape":[32_768],"fixedPoint":1}}}));
    let objects=vec![object("Graph","model:graph",json!({"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"features":port},"parameters":{},"nodes":[{"id":"positive","op":"relu","inputs":["features"]}],
        "outputs":{"features":{"interface":"budget/features-v1","dtype":"f32le","shape":[32_768],"source":"positive"}}})),
        object("run","core:operator",json!({"inputs":{"score":"list"},"output":"int",
            "body":{"op":"lit","value":0},"requires":[],"ensures":[]})),
        object("Pipeline","core:pipeline",json!({"version":1,"inputs":["features"],"stages":stages,"output":"finish"})),
        object("Composition","knowledge:composition",json!({"version":1,"members":{},"bindings":{},
            "execution":{"kind":"hybrid","target":"Numerical/Pipeline"}}))];
    Package::create(path,"Numerical","intelligence","allocation-regression",Delta{
        objects:&objects,entrypoints:Some(json!(["run"])),..Default::default()}).unwrap()
}

#[test]
fn host_preflights_expansion_and_metadata_inspection_does_not_materialize_inputs() {
    // One integration test isolates the process-wide allocator from other test
    // fixtures. Thresholds permit parsing and bookkeeping but exclude even one
    // fully materialized 32 MiB input expansion.
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Budget.asterion");
    let revision=repeated_values(&path);
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"presentation":false})).unwrap();
    let metadata=json!({"method":"knowledgeCompose","address":"Budget/Composition",
        "executionBudget":{"maxValueBytes":1_048_576}});
    let (result,peak)=measure(||host::request(h,&metadata));
    let result=result.unwrap();
    assert_eq!(result["bindings"].as_object().unwrap().len(),512);
    assert_eq!(result["sourceAuthorityPreserved"],true);
    println!("metadata-only: 512 × 65536-byte source, additional Rust heap peak {peak} bytes");
    assert!(peak<8<<20,"metadata inspection expanded unused inputs: {peak}");
    drop(result);

    let apply=json!({"method":"knowledgeApply","address":"Budget/Composition",
        "expected":revision,"id":"MustNotPublish","executionBudget":{"maxValueBytes":1_048_576}});
    let (result,peak)=measure(||host::request(h,&apply));
    let error=result.unwrap_err().to_string();
    assert!(error.contains("E_LIMIT: knowledge composition bytes"),"{error}");
    println!("execution preflight: 33554432 potential input bytes, 1048576-byte grant, additional Rust heap peak {peak} bytes");
    assert!(peak<8<<20,"execution cloned expanded inputs before rejection: {peak}");
    assert_eq!(host::request(h,&json!({"method":"inspect"})).unwrap()["revision"],revision);
    assert!(host::request(h,&json!({"method":"object","id":"MustNotPublish"})).is_err());

    let invalid=json!({"method":"knowledgeCompose","address":"Missing/Composition",
        "executionBudget":{"unknown":1}});
    let error=host::request(h,&invalid).unwrap_err().to_string();
    assert!(error.contains("unknown or out-of-range execution budget"),"{error}");
    host::close(h);
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),revision);

    let path=dir.path().join("Metadata.astk");let revision=repeated_binary_metadata(&path);
    let h=host::open(path.to_str().unwrap(),&json!({"presentation":false})).unwrap();
    let request=json!({"method":"knowledgeDescribe","address":"Metadata/Knowledge",
        "executionBudget":{"maxValueBytes":1_048_576}});
    let (result,peak)=measure(||host::request(h,&request));
    let error=result.unwrap_err().to_string();
    assert!(error.contains("E_LIMIT: knowledge composition bytes"),"{error}");
    println!("descriptor preflight: 512 × 32768-byte binary contract, 1048576-byte grant, additional Rust heap peak {peak} bytes");
    assert!(peak<8<<20,"descriptor amplified repeated metadata before rejection: {peak}");
    host::close(h);
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),revision);

    let path=dir.path().join("Numerical.asterion");let revision=repeated_model_receipts(&path);
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"presentation":false})).unwrap();
    let conditioning=json!({"features":{"interface":"budget/features-v1","dtype":"f32le",
        "shape":[32_768],"values":vec![0.0;32_768]}});
    // The independently budgeted pipeline accepts its small raw FP32 receipts.
    let direct=host::request(h,&json!({"method":"hybridRun","address":"Numerical/Pipeline","inputs":conditioning})).unwrap();
    assert_eq!(direct["result"]["core"],0);drop(direct);
    let request=json!({"method":"knowledgeApply","address":"Numerical/Composition","expected":revision,
        "inputs":conditioning,"id":"MustNotPublish"});
    let(result,peak)=measure(||host::request(h,&request));
    let error=result.unwrap_err().to_string();
    assert!(error.contains("E_LIMIT: numerical receipt encoding"),"{error}");
    println!("numerical sidecar preflight: 294912 floating scalars, 8388608-byte grant, additional Rust heap peak {peak} bytes");
    // This permits the existing producer's actual model inputs/results/receipts,
    // but excludes construction of all oversized scalar sidecars and body copies.
    assert!(peak<64<<20,"oversized numerical evidence allocated before rejection: {peak}");
    assert_eq!(host::request(h,&json!({"method":"inspect"})).unwrap()["revision"],revision);
    assert!(host::request(h,&json!({"method":"object","id":"MustNotPublish"})).is_err());
    host::close(h);
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),revision);
}
