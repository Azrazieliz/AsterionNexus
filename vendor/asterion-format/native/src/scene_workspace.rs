//! Document-authored native workspace. Layout, named operations and all bindings
//! are data. A host installs this runtime once; it is not specialized per document.
use super::*;
use crate::{canonical,executor::Environment,persistence::ident};
use std::{collections::BTreeSet,sync::atomic::Ordering};

const BASE:Rgb=[16,22,30];
const PANEL:Rgb=[25,33,43];
const EDGE:Rgb=[50,62,76];
const TEXT:Rgb=[230,234,240];
const QUIET:Rgb=[151,163,181];
const ACCENT:Rgb=[117,208,190];
const GAP:f32=10.;
const MAX_SECTIONS:usize=128;
const MAX_CHILDREN:usize=64;
const MAX_NODES:usize=2048;
const MAX_DEPTH:usize=24;
const MAX_SCROLL:u32=4_194_304;
const MAX_STAGES:usize=256;
fn check(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn label<'a>(v:&'a Value,k:&str)->Result<&'a str>{
    string(v,k).and_then(|s|if s.trim().is_empty()||s.len()>300{Err("E_LIMIT: workspace label".into())}else{Ok(s)})
}
fn addr<'a>(v:&'a Value,k:&str)->Result<&'a str>{
    let s=string(v,k)?;
    if !s.split_once('/').is_some_and(|(a,b)|ident(a)&&ident(b)){return Err("E_SCOPE: workspace address".into());}
    Ok(s)
}
fn binding(v:&Value)->Result<()>{
    addr(v,"source")?;
    if let Some(path)=v.get("path"){
        if !path.as_str().is_some_and(|p|p.len()<=1024&&(p=="/value"||p.starts_with("/value/"))){return Err("E_SCOPE: workspace value path".into());}
    }
    Ok(())
}
fn arguments(v:&Value)->Result<()>{
    if v.get("inputs").is_some_and(|v|!v.is_object()){return Err("E_TYPE: workspace inputs".into());}
    if let Some(b)=v.get("bindings"){
        for (k,v) in b.as_object().filter(|x|x.len()<=64).ok_or("E_LIMIT: workspace bindings")?{
            if !ident(k){return Err("E_TYPE: parameter".into());}binding(v)?;
        }
    }
    if v.get("clock").is_some_and(|x|!x.as_str().is_some_and(ident)){return Err("E_TYPE: clock parameter".into());}
    Ok(())
}
fn validate_node(n:&Value,ids:&mut BTreeSet<String>,count:&mut usize,depth:usize)->Result<()>{
    *count+=1;
    if *count>MAX_NODES||depth>MAX_DEPTH{return Err("E_LIMIT: workspace tree".into());}
    let id=string(n,"id")?;
    if !ident(id)||!ids.insert(id.to_owned()){return Err("E_TYPE: duplicate workspace node".into());}
    if n.get("weight").is_some_and(|v|!v.as_u64().is_some_and(|a|(1..=16).contains(&a)))||
        n.get("minHeight").is_some_and(|v|!v.as_u64().is_some_and(|a|(42..=1000).contains(&a))){
        return Err("E_RANGE: workspace geometry".into());
    }
    let kind=string(n,"type")?;
    // The validator, renderer and action resolver must traverse exactly the
    // same authored tree. A leaf must never smuggle in unvalidated controls.
    if !matches!(kind,"row"|"column")&&n.get("children").is_some(){
        return Err("E_TYPE: workspace leaf cannot contain children".into());
    }
    match kind{
        "row"|"column"=>{
            for child in n["children"].as_array().filter(|a|(1..=MAX_CHILDREN).contains(&a.len())).ok_or("E_LIMIT: workspace children")?{
                validate_node(child,ids,count,depth+1)?;
            }
        }
        "text"=>{label(n,"title")?;if !n["text"].as_str().is_some_and(|v|v.len()<=16384){return Err("E_LIMIT: workspace text".into());}}
        "binding"=>{
            label(n,"title")?;binding(n)?;
            if let Some(r)=n.get("range"){
                let lo=r["min"].as_i64().ok_or("E_TYPE: range")?;
                let hi=r["max"].as_i64().ok_or("E_TYPE: range")?;
                let step=r.get("step").map_or(Some(1),Value::as_i64).ok_or("E_TYPE: step")?;
                if lo>hi||step<1||lo.unsigned_abs()>9_007_199_254_740_991||hi.unsigned_abs()>9_007_199_254_740_991{return Err("E_RANGE: workspace binding".into());}
            }
        }
        "tool"=>{label(n,"title")?;addr(n,"source")?;arguments(n)?;if let Some(out)=n.get("output"){binding(out)?;}}
        "viewport"=>{
            label(n,"title")?;
            if !matches!(n["projection"].as_str(),Some("mesh"|"gltf"|"series"|"text"|"records")){return Err("E_CAPABILITY: workspace projection".into());}
            if n["projection"]=="gltf"{
                addr(n,"source")?;
                if n["live"]==true||n.get("from").is_some()||n.get("path").is_some(){return Err("E_TYPE: glTF viewport needs an asset descriptor source".into());}
            }
            else if n["live"]==true{addr(n,"source")?;arguments(n)?;}
            else if n.get("source").is_some(){binding(n)?;}
            else if !n["from"].as_str().is_some_and(ident){return Err("E_TYPE: workspace result source".into());}
        }
        "relations"|"editor"|"revision"|"image"|"media"=>{
            label(n,"title")?;addr(n,"source")?;
            if kind=="image"{
                if let Some(ratio)=n.get("aspectRatio"){
                    if !ratio.as_array().is_some_and(|a|a.len()==2&&a.iter().all(|v|v.as_u64().is_some_and(|x|(1..=65536).contains(&x)))){
                        return Err("E_RANGE: image aspect ratio".into());
                    }
                }
                if n.get("maxHeight").is_some_and(|v|!v.as_u64().is_some_and(|h|(84..=1000).contains(&h)&&h>=n["minHeight"].as_u64().unwrap_or(84))){
                    return Err("E_RANGE: image maximum height".into());
                }
            }
        }
        "timeline"=>{
            label(n,"title")?;let end=n["duration"].as_u64().filter(|v|(1..=1_000_000).contains(v)).ok_or("E_LIMIT: timeline")?;
            for stage in n["stages"].as_array().filter(|a|(1..=MAX_STAGES).contains(&a.len())).ok_or("E_LIMIT: timeline stages")?{
                label(stage,"title")?;
                if !stage["tick"].as_u64().is_some_and(|t|t<=end){return Err("E_RANGE: timeline stage".into());}
            }
        }
        _=>return Err("E_CAPABILITY: workspace node".into()),
    }
    Ok(())
}
pub(crate) fn validate(v:&Value)->Result<()>{
    if v["version"]!=1{return Err("E_COMPATIBILITY: workspace version".into());}
    label(v,"title")?;
    if v.get("navigation").is_some_and(|v|!matches!(v.as_str(),Some("tabs"|"sidebar"))){return Err("E_CAPABILITY: workspace navigation".into());}
    let mut ids=BTreeSet::new();let mut count=0;
    for s in v["sections"].as_array().filter(|a|(1..=MAX_SECTIONS).contains(&a.len())).ok_or("E_LIMIT: workspace sections")?{
        let id=string(s,"id")?;
        if !ident(id)||!ids.insert(id.to_owned()){return Err("E_TYPE: workspace section identity".into());}
        label(s,"title")?;validate_node(&s["layout"],&mut ids,&mut count,0)?;
    }
    Ok(())
}
// Validate supported authored profiles without imposing presentation semantics on storage.
pub(crate) fn validate_authored(o:&Value)->Result<()> {
    if o["type"]=="core:representation"&&o["value"]["kind"]=="workspace"&&o["value"]["version"]==1 {
        validate(&o["value"])?;
    }
    Ok(())
}
pub(crate) fn current(s:&Session)->Result<Option<Value>>{
    if s.selected.is_empty(){return Ok(None);}
    let o=s.package.object(&s.revision,&s.selected)?;
    if o["type"]=="core:representation"&&o["value"]["kind"]=="workspace"{validate(&o["value"])?;Ok(Some(o["value"].clone()))}else{Ok(None)}
}
fn sections(v:&Value)->Result<&Vec<Value>>{v["sections"].as_array().ok_or_else(||"E_TYPE: sections".into())}
fn active<'a>(s:&Session,v:&'a Value)->Result<&'a Value>{sections(v)?.get(s.workspace_section).ok_or_else(||"E_SCOPE: section".into())}
fn nodes<'a>(n:&'a Value,all:&mut Vec<&'a Value>){
    all.push(n);
    if matches!(n["type"].as_str(),Some("row"|"column")){
        if let Some(children)=n["children"].as_array(){for c in children{nodes(c,all);}}
    }
}
fn node<'a>(s:&Session,v:&'a Value,id:&str)->Result<&'a Value>{
    let mut all=vec![];nodes(&active(s,v)?["layout"],&mut all);
    all.into_iter().find(|n|n["id"]==id).ok_or_else(||"E_SCOPE: inactive workspace control".into())
}
fn read(env:&Environment,n:&Value)->Result<(Value,Value)>{
    let o=env.resolve(env.root_id(),addr(n,"source")?)?;
    let path=n["path"].as_str().unwrap_or("/value");
    let val=o.pointer(path).ok_or("E_DEFINITION: workspace value")?.clone();
    Ok((o,val))
}
fn text(v:&Value)->Result<String>{match v{Value::String(s)=>Ok(s.clone()),Value::Number(_)|Value::Bool(_)=>Ok(v.to_string()),_=>Err("E_TYPE: scalar".into())}}
fn writable(s:&Session)->bool{s.writable&&s.root==s.revision&&s.branch=="main"}
fn edit_info(s:&Session,n:&Value)->Result<Value>{
    s.require_root_write()?;
    if !writable(s)||n["editable"]!=true||n["type"]!="binding"{return Err("E_AUTHORITY: workspace edit".into());}
    let (owner,id)=addr(n,"source")?.split_once('/').ok_or("E_SCOPE")?;
    let (o,v)=read(&s.env()?,n)?;
    if owner!=s.manifest["id"]||o["authority"]!="editable"||o["type"]=="core:operator"{return Err("E_AUTHORITY: independent or protected object".into());}
    text(&v)?;
    Ok(json!({"workspace":true,"node":n["id"],"target":id,"path":n["path"].as_str().unwrap_or("/value"),"value":v,"label":n["title"],"revision":s.revision}))
}
fn validate_value(n:&Value,old:&Value,next:&Value)->Result<()>{
    if std::mem::discriminant(old)!=std::mem::discriminant(next){return Err("E_TYPE: binding value kind".into());}
    if let Some(r)=n.get("range"){
        let val=next.as_i64().ok_or("E_TYPE: integer value")?;
        if val<r["min"].as_i64().ok_or("E_TYPE")?||val>r["max"].as_i64().ok_or("E_TYPE")?{return Err("E_RANGE: workspace value".into());}
    }
    if next.as_str().is_some_and(|s|s.len()>16384){return Err("E_LIMIT: text value".into());}
    Ok(())
}
fn restore(s:&mut Session,id:&str,section:usize,scroll:u32,tick:u32)->Result<()>{
    if s.manifest["objects"].get(id).is_none(){s.home()?;return Ok(());}
    s.select(id)?;
    if let Some(v)=current(s)?{s.workspace_section=section.min(sections(&v)?.len()-1);s.workspace_scroll=scroll;s.tick=tick;}
    Ok(())
}
fn modify(s:&mut Session,mut plan:Value,c:&AtomicBool)->Result<Value>{
    let (id,section,scroll,tick,active,playing)=(s.selected.clone(),s.workspace_section,s.workspace_scroll,s.tick,s.active,s.playing);
    let live=s.workspace_live.clone();let trails=s.workspace_trails.clone();let pages=s.workspace_pages.clone();let transport=s.workspace_transport.clone();
    let source_changed=plan.get("source").is_some();
    plan["expected"]=json!(s.revision);
    let r=crate::semantic::modify(s,&plan,c)?;
    if r["committed"]==true{
        restore(s,&id,section,scroll,tick)?;
        // A user grant must not survive replacement of its authored control.
        let data_only=!source_changed
            &&r["referenceUpdates"].as_array().is_some_and(|v|v.is_empty())
            &&r["changes"].as_array().is_some_and(|v|v.iter().all(|change|
                change["before"]["type"]=="core:data"
                    &&change["after"]["type"]=="core:data"
                    &&change["before"]["refs"]==change["after"]["refs"]));
        if data_only{
            s.active=active;s.playing=playing;s.workspace_live=live;s.workspace_transport=transport;
            s.workspace_trails=trails;s.workspace_pages=pages;
        }
    }
    Ok(r)
}
fn set_value(s:&mut Session,n:&Value,next:Value,q:&Value,c:&AtomicBool)->Result<Value>{
    let info=edit_info(s,n)?;
    validate_value(n,&info["value"],&next)?;
    if info["value"]==next{return Ok(json!({"committed":false,"unchanged":true,"revision":s.revision}));}
    let mut plan=json!({"method":if q["method"]=="contextPreview"||q["previewOnly"]==true{"semanticPreview"}else{"semanticModify"},
        "changes":[{"target":info["target"],"path":info["path"],"before":info["value"],"value":next}],
        "postconditions":n.get("postconditions").cloned().unwrap_or(json!([]))});
    if let Some(p)=q.get("preview"){plan["preview"]=p.clone();}
    modify(s,plan,c)
}
fn media_source(s:&Session,n:&Value)->Result<(String,Value)>{
    if n["type"]!="media"{return Err("E_SCOPE: media component".into());}
    let source=addr(n,"source")?;let owner=source.split_once('/').ok_or("E_SCOPE")?.0.to_owned();
    let env=s.env()?;let obj=env.resolve(env.root_id(),source)?;
    if !matches!(obj["type"].as_str(),Some("media:clip"|"audio:signal")){return Err("E_CAPABILITY: workspace media source".into());}
    Ok((owner,obj))
}
fn media_pcm(s:&Session,n:&Value,start:u32,frames:u32)->Result<Value>{
    let(owner,obj)=media_source(s,n)?;let d=&obj["value"];
    let resource=if obj["type"]=="audio:signal"{string(d,"resource")?}else{
        if d["audio"].is_null(){return Ok(Value::Null);}
        if d["audio"]["codec"]!="pcm16-wav"{return Err("E_CAPABILITY: audio track".into());}
        string(&d["audio"],"resource")?
    };
    let env=s.env()?;let(p,rev,_)=env.snapshot(&owner)?;crate::media::pcm(p,rev,resource,start,frames)
}
fn transport_end(s:&Session,n:&Value)->Result<u64>{
    let end=match n["type"].as_str(){
        Some("timeline")=>n["duration"].as_u64().ok_or("E_TYPE: duration")?,
        Some("media")=>{
            let(_,o)=media_source(s,n)?;
            if o["type"]=="media:clip"{o["value"]["durationMs"].as_u64().filter(|x|*x>0).ok_or("E_TYPE: duration")?.div_ceil(50).saturating_sub(1)}
            else{let d=media_pcm(s,n,0,0)?;let rate=d["sampleRate"].as_u64().filter(|x|*x>0).ok_or("E_MEDIA: sample rate")?;
                d["lengthFrames"].as_u64().ok_or("E_MEDIA: duration")?.saturating_mul(20).div_ceil(rate).saturating_sub(1)}
        }
        _=>return Err("E_SCOPE: transport component".into())
    };
    if end>=u64::from(u32::MAX){return Err("E_LIMIT: transport duration".into());}Ok(end)
}
pub(crate) fn audio(s:&Session,start:u32,frames:u32)->Result<Value>{
    let Some(id)=s.workspace_transport.as_deref()else{return Ok(Value::Null);};
    let Some(v)=current(s)?else{return Ok(Value::Null);};let n=node(s,&v,id)?;
    if n["type"]!="media"{return Ok(Value::Null);}media_pcm(s,n,start,frames)
}
pub(crate) fn clock_tick(s:&Session,next:u32)->Result<u32>{
    if !s.playing{return Ok(next);}
    let Some(id)=s.workspace_transport.as_deref()else{return Ok(next);};
    let Some(v)=current(s)?else{return Ok(next);};let n=node(s,&v,id)?;
    let end=transport_end(s,n)?;Ok((u64::from(next)%(end+1))as u32)
}
fn inputs(s:&Session,n:&Value)->Result<Value>{
    let mut args=n.get("inputs").cloned().unwrap_or(json!({}));let env=s.env()?;
    if let Some(b)=n["bindings"].as_object(){for(k,v)in b{args[k]=read(&env,v)?.1;}}
    if let Some(k)=n["clock"].as_str(){args[k]=json!(s.tick);}
    Ok(args)
}
fn run(s:&mut Session,n:&Value,c:&AtomicBool)->Result<Value>{
    if n["type"]!="tool"{return Err("E_TYPE: workspace tool".into());}
    let (owner,id)=addr(n,"source")?.split_once('/').ok_or("E_SCOPE")?;
    if owner!=s.manifest["id"]{return Err("E_SCOPE: tool must be locally declared".into());}
    let out=if let Some(b)=n.get("output"){
        s.require_root_write()?;
        let (p,k)=addr(b,"source")?.split_once('/').ok_or("E_SCOPE")?;
        let (o,value)=read(&s.env()?,b)?;
        if p!=s.manifest["id"]||o["authority"]!="editable"||o["type"]!="core:data"{return Err("E_AUTHORITY: tool destination".into());}
        Some((k.to_owned(),b["path"].as_str().unwrap_or("/value").to_owned(),value))
    }else{None};
    let args=inputs(s,n)?;
    let receipt=crate::compute::request(s,&json!({"method":"invokeTool","id":id,"inputs":args}),c)?;
    let result=receipt["computation"]["result"].clone();
    if canonical(&result)?.len()>2<<20{return Err("E_LIMIT: workspace result".into());}
    let mut revision=json!(s.revision);
    if let Some((id,path,before))=out{
        if before!=result{
            if std::mem::discriminant(&before)!=std::mem::discriminant(&result){return Err("E_TYPE: tool output kind".into());}
            let r=modify(s,json!({"method":"semanticModify","changes":[{"target":id,"path":path,"before":before,"value":result}],
                "postconditions":n.get("postconditions").cloned().unwrap_or(json!([]))}),c)?;
            revision=r["revision"].clone();
        }
    }
    s.workspace_results.insert(string(n,"id")?.to_owned(),result.clone());
    Ok(json!({"result":result,"revision":revision,"execution":receipt}))
}

fn relation_cursor(s:&Session,n:&Value)->Result<(Vec<String>,Value)>{
    let root=addr(n,"source")?;let env=s.env()?;
    let trail=s.workspace_trails.get(string(n,"id")?).cloned().unwrap_or_else(||vec![root.to_owned()]);
    if trail.first().map(String::as_str)!=Some(root)||trail.len()>16{return Err("E_SCOPE: relation trail".into());}
    let mut o=env.resolve(env.root_id(),root)?;
    for (i,next) in trail.iter().enumerate().skip(1){
        if !o["refs"].as_array().ok_or("E_TYPE: relations")?.iter().any(|r|r["target"]==*next){return Err("E_SCOPE: changed relationship".into());}
        let caller=trail[i-1].split_once('/').ok_or("E_SCOPE")?.0;
        o=env.resolve(caller,next)?;
    }
    Ok((trail,o))
}
fn relation_title(o:&Value)->&str{
    o["value"]["title"].as_str().or(o["title"].as_str()).or(o["value"]["name"].as_str()).unwrap_or("Related knowledge")
}
fn follow(s:&mut Session,n:&Value,q:&Value)->Result<Value>{
    if n["type"]!="relations"{return Err("E_SCOPE: relationship explorer".into());}
    let (mut trail,o)=relation_cursor(s,n)?;
    if q["method"]=="workspaceRelationBack"{
        if trail.len()<=1{return Err("E_RANGE: beginning of relation trail".into());}
        trail.pop();
    }else{
        let index=q["index"].as_u64().ok_or("E_TYPE: relationship index")? as usize;
        let edge=o["refs"].as_array().and_then(|a|a.get(index)).ok_or("E_SCOPE: relationship index")?;
        let target=string(edge,"target")?;
        let last=trail.last().ok_or("E_SCOPE")?;
        let env=s.env()?;env.resolve(last.split_once('/').ok_or("E_SCOPE")?.0,target)?;
        if let Some(i)=trail.iter().position(|v|v==target){trail.truncate(i+1);}
        else{if trail.len()>=16{return Err("E_LIMIT: relation depth".into());}trail.push(target.to_owned());}
    }
    let id=string(n,"id")?.to_owned();
    s.workspace_trails.insert(id.clone(),trail.clone());s.workspace_pages.insert(id,0);
    Ok(json!({"depth":trail.len(),"address":trail.last()}))
}
fn path_to_node(n:&Value,path:&str,id:&str)->Option<String>{
    if n["id"]==id{return Some(path.to_owned());}
    if matches!(n["type"].as_str(),Some("row"|"column")){
        for(i,child)in n["children"].as_array()?.iter().enumerate(){
            if let Some(p)=path_to_node(child,&format!("{path}/children/{i}"),id){return Some(p);}
        }
    }
    None
}
pub(super) fn prose_fields(v:&Value)->Vec<(String,String)>{
    fn gather(n:&Value,p:&str,out:&mut Vec<(String,String)>){
        if n["type"]=="text"&&n["text"].is_string(){out.push((format!("{p}/text"),"workspace text".into()));}
        if matches!(n["type"].as_str(),Some("row"|"column")){
            if let Some(children)=n["children"].as_array(){
                for(i,child)in children.iter().enumerate(){gather(child,&format!("{p}/children/{i}"),out);}
            }
        }
    }
    let mut result=vec![];
    if let Some(sections)=v["sections"].as_array(){
        for(i,section)in sections.iter().enumerate(){gather(&section["layout"],&format!("/value/sections/{i}/layout"),&mut result);}
    }
    result
}
fn text_context(s:&Session,v:&Value,n:&Value)->Result<Value>{
    s.require_root_write()?;
    let o=s.package.object(&s.revision,&s.selected)?;
    if !writable(s)||o["authority"]!="editable"||n["type"]!="text"||n["editable"]!=true{return Err("E_AUTHORITY: workspace text".into());}
    let path=path_to_node(&active(s,v)?["layout"],&format!("/value/sections/{}/layout",s.workspace_section),string(n,"id")?).ok_or("E_SCOPE: workspace text node")?;
    Ok(json!({"workspace":true,"textNode":true,"node":n["id"],"target":s.selected,"path":format!("{path}/text"),
        "value":n["text"],"label":n["title"],"revision":s.revision,"prose":true}))
}
fn editor_request(s:&mut Session,n:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    if !writable(s)||n["type"]!="editor"{return Err("E_AUTHORITY: workspace editor".into());}
    let mut descriptor=presentation::editor(s,&json!({"kind":"editor","source":n["source"]}))?;
    descriptor["node"]=n["id"].clone();
    if q["method"]=="workspaceEditorPrompt"{return Ok(json!({"editorPrompt":descriptor}));}
    let changes=presentation::editor_changes(&descriptor,&q["values"])?;
    if changes.is_empty(){return Ok(json!({"committed":false,"revision":s.revision,"unchanged":true}));}
    let mut plan=json!({"method":if q["method"]=="workspaceEditorPreview"{"semanticPreview"}else{"semanticModify"},
        "changes":changes,"postconditions":descriptor["postconditions"]});
    if let Some(p)=q.get("preview"){plan["preview"]=p.clone();}
    modify(s,plan,c)
}
fn revision_request(s:&mut Session,n:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    if !writable(s)||n["type"]!="revision"{return Err("E_AUTHORITY: workspace revision".into());}
    let (d,mut plan)=presentation::revision_action(s,&json!({"kind":"revision","source":n["source"]}))?;
    let reviewed=s.context["kind"]=="workspaceRevision"&&s.context["node"]==n["id"]&&s.context["revision"]==s.revision&&s.context["selected"]==s.selected;
    if q["method"]=="workspaceRevisionCancel"{
        if !reviewed{return Err("E_SCOPE: no current workspace revision".into());}
        s.context=Value::Null;return Ok(json!({"cancelled":true}));
    }
    let apply=q["method"]=="workspaceRevisionApply";
    if apply{
        if !reviewed||s.context["preview"]!=q["preview"]||!q["preview"].is_string(){return Err("E_CONFLICT: current reviewed preview required".into());}
        plan["preview"]=q["preview"].clone();
    }
    plan["method"]=json!(if apply{"semanticModify"}else{"semanticPreview"});
    let result=modify(s,plan,c)?;
    if !apply{
        s.context=json!({"kind":"workspaceRevision","node":n["id"],"selected":s.selected,"revision":s.revision,"preview":result["preview"],
            "changes":result["changes"].as_array().map_or(0,Vec::len),"affected":result["impact"]["recompute"].as_array().map_or(0,Vec::len),
            "checks":result["evaluations"].as_array().map_or(0,Vec::len)});
    }
    Ok(json!({"revisionAction":d,"modification":result}))
}

pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    let v=current(s)?.ok_or("E_SCOPE: no workspace")?;
    let method=string(q,"method")?;
    if method=="workspaceDescribe"{return Ok(json!({"workspace":v,"section":s.workspace_section,"scroll":s.workspace_scroll,"results":s.workspace_results,"relationTrails":s.workspace_trails,"pages":s.workspace_pages,"revision":s.revision}));}
    if !s.reading||q["expected"]!=s.revision{return Err("E_CONFLICT: stale workspace".into());}
    match method{
        "workspaceSection"=>{
            let at=q["section"].as_u64().filter(|i|*i<sections(&v).map_or(0,|s|s.len())as u64).ok_or("E_SCOPE: section")?;
            s.workspace_section=at as usize;s.workspace_scroll=0;s.context=Value::Null;s.playing=false;s.workspace_transport=None;
            Ok(json!({"section":at}))
        }
        "workspaceScroll"|"workspacePan"=>{
            s.workspace_scroll=q["offset"].as_u64().filter(|n|*n<=u64::from(MAX_SCROLL)).ok_or("E_RANGE: scroll")? as u32;
            Ok(json!({"scroll":s.workspace_scroll}))
        }
        "workspaceOrbit"=>{
            let n=node(s,&v,string(q,"node")?)?;
            if n["type"]!="viewport"||!matches!(n["projection"].as_str(),Some("mesh"|"gltf")){return Err("E_SCOPE: orbit".into());}
            let direction=q["direction"].as_i64().filter(|d|*d==1||*d== -1).ok_or("E_TYPE: orbit direction")?;
            s.yaw=(s.yaw+direction as f32*0.25).rem_euclid(std::f32::consts::TAU);
            Ok(json!({"rotated":true}))
        }
        "workspaceSeek"|"workspaceToggle"=>{
            let id=string(q,"node")?;let n=node(s,&v,id)?;let end=transport_end(s,n)?;
            if method=="workspaceSeek"{
                let tick=q["tick"].as_u64().filter(|t|*t<=end).ok_or("E_RANGE: tick")? as u32;
                // Seeking pauses the device queue before changing its position.
                s.playing=false;s.tick=tick;
            }else if s.workspace_transport.as_deref()==Some(id){s.playing=!s.playing;}
            else{
                // Switching sources first pauses an already running device queue.
                s.playing=!s.playing;s.tick=s.tick.min(end as u32);
            }
            s.workspace_transport=Some(id.to_owned());s.active=true;
            Ok(json!({"tick":s.tick,"playing":s.playing,"transport":id}))
        }
        "workspaceActivate"=>{
            let n=node(s,&v,string(q,"node")?)?;
            if n["type"]!="viewport"||n["live"]!=true{return Err("E_SCOPE: live viewport".into());}
            // Check execution once before activating. Live rendering never gains a Wasm grant.
            s.env()?.run_with(addr(n,"source")?,&inputs(s,n)?,0,false,c)?;
            s.workspace_live.insert(string(n,"id")?.to_owned());s.active=true;Ok(json!({"active":true}))
        }
        "workspaceFollow"|"workspaceRelationBack"=>{let n=node(s,&v,string(q,"node")?)?;follow(s,n,q)}
        "workspacePage"=>{
            let n=node(s,&v,string(q,"node")?)?;
            if !matches!(n["type"].as_str(),Some("relations"|"text"|"timeline"))&&!(n["type"]=="viewport"&&n["projection"]=="records"){return Err("E_SCOPE: pageable component".into());}
            let offset=q["offset"].as_u64().filter(|n|*n<=1_000_000).ok_or("E_LIMIT: component page")? as usize;
            s.workspace_pages.insert(string(n,"id")?.to_owned(),offset);Ok(json!({"offset":offset}))
        }
        "workspaceEditorPrompt"|"workspaceEditorApply"|"workspaceEditorPreview"=>{
            let n=node(s,&v,string(q,"node")?)?;editor_request(s,n,q,c)
        }
        "workspaceRevisionPreview"|"workspaceRevisionApply"|"workspaceRevisionCancel"=>{
            let n=node(s,&v,string(q,"node")?)?;revision_request(s,n,q,c)
        }
        "workspaceTextSelect"=>{
            let n=node(s,&v,string(q,"node")?)?;let info=text_context(s,&v,n)?;
            s.context=info.clone();Ok(json!({"context":info}))
        }
        "workspaceSelect"=>{
            let n=node(s,&v,string(q,"node")?)?;
            let context=edit_info(s,n)?;s.context=context.clone();
            Ok(json!({"context":context}))
        }
        "workspaceAdjust"=>{
            let n=node(s,&v,string(q,"node")?)?;
            let info=edit_info(s,n)?;
            let r=&n["range"];
            let d=q["direction"].as_i64().filter(|d|*d==1||*d== -1).ok_or("E_TYPE: step")?;
            let step=r.get("step").map_or(Some(1),Value::as_i64).ok_or("E_TYPE: step")?;
            let lo=r["min"].as_i64().ok_or("E_TYPE: min")?;let hi=r["max"].as_i64().ok_or("E_TYPE: max")?;
            let next=info["value"].as_i64().ok_or("E_TYPE: integer")?.saturating_add(d.saturating_mul(step)).clamp(lo,hi);
            set_value(s,n,json!(next),q,c)
        }
        "contextPreview"|"contextModify"=>{
            if s.context["revision"]!=s.revision{return Err("E_CONFLICT: selection".into());}
            let n=node(s,&v,string(&s.context,"node")?)?;
            if s.context["textNode"]==true{
                let info=text_context(s,&v,n)?;
                let value=q["value"].as_str().filter(|v|v.len()<=16384).ok_or("E_LIMIT: workspace text")?;
                if info["value"]==value{return Ok(json!({"committed":false,"unchanged":true,"revision":s.revision}));}
                let mut plan=json!({"method":if method=="contextPreview"{"semanticPreview"}else{"semanticModify"},
                    "changes":[{"target":info["target"],"path":info["path"],"before":info["value"],"value":value}]});
                if let Some(p)=q.get("preview"){plan["preview"]=p.clone();}
                modify(s,plan,c)
            }else{set_value(s,n,q.get("value").ok_or("E_TYPE: value")?.clone(),q,c)}
        }
        "workspaceRun"=>{let n=node(s,&v,string(q,"node")?)?;run(s,n,c)}
        "workspaceCommandPrompt"=>{
            s.require_root_write()?;
            Ok(json!({"commandPrompt":{"revision":s.revision,"hint":"Set a labelled value, increase or decrease it, replace quoted prose throughout the document, or use apply NAME to review a declared revision."}}))
        }
        "workspaceCommand"|"contextCommand"=>{
            s.require_root_write()?;
            let request=string(q,"text")?.trim();
            if request.len()>1024{return Err("E_LIMIT: modification request".into());}
            if let Some(rest)=request.strip_prefix("replace "){
                let (id,section,scroll,tick)=(s.selected.clone(),s.workspace_section,s.workspace_scroll,s.tick);
                let r=presentation::replace_prose(s,q,c,rest)?;
                if r["modification"]["committed"]==true{restore(s,&id,section,scroll,tick)?;}
                return Ok(r);
            }
            if let Some(title)=request.strip_prefix("apply "){
                let mut found=vec![];
                for (i,section) in sections(&v)?.iter().enumerate(){
                    let mut all=vec![];nodes(&section["layout"],&mut all);
                    for n in all{
                        if n["type"]!="revision"{continue;}
                        if let Ok((d,_))=presentation::revision_action(s,&json!({"kind":"revision","source":n["source"]})){
                            if d["title"].as_str().is_some_and(|t|t.eq_ignore_ascii_case(title.trim())){found.push((i,n));}
                        }
                    }
                }
                if found.len()!=1{return Err("E_AMBIGUOUS: revision label".into());}
                let (section,n)=found[0];if section!=s.workspace_section{s.playing=false;s.workspace_transport=None;}s.workspace_section=section;s.workspace_scroll=0;
                return revision_request(s,n,&json!({"method":"workspaceRevisionPreview","expected":s.revision}),c);
            }
            let (verb,rest)=request.split_once(' ').ok_or("E_SEMANTIC: use set, increase or decrease")?;
            let (label,value)=rest.rsplit_once(match verb{"set"=>" to ","increase"|"decrease"=>" by ",_=>return Err("E_SEMANTIC: unsupported request".into())}).ok_or("E_SEMANTIC: label and value required")?;
            let mut matching=vec![];
            for section in sections(&v)?{
                let mut all=vec![];nodes(&section["layout"],&mut all);
                for n in all{if n["type"]=="binding"&&n["title"].as_str().is_some_and(|x|x.eq_ignore_ascii_case(label.trim())){matching.push(n);}}
            }
            if matching.len()!=1{return Err("E_AMBIGUOUS: workspace label".into());}
            let n=matching[0];let info=edit_info(s,n)?;
            let next=if verb=="set"{match &info["value"]{Value::String(_)=>json!(value),Value::Bool(_)=>json!(value.parse::<bool>()?),Value::Number(_)=>json!(value.parse::<i64>()?),_=>return Err("E_TYPE: scalar".into())}}
                else{let d=value.parse::<i64>()?;if d<0{return Err("E_RANGE: magnitude".into());}
                    let old=info["value"].as_i64().ok_or("E_TYPE: integer")?;
                    json!(if verb=="increase"{old.checked_add(d)}else{old.checked_sub(d)}.ok_or("E_LIMIT")?)};
            set_value(s,n,next,q,c)
        }
        "workspaceUndo"|"workspaceRedo"=>{
            let (id,section,scroll,tick)=(s.selected.clone(),s.workspace_section,s.workspace_scroll,s.tick);
            let r=presentation::request(s,&json!({"method":if method=="workspaceUndo"{"readerUndo"}else{"readerRedo"},"expected":s.revision}),c)?;
            restore(s,&id,section,scroll,tick)?;Ok(r)
        }
        _=>Err("E_CAPABILITY: workspace request".into())
    }
}
fn horizontal(n:&Value,w:f32)->bool{
    if n["type"]!="row"||w<n["breakpoint"].as_u64().unwrap_or(620).clamp(260,1800)as f32{return false;}
    let Some(children)=n["children"].as_array()else{return false;};
    let span=w-GAP*children.len().saturating_sub(1)as f32;
    let total=children.iter().map(weight).sum::<f32>();
    // Stack instead of creating clipped or unreachable controls in narrow weighted columns.
    children.iter().all(|child|span*weight(child)/total>=150.)
}
fn weight(n:&Value)->f32{n["weight"].as_u64().unwrap_or(1)as f32}
fn stretch(n:&Value)->f32{
    if let Some(v)=n["weight"].as_u64(){return v as f32;}
    if matches!(n["type"].as_str(),Some("viewport"|"row"|"column"|"relations"|"text")){1.}else{0.}
}
fn preferred(n:&Value,w:f32)->f32{
    if let Some(children)=n["children"].as_array(){
        if horizontal(n,w){
            let span=(w-GAP*(children.len()-1)as f32).max(1.);let total=children.iter().map(weight).sum::<f32>();
            children.iter().map(|n|preferred(n,span*weight(n)/total)).fold(0.,f32::max)
        }else{children.iter().map(|n|preferred(n,w)).sum::<f32>()+GAP*(children.len()-1)as f32}
    }else{
        if n["type"]=="image"{
            if let Some(ratio)=n["aspectRatio"].as_array().filter(|a|a.len()==2){
                let width=ratio[0].as_u64().unwrap_or(1).max(1)as f32;let height=ratio[1].as_u64().unwrap_or(1).max(1)as f32;
                let minimum=n["minHeight"].as_u64().unwrap_or(84).max(84)as f32;
                let maximum=n["maxHeight"].as_u64().unwrap_or(900).max(minimum as u64)as f32;
                return ((w-24.).max(1.)*height/width+51.).clamp(minimum,maximum);
            }
        }
        let natural=match n["type"].as_str(){
            Some("viewport")=>if w<500.{280}else{400},Some("binding")=>88,Some("tool"|"editor")=>92,Some("timeline")=>186,Some("relations")=>320,Some("revision")=>220,Some("image")=>260,Some("media")=>360,
            Some("text") if n["editable"]==true=>144,_=>112};
        let minimum=match n["type"].as_str(){Some("timeline")=>186,Some("media")=>240,Some("text") if n["editable"]==true=>144,Some("text")=>112,_=>84};
        n["minHeight"].as_u64().unwrap_or(natural).max(minimum)as f32
    }
}
fn fitted(f:&mut Frame,r:[f32;4],title:&str,nominal:f32,min:f32,color:Rgb,center:bool){
    use typography::Face;
    if r[2]<5.||r[3]<5.{return;}
    let measured=typography::measured(title,nominal,Face::Sans).max(1.);
    let size=(nominal*(r[2]/measured).min(1.)).max(min).min(r[3]);
    let mut visible=title.to_owned();
    if typography::measured(title,size,Face::Sans)>r[2]{
        visible.clear();
        for ch in title.chars(){
            let candidate=format!("{visible}{ch}...");
            if typography::measured(&candidate,size,Face::Sans)>r[2]{break;}
            visible.push(ch);
        }
        visible.push_str("...");
    }
    let width=typography::measured(&visible,size,Face::Sans);
    let x=if center{r[0]+(r[2]-width).max(0.)/2.}else{r[0]};
    typography::draw(f,x,r[1]+(r[3]+size*0.70)/2.,size,&visible,color,(r[0]+r[2]-x).max(0.),Face::Sans);
}
fn button(f:&mut Frame,r:[f32;4],title:&str,action:Value,selected:bool){
    if r[2]<12.||r[3]<12.{return;}
    f.rect(r,if selected{[45,77,79]}else{[34,45,57]});
    // Draw the arithmetic symbols directly: font subsets need not contain them.
    let color=if selected{ACCENT}else{TEXT};
    if matches!(title,"-"|"+"){
        let x=r[0]+r[2]/2.;let y=r[1]+r[3]/2.;
        f.rect([x-5.,y-0.7,10.,1.4],color);
        if title=="+"{f.rect([x-0.7,y-5.,1.4,10.],color);}
    }else{
        fitted(f,[r[0]+6.,r[1]+2.,(r[2]-12.).max(1.),r[3]-4.],title,13.,10.,color,true);
    }
    f.semantic(r,"button",title,Some(action.clone()));f.hits.push(Hit{rect:r,action});
}
fn action(s:&Session,n:&Value,method:&str)->Value{json!({"method":method,"node":n["id"],"expected":s.revision})}
fn words(f:&mut Frame,x:f32,y:f32,w:f32,h:f32,t:&str,color:Rgb){
    use typography::Face;
    for(i,line)in typography::lines(t,14.,w,Face::Sans).into_iter().take((h/20.).max(0.)as usize).enumerate(){
        typography::draw(f,x,y+14.+i as f32*20.,14.,&line,color,w,Face::Sans);
    }
}
fn projection(s:&Session,f:&mut Frame,n:&Value,r:[f32;4],c:&AtomicBool)->Result<()>{
    if n["projection"]=="gltf"{
        let [x,y,w,h]=r;if w<24.||h<24.{return Ok(());}
        let inner=[x,y,w,(h-70.).max(1.)];
        crate::scene_asset::draw(s,f,addr(n,"source")?,inner,c)?;
        for(i,d)in [-1,1].into_iter().enumerate(){let mut a=action(s,n,"workspaceOrbit");a["direction"]=json!(d);
            let bw=((w-24.)/2.).min(108.).max(12.);
            button(f,[x+8.+i as f32*(bw+8.),y+h-35.,bw,30.],if d<0{"Rotate left"}else{"Rotate right"},a,false);}
        let selected=s.workspace_results.get("asset-selection").filter(|v|v["address"]==n["source"]);
        let caption=selected.and_then(|v|v["selection"]["semanticBindings"].as_array()).and_then(|b|b.first()).and_then(|b|b["label"].as_str())
            .or_else(||selected.and_then(|v|v["selection"]["name"].as_str())).unwrap_or("Select a surface to inspect its authored meaning.");
        fitted(f,[x+8.,y+h-65.,w-16.,25.],caption,13.,10.,QUIET,false);
        return Ok(());
    }
    let data=if n["live"]==true{
        if !s.workspace_live.contains(string(n,"id")?){
            button(f,[r[0]+8.,r[1]+8.,(r[2]-16.).min(220.),36.],"Activate live view",action(s,n,"workspaceActivate"),false);
            return Ok(());
        }
        s.env()?.run_with(addr(n,"source")?,&inputs(s,n)?,0,false,c)?["result"].clone()
    }else if n.get("source").is_some(){read(&s.env()?,n)?.1}
    else if let Some(v)=s.workspace_results.get(string(n,"from")?){v.clone()}
    else{words(f,r[0]+12.,r[1]+12.,r[2]-24.,r[3]-24.,"Run the associated operation to display its result.",QUIET);return Ok(());};
    let [x,y,w,h]=r;
    if w<24.||h<24.{return Ok(());}
    match string(n,"projection")?{
        "mesh"=>{
            if data["vertices"].as_array().is_some_and(|a|a.is_empty()){words(f,x+12.,y+12.,w-24.,h-24.,"No constructed surface yet.",QUIET);return Ok(());}
            let inner=[x,y,w,(h-42.).max(10.)];f.rect(inner,[40,48,61]);
            display_mesh(f,&data,inner,s.yaw)?;
            for(i,d)in [-1,1].into_iter().enumerate(){let mut a=action(s,n,"workspaceOrbit");a["direction"]=json!(d);
                let bw=((w-24.)/2.).min(108.).max(12.);
                button(f,[x+8.+i as f32*(bw+8.),y+h-35.,bw,30.],if d<0{"Rotate left"}else{"Rotate right"},a,false);}
            f.semantic(inner,"image",string(n,"title")?,None);
        }
        "series"=>{
            let a=data.as_array().filter(|a|(2..=65536).contains(&a.len())).ok_or("E_TYPE: series")?;
            let nums=a.iter().map(|v|v.as_i64().ok_or("E_TYPE: samples")).collect::<std::result::Result<Vec<_>,_>>()?;
            let lo=*nums.iter().min().ok_or("E_TYPE")? as f64;let hi=*nums.iter().max().ok_or("E_TYPE")? as f64;
            let plot=[x+10.,y+18.,(w-20.).max(1.),(h-34.).max(1.)];
            for i in 0..5{f.rect([plot[0],plot[1]+plot[3]*i as f32/4.,plot[2],1.],EDGE);}
            let pts=nums.iter().enumerate().map(|(i,v)|[plot[0]+plot[2]*i as f32/(nums.len()-1)as f32,plot[1]+plot[3]*(1.-((*v as f64-lo)/(hi-lo).max(1.))as f32)]).collect::<Vec<_>>();
            f.path(&pts,ACCENT,false);f.semantic(r,"chart",&format!("{} samples, minimum {lo}, maximum {hi}",nums.len()),None);
        }
        "text"=>{let t=text(&data)?;words(f,x+10.,y+8.,w-20.,h-16.,&t,TEXT);f.semantic(r,"text",&t,None);}
        "records"=>{
            let rows=data.as_array().ok_or("E_TYPE: records")?;
            let cols=n["columns"].as_array().filter(|a|(1..=6).contains(&a.len())).ok_or("E_TYPE: columns")?;
            let cw=w/cols.len()as f32;
            for(j,k)in cols.iter().enumerate(){f.text(x+j as f32*cw+5.,y+17.,12.,k.as_str().ok_or("E_TYPE")?,ACCENT,cw-10.);}
            let limit=((h-72.)/25.).max(1.)as usize;
            let offset=s.workspace_pages.get(string(n,"id")?).copied().unwrap_or(0).min(rows.len().saturating_sub(1));
            for(i,row)in rows.iter().skip(offset).take(limit).enumerate(){
                let yy=y+27.+i as f32*25.;let mut summary=vec![];
                for(j,k)in cols.iter().enumerate(){let k=k.as_str().ok_or("E_TYPE")?;let val=text(&row[k])?;
                    f.text(x+j as f32*cw+5.,yy+17.,13.,&val,TEXT,cw-10.);summary.push(format!("{k}: {val}"));}
                f.rect([x,yy+24.,w,1.],EDGE);f.semantic([x,yy,w,25.],"text",&summary.join(", "),None);
            }
            let end=(offset+limit).min(rows.len());
            page_controls(s,f,n,[x,y+h-30.,w,28.],offset,end,rows.len(),limit,"records");
        }
        _=>return Err("E_CAPABILITY: projection".into()),
    }
    Ok(())
}

fn page_controls(s:&Session,f:&mut Frame,n:&Value,r:[f32;4],start:usize,end:usize,total:usize,limit:usize,kind:&str){
    let [x,y,w,h]=r;
    let summary=format!("{}–{} of {total} {kind}",if total==0{0}else{start+1},end);
    fitted(f,[x+36.,y,(w-72.).max(1.),h],&summary,12.,10.,QUIET,true);
    f.semantic([x+36.,y,(w-72.).max(1.),h],"text",&summary,None);
    if start>0{let mut a=action(s,n,"workspacePage");a["offset"]=json!(start.saturating_sub(limit));button(f,[x,y,32.,h],"<",a,false);}
    if end<total{let mut a=action(s,n,"workspacePage");a["offset"]=json!(end);button(f,[x+w-32.,y,32.,h],">",a,false);}
}
fn relation_view(s:&Session,f:&mut Frame,n:&Value,w:f32,h:f32)->Result<()>{
    let (trail,o)=relation_cursor(s,n)?;
    let env=s.env()?;let owner=trail.last().ok_or("E_SCOPE")?.split_once('/').ok_or("E_SCOPE")?.0;
    let title=relation_title(&o);let back=trail.len()>1;
    let tw=if back{w-94.}else{w-24.};
    f.rect([12.,44.,w-24.,42.],[35,54,60]);
    fitted(f,[22.,47.,(tw-20.).max(10.),35.],title,16.,11.,ACCENT,false);
    f.semantic([12.,44.,tw,42.],"heading",title,None);
    if back{button(f,[w-76.,49.,58.,32.],"Back",action(s,n,"workspaceRelationBack"),false);}
    let refs=o["refs"].as_array().ok_or("E_TYPE: relations")?;
    let limit=((h-130.)/54.).floor().max(1.)as usize;
    let offset=s.workspace_pages.get(string(n,"id")?).copied().unwrap_or(0).min(refs.len().saturating_sub(1));
    for(i,edge)in refs.iter().skip(offset).take(limit).enumerate(){
        let yy=100.+i as f32*54.;let target=env.resolve(owner,string(edge,"target")?)?;
        let relation=edge["label"].as_str().unwrap_or("Related to");
        f.rect([19.,yy-10.,1.5,50.],ACCENT);f.rect([19.,yy+20.,15.,1.5],ACCENT);
        fitted(f,[36.,yy-3.,w-52.,16.],relation,11.,10.,QUIET,false);
        let mut a=action(s,n,"workspaceFollow");a["index"]=json!(offset+i);
        button(f,[36.,yy+15.,w-48.,32.],relation_title(&target),a,false);
    }
    if refs.is_empty(){words(f,20.,105.,w-40.,(h-135.).max(20.),"No further relationships.",QUIET);}
    page_controls(s,f,n,[12.,h-34.,w-24.,28.],offset,(offset+limit).min(refs.len()),refs.len(),limit,"relationships");
    Ok(())
}

fn scrub(s:&Session,f:&mut Frame,n:&Value,r:[f32;4],end:u64,tick:u64){
    let [x,y,w,h]=r;
    f.rect([x,y+h/2.-2.,w,4.],EDGE);
    f.rect([x,y+h/2.-2.,w*tick.min(end)as f32/end.max(1)as f32,4.],ACCENT);
    let mut a=action(s,n,"workspaceScrub");a["duration"]=json!(end);
    f.hits.push(Hit{rect:r,action:a});
}
fn transport_controls(s:&Session,f:&mut Frame,n:&Value,r:[f32;4],end:u64,tick:u64,play_label:&str){
    let [x,y,w,h]=r;let active=s.workspace_transport.as_deref()==n["id"].as_str();
    let width=(w-76.).max(40.).min(156.);
    button(f,[x,y,width,h],if active&&s.playing{"Pause"}else{play_label},action(s,n,"workspaceToggle"),active&&s.playing);
    let mut prev=action(s,n,"workspaceSeek");prev["tick"]=json!(tick.saturating_sub(1));
    let mut next=action(s,n,"workspaceSeek");next["tick"]=json!((tick+1).min(end));
    if tick>0{button(f,[x+w-70.,y,32.,h],"-",prev,false);}
    if tick<end{button(f,[x+w-32.,y,32.,h],"+",next,false);}
    let summary=format!("{tick} / {end}");
    fitted(f,[x+width+4.,y,(w-width-80.).max(1.),h],&summary,12.,10.,QUIET,true);
    f.semantic([x+width+4.,y,(w-width-80.).max(1.),h],"text",&summary,None);
}
fn media_view(s:&Session,f:&mut Frame,n:&Value,w:f32,h:f32,c:&AtomicBool)->Result<()>{
    let(owner,obj)=media_source(s,n)?;let end=transport_end(s,n)?;
    let active=s.workspace_transport.as_deref()==n["id"].as_str();
    let tick=if active{u64::from(s.tick).min(end)}else{0};
    let r=[12.,42.,w-24.,(h-124.).max(16.)];f.rect(r,[15,22,32]);
    if active&&obj["type"]=="media:clip"&&!obj["value"]["video"].is_null(){
        let env=s.env()?;let(p,rev,_)=env.snapshot(&owner)?;
        let frame=crate::media::video(p,rev,&obj["value"]["video"],tick*50,c)?;
        let scale=(r[2]/frame.width()as f32).min(r[3]/frame.height()as f32);
        let transform=Transform::from_scale(scale,scale).post_translate(r[0]+(r[2]-frame.width()as f32*scale)/2.,r[1]+(r[3]-frame.height()as f32*scale)/2.);
        f.pixels.draw_pixmap(0,0,frame.as_ref(),&tiny_skia::PixmapPaint::default(),transform,None);
        f.semantic(r,"image",n["alt"].as_str().unwrap_or("Decoded video frame"),None);
    }else{
        let text=if obj["type"]=="audio:signal"{"PCM audio recording"}else{"Indexed video and audio"};
        words(f,r[0]+12.,r[1]+12.,r[2]-24.,r[3]-24.,text,QUIET);f.semantic(r,"text",text,None);
    }
    scrub(s,f,n,[12.,h-76.,w-24.,25.],end,tick);
    transport_controls(s,f,n,[12.,h-43.,w-24.,32.],end,tick,"Play media");
    Ok(())
}
fn leaf(s:&Session,f:&mut Frame,n:&Value,c:&AtomicBool)->Result<()>{
    let(w,h)=(f.pixels.width()as f32,f.pixels.height()as f32);
    f.pixels.fill(Color::from_rgba8(PANEL[0],PANEL[1],PANEL[2],255));
    let title=string(n,"title")?;
    if w<32.||h<36.{return Ok(());}
    fitted(f,[12.,6.,w-24.,26.],title,15.,11.,TEXT,false);
    f.semantic([12.,6.,w-24.,26.],"heading",title,None);
    f.rect([12.,34.,w-24.,1.],EDGE);
    match string(n,"type")?{
        "text"=>{
            let t=string(n,"text")?;let edit=writable(s)&&n["editable"]==true&&s.package.object(&s.revision,&s.selected)?.get("authority")==Some(&json!("editable"));
            // Hard line boundaries are authored content, not optional wrap points.
            // Wrap each logical line separately and retain blank lines.
            let normalized=t.replace("\r\n","\n").replace('\r',"\n");
            let lines=normalized.split('\n').flat_map(|line|typography::lines(line,14.,(w-24.).max(1.),typography::Face::Sans)).collect::<Vec<_>>();
            let footer=if edit{44.}else{0.};
            let plain=((h-46.-footer)/20.).floor().max(1.)as usize;
            let paged=lines.len()>plain;
            let limit=if paged{((h-80.-footer)/20.).floor().max(1.)as usize}else{plain};
            let start=s.workspace_pages.get(string(n,"id")?).copied().unwrap_or(0).min(lines.len().saturating_sub(1));
            let end=(start+limit).min(lines.len());
            for(i,line)in lines[start..end].iter().enumerate(){
                typography::draw(f,12.,57.+i as f32*20.,14.,line,QUIET,w-24.,typography::Face::Sans);
            }
            f.semantic([12.,40.,w-24.,(limit as f32*20.).min(h-40.).max(1.)],"text",&lines[start..end].join("\n"),None);
            if paged{page_controls(s,f,n,[12.,h-footer-32.,w-24.,28.],start,end,lines.len(),limit,"lines");}
            if edit{button(f,[12.,h-42.,(w-24.).min(146.),32.],"Edit text",action(s,n,"workspaceTextSelect"),false);}
        }
        "binding"=>{
            let val=read(&s.env()?,n)?.1;let t=text(&val)?;
            let edit=edit_info(s,n).is_ok();
            if edit&&n.get("range").is_some()&&w>=150.{
                let width=42.;let mut a=action(s,n,"workspaceAdjust");a["direction"]=json!(-1);
                button(f,[w-102.,42.,width,34.], "-",a,false);
                let mut a=action(s,n,"workspaceAdjust");a["direction"]=json!(1);
                button(f,[w-54.,42.,width,34.], "+",a,false);
                let r=[12.,40.,(w-126.).max(20.),38.];f.text(r[0],r[1]+25.,21.,&t,ACCENT,r[2]);
                let a=action(s,n,"workspaceSelect");f.semantic(r,"button",&format!("Edit {title}: {t}"),Some(a.clone()));f.hits.push(Hit{rect:r,action:a});
            }else if edit{button(f,[12.,42.,w-24.,34.],&format!("{t}  ·  Edit"),action(s,n,"workspaceSelect"),false);}
            else{f.text(12.,66.,20.,&t,ACCENT,w-24.);f.semantic([12.,40.,w-24.,36.],"text",&format!("{title}: {t}"),None);}
        }
        "tool"=>{
            if n.get("output").is_some()&&!writable(s){words(f,12.,43.,w-24.,h-46.,"Edit a copy to save generated results.",QUIET);}
            else{button(f,[12.,42.,w-24.,36.],n["label"].as_str().unwrap_or("Run operation"),action(s,n,"workspaceRun"),true);}
        }
        "viewport"=>projection(s,f,n,[12.,41.,w-24.,(h-51.).max(1.)],c)?,
        "relations"=>relation_view(s,f,n,w,h)?,
        "image"=>{
            let env=s.env()?;let r=[12.,41.,w-24.,(h-51.).max(1.)];
            presentation::image(s,&env,f,n,r)?;f.semantic(r,"image",n["alt"].as_str().unwrap_or(title),None);
        }
        "media"=>media_view(s,f,n,w,h,c)?,
        "editor"=>{
            if writable(s){
                let d=presentation::editor(s,&json!({"kind":"editor","source":n["source"]}))?;
                button(f,[12.,42.,w-24.,36.],string(&d,"title")?,action(s,n,"workspaceEditorPrompt"),true);
            }else{words(f,12.,43.,w-24.,h-46.,"Edit a copy to change these settings.",QUIET);}
        }
        "revision"=>{
            let (d,_)=presentation::revision_action(s,&json!({"kind":"revision","source":n["source"]}))?;
            words(f,12.,43.,w-24.,(h-120.).max(20.),string(&d,"description")?,QUIET);
            if writable(s){
                if s.context["kind"]=="workspaceRevision"&&s.context["node"]==n["id"]&&s.context["revision"]==s.revision{
                    let review=format!("{} changes · {} checks passed",s.context["changes"],s.context["checks"]);
                    fitted(f,[12.,h-84.,w-24.,30.],&review,14.,10.,ACCENT,false);
                    f.semantic([12.,h-84.,w-24.,30.],"text",&review,None);
                    let mut a=action(s,n,"workspaceRevisionApply");a["preview"]=s.context["preview"].clone();
                    let half=(w-30.)/2.;
                    button(f,[12.,h-42.,half,32.],"Apply reviewed revision",a,true);
                    button(f,[18.+half,h-42.,half,32.],"Cancel revision",action(s,n,"workspaceRevisionCancel"),false);
                }else{button(f,[12.,h-42.,w-24.,32.],string(&d,"title")?,action(s,n,"workspaceRevisionPreview"),true);}
            }
        }
        "timeline"=>{
            let duration=n["duration"].as_u64().ok_or("E_TYPE")?;let tick=u64::from(s.tick).min(duration);
            let span=(w-24.).max(1.);
            scrub(s,f,n,[12.,42.,span,25.],duration,tick);
            let stages=n["stages"].as_array().ok_or("E_TYPE")?;
            let limit=((span/96.).floor().max(1.)as usize).min(stages.len());
            let start=s.workspace_pages.get(string(n,"id")?).copied().unwrap_or(0).min(stages.len()-1);
            let start=start/limit*limit;let end=(start+limit).min(stages.len());
            let cw=span/(end-start)as f32;
            for(i,stage)in stages[start..end].iter().enumerate(){
                let mut a=action(s,n,"workspaceSeek");a["tick"]=stage["tick"].clone();
                button(f,[12.+i as f32*cw,70.,(cw-3.).max(1.),30.],string(stage,"title")?,a,stage["tick"]==tick);
            }
            transport_controls(s,f,n,[12.,106.,span,30.],duration,tick,"Play timeline");
            if stages.len()>limit{page_controls(s,f,n,[12.,h-34.,span,28.],start,end,stages.len(),limit,"stages");}
        }
        _=>return Err("E_CAPABILITY: leaf".into()),
    }
    Ok(())
}
fn intersect(r:[f32;4],bounds:[f32;4])->Option<[f32;4]>{
    let x=r[0].max(bounds[0]);let y=r[1].max(bounds[1]);let right=(r[0]+r[2]).min(bounds[0]+bounds[2]);let bottom=(r[1]+r[3]).min(bounds[1]+bounds[3]);
    if right>x&&bottom>y{Some([x,y,right-x,bottom-y])}else{None}
}
fn draw(s:&Session,f:&mut Frame,n:&Value,r:[f32;4],c:&AtomicBool)->Result<()>{
    check(c)?;
    let [x,y,w,h]=r;
    let bounds=[0.,0.,f.pixels.width()as f32,f.pixels.height()as f32];
    if intersect(r,bounds).is_none(){return Ok(());}
    if let Some(children)=n["children"].as_array(){
        if horizontal(n,w){
            let total=children.iter().map(weight).sum::<f32>();let span=(w-GAP*(children.len()-1)as f32).max(1.);let mut xx=x;
            for child in children{let cw=span*weight(child)/total;draw(s,f,child,[xx,y,cw,h],c)?;xx+=cw+GAP;}
        }else{
            let base=children.iter().map(|n|preferred(n,w)).sum::<f32>()+GAP*(children.len()-1)as f32;
            let extra=(h-base).max(0.);let total=children.iter().map(stretch).sum::<f32>();let mut yy=y;
            for child in children{let ch=preferred(child,w)+extra*stretch(child)/total.max(1.);draw(s,f,child,[x,yy,w,ch],c)?;yy+=ch+GAP;}
        }
        return Ok(());
    }
    let tw=w.floor().max(1.)as u32;let th=h.floor().max(1.)as u32;
    if tw.checked_mul(th).is_none_or(|n|n>4_194_304){return Err("E_LIMIT: workspace tile".into());}
    let mut tile=Frame{pixels:Pixmap::new(tw,th).ok_or("E_LIMIT")?,hits:vec![],semantics:vec![],diagnostic:None};
    if let Err(e)=leaf(s,&mut tile,n,c){
        tile.text(12.,60.,13.,"This component is unavailable.",QUIET,w-24.);
        if f.diagnostic.is_none(){f.diagnostic=Some(e.to_string());}
    }
    f.pixels.draw_pixmap(x.round()as i32,y.round()as i32,tile.pixels.as_ref(),&tiny_skia::PixmapPaint::default(),Transform::identity(),None);
    for mut hit in tile.hits{hit.rect[0]+=x;hit.rect[1]+=y;if let Some(r)=intersect(hit.rect,bounds){hit.rect=r;f.hits.push(hit);}}
    for mut node in tile.semantics{node.rect[0]+=x;node.rect[1]+=y;if let Some(r)=intersect(node.rect,bounds){node.rect=r;if f.semantics.len()<1024{f.semantics.push(node);}}}
    Ok(())
}
pub(super) fn render(s:&Session,v:&Value,width:u32,height:u32,c:&AtomicBool)->Result<Frame>{
    let (w,h)=(width as f32,height as f32);
    let mut f=Frame{pixels:Pixmap::new(width,height).ok_or("E_LIMIT")?,hits:vec![],semantics:vec![],diagnostic:None};
    f.pixels.fill(Color::from_rgba8(BASE[0],BASE[1],BASE[2],255));
    fitted(&mut f,[14.,5.,(w-120.).max(100.),34.],string(v,"title")?,21.,12.,TEXT,false);
    f.semantic([14.,6.,(w-120.).max(100.),32.],"heading",string(v,"title")?,None);
    button(&mut f,[w-100.,8.,88.,32.],"Inspect",json!({"method":"presentation","mode":"inspect"}),false);
    let ss=sections(v)?;
    let sidebar=v["navigation"]=="sidebar"&&w>=720.;
    let nav_w=if sidebar{170.}else{0.};
    let columns=if w<560.{ss.len().min(3)}else{ss.len().min(((w-24.)/112.).floor().max(1.)as usize)};
    let rows=if sidebar{1}else if h>=340.{2}else{1};
    let capacity=if sidebar{((h-125.)/38.).floor().max(1.)as usize}else{columns*rows};
    let paged=ss.len()>capacity;
    let start=s.workspace_section/capacity*capacity;
    let end=(start+capacity).min(ss.len());
    let nav_rows=if sidebar{0}else{(end-start).div_ceil(columns)};
    let nav_step=38.;
    let top=if sidebar{51.}else{51.+nav_rows as f32*nav_step+if paged{32.}else{0.}};
    for(i,sec)in ss[start..end].iter().enumerate(){
        let cell=if sidebar{[10.,55.+i as f32*38.,nav_w-18.,33.]}
            else{let cw=(w-24.)/columns as f32;[12.+(i%columns)as f32*cw,47.+(i/columns)as f32*nav_step,cw-5.,nav_step-4.]};
        button(&mut f,cell,string(sec,"title")?,json!({"method":"workspaceSection","section":start+i,"expected":s.revision}),start+i==s.workspace_section);
    }
    if paged{
        let (x,y,span)=if sidebar{(10.,55.+(end-start)as f32*38.,nav_w-18.)}else{(12.,top-32.,w-24.)};
        let half=(span-6.)/2.;
        if start>0{button(&mut f,[x,y,half,28.],"Previous sections",json!({"method":"workspaceSection","section":start.saturating_sub(capacity),"expected":s.revision}),false);}
        if end<ss.len(){button(&mut f,[x+half+6.,y,half,28.],"Next sections",json!({"method":"workspaceSection","section":end,"expected":s.revision}),false);}
    }
    let bx=nav_w+12.;let bw=(w-bx-12.).max(1.);let bh=(h-top-56.).max(1.);
    let root=&active(s,v)?["layout"];
    let content=preferred(root,bw).max(bh);let max=(content-bh).ceil().max(0.).min(MAX_SCROLL as f32)as u32;let scroll=s.workspace_scroll.min(max);
    let mut body=Frame{pixels:Pixmap::new(bw.floor()as u32,bh.floor()as u32).ok_or("E_LIMIT")?,hits:vec![],semantics:vec![],diagnostic:None};
    body.pixels.fill(Color::from_rgba8(BASE[0],BASE[1],BASE[2],255));
    body.hits.push(Hit{rect:[0.,0.,bw,bh],action:json!({"method":"workspacePan","expected":s.revision,"offset":scroll,"max":max})});
    draw(s,&mut body,root,[0.,-(scroll as f32),bw,content],c)?;
    f.pixels.draw_pixmap(bx as i32,top as i32,body.pixels.as_ref(),&tiny_skia::PixmapPaint::default(),Transform::identity(),None);
    for mut hit in body.hits{hit.rect[0]+=bx;hit.rect[1]+=top;f.hits.push(hit);}
    for mut n in body.semantics{n.rect[0]+=bx;n.rect[1]+=top;f.semantics.push(n);}
    f.diagnostic=body.diagnostic;
    let y=h-44.;
    if writable(s){
        let undo=s.manifest["parent"].is_string();let redo=!s.reader_redo.is_empty();
        let available=(w-24.-if max>0{76.}else{0.}).max(80.);
        let history=(undo as u32+redo as u32) as f32;
        let small=if available<270.{42.}else{56.};
        let main=(available-history*(small+5.)).min(210.).max(30.);
        button(&mut f,[12.,y,main,34.],"Request modification",json!({"method":"workspaceCommandPrompt","expected":s.revision}),false);
        let mut x=12.+main+5.;
        if undo{button(&mut f,[x,y,small,34.],"Undo",json!({"method":"workspaceUndo","expected":s.revision}),false);x+=small+5.;}
        if redo{button(&mut f,[x,y,small,34.],"Redo",json!({"method":"workspaceRedo","expected":s.revision}),false);}
    }
    if max>0{
        if scroll>0{button(&mut f,[w-82.,y,32.,34.],"↑",json!({"method":"workspaceScroll","expected":s.revision,"offset":scroll.saturating_sub((bh*0.7)as u32)}),false);}
        if scroll<max{button(&mut f,[w-46.,y,34.,34.],"↓",json!({"method":"workspaceScroll","expected":s.revision,"offset":scroll.saturating_add((bh*0.7)as u32).min(max)}),false);}
    }
    Ok(f)
}
