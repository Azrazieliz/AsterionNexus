//! Exact plane-affine LBS for independently translating weighted joints.
//! Prove actual corner positions and tangent vectors before comparing
//! continuous spatial rank; a safe endpoint pose is never a substitute.
use super::{BTreeMap,BTreeSet,Joint,Palette,Rig,Track,Vec3,coords,exact,finite,rows};
use crate::{native_geometry::{exact_affine_enclosure,orientation_2d,orientation_3d},
    owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::Value;
use std::{cmp::Ordering,sync::atomic::AtomicBool};

const ZERO:Range=Range{low:0.,high:0.,defined:true};
fn exactly(coefficients:&[f64],values:&[f64],offset:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let [lo,hi]=exact_affine_enclosure(coefficients,values,offset,b,c)?;
    if lo!=hi||!lo.is_finite(){return Err("E_UNIDENTIFIED: relative diagonal LBS control has no exact binary64 witness".into());}
    Ok(lo)
}
/// Along admitted relative joint paths every joint's 3x3 matrix is the
/// same fixed A, so morph-before-skin is exactly additive: A Δw + LBS(p).
struct Morph<'a,'b,'track>{
    targets:&'a [Value],
    default:Option<&'a Value>,
    track:Option<&'b Track<'track>>,
}
impl<'a,'b,'track> Morph<'a,'b,'track>{
    fn read(part:&'a Value,track:Option<&'b Track<'track>>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let targets=part.get("morphTargets").or_else(||part.get("morph_targets"))
            .filter(|v|!v.is_null()).map(rows).transpose()?.unwrap_or(&[]);
        if targets.is_empty()&&track.is_some(){return Err("E_BINDING: actual relative diagonal morph path without targets".into());}
        for target in targets{
            b.charge(32,c)?;
            if target["normals"].is_null()&&target["tangents"].is_null()&&target["positions"].is_null(){
                return Err("E_SCOPE: combined relative diagonal proof needs actual morph coefficients".into());
            }
        }
        let default=part.get("morphWeights").or_else(||part.get("morph_weights")).filter(|v|!v.is_null());
        if let Some(value)=default{
            if rows(value)?.len()!=targets.len(){return Err("E_BINDING: actual combined relative morph defaults by target index".into());}
        }
        Ok(Self{targets,default,track})
    }
    fn add(&self,mut points:[Vec3;4],quad:[usize;4],common:&Joint<'_>,key:Option<(usize,usize,bool)>,
        b:&mut Budget,c:&AtomicBool)->Result<[Vec3;4]>{
        if self.targets.is_empty(){return Ok(points);}
        let inverse=common.inverse.ok_or("E_BINDING: actual combined relative morph inverse linear map")?;
        let weights=match (key,self.track){
            (Some((index,slot,_)),Some(track))=>Some(track.sample(index,slot)?),
            (Some((_,_,true)),None)=>None, // A static default has zero time derivative.
            _=>self.default.map(rows).transpose()?,
        };
        let Some(weights)=weights else{return Ok(points);};
        if weights.len()!=self.targets.len(){return Err("E_BINDING: exact combined relative morph control width".into());}
        b.with_live_scope(|b|->Result<[Vec3;4]>{
            b.reserve(u64::try_from(weights.len())?.checked_mul(16).ok_or("E_LIMIT: combined relative morph workspace")?)?;
            let weights=weights.iter().map(finite).collect::<Result<Vec<_>>>()?;
            let mut deltas=vec![0.;weights.len()];
            for (p,vertex) in points.iter_mut().zip(quad){
                let mut displacement=[0.;3];
                for (axis,w) in displacement.iter_mut().enumerate(){
                    for (dst,mode) in deltas.iter_mut().zip(self.targets){
                        b.charge(24,c)?;
                        *dst=if mode["positions"].is_null(){0.}else{finite(&mode["positions"][vertex][axis])?};
                    }
                    *w=exactly(&weights,&deltas,0.,b,c)?;
                }
                for k in 0..3{
                    // A = fixed local scale times inverse-bind linear
                    // part. There is deliberately no inverse bind pivot
                    // or extra joint translation in this vector term.
                    let d=exactly(&inverse[k][..3],&displacement,0.,b,c)?;
                    p[k]=exactly(&[1.,common.scale[k]],&[p[k],d],0.,b,c)?;
                }
            }
            Ok(points)
        })
    }
}
fn bind_points(shapes:&[Vec3;4],palette:&Palette,joints:&BTreeMap<usize,Joint<'_>>,b:&mut Budget,c:&AtomicBool)
    ->Result<[Vec<(usize,f64,Vec3)>;4]>{
    let mut result:[Vec<(usize,f64,Vec3)>;4]=std::array::from_fn(|_|Vec::new());
    for (i,p) in shapes.iter().enumerate(){
        let row=&palette[i];
        b.reserve(u64::try_from(row.len())?.checked_mul(112).ok_or("E_LIMIT: diagonal relative bind workset")?)?;
        result[i].try_reserve_exact(row.len())?;
        let weights=row.values().copied().collect::<Vec<_>>();
        if weights.is_empty()||exact_affine_enclosure(&vec![1.;weights.len()],&weights,-1.,b,c)?!=[0.,0.]{
            return Err("E_BINDING: actual relative diagonal LBS partition is not exactly one".into());
        }
        let homogeneous=[p[0],p[1],p[2],1.];
        for (&id,&weight) in row{
            b.charge(96,c)?;
            let joint=joints.get(&id).ok_or("E_BINDING: actual relative diagonal LBS joint")?;
            let inverse=joint.inverse.ok_or("E_BINDING: actual relative diagonal inverse bind")?;
            let mut bind=[0.;3];
            for k in 0..3{
                let local=exactly(&inverse[k],&homogeneous,0.,b,c)?;
                bind[k]=exactly(&[joint.scale[k]],&[local],0.,b,c)?;
            }
            result[i].push((id,weight,bind));
        }
    }
    Ok(result)
}
fn control(bind:&[Vec<(usize,f64,Vec3)>;4],joints:&BTreeMap<usize,Joint<'_>>,key:Option<(usize,usize,bool)>,
    b:&mut Budget,c:&AtomicBool)->Result<[Vec3;4]>{
    let mut result=[[0.;3];4];
    for (i,stored) in bind.iter().enumerate(){
        b.with_live_scope(|b|->Result<()>{
            b.reserve(u64::try_from(stored.len())?.checked_mul(16).ok_or("E_LIMIT: exact relative diagonal pose workset")?)?;
            let weights=stored.iter().map(|r|r.1).collect::<Vec<_>>();
            let mut values=vec![0.;stored.len()];
            for (k,coordinate) in result[i].iter_mut().enumerate(){
                for (slot,(id,_,bind)) in stored.iter().enumerate(){
                    b.charge(48,c)?;
                    let joint=joints.get(id).ok_or("E_BINDING: actual relative diagonal control joint")?;
                    let translation=match (key,&joint.path){
                        (Some((i,slot,_)),Some(path))=>finite(&path.sample(i,slot)?[k])?,
                        (Some((_,_,true)),None)=>0.,
                        _=>joint.translation[k],
                    };
                    values[slot]=if key.is_some_and(|(_,_,rate)|rate){translation}
                        else{exactly(&[1.,1.],&[bind[k],translation],0.,b,c)?};
                }
                *coordinate=exactly(&weights,&values,0.,b,c)?;
            }
            Ok(())
        })?;
    }
    Ok(result)
}
fn affine(p:[Vec3;4],plane:[[f64;2];4],b:&mut Budget,c:&AtomicBool)->Result<[Vec3;4]>{
    for axis in 0..3{
        if orientation_3d(std::array::from_fn(|i|[plane[i][0],plane[i][1],p[i][axis]]),b,c)?!=Ordering::Equal{
            return Err("E_UNIDENTIFIED: actual relative diagonal LBS controls are not one affine law across the patch".into());
        }
    }
    Ok(p)
}
fn rank(p:[Vec3;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for k in 0..3{
        if orientation_2d(std::array::from_fn(|i|[p[i][(k+1)%3],p[i][(k+2)%3]]),b,c)?!=Ordering::Equal{return Ok(());}
    }
    Err("E_UNIDENTIFIED: actual relative diagonal LBS loses rank at a key".into())
}
fn edges(p:[Vec3;4])->[[Range;3];2]{
    std::array::from_fn(|j|std::array::from_fn(|k|Range::exact(p[j+1][k]).sub(Range::exact(p[0][k]))))
}

pub(super) fn certify(rig:Rig<'_>,part:&Value,quad:[usize;4],palette:&Palette,morph_track:Option<&Track<'_>>,authority:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let mut points=[[0.;3];4];
    for (p,v) in points.iter_mut().zip(quad){*p=coords(&part["vertices"][v])?;}
    let mut plane=None;
    for k in 0..3{
        let plane_k=points.map(|p|[p[(k+1)%3],p[(k+2)%3]]);
        if orientation_2d([plane_k[0],plane_k[1],plane_k[2]],b,c)?!=Ordering::Equal{plane=Some(plane_k);break;}
    }
    let plane=plane.ok_or("E_BINDING: actual relative diagonal rest plane")?;
    let mut support=BTreeSet::new();
    for row in palette{
        b.reserve(u64::try_from(row.len())?.checked_mul(112).ok_or("E_LIMIT: relative diagonal joint support")?)?;
        support.extend(row.keys().copied());
    }
    let mut joints=BTreeMap::new();
    for id in support{joints.insert(id,rig.joint(id,true,b,c)?);}
    let first=joints.values().next().ok_or("E_BINDING: actual relative diagonal joint support")?;
    let inverse=first.inverse.ok_or("E_BINDING: common relative diagonal inverse bind")?;
    for joint in joints.values(){
        if joint.parent!=first.parent{return Err("E_SCOPE: currently admitted relative diagonal skin needs a common parent".into());}
        let candidate=joint.inverse.ok_or("E_BINDING: actual relative diagonal inverse bind")?;
        for i in 0..3{for j in 0..3{
            // Same effective directional transform preserves the constant
            // authored normal/tangent field despite relative translation.
            if !exact(&[first.scale[i],-joint.scale[i]],&[inverse[i][j],candidate[i][j]],b,c)?{
                return Err("E_SCOPE: relative diagonal skin needs one common directional map".into());
            }
        }}
    }
    let inv=inverse.map(|r|[r[0],r[1],r[2]]);
    if orientation_3d([[0.;3],inv[0],inv[1],inv[2]],b,c)?==Ordering::Equal{
        return Err("E_UNIDENTIFIED: common directional skin matrix is singular".into());
    }
    let mut parent=first.parent;
    while let Some(i)=parent{b.charge(64,c)?;parent=rig.joint(i,false,b,c)?.parent;}

    let bind=bind_points(&points,palette,&joints,b,c)?;
    let morph=Morph::read(part,morph_track,b,c)?;
    super::shading::certify(part,quad,morph.targets,morph.default,morph_track,authority,b,c)?;
    let composed=|key,b:&mut Budget|->Result<[Vec3;4]>{
        let weights=control(&bind,&joints,key,b,c)?;
        affine(morph.add(weights,quad,first,key,b,c)?,plane,b,c)
    };
    rank(composed(None,b)?,b,c)?;
    let timeline=match morph_track{
        Some(authored)=>authored,
        None=>{let Some(joint)=joints.values().find_map(|j|j.path.as_ref()) else{return Ok(0);};joint},
    };
    for joint in joints.values(){
        if let Some(path)=&joint.path{
            if path.clock!=timeline.clock||path.mode!=timeline.mode{
                return Err("E_SCOPE: exact shared relative diagonal clock and interpolation are required".into());
            }
        }
    }
    let sample=|key,slot,rate,b:&mut Budget|->Result<[Vec3;4]>{
        composed(Some((key,slot,rate)),b)
    };
    let slot=timeline.value_slot();let mut a=sample(0,slot,false,b)?;let mut spans=0usize;
    for k in 0..timeline.clock.len(){
        rank(a,b,c)?;
        if k+1==timeline.clock.len(){break;}
        let z=sample(k+1,slot,false,b)?;
        if timeline.mode!="STEP"{
            let degree=if timeline.mode=="LINEAR"{1}else{3};
            let mut field=[[[ZERO;3];4];2];let a_edges=edges(a);let z_edges=edges(z);
            for j in 0..2{field[j][0]=a_edges[j];field[j][degree]=z_edges[j];}
            if degree==3{
                let width=timeline.time(k+1)?.sub(timeline.time(k)?).div(Range::exact(3.));
                let outgoing=edges(sample(k,2,true,b)?);let incoming=edges(sample(k+1,0,true,b)?);
                for i in 0..2{for j in 0..3{
                    field[i][1][j]=a_edges[i][j].add(outgoing[i][j].mul(width));
                    field[i][2][j]=z_edges[i][j].sub(incoming[i][j].mul(width));
                }}
            }
            super::super::morph_path::prove_edges(field,degree,b,c)?;
            spans=spans.checked_add(1).ok_or("E_LIMIT: relative diagonal continuous span count")?;
        }
        a=z;
    }
    Ok(spans)
}

#[cfg(test)]
mod fixtures{
    use super::*;
    use super::super::{native,native_relative,reopen_relative};
    use super::super::super::morph_path;
    use serde_json::json;
    #[test]
    fn exact_combined_controls_do_not_alias_distinct_large_integers(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let x=9_007_199_254_740_992u64;
        assert_eq!(finite(&json!(x)).unwrap(),x as f64);
        assert!(finite(&json!(x+1)).is_err());
        assert_eq!(finite(&json!(x+2)).unwrap(),(x+2) as f64);
        assert!(finite(&json!(-9_007_199_254_740_993i64)).is_err());
        let part=json!({"id":"panel","morphTargets":[{"positions":[[0.,0.,0.]]}]});
        let timeline=json!({"times":[0.,1.],"channels":[{"target":{"kind":"component","id":"panel"},
            "path":"weights","interpolation":"LINEAR","samples":[[x],[x+1]]}]});
        assert!(morph_path::native_track(&timeline,&part,&mut b,&c).is_err());
    }
    #[test]
    fn actual_relative_sibling_motion_preserves_plane_or_rejects_corner_and_midspan_failures(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let q=[0,1,2,3];
        let joint=|name:&str,x:f64|json!({"id":name,"parent":null,"translation":[x,0.,0.],
            "scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let inverse=|offset:f64|[[1.,0.,0.,offset],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let flat=|m:[[f64;4];4]|(0..4).flat_map(|j|(0..4).map(move|i|m[i][j])).collect::<Vec<_>>();
        let mut asset=json!({"joints":[joint("left",1.),joint("right",2.)],
            "inverse_bind_matrices":[inverse(-1.),inverse(-2.)],
            "timeline":{"times":[0.,1.],"channels":[{"target":{"kind":"joint","id":"right"},"path":"translation",
                "interpolation":"LINEAR","samples":[[2.,0.,0.],[2.5,0.,0.]]}]}});
        let mut part=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "normals":vec![[0.,0.,1.];4],"joint_indices":[[0],[1],[1],[0]],"weights":[[1.],[1.],[1.],[1.]],
            "jointSets":{"0":[[0,0,0,0],[1,0,0,0],[1,0,0,0],[0,0,0,0]]},
            "weightSets":{"0":vec![[1.,0.,0.,0.];4]}});
        assert!(native(&asset,&part,q,&mut b,&c).is_err());
        assert_eq!(native_relative(&asset,&part,q,None,&Value::Null,&mut b,&c).unwrap(),1);
        let glb=json!({"document":{"nodes":[{},{},{}]},
            "nodes":[{"index":0,"mesh":0,"children":[]},
                {"index":1,"name":"left","children":[],"scale":[1.,1.,1.],"translation":[1.,0.,0.],"rotation":[0.,0.,0.,1.]},
                {"index":2,"name":"right","children":[],"scale":[1.,1.,1.],"translation":[2.,0.,0.],"rotation":[0.,0.,0.,1.]}],
            "skins":[{"joints":[1,2],"inverseBindMatrices":[flat(inverse(-1.)),flat(inverse(-2.))]}],
            "animations":[{"channels":[{"target":{"node":2,"path":"translation"},"times":[0.,1.],"sampleWidth":3,
                "interpolation":"LINEAR","samples":[[2.,0.,0.],[2.5,0.,0.]]}]}]});
        assert_eq!(reopen_relative(&asset,&glb,&part,q,None,&Value::Null,&mut b,&c).unwrap(),1);
        // Same exact partition and same underlying joints, but deformation
        // changes only one corner's affine footprint.
        part["jointSets"]["0"][3]=json!([0,1,0,0]);
        part["weightSets"]["0"][3]=json!([0.5,0.5,0.,0.]);
        assert!(reopen_relative(&asset,&glb,&part,q,None,&Value::Null,&mut b,&c).is_err());
        asset["timeline"]["channels"][0]["interpolation"]=json!("CUBICSPLINE");
        // Both actual poses equal the noncollapsed base. The outgoing/incoming
        // velocity pair drives the right edge exactly onto the left halfway.
        asset["timeline"]["channels"][0]["samples"]=json!([[[0.,0.,0.],[2.,0.,0.],[-4.,0.,0.]],
            [[4.,0.,0.],[2.,0.,0.],[0.,0.,0.]]]);
        assert!(native_relative(&asset,&part,q,None,&Value::Null,&mut b,&c).is_err());

        let mut combined=part.clone();
        combined["id"]=json!("panel");
        combined["morphTargets"]=json!([{"positions":[[0.,0.,0.],[-0.5,0.,0.],[-0.5,0.,0.],[0.,0.,0.]]}]);
        combined["morphWeights"]=json!([0.]);
        combined["jointSets"]["0"][3]=json!([0,0,0,0]);
        combined["weightSets"]["0"][3]=json!([1.,0.,0.,0.]);
        asset["timeline"]["channels"][0]["samples"]=json!([[[0.,0.,0.],[2.,0.,0.],[-1.,0.,0.]],
            [[1.,0.,0.],[2.,0.,0.],[0.,0.,0.]]]);
        asset["timeline"]["channels"].as_array_mut().unwrap().push(json!({
            "target":{"kind":"component","id":"panel"},"path":"weights",
            "interpolation":"CUBICSPLINE","samples":[[[0.],[0.],[4.]],[[-4.],[0.],[0.]]]}));
        let morph=morph_path::native_track(&asset["timeline"],&combined,&mut b,&c).unwrap();
        assert_eq!(native_relative(&asset,&combined,q,morph.as_ref(),&Value::Null,&mut b,&c).unwrap(),1);

        let mut glb=glb;
        glb["animations"][0]["channels"][0]["interpolation"]=json!("CUBICSPLINE");
        glb["animations"][0]["channels"][0]["samples"]=json!([[0.,0.,0.],[2.,0.,0.],[-1.,0.,0.],
            [1.,0.,0.],[2.,0.,0.],[0.,0.,0.]]);
        glb["animations"][0]["channels"].as_array_mut().unwrap().push(json!({
            "target":{"node":0,"path":"weights"},"times":[0.,1.],"sampleWidth":1,
            "interpolation":"CUBICSPLINE","samples":[[0.],[0.],[4.],[-4.],[0.],[0.]]}));
        let actual=morph_path::reopened_track(&glb,0,&combined,morph.as_ref(),&mut b,&c).unwrap();
        assert_eq!(reopen_relative(&asset,&glb,&combined,q,actual.as_ref(),&Value::Null,&mut b,&c).unwrap(),1);

        let mut shaded=combined.clone();
        shaded["tangents"]=json!(vec![[1.,0.,0.,1.];4]);
        // An actual time-varying normal and tangent magnitude, with a
        // spatially uniform orthogonal frame on both triangulations.
        shaded["morphTargets"][0]["normals"]=json!(vec![[0.,0.5,0.];4]);
        shaded["morphTargets"][0]["tangents"]=json!(vec![[0.25,0.,0.];4]);
        assert_eq!(native_relative(&asset,&shaded,q,morph.as_ref(),&Value::Null,&mut b,&c).unwrap(),1);
        assert_eq!(reopen_relative(&asset,&glb,&shaded,q,actual.as_ref(),&Value::Null,&mut b,&c).unwrap(),1);
        let mut split=glb.clone();
        let other=split["animations"][0]["channels"].as_array_mut().unwrap().pop().unwrap();
        split["animations"].as_array_mut().unwrap().push(json!({"channels":[other]}));
        assert!(reopen_relative(&asset,&split,&shaded,q,actual.as_ref(),&Value::Null,&mut b,&c).is_err());
        shaded["morphTargets"][0]["normals"][3][1]=json!(0.75);
        assert!(reopen_relative(&asset,&glb,&shaded,q,actual.as_ref(),&Value::Null,&mut b,&c).is_err());
        // Valid endpoint normals, but the original cubic weight law is 1
        // halfway through, annihilating the actual base normal then.
        shaded["morphTargets"][0]["normals"]=json!(vec![[0.,0.,-1.];4]);
        assert!(native_relative(&asset,&shaded,q,morph.as_ref(),&Value::Null,&mut b,&c).is_err());
        assert!(reopen_relative(&asset,&glb,&shaded,q,actual.as_ref(),&Value::Null,&mut b,&c).is_err());
        let signed=json!({"poses":[{"id":"cancel","weights":[1.]}]});
        assert!(native_relative(&asset,&shaded,q,None,&signed,&mut b,&c).is_err());

        // Midspan: the morph alone leaves half width, and the relative joint
        // motion alone also leaves half. Their actual composition collapses.
        asset["timeline"]["channels"][0]["samples"][0][2][0]=json!(-2.);
        asset["timeline"]["channels"][0]["samples"][1][0][0]=json!(2.);
        glb["animations"][0]["channels"][0]["samples"][2][0]=json!(-2.);
        glb["animations"][0]["channels"][0]["samples"][3][0]=json!(2.);
        let morph=morph_path::native_track(&asset["timeline"],&combined,&mut b,&c).unwrap();
        let actual=morph_path::reopened_track(&glb,0,&combined,morph.as_ref(),&mut b,&c).unwrap();
        assert_eq!(morph_path::certify(&combined,q,morph.as_ref(),&mut b,&c).unwrap().0,1);
        assert_eq!(native_relative(&asset,&combined,q,None,&Value::Null,&mut b,&c).unwrap(),1);
        assert!(native_relative(&asset,&combined,q,morph.as_ref(),&Value::Null,&mut b,&c).is_err());
        assert!(reopen_relative(&asset,&glb,&combined,q,actual.as_ref(),&Value::Null,&mut b,&c).is_err());
    }
}
