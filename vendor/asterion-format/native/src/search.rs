//! Complete finite-domain search over explicit typed, pinned constraints.
//! No unbounded proof or unknown-to-false conversion is performed.
use crate::{canonical,persistence::{hash,ident},session::{Session,string},Result};
use serde_json::{json,Value,Map};
use std::{collections::BTreeSet,sync::atomic::{AtomicBool,Ordering}};
const SAFE:i64=9_007_199_254_740_991;
fn cancel(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn scalar(v:&Value)->bool{
    v.as_i64().is_some_and(|x|(-SAFE..=SAFE).contains(&x))||v.is_boolean()||v.as_str().is_some_and(|s|s.len()<=1024)
}
enum Domain{
    Values(Vec<Value>),
    Range{lo:i64,step:i64,len:u64},
}
impl Domain{
    fn len(&self)->u64{match self{Self::Values(v)=>v.len()as u64,Self::Range{len,..}=>*len}}
    fn at(&self,index:u64)->Result<Value>{
        if index>=self.len(){return Err("E_RANGE: domain index".into());}
        match self{
            Self::Values(v)=>Ok(v[index as usize].clone()),
            Self::Range{lo,step,..}=>Ok(json!(i64::try_from(i128::from(*lo)+i128::from(index)*i128::from(*step))?)),
        }
    }
}
fn domain(v:&Value,paged:bool)->Result<Domain>{
    if let Some(values)=v.as_array(){
        if values.is_empty()||values.len()>256||values.iter().any(|v|!scalar(v)){return Err("E_LIMIT: scalar domain".into());}
        let mut seen=BTreeSet::new();
        for value in values{if !seen.insert(canonical(value)?){return Err("E_TYPE: duplicate domain value".into());}}
        return Ok(Domain::Values(values.clone()));
    }
    let lo=v["min"].as_i64().filter(|x|(-SAFE..=SAFE).contains(x)).ok_or("E_TYPE: domain minimum")?;
    let hi=v["max"].as_i64().filter(|x|(-SAFE..=SAFE).contains(x)).ok_or("E_TYPE: domain maximum")?;
    let step=v.get("step").map_or(Some(1),Value::as_i64).filter(|x|*x>0).ok_or("E_TYPE: domain step")?;
    if hi<lo{return Err("E_RANGE: reversed domain".into());}
    let count=(i128::from(hi)-i128::from(lo))/i128::from(step)+1;
    let limit=if paged{i128::from(SAFE)}else{256};
    if count>limit{return Err("E_LIMIT: domain extent".into());}
    Ok(Domain::Range{lo,step,len:u64::try_from(count)?})
}
pub(crate) fn solve(s:&Session,problem:&Value,fixed:&Value,c:&AtomicBool)->Result<Value>{
    solve_range(s,problem,fixed,None,c)
}
pub(crate) fn solve_page(s:&Session,q:&Value,c:&AtomicBool)->Result<Value>{
    solve_range(s,&q["problem"],&q["inputs"],Some(q),c)
}
fn solve_range(s:&Session,problem:&Value,fixed:&Value,page:Option<&Value>,c:&AtomicBool)->Result<Value>{
    cancel(c)?;
    if problem["version"]!=1{return Err("E_COMPATIBILITY: finite constraint profile".into());}
    if canonical(problem)?.len()>256*1024||canonical(fixed)?.len()>64*1024{return Err("E_LIMIT: search specification".into());}
    let mut inputs=fixed.as_object().filter(|v|v.len()<=64).ok_or("E_TYPE: fixed inputs")?.clone();
    let problem_hash=hash(canonical(&json!({"specification":problem,"inputs":fixed}))?.as_bytes());
    if let Some(q)=page{
        if q["expected"].as_str()!=Some(s.revision.as_str()){
            return Err("E_CONFLICT: search snapshot".into());
        }
        let start=q["start"].as_u64().ok_or("E_TYPE: search start")?;
        if (start>0||q.get("problemHash").is_some())&&q["problemHash"].as_str()!=Some(problem_hash.as_str()){
            return Err("E_CONFLICT: search problem changed".into());
        }
    }
    let mut dimensions=vec![];let mut total=1u64;
    let max_total=if page.is_some(){SAFE as u64}else{4096};
    for(k,v)in problem["domains"].as_object().filter(|v|(1..=8).contains(&v.len())).ok_or("E_LIMIT: search dimensions")?{
        if !ident(k)||inputs.contains_key(k){return Err("E_TYPE: overlapping or invalid domain parameter".into());}
        let values=domain(v,page.is_some())?;
        total=total.checked_mul(values.len()).filter(|n|*n<=max_total).ok_or("E_LIMIT: candidate product")?;
        dimensions.push((k.clone(),values));
    }
    let constraints=problem["constraints"].as_array().filter(|a|(1..=16).contains(&a.len())).ok_or("E_LIMIT: constraints")?;
    let empty=vec![];
    let objectives=match problem.get("objectives"){None=>&empty,Some(v)=>v.as_array().filter(|a|a.len()<=4).ok_or("E_LIMIT: objectives")?};
    let (start,end,requested_count)=if let Some(q)=page{
        let start=q["start"].as_u64().filter(|n|*n<total).ok_or("E_RANGE: search start")?;
        let n=q["count"].as_u64().filter(|n|(1..=4096).contains(n)).ok_or("E_LIMIT: search page count")?;
        (start,start.saturating_add(n).min(total),n)
    }else{(0,total,total)};
    let tested=end-start;
    if tested*(constraints.len()+objectives.len())as u64>8192{return Err("E_LIMIT: aggregate evaluations".into());}
    let keep=problem.get("limit").map_or(Some(16),Value::as_u64).filter(|n|(1..=128).contains(n)).ok_or("E_LIMIT: retained solutions")? as usize;
    let seed=u32::try_from(problem.get("seed").map_or(Some(0),Value::as_u64).ok_or("E_TYPE: seed")?)?;
    let env=s.env()?;
    // Require declared root core entrypoints; static type mismatch is not a
    // valid unsatisfiable result. Runtime failures remain unresolved.
    let mut names:BTreeSet<String>=inputs.keys().cloned().collect();
    names.extend(dimensions.iter().map(|(k,_)|k.clone()));
    let verify=|entry:&str,output:&str|->Result<()>{
        let (owner,id)=entry.split_once('/').ok_or("E_SCOPE: search entry")?;
        if owner!=env.root_id()||!s.manifest["entrypoints"].as_array().ok_or("E_SCHEMA")?.iter().any(|x|x.as_str()==Some(id)){return Err("E_SCOPE: exported local search entry required".into());}
        let o=env.resolve(owner,entry)?;
        if o["type"]!="core:operator"||o["value"]["output"]!=output||!o["value"]["inputs"].as_object().is_some_and(|v|v.keys().cloned().collect::<BTreeSet<_>>()==names){return Err("E_TYPE: search signature".into());}
        Ok(())
    };
    for constraint in constraints{verify(string(constraint,"entry")?,"bool")?;}
    let mut directions=vec![];
    for objective in objectives{
        verify(string(objective,"entry")?,"int")?;
        directions.push(match string(objective,"direction")?{"min"=>1i128,"max"=>-1i128,_=>return Err("E_TYPE: objective direction".into())});
    }
    let mut solutions:Vec<(Vec<i128>,String,Value)>=vec![];let mut feasible=0usize;let mut rejected=0usize;let mut unresolved=0usize;
    let mut gaps=vec![];let mut work=0u64;let mut evidence=sha2::Sha256::new();
    use sha2::Digest;
    for i in start..end{
        cancel(c)?;
        let mut at=i;
        for(k,values)in dimensions.iter().rev(){
            inputs.insert(k.clone(),values.at(at%values.len())?);at/=values.len();
        }
        let args=Value::Object(inputs.clone());
        let mut false_result=false;let mut error=None;
        let mut evaluate=|entry:&str|->Result<Value>{
            // Charge failed calls conservatively as well as successful calls.
            match env.run_with(entry,&args,seed,false,c){
                Ok(r)=>{work=work.saturating_add(r["steps"].as_u64().unwrap_or(10000));Ok(r["result"].clone())},
                Err(e)=>{work=work.saturating_add(10000);Err(e)}
            }
        };
        for constraint in constraints{
            let entry=string(constraint,"entry")?;
            match evaluate(entry){
                Ok(v) if v==false=>{false_result=true;break;},
                Ok(v) if v==true=>{},
                Ok(_)=>{error=Some("E_TYPE: nonboolean constraint".to_owned());},
                Err(e)=>{error=Some(e.to_string());}
            }
        }
        let mut rank=vec![];let mut scores=vec![];
        if !false_result&&error.is_none(){
            for(objective,direction)in objectives.iter().zip(&directions){
                match evaluate(string(objective,"entry")?){
                    Ok(v) if v.is_i64()=>{let n=v.as_i64().unwrap();scores.push(n);rank.push(i128::from(n)*direction);},
                    Ok(_)=>{error=Some("E_TYPE: noninteger objective".into());break;},
                    Err(e)=>{error=Some(e.to_string());break;}
                }
            }
        }
        cancel(c)?;
        if work>2_000_000{return Err("E_LIMIT: aggregate search execution steps".into());}
        let variable=Value::Object(dimensions.iter().map(|(k,_)|(k.clone(),args[k].clone())).collect::<Map<_,_>>());
        let status=if false_result{rejected+=1;"rejected"}else if let Some(e)=&error{
            unresolved+=1;
            if gaps.len()<32{gaps.push(json!({"assignment":variable,"diagnostic":e}));}
            "unresolved"
        }else{
            feasible+=1;
            let record=json!({"assignment":variable,"scores":scores});
            solutions.push((rank,canonical(&variable)?,record));solutions.sort_by(|a,b|(&a.0,&a.1).cmp(&(&b.0,&b.1)));solutions.truncate(keep);
            "feasible"
        };
        let row=canonical(&json!({"assignment":variable,"status":status,"scores":scores,"error":error}))?;
        evidence.update((row.len() as u64).to_le_bytes());evidence.update(row.as_bytes());
    }
    let evidence=format!("{:x}",evidence.finalize());
    let solutions=solutions.into_iter().map(|(_,_,r)|r).collect::<Vec<_>>();
    let window_status=if unresolved>0{"unresolved"}else if feasible==0{"infeasible-in-domain"}else if objectives.is_empty(){"feasible-in-domain"}else{"optimal-in-domain"};
    let complete=start==0&&end==total;
    let status=if complete{window_status}else{"partial-window"};
    let mut result=json!({"version":1,"revision":s.revision,"problem":problem_hash,
        "status":status,"tested":tested,"feasible":feasible,"rejected":rejected,"unresolved":unresolved,
        "solutions":solutions,"gaps":gaps,"evidence":evidence,"executionSteps":work,
        "proofScope":if complete{"exhaustive declared finite domains and pinned typed operators only; unresolved cases never establish global optimality or infeasibility"}
            else{"evaluated mixed-radix interval only; scores and feasibility are local to this interval, not global claims"}});
    if page.is_some(){
        result["coverage"]=json!({"start":start,"end":end,"totalCandidates":total,"complete":complete});
        result["windowStatus"]=json!(window_status);
        result["next"]=if end<total{json!({"expected":s.revision,"problemHash":problem_hash,"start":end,"count":requested_count})}else{Value::Null};
    }
    Ok(result)
}

/// Independently replay a complete, contiguous partition of a finite search.
/// Never trust worker counts, scores or claims. Only the expected window
/// digest is supplied; all results and the global ordering are recomputed.
pub(crate) fn collect(s:&Session,q:&Value,c:&AtomicBool)->Result<Value>{
    use sha2::Digest;
    cancel(c)?;
    if q["expected"].as_str()!=Some(s.revision.as_str()){
        return Err("E_CONFLICT: collection revision".into());
    }
    let problem=&q["problem"];let inputs=&q["inputs"];
    let pin=hash(canonical(&json!({"specification":problem,"inputs":inputs}))?.as_bytes());
    if q["problemHash"]!=pin{return Err("E_CONFLICT: collection problem".into());}
    let windows=q["windows"].as_array().filter(|a|(1..=64).contains(&a.len())).ok_or("E_LIMIT: collection windows")?;
    let mut ordered=windows.iter().map(|w|{
        let start=w["start"].as_u64().ok_or("E_TYPE: window start")?;
        let count=w["count"].as_u64().filter(|n|(1..=4096).contains(n)).ok_or("E_LIMIT: window count")?;
        if !crate::schema::digest(&w["evidence"]){return Err("E_INTEGRITY: window digest".into());}
        Ok((start,count,w))
    }).collect::<Result<Vec<_>>>()?;
    ordered.sort_by_key(|x|x.0);
    let mut coverage=0u64;
    for (start,count,_) in &ordered{
        if *start!=coverage{return Err("E_RANGE: overlapping or missing search interval".into());}
        coverage=coverage.checked_add(*count).filter(|n|*n<=65536).ok_or("E_LIMIT: collection candidate budget")?;
    }
    let keep=problem.get("limit").map_or(Some(16),Value::as_u64).filter(|n|(1..=128).contains(n)).ok_or("E_LIMIT: retained solutions")? as usize;
    let mut tested=0u64;let mut total=None;let mut feasible=0u64;let mut rejected=0u64;let mut unresolved=0u64;let mut steps=0u64;
    let mut ranked=Vec::<(Vec<i128>,String,Value)>::new();let mut gaps=vec![];let mut evidence=sha2::Sha256::new();
    let empty=vec![];
    let objectives=match problem.get("objectives"){None=>&empty,Some(x)=>x.as_array().ok_or("E_TYPE: objectives")?};
    for(start,count,w)in ordered{
        cancel(c)?;
        let result=solve_range(s,problem,inputs,Some(&json!({"expected":s.revision,"problemHash":pin,"start":start,"count":count})),c)?;
        let n=result["coverage"]["totalCandidates"].as_u64().ok_or("E_INTERNAL: search coverage")?;
        if total.is_some_and(|t|t!=n)||result["tested"]!=count||result["evidence"]!=w["evidence"]{
            return Err("E_INTEGRITY: search window mismatch".into());
        }
        total=Some(n);tested+=count;
        feasible+=result["feasible"].as_u64().ok_or("E_INTERNAL: search counts")?;
        rejected+=result["rejected"].as_u64().ok_or("E_INTERNAL: search counts")?;
        unresolved+=result["unresolved"].as_u64().ok_or("E_INTERNAL: search counts")?;
        steps=steps.checked_add(result["executionSteps"].as_u64().ok_or("E_INTERNAL: search work")?)
            .filter(|n|*n<=16_000_000).ok_or("E_LIMIT: aggregate collection work")?;
        for row in result["solutions"].as_array().ok_or("E_INTERNAL: solutions")?{
            let scores=row["scores"].as_array().filter(|a|a.len()==objectives.len()).ok_or("E_INTERNAL: scores")?;
            let rank=scores.iter().zip(objectives).map(|(score,objective)|{
                let n=i128::from(score.as_i64().ok_or("E_INTERNAL: score")?);
                Ok(if objective["direction"]=="max"{-n}else{n})
            }).collect::<Result<Vec<_>>>()?;
            ranked.push((rank,canonical(&row["assignment"])?,row.clone()));
        }
        ranked.sort_by(|a,b|(&a.0,&a.1).cmp(&(&b.0,&b.1)));ranked.truncate(keep);
        for gap in result["gaps"].as_array().ok_or("E_INTERNAL: gaps")?{
            if gaps.len()<32{gaps.push(gap.clone());}
        }
        let row=canonical(&json!([start,count,result["evidence"]]))?;
        evidence.update((row.len() as u64).to_le_bytes());evidence.update(row.as_bytes());
    }
    if total!=Some(tested)||coverage!=tested||feasible+rejected+unresolved!=tested{
        return Err("E_RANGE: incomplete search population".into());
    }
    let status=if unresolved>0{"unresolved"}else if feasible==0{"infeasible-in-domain"}
        else if objectives.is_empty(){"feasible-in-domain"}else{"optimal-in-domain"};
    Ok(json!({"version":1,"revision":s.revision,"problem":pin,"verified":true,"status":status,
        "tested":tested,"feasible":feasible,"rejected":rejected,"unresolved":unresolved,
        "solutions":ranked.into_iter().map(|(_,_,r)|r).collect::<Vec<_>>(),"gaps":gaps,
        "evidence":format!("{:x}",evidence.finalize()),"executionSteps":steps,
        "coverage":{"start":0,"end":tested,"totalCandidates":tested,"complete":true},
        "proofScope":"full deterministic replay of a contiguous finite-domain partition; unresolved cases prevent global optimality or infeasibility"}))
}
