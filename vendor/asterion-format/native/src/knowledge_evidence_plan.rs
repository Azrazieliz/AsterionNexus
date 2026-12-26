//! Plan inspection of competing Character hypotheses without assigning
//! identity. Canonical distinctions and opposing image observations have
//! different meanings and therefore never share a coverage objective.
use super::{Budget,Result,Value,json};
use std::collections::{BTreeMap,BTreeSet};
use std::cmp::Reverse;

fn exact_panel<K:Ord+serde::Serialize>(options:BTreeMap<K,usize>,others:&[&str],states:usize,b:&mut Budget<'_>)->Result<Value>{
    // Exact minimum set cover when the full dynamic program fits the
    // actual work and memory admission.
    // Equal masks are interchangeable for cost. Retain the first in stable
    // order, and report which alternatives have no separating observation.
    let mut keys=Vec::new();
    let mut union=0;
    let mut seen=vec![false;states];
    for (key,mask) in options{
        b.charge(1,0)?;
        if mask!=0&&!seen[mask]{seen[mask]=true;keys.push((key,mask));union|=mask;}
    }
    let mut distance=vec![usize::MAX;states];
    let mut path=vec![(0usize,0usize);states];
    distance[0]=0;
    // Every edge adds a bit. Any complete cover must contain an option
    // covering the first uncovered alternative and can take it first.
    for mask in 0..union{
        if distance[mask]==usize::MAX{continue}
        let first=1usize<<(union&!mask).trailing_zeros();
        b.charge(1+keys.len()as u64*4,0)?;
        for (i,(_,covers)) in keys.iter().enumerate(){
            if *covers&first==0{continue}
            let next=mask|*covers;
            if distance[next]>distance[mask]+1{
                distance[next]=distance[mask]+1;
                path[next]=(mask,i);
            }
        }
    }
    let labels=|mask:usize|others.iter().enumerate().filter_map(|(i,id)|(mask&(1<<i)!=0).then_some(*id)).collect::<Vec<_>>();
    let mut steps=Vec::new();
    let mut mask=union;
    while mask!=0{
        let (prior,index)=path[mask];
        let (key,coverage)=keys.get(index).ok_or("E_INVARIANT: incomplete contrast panel")?;
        if prior>=mask||prior|*coverage!=mask{return Err("E_INVARIANT: contrast coverage chain".into())}
        steps.push(json!({"key":key,"alternatives":labels(*coverage),"additional":labels(mask&!prior)}));
        mask=prior;
    }
    steps.reverse();
    Ok(json!({"checks":steps,"unresolved":labels(!union),"covered":union.count_ones(),"minimumProven":true}))
}

// The exact cover algorithm is exponential in the number of alternatives,
// not in visual detail. For larger rosters use a complete sparse cover with
// a stable greedy order and an inverted incidence index. Every separable
// alternative is covered and every other one explicitly remains unresolved;
// no claim of the smallest possible set is made by this route.
fn panel<K:Ord+serde::Serialize>(options:BTreeMap<K,BTreeSet<usize>>,others:&[&str],b:&mut Budget<'_>)->Result<Value>{
    let links=options.values().try_fold(0u64,|sum,ids|->Result<u64>{
        b.charge(ids.len()as u64+1,0)?;
        if ids.last().is_some_and(|&j|j>=others.len()){return Err("E_INTEGRITY: unknown contrast alternative".into());}
        Ok(sum.checked_add(ids.len()as u64).ok_or("E_LIMIT: contrast incidence")?)
    })?;
    if links==0{return Ok(json!({"checks":[],"unresolved":others,"covered":0,"minimumProven":true}));}
    let count=others.len()as u64;
    let keys=options.len()as u64;
    let label_bytes=options.values().flatten().try_fold(0u64,|sum,&i|sum.checked_add(others[i].len()as u64).ok_or("E_LIMIT: contrast labels"))?;
    let unresolved_bytes=others.iter().try_fold(0u64,|sum,id|sum.checked_add(id.len()as u64).ok_or("E_LIMIT: contrast labels"))?;
    let sparse=links.checked_mul(192).and_then(|n|n.checked_add(label_bytes.checked_mul(2)?))
        .and_then(|n|n.checked_add(unresolved_bytes)).and_then(|n|n.checked_add(count.checked_mul(128)?))
        .and_then(|n|n.checked_add(keys.checked_mul(512)?)).and_then(|n|n.checked_add(8192))
        .ok_or("E_LIMIT: contrast coverage workspace")?;
    let free=b.limits.memory_bytes.checked_sub(sparse).ok_or("E_RESOURCE_EXHAUSTED: complete contrast coverage")?;
    let states=u32::try_from(others.len()).ok().and_then(|bits|1usize.checked_shl(bits));
    let exact=states.filter(|&states|{
        let table=(states as u64).checked_mul(48);
        let work=(states as u64).checked_mul(1u64.saturating_add(keys.saturating_mul(4)));
        table.is_some_and(|n|n<=free)&&work.is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)/2)
    });
    if let Some(states)=exact{
        let masks=options.into_iter().map(|(key,ids)|(key,ids.into_iter().fold(0usize,|mask,i|mask|(1usize<<i)))).collect();
        return exact_panel(masks,others,states,b);
    }

    let rows=options.into_iter().filter(|(_,indices)|!indices.is_empty()).collect::<Vec<_>>();
    let mut incidence=vec![Vec::<usize>::new();others.len()];
    let mut remaining=Vec::with_capacity(rows.len());
    let mut priority=BTreeSet::<(Reverse<usize>,usize)>::new();
    for (i,(_,indices)) in rows.iter().enumerate(){
        b.charge(indices.len()as u64+1,0)?;
        remaining.push(indices.len());priority.insert((Reverse(indices.len()),i));
        for &j in indices{
            incidence.get_mut(j).ok_or("E_INTEGRITY: unknown contrast alternative")?.push(i);
        }
    }
    let coverable=incidence.iter().filter(|v|!v.is_empty()).count();
    let unresolved=incidence.iter().enumerate().filter_map(|(i,options)|options.is_empty().then_some(others[i])).collect::<Vec<_>>();
    let mut covered=vec![false;others.len()];let mut steps=Vec::new();let mut total=0usize;
    while let Some((Reverse(gain),i))=priority.pop_first(){
        b.branch()?;
        if gain==0{break;}
        let (key,indices)=&rows[i];
        if remaining[i]!=gain{return Err("E_INVARIANT: contrast priority drift".into());}
        let mut additional=Vec::new();
        // Removing the winning check before updating uncovered alternatives
        // avoids reinserting it. Every other option is decremented exactly
        // once per newly covered alternative, not by rescanning the roster.
        remaining[i]=0;
        for &j in indices{
            b.charge(1,0)?;
            if covered[j]{continue;}
            covered[j]=true;additional.push(others[j]);total+=1;
            for &k in &incidence[j]{
                b.charge(4,0)?;
                if k==i||remaining[k]==0{continue;}
                let old=remaining[k];
                if !priority.remove(&(Reverse(old),k)){return Err("E_INVARIANT: missing contrast priority".into());}
                remaining[k]-=1;
                if remaining[k]>0{priority.insert((Reverse(remaining[k]),k));}
            }
        }
        if additional.len()!=gain{return Err("E_INVARIANT: contrast cover gain drift".into());}
        steps.push(json!({"key":key,"alternatives":indices.iter().map(|&j|others[j]).collect::<Vec<_>>(),"additional":additional}));
    }
    if total!=coverable{return Err("E_INVARIANT: incomplete contrast coverage".into());}
    Ok(json!({"checks":steps,"unresolved":unresolved,"covered":total,"minimumProven":false}))
}

pub(super) fn plan(rows:&[Value],index:usize,out:&Value,b:&mut Budget<'_>)->Result<Value>{
    if rows.len()<2{return Ok(Value::Null)}
    if index>=rows.len(){return Err("E_LIMIT: exact comparison roster".into())}
    let mut links=0u64;
    for pair in out["nextObservations"].as_array().into_iter().flatten(){
        b.branch()?;links=links.checked_add(pair["check"].as_array().map_or(0,Vec::len)as u64).ok_or("E_LIMIT: contrast incidence")?;
    }
    for pair in out["contrasts"].as_array().into_iter().flatten(){
        b.branch()?;links=links.checked_add(pair["regions"].as_array().map_or(0,Vec::len)as u64).ok_or("E_LIMIT: contrast incidence")?;
    }
    let resident=links.checked_mul(160).and_then(|n|n.checked_add((rows.len()as u64).checked_mul(192)?))
        .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: contrast planner inputs")?;
    let mut free=b.limits.memory_bytes.checked_sub(resident).ok_or("E_RESOURCE_EXHAUSTED: contrast planner inputs")?;
    let mut others=Vec::new();
    for (i,row) in rows.iter().enumerate(){
        if i!=index{others.push(crate::operative::field(&row["model"],"identity")?);}
    }
    let index_by_id=others.iter().enumerate().map(|(i,&id)|(id,i)).collect::<BTreeMap<_,_>>();
    if index_by_id.len()!=others.len(){return Err("E_INTEGRITY: repeated comparison alternative".into());}
    let bit=|id:&str|->Result<usize>{
        index_by_id.get(id).copied().ok_or_else(||"E_INTEGRITY: unknown comparison alternative".into())
    };
    let mut families=BTreeMap::new();
    for pair in out["nextObservations"].as_array().into_iter().flatten(){
        let mask=bit(crate::operative::field(pair,"other")?)?;
        for family in pair["check"].as_array().ok_or("E_TYPE: canonical distinctions")?{
            let key=family.as_str().ok_or("E_TYPE: canonical family identity")?;
            b.charge(key.len()as u64+16,0)?;
            families.entry(key).or_insert_with(BTreeSet::new).insert(mask);
        }
    }
    let mut supporting=BTreeMap::new();let mut opposing=BTreeMap::new();
    for pair in out["contrasts"].as_array().into_iter().flatten(){
        let mask=bit(crate::operative::field(pair,"alternative")?)?;
        for region in pair["regions"].as_array().ok_or("E_TYPE: observed contrasts")?{
            b.charge(16,0)?;
            let cell=region["cell"].as_u64().filter(|v|*v<16).ok_or("E_SHAPE: observed cell")?;
            let n=|k:&str|region[k].as_array().map_or(0,Vec::len);
            // Use the same one-sided contrasts as the hypothesis path.
            if n("supports")>=2&&n("opposes")==0{supporting.entry(cell).or_insert_with(BTreeSet::new).insert(mask);}
            if n("opposes")>=2&&n("supports")==0{opposing.entry(cell).or_insert_with(BTreeSet::new).insert(mask);}
        }
    }
    let canonical=if out["nextObservations"].is_array(){
        b.with_memory_cap(free,|b|panel(families,&others,b))?
    }else{Value::Null};
    free=free.checked_sub(crate::native_program::value_bytes(&canonical,free,0)?).ok_or("E_RESOURCE_EXHAUSTED: retained canonical contrast panel")?;
    let against=b.with_memory_cap(free,|b|panel(opposing,&others,b))?;
    free=free.checked_sub(crate::native_program::value_bytes(&against,free,0)?).ok_or("E_RESOURCE_EXHAUSTED: retained opposing contrast panel")?;
    let supporting=b.with_memory_cap(free,|b|panel(supporting,&others,b))?;
    Ok(json!({"schema":"asterion.character-inspection/1","canonical":canonical,
        "opposing":against,"supporting":supporting,"identityAssigned":false,"canonicalWrite":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;
    #[test]fn small_roster_remains_exact_minimum_and_stable(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let options=BTreeMap::from([("A",BTreeSet::from([0,1])),("B",BTreeSet::from([0,2])),
            ("C",BTreeSet::from([1,3])),("D",BTreeSet::from([0,1]))]);
        let result=panel(options,&["one","two","three","four","unresolved"],&mut b).unwrap();
        assert_eq!(result["minimumProven"],true);assert_eq!(result["covered"],4);
        assert_eq!(result["unresolved"],json!(["unresolved"]));
        assert_eq!(result["checks"].as_array().unwrap().len(),2);
        assert_eq!(result["checks"][0]["key"],"B");assert_eq!(result["checks"][1]["key"],"C");
    }
    #[test]fn large_roster_covers_all_separable_alternatives_without_machine_word_bound(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let names=(0..100).map(|i|format!("Character {i}")).collect::<Vec<_>>();
        let names=names.iter().map(String::as_str).collect::<Vec<_>>();
        let options=BTreeMap::from([("A",(0..60).collect::<BTreeSet<_>>()),
            ("B",(30..99).collect::<BTreeSet<_>>()),("C",(0..99).step_by(2).collect::<BTreeSet<_>>())]);
        let result=panel(options,&names,&mut b).unwrap();
        assert_eq!(result["minimumProven"],false);assert_eq!(result["covered"],99);
        assert_eq!(result["unresolved"],json!(["Character 99"]));
        let additional=result["checks"].as_array().unwrap().iter().flat_map(|r|r["additional"].as_array().unwrap())
            .map(|r|r.as_str().unwrap()).collect::<BTreeSet<_>>();
        assert_eq!(additional.len(),99);
        assert!(names[..99].iter().all(|id|additional.contains(id)));
    }
}
