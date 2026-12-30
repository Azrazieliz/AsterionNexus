//! Editorial reading surface, separate from the technical inspector. Publication
//! blocks bind to authoritative objects; UI events never contain arbitrary host commands.
use super::*;
use super::typography::{self,Face};
use crate::{canonical,executor::Environment,persistence::ident};
use std::sync::atomic::Ordering;

#[derive(Clone,Copy)]
struct Theme { paper:Rgb, ink:Rgb, muted:Rgb, accent:Rgb, rule:Rgb, surround:Rgb }
fn theme(v:&Value)->Theme {
    match v["theme"].as_str(){
        Some("midnight")=>Theme{paper:[21,31,43],ink:[236,238,238],muted:[172,185,196],accent:[220,182,115],rule:[72,86,100],surround:[12,19,29]},
        Some("blueprint")=>Theme{paper:[237,244,249],ink:[22,47,63],muted:[75,102,115],accent:[13,97,128],rule:[181,204,217],surround:[207,221,231]},
        _=>Theme{paper:[250,247,239],ink:[35,40,43],muted:[93,97,94],accent:[31,93,85],rule:[208,210,198],surround:[222,224,216]},
    }
}
enum Item {
    Text(String,f32,Rgb,f32,Face,&'static str),
    Prose(String,f32,Rgb,f32,Face,&'static str,Value),
    Gap(f32),
    Rule,
    Button(String,Value),
    Binding(String,String,Option<Value>,f32),
    Stepper(String,String,Value,Value,f32),
    Formula(String,Option<(String,String)>,f32),
    Image(Value,f32),
    Series(Vec<i64>,f32),
    Table(Vec<String>,Vec<Vec<String>>,f32),
    Columns(Vec<Vec<Item>>,f32),
    Contours(Vec<Vec<[i64;2]>>,String,usize,f32),
    Group(Vec<Item>,f32),
    Mesh(Value,String,f32),
}
impl Item {
    fn height(&self)->f32{
        match self {
            Self::Text(_,_,_,h,_,_)|Self::Prose(_,_,_,h,_,_,_)|Self::Gap(h)|Self::Binding(_,_,_,h)|Self::Stepper(_,_,_,_,h)|Self::Formula(_,_,h)|Self::Image(_,h)|Self::Series(_,h)|Self::Table(_,_,h)|Self::Columns(_,h)|Self::Contours(_,_,_,h)|Self::Group(_,h)|Self::Mesh(_,_,h)=>*h,
            Self::Rule=>14., Self::Button(_,_)=>42.,
        }
    }
}
/// Single-page presentation frontier. It visits all admitted content to
/// obtain an exact page count, holding only the active and selected pages.
/// The one pending item preserves the existing heading keep-with-next rule.
struct PageWindow{
    requested:usize,capacity:f32,used:f32,count:usize,
    current:Vec<Item>,pending:Option<Item>,selected:Option<Vec<Item>>,last:Vec<Item>,
}
impl PageWindow{
    fn new(requested:usize,capacity:f32)->Self{Self{requested,capacity,used:0.,count:0,current:vec![],pending:None,selected:None,last:vec![]}}
    fn emit(&mut self)->Result<()>{
        while matches!(self.current.last(),Some(Item::Gap(_)|Item::Rule)){self.current.pop();}
        if !self.current.is_empty(){
            let page=std::mem::take(&mut self.current);
            if self.count==self.requested{self.selected=Some(page);self.last.clear();}
            else if self.selected.is_none(){self.last=page;}
            self.count=self.count.checked_add(1).ok_or("E_LIMIT: publication page count")?;
        }
        self.used=0.;Ok(())
    }
    fn place(&mut self,item:Item,next_height:f32)->Result<()>{
        if self.current.is_empty()&&matches!(&item,Item::Gap(_)|Item::Rule){return Ok(())}
        let height=item.height();
        let keep=if matches!(&item,Item::Text(_,_,_,_,_,"heading")|Item::Prose(_,_,_,_,_,"heading",_)){next_height}else{0.};
        let needed=if height+keep<=self.capacity{height+keep}else{height};
        if !self.current.is_empty()&&self.used+needed>self.capacity{self.emit()?;}
        if self.current.is_empty()&&matches!(&item,Item::Gap(_)|Item::Rule){return Ok(())}
        self.used+=height;self.current.push(item);Ok(())
    }
    fn push(&mut self,item:Item)->Result<()>{
        let height=item.height();
        if let Some(previous)=self.pending.replace(item){self.place(previous,height)?;}
        Ok(())
    }
    fn extend(&mut self,items:Vec<Item>)->Result<()>{for item in items{self.push(item)?;}Ok(())}
    fn finish(mut self)->Result<(Vec<Item>,usize,usize)>{
        if let Some(item)=self.pending.take(){self.place(item,0.)?;}
        self.emit()?;
        let total=self.count.max(1);let at=self.requested.min(total-1);
        Ok((self.selected.unwrap_or(self.last),at,total))
    }
}
fn check(c:&AtomicBool)->Result<()> {
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn measured(t:&str,size:f32)->f32{typography::measured(t,size,Face::Sans)}
fn add_style(items:&mut Vec<Item>,text:&str,size:f32,width:f32,color:Rgb,gap:f32,face:Face,role:&'static str){
    for para in text.split('\n').take(1024){
        for line in typography::lines(para,size,width,face){
            items.push(Item::Text(line,size,color,size*if face==Face::Sans{1.42}else{1.57},face,role));
        }
    }
    if gap>0.{items.push(Item::Gap(gap));}
}
fn add_text(items:&mut Vec<Item>,text:&str,size:f32,width:f32,color:Rgb,gap:f32){
    add_style(items,text,size,width,color,gap,Face::Sans,"text");
}
fn block(s:&Session,index:usize)->Result<Value>{
    let object=s.package.object(&s.revision,&s.selected)?;
    if object["type"]!="core:representation"||object["value"]["kind"]!="publication"{return Err("E_SCOPE: publication block".into());}
    object["value"]["blocks"].as_array().and_then(|b|b.get(index)).cloned().ok_or_else(||"E_DEFINITION: block".into())
}
fn bound(env:&Environment,b:&Value)->Result<(Value,Value)>{
    let address=string(b,"source")?;
    let object=env.resolve(env.root_id(),address)?;
    let path=b.get("path").map_or(Some("/value"),Value::as_str).ok_or("E_TYPE: binding path")?;
    if path!="/value"&&!path.starts_with("/value/"){return Err("E_SCOPE: value binding".into());}
    let value=object.pointer(path).ok_or("E_DEFINITION: binding")?.clone();
    Ok((object,value))
}
fn plain(v:&Value)->Result<String>{
    match v {
        Value::String(s)=>Ok(s.clone()),
        Value::Number(_) | Value::Bool(_)=>Ok(v.to_string()),
        _=>Err("E_TYPE: scalar text binding".into()),
    }
}
fn is_prose(kind:&Value)->bool{
    matches!(kind.as_str(),Some("heading"|"lead"|"paragraph"|"body"|"bullet"|"quote"|"caption"))
}
fn prose_fields(o:&Value)->Vec<(String,String)>{
    if o["type"]=="core:representation"&&o["value"]["kind"]=="workspace"&&crate::scene::workspace::validate(&o["value"]).is_ok(){
        return crate::scene::workspace::prose_fields(&o["value"]);
    }
    let mut fields=Vec::new();
    if o["type"]!="core:representation"||!matches!(o["value"]["kind"].as_str(),Some("publication"|"page")){return fields;}
    for key in ["title","kicker","subtitle"]{
        if o["value"][key].is_string(){fields.push((format!("/value/{key}"),key.to_owned()));}
    }
    if let Some(blocks)=o["value"]["blocks"].as_array(){
        for (i,b) in blocks.iter().enumerate(){
            if is_prose(&b["kind"])&&b["text"].is_string(){
                fields.push((format!("/value/blocks/{i}/text"),b["kind"].as_str().unwrap_or("Text").to_owned()));
            }
        }
    }
    fields
}
fn prose_context(s:&Session,o:&Value,path:&str)->Result<Value>{
    s.require_root_write()?;
    if s.branch!="main"||o["authority"]!="editable"||o["id"]!=s.selected{return Err("E_AUTHORITY: protected publication".into());}
    let label=if o["type"]=="core:representation"&&matches!(o["value"]["kind"].as_str(),Some("publication"|"page")){
        match path{
            "/value/title"=>"title".to_owned(),"/value/kicker"=>"kicker".to_owned(),"/value/subtitle"=>"subtitle".to_owned(),
            _=>{
                let raw=path.strip_prefix("/value/blocks/").and_then(|p|p.strip_suffix("/text")).ok_or("E_SCOPE: authored prose field")?;
                let index=raw.parse::<usize>()?;if index.to_string()!=raw{return Err("E_SCOPE: authored prose ordinal".into());}
                let block=o["value"]["blocks"].as_array().and_then(|rows|rows.get(index)).ok_or("E_SCOPE: authored prose block")?;
                if !is_prose(&block["kind"]){return Err("E_SCOPE: authored prose field".into());}
                block["kind"].as_str().ok_or("E_SCOPE: authored prose kind")?.to_owned()
            }
        }
    }else{prose_fields(o).into_iter().find(|(p,_)|p==path).map(|(_,label)|label).ok_or("E_SCOPE: authored prose field")?};
    let value=o.pointer(path).and_then(Value::as_str).filter(|v|v.len()<=16384).ok_or("E_LIMIT: text field")?;
    Ok(json!({"target":s.selected,"path":path,"value":value,"label":format!("Edit {label}"),"revision":s.revision,"prose":true}))
}
fn mark_prose(s:&Session,o:&Value,items:&mut [Item],path:&str){
    if prose_context(s,o,path).is_err(){return;}
    let action=json!({"method":"contextText","part":path,"expected":s.revision});
    for item in items{
        if let Item::Text(line,size,color,height,face,role)=item{
            *item=Item::Prose(line.clone(),*size,*color,*height,*face,*role,action.clone());
        }
    }
}
fn context_info(s:&Session,b:&Value)->Result<Value>{
    s.require_root_write()?;
    if s.branch!="main"{return Err("E_AUTHORITY: edit requires main".into());}
    binding_info(s,b)
}
fn binding_info(s:&Session,b:&Value)->Result<Value>{
    if b["kind"]!="binding" || b["editable"]!=true{
        return Err("E_AUTHORITY: no contextual edit".into());
    }
    let address=string(b,"source")?;
    let (owner,id)=address.split_once('/').ok_or("E_SCOPE")?;
    if owner!=s.manifest["id"].as_str().ok_or("E_SCHEMA")? || !ident(id){return Err("E_AUTHORITY: independent source".into());}
    let (o,v)=bound(&s.env()?,b)?;
    if o["authority"]!="editable" || o["type"]=="core:operator" {return Err("E_AUTHORITY: protected value".into());}
    plain(&v)?;
    Ok(json!({"target":id,"path":b["path"].as_str().unwrap_or("/value"),"value":v,
        "label":b["label"].as_str().unwrap_or("Edit value"),"revision":s.revision}))
}
// Editors are native declarations, not executable host scripts. Only exact local,
 // editable scalar bindings may be changed. All submitted values pass one CAS.
pub(super) fn editor(s:&Session,b:&Value)->Result<Value>{
    if b["kind"]!="editor"{return Err("E_AUTHORITY: editor".into());}
    let (owner,id)=string(b,"source")?.split_once('/').ok_or("E_SCOPE")?;
    if s.manifest["id"]!=owner||!ident(id){return Err("E_SCOPE: local editor".into());}
    let o=s.package.object(&s.revision,id)?;
    let v=&o["value"];
    if o["type"]!="core:editor"||v["version"]!=1{return Err("E_CAPABILITY: editor declaration".into());}
    let fields=v["fields"].as_array().filter(|a|(1..=24).contains(&a.len())).ok_or("E_LIMIT: editor fields")?;
    let mut names=std::collections::BTreeSet::new();
    let mut scopes:Vec<(String,String)>=vec![];
    let mut result=vec![];
    for field in fields{
        let name=string(field,"name")?;
        if !ident(name)||!names.insert(name){return Err("E_TYPE: duplicate editor field".into());}
        let mut binding=field.clone();
        binding["kind"]=json!("binding");binding["editable"]=json!(true);
        let info=binding_info(s,&binding)?;
        let target=string(&info,"target")?.to_owned();
        let path=string(&info,"path")?.to_owned();
        if scopes.iter().any(|(t,p)|t==&target&&(p==&path||path.starts_with(&format!("{p}/"))||p.starts_with(&format!("{path}/")))){
            return Err("E_CONFLICT: overlapping editor fields".into());
        }
        scopes.push((target,path));
        let current=info["value"].clone();
        let mut f=json!({"name":name,"label":string(field,"label")?,"value":current,"target":info["target"],"path":info["path"],"kind":string(field,"kind")?});
        match f["kind"].as_str(){
            Some("integer")=>{
                let lo=field["min"].as_i64().ok_or("E_TYPE: minimum")?;
                let hi=field["max"].as_i64().ok_or("E_TYPE: maximum")?;
                let step=field.get("step").map_or(Some(1),Value::as_i64).filter(|n|*n>0).ok_or("E_TYPE: step")?;
                if lo>hi||lo< -9_007_199_254_740_991||hi>9_007_199_254_740_991{return Err("E_RANGE: editor bounds".into());}
                f["min"]=json!(lo);f["max"]=json!(hi);f["step"]=json!(step);
            }
            Some("choice")=>{
                f["choices"]=json!(field["choices"].as_array().filter(|a|(1..=32).contains(&a.len())&&a.iter().all(Value::is_string)).ok_or("E_TYPE: editor choices")?);
            }
            Some("text")|Some("boolean")=>(),
            _=>return Err("E_CAPABILITY: editor field".into()),
        }
        validate_field(&f,&current)?;
        result.push(f);
    }
    Ok(json!({"title":string(v,"title")?,"revision":s.revision,"fields":result,"postconditions":v.get("postconditions").cloned().unwrap_or(json!([]))}))
}
pub(super) fn validate_field(f:&Value,v:&Value)->Result<()> {
    let ok=match f["kind"].as_str(){
        Some("integer")=>v.as_i64().is_some_and(|n|n>=f["min"].as_i64().unwrap_or(1)&&n<=f["max"].as_i64().unwrap_or(0)),
        Some("choice")=>v.is_string()&&f["choices"].as_array().is_some_and(|a|a.contains(v)),
        Some("text")=>v.as_str().is_some_and(|s|s.len()<=16384),
        Some("boolean")=>v.is_boolean(),
        _=>false,
    };
    if !ok{return Err("E_RANGE: editor field value".into());}
    Ok(())
}
pub(super) fn editor_changes(descriptor:&Value,values:&Value)->Result<Vec<Value>>{
    let inputs=values.as_object().filter(|a|!a.is_empty()&&a.len()<=24).ok_or("E_TYPE: editor values")?;
    let mut changes=vec![];
    for (name,value) in inputs{
        let f=descriptor["fields"].as_array().ok_or("E_INTERNAL")?.iter().find(|f|f["name"]==*name).ok_or("E_SCOPE: undeclared field")?;
        validate_field(f,value)?;
        if *value!=f["value"]{changes.push(json!({"target":f["target"],"path":f["path"],"before":f["value"],"value":value}));}
    }
    Ok(changes)
}
fn editor_request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    if s.branch!="main"||!s.reading||q["expected"]!=s.revision{return Err("E_CONFLICT: stale editor selection".into());}
    let index=usize::try_from(q["block"].as_u64().ok_or("E_TYPE")?)?;
    let mut descriptor=editor(s,&block(s,index)?)?;
    descriptor["block"]=json!(index);
    if q["method"]=="editorPrompt"{return Ok(json!({"editorPrompt":descriptor}));}
    let mut values=q.get("values").cloned().unwrap_or(json!({}));
    if q["method"]=="editorAdjust"{
        let name=string(q,"field")?;
        let f=descriptor["fields"].as_array().ok_or("E_INTERNAL")?.iter().find(|f|f["name"]==name).ok_or("E_DEFINITION: field")?;
        if f["kind"]!="integer"{return Err("E_TYPE: numeric step".into());}
        let direction=q["direction"].as_i64().filter(|n|*n==1||*n== -1).ok_or("E_TYPE: direction")?;
        let n=f["value"].as_i64().ok_or("E_TYPE")?;
        let step=f["step"].as_i64().ok_or("E_TYPE")?;
        let next=n.checked_add(direction.checked_mul(step).ok_or("E_LIMIT")?).ok_or("E_LIMIT")?.clamp(f["min"].as_i64().ok_or("E_TYPE")?,f["max"].as_i64().ok_or("E_TYPE")?);
        values=json!({(name):next});
    }
    let changes=editor_changes(&descriptor,&values)?;
    if changes.is_empty(){return Ok(json!({"committed":false,"revision":s.revision,"unchanged":true}));}
    let selected=s.selected.clone();let page=s.publication_page;
    let mut plan=json!({"method":if q["method"]=="editorPreview"{"semanticPreview"}else{"semanticModify"},
        "expected":s.revision,"changes":changes,"postconditions":descriptor["postconditions"]});
    if let Some(preview)=q.get("preview"){plan["preview"]=preview.clone();}
    let result=crate::semantic::modify(s,&plan,c)?;
    if result["committed"]==true{s.select(&selected)?;s.publication_page=page;}
    Ok(result)
}

 // A declared revision is a description of a computational change, not a
 // component or host command. The semantic compiler and CAS remain authoritative.
pub(super) fn revision_action(s:&Session,b:&Value)->Result<(Value,Value)>{
    if b["kind"]!="revision"{return Err("E_TYPE: revision block".into());}
    let (owner,id)=string(b,"source")?.split_once('/').ok_or("E_SCOPE")?;
    if s.manifest["id"]!=owner||!ident(id){return Err("E_SCOPE: local revision action".into());}
    let o=s.package.object(&s.revision,id)?;
    let v=&o["value"];
    if o["type"]!="core:revision"||o["authority"]!="fixed"||v["version"]!=1{
        return Err("E_AUTHORITY: fixed revision declaration required".into());
    }
    let label=string(v,"title")?;
    let description=string(v,"description")?;
    if label.trim().is_empty()||label.len()>100||description.len()>500{return Err("E_LIMIT: revision description".into());}
    let mut plan=v["plan"].clone();
    let m=plan.as_object_mut().ok_or("E_TYPE: revision plan")?;
    if m.keys().any(|k|!matches!(k.as_str(),"changes"|"source"|"replace"|"preserve"|"preconditions"|"postconditions")){
        return Err("E_CAPABILITY: revision action plan fields".into());
    }
    if !m.get("postconditions").and_then(Value::as_array).is_some_and(|a|!a.is_empty()){
        return Err("E_CONSTRAINT: revision action requires evaluation cases".into());
    }
    if m.contains_key("source")&&!m.get("preconditions").and_then(Value::as_array).is_some_and(|a|!a.is_empty()){
        return Err("E_CONSTRAINT: rule revision requires baseline evaluation".into());
    }
    let preserved=m.entry("preserve").or_insert_with(||json!([])).as_array_mut().ok_or("E_TYPE: preserve")?;
    if !preserved.contains(&json!(id)){preserved.push(json!(id));}
    Ok((json!({"title":label,"description":description,"source":b["source"]}),plan))
}
fn revision_request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    if !s.reading||s.branch!="main"||q["expected"]!=s.revision{return Err("E_CONFLICT: stale revision action".into());}
    if q["method"]=="revisionCancel"{
        if s.context["kind"]!="revision"{return Err("E_SCOPE: no revision preview".into());}
        s.context=Value::Null;
        return Ok(json!({"cancelled":true,"revision":s.revision}));
    }
    let index=usize::try_from(q["block"].as_u64().ok_or("E_TYPE: revision block")?)?;
    let (descriptor,mut plan)=revision_action(s,&block(s,index)?)?;
    let apply=q["method"]=="revisionApply";
    if apply{
        if s.context["kind"]!="revision"||s.context["revision"]!=s.revision||s.context["selected"]!=s.selected||
            s.context["block"]!=index||s.context["preview"]!=q["preview"]||!q["preview"].is_string(){
            return Err("E_CONFLICT: current reviewed preview required".into());
        }
        plan["preview"]=q["preview"].clone();
    }
    plan["method"]=json!(if apply{"semanticModify"}else{"semanticPreview"});
    plan["expected"]=json!(s.revision);
    let selected=s.selected.clone();let page=s.publication_page;
    let result=crate::semantic::modify(s,&plan,c)?;
    if apply{
        s.select(&selected)?;s.publication_page=page;s.context=Value::Null;
    }else{
        s.context=json!({"kind":"revision","selected":selected,"block":index,"revision":s.revision,
            "preview":result["preview"],"changed":result["changes"].as_array().map_or(0,Vec::len),
            "affected":result["impact"]["recompute"].as_array().map_or(0,Vec::len),
            "evaluations":result["evaluations"].as_array().map_or(0,Vec::len)});
    }
    Ok(json!({"revisionAction":descriptor,"modification":result}))
}
fn find_revision(s:&mut Session,label:&str,c:&AtomicBool)->Result<Value>{
    let mut matches=vec![];
    let objects=s.manifest["objects"].as_object().ok_or("E_SCHEMA")?;
    for id in objects.keys(){
        check(c)?;
        let o=s.package.object(&s.revision,id)?;
        if o["type"]!="core:representation"||o["value"]["kind"]!="publication"{continue;}
        if let Some(blocks)=o["value"]["blocks"].as_array(){
            for (i,b) in blocks.iter().enumerate(){
                if let Ok((d,_))=revision_action(s,b){
                    if d["title"].as_str().is_some_and(|v|v.eq_ignore_ascii_case(label.trim())){
                        if !matches.is_empty(){return Err("E_AMBIGUOUS: revision label absent or not unique".into());}
                        matches.push((id.to_owned(),i));
                    }
                }
            }
        }
    }
    if matches.len()!=1{return Err("E_AMBIGUOUS: revision label absent or not unique".into());}
    let (id,i)=matches.pop().ok_or("E_DEFINITION")?;
    s.select(&id)?;
    s.contents_open=false;
    revision_request(s,&json!({"method":"revisionPreview","block":i,"expected":s.revision}),c)
}

pub(super) fn replace_prose(s:&mut Session,q:&Value,c:&AtomicBool,rest:&str)->Result<Value>{
    // Quoted literal operands make the boundary unambiguous, even if the
    // requested words themselves contain "with".
    let mut parser=serde_json::Deserializer::from_str(rest).into_iter::<String>();
    let from=parser.next().ok_or("E_TYPE: quoted search text")??;
    let tail=rest.get(parser.byte_offset()..).ok_or("E_TYPE: quoted replacement")?;
    let to:String=serde_json::from_str(tail.strip_prefix(" with ").ok_or(r#"E_SEMANTIC: use replace "old" with "new""#)?)?;
    if from.is_empty()||from==to{return Err("E_TYPE: distinct nonempty search text required".into());}
    let index=s.manifest["objects"].as_object().ok_or("E_SCHEMA")?;
    let mut changes=Vec::new();let mut occurrences=0usize;let mut protected=0usize;
    for id in index.keys(){
        check(c)?;let o=s.package.object(&s.revision,id)?;
        for (path,_) in prose_fields(&o){
            let text=o.pointer(&path).and_then(Value::as_str).ok_or("E_TYPE: text")?;
            let count=text.matches(&from).count();if count==0{continue;}
            if o["authority"]!="editable"{protected+=count;continue;}
            let next=text.replace(&from,&to);
            if next.len()>16384||changes.len()>=256{return Err("E_LIMIT: prose replacement".into());}
            occurrences+=count;changes.push(json!({"target":id,"path":path,"before":text,"value":next}));
        }
    }
    if changes.is_empty(){return Err("E_DEFINITION: no editable text matches".into());}
    let mut plan=json!({"method":if q["previewOnly"]==true{"semanticPreview"}else{"semanticModify"},
        "expected":s.revision,"changes":changes});
    if let Some(preview)=q.get("preview"){plan["preview"]=preview.clone();}
    let selected=s.selected.clone();let page=s.publication_page;
    let receipt=crate::semantic::modify(s,&plan,c)?;
    if receipt["committed"]==true&&!selected.is_empty(){s.select(&selected)?;s.publication_page=page;}
    Ok(json!({"modification":receipt,"occurrences":occurrences,"protectedMatches":protected,"scope":"editable authored prose"}))
}
fn reader_history(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    if s.branch!="main"||q["expected"]!=s.revision{return Err("E_CONFLICT: stale reading history".into());}
    let selected=s.selected.clone();let page=s.publication_page;
    let mut stack=s.reader_redo.clone();
    let mut plan=json!({"expected":s.revision});
    if q["method"]=="readerUndo"{
        plan["method"]=json!("undo");stack.push(s.revision.clone());
    }else{
        plan["method"]=json!("redo");plan["target"]=json!(stack.pop().ok_or("E_RANGE: no contextual redo")?);
    }
    let receipt=s.request(&plan,c)?;
    s.reader_redo=stack;
    if !selected.is_empty()&&s.manifest["objects"].get(&selected).is_some(){s.select(&selected)?;s.publication_page=page;}
    Ok(receipt)
}
fn command(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    if q["expected"]!=s.revision{return Err("E_CONFLICT: stale modification request".into());}
    let text=string(q,"text")?.trim();
    if text.len()>1024{return Err("E_LIMIT: modification request".into());}
    if let Some(rest)=text.strip_prefix("replace "){return replace_prose(s,q,c,rest);}
    if let Some(label)=text.strip_prefix("apply "){return find_revision(s,label,c);}
    let (verb,rest)=text.split_once(' ').ok_or("E_SEMANTIC: use set, increase or decrease")?;
    let separator=match verb{"set"=>"to ","increase"|"decrease"=>"by ",_=>return Err("E_SEMANTIC: unsupported command grammar".into())};
    let (label,value)=if let Some(value)=rest.strip_prefix(separator){("",value)}
        else{rest.rsplit_once(&format!(" {separator}")).ok_or("E_SEMANTIC: missing target or value")?};
    let context=if label.is_empty(){
        if s.context.is_null()||s.context["revision"]!=s.revision{return Err("E_SCOPE: select a value or name a label".into());}
        s.context.clone()
    }else{
        let mut matches=std::collections::BTreeMap::new();
        let index=s.manifest["objects"].as_object().ok_or("E_SCHEMA")?;
        for id in index.keys(){
            check(c)?;
            let o=s.package.object(&s.revision,id)?;
            if o["type"]!="core:representation"||o["value"]["kind"]!="publication"{continue;}
            if let Some(blocks)=o["value"]["blocks"].as_array(){
                for b in blocks.iter(){
                    if b["kind"]=="binding"&&b["label"].as_str().is_some_and(|s|s.eq_ignore_ascii_case(label.trim())){
                        let info=context_info(s,b)?;
                        let key=format!("{}{}",info["target"],info["path"]);
                        if !matches.is_empty()&&!matches.contains_key(&key){return Err("E_AMBIGUOUS: label is absent or not unique".into());}
                        matches.insert(key,info);
                    }
                }
            }
        }
        if matches.len()!=1{return Err("E_AMBIGUOUS: label is absent or not unique".into());}
        matches.into_values().next().ok_or("E_DEFINITION")?
    };
    let old=&context["value"];
    let next=if verb=="set"{
        match old{
            Value::String(_)=>json!(value),
            Value::Bool(_)=>json!(value.trim().parse::<bool>()?),
            Value::Number(_)=>json!(value.trim().parse::<i64>()?),
            _=>return Err("E_TYPE: scalar command".into()),
        }
    }else{
        let n=old.as_i64().ok_or("E_TYPE: integer command")?;
        let delta=value.trim().parse::<i64>()?;
        if delta<0{return Err("E_TYPE: nonnegative change magnitude".into());}
        json!(if verb=="increase"{n.checked_add(delta)}else{n.checked_sub(delta)}.ok_or("E_LIMIT: integer modification")?)
    };
    let selected=s.selected.clone();let page=s.publication_page;
    let plan=json!({"method":if q["previewOnly"]==true{"semanticPreview"}else{"semanticModify"},
        "expected":s.revision,"changes":[{"target":context["target"],"path":context["path"],"before":old,"value":next}],
        "preconditions":q.get("preconditions").cloned().unwrap_or(json!([])),
        "postconditions":q.get("postconditions").cloned().unwrap_or(json!([]))});
    let result=crate::semantic::modify(s,&plan,c)?;
    if result["committed"]==true&&!selected.is_empty(){s.select(&selected)?;s.publication_page=page;}
    Ok(json!({"label":context["label"],"before":old,"after":next,"modification":result,
        "interpretation":"controlled scalar grammar, not arbitrary natural-language intelligence"}))
}
pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    match string(q,"method")?{
        "editorPrompt"|"editorPreview"|"editorApply"|"editorAdjust"=>editor_request(s,q,c),
        "contextCommand"=>command(s,q,c),
        "revisionPreview"|"revisionApply"|"revisionCancel"=>revision_request(s,q,c),
        "readerUndo"|"readerRedo"=>reader_history(s,q,c),
        "commandPrompt"=>{
            s.require_root_write()?;
            if !s.reading || q["expected"]!=s.revision{return Err("E_CONFLICT: stale reading state".into());}
            Ok(json!({"commandPrompt":{"revision":s.revision,"hint":r#"Set a labelled value, increase or decrease it, or replace "old text" with "new text" throughout editable publication prose. Use apply NAME to review a declared computational revision."#}}))
        }
        "presentation"=>{
            s.reading=match string(q,"mode")?{"read"=>true,"inspect"=>false,_=>return Err("E_TYPE: presentation mode".into())};
            s.contents_open=false;
            Ok(json!({"reading":s.reading}))
        }
        "publicationPage"=>{
            s.publication_page=usize::try_from(q["page"].as_u64().ok_or("E_TYPE: publication page")?)?;
            s.context=Value::Null;
            Ok(json!({"page":s.publication_page}))
        }
        "contents"=>{
            s.contents_open=!s.contents_open;
            s.publication_page=0;
            Ok(json!({"open":s.contents_open}))
        }
        "contextSelect"|"contextText"=>{
            if !s.reading || q["expected"]!=s.revision{return Err("E_CONFLICT: stale selection".into());}
            let context=if let Some(part)=q.get("part"){
                let object=s.package.object(&s.revision,&s.selected)?;
                prose_context(s,&object,part.as_str().ok_or("E_TYPE: prose selection")?)?
            }else{
                let i=usize::try_from(q["block"].as_u64().ok_or("E_TYPE")?)?;
                context_info(s,&block(s,i)?)?
            };
            s.context=context.clone();
            Ok(json!({"context":{"label":context["label"],"value":context["value"],"revision":context["revision"],"prose":context["prose"]}}))
        }
        "contextPreview"|"contextModify"=>{
            if s.context.is_null() || s.context["kind"]=="revision" || q["expected"]!=s.revision || s.context["revision"]!=s.revision{
                return Err("E_CONFLICT: no current contextual selection".into());
            }
            let value=q.get("value").ok_or("E_TYPE: value")?;
            if std::mem::discriminant(value)!=std::mem::discriminant(&s.context["value"]){
                return Err("E_TYPE: preserve selected value kind".into());
            }
            let old=s.selected.clone();let page=s.publication_page;
            if s.context["prose"]==true&&value.as_str().is_none_or(|v|v.len()>16384){return Err("E_LIMIT: text field".into());}
            if value==&s.context["value"]{return Ok(json!({"committed":false,"unchanged":true,"revision":s.revision}));}
            let mut plan=json!({"method":if q["method"]=="contextPreview"{"semanticPreview"}else{"semanticModify"},
                "expected":s.revision,"changes":[{"target":s.context["target"],"path":s.context["path"],"before":s.context["value"],"value":value}]});
            if let Some(preview)=q.get("preview"){plan["preview"]=preview.clone();}
            let receipt=crate::semantic::modify(s,&plan,c)?;
            if receipt["committed"]==true { s.select(&old)?;s.publication_page=page; }
            Ok(receipt)
        }
        "publicationRun"=>{
            if !s.reading||q["expected"]!=s.revision{return Err("E_CONFLICT: stale tool selection".into());}
            let i=usize::try_from(q["block"].as_u64().ok_or("E_TYPE")?)?;
            let b=block(s,i)?;
            if b["kind"]!="tool"{return Err("E_TYPE: tool block".into());}
            let (owner,id)=string(&b,"source")?.split_once('/').ok_or("E_SCOPE")?;
            if s.manifest["id"]!=owner{return Err("E_SCOPE: local tool".into());}
            let mut input=b["inputs"].clone();
            if !input.is_object(){return Err("E_TYPE: tool inputs".into());}
            if let Some(bindings)=b.get("bindings"){
                for (key,binding) in bindings.as_object().ok_or("E_TYPE: input bindings")?{
                    input[key]=bound(&s.env()?,binding)?.1;
                }
            }
            let result=crate::compute::request(s,&json!({"method":"invokeTool","id":id,"inputs":input}),c)?;
            let result=result["computation"]["result"].clone();
            let limit=if b["resultProjection"]=="mesh"{2<<20}else{65536};
            if canonical(&result)?.len()>limit{return Err("E_LIMIT: presentation result".into());}
            s.publication_results.insert(i,result.clone());
            Ok(json!({"result":result}))
        }
        _=>Err("E_CAPABILITY: presentation request".into()),
    }
}
fn action_button(f:&mut Frame,r:[f32;4],text:&str,action:Value,t:Theme){
    let method=action["method"].as_str().unwrap_or("");
    let primary=method=="publicationRun";
    let navigation=matches!(method,"contents"|"presentation"|"publicationPage");
    let ink=if primary{t.paper}else{t.accent};
    if primary{f.rect(r,t.accent);}
    else if !navigation{f.rect([r[0],r[1]+r[3]-1.,r[2],1.],t.rule);}
    let inset=if navigation{4.}else{(r[2]*0.10).clamp(4.,12.)};
    let available=(r[2]-2.*inset).max(1.);
    let size=(14.*available/measured(text,14.).max(1.)).clamp(10.,14.);
    let x=if navigation{r[0]+(r[2]-measured(text,size)).max(0.)/2.}else{r[0]+inset};
    typography::draw(f,x,r[1]+r[3]*0.5+size*0.34,size,text,ink,available,Face::Sans);
    let label=match text{"<"=>"Previous page",">"=>"Next page",other=>other};
    f.semantic(r,"button",label,Some(action.clone()));
    f.hits.push(Hit{rect:r,action});
}
fn footer(f:&mut Frame,x:f32,w:f32,h:f32,t:Theme,page:Option<(usize,usize)>,s:&Session){
    let y=h-48.;
    f.rect([x,y-8.,w,1.],t.rule);
    let buttons=if w<300.{70.}else if w<430.{84.}else{92.};
    action_button(f,[x,y,buttons,32.],"Contents",json!({"method":"contents"}),t);
    action_button(f,[x+w-buttons,y,buttons,32.],"Inspect",json!({"method":"presentation","mode":"inspect"}),t);
    if let Some((at,total))=page{
        let mid=x+w/2.;
        if w>=350.{
            if at>0 {action_button(f,[mid-68.,y,30.,32.],"<",json!({"method":"publicationPage","page":at-1}),t);}
            if at+1<total{action_button(f,[mid+38.,y,30.,32.],">",json!({"method":"publicationPage","page":at+1}),t);}
            let label=format!("{} / {}",at+1,total);
            let tw=measured(&label,12.);
            f.text(mid-tw/2.,y+21.,12.,&label,t.muted,76.);
        }else{
            if at>0{action_button(f,[mid-55.,y,24.,32.],"<",json!({"method":"publicationPage","page":at-1}),t);}
            if at+1<total{action_button(f,[mid+31.,y,24.,32.],">",json!({"method":"publicationPage","page":at+1}),t);}
            let label=format!("{}/{}",at+1,total);let tw=measured(&label,12.);
            f.text(mid-tw/2.,y+21.,12.,&label,t.muted,62.);
        }
    }
    let _=s;
}
fn image_info<'a>(env:&'a Environment,b:&Value)->Result<(&'a crate::Package,&'a str,String,u64,u32,u32)> {
    let source=string(b,"source")?;
    let (owner,_)=source.split_once('/').ok_or("E_SCOPE")?;
    let o=env.resolve(env.root_id(),source)?;
    let v=&o["value"];
    if v["mime"]!="image/png"{return Err("E_CAPABILITY: publication PNG".into());}
    let resource=string(v,"resource")?;
    let (p,rev,m)=env.snapshot(owner)?;
    let size=m["resources"][resource]["size"].as_u64().filter(|n|*n>=24&&*n<=16<<20).ok_or("E_LIMIT: illustration bytes")?;
    let mut head=vec![];p.range(rev,resource,0,24,&mut head)?;
    let width=u32::from_be_bytes(head[16..20].try_into()?);let height=u32::from_be_bytes(head[20..24].try_into()?);
    if &head[..8]!=b"\x89PNG\r\n\x1a\n"||&head[12..16]!=b"IHDR"||width.checked_mul(height).is_none_or(|n|n==0||n>4_194_304){
        return Err("E_LIMIT: illustration dimensions".into());
    }
    Ok((p,rev,resource.to_owned(),size,width,height))
}
pub(super) fn image(s:&Session,env:&Environment,f:&mut Frame,b:&Value,r:[f32;4])->Result<()> {
    let (p,rev,resource,size,width,height)=image_info(env,b)?;
    let mut bytes=vec![];p.range(rev,&resource,0,size,&mut bytes)?;
    let pix=Pixmap::decode_png(&bytes)?;
    let scale=(r[2]/width as f32).min(r[3]/height as f32);
    let transform=Transform::from_scale(scale,scale).post_translate(r[0]+(r[2]-width as f32*scale)/2.,r[1]+(r[3]-height as f32*scale)/2.);
    f.pixels.draw_pixmap(0,0,pix.as_ref(),&tiny_skia::PixmapPaint::default(),transform,None);
    let _=s;
    Ok(())
}
fn visit_record_items(headers:&[String],records:&[Value],capacity:f32,mut visit:impl FnMut(Item)->Result<()>)->Result<()>{
    let per=(((capacity-35.)/27.).floor().max(1.) as usize).min(40);
    if records.is_empty(){visit(Item::Table(headers.to_vec(),vec![],33.))?;}
    for group in records.chunks(per){
        let visible=group.iter().map(|row|headers.iter().map(|k|plain(&row[k]).unwrap_or_else(|_|"—".into())).collect()).collect();
        visit(Item::Table(headers.to_vec(),visible,(group.len() as f32+1.)*27.+6.))?;
    }
    Ok(())
}
fn result_items(items:&mut Vec<Item>,b:&Value,result:&Value,width:f32,capacity:f32,size:f32,t:Theme)->Result<()>{
    match b["resultProjection"].as_str(){
        Some("contours")=>{
            let contours:Vec<Vec<[i64;2]>>=serde_json::from_value(result.clone())?;
            if contours.is_empty()||contours.len()>24||contours.iter().any(|p|p.len()<3||p.len()>256||p.iter().flatten().any(|n|n.abs_diff(0)>1_000_000)){return Err("E_LIMIT: contour projection".into());}
            let count=if width>=500.{3}else if width>=285.{2}else{1};
            let cell=(width-12.*(count-1) as f32)/count as f32;
            let height=(cell*0.88+20.).min(285.).min(capacity).max(45.);
            for (i,group) in contours.chunks(count).enumerate(){
                items.push(Item::Contours(group.to_vec(),format!("{} · group {}",b["alt"].as_str().unwrap_or("Generated contours"),i+1),i*count,height));
            }
        }
        Some("mesh")=>{
            items.push(Item::Mesh(result.clone(),b["alt"].as_str().unwrap_or("Generated mesh").into(),(width*0.68).min(320.).min(capacity).max(60.)));
        }
        Some("records")=>return Err("E_SCOPE: record projection requires the paged visitor".into()),
        _=>{
            let text=plain(result).unwrap_or_else(|_|"Structured result available through the computational layer.".into());
            add_text(items,&text,size+6.,width,t.accent,12.);
        }
    }
    Ok(())
}
fn build(s:&Session,env:&Environment,o:&Value,width:f32,capacity:f32,t:Theme,c:&AtomicBool)->Result<(Vec<Item>,usize,usize)>{
    let v=&o["value"];let mut window=PageWindow::new(s.publication_page,capacity);
    let mut items=vec![];let shaping=std::cell::Cell::new(s.scene_budget.fragment_work);
    let scale=s.text_scale as f32/100.;
    let title_size=((width*0.086).clamp(24.,42.)*scale).min(capacity/2.5);
    let body_size=((width*0.043).clamp(14.,18.)*scale).min(capacity/3.);
    if let Some(kicker)=v["kicker"].as_str().filter(|v|!v.is_empty()){
        let at=items.len();add_style(&mut items,kicker,(title_size*0.32).max(11.),width,t.accent,7.,Face::Sans,"heading");mark_prose(s,o,&mut items[at..],"/value/kicker");
    }
    if let Some(title)=v["title"].as_str().filter(|v|!v.is_empty()){
        let at=items.len();add_style(&mut items,title,title_size,width,t.ink,8.,Face::Serif,"heading");mark_prose(s,o,&mut items[at..],"/value/title");
    }
    if let Some(subtitle)=v["subtitle"].as_str().filter(|v|!v.is_empty()){
        let at=items.len();add_style(&mut items,subtitle,body_size+1.,width,t.muted,9.,Face::Italic,"text");mark_prose(s,o,&mut items[at..],"/value/subtitle");
    }
    let body_face=if v["typography"]=="sans"{Face::Sans}else{Face::Serif};
    items.push(Item::Rule);
    window.extend(std::mem::take(&mut items))?;
    let blocks=v["blocks"].as_array().ok_or("E_TYPE: publication blocks")?;
    for (i,b) in blocks.iter().enumerate(){
        check(c)?;
        // The ordinary authored prose route must use the complete native
        // line visitor; never the legacy 1024-line/paragraph preview.
        if is_prose(&b["kind"]){
            let mut text=std::borrow::Cow::Borrowed(string(b,"text")?);
            let (size,color,gap,face,role)=match string(b,"kind")?{
                "heading"=>(body_size+5.,t.accent,9.,Face::Serif,"heading"),
                "lead"=>(body_size+3.,t.ink,14.,body_face,"text"),
                "paragraph"|"body"=>(body_size,t.ink,13.,body_face,"text"),
                "bullet"=>{text=std::borrow::Cow::Owned(format!("• {}",text));(body_size,t.ink,8.,Face::Sans,"text")},
                "quote"=>{text=std::borrow::Cow::Owned(format!("“{}”",text));(body_size+2.,t.accent,14.,Face::Italic,"text")},
                "caption"=>(body_size-3.,t.muted,12.,Face::Sans,"text"),
                _=>return Err("E_TYPE: prose kind".into()),
            };
            let path=format!("/value/blocks/{i}/text");
            let action=prose_context(s,o,&path).ok().map(|_|json!({"method":"contextText","part":path,"expected":s.revision}));
            let height=size*if face==Face::Sans{1.42}else{1.57};
            typography::visit_native_lines(&text,size,width,face,c,&|work|{
                shaping.set(shaping.get().checked_sub(work).ok_or("E_RESOURCE_EXHAUSTED: publication shaping work")?);Ok(())
            },&mut|line|window.push(if let Some(action)=&action{Item::Prose(line.to_owned(),size,color,height,face,role,action.clone())}
                else{Item::Text(line.to_owned(),size,color,height,face,role)}))?;
            window.push(Item::Gap(gap))?;continue;
        }
        let at=items.len();
        let result=(||->Result<()>{
            match string(b,"kind")?{
                "formula"=>{
                    let text=string(b,"text")?.to_owned();
                    let fraction=match (b.get("numerator"),b.get("denominator")){
                        (None,None)=>None,
                        (Some(n),Some(d))=>Some((n.as_str().ok_or("E_TYPE: numerator")?.to_owned(),
                            d.as_str().ok_or("E_TYPE: denominator")?.to_owned())),
                        _=>return Err("E_TYPE: complete fraction required".into()),
                    };
                    let height=if fraction.is_some(){92.}else{58.};
                    items.push(Item::Formula(text,fraction,height));
                }
                "divider"=>items.push(Item::Rule),
                "object"|"link"=>{
                    let (p,id)=string(b,"target")?.split_once('/').ok_or("E_SCOPE")?;
                    if s.manifest["id"]!=p||s.manifest["objects"].get(id).is_none(){return Err("E_SCOPE: local link".into());}
                    items.push(Item::Button(string(b,"label")?.to_owned(),json!({"method":"select","id":id})));
                }
                "binding"=>{
                    let (_,value)=bound(env,b)?;
                    let label=b["label"].as_str().unwrap_or("Value").to_owned();
                    let value=plain(&value)?;
                    let action=context_info(s,b).ok().map(|_|json!({"method":"contextSelect","block":i,"expected":s.revision}));
                    // A long value remains a wrapped reading block, not a clipped scalar widget.
                    if measured(&value,body_size+1.)>width*0.58 || value.contains('\n') || scale>1.35{
                        add_text(&mut items,&label,body_size-2.,width,t.muted,2.);
                        add_text(&mut items,&value,body_size+1.,width,t.ink,5.);
                        if let Some(action)=action{items.push(Item::Button("Edit selected value".into(),action));}
                    }else{
                        items.push(Item::Binding(label,value,action,52.));
                    }
                }
                "image"=>{
                    let (_,_,_,_,iw,ih)=image_info(env,b)?;
                    let maximum=b["height"].as_u64().unwrap_or(420).clamp(80,600) as f32;
                    let natural=width*ih as f32/iw as f32;
                    let height=natural.min(maximum).min((capacity-20.).max(25.)).max(25.);
                    items.push(Item::Image(b.clone(),height+8.));
                }
                "series"=>{
                    let (_,data)=bound(env,b)?;
                    let samples=data.as_array().filter(|a|(2..=4096).contains(&a.len())).ok_or("E_TYPE: series")?.iter()
                        .map(|n|n.as_i64().ok_or("E_TYPE: integer series")).collect::<std::result::Result<Vec<_>,_>>()?;
                    items.push(Item::Series(samples,160f32.min(capacity-12.).max(25.)));
                }
                "table"=>{
                    let (_,data)=bound(env,b)?;
                    let rows=data.as_array().ok_or("E_TYPE: records")?;
                    let headers=b["columns"].as_array().filter(|a|(1..=6).contains(&a.len())).ok_or("E_TYPE: table columns")?
                        .iter().map(|v|v.as_str().map(str::to_owned).ok_or("E_TYPE: column")).collect::<std::result::Result<Vec<_>,_>>()?;
                    visit_record_items(&headers,rows,capacity,|item|{check(c)?;window.push(item)})?;
                }
                "columns"=>{
                    let parts=b["columns"].as_array().filter(|a|(2..=3).contains(&a.len())).ok_or("E_TYPE: editorial columns")?;
                    let wide=width>=530.&&scale<=1.35;
                    let cw=if wide{(width-20.*(parts.len()-1) as f32)/parts.len() as f32}else{width};
                    let mut group=vec![];
                    for part in parts{
                        let mut column=vec![];
                        add_style(&mut column,string(part,"heading")?,body_size+3.,cw,t.accent,7.,Face::Serif,"heading");
                        add_style(&mut column,string(part,"text")?,body_size,cw,t.ink,10.,body_face,"text");
                        group.push(column);
                    }
                    let height=group.iter().map(|col|col.iter().map(Item::height).sum::<f32>()).fold(0.,f32::max);
                    if wide&&height<=capacity{items.push(Item::Columns(group,height));}
                    else{for col in group{items.extend(col);}}
                }
                "editor"=>{
                    if let Ok(d)=editor(s,b){
                        let can_edit=s.require_root_write().is_ok()&&s.branch=="main";
                        if can_edit{items.push(Item::Button(d["title"].as_str().unwrap_or("Edit parameters").into(),json!({"method":"editorPrompt","block":i,"expected":s.revision})));}
                        for field in d["fields"].as_array().ok_or("E_INTERNAL")?{
                            let label=field["label"].as_str().unwrap_or("Value").to_owned();
                            let value=plain(&field["value"])?;
                            if can_edit&&field["kind"]=="integer"&&width>=210.&&scale<=1.35{
                                let adjust=|direction:i32|json!({"method":"editorAdjust","block":i,"field":field["name"],"direction":direction,"expected":s.revision});
                                items.push(Item::Stepper(label,value,adjust(-1),adjust(1),58.));
                            }else{
                                add_text(&mut items,&format!("{label}  ·  {value}"),body_size-1.,width,t.ink,4.);
                                if can_edit&&field["kind"]=="integer"{
                                    let controls=[("Decrease",-1),("Increase",1)].iter().map(|(verb,direction)|
                                        vec![Item::Button(format!("{verb} {label}"),json!({"method":"editorAdjust","block":i,"field":field["name"],"direction":direction,"expected":s.revision}))]).collect();
                                    items.push(Item::Columns(controls,42.));
                                }
                            }
                        }
                    }else{add_text(&mut items,"Parameter declaration unavailable.",body_size-2.,width,t.muted,10.);}
                }
                "revision"=>{
                    let (d,_)=revision_action(s,b)?;
                    add_text(&mut items,string(&d,"description")?,body_size,width,t.ink,6.);
                    if s.require_root_write().is_ok()&&s.branch=="main"{
                        if s.context["kind"]=="revision"&&s.context["selected"]==s.selected&&s.context["block"]==i&&s.context["revision"]==s.revision{
                            add_text(&mut items,&format!("Review: {} changes; {} dependent objects; {} checks passed.",s.context["changed"],s.context["affected"],s.context["evaluations"]),body_size-2.,width,t.muted,8.);
                            items.push(Item::Button("Apply reviewed revision".into(),json!({"method":"revisionApply","block":i,"expected":s.revision,"preview":s.context["preview"]})));
                            items.push(Item::Button("Cancel revision".into(),json!({"method":"revisionCancel","expected":s.revision})));
                        }else{
                            items.push(Item::Button(string(&d,"title")?.to_owned(),json!({"method":"revisionPreview","block":i,"expected":s.revision})));
                        }
                    }
                }
                "tool"=>{
                    let label=b["label"].as_str().unwrap_or("Run demonstration");
                    items.push(Item::Button(label.into(),json!({"method":"publicationRun","block":i,"expected":s.revision})));
                    if let Some(result)=s.publication_results.get(&i){
                        let mut label=vec![];
                        add_text(&mut label,b["resultLabel"].as_str().unwrap_or("Result"),body_size-2.,width,t.muted,2.);
                        let label_height=label.iter().map(Item::height).sum::<f32>();
                        if b["resultProjection"]=="records"{
                            let headers=b["columns"].as_array().filter(|a|(1..=6).contains(&a.len())).ok_or("E_TYPE: result columns")?
                                .iter().map(|v|v.as_str().map(str::to_owned).ok_or("E_TYPE: column")).collect::<std::result::Result<Vec<_>,_>>()?;
                            let records=result.as_array().ok_or("E_TYPE: result records")?;
                            window.extend(std::mem::take(&mut items))?;
                            let mut prefix=Some(label);
                            visit_record_items(&headers,records,(capacity-label_height).max(40.),|item|{
                                check(c)?;
                                if let Some(mut prefix)=prefix.take(){
                                    let height=label_height+item.height();prefix.push(item);
                                    if height<=capacity{window.push(Item::Group(prefix,height))}else{window.extend(prefix)}
                                }else{window.push(item)}
                            })?;
                        }else{
                            let mut projection=vec![];
                            result_items(&mut projection,b,result,width,(capacity-label_height).max(40.),body_size,t)?;
                            let mut projected=projection.into_iter();
                            if let Some(first)=projected.next(){
                                let height=label_height+first.height();
                                label.push(first);
                                if height<=capacity{items.push(Item::Group(label,height));}else{items.extend(label);}
                            }
                            items.extend(projected);
                        }
                    }
                }
                _=>return Err("E_CAPABILITY: unsupported publication block".into()),
            }
            Ok(())
        })();
        if let Err(error)=result{
            if b["kind"]=="table"||(b["kind"]=="tool"&&b["resultProjection"]=="records")||c.load(Ordering::Relaxed){return Err(error);}
            items.truncate(at);add_text(&mut items,"This section is unavailable. See inspection for computational details.",body_size-2.,width,t.muted,8.);
        }
        window.extend(std::mem::take(&mut items))?;
    }
    window.finish()
}
// Scientific samples have tightly spaced and sometimes coincident projected
// points. Construct finite filled segments rather than delegating their
// subpixel stroke expansion to the backend's hairline antialias scanner.
fn plot_line(f:&mut Frame,points:&[[f32;2]],ink:Rgb){
    let radius=1.2f32;
    for segment in points.windows(2){
        let [a,b]=[segment[0],segment[1]];
        let (dx,dy)=(b[0]-a[0],b[1]-a[1]);
        let length=dx.hypot(dy);
        if !length.is_finite()||length<0.001{continue;}
        let (nx,ny)=(-dy*radius/length,dx*radius/length);
        f.path(&[[a[0]+nx,a[1]+ny],[b[0]+nx,b[1]+ny],[b[0]-nx,b[1]-ny],[a[0]-nx,a[1]-ny]],ink,true);
    }
    for p in points{
        f.rect([p[0]-radius,p[1]-radius,radius*2.,radius*2.],ink);
    }
}
fn draw_items(s:&Session,env:&Environment,f:&mut Frame,items:&[Item],x:f32,mut y:f32,w:f32,t:Theme,c:&AtomicBool)->Result<()> {
    for item in items{
        check(c)?;
        match item {
            Item::Text(line,size,color,ht,face,role)=>{
                typography::draw(f,x,y+size,*size,line,*color,w,*face);
                f.semantic([x,y,w,*ht],role,line,None);
            }
            Item::Prose(line,size,color,ht,face,role,action)=>{
                typography::draw(f,x,y+size,*size,line,*color,w,*face);
                f.semantic([x,y,w,*ht],role,line,Some(action.clone()));
                f.hits.push(Hit{rect:[x,y,w,*ht],action:action.clone()});
            }
            Item::Gap(_)=>(),
            Item::Rule=>f.rect([x,y+8.,w,1.],t.rule),
            Item::Button(label,action)=>action_button(f,[x,y+2.,w.min(360.),36.],label,action.clone(),t),
            Item::Binding(label,value,action,h)=>{
                let reserve=if action.is_some(){30.}else{0.};
                let label_w=(w*0.40).max(30.);
                typography::draw(f,x,y+19.,13.,label,t.muted,label_w,Face::Sans);
                let vx=x+label_w+8.;let vw=(w-label_w-8.-reserve).max(20.);
                let size=(18.*vw/measured(value,18.).max(1.)).clamp(10.,18.);
                typography::draw(f,vx,y+27.,size,value,t.ink,vw,Face::Serif);
                f.rect([x,y+*h-7.,w,1.],t.rule);
                let text=format!("{label}: {value}");
                if let Some(a)=action{
                    typography::draw(f,x+w-26.,y+26.,11.,"Edit",t.accent,26.,Face::Sans);
                    f.semantic([x,y,w,*h-6.],"button",&format!("Edit selected value: {text}"),Some(a.clone()));
                    f.hits.push(Hit{rect:[x,y,w,*h-6.],action:a.clone()});
                }else{f.semantic([x,y,w,*h-6.],"text",&text,None);}
            }
            Item::Stepper(label,value,minus,plus,h)=>{
                let label_w=(w-126.).max(20.);
                for (line_i,line) in typography::lines(label,13.,label_w,Face::Sans).into_iter().take(2).enumerate(){
                    typography::draw(f,x,y+17.+15.*line_i as f32,13.,&line,t.muted,label_w,Face::Sans);
                }
                let center=x+w-64.;
                let size=(18.*38./measured(value,18.).max(1.)).clamp(10.,18.);
                typography::draw(f,center-measured(value,size)/2.,y+29.,size,value,t.ink,40.,Face::Serif);
                for (left,symbol,verb,action) in [(x+w-120.,"−","Decrease",minus),(x+w-40.,"+","Increase",plus)]{
                    let r=[left,y+2.,40.,38.];
                    f.rect([left+3.,y+38.,34.,1.],t.rule);
                    typography::draw(f,left+(40.-measured(symbol,20.))/2.,y+29.,20.,symbol,t.accent,40.,Face::Sans);
                    f.semantic(r,"button",&format!("{verb} {label}"),Some(action.clone()));
                    f.hits.push(Hit{rect:r,action:action.clone()});
                }
                f.semantic([x,y,label_w,42.],"text",&format!("{label}: {value}"),None);
                f.rect([x,y+*h-7.,w,1.],t.rule);
            }
            Item::Formula(text,fraction,h)=>{
                let inset=12.;let available=(w-2.*inset).max(10.);
                f.rect([x,y+3.,2.,*h-10.],t.accent);
                if let Some((num,den))=fraction{
                    let size=(19.*available/measured(num,19.).max(measured(den,19.)).max(1.)).clamp(10.,19.);
                    let fw=measured(num,size).max(measured(den,size)).min(available);
                    let cx=x+w/2.;
                    typography::draw(f,cx-measured(num,size)/2.,y+27.,size,num,t.ink,available,Face::Serif);
                    f.rect([cx-fw/2.,y+35.,fw,1.],t.ink);
                    typography::draw(f,cx-measured(den,size)/2.,y+60.,size,den,t.ink,available,Face::Serif);
                    f.semantic([x,y,w,*h],"text",&format!("{text}: ({num}) / ({den})"),None);
                }else{
                    let size=(22.*available/measured(text,22.).max(1.)).clamp(10.,22.);
                    typography::draw(f,x+inset+(available-measured(text,size)).max(0.)/2.,y+32.,size,text,t.ink,available,Face::Serif);
                    f.semantic([x,y,w,*h],"text",text,None);
                }
            }
            Item::Image(b,h)=>{
                let available=image(s,env,f,b,[x,y,w,(*h-8.).max(1.)]).is_ok();
                if !available{f.text(x,y+20.,15.,"Illustration unavailable",t.muted,w);}
                f.semantic([x,y,w,*h],"image",if available{b["alt"].as_str().unwrap_or("Illustration: no alternative text authored")}else{"Illustration unavailable"},None);
            }
            Item::Series(values,h)=>{
                let min=*values.iter().min().ok_or("E_TYPE")? as f64;
                let max=*values.iter().max().ok_or("E_TYPE")? as f64;
                let label_width=measured(&format!("{}",min),11.).max(measured(&format!("{}",max),11.)).clamp(26.,(w*0.20).max(26.));
                let plot=[x+label_width+8.,y+13.,(w-label_width-16.).max(1.),(*h-38.).max(1.)];
                for i in 0..4{
                    let yy=plot[1]+plot[3]*i as f32/3.;
                    let tick=max-(max-min)*i as f64/3.;
                    f.rect([plot[0],yy,plot[2],1.],t.rule);
                    let label=if i==0||i==3{format!("{tick:.0}")}else{format!("{tick:.1}")};
                    f.text(x,yy+4.,11.,&label,t.muted,label_width);
                }
                f.rect([plot[0],plot[1],1.,plot[3]],t.rule);
                f.text(plot[0],y+*h-5.,11.,"1",t.muted,26.);
                let last=values.len().to_string();
                f.text((plot[0]+plot[2]-measured(&last,11.)).max(plot[0]),y+*h-5.,11.,&last,t.muted,36.);
                let points=values.iter().enumerate().map(|(i,n)|[
                    plot[0]+plot[2]*i as f32/(values.len()-1) as f32,
                    plot[1]+plot[3]*(1.-((*n as f64-min)/(max-min).max(1.)) as f32)
                ]).collect::<Vec<_>>();
                plot_line(f,&points,t.accent);
                f.semantic([x,y,w,*h],"chart",&format!("Line series, {} samples, minimum {}, maximum {}",values.len(),min,max),None);
            }
            Item::Columns(columns,_)=>{
                let gap=20.;let cw=(w-gap*(columns.len()-1) as f32)/columns.len() as f32;
                for (i,column) in columns.iter().enumerate(){draw_items(s,env,f,column,x+i as f32*(cw+gap),y,cw,t,c)?;}
            }
            Item::Mesh(mesh,alt,h)=>{
                f.rect([x,y,w,*h],t.surround);
                display_mesh(f,mesh,[x,y,w,*h],s.yaw)?;
                f.semantic([x,y,w,*h],"image",alt,None);
            }
            Item::Group(group,_)=>draw_items(s,env,f,group,x,y,w,t,c)?,
            Item::Contours(contours,alt,offset,h)=>{
                let gap=12.;let n=contours.len();let cw=(w-gap*(n-1) as f32)/n as f32;
                let max=contours.iter().flatten().flatten().map(|v|v.abs_diff(0)).max().unwrap_or(1).max(1) as f32;
                for (i,contour) in contours.iter().enumerate(){
                    let ox=x+i as f32*(cw+gap);let zoom=(cw-12.).min(*h-32.).max(1.)/(2.*max);
                    f.rect([ox,y,cw,*h-16.],t.rule);
                    f.rect([ox+1.,y+1.,cw-2.,*h-18.],t.surround);
                    let mut points=contour.iter().map(|p|[ox+cw/2.+p[0] as f32*zoom,y+(*h-16.)/2.-p[1] as f32*zoom]).collect::<Vec<_>>();
                    f.path(&points,t.accent,true);points.push(points[0]);f.path(&points,t.ink,false);
                    f.text(ox+5.,y+*h-2.,11.,&format!("{:02}",offset+i+1),t.muted,cw-10.);
                }
                f.semantic([x,y,w,*h],"image",alt,None);
            }
            Item::Table(headers,rows,_)=>{
                let cw=w/headers.len() as f32;
                for (j,key) in headers.iter().enumerate(){f.text(x+cw*j as f32+4.,y+19.,13.,key,t.accent,cw-8.);}
                f.rect([x,y+26.,w,1.],t.rule);
                f.semantic([x,y,w,27.],"heading",&headers.join(", "),None);
                for (i,row) in rows.iter().enumerate(){
                    let yy=y+27.+i as f32*27.;
                    for (j,cell) in row.iter().enumerate(){f.text(x+cw*j as f32+4.,yy+19.,14.,cell,t.ink,cw-8.);}
                    f.rect([x,yy+26.,w,1.],t.rule);
                    f.semantic([x,yy,w,27.],"text",&headers.iter().zip(row).map(|(k,v)|format!("{k}: {v}")).collect::<Vec<_>>().join(", "),None);
                }
            }
        }
        y+=item.height();
    }
    Ok(())
}
pub(super) fn render(s:&Session,width:u32,height:u32,c:&AtomicBool)->Result<Frame>{
    let mut f=Frame{pixels:Pixmap::new(width,height).ok_or("E_LIMIT")?,hits:vec![],semantics:vec![],diagnostic:None};
    let (w,h)=(width as f32,height as f32);
    let object=if s.selected.is_empty(){None}else{Some(s.package.object(&s.revision,&s.selected)?)};
    let v=object.as_ref().map(|o|&o["value"]).unwrap_or(&Value::Null);
    let publication=object.as_ref().is_some_and(|o|o["type"]=="core:representation"&&matches!(v["kind"].as_str(),Some("publication"|"page")));
    let t=theme(v);
    if publication||s.contents_open||object.as_ref().is_none_or(|o|o["type"]!="core:representation"){
        f.pixels.fill(Color::from_rgba8(t.surround[0],t.surround[1],t.surround[2],255));
        let paper=w.min(860.);
        let left=(w-paper)/2.;
        f.rect([left,0.,paper,h],t.paper);
        let margin=(paper*0.075).clamp(17.,62.);
        let x=left+margin;let span=paper-margin*2.;
        if s.contents_open {
            f.text(x,43.,25.,"Contents",t.ink,span);
            f.semantic([x,15.,span,40.],"heading","Contents",None);
            let mut y=62.;
            if s.writable&&s.revision==s.root&&s.branch=="main"{
                action_button(&mut f,[x,y,span,34.],"Request a modification",
                    json!({"method":"commandPrompt","expected":s.revision}),t);
                y+=42.;
                if s.manifest["parent"].is_string(){
                    action_button(&mut f,[x,y,span,34.],"Undo last change",json!({"method":"readerUndo","expected":s.revision}),t);y+=42.;
                }
                if !s.reader_redo.is_empty(){
                    action_button(&mut f,[x,y,span,34.],"Redo last change",json!({"method":"readerRedo","expected":s.revision}),t);y+=42.;
                }
            }
            let per=((h-y-92.)/40.).floor().max(1.) as usize;
            let requested=s.publication_page;
            let mut current=Vec::new();let mut selected=None;let mut last=Vec::new();let mut count=0usize;
            for id in s.manifest["objects"].as_object().ok_or("E_SCHEMA")?.keys(){
                check(c)?;
                let o=s.package.object(&s.revision,id)?;
                if o["type"]!="core:representation"{continue;}
                let Some(title)=o["value"]["title"].as_str() else{continue};
                let page=count/per;count=count.checked_add(1).ok_or("E_LIMIT: publication section count")?;
                // Once the requested page is retained, count subsequent
                // sections without storing their names or allocating pages.
                if selected.is_none(){
                    current.push((id.clone(),title.to_owned()));
                    if current.len()==per{
                        if page==requested{selected=Some(std::mem::take(&mut current));last.clear();}
                        else{last=std::mem::take(&mut current);}
                    }
                }
            }
            if count==0{
                f.text(x,85.,15.,"No authored sections.",t.muted,span);
                footer(&mut f,x,span,h,t,None,s);return Ok(f);
            }
            let total=count.div_ceil(per);let at=requested.min(total-1);
            let visible=selected.unwrap_or_else(||if current.is_empty(){last}else{current});
            for (id,title) in &visible{
                action_button(&mut f,[x,y,span,32.],title,json!({"method":"select","id":id}),t);y+=40.;
            }
            footer(&mut f,x,span,h,t,Some((at,total)),s);return Ok(f);
        }
        if !publication{
            f.text(x,45.,25.,"Asterion document",t.ink,span);
            f.semantic([x,15.,span,40.],"heading","Asterion document",None);
            add_fallback(&mut f,x,span,h,t,object.is_none());
            footer(&mut f,x,span,h,t,None,s);return Ok(f);
        }
        let env=s.env()?;
        let top=20.;let capacity=(h-top-68.).max(90.);
        let (page,at,total)=build(s,&env,object.as_ref().ok_or("E_INTERNAL")?,span,capacity,t,c)?;
        draw_items(s,&env,&mut f,&page,x,top,span,t,c)?;
        footer(&mut f,x,span,h,t,Some((at,total)),s);
        return Ok(f);
    }
    // Existing specialist projections remain native; their presentation does not
    // show object identifiers, schema or execution traces.
    f.pixels.fill(Color::from_rgba8(BG[0],BG[1],BG[2],255));
    let dark=Theme{paper:BG,ink:INK,muted:MUTED,accent:AQUA,rule:TILE,surround:BG};
    let x=(w*0.05).clamp(12.,44.);let span=w-2.*x;
    let (title_y,top)=if w<600.{(68.,84.)}else{(38.,52.)};
    f.text(x,title_y,25.,&s.presentation_title(),INK,if w<600.{span}else{(span-180.).max(20.)});
    if let Err(e)=project(s,&mut f,object.as_ref().ok_or("E_INTERNAL")?,[x,top,span,(h-top-118.).max(20.)],c){
        f.text(x,80.,15.,"This section is unavailable.",MUTED,span);
        f.diagnostic=Some(e.to_string());
    }
    // Specialist controls occupy the conventional bottom strip. Reading navigation
    // is kept above it instead of drawing over the existing controls.
    action_button(&mut f,[w-182.,6.,82.,27.],"Contents",json!({"method":"contents"}),dark);
    action_button(&mut f,[w-94.,6.,82.,27.],"Inspect",json!({"method":"presentation","mode":"inspect"}),dark);
    Ok(f)
}
fn add_fallback(f:&mut Frame,x:f32,w:f32,h:f32,t:Theme,empty:bool){
    if h>130.{
        let message=if empty{"This document is empty."}else{"No human-facing presentation was authored for this object."};
        f.text(x,82.,15.,message,t.muted,w);
        f.semantic([x,62.,w,28.],"text",message,None);
    }
}

#[cfg(test)]
mod publication_page_window_tests{
    use super::*;
    #[test]
    fn retains_late_page_without_resident_offscreen_pages(){
        let mut pages=PageWindow::new(4230,90.);
        for i in 0..4500{pages.push(Item::Binding(format!("row{i}"),String::new(),None,72.)).unwrap();}
        let (page,at,total)=pages.finish().unwrap();
        assert_eq!((at,total),(4230,4500));
        assert!(matches!(&page[..],[Item::Binding(label,_,_,_)] if label=="row4230"));
        let mut past_end=PageWindow::new(9999,90.);
        past_end.push(Item::Gap(8.)).unwrap();
        for i in 0..3{past_end.push(Item::Binding(format!("row{i}"),String::new(),None,72.)).unwrap();}
        let (page,at,total)=past_end.finish().unwrap();
        assert_eq!((at,total),(2,3));assert!(matches!(&page[..],[Item::Binding(label,_,_,_)] if label=="row2"));
    }
}
