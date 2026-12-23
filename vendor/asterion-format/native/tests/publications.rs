//! Real package creation, native render, hit regions, semantic edits, and evidence.
use asterion_store::{host,scene,session::Session,Package};
use serde_json::{json,Value};
use std::{path::{Path,PathBuf},sync::atomic::AtomicBool};
use tiny_skia::{Color,Paint,PathBuilder,Pixmap,Rect,Transform,FillRule};
fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap()}
fn rev(v:&Value)->&str{v["revision"].as_str().unwrap()}
fn author(h:u64,objects:Vec<Value>,home:&str,resources:Value)->Value{
    let state=ask(h,json!({"method":"inspect"}));
    ask(h,json!({"method":"author","expected":rev(&state),"objects":objects,"home":home,"resources":resources}))
}
fn new_file(path:&Path,id:&str)->u64{
    host::open(path.to_str().unwrap(),&json!({"create":{"id":id},"edit":true})).unwrap()
}
fn obj(id:&str,ty:&str,value:Value,editable:bool)->Value{
    json!({"id":id,"type":ty,"refs":[],"authority":if editable{"editable"}else{"fixed"},"value":value})
}
fn publication(value:Value)->Value{obj("publication","core:representation",value,true)}
fn render(path:&Path,w:u32,h:u32,page:usize)->scene::Frame{
    let mut s=Session::open(path,&[],true,false).unwrap();
    s.reading=true;s.reading_home().unwrap();s.publication_page=page;
    scene::render(&s,w,h,&AtomicBool::new(false)).unwrap()
}
fn evidence(path:&Path,frame:&scene::Frame,name:&str){
    if let Some(dir)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let dir=PathBuf::from(dir);
        std::fs::create_dir_all(&dir).unwrap();
        frame.pixels.save_png(dir.join(format!("{name}.png"))).unwrap();
        std::fs::copy(path,dir.join(path.file_name().unwrap())).unwrap();
    }
}
fn hit(frame:&scene::Frame,method:&str)->[f32;2]{
    let h=frame.hits.iter().find(|h|h.action["method"]==method).unwrap_or_else(||panic!("missing {method}"));
    [h.rect[0]+h.rect[2]/2.,h.rect[1]+h.rect[3]/2.]
}
fn click(h:u64,point:[f32;2])->Value{
    ask(h,json!({"method":"pointer","x":point[0] as f64,"y":point[1] as f64}))
}
fn illustration(path:&Path){
    // A native, purpose-made schematic image, not a substitute for a full artbook.
    let mut pix=Pixmap::new(900,420).unwrap();
    pix.fill(Color::from_rgba8(17,43,48,255));
    let mut paint=Paint::default();
    // Paint the distant silhouette first, then the nearer, lower profiles.
    for (i,c) in [[197,211,172],[103,158,142],[55,108,104],[36,81,81]].iter().enumerate(){
        paint.set_color_rgba8(c[0],c[1],c[2],255);
        let y=148.+i as f32*64.;
        let mut path=PathBuilder::new();
        path.move_to(0.,420.);path.line_to(0.,y);
        path.cubic_to(220.,y-106.,360.,y+42.,550.,y-68.);
        path.cubic_to(700.,y-124.,800.,y-28.,900.,y-88.);
        path.line_to(900.,420.);path.close();
        pix.fill_path(&path.finish().unwrap(),&paint,FillRule::Winding,Transform::identity(),None);
    }
    paint.set_color_rgba8(248,226,173,255);
    let mut pathb=PathBuilder::new();pathb.push_circle(680.,70.,38.);
    pix.fill_path(&pathb.finish().unwrap(),&paint,FillRule::Winding,Transform::identity(),None);
    paint.set_color_rgba8(250,246,225,255);
    for i in 0..5{
        pix.fill_rect(Rect::from_xywh(76.+i as f32*150.,370.,1.,18.).unwrap(),&paint,Transform::identity(),None);
    }
    pix.save_png(path).unwrap();
}
#[test]
fn publications_are_native_and_context_edits_change_intelligence(){
    let dir=tempfile::tempdir().unwrap();
    let illustrated=dir.path().join("Landscape.asterion");
    let raster=dir.path().join("landscape.png");illustration(&raster);
    let h=new_file(&illustrated,"Landscape");
    author(h,vec![
        obj("figure","media:image",json!({"mime":"image/png","resource":"landscape"}),false),
        publication(json!({"kind":"publication","theme":"midnight","kicker":"VISUAL FIELD NOTES / 01",
            "title":"Contours of a coast","subtitle":"An illustrated study of layered forms and atmospheric depth.",
            "blocks":[{"kind":"image","source":"Landscape/figure","height":280},{"kind":"caption","text":"Figure 01. A computationally drawn coastal section."},
            {"kind":"paragraph","text":"Overlapping silhouettes establish a continuous spatial rhythm. The successive bands remain individually distinguishable while sharing a common directional flow."}]}))
    ],"publication",json!([{"name":"landscape","path":raster.to_str().unwrap()}]));
    let opened=ask(h,json!({"method":"viewState"}));assert_eq!(opened["reading"],true);
    eprintln!("render stage: illustrated desktop");
    let frame=render(&illustrated,960,760,0);
    assert!(frame.diagnostic.is_none());
    assert_eq!(frame.hits.iter().filter(|h|h.action["method"]=="select").count(),0);
    assert_eq!(host::frame(h,960,760).unwrap().len(),960*760*4);
    evidence(&illustrated,&frame,"01-illustrated-desktop");
    eprintln!("render stage: illustrated phone");
    let phone=render(&illustrated,390,844,0);evidence(&illustrated,&phone,"01-illustrated-phone");
    host::close(h);

    let science=dir.path().join("Dynamics.asterion");
    let h=new_file(&science,"Dynamics");
    let first=author(h,vec![
        obj("rate","core:data",json!(3),true),
        obj("samples","core:data",json!([0,2,7,9,15,12,16,24,29,25,33,37]),false),
        obj("measure","core:tool",json!({"version":1,"capability":"compute.core","title":"Calculate displacement","entry":"Dynamics/displacement"}),false),
        publication(json!({"kind":"publication","theme":"blueprint","kicker":"RESEARCH NOTE / KINEMATICS","title":"The rate of change",
            "subtitle":"A live numerical demonstration. Change the rate and evaluate the same equation.",
            "blocks":[{"kind":"formula","text":"d = v × t"},{"kind":"binding","source":"Dynamics/rate","label":"Rate of motion","editable":true},
                {"kind":"tool","source":"Dynamics/measure","label":"Calculate displacement at t = 5","inputs":{"t":5}},
                {"kind":"series","source":"Dynamics/samples"},{"kind":"caption","text":"Reference observations, independent of the editable demonstration."},{"kind":"formula","text":"Average rate","numerator":"Δd","denominator":"Δt"}]}))
    ],"publication",json!([]));
    let compiled=ask(h,json!({"method":"semanticModify","expected":rev(&first),"source":
        "asterion 2; package Dynamics intelligence; export fn displacement(t:int) -> int = t * read(Dynamics/rate);"}));
    eprintln!("render stage: scientific desktop");
    let before=render(&science,960,900,0);evidence(&science,&before,"02-scientific-before");
    eprintln!("render stage: scientific phone");
    let phone=render(&science,390,844,0);
    assert!(phone.diagnostic.is_none());
    assert!(phone.semantics.iter().any(|n|n.role=="chart"&&n.label.contains("12 samples")));
    evidence(&science,&phone,"02-scientific-phone");
    assert!(before.semantics.iter().any(|n|n.label.contains("Average rate:")));
    assert!(before.hits.iter().any(|h|h.action["method"]=="contextSelect"));
    assert!(before.hits.iter().any(|h|h.action["method"]=="publicationRun"));
    host::frame(h,960,900).unwrap();
    assert_eq!(click(h,hit(&before,"publicationRun"))["result"],15);
    host::frame(h,960,900).unwrap();
    let state=ask(h,json!({"method":"viewState"}));assert_eq!(state["presentationTitle"],"The rate of change");
    // Run results add text after the tool; the preceding edit hit stays unchanged.
    let selected=click(h,hit(&before,"contextSelect"));
    assert_eq!(selected["context"]["label"],"Rate of motion");
    assert_eq!(selected["context"]["value"],3);
    let preview=ask(h,json!({"method":"contextPreview","expected":rev(&compiled),"value":7}));
    assert_eq!(preview["committed"],false);
    assert_eq!(ask(h,json!({"method":"object","id":"rate"}))["value"],3);
    let revised=ask(h,json!({"method":"contextModify","expected":rev(&compiled),"value":7}));
    assert_eq!(revised["committed"],true);
    eprintln!("render stage: scientific revised desktop");
    let after=render(&science,960,900,0);evidence(&science,&after,"02-scientific-after");
    // No revision footer is rendered. The actual bound value changes body pixels.
    assert_ne!(before.pixels.data(),after.pixels.data());
    assert_eq!(ask(h,json!({"method":"run","entry":"Dynamics/displacement","inputs":{"t":5}}))["result"],35);
    host::frame(h,960,900).unwrap();
    assert_eq!(click(h,hit(&after,"publicationRun"))["result"],35);
    if let Some(dir)=std::env::var_os("ASTERION_PRESENTATION_EVIDENCE"){
        let mut current=Session::open(&science,&[],true,false).unwrap();
        current.reading=true;current.reading_home().unwrap();
        current.request(&json!({"method":"publicationRun","block":2,"expected":rev(&revised)}),&AtomicBool::new(false)).unwrap();
        let live=scene::render(&current,960,900,&AtomicBool::new(false)).unwrap();
        live.pixels.save_png(PathBuf::from(dir).join("02-scientific-live-result.png")).unwrap();
    }
    assert_eq!(ask(h,json!({"method":"object","id":"samples"}))["value"],json!([0,2,7,9,15,12,16,24,29,25,33,37]));
    let old=Package::open(&science).unwrap();
    assert_eq!(old.manifest(rev(&compiled)).unwrap()["objects"]["publication"],old.manifest(rev(&revised)).unwrap()["objects"]["publication"]);
    host::close(h);
    let reopened=host::open(science.to_str().unwrap(),&json!({"edit":true})).unwrap();
    assert_eq!(ask(reopened,json!({"method":"run","entry":"Dynamics/displacement","inputs":{"t":5}}))["result"],35);
    ask(reopened,json!({"method":"undo","expected":rev(&revised)}));
    assert_eq!(ask(reopened,json!({"method":"run","entry":"Dynamics/displacement","inputs":{"t":5}}))["result"],15);
    host::close(reopened);

    let records=dir.path().join("Observations.asterion");
    let h=new_file(&records,"Observations");
    author(h,vec![
        obj("data","core:data",json!([{"Station":"North","Depth":18,"Samples":31},{"Station":"East","Depth":24,"Samples":19},
            {"Station":"South","Depth":11,"Samples":27},{"Station":"West","Depth":35,"Samples":42}]),true),
        publication(json!({"kind":"publication","theme":"ivory","kicker":"FIELD CATALOGUE / SURVEY 04","title":"Station observations",
            "subtitle":"A structured collection of independent field records.","blocks":[{"kind":"heading","text":"Survey register"},
            {"kind":"table","source":"Observations/data","columns":["Station","Depth","Samples"]},{"kind":"caption","text":"Depth is recorded in metres. Counts are individual observations."},
            {"kind":"paragraph","text":"The table reads the authoritative records directly. It is not a separately maintained editorial copy."}]}))
    ],"publication",json!([]));
    eprintln!("render stage: knowledge desktop");
    let frame=render(&records,960,760,0);evidence(&records,&frame,"03-knowledge-register");
    assert!(frame.diagnostic.is_none());
    eprintln!("render stage: knowledge phone");
    evidence(&records,&render(&records,390,844,0),"03-knowledge-phone");host::close(h);
}

#[test]
fn record_publication_paginates_authoritative_rows_without_preview_truncation(){
    let dir=tempfile::tempdir().unwrap();
    let path=dir.path().join("Register.asterion");
    let h=new_file(&path,"Register");
    let rows=(0..60).map(|n|json!({"Number":n,"Reading":n*3})).collect::<Vec<_>>();
    author(h,vec![obj("data","core:data",json!(rows),false),
        publication(json!({"kind":"publication","title":"Complete register","blocks":[
            {"kind":"table","source":"Register/data","columns":["Number","Reading"]}
        ]}))],"publication",json!([]));
    host::close(h);
    let mut found=std::collections::BTreeSet::new();
    for page in 0..10{
        let f=render(&path,390,844,page);
        for n in &f.semantics{
            if let Some(rest)=n.label.strip_prefix("Number: "){
                if let Some((id,_))=rest.split_once(", "){found.insert(id.parse::<i32>().unwrap());}
            }
        }
        let next=f.hits.iter().any(|h|h.action["method"]=="publicationPage"&&h.action["page"]==page+1);
        if !next{break;}
    }
    assert_eq!(found,(0..60).collect::<std::collections::BTreeSet<_>>());
    let single=dir.path().join("Single.asterion");
    let h=new_file(&single,"Single");
    author(h,vec![publication(json!({"kind":"publication","title":"One page","blocks":[{"kind":"paragraph","text":"A short note."}]}))],"publication",json!([]));
    host::close(h);
    assert!(!render(&single,390,844,0).hits.iter().any(|h|h.action["method"]=="publicationPage"));
}
