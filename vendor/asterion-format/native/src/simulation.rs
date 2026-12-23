//! Revision-pinned, independently replayable simulation windows.
//! Checkpoint receipts are data, not signatures or proof of prior execution.
use crate::{canonical,executor::Environment,persistence::{hash,ident},session::{string,Session},Result};
use serde_json::{json,Value};
use std::sync::atomic::{AtomicBool,Ordering};
const SAFE:u64=9_007_199_254_740_991;
const MAX_TICKS:u64=4096;
const MAX_STEPS:u64=2_000_000;
const MAX_STATE:usize=1<<20;
fn check(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn state_hash(state:&Value)->Result<String>{
    let bytes=canonical(state)?;
    if bytes.len()>MAX_STATE{return Err("E_LIMIT: simulation state".into());}
    Ok(hash(bytes.as_bytes()))
}
fn checkpoint(s:&Session,id:&str)->Result<Value>{
    if !ident(id){return Err("E_TYPE: checkpoint identity".into());}
    let o=s.package.object(&s.revision,id)?;
    if o["type"]!="simulation:checkpoint"||o["authority"]!="fixed"||o["value"]["version"]!=1{
        return Err("E_TYPE: simulation checkpoint".into());
    }
    Ok(o)
}
fn calculate(s:&Session,source:&str,address:&str,previous:Option<&Value>,ticks:u64,c:&AtomicBool)->Result<Value>{
    check(c)?;
    if !(1..=MAX_TICKS).contains(&ticks){return Err("E_LIMIT: simulation window ticks".into());}
    let m=s.package.manifest(source)?;
    if m["id"]!=s.manifest["id"]||m["profile"]!=s.manifest["profile"]{
        return Err("E_CONFLICT: simulation source identity".into());
    }
    let env=Environment::at(&s.package,&s.dependencies,source)?;
    let system=env.resolve(env.root_id(),address)?;
    if system["type"]!="simulation:system"{return Err("E_TYPE: simulation system".into());}
    let v=&system["value"];
    let definition=hash(canonical(&system)?.as_bytes());
    let transition=string(v,"transition")?;
    let max=v["maxTicks"].as_u64().filter(|n|*n<=SAFE).ok_or("E_RANGE: simulation horizon")?;
    let initial_hash=state_hash(&v["initial"])?;
    let (start,mut state,mut chain,parent)=if let Some(o)=previous{
        let p=&o["value"];
        if p["sourceRevision"]!=source||p["system"]!=address||p["definitionHash"]!=definition
            ||p["initialStateHash"]!=initial_hash||!crate::schema::digest(&p["chain"])
            ||p["endStateHash"]!=state_hash(&p["state"])?{
            return Err("E_INTEGRITY: simulation checkpoint binding".into());
        }
        let start=p["end"].as_u64().filter(|n|*n<=max).ok_or("E_RANGE: checkpoint tick")?;
        if p["start"].as_u64().is_none_or(|n|n>=start){return Err("E_RANGE: checkpoint interval".into());}
        (start,p["state"].clone(),string(p,"chain")?.to_owned(),
            json!({"id":o["id"],"objectHash":hash(canonical(o)?.as_bytes())}))
    }else{
        (0,v["initial"].clone(),hash(canonical(&json!({"numeric":"safe-int-v1","sourceRevision":source,
            "system":address,"definitionHash":definition,"initialStateHash":initial_hash}))?.as_bytes()),Value::Null)
    };
    let end=start.checked_add(ticks).filter(|n|*n<=max).ok_or("E_RANGE: simulation horizon")?;
    let start_hash=state_hash(&state)?;
    let start_chain=chain.clone();let mut steps=0u64;
    for tick in start..end{
        check(c)?;
        // Existing profile seeds each transition with the tick. Continue
        // deterministically for larger safe-integer ticks using its low word.
        let run=env.run_with(transition,&json!({"state":state,"tick":tick}),tick as u32,false,c)?;
        state=run["result"].clone();
        steps=steps.checked_add(run["steps"].as_u64().ok_or("E_INTERNAL: transition steps")?)
            .filter(|n|*n<=MAX_STEPS).ok_or("E_LIMIT: simulation window work")?;
        let state_digest=state_hash(&state)?;
        chain=hash(canonical(&json!([chain,tick,state_digest,run["steps"],run["dependencies"]]))?.as_bytes());
    }
    check(c)?;
    Ok(json!({"version":1,"numeric":"safe-int-v1","sourceRevision":source,"system":address,
        "definitionHash":definition,"initialStateHash":initial_hash,"previous":parent,"start":start,"end":end,
        "startStateHash":start_hash,"endStateHash":state_hash(&state)?,"startChain":start_chain,"chain":chain,
        "state":state,"steps":steps,"scope":"deterministic window; earlier checkpoint state is an explicit input"}))
}
pub(crate) fn advance(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;s.require_root_write()?;
    if q["expected"]!=s.revision{return Err("E_CONFLICT: exact simulation head".into());}
    let id=string(q,"id")?.to_owned();
    if !ident(&id)||s.manifest["objects"].get(&id).is_some(){return Err("E_COLLISION: checkpoint identity".into());}
    let base=s.revision.clone();
    let previous=q.get("from").map(|v|checkpoint(s,v.as_str().ok_or("E_TYPE: previous checkpoint")?)).transpose()?;
    let source=if let Some(o)=&previous{string(&o["value"],"sourceRevision")?}else{&base};
    let address=string(q,"address")?;
    let ticks=q["ticks"].as_u64().ok_or("E_TYPE: window ticks")?;
    let value=calculate(s,source,address,previous.as_ref(),ticks,c)?;
    let object=json!({"id":id,"type":"simulation:checkpoint","authority":"fixed","refs":[],"value":value});
    check(c)?;
    let revision=s.package.revise(&s.branch,&base,&[object],"simulation-window")?;
    s.root=revision.clone();s.switch(&revision)?;
    Ok(json!({"committed":true,"revision":revision,"checkpoint":id,"window":value}))
}
pub(crate) fn verify(s:&Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    let id=string(q,"id")?;
    let o=checkpoint(s,id)?;let v=&o["value"];
    let previous=if v["previous"].is_null(){None}else{
        let p=checkpoint(s,string(&v["previous"],"id")?)?;
        if hash(canonical(&p)?.as_bytes())!=v["previous"]["objectHash"]{
            return Err("E_INTEGRITY: simulation predecessor".into());
        }
        Some(p)
    };
    let ticks=v["end"].as_u64().and_then(|end|end.checked_sub(v["start"].as_u64()?)).ok_or("E_RANGE: simulation interval")?;
    let actual=calculate(s,string(v,"sourceRevision")?,string(v,"system")?,previous.as_ref(),ticks,c)?;
    if &actual!=v{return Err("E_INTEGRITY: simulation window replay mismatch".into());}
    Ok(json!({"verified":true,"scope":"this window only; predecessor state must be verified separately",
        "checkpoint":id,"sourceRevision":v["sourceRevision"],"start":v["start"],"end":v["end"],"chain":v["chain"]}))
}
