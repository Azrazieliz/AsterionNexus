//! Moving finite support in an independently bound analytic reference.
//! Sustained loads use a proper local material metric and reopen clearance
//! from actual world geometry. Independent axial impact is a separate law
//! that keeps original world positions and uses only the invariant normal.
use super::{Budget,Result,Value,interval::{self,Range,State},cartesian_face_slide::Chart};
use std::sync::atomic::AtomicBool;
#[derive(Clone,Copy)]
pub(super) struct Carrier<'a>{
    pub locals:[[&'a Value;3];6],
    pub matrix:[[&'a Value;3];3],
    angle:Option<&'a Value>,
    body:Option<IndependentBody<'a>>,
    impact_axial_body:Option<ImpactAxialBody<'a>>,
    rotor:Option<LocalRotor<'a>>,
}
#[derive(Clone,Copy)]
struct IndependentBody<'a>{angle:Option<&'a Value>,matrix:[[&'a Value;3];3],offsets:[[&'a Value;3];3],focal:usize,anchor:[f64;3]}
#[derive(Clone,Copy)]
struct ImpactAxialBody<'a>{angle:&'a Value,axial_terms:[[&'a Value;2];6]}
#[derive(Clone,Copy)]
struct LocalRotor<'a>{angle:&'a Value,matrix:[[&'a Value;3];3],anchor:[f64;3]}
type MotionBounds=([Range;3],Option<Range>,Option<([Range;2],Option<Range>,[f64;3])>,Option<([Range;2],Range,[f64;3])>);
type Parts<'a>=([[&'a Value;3];3],[&'a Value;3],[&'a Value;3]);

fn parts<'a>(point:[&'a Value;3],b:&mut Budget,c:&AtomicBool)->Result<Parts<'a>>{
    let same=|a:&Value,z:&Value,b:&mut Budget|->Result<bool>{
        let work=super::held(a,b,c)?.checked_add(super::held(z,b,c)?).ok_or("E_LIMIT: original rotating source comparison")?;
        b.charge(work,c)?;Ok(a==z)
    };
    let mut matrix=[[&Value::Null;3];3];let mut translation=[&Value::Null;3];let mut local=[&Value::Null;3];
    for i in 0..3{
        let sum=super::collision::transform_args(point[i],"add",4).ok_or("E_BINDING: actual rotating face vertices must share an original proper world pose")?;
        translation[i]=&sum[3];
        for j in 0..3{
            let term=super::collision::transform_args(&sum[j],"mul",2).ok_or("E_BINDING: original carrier matrix times actual local coordinate")?;
            matrix[i][j]=&term[0];
            if i==0{local[j]=&term[1];}
            else if !same(local[j],&term[1],b)?{
                return Err("E_BINDING: original carrier multiplies a different local vertex in different rows".into());
            }
        }
    }
    Ok((matrix,translation,local))
}
/// For automatic nomination, determine eligibility from the actual original
/// material offset, not the current world point (which could lie on a
/// different axis after the common carrier moves).
pub(super) fn off_axis_original_rotor_corner(point:[&Value;3],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if axis>=3{return Err("E_BINDING: actual original local rotor axis".into());}
    let (_,_,local)=parts(point,b,c)?;
    let (_,_,offset)=parts(local,b,c)?;
    let mut off_axis=false;
    for (i,term) in offset.into_iter().enumerate(){
        b.charge(16,c)?;
        let value=if term["op"]=="constant"{super::real(&term["value"])?}else{super::real(term)?};
        off_axis|=i!=axis&&value!=0.;
    }
    Ok(off_axis)
}
fn prescribed(e:&Value,depth:usize,limits:[usize;2],count:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(8,c)?;
    *count=count.checked_add(1).ok_or("E_LIMIT: rotating carrier angle source extent")?;
    if *count>limits[1]||depth>limits[0]{return Err("E_LIMIT: bounded authored rotating angle".into());}
    if matches!(e["op"].as_str(),Some("coordinate"|"velocity")){return Ok(false);}
    for arg in e["args"].as_array().into_iter().flatten(){
        if !prescribed(arg,depth+1,limits,count,b,c)?{return Ok(false);}
    }
    Ok(true)
}
fn equal_frame(matrix:[[&Value;3];3],shift:[&Value;3],other:[[&Value;3];3],delta:[&Value;3],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for (a,z) in matrix.iter().flatten().chain(shift.iter()).zip(other.iter().flatten().chain(delta.iter())){
        let work=super::held(a,b,c)?.checked_add(super::held(z,b,c)?).ok_or("E_LIMIT: actual rotating pose binding")?;
        b.charge(work,c)?;
        if a!=z{return Ok(false);}
    }
    Ok(true)
}
fn valid_angle(angle:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut count=0;
    if !prescribed(angle,0,[super::size(&program["maximumExpressionDepth"])?,super::size(&program["maximumExpressionNodes"])?],&mut count,b,c)?{
        return Err("E_SCOPE: independently prescribed source rotation, not a fictitious configuration-dependent gauge".into());
    }
    Ok(())
}
fn valid_spatial(matrix:[[&Value;3];3],solved:bool,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let limits=[super::size(&program["maximumExpressionDepth"])?,super::size(&program["maximumExpressionNodes"])?];
    let mut count=0;
    let mut kind=0;
    for term in matrix.iter().flatten(){
        kind|=super::friction::dependencies(term,limits,0,&mut count,b,c)?;
    }
    if kind&2!=0||(kind&1!=0)!=solved{
        return Err("E_SCOPE: proper original orientation must match its signed prescribed/solved position domain, never a velocity-dependent gauge".into());
    }
    Ok(())
}
fn literal_zero(term:&Value)->bool{
    if term["op"]=="constant"{term["value"].as_f64()==Some(0.)}else{term.as_f64()==Some(0.)}
}
pub(super) fn focal_world_target<'a>(shift:[&'a Value;3],anchor:[&Value;3])->Result<[&'a Value;3]>{
    if anchor.into_iter().all(literal_zero){return Ok(shift);}
    let mut target=[&Value::Null;3];
    for (i,value) in shift.into_iter().enumerate(){
        let args=super::collision::transform_args(value,"sub",2).ok_or("E_BINDING: nonzero signed material contact point needs actual body origin minus its rotated offset")?;
        target[i]=&args[0];
    }
    Ok(target)
}
/// Reopen the exact original anchor compensation. A different material
/// corner can use the same world pose but cannot claim the compensated
/// pivot just because its sampled projection is close.
fn exact_recenter<'a>(body:[[&Value;3];3],shift:[&'a Value;3],anchor:[&Value;3],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<([f64;3],[&'a Value;3])>>{
    let mut original=[0.;3];
    for (i,value) in anchor.into_iter().enumerate(){
        original[i]=if value["op"]=="constant"{super::real(&value["value"])?}else{super::real(value)?};
    }
    if original==[0.;3]{return Ok(Some((original,shift)));}
    let mut target=shift;
    for i in 0..3{
        let Some(parent)=super::collision::transform_args(shift[i],"sub",2)else{return Ok(None);};
        let Some(terms)=super::collision::transform_args(&parent[1],"add",3)else{return Ok(None);};
        for k in 0..3{
            let Some(pair)=super::collision::transform_args(&terms[k],"mul",2)else{return Ok(None);};
            let extent=super::held(&terms[k],b,c)?.checked_add(super::held(body[i][k],b,c)?)
                .and_then(|v|v.checked_add(32)).ok_or("E_LIMIT: actual original material anchor binding")?;
            b.charge(extent,c)?;
            if &pair[0]!=body[i][k]||&pair[1]!=anchor[k]{return Ok(None);}
        }
        target[i]=&parent[0];
    }
    Ok(Some((original,target)))
}
fn verify_anchor_recenter(body:[[&Value;3];3],shift:[&Value;3],anchor:[&Value;3],b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
    exact_recenter(body,shift,anchor,b,c)?.map(|(offset,_)|offset)
        .ok_or_else(||"E_BINDING: actual body compensation must apply the same rotation to exactly its original signed contact vertex".into())
}
pub(super) fn independently_recentered_original_corner(points:[[&Value;3];6],b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    let (support,origin,_)=parts(points[3],b,c)?;
    let mut result=None;
    for (corner,point) in points[..3].iter().copied().enumerate(){
        let (body,shift,offset)=parts(point,b,c)?;
        let Some((_,target))=exact_recenter(body,shift,offset,b,c)?else{continue;};
        if target.iter().any(|value|super::collision::transform_args(value,"add",4).is_none()){continue;}
        let (pivot,delta,_)=parts(target,b,c)?;
        if equal_frame(support,origin,pivot,delta,b,c)?&&result.replace(corner).is_some(){
            return Ok(None); // ambiguity is not an authoritative focal choice
        }
    }
    Ok(result)
}
impl<'a> Carrier<'a>{
    pub fn read(points:[[&'a Value;3];6],chart:Chart,point_side:usize,focal:usize,program:&Value,
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let face=3*(1-point_side);
        let (matrix,shift,first)=parts(points[face],b,c)?;
        let angle=if let Some(rotation)=chart.rotation_axis{
            let value=super::collision::exact_contact_rotation_angle(matrix,rotation,b,c)?
                .ok_or("E_BINDING: actual original support needs its proper source rotation")?;
            valid_angle(value,program,b,c)?;
            Some(value)
        }else if chart.proper_spatial(){
            valid_spatial(matrix,false,program,b,c)?;
            None
        }else{return Err("E_BINDING: actual moving support needs a proper carrier".into());};
        let mut locals=[first;6];
        for k in 1..3{
            let (other,delta,local)=parts(points[face+k],b,c)?;
            if !equal_frame(matrix,shift,other,delta,b,c)?{
                return Err("E_BINDING: all actual support vertices must share the verified proper rotating pose".into());
            }
            locals[face+k]=local;
        }
        let point=3*point_side;
        // Independent axial impact does not use the sustained focal-pivot
        // model. Each real original triangle carries its own origin and
        // proper rotation. The common *direction*, not a common origin or
        // rigid motion, is invariant, so only its world component is used
        // for discovery; all finite incidence is reopened in actual world.
        if chart.independent_axial_impact(){
            let rotation=chart.rotation_axis.ok_or("E_BINDING: independent axial impact needs a source axial direction")?;
            let (body_matrix,body_shift,_)=parts(points[point],b,c)?;
            let body_angle=super::collision::exact_contact_rotation_angle(body_matrix,rotation,b,c)?
                .ok_or("E_BINDING: independent axial impact needs its actual proper original body rotation")?;
            valid_angle(body_angle,program,b,c)?;
            let mut axial_terms=[[&Value::Null;2];6];
            for k in 0..3{
                let (other,origin,offset)=parts(points[point+k],b,c)?;
                if !equal_frame(body_matrix,body_shift,other,origin,b,c)?{
                    return Err("E_BINDING: original axial impact corners do not share their own rigid pose".into());
                }
                axial_terms[point+k]=[offset[rotation],origin[rotation]];
                axial_terms[face+k]=[locals[face+k][rotation],shift[rotation]];
            }
            return Ok(Self{locals:points,matrix,angle,body:None,rotor:None,
                impact_axial_body:Some(ImpactAxialBody{angle:body_angle,axial_terms})});
        }
        let body=if chart.independent_body(){
            // T_body is the actual moving focal point P expressed in the
            // actual support pose. Its original transform is not inferred
            // from a sampled point, and its actual material coordinate is
            // free to move over the whole original support triangle.
            let (body_matrix,body_shift,offset)=parts(points[point+focal],b,c)?;
            let anchor=verify_anchor_recenter(body_matrix,body_shift,offset,b,c)?;
            let target=focal_world_target(body_shift,offset)?;
            let (pivot_matrix,pivot_shift,local_pivot)=parts(target,b,c)?;
            if !equal_frame(matrix,shift,pivot_matrix,pivot_shift,b,c)?{
                return Err("E_BINDING: actual body pivot must be bound to the support's original proper coordinate transform".into());
            }
            let body_angle=if let Some(body_axis)=chart.body_rotation_axis{
                let value=super::collision::exact_contact_rotation_angle(body_matrix,body_axis,b,c)?
                    .ok_or("E_BINDING: actual body needs its own proper world rotation")?;
                valid_angle(value,program,b,c)?;Some(value)
            }else if chart.independent_spatial_body(){
                valid_spatial(body_matrix,chart.solved_spatial_body(),program,b,c)?;None
            }else{return Err("E_BINDING: actual independent body needs its own independently signed proper orientation".into());};
            let mut offsets=[offset;3];
            for k in 0..3{
                let (other,delta,actual)=parts(points[point+k],b,c)?;
                if !equal_frame(body_matrix,body_shift,other,delta,b,c)?{
                    return Err("E_BINDING: all actual body corners must share its own proper pose about the same moving pivot".into());
                }
                offsets[k]=actual;
                // Only the focal row is consumed as local geometry in
                // contact. Non-focal opening bounds come from the real
                // independently rotating original world offsets below.
                locals[point+k]=local_pivot;
            }
            Some(IndependentBody{angle:body_angle,matrix:body_matrix,offsets,focal,anchor})
        }else{
            for k in 0..3{
                let (other,delta,local)=parts(points[point+k],b,c)?;
                if !equal_frame(matrix,shift,other,delta,b,c)?{
                    return Err("E_BINDING: all actual co-rotating body vertices must share the support's signed proper carrier".into());
                }
                locals[point+k]=local;
            }
            None
        };
        let rotor=if let Some(rotor_axis)=chart.body_local_rotor_axis{
            let (rotor_matrix,rotor_origin,offset)=parts(locals[point+focal],b,c)?;
            let rotor_angle=super::collision::exact_contact_rotation_angle(rotor_matrix,rotor_axis,b,c)?
                .ok_or("E_BINDING: actual local off-pivot body point must follow its own proper rotor")?;
            if chart.solved_rotor(){
                let limits=[super::size(&program["maximumExpressionDepth"])?,super::size(&program["maximumExpressionNodes"])?];
                let mut nodes=0;
                let dependencies=super::friction::dependencies(rotor_angle,limits,0,&mut nodes,b,c)?;
                if dependencies&1==0||dependencies&2!=0{
                    return Err("E_SCOPE: actual force-coupled local rotor angle must depend on signed configuration coordinates, not velocity".into());
                }
            }else{valid_angle(rotor_angle,program,b,c)?;}
            let mut anchor=[0.;3];
            for (i,term) in offset.into_iter().enumerate(){
                anchor[i]=if term["op"]=="constant"{super::real(&term["value"])?}else{super::real(term)?};
            }
            if (0..3).all(|i|i==rotor_axis||anchor[i]==0.){
                return Err("E_BINDING: actual contact point must be off the signed rotor axis".into());
            }
            for k in 0..3{
                let (other,origin,_)=parts(locals[point+k],b,c)?;
                if !equal_frame(rotor_matrix,rotor_origin,other,origin,b,c)?{
                    return Err("E_BINDING: entire actual source contact body must share its own local rotor and origin".into());
                }
            }
            Some(LocalRotor{angle:rotor_angle,matrix:rotor_matrix,anchor})
        }else{None};
        Ok(Self{locals,matrix,angle,body,rotor,impact_axial_body:None})
    }
    pub(super) fn validate_rigid_pivot_offsets(&self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let body=self.body.ok_or("E_BINDING: actual independently rotating impact body")?;
        let mut v=[[Range::exact(0.);3];3];
        for (row,offsets) in v.iter_mut().zip(body.offsets){
            for (out,term) in row.iter_mut().zip(offsets){
                b.charge(16,c)?;
                let x=if term["op"]=="constant"{super::real(&term["value"])?}else{super::real(term)?};
                *out=Range::exact(x);
            }
        }
        let u:[Range;3]=std::array::from_fn(|i|v[1][i].sub(v[0][i]));
        let z:[Range;3]=std::array::from_fn(|i|v[2][i].sub(v[0][i]));
        if !(0..3).any(|i|{
            let (p,q)=((i+1)%3,(i+2)%3);
            let side=u[p].mul(z[q]).sub(u[q].mul(z[p]));
            side.defined&&(side.low>0.||side.high<0.)
        }){
            return Err("E_EVIDENCE: original independent impact body triangle has no nondegenerate proper rest patch".into());
        }
        Ok(())
    }
    pub(super) fn invariant_world_axis_terms(&self,corner:usize)->Option<[&'a Value;2]>{
        self.impact_axial_body.map(|body|body.axial_terms[corner])
    }
    pub fn tangent_binding(&self,basis:[&[Value];2],chart:Chart,b:&mut Budget,c:&AtomicBool)->Result<()>{
        for r in 0..2{
            let axis=(chart.axis+1+r)%3;
            for k in 0..3{
                let supplied=&basis[r][k];
                let expected=self.matrix[k][axis];
                let work=super::held(supplied,b,c)?.checked_add(super::held(expected,b,c)?).ok_or("E_LIMIT: rotating face tangent binding")?;
                b.charge(work,c)?;
                let actual=if r==1&&chart.sign<0.{
                    super::collision::transform_args(supplied,"neg",1).map(|row|&row[0])
                }else{Some(supplied)};
                if actual!=Some(expected){return Err("E_BINDING: signed tangent must rotate with the actual original material face".into());}
            }
        }
        Ok(())
    }
    /// A proper prescribed rotation may reverse or stop on the bearing
    /// clock. Unlike a signed slip-branch proof, geometric area and normal
    /// work do not require monotone angular motion.
    pub(super) fn bearing_axes(&self,chart:Chart,state:&State<'_>,b:&mut Budget,c:&AtomicBool,program:&Value)
        ->Result<Option<([Range;3],Range)>>{
        let expression=self.angle.ok_or("E_BINDING: measured angular rate requires a signed axis")?;
        let (angle,rate)=interval::evaluate_with_rate(expression,state,&|_|Ok(Range::exact(0.)),program,b,c)?;
        if !angle.defined||!rate.defined{return Ok(None);}
        let mut normal=[Range::exact(0.);3];
        for (i,row) in self.matrix.iter().enumerate(){
            normal[i]=interval::evaluate(row[chart.axis],state,program,b,c)?.mul(Range::exact(chart.sign));
            if !normal[i].defined{return Ok(None);}
        }
        Ok(Some((normal,rate)))
    }
    pub fn observe(&self,chart:Chart,state:&State<'_>,b:&mut Budget,c:&AtomicBool,program:&Value)->Result<Option<MotionBounds>>{
        let changes=|rate:Range|rate.defined&&(rate.low>0.||rate.high<0.);
        let rate=if let Some(source)=self.angle{
            let (angle,rate)=interval::evaluate_with_rate(source,state,&|_|Ok(Range::exact(0.)),program,b,c)?;
            if !angle.defined||!rate.defined{return Ok(None);}
            Some(rate)
        }else{
            // The analytic metric witness independently checks normalized
            // quaternion and composed proper rotation expressions, not a
            // small sampled dot product or an assumed axis.
            if !super::collision::proper_contact_rotation(self.matrix,state,program,b,c)?{return Ok(None);}
            None
        };
        // Angular motion of the *chart* is not slip of the contact. At an
        // angular turning point the same proper carrier and signed normal
        // still exist, and translation or deformation may sustain slip.
        // The genuinely separate axial impact law retains its stricter
        // applicability below; it uses only an invariant world direction.
        let mut normal=[Range::exact(0.);3];
        if let Some(body)=self.impact_axial_body{
            let rate=rate.ok_or("E_BINDING: actual original axial impact rate")?;
            let (_,body_rate)=interval::evaluate_with_rate(body.angle,state,&|_|Ok(Range::exact(0.)),program,b,c)?;
            if !changes(rate)||!changes(body_rate)||!changes(body_rate.sub(rate)){return Ok(None);}
            normal[chart.axis]=Range::exact(chart.sign);
            return Ok(Some((normal,Some(rate),None,None)));
        }
        for (i,row) in self.matrix.iter().enumerate(){
            normal[i]=interval::evaluate(row[chart.axis],state,program,b,c)?.mul(Range::exact(chart.sign));
            if !normal[i].defined{return Ok(None);}
        }
        let independent=if let Some(body)=self.body{
            // Nonfocal clearance depends on the proper orientations and
            // actual original offsets, not on the sign of either angle
            // rate or their difference. An independent body may momentarily
            // match the carrier rate without becoming the same rigid body.
            let body_rate=if let Some(source)=body.angle{
                let (angle,rate)=interval::evaluate_with_rate(source,state,&|_|Ok(Range::exact(0.)),program,b,c)?;
                if !angle.defined||!rate.defined{return Ok(None);}
                Some(rate)
            }else{
                // Read the original independent body transform against
                // the actual retained configuration, not against the
                // support orientation or a producer-supplied pose. This
                // matters for every nonfocal corner of a solved-pose body.
                if !super::collision::proper_contact_rotation(body.matrix,state,program,b,c)?{return Ok(None);}
                None
            };
            let mut angles=[[Range::exact(0.);3];3];
            for (i,row) in body.matrix.iter().enumerate(){for (j,term) in row.iter().enumerate(){
                angles[i][j]=interval::evaluate(term,state,program,b,c)?;
            }}
            // n_support_world · R_body_world · (original_corner − pivot).
            // This is a true separating half-space test for the complete
            // independent body triangle. Shared support-frame arithmetic
            // must not supply these two non-focal margins.
            let direction=std::array::from_fn::<_,3,_>(|j|(0..3).fold(Range::exact(0.),|sum,i|sum.add(normal[i].mul(angles[i][j]))));
            let mut margins=[Range::exact(0.);2];
            for k in 0..2{
                let offset=body.offsets[(body.focal+1+k)%3];
                for (i,term) in offset.into_iter().enumerate(){
                    b.charge(8,c)?;
                    let x=interval::evaluate(term,state,program,b,c)?;
                    let anchor=Range::exact(body.anchor[i]);
                    let relative=if x.defined&&x.low==anchor.low&&x.high==anchor.high{Range::exact(0.)}
                        else{x.sub(anchor)};
                    margins[k]=margins[k].add(direction[i].mul(relative));
                }
                if !margins[k].defined||margins[k].low<=0.{return Ok(None);}
            }
            Some((margins,body_rate,body.anchor))
        }else{None};
        let rotor=if let Some(rotor)=self.rotor{
            let (rotor_angle,rotor_rate)=interval::evaluate_with_rate(rotor.angle,state,&|_|Ok(Range::exact(0.)),program,b,c)?;
            if !rotor_angle.defined||!rotor_rate.defined{return Ok(None);}
            let mut tangent=[Range::exact(0.);2];
            for (i,value) in tangent.iter_mut().enumerate(){
                let row=(chart.axis+1+i)%3;
                let sign=if i==0{1.}else{chart.sign};
                for k in 0..3{
                    let (_,angular)=interval::evaluate_with_rate(rotor.matrix[row][k],state,&|_|Ok(Range::exact(0.)),program,b,c)?;
                    *value=value.add(Range::exact(rotor.anchor[k]*sign).mul(angular));
                }
                if !value.defined{return Ok(None);}
            }
            // Report the actual angular contribution, including pauses
            // or reversal; the independently recovered *total* Coulomb
            // slip still includes the origin and material velocities.
            // This contribution alone never classifies stick versus slide.
            Some((tangent,rotor_rate,rotor.anchor))
        }else{None};
        Ok(Some((normal,rate,independent,rotor)))
    }
}

/// The real pivot point and support can be exactly re-opened in the
/// support's proper coordinate system even when neither original world
/// rotation is dyadic. No fictional local positions are made for the
/// other real body vertices: independent positive world half-spaces
/// exclude both of them and the complete nonfocal body edges.
pub(super) fn exact_independent_pivot_contact(
    points:[[&Value;3];6],chart:Chart,phase:super::expression::State<'_>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<([f64;3],[[f64;3];3])>{
    let focal=chart.impact_pivot_corner.ok_or("E_SCOPE: actual independent pivot material corner")?;
    let carrier=super::collision::admit_native_impact_carrier(points,chart,program,b,c)?;
    let clock=phase.time.ok_or("E_CLOCK: exact independent pivot impact key")?;
    let point=|i:usize|phase.coordinates.get(i).copied().map(Range::exact)
        .ok_or_else(||"E_BINDING: actual independent pivot impact coordinate".into());
    let rate=|i:usize|phase.velocity.get(i).copied().map(Range::exact)
        .ok_or_else(||"E_BINDING: actual independent pivot impact velocity".into());
    let state=State{coordinate:&point,velocity:&rate,time:Some(Range::exact(clock))};
    if carrier.observe(chart,&state,b,c,program)?.and_then(|(_,_,body,_)|body).is_none(){
        return Err("E_UNIDENTIFIED: original nonfocal rotating body corners did not independently clear the finite impact plane".into());
    }
    for world in points{
        for term in world{
            if !interval::evaluate(term,&state,program,b,c)?.defined{
                return Err("E_UNIDENTIFIED: undefined original world source at independent pivot impact".into());
            }
        }
    }
    let mut rest=[[0.;3];4];
    for (out,index) in rest.iter_mut().zip([focal,3,4,5]){
        for (axis,term) in carrier.locals[index].into_iter().enumerate(){
            out[axis]=super::initial_impact::rest_position(term,phase,true,program,b,c)?;
        }
    }
    let [p,a,z,w]=rest;let i=(chart.axis+1)%3;let j=(chart.axis+2)%3;
    let delta=|m:[f64;3],k:usize|Range::exact(m[k]).sub(Range::exact(a[k]));
    let normal=delta(z,i).mul(delta(w,j)).sub(delta(z,j).mul(delta(w,i))).mul(Range::exact(chart.sign));
    if !normal.defined||normal.low<=0.{
        return Err("E_EVIDENCE: actual independently rotating finite support lost its signed orientation".into());
    }
    Ok((p,[a,z,w]))
}

// Caller supplies an exact authored key and a proved source state. Reopen
// the mathematical original triangle pair from its actual proper pose
// without approximating transcendental world positions to binary64
// "exact" points. Proper rotation preserves incidence and metres.
pub(super) fn exact_local_impact_pose(points:[[&Value;3];6],chart:Chart,phase:super::expression::State<'_>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<[[[f64;3];3];2]>{
    let binding=super::collision::admit_native_impact_carrier(points,chart,program,b,c)?;
    let clock=phase.time.ok_or("E_CLOCK: actual located proper-carrier impact key")?;
    let position=|i:usize|phase.coordinates.get(i).copied().map(Range::exact)
        .ok_or_else(||"E_BINDING: actual exact rotating impact position".into());
    let velocity=|i:usize|phase.velocity.get(i).copied().map(Range::exact)
        .ok_or_else(||"E_BINDING: actual exact rotating impact velocity".into());
    let state=State{coordinate:&position,velocity:&velocity,time:Some(Range::exact(clock))};
    if binding.observe(chart,&state,b,c,program)?.is_none(){
        return Err("E_UNIDENTIFIED: actual signed proper-carrier rotation rate unresolved at located finite impact".into());
    }
    let mut output=[[[0.;3];3];2];
    for (i,world) in points.into_iter().enumerate(){
        for axis in 0..3{
            if !interval::evaluate(world[axis],&state,program,b,c)?.defined{
                return Err("E_UNIDENTIFIED: original world contact position is undefined at the located finite carrier impact".into());
            }
            output[i/3][i%3][axis]=super::initial_impact::rest_position(binding.locals[i][axis],phase,true,program,b,c)?;
        }
    }
    let [a,z,w]=output[1];
    let i=(chart.axis+1)%3;let j=(chart.axis+2)%3;
    let diff=|x:[f64;3],y:[f64;3],k:usize|Range::exact(x[k]).sub(Range::exact(y[k]));
    let normal=diff(z,a,i).mul(diff(w,a,j)).sub(diff(z,a,j).mul(diff(w,a,i))).mul(Range::exact(chart.sign));
    if !normal.defined||normal.low<=0.{
        return Err("E_EVIDENCE: actual rotating triangle lost its signed proper local face orientation at impact".into());
    }
    Ok(output)
}
