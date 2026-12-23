#![recursion_limit = "512"]
//! Same native runtime, different authored interfaces; no host-side hardcoded screen.
use asterion_store::{host,scene,session::Session,Package};
use serde_json::{json,Value};
use std::{path::{Path,PathBuf},sync::atomic::AtomicBool};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn obj(id:&str,ty:&str,value:Value,editable:bool)->Value{
    json!({"id":id,"type":ty,"refs":[],"authority":if editable{"editable"}else{"fixed"},"value":value})
}
fn click(h:u64,w:u32,hg:u32,title:&str)->Value{
    host::frame(h,w,hg).unwrap();let tree=ask(h,json!({"method":"accessibilityTree"}));
    let idx=tree["nodes"].as_array().unwrap().iter().position(|n|n["label"]==title&&n["actionable"]==true)
        .unwrap_or_else(||panic!("missing {title}: {tree}"));
    ask(h,json!({"method":"accessibilityAction","frame":tree["frame"],"index":idx}))
}
fn evidence(path:&Path,wasm:bool,prefix:&str,section:usize){
    let cancel=AtomicBool::new(false);
    let mut s=Session::open(path,&[],true,wasm).unwrap();s.reading=true;s.reading_home().unwrap();
    s.request(&json!({"method":"workspaceSection","expected":s.revision,"section":section}),&cancel).unwrap();
    for (w,h,device) in [(1200,820,"desktop"),(390,844,"phone")]{
        let f=scene::render(&s,w,h,&cancel).unwrap();assert!(f.diagnostic.is_none(),"{:?}",f.diagnostic);
        if let Some(d)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
            let dir=PathBuf::from(d);std::fs::create_dir_all(&dir).unwrap();
            f.pixels.save_png(dir.join(format!("{prefix}-{device}.png"))).unwrap();
            std::fs::copy(path,dir.join(path.file_name().unwrap())).unwrap();
            if let Some(pan)=f.hits.iter().find(|h|h.action["method"]=="workspacePan"&&h.action["max"].as_u64().unwrap_or(0)>0){
                let max=pan.action["max"].as_u64().unwrap();
                s.request(&json!({"method":"workspaceScroll","expected":s.revision,"offset":max}),&cancel).unwrap();
                let bottom=scene::render(&s,w,h,&cancel).unwrap();
                assert!(bottom.diagnostic.is_none(),"{:?}",bottom.diagnostic);
                bottom.pixels.save_png(dir.join(format!("{prefix}-{device}-lower.png"))).unwrap();
                s.request(&json!({"method":"workspaceScroll","expected":s.revision,"offset":0}),&cancel).unwrap();
            }
        }
    }
}
#[test]
fn actual_pinned_constructor_runs_in_an_authored_native_workspace(){
    let samples=PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../samples");
    let source=Package::open(samples.join("native/Cranial.asterion")).unwrap();let source_pin=source.head("main").unwrap();
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("CranialWorkspace.asterion");
    source.duplicate(&path,&source_pin).unwrap();
    let deps=["ConceptMechanics.astk","Ione.astk"].map(|n|samples.join("packages").join(n));
    let pins=deps.iter().map(|p|Package::open(p).unwrap().head("main").unwrap()).collect::<Vec<_>>();
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"wasm":true,"dependencies":deps})).unwrap();
    let old=ask(h,json!({"method":"inspect"}));
    let bundle=deps.iter().zip(&pins).map(|(p,r)|json!({"path":p,"revision":r,"link":true})).collect::<Vec<_>>();
    let state=ask(h,json!({"method":"author","expected":rev(&old),"embedded":bundle,"home":"workspace","objects":[
        obj("settings","core:data",json!({"strategy":0,"expression":65,"divergence":35}),true),
        obj("surface","core:data",json!({"vertices":[],"faces":[],"materials":[]}),true),
        obj("constructorTool","core:tool",json!({"version":1,"capability":"compute.wasm","title":"Construct cranial surface","entry":"Cranial/construct"}),false),
        obj("workspace","core:representation",json!({"kind":"workspace","version":1,"title":"Cranial construction laboratory","navigation":"tabs",
            "sections":[
                {"id":"methodology","title":"Methodology","layout":{"id":"mroot","type":"column","children":[
                    {"id":"construction","type":"row","breakpoint":650,"children":[
                        {"id":"controls","type":"column","weight":1,"children":[
                            {"id":"strategy","type":"binding","title":"Construction strategy","source":"Cranial/settings","path":"/value/strategy","editable":true,"range":{"min":0,"max":2}},
                            {"id":"divergence","type":"binding","title":"Morphological divergence","source":"Cranial/settings","path":"/value/divergence","editable":true,"range":{"min":-100,"max":100,"step":10}},
                            {"id":"expression","type":"binding","title":"Concept-expression intensity","source":"Cranial/settings","path":"/value/expression","editable":true,"range":{"min":-100,"max":100,"step":10}},
                            {"id":"construct","type":"tool","title":"Surface construction","label":"Construct surface","source":"Cranial/constructorTool",
                                "bindings":{"strategy":{"source":"Cranial/settings","path":"/value/strategy"},"divergence":{"source":"Cranial/settings","path":"/value/divergence"},"expression":{"source":"Cranial/settings","path":"/value/expression"}},
                                "output":{"source":"Cranial/surface"}}]},
                        {"id":"mesh","type":"viewport","title":"Constructed cranial surface","weight":3,"projection":"mesh","source":"Cranial/surface","minHeight":380}]},
                    {"id":"timeline","type":"timeline","title":"Construction timeline","duration":100,"stages":[{"title":"Source","tick":0},{"title":"Development","tick":50},{"title":"Resolved","tick":100}]}
                ]}},
                {"id":"laboratory","title":"Laboratory","layout":{"id":"lab","type":"column","children":[
                    {"id":"study","type":"text","title":"Construction experiment","text":"Three distinct topology strategies can be compared under the same pinned concepts and settings."},
                    {"id":"labMesh","type":"viewport","title":"Latest materialized surface","projection":"mesh","source":"Cranial/surface","minHeight":460}]}},
                {"id":"knowledge","title":"Knowledge","layout":{"id":"knowledgeText","type":"text","title":"Independent authority","text":"The constructor reads the independently pinned concept and identity packages. No methodology text is passed to the constructor."}},
                {"id":"evolution","title":"Evolution","layout":{"id":"evolutionText","type":"text","title":"Experimental boundary","text":"Compare the actual construction results. Revisions and undo preserve independent source authority. Learned aesthetic evaluation is not established by this study."}}
            ]}),true)
    ]}));
    assert_eq!(ask(h,json!({"method":"workspaceDescribe"}))["workspace"]["sections"].as_array().unwrap().len(),4);
    let first=click(h,1200,820,"Construct surface");
    assert_ne!(rev(&first),rev(&state));
    assert_eq!(ask(h,json!({"method":"object","id":"surface"}))["value"],first["result"]);
    let old_pixels=host::frame(h,1200,820).unwrap();
    assert!(host::request(h,&json!({"method":"workspaceAdjust","expected":rev(&state),"node":"strategy","direction":1})).is_err());
    let changed=ask(h,json!({"method":"workspaceCommand","expected":rev(&first),"text":"set Construction strategy to 1"}));
    let second=click(h,1200,820,"Construct surface");
    assert_ne!(first["result"]["faces"].as_array().unwrap().len(),second["result"]["faces"].as_array().unwrap().len());
    assert_ne!(old_pixels,host::frame(h,1200,820).unwrap());
    assert_eq!(ask(h,json!({"method":"object","id":"settings"}))["value"]["strategy"],1);
    let undo=click(h,1200,820,"Undo");
    assert_eq!(rev(&undo),rev(&changed));
    assert_eq!(ask(h,json!({"method":"object","id":"surface"}))["value"],first["result"]);
    let redo=click(h,1200,820,"Redo");
    assert_eq!(rev(&redo),rev(&second));
    click(h,1200,820,"Laboratory");
    assert_eq!(ask(h,json!({"method":"workspaceDescribe"}))["section"],1);
    assert!(host::request(h,&json!({"method":"workspaceRun","expected":rev(&second),"node":"construct"})).is_err());
    host::close(h);
    evidence(&path,true,"07-cranial-workspace",0);
    evidence(&path,true,"08-cranial-laboratory",1);
    let reopened=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert_eq!(ask(reopened,json!({"method":"object","id":"surface"}))["value"],second["result"]);
    assert!(host::request(reopened,&json!({"method":"workspaceRun","expected":rev(&second),"node":"construct"})).is_err());
    host::close(reopened);
    for(p,r)in deps.iter().zip(pins){assert_eq!(Package::open(p).unwrap().head("main").unwrap(),r);}
    assert_eq!(source.head("main").unwrap(),source_pin);
}
#[test]
fn different_native_workspace_uses_live_timeline_and_independent_executable_library(){
    let dir=tempfile::tempdir().unwrap();
    let library=dir.path().join("Mechanics.astk");
    let pin=asterion_store::compiler::compile("asterion 2; package Mechanics knowledge; export fn displacement(rate:int,tick:int) -> int = rate * tick;",&library,&[]).unwrap();
    let path=dir.path().join("MotionLab.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"create":{"id":"MotionLab"},"dependencies":[library]})).unwrap();
    let initial=ask(h,json!({"method":"inspect"}));
    let source=format!("asterion 2; package MotionLab intelligence; use Mechanics at \"{pin}\"; export fn trace(rate:int,tick:int) -> list = vector(0,call(Mechanics/displacement,rate=rate,tick=tick),0);");
    let compiled=ask(h,json!({"method":"compileAdd","expected":rev(&initial),"source":source}));
    let state=ask(h,json!({"method":"author","expected":rev(&compiled),"embedded":[{"path":library,"revision":pin,"link":true}],"home":"workspace","objects":[
        obj("rate","core:data",json!(3),true),
        obj("workspace","core:representation",json!({"kind":"workspace","version":1,"title":"Motion laboratory","navigation":"sidebar","sections":[
            {"id":"trace","title":"Motion trace","layout":{"id":"root","type":"column","children":[
                {"id":"plot","type":"viewport","title":"Live displacement","projection":"series","source":"MotionLab/trace","live":true,"clock":"tick",
                    "bindings":{"rate":{"source":"MotionLab/rate"}},"minHeight":330},
                {"id":"speed","type":"binding","title":"Rate","source":"MotionLab/rate","editable":true,"range":{"min":1,"max":20}},
                {"id":"time","type":"timeline","title":"Experiment time","duration":10,"stages":[{"title":"Start","tick":0},{"title":"Half","tick":5},{"title":"End","tick":10}]}
            ]}},
            {"id":"notes","title":"Notes","layout":{"id":"note","type":"text","title":"Measured law","text":"Displacement equals rate multiplied by time. The executable operator comes from an independent pinned knowledge package."}}
        ]}),true)
    ]}));
    click(h,1200,820,"Activate live view");
    let first=host::frame(h,1200,820).unwrap();
    click(h,1200,820,"Half");
    assert_ne!(first,host::frame(h,1200,820).unwrap());
    let updated=ask(h,json!({"method":"workspaceCommand","expected":rev(&state),"text":"increase Rate by 2"}));
    assert_eq!(ask(h,json!({"method":"object","id":"rate"}))["value"],5);
    assert_eq!(ask(h,json!({"method":"run","entry":"MotionLab/trace","inputs":{"rate":5,"tick":5}}))["result"],json!([0,25,0]));
    let view=ask(h,json!({"method":"viewState"}));assert_eq!(view["tick"],5);assert_eq!(view["active"],true);
    assert!(host::request(h,&json!({"method":"workspaceCommand","expected":rev(&updated),"text":"set Rate to 100"})).is_err());
    host::close(h);
    let mut local=Session::open(&path,&[],true,false).unwrap();local.reading=true;local.reading_home().unwrap();
    local.request(&json!({"method":"workspaceActivate","node":"plot","expected":local.revision}),&AtomicBool::new(false)).unwrap();
    local.request(&json!({"method":"workspaceSeek","node":"time","tick":5,"expected":local.revision}),&AtomicBool::new(false)).unwrap();
    if let Some(d)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let d=PathBuf::from(d);
        // This fixture must not rely on a concurrent test creating its output directory.
        std::fs::create_dir_all(&d).unwrap();
        for(w,h,name)in [(1200,820,"desktop"),(390,844,"phone")]{
            let f=scene::render(&local,w,h,&AtomicBool::new(false)).unwrap();assert!(f.diagnostic.is_none(),"{:?}",f.diagnostic);
            f.pixels.save_png(d.join(format!("09-motion-workspace-{name}.png"))).unwrap();
        }
        std::fs::copy(&path,d.join("MotionLab.asterion")).unwrap();
    }
    assert_eq!(Package::open(&library).unwrap().head("main").unwrap(),pin);
}

#[test]
fn blank_containers_have_no_authored_structure_and_content_selects_presentation(){
    let dir=tempfile::tempdir().unwrap();
    for (ext,profile) in [("asterion","intelligence"),("astk","knowledge"),("asta","asset"),("astmodel","model")]{
        let path=dir.path().join(format!("neutral.{ext}"));
        let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Neutral","profile":profile},"edit":true})).unwrap();
        let package=Package::open(&path).unwrap();let pin=package.head("main").unwrap();
        let initial=package.manifest(&pin).unwrap();
        for field in ["objects","resources","dependencies","embedded","metadata"]{assert_eq!(initial[field],json!({}),"{ext}: {field}");}
        assert_eq!(initial["entrypoints"],json!([]));
        assert_eq!(ask(h,json!({"method":"viewState"}))["selected"],"");
        let authored=ask(h,json!({"method":"author","expected":pin,"home":"notebook","objects":[
            obj("notebook","core:representation",json!({"kind":"publication","title":"Notebook","blocks":[{"kind":"paragraph","text":"One optional representation."}]}),true),
            obj("workspace","core:representation",json!({"kind":"workspace","version":1,"title":"Workspace","sections":[{"id":"work","title":"Work","layout":{"id":"note","type":"text","title":"Independent layout","text":"Same neutral format."}}]}),true)
        ]}));
        assert_eq!(ask(h,json!({"method":"viewState"}))["selected"],"notebook");
        let next=ask(h,json!({"method":"author","expected":rev(&authored),"home":"workspace"}));
        assert_ne!(rev(&next),rev(&authored));
        assert_eq!(ask(h,json!({"method":"viewState"}))["selected"],"workspace");
        host::close(h);
        let reopened=host::open(path.to_str().unwrap(),&json!({})).unwrap();
        assert_eq!(ask(reopened,json!({"method":"viewState"}))["selected"],"workspace");
        host::close(reopened);
    }
}

#[test]
fn presentation_is_optional_and_unknown_workspace_profiles_remain_inspectable(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Mixed.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Mixed"},"edit":true})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&start),"objects":[
        obj("aPublication","core:representation",json!({"kind":"publication","title":"Notebook","blocks":[{"kind":"paragraph","text":"Optional."}]}),true),
        obj("zWorkspace","core:representation",json!({"kind":"workspace","version":77,"title":"Future interface","unknownContent":{"x":1}}),true)
    ]}));
    assert_eq!(ask(h,json!({"method":"viewState"}))["contents"],true);
    assert_eq!(ask(h,json!({"method":"viewState"}))["selected"],"");
    click(h,900,700,"Future interface");
    assert_eq!(ask(h,json!({"method":"object","id":"zWorkspace"}))["value"]["unknownContent"]["x"],1);
    let req=ask(h,json!({"method":"requirements","id":"zWorkspace"}));
    assert_eq!(req["inspectable"],true);
    assert!(!req["requirements"].as_array().unwrap().is_empty());
    assert_eq!(host::frame(h,390,844).unwrap().len(),390*844*4);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],rev(&state));
    click(h,390,844,"Inspect");
    assert_eq!(ask(h,json!({"method":"viewState"}))["reading"],false);
    host::close(h);
}

#[test]
fn workspace_leaf_children_cannot_bypass_validation(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Malformed.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Malformed"},"edit":true})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    // A profile-1 text leaf is not a layout container. Previously traversal
    // and drawing accepted this child without checking its schema or identity.
    let definition=json!({"kind":"workspace","version":1,"title":"Malformed workspace",
        "sections":[{"id":"work","title":"Work","layout":{
            "id":"text","type":"text","title":"Read only","text":"Not a container.",
            "children":[{"id":"hidden","type":"binding","title":"Hidden rate",
                "source":"Malformed/rate","editable":true,"range":{"min":1,"max":20}}]
        }}]});
    let bad=json!({"method":"author","expected":rev(&start),"home":"workspace","objects":[
        obj("rate","core:data",json!(3),true),
        obj("workspace","core:representation",definition.clone(),true)
    ]});
    assert!(host::request(h,&bad).unwrap_err().to_string().contains("leaf cannot contain children"));
    assert_eq!(rev(&ask(h,json!({"method":"inspect"}))),rev(&start));
    let mut valid=definition.clone();
    valid["sections"][0]["layout"].as_object_mut().unwrap().remove("children");
    let state=ask(h,json!({"method":"author","expected":rev(&start),"home":"workspace","objects":[
        obj("rate","core:data",json!(3),true),
        obj("workspace","core:representation",valid.clone(),true)
    ]}));
    for q in [
        json!({"method":"edit","expected":rev(&state),"id":"workspace","value":definition.clone()}),
        json!({"method":"author","expected":rev(&state),"edits":[{"id":"workspace","value":definition.clone()}]}),
        json!({"method":"semanticPreview","expected":rev(&state),"changes":[{"target":"workspace","path":"/value","before":valid.clone(),"value":definition.clone()}]})
    ] {
        assert!(host::request(h,&q).unwrap_err().to_string().contains("leaf cannot contain children"),"{q}");
        assert_eq!(rev(&ask(h,json!({"method":"inspect"}))),rev(&state));
        assert_eq!(ask(h,json!({"method":"object","id":"workspace"}))["value"],valid);
    }
    host::close(h);
    // Simulate content produced before the stricter profile validator.
    // Neutral storage preserves it; rendering and actions must reject it.
    let package=Package::open(&path).unwrap();
    let malformed=package.revise("main",rev(&state),&[obj("workspace","core:representation",definition.clone(),true)],"preexisting-malformed-workspace").unwrap();
    drop(package);
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true})).unwrap();
    let state=ask(h,json!({"method":"inspect"}));
    assert_eq!(rev(&state),malformed.as_str());
    assert_eq!(ask(h,json!({"method":"object","id":"workspace"}))["value"],definition);
    let req=ask(h,json!({"method":"requirements","id":"workspace"}));
    assert_eq!(req["inspectable"],true);
    assert!(req["requirements"].as_array().unwrap().iter().any(|r|
        r["code"]=="E_MATERIALIZATION"&&r["diagnostic"].as_str().is_some_and(|s|s.contains("leaf cannot contain children"))));
    assert!(host::request(h,&json!({"method":"workspaceDescribe"})).is_err());
    assert!(host::request(h,&json!({"method":"workspaceAdjust","expected":rev(&state),"node":"hidden","direction":1})).is_err());
    assert!(host::request(h,&json!({"method":"workspaceCommand","expected":rev(&state),"text":"increase Hidden rate by 2"})).is_err());
    assert_eq!(ask(h,json!({"method":"object","id":"rate"}))["value"],3);
    assert_eq!(rev(&ask(h,json!({"method":"inspect"}))),rev(&state));
    assert_eq!(host::frame(h,390,844).unwrap().len(),390*844*4);
    let tree=ask(h,json!({"method":"accessibilityTree"}));
    assert!(!tree["nodes"].as_array().unwrap().iter().any(|n|
        n["actionable"]==true&&n["label"].as_str().is_some_and(|s|s.contains("Hidden rate"))));
    host::close(h);
}
