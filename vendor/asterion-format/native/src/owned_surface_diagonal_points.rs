//! Independent verification of exact material points preserved by an E03
//! diagonal edit. Recompute from the retained original triangle and actual
//! native and decoded active triangle incidence, never from a pass receipt.
use super::{array,count,vector,Point};
use crate::{native_geometry::RationalVertex,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn locator(binding:&Value)->Result<(usize,Point)>{
    if binding["locator"]["kind"]!="triangle-barycentric"||binding["locator"]["triangle"]!=binding["triangle"]{
        return Err("E_BINDING: exact native diagonal point locator incidence".into());
    }
    Ok((count(&binding["triangle"])?,vector::<3>(&binding["locator"]["barycentric"])?))
}
fn scope(binding:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let amount=crate::native_program::value_bytes(binding,b.max_bytes,0)?;
    b.charge(amount.div_ceil(8)+1,c)?;b.reserve(amount)?;
    let mut result=binding.clone();
    result.as_object_mut().ok_or("E_BINDING: actual semantic selector")?.remove("triangle");
    let locator=result["locator"].as_object_mut().ok_or("E_BINDING: actual material point locator")?;
    locator.remove("triangle");locator.remove("barycentric");Ok(result)
}
fn triangle(positions:&[Value],ids:[usize;3])->Result<[Point;3]>{
    let mut points=[[0.;3];3];
    for (i,id) in ids.into_iter().enumerate(){
        points[i]=vector::<3>(positions.get(id).ok_or("E_EXPORT: active point triangle addresses a missing vertex")?)?;
    }
    Ok(points)
}
fn indices(row:&[Value])->Result<[usize;3]>{
    if row.len()!=3{return Err("E_BINDING: actual native triangle incidence".into());}
    Ok([count(&row[0])?,count(&row[1])?,count(&row[2])?])
}

/// Rebind a catalog only after material partitions and active world roots
/// have been independently inspected by the caller.
pub(super) fn observe(expected:&Value,decoded:&Value,component:&Value,decoded_positions:&[Value],
    decoded_indices:&[Value],coordinate_error:f64,seen:&mut BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let envelope=&expected["extras"]["asterionDiagonalMaterialPoints"];
    if envelope.is_null(){return Ok(Value::Null);}
    if envelope["schema"]!="asterion.diagonal-material-points/1"||
        decoded["document"]["extras"]["asterionDiagonalMaterialPoints"]!=*envelope{
        return Err("E_EXPORT: actual conventional diagonal material authority differs".into());
    }
    let bindings=array(&expected["semanticBindings"])?;
    let records=array(&envelope["points"])?;
    if records.len()>65_536{return Err("E_LIMIT: retained diagonal material point catalog".into());}
    let mut verified=0usize;
    for record in records{
        b.charge(32,c)?;
        if record["component"]!=component["id"]{continue;}
        b.with_live_scope(|b|->Result<()>{
            let ordinal=count(&record["bindingOrdinal"])?;
            if seen.contains(&ordinal){return Err("E_BINDING: repeated material point authority".into());}
            let current=bindings.get(ordinal).ok_or("E_BINDING: stale diagonal point catalog ordinal")?;
            let original=&record["originalBinding"];
            if current!=&record["currentBinding"]||scope(current,b,c)?!=scope(original,b,c)?{
                return Err("E_BINDING: original material point semantic authority was replaced".into());
            }
            if !current["component"].is_null()&&current["component"]!=component["id"]{
                return Err("E_BINDING: material point names a different component".into());
            }
            let (_,prior_weights)=locator(original)?;
            let originals=array(&record["originalTriangleMetres"])?;
            if originals.len()!=3{return Err("E_BINDING: original material triangle extent".into());}
            let prior_triangle=[vector::<3>(&originals[0])?,vector::<3>(&originals[1])?,vector::<3>(&originals[2])?];
            let prior=RationalVertex::from_binary64_barycentric(prior_triangle,prior_weights,b,c)?;
            if RationalVertex::read(&record["exactOriginalPoint"],b,c)?!=prior{
                return Err("E_BINDING: retained material point does not follow its actual original triangle".into());
            }
            let (face,weights)=locator(current)?;
            let native_faces=array(&component["triangles"])?;
            let native_row=array(native_faces.get(face).ok_or("E_BINDING: stale native point triangle")?)?;
            let native_ids=indices(native_row)?;
            let start=face.checked_mul(3).ok_or("E_LIMIT: reopened point index offset")?;
            let end=start.checked_add(3).ok_or("E_LIMIT: reopened point index extent")?;
            let decoded_ids=indices(decoded_indices.get(start..end).ok_or("E_EXPORT: active GLB omitted the point triangle")?)?;
            if decoded_ids!=native_ids{return Err("E_EXPORT: actual point triangle incidence changed".into());}
            let native=RationalVertex::from_binary64_barycentric(triangle(array(&component["vertices"])?,native_ids)?,weights,b,c)?;
            if native!=prior{return Err("E_BINDING: native point no longer preserves exact original location".into());}
            let actual=RationalVertex::from_binary64_barycentric(triangle(decoded_positions,decoded_ids)?,weights,b,c)?;
            if !actual.within_coordinate_error(&prior,coordinate_error,b,c)?{
                return Err("E_EXPORT: independently decoded material point exceeds its signed coordinate tolerance".into());
            }
            Ok(())
        })?;
        b.reserve(96)?;seen.insert(count(&record["bindingOrdinal"])?);verified+=1;
    }
    b.reserve(384)?;
    Ok(json!({"actualReopenedMaterialPoints":verified,"exactOriginalMaterialPointReconstructed":true,
        "decodedCoordinateErrorBoundMetres":coordinate_error,"scope":"active world-root bind geometry; not posed contact verification"}))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn actual_reopened_point_rejects_stale_triangle_and_tampered_source_or_authority(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let old=json!({"component":"panel","triangle":0,"target":"contact","authority":"pinned",
            "locator":{"kind":"triangle-barycentric","triangle":0,"barycentric":[0.125,0.75,0.125]}});
        let current=json!({"component":"panel","triangle":1,"target":"contact","authority":"pinned",
            "locator":{"kind":"triangle-barycentric","triangle":1,"barycentric":[0.125,0.625,0.25]}});
        let prior=[[0.,0.,0.],[1.,1.,0.],[0.,1.,0.]];
        let wire=RationalVertex::from_binary64_barycentric(prior,[0.125,0.75,0.125],&mut b,&c).unwrap().wire(&mut b,&c).unwrap();
        let mut asset=json!({"semanticBindings":[current],"extras":{"asterionDiagonalMaterialPoints":{
            "schema":"asterion.diagonal-material-points/1","points":[{"bindingOrdinal":0,"component":"panel",
                "originalBinding":old,"originalTriangleMetres":prior,"exactOriginalPoint":wire,"currentBinding":current}]}},
            "components":[{"id":"panel","vertices":[[0.,0.,0.],[1.,1.,0.],[0.,1.,0.],[1.,0.,0.]],"triangles":[[2,0,3],[3,1,2]]}]});
        let mut reopened=json!({"document":{"extras":asset["extras"]}});
        let points=array(&asset["components"][0]["vertices"]).unwrap().clone();
        let mut actual=points.clone();
        let ids=json!([2,0,3,3,1,2]);
        let apply=|asset:&Value,reopened:&Value,actual:&[Value],ids:&Value,tolerance:f64,b:&mut Budget|
            observe(asset,reopened,&asset["components"][0],actual,array(ids).unwrap(),tolerance,&mut BTreeSet::new(),b,&c);
        assert_eq!(apply(&asset,&reopened,&actual,&ids,0.,&mut b).unwrap()["actualReopenedMaterialPoints"],1);
        actual[1][2]=json!(0.125);
        assert!(apply(&asset,&reopened,&actual,&ids,0.01,&mut b).is_err());
        assert!(apply(&asset,&reopened,&actual,&ids,0.1,&mut b).is_ok());
        assert!(apply(&asset,&reopened,&points,&json!([2,0,3,1,3,2]),0.,&mut b).is_err());
        asset["semanticBindings"][0]["authority"]=json!("different");
        asset["extras"]["asterionDiagonalMaterialPoints"]["points"][0]["currentBinding"]=asset["semanticBindings"][0].clone();
        reopened["document"]["extras"]=asset["extras"].clone();
        assert!(apply(&asset,&reopened,&points,&ids,0.,&mut b).is_err());
        asset["semanticBindings"][0]=current.clone();
        asset["extras"]["asterionDiagonalMaterialPoints"]["points"][0]["currentBinding"]=current;
        asset["extras"]["asterionDiagonalMaterialPoints"]["points"][0]["originalTriangleMetres"][1][0]=json!(0.875);
        reopened["document"]["extras"]=asset["extras"].clone();
        assert!(apply(&asset,&reopened,&points,&ids,0.,&mut b).is_err());
    }
}
