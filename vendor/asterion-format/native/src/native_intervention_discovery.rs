//! Generic, bounded discovery of previously unmeasured native variables in
//! an actual controlled Boolean intervention lattice. No taxonomy, artistic
//! score, canonical identity or domain-specific generator is implemented here.
//! Pointer correspondence is a hypothesis; it does not establish semantic
//! equivalence across independently generated structures or works.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

fn pointer_child(parent:&str,key:&str)->String{
    format!("{}/{}",parent,key.replace('~',"~0").replace('/',"~1"))
}

// Keep the earliest bounded page of the sorted union. Do not retain every
// pointer in a large geometry, or mistake array positions for stable entities.
fn collect(value:&Value,path:&str,after:Option<&str>,paths:&mut BTreeSet<String>,limit:usize,
           more:&mut bool,max_path:usize,b:&mut Budget<'_>,depth:u32)->Result<()>{
    b.charge(1,0)?;
    if depth>b.limits.depth||path.len()>max_path{return Err("E_RESOURCE_EXHAUSTED: intervention path workspace".into());}
    if let Some(fields)=value.as_object(){
        for(key,child)in fields{
            b.charge(key.len()as u64+1,0)?;
            collect(child,&pointer_child(path,key),after,paths,limit,more,max_path,b,depth+1)?;
        }
        // Empty objects are actual structural observations.
        if !fields.is_empty(){return Ok(());}
    }
    if after.is_some_and(|p|path<=p)||paths.contains(path){return Ok(());}
    if paths.len()<limit{paths.insert(path.to_owned());}
    else{
        *more=true;
        if paths.last().is_some_and(|last|path<last.as_str()){
            paths.pop_last();paths.insert(path.to_owned());
        }
    }
    Ok(())
}
fn observed(row:&Value)->bool{
    row["state"]=="constructed"&&row["subsetValidation"]["valid"]==true&&
        !row["native"].is_null()&&!row["receipt"].is_null()
}
fn value_at<'a>(value:&'a Value,path:&str)->Option<&'a Value>{
    if path.is_empty(){Some(value)}else{value.pointer(path)}
}
// Compare only equal explicitly retained local scope metadata. Unknown scope
// remains unknown, even when the numeric representation is compatible.
fn local_scope<'a>(root:&'a Value,path:&str,key:&str)->Option<&'a Value>{
    let mut parent=path;
    loop{
        let at=value_at(root,parent)?;
        if let Some(v)=at.get(key){if !v.is_null(){return Some(v);}}
        if parent.is_empty(){return None;}
        parent=parent.rsplit_once('/')?.0;
    }
}
fn scope_equal(a:&Value,b:&Value,path:&str)->bool{
    ["unit","units","frame","coordinateFrame","semanticType","role","semanticAnchor","representation"].iter().all(|key|
        local_scope(a,path,key)==local_scope(b,path,key))
}
fn number(v:&Value)->Option<f64>{
    // Do not collapse distinct large integral coordinates into one f64.
    if v.is_i64()&&v.as_i64()?.unsigned_abs()>(1u64<<53){return None;}
    if v.is_u64()&&v.as_u64()?>(1u64<<53){return None;}
    v.as_f64().filter(|x|x.is_finite())
}
fn mobius(values:&mut [Option<f64>],slots:usize,b:&mut Budget<'_>)->Result<()>{
    for slot in 0..slots{
        let bit=1usize<<slot;
        b.charge(values.len()as u64,0)?;
        for mask in 0..values.len(){
            if mask&bit!=0{
                values[mask]=match (values[mask],values[mask^bit]){
                    (Some(a),Some(c))=>{let x=a-c;x.is_finite().then_some(x)},_=>None,
                };
            }
        }
    }
    Ok(())
}
fn strongest(values:&[Option<f64>],minimum_order:u32,maximum_order:u32)->Option<(usize,f64)>{
    values.iter().enumerate().filter_map(|(mask,x)|{
        if mask.count_ones()<minimum_order||mask.count_ones()>maximum_order{return None;}
        x.filter(|x|*x!=0.0).map(|x|(mask,x))
    }).max_by(|a,b|a.1.abs().total_cmp(&b.1.abs()).then_with(||b.0.cmp(&a.0)))
}
fn term_json(term:Option<(usize,f64)>)->Value{
    term.map(|(mask,coefficient)|json!({"mask":mask,"order":mask.count_ones(),"coefficient":coefficient})).unwrap_or(Value::Null)
}

pub(super) fn discover(rows:&Value,concepts:&Value,declared:&Value,policy:&Value,b:&mut Budget<'_>)->Result<Value>{
    let rows=rows.as_array().ok_or("E_TYPE: actual intervention lattice")?;
    let concepts=concepts.as_array().ok_or("E_TYPE: ordered concept slots")?;
    let slots=concepts.len();
    let count=1usize.checked_shl(u32::try_from(slots)?).ok_or("E_RESOURCE_EXHAUSTED: intervention lattice extent")?;
    if slots==0||rows.len()!=count{return Err("E_INTEGRITY: incomplete ordered intervention lattice".into());}
    let limit=usize::try_from(policy["maximumPaths"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive bounded variable search page")?)?;
    let after=policy["after"].as_str();
    if !policy["after"].is_null()&&after.is_none(){return Err("E_TYPE: variable search pointer cursor".into());}
    // Reserve room for bounded paths, reusable lattice vectors and result.
    let cap=b.limits.memory_bytes;
    let max_path=4096usize.min(usize::try_from(cap/64)?);
    let work_memory=(count as u64).checked_mul(192).and_then(|n|n.checked_add((limit as u64).checked_mul((max_path as u64).saturating_add(8192))?))
        .ok_or("E_RESOURCE_EXHAUSTED: variable discovery workspace")?;
    if max_path==0||work_memory>cap/2||after.is_some_and(|p|p.len()>max_path){return Err("E_RESOURCE_EXHAUSTED: variable discovery workspace".into());}
    let declared=declared.as_array().ok_or("E_TYPE: declared measurement paths")?;
    if declared.iter().any(|v|v.as_str().is_none()){return Err("E_TYPE: declared measurement path".into());}
    let mut observe=BTreeSet::<&str>::new();
    if let Some(paths)=policy.get("observePaths"){
        for path in paths.as_array().filter(|v|v.len()<=4096).ok_or("E_RESOURCE: bounded observed parameter paths")?{
            let path=path.as_str().filter(|v|v.starts_with('/')&&v.len()<=max_path).ok_or("E_TYPE: actual observed parameter pointer")?;
            b.charge(path.len()as u64+1,0)?;observe.insert(path);
        }
    }
    let aligned=policy.get("observeParameters").map(super::intervention_learning::observation_catalog).transpose()?.unwrap_or_default();
    if aligned.keys().any(|path|!observe.contains(path)){return Err("E_SCOPE: authored semantic observations must be selected by the actual observed path frontier".into());}
    let seed=&rows[count-1]["seed"];
    if seed.is_null(){return Err("E_EVIDENCE: intervention seed is absent".into());}
    for(mask,row)in rows.iter().enumerate(){
        b.charge(1+slots as u64,0)?;
        let active=row["active"].as_array().ok_or("E_TYPE: actual active concept slots")?;
        if row["mask"].as_u64()!=Some(mask as u64)||&row["seed"]!=seed||
            !active.iter().eq(concepts.iter().enumerate().filter(|(slot,_)|mask&(1usize<<slot)!=0).map(|(_,value)|value)){
            return Err("E_INTEGRITY: intervention mask, active slots or seed changed".into());
        }
    }
    let mut row_digests=Vec::with_capacity(count);
    for row in rows{
        b.charge(super::value_bytes(row,cap,0)?.div_ceil(8)+1,0)?;
        row_digests.push(operative::digest("native-intervention-discovery/row-v1",row)?);
    }
    let mut lattice_binding=json!({"concepts":concepts,"seed":seed,"rowDigests":row_digests,"declared":declared,"observePaths":observe});
    if !aligned.is_empty(){lattice_binding["observeParameters"]=policy["observeParameters"].clone();}
    let lattice_digest=operative::digest("native-intervention-discovery/lattice-v1",&lattice_binding)?;
    if after.is_some()&&policy["latticeDigest"]!=lattice_digest{
        return Err("E_INTEGRITY: variable discovery continuation changed its actual observation lattice".into());
    }
    let mut paths=BTreeSet::new();let mut more=false;
    for row in rows{
        if observed(row){collect(&row["native"],"",after,&mut paths,limit,&mut more,max_path,b,0)?;}
    }
    let mut result=Vec::new();let mut bytes=0u64;let mut candidates=Vec::new();
    for path in &paths{
        b.branch()?;b.charge((count as u64).saturating_mul(1+path.len()as u64),0)?;
        let mut presence=Vec::with_capacity(count);
        let mut numeric=Vec::with_capacity(count);
        let mut first:Option<(&Value,&Value)>=None;
        let mut same_scope=true;let mut changed=false;let mut support=0usize;let mut unavailable=0usize;
        let mut direct_change=Vec::new();let parameter=aligned.get(path.as_str()).copied();
        let mut alignment_digest=None;let mut first_projected=None;
        // Non-scalar structures are compared exactly as whole values, never
        // by guessed alignment of different arrays or inferred identities.
        let mut digests=Vec::with_capacity(count);
        for row in rows{
            if !observed(row){presence.push(None);numeric.push(None);digests.push(None);unavailable+=1;continue;}
            let root=&row["native"];
            if let Some(value)=value_at(root,path){
                presence.push(Some(1.0));support+=1;
                // When a correspondence is authored, compare the actual
                // projected coordinate rather than incidental orthogonal
                // changes to the containing vector. Conflicted or missing
                // simultaneous variants remain unknown, not zero response.
                let projected=if let Some(parameter)=parameter{
                    let observation=super::intervention_learning::aligned_observation(root,path,parameter,b)?;
                    if let Some((coordinate,digest))=observation{
                        if alignment_digest.as_ref().is_some_and(|p|p!=&digest){return Err("E_INTEGRITY: observed semantic projection changed".into());}
                        alignment_digest=Some(digest);
                        if let Some(prior)=first_projected{changed|=prior!=coordinate;}else{first_projected=Some(coordinate);}
                        Some(coordinate)
                    }else{None}
                }else{number(value)};
                numeric.push(projected);
                b.charge(super::value_bytes(value,cap,0)?.div_ceil(8)+1,0)?;
                let digest=if parameter.is_some(){
                    projected.map(|v|operative::digest("native-intervention-discovery/projected-v1",&json!(v))).transpose()?
                }else{Some(operative::digest("native-intervention-discovery/value-v1",value)?)};
                if let Some((base,base_root))=first{
                    if parameter.is_none(){changed|=value!=base;}
                    same_scope&=scope_equal(base_root,root,path);
                }else{first=Some((value,root));}
                digests.push(digest);
            }else{
                presence.push(Some(0.0));numeric.push(None);digests.push(Some("absent".to_owned()));
            }
        }
        let present_variation=support>0&&support+unavailable<count;
        if !changed&&!present_variation&&!observe.contains(path.as_str()){continue;}
        let full=count-1;
        for slot in 0..slots{
            let without=full^(1usize<<slot);
            if let (Some(a),Some(c))=(&digests[full],&digests[without]){
                if a!=c{direct_change.push(slot);}
            }
        }
        // Examine all matched one-slot interventions, not just removal from
        // the full conjunction. A categorical or structural variable can
        // respond in one context and remain unchanged in another.
        let mut contextual=Vec::new();
        for slot in 0..slots{
            let bit=1usize<<slot;
            let mut changed_pair=None;let mut unchanged_pair=None;let mut unknown=0usize;
            b.charge(count as u64,0)?;
            for mask in 0..count{
                if mask&bit!=0{continue;}
                match (&digests[mask],&digests[mask|bit]){
                    (Some(a),Some(c)) if a!=c=>{if changed_pair.is_none(){changed_pair=Some(mask);}},
                    (Some(_),Some(_))=>{if unchanged_pair.is_none(){unchanged_pair=Some(mask);}},
                    _=>unknown+=1,
                }
            }
            if changed_pair.is_some(){
                contextual.push(json!({"slot":slot,"changedWithoutMask":changed_pair,"unchangedWithoutMask":unchanged_pair,
                    "unknownPairs":unknown,"contextDependent":unchanged_pair.is_some()}));
            }
        }
        let numeric_support=numeric.iter().filter(|v|v.is_some()).count();
        let numeric_effect=if same_scope&&numeric_support>=2{
            mobius(&mut numeric,slots,b)?;
            json!({"strongestMain":term_json(strongest(&numeric,1,1)),
                "strongestMixed":term_json(strongest(&numeric,2,u32::MAX)),
                "unknownCoefficients":numeric.iter().filter(|x|x.is_none()).count(),
                "numericallyComparable":true,"independentSemanticAlignment":false})
        }else{Value::Null};
        mobius(&mut presence,slots,b)?;
        let is_declared=declared.iter().any(|v|v.as_str()==Some(path.as_str()));
        let mut witness=json!({"path":path,"declaredMeasurement":is_declared,"presentObservations":support,
            "unavailableInterventions":unavailable,"scopeMetadataConsistent":same_scope,
            "numericObservations":numeric_support,"numericResponse":numeric_effect,
            "presenceResponse":term_json(strongest(&presence,2,u32::MAX)),"directChangeSlots":direct_change,
            "contextualResponses":contextual,
            "structuralVariation":present_variation||numeric_support!=support,
            "provenance":"same-seed-native-interventions","independentAcceptance":false});
        if parameter.is_some(){witness["alignmentDigest"]=json!(alignment_digest);witness["authoredProjection"]=json!(true);}
        bytes=bytes.checked_add(super::value_bytes(&witness,cap,0)?).and_then(|n|n.checked_add(path.len()as u64+256)).ok_or("E_RESOURCE_EXHAUSTED: variable result extent")?;
        if bytes>cap/4{return Err("E_RESOURCE_EXHAUSTED: retained variable discovery page".into());}
        if !is_declared&&(changed||present_variation){candidates.push(path.clone());}
        result.push(witness);
    }
    let next=if more{paths.last().cloned()}else{None};
    Ok(json!({"schema":"asterion.native-intervention-discovery/1","latticeDigest":lattice_digest,
        "variables":result,"unmeasuredCandidates":candidates,"examinedPaths":paths.len(),
        "nextAfter":next,"complete":!more,"independentAcceptance":false,"canonicalMutation":false,
        "meaning":"observed native variation, not inferred artistic significance or causal law"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn vector_projection_not_incidental_component_change_enters_actual_interventions(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let canonical=json!({"role":"joint","semanticType":"coordinate","semanticAnchor":"joint-1","unit":"m","frame":"body"});
        let mut vector=canonical.clone();vector["representation"]=json!("vector");
        let parameter=json!({"path":"/joint/value","role":"joint","minimum":0.0,"maximum":10.0,"mode":"resample",
            "semanticAlignment":{"canonicalScope":canonical,"tolerance":1e-8,"evidence":["a".repeat(64)],
            "variants":[{"path":"/joint/value","scope":vector,"projection":[1.0,0.0],"direction":[1.0,0.0],"offset":0.0}]}});
        let rows=json!((0..4).map(|mask|{
            let mut observed=vector.clone();observed["value"]=json!([if mask==3{5.0}else{1.0},mask*100]);
            json!({"mask":mask,"seed":1,"active":(["x","y"].into_iter().enumerate().filter(|(i,_)|mask&(1<<i)!=0).map(|(_,x)|x).collect::<Vec<_>>()),
                "receipt":format!("r{mask}"),"state":"constructed","subsetValidation":{"valid":true},"native":{"joint":observed}})
        }).collect::<Vec<_>>());
        let policy=json!({"maximumPaths":64,"after":null,"observePaths":["/joint/value"],"observeParameters":[parameter]});
        let result=discover(&rows,&json!(["x","y"]),&json!([]),&policy,&mut b).unwrap();
        let row=result["variables"].as_array().unwrap().iter().find(|r|r["path"]=="/joint/value").unwrap();
        assert_eq!(row["numericResponse"]["strongestMixed"]["coefficient"],4.0);
        assert!(row["alignmentDigest"].is_string());
        assert_eq!(row["numericResponse"]["unknownCoefficients"],0);
        let mut invariant=rows.clone();
        invariant[3]["native"]["joint"]["value"][0]=json!(1.0);
        let result=discover(&invariant,&json!(["x","y"]),&json!([]),&policy,&mut b).unwrap();
        let row=result["variables"].as_array().unwrap().iter().find(|r|r["path"]=="/joint/value").unwrap();
        assert_eq!(row["numericResponse"]["strongestMixed"],Value::Null);
        assert_eq!(row["directChangeSlots"],json!([]));
        assert_eq!(row["contextualResponses"],json!([]));
    }
    #[test]
    fn mixed_unmeasured_field_discovered_and_missing_row_remains_unknown(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let rows=json!([
            {"mask":0,"seed":1,"active":[],"receipt":"r0","state":"constructed","subsetValidation":{"valid":true},"native":{"a":0,"b":0}},
            {"mask":1,"seed":1,"active":["x"],"receipt":"r1","state":"constructed","subsetValidation":{"valid":true},"native":{"a":1,"b":1}},
            {"mask":2,"seed":1,"active":["y"],"receipt":"r2","state":"constructed","subsetValidation":{"valid":true},"native":{"a":2,"b":1}},
            {"mask":3,"seed":1,"active":["x","y"],"receipt":"r3","state":"constructed","subsetValidation":{"valid":true},"native":{"a":3,"b":5}}
        ]);
        let policy=json!({"maximumPaths":8,"after":null});
        let result=discover(&rows,&json!(["x","y"]),&json!(["/a"]),&policy,&mut b).unwrap();
        assert_eq!(result["unmeasuredCandidates"],json!(["/b"]));
        assert_eq!(result["variables"][1]["numericResponse"]["strongestMixed"]["coefficient"],3.0);
        let mut incomplete=rows;incomplete[1]["state"]=json!("infeasible");
        let result=discover(&incomplete,&json!(["x","y"]),&json!(["/a"]),&policy,&mut b).unwrap();
        assert_eq!(result["variables"][1]["numericResponse"]["strongestMixed"],Value::Null);
        assert!(result["variables"][1]["numericResponse"]["unknownCoefficients"].as_u64().unwrap()>0);
    }
}
