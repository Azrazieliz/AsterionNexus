//! Plan inspection of competing Character hypotheses without assigning
//! identity. Canonical distinctions and opposing image observations have
//! different meanings and therefore never share a coverage objective.
use super::{Budget,Result,Value,json};
use std::collections::BTreeMap;

fn panel<K:Ord+serde::Serialize>(options:BTreeMap<K,usize>,others:&[&str],b:&mut Budget<'_>)->Result<Value>{
    // At most eleven alternatives in the admitted 12-Character roster.
    // Equal masks are interchangeable for cost. Retain the first in stable
    // order, and report which alternatives have no separating observation.
    let states=1usize<<others.len();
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
    Ok(json!({"checks":steps,"unresolved":labels(!union),"covered":union.count_ones()}))
}

pub(super) fn plan(rows:&[Value],index:usize,out:&Value,b:&mut Budget<'_>)->Result<Value>{
    if rows.len()<2{return Ok(Value::Null)}
    if rows.len()>12||index>=rows.len(){return Err("E_LIMIT: exact comparison roster".into())}
    let mut others=Vec::new();
    for (i,row) in rows.iter().enumerate(){
        if i!=index{others.push(crate::operative::field(&row["model"],"identity")?);}
    }
    let bit=|id:&str|->Result<usize>{
        let i=others.iter().position(|v|*v==id).ok_or("E_INTEGRITY: unknown comparison alternative")?;
        Ok(1usize<<i)
    };
    let mut families=BTreeMap::new();
    for pair in out["nextObservations"].as_array().into_iter().flatten(){
        let mask=bit(crate::operative::field(pair,"other")?)?;
        for family in pair["check"].as_array().ok_or("E_TYPE: canonical distinctions")?{
            let key=family.as_str().ok_or("E_TYPE: canonical family identity")?;
            b.charge(key.len()as u64+16,0)?;
            *families.entry(key).or_insert(0usize)|=mask;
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
            if n("supports")>=2&&n("opposes")==0{*supporting.entry(cell).or_insert(0usize)|=mask;}
            if n("opposes")>=2&&n("supports")==0{*opposing.entry(cell).or_insert(0usize)|=mask;}
        }
    }
    let canonical=if out["nextObservations"].is_array(){panel(families,&others,b)?}else{Value::Null};
    let against=panel(opposing,&others,b)?;
    let supporting=panel(supporting,&others,b)?;
    Ok(json!({"schema":"asterion.character-inspection/1","canonical":canonical,
        "opposing":against,"supporting":supporting,"identityAssigned":false,"canonicalWrite":false}))
}
