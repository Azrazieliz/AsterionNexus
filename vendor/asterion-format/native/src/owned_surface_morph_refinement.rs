//! Rebind an exact native affine morph subdivision to actual reopened
//! conventional delta and weight accessors, including isolated shading frames
//! on each actual atlas seam alias.
use super::{array,count,number,vector};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn portable<const N:usize>(value:&Value)->Result<[f64;N]>{
    let output=vector::<N>(value)?.map(|v|f64::from(v as f32));
    if output.iter().any(|v|!v.is_finite()){return Err("E_EXPORT: nonfinite actual portable morph coefficient".into());}
    Ok(output)
}
fn same_portable_rows<const N:usize>(source:&Value,reopened:&Value,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let (source,reopened)=(array(source)?,array(reopened)?);
    if source.len()!=extent||reopened.len()!=extent{return Err("E_EXPORT: actual reopened morph or shading vertex extent".into());}
    for (a,z) in source.iter().zip(reopened){
        b.charge(u64::try_from(N)?.checked_mul(12).ok_or("E_LIMIT: reopened coefficient work")?,c)?;
        if portable::<N>(a)?!=portable::<N>(z)?{
            return Err("E_EXPORT: actual decoded native morph or base shading changed a retained vertex coefficient".into());
        }
    }
    Ok(())
}
fn equal_direction_triplet<const N:usize>(rows:&Value,a:usize,z:usize,inserted:usize)->Result<()>{
    let first=portable::<N>(&rows[a])?;
    if first!=portable::<N>(&rows[z])?||first!=portable::<N>(&rows[inserted])?{
        return Err("E_EXPORT: reopened directional seam endpoints and inserted data do not carry an identical field".into());
    }
    Ok(())
}
pub(super) fn observe(component:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let history=&component["surfacePositionMorphRefinements"];
    if history.is_null(){return Ok(Value::Null);}
    let history=array(history)?;
    let vertices=array(&component["topologyVertices"])?;
    let extent=array(&decoded["vertices"])?.len();
    let authored=array(component.get("morphTargets").or_else(||component.get("morph_targets"))
        .ok_or("E_EXPORT: missing retained native morph targets")?)?;
    let morphs=array(&decoded["morphTargets"])?;
    let default_weights=array(&decoded["morphWeights"])?;
    let signed_weights=component.get("morphWeights").or_else(||component.get("morph_weights")).map(array).transpose()?;
    if history.is_empty()||extent!=vertices.len()||history.len()>extent||morphs.is_empty()||morphs.len()!=authored.len()
        ||default_weights.len()!=morphs.len()||signed_weights.is_some_and(|w|w.len()!=morphs.len()){
        return Err("E_EXPORT: incomplete native affine morph refinement or portable counterpart".into());
    }
    let mut shading=[false;2];let mut position_count=0usize;
    for (slot,(authored,decoded)) in authored.iter().zip(morphs).enumerate(){
        b.charge(32,c)?;
        let default=match signed_weights{None=>0.,Some(w)=>number(&w[slot])?};
        if !(default as f32).is_finite()||(default as f32).to_bits()!=(number(&default_weights[slot])? as f32).to_bits(){
            return Err("E_EXPORT: actual default morph weight changed or was nonfinite".into());
        }
        if authored["positions"].is_null(){
            if !decoded["positions"].is_null()||authored["normals"].is_null()&&authored["tangents"].is_null(){
                return Err("E_EXPORT: added or missing declared morph coefficient field".into());
            }
        }else{
            same_portable_rows::<3>(&authored["positions"],&decoded["positions"],extent,b,c)?;
            position_count+=1;
        }
        for (j,field) in ["normals","tangents"].into_iter().enumerate(){
            if authored[field].is_null(){
                if !decoded[field].is_null(){return Err("E_EXPORT: reopened refinement gained an unauthored direction field".into());}
            }else{
                same_portable_rows::<3>(&authored[field],&decoded[field],extent,b,c)?;
                shading[j]=true;
            }
        }
    }
    if shading[0]{same_portable_rows::<3>(&component["normals"],&decoded["normals"],extent,b,c)?;}
    if shading[1]{same_portable_rows::<4>(&component["tangents"],&decoded["tangents"],extent,b,c)?;}
    let has_shading=shading.into_iter().any(|field|field);
    let mut inserted=BTreeSet::new();
    for record in history{
        b.charge(48,c)?;
        let pair=array(&record["priorTopologyEdge"])?;
        let top=count(&record["insertedTopologyVertex"])?;
        let aliases=array(&record["actualRenderAliases"])?;
        if record["schema"]!="asterion.native-affine-position-morph-refinement/1"||count(&record["targetCount"])?!=morphs.len()
            ||pair.len()!=2||!(1..=2).contains(&aliases.len())
            ||has_shading!=(record["preservesExactDirectionalCoefficients"]==true){
            return Err("E_BINDING: actual affine position morph source incidence".into());
        }
        let wanted=[count(&pair[0])?,count(&pair[1])?];
        let fraction=crate::native_geometry::EdgeFraction::read(&record["edgeFraction"])?;
        for alias in aliases{
            b.charge(64,c)?;b.reserve(96)?;
            let midpoint=count(&alias["renderVertex"])?;
            let edge=array(&alias["previousRenderEdge"])?;
            if edge.len()!=2||midpoint>=extent||count(&vertices[midpoint])?!=top||!inserted.insert(midpoint){
                return Err("E_BINDING: actual retained position morph alias identity".into());
            }
            let edge=[count(&edge[0])?,count(&edge[1])?];
            if edge.iter().any(|&i|i>=extent)||[count(&vertices[edge[0]])?,count(&vertices[edge[1]])?]!=wanted{
                return Err("E_EXPORT: actual native morph subdivision endpoint ancestry disagrees".into());
            }
            let [a,z]=edge;
            if shading[0]{b.charge(72,c)?;equal_direction_triplet::<3>(&decoded["normals"],a,z,midpoint)?;}
            if shading[1]{b.charge(96,c)?;equal_direction_triplet::<4>(&decoded["tangents"],a,z,midpoint)?;}
            for morph in morphs{
                b.charge(96,c)?;
                for field in ["normals","tangents"]{
                    if !morph[field].is_null(){b.charge(72,c)?;equal_direction_triplet::<3>(&morph[field],a,z,midpoint)?;}
                }
                if morph["positions"].is_null(){continue;}
                let v=array(&morph["positions"])?;
                if fraction.point(portable::<3>(&v[edge[0]])?,portable::<3>(&v[edge[1]])?,b,c)?!=Some(portable::<3>(&v[midpoint])?){
                    return Err("E_EXPORT: reopened position morph no longer preserves the original affine edge".into());
                }
            }
        }
    }
    b.reserve(1024)?;
    Ok(json!({"actualPortablePositionMorphTargets":position_count,"actualReopenedMorphAliases":inserted.len(),
        "exactDecodedPositionDeltaMidpoints":position_count>0,"fullOriginalTargetOrderAndWeightsChecked":true,
        "identicalDecodedNormalMorphDirections":shading[0],"identicalDecodedTangentMorphDirectionsAndHandedness":shading[1],
        "nonlinearOrDifferingDirectionsAdmitted":false}))
}

#[cfg(test)]
mod future_decoded_morph_refinement_fixtures{
    use super::*;
    #[test]
    fn reopened_actual_delta_coefficients_and_default_weights_are_sensitive_to_substitution(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<22);
        let positions=json!([[0,0,0],[2,0,0],[0,1,0],[1,0,0]]);
        let deltas=json!([[0,0,0],[0,0,0.5],[0,0,0],[0,0,0.25]]);
        let mut stored=json!({"topologyVertices":[10,11,12,13],"morphWeights":[0.125],
            "morphTargets":[{"positions":deltas}],"surfacePositionMorphRefinements":[{
                "schema":"asterion.native-affine-position-morph-refinement/1","priorTopologyEdge":[10,11],
                "insertedTopologyVertex":13,"targetCount":1,"actualRenderAliases":[{"previousRenderEdge":[0,1],"renderVertex":3}]
            }]});
        let mut decoded=json!({"vertices":positions,"morphWeights":[0.125],
            "morphTargets":[{"positions":deltas,"normals":null,"tangents":null}]});
        assert_eq!(observe(&stored,&decoded,&mut b,&c).unwrap()["actualReopenedMorphAliases"],1);
        decoded["morphWeights"][0]=json!(0.5);
        assert!(observe(&stored,&decoded,&mut b,&c).is_err());
        decoded["morphWeights"][0]=json!(0.125);
        decoded["morphTargets"][0]["positions"][3][2]=json!(0.375);
        assert!(observe(&stored,&decoded,&mut b,&c).is_err());
        stored["morphTargets"][0]["positions"][3][2]=json!(0.375);
        assert!(observe(&stored,&decoded,&mut b,&c).is_err());
    }
    #[test]
    fn decoded_direction_domain_rejects_a_consistent_but_false_midpoint_and_changed_handedness(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<25);
        let normal=json!(vec![[0.,0.,1.];4]);let tangent=json!(vec![[1.,0.,0.,1.];4]);
        let directional=json!(vec![[0.,0.125,0.];4]);
        let mut native=json!({"id":"coat","vertices":[[0.,0.,0.],[2.,0.,0.],[0.,1.,0.],[1.,0.,0.]],
            "triangles":[[0,3,2],[3,1,2]],"topologyVertices":[10,11,12,13],"morphWeights":[0.125],"normals":normal,"tangents":tangent,
            "morphTargets":[{"normals":directional,"tangents":directional}],
            "surfacePositionMorphRefinements":[{
                "schema":"asterion.native-affine-position-morph-refinement/1","priorTopologyEdge":[10,11],"insertedTopologyVertex":13,
                "targetCount":1,"preservesExactDirectionalCoefficients":true,"actualRenderAliases":[{"previousRenderEdge":[0,1],"renderVertex":3}]
            }]});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"geometry"});
        let bytes=crate::owned_codec::encode(&codec,&json!({"geometry":{"components":[native]}}),&mut b,&c).unwrap();
        let reopened=crate::owned_codec::decode(&codec,&json!({"bytes":bytes["bytes"]}),&mut b,&c).unwrap();
        let mut decoded=reopened["parts"][0].clone();
        let observed=observe(&native,&decoded,&mut b,&c).unwrap();
        assert_eq!(observed["actualPortablePositionMorphTargets"],0);
        assert_eq!(observed["identicalDecodedTangentMorphDirectionsAndHandedness"],true);
        decoded["tangents"][3][3]=json!(-1.);
        assert!(observe(&native,&decoded,&mut b,&c).is_err());
        decoded["tangents"][3][3]=json!(1.);
        for state in [&mut native,&mut decoded]{state["morphTargets"][0]["normals"][3][1]=json!(0.25);}
        assert!(observe(&native,&decoded,&mut b,&c).unwrap_err().to_string().contains("identical field"));
    }

}
