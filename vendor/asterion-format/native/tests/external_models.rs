use asterion_store::{host,persistence::hash};
use serde_json::{json,Value};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
#[test]
fn optional_opaque_architecture_is_inspectable_and_export_requires_exact_pins(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Opaque.astmodel");
    // Not represented as an executable ONNX model: this checks the native
    // storage/contract boundary; the optional adapter checks actual ONNX syntax.
    let raw=(0..1_048_611usize).map(|i|(i%251)as u8).collect::<Vec<_>>();
    let source=dir.path().join("source.bin");std::fs::write(&source,&raw).unwrap();
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Opaque","profile":"model"},"edit":true})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}))["revision"].clone();
    let r=ask(h,json!({"method":"author","expected":initial,"resources":[{"name":"model","path":source}],"objects":[
        {"id":"Model","type":"model:external","authority":"fixed","refs":[],"value":{"version":1,"backend":"onnxruntime/onnx-v1","model":"Opaque/Weights",
            "inputs":{"pixel_values":{"interface":"vision/explicit-pixels-v1","dtype":"f32le","shape":["batch",3,256,256]}},
            "outputs":{"image_embeds":{"interface":"vision/features-v1","dtype":"f32le","shape":["batch",512]}}}},
        {"id":"Weights","type":"core:binary","authority":"fixed","refs":[],"value":{"version":1,"resource":"model","byteLength":raw.len(),"sha256":hash(&raw),
            "interface":"onnx/model-v1","contract":{"schema":"onnx/1"}}}
    ]}));
    let d=ask(h,json!({"method":"externalModelDescribe","address":"Opaque/Model","verifyResources":true}));
    assert_eq!(d["execution"]["native"],false);
    assert_eq!(d["binary"]["wholeSpanDigestVerified"],true);
    assert_eq!(d["inputs"]["pixel_values"]["shape"],json!(["batch",3,256,256]));
    let target=dir.path().join("export.onnx");
    let q=json!({"method":"binaryExport","address":"Opaque/Weights","expected":r["revision"],"sha256":hash(&raw),"maxBytes":raw.len(),"path":target});
    let mut stale=q.clone();stale["expected"]=initial;assert!(host::request(h,&stale).is_err());
    let mut small=q.clone();small["maxBytes"]=json!(raw.len()-1);assert!(host::request(h,&small).is_err());
    let mut wrong=q.clone();wrong["sha256"]=json!("00".repeat(32));assert!(host::request(h,&wrong).is_err());
    assert!(!target.exists());
    assert_eq!(ask(h,q.clone())["exported"],true);
    assert_eq!(std::fs::read(&target).unwrap(),raw);
    assert!(host::request(h,&q).is_err());
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],r["revision"]);
    host::close(h);
}
