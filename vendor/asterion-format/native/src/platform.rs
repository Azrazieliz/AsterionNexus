//! Optional portable work tickets, bounded profiling and lossless semantic recipes.
use crate::{canonical,executor::Environment,persistence::{hash,ident},session::{string,Session},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::{AtomicBool,Ordering};
use std::time::Instant;

fn check(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn seed(v:&Value)->Result<u32>{
    Ok(u32::try_from(v.get("seed").map_or(Some(0),Value::as_u64).ok_or("E_TYPE: seed")?)?)
}
fn validate_ticket(s:&Session,ticket:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    let spec=&ticket["spec"];
    if spec["version"]!=1||spec["numeric"]!="safe-int-v1"||ticket["id"]!=hash(canonical(spec)?.as_bytes()){
        return Err("E_INTEGRITY: work ticket".into());
    }
    let revision=string(spec,"revision")?;
    let m=s.package.manifest(revision)?;
    if m["id"]!=spec["package"]||m["id"]!=s.manifest["id"]||m["dependencies"]!=spec["dependencies"]{
        return Err("E_CONFLICT: work ticket snapshot".into());
    }
    let inputs=spec["inputs"].as_array().filter(|a|(1..=64).contains(&a.len())).ok_or("E_LIMIT: work ticket cases")?;
    if !inputs.iter().all(Value::is_object)||canonical(spec)?.len()>2<<20{
        return Err("E_LIMIT: work ticket inputs".into());
    }
    let entry=string(spec,"entry")?;
    let (owner,id)=entry.split_once('/').ok_or("E_SCOPE")?;
    if m["id"]!=owner||!m["entrypoints"].as_array().ok_or("E_SCHEMA")?.iter().any(|v|v.as_str()==Some(id)){
        return Err("E_SCOPE: work ticket root entry".into());
    }
    Ok(m)
}
fn execute(s:&Session,ticket:&Value,indices:&[Value],c:&AtomicBool)->Result<Value>{
    validate_ticket(s,ticket,c)?;
    let spec=&ticket["spec"];
    let env=Environment::at(&s.package,&s.dependencies,string(spec,"revision")?)?;
    let inputs=spec["inputs"].as_array().ok_or("E_TYPE")?;
    let mut seen=BTreeSet::new();let mut results=vec![];let mut total=0usize;
    if indices.is_empty()||indices.len()>64{return Err("E_LIMIT: work shard".into());}
    for v in indices{
        check(c)?;
        let index=usize::try_from(v.as_u64().ok_or("E_TYPE: case index")?)?;
        if !seen.insert(index)||index>=inputs.len(){return Err("E_RANGE: work case".into());}
        let run=env.run_with(string(spec,"entry")?,&inputs[index],seed(spec)?,false,c)?;
        let value=json!({"index":index,"result":run["result"],"steps":run["steps"],"dependencies":run["dependencies"],
            "receiptHash":hash(canonical(&run)?.as_bytes())});
        total+=canonical(&value)?.len();
        if total>2<<20{return Err("E_LIMIT: work result".into());}
        results.push(value);
    }
    Ok(json!({"ticket":ticket["id"],"results":results}))
}
fn compress(data:&Value)->Result<Value>{
    let items=data.as_array().filter(|a|a.len()<=65536).ok_or("E_LIMIT: compression array")?;
    let raw=canonical(data)?;
    if raw.len()>2<<20{return Err("E_LIMIT: compression value".into());}
    let mut dictionary=vec![];let mut lookup=BTreeMap::new();let mut runs:Vec<[usize;2]>=vec![];
    for value in items{
        let key=canonical(value)?;
        let index=*lookup.entry(key).or_insert_with(||{let i=dictionary.len();dictionary.push(value.clone());i});
        if let Some(last)=runs.last_mut().filter(|r|r[0]==index){last[1]+=1;}
        else{runs.push([index,1]);}
    }
    let mut best=json!({"codec":"dictionary-runs/1","dictionary":dictionary,"runs":runs});
    if items.iter().all(Value::is_i64){
        let ns=items.iter().map(|n|n.as_i64().unwrap_or(0)).collect::<Vec<_>>();
        let mut segments=vec![];let mut at=0;
        while at<ns.len(){
            let start=ns[at];
            let delta=ns.get(at+1).and_then(|n|n.checked_sub(start))
                .filter(|n|n.unsigned_abs()<=9_007_199_254_740_991).unwrap_or(0);
            let mut end=at+1;
            while end<ns.len()&&ns[end].checked_sub(ns[end-1])==Some(delta){end+=1;}
            segments.push(json!([start,delta,end-at]));at=end;
        }
        let arithmetic=json!({"codec":"integer-runs/1","segments":segments});
        if canonical(&arithmetic)?.len()<canonical(&best)?.len(){best=arithmetic;}
    }
    let plain=json!({"codec":"plain/1","items":data});
    if canonical(&plain)?.len()<canonical(&best)?.len(){best=plain;}
    let result=json!({"version":1,"count":items.len(),"contentHash":hash(raw.as_bytes()),"recipe":best});
    Ok(json!({"value":result,"originalBytes":raw.len(),"encodedBytes":canonical(&result)?.len(),
        "lossless":true,"scope":"bounded arrays; exact canonical content, not lossy semantic equivalence"}))
}
fn decompress(recipe:&Value)->Result<Value>{
    if recipe["version"]!=1{return Err("E_CAPABILITY: compression profile".into());}
    let count=usize::try_from(recipe["count"].as_u64().filter(|n|*n<=65536).ok_or("E_LIMIT: compression count")?)?;
    let r=&recipe["recipe"];let mut result=Vec::with_capacity(count);let mut bytes=0usize;
    match string(r,"codec")?{
        "plain/1"=>{result=r["items"].as_array().filter(|a|a.len()==count).ok_or("E_INTEGRITY: count")?.clone();}
        "dictionary-runs/1"=>{
            let dictionary=r["dictionary"].as_array().filter(|a|a.len()<=count).ok_or("E_LIMIT: dictionary")?;
            let runs=r["runs"].as_array().filter(|a|a.len()<=count).ok_or("E_LIMIT: runs")?;
            for run in runs{
                let [index,n]:[usize;2]=serde_json::from_value(run.clone())?;
                let item=dictionary.get(index).ok_or("E_RANGE: dictionary index")?;
                if n==0||n>count-result.len(){return Err("E_RANGE: run extent".into());}
                bytes=bytes.checked_add(canonical(item)?.len().checked_mul(n).ok_or("E_LIMIT")?).ok_or("E_LIMIT")?;
                if bytes>2<<20{return Err("E_LIMIT: decompressed bytes".into());}
                result.extend(std::iter::repeat_n(item.clone(),n));
            }
        }
        "integer-runs/1"=>{
            let segments=r["segments"].as_array().filter(|a|a.len()<=count).ok_or("E_LIMIT: segments")?;
            for segment in segments{
                let [start,delta,n]:[i64;3]=serde_json::from_value(segment.clone())?;
                let n=usize::try_from(n)?;
                if n==0||n>count-result.len(){return Err("E_RANGE: segment extent".into());}
                for i in 0..n{
                    let v=i128::from(start)+i128::from(delta)*(i as i128);
                    if v.unsigned_abs()>9_007_199_254_740_991{return Err("E_RANGE: safe integer".into());}
                    result.push(json!(v as i64));
                }
            }
        }
        _=>return Err("E_CAPABILITY: compression codec".into()),
    }
    let result=json!(result);
    let canonical=canonical(&result)?;
    if result.as_array().map(Vec::len)!=Some(count)||canonical.len()>2<<20||recipe["contentHash"]!=hash(canonical.as_bytes()){
        return Err("E_INTEGRITY: compressed value".into());
    }
    Ok(result)
}
pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    match string(q,"method")?{
        "profileExecution"=>{
            let repeats=q.get("repeats").map_or(Some(1),Value::as_u64).filter(|n|(1..=16).contains(n)).ok_or("E_LIMIT: profiling repetitions")?;
            let entry=string(q,"entry")?;
            let env=s.env()?;
            let mut elapsed=vec![];let mut receipt=None;
            for _ in 0..repeats{
                check(c)?;
                let begin=Instant::now();
                let run=env.run_with(entry,&q["inputs"],seed(q)?,false,c)?;
                elapsed.push(begin.elapsed().as_micros().min(9_007_199_254_740_991) as u64);
                if receipt.as_ref().is_some_and(|r:&Value|r!=&run){return Err("E_INTEGRITY: nondeterministic core receipt".into());}
                receipt=Some(run);
            }
            let run=receipt.ok_or("E_INTERNAL")?;
            let mut calls:BTreeMap<String,u64>=BTreeMap::new();
            for item in run["trace"].as_array().ok_or("E_TYPE")?{
                if let Some(name)=item["enter"].as_str(){*calls.entry(name.to_owned()).or_default()+=1;}
            }
            elapsed.sort();
            Ok(json!({"revision":s.revision,"entry":entry,"steps":run["steps"],"calls":calls,
                "resultBytes":canonical(&run["result"])?.len(),"microseconds":elapsed,"medianMicroseconds":elapsed[elapsed.len()/2],
                "receiptHash":hash(canonical(&run)?.as_bytes()),"profile":"core execution only; no external compute grant; timings are observational"}))
        }
        "jobPlan"=>{
            let spec=json!({"version":1,"numeric":"safe-int-v1","package":s.manifest["id"],"revision":s.revision,
                "dependencies":s.manifest["dependencies"],"entry":string(q,"entry")?,"inputs":q["inputs"],"seed":seed(q)?});
            let ticket=json!({"id":hash(canonical(&spec)?.as_bytes()),"spec":spec});
            validate_ticket(s,&ticket,c)?;
            let n=spec["inputs"].as_array().ok_or("E_TYPE")?.len();
            let shard=q.get("shardSize").map_or(Some(8),Value::as_u64).filter(|n|(1..=64).contains(n)).ok_or("E_LIMIT: shard size")? as usize;
            let shards=(0..n).collect::<Vec<_>>().chunks(shard).map(|p|json!(p)).collect::<Vec<_>>();
            Ok(json!({"ticket":ticket,"shards":shards,"transport":"host-authorized portable ticket; no network dependency"}))
        }
        "jobExecute"=>execute(s,&q["ticket"],q["indices"].as_array().ok_or("E_TYPE: indices")?,c),
        "jobCollect"=>{
            let ticket=&q["ticket"];validate_ticket(s,ticket,c)?;
            let n=ticket["spec"]["inputs"].as_array().ok_or("E_TYPE")?.len();
            let reports=q["reports"].as_array().filter(|a|(1..=64).contains(&a.len())).ok_or("E_LIMIT: work reports")?;
            let mut received=BTreeMap::new();
            for report in reports{
                if report["ticket"]!=ticket["id"]{return Err("E_INTEGRITY: wrong work ticket".into());}
                for value in report["results"].as_array().ok_or("E_TYPE: shard results")?{
                    let i=usize::try_from(value["index"].as_u64().ok_or("E_TYPE")?)?;
                    if i>=n||received.insert(i,value.clone()).is_some(){return Err("E_CONFLICT: duplicate or invalid case".into());}
                }
            }
            if received.len()!=n{return Err("E_RANGE: incomplete work results".into());}
            // Independently recompute, rather than silently trusting unauthenticated workers.
            let expected=execute(s,ticket,&(0..n).map(|i|json!(i)).collect::<Vec<_>>(),c)?;
            if expected["results"]!=json!(received.into_values().collect::<Vec<_>>()){
                return Err("E_INTEGRITY: worker result mismatch".into());
            }
            Ok(json!({"verified":true,"ticket":ticket["id"],"results":expected["results"],
                "verification":"full deterministic recomputation; no acceleration guarantee in verified mode"}))
        }
        "compressValue"=>{
            let id=string(q,"id")?;if !ident(id)||s.manifest["objects"].get(id).is_some(){return Err("E_COLLISION: compressed object identity".into());}
            let result=compress(&q["value"])?;
            Ok(json!({"object":{"id":id,"type":"core:compressed","refs":[],"authority":"fixed","value":result["value"]},
                "originalBytes":result["originalBytes"],"encodedBytes":result["encodedBytes"],"lossless":true,"persisted":false}))
        }
        "decompressValue"=>{
            let o=s.package.object(&s.revision,string(q,"id")?)?;
            if o["type"]!="core:compressed"{return Err("E_TYPE: compressed object".into());}
            Ok(json!({"value":decompress(&o["value"])?,"verified":true,"contentHash":o["value"]["contentHash"]}))
        }
        _=>Err("E_CAPABILITY: platform".into()),
    }
}
