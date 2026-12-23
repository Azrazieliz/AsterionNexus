#![cfg(feature="desktop")]
use asterion_store::{scene,scene::desktop_author::DraftEditor,session::Session,Package};
use serde_json::json;
use std::sync::atomic::AtomicBool;
#[test]
fn desktop_structural_draft_preview_commit_and_conflict(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Studio.asterion");
    let start=Package::create_blank(&path,"Studio","intelligence").unwrap();
    let c=AtomicBool::new(false);let mut s=Session::open(&path,&[],true,false).unwrap();
    s.reading=true;s.reading_home().unwrap();
    let mut draft=DraftEditor::open(&s,true).unwrap();
    let mut frame=scene::render(&s,920,560,&c).unwrap();
    draft.render(&mut s,&mut frame,&c).unwrap();
    assert!(frame.semantics.iter().any(|n|n.label=="Add section"&&n.action.is_some()));
    draft.action(&json!({"method":"draftWorkspace"})).unwrap().unwrap();
    draft.apply_fields(&json!({"expected":start,"values":{"title":"Authored laboratory","navigation":"sidebar","home":false}})).unwrap();
    draft.action(&json!({"method":"draftPalette"})).unwrap();
    draft.action(&json!({"method":"draftAdd","kind":"timeline"})).unwrap();
    draft.action(&json!({"method":"draftAdvanced"})).unwrap().unwrap();
    draft.apply_fields(&json!({"expected":start,"values":{"properties":"{\"title\":\"Survey\",\"duration\":100,\"stages\":[{\"title\":\"Start\",\"tick\":0},{\"title\":\"End\",\"tick\":100}]}"}})).unwrap();
    draft.action(&json!({"method":"draftParent"})).unwrap();
    draft.action(&json!({"method":"draftSectionAdd"})).unwrap();
    draft.action(&json!({"method":"draftSection"})).unwrap().unwrap();
    draft.apply_fields(&json!({"expected":start,"values":{"title":"Evidence"}})).unwrap();
    draft.action(&json!({"method":"draftPreview"})).unwrap();
    draft.render(&mut s,&mut frame,&c).unwrap();
    assert!(frame.semantics.iter().any(|n|n.label=="Evidence"));
    assert_eq!(frame.hits.len(),1);assert_eq!(s.revision,start);
    assert_eq!(Package::open(&path).unwrap().head("main").unwrap(),start);
    draft.action(&json!({"method":"draftBack"})).unwrap();
    let rev=draft.commit(&mut s,&c).unwrap();
    assert_ne!(rev,start);assert!(s.manifest["metadata"].get("studio").is_none());
    let saved=s.package.object(&rev,"Workspace1").unwrap();
    assert_eq!(saved["value"]["sections"].as_array().unwrap().len(),2);
    assert_eq!(saved["value"]["sections"][0]["layout"]["children"][1]["type"],"timeline");
    assert!(draft.commit(&mut s,&c).is_err());
    let mut edit=DraftEditor::open(&s,false).unwrap();
    edit.action(&json!({"method":"draftWorkspace"})).unwrap().unwrap();
    edit.apply_fields(&json!({"expected":rev,"values":{"title":"Revised laboratory","navigation":"tabs","home":true}})).unwrap();
    let next=edit.commit(&mut s,&c).unwrap();assert_ne!(next,rev);
    assert_eq!(s.manifest["metadata"]["studio"]["home"],"Studio/Workspace1");
    assert_eq!(s.package.object(&rev,"Workspace1").unwrap()["value"]["title"],"Authored laboratory");
    assert_eq!(s.package.object(&next,"Workspace1").unwrap()["value"]["title"],"Revised laboratory");
}
