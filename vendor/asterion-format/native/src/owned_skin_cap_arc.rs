//! Independently reconstruct eccentric skinned orbits of changing leaf
//! joints from an otherwise fixed decoded affine hierarchy. Each owned
//! local rotation follows its shortest arc. The skin blends actual
//! independent harmonics, not an averaged or prematurely linearized pose.
use super::{add,array,cap_path,count,cross,dot,math,norm,number,scale,sub,vector,Point,Policy};
use crate::{owned_inference::Budget,owned_mechanics::interval::{Range,sine_cosine},Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

const MAX_LEAVES:usize=8;
#[derive(Clone,Copy)]
struct Mode{cosine:Point,sine:Point}
const ZERO_MODE:Mode=Mode{cosine:[0.;3],sine:[0.;3]};
#[derive(Clone,Copy)]
struct Arc{offset:Point,translation:Point,modes:[Mode;MAX_LEAVES]}
struct Leaf{index:usize,angle:f64,axis:Point,translation:Point,rotation:math::M3,scale:Point,inverse:math::M4}
fn rotate_fixed(matrix:math::M3,point:Point)->Point{math::transform(matrix,point)}
fn upper(matrix:math::M4)->math::M3{std::array::from_fn(|i|std::array::from_fn(|k|matrix[i][k]))}
fn coordinate(arc:Arc,k:usize,angles:&[f64])->Value{
    let mut terms=vec![json!(arc.offset[k])];
    if arc.translation[k]!=0.{terms.push(json!({"op":"mul","args":[arc.translation[k],{"op":"time"}]}));}
    for (mode,&angle) in arc.modes.iter().zip(angles){
        for (value,operation) in [(mode.cosine[k],"cos"),(mode.sine[k],"sin")]{
            if value!=0.{
                terms.push(json!({"op":"mul","args":[value,{"op":operation,"args":[{"op":"mul","args":[angle,{"op":"time"}]}]}]}));
            }
        }
    }
    if terms.len()==1{return terms.pop().unwrap_or(Value::Null);}
    json!({"op":"add","args":terms})
}
fn edge(a:Arc,z:Arc,angles:&[f64],lo:f64,hi:f64,b:&mut Budget,c:&AtomicBool)->Result<cap_path::Vec3>{
    use cap_path::{exact,sub};
    let u=Range::interval(lo,hi);
    let d0=sub(exact(z.offset),exact(a.offset));
    let dt=sub(exact(z.translation),exact(a.translation));
    let mut out=std::array::from_fn(|k|d0[k].add(dt[k].mul(u)));
    for ((a,z),&angle) in a.modes.into_iter().zip(z.modes).zip(angles){
        if a.cosine==z.cosine&&a.sine==z.sine{continue;}
        let radians=u.mul(Range::exact(angle));
        let sin=sine_cosine(radians,false,b,c)?;let cos=sine_cosine(radians,true,b,c)?;
        let dc=sub(exact(z.cosine),exact(a.cosine));let ds=sub(exact(z.sine),exact(a.sine));
        for k in 0..3{out[k]=out[k].add(dc[k].mul(cos)).add(ds[k].mul(sin));}
    }
    Ok(out)
}

pub(super) fn observe(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],base_faces:&[[Point;3]],caps:&[usize],limits:&Value,p:&Policy,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let joints=array(&rig["joints"])?;
    if first_joints.len()!=joints.len()||last_joints.len()!=joints.len()||rest.len()!=first.len()||first.len()!=last.len()||
        indices.len()!=rest.len()||weights.len()!=rest.len(){
        return Err("E_BINDING: actual local arc skin and pose extent".into());
    }
    let mut changing=Vec::new();
    for (i,(a,z)) in first_joints.iter().zip(last_joints).enumerate(){
        b.charge(40,c)?;
        if a["scale"]!=z["scale"]{return Ok(None);}
        if a["rotation"]!=z["rotation"]||a["translation"]!=z["translation"]{
            if changing.len()==MAX_LEAVES||joints.iter().any(|v|v["parent"].as_u64()==Some(i as u64)){
                return Ok(None);
            }
            changing.push(i);
        }
    }
    if changing.is_empty(){return Ok(None);}
    let joints_at_a=math::worlds(joints,first_joints,p,b,c)?;
    let mut leaves=Vec::new();
    for at in changing{
        b.charge(192,c)?;b.reserve(1024)?;
        let a=&first_joints[at];let z=&last_joints[at];
        let q0=math::quaternion(&a["rotation"],p.quaternion_tolerance)?;
        let mut q1=math::quaternion(&z["rotation"],p.quaternion_tolerance)?;
        if math::qdot(q0,q1)<0.{q1=q1.map(|v|-v);}
        let d=math::qmul(math::conjugate(q0),q1);
        let imag=[d[0],d[1],d[2]];let sine=norm(imag);
        let (axis,angle)=if q0==q1{([1.,0.,0.],0.)}else{
            if sine<1e-8{return Ok(None);}
            (scale(imag,1./sine),2.*libm::atan2(sine,d[3].max(0.)))
        };
        if !angle.is_finite()||angle<0.||angle>std::f64::consts::PI{return Ok(None);}
        let parent=if joints[at]["parent"].is_null(){math::identity3()}else{
            let slot=count(&joints[at]["parent"])?;
            upper(*joints_at_a.get(slot).ok_or("E_BINDING: actual analytic leaf parent")?)
        };
        leaves.push(Leaf{index:at,angle,axis,translation:rotate_fixed(parent,sub(vector::<3>(&z["translation"])?,vector::<3>(&a["translation"])?)),
            rotation:math::m3(parent,math::rotation(q0)),scale:vector::<3>(&a["scale"])?,
            inverse:math::read_matrix(&rig["inverse_bind_matrices"][at],p)?});
    }
    let angles=leaves.iter().map(|leaf|leaf.angle).collect::<Vec<_>>();
    let per_vertex=u64::try_from(leaves.len())?.checked_mul(4096).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: articulated harmonic storage per point")?;
    let memory=u64::try_from(rest.len())?.checked_mul(per_vertex)
        .and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(1024)?))
        .ok_or("E_LIMIT: analytic decoded cap workset")?;
    b.reserve(memory)?;
    let mut arcs=Vec::new();arcs.try_reserve_exact(rest.len())?;
    for (id,point) in rest.iter().enumerate(){
        b.charge(192,c)?;
        let mut incidence=[0.;MAX_LEAVES];
        for (joint,w) in array(&indices[id])?.iter().zip(array(&weights[id])?){
            b.charge(16,c)?;
            if let Ok(found)=leaves.binary_search_by_key(&count(joint)?,|leaf|leaf.index){incidence[found]+=number(w)?;}
        }
        let mut coefficients=Arc{offset:first[id],translation:[0.;3],modes:[ZERO_MODE;MAX_LEAVES]};
        for (i,leaf) in leaves.iter().enumerate(){
            let weight=incidence[i];if weight==0.{continue;}
            b.charge(96,c)?;
            coefficients.translation=add(coefficients.translation,scale(leaf.translation,weight));
            if leaf.angle==0.{continue;}
            let body=math::affine(leaf.inverse,*point);
            let local=std::array::from_fn(|k|body[k]*leaf.scale[k]);
            let perpendicular=sub(local,scale(leaf.axis,dot(leaf.axis,local)));
            let cosine=scale(rotate_fixed(leaf.rotation,perpendicular),weight);
            let sine=scale(rotate_fixed(leaf.rotation,cross(leaf.axis,local)),weight);
            coefficients.offset=sub(coefficients.offset,cosine);
            coefficients.modes[i]=Mode{cosine,sine};
        }
        let mut endpoint=add(coefficients.offset,coefficients.translation);
        for (&angle,mode) in angles.iter().zip(&coefficients.modes){
            endpoint=add(endpoint,add(scale(mode.cosine,libm::cos(angle)),scale(mode.sine,libm::sin(angle))));
        }
        for k in 0..3{
            let reach=coefficients.modes.iter().fold(0f64,|v,q|v.max(q.cosine[k].abs()).max(q.sine[k].abs()));
            let scale=1.+first[id][k].abs().max(last[id][k].abs()).max(reach);
            if !endpoint[k].is_finite()||(endpoint[k]-last[id][k]).abs()>512.*f64::EPSILON*scale{
                return Err("E_UNIDENTIFIED: analytic cap motion does not reproduce the actual independent decoded endpoint".into());
            }
        }
        arcs.push(coefficients);
    }
    let admission=cap_path::proof_limits(limits,p)?;
    let [_,pair_cells,depth,pairs]=admission;
    let (cells,leaf_count)=cap_path::observe_curve(base_faces,faces,caps,p,admission,|a,z,lo,hi,b|{
        edge(arcs[a],arcs[z],&angles,lo,hi,b,c)
    },b,c)?;
    let vertices=arcs.iter().copied().enumerate().map(|(i,arc)|json!({"id":i,
        "source":{"component":"decoded-cap-arc-shell","vertex":i},"position":(0..3).map(|k|coordinate(arc,k,&angles)).collect::<Vec<_>>()})).collect::<Vec<_>>();
    let triangles=faces.iter().enumerate().map(|(i,v)|json!({"id":i,
        "source":{"component":"decoded-cap-arc-shell","triangle":i},"vertices":v,"thickness":0.})).collect::<Vec<_>>();
    let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
        "vertices":vertices,"triangles":triangles,
        "surfacePhysics":{"decoded-cap-arc-shell":{"id":"decoded-cap-arc-shell","domain":"surface","thickness":0.}}});
    let sweep=crate::owned_mechanics::verify_reopened_analytic_shell(&geometry,pairs,pair_cells,depth,b,c)?;
    if sweep["state"]!="proved"||sweep["coverageComplete"]!=true{
        return Err("E_UNIDENTIFIED: analytic relative leaf rotation has unresolved swept decoded cap shell geometry".into());
    }
    Ok(Some(json!({"state":"independently-checked-decoded-local-arc-cap","changingJoints":leaves.iter().map(|leaf|&joints[leaf.index]["id"]).collect::<Vec<_>>(),"angularExtentsRadians":angles,
        "directedGeometryCells":cells,"coveredCapCells":leaf_count,"sweptShellCoverage":sweep,
        "nativeLaw":"independent-local-leaf-shortest-arcs-fixed-scales-and-linear-local-translations",
        "independentDecodedEndpointsReproduced":true})))
}

#[cfg(test)]
mod future_source_fixtures{
    use super::*;
    #[test]
    fn independently_encloses_an_eccentric_arc_not_the_endpoint_chord(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let anchor=Arc{offset:[0.;3],translation:[0.;3],modes:[ZERO_MODE;MAX_LEAVES]};
        let mut rim=anchor;
        rim.modes[0]=Mode{cosine:[1.,0.,0.],sine:[0.,1.,0.]};
        let actual=edge(anchor,rim,&[std::f64::consts::FRAC_PI_2],0.5,0.5,&mut b,&c).unwrap();
        let root=std::f64::consts::FRAC_1_SQRT_2;
        assert!(actual[0].low<=root&&actual[0].high>=root&&actual[0].low>0.6);
        assert!(actual[1].low<=root&&actual[1].high>=root&&actual[1].low>0.6);
    }
    #[test]
    fn preserves_separate_frequencies_and_their_actual_weighted_combination(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let anchor=Arc{offset:[0.;3],translation:[0.;3],modes:[ZERO_MODE;MAX_LEAVES]};
        let mut rim=anchor;
        rim.modes[0]=Mode{cosine:[0.5,0.,0.],sine:[0.,0.5,0.]};
        rim.modes[1]=Mode{cosine:[0.5,0.,0.],sine:[0.,0.5,0.]};
        let actual=edge(anchor,rim,&[std::f64::consts::FRAC_PI_2,std::f64::consts::PI],0.5,0.5,&mut b,&c).unwrap();
        let r=0.5*std::f64::consts::FRAC_1_SQRT_2;
        assert!(actual[0].low<=r&&actual[0].high>=r);
        assert!(actual[1].low<=r+0.5&&actual[1].high>=r+0.5);
    }

}
