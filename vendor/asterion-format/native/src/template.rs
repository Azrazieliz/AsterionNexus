//! New-identity template instantiation for explicitly supported portable objects.
//! Rebind structural address fields, never prose, arbitrary JSON strings, or source packages.
use crate::{canonical,executor::Environment,persistence::{ident,Delta},session::{string,Session},Package,Result};
use serde_json::{json,Value};
use std::{io::{Read,Error as IoError,ErrorKind},path::Path,sync::atomic::{AtomicBool,Ordering}};

fn cancelled(cancel:&AtomicBool)->Result<()> {
    if cancel.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn address(v:&mut Value,old:&str,new:&str)->Result<()>{
    let a=v.as_str().ok_or("E_TYPE: template address")?;
    let (owner,id)=a.split_once('/').ok_or("E_SCOPE: template address")?;
    if !ident(owner)||!ident(id){return Err("E_SCOPE: template address".into());}
    if owner==old{*v=json!(format!("{new}/{id}"));}
    Ok(())
}
fn field(v:&mut Value,k:&str,old:&str,new:&str)->Result<()>{
    if let Some(a)=v.get_mut(k){address(a,old,new)?;}Ok(())
}
// Core IR has explicit read/call targets. Literal data is not traversed.
fn expression(v:&mut Value,old:&str,new:&str,depth:usize)->Result<()>{
    if depth>96{return Err("E_LIMIT: template expression".into());}
    let op=v["op"].as_str().ok_or("E_TYPE: template expression")?.to_owned();
    match op.as_str(){
        "lit"|"input"|"gap"|"random32"=>{},
        "read"=>field(v,"target",old,new)?,
        "call"=>{
            field(v,"target",old,new)?;
            for e in v["inputs"].as_object_mut().ok_or("E_TYPE: call inputs")?.values_mut(){expression(e,old,new,depth+1)?;}
        }
        "record"=>{
            for e in v["items"].as_object_mut().ok_or("E_TYPE: record items")?.values_mut(){expression(e,old,new,depth+1)?;}
        }
        "array"=>{
            for e in v["items"].as_array_mut().ok_or("E_TYPE: array items")?{expression(e,old,new,depth+1)?;}
        }
        "if"=>{for key in ["cond","then","else"]{expression(&mut v[key],old,new,depth+1)?;}}
        "field"=>expression(&mut v["value"],old,new,depth+1)?,
        "map"|"filter"=>{expression(&mut v["source"],old,new,depth+1)?;expression(&mut v["body"],old,new,depth+1)?;}
        _=>{
            // The checked compiler validates the remaining core operators.
            for e in v["args"].as_array_mut().ok_or("E_CAPABILITY: unsupported template expression")?{expression(e,old,new,depth+1)?;}
        }
    }
    Ok(())
}
fn conditions(v:&mut Value,key:&str,old:&str,new:&str)->Result<()>{
    if let Some(a)=v.get_mut(key){
        for c in a.as_array_mut().ok_or("E_TYPE: template conditions")?{field(c,"entry",old,new)?;}
    }Ok(())
}
fn rebind_workspace(n:&mut Value,old:&str,new:&str)->Result<()>{
    let ty=string(n,"type")?.to_owned();
    match ty.as_str(){
        "row"|"column"=>{for c in n["children"].as_array_mut().ok_or("E_TYPE: workspace children")?{rebind_workspace(c,old,new)?;}}
        "binding"|"viewport"|"relations"|"tool"|"image"|"media"|"editor"|"revision"=>{
            field(n,"source",old,new)?;
            if let Some(b)=n.get_mut("bindings"){
                for input in b.as_object_mut().ok_or("E_TYPE: bindings")?.values_mut(){field(input,"source",old,new)?;}
            }
            if let Some(out)=n.get_mut("output"){field(out,"source",old,new)?;}
            conditions(n,"postconditions",old,new)?;
        }
        "timeline"|"text"=>{},
        _=>return Err("E_CAPABILITY: workspace template node".into()),
    }
    Ok(())
}
fn transform(o:&mut Value,old:&str,new:&str)->Result<()>{
    let ty=string(o,"type")?.to_owned();
    field(o,"schema",old,new)?;
    for r in o["refs"].as_array_mut().ok_or("E_TYPE: template relationships")?{field(r,"target",old,new)?;}
    let v=&mut o["value"];
    match ty.as_str(){
        "core:data"|"core:gap"|"media:image"|"model:tensor"=>{},
        "model:graph"=>{
            for target in v["parameters"].as_object_mut().ok_or("E_MODEL: graph parameters")?.values_mut(){address(target,old,new)?;}
        }
        "core:pipeline"=>{
            for stage in v["stages"].as_array_mut().ok_or("E_MODEL: pipeline stages")?{
                field(stage,"entry",old,new)?;field(stage,"graph",old,new)?;
            }
        }
        "schema:type"=>{
            if let Some(parents)=v.get_mut("parents"){for p in parents.as_array_mut().ok_or("E_TYPE: parents")?{address(p,old,new)?;}}
        }
        "core:operator"=>{
            if v.get("abi").is_some(){return Err("E_CAPABILITY: opaque operator requires explicit template contract".into());}
            expression(&mut v["body"],old,new,0)?;
            for key in ["requires","ensures"]{
                if let Some(a)=v.get_mut(key){for e in a.as_array_mut().ok_or("E_TYPE: contracts")?{expression(e,old,new,0)?;}}
            }
        }
        "core:search"=>{
            for constraint in v["constraints"].as_array_mut().ok_or("E_TYPE: search constraints")?{field(constraint,"entry",old,new)?;}
            if let Some(objectives)=v.get_mut("objectives"){for objective in objectives.as_array_mut().ok_or("E_TYPE: search objectives")?{field(objective,"entry",old,new)?;}}
        }
        "core:tool"=>{
            if !matches!(v["capability"].as_str(),Some("compute.core"|"compute.hybrid"|"compute.search")){return Err("E_CAPABILITY: template tool backend".into());}
            field(v,"entry",old,new)?;
        }
        "core:virtual"=>field(v,"entry",old,new)?,
        "core:editor"=>{
            for f in v["fields"].as_array_mut().ok_or("E_TYPE: template fields")?{field(f,"source",old,new)?;}
            conditions(v,"postconditions",old,new)?;
        }
        "core:representation"=>{
            match v["kind"].as_str(){
                Some("publication"|"page")=>{
                    for b in v["blocks"].as_array_mut().ok_or("E_TYPE: template blocks")?{
                        match b["kind"].as_str(){
                            Some("link"|"object")=>field(b,"target",old,new)?,
                            Some("binding"|"image"|"series"|"table"|"editor")=>field(b,"source",old,new)?,
                            Some("tool")=>{
                                field(b,"source",old,new)?;
                                if let Some(bindings)=b.get_mut("bindings"){
                                    for binding in bindings.as_object_mut().ok_or("E_TYPE: template bindings")?.values_mut(){field(binding,"source",old,new)?;}
                                }
                            }
                            Some("heading"|"lead"|"paragraph"|"body"|"bullet"|"quote"|"formula"|"caption"|"divider"|"columns")=>{},
                            _=>return Err("E_CAPABILITY: unsupported template publication block".into()),
                        }
                    }
                }
                Some("workspace")=>{
                    for section in v["sections"].as_array_mut().ok_or("E_TYPE: workspace sections")?{
                        rebind_workspace(&mut section["layout"],old,new)?;
                    }
                }
                Some("table"|"curve"|"clip")=>{field(v,"entry",old,new)?;field(v,"source",old,new)?;}
                _=>return Err("E_CAPABILITY: unsupported template representation".into()),
            }
        }
        _=>return Err(format!("E_CAPABILITY: template type {ty} needs an explicit rebinding contract").into()),
    }
    Ok(())
}
struct Resource<'a>{package:&'a Package,revision:&'a str,name:&'a str,size:u64,offset:u64,cancel:&'a AtomicBool}
impl Read for Resource<'_>{
    fn read(&mut self,buf:&mut [u8])->std::io::Result<usize>{
        if self.cancel.load(Ordering::Relaxed){return Err(IoError::new(ErrorKind::Other,"E_CANCELLED"));}
        let n=(self.size-self.offset).min(buf.len() as u64) as usize;
        self.package.range(self.revision,self.name,self.offset,self.offset+n as u64,&mut buf[..n])
            .map_err(|e|IoError::new(ErrorKind::InvalidData,e.to_string()))?;
        self.offset+=n as u64;Ok(n)
    }
}
pub(crate) fn request(s:&Session,q:&Value,cancel:&AtomicBool)->Result<Value>{
    cancelled(cancel)?;
    let expected=string(q,"expected")?;
    if s.revision!=s.root||s.branch!="main"||s.revision!=expected||s.package.head("main")?!=expected{
        return Err("E_CONFLICT: template requires current root".into());
    }
    let old=string(&s.manifest,"id")?;
    let profile=string(&s.manifest,"profile")?;
    let new=string(q,"id")?;
    if !ident(new)||new==old||s.manifest["dependencies"].get(new).is_some()||s.manifest["embedded"].get(new).is_some(){
        return Err("E_COLLISION: template requires an independent namespace".into());
    }
    if s.manifest["version"]!=2{return Err("E_COMPATIBILITY: migrate before templating".into());}
    let index=s.manifest["objects"].as_object().ok_or("E_SCHEMA")?;
    if index.len()>4096{return Err("E_LIMIT: template objects".into());}
    let mut objects=Vec::new();let mut bytes=0usize;
    for id in index.keys(){
        cancelled(cancel)?;
        let mut o=s.package.object(expected,id)?;
        transform(&mut o,old,new)?;
        bytes=bytes.checked_add(canonical(&o)?.len()).filter(|v|*v<=32<<20).ok_or("E_LIMIT: template objects")?;
        objects.push(o);
    }
    let mut metadata=s.manifest["metadata"].clone();
    if let Some(studio)=metadata.get_mut("studio"){field(studio,"home",old,new)?;}
    // No source history or source branch heads are included in the new root.
    metadata["templateOrigin"]=json!({"id":old,"revision":expected});
    let receipt=json!({"id":new,"profile":profile,"source":old,"sourceRevision":expected,
        "objects":objects.len(),"resources":s.manifest["resources"].as_object().ok_or("E_SCHEMA")?.len(),
        "embedded":s.manifest["embedded"].as_object().ok_or("E_SCHEMA")?.len(),"newHistory":true});
    if q["method"]=="templateCheck"{return Ok(receipt);}
    // This method is callable only from the host request ABI, never package code.
    let destination=Path::new(string(q,"path")?);
    let mut readers=s.manifest["resources"].as_object().ok_or("E_SCHEMA")?.iter()
        .map(|(name,v)|Ok(Resource{package:&s.package,revision:expected,name,size:v["size"].as_u64().ok_or("E_SCHEMA")?,offset:0,cancel}))
        .collect::<Result<Vec<_>>>()?;
    let resources=readers.iter_mut().map(|r|{let name=r.name;(name,r as &mut dyn Read)}).collect();
    let embedded=s.manifest["embedded"].as_object().ok_or("E_SCHEMA")?.values()
        .map(|v|Ok((&s.package,v.as_str().ok_or("E_SCHEMA")?))).collect::<Result<Vec<_>>>()?;
    let delta=Delta{objects:&objects,resources,embedded,metadata:Some(metadata),dependencies:Some(s.manifest["dependencies"].clone()),entrypoints:Some(s.manifest["entrypoints"].clone())};
    let revision=Package::create_checked(destination,new,profile,"new-from-template",delta,|p,pin|{
        let env=Environment::at(p,&s.dependencies,pin)?;
        for o in &objects{
            cancelled(cancel)?;
            let id=string(o,"id")?;
            let checked=env.validate_object(&format!("{new}/{id}"))?;
            if checked["type"]=="core:operator"{crate::compiler::validate_operator(&checked,&|target|env.resolve(new,target))?;}
        }
        if s.package.head("main")?!=expected{return Err("E_CONFLICT: source template changed".into());}
        Ok(())
    })?;
    let mut receipt=receipt;receipt["revision"]=json!(revision);Ok(receipt)
}
