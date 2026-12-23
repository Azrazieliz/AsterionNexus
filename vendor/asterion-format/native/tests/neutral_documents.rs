//! The installed native host creates and authors new packages without a custom runtime.
use asterion_store::{host, Package};
use serde_json::{json, Value};

fn request(h: u64, q: Value) -> Value {
    host::request(h, &q).unwrap()
}

fn create(path: &std::path::Path, id: &str, profile: &str) -> (u64, String) {
    let h = host::open(
        path.to_str().unwrap(),
        &json!({"edit":true,"create":{"id":id,"profile":profile}}),
    ).unwrap();
    let info = request(h, json!({"method":"inspect"}));
    for field in ["objects","resources","embedded","dependencies","metadata"] {
        assert_eq!(info["manifest"][field], json!({}));
    }
    assert_eq!(info["manifest"]["entrypoints"], json!([]));
    assert_eq!(info["selected"], "");
    assert_eq!(info["manifest"]["profile"], profile);
    assert_eq!(host::frame(h, 400, 240).unwrap().len(), 400*240*4);
    (h, info["revision"].as_str().unwrap().to_owned())
}

#[test]
fn neutral_authoring_reopen_and_save_as() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("notes.asterion");
    let (h, initial) = create(&path, "Notes", "intelligence");
    assert!(host::open(path.to_str().unwrap(), &json!({"edit":true,"create":{"id":"Other"}})).is_err());

    let first = request(h, json!({"method":"author","expected":initial,"objects":[
        {"id":"facts","type":"core:data","refs":[],"authority":"editable","value":{"count":3}},
        {"id":"page","type":"core:representation","refs":[],"authority":"editable","value":{
            "kind":"page","title":"Notebook","blocks":[
                {"kind":"paragraph","text":"Three recorded observations."},
                {"kind":"object","label":"Open data","target":"Notes/facts"}
            ]
        }}
    ]}));
    assert!(host::request(h, &json!({"method":"author","expected":initial,"objects":[
        {"id":"late","type":"core:data","refs":[],"value":0}
    ]})).is_err());
    let rev = first["revision"].as_str().unwrap();
    assert!(host::request(h, &json!({"method":"author","expected":rev,"objects":[
        {"id":"newData","type":"core:data","refs":[],"value":1},
        {"id":"facts","type":"core:data","refs":[],"value":0}
    ]})).is_err());
    assert_eq!(request(h,json!({"method":"inspect"}))["revision"], rev);

    request(h,json!({"method":"select","id":"page"}));
    assert_eq!(host::frame(h,640,420).unwrap().len(),640*420*4);

    let compiled = request(h,json!({"method":"compileAdd","expected":rev,
        "source":"asterion 2; package Notes intelligence; export fn twice(x:int) -> int = x * 2;"}));
    let compiled_rev = compiled["revision"].as_str().unwrap();
    let more = request(h,json!({"method":"compileAdd","expected":compiled_rev,
        "source":"asterion 2; package Notes intelligence; export fn plus(x:int) -> int = call(Notes/twice,x=x) + 1;"}));
    let current = more["revision"].as_str().unwrap();
    assert_eq!(request(h,json!({"method":"run","entry":"Notes/plus","inputs":{"x":7}}))["result"],15);
    assert!(host::request(h,&json!({"method":"compileAdd","expected":current,
        "source":"asterion 2; package Notes intelligence; export fn broken(x:int) -> bool = x + 1;"})).is_err());
    assert!(host::request(h,&json!({"method":"compileAdd","expected":current,
        "source":"asterion 2; package Notes intelligence; export fn twice(x:int) -> int = 0;"})).is_err());

    let edited = request(h,json!({"method":"edit","expected":current,"id":"facts","value":{"count":4}}));
    let edited_rev=edited["revision"].as_str().unwrap();
    let duplicate = dir.path().join("copy.asterion");
    assert_eq!(request(h,json!({"method":"saveAs","expected":edited_rev,"path":duplicate.to_str().unwrap()}))["revision"],edited_rev);
    assert!(host::request(h,&json!({"method":"saveAs","expected":edited_rev,"path":duplicate.to_str().unwrap()})).is_err());
    host::close(h);

    for file in [&path,&duplicate] {
        let opened=host::open(file.to_str().unwrap(),&json!({})).unwrap();
        assert_eq!(request(opened,json!({"method":"inspect"}))["revision"],edited_rev);
        assert_eq!(request(opened,json!({"method":"object","id":"facts"}))["value"]["count"],4);
        assert_eq!(request(opened,json!({"method":"run","entry":"Notes/plus","inputs":{"x":8}}))["result"],17);
        assert_eq!(request(opened,json!({"method":"verify"}))["verified"],true);
        assert!(host::request(opened,&json!({"method":"author","expected":edited_rev,"objects":[
            {"id":"blocked","type":"core:data","refs":[],"value":0}
        ]})).is_err());
        host::close(opened);
    }
    let copy=Package::open(&duplicate).unwrap();
    assert_eq!(copy.manifest(&initial).unwrap()["objects"],json!({}));
}

#[test]
fn blank_package_profiles_share_the_same_native_host() {
    let dir=tempfile::tempdir().unwrap();
    for (ext,profile) in [("asterion","intelligence"),("astk","knowledge"),("asta","asset"),("astmodel","model")] {
        let path=dir.path().join(format!("blank.{ext}"));
        let (h,rev)=create(&path,"Blank",profile);
        host::close(h);
        let reopened=host::open(path.to_str().unwrap(),&json!({})).unwrap();
        assert_eq!(request(reopened,json!({"method":"inspect"}))["revision"],rev);
        host::close(reopened);
    }
}

fn revision(v: &Value) -> &str { v["revision"].as_str().unwrap() }

#[test]
fn same_host_authors_distinct_documents_and_composes_pinned_knowledge() {
    let dir = tempfile::tempdir().unwrap();
    // A data document with executable queries and a native table, not a bespoke viewer.
    let data_path = dir.path().join("records.asterion");
    let (db, start) = create(&data_path, "Records", "intelligence");
    let data = request(db,json!({"method":"author","expected":start,"home":"table","objects":[
        {"id":"rows","type":"core:data","refs":[],"authority":"editable","value":[{"name":"a","mass":2},{"name":"b","mass":9}]},
        {"id":"table","type":"core:representation","refs":[],"value":{"kind":"table","title":"Records","entry":"Records/light","inputs":{"limit":5}}}
    ]}));
    let compiled = request(db,json!({"method":"compileAdd","expected":revision(&data),
        "source":"asterion 2; package Records intelligence; export fn light(limit:int) -> list = filter(read(Records/rows),r => field(r,\"mass\") < limit);"}));
    assert_eq!(request(db,json!({"method":"run","entry":"Records/light","inputs":{"limit":5}}))["result"],json!([{"name":"a","mass":2}]));
    assert_eq!(request(db,json!({"method":"query","type":"core:data"}))["items"].as_array().unwrap().len(),1);
    request(db,json!({"method":"activate"}));
    assert_eq!(host::frame(db,640,420).unwrap().len(),640*420*4);
    let edit = request(db,json!({"method":"author","expected":revision(&compiled),"edits":[
        {"id":"rows","value":[{"name":"a","mass":7},{"name":"b","mass":9}]}
    ]}));
    assert_eq!(request(db,json!({"method":"run","entry":"Records/light","inputs":{"limit":5}}))["result"],json!([]));
    let undo=request(db,json!({"method":"undo","expected":revision(&edit)}));
    assert_eq!(revision(&undo),revision(&compiled));
    let redo=request(db,json!({"method":"redo","expected":revision(&undo),"target":revision(&edit)}));
    assert_eq!(revision(&redo),revision(&edit));
    assert_eq!(request(db,json!({"method":"history","limit":2}))["items"].as_array().unwrap().len(),2);
    host::close(db);
    let db=host::open(data_path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(request(db,json!({"method":"run","entry":"Records/light","inputs":{"limit":8}}))["result"],json!([{"name":"a","mass":7}]));
    host::close(db);

    // Independent library, native math document, and temporary composition.
    let library_path=dir.path().join("Core.astk");
    let library_pin=asterion_store::compiler::compile(
        include_str!("../stdlib/Core.ast"),&library_path,&[]).unwrap();
    let math_path=dir.path().join("math.asterion");
    let (math, math_initial)=create(&math_path,"Math","intelligence");
    let linked=host::open(math_path.to_str().unwrap(), &json!({"edit":true,"dependencies":[library_path.to_str().unwrap()]})).unwrap();
    host::close(math);
    let math_code=format!("asterion 2; package Math intelligence; use AsterionCore at \"{}\"; export fn projection(x:int) -> int = call(AsterionCore/dot2,ax=x,ay=2,bx=3,by=4);",library_pin);
    let math_compiled=request(linked,json!({"method":"compileAdd","expected":math_initial,"source":math_code}));
    assert_eq!(request(linked,json!({"method":"run","entry":"Math/projection","inputs":{"x":2}}))["result"],14);
    host::close(linked);
    assert_eq!(Package::open(&library_path).unwrap().head("main").unwrap(),library_pin);
    assert_eq!(Package::open(&math_path).unwrap().head("main").unwrap(),revision(&math_compiled));
    let standalone=host::open(math_path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    assert!(host::request(standalone,&json!({"method":"run","entry":"Math/projection","inputs":{"x":2}})).is_err());
    request(standalone,json!({"method":"author","expected":revision(&math_compiled),
        "embedded":[{"path":library_path.to_str().unwrap(),"revision":library_pin,"link":true}]}));
    host::close(standalone);
    let math=host::open(math_path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(request(math,json!({"method":"run","entry":"Math/projection","inputs":{"x":3}}))["result"],17);
    host::close(math);

    // Procedural time-varying representation uses the same scene engine.
    let motion_path=dir.path().join("motion.asterion");
    let (motion,motion_initial)=create(&motion_path,"MotionDoc","intelligence");
    let ops=request(motion,json!({"method":"compileAdd","expected":motion_initial,
        "source":"asterion 2; package MotionDoc intelligence; export fn frame(tick:int) -> list = vector(0,tick,0,0-tick,0);"}));
    request(motion,json!({"method":"author","expected":revision(&ops),"home":"curve","objects":[
        {"id":"curve","type":"core:representation","refs":[],"value":{"kind":"curve","title":"Motion","entry":"MotionDoc/frame","inputs":{"tick":0},"timeline":{"name":"tick","max":10}}}
    ]}));
    request(motion,json!({"method":"tick","tick":0}));
    let frame0=host::frame(motion,640,420).unwrap();
    request(motion,json!({"method":"tick","tick":2}));
    assert_ne!(frame0,host::frame(motion,640,420).unwrap());
    host::close(motion);
    let reopened=host::open(motion_path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(request(reopened,json!({"method":"run","entry":"MotionDoc/frame","inputs":{"tick":3}}))["result"],json!([0,3,0,-3,0]));
    host::close(reopened);

    // A small explicit domain rule, not a claim of general artistic intelligence.
    let domain_path=dir.path().join("inventory.asterion");
    let (domain,domain_initial)=create(&domain_path,"Inventory","intelligence");
    request(domain,json!({"method":"compileAdd","expected":domain_initial,
        "source":"asterion 2; package Inventory intelligence; export fn reorder(stock:int,reserved:int,threshold:int) -> bool requires not(stock < 0) requires not(reserved < 0) = stock - reserved < threshold; gap supplierLeadTime \"Supplier lead time is not yet known\";"}));
    assert_eq!(request(domain,json!({"method":"run","entry":"Inventory/reorder","inputs":{"stock":8,"reserved":5,"threshold":4}}))["result"],true);
    assert_eq!(request(domain,json!({"method":"object","id":"supplierLeadTime"}))["type"],"core:gap");
    host::close(domain);
    let reopened=host::open(domain_path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(request(reopened,json!({"method":"run","entry":"Inventory/reorder","inputs":{"stock":9,"reserved":1,"threshold":4}}))["result"],false);
    host::close(reopened);

    // A real embedded asset and native range read from the same package store.
    let raw_path=dir.path().join("asset.bin");
    std::fs::write(&raw_path,b"original resource bytes").unwrap();
    let asset_path=dir.path().join("asset.asta");
    let (asset,asset_initial)=create(&asset_path,"Asset","asset");
    let asset_revision=request(asset,json!({"method":"author","expected":asset_initial,
        "resources":[{"name":"original","path":raw_path.to_str().unwrap()}],"objects":[
            {"id":"info","type":"core:data","refs":[],"value":{"resource":"original"}}
        ]}));
    host::close(asset);
    let knowledge_path=dir.path().join("bundle.astk");
    let (knowledge,knowledge_initial)=create(&knowledge_path,"Bundle","knowledge");
    request(knowledge,json!({"method":"author","expected":knowledge_initial,"embedded":[
        {"path":asset_path.to_str().unwrap(),"revision":revision(&asset_revision)}
    ]}));
    host::close(knowledge);
    let knowledge=host::open(knowledge_path.to_str().unwrap(),&json!({})).unwrap();
    request(knowledge,json!({"method":"embedded","id":"Asset"}));
    assert_eq!(host::range(knowledge,"original",0,8).unwrap(),b"original".to_vec());
    host::close(knowledge);
    assert_eq!(Package::open(&asset_path).unwrap().head("main").unwrap(),revision(&asset_revision));

    // Model and persistent state share one native model package.
    let weights: Vec<u8> = [2.0f32,3.0].iter().flat_map(|x| x.to_le_bytes()).collect();
    let weight_path=dir.path().join("weights.bin");
    std::fs::write(&weight_path,&weights).unwrap();
    let model_path=dir.path().join("model.astmodel");
    let (model,model_initial)=create(&model_path,"Model","model");
    let first=request(model,json!({"method":"author","expected":model_initial,"resources":[
        {"name":"weights","path":weight_path.to_str().unwrap()}
    ],"objects":[
        {"id":"linear","type":"model:linear","refs":[],"value":{"abi":"dense-linear/f32-v1","shape":[1,2],"conditioning":"pair","output":"scalar","weight":{"dtype":"f32le","shape":[1,2],"resource":"weights","sha256":asterion_store::persistence::hash(&weights)}}},
        {"id":"state","type":"core:data","refs":[],"authority":"editable","value":{"iterations":0}}
    ]}));
    assert_eq!(request(model,json!({"method":"infer","id":"linear","conditioning":{"interface":"pair","values":[4,5]}}))["values"][0].as_f64(),Some(23.0));
    request(model,json!({"method":"edit","expected":revision(&first),"id":"state","value":{"iterations":1}}));
    host::close(model);
    let reopened=host::open(model_path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(request(reopened,json!({"method":"object","id":"state"}))["value"]["iterations"],1);
    assert_eq!(request(reopened,json!({"method":"infer","id":"linear","conditioning":{"interface":"pair","values":[1,1]}}))["values"][0].as_f64(),Some(5.0));
    assert_eq!(request(reopened,json!({"method":"verify"}))["verified"],true);
    host::close(reopened);
}

#[test]
fn ordinary_formatted_pages_and_direct_tables_need_no_operator() {
    use asterion_store::{scene,session::Session};
    use std::sync::atomic::AtomicBool;
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("visual.asterion");
    let (h,rev)=create(&path,"Visual","intelligence");
    request(h,json!({"method":"author","expected":rev,"home":"page","objects":[
        {"id":"rows","type":"core:data","refs":[],"authority":"editable","value":[{"name":"first","value":12}]},
        {"id":"table","type":"core:representation","refs":[],"authority":"editable","value":{"kind":"table","source":"Visual/rows","title":"Records"}},
        {"id":"page","type":"core:representation","refs":[],"authority":"editable","value":{"kind":"page","title":"Study","blocks":[
            {"kind":"heading","level":2,"text":"Observations"},
            {"kind":"paragraph","text":"Recorded data follows."},
            {"kind":"bullet","text":"First observation"},
            {"kind":"divider"},
            {"kind":"object","label":"Open records","target":"Visual/table"}
        ]}}
    ]}));
    host::close(h);
    let cancel=AtomicBool::new(false);
    let mut session=Session::open(&path,&[],true,false).unwrap();
    let page=scene::render(&session,800,600,&cancel).unwrap();
    assert!(page.diagnostic.is_none(),"{:?}",page.diagnostic);
    let link=page.hits.iter().find(|h|h.action["id"]=="table"&&h.rect[0]>200.).unwrap();
    session.request(&link.action,&cancel).unwrap();
    assert!(!session.active);
    let table=scene::render(&session,800,600,&cancel).unwrap();
    assert!(table.diagnostic.is_none(),"{:?}",table.diagnostic);
    assert!(!table.hits.iter().any(|h|h.action["method"]=="activate"));
    let expected=session.revision.clone();
    session.request(&json!({"method":"author","expected":expected,"edits":[{"id":"rows","value":[{"name":"changed","value":37}]}]}),&cancel).unwrap();
    session.request(&json!({"method":"select","id":"table"}),&cancel).unwrap();
    let updated=scene::render(&session,800,600,&cancel).unwrap();
    assert!(updated.diagnostic.is_none());
    // Compare the table body, excluding the revision footer and navigation.
    let crop=|f:&scene::Frame|{let p=f.pixels.data();(90..190).flat_map(|y|p[(y*800+220)*4..(y*800+780)*4].iter().copied()).collect::<Vec<_>>()};
    assert_ne!(crop(&table),crop(&updated));
}
