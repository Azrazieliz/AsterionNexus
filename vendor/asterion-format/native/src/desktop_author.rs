//! Native staged workspace authoring. Structural editing is host UI; authority,
 //! persistence, validation and execution remain in the shared package runtime.
use super::{desktop_prompt::Prompt,workspace,Frame,Result,Session};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

const KINDS:[&str;12]=["text","binding","viewport","tool","relations","editor","revision","image","media","timeline","row","column"];
fn get_at<'a>(mut n:&'a Value,path:&[usize])->&'a Value{
    for i in path{n=&n["children"][*i];}n
}
fn get_at_mut<'a>(mut n:&'a mut Value,path:&[usize])->&'a mut Value{
    for i in path{n=&mut n["children"][*i];}n
}
fn scalar(name:&str,label:&str,value:Value,kind:&str)->Value{json!({"name":name,"label":label,"value":value,"kind":kind})}
fn text(name:&str,label:&str,value:&Value)->Value{scalar(name,label,json!(value.as_str().unwrap_or("")),"text")}
fn choice(name:&str,label:&str,value:&str,choices:&[&str])->Value{json!({"name":name,"label":label,"value":value,"kind":"choice","choices":choices})}
fn boolean(name:&str,label:&str,value:bool)->Value{scalar(name,label,json!(value),"boolean")}
fn optional_number(name:&str,label:&str,n:&Value)->Value{
    scalar(name,label,json!(n.as_u64().map(|n|n.to_string()).unwrap_or_default()),"text")
}
fn number(v:&Value,key:&str,min:u64,max:u64)->Result<Option<u64>>{
    let t=v[key].as_str().ok_or("E_TYPE: author field")?.trim();
    if t.is_empty(){return Ok(None);}
    let n=t.parse::<u64>().map_err(|_|format!("{key}: enter a whole number"))?;
    if !(min..=max).contains(&n){return Err(format!("{key}: expected {min}–{max}").into());}
    Ok(Some(n))
}
fn set_optional(o:&mut Value,key:&str,v:Value){
    if v.is_null()||v.as_str()==Some(""){o.as_object_mut().unwrap().remove(key);}else{o[key]=v;}
}
fn label(n:&Value)->String{n["title"].as_str().unwrap_or_else(||n["type"].as_str().unwrap_or("Component")).to_owned()}
pub struct DraftEditor{
    draft:Value,id:String,expected:String,existing:bool,home:bool,
    section:usize,path:Vec<usize>,page:usize,palette:bool,mode:String,counter:usize,
    preview:bool,pub error:Option<String>,
}
impl DraftEditor{
    pub fn open(s:&Session,new:bool)->Result<Self>{
        if !s.writable||s.revision!=s.root{return Err("E_PERMISSION: writable root required".into());}
        let current=if !new&&!s.selected.is_empty(){s.package.object(&s.revision,&s.selected).ok()}else{None};
        let current=current.filter(|o|o["type"]=="core:representation"&&o["value"]["kind"]=="workspace"&&o["value"]["version"]==1&&o["authority"]=="editable"&&o.get("schema").is_none());
        let (id,draft,existing)=if let Some(o)=current{
            workspace::validate(&o["value"])?;
            (o["id"].as_str().ok_or("E_TYPE: workspace ID")?.to_owned(),o["value"].clone(),true)
        }else{
            let id=(1..).map(|i|format!("Workspace{i}")).find(|id|s.manifest["objects"].get(id).is_none()).ok_or("E_LIMIT: ID")?;
            (id,json!({"version":1,"kind":"workspace","title":"New workspace","navigation":"tabs","sections":[{"id":"Section0","title":"Overview","layout":{"id":"Layout0","type":"column","children":[{"id":"Node0","type":"text","title":"Notes","text":"Enter the content here.","editable":true}]}}]}),false)
        };
        Ok(Self{draft,id,expected:s.revision.clone(),existing,home:false,section:0,path:vec![],page:0,palette:false,mode:String::new(),counter:1,preview:false,error:None})
    }
    fn root(&self)->&Value{&self.draft["sections"][self.section]["layout"]}
    fn root_mut(&mut self)->&mut Value{&mut self.draft["sections"][self.section]["layout"]}
    fn node(&self)->&Value{get_at(self.root(),&self.path)}
    fn node_mut(&mut self)->&mut Value{let path=self.path.clone();get_at_mut(self.root_mut(),&path)}
    fn section_count(&self)->usize{self.draft["sections"].as_array().unwrap().len()}
    fn fresh(&mut self,prefix:&str)->String{
        loop{let id=format!("{prefix}{}",self.counter);self.counter+=1;
            // A conservative textual collision check also protects imported IDs.
            if !self.draft.to_string().contains(&format!("\"{id}\"")){return id;}
        }
    }
    fn component(&mut self,kind:&str)->Value{
        let id=self.fresh("Node");
        match kind{
            "text"=>json!({"id":id,"type":kind,"title":"Text","text":"","editable":true}),
            "row"|"column"=>{let child=self.component("text");json!({"id":id,"type":kind,"children":[child]})},
            "timeline"=>json!({"id":id,"type":kind,"title":"Timeline","duration":100,"stages":[{"title":"Start","tick":0},{"title":"End","tick":100}]}),
            "viewport"=>json!({"id":id,"type":kind,"title":"Viewport","projection":"text","source":""}),
            "tool"=>json!({"id":id,"type":kind,"title":"Operation","source":"","label":"Run operation"}),
            "binding"=>json!({"id":id,"type":kind,"title":"Value","source":"","path":"/value","editable":false}),
            _=>json!({"id":id,"type":kind,"title":kind,"source":""})
        }
    }
    fn prompt(&mut self,mode:&str,title:&str,fields:Vec<Value>)->Result<Option<Prompt>>{
        self.mode=mode.to_owned();
        Prompt::from_receipt(&json!({"editorPrompt":{"title":title,"node":"draft","revision":self.expected,"fields":fields}}))
    }
    fn properties(&mut self)->Result<Option<Prompt>>{
        let n=self.node();let kind=n["type"].as_str().ok_or("E_TYPE")?;
        let mut fields=vec![optional_number("weight","Relative weight (blank = automatic)",&n["weight"])];
        if matches!(kind,"row"|"column"){
            fields.insert(0,choice("type","Arrangement",kind,&["row","column"]));
            fields.push(optional_number("breakpoint","Row breakpoint (blank = automatic)",&n["breakpoint"]));
        }else{
            fields.insert(0,text("title","Component title",&n["title"]));
            fields.push(optional_number("minHeight","Minimum height (blank = automatic)",&n["minHeight"]));
            if kind=="text"{fields.push(text("text","Text content",&n["text"]));}
            if matches!(kind,"text"|"binding"){fields.push(boolean("editable","Allow contextual editing",n["editable"]==true));}
            if !matches!(kind,"text"|"timeline"){fields.push(text("source","Source address (package/object)",&n["source"]));}
            if matches!(kind,"binding"|"viewport"){fields.push(text("path","Value path (blank = /value)",&n["path"]));}
            if kind=="tool"{fields.push(text("label","Operation button label",&n["label"]));}
            if kind=="viewport"{
                fields.push(choice("projection","Projection",n["projection"].as_str().unwrap_or("text"),&["mesh","series","text","records"]));
                fields.push(boolean("live","Live computation",n["live"]==true));
                fields.push(text("from","Operation result node (optional)",&n["from"]));
                fields.push(text("clock","Clock input name (optional)",&n["clock"]));
            }
            if matches!(kind,"image"|"media"){fields.push(text("alt","Image description",&n["alt"]));}
            if kind=="timeline"{fields.push(optional_number("duration","Duration in ticks",&n["duration"]));}
        }
        self.prompt("node","Configure component",fields)
    }
    pub fn apply_fields(&mut self,q:&Value)->Result<()>{
        if q["expected"]!=self.expected{return Err("E_CONFLICT: stale draft".into());}
        let v=&q["values"];
        match self.mode.as_str(){
            "workspace"=>{
                let title=v["title"].as_str().filter(|s|!s.trim().is_empty()).ok_or("Enter a workspace title")?;
                self.draft["title"]=json!(title);self.draft["navigation"]=v["navigation"].clone();self.home=v["home"]==true;
            }
            "section"=>{
                if v["title"].as_str().is_none_or(|s|s.trim().is_empty()){return Err("Enter a section title".into());}
                self.draft["sections"][self.section]["title"]=v["title"].clone();
            }
            "node"=>{
                let mut n=self.node().clone();
                for (key,value) in v.as_object().ok_or("E_TYPE: fields")?{
                    match key.as_str(){
                        "weight"|"minHeight"|"breakpoint"|"duration"=>{
                            let (min,max)=match key.as_str(){"weight"=>(1,16),"minHeight"=>(42,1000),"breakpoint"=>(260,1800),_=>(1,1_000_000)};
                            set_optional(&mut n,key,number(v,key,min,max)?.map_or(Value::Null,|x|json!(x)));
                        }
                        "source"|"path"|"from"|"clock"|"alt"=>set_optional(&mut n,key,value.clone()),
                        _=>n[key]=value.clone()
                    }
                }
                if n["type"]=="viewport"{
                    if n["live"]==true&&n["source"].as_str().is_none(){return Err("Choose a live operator source".into());}
                    if n.get("source").is_some(){n.as_object_mut().unwrap().remove("from");}
                }
                *self.node_mut()=n;
            }
            "advanced"=>{
                let raw=v["properties"].as_str().ok_or("E_TYPE: properties")?;
                let mut props:Value=serde_json::from_str(raw)?;
                let m=props.as_object_mut().ok_or("Enter a JSON object of component properties")?;
                if ["id","type","children"].iter().any(|k|m.contains_key(*k)){return Err("Structural identity and children are edited in the visual tree".into());}
                let n=self.node();
                for key in ["id","type","children"]{if let Some(x)=n.get(key){m.insert(key.to_owned(),x.clone());}}
                *self.node_mut()=props;
            }
            _=>return Err("E_SCOPE: draft field mode".into())
        }
        self.error=None;Ok(())
    }
    pub fn action(&mut self,q:&Value)->Result<Option<Prompt>>{
        self.error=None;
        let method=q["method"].as_str().ok_or("E_TYPE: author action")?;
        match method{
            "draftWorkspace"=>{
                let fields=vec![text("title","Workspace title",&self.draft["title"]),choice("navigation","Navigation",self.draft["navigation"].as_str().unwrap_or("tabs"),&["tabs","sidebar"]),boolean("home","Set as document opening representation",self.home)];
                return self.prompt("workspace","Workspace properties",fields)
            }
            "draftSection"=>{let field=text("title","Section title",&self.draft["sections"][self.section]["title"]);return self.prompt("section","Section properties",vec![field]);}
            "draftSectionMove"=>{
                let next=(self.section as i64+q["direction"].as_i64().unwrap_or(0)).clamp(0,self.section_count()as i64-1)as usize;
                self.draft["sections"].as_array_mut().unwrap().swap(self.section,next);self.section=next;
            }
            "draftSectionSelect"=>{
                let next=q["index"].as_u64().ok_or("E_TYPE")?as usize;
                if next>=self.section_count(){return Err("E_SCOPE: section".into());}
                self.section=next;self.path.clear();self.page=0;
            }
            "draftSectionAdd"=>{
                if self.section_count()>=128{return Err("Maximum 128 sections".into());}
                let id=self.fresh("Section");let layout=self.component("column");
                self.draft["sections"].as_array_mut().unwrap().push(json!({"id":id,"title":"New section","layout":layout}));
                self.section=self.section_count()-1;self.path.clear();self.page=0;
            }
            "draftSectionRemove"=>{
                if self.section_count()<=1{return Err("A workspace needs at least one section".into());}
                self.draft["sections"].as_array_mut().unwrap().remove(self.section);
                self.section=self.section.min(self.section_count()-1);self.path.clear();self.page=0;
            }
            "draftConfigure"=>return self.properties(),
            "draftAdvanced"=>{
                let mut props=self.node().clone();let m=props.as_object_mut().unwrap();
                for key in ["id","type","children"]{m.remove(key);}
                return self.prompt("advanced","Advanced component properties",vec![scalar("properties","Typed JSON properties (bindings, stages, ranges, columns, etc.)",json!(serde_json::to_string_pretty(&props)?),"text")]);
            }
            "draftParent"=>{self.path.pop();self.page=0;}
            "draftChild"=>{
                let i=q["index"].as_u64().ok_or("E_TYPE")?as usize;
                if self.node()["children"].as_array().is_none_or(|a|i>=a.len()){return Err("E_SCOPE: child".into());}
                self.path.push(i);self.page=0;
            }
            "draftPage"=>{self.page=q["offset"].as_u64().ok_or("E_TYPE")?as usize;}
            "draftPalette"=>{self.palette=true;}
            "draftPaletteCancel"=>{self.palette=false;}
            "draftAdd"=>{
                let kind=q["kind"].as_str().filter(|s|KINDS.contains(s)).ok_or("E_TYPE: component kind")?;
                if self.path.len()>=24{return Err("Maximum workspace depth".into());}
                if self.node()["children"].as_array().is_none_or(|a|a.len()>=64){return Err("Choose a container with available child slots".into());}
                let child=self.component(kind);let a=self.node_mut()["children"].as_array_mut().unwrap();let i=a.len();a.push(child);
                self.path.push(i);self.page=0;self.palette=false;
            }
            "draftWrap"=>{
                let kind=q["kind"].as_str().filter(|s|matches!(*s,"row"|"column")).ok_or("E_TYPE")?;
                let old=self.node().clone();let id=self.fresh("Layout");
                *self.node_mut()=json!({"id":id,"type":kind,"children":[old]});self.path.push(0);self.page=0;
            }
            "draftRemove"=>{
                let i=*self.path.last().ok_or("The section root cannot be removed")?;
                let parent=&self.path[..self.path.len()-1];
                if get_at(self.root(),parent)["children"].as_array().unwrap().len()<=1{return Err("Keep at least one child in a container".into());}
                self.path.pop();self.node_mut()["children"].as_array_mut().unwrap().remove(i);self.page=0;
            }
            "draftMove"=>{
                let i=*self.path.last().ok_or("Select a child component")?;let direction=q["direction"].as_i64().ok_or("E_TYPE")?;
                let parent=self.path[..self.path.len()-1].to_vec();
                let a=get_at_mut(self.root_mut(),&parent)["children"].as_array_mut().unwrap();
                let next=(i as i64+direction).clamp(0,a.len()as i64-1)as usize;a.swap(i,next);
                *self.path.last_mut().unwrap()=next;
            }
            "draftPreview"=>{workspace::validate(&self.draft)?;self.preview=true;}
            "draftBack"=>{self.preview=false;}
            _=>return Err("E_CAPABILITY: draft action".into())
        }
        Ok(None)
    }
    pub fn commit(&self,s:&mut Session,c:&AtomicBool)->Result<String>{
        workspace::validate(&self.draft)?;
        let mut q=json!({"method":"author","expected":self.expected});
        if self.existing{q["edits"]=json!([{"id":self.id,"value":self.draft}]);}
        else{q["objects"]=json!([{"id":self.id,"type":"core:representation","authority":"editable","refs":[],"value":self.draft}]);}
        if self.home{q["home"]=json!(self.id);}
        let r=s.request(&q,c)?;s.reading=true;s.select(&self.id)?;
        Ok(r["revision"].as_str().ok_or("E_TYPE: revision")?.to_owned())
    }
    fn preview_frame(&self,s:&mut Session,w:u32,h:u32,c:&AtomicBool)->Result<Frame>{
        // Render the actual draft tree over the pinned package, with no executable
        // controls, mutation authority or previously activated live components.
        let old=(s.writable,s.workspace_section,s.workspace_scroll);let transport=s.workspace_transport.take();
        s.writable=false;s.workspace_section=self.section;s.workspace_scroll=0;
        let live=std::mem::take(&mut s.workspace_live);let results=std::mem::take(&mut s.workspace_results);
        let trails=std::mem::take(&mut s.workspace_trails);let pages=std::mem::take(&mut s.workspace_pages);
        let result=workspace::render(s,&self.draft,w,h,c);
        (s.writable,s.workspace_section,s.workspace_scroll)=old;s.workspace_live=live;s.workspace_results=results;s.workspace_trails=trails;s.workspace_pages=pages;s.workspace_transport=transport;
        let mut f=result?;f.hits.clear();for n in &mut f.semantics{n.action=None;}
        f.button([w as f32-145.,8.,135.,32.],"Back to editor",json!({"method":"draftBack"}));Ok(f)
    }
    pub fn render(&self,s:&mut Session,f:&mut Frame,c:&AtomicBool)->Result<()>{
        let(w,h)=(f.pixels.width()as f32,f.pixels.height()as f32);
        if self.preview{*f=self.preview_frame(s,w as u32,h as u32,c)?;return Ok(());}
        f.hits.clear();f.semantics.clear();f.pixels.fill(tiny_skia::Color::from_rgba8(20,29,39,255));
        let ink=[230,238,240];let quiet=[153,179,187];
        f.text(16.,30.,20.,"Workspace authoring",ink,w-28.);
        if w<620.||h<400.{
            f.text(16.,62.,14.,"Resize to at least 620 × 400 to edit.",quiet,w-30.);
            f.button([16.,h-44.,100.,32.],"Cancel",json!({"method":"draftCancel"}));return Ok(());
        }
        f.text(16.,52.,13.,&format!("{} · draft based on {}",self.id,&self.expected[..8]),quiet,w-30.);
        f.button([w-110.,12.,94.,32.],"Save",json!({"method":"draftSave"}));
        f.button([w-218.,12.,98.,32.],"Cancel",json!({"method":"draftCancel"}));
        f.button([w-326.,12.,98.,32.],"Preview",json!({"method":"draftPreview"}));
        let left=(w*0.34).clamp(196.,320.);let rx=left+22.;let rw=w-rx-14.;
        f.rect([12.,68.,left-8.,h-120.],[26,38,49]);f.rect([rx,68.,rw,h-120.],[26,38,49]);
        f.button([22.,78.,left-28.,32.],"Workspace properties",json!({"method":"draftWorkspace"}));
        let sec=&self.draft["sections"][self.section];
        f.text(22.,132.,15.,&format!("Section {} / {}",self.section+1,self.section_count()),ink,left-28.);
        f.text(22.,154.,14.,sec["title"].as_str().unwrap_or("Section"),quiet,left-28.);
        let half=(left-34.)/2.;
        if self.section>0{f.button([22.,166.,half,30.],"Previous",json!({"method":"draftSectionSelect","index":self.section-1}));}
        if self.section+1<self.section_count(){f.button([28.+half,166.,half,30.],"Next",json!({"method":"draftSectionSelect","index":self.section+1}));}
        f.button([22.,204.,left-28.,30.],"Section properties",json!({"method":"draftSection"}));
        f.button([22.,242.,left-28.,30.],"Add section",json!({"method":"draftSectionAdd"}));
        if self.section_count()>1{
            f.button([22.,280.,left-28.,30.],"Remove section",json!({"method":"draftSectionRemove"}));
            if self.section>0{f.button([22.,318.,half,30.],"Move up",json!({"method":"draftSectionMove","direction":-1}));}
            if self.section+1<self.section_count(){f.button([28.+half,318.,half,30.],"Move down",json!({"method":"draftSectionMove","direction":1}));}
        }
        let x=rx+10.;let usable=rw-20.;
        if self.palette{
            f.text(x,93.,16.,"Add a reusable component",ink,usable);
            let bw=(usable-8.)/2.;
            for(i,kind)in KINDS.iter().enumerate(){f.button([x+(i%2)as f32*(bw+8.),104.+(i/2)as f32*36.,bw,30.],kind,json!({"method":"draftAdd","kind":kind}));}
            f.button([x,326.,usable,30.],"Back to tree",json!({"method":"draftPaletteCancel"}));
        }else{
            let n=self.node();let kind=n["type"].as_str().unwrap_or("component");
            f.text(x,91.,16.,&format!("{} · {}",kind,label(n)),ink,usable);
            f.text(x,111.,12.,&format!("Depth {} · {}",self.path.len(),n["id"].as_str().unwrap_or("")),quiet,usable);
            let bw=(usable-8.)/2.;
            f.button([x,120.,bw,30.],"Configure",json!({"method":"draftConfigure"}));
            f.button([x+bw+8.,120.,bw,30.],"Advanced properties",json!({"method":"draftAdvanced"}));
            f.button([x,158.,bw,30.],"Wrap in row",json!({"method":"draftWrap","kind":"row"}));
            f.button([x+bw+8.,158.,bw,30.],"Wrap in column",json!({"method":"draftWrap","kind":"column"}));
            if !self.path.is_empty(){
                f.button([x,196.,bw,30.],"Parent",json!({"method":"draftParent"}));
                f.button([x+bw+8.,196.,bw,30.],"Remove component",json!({"method":"draftRemove"}));
                f.button([x,234.,bw,30.],"Move up",json!({"method":"draftMove","direction":-1}));
                f.button([x+bw+8.,234.,bw,30.],"Move down",json!({"method":"draftMove","direction":1}));
            }
            if let Some(children)=n["children"].as_array(){
                f.button([x,272.,usable,30.],"Add component",json!({"method":"draftPalette"}));
                let limit=((h-398.)/33.).floor().max(1.)as usize;
                let start=self.page.min(children.len()-1);let end=(start+limit).min(children.len());
                for(i,child)in children[start..end].iter().enumerate(){
                    f.button([x,310.+i as f32*33.,usable,28.],&format!("{} · {}",start+i+1,label(child)),json!({"method":"draftChild","index":start+i}));
                }
                let y=h-82.;
                if start>0{f.button([x,y,bw,28.],"Earlier children",json!({"method":"draftPage","offset":start.saturating_sub(limit)}));}
                if end<children.len(){f.button([x+bw+8.,y,bw,28.],"More children",json!({"method":"draftPage","offset":end}));}
            }
        }
        f.text(16.,h-23.,13.,self.error.as_deref().unwrap_or("Draft changes are local until Save. Tab selects controls; Escape discards the draft."),if self.error.is_some(){[255,160,132]}else{quiet},w-32.);
        Ok(())
    }
}
