//! Executable publications: finite design geometry and constrained allocation.
use asterion_store::{host,scene,session::Session};
use serde_json::{json,Value};
use std::{path::{Path,PathBuf},sync::atomic::AtomicBool};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn obj(id:&str,ty:&str,value:Value,editable:bool)->Value{
    json!({"id":id,"type":ty,"refs":[],"authority":if editable{"editable"}else{"fixed"},"value":value})
}
fn start(path:&Path,id:&str,objects:Vec<Value>,source:&str)->(u64,Value){
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":id},"edit":true})).unwrap();
    let old=ask(h,json!({"method":"inspect"}));
    let state=ask(h,json!({"method":"author","expected":rev(&old),"objects":objects,"home":"publication","resources":[]}));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&state),"source":source}));
    (h,compiled)
}
fn run(s:&mut Session,block:usize)->Value{
    let revision=s.revision.clone();
    s.request(&json!({"method":"publicationRun","block":block,"expected":revision}),&AtomicBool::new(false)).unwrap()
}
fn capture_pages(s:&mut Session,w:u32,h:u32,dir:&Path,label:&str){
    s.publication_page=0;
    for page in 0..4096{
        let frame=scene::render(s,w,h,&AtomicBool::new(false)).unwrap();
        frame.pixels.save_png(dir.join(format!("{label}-{page:02}.png"))).unwrap();
        let next=frame.hits.iter().find(|hit|hit.action["method"]=="publicationPage"&&hit.action["page"].as_u64()==Some(page as u64+1));
        if next.is_none(){return;}
        s.publication_page=page+1;
    }
    panic!("publication did not terminate");
}
fn evidence(path:&Path,block:usize,label:&str){
    if let Some(dir)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let dir=PathBuf::from(dir);std::fs::create_dir_all(&dir).unwrap();
        let mut s=Session::open(path,&[],true,false).unwrap();s.reading=true;s.reading_home().unwrap();run(&mut s,block);
        for (w,h,device) in [(900,1100,"desktop"),(390,844,"phone")]{
            capture_pages(&mut s,w,h,&dir,&format!("{label}-{device}"));
        }
        std::fs::copy(path,dir.join(path.file_name().unwrap())).unwrap();
    }
}
#[test]
fn intrinsic_design_study_recomputes_native_geometry(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("FormAtlas.asterion");
    // Narrow, explicit structural study. Not a complete Character Creation model,
    // a learned artist, or evidence of owner-approved aesthetics.
    let fields=json!([
        {"name":"span","label":"Lateral span","source":"FormAtlas/parameters","path":"/value/span","kind":"integer","min":20,"max":100,"step":10},
        {"name":"rise","label":"Vertical rise","source":"FormAtlas/parameters","path":"/value/rise","kind":"integer","min":30,"max":120,"step":10}
    ]);
    let (h,state)=start(&path,"FormAtlas",vec![
        obj("parameters","core:data",json!({"span":60,"rise":70}),true),
        obj("authority","core:data",json!("Structural experiment only; artistic evaluation remains external."),false),
        obj("editor","core:editor",json!({"version":1,"title":"Edit construction parameters","fields":fields,
            "postconditions":[{"entry":"FormAtlas/valid","inputs":{},"equals":true}]}),false),
        obj("construct","core:tool",json!({"version":1,"capability":"compute.core","title":"Construct intrinsic forms","entry":"FormAtlas/forms"}),false),
        obj("publication","core:representation",json!({"kind":"publication","theme":"midnight","kicker":"FORM ATLAS  /  STRUCTURAL STUDY 01",
            "title":"Intrinsic silhouette studies","subtitle":"A finite experiment in differentiated structural construction.",
            "blocks":[
                {"kind":"columns","columns":[{"heading":"01 / Axis","text":"Three authored construction grammars use the same lateral and vertical parameters."},{"heading":"02 / Distinction","text":"Forked, sweeping and segmented outlines preserve separate structural identities."}]},
                {"kind":"editor","source":"FormAtlas/editor"},
                {"kind":"tool","source":"FormAtlas/construct","label":"Construct three forms","inputs":{},"resultProjection":"contours","resultLabel":"Generated structural profiles","alt":"Three computed intrinsic silhouette outlines: forked, swept and stepped."},
                {"kind":"caption","text":"A geometry-only methodology experiment. The profiles are not complete characters, material fusion or an artistic acceptance result."}
            ]}),true)],
        r#"asterion 2; package FormAtlas intelligence;
        export fn valid() -> bool = 0 < read(FormAtlas/parameters,"span") and 0 < read(FormAtlas/parameters,"rise");
        export fn fork(w:int,h:int) -> list = vector(vector(0-w,0),vector(0-w,h),vector(0,quot(h,3)),vector(w,h),vector(w,0),vector(0,0-quot(h,2)));
        export fn swept(w:int,h:int) -> list = vector(vector(0-w,0-quot(h,2)),vector(0-quot(w,2),quot(h,2)),vector(w,h),vector(quot(w,3),0),vector(w,0-quot(h,3)),vector(0,0-h));
        export fn stepped(w:int,h:int) -> list = vector(vector(0-w,0-h),vector(0-w,0),vector(0-quot(w,2),0),vector(0-quot(w,2),h),vector(quot(w,2),h),vector(quot(w,2),0),vector(w,0),vector(w,0-h));
        export fn forms() -> list = vector(call(FormAtlas/fork,w=read(FormAtlas/parameters,"span"),h=read(FormAtlas/parameters,"rise")),call(FormAtlas/swept,w=read(FormAtlas/parameters,"span"),h=read(FormAtlas/parameters,"rise")),call(FormAtlas/stepped,w=read(FormAtlas/parameters,"span"),h=read(FormAtlas/parameters,"rise")));"#);
    assert_eq!(ask(h,json!({"method":"editorPrompt","block":1,"expected":rev(&state)}))["editorPrompt"]["fields"].as_array().unwrap().len(),2);
    let initial=ask(h,json!({"method":"publicationRun","block":2,"expected":rev(&state)}));
    assert_eq!(initial["result"].as_array().unwrap().len(),3);
    assert_ne!(initial["result"][0],initial["result"][1]);
    let preview=ask(h,json!({"method":"editorPreview","block":1,"expected":rev(&state),"values":{"span":90,"rise":100}}));
    assert_eq!(preview["committed"],false);
    assert_eq!(rev(&ask(h,json!({"method":"inspect"}))),rev(&state));
    assert!(host::request(h,&json!({"method":"editorApply","block":1,"expected":rev(&state),"values":{"span":101}})).is_err());
    assert!(host::request(h,&json!({"method":"editorApply","block":1,"expected":rev(&state),"values":{"authority":"change"}})).is_err());
    let updated=ask(h,json!({"method":"editorApply","block":1,"expected":rev(&state),"preview":preview["preview"],"values":{"span":90,"rise":100}}));
    assert!(updated["committed"]==true);
    let next=ask(h,json!({"method":"publicationRun","block":2,"expected":rev(&updated)}));
    assert_ne!(next["result"],initial["result"]);
    assert!(host::request(h,&json!({"method":"editorApply","block":1,"expected":rev(&state),"values":{"span":60}})).is_err());
    host::close(h);
    evidence(&path,2,"04-form-atlas");
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert!(host::request(h,&json!({"method":"editorPrompt","block":1,"expected":rev(&updated)})).is_err());
    assert_eq!(ask(h,json!({"method":"publicationRun","block":2,"expected":rev(&updated)}))["result"],next["result"]);
    host::close(h);
}
#[test]
fn decision_publication_derives_feasible_nondominated_options(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("DecisionLab.asterion");
    let candidates=json!([
        {"name":"A","cost":4,"benefit":7},{"name":"B","cost":6,"benefit":12},
        {"name":"C","cost":7,"benefit":10},{"name":"D","cost":9,"benefit":16},
        {"name":"E","cost":11,"benefit":20},{"name":"F","cost":5,"benefit":6}
    ]);
    let (h,state)=start(&path,"DecisionLab",vec![
        obj("budget","core:data",json!(10),true),
        obj("candidates","core:data",candidates,false),
        obj("editor","core:editor",json!({"version":1,"title":"Change resource limit","fields":[{"name":"budget","label":"Maximum cost","kind":"integer","source":"DecisionLab/budget","min":4,"max":14,"step":1}]}),false),
        obj("solve","core:tool",json!({"version":1,"capability":"compute.core","title":"Derive Pareto frontier","entry":"DecisionLab/frontier"}),false),
        obj("publication","core:representation",json!({"kind":"publication","theme":"ivory","kicker":"DECISION LAB  /  CONSTRAINED INFERENCE",
            "title":"The efficient frontier","subtitle":"Executable reasoning over a bounded candidate space.",
            "blocks":[
                {"kind":"columns","columns":[{"heading":"Feasibility","text":"Keep only candidates with cost no greater than the stated resource limit."},{"heading":"Dominance","text":"Reject any candidate beaten on benefit and cost, with at least one strict improvement."}]},
                {"kind":"editor","source":"DecisionLab/editor"},
                {"kind":"tool","source":"DecisionLab/solve","label":"Derive efficient options","inputs":{},"resultProjection":"records","columns":["name","cost","benefit"],"resultLabel":"Computed nondominated options"},
                {"kind":"caption","text":"Exhaustive reasoning over the recorded candidates, not a claim about unseen alternatives."}
            ]}),true)],
        r#"asterion 2; package DecisionLab intelligence;
        export fn feasible() -> list = filter(read(DecisionLab/candidates),p => not(read(DecisionLab/budget) < field(p,"cost")));
        export fn dominates(a:record,b:record) -> bool = not(field(b,"cost") < field(a,"cost")) and not(field(a,"benefit") < field(b,"benefit")) and (field(a,"cost") < field(b,"cost") or field(b,"benefit") < field(a,"benefit"));
        export fn frontier() -> list = filter(call(DecisionLab/feasible),p => length(filter(call(DecisionLab/feasible),q => call(DecisionLab/dominates,a=q,b=p))) == 0);"#);
    let initial=ask(h,json!({"method":"publicationRun","block":2,"expected":rev(&state)}));
    assert_eq!(initial["result"],json!([{"name":"A","cost":4,"benefit":7},{"name":"B","cost":6,"benefit":12},{"name":"D","cost":9,"benefit":16}]));
    host::frame(h,900,1100).unwrap();
    let a=ask(h,json!({"method":"accessibilityTree"}));
    let nodes=a["nodes"].as_array().unwrap();
    let index=nodes.iter().position(|v|v["label"]=="Change resource limit"&&v["actionable"]==true).expect("native accessibility action");
    let dialog=ask(h,json!({"method":"accessibilityAction","frame":a["frame"],"index":index}));
    assert_eq!(dialog["editorPrompt"]["fields"][0]["value"],10);
    let updated=ask(h,json!({"method":"editorApply","block":1,"expected":rev(&state),"values":{"budget":6}}));
    let next=ask(h,json!({"method":"publicationRun","block":2,"expected":rev(&updated)}));
    assert_eq!(next["result"].as_array().unwrap().len(),2);
    assert!(host::request(h,&json!({"method":"accessibilityAction","frame":a["frame"],"index":index})).is_err());
    host::frame(h,390,844).unwrap();
    let original=ask(h,json!({"method":"object","id":"candidates"}));
    assert_eq!(original["value"].as_array().unwrap().len(),6);
    host::close(h);
    evidence(&path,2,"05-decision-lab");
}

#[test]
fn actual_pinned_art_component_is_an_illustrated_publication(){
    use asterion_store::Package;
    let samples=PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../samples");
    let source=Package::open(&samples.join("native/Cranial.asterion")).unwrap();
    let pin=source.head("main").unwrap();
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("CranialStudy.asterion");
    source.duplicate(&path,&pin).unwrap();
    let deps=["ConceptMechanics.astk","Ione.astk"].map(|name|samples.join("packages").join(name));
    let h=host::open(path.to_str().unwrap(),&json!({"edit":true,"wasm":true,"dependencies":deps})).unwrap();
    let old=ask(h,json!({"method":"inspect"}));
    let bundles=deps.iter().map(|p|{
        let doc=Package::open(p).unwrap();
        json!({"path":p,"revision":doc.head("main").unwrap(),"link":true})
    }).collect::<Vec<_>>();
    let state=ask(h,json!({"method":"author","expected":rev(&old),"embedded":bundles,"home":"publication","objects":[
        obj("settings","core:data",json!({"strategy":0,"expression":65,"divergence":35}),true),
        obj("parameters","core:editor",json!({"version":1,"title":"Edit construction strategy","fields":[
            {"name":"strategy","label":"Strategy (0 coil, 1 arch, 2 canopy)","kind":"integer","source":"Cranial/settings","path":"/value/strategy","min":0,"max":2},
            {"name":"divergence","label":"Morphological divergence","kind":"integer","source":"Cranial/settings","path":"/value/divergence","min":-100,"max":100,"step":10},
            {"name":"expression","label":"Concept-expression intensity","kind":"integer","source":"Cranial/settings","path":"/value/expression","min":-100,"max":100,"step":10}
        ]}),false),
        obj("constructorTool","core:tool",json!({"version":1,"capability":"compute.wasm","title":"Construct cranial surface","entry":"Cranial/construct"}),false),
        obj("publication","core:representation",json!({"kind":"publication","theme":"midnight","kicker":"ASTERION ART  /  CONCEPT MECHANICS",
            "title":"Cranial organ construction","subtitle":"Nautilus × Jellyfish × Stained Glass",
            "blocks":[
                {"kind":"columns","columns":[{"heading":"Structure","text":"Pinned concept records supply chamber, canal and facet counts."},{"heading":"Differentiation","text":"The constructor supports a coil, split arch and suspended canopy with distinct surface topology."}]},
                {"kind":"editor","source":"Cranial/parameters"},
                {"kind":"tool","source":"Cranial/constructorTool","label":"Construct surface","inputs":{},
                    "bindings":{"strategy":{"source":"Cranial/settings","path":"/value/strategy"},"divergence":{"source":"Cranial/settings","path":"/value/divergence"},"expression":{"source":"Cranial/settings","path":"/value/expression"}},
                    "resultProjection":"mesh","resultLabel":"Computed surface","alt":"Native three-dimensional mesh generated by the pinned cranial construction component."},
                {"kind":"caption","text":"Technical component study. Not a complete character, an aesthetic approval or a learned artistic generator. Component execution requires an explicit host grant."}
            ]}),true)
    ]}));
    let mut counts=vec![];let mut previous=state;
    for strategy in 0..3{
        if strategy>0{
            previous=ask(h,json!({"method":"editorApply","block":1,"expected":rev(&previous),"values":{"strategy":strategy}}));
        }
        let result=ask(h,json!({"method":"publicationRun","block":2,"expected":rev(&previous)}));
        counts.push(result["result"]["faces"].as_array().unwrap().len());
        assert!(!result["result"]["vertices"].as_array().unwrap().is_empty());
    }
    counts.sort();counts.dedup();assert_eq!(counts.len(),3);
    host::close(h);
    let cancel=AtomicBool::new(false);
    let mut local=Session::open(&path,&[],true,true).unwrap();local.reading=true;local.reading_home().unwrap();
    // Embedded knowledge must suffice without the source paths.
    run(&mut local,2);
    if let Some(dir)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let dir=PathBuf::from(dir);std::fs::create_dir_all(&dir).unwrap();
        let _=&cancel;
        capture_pages(&mut local,900,1100,&dir,"06-cranial-study-desktop");
        capture_pages(&mut local,390,844,&dir,"06-cranial-study-phone");
        std::fs::copy(&path,dir.join(path.file_name().unwrap())).unwrap();
    }
    let h=host::open(path.to_str().unwrap(),&json!({})).unwrap();
    assert!(host::request(h,&json!({"method":"publicationRun","block":2,"expected":rev(&previous)})).is_err());
    host::close(h);
}
