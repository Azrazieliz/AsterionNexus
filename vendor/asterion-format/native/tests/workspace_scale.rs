//! Large authored structures must remain reachable through native interaction.
use asterion_store::{host,scene,session::Session,Package};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn action(h:u64,w:u32,hg:u32,method:&str,field:&str,value:&Value)->Value{
    host::frame(h,w,hg).unwrap();let tree=ask(h,json!({"method":"accessibilityTree"}));
    let idx=tree["nodes"].as_array().unwrap().iter().position(|n|n["actionable"]==true&&n["action"]["method"]==method&&n["action"][field]==*value);
    // The accessible tree deliberately exposes labels, not arbitrary RPC payloads.
    let idx=idx.or_else(||tree["nodes"].as_array().unwrap().iter().position(|n|n["actionable"]==true&&n["label"]==*value))
        .unwrap_or_else(||panic!("missing {method} {value}: {tree}"));
    ask(h,json!({"method":"accessibilityAction","frame":tree["frame"],"index":idx}))
}
fn text(id:String,title:String,value:String)->Value{json!({"id":id,"type":"text","title":title,"text":value})}
#[test]
fn large_workspace_navigation_pagination_and_scroll_are_reachable(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Atlas.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Atlas"},"edit":true})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let mut sections=(0..35).map(|i|json!({"id":format!("s{i}"),"title":format!("Section {i}"),"layout":text(format!("n{i}"),format!("Heading {i}"),"Independent content".into())})).collect::<Vec<_>>();
    let groups=(0..3).map(|g|json!({"id":format!("group{g}"),"type":"column","children":(0..32).map(|i|json!({"id":format!("item{g}_{i}"),"type":"text","title":format!("Item {g} {i}"),"minHeight":900,"text":"Independent record"})).collect::<Vec<_>>()})).collect::<Vec<_>>();
    sections[34]["layout"]=json!({"id":"root","type":"column","children":[
        {"id":"long","type":"text","title":"Long note","text":(0..80).map(|i|format!("Evidence {i:03}")).collect::<Vec<_>>().join("\n"),"minHeight":210},
        {"id":"timeline","type":"timeline","title":"Survey sequence","duration":100,"stages":(0..30).map(|i|json!({"title":format!("Stage {i}"),"tick":i})).collect::<Vec<_>>()},
        {"id":"groups","type":"column","children":groups}
    ]});
    let state=ask(h,json!({"method":"author","expected":start["revision"],"home":"atlas","objects":[{"id":"atlas","type":"core:representation","authority":"editable","refs":[],"value":{"kind":"workspace","version":1,"title":"Field atlas","navigation":"sidebar","sections":sections}}]}));
    for _ in 0..5{action(h,390,844,"workspaceSection","section",&json!("Next sections"));}
    assert_eq!(ask(h,json!({"method":"workspaceDescribe"}))["section"],30);
    action(h,390,844,"workspaceSection","section",&json!("Section 34"));
    host::close(h);
    let cancel=AtomicBool::new(false);let mut s=Session::open(&path,&[],true,false).unwrap();s.reading=true;s.reading_home().unwrap();
    s.request(&json!({"method":"workspaceSection","expected":s.revision,"section":34}),&cancel).unwrap();
    let mut offset=0;let mut observed=Vec::new();
    let f=loop{
        let f=scene::render(&s,390,844,&cancel).unwrap();assert!(f.diagnostic.is_none(),"{:?}",f.diagnostic);
        let visible=f.semantics.iter().find(|n|n.role=="text"&&n.label.starts_with("Evidence ")).unwrap_or_else(||panic!("missing authored lines at offset {offset}: {:?}",f.semantics.iter().map(|n|&n.label).collect::<Vec<_>>()));
        observed.extend(visible.label.lines().map(str::to_owned));
        let next=f.hits.iter().find(|h|h.action["method"]=="workspacePage"&&h.action["node"]=="long"&&h.action["offset"].as_u64().unwrap()>offset).map(|h|h.action.clone());
        let Some(next)=next else{break f;};
        offset=next["offset"].as_u64().unwrap();assert!(offset<80);
        s.request(&next,&cancel).unwrap();
    };
    assert_eq!(observed,(0..80).map(|i|format!("Evidence {i:03}")).collect::<Vec<_>>());
    let next=f.hits.iter().find(|h|h.action["method"]=="workspacePage"&&h.action["node"]=="timeline").unwrap().action.clone();
    s.request(&next,&cancel).unwrap();
    let f=scene::render(&s,390,844,&cancel).unwrap();
    assert!(f.hits.iter().any(|h|h.action["method"]=="workspaceSeek"&&h.action["tick"].as_u64().unwrap()>=3));
    let pan=f.hits.iter().find(|h|h.action["method"]=="workspacePan").unwrap();
    let max=pan.action["max"].as_u64().unwrap();assert!(max>65_536);
    s.request(&json!({"method":"workspaceScroll","expected":s.revision,"offset":max.saturating_sub(360)}),&cancel).unwrap();
    let last=scene::render(&s,390,844,&cancel).unwrap();
    assert!(last.diagnostic.is_none(),"{:?}",last.diagnostic);
    assert!(last.semantics.iter().any(|n|n.label=="Item 2 31"));
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),state["revision"].as_str().unwrap());
    if let Some(d)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let d=std::path::PathBuf::from(d);std::fs::create_dir_all(&d).unwrap();
        f.pixels.save_png(d.join("11-large-atlas-phone.png")).unwrap();last.pixels.save_png(d.join("11-large-atlas-bottom.png")).unwrap();
        std::fs::copy(&path,d.join("Atlas.asterion")).unwrap();
    }
}
