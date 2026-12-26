//! Recurring articulated local-view support, learned only from actual
//! independent K01 originals. Two local affine parts have a real shared
//! hinge (two matched landmarks) and each has independently witnessed
//! local geometry. They cannot be arbitrarily reassembled from unrelated
//! image fragments. A new held-out regional gain is required.
use super::{Point,Pair,parse,nearest,held,root,root_from_chart,basis,diff,left};
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

const SCHEMA:&str="asterion.character-articulated-local-atlas/1";
type Group=Vec<usize>;
fn reciprocal(a:&[Point],z:&[Point],b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{
    let work=(a.len()as u64).saturating_mul(z.len()as u64).saturating_mul(64);
    if work>left(b){return Ok(None);}
    b.charge(work,0)?;
    let reverse=z.iter().map(|&p|nearest(p,a)).collect::<Vec<_>>();
    Ok(Some(a.iter().enumerate().filter_map(|(i,&point)|nearest(point,z)
        .filter(|&j|reverse[j]==Some(i)).map(|j|(i,j))).collect()))
}
fn subset(a:&Group,z:&Group)->bool{a.iter().all(|i|z.binary_search(i).is_ok())}
fn overlap(a:&Group,z:&Group)->Group{a.iter().copied().filter(|i|z.binary_search(i).is_ok()).collect()}
fn shared(a:&Group,z:&Group)->bool{
    let common=overlap(a,z).len();common>=2&&a.len()>=common+2&&z.len()>=common+2
}
fn support(a:&[Point],z:&[Point],pairs:&[Pair],b:&mut Budget<'_>)->Result<Option<Vec<Group>>>{
    if pairs.len()<5{return Ok(Some(vec![]));}
    let mut groups=Vec::<Group>::new();
    let cost=256+(pairs.len()as u64)*96;
    for i in 0..pairs.len()-2{
        b.check()?;
        for j in i+1..pairs.len()-1{for k in j+1..pairs.len(){
            if cost>left(b){return Ok(None);}
            b.charge(cost,0)?;
            let (p,u)=pairs[i];let(q,v)=pairs[j];let(r,w)=pairs[k];
            let Some(src)=basis(a[p],a[q],a[r])else{continue;};
            let Some(dst)=basis(z[u],z[v],z[w])else{continue;};
            if src.det().is_sign_positive()!=dst.det().is_sign_positive(){continue;}
            let Some(inv)=src.invert()else{continue;};
            let transform=dst.mul(inv);let Some(reverse)=transform.invert()else{continue;};
            if transform.det()<=0.{continue;}
            let mut inliers=Vec::new();
            for &(s,h) in pairs{
                let predicted=transform.apply(diff(a[s],a[p]));let observed=diff(z[h],z[u]);
                let residual=[predicted[0]-observed[0],predicted[1]-observed[1]];
                let original=reverse.apply(observed);let target=diff(a[s],a[p]);
                let backward=[original[0]-target[0],original[1]-target[1]];
                if transform.residual(residual)<=9.&&reverse.residual(backward)<=9.{inliers.push(s);}
            }
            if inliers.len()<5{continue;}
            if inliers.len()==pairs.len(){return Ok(Some(vec![inliers]));}
            let compare=(groups.len()as u64).saturating_mul(pairs.len()as u64).saturating_mul(8);
            if compare>left(b){return Ok(None);}b.charge(compare,0)?;
            if groups.iter().any(|g|subset(&inliers,g)){continue;}
            groups.retain(|g|!subset(g,&inliers));
            let retained=groups.iter().map(|g|g.len()as u64*8+128).sum::<u64>();
            if retained.saturating_add(inliers.len()as u64*8+128)>b.limits.memory_bytes/4{return Ok(None);}
            groups.push(inliers);
        }}
    }
    groups.sort();Ok(Some(groups))
}
fn connected(groups:&[Group],b:&mut Budget<'_>)->Result<Option<(Group,Vec<usize>)>>{
    let mut seen=BTreeSet::new();let mut best=Vec::new();let mut selected=Vec::new();let mut tied=false;
    for i in 0..groups.len(){
        if !seen.insert(i){continue;}
        let mut stack=vec![i];let mut component=vec![i];let mut members=BTreeSet::from_iter(groups[i].iter().copied());
        while let Some(k)=stack.pop(){
            for j in 0..groups.len(){
                let cost=(groups[k].len()+groups[j].len())as u64*8+1;
                if cost>left(b){return Ok(None);}b.charge(cost,0)?;
                if seen.contains(&j)||!shared(&groups[k],&groups[j]){continue;}
                seen.insert(j);stack.push(j);component.push(j);members.extend(groups[j].iter().copied());
            }
        }
        if component.len()<2{continue;}
        let members=members.into_iter().collect::<Vec<_>>();
        if members.len()>best.len(){best=members;selected=component;tied=false;}
        else if members.len()==best.len()&&members!=best{tied=true;}
    }
    if tied{Ok(Some((vec![],vec![])))}else{Ok(Some((best,selected)))}
}
fn chart(rows:&[Value],points:&[Vec<Point>],anchor:usize,train:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&points[anchor];
    let mut studies=Vec::<(String,Vec<Group>)>::new();let mut held=0u64;
    for &i in train{
        if i==anchor{continue;}
        let Some(pairs)=reciprocal(a,&points[i],b)?else{return Ok(None);};
        let Some(groups)=support(a,&points[i],&pairs,b)?else{return Ok(None);};
        // Actual multiple transform support, not arbitrary subdivision of a
        // globally rigid view. Keep only groups that share a real hinge.
        let mut recurring=Vec::new();
        for (j,g) in groups.iter().enumerate(){
            let mut related=false;for (k,z) in groups.iter().enumerate(){
                if j==k{continue;}
                let cost=(g.len()+z.len())as u64*8+1;
                if cost>left(b){return Ok(None);}b.charge(cost,0)?;
                if shared(g,z){related=true;break;}
            }
            if related{held=held.saturating_add(g.len()as u64*8+128);
                if held>b.limits.memory_bytes/4{return Ok(None);}
                recurring.push(g.clone());}
        }
        if !recurring.is_empty(){studies.push((root(&rows[i])?.to_owned(),recurring));}
    }
    if studies.len()<2{return Ok(Some(Value::Null));}
    let mut stable=BTreeMap::<Group,BTreeSet<String>>::new();
    for i in 0..studies.len(){for j in i+1..studies.len(){
        for g in &studies[i].1{for z in &studies[j].1{
            let cost=(g.len()+z.len())as u64*8+1;
            if cost>left(b){return Ok(None);}b.charge(cost,0)?;
            let intersection=overlap(g,z);
            if intersection.len()<5{continue;}
            if !stable.contains_key(&intersection){held=held.saturating_add(intersection.len()as u64*8+256);}
            if held>b.limits.memory_bytes/3{return Ok(None);}
            let sources=stable.entry(intersection).or_default();
            for source in [&studies[i].0,&studies[j].0]{if sources.insert(source.clone()){held=held.saturating_add(128);}}
        }}
    }}
    let mut groups=Vec::<Group>::new();let mut authorities=Vec::new();
    for(g,sources)in &stable{
        let mut narrower=false;
        for(z,other)in &stable{
            let cost=(g.len()+z.len())as u64*8+1;if cost>left(b){return Ok(None);}b.charge(cost,0)?;
            if g.len()<z.len()&&subset(g,z)&&sources.is_subset(other){narrower=true;break;}
        }
        if narrower||sources.len()<2{continue;}
        groups.push(g.clone());
        authorities.push(json!({"members":g,"supportingViews":sources}));
    }
    let Some((members,_))=connected(&groups,b)?else{return Ok(None);};
    if members.is_empty(){return Ok(Some(Value::Null));}
    Ok(Some(json!({"reference":root(&rows[anchor])?,"width":rows[anchor]["width"],"height":rows[anchor]["height"],
        "landmarks":rows[anchor]["landmarks"],"parts":authorities})))
}
// Preserve the complete global correspondence frontier as a baseline,
// including competing tied transforms. Every local part uses the very same
// reciprocal map, so a shared hinge has identical reference/target points.
fn match_chart(chart:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=parse(chart)?;let z=parse(query)?;
    let parts=chart["parts"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual articulated chart parts")?;
    let Some(pairs)=reciprocal(&a,&z,b)?else{return Ok(None);};
    let Some(global)=support(&a,&z,&pairs,b)?else{return Ok(None);};
    let maximum=global.iter().map(Vec::len).max().unwrap_or(0);
    let mut observed=Vec::new();let mut group_indices=Vec::new();let mut watched=BTreeSet::new();
    for (i,part) in parts.iter().enumerate(){
        let members=part["members"].as_array().ok_or("E_TYPE: actual articulated member roster")?.iter()
            .map(|v|v.as_u64().filter(|n|*n<a.len()as u64).map(|n|n as usize).ok_or("E_SCOPE: exact articulated member"))
            .collect::<std::result::Result<Vec<_>,_>>()?;
        if members.len()<5||members.windows(2).any(|p|p[0]>=p[1])||!watched.insert(members.clone()){return Err("E_INTEGRITY: actual articulated group order".into());}
        let supporters=part["supportingViews"].as_array().ok_or("E_EVIDENCE: actual articulated original support")?;
        let mut sources=BTreeSet::new();
        for s in supporters{let s=s.as_str().ok_or("E_EVIDENCE: exact articulated original digest")?;
            let _:crate::neutral::Digest=s.parse()?;if s==root_from_chart(chart)?||!sources.insert(s){return Err("E_INTEGRITY: repeated articulated original".into());}}
        if sources.len()<2{return Err("E_EVIDENCE: recurring local view support".into());}
        let local=pairs.iter().copied().filter(|(index,_)|members.binary_search(index).is_ok()).collect::<Vec<_>>();
        let Some(mut found)=support(&a,&z,&local,b)?else{return Ok(None);};
        found.sort_by_key(|g|std::cmp::Reverse(g.len()));
        if found.first().is_none_or(|g|found.get(1).is_some_and(|h|h.len()==g.len())){continue;}
        observed.push(found.remove(0));group_indices.push(i);
    }
    let Some((members,component))=connected(&observed,b)?else{return Ok(None);};
    let positive=component.len()>=2&&members.len()>=maximum+2;
    let pairs=pairs.into_iter().filter(|(i,_)|positive&&members.binary_search(i).is_ok()).map(|(i,j)|
        json!({"reference":[a[i].x,a[i].y],"observed":[z[j].x,z[j].y],"differentBits":(a[i].bits^z[j].bits).count_ones()})).collect::<Vec<_>>();
    let groups=component.iter().map(|&index|json!({"part":group_indices[index],"alignedMembers":observed[index]})).collect::<Vec<_>>();
    Ok(Some(json!({"state":if positive{"positive-geometric-witness"}else{"no-positive-geometric-witness"},
        "reference":root_from_chart(chart)?,"aligned":pairs,"localParts":if positive{json!(groups)}else{json!([])},
        "globalAffineMaximum":maximum,"distinctLocalSupport":if positive{members.len()}else{0},
        "identityClaim":false,"independentNegativeIdentityEvidence":false})))
}
pub(super) fn learn(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut train=Vec::new();let mut test=Vec::new();let mut originals=BTreeSet::new();let mut points=vec![Vec::<Point>::new();rows.len()];
    let mut memory=rows.len()as u64*256;
    for &i in distinct{
        let row=rows.get(i).ok_or("E_SCOPE: actual articulated source index")?;let source=root(row)?;
        if !originals.insert(source.to_owned()){return Err("E_CONFLICT: repeated articulated original".into());}
        points[i]=parse(row)?;memory=memory.saturating_add(points[i].len()as u64*64+128);
        if memory>b.limits.memory_bytes/4{return Ok(None);}
        // Two 5-point parts with two shared hinge points need at least eight.
        if points[i].len()<8{continue;}
        if held(source){test.push(i)}else{train.push(i)}
    }
    if train.len()<3||test.is_empty(){return Ok(None);}
    train.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));test.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));
    let mut charts=Vec::new();let mut complete=true;let mut held_bytes=memory;
    let mut held_work=0u64;let work_limit=b.limits.work;
    let estimate=|n:usize,z:usize|{let p=n.min(z)as u64;
        (n as u64).saturating_mul(z as u64).saturating_mul(64).saturating_add(
        p.saturating_mul(p.saturating_sub(1)).saturating_mul(p.saturating_sub(2))/6*(256+p*96)).saturating_add(4096)};

    for &i in &train{
        if held_work>=left(b){complete=false;break;}
        b.limits.work=work_limit-held_work;
        let result=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(held_bytes),|b|chart(rows,&points,i,&train,b));
        b.limits.work=work_limit;
        let Some(value)=result?else{complete=false;break;};
        if value.is_null(){continue;}
        let additional=test.iter().map(|&j|estimate(points[i].len(),points[j].len()).saturating_add(
            value["parts"].as_array().into_iter().flatten().map(|part|estimate(part["members"].as_array().map_or(0,Vec::len),points[j].len())).fold(0,u64::saturating_add)))
            .fold(0,u64::saturating_add);
        if held_work.saturating_add(additional)>left(b){complete=false;break;}
        held_work=held_work.saturating_add(additional);
        let Ok(bytes)=crate::native_program::value_bytes(&value,b.limits.memory_bytes.saturating_sub(held_bytes),0)else{complete=false;break;};
        held_bytes=held_bytes.saturating_add(bytes+128);charts.push(value);
    }
    if charts.is_empty(){return Ok(None);}
    let mut receipts=Vec::new();let mut gains=0;
    for &i in &test{
        let mut best=0;let mut global=0;
        for c in &charts{
            let Some(actual)=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(held_bytes),|b|match_chart(c,&rows[i],b))?else{return Ok(None);};
            global=global.max(actual["globalAffineMaximum"].as_u64().unwrap_or(0));
            best=best.max(actual["distinctLocalSupport"].as_u64().unwrap_or(0));
        }
        if best>=global+2{gains+=1;}
        receipts.push(json!({"source":root(&rows[i])?,"globalAffineMaximum":global,"distinctLocalSupport":best,
            "legacyWitnessRetained":true}));
    }
    if gains==0{return Ok(None);}
    Ok(Some(json!({"schema":SCHEMA,"charts":charts,"assessment":{"state":"held-out-articulated-local-coverage-gain",
        "sourceDisjoint":true,"partition":"source-first-hex-nibble-mod4/1","studySources":originals,
        "fitOriginals":train.len(),"fitFrontierComplete":complete,"heldOutOriginals":test.len(),
        "newlySupportedOriginals":gains,"heldOut":receipts,"identityClaim":false,"independentNegativeIdentityEvidence":false}})))
}
pub(super) fn compare(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let assessment=&atlas["assessment"];
    if atlas["schema"]!=SCHEMA||assessment["state"]!="held-out-articulated-local-coverage-gain"||
        assessment["sourceDisjoint"]!=true||assessment["identityClaim"]!=false||
        assessment["newlySupportedOriginals"].as_u64().is_none_or(|n|n==0){return Err("E_INTEGRITY: actual independently assessed articulated atlas".into());}
    let digest=root(query)?;
    let study=assessment["studySources"].as_array().ok_or("E_EVIDENCE: actual articulated study originals")?;
    let unavailable=|state:&str|json!({"schema":SCHEMA,"state":state,"identityClaim":false,"independentNegativeIdentityEvidence":false,
        "aligned":[],"localParts":[]});
    if study.iter().any(|v|v==digest){return Ok(unavailable("reused-Character-source"));}
    let charts=atlas["charts"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual articulated chart roster")?;
    let mut best=Value::Null;let mut max_global=0;let mut seen=BTreeSet::new();let mut receipts=Vec::new();
    let mut free=b.limits.memory_bytes;let mut best_bytes=0u64;
    for chart in charts{
        let source=root_from_chart(chart)?;if held(source)||!seen.insert(source)||!study.contains(&json!(source)){
            return Err("E_INTEGRITY: actual articulated fitting reference".into());}
        for part in chart["parts"].as_array().into_iter().flatten(){
            if part["supportingViews"].as_array().is_none_or(|v|v.iter().any(|r|r.as_str().is_none_or(held)||!study.contains(r))){
                return Err("E_INTEGRITY: actual independent articulated fitting support".into());}
        }
        let Some(actual)=b.with_memory_cap(free,|b|match_chart(chart,query,b))?else{return Ok(unavailable("resource-pending"));};
        let count=actual["distinctLocalSupport"].as_u64().unwrap_or(0);
        max_global=max_global.max(actual["globalAffineMaximum"].as_u64().unwrap_or(0));
        let receipt=json!({"reference":source,"localSupport":count,"globalAffineMaximum":actual["globalAffineMaximum"]});
        let Ok(bytes)=crate::native_program::value_bytes(&receipt,free,0)else{return Ok(unavailable("resource-pending"));};
        free=free.saturating_sub(bytes+128);receipts.push(receipt);
        if count>best["distinctLocalSupport"].as_u64().unwrap_or(0){
            let available=free.saturating_add(best_bytes);
            let Ok(size)=crate::native_program::value_bytes(&actual,available,0)else{return Ok(unavailable("resource-pending"));};
            best_bytes=size.saturating_add(128);
            let Some(remaining)=available.checked_sub(best_bytes)else{return Ok(unavailable("resource-pending"));};
            free=remaining;best=actual;
        }
    }
    if best["distinctLocalSupport"].as_u64().unwrap_or(0)<max_global+2{return Ok(unavailable("no-positive-geometric-witness"));}
    best["schema"]=json!(SCHEMA);best["complete"]=json!(true);best["globalAffineMaximumAcrossCharts"]=json!(max_global);
    best["charts"]=json!(receipts);Ok(best)
}


#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn view(source:char,mode:u8)->Value{
        let descriptors=[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,
            0x3333333333333333,0x00ff00ff00ff00ff,0x5555aaaa5555aaaa,
            0x9696969696969696,0x6969696969696969];
        let positions:[[f64;2];8]=[[100.,80.],[100.,140.],[40.,60.],[30.,130.],[65.,180.],[160.,60.],[175.,130.],[145.,180.]];
        json!({"sha256":source.to_string().repeat(64),"width":600,"height":600,
            "landmarks":positions.iter().zip(descriptors).enumerate().map(|(i,(p,descriptor))|{
                let [x,y]=*p;
                let (u,v)=if mode==5{(400.-x,y+100.)}else if i>=5{
                    let (scale,shear)=match mode{1=>(1.8,0.8),2=>(0.6,-1.2),3=>(1.4,1.5),4=>(2.0,-0.6),_=>(1.,0.)};
                    (100.+scale*(x-100.),y+shear*(x-100.)+100.)
                }else{(x,y+100.)};
                json!([u.round()as u64,v.round()as u64,format!("{descriptor:016x}"),1.])
            }).collect::<Vec<_>>()})
    }
    #[test]fn recurring_hinge_supports_unseen_articulation_without_a_global_transform_or_identity_claim(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![view('1',0),view('2',1),view('3',2),view('4',3)];
        let model=super::super::super::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        let atlas=&model["articulatedAtlas"];
        assert_eq!(atlas["assessment"]["newlySupportedOriginals"],1,"{model}");
        assert!(atlas["charts"].as_array().unwrap().iter().all(|v|v["reference"]!="4".repeat(64)));
        let query=super::super::super::correspondence(&model,&view('5',4),&mut b).unwrap();
        let evidence=&query["articulatedEvidence"];
        assert_eq!(evidence["state"],"positive-geometric-witness","{query}");
        assert_eq!(evidence["aligned"].as_array().unwrap().len(),8);
        assert!(evidence["globalAffineMaximumAcrossCharts"].as_u64().unwrap()<=6);
        assert_eq!(evidence["identityClaim"],false);
        assert_eq!(compare(atlas,&view('4',3),&mut b).unwrap()["state"],"reused-Character-source");
        assert_eq!(compare(atlas,&view('6',5),&mut b).unwrap()["state"],"no-positive-geometric-witness");
    }
}
