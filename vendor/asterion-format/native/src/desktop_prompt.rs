//! Host-only native modal. It transports typed authoring actions to the
//! existing semantic transaction engine; it never implements editing authority.
use super::*;
use super::typography::{self,Face};

struct Field{descriptor:Value,text:String,cursor:usize,all:bool}
impl Field{
    fn new(descriptor:Value)->Result<Self>{
        let text=match &descriptor["value"]{Value::String(s)=>s.clone(),Value::Bool(_) | Value::Number(_)=>descriptor["value"].to_string(),_=>return Err("E_TYPE: prompt scalar".into())};
        let cursor=text.len();Ok(Self{descriptor,text,cursor,all:true})
    }
    fn value(&self)->Result<Value>{
        match self.descriptor["kind"].as_str(){
            Some("integer")=>{let n=self.text.trim().parse::<i64>().map_err(|_|"Enter a whole number")?;
                if !(-9_007_199_254_740_991..=9_007_199_254_740_991).contains(&n){return Err("Number exceeds safe range".into());}
                if self.descriptor["min"].as_i64().is_some_and(|x|n<x)||self.descriptor["max"].as_i64().is_some_and(|x|n>x){return Err("Number is outside the permitted range".into());}
                Ok(json!(n))}
            Some("boolean")=>match self.text.as_str(){"true"=>Ok(json!(true)),"false"=>Ok(json!(false)),_=>Err("Choose true or false".into())},
            Some("choice")=>if self.descriptor["choices"].as_array().is_some_and(|a|a.contains(&json!(self.text))){Ok(json!(self.text))}else{Err("Choose a listed value".into())},
            Some("text")=>Ok(json!(self.text)),
            _=>Err("E_TYPE: prompt field".into())
        }
    }
}
pub struct Prompt{
    title:String,hint:String,fields:Vec<Field>,selected:usize,action:Value,kind:String,
    pub error:Option<String>,
}
impl Prompt{
    pub fn from_receipt(v:&Value)->Result<Option<Self>>{
        let (title,hint,fields,action,kind)=if let Some(d)=v.get("editorPrompt"){
            let fields=d["fields"].as_array().filter(|a|(1..=24).contains(&a.len())).ok_or("E_LIMIT: prompt fields")?;
            let a=if d.get("node").is_some(){json!({"method":"workspaceEditorApply","node":d["node"],"expected":d["revision"]})}
                else{json!({"method":"editorApply","block":d["block"],"expected":d["revision"]})};
            (string(d,"title")?.to_owned(),String::new(),fields.iter().cloned().map(Field::new).collect::<Result<Vec<_>>>()?,a,"form".to_owned())
        }else if let Some(d)=v.get("context"){
            let kind=match d["value"]{Value::Number(_)=>"integer",Value::Bool(_)=>"boolean",Value::String(_)=>"text",_=>return Ok(None)};
            let title=d["label"].as_str().unwrap_or("Edit value").to_owned();
            let f=Field::new(json!({"label":title,"kind":kind,"value":d["value"]}))?;
            (title,String::new(),vec![f],json!({"method":"contextModify","expected":d["revision"]}),"scalar".to_owned())
        }else if let Some(d)=v.get("commandPrompt"){
            let f=Field::new(json!({"label":"Modification","kind":"text","value":""}))?;
            ("Request a modification".to_owned(),d["hint"].as_str().unwrap_or("").to_owned(),vec![f],
                json!({"method":"contextCommand","expected":d["revision"]}),"command".to_owned())
        }else{return Ok(None)};
        Ok(Some(Self{title,hint,fields,selected:0,action,kind,error:None}))
    }
    fn current(&mut self)->&mut Field{&mut self.fields[self.selected]}
    pub fn change_field(&mut self,step:i32){
        self.selected=(self.selected as i32+step).rem_euclid(self.fields.len()as i32)as usize;
        self.error=None;self.current().all=true;
    }
    pub fn select_all(&mut self){self.current().all=true;}
    pub fn insert(&mut self,ch:char){
        if ch.is_control()&&ch!='\n'{return;}
        let f=self.current();
        if matches!(f.descriptor["kind"].as_str(),Some("boolean"|"choice")){return;}
        if f.descriptor["kind"]=="integer"&&!(ch.is_ascii_digit()||ch=='-'){return;}
        if f.all{f.text.clear();f.cursor=0;f.all=false;}
        if f.text.len()+ch.len_utf8()<=16384{f.text.insert(f.cursor,ch);f.cursor+=ch.len_utf8();self.error=None;}
    }
    pub fn backspace(&mut self){
        let f=self.current();
        if matches!(f.descriptor["kind"].as_str(),Some("boolean"|"choice")){return;}
        if f.all{f.text.clear();f.cursor=0;f.all=false;}
        else if let Some((at,_))=f.text[..f.cursor].char_indices().next_back(){f.text.drain(at..f.cursor);f.cursor=at;}
        self.error=None;
    }
    pub fn delete(&mut self){
        let f=self.current();if matches!(f.descriptor["kind"].as_str(),Some("boolean"|"choice")){return;}
        if f.all{f.text.clear();f.cursor=0;f.all=false;}
        else if let Some(ch)=f.text[f.cursor..].chars().next(){f.text.drain(f.cursor..f.cursor+ch.len_utf8());}
        self.error=None;
    }
    pub fn move_cursor(&mut self,step:i32){
        let f=self.current();f.all=false;
        if step<0{if let Some((at,_))=f.text[..f.cursor].char_indices().next_back(){f.cursor=at;}}
        else if let Some(ch)=f.text[f.cursor..].chars().next(){f.cursor+=ch.len_utf8();}
    }
    pub fn home(&mut self){let f=self.current();f.cursor=0;f.all=false;}
    pub fn end(&mut self){let f=self.current();f.cursor=f.text.len();f.all=false;}
    pub fn choose(&mut self,step:i32){
        let f=self.current();
        if f.descriptor["kind"]=="boolean"{f.text=if f.text=="true"{"false"}else{"true"}.to_owned();}
        else if f.descriptor["kind"]=="choice"{
            if let Some(a)=f.descriptor["choices"].as_array(){
                let at=a.iter().position(|v|v==&json!(f.text)).unwrap_or(0);
                if let Some(s)=a.get((at as i32+step).rem_euclid(a.len()as i32)as usize).and_then(Value::as_str){f.text=s.to_owned();}
            }
        }
        f.cursor=f.text.len();f.all=false;self.error=None;
    }
    pub fn request(&mut self)->Result<Value>{
        let mut q=self.action.clone();
        if self.kind=="form"{
            let mut values=serde_json::Map::new();
            for(i,f)in self.fields.iter().enumerate(){
                match f.value(){Ok(v)=>{values.insert(string(&f.descriptor,"name")?.to_owned(),v);},Err(e)=>{self.selected=i;return Err(e);}}
            }
            q["values"]=Value::Object(values);
        }else{q[if self.kind=="command"{"text"}else{"value"}]=self.fields[0].value()?;}
        Ok(q)
    }
    pub fn render(&self,f:&mut Frame){
        f.hits.clear();f.semantics.clear();
        let(w,h)=(f.pixels.width()as f32,f.pixels.height()as f32);
        for px in f.pixels.data_mut().chunks_exact_mut(4){for i in 0..3{px[i]/=3;}}
        let pw=(w-24.).min(680.);let ph=(h-24.).min(400.);let x=(w-pw)/2.;let y=(h-ph)/2.;
        f.rect([x,y,pw,ph],[25,34,45]);
        f.text(x+14.,y+28.,17.,&self.title,[234,239,243],pw-28.);
        let current=&self.fields[self.selected];let label=current.descriptor["label"].as_str().unwrap_or("Value");
        let detail=if self.fields.len()>1{format!("{} / {}  ·  {}",self.selected+1,self.fields.len(),label)}else{label.to_owned()};
        f.text(x+14.,y+52.,13.,&detail,[151,185,183],pw-28.);
        let compact=ph<270.;
        let top=y+if compact{62.}else{88.};
        if !compact{
            let hint=if !self.hint.is_empty(){self.hint.as_str()}else{"Tab: next field · Ctrl+A: select all · Enter: apply · Esc: cancel"};
            f.text(x+14.,y+76.,12.,hint,[151,163,181],pw-28.);
        }
        let bottom=y+ph-78.;
        let r=[x+14.,top,pw-28.,(bottom-top).max(28.)];
        f.rect(r,[15,22,32]);
        let selection=current.all;
        let mut t=current.text.clone();if !selection{t.insert(current.cursor,'|');}
        let lines=typography::lines(&t,14.,r[2]-16.,Face::Sans);
        let max=((r[3]-10.)/18.).max(1.)as usize;
        // The text window follows the current caret, not just the end of the document.
        let cursor_line=if selection{0}else{lines.iter().position(|line|line.contains('|')).unwrap_or(0)};
        let first=cursor_line.saturating_sub(max.saturating_sub(1));
        for(i,line)in lines.iter().skip(first).take(max).enumerate(){
            let yy=r[1]+4.+i as f32*18.;
            if selection{f.rect([r[0]+5.,yy,r[2]-10.,18.],[39,70,83]);}
            f.text(r[0]+8.,yy+14.,14.,line,[234,239,243],r[2]-16.);
        }
        f.hits.push(Hit{rect:r,action:json!({"method":"promptFocus"})});
        f.semantic(r,"text",label,Some(json!({"method":"promptFocus"})));
        if matches!(current.descriptor["kind"].as_str(),Some("choice"|"boolean")){
            f.button([x+14.,bottom+4.,52.,24.],"<",json!({"method":"promptChoicePrevious"}));
            f.button([x+70.,bottom+4.,52.,24.],">",json!({"method":"promptChoiceNext"}));
        }else if let Some(error)=&self.error{
            f.text(x+14.,bottom+22.,12.,error,[247,153,132],pw-28.);
        }else if current.descriptor["kind"]=="integer"&&current.descriptor.get("min").is_some(){
            f.text(x+14.,bottom+20.,12.,&format!("Range: {} to {}",current.descriptor["min"],current.descriptor["max"]),[151,163,181],pw-28.);
        }
        let by=y+ph-40.;
        if self.fields.len()>1{
            f.button([x+14.,by,32.,28.],"<",json!({"method":"promptPrevious"}));
            f.button([x+50.,by,32.,28.],">",json!({"method":"promptNext"}));
        }
        f.button([x+pw-142.,by,68.,28.],"Cancel",json!({"method":"promptCancel"}));
        f.button([x+pw-70.,by,56.,28.],"Apply",json!({"method":"promptApply"}));
    }
}
pub fn message(f:&mut Frame,t:&str){
    let(w,h)=(f.pixels.width()as f32,f.pixels.height()as f32);
    f.rect([10.,h-86.,w-20.,34.],[85,40,44]);f.text(20.,h-65.,13.,t,[245,225,222],w-40.);
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn typed_prompt_keeps_exact_revision_and_validates_fields(){
        let mut p=Prompt::from_receipt(&json!({"editorPrompt":{"title":"Settings","node":"controls","revision":"exact","fields":[
            {"name":"count","label":"Count","kind":"integer","min":0,"max":20,"value":3},
            {"name":"mode","label":"Mode","kind":"choice","choices":["one","two"],"value":"one"}
        ]}})).unwrap().unwrap();
        p.insert('8');p.change_field(1);p.choose(1);
        assert_eq!(p.request().unwrap(),json!({"method":"workspaceEditorApply","node":"controls","expected":"exact","values":{"count":8,"mode":"two"}}));
        p.change_field(-1);p.select_all();p.insert('9');p.insert('9');
        assert!(p.request().is_err());
    }
}
