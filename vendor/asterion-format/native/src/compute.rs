//! Initial reusable computational capabilities, all offline and explicitly bounded.
//! Core-only memoization never caches opaque component execution or treats a failed
//! resolution as a successful hit.
use crate::{canonical, persistence::{hash,ident},session::{string,Session},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet,VecDeque};
use std::sync::atomic::{AtomicBool,Ordering};

#[derive(Default)]
pub(crate) struct Cache {
    entries: VecDeque<(String,Value,usize)>,
    bytes: usize,
}
impl Cache {
    fn get(&mut self,key:&str)->Option<Value>{
        let at=self.entries.iter().position(|(k,_,_)|k==key)?;
        let item=self.entries.remove(at)?;
        let result=item.1.clone();
        self.entries.push_back(item);
        Some(result)
    }
    fn put(&mut self,key:String,value:Value)->Result<()> {
        let n=canonical(&value)?.len()+key.len();
        if n>256*1024 {return Ok(());}
        while self.bytes+n>2*1024*1024 || self.entries.len()>=128{
            if let Some((_,_,size))=self.entries.pop_front(){self.bytes-=size;}else{break;}
        }
        self.bytes+=n;
        self.entries.push_back((key,value,n));
        Ok(())
    }
}
fn check_cancel(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn seed(q:&Value)->Result<u32>{
    Ok(u32::try_from(q.get("seed").map_or(Some(0),Value::as_u64).ok_or("E_TYPE: seed")?)?)
}
fn local_id<'a>(owner:&str,address:&'a str)->Option<&'a str>{
    let (p,id)=address.split_once('/')?;
    (p==owner&&ident(id)).then_some(id)
}
// Static closure for the narrow pure local core evaluator. All literal read/call
// targets are visited, including untaken branches. No schema, external import,
// typed relation, opaque code, or dynamic target enters this cache profile.
fn closure(s:&Session,entry:&str,c:&AtomicBool)->Result<Option<BTreeMap<String,String>>>{
    let owner=string(&s.manifest,"id")?;
    let Some(id)=local_id(owner,entry) else{return Ok(None)};
    if !s.manifest["entrypoints"].as_array().ok_or("E_SCHEMA")?.iter().any(|e|e.as_str()==Some(id)){
        return Ok(None);
    }
    let mut pending=vec![(id.to_owned(),true)];
    let mut checked=BTreeSet::new();
    let mut pins=BTreeMap::new();
    let mut budget=8usize<<20;
    while let Some((id,operator))=pending.pop(){
        check_cancel(c)?;
        if !checked.insert((id.clone(),operator)){continue;}
        if checked.len()>256{return Ok(None);}
        let obj=s.package.object(&s.revision,&id)?;
        if obj.get("schema").is_some() || !obj["refs"].as_array().is_some_and(|r|r.is_empty()){
            return Ok(None);
        }
        let Some(pin)=s.manifest["objects"][&id].as_str() else{return Ok(None)};
        pins.insert(id.clone(),pin.to_owned());
        let Some(left)=budget.checked_sub(canonical(&obj)?.len()) else{return Ok(None)};
        budget=left;
        if !operator {
            if obj["type"]=="core:operator" || obj["type"]=="core:gap" || obj["type"]=="component:wasm"{
                return Ok(None);
            }
            continue;
        }
        if obj["type"]!="core:operator"{return Ok(None);}
        let mut nodes=vec![&obj["value"]["body"]];
        for k in ["requires","ensures"]{
            if let Some(a)=obj["value"].get(k){nodes.extend(a.as_array().ok_or("E_TYPE: contract")?);}
        }
        let mut scanned=0;
        while let Some(n)=nodes.pop(){
            scanned+=1;
            if scanned>65536{return Ok(None);}
            if let Some(op)=n["op"].as_str(){
                if op=="read"||op=="call"{
                    let Some(target)=n["target"].as_str().and_then(|a|local_id(owner,a)) else{return Ok(None)};
                    pending.push((target.to_owned(),op=="call"));
                }
                if op=="lit" {continue;}
            }
            match n {Value::Object(o)=>nodes.extend(o.values()),Value::Array(a)=>nodes.extend(a),_=>()}
        }
    }
    Ok(Some(pins))
}
fn run(s:&mut Session,entry:&str,inputs:&Value,seed:u32,c:&AtomicBool)->Result<Value>{
    check_cancel(c)?;
    // Establish current authority/dependency compatibility before consulting a cache.
    s.env()?;
    let pins=closure(s,entry,c)?;
    let key=if let Some(pins)=&pins{
        Some(hash(canonical(&json!({"profile":"core-local-cache/1","package":s.manifest["id"],
            "entry":entry,"inputs":inputs,"seed":seed,"objects":pins}))?.as_bytes()))
    }else{None};
    if let Some(k)=&key{
        if let Some(result)=s.cache.get(k){
            return Ok(json!({"result":result,"cacheHit":true,"key":k,"revision":s.revision,"objects":pins}));
        }
    }
    let receipt=s.env()?.run_with(entry,inputs,seed,false,c)?;
    let result=receipt["result"].clone();
    if let Some(k)=&key{s.cache.put(k.clone(),result.clone())?;}
    Ok(json!({"result":result,"cacheHit":false,"key":key,"revision":s.revision,"objects":pins,"execution":receipt}))
}
fn tool(s:&Session,id:&str)->Result<Value>{
    let o=s.package.object(&s.revision,id)?;
    let v=&o["value"];
    if o["type"]!="core:tool" || v["version"]!=1 || !matches!(v["capability"].as_str(),Some("compute.core"|"compute.wasm"|"compute.hybrid"|"compute.search"|"compute.knowledge")){
        return Err("E_CAPABILITY: incompatible tool declaration".into());
    }
    if v["capability"]=="compute.wasm"&&!s.wasm{return Err("E_PERMISSION: tool requires explicit compute.wasm grant".into());}
    let entry=string(v,"entry")?;
    let target=local_id(string(&s.manifest,"id")?,entry).ok_or("E_SCOPE: local tool entry")?;
    if v["capability"]=="compute.knowledge"{
        let op=s.package.object(&s.revision,target)?;
        if op["type"]!="knowledge:composition"||op["value"]["version"]!=1{return Err("E_CAPABILITY: typed knowledge composition required".into());}
        return Ok(json!({"id":id,"version":1,"title":string(v,"title")?,"entry":entry,
            "inputs":"unbound execution inputs; authoritative facet bindings cannot be overridden",
            "output":"evaluated knowledge result with complete source and execution receipt",
            "capability":v["capability"],"revision":s.revision,"ownerAcceptance":"not-established"}));
    }
    if v["capability"]=="compute.search"{
        let op=s.package.object(&s.revision,target)?;
        if op["type"]!="core:search"||op["value"]["version"]!=1{return Err("E_CAPABILITY: finite search specification required".into());}
        return Ok(json!({"id":id,"version":1,"title":string(v,"title")?,"entry":entry,"inputs":"fixed search parameters",
            "output":"finite search certificate","capability":v["capability"],"revision":s.revision}));
    }
    if v["capability"]=="compute.hybrid"{
        let op=s.package.object(&s.revision,target)?;
        if op["type"]!="core:pipeline"||op["value"]["version"]!=1{return Err("E_CAPABILITY: typed hybrid pipeline required".into());}
        return Ok(json!({"id":id,"version":1,"title":string(v,"title")?,"entry":entry,"inputs":op["value"]["inputs"],
            "output":"typed pipeline result","capability":v["capability"],"revision":s.revision}));
    }
    if !s.manifest["entrypoints"].as_array().ok_or("E_SCHEMA")?.iter().any(|x|x.as_str()==Some(target)){
        return Err("E_SCOPE: tool must bind an exported entry".into());
    }
    let op=s.package.object(&s.revision,target)?;
    if op["type"]!="core:operator"{return Err("E_CAPABILITY: core tool required".into());}
    Ok(json!({"id":id,"version":1,"title":string(v,"title")?,"entry":entry,"inputs":op["value"]["inputs"],
        "output":op["value"]["output"],"capability":v["capability"],"revision":s.revision}))
}
pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check_cancel(c)?;
    match string(q,"method")?{
        "runCached"=>run(s,string(q,"entry")?,&q["inputs"],seed(q)?,c),
        "tools"=>{
            let index=s.manifest["objects"].as_object().ok_or("E_SCHEMA")?;
            if index.len()>4096{return Err("E_LIMIT: tool scan".into());}
            let mut tools=vec![];let mut unavailable=vec![];
            for id in index.keys(){
                check_cancel(c)?;
                if s.package.object(&s.revision,id)?["type"]!="core:tool"{continue;}
                match tool(s,id){Ok(v)=>tools.push(v),Err(e)=>unavailable.push(json!({"id":id,"diagnostic":e.to_string()}))}
            }
            Ok(json!({"tools":tools,"unavailable":unavailable}))
        }
        "invokeTool"=>{
            let d=tool(s,string(q,"id")?)?;
            let result=if d["capability"]=="compute.search"{
                let target=local_id(string(&s.manifest,"id")?,string(&d,"entry")?).ok_or("E_SCOPE")?;
                let search=s.package.object(&s.revision,target)?;
                let result=crate::search::solve(s,&search["value"],&q["inputs"],c)?;
                json!({"result":result,"cacheHit":false,"revision":s.revision})
            }else if d["capability"]=="compute.knowledge"{
                let mut invocation=json!({"method":"knowledgeApply","expected":s.revision,
                    "address":d["entry"],"inputs":q["inputs"],"seed":seed(q)?});
                // Budgets and resource verification are host request choices,
                // never document-authored grants or executable filesystem paths.
                for key in ["executionBudget","verifyResources"]{
                    if let Some(value)=q.get(key){invocation[key]=value.clone();}
                }
                let receipt=crate::knowledge::request(s,&invocation,c)?;
                json!({"result":receipt["result"],"execution":receipt,"cacheHit":false,"revision":s.revision})
            }else if d["capability"]=="compute.hybrid"{
                let receipt=crate::model_graph::request(s,&json!({"method":"hybridRun","address":d["entry"],"inputs":q["inputs"]}),c)?;
                let result=receipt["result"].get("core").cloned().unwrap_or_else(||receipt["result"].clone());
                json!({"result":result,"execution":receipt,"cacheHit":false,"revision":s.revision})
            }else if d["capability"]=="compute.wasm"{
                // No core-cache reuse or implicit grant for component execution.
                let receipt=s.env()?.run_with(string(&d,"entry")?,&q["inputs"],seed(q)?,s.wasm,c)?;
                json!({"result":receipt["result"],"execution":receipt,"cacheHit":false,"revision":s.revision})
            }else{run(s,string(&d,"entry")?,&q["inputs"],seed(q)?,c)?};
            Ok(json!({"tool":d,"computation":result}))
        }
        "virtual"=>{
            let id=string(q,"id")?;
            let o=s.package.object(&s.revision,id)?;
            let v=&o["value"];
            if o["type"]!="core:virtual"||v["version"]!=1{return Err("E_CAPABILITY: virtual recipe".into());}
            let count=v["count"].as_u64().filter(|n|*n<=9_007_199_254_740_991).ok_or("E_LIMIT: virtual extent")?;
            let start=q.get("start").map_or(Some(0),Value::as_u64).ok_or("E_TYPE: start")?;
            let limit=q.get("limit").map_or(Some(0),Value::as_u64).filter(|n|*n<=64).ok_or("E_LIMIT: virtual page")?;
            if start>count{return Err("E_RANGE".into());}
            let entry=string(v,"entry")?;
            let param=string(v,"indexParameter")?;
            if !ident(param){return Err("E_TYPE: index parameter".into());}
            let mut inputs=v["inputs"].clone();
            if !inputs.is_object(){return Err("E_TYPE: virtual inputs".into());}
            let recipe_seed=seed(v)?;
            let end=start.saturating_add(limit).min(count);
            let mut items=vec![];let mut size=0usize;
            for index in start..end{
                check_cancel(c)?;
                inputs[param]=json!(index);
                let computed=run(s,entry,&inputs,recipe_seed,c)?;
                let item=json!({"index":index,"value":computed["result"],"cacheHit":computed["cacheHit"],"key":computed["key"]});
                size+=canonical(&item)?.len();
                if size>2<<20{return Err("E_LIMIT: virtual output".into());}
                items.push(item);
            }
            Ok(json!({"kind":"virtual","count":count,"recipe":s.manifest["objects"][id],"revision":s.revision,"items":items,
                "next":if end<count{json!(end)}else{Value::Null}}))
        }
        "inverse"=>{
            let entry=string(q,"entry")?;
            let param=string(q,"parameter")?;
            if !ident(param){return Err("E_TYPE: search parameter".into());}
            let lo=q["min"].as_i64().ok_or("E_TYPE: minimum")?;
            let hi=q["max"].as_i64().ok_or("E_TYPE: maximum")?;
            let step=q.get("step").map_or(Some(1),Value::as_i64).filter(|n|*n>0).ok_or("E_TYPE: step")?;
            let count=(i128::from(hi)-i128::from(lo))/i128::from(step)+1;
            if hi<lo || lo.unsigned_abs()>9_007_199_254_740_991 || hi.unsigned_abs()>9_007_199_254_740_991 || !(1..=256).contains(&count){
                return Err("E_LIMIT: inverse search extent".into());
            }
            let goal=q.get("equals").ok_or("E_TYPE: desired result")?;
            let mut inputs=q["inputs"].clone();
            if !inputs.is_object(){return Err("E_TYPE: inverse inputs".into());}
            let mut solutions=vec![];let mut rejected=vec![];let mut unknown=vec![];
            for i in 0..count{
                check_cancel(c)?;
                let n=i64::try_from(i128::from(lo)+i*i128::from(step))?;
                inputs[param]=json!(n);
                match run(s,entry,&inputs,seed(q)?,c){
                    Ok(result) if &result["result"]==goal=>solutions.push(json!({"input":n,"result":result["result"]})),
                    Ok(_)=>rejected.push(json!(n)),
                    Err(e)=>unknown.push(json!({"input":n,"diagnostic":e.to_string()})),
                }
            }
            check_cancel(c)?;
            Ok(json!({"solutions":solutions,"nonMatching":rejected,"unresolved":unknown,"tested":count as u32,
                "scope":"finite enumerated integer domain, exact equality only; no global invertibility claim",
                "status":if !unknown.is_empty(){"unresolved"}else if solutions.len()>1{"multiple"}else if solutions.is_empty(){"no-match-in-domain"}else{"unique-in-domain"}}))
        }
        "controlledExperiment"=>{
            let entries=q["entries"].as_array().filter(|a|(1..=8).contains(&a.len())).ok_or("E_LIMIT: experiment entries")?;
            let cases=q["cases"].as_array().filter(|a|!a.is_empty()&&a.len()<=64&&a.len()*entries.len()<=128).ok_or("E_LIMIT: experiment cases")?;
            let mut results=vec![];
            let mut observation_bytes=0usize;
            for entry in entries{
                let entry=entry.as_str().ok_or("E_TYPE: entry")?;
                let mut observations=vec![];let mut matched=0;let mut counterexamples=0;let mut unresolved=0;
                for (i,case) in cases.iter().enumerate(){
                    check_cancel(c)?;
                    if !case["inputs"].is_object(){return Err("E_TYPE: experiment inputs".into());}
                    let outcome=match run(s,entry,&case["inputs"],seed(q)?,c){
                        Ok(r)=>{
                            let actual=r["result"].clone();
                            let status=match case.get("expected"){
                                Some(v) if *v==actual=>{matched+=1;"matches"},
                                Some(_)=>{counterexamples+=1;"counterexample"},
                                None=>"observed",
                            };
                            json!({"case":i,"inputs":case["inputs"],"actual":actual,"expected":case.get("expected"),"status":status})
                        }
                        Err(e)=>{unresolved+=1;json!({"case":i,"inputs":case["inputs"],"status":"unresolved","diagnostic":e.to_string()})}
                    };
                    observation_bytes+=canonical(&outcome)?.len();
                    if observation_bytes>2<<20{return Err("E_LIMIT: observation output".into());}
                    observations.push(outcome);
                }
                let mut variables:BTreeMap<String,[u32;2]>=BTreeMap::new();
                for i in 0..observations.len(){for j in i+1..observations.len(){
                    let a=&observations[i];let b=&observations[j];
                    if a.get("actual").is_none()||b.get("actual").is_none(){continue;}
                    let x=a["inputs"].as_object().ok_or("E_TYPE")?;let y=b["inputs"].as_object().ok_or("E_TYPE")?;
                    if !x.keys().eq(y.keys()){continue;}
                    let differing=x.keys().filter(|k|x[*k]!=y[*k]).collect::<Vec<_>>();
                    if differing.len()==1{
                        let slot=variables.entry(differing[0].clone()).or_default();
                        slot[if a["actual"]==b["actual"]{0}else{1}]+=1;
                    }
                }}
                let sensitivity=variables.into_iter().map(|(name,counts)|json!({"variable":name,
                    "sameOutputPairs":counts[0],"changedOutputPairs":counts[1]})).collect::<Vec<_>>();
                results.push(json!({"entry":entry,"matches":matched,"counterexamples":counterexamples,"unresolved":unresolved,
                    "observations":observations,"oneVariablePairs":sensitivity}));
            }
            check_cancel(c)?;
            Ok(json!({"revision":s.revision,"results":results,"seed":seed(q)?,
                "evidenceKind":"finite controlled execution observations; neither causal proof nor universal invariant",
                "expectedOrigin":"caller-supplied; independence must be established by caller"}))
        }
        "representationPlan"=>{
            let id=string(q,"id")?;
            if !ident(id)||s.manifest["objects"].get(id).is_some(){return Err("E_COLLISION: representation identity".into());}
            let address=string(q,"source")?;let env=s.env()?;
            let o=env.resolve(env.root_id(),address)?;
            let path=q.get("path").map_or(Some("/value"),Value::as_str).ok_or("E_TYPE: path")?;
            if path!="/value"&&!path.starts_with("/value/"){return Err("E_SCOPE: value projection".into());}
            let data=o.pointer(path).ok_or("E_DEFINITION: projection path")?;
            let (block,loss)=match string(q,"projection")?{
                "scalar" if data.is_string()||data.is_boolean()||data.is_i64()=>{
                    (json!({"kind":"binding","source":address,"path":path,"label":string(q,"title")?,
                        "editable":address.split_once('/').is_some_and(|(p,_)|p==env.root_id())&&o["authority"]=="editable"}),
                    "Exact scalar binding; edit may change underlying value if authorized.")
                }
                "series" if data.as_array().is_some_and(|a|(2..=4096).contains(&a.len())&&a.iter().all(Value::is_i64))=>{
                    (json!({"kind":"series","source":address,"path":path}),
                    "Visual projection omits exact sample labels; inverse is not defined.")
                }
                "table" if data.as_array().is_some_and(|a|a.iter().all(Value::is_object))=>{
                    let columns=q["columns"].as_array().filter(|a|(1..=6).contains(&a.len())&&a.iter().all(Value::is_string)).ok_or("E_TYPE: columns")?;
                    (json!({"kind":"table","source":address,"path":path,"columns":columns}),
                    "Selected columns and bounded displayed rows only; original records retained.")
                }
                _=>return Err("E_CAPABILITY: incompatible representation conversion".into()),
            };
            Ok(json!({"source":address,"revision":s.revision,"informationLoss":loss,"committed":false,
                "object":{"id":id,"type":"core:representation","authority":"editable","refs":[],
                    "value":{"kind":"publication","title":string(q,"title")?,"theme":"ivory","blocks":[block]}}}))
        }
        "objectRef"=>{
            let address=string(q,"address")?;
            let (owner,id)=address.split_once('/').ok_or("E_SCOPE")?;
            let env=s.env()?;
            let object=env.resolve(env.root_id(),address)?;
            let (_,revision,manifest)=env.snapshot(owner)?;
            if q.get("revision").is_some_and(|v|v.as_str()!=Some(revision)) ||
               q.get("hash").is_some_and(|v|v!=&manifest["objects"][id]){
                return Err("E_CONFLICT: frozen object reference".into());
            }
            Ok(json!({"address":address,"revision":revision,"hash":manifest["objects"][id],"authority":object["authority"],
                "type":object["type"],"object":object,"policy":"frozen"}))
        }
        _=>Err("E_CAPABILITY".into()),
    }
}
