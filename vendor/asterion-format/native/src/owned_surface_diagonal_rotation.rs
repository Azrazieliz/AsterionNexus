//! Continuous relative sibling LBS with differently assigned raw accessors.
//! Group actual identical joint laws. Constant totals per group make the
//! LBS position map affine even while the groups move on different clocks.
//! For any x, a dominant rotation group with weight d>1/2 gives
//! |(sum w_i R_i)x| >= (2d-1)|x|, independently of axis, angle, or phase.
//! No sampled rotation matrix or rounded comparison establishes this bound.
use super::{BTreeMap,BTreeSet,Joint,Palette,Rig,RotationWitness,Track,control,coords,cubic,exact,finite,rows};
use crate::{native_geometry::{exact_affine_enclosure,orientation_3d},owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::Value;
use std::{cmp::Ordering,sync::atomic::AtomicBool};

fn same_path(a:Option<&Track<'_>>,z:Option<&Track<'_>>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let (a,z)=match (a,z){
        (None,None)=>return Ok(true),
        (Some(a),Some(z))=>(a,z),
        _=>return Ok(false),
    };
    if a.mode!=z.mode||a.clock.len()!=z.clock.len(){return Ok(false);}
    for k in 0..a.clock.len(){
        b.charge(64,c)?;
        if a.clock[k]!=z.clock[k]{return Ok(false);}
        let slots=if a.mode=="CUBICSPLINE"{3}else{1};
        for slot in 0..slots{
            if a.sample(k,slot)?!=z.sample(k,slot)?{return Ok(false);}
        }
    }
    Ok(true)
}
fn same_motion(a:&Joint<'_>,z:&Joint<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    Ok(a.scale==z.scale&&a.inverse==z.inverse&&a.translation==z.translation&&a.rotation==z.rotation&&
        same_path(a.path.as_ref(),z.path.as_ref(),b,c)?&&same_path(a.rotation_path.as_ref(),z.rotation_path.as_ref(),b,c)?)
}

/// If every actual joint rotation is around one principal axis and stays
/// in the open +/-90 degree cone, all rotations have a strictly positive
/// in-plane symmetric part. Any nonnegative unit mixture then stays
/// invertible without requiring that a single group dominate.
pub(super) fn open_rotation_cone(groups:&[Joint<'_>],b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let mut axis=None;
    let mut observe=|q:[f64;4]|->Result<()>{
        for (i,&value) in q[..3].iter().enumerate(){
            if value!=0.{
                if axis.is_some_and(|j|j!=i){
                    return Err("E_UNIDENTIFIED: balanced relative rotations have no single exact principal axis".into());
                }
                axis=Some(i);
            }
        }
        Ok(())
    };
    for joint in groups{
        observe(joint.rotation)?;
        if let Some(track)=&joint.rotation_path{
            let slots=if track.mode=="CUBICSPLINE"{3}else{1};
            for k in 0..track.clock.len(){
                for slot in 0..slots{
                    b.charge(32,c)?;
                    let row=track.sample(k,slot)?;
                    observe([finite(&row[0])?,finite(&row[1])?,finite(&row[2])?,finite(&row[3])?])?;
                }
            }
        }
    }
    let axis=axis.unwrap_or(0);
    let at_key=|q:[Range;4]|->Result<()>{
        if q[3].low.abs()<=q[axis].low.abs(){
            return Err("E_UNIDENTIFIED: a balanced relative rotation leaves the strict positive-cosine cone at a key".into());
        }
        Ok(())
    };
    for joint in groups{
        b.charge(16,c)?;
        at_key(joint.rotation.map(Range::exact))?;
        let Some(track)=&joint.rotation_path else{continue;};
        let slot=track.value_slot();let mut a=control::<4>(track,0,slot)?;
        for k in 0..track.clock.len(){
            b.charge(32,c)?;
            at_key(a)?;
            if k+1==track.clock.len(){break;}
            let z=control::<4>(track,k+1,slot)?;
            if track.mode=="CUBICSPLINE"{
                let controls=cubic(track,k,a,z)?;
                // Both q_w+q_axis and q_w-q_axis begin with the same
                // strict sign. Keeping each scalar away from zero proves
                // q_w^2 > q_axis^2 for every normalized interior pose.
                for negate in [false,true]{
                    let scalar=controls.map(|row|[if negate{row[3].sub(row[axis])}else{row[3].add(row[axis])}]);
                    super::super::morph_path::prove_direction(scalar,3,b,c)?;
                }
            }
            // Shortest-arc LINEAR selects representatives from one
            // convex signed cone, where all positive blends stay inside.
            a=z;
        }
    }
    Ok(axis)
}

/// Arbitrary relative axes are safe when all rotations differ by less
/// than 90 degrees from one common rotation R0. Then sym(R0^T R_i)
/// is positive definite, as is any convex combination. Stay in a
/// quaternion lobe by proving the exact cone inequality
/// 2(q·q0)^2 > ||q||^2 ||q0||^2 across every complete authored span.
pub(super) fn shared_quaternion_cone(groups:&[Joint<'_>],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let reference=groups.first().ok_or("E_INVARIANT: actual shared quaternion cone reference")?.rotation;
    quaternion_cone_from(groups,reference,b,c)
}
pub(super) fn quaternion_cone_from(groups:&[Joint<'_>],reference:[f64;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    const ZERO:Range=Range{low:0.,high:0.,defined:true};
    let reference=reference.map(Range::exact);
    let dot=|a:[Range;4],z:[Range;4]|a.into_iter().zip(z).fold(ZERO,|sum,(a,z)|sum.add(a.mul(z)));
    let norm=dot(reference,reference);
    let bilinear=|a:[Range;4],z:[Range;4]|{
        dot(a,reference).mul(dot(z,reference)).mul(Range::exact(2.)).sub(dot(a,z).mul(norm))
    };
    let at_key=|q|->Result<()>{
        let r:Range=bilinear(q,q);
        if r.defined&&r.low>0.{Ok(())}
        else{Err("E_UNIDENTIFIED: actual rotation leaves the common quaternion cone at a key".into())}
    };
    const CHOOSE3:[f64;4]=[1.,3.,3.,1.];
    const CHOOSE6:[f64;7]=[1.,6.,15.,20.,15.,6.,1.];
    for joint in groups{
        b.charge(96,c)?;
        at_key(joint.rotation.map(Range::exact))?;
        let Some(track)=&joint.rotation_path else{continue;};
        let slot=track.value_slot();let mut a=control::<4>(track,0,slot)?;
        for k in 0..track.clock.len(){
            b.charge(96,c)?;
            at_key(a)?;
            if k+1==track.clock.len(){break;}
            let z=control::<4>(track,k+1,slot)?;
            if track.mode=="CUBICSPLINE"{
                let q=cubic(track,k,a,z)?;
                let mut m=[ZERO;7];
                for i in 0..4{for j in 0..4{
                    b.charge(128,c)?;
                    let coefficient=Range::exact(CHOOSE3[i]*CHOOSE3[j]).div(Range::exact(CHOOSE6[i+j]));
                    m[i+j]=m[i+j].add(bilinear(q[i],q[j]).mul(coefficient));
                }}
                super::super::morph_path::prove_positive_scalar(m,6,b,c)?;
            }
            // Shortest-arc LINEAR uses same-lobe unit representatives:
            // their dot is positive inside the open 45-degree S^3 cone.
            // Positive blends preserve that convex cone; STEP uses keys.
            a=z;
        }
    }
    Ok(())
}

/// A hinged rectangle in exact bind space can have genuinely different
/// rotation group totals on its inner and outer rails. Because both rails
/// are axis-parallel and each rail's totals are constant, the two axis
/// edges retain exactly the same displacement, and both triangulations
/// take one affine image. The inner rail lies on the actual rotation
/// axis. Every outer rotation is in its positive-cosine cone, so the
/// outer edge has a strict positive projection on the initial width.
fn variable_hinge_rails(groups:&[Joint<'_>],membership:&BTreeMap<usize,usize>,palette:&Palette,part:&Value,
    quad:[usize;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let axis=open_rotation_cone(groups,b,c)?;
    let first=groups.first().ok_or("E_INVARIANT: actual rotating hinge joints")?;
    let inverse=first.inverse.ok_or("E_INVARIANT: exact rotating hinge inverse bind")?;
    let modes=part.get("morphTargets").or_else(||part.get("morph_targets")).filter(|v|!v.is_null());
    if modes.map(rows).transpose()?.is_some_and(|rows|!rows.is_empty())||!part["tangents"].is_null(){
        return Err("E_SCOPE: variable-weight hinge rails currently need a fixed bind patch and no tangent field".into());
    }
    for joint in groups{
        b.charge(96,c)?;
        let candidate=joint.inverse.ok_or("E_INVARIANT: exact rotating hinge inverse bind")?;
        if joint.translation!=first.translation||joint.path.is_some(){
            return Err("E_SCOPE: variable-weight hinge rails need one fixed actual local translation".into());
        }
        for i in 0..3{
            if !exact(&[first.scale[i],-joint.scale[i]],&[inverse[i][3],candidate[i][3]],b,c)?{
                return Err("E_SCOPE: variable-weight hinge rails need one exact shared bind pivot".into());
            }
        }
    }
    let mut bind=[[0.;3];4];
    for (dst,id) in bind.iter_mut().zip(quad){
        let [x,y,z]=coords(&part["vertices"][id])?;
        for i in 0..3{
            let [a,z]=exact_affine_enclosure(&inverse[i],&[x,y,z,1.],0.,b,c)?;
            if a!=z{return Err("E_UNIDENTIFIED: actual hinge vertex has no exact bind coordinate".into());}
            let [a,z]=exact_affine_enclosure(&[first.scale[i]],&[a],0.,b,c)?;
            if a!=z||!a.is_finite(){return Err("E_UNIDENTIFIED: actual hinge vertex has no exact scaled bind coordinate".into());}
            dst[i]=a;
        }
    }
    let (u,v)=((axis+1)%3,(axis+2)%3);
    let same_rail=|a:usize,z:usize|bind[a][u]==bind[z][u]&&bind[a][v]==bind[z][v];
    let pivot=|a:usize|bind[a][u]==0.&&bind[a][v]==0.;
    let mut found=None;
    // The producer and independent decoder each recover the rails from
    // all actual four corners, never from a copied hinge witness.
    for [a,z,d,f] in [[0,3,1,2],[1,2,0,3],[0,1,3,2],[3,2,0,1]]{
        b.charge(64,c)?;
        if pivot(a)&&!pivot(d)&&same_rail(a,z)&&same_rail(d,f)&&bind[a][axis]!=bind[z][axis]&&
            exact(&[1.,-1.,-1.,1.],&[bind[z][axis],bind[a][axis],bind[f][axis],bind[d][axis]],b,c)?{
            found=Some([[a,z],[d,f]]);break;
        }
    }
    let rails=found.ok_or("E_UNIDENTIFIED: actual bind quadrilateral is not two compatible rails on and away from the verified rotation axis")?;
    for [a,z] in rails{
        let (left,right)=(&palette[a],&palette[z]);
        b.with_live_scope(|b|->Result<()>{
            let count=left.len().checked_add(right.len()).ok_or("E_LIMIT: actual hinge rail weight span")?;
            b.reserve(u64::try_from(count)?.checked_mul(32).ok_or("E_LIMIT: actual hinge rail weight workspace")?)?;
            let mut coefficients=Vec::new();let mut terms=Vec::new();
            coefficients.try_reserve_exact(count)?;terms.try_reserve_exact(count)?;
            for group in 0..groups.len(){
                for (sign,row) in [(1.,left),(-1.,right)]{for (id,w) in row{
                    b.charge(16,c)?;
                    if membership.get(id)==Some(&group){coefficients.push(sign);terms.push(*w);}
                }}
                if !exact(&coefficients,&terms,b,c)?{
                    return Err("E_UNIDENTIFIED: actual relative rotation group weights differ along one hinge rail".into());
                }
                coefficients.clear();terms.clear();
            }
            Ok(())
        })?;
    }
    // Constant input normals and constant law along each opposed rail
    // give one affine interpolated shading field on the bind rectangle.
    // The common cone puts both posed normals in the same hemisphere
    // (also under inverse-transpose skinning), avoiding zero interpolation.
    super::shading::certify(part,quad,&[],None,None,&Value::Null,b,c)?;
    Ok(())
}

pub(super) fn certify(rig:Rig<'_>,part:&Value,quad:[usize;4],palette:&Palette,track:Option<&Track<'_>>,authority:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<(usize,RotationWitness)>{
    let mut support=BTreeSet::new();
    for row in palette{
        b.reserve(u64::try_from(row.len())?.checked_mul(768).ok_or("E_LIMIT: rotating diagonal support and group workspace")?)?;
        let w=row.values().copied().collect::<Vec<_>>();
        if w.is_empty()||exact_affine_enclosure(&vec![1.;w.len()],&w,-1.,b,c)?!=[0.,0.]{
            return Err("E_BINDING: exact actual rotating diagonal unit partition".into());
        }
        support.extend(row.keys().copied());
    }
    let mut groups:Vec<Joint<'_>>=Vec::new();
    groups.try_reserve_exact(support.len())?;
    let mut membership=BTreeMap::new();
    for id in support{
        let joint=rig.read_joint(id,true,true,b,c)?;
        if let Some(first)=groups.first(){
            if first.parent!=joint.parent{return Err("E_SCOPE: rotating diagonal joints must have one actual common parent".into());}
            let a=first.inverse.ok_or("E_INVARIANT: actual rotating diagonal inverse bind")?;
            let z=joint.inverse.ok_or("E_INVARIANT: actual rotating diagonal inverse bind")?;
            for i in 0..3{for j in 0..3{
                if !exact(&[first.scale[i],-joint.scale[i]],&[a[i][j],z[i][j]],b,c)?{
                    return Err("E_SCOPE: rotating diagonal siblings need one exact fixed bind directional map before their rotations".into());
                }
            }}
        }
        let mut group=None;
        for (i,original) in groups.iter().enumerate(){
            b.charge(64,c)?;
            if same_motion(original,&joint,b,c)?{group=Some(i);break;}
        }
        let group=match group{Some(i)=>i,None=>{let i=groups.len();groups.push(joint);i}};
        membership.insert(id,group);
    }
    let first=groups.first().ok_or("E_BINDING: nonempty actual rotating diagonal groups")?;
    let a=first.inverse.ok_or("E_INVARIANT: representative rotating diagonal inverse bind")?.map(|r|[r[0],r[1],r[2]]);
    if orientation_3d([[0.;3],a[0],a[1],a[2]],b,c)?==Ordering::Equal{
        return Err("E_UNIDENTIFIED: actual common rotating diagonal bind map is singular".into());
    }
    let mut parent=first.parent;
    while let Some(i)=parent{b.charge(64,c)?;parent=rig.joint(i,false,b,c)?.parent;}

    let mut dominant=false;let mut spatially_variable=false;
    for group in 0..groups.len(){
        b.with_live_scope(|b|->Result<()>{
            let count=palette.iter().try_fold(0usize,|x,r|x.checked_add(r.len()).ok_or("E_LIMIT: actual rotation group weight count"))?;
            b.reserve(u64::try_from(count)?.checked_mul(32).ok_or("E_LIMIT: exact rotating diagonal totals workspace")?)?;
            let mut first=Vec::new();
            for (id,weight) in &palette[0]{
                b.charge(16,c)?;
                if membership.get(id)==Some(&group){first.push(*weight);}
            }
            if exact_affine_enclosure(&vec![1.;first.len()],&first,-0.5,b,c)?[0]>0.{dominant=true;}
            let mut terms=first.clone();let mut coefficients=vec![1.;first.len()];
            for row in &palette[1..]{
                terms.truncate(first.len());coefficients.truncate(first.len());
                for (id,weight) in row{
                    b.charge(16,c)?;
                    if membership.get(id)==Some(&group){terms.push(*weight);coefficients.push(-1.);}
                }
                if !exact(&coefficients,&terms,b,c)?{spatially_variable=true;}
            }
            Ok(())
        })?;
    }
    if spatially_variable{
        variable_hinge_rails(&groups,&membership,palette,part,quad,b,c)?;
        return Ok((groups.len(),RotationWitness::HingeRails));
    }
    let witness=if dominant{RotationWitness::Dominant}else{
        match open_rotation_cone(&groups,b,c){
            Ok(_)=>RotationWitness::PrincipalCone,
            Err(error)if error.to_string().starts_with("E_UNIDENTIFIED:")=>{
                shared_quaternion_cone(&groups,b,c)?;
                RotationWitness::SharedCone
            },
            Err(error)=>return Err(error),
        }
    };

    let targets=part.get("morphTargets").or_else(||part.get("morph_targets")).filter(|v|!v.is_null())
        .map(rows).transpose()?.unwrap_or(&[]);
    let default=part.get("morphWeights").or_else(||part.get("morph_weights")).filter(|v|!v.is_null());
    // The part's position morph rank and affine fields are independently
    // checked by both callers. The actual common nonsingular map acts
    // after that field at every t; direction morphs still need their own
    // noncancellation proof before applying the common transform.
    super::shading::certify(part,quad,targets,default,track,authority,b,c)?;
    Ok((groups.len(),witness))
}
