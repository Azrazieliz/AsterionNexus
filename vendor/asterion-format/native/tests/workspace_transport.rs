//! One document combines a chart, a timeline and a real pinned media resource.
use asterion_store::{scene,session::Session,Package};
use serde_json::json;
use std::{path::PathBuf,sync::atomic::AtomicBool};
#[test]
fn mixed_workspace_media_and_clock_use_actual_pinned_resources(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("PhaseLab.astk");
    let source=Package::open(PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../samples/native/Phase.astk")).unwrap();
    let pin=source.head("main").unwrap();source.duplicate(&path,&pin).unwrap();
    let c=AtomicBool::new(false);let mut s=Session::open(&path,&[],true,false).unwrap();s.reading=true;s.reading_home().unwrap();
    let state=s.request(&json!({"method":"author","expected":s.revision,"home":"lab","objects":[
        {"id":"settings","type":"core:data","authority":"editable","refs":[],"value":{"frequency":220,"samples":[0,3,-4,7,0]}},
        {"id":"lab","type":"core:representation","authority":"editable","refs":[],"value":{"kind":"workspace","version":1,"title":"Signal inspection laboratory","navigation":"sidebar","sections":[
            {"id":"review","title":"Synchronized inspection","layout":{"id":"root","type":"column","children":[
                {"id":"pair","type":"row","children":[
                    {"id":"clip","type":"media","title":"Pinned phase recording","source":"SignalMedia/clip","minHeight":330},
                    {"id":"curve","type":"viewport","title":"Sample variation","projection":"series","source":"Phase/settings","path":"/value/samples","minHeight":330}
                ]},
                {"id":"clock","type":"timeline","title":"Experiment clock","duration":19,"stages":[{"title":"Initial","tick":0},{"title":"Midpoint","tick":10},{"title":"End","tick":19}]}
            ]}},
            {"id":"notes","title":"Evidence","layout":{"id":"note","type":"text","title":"Source authority","text":"Recording and indexed packet data remain independently pinned."}}
        ]}}
    ]}),&c).unwrap();
    let f=scene::render(&s,1200,820,&c).unwrap();assert!(f.diagnostic.is_none(),"{:?}",f.diagnostic);
    let scrub=f.hits.iter().find(|h|h.action["method"]=="workspaceScrub"&&h.action["node"]=="clip").unwrap();
    let [x,y,w,h]=scrub.rect;let q=scene::gesture(&f.hits,[x+w*0.1,y+h*0.5],[x+w*0.55,y+h*0.5]).unwrap();
    assert_eq!(q["method"],"workspaceSeek");assert_eq!(q["tick"],10);
    s.request(&q,&c).unwrap();assert_eq!(s.tick,10);assert!(!s.playing);
    let video=scene::render(&s,1200,820,&c).unwrap();assert!(video.diagnostic.is_none(),"{:?}",video.diagnostic);
    assert_ne!(f.pixels.data(),video.pixels.data());
    let pcm=s.audio(0,64).unwrap();assert_eq!(pcm["frames"],64);assert_eq!(pcm["sampleRate"],8000);
    s.request(&json!({"method":"workspaceToggle","node":"clip","expected":s.revision}),&c).unwrap();assert!(s.playing);
    s.request(&json!({"method":"workspaceSeek","node":"clock","tick":19,"expected":s.revision}),&c).unwrap();assert!(!s.playing);
    s.request(&json!({"method":"workspaceToggle","node":"clock","expected":s.revision}),&c).unwrap();assert!(s.playing);
    assert_eq!(s.clock_tick(20).unwrap(),0);assert!(s.audio(0,0).unwrap().is_null());
    s.request(&json!({"method":"workspaceSection","section":1,"expected":s.revision}),&c).unwrap();assert!(!s.playing);
    assert!(s.request(&json!({"method":"workspaceSeek","node":"clip","tick":1,"expected":s.revision}),&c).is_err());
    assert_eq!(s.revision,state["revision"]);assert_eq!(source.head("main").unwrap(),pin);
    // Portable instantiation keeps external media pinned while rebinding local data.
    let target=dir.path().join("PhaseTemplate.astk");
    let made=s.request(&json!({"method":"instantiateTemplate","expected":s.revision,"id":"PhaseTemplate","path":target}),&c).unwrap();
    let mut t=Session::open(&target,&[],false,false).unwrap();t.reading=true;t.reading_home().unwrap();
    let authored=t.package.object(made["revision"].as_str().unwrap(),"lab").unwrap();
    let pair=&authored["value"]["sections"][0]["layout"]["children"][0]["children"];
    assert_eq!(pair[0]["source"],"SignalMedia/clip");assert_eq!(pair[1]["source"],"PhaseTemplate/settings");
    t.request(&json!({"method":"workspaceSeek","node":"clip","tick":10,"expected":t.revision}),&c).unwrap();
    let reproduced=scene::render(&t,1200,820,&c).unwrap();assert!(reproduced.diagnostic.is_none(),"{:?}",reproduced.diagnostic);
    assert_eq!(t.audio(0,64).unwrap(),pcm);
    if let Some(d)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let d=PathBuf::from(d);std::fs::create_dir_all(&d).unwrap();
        video.pixels.save_png(d.join("12-signal-laboratory-desktop.png")).unwrap();std::fs::copy(&path,d.join("PhaseLab.astk")).unwrap();
    }
}
