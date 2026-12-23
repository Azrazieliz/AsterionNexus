#![recursion_limit = "512"]
use asterion_store::{host,scene,session::Session,Package};
use serde_json::{json,Value};
use std::{path::PathBuf,sync::atomic::AtomicBool};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn obj(id:&str,ty:&str,v:Value,editable:bool)->Value{json!({"id":id,"type":ty,"refs":[],"authority":if editable{"editable"}else{"fixed"},"value":v})}
fn click(h:u64,title:&str)->Value{
    host::frame(h,1200,820).unwrap();
    let tree=ask(h,json!({"method":"accessibilityTree"}));
    let index=tree["nodes"].as_array().unwrap().iter().position(|n|n["label"]==title&&n["actionable"]==true).unwrap_or_else(||panic!("{title}: {tree}"));
    ask(h,json!({"method":"accessibilityAction","frame":tree["frame"],"index":index}))
}
#[test]
fn authored_editors_graph_and_reviewed_computational_revision(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("KnowledgeLab.asterion");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"KnowledgeLab"},"edit":true})).unwrap();
    let start=ask(h,json!({"method":"inspect"}));
    let compiled=ask(h,json!({"method":"compileAdd","expected":rev(&start),"source":"asterion 2; package KnowledgeLab intelligence; export fn valid(a:int,b:int) -> bool = a < b;"}));
    let png=dir.path().join("illustration.png");
    let mut pix=tiny_skia::Pixmap::new(120,80).unwrap();pix.fill(tiny_skia::Color::from_rgba8(47,166,136,255));pix.save_png(&png).unwrap();
    let mut concept=obj("concept","core:data",json!({"title":"Composite structure"}),false);
    concept["refs"]=json!([{"target":"KnowledgeLab/material","relation":"contains","type":"core:data","label":"Material authority"}]);
    let mut material=obj("material","core:data",json!({"title":"Ceramic lattice"}),false);
    material["refs"]=json!([{"target":"KnowledgeLab/concept","relation":"belongs","type":"core:data","label":"Parent construction"}]);
    let state=ask(h,json!({"method":"author","expected":rev(&compiled),"home":"workspace","resources":[{"name":"illustration","path":png}],"objects":[
        obj("settings","core:data",json!({"low":2,"high":8}),true),
        obj("editor","core:editor",json!({"version":1,"title":"Edit operating range","fields":[
            {"name":"low","label":"Lower boundary","source":"KnowledgeLab/settings","path":"/value/low","kind":"integer","min":0,"max":20},
            {"name":"high","label":"Upper boundary","source":"KnowledgeLab/settings","path":"/value/high","kind":"integer","min":0,"max":20}],
            "postconditions":[{"entry":"KnowledgeLab/valid","inputs":{"a":3,"b":12},"equals":true}]}),false),
        obj("revision","core:revision",json!({"version":1,"title":"Adopt revised range","description":"Review and apply the alternative upper boundary.",
            "plan":{"changes":[{"target":"settings","path":"/value/high","before":12,"value":16}],
                "postconditions":[{"entry":"KnowledgeLab/valid","inputs":{"a":3,"b":16},"equals":true}]}}),false),
        concept,material,obj("illustration","media:image",json!({"mime":"image/png","resource":"illustration"}),false),
        obj("workspace","core:representation",json!({"kind":"workspace","version":1,"title":"Knowledge laboratory","sections":[
            {"id":"construction","title":"Construction","layout":{"id":"main","type":"row","children":[
                {"id":"left","type":"column","children":[
                    {"id":"settingsForm","type":"editor","title":"Range settings","source":"KnowledgeLab/editor"},
                    {"id":"high","type":"binding","title":"Upper boundary","source":"KnowledgeLab/settings","path":"/value/high"},
                    {"id":"revisionPanel","type":"revision","title":"Revisions","source":"KnowledgeLab/revision"}]},
                {"id":"right","type":"column","weight":2,"children":[
                    {"id":"illustrationPanel","type":"image","title":"Illustration","source":"KnowledgeLab/illustration","alt":"Actual imported illustration","minHeight":260},
                    {"id":"note","type":"text","title":"Observations","editable":true,"text":"First observation"}]}]}},
            {"id":"knowledge","title":"Knowledge","layout":{"id":"graph","type":"relations","title":"Explore construction knowledge","source":"KnowledgeLab/concept","minHeight":450}}
        ]}),true)
    ]}));
    let form=click(h,"Edit operating range");assert_eq!(form["editorPrompt"]["node"],"settingsForm");
    let applied=ask(h,json!({"method":"workspaceEditorApply","node":"settingsForm","expected":rev(&state),"values":{"low":3,"high":12}}));
    assert_eq!(ask(h,json!({"method":"object","id":"settings"}))["value"],json!({"low":3,"high":12}));
    let selected=click(h,"Edit text");assert_eq!(selected["context"]["prose"],true);
    let changed=ask(h,json!({"method":"contextModify","expected":rev(&applied),"value":"Second observation"}));
    let replace=ask(h,json!({"method":"contextCommand","expected":rev(&changed),"text":"replace \"Second\" with \"Verified\""}));
    assert_eq!(replace["modification"]["committed"],true);
    let previous=replace["modification"]["revision"].as_str().unwrap();
    let review=click(h,"Adopt revised range");
    assert_eq!(review["modification"]["committed"],false);
    let preview=review["modification"]["preview"].clone();
    assert!(host::request(h,&json!({"method":"workspaceRevisionApply","node":"revisionPanel","expected":previous,"preview":"incorrect"})).is_err());
    let committed=click(h,"Apply reviewed revision");
    assert_eq!(committed["modification"]["committed"],true);
    assert_eq!(ask(h,json!({"method":"object","id":"settings"}))["value"]["high"],16);
    click(h,"Knowledge");
    click(h,"Ceramic lattice");
    assert_eq!(ask(h,json!({"method":"workspaceDescribe"}))["relationTrails"]["graph"].as_array().unwrap().len(),2);
    click(h,"Composite structure");
    assert_eq!(ask(h,json!({"method":"workspaceDescribe"}))["relationTrails"]["graph"].as_array().unwrap().len(),1);
    click(h,"Construction");host::frame(h,390,844).unwrap();
    host::close(h);
    let mut s=Session::open(&path,&[],true,false).unwrap();s.reading=true;s.reading_home().unwrap();
    let c=AtomicBool::new(false);
    if let Some(d)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let d=PathBuf::from(d);std::fs::create_dir_all(&d).unwrap();
        for (i,name) in [(0,"construction"),(1,"knowledge")]{
            s.request(&json!({"method":"workspaceSection","expected":s.revision,"section":i}),&c).unwrap();
            let f=scene::render(&s,1200,820,&c).unwrap();assert!(f.diagnostic.is_none(),"{:?}",f.diagnostic);
            f.pixels.save_png(d.join(format!("10-knowledge-workspace-{name}.png"))).unwrap();
        }
        std::fs::copy(&path,d.join("KnowledgeLab.asterion")).unwrap();
    }
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),s.revision);
}
