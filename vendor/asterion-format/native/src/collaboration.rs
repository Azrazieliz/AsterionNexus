//! Offline three-way collaboration over explicitly granted copies of one package.
//! Identity, authority, independent imports and resources cannot be merged implicitly.
use crate::{canonical,Package,Result,session::{string,Session},persistence::hash};
use serde_json::{json,Map,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::{AtomicBool,Ordering};

fn check(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn ancestors(p:&Package,head:&str,base:&str,c:&AtomicBool)->Result<()>{
    let mut at=head.to_owned();
    for _ in 0..4096{
        check(c)?;
        if at==base{return Ok(());}
        at=p.manifest(&at)?["parent"].as_str().ok_or("E_CONFLICT: no common ancestor")?.to_owned();
    }
    Err("E_LIMIT: ancestry".into())
}
fn pointer(s:&str)->String{s.replace('~',"~0").replace('/',"~1")}
fn option(v:Option<&Value>)->Value{
    v.map_or_else(||json!({"present":false}),|v|json!({"present":true,"value":v}))
}
struct Merge<'a>{
    choices:BTreeMap<String,String>,used:BTreeSet<String>,conflicts:Vec<Value>,budget:usize,cancel:&'a AtomicBool
}
impl Merge<'_>{
    fn walk(&mut self,path:&str,base:Option<&Value>,left:Option<&Value>,right:Option<&Value>,depth:usize)->Result<Option<Value>>{
        check(self.cancel)?;
        self.budget=self.budget.checked_sub(1).ok_or("E_LIMIT: merge nodes")?;
        if depth>64{return Err("E_LIMIT: merge nesting".into());}
        if left==right{return Ok(left.cloned());}
        if left==base{return Ok(right.cloned());}
        if right==base{return Ok(left.cloned());}
        if let (Some(Value::Object(b)),Some(Value::Object(l)),Some(Value::Object(r)))=(base,left,right){
            let keys=b.keys().chain(l.keys()).chain(r.keys()).collect::<BTreeSet<_>>();
            let mut merged=Map::new();
            for key in keys{
                let child=format!("{path}/{}",pointer(key));
                if let Some(value)=self.walk(&child,b.get(key),l.get(key),r.get(key),depth+1)?{
                    merged.insert(key.clone(),value);
                }
            }
            return Ok(Some(Value::Object(merged)));
        }
        // Arrays, deletions vs edits, and incompatible value kinds require an
        // explicit choice rather than guessing semantic equivalence.
        if self.conflicts.len()>=256{return Err("E_LIMIT: merge conflicts".into());}
        let choice=self.choices.get(path).cloned();
        if choice.is_some(){self.used.insert(path.to_owned());}
        self.conflicts.push(json!({"path":path,"base":option(base),"local":option(left),"incoming":option(right),
            "resolution":choice,"resolved":choice.is_some()}));
        Ok(match choice.as_deref(){
            Some("local")=>left.cloned(),Some("incoming")=>right.cloned(),Some("base")=>base.cloned(),None=>left.cloned(),
            _=>return Err("E_TYPE: merge resolution".into())
        })
    }
}
pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    s.require_root_write()?;
    let expected=string(q,"expected")?;
    if expected!=s.revision||s.branch!="main"||s.package.head("main")?!=expected{
        return Err("E_CONFLICT: current writable main required".into());
    }
    let base=string(q,"base")?;let incoming=string(q,"incomingRevision")?;
    let remote=Package::open(string(q,"incomingPath")?)?;
    let bm=s.package.manifest(base)?;let lm=s.package.manifest(expected)?;let rm=remote.manifest(incoming)?;
    if remote.manifest(base)?!=bm{return Err("E_INTEGRITY: common base".into());}
    ancestors(&s.package,expected,base,c)?;ancestors(&remote,incoming,base,c)?;
    for key in ["id","profile","version","dependencies","embedded","resources","entrypoints","metadata"]{
        if bm[key]!=lm[key]||bm[key]!=rm[key]{
            // Metadata can have previous merge provenance; for this first profile
            // changing it independently is still an explicit out-of-scope conflict.
            return Err(format!("E_SCOPE: merge does not silently reconcile {key}").into());
        }
    }
    if bm["version"]!=2{return Err("E_COMPATIBILITY: migrate before merging".into());}
    let b=bm["objects"].as_object().ok_or("E_SCHEMA")?;
    let l=lm["objects"].as_object().ok_or("E_SCHEMA")?;
    let r=rm["objects"].as_object().ok_or("E_SCHEMA")?;
    if b.len()>4096||!b.keys().eq(l.keys())||!b.keys().eq(r.keys()){
        return Err("E_SCOPE: this merge profile requires same object identities".into());
    }
    let mut choices=BTreeMap::new();
    if let Some(v)=q.get("resolutions"){
        let v=v.as_object().filter(|o|o.len()<=256).ok_or("E_LIMIT: resolutions")?;
        for (path,value) in v{
            let choice=value.as_str().filter(|s|matches!(*s,"local"|"incoming"|"base")).ok_or("E_TYPE: resolution")?;
            choices.insert(path.clone(),choice.to_owned());
        }
    }
    let mut merge=Merge{choices,used:BTreeSet::new(),conflicts:vec![],budget:100000,cancel:c};
    let mut changes=vec![];let mut protected=vec![];let mut bytes=0usize;
    for id in b.keys(){
        check(c)?;
        if r[id]==b[id]||l[id]==r[id]{continue;}
        let old=s.package.object(base,id)?;let left=s.package.object(expected,id)?;let right=remote.object(incoming,id)?;
        bytes+=canonical(&old)?.len()+canonical(&left)?.len()+canonical(&right)?.len();
        if bytes>16<<20{return Err("E_LIMIT: merge object extent".into());}
        let mut ob=old.clone();let mut ol=left.clone();let mut or=right.clone();
        for v in [&mut ob,&mut ol,&mut or]{v.as_object_mut().ok_or("E_SCHEMA")?.remove("value");v.as_object_mut().ok_or("E_SCHEMA")?.remove("refs");}
        if ob!=ol||ob!=or||old["authority"]!="editable"||old["type"]=="core:operator"{
            protected.push(json!({"id":id,"reason":"protected authority, type, metadata or source-controlled operator"}));
            continue;
        }
        for field in ["value","refs"]{
            let path=format!("/{}/{}",pointer(id),field);
            let merged=merge.walk(&path,old.get(field),left.get(field),right.get(field),0)?.ok_or("E_SCHEMA: missing object field")?;
            if merged!=left[field]{changes.push(json!({"target":id,"path":format!("/{field}"),"before":left[field],"value":merged}));}
        }
    }
    if merge.used.len()!=merge.choices.len(){return Err("E_CONFLICT: unused or stale resolutions".into());}
    let plan=json!({"base":base,"local":expected,"incoming":incoming,"changes":changes,
        "conflicts":merge.conflicts,"protected":protected,"resolutions":merge.choices});
    if canonical(&plan)?.len()>4<<20{return Err("E_LIMIT: merge report".into());}
    let digest=hash(canonical(&plan)?.as_bytes());
    if q.get("preview").is_some_and(|v|v.as_str()!=Some(&digest)){
        return Err("E_CONFLICT: merge preview changed".into());
    }
    let unresolved=!protected.is_empty()||merge.conflicts.iter().any(|c|c["resolved"]!=true);
    if unresolved||changes.is_empty(){
        if q["method"]=="mergeApply"&&unresolved{return Err("E_CONFLICT: unresolved merge; request preview".into());}
        return Ok(json!({"committed":false,"preview":digest,"plan":plan,"unresolved":unresolved,
            "note":"No independent source was modified."}));
    }
    let command=json!({"method":if q["method"]=="mergeApply"{"semanticModify"}else{"semanticPreview"},
        "expected":expected,"changes":changes,
        "preconditions":q.get("preconditions").cloned().unwrap_or(json!([])),
        "postconditions":q.get("postconditions").cloned().unwrap_or(json!([]))});
    let origin=json!({"base":base,"incoming":incoming,"local":expected,"planDigest":digest,"authority":"host-selected copy"});
    let result=crate::semantic::modify_with_provenance(s,&command,c,Some(origin))?;
    Ok(json!({"committed":result["committed"],"preview":digest,"plan":plan,"unresolved":false,
        "modification":result,"note":"Incoming source is read-only. Merge is a validated new local revision."}))
}
