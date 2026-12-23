//! Independent directed reconstruction of the actual decoded hierarchical
//! TRS law. Bound the original local controls rather than blessing a
//! rounded sparse polynomial solely because its end poses agree.
use super::{array,cap_path,cap_corrective,count,math,number,vector,Point,Policy};
use crate::{owned_inference::Budget,owned_mechanics::interval::{atan2_range,sine_cosine,sqrt_range,Range},Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

type V3=[Range;3];
type Q=[Range;4];
type M=[[Range;4];4];
const ZERO:Range=Range{low:0.,high:0.,defined:true};
const ONE:Range=Range{low:1.,high:1.,defined:true};
fn sum<const N:usize>(a:[Range;N],z:[Range;N])->Range{
    a.into_iter().zip(z).fold(ZERO,|v,(a,z)|v.add(a.mul(z)))
}
fn norm<const N:usize>(v:[Range;N],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    sqrt_range(v.into_iter().fold(ZERO,|a,z|a.add(z.square())),b,c)
}
fn cross(a:V3,z:V3)->V3{
    std::array::from_fn(|i|{let j=(i+1)%3;let k=(i+2)%3;a[j].mul(z[k]).sub(a[k].mul(z[j]))})
}
fn qmul(a:Q,z:Q)->Q{
    let av=[a[0],a[1],a[2]];let zv=[z[0],z[1],z[2]];let cross=cross(av,zv);
    std::array::from_fn(|i|if i==3{a[3].mul(z[3]).sub(sum(av,zv))}
        else{a[3].mul(z[i]).add(a[i].mul(z[3])).add(cross[i])})
}
fn m4(a:M,z:M)->M{
    std::array::from_fn(|i|std::array::from_fn(|j|sum(a[i],z.map(|row|row[j]))))
}
fn lerp(a:f64,z:f64,u:Range)->Range{
    Range::exact(a).add(Range::exact(z).sub(Range::exact(a)).mul(u))
}
/// Directed rotation law shared by the independent path and acquired drivers.
pub(crate) struct RotationArc{q0:Q,q1:Q,axis:Option<(V3,Range)>}
impl RotationArc{
    pub(crate) fn read(first:&Value,last:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.charge(1024,c)?;
        let raw0=vector::<4>(&first["rotation"])?;
        let mut raw1=vector::<4>(&last["rotation"])?;
        let sign=crate::native_geometry::exact_affine_enclosure(&raw0,&raw1,0.,b,c)?;
        if sign[0]<0.&&sign[1]>=0.{return Err("E_UNIDENTIFIED: unresolved exact decoded shortest-arc sign".into());}
        if sign[1]<0.{raw1=raw1.map(|x|-x);}
        let normalize=|q:[f64;4],b:&mut Budget|->Result<Q>{
            let parts=q.map(Range::exact);
            let length=norm(parts,b,c)?;
            if !length.defined||length.low<=0.{return Err("E_UNIDENTIFIED: directed decoded quaternion normalization".into());}
            Ok(parts.map(|value|value.div(length)))
        };
        let q0=normalize(raw0,b)?;
        let same_rotation=if raw0==raw1{true}else{
            let pivot=(0..4).find(|&k|raw0[k]!=0.).ok_or("E_BINDING: nonzero decoded source quaternion representative")?;
            let mut same=raw1[pivot]!=0.;
            for k in 0..4{
                let cross=crate::native_geometry::exact_affine_enclosure(
                    &[raw0[pivot],-raw1[pivot]],&[raw1[k],raw0[k]],0.,b,c)?;
                same&=cross==[0.;2];
            }
            same
        };
        let q1=if same_rotation{q0}else{normalize(raw1,b)?};
        let axis=if same_rotation{None}else{
            let d=qmul([q0[0].neg(),q0[1].neg(),q0[2].neg(),q0[3]],q1);
            let imaginary=[d[0],d[1],d[2]];
            let length=norm(imaginary,b,c)?;
            let cosine=if sign==[0.;2]{ZERO}else{Range::interval(d[3].low.max(0.),d[3].high)};
            let angle=atan2_range(length,cosine,b,c)?;
            if !length.defined||length.low<=0.||!angle.defined||angle.low<0.{
                return Err("E_UNIDENTIFIED: directed distinct shortest-arc quaternion axis".into());
            }
            Some((imaginary.map(|value|value.div(length)),angle))
        };
        Ok(Self{q0,q1,axis})
    }
    pub(crate) fn matrix(&self,u:Range,b:&mut Budget,c:&AtomicBool)->Result<[[Range;3];3]>{
        b.charge(192,c)?;
        let [x,y,z,w]=if u.high==0.{self.q0}else if u.low==1.{self.q1}else if let Some((axis,phase))=self.axis{
            let half=phase.mul(u);
            let sine=sine_cosine(half,false,b,c)?;let cosine=sine_cosine(half,true,b,c)?;
            qmul(self.q0,[axis[0].mul(sine),axis[1].mul(sine),axis[2].mul(sine),cosine])
        }else{self.q0};
        let twice=Range::exact(2.);
        let diag=|a:Range,z:Range|ONE.sub(twice.mul(a.square().add(z.square())));
        let term=|a:Range,z:Range|twice.mul(a.add(z));
        Ok([
            [diag(y,z),term(x.mul(y),z.mul(w).neg()),term(x.mul(z),y.mul(w))],
            [term(x.mul(y),z.mul(w)),diag(x,z),term(y.mul(z),x.mul(w).neg())],
            [term(x.mul(z),y.mul(w).neg()),term(y.mul(z),x.mul(w)),diag(x,y)]
        ])
    }
    /// Value and first two derivatives on the original normalized slerp
    /// parameter. For R(u)=R(0) exp(uK), R'=RK and R''=RK²; the signed
    /// entry intervals derive from the bounded quaternion axis and angle.
    pub(super) fn coordinate_jet(&self,row:usize,column:usize,u:Range,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
        let r=self.matrix(u,b,c)?;
        let value=r.get(row).and_then(|v|v.get(column)).copied().ok_or("E_BINDING: directed rotation entry")?;
        let Some((axis,half))=self.axis else{return Ok([value,ZERO,ZERO]);};
        b.charge(192,c)?;
        let [x,y,z]=axis.map(|v|v.mul(half).mul(Range::exact(2.)));
        let k=[[ZERO,z.neg(),y],[z,ZERO,x.neg()],[y.neg(),x,ZERO]];
        let kc=k.map(|v|v[column]);
        let k2c=k.map(|v|sum(v,kc));
        Ok([value,sum(r[row],kc),sum(r[row],k2c)])
    }

}
struct Local{
    parent:Option<usize>,rotation:RotationArc,
    t0:Point,t1:Point,s0:Point,s1:Point,inverse:M,
}
impl Local{
    fn read(first:&Value,last:&Value,parent:Option<usize>,inverse:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        math::trs(first,p)?;math::trs(last,p)?;
        Ok(Self{parent,rotation:RotationArc::read(first,last,b,c)?,
            t0:vector(&first["translation"])?,t1:vector(&last["translation"])?,
            s0:vector(&first["scale"])?,s1:vector(&last["scale"])?,inverse:math::read_matrix(inverse,p)?.map(|r|r.map(Range::exact))})
    }
    fn at(&self,u:Range,b:&mut Budget,c:&AtomicBool)->Result<M>{
        let rotation=self.rotation.matrix(u,b,c)?;
        let scale=std::array::from_fn::<_,3,_>(|k|lerp(self.s0[k],self.s1[k],u));
        Ok(std::array::from_fn(|i|std::array::from_fn(|j|if i==3{
            if j==3{ONE}else{ZERO}
        }else if j==3{lerp(self.t0[i],self.t1[i],u)}else{rotation[i][j].mul(scale[j])})))
    }
}
/// Reusable directed hierarchical pose evaluator. A receiver can apply the
/// actual retained joint law to its own independently registered skin or
/// mounted element without copying a particular Character's fit machinery.
/// Local shortest-arc rotations, translations and positive scales compose
/// in hierarchy order; no restriction on the number or relative axes of
/// moving joints beyond the admitted joint/work/memory grant.
pub(crate) struct RetainedJointPath{joints:Vec<Local>}
impl RetainedJointPath{
    pub(crate) fn read(rig:&Value,first:&Value,last:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let p=Policy::read(policy)?;
        let joints=array(&rig["joints"])?;
        let a=array(&first["joints"])?;let z=array(&last["joints"])?;
        let inverse=array(&rig["inverse_bind_matrices"])?;
        if rig["matrixConvention"]!="row-major"||joints.is_empty()||joints.len()>p.joints||
            [a.len(),z.len(),inverse.len()].iter().any(|&n|n!=joints.len()){
            return Err("E_BINDING: complete retained hierarchical pose controls and inverse binds".into());
        }
        let bytes=u64::try_from(joints.len())?.checked_mul(1024).ok_or("E_LIMIT: retained directed joint path storage")?;
        b.reserve(bytes)?;
        let mut locals=Vec::new();locals.try_reserve_exact(joints.len())?;
        // Use the ordinary owned endpoint evaluator for exact identities,
        // rest hierarchy and inverse-bind admission. Its temporary bank is
        // discarded; the continuous evaluator below derives from the controls.
        b.with_live_scope(|b|{
            let poses=json!([{"joints":a},{"joints":z}]);
            b.reserve(crate::native_program::value_bytes(&poses,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let _=super::retained_skin_transform_bank(rig,array(&poses)?,policy,b,c)?;
            Ok(())
        })?;
        for i in 0..joints.len(){
            b.charge(96,c)?;
            let parent=if joints[i]["parent"].is_null(){None}else{Some(count(&joints[i]["parent"])?)};
            if parent.is_some_and(|v|v>=i)||a[i]["id"]!=joints[i]["id"]||z[i]["id"]!=joints[i]["id"]{
                return Err("E_BINDING: retained directed pose joint identity and topology".into());
            }
            locals.push(Local::read(&a[i],&z[i],parent,&inverse[i],&p,b,c)?);
        }
        Ok(Self{joints:locals})
    }
    /// The caller owns a real normalized clock interval and receives
    /// simultaneous skin matrices, not independently sampled pose extrema.
    pub(crate) fn bank(&self,u:Range,b:&mut Budget,c:&AtomicBool)->Result<Vec<[[Range;4];4]>>{
        if !u.defined||u.low<0.||u.high>1.{return Err("E_TIME: directed retained pose parameter outside its enrolled interval".into());}
        let bytes=u64::try_from(self.joints.len())?.checked_mul(512).ok_or("E_LIMIT: directed retained skin matrices")?;
        let result=b.with_live_scope(|b|->Result<Vec<M>>{
            b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: simultaneous directed world and skin banks")?)?;
            let mut worlds:Vec<M>=Vec::new();let mut systems=Vec::new();
            worlds.try_reserve_exact(self.joints.len())?;systems.try_reserve_exact(self.joints.len())?;
            for joint in &self.joints{
                b.charge(512,c)?;
                let local=joint.at(u,b,c)?;
                let world=match joint.parent{Some(parent)=>m4(worlds[parent],local),None=>local};
                let skin=m4(world,joint.inverse);
                if world.iter().flatten().chain(skin.iter().flatten()).any(|r|!r.defined){
                    return Err("E_NUMERIC: unresolved retained articulated transform".into());
                }
                worlds.push(world);systems.push(skin);
            }
            Ok(systems)
        })?;
        b.reserve(bytes)?;Ok(result)
    }
    /// With fixed isotropic local scales and an affine inverse bind,
    /// every change of joint rotations/positions preserves the effective
    /// linear map's Gram matrix and orientation on this complete ancestry.
    /// The separate endpoint proper-transform check establishes rigidity
    /// to the same admitted tolerance throughout that path.
    pub(crate) fn fixed_similarity_chain(&self,joint:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        let Some(node)=self.joints.get(joint)else{return Err("E_BINDING: actual mounted joint trajectory".into());};
        if node.inverse[3].iter().zip([0.,0.,0.,1.]).any(|(r,v)|!r.defined||r.low!=v||r.high!=v){return Ok(false);}
        let mut current=Some(joint);
        while let Some(i)=current{
            b.charge(96,c)?;
            let node=&self.joints[i];
            if node.s0!=node.s1||node.s0[0]!=node.s0[1]||node.s0[0]!=node.s0[2]{return Ok(false);}
            current=node.parent;
        }
        Ok(true)
    }
    /// Rebind directed endpoints to the existing separately evaluated
    /// native transforms; a broad interval is not evidence of agreement.
    pub(crate) fn matches_endpoints(&self,first:&[[[f64;4];4]],last:&[[[f64;4];4]],tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        if !tolerance.is_finite()||tolerance<=0.||first.len()!=self.joints.len()||last.len()!=self.joints.len(){return Ok(false);}
        for (u,expected) in [(0.,first),(1.,last)]{
            if !b.with_live_scope(|b|->Result<bool>{
                let actual=self.bank(Range::exact(u),b,c)?;
                for (matrix,target) in actual.iter().zip(expected){
                    b.charge(128,c)?;
                    for i in 0..4{for j in 0..4{
                        let d=matrix[i][j].sub(Range::exact(target[i][j]));
                        if !d.defined||d.low< -tolerance||d.high>tolerance{return Ok(false);}
                    }}
                }
                Ok(true)
            })?{return Ok(false);}
        }
        Ok(true)
    }
}

fn encloses(row:&V3,expected:Point,tolerance:f64)->bool{
    row.iter().zip(expected).all(|(r,x)|{
        let low=Range::exact(x).sub(Range::exact(tolerance));let high=Range::exact(x).add(Range::exact(tolerance));
        r.defined&&low.defined&&high.defined&&r.low>=low.high&&r.high<=high.low
    })
}
// Reopened glTF weights use their actual independent clock, but the
// hierarchical joint law is always evaluated on the original pose span.
fn portable_range(knots:&[cap_corrective::PortableKnot],index:usize,u:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !u.defined||u.low<0.||u.high>1.{return Err("E_BINDING: actual portable parameter domain".into());}
    let first=knots.partition_point(|k|k.parameter<u.low).saturating_sub(1);
    let mut combined:Option<Range>=None;
    for pair in knots[first..].windows(2){
        b.charge(48,c)?;
        let a=&pair[0];let z=&pair[1];
        if a.parameter>u.high{break;}
        let lo=a.parameter.max(u.low);let hi=z.parameter.min(u.high);
        if lo>hi{continue;}
        let start=*a.weights.get(index).ok_or("E_BINDING: actual portable coefficient width")?;
        let end=*z.weights.get(index).ok_or("E_BINDING: actual portable coefficient width")?;
        let parameter=if lo==hi&&lo==a.parameter{ZERO}else if lo==hi&&lo==z.parameter{ONE}else{
            let r=Range::interval(lo,hi).sub(Range::exact(a.parameter))
                .div(Range::exact(z.parameter).sub(Range::exact(a.parameter)));
            if !r.defined{return Ok(r);}
            Range::interval(r.low.max(0.),r.high.min(1.))
        };
        let actual=if parameter.low==0.&&parameter.high==0.{Range::exact(start)}else if parameter.low==1.&&parameter.high==1.{Range::exact(end)}
            else{lerp(start,end,parameter)};
        if !actual.defined{return Ok(actual);}
        combined=Some(if let Some(prev)=combined{Range::interval(prev.low.min(actual.low),prev.high.max(actual.high))}else{actual});
    }
    combined.ok_or_else(||"E_BINDING: actual portable corrective interval omitted".into())
}
struct Path<'a>{
    joints:Vec<Local>,
    skin:Vec<Vec<(usize,f64)>>,
    rest:&'a [Point],
    corrective:Option<&'a cap_corrective::Field>,
    portable:Option<(&'a [cap_corrective::PortableKnot],f64)>,
}
impl Path<'_>{
    fn endpoints(&self,id:usize,scaling:bool)->Result<(Point,Point)>{
        let joint=self.joints.get(id).ok_or("E_BINDING: actual corrective joint path")?;
        Ok(if scaling{(joint.s0,joint.s1)}else{(joint.t0,joint.t1)})
    }
    fn native_weight(&self,term:&cap_corrective::Term,u:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        term.range_with_rotation(|id,scaling|self.endpoints(id,scaling),|id,row,column,b,c|{
            let joint=self.joints.get(id).ok_or("E_BINDING: actual corrective rotation path")?;
            Ok(joint.rotation.matrix(u,b,c)?[row][column])
        },u,b,c)
    }
    fn portable_difference(&self,term:&cap_corrective::Term,knots:&[cap_corrective::PortableKnot],index:usize,
        u:Range,coarse:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        if u.low==u.high{return Ok(coarse);}
        // Whole-shell cells start at the actual reopened accessor knots;
        // never apply a chord certificate across an interior clock break.
        let interior=knots.partition_point(|k|k.parameter<=u.low);
        if knots.get(interior).is_some_and(|k|k.parameter<u.high){return Ok(coarse);}
        let curvature=term.curvature(|id,scaling|self.endpoints(id,scaling),|id,row,column,b,c|{
            let joint=self.joints.get(id).ok_or("E_BINDING: actual corrective derivative rotation path")?;
            joint.rotation.coordinate_jet(row,column,u,b,c)
        },u,b,c)?;
        let lo=Range::exact(u.low);let hi=Range::exact(u.high);
        let correlated=cap_corrective::chord_residual(portable_range(knots,index,lo,b,c)?,portable_range(knots,index,hi,b,c)?,
            self.native_weight(term,lo,b,c)?,self.native_weight(term,hi,b,c)?,curvature,u);
        if !correlated.defined{return Ok(coarse);}
        let intersection=Range::interval(coarse.low.max(correlated.low),coarse.high.min(correlated.high));
        if !intersection.defined{return Err("E_NUMERIC: inconsistent independent corrective discrepancy enclosures".into());}
        Ok(intersection)
    }
    fn project(&self,u:Range,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<V3>>>{
        let memory=u64::try_from(self.joints.len())?.checked_mul(1024)
            .and_then(|n|n.checked_add(u64::try_from(self.rest.len()).ok()?.checked_mul(96)?))
            .ok_or("E_LIMIT: actual directed rig cell workspace")?;
        b.reserve(memory)?;
        let mut worlds:Vec<M>=Vec::new();let mut systems=Vec::new();
        worlds.try_reserve_exact(self.joints.len())?;systems.try_reserve_exact(self.joints.len())?;
        for joint in &self.joints{
            b.charge(512,c)?;
            let local=joint.at(u,b,c)?;
            let world=if let Some(parent)=joint.parent{
                m4(worlds[parent],local)
            }else{local};
            systems.push(m4(world,joint.inverse));worlds.push(world);
        }
        let mut correction=Vec::new();
        let mut discrepancy=Vec::new();
        if let Some(field)=self.corrective{
            b.reserve(u64::try_from(field.drivers.len())?*128)?;
            for driver in &field.drivers{
                let value=self.native_weight(driver,u,b,c)?;
                if !value.defined{return Ok(None);}
                correction.push(value);
            }
            if let Some((knots,_))=self.portable{
                for (i,native) in correction.iter_mut().enumerate(){
                    let actual=portable_range(knots,i,u,b,c)?;
                    if !actual.defined{return Ok(None);}
                    let coarse=actual.sub(*native);
                    if !coarse.defined{return Ok(None);}
                    discrepancy.push(self.portable_difference(&field.drivers[i],knots,i,u,coarse,b,c)?);
                    *native=actual;
                }
            }
        }
        let mut points=Vec::new();points.try_reserve_exact(self.rest.len())?;
        for (i,(row,point)) in self.skin.iter().zip(self.rest).enumerate(){
            let point=if let Some(field)=self.corrective{field.point(i,*point,&correction,b,c)?}else{point.map(Range::exact)};
            let source=[point[0],point[1],point[2],ONE];
            let difference=if let (Some(field),Some(_))=(self.corrective,self.portable){
                Some(field.point(i,[0.;3],&discrepancy,b,c)?)
            }else{None};
            let mut posed_difference=[ZERO;3];
            let mut position=[ZERO;3];
            for &(joint,w) in row{
                b.charge(96,c)?;
                let matrix=systems[joint];
                for k in 0..3{
                    position[k]=position[k].add(sum(matrix[k],source).mul(Range::exact(w)));
                    if let Some(d)=difference{
                        posed_difference[k]=posed_difference[k].add(sum(matrix[k],[d[0],d[1],d[2],ZERO]).mul(Range::exact(w)));
                    }
                }
            }
            if let Some((_,limit))=self.portable{
                let squared=posed_difference.into_iter().fold(ZERO,|a,z|a.add(z.square()));
                if !squared.defined{return Ok(None);}
                let bound=sqrt_range(Range::interval(squared.low.max(0.),squared.high),b,c)?;
                if !bound.defined||bound.high>limit{return Ok(None);}
            }
            points.push(position);
        }
        Ok(Some(points))
    }
}
pub(super) fn observe(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],base:&[[Point;3]],caps:&[usize],limits:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_path(rig,first_joints,last_joints,rest,first,last,indices,weights,faces,Some((base,caps)),None,None,limits,p,b,c)
}
pub(super) fn observe_corrected(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],base:&[[Point;3]],caps:&[usize],field:&cap_corrective::Field,
    limits:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_path(rig,first_joints,last_joints,rest,first,last,indices,weights,faces,Some((base,caps)),Some(field),None,limits,p,b,c)
}

/// Reopened conventional weights are the actual accessor values, not the
/// proposed native values. Independently bound their complete posed error.
pub(super) fn observe_portable_corrected(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],base:&[[Point;3]],caps:&[usize],field:&cap_corrective::Field,
    portable:(&[cap_corrective::PortableKnot],f64),limits:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_path(rig,first_joints,last_joints,rest,first,last,indices,weights,faces,Some((base,caps)),Some(field),Some(portable),limits,p,b,c)
}
pub(super) fn observe_surface(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],limits:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_path(rig,first_joints,last_joints,rest,first,last,indices,weights,faces,None,None,None,limits,p,b,c)
}

fn observe_path(rig:&Value,first_joints:&[Value],last_joints:&[Value],rest:&[Point],first:&[Point],last:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],cap:Option<(&[[Point;3]],&[usize])>,corrective:Option<&cap_corrective::Field>,portable:Option<(&[cap_corrective::PortableKnot],f64)>,limits:&Value,p:&Policy,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let joints=array(&rig["joints"])?;
    let inverse=array(&rig["inverse_bind_matrices"])?;
    if joints.len()!=first_joints.len()||joints.len()!=last_joints.len()||joints.len()!=inverse.len()
        ||[first.len(),last.len(),indices.len(),weights.len()].into_iter().any(|n|n!=rest.len())||faces.is_empty()
        ||cap.is_some_and(|(base,caps)|faces.len()!=base.len()||caps.is_empty()){
        return Err("E_BINDING: complete independently decoded TRS, skin incidences and measured cap endpoints".into());
    }
    let [maximum_cells,maximum_pair_cells,depth,maximum_pairs]=cap_path::proof_limits(limits,p)?;
    let pairs=faces.len().checked_mul(faces.len().saturating_sub(1)).ok_or("E_LIMIT: independent decoded shell pair universe")?/2;
    let per_vertex=u64::try_from(p.influences)?.checked_mul(32).and_then(|n|n.checked_add(256))
        .ok_or("E_LIMIT: admitted directed cap influence workspace")?;
    b.reserve(u64::try_from(joints.len())?.checked_mul(768)
        .and_then(|n|n.checked_add(u64::try_from(rest.len()).ok()?.checked_mul(per_vertex)?))
        .ok_or("E_LIMIT: retained independent directed cap rig")?)?;
    if let Some((knots,limit))=portable{
        if !limit.is_finite()||limit<=0.||knots.len()<2||knots.first().is_none_or(|k|k.parameter!=0.)||
            knots.last().is_none_or(|k|k.parameter!=1.)||
            knots.windows(2).any(|p|p[0].parameter>=p[1].parameter||!p[0].parameter.is_finite())||
            knots.iter().any(|k|corrective.is_none_or(|f|k.weights.len()!=f.drivers.len())||k.weights.iter().any(|w|!w.is_finite())){
            return Err("E_BINDING: complete actual portable corrective subclock".into());
        }
    }
    let mut path=Path{joints:Vec::new(),skin:Vec::new(),rest,corrective,portable};
    path.joints.try_reserve_exact(joints.len())?;path.skin.try_reserve_exact(rest.len())?;
    for i in 0..joints.len(){
        let parent=if joints[i]["parent"].is_null(){None}else{
            Some(count(&joints[i]["parent"])?)
        };
        if parent.is_some_and(|v|v>=i){return Err("E_BINDING: actual topologically ordered directed skin hierarchy".into());}
        path.joints.push(Local::read(&first_joints[i],&last_joints[i],parent,&inverse[i],p,b,c)?);
    }
    for (i,row) in indices.iter().enumerate(){
        let joints=array(row)?;let weights=array(&weights[i])?;
        if joints.is_empty()||joints.len()!=weights.len()||joints.len()>p.influences{
            return Err("E_BINDING: actual decoded cap skin influence extent".into());
        }
        let mut mapped=Vec::new();mapped.try_reserve_exact(joints.len())?;
        let mut sum=0f64;
        for (index,weight) in joints.iter().zip(weights){
            b.charge(16,c)?;
            let joint=count(index)?;let w=number(weight)?;
            if joint>=path.joints.len()||!(0. ..=1.).contains(&w){return Err("E_BINDING: independently decoded skin joint and weight domain".into());}
            if mapped.iter().any(|(id,_)|*id==joint){return Err("E_BINDING: unique actual retained directed skin influence".into());}
            mapped.push((joint,w));sum+=w;
        }
        if (sum-1.).abs()>p.weight_tolerance{return Err("E_BINDING: actual directed skin influence partition".into());}
        path.skin.push(mapped);
    }
    for (u,expected) in [(0.,first),(1.,last)]{
        b.with_live_scope(|b|->Result<()>{
            let actual=path.project(Range::exact(u),b,c)?.ok_or("E_EVIDENCE: corrective endpoint outside certified driver or portable error domain")?;
            for (row,&target) in actual.iter().zip(expected){
                b.charge(64,c)?;
                let scale=1.+target.iter().map(|v|v.abs()).fold(0f64,f64::max);
                let tolerance=p.matrix_tolerance.min(1e-8)*scale;
                if !encloses(row,target,tolerance){return Err("E_UNIDENTIFIED: directed decoded path does not rebind its actual posed endpoint".into());}
            }
            Ok(())
        })?;
    }
    let spans=portable.map_or(1,|(knots,_)|knots.len()-1);
    if spans>maximum_cells{return Err("E_LIMIT: actual portable spans exceed independent cap cell grant".into());}
    let capacity=spans.checked_add(depth+2).ok_or("E_LIMIT: directed cap cell frontier")?;
    b.reserve(u64::try_from(capacity)?.checked_mul(64).ok_or("E_LIMIT: directed cap cell frontier")?)?;
    let mut stack=Vec::new();stack.try_reserve_exact(capacity)?;
    if let Some((knots,_))=portable{
        for pair in knots.windows(2).rev(){stack.push((pair[0].parameter,pair[1].parameter,0usize));}
    }else{stack.push((0.,1.,0usize));}
    let mut tested=0usize;let mut leaves=0usize;let mut narrow_remaining=maximum_pair_cells;
    while let Some((lo,hi,level))=stack.pop(){
        b.charge(128,c)?;tested+=1;
        if tested>maximum_cells{return Err("E_UNIDENTIFIED: directed retained rig surface exceeds its certified cell grant".into());}
        let enclosed=b.with_live_scope(|b|->Result<bool>{
            let Some(points)=path.project(Range::interval(lo,hi),b,c)? else{return Ok(false);};
            if let Some((base,caps))=cap{
                if !cap_path::cap_cell_bounds(&points,base,faces,caps,p,b,c)?{return Ok(false);}
            }
            crate::owned_mechanics::verify_directed_shell_cell(&points,faces,maximum_pairs,&mut narrow_remaining,b,c)
        })?;
        if enclosed{leaves+=1;continue;}
        if level==depth{return Err("E_UNIDENTIFIED: actual directed retained rig interval remains geometrically unresolved".into());}
        let mid=lo+(hi-lo)*0.5;
        stack.push((mid,hi,level+1));stack.push((lo,mid,level+1));
    }
    b.reserve(4096)?;
    Ok(json!({"state":if cap.is_some(){"independently-checked-directed-decoded-trs-cap"}
            else{"independently-checked-directed-retained-trs-surface"},"directedGeometryCells":tested,"coveredCapCells":cap.map(|_|leaves),
        "completeSurfaceCells":leaves,
        "nativeLaw":if portable.is_some(){"decoded-linear-morph-weights-before-shortest-arc-hierarchical-linear-skinning"}else if corrective.is_some_and(|f|f.rotational()){"directed-rotation-matrix-polynomial-bind-correction-before-hierarchical-linear-skinning"}else if corrective.is_some_and(|f|f.degree()<=2){"directed-quadratic-bind-correction-before-shortest-arc-hierarchical-linear-skinning"}else if corrective.is_some(){"directed-polynomial-bind-correction-before-shortest-arc-hierarchical-linear-skinning"}else{"directed-normalized-shortest-arc-local-quaternions-and-linear-positive-local-trs"},
        "actualQuadraticCorrectiveFieldBound":portable.is_none()&&corrective.is_some_and(|f|f.degree()<=2&&!f.rotational()),
        "actualPolynomialCorrectiveFieldBound":portable.is_none()&&corrective.is_some_and(|f|!f.rotational()),
        "actualRotationalCorrectiveFieldBound":portable.is_none()&&corrective.is_some_and(|f|f.rotational()),
        "portablePosedDifferenceBoundMeters":portable.map(|(_,limit)|limit),
        "actualPortableMorphSpans":portable.map(|(knots,_)|knots.len()-1),
        "portableResidualLaw":portable.map(|_|"actual-decoded-affine-span-minus-native-common-time-curvature-enclosure"),
        "actualCorrectiveMaximumDegree":corrective.map(|f|f.degree()),
        "actualSweptShellPairUniverse":pairs,"actualSweptNarrowPhaseCells":maximum_pair_cells-narrow_remaining,
        "broadPhase":"whole-shell-directed-axis-sweep-over-time-cell","pairGrantScope":"remaining-overlap-candidates-per-cell",
        "independentlyBoundDecodedEndpoints":cap.is_some(),"independentlyBoundRetainedEndpoints":true,
        "minimumAndMaximumCapEdgesAndAreaProved":cap.is_some(),
        "completeSweptShellWithoutAdditionalIntersection":true,"roundedProducerPolynomialUsed":false}))
}

#[cfg(test)]
mod qualification_source{
    use super::*;
    #[test]
    fn actual_piecewise_morph_range_preserves_knot_extrema_and_partial_span_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let knots=vec![cap_corrective::PortableKnot{parameter:0.,weights:vec![0.]},
            cap_corrective::PortableKnot{parameter:0.25,weights:vec![1.]},
            cap_corrective::PortableKnot{parameter:1.,weights:vec![-1.]}];
        let value=portable_range(&knots,0,Range::exact(0.25),&mut b,&c).unwrap();
        assert_eq!((value.low,value.high),(1.,1.));
        let span=portable_range(&knots,0,Range::interval(0.125,0.625),&mut b,&c).unwrap();
        assert!(span.low<=0.&&span.high>=1.);
        let mid=portable_range(&knots,0,Range::exact(0.625),&mut b,&c).unwrap();
        assert!(mid.low<=0.&&mid.high>=0.&&mid.low>=-1e-12&&mid.high<=1e-12);
    }
    #[test]
    fn rotational_coordinate_jet_encloses_the_actual_shortest_arc_derivatives(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let h=f64::from(std::f32::consts::FRAC_1_SQRT_2);
        let a=json!({"rotation":[0.,0.,0.,1.]});
        let z=json!({"rotation":[0.,0.,h,h]});
        let arc=RotationArc::read(&a,&z,&mut b,&c).unwrap();
        let [v,d,dd]=arc.coordinate_jet(1,0,Range::exact(0.5),&mut b,&c).unwrap();
        assert!(v.defined&&d.defined&&dd.defined);
        let s=std::f64::consts::FRAC_1_SQRT_2;
        let rate=std::f64::consts::FRAC_PI_2;
        for (got,want) in [(v,s),(d,s*rate),(dd,-s*rate*rate)]{
            assert!(got.low<=want+1e-12&&got.high>=want-1e-12&&got.high-got.low<1e-8);
        }
        let antipodal=json!({"rotation":[0.,0.,-h,-h]});
        let reversed=RotationArc::read(&a,&antipodal,&mut b,&c).unwrap()
            .coordinate_jet(1,0,Range::exact(0.5),&mut b,&c).unwrap();
        for (a,z) in [v,d,dd].into_iter().zip(reversed){assert_eq!((a.low,a.high),(z.low,z.high));}
    }
    #[test]
    fn directed_decoded_parent_child_arcs_rebind_actual_endpoints_and_sweep_the_shell(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let p=Policy{vertices:32,faces:64,joints:4,influences:4,components:1,poses:4,iterations:4,pairs:128,polar_iterations:8,
            minimum_edge:1e-6,minimum_area:1e-8,minimum_scale:1e-3,maximum_scale:100.,
            weight_tolerance:1e-8,quaternion_tolerance:1e-8,matrix_tolerance:1e-8,
            inverse_tolerance:1e-8,polar_tolerance:1e-8,solver_tolerance:1e-8,
            minimum_edge_ratio:0.5,maximum_edge_ratio:2.,minimum_area_ratio:0.5,maximum_area_ratio:2.,maximum_skin_difference:0.01};
        let half=std::f64::consts::FRAC_1_SQRT_2;
        let a=json!({"translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,0.,1.]});
        let z=json!({"translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotation":[0.,0.,half,half]});
        let rig=json!({"joints":[{"parent":null},{"parent":0}],"inverse_bind_matrices":[math::identity4(),math::identity4()]});
        let positions=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let end=positions.map(|[x,y,z]|[-x,-y,z]);
        let faces=[[0,2,1],[0,1,3],[0,3,2],[1,2,3]];
        let base=faces.map(|f|f.map(|i|positions[i]));
        let samples=vec![json!([1]);4];let weights=vec![json!([1.]);4];
        let limits=json!({"schema":"asterion.native-decoded-cap-directed-trs-path-proof/1","maximumIntervalCells":512,
            "maximumPairIntervalCells":1024,"maximumSubdivisionDepth":12,"maximumSweptPairs":16});
        let first=[a.clone(),a];let last=[z.clone(),z];
        let proof=observe(&rig,&first,&last,&positions,&positions,&end,&samples,&weights,&faces,&base,&[0,1],&limits,&p,&mut b,&c).unwrap();
        assert_eq!(proof["completeSweptShellWithoutAdditionalIntersection"],true);
        assert_eq!(proof["actualSweptShellPairUniverse"],6);
        let body=observe_surface(&rig,&first,&last,&positions,&positions,&end,&samples,&weights,&faces,&limits,&p,&mut b,&c).unwrap();
        assert_eq!(body["state"],"independently-checked-directed-retained-trs-surface");
        assert_eq!(body["minimumAndMaximumCapEdgesAndAreaProved"],false);
        assert_eq!(body["independentlyBoundRetainedEndpoints"],true);
        assert!(observe_surface(&rig,&first,&last,&positions,&positions,&positions,&samples,&weights,&faces,&limits,&p,&mut b,&c).is_err());
        assert!(observe(&rig,&first,&last,&positions,&positions,&positions,&samples,&weights,&faces,&base,&[0,1],&limits,&p,&mut b,&c).is_err());
        let a=Local::read(&first[0],&last[0],None,&rig["inverse_bind_matrices"][0],&p,&mut b,&c).unwrap();
        let half=Range::exact(0.5);
        let m=a.at(half,&mut b,&c).unwrap();
        let composed=m4(m,m);
        assert!(encloses(&[composed[0][0],composed[1][0],composed[2][0]],[0.,1.,0.],1e-8));
        let mut proportional=first[0].clone();
        proportional["rotation"][3]=json!(1.+f64::EPSILON);
        proportional["translation"][0]=json!(1.);
        let same=Local::read(&first[0],&proportional,None,&rig["inverse_bind_matrices"][0],&p,&mut b,&c).unwrap();
        assert!(same.rotation.axis.is_none());
        let m=same.at(half,&mut b,&c).unwrap();
        assert!(encloses(&[m[0][0],m[1][0],m[0][3]],[1.,0.,0.5],1e-8));
    }
}
