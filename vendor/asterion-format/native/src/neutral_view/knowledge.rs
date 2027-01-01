//! Readable contextual knowledge within the prescribed derivative surfaces.
//! The layout follows the selected native proposition, including its values,
//! relations, evidence and bound operations. It does not create a second
//! knowledge authority or flatten scientific/structural values into a prompt.
use super::{action,body,check,label,object,select_action,text,Frame,Face,Result,ACCENT,INK,MUTED};
use super::media::{Grant,MemoryScope};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn title(key:&str)->String{
    match key{
        "taxonomyIds"=>"Canonical identifiers".into(),"minimum"|"min"=>"Minimum".into(),"maximum"|"max"=>"Maximum".into(),
        "requirements"=>"Requirements".into(),"dependencies"=>"Dependencies".into(),"variation"=>"Permitted variation".into(),
        "verification"=>"Verification".into(),"featureRelations"=>"Related knowledge".into(),"correspondence"=>"Corresponding representations".into(),
        _=>{let mut result=String::new();for (i,c) in key.chars().enumerate(){if c=='_'||c=='-'{result.push(' ');}else if c.is_uppercase()&&i>0{result.push(' ');result.push(c.to_ascii_lowercase());}else if i==0{result.extend(c.to_uppercase());}else{result.push(c);}}result}
    }
}
fn construction(key:&str)->bool{
    matches!(key,"chunks"|"resource"|"media"|"source"|"format"|"mime"|"vertices"|"positions"|"triangles"|"faces"|"normals"|"tangents"|"uvs"|"uvSets"|"paths"|"regions"|"layers"|"packets"|"samples"|"frames"|"parameters"|"semanticBindings"|"representation"|"width"|"height"|"extent")
}
struct Layout<'a,'b>{snapshot:&'a Value,frame:&'a mut Frame,cancel:&'a AtomicBool,y:f32,width:f32,items:usize,characters:usize,grant:Grant<'b>,retained:Vec<MemoryScope<'b>>}
impl Layout<'_,'_>{
    fn charge(&mut self,characters:usize)->Result<()>{
        self.items=self.items.checked_add(1).ok_or("E_LIMIT: contextual knowledge entry arithmetic")?;
        self.characters=self.characters.checked_add(characters).ok_or("E_LIMIT: contextual knowledge text extent")?;self.grant.charge((characters as u64).div_ceil(4)+1)?;check(self.cancel)
    }
    fn button(&mut self,rect:[f32;4],caption:&str,request:Value)->Result<()>{
        let retention=crate::native_program::value_bytes(&request,self.grant.memory(),0)?.checked_mul(3).and_then(|n|n.checked_add(caption.len()as u64*2)).and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: contextual action memory")?;
        self.retained.push(self.grant.hold(retention)?);let _shape=self.grant.hold((caption.len()as u64).checked_mul(256).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: button shaping memory")?)?;
        self.grant.charge((caption.len()as u64).checked_mul(128).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: button shaping work")?)?;
        text(self.frame,rect[0]+6.,rect[1]+rect[3]*0.64,14.,caption,ACCENT,rect[2]-12.,Face::Sans);
        self.frame.semantic(rect,"button",caption,Some(request.clone()));
        self.frame.hits.push(crate::scene::Hit{rect,action:request});Ok(())
    }
    fn heading(&mut self,value:&str,depth:usize)->Result<()>{
        self.charge(value.len())?;self.y+=if depth==0{18.}else{12.};let size=if depth==0{16.}else{13.};
        let _shape=self.grant.hold((value.len()as u64).checked_mul(256).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: heading shaping memory")?)?;
        self.grant.charge((value.len()as u64).checked_mul(128).ok_or("E_LIMIT: heading shaping work")?)?;
        text(self.frame,depth as f32*10.,self.y+size,size,value,ACCENT,self.width-depth as f32*10.,Face::Sans);self.y+=size+9.;Ok(())
    }
    fn heading_key(&mut self,key:&str,depth:usize)->Result<()>{let _text=self.grant.hold((key.len()as u64).checked_mul(4).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: native field label memory")?)?;self.heading(&title(key),depth)}
    fn prose(&mut self,value:&str,depth:usize,color:[u8;3])->Result<()>{
        self.charge(value.len())?;let inset=depth as f32*10.;let width=(self.width-inset).max(16.);let size=14.;
        let grant=self.grant.clone();let _shape=grant.hold(2<<20)?;let cancel=self.cancel;
        super::typography::visit_native_lines(value,size,width,Face::Sans,cancel,&|work|grant.charge(work),&mut|line|{
            self.y+=size*1.48;if self.y>=-size&&self.y<self.frame.pixels.height()as f32+size{
                grant.charge((line.len()as u64).checked_mul(256).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: visible prose raster work")?)?;
                text(self.frame,inset,self.y,size,line,color,width,Face::Sans);
            }Ok(())
        })?;self.y+=8.;Ok(())
    }
    fn link(&mut self,id:&str,caption:Option<&str>,depth:usize)->Result<bool>{
        let Ok(record)=object(self.snapshot,id)else{return Ok(false)};
        let label=caption.filter(|v|!v.is_empty()).unwrap_or_else(||label(body(record)));
        let label=if label.is_empty(){record["type"].as_str().unwrap_or(id)}else{label}.to_owned();self.charge(label.len())?;
        let inset=depth as f32*10.;let r=[inset,self.y,(self.width-inset).max(16.),34.];
        if self.y+34.>=0.&&self.y<self.frame.pixels.height()as f32{self.button(r,&label,select_action(self.snapshot,id))?;}self.y+=42.;Ok(true)
    }
    // Signed section links are addressed on demand. A selected document
    // summary never needs to hold every section or clause in the viewport.
    fn methodology_link(&mut self,value:&Value)->Result<()>{
        let id=value["object"].as_str().ok_or("E_TYPE: authored Methodology section link")?;
        let caption=value["title"].as_str().ok_or("E_TYPE: authored Methodology section title")?;
        self.charge(caption.len())?;
        let r=[0.,self.y,self.width,34.];
        if r[1]+r[3]>=0.&&r[1]<self.frame.pixels.height()as f32{
            let mut request=select_action(self.snapshot,id);request["pane"]=json!("knowledge");
            self.button(r,caption,request)?;
        }
        self.y+=42.;Ok(())
    }
    fn value(&mut self,value:&Value,depth:usize)->Result<()>{
        self.charge(0)?;if depth>20{return Err("E_LIMIT: contextual knowledge nesting".into());}
        match value{
            Value::Null=>self.prose("Not recorded",depth,MUTED),
            Value::Bool(v)=>self.prose(if *v{"Yes"}else{"No"},depth,INK),
            Value::Number(v)=>self.prose(&v.to_string(),depth,INK),
            Value::String(v)=>{if !self.link(v,None,depth)?{self.prose(v,depth,INK)?;}Ok(())},
            Value::Array(values)=>{
                if values.is_empty(){return self.prose("None recorded",depth,MUTED);}
                if values.len()<=12&&values.iter().all(|v|v.is_number()||v.is_boolean()){
                    return self.prose(&values.iter().map(Value::to_string).collect::<Vec<_>>().join(", "),depth,INK);
                }
                for(index,value)in values.iter().enumerate(){
                    if values.len()>1&&value.is_object(){let label=label(value);self.heading(if label.is_empty(){"Entry"}else{label},depth)?;
                        if label.is_empty(){self.prose(&(index+1).to_string(),depth,MUTED)?;}}
                    self.value(value,depth+1)?;
                }Ok(())
            },
            Value::Object(map)=>{
                if let Some(id)=value["object"].as_str().or_else(||value["target"].as_str()){
                    if map.keys().all(|k|matches!(k.as_str(),"object"|"target"|"label"|"title"|"namespace"|"revision"|"type"))&&self.link(id,Some(label(value)),depth)?{return Ok(());}
                }
                if value.get("value").is_some()&&value["unit"].is_string(){
                    let(_,encoded)=crate::native_program::canonical_extent(&value["value"],self.grant.memory(),0)?;
                    let _text=self.grant.hold(encoded.checked_mul(4).and_then(|n|n.checked_add(value["unit"].as_str().map_or(0,|s|s.len())as u64*2)).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: native unit-value text memory")?)?;
                    let scalar=if let Some(s)=value["value"].as_str(){s.to_owned()}else{value["value"].to_string()};
                    self.prose(&format!("{} {}",scalar,value["unit"].as_str().unwrap_or("")),depth,INK)?;
                    for(key,v)in map{if key!="value"&&key!="unit"{self.heading_key(key,depth+1)?;self.value(v,depth+1)?;}}return Ok(());
                }
                let mut consumed=BTreeSet::new();
                for key in ["text","description","summary"]{if let Some(text)=value[key].as_str(){self.prose(text,depth,INK)?;consumed.insert(key);}}
                for key in ["name","identity","species","transformation","series","personality","lore","powers","measurements","anatomy","function","construction","rules","requirements","dependencies","variation","interaction","relations","featureRelations","correspondence","constraints","verification","evidence","provenance","status"]{
                    if let Some(v)=map.get(key){if consumed.insert(key){self.heading_key(key,depth)?;self.value(v,depth+1)?;}}
                }
                for(key,v)in map{if consumed.contains(key.as_str())||construction(key)||matches!(key.as_str(),"id"|"title"|"label"|"actions"){continue;}
                    self.heading_key(key,depth)?;self.value(v,depth+1)?;
                }Ok(())
            }
        }
    }
}

/// Paint a clipped, scrollable panel and return its complete measured height.
/// Every height is computed from the actual record; no fixed text truncation
/// or invented summary substitutes for the selected operational knowledge.
pub(super) fn draw(snapshot:&Value,card:&Value,f:&mut Frame,width:f32,offset:f32,grant:&Grant<'_>,c:&AtomicBool)->Result<f32>{
    let mut layout=Layout{snapshot,frame:f,cancel:c,y:-offset,width,items:0,characters:0,grant:grant.clone(),retained:Vec::new()};
    let native=&card["native"];
    if card["canonicalIdentity"].is_object(){layout.heading("Signed canonical identity",0)?;layout.value(&card["canonicalIdentity"],1)?;}
    let authored=card["handle"]["type"].as_str().unwrap_or("");
    if authored=="methodology:written-source"{
        layout.heading("Original written Methodology",0)?;
        if let Some(text)=native["text"].as_str(){layout.prose(text,0,INK)?;}
        if let Some(count)=native["ruleCount"].as_u64(){
            layout.prose(&format!("{count} operative authored clauses"),0,ACCENT)?;
        }
        if let Some(count)=native["sectionCount"].as_u64(){layout.prose(&format!("{count} source sections"),0,MUTED)?;}
        if let Some(sections)=native["sourceSections"].as_array(){
            for section in sections{layout.methodology_link(section)?;}
        }
        if let Some(sha)=native["sourceSha256"].as_str(){layout.heading("Original fingerprint",0)?;layout.prose(sha,0,MUTED)?;}
    }else if authored=="methodology:written-section"{
        if let Some(title)=native["title"].as_str(){layout.heading(title,0)?;}
        if let Some(parent)=native.get("parentSection"){layout.methodology_link(parent)?;}
        if let Some(text)=native["text"].as_str(){layout.prose(text,0,INK)?;}
        if let Some(sections)=native["children"].as_array(){if !sections.is_empty(){layout.heading("Subsections",0)?;}
            for section in sections{layout.methodology_link(section)?;}}
        if let Some(rules)=native["rules"].as_array(){if !rules.is_empty(){layout.heading("Operative clauses",0)?;}
            for rule in rules{layout.methodology_link(rule)?;}}
    }else if authored=="methodology:written-rule"{
        let rule=&native["rule"];
        layout.heading(if rule["kind"]=="preference"{"Authored preference"}else{"Authored requirement"},0)?;
        if let Some(text)=native["text"].as_str(){layout.prose(text,0,INK)?;}
        layout.heading("Operative relationship",0)?;
        layout.value(&rule["condition"],1)?;
        if let Some(exceptions)=rule["exceptions"].as_array(){
            if !exceptions.is_empty(){layout.heading("Authored exceptions",0)?;layout.value(&rule["exceptions"],1)?;}
        }
        if let Some(section)=native.get("sourceSection"){layout.heading("Original section",0)?;layout.methodology_link(section)?;}
    }else if native["native"].is_object(){
        layout.value(&native["native"],0)?;
        for(key,value)in native.as_object().ok_or("E_TYPE: contextual native object")?{
            if key!="native"&&!value.is_null(){layout.heading_key(key,0)?;layout.value(value,1)?;}
        }
    }else{layout.value(native,0)?;}
    for(key,title)in [("featureRelations","Related knowledge"),("correspondence","Corresponding representations"),("relations","Relationships")]{
        if let Some(values)=card[key].as_array(){if !values.is_empty(){layout.heading(title,0)?;layout.value(&card[key],1)?;}}
    }
    for(key,title)in [("palette","Native palette"),("legend","Representation legend")]{if !card[key].is_null(){layout.heading(title,0)?;layout.value(body(&card[key]),1)?;}}
    if let Some(availability)=card.get("voiceAvailability"){
        layout.heading("Voice",0)?;
        if let Some(summary)=availability["summary"].as_str(){layout.prose(summary,0,INK)?;}
        if availability["constructionComplete"]!=true{
            layout.heading("Remaining vocal evidence",1)?;layout.value(&availability["missingObligations"],2)?;
        }
    }
    for sample in card["voiceSamples"].as_array().into_iter().flatten(){
        let id=sample["id"].as_str().ok_or("E_TYPE: attributed recording object")?;let mut q=action(snapshot,"mediaSelect");q["object"]=json!(id);q["playing"]=json!(true);
        let r=[0.,layout.y,width,34.];if r[1]+r[3]>=0.&&r[1]<layout.frame.pixels.height()as f32{layout.button(r,sample["title"].as_str().unwrap_or("Play attributed voice"),q)?;}layout.y+=42.;
    }
    if let Some(actions)=card["actions"].as_object(){for(name,binding)in actions{if binding["state"]!="bound"{continue;}
        let mut q=action(snapshot,"viewOperation");q["object"]=card["id"].clone();q["action"]=json!(name);let r=[0.,layout.y,width,34.];
        if r[1]+r[3]>=0.&&r[1]<layout.frame.pixels.height()as f32{layout.button(r,name,q)?;}layout.y+=42.;
    }}
    if !card["authority"].is_null(){layout.heading("Authority",0)?;layout.value(&card["authority"],1)?;}
    if !card["provenance"].is_null(){layout.heading("Evidence and provenance",0)?;layout.value(&card["provenance"],1)?;}
    Ok(layout.y+offset+12.)
}
