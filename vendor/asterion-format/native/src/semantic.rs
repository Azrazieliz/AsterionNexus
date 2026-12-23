//! Bounded, host-authorized semantic transactions. Candidate execution never mutates
//! the source package; publication uses the existing immutable revision/CAS mechanism.
use crate::{canonical, executor::Environment, persistence::{hash, ident, Delta},
    session::{string, Session}, Package, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::sync::atomic::{AtomicBool, Ordering};

const OBJECT_LIMIT: usize = 4096;
const SCAN_BYTES: usize = 32 << 20;
fn cancelled(c: &AtomicBool) -> Result<()> {
    if c.load(Ordering::Relaxed) { Err("E_CANCELLED".into()) } else { Ok(()) }
}
fn array<'a>(q: &'a Value, key: &str, limit: usize) -> Result<&'a [Value]> {
    match q.get(key) {
        None => Ok(&[]),
        Some(v) => v.as_array().filter(|a| a.len() <= limit).map(Vec::as_slice)
            .ok_or_else(|| format!("E_TYPE or E_LIMIT: {key}").into()),
    }
}
fn local_id<'a>(owner: &str, target: &'a str) -> Result<&'a str> {
    let id = if let Some((p, k)) = target.split_once('/') {
        if p != owner { return Err("E_AUTHORITY: independent package".into()); }
        k
    } else { target };
    if !ident(id) { return Err("E_TYPE: object identity".into()); }
    Ok(id)
}
fn load(p: &Package, revision: &str, c: &AtomicBool) -> Result<BTreeMap<String, Value>> {
    let m = p.manifest(revision)?;
    let index = m["objects"].as_object().ok_or("E_SCHEMA")?;
    if index.len() > OBJECT_LIMIT { return Err("E_LIMIT: semantic scan objects".into()); }
    let mut budget = SCAN_BYTES;
    let mut objects = BTreeMap::new();
    for id in index.keys() {
        cancelled(c)?;
        let o = p.object(revision, id)?;
        budget = budget.checked_sub(canonical(&o)?.len()).ok_or("E_LIMIT: semantic scan bytes")?;
        objects.insert(id.clone(), o);
    }
    Ok(objects)
}
// Conservative address scan. Unknown formats remain inspectable and are not certified
// merely because their opaque semantics cannot be discovered by this scanner.
fn addresses(v: &Value, owner: &str, out: &mut BTreeSet<String>) {
    let mut pending = vec![v];
    while let Some(v) = pending.pop() {
        match v {
            Value::String(s) => {
                if let Some((p, k)) = s.split_once('/') {
                    if p == owner && ident(k) { out.insert(k.to_owned()); }
                }
            }
            Value::Object(m) => pending.extend(m.values()),
            Value::Array(a) => pending.extend(a),
            _ => {}
        }
    }
}
fn impact(owner: &str, objects: &BTreeMap<String, Value>, changed: &BTreeSet<String>) -> BTreeSet<String> {
    let mut reverse: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
    for (id, object) in objects {
        let mut refs = BTreeSet::new();
        addresses(object, owner, &mut refs);
        for target in refs { reverse.entry(target).or_default().insert(id.clone()); }
    }
    let mut affected = changed.clone();
    let mut work: VecDeque<String> = changed.iter().cloned().collect();
    while let Some(id) = work.pop_front() {
        if let Some(next) = reverse.get(&id) {
            for dep in next {
                if affected.insert(dep.clone()) { work.push_back(dep.clone()); }
            }
        }
    }
    affected
}
fn report(owner: &str, before: &BTreeMap<String, Value>, after: &BTreeMap<String, Value>, changed: &BTreeSet<String>) -> Value {
    let mut affected = impact(owner, before, changed);
    affected.extend(impact(owner, after, changed));
    let downstream: Vec<_> = affected.difference(changed).cloned().collect();
    let unchanged: Vec<_> = after.keys().filter(|k| !affected.contains(*k)).cloned().collect();
    json!({"changed":changed,"recompute":downstream,"notReached":unchanged,
        "coverage":"conservative local qualified-address scan; opaque component/resource and external consequences unresolved",
        "unresolved":after.iter().filter(|(_,o)| o["type"]=="component:wasm" || o["type"]=="core:gap").map(|(k,_)|k).collect::<Vec<_>>()})
}
pub(crate) fn inspect_impact(s: &Session, q: &Value, c: &AtomicBool) -> Result<Value> {
    let owner = string(&s.manifest,"id")?;
    let objects = load(&s.package,&s.revision,c)?;
    let mut changed=BTreeSet::new();
    for target in array(q,"targets",256)? {
        let id=local_id(owner,target.as_str().ok_or("E_TYPE")?)?;
        if !objects.contains_key(id) { return Err("E_DEFINITION: target".into()); }
        changed.insert(id.to_owned());
    }
    if changed.is_empty() { return Err("E_TYPE: targets".into()); }
    Ok(report(owner,&objects,&objects,&changed))
}
fn select_targets(owner: &str, target: &Value, objects: &BTreeMap<String,Value>) -> Result<Vec<String>> {
    let result = if let Some(target) = target.as_str() {
        let id = local_id(owner,target)?;
        if !objects.contains_key(id) { return Err("E_DEFINITION: target".into()); }
        vec![id.to_owned()]
    } else {
        let ty = target["type"].as_str().ok_or("E_TYPE: target or type selector")?;
        if target.as_object().ok_or("E_TYPE")?.len()!=1 { return Err("E_TYPE: unsupported selector".into()); }
        objects.iter().filter(|(_,o)|o["type"]==ty).map(|(k,_)|k.clone()).collect()
    };
    if result.is_empty() || result.len()>256 { return Err("E_SCOPE: empty or excessive selection".into()); }
    Ok(result)
}
fn patch(object: &mut Value, change: &Value) -> Result<()> {
    if object["authority"]!="editable" || object["type"]=="core:operator" {
        return Err("E_AUTHORITY: protected or source-controlled object".into());
    }
    let path=string(change,"path")?;
    if path!="/value" && path!="/refs" && !path.starts_with("/value/") && !path.starts_with("/refs/") {
        return Err("E_AUTHORITY: only values and relations can be modified".into());
    }
    if path.len()>1024 { return Err("E_LIMIT: path".into()); }
    let current=object.pointer(path).ok_or("E_DEFINITION: modification path")?;
    if change.get("before").is_some_and(|v|v!=current) { return Err("E_CONFLICT: precondition".into()); }
    let next=change.get("value").ok_or("E_TYPE: replacement value")?;
    if path=="/value" && std::mem::discriminant(current)!=std::mem::discriminant(next) {
        return Err("E_TYPE: root value kind".into());
    }
    *object.pointer_mut(path).ok_or("E_DEFINITION")?=next.clone();
    crate::schema::object(object)?;
    if canonical(object)?.len()>crate::META { return Err("E_LIMIT: object bytes".into()); }
    Ok(())
}
fn check(env: &Environment, spec: &Value, cancel: &AtomicBool) -> Result<Value> {
    let inputs=spec.get("inputs").ok_or("E_TYPE: evaluation inputs")?;
    let expected=spec.get("equals").ok_or("E_TYPE: expected result")?;
    // Validation intentionally uses only core execution; no extra compute grant is introduced.
    let actual=env.run_with(string(spec,"entry")?,inputs,0,false,cancel)?["result"].clone();
    if &actual!=expected { return Err(format!("E_CONSTRAINT: evaluation {} failed",string(spec,"entry")?).into()); }
    Ok(actual)
}
/// An explicitly approved upgrade of a direct dependency is allowed only within
/// this conservative structural compatibility profile. The source remains read-only.
fn dependency_updates(s:&Session,q:&Value,before:&BTreeMap<String,Value>,after:&BTreeMap<String,Value>,
    dependencies:&mut Value,cancel:&AtomicBool)->Result<(Vec<Value>,BTreeSet<String>)>{
    let mut reports=vec![];let mut seeds=BTreeSet::new();let mut seen=BTreeSet::new();
    for change in array(q,"dependencyUpdates",32)?{
        cancelled(cancel)?;
        let name=string(change,"package")?;
        let from=string(change,"from")?;
        let to=string(change,"to")?;
        if !seen.insert(name.to_owned())||from==to||dependencies[name].as_str()!=Some(from)||
            !crate::schema::digest(&json!(to)){
            return Err("E_CONFLICT: explicit current dependency pin required".into());
        }
        let source=s.dependencies.iter().find(|p|p.head("main").ok().is_some_and(|r|
            p.manifest(&r).is_ok_and(|m|m["id"]==name)) &&
            p.manifest(from).is_ok_and(|m|m["id"]==name) &&
            p.manifest(to).is_ok_and(|m|m["id"]==name))
            .ok_or("E_DEP: authorized source with both exact snapshots required")?;
        let old=source.manifest(from)?;
        let new=source.manifest(to)?;
        if old["profile"]!=new["profile"] || old["dependencies"]!=new["dependencies"] ||
            old["resources"]!=new["resources"] || old["embedded"]!=new["embedded"]{
            return Err("E_COMPATIBILITY: dependency topology or resources differ".into());
        }
        let mut ancestor=to.to_owned();
        let mut reached=false;
        for _ in 0..1024{
            cancelled(cancel)?;
            if ancestor==from{reached=true;break;}
            let m=source.manifest(&ancestor)?;
            if m["id"]!=name{break;}
            let Some(parent)=m["parent"].as_str() else{break;};
            ancestor=parent.to_owned();
        }
        if !reached{return Err("E_COMPATIBILITY: upgrade must descend from current pin".into());}
        let mut targets=BTreeSet::new();
        for (id,o) in before.iter().chain(after.iter()){
            let mut refs=BTreeSet::new();addresses(o,name,&mut refs);
            if !refs.is_empty(){seeds.insert(id.clone());targets.extend(refs);}
        }
        let allowed=array(change,"allowChanged",256)?.iter().map(|v|local_id(name,v.as_str().ok_or("E_TYPE")?))
            .collect::<Result<BTreeSet<_>>>()?;
        // Include qualified intra-package dependencies of all directly referenced
        // objects. A stable public operator hash is not proof of stable behavior
        // when an internal helper has changed.
        let mut pending:VecDeque<String>=targets.into_iter().collect();
        let mut visited=BTreeSet::new();
        let mut compatible=vec![];
        while let Some(id)=pending.pop_front(){
            cancelled(cancel)?;
            if !visited.insert(id.clone()){continue;}
            if visited.len()>4096{return Err("E_LIMIT: external reference closure".into());}
            let previous=source.object(from,&id)?;
            let next=source.object(to,&id)?;
            let mut closure=BTreeSet::new();
            addresses(&previous,name,&mut closure);addresses(&next,name,&mut closure);
            for item in closure{if !visited.contains(&item){pending.push_back(item);}}
            for k in ["type","authority","schema","units","refs"]{
                if previous[k]!=next[k]{return Err(format!("E_COMPATIBILITY: {name}/{id} {k}").into());}
            }
            if previous["type"]=="core:operator" {
                for k in ["inputs","output","requires","ensures"]{
                    if previous["value"][k]!=next["value"][k]{return Err(format!("E_COMPATIBILITY: {name}/{id} {k}").into());}
                }
            }else if std::mem::discriminant(&previous["value"])!=std::mem::discriminant(&next["value"]){
                return Err("E_COMPATIBILITY: object value kind".into());
            }
            let changed=previous!=next;
            if changed&&!allowed.contains(id.as_str()){
                return Err(format!("E_AUTHORITY: changed referenced object {name}/{id} requires explicit approval").into());
            }
            if changed&&array(q,"postconditions",32)?.is_empty(){
                return Err("E_CONSTRAINT: changed referenced objects require evaluation cases".into());
            }
            compatible.push(json!({"address":format!("{name}/{id}"),"changed":changed,
                "before":old["objects"][&id],"after":new["objects"][&id]}));
        }
        dependencies[name]=json!(to);
        reports.push(json!({"package":name,"from":from,"to":to,"objects":compatible,
            "scope":"conservative qualified-address closure of referenced objects; structural compatibility and supplied evaluations, not behavioral equivalence"}));
    }
    Ok((reports,seeds))
}
pub(crate) fn modify(s: &mut Session, q: &Value, cancel: &AtomicBool) -> Result<Value> {
    modify_with_provenance(s,q,cancel,None)
}
pub(crate) fn modify_with_provenance(s: &mut Session, q: &Value, cancel: &AtomicBool, merge:Option<Value>) -> Result<Value> {
    s.require_root_write()?;
    cancelled(cancel)?;
    let expected=string(q,"expected")?;
    if expected!=s.revision || s.branch!="main" || s.package.head("main")?!=expected {
        return Err("E_CONFLICT: semantic edit requires current main snapshot".into());
    }
    if s.manifest["version"]!=2 { return Err("E_COMPATIBILITY: migrate before semantic editing".into()); }
    let owner=string(&s.manifest,"id")?.to_owned();
    let before=load(&s.package,expected,cancel)?;
    let mut after=before.clone();
    let mut entries=s.manifest["entrypoints"].clone();
    let mut dependencies=s.manifest["dependencies"].clone();
    let mut changed=BTreeSet::new();
    let mut scopes=BTreeSet::new();
    for edit in array(q,"changes",256)? {
        let path=string(edit,"path")?;
        for id in select_targets(&owner,&edit["target"],&before)? {
            // Ordered overlapping changes are deliberately rejected instead of guessing precedence.
            if scopes.iter().any(|(k,p): &(String,String)| k==&id &&
                (p==path || path.starts_with(&format!("{p}/")) || p.starts_with(&format!("{path}/")))) {
                return Err("E_CONFLICT: overlapping transformations".into());
            }
            scopes.insert((id.clone(),path.to_owned()));
            patch(after.get_mut(&id).ok_or("E_DEFINITION")?,edit)?;
            changed.insert(id);
        }
    }
    if let Some(source)=q.get("source") {
        let replacement=array(q,"replace",128)?.iter().map(|v| {
            Ok(local_id(&owner,v.as_str().ok_or("E_TYPE")?)?.to_owned())
        }).collect::<Result<Vec<_>>>()?;
        let unit=crate::compiler::semantic_unit(source.as_str().ok_or("E_TYPE: source")?,
            &s.package,expected,&s.dependencies,&replacement)?;
        for object in unit.objects {
            let id=string(&object,"id")?.to_owned();
            if !changed.insert(id.clone()) { return Err("E_CONFLICT: overlapping source edit".into()); }
            after.insert(id,object);
        }
        entries=json!(unit.entries);
        dependencies=unit.dependencies;
    } else if q.get("replace").is_some() {
        return Err("E_TYPE: replacements require source".into());
    }
    changed.retain(|k|before.get(k)!=after.get(k));
    let (reference_updates,external_seeds)=dependency_updates(s,q,&before,&after,&mut dependencies,cancel)?;
    if changed.is_empty() && reference_updates.is_empty() { return Err("E_TYPE: no semantic change".into()); }
    if after.len()>OBJECT_LIMIT { return Err("E_LIMIT: candidate objects".into()); }
    for target in array(q,"preserve",256)? {
        let id=local_id(&owner,target.as_str().ok_or("E_TYPE")?)?;
        if !before.contains_key(id) || before.get(id)!=after.get(id) {
            return Err(format!("E_CONSTRAINT: preservation {id}").into());
        }
    }
    let mut seeds=changed.clone();seeds.extend(external_seeds.iter().cloned());
    let mut impact=report(&owner,&before,&after,&seeds);
    let downstream=impact["recompute"].as_array().ok_or("E_INTERNAL")?.iter()
        .filter_map(Value::as_str).map(str::to_owned).chain(external_seeds.into_iter())
        .filter(|id|!changed.contains(id)).collect::<BTreeSet<_>>();
    impact["changed"]=json!(changed);impact["recompute"]=json!(downstream);
    let objects=changed.iter().map(|id|after[id].clone()).collect::<Vec<_>>();
    for object in &objects { crate::scene::workspace::validate_authored(object)?; }
    let changes=changed.iter().map(|id|json!({"id":id,"before":before.get(id),"after":after.get(id)})).collect::<Vec<_>>();
    if canonical(&json!(changes))?.len()>4<<20 { return Err("E_LIMIT: semantic comparison bytes".into()); }
    let pre=array(q,"preconditions",32)?;
    let post=array(q,"postconditions",32)?;
    let original=s.env()?;
    for spec in pre { cancelled(cancel)?;check(&original,spec,cancel)?; }
    drop(original);
    let metadata=if let Some(provenance)=merge {
        let mut metadata=s.manifest["metadata"].clone();
        if metadata.get("collaboration").is_some_and(|v|!v.is_object()){return Err("E_TYPE: collaboration metadata".into());}
        metadata["collaboration"]["lastMerge"]=provenance;
        Some(metadata)
    }else{None};
    let plan=json!({"expected":expected,"changes":changes,"entrypoints":entries,"metadata":metadata,
        "dependencies":dependencies,"referenceUpdates":reference_updates,"preconditions":pre,"postconditions":post,"preserve":q["preserve"]});
    let digest=hash(canonical(&plan)?.as_bytes());
    if q.get("preview").is_some_and(|p|p.as_str()!=Some(&digest)) {
        return Err("E_CONFLICT: preview differs".into());
    }
    // Stage a private complete snapshot copy, including existing resources and revision graph.
    // This first profile favors isolation over large-document copy efficiency.
    let dir=tempfile::tempdir()?;
    let path=dir.path().join("candidate.asterion");
    s.package.duplicate(&path,expected)?;
    let candidate=Package::open(&path)?;
    let reason=format!("semantic:{digest}");
    let delta=|| Delta{objects:&objects,entrypoints:Some(entries.clone()),dependencies:Some(dependencies.clone()),metadata:metadata.clone(),..Default::default()};
    let revision=candidate.commit("main",expected,&reason,delta())?;
    cancelled(cancel)?;
    let env=Environment::at(&candidate,&s.dependencies,&revision)?;
    let mut affected=impact["recompute"].as_array().ok_or("E_INTERNAL")?.iter()
        .filter_map(Value::as_str).map(str::to_owned).collect::<BTreeSet<_>>();
    affected.extend(changed.iter().cloned());
    let mut validated=vec![];
    for id in affected {
        cancelled(cancel)?;
        let address=format!("{owner}/{id}");
        let obj=env.validate_object(&address)?;
        if obj["type"]=="core:operator" {
            crate::compiler::validate_operator(&obj,&|target|env.resolve(&owner,target))?;
        }
        validated.push(id);
    }
    let mut evaluations=vec![];
    for spec in post { cancelled(cancel)?;evaluations.push(check(&env,spec,cancel)?); }
    drop(env);
    let persist=q["method"]=="semanticModify";
    if persist {
        cancelled(cancel)?;
        let actual=s.package.commit(&s.branch,expected,&reason,delta())?;
        if actual!=revision { return Err("E_INTEGRITY: candidate digest".into()); }
        s.root=actual.clone();
        s.switch(&actual)?;
    }
    Ok(json!({"committed":persist,"base":expected,"revision":revision,"preview":digest,
        "changes":changes,"referenceUpdates":reference_updates,"impact":impact,"validated":validated,"evaluations":evaluations,
        "validationScope":"typed objects, explicit relations, supported core static operators and supplied examples; not a universal proof"}))
}
pub(crate) fn diff(s: &Session,q: &Value,c: &AtomicBool)->Result<Value>{
    let other=string(q,"revision")?;
    let m=s.package.manifest(other)?;
    if m["id"]!=s.manifest["id"] || m["profile"]!=s.manifest["profile"] {return Err("E_SCOPE: unrelated revision".into());}
    let before=load(&s.package,other,c)?;
    let after=load(&s.package,&s.revision,c)?;
    let changed=before.keys().chain(after.keys()).filter(|k|before.get(*k)!=after.get(*k)).cloned().collect::<BTreeSet<_>>();
    let changes=changed.iter().map(|k|json!({"id":k,"before":before.get(k),"after":after.get(k)})).collect::<Vec<_>>();
    if canonical(&json!(changes))?.len()>4<<20 { return Err("E_LIMIT: comparison bytes".into()); }
    Ok(json!({"from":other,"to":s.revision,"changes":changes,
        "dependencies":{"before":m["dependencies"],"after":s.manifest["dependencies"]},
        "impact":report(string(&s.manifest,"id")?,&before,&after,&changed)}))
}
