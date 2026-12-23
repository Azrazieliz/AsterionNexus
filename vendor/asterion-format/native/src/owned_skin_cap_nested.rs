//! Compose the actual decoded hierarchy as a bounded sparse trigonometric
//! polynomial. The representation retains independent authored phases
//! through changing ancestors and preserves the decoded skin weights.
use super::{add,array,cap_path,count,math,norm,number,scale,sub,vector,Point,Policy};
use crate::{owned_inference::Budget,owned_mechanics::interval::{Range,sine_cosine},Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

const MAX_PHASES:usize=6;
const MAX_TERMS:usize=96;
#[derive(Clone,Copy,Default,Eq,Ord,PartialEq,PartialOrd)]
struct Basis{cos:u8,sin:u8,power:u8}
type MatrixLaw=BTreeMap<Basis,math::M4>;
type PointLaw=BTreeMap<Basis,Point>;
fn matrix_term(bank:&mut MatrixLaw,basis:Basis,matrix:math::M4,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(32,c)?;
    if matrix.iter().flatten().all(|&v|v==0.){return Ok(());}
    if matrix.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite decoded articulated motion coefficient".into());}
    if let Some(previous)=bank.get_mut(&basis){
        for i in 0..4{for j in 0..4{previous[i][j]+=matrix[i][j];}}
        if previous.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite composed decoded rig motion".into());}
    }else{
        if bank.len()==MAX_TERMS{return Err("E_LIMIT: actual nested articulated cap matrix polynomial terms".into());}
        b.reserve(512)?;bank.insert(basis,matrix);
    }
    Ok(())
}
fn compose(parent:&MatrixLaw,local:&MatrixLaw,b:&mut Budget,c:&AtomicBool)->Result<MatrixLaw>{
    let mut result=BTreeMap::new();
    for (p,a) in parent{for (q,z) in local{
        b.charge(256,c)?;
        let matrix=math::m4(*a,*z);
        if matrix.iter().flatten().all(|&v|v==0.){continue;}
        if (p.cos|p.sin)&(q.cos|q.sin)!=0{
            return Err("E_INVARIANT: decoded hierarchy tried to reuse an independent rotation".into());
        }
        let power=p.power.checked_add(q.power).filter(|n|*n<=8).ok_or("E_LIMIT: admitted nested joint scale polynomial degree")?;
        matrix_term(&mut result,Basis{cos:p.cos|q.cos,sin:p.sin|q.sin,power},matrix,b,c)?;
    }}
    Ok(result)
}
fn put_linear(output:&mut math::M4,matrix:math::M3,entry:Point){
    for i in 0..3{for j in 0..3{output[i][j]=matrix[i][j]*entry[j];}}
}
fn local_law(a:&Value,z:&Value,angles:&mut Vec<f64>,allow_scale:bool,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<MatrixLaw>>{
    if a["scale"]!=z["scale"]&&!allow_scale{return Ok(None);}
    let m=math::trs(a,p)?;
    math::trs(z,p)?;
    let a_scale=vector::<3>(&a["scale"])?;let z_scale=vector::<3>(&z["scale"])?;
    let scale_delta=sub(z_scale,a_scale);
    let va=vector::<3>(&a["translation"])?;let vz=vector::<3>(&z["translation"])?;
    let mut map=BTreeMap::new();
    if va!=vz{
        let mut delta=[[0.;4];4];
        for i in 0..3{delta[i][3]=vz[i]-va[i];}
        matrix_term(&mut map,Basis{power:1,..Basis::default()},delta,b,c)?;
    }
    let q0=math::quaternion(&a["rotation"],p.quaternion_tolerance)?;
    let mut q1=math::quaternion(&z["rotation"],p.quaternion_tolerance)?;
    if math::qdot(q0,q1)<0.{q1=q1.map(|v|-v);}
    if q0==q1{
        matrix_term(&mut map,Basis::default(),m,b,c)?;
        let mut slope=[[0.;4];4];put_linear(&mut slope,math::rotation(q0),scale_delta);
        matrix_term(&mut map,Basis{power:1,..Basis::default()},slope,b,c)?;
        return Ok(Some(map));
    }
    let delta=math::qmul(math::conjugate(q0),q1);
    let imag=[delta[0],delta[1],delta[2]];let length=norm(imag);
    if angles.len()==MAX_PHASES||length<1e-8{return Ok(None);}
    let theta=2.*libm::atan2(length,delta[3].max(0.));
    if !theta.is_finite()||!(0. ..=std::f64::consts::PI).contains(&theta){return Ok(None);}
    let bit=1u8<<angles.len();angles.push(theta);
    let axis=scale(imag,1./length);
    let projection=std::array::from_fn::<_,3,_>(|i|std::array::from_fn(|j|axis[i]*axis[j]));
    let perpendicular=std::array::from_fn::<_,3,_>(|i|std::array::from_fn(|j|(if i==j{1.}else{0.})-projection[i][j]));
    let [x,y,z]=axis;
    let skew=[[0.,-z,y],[z,0.,-x],[-y,x,0.]];
    let q=math::rotation(q0);
    for (shape,basis,constant) in [(projection,Basis::default(),m),
        (perpendicular,Basis{cos:bit,..Basis::default()},[[0.;4];4]),
        (skew,Basis{sin:bit,..Basis::default()},[[0.;4];4])]{
        let map_rotation=math::m3(q,shape);
        let mut constant=constant;let mut slope=[[0.;4];4];
        put_linear(&mut constant,map_rotation,a_scale);put_linear(&mut slope,map_rotation,scale_delta);
        matrix_term(&mut map,basis,constant,b,c)?;
        matrix_term(&mut map,Basis{power:1,..basis},slope,b,c)?;
    }
    Ok(Some(map))
}
fn evaluate_basis(key:Basis,clock:Range,angles:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut result=Range::exact(1.);
    for _ in 0..key.power{result=result.mul(clock);}
    for (i,&theta) in angles.iter().enumerate(){
        let bit=1u8<<i;
        if (key.cos|key.sin)&bit==0{continue;}
        result=result.mul(sine_cosine(clock.mul(Range::exact(theta)),key.cos&bit!=0,b,c)?);
    }
    Ok(result)
}
fn add_point(law:&mut PointLaw,key:Basis,v:Point,b:&mut Budget)->Result<()>{
    if v==[0.;3]{return Ok(());}
    if let Some(prior)=law.get_mut(&key){*prior=add(*prior,v);}
    else{
        if law.len()==MAX_TERMS{return Err("E_LIMIT: actual decoded vertex motion polynomial terms".into());}
        b.reserve(128)?;law.insert(key,v);
    }
    Ok(())
}
fn sum_endpoint(law:&PointLaw,at_end:bool,angles:&[f64])->Point{
    let mut point=[0.;3];
    for (key,value) in law{
        if !at_end&&(key.sin!=0||key.power!=0){continue;}
        let mut factor=1.;
        if at_end{
            for (i,&theta) in angles.iter().enumerate(){
                if key.cos&(1<<i)!=0{factor*=libm::cos(theta);}
                if key.sin&(1<<i)!=0{factor*=libm::sin(theta);}
            }
        }
        point=add(point,scale(*value,factor));
    }
    point
}
fn expression(law:&PointLaw,k:usize,angles:&[f64])->Value{
    let mut total=Vec::new();
    for (key,v) in law{
        if v[k]==0.{continue;}
        let mut factors=vec![json!(v[k])];
        for _ in 0..key.power{factors.push(json!({"op":"time"}));}
        for (i,&theta) in angles.iter().enumerate(){
            let bit=1u8<<i;
            if (key.cos|key.sin)&bit==0{continue;}
            factors.push(json!({"op":if key.cos&bit!=0{"cos"}else{"sin"},"args":[{"op":"mul","args":[theta,{"op":"time"}]}]}));
        }
        if factors.len()==1{total.push(factors.remove(0));}else{total.push(json!({"op":"mul","args":factors}));}
    }
    match total.len(){0=>json!(0.),1=>total.remove(0),_=>json!({"op":"add","args":total})}
}
pub(super) fn observe(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],base:&[[Point;3]],caps:&[usize],limits:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let joints=array(&rig["joints"])?;
    let inverse=array(&rig["inverse_bind_matrices"])?;
    if first_joints.len()!=joints.len()||last_joints.len()!=joints.len()||inverse.len()!=joints.len()||
        [first.len(),last.len(),indices.len(),weights.len()].into_iter().any(|n|n!=rest.len()){
        return Err("E_BINDING: actual decoded nested rig and posed counterpart incidence".into());
    }
    let allow_scale=limits["schema"]=="asterion.native-decoded-cap-relative-trs-path-proof/1";
    let mut angles=Vec::new();let mut worlds=Vec::new();let mut systems=Vec::new();
    b.reserve(u64::try_from(joints.len())?.checked_mul(768).ok_or("E_LIMIT: decoded nested cap rig work")?)?;
    for (i,joint) in joints.iter().enumerate(){
        let Some(local)=local_law(&first_joints[i],&last_joints[i],&mut angles,allow_scale,p,b,c)?else{return Ok(None)};
        let world=if joint["parent"].is_null(){local}else{
            let parent=count(&joint["parent"])?;
            compose(worlds.get(parent).ok_or("E_BINDING: actual ordered nested cap parent")?,&local,b,c)?
        };
        let inverse=math::read_matrix(&inverse[i],p)?;
        let mut skin=BTreeMap::new();
        for (&basis,&matrix) in &world{
            b.charge(192,c)?;
            matrix_term(&mut skin,basis,math::m4(matrix,inverse),b,c)?;
        }
        worlds.push(world);systems.push(skin);
    }
    if angles.is_empty()&&!allow_scale{return Ok(None);}
    let mut paths=Vec::new();paths.try_reserve_exact(rest.len())?;
    let mut geometry_vertices=Vec::new();geometry_vertices.try_reserve_exact(rest.len())?;
    for (index,point) in rest.iter().copied().enumerate(){
        b.charge(96,c)?;b.reserve(512)?;
        let mut law=BTreeMap::new();
        for (name,weight) in array(&indices[index])?.iter().zip(array(&weights[index])?){
            let joint=count(name)?;let w=number(weight)?;
            let actual=systems.get(joint).ok_or("E_BINDING: decoded nested native skin joint")?;
            for (&key,&matrix) in actual{
                b.charge(96,c)?;
                add_point(&mut law,key,scale(math::affine(matrix,point),w),b)?;
            }
        }
        let a=sum_endpoint(&law,false,&angles);let z=sum_endpoint(&law,true,&angles);
        for (actual,expected) in [(a,first[index]),(z,last[index])]{
            let size=1.+law.values().map(|v|norm(*v)).sum::<f64>();
            if !size.is_finite()||norm(sub(actual,expected))>512.*f64::EPSILON*size{
                return Err("E_UNIDENTIFIED: nested analytic cap law differs from the actual reopened posed endpoint".into());
            }
        }
        b.reserve(u64::try_from(law.len())?.checked_mul(4608).ok_or("E_LIMIT: actual analytic coordinate source materialization")?)?;
        let position=(0..3).map(|k|expression(&law,k,&angles)).collect::<Vec<_>>();
        geometry_vertices.push(json!({"id":index,"source":{"component":"decoded-nested-cap-shell","vertex":index},"position":position}));
        paths.push(law);
    }
    let admission=cap_path::proof_limits(limits,p)?;
    let [_,pair_cells,depth,pairs]=admission;
    let (checks,covered)=cap_path::observe_curve(base,faces,caps,p,admission,|a,z,lo,hi,b|{
        let a=&paths[a];let z=&paths[z];
        let mut result=[Range::exact(0.);3];
        let clock=Range::interval(lo,hi);
        let none=[0.;3];
        for (key,value) in a{
            let across=z.get(key).unwrap_or(&none);
            if value==across{continue;}
            let weight=evaluate_basis(*key,clock,&angles,b,c)?;
            for k in 0..3{result[k]=result[k].add(Range::exact(across[k]).sub(Range::exact(value[k])).mul(weight));}
        }
        for (key,value) in z.iter().filter(|(key,_)|!a.contains_key(*key)){
            let weight=evaluate_basis(*key,clock,&angles,b,c)?;
            for k in 0..3{result[k]=result[k].add(Range::exact(value[k]).mul(weight));}
        }
        Ok(result)
    },b,c)?;
    b.reserve(u64::try_from(faces.len())?.checked_mul(1024).ok_or("E_LIMIT: complete nested swept shell face incidence")?)?;
    let triangles=faces.iter().enumerate().map(|(i,v)|json!({"id":i,
        "source":{"component":"decoded-nested-cap-shell","triangle":i},"vertices":v,"thickness":0.})).collect::<Vec<_>>();
    let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
        "vertices":geometry_vertices,"triangles":triangles,
        "surfacePhysics":{"decoded-nested-cap-shell":{"id":"decoded-nested-cap-shell","domain":"surface","thickness":0.}}});
    let sweep=crate::owned_mechanics::verify_reopened_analytic_shell(&geometry,pairs,pair_cells,depth,b,c)?;
    if sweep["state"]!="proved"||sweep["coverageComplete"]!=true{return Err("E_UNIDENTIFIED: nested articulated cap sweep was not completely proved".into());}
    Ok(Some(json!({"state":"independently-checked-decoded-nested-rig-cap","actualAuthoredJointArcCount":angles.len(),
        "nativeLaw":if allow_scale{"nested-shortest-arc-local-quaternions-linear-positive-local-scales-and-linear-local-translations"}
            else{"nested-shortest-arc-local-quaternions-fixed-local-scales-and-linear-local-translations"},
        "directedGeometryCells":checks,"coveredCapCells":covered,"sweptShellCoverage":sweep,
        "independentDecodedEndpointsReproduced":true})))
}

#[cfg(test)]
mod future_nested_pose_fixtures{
    use super::*;
    #[test]
    fn changing_parent_and_child_produce_the_actual_composite_mid_pose(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let p=Policy{vertices:32,faces:64,joints:4,influences:4,components:1,poses:4,iterations:4,pairs:1024,polar_iterations:8,
            minimum_edge:1e-6,minimum_area:1e-8,minimum_scale:1e-3,maximum_scale:100.,
            weight_tolerance:1e-8,quaternion_tolerance:1e-8,matrix_tolerance:1e-8,
            inverse_tolerance:1e-8,polar_tolerance:1e-8,solver_tolerance:1e-8,
            minimum_edge_ratio:0.1,maximum_edge_ratio:10.,minimum_area_ratio:0.1,maximum_area_ratio:10.,maximum_skin_difference:0.01};
        let a=json!({"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let z=json!({"translation":[0.,0.,0.],"rotation":[0.,0.,1.,0.],"scale":[1.,1.,1.]});
        let mut child_a=a.clone();let mut child_z=z.clone();
        child_a["translation"][0]=json!(1.);child_z["translation"][0]=json!(1.);
        let mut angles=Vec::new();
        let parent=local_law(&a,&z,&mut angles,false,&p,&mut b,&c).unwrap().unwrap();
        let child=local_law(&child_a,&child_z,&mut angles,false,&p,&mut b,&c).unwrap().unwrap();
        let composed=compose(&parent,&child,&mut b,&c).unwrap();
        let mut point=BTreeMap::new();
        for (&basis,&matrix) in &composed{
            add_point(&mut point,basis,math::affine(matrix,[1.,0.,0.]),&mut b).unwrap();
        }
        assert_eq!(sum_endpoint(&point,false,&angles),[2.,0.,0.]);
        let mut position=[Range::exact(0.);3];
        for (key,coefficients) in &point{
            let w=evaluate_basis(*key,Range::exact(0.5),&angles,&mut b,&c).unwrap();
            for k in 0..3{position[k]=position[k].add(Range::exact(coefficients[k]).mul(w));}
        }
        for (bound,want) in position.into_iter().zip([-1.,1.,0.]){
            assert!(bound.low<=want&&bound.high>=want);
        }
        let mut a_scaled=a.clone();
        a_scaled["scale"][0]=json!(2.);
        let mut child_scaled=a.clone();
        child_scaled["scale"][0]=json!(3.);
        let mut no_angles=Vec::new();
        let parent=local_law(&a,&a_scaled,&mut no_angles,true,&p,&mut b,&c).unwrap().unwrap();
        let child=local_law(&a,&child_scaled,&mut no_angles,true,&p,&mut b,&c).unwrap().unwrap();
        let nested=compose(&parent,&child,&mut b,&c).unwrap();
        let mut position=Range::exact(0.);
        for (key,matrix) in nested{
            let w=evaluate_basis(key,Range::exact(0.5),&[],&mut b,&c).unwrap();
            position=position.add(Range::exact(matrix[0][0]).mul(w));
        }
        assert!(position.low<=3.&&position.high>=3.&&position.high<3.5);
    }
}
