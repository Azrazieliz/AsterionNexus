//! Independently observe protected edge chains from reopened positions
//! and indexed triangle occurrences, not just the copied GLB extras.
use super::{array,count,vector};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Edge=[usize;2];
fn canonical(a:usize,z:usize)->Edge{[a.min(z),a.max(z)]}
fn pair(row:&Value)->Result<Edge>{
    let p=array(row)?;
    if p.len()!=2{return Err("E_BINDING: exact feature endpoints".into());}
    let a=count(&p[0])?;let z=count(&p[1])?;
    if a==z{return Err("E_BINDING: degenerate retained feature".into());}
    Ok(canonical(a,z))
}
fn same_authority(a:&Value,z:&Value)->bool{
    a.as_object().zip(z.as_object()).is_some_and(|(a,z)|
        a.len()==z.len()&&a.iter().all(|(key,value)|key=="vertices"||z.get(key)==Some(value)))
}
pub(super) fn observe(component:&Value,positions:&[Value],indices:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if component["surfaceFeatureRefinements"].is_null(){return Ok(Value::Null);}
    let history=array(&component["surfaceFeatureRefinements"])?;
    let ids=array(&component["topologyVertices"])?;
    let features=array(&component["surfaceFeatures"])?;
    if history.is_empty()||history.len()>positions.len()||ids.len()!=positions.len()||indices.len()%3!=0{
        return Err("E_BINDING: complete reopened protected feature topology and lineage".into());
    }
    let mut vertices=BTreeMap::new();
    for (id,value) in ids.iter().zip(positions){
        b.charge(48,c)?;b.reserve(144)?;
        let id=count(id)?;let point=vector::<3>(value)?;
        if vertices.insert(id,point).is_some_and(|p|p!=point){
            return Err("E_EXPORT: one retained native feature vertex reopened at different seam positions".into());
        }
    }
    let mut replaced=BTreeSet::new();
    let mut current=BTreeMap::new();
    let mut vertices_added=BTreeSet::new();
    for row in history{
        b.charge(128,c)?;b.reserve(768)?;
        let key=pair(&row["priorEdge"])?;
        let original=&row["original"];
        let chain=array(&row["orderedChain"])?;
        let sides=count(&row["originalIncidentSides"])?;
        if row["schema"]!="asterion.surface-feature-refinement/1"||chain.len()!=3||!(1..=2).contains(&sides)
            ||pair(&original["vertices"])?!=key||count(&chain[0])?!=key[0]||count(&chain[2])?!=key[1]||!replaced.insert(key){
            return Err("E_BINDING: actual distinct revalidated protected feature chain".into());
        }
        if let Some((prior_sides,previous))=current.remove(&key){
            if sides!=prior_sides||!same_authority(original,previous){
                return Err("E_EXPORT: a child refinement changed the original feature kind or sheet count".into());
            }
        }
        let middle=count(&chain[1])?;
        let children=[canonical(key[0],middle),canonical(middle,key[1])];
        if middle<=key[1]||!vertices_added.insert(middle)||row["childEdges"]!=json!(children){
            return Err("E_BINDING: one fresh midpoint and the two original feature segments".into());
        }
        let point=|id:usize|vertices.get(&id).copied().ok_or("E_EXPORT: actual decoded feature vertex missing");
        let fraction=crate::native_geometry::EdgeFraction::read(&row["edgeFraction"])?;
        if fraction.point(point(key[0])?,point(key[1])?,b,c)?!=Some(point(middle)?){
            return Err("E_EXPORT: actual decoded protected feature split point is no longer exact".into());
        }
        for edge in children{
            if current.insert(edge,(sides,original)).is_some()||replaced.contains(&edge){
                return Err("E_BINDING: duplicate or retroactive protected feature lineage".into());
            }
        }
    }
    let mut emitted=BTreeMap::new();
    for feature in features{
        b.charge(32,c)?;
        let edge=pair(&feature["vertices"])?;
        if replaced.contains(&edge){return Err("E_EXPORT: superseded protected edge still claims active native authority".into());}
        if current.contains_key(&edge)&&emitted.insert(edge,feature).is_some(){
            return Err("E_EXPORT: protected child edge has repeated native identities".into());
        }
    }
    let mut observed=BTreeMap::<Edge,usize>::new();
    for face in indices.chunks_exact(3){
        b.charge(36,c)?;
        let point=|value:&Value|->Result<usize>{
            count(ids.get(count(value)?).ok_or("E_EXPORT: actual reopened feature index out of bounds")?)
        };
        let corners=[point(&face[0])?,point(&face[1])?,point(&face[2])?];
        for k in 0..3{
            let edge=canonical(corners[k],corners[(k+1)%3]);
            if replaced.contains(&edge){return Err("E_EXPORT: replaced protected edge survived the reopened index stream".into());}
            if current.contains_key(&edge){*observed.entry(edge).or_default()+=1;}
        }
    }
    for (edge,(sides,authority)) in &current{
        b.charge(32,c)?;
        if observed.get(edge).copied()!=Some(*sides)||!emitted.get(edge).is_some_and(|feature|same_authority(feature,authority)){
            return Err("E_EXPORT: exact retained protected chain lost incident sheets or original feature authority".into());
        }
    }
    b.reserve(1024)?;
    Ok(json!({"observedNativeProtectedFeatureRefinements":history.len(),"actualReopenedLeafEdges":current.len(),
        "decodedExactMidpointsAndIncidentSides":true}))
}

#[cfg(test)]
mod future_feature_reopen_fixtures{
    use super::*;
    #[test]
    fn always_observe_actual_decoded_feature_midpoint_and_both_sheets(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<23);
        let mut component=json!({"topologyVertices":[0,1,2,3,4,4],"surfaceFeatureRefinements":[{
            "schema":"asterion.surface-feature-refinement/1","priorEdge":[0,1],"orderedChain":[0,4,1],
            "original":{"identity":"original-rim","vertices":[0,1],"kinds":["seam"]},
            "childEdges":[[0,4],[1,4]],"originalIncidentSides":2
        }],"surfaceFeatures":[{"identity":"original-rim","vertices":[0,4],"kinds":["seam"]},
            {"identity":"original-rim","vertices":[1,4],"kinds":["seam"]}]});
        let values=json!([[0,0,0],[2,0,0],[0,2,0],[0,-2,0],[1,0,0],[1,0,0]]);
        let mut positions=array(&values).unwrap().clone();
        let indices=json!([0,4,2,4,1,2,1,5,3,5,0,3]);let indices=array(&indices).unwrap();
        assert_eq!(observe(&component,&positions,indices,&mut b,&c).unwrap()["actualReopenedLeafEdges"],2);
        assert!(observe(&component,&positions,&indices[..9],&mut b,&c).is_err());
        positions[4][0]=json!(1.125);positions[5][0]=json!(1.125);
        assert!(observe(&component,&positions,indices,&mut b,&c).is_err());
        positions[4][0]=json!(1.);positions[5][0]=json!(1.);
        component["surfaceFeatureRefinements"][0]["edgeFraction"]=json!({"numerator":1,"denominator":4});
        assert!(observe(&component,&positions,indices,&mut b,&c).is_err());
        positions[4][0]=json!(0.5);positions[5][0]=json!(0.5);
        assert_eq!(observe(&component,&positions,indices,&mut b,&c).unwrap()["actualReopenedLeafEdges"],2);
        component["surfaceFeatures"][1]["identity"]=json!("substituted-rim");
        assert!(observe(&component,&positions,indices,&mut b,&c).is_err());
    }
}
