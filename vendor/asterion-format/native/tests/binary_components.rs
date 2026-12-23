//! These are transport, authority and numerical regressions, not artistic
//! qualification. The large fixture executes actual float operations on every
//! vertex attribute and checks independently calculated bytes after reopening.
use asterion_store::{canonical,component_binary::BinarySpan,execution_budget::ExecutionBudget,
    executor::Environment,host,persistence::{hash,Delta},session::Session,Package};
use serde_json::{json,Value};
use std::{io::Cursor,path::Path,sync::atomic::AtomicBool};

fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn contract(rows:usize)->Value{json!({"schema":"array/1","dtype":"f32le","shape":[rows,3],"layout":"row-major"})}
fn port(rows:usize)->Value{json!({"interface":"geometry.position/f32-v1","contract":contract(rows)})}
fn component_wat(rows:usize,response:Value,bad_allocator:bool)->Vec<u8>{
    let raw=canonical(&response).unwrap();
    let data=raw.bytes().map(|b|format!("\\{b:02x}")).collect::<String>();
    let packed=(1024u64<<32)|raw.len()as u64;
    let allocator=if bad_allocator{"i32.const 65536"}else{
        "global.get $heap local.tee $ptr local.get $n i32.add i32.const 15 i32.add i32.const -16 i32.and global.set $heap local.get $ptr"};
    format!(r#"(module
      (memory (export "memory") 32 32)
      (global $heap (mut i32) (i32.const 65536))
      (func (export "asterion_alloc") (param $n i32) (result i32) (local $ptr i32) {allocator})
      (func (export "process") (param i32 i32) (result i64) (local $ptr i32)
        i32.const 65536 local.set $ptr
        block $done loop $next
          local.get $ptr i32.const {end} i32.ge_u br_if $done
          local.get $ptr local.get $ptr f32.load f32.const 0.125 f32.mul f32.store
          local.get $ptr i32.const 4 i32.add local.set $ptr br $next
        end end
        i64.const {packed})
      (data (i32.const 1024) "{data}"))"#,end=65536+rows*3*4).into_bytes()
}
fn response(rows:usize)->Value{
    json!({"version":1,"value":{"vertices":rows,"operation":"scale-one-eighth"},"buffers":{
        "positions":{"offset":65536,"byteLength":rows*3*4,"interface":"geometry.position/f32-v1","contract":contract(rows)}}})
}
struct Fixture{path:std::path::PathBuf,source:std::path::PathBuf,source_revision:String,base:String,bytes:Vec<u8>}
fn fixture(dir:&Path,rows:usize,response:Value,bad_allocator:bool,bad_digest:bool)->Fixture{
    let bytes=(0..rows*3).flat_map(|i|(((i%4096)as f32-2048.)/32.).to_le_bytes()).collect::<Vec<_>>();
    let source=dir.join("Source.astk");let method=dir.join("Method.asterion");let path=dir.join("Production.asterion");
    let objects=vec![json!({"id":"Positions","type":"core:binary","authority":"fixed","refs":[],"value":{
        "version":1,"resource":"positions","offset":0,"byteLength":bytes.len(),"sha256":if bad_digest{"0".repeat(64)}else{hash(&bytes)},
        "interface":"geometry.position/f32-v1","contract":contract(rows)}})];
    let mut raw=Cursor::new(&bytes);
    let source_revision=Package::create(&source,"Source","knowledge","source",Delta{objects:&objects,
        resources:vec![("positions",&mut raw)],..Default::default()}).unwrap();
    let code=component_wat(rows,response.clone(),bad_allocator);
    let output_ports=response["buffers"].as_object().unwrap().iter().map(|(k,_)|(k.clone(),port(rows))).collect::<serde_json::Map<_,_>>();
    let descriptor=json!({"resource":"module","sha256":hash(&code),"backend":"wasmi/0.46.0","abi":"wasm/buffers-v1",
        "export":"process","capabilities":["compute.wasm"],"fuel":10_000_000,"memory":2<<20,
        "inputs":{"mesh":"record"},"output":"json","binaryInputs":{"mesh":port(rows)},"binaryOutputs":output_ports});
    let objects=vec![json!({"id":"Compute","type":"component:wasm","authority":"fixed","refs":[],"value":descriptor})];
    let mut code=Cursor::new(code);
    let method_revision=Package::create(&method,"Method","intelligence","component",Delta{objects:&objects,
        resources:vec![("module",&mut code)],..Default::default()}).unwrap();
    let source_pkg=Package::open(&source).unwrap();let method_pkg=Package::open(&method).unwrap();
    let base=Package::create(&path,"Production","intelligence","composition",Delta{
        embedded:vec![(&source_pkg,&source_revision),(&method_pkg,&method_revision)],
        dependencies:Some(json!({"Source":source_revision,"Method":method_revision})),..Default::default()}).unwrap();
    Fixture{path,source,source_revision,base,bytes}
}
fn materialize(f:&Fixture)->Value{
    json!({"method":"componentMaterialize","expected":f.base,"id":"Resolved","address":"Method/Compute",
        "inputs":{"mesh":{"binary":"Source/Positions"}}})
}

#[test]
fn actual_multimegabyte_binary_component_preserves_independent_source_and_reopens(){
    let dir=tempfile::tempdir().unwrap();let rows=131_072;
    let f=fixture(dir.path(),rows,response(rows),false,false);
    let original_file_hash=hash(&std::fs::read(&f.source).unwrap());
    let h=host::open(f.path.to_str().unwrap(),&json!({"edit":true,"wasm":true})).unwrap();
    let desc=ask(h,json!({"method":"binaryDescribe","address":"Source/Positions"}));
    assert_eq!(desc["byteLength"],1_572_864);assert_eq!(desc["wholeSpanDigestVerified"],false);
    let plan=ask(h,json!({"method":"componentDescribe","address":"Method/Compute"}));
    assert_eq!(plan["withinBudgets"],true);assert_eq!(plan["codeIntegrityVerified"],false);
    let out=ask(h,materialize(&f));
    assert_eq!(out["committed"],true);assert_eq!(out["outputBytes"],1_572_864);
    assert_eq!(out["inputBytes"],1_572_864);assert_eq!(out["value"]["vertices"],rows);
    assert_eq!(out["inputs"]["mesh"]["revision"],f.source_revision);
    assert_eq!(out["inputs"]["mesh"]["wholeSpanDigestVerified"],true);
    assert!(out["fuel"].as_u64().unwrap()>100_000);
    let verified=ask(h,json!({"method":"binaryVerify","address":"Production/Resolved.Output.positions"}));
    assert_eq!(verified["wholeSpanDigestVerified"],true);
    assert_eq!(hash(&std::fs::read(&f.source).unwrap()),original_file_hash);
    assert!(host::request(h,&materialize(&f)).unwrap_err().to_string().contains("E_CONFLICT"));
    host::close(h);
    let root=Package::open(&f.path).unwrap();let env=Environment::new(&root,&[]).unwrap();
    let span=BinarySpan::open(&env,"Production","Production/Resolved.Output.positions").unwrap();
    let mut actual=vec![];span.range(0,span.byte_length,&mut actual,&AtomicBool::new(false)).unwrap();
    let expected=f.bytes.chunks_exact(4).flat_map(|b|(f32::from_le_bytes(b.try_into().unwrap())*0.125).to_le_bytes()).collect::<Vec<_>>();
    assert_eq!(actual,expected);assert_eq!(span.sha256,hash(&expected));
    let source=BinarySpan::open(&env,"Production","Source/Positions").unwrap();
    assert_eq!(source.verify(&AtomicBool::new(false)).unwrap()["sha256"],hash(&f.bytes));
    if let Some(output)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let output=std::path::PathBuf::from(output);std::fs::create_dir_all(&output).unwrap();
        std::fs::copy(&f.path,output.join("BinaryComponents.asterion")).unwrap();
        std::fs::write(output.join("binary-components-receipt.json"),serde_json::to_vec_pretty(&out).unwrap()).unwrap();
    }
}

#[test]
fn wrong_grant_budget_digest_allocation_and_output_spans_cannot_publish(){
    for (name,bad_allocator,bad_digest,offset,overlap) in [
        ("allocator",true,false,65536,false),("digest",false,true,65536,false),
        ("extent",false,false,9_007_199_254_740_000u64,false),("overlap",false,false,65536,true)]{
        let dir=tempfile::tempdir().unwrap();let mut result=response(16);
        result["buffers"]["positions"]["offset"]=json!(offset);
        if overlap{result["buffers"]["alias"]=result["buffers"]["positions"].clone();}
        let f=fixture(dir.path(),16,result,bad_allocator,bad_digest);
        let h=host::open(f.path.to_str().unwrap(),&json!({"edit":true,"wasm":true})).unwrap();
        assert!(host::request(h,&materialize(&f)).is_err(),"{name}");
        assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],f.base,"{name}");
        assert_eq!(Package::open(&f.source).unwrap().head("main").unwrap(),f.source_revision);
        host::close(h);
    }
    let dir=tempfile::tempdir().unwrap();let f=fixture(dir.path(),16,response(16),false,false);
    let h=host::open(f.path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    assert!(host::request(h,&materialize(&f)).unwrap_err().to_string().contains("E_PERMISSION"));host::close(h);
    let h=host::open(f.path.to_str().unwrap(),&json!({"edit":true,"wasm":true})).unwrap();
    for budget in [json!({"wasm":{"inputBytes":1}}),json!({"wasm":{"outputBytes":1}}),
        json!({"wasm":{"memoryBytes":65_536}}),json!({"wasm":{"fuel":1}}),json!({"arbitrary":1})]{
        let mut q=materialize(&f);q["executionBudget"]=budget;
        assert!(host::request(h,&q).is_err());assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],f.base);
    }
    host::close(h);
    let mut session=Session::open(&f.path,&[],true,true).unwrap();
    assert!(session.request(&materialize(&f),&AtomicBool::new(true)).unwrap_err().to_string().contains("E_CANCELLED"));
    assert_eq!(Package::open(&f.path).unwrap().head("main").unwrap(),f.base);
}

#[test]
fn binary_layout_and_binding_scope_are_strict_without_executing_code(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Types.astk");
    let mut bytes=Cursor::new(vec![0u8;16]);
    let valid=json!({"id":"Good","type":"core:binary","refs":[],"value":{"version":1,"resource":"bytes",
        "offset":0,"byteLength":16,"sha256":hash(&[0;16]),"interface":"test/1",
        "contract":{"schema":"array/1","dtype":"f32le","shape":[4],"layout":"row-major"}}});
    let mut extent=valid.clone();extent["id"]=json!("Extent");extent["value"]["contract"]["shape"]=json!([5]);
    let mut overflow=valid.clone();overflow["id"]=json!("Overflow");overflow["value"]["contract"]["shape"]=json!([9_007_199_254_740_991u64,9_007_199_254_740_991u64]);
    let mut unaligned=valid.clone();unaligned["id"]=json!("Unaligned");unaligned["value"]["offset"]=json!(1);unaligned["value"]["byteLength"]=json!(12);unaligned["value"]["contract"]["shape"]=json!([3]);
    Package::create(&path,"Types","knowledge","typed",Delta{objects:&[valid,extent,overflow,unaligned],resources:vec![("bytes",&mut bytes)],..Default::default()}).unwrap();
    let p=Package::open(&path).unwrap();let env=Environment::new(&p,&[]).unwrap();
    assert!(BinarySpan::open(&env,"Types","Types/Good").is_ok());
    for name in ["Extent","Overflow","Unaligned"]{assert!(BinarySpan::open(&env,"Types",&format!("Types/{name}")).is_err());}
    assert!(BinarySpan::open(&env,"Missing","Types/Good").is_err());
}

#[test]
fn core_host_budget_and_exported_evaluator_preserve_scope_and_default_limits(){
    let dir=tempfile::tempdir().unwrap();let source=dir.path().join("Evaluator.astk");
    let objects=vec![json!({"id":"Numbers","type":"core:data","refs":[],"value":(0..4000).collect::<Vec<_>>()}),
        json!({"id":"Evaluate","type":"core:operator","refs":[],"value":{"inputs":{},"output":"list",
            "body":{"op":"map","source":{"op":"read","target":"Evaluator/Numbers","path":[]},"name":"x",
            "body":{"op":"mul","args":[{"op":"input","name":"x"},{"op":"lit","value":2}]}}}})];
    let rev=Package::create(&source,"Evaluator","knowledge","evaluator",Delta{objects:&objects,entrypoints:Some(json!(["Evaluate"])),..Default::default()}).unwrap();
    let evaluator=Package::open(&source).unwrap();let root=dir.path().join("Root.asterion");
    Package::create(&root,"Root","intelligence","root",Delta{dependencies:Some(json!({"Evaluator":rev})),embedded:vec![(&evaluator,&rev)],..Default::default()}).unwrap();
    let root=Package::open(&root).unwrap();let env=Environment::new(&root,&[]).unwrap();let cancel=AtomicBool::new(false);
    assert!(env.run("Evaluator/Evaluate",&json!({}),0).is_err());
    assert!(env.run_export_budget("Root","Evaluator/Evaluate",&json!({}),0,false,&cancel,&ExecutionBudget::default()).unwrap_err().to_string().contains("E_LIMIT"));
    let budget=ExecutionBudget::from_request(Some(&json!({"maxSteps":20_000}))).unwrap();
    let result=env.run_export_budget("Root","Evaluator/Evaluate",&json!({}),0,false,&cancel,&budget).unwrap();
    assert_eq!(result["result"][3999],7998);assert_eq!(result["configuration"]["maxSteps"],20_000);
    assert_eq!(result["dependencies"]["Evaluator"],rev);
    assert!(env.run_export_budget("Root","Evaluator/Numbers",&json!({}),0,false,&cancel,&budget).is_err());
    let restricted=ExecutionBudget::from_request(Some(&json!({"maxSteps":20_000,"maxValueBytes":10}))).unwrap();
    assert!(env.run_export_budget("Root","Evaluator/Evaluate",&json!({}),0,false,&cancel,&restricted).is_err());
}
