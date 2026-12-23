//! A retained affine diagonal patch must remain rank two at each admitted
//! morph pose. This certificate evaluates the exact binary coordinates of
//! actual native or reopened fields. It is not a continuous morph envelope.
use crate::{native_geometry::exact_affine_enclosure,owned_inference::Budget,
    owned_mechanics::interval::Range,Result};
use serde_json::Value;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

const SCHEMA:&str="asterion.diagonal-finite-morph-poses/1";
const MAX_TARGETS:usize=256;

pub(crate) fn authority<'a>(requirements:&'a Value,component:&Value,b:&mut Budget,c:&AtomicBool)->Result<&'a Value>{
    let rows=requirements["components"].as_array().ok_or("E_SCOPE: signed diagonal component requirements")?;
    let mut matched=None;
    for row in rows{
        b.charge(16,c)?;
        if row["component"]==*component&&matched.replace(row).is_some(){
            return Err("E_INTEGRITY: ambiguous diagonal finite morph authority".into());
        }
    }
    Ok(&matched.ok_or("E_SCOPE: signed diagonal component absent")?["diagonalMorphPoseChecks"])
}
fn finite(value:&Value)->Result<f64>{
    super::exact_scalar(value)
}
fn filled_weights(row:&Value,out:&mut [f64],portable:bool)->Result<()>{
    let weights=row.as_array().filter(|a|a.len()==out.len()).ok_or("E_BINDING: exact finite morph weights by target ordinal")?;
    for (out,weight) in out.iter_mut().zip(weights){
        *out=finite(weight)?;
        if portable&&f64::from(*out as f32)!=*out{
            return Err("E_SCOPE: signed finite morph weight must have exact portable binary32 representation".into());
        }
    }
    Ok(())
}
fn check_pose(part:&Value,quad:[usize;4],targets:&[Value],weights:&[f64],terms:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut posed=[[Range::exact(0.);3];3];
    for (slot,vertex) in quad.into_iter().take(3).enumerate(){
        for axis in 0..3{
            let base=finite(&part["vertices"][vertex][axis])?;
            for (term,target) in terms.iter_mut().zip(targets){
                b.charge(16,c)?;
                *term=if target["positions"].is_null(){0.}else{finite(&target["positions"][vertex][axis])?};
            }
            // Exact ordered target dot product; no rounded candidate pose
            // can turn a collapsed real triangle into a strict minor.
            let [lo,hi]=exact_affine_enclosure(weights,terms,base,b,c)?;
            posed[slot][axis]=Range::interval(lo,hi);
        }
    }
    let a=std::array::from_fn::<_,3,_>(|k|posed[1][k].sub(posed[0][k]));
    let z=std::array::from_fn::<_,3,_>(|k|posed[2][k].sub(posed[0][k]));
    for k in 0..3{
        b.charge(64,c)?;
        let (i,j)=((k+1)%3,(k+2)%3);
        let minor=a[i].mul(z[j]).sub(a[j].mul(z[i]));
        // Every position coefficient separately obeys the same original
        // affine quadrilateral law (verified by our caller). Therefore any
        // nonzero minor proves injectivity across that complete plane: all
        // corners, both diagonals, winding and barycentric fields are kept.
        if minor.defined&&(minor.low>0.||minor.high<0.){return Ok(());}
    }
    Err("E_UNIDENTIFIED: diagonal patch is collapsed or rank cannot be proved in an actual finite morph pose".into())
}

pub(crate) fn certify(part:&Value,quad:[usize;4],authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let targets=part.get("morphTargets").or_else(||part.get("morph_targets"));
    let targets=match targets{
        Some(v)=>v.as_array().filter(|v|v.len()<=MAX_TARGETS).ok_or("E_BINDING: actual finite morph target bank")?.as_slice(),
        None=>&[],
    };
    if targets.is_empty(){
        if !authority.is_null(){return Err("E_SCOPE: finite morph authority without an actual morph surface".into());}
        return Ok(0);
    }
    b.with_live_scope(|b|->Result<usize>{
        b.reserve(u64::try_from(targets.len())?.checked_mul(32).ok_or("E_LIMIT: diagonal finite morph workset")?)?;
        let mut weights=vec![0.;targets.len()];let mut terms=vec![0.;targets.len()];
        if let Some(default)=part.get("morphWeights").or_else(||part.get("morph_weights")){
            filled_weights(default,&mut weights,false)?;
        }
        check_pose(part,quad,targets,&weights,&mut terms,b,c)?;
        if authority.is_null(){return Ok(1);}
        let poses=authority["poses"].as_array().filter(|rows|!rows.is_empty())
            .ok_or("E_SCOPE: nonempty bounded exact signed finite morph poses")?;
        if authority.as_object().is_none_or(|o|o.len()!=2)||authority["schema"]!=SCHEMA{
            return Err("E_SCOPE: exact signed finite morph pose authority".into());
        }
        b.reserve(u64::try_from(poses.len())?.checked_mul(96).ok_or("E_LIMIT: diagonal finite pose identity workspace")?)?;
        let mut used=BTreeSet::new();
        for row in poses{
            b.charge(64,c)?;
            let id=row["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=128&&!s.chars().any(char::is_control))
                .ok_or("E_SCOPE: stable signed finite morph pose identity")?;
            if row.as_object().is_none_or(|o|o.len()!=2)||!used.insert(id){
                return Err("E_SCOPE: unique signed finite morph pose contract".into());
            }
            filled_weights(&row["weights"],&mut weights,true)?;
            check_pose(part,quad,targets,&weights,&mut terms,b,c)?;
        }
        Ok(1+poses.len())
    })
}

#[cfg(test)]
mod fixtures{
    use super::*;
    use serde_json::json;
    #[test]
    fn exact_finite_morph_domain_rejects_affine_rank_collapse(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<22);
        let mut part=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "morphTargets":[{"positions":[[0.,0.,0.],[-1.,0.,0.],[-1.,0.,0.],[0.,0.,0.]]}],"morphWeights":[0.]});
        let mut checks=json!({"schema":SCHEMA,"poses":[{"id":"visible-half","weights":[0.5]}]});
        assert_eq!(certify(&part,[0,1,2,3],&checks,&mut b,&c).unwrap(),2);
        // Here the donor coefficients remain exactly affine; it is the
        // requested geometry itself that becomes rank one.
        checks["poses"][0]["weights"][0]=json!(1.);
        assert!(certify(&part,[0,1,2,3],&checks,&mut b,&c).is_err());
        part["morphWeights"][0]=json!(1.);
        assert!(certify(&part,[0,1,2,3],&Value::Null,&mut b,&c).is_err());
    }
    #[test]
    fn combined_targets_and_actual_portable_sample_domain_are_not_checked_in_isolation(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<22);
        let delta=json!({"positions":[[0.,0.,0.],[-0.5,0.,0.],[-0.5,0.,0.],[0.,0.,0.]]});
        let part=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],"morphTargets":[delta.clone(),delta]});
        let mut checks=json!({"schema":SCHEMA,"poses":[{"id":"one","weights":[1.,0.]},{"id":"two","weights":[0.,1.]}]});
        assert_eq!(certify(&part,[0,1,2,3],&checks,&mut b,&c).unwrap(),3);
        checks["poses"][1]["weights"][0]=json!(1.);
        assert!(certify(&part,[0,1,2,3],&checks,&mut b,&c).is_err());
        checks["poses"][1]["weights"][0]=json!(0.1);
        assert!(certify(&part,[0,1,2,3],&checks,&mut b,&c).is_err());
    }
}
