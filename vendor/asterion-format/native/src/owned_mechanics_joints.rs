//! Check geometric joint envelopes on the retained solver path, independent
//! of solver convergence or declared contact predicates.
use super::{bytes,continuous::Path,interval::{Range,State,evaluate},real,size,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

#[derive(Clone,Copy,PartialEq,Eq)]
enum Verdict{Proved,Unresolved,Violating}
impl Verdict{
    fn add(self,other:Self)->Self{
        if self==Self::Violating||other==Self::Violating{Self::Violating}
        else if self==Self::Unresolved||other==Self::Unresolved{Self::Unresolved}else{Self::Proved}
    }
    fn text(self)->&'static str{match self{Self::Proved=>"proved",Self::Unresolved=>"unresolved",Self::Violating=>"violating"}}
}
fn inside(value:Range,min:f64,max:f64)->Verdict{
    if !value.defined{Verdict::Unresolved}
    else if value.low>=min&&value.high<=max{Verdict::Proved}
    else if value.high<min||value.low>max{Verdict::Violating}else{Verdict::Unresolved}
}
fn array<const N:usize>(value:&Value)->Result<[f64;N]>{
    let rows=value.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: actual joint envelope extent")?;
    let mut result=[0.;N];for i in 0..N{result[i]=real(&rows[i])?;}Ok(result)
}
fn expression<const N:usize>(value:&Value,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<[Range;N]>{
    let rows=value.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: actual joint coordinate expression extent")?;
    let mut result=[Range::exact(0.);N];for i in 0..N{
        let live=b.live_bytes;let out=evaluate(&rows[i],state,program,b,c);b.live_bytes=live;
        result[i]=out?;
    }Ok(result)
}
fn norm_sq<const N:usize>(values:[Range;N])->Range{
    values.into_iter().fold(Range::exact(0.),|sum,value|sum.add(value.square()))
}
fn dot<const N:usize>(first:[Range;N],second:[Range;N])->Range{
    first.into_iter().zip(second).fold(Range::exact(0.),|sum,(a,z)|sum.add(a.mul(z)))
}
fn ranges(bounds:&Value,values:[Range;3])->Result<Verdict>{
    if bounds.is_null(){return Ok(Verdict::Proved);}
    let low=array::<3>(&bounds["minimum"])?;let high=array::<3>(&bounds["maximum"])?;
    if (0..3).any(|axis|low[axis]>high[axis]){return Err("E_TYPE: ordered actual joint range bounds".into());}
    Ok((0..3).fold(Verdict::Proved,|result,i|result.add(inside(values[i],low[i],high[i]))))
}

fn swing_twist(profile:&Value,q:[Range;4],b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    b.charge(96,c)?;
    let reference=array::<4>(&profile["referenceQuaternion"])?.map(Range::exact);
    let direction=array::<3>(&profile["axisInReferenceFrame"])?.map(Range::exact);
    let limits=array::<2>(&profile["twistRadians"])?;
    let cutoff=real(&profile["minimumSwingCosHalfAngle"])?;
    let pi=std::f64::consts::PI;
    if !(0. ..=1.).contains(&cutoff)||limits[0]>limits[1]||limits[0] < -pi||limits[1]>pi
        ||norm_sq(reference).low<=1e-24{
        return Err("E_TYPE: actual authored relative swing and signed twist profile".into());
    }
    let direction_norm=super::interval::sqrt_range(norm_sq(direction),b,c)?;
    if !direction_norm.defined||direction_norm.low<=0.{return Err("E_TYPE: actual swing/twist reference axis".into());}
    let axis=direction.map(|v|v.div(direction_norm));
    let p=[reference[0],reference[1],reference[2]];let v=[q[0],q[1],q[2]];
    let cross=[p[1].mul(v[2]).sub(p[2].mul(v[1])),p[2].mul(v[0]).sub(p[0].mul(v[2])),p[0].mul(v[1]).sub(p[1].mul(v[0]))];
    let imaginary=std::array::from_fn::<_,3,_>(|k|reference[3].mul(v[k]).sub(q[3].mul(p[k])).sub(cross[k]));
    let mut scalar=reference[3].mul(q[3]).add(dot(p,v));
    let mut axial=dot(imaginary,axis);
    // Relative quaternion = conjugate(reference) * q. The projection of its
    // imaginary part onto the owned axis, with the scalar part, is the raw
    // twist. Its squared norm divided by the relative squared norm is the
    // squared cosine of half the swing; no projection division is needed.
    let twist_norm=axial.square().add(scalar.square());
    let relative_norm=norm_sq(q).mul(norm_sq(reference));
    let swing=inside(twist_norm.sub(Range::exact(cutoff).square().mul(relative_norm)),0.,f64::INFINITY);
    if swing==Verdict::Violating{return Ok(swing);}
    if !twist_norm.defined||twist_norm.low<=1e-24{return Ok(swing.add(Verdict::Unresolved));}
    if scalar.defined&&scalar.high<0.{scalar=scalar.neg();axial=axial.neg();}
    if !scalar.defined||scalar.low<=0.{return Ok(swing.add(Verdict::Unresolved));}
    let twist=super::interval::atan2_range(axial,scalar,b,c)?.mul(Range::exact(2.));
    Ok(swing.add(inside(twist,limits[0],limits[1])))
}

fn cross(first:[Range;3],second:[Range;3])->[Range;3]{
    std::array::from_fn(|i|first[(i+1)%3].mul(second[(i+2)%3]).sub(first[(i+2)%3].mul(second[(i+1)%3])))
}
fn unit(vector:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;3]>>{
    let norm=super::interval::sqrt_range(norm_sq(vector),b,c)?;
    Ok((norm.defined&&norm.low>0.).then(||vector.map(|v|v.div(norm))))
}
fn conjugate_product(q:[Range;4],z:[Range;4])->([Range;3],Range){
    let p=[q[0],q[1],q[2]];let v=[z[0],z[1],z[2]];let cross=cross(p,v);
    (std::array::from_fn(|k|q[3].mul(v[k]).sub(z[3].mul(p[k])).sub(cross[k])),
        q[3].mul(z[3]).add(dot(p,v)))
}
fn elliptical_swing(profile:&Value,q:[Range;4],b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    b.charge(192,c)?;
    let reference=array::<4>(&profile["referenceQuaternion"])?.map(Range::exact);
    let primary=array::<3>(&profile["axisInReferenceFrame"])?.map(Range::exact);
    let preferred=array::<3>(&profile["majorDirectionInReferenceFrame"])?.map(Range::exact);
    let [major_limit,minor_limit]=array::<2>(&profile["maximumSwingTangents"])?;
    if major_limit<=0.||minor_limit<=0.||norm_sq(reference).low<=1e-24{
        return Err("E_TYPE: actual directional joint cone reference and nonzero tangents".into());
    }
    let primary=unit(primary,b,c)?.ok_or("E_TYPE: actual nonzero joint primary direction")?;
    let projection=dot(preferred,primary);
    let tangent=std::array::from_fn(|i|preferred[i].sub(projection.mul(primary[i])));
    let major=unit(tangent,b,c)?.ok_or("E_TYPE: independent authored directional joint tangent")?;
    let minor=cross(primary,major);
    let (v,w)=conjugate_product(reference,q);
    // Rotate the authored axis by the relative quaternion without dividing
    // by its norm. A homogeneous signed cone detects excursions in the
    // actual anisotropic orientation, independent of quaternion sign.
    let a=w.square().sub(norm_sq(v));let scale=dot(v,primary).mul(Range::exact(2.));
    let k=cross(v,primary);
    let rotated=std::array::from_fn(|i|a.mul(primary[i]).add(scale.mul(v[i])).add(w.mul(k[i]).mul(Range::exact(2.))));
    let forward=dot(rotated,primary);
    let x=dot(rotated,major).div(Range::exact(major_limit));
    let y=dot(rotated,minor).div(Range::exact(minor_limit));
    Ok(inside(forward,f64::MIN_POSITIVE,f64::INFINITY).add(inside(x.square().add(y.square()).sub(forward.square()),f64::NEG_INFINITY,0.)))
}
fn source_derivatives<const N:usize>(expressions:&Value,state:&State<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;N]>>{
    let rows=expressions.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: actual joint derivative expression extent")?;
    let mut result=[Range::exact(0.);N];
    for (i,term) in rows.iter().enumerate(){
        b.charge(8,c)?;
        if term.is_number()||term["op"]=="constant"{continue;}
        if term["op"]!="coordinate"{return Ok(None);}
        result[i]=(state.velocity)(size(&term["index"])?)?;
    }
    Ok(Some(result))
}
fn single_axis_log(value:&Value)->bool{
    value.as_array().is_some_and(|row|row.len()==3&&row.iter().filter(|v|{
        !(v.as_f64()==Some(0.)||v["op"]=="constant"&&v["value"].as_f64()==Some(0.))
    }).count()<=1)
}
fn angular_speed(q:[Range;4],dq:[Range;4],limit:f64)->Verdict{
    let (spin,_)=conjugate_product(q,dq);
    let scaled=norm_sq(spin).mul(Range::exact(4.));
    // The physical speed of the normalized representative is
    // 2 ||Im(conjugate(q)*dq)|| / ||q||².
    let bound=Range::exact(limit).square().mul(norm_sq(q).square());
    inside(scaled.sub(bound),f64::NEG_INFINITY,0.)
}
fn observed_rotation_rate(raw:&Value,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<([Range;4],[Range;4])>>{
    let row=raw.as_array().filter(|v|v.len()==4).ok_or("E_TYPE: actual normalized rotation derivative expressions")?;
    let mut q=[Range::exact(0.);4];let mut dq=q;
    for (i,term) in row.iter().enumerate(){
        let(value,rate)=super::interval::evaluate_with_rate(term,state,acceleration,program,b,c)?;
        if !value.defined||!rate.defined{return Ok(None);}
        q[i]=value;dq[i]=rate;
    }
    Ok(Some((q,dq)))
}
fn observed_expression<const N:usize>(raw:&Value,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,
    jerk:Option<&dyn Fn(usize)->Result<Range>>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<([Range;N],[Range;N],[Range;N])>>{
    let terms=raw.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: independently observed native joint expression extent")?;
    let mut q=[Range::exact(0.);N];let mut dq=q;let mut ddq=q;
    for (i,term) in terms.iter().enumerate(){
        let(value,rate,accel)=super::interval::evaluate_with_second(term,state,acceleration,jerk,program,b,c)?;
        if !value.defined||!rate.defined||!accel.defined{return Ok(None);}
        q[i]=value;dq[i]=rate;ddq[i]=accel;
    }
    Ok(Some((q,dq,ddq)))
}
fn observed_translation_speed(raw:&Value,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,program:&Value,
    limit:f64,b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    let terms=raw.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual translational derivative expression extent")?;
    let mut rates=[Range::exact(0.);3];
    for (i,term) in terms.iter().enumerate(){
        let (_,rate)=super::interval::evaluate_with_rate(term,state,acceleration,program,b,c)?;
        if !rate.defined{return Ok(Verdict::Unresolved);}
        rates[i]=rate;
    }
    Ok(inside(norm_sq(rates).sub(Range::exact(limit).square()),f64::NEG_INFINITY,0.))
}
fn angular_acceleration(q:[Range;4],dq:[Range;4],ddq:[Range;4],limit:f64,b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    b.charge(96,c)?;
    let norm=norm_sq(q);
    if !norm.defined||norm.low<=1e-24{return Ok(Verdict::Unresolved);}
    let (spin,_)=conjugate_product(q,dq);
    let (spin_rate,_)=conjugate_product(q,ddq); // conjugate(dq)*dq is purely real.
    let norm_rate=Range::exact(2.).mul(dot(q,dq));
    let numerator=std::array::from_fn::<_,3,_>(|k|spin_rate[k].mul(norm).sub(spin[k].mul(norm_rate)));
    let squared=norm_sq(numerator).mul(Range::exact(4.));
    // Omega = 2*spin/norm. Comparing the derivative's squared
    // magnitude cross-multiplies the positive denominator.
    let bound=Range::exact(limit).square().mul(norm.square().square());
    Ok(inside(squared.sub(bound),f64::NEG_INFINITY,0.))
}
fn ordered_chart_rate(joint:&Value,first:&State<'_>,second:Option<&State<'_>>,limit:f64,b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    let factors=joint["rotationChain"]["factors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual ordered angular factors")?;
    let mut total=Range::exact(0.);let mut prior_speed=Range::exact(0.);
    for factor in factors{
        let log=&factor["log"];
        let Some(rate)=source_derivatives::<3>(log,first,b,c)?else{return Ok(Verdict::Unresolved);};
        let rate2=norm_sq(rate);
        let speed=super::interval::sqrt_range(rate2,b,c)?;
        if let Some(second)=second{
            let Some(derivative)=source_derivatives::<3>(log,second,b,c)?else{return Ok(Verdict::Unresolved);};
            // For a product of local exponentials previous rotations
            // transport later angular rates. Differentiating a transported
            // vector contributes omega_previous × R_previous * omega_i.
            let untransported=super::interval::sqrt_range(norm_sq(derivative),b,c)?.add(rate2.mul(Range::exact(0.5)));
            total=total.add(untransported).add(prior_speed.mul(speed));
            prior_speed=prior_speed.add(speed);
        }else{total=total.add(speed);}
    }
    Ok(if total.defined&&total.high<=limit{Verdict::Proved}else{Verdict::Unresolved})
}
fn velocity_envelope(envelope:&Value,joint:&Value,q:[Range;4],state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    let mut verdict=Verdict::Proved;
    if !envelope["maximumAngularSpeedRadiansPerSecond"].is_null(){
        let limit=real(&envelope["maximumAngularSpeedRadiansPerSecond"])?;
        if limit<=0.{return Err("E_TYPE: positive authored angular joint rate".into());}
        let mut result=if !joint["rotationChain"].is_null(){ordered_chart_rate(joint,state,None,limit,b,c)?}
        else if !joint["rotationLog"].is_null(){
            if let Some(rate)=source_derivatives::<3>(&joint["rotationLog"],state,b,c)?{
                // The exponential rotation-vector Jacobian never expands
                // angular speed relative to the chart velocity. Equality
                // is exact when motion is restricted to one fixed axis.
                let bounded=inside(norm_sq(rate).sub(Range::exact(limit).square()),f64::NEG_INFINITY,0.);
                if bounded==Verdict::Violating&&!single_axis_log(&joint["rotationLog"]){Verdict::Unresolved}else{bounded}
            }else{Verdict::Unresolved}
        }else if let Some(dq)=source_derivatives::<4>(&joint["rawRotation"],state,b,c)?{
            angular_speed(q,dq,limit)
        }else{Verdict::Unresolved};
        if result==Verdict::Unresolved{
            if let Some((q,dq))=observed_rotation_rate(&joint["rawRotation"],state,acceleration,program,b,c)?{
                result=angular_speed(q,dq,limit);
            }
        }
        verdict=verdict.add(result);
    }
    if !envelope["maximumTranslationSpeedMetresPerSecond"].is_null(){
        let limit=real(&envelope["maximumTranslationSpeedMetresPerSecond"])?;
        if limit<=0.{return Err("E_TYPE: positive authored translation joint rate".into());}
        let result=if let Some(velocity)=source_derivatives::<3>(&joint["translation"],state,b,c)?{
            inside(norm_sq(velocity).sub(Range::exact(limit).square()),f64::NEG_INFINITY,0.)
        }else{observed_translation_speed(&joint["translation"],state,acceleration,program,limit,b,c)?};
        verdict=verdict.add(result);
    }
    Ok(verdict)
}

fn acceleration_envelope(envelope:&Value,joint:&Value,q:[Range;4],state:&State<'_>,
    acceleration:&dyn Fn(usize)->Result<Range>,jerk:Option<&dyn Fn(usize)->Result<Range>>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    let mut verdict=Verdict::Proved;
    // Use the direct chart when affine. Nonlinear coordinates need analytic
    // second derivatives of the same retained curve, not finite differences.
    let second=State{coordinate:state.coordinate,velocity:acceleration,time:state.time};
    if !envelope["maximumTranslationAccelerationMetresPerSecondSquared"].is_null(){
        let limit=real(&envelope["maximumTranslationAccelerationMetresPerSecondSquared"])?;
        if limit<=0.{return Err("E_TYPE: positive authored joint translation acceleration".into());}
        let bounded=if let Some(value)=source_derivatives::<3>(&joint["translation"],&second,b,c)?{
            inside(norm_sq(value).sub(Range::exact(limit).square()),f64::NEG_INFINITY,0.)
        }else if let Some((_,_,value))=observed_expression::<3>(&joint["translation"],state,acceleration,jerk,program,b,c)?{
            inside(norm_sq(value).sub(Range::exact(limit).square()),f64::NEG_INFINITY,0.)
        }else{Verdict::Unresolved};
        verdict=verdict.add(bounded);
    }
    if !envelope["maximumAngularAccelerationRadiansPerSecondSquared"].is_null(){
        let limit=real(&envelope["maximumAngularAccelerationRadiansPerSecondSquared"])?;
        if limit<=0.{return Err("E_TYPE: positive authored joint angular acceleration".into());}
        let mut bounded=if !joint["rotationChain"].is_null(){ordered_chart_rate(joint,state,Some(&second),limit,b,c)?}
        else if !joint["rotationLog"].is_null(){
            let acceleration=source_derivatives::<3>(&joint["rotationLog"],&second,b,c)?;
            if single_axis_log(&joint["rotationLog"]){
                if let Some(rate)=acceleration{
                    inside(norm_sq(rate).sub(Range::exact(limit).square()),f64::NEG_INFINITY,0.)
                }else{Verdict::Unresolved}
            }else if let(Some(dq),Some(ddq))=(source_derivatives::<3>(&joint["rotationLog"],state,b,c)?,acceleration){
                // J(r) is an average of unitary 3D rotations
                // exp(-s [r]x), 0<=s<=1. Duhamel gives
                // ||dJ/dt|| <= (integral s ds) ||r'||. This proves an
                // upper bound, not a violation when that bound is loose.
                let upper=super::interval::sqrt_range(norm_sq(ddq),b,c)?.add(norm_sq(dq).mul(Range::exact(0.5)));
                if upper.defined&&upper.high<=limit{Verdict::Proved}else{Verdict::Unresolved}
            }else{Verdict::Unresolved}
        }else{
            let velocity=source_derivatives::<4>(&joint["rawRotation"],state,b,c)?;
            let second_derivative=source_derivatives::<4>(&joint["rawRotation"],&second,b,c)?;
            if let (Some(dq),Some(ddq))=(velocity,second_derivative){
                angular_acceleration(q,dq,ddq,limit,b,c)?
            }else{Verdict::Unresolved}
        };
        if bounded==Verdict::Unresolved&&!joint["rawRotation"].is_null(){
            if let Some((x,dx,ddx))=observed_expression::<4>(&joint["rawRotation"],state,acceleration,jerk,program,b,c)?{
                bounded=angular_acceleration(x,dx,ddx,limit,b,c)?;
            }
        }
        verdict=verdict.add(bounded);
    }
    Ok(verdict)
}

#[derive(Clone,Copy)]
struct RotationLift{coordinate:usize,maximum:f64,reference_norm:Range}
fn prepare_rotation_lift(joint:&Value,bindings:&Value,id:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<RotationLift>>{
    let Some(lift)=joint.get("rotationLift").filter(|v|!v.is_null())else{return Ok(None);};
    let scope=&lift["scope"];
    if scope["schema"]!="asterion.native-joint-axis-lift/1"||!joint["hingeLimits"].is_null(){
        return Err("E_BINDING: signed unwrapped joint axis without a conflicting principal hinge limit".into());
    }
    let axis=size(&scope["axis"])?;let maximum=real(&scope["maximumAbsRadians"])?;
    if axis>=3||maximum<=0.||lift["coordinate"]["op"]!="coordinate"{
        return Err("E_TYPE: actual bounded fixed local lifted joint axis".into());
    }
    let coordinate=size(&lift["coordinate"]["index"])?;
    let source=bindings.as_array().and_then(|v|v.get(coordinate)).ok_or("E_BINDING: actual lifted source coordinate")?;
    if source["id"].as_str()!=Some(id)||source["kind"]!="joint"||source["path"]!="rotation-axis-lift"
        ||source["frame"]!="local"||source["unit"]!="rad"||source["axis"]!=scope["axis"]
        ||source["maximumAbsRadians"]!=scope["maximumAbsRadians"]{
        return Err("E_BINDING: lifted verifier and actual source coordinate/authority differ".into());
    }
    let vector=joint["rotationLog"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual native lifted angular variables")?;
    for (i,item) in vector.iter().enumerate(){
        if i==axis{
            if item!=&lift["coordinate"]{return Err("E_BINDING: actual lifted angular coordinate and rate are different".into());}
        }else if item["op"]!="constant"||real(&item["value"])?!=0.{
            return Err("E_BINDING: a lifted angular path may not use another varying axis".into());
        }
    }
    let reference=&lift["referenceQuaternion"];
    let base=array::<4>(reference)?;
    let reference_norm=norm_sq(base.map(Range::exact));
    if !reference_norm.defined||reference_norm.low<=1e-24{return Err("E_NUMERIC: valid actual native lifted joint rotation reference".into());}
    let baseline=b.live_bytes;
    let proof=(||->Result<()>{
        let actual_bytes=crate::native_program::value_bytes(&joint["rawRotation"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(actual_bytes.checked_add(512).ok_or("E_LIMIT: exact lift equation verification work")?,c)?;
        b.reserve(actual_bytes.checked_mul(3).and_then(|v|v.checked_add(16384)).ok_or("E_LIMIT: exact lift equation verification")?)?;
        let half=json!({"op":"mul","args":[{"op":"constant","value":0.5},lift["coordinate"]]});
        let mut increment=[json!({"op":"constant","value":0.}),json!({"op":"constant","value":0.}),
            json!({"op":"constant","value":0.}),json!({"op":"cos","args":[half]})];
        increment[axis]=json!({"op":"sin","args":[half]});
        if base==[0.,0.,0.,1.]&&joint["rawRotation"]==json!(increment){return Ok(());}
        let baked: [Value;4]=std::array::from_fn(|i|json!({"op":"constant","value":reference[i]}));
        let [a,z,k,w]=&baked;let [x,y,t,h]=&increment;
        let mul=|a:&Value,z:&Value|json!({"op":"mul","args":[a,z]});
        let neg=|x:Value|json!({"op":"neg","args":[x]});
        let sum=|args:[Value;4]|json!({"op":"add","args":args});
        let checked=[sum([mul(w,x),mul(a,h),mul(z,t),neg(mul(k,y))]),
            sum([mul(w,y),mul(z,h),mul(k,x),neg(mul(a,t))]),
            sum([mul(w,t),mul(k,h),mul(a,y),neg(mul(z,x))]),
            sum([mul(w,h),neg(mul(a,x)),neg(mul(z,y)),neg(mul(k,t))])];
        if joint["rawRotation"]!=json!(checked){
            return Err("E_BINDING: independently checked phase lift is not the actual raw joint rotation equation".into());
        }
        Ok(())
    })();
    b.live_bytes=baseline;proof?;
    Ok(Some(RotationLift{coordinate,maximum,reference_norm}))
}

fn exact_quaternion_product(reference:&[Value;4],increment:&[Value;4])->[Value;4]{
    let [a,z,k,w]=reference;let [x,y,t,h]=increment;
    let mul=|a:&Value,z:&Value|json!({"op":"mul","args":[a,z]});
    let neg=|x:Value|json!({"op":"neg","args":[x]});
    let sum=|args:[Value;4]|json!({"op":"add","args":args});
    [sum([mul(w,x),mul(a,h),mul(z,t),neg(mul(k,y))]),
        sum([mul(w,y),mul(z,h),mul(k,x),neg(mul(a,t))]),
        sum([mul(w,t),mul(k,h),mul(a,y),neg(mul(z,x))]),
        sum([mul(w,h),neg(mul(a,x)),neg(mul(z,y)),neg(mul(k,t))])]
}
fn exact_log_increment(log:&[Value])->[Value;4]{
    let half:[Value;3]=std::array::from_fn(|i|json!({"op":"mul","args":[{"op":"constant","value":0.5},log[i]]}));
    let square=half.each_ref().map(|value|json!({"op":"mul","args":[value,value]}));
    let norm2=json!({"op":"add","args":square});
    std::array::from_fn(|i|if i<3{json!({"op":"mul","args":[half[i],{"op":"sinc-sqrt","args":[norm2]}]})}
        else{json!({"op":"cos-sqrt","args":[norm2]})})
}
fn prepare_rotation_chain(joint:&Value,bindings:&Value,id:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    let Some(chain)=joint.get("rotationChain").filter(|v|!v.is_null())else{return Ok(None);};
    if !joint["hingeLimits"].is_null()||!joint["rotationLift"].is_null()||!joint["rotationLog"].is_null(){
        return Err("E_BINDING: ordered native local rotation factors need exclusive joint authority".into());
    }
    let factors=chain["factors"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual ordered native rotation factors")?;
    let reference=&chain["referenceQuaternion"];
    let base=array::<4>(reference)?;
    let norm=norm_sq(base.map(Range::exact));
    if !norm.defined||norm.low<=1e-24{return Err("E_BINDING: finite nonzero original quaternion for the rotation factors".into());}
    let baseline=b.live_bytes;
    let result=(||->Result<()>{
        let extent=crate::native_program::value_bytes(&joint["rawRotation"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent.checked_add(1024).ok_or("E_LIMIT: exact ordered rotation expression verification")?,c)?;
        b.reserve(extent.checked_mul(4).and_then(|v|v.checked_add(64<<10)).ok_or("E_LIMIT: exact ordered rotation reference trees")?)?;
        let mut actual=[0usize;2];
        let mut reference_tree:[Value;4]=std::array::from_fn(|i|json!({"op":"constant","value":reference[i]}));
        for (i,factor) in factors.iter().enumerate(){
            let scope=&factor["scope"];
            let radius=real(&scope["maximumRadiusRadians"])?;
            if scope["schema"]!="asterion.native-local-rotation-factor/1"||size(&scope["factor"])?!=i||
                radius<=0.||radius>std::f64::consts::PI{
                return Err("E_BINDING: actual admitted ordered local log chart radius".into());
            }
            let log=factor["log"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual three-dimensional local chart")?;
            for (axis,term) in log.iter().enumerate(){
                b.charge(48,c)?;
                if term["op"]=="coordinate"{
                    let index=size(&term["index"])?;
                    let row=bindings.as_array().and_then(|rows|rows.get(index)).ok_or("E_BINDING: actual rotation factor coordinate row")?;
                    if row["kind"]!="joint"||row["id"].as_str()!=Some(id)||row["path"]!="rotation-log-factor"||
                        row["frame"]!="local"||row["unit"]!="rad"||size(&row["factor"])?!=i||size(&row["axis"])?!=axis||
                        row["maximumRadiusRadians"]!=scope["maximumRadiusRadians"]{
                        return Err("E_BINDING: actual quaternion factor differs from its owned coordinate and chart".into());
                    }
                    actual[i]+=1;
                }else if term["op"]!="constant"||real(&term["value"])?!=0.{
                    return Err("E_BINDING: only original bound coordinates or a real zero may enter a local rotation factor".into());
                }
            }
            reference_tree=exact_quaternion_product(&reference_tree,&exact_log_increment(log));
        }
        if actual.iter().all(|v|*v==0)||joint["rawRotation"]!=json!(reference_tree){
            return Err("E_BINDING: physical joint rotation is not the actual ordered native exponential product".into());
        }
        Ok(())
    })();
    b.live_bytes=baseline;result?;
    Ok(Some(norm))
}

fn evaluate_joint(joint:&Value,lift:Option<RotationLift>,chain_norm:Option<Range>,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,
    jerk:&dyn Fn(usize)->Result<Range>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    let quaternion=expression::<4>(&joint["rawRotation"],state,program,b,c)?;
    let scale=expression::<3>(&joint["scale"],state,program,b,c)?;
    let translation=expression::<3>(&joint["translation"],state,program,b,c)?;
    // With an independently rebound exact fixed-axis exponential the
    // quaternion norm equals the actual reference norm everywhere. A
    // full-turn interval need not box all trigonometric components away
    // from zero simultaneously to establish this identity.
    let norm=lift.map(|v|v.reference_norm).or(chain_norm).unwrap_or_else(||norm_sq(quaternion));
    let mut result=inside(norm,1e-24,f64::INFINITY);
    for value in scale{result=result.add(inside(value,f64::MIN_POSITIVE,f64::INFINITY));}
    if let Some(lift)=lift{
        result=result.add(inside((state.coordinate)(lift.coordinate)?,-lift.maximum,lift.maximum));
    }else if chain_norm.is_some(){
        for factor in joint["rotationChain"]["factors"].as_array().ok_or("E_TYPE: actual local chart domains")?{
            let radius=real(&factor["scope"]["maximumRadiusRadians"])?;
            let log=expression::<3>(&factor["log"],state,program,b,c)?;
            let margin=Range::exact(radius).square().sub(norm_sq(log));
            result=result.add(if !margin.defined{Verdict::Unresolved}else if margin.low>0.{Verdict::Proved}
                else if margin.high<=0.{Verdict::Violating}else{Verdict::Unresolved});
        }
    }else if !joint["rotationLog"].is_null(){
        let radius=real(&joint["rotationLogMaximumRadians"])?;
        if radius<=0.||radius>std::f64::consts::PI{
            return Err("E_TYPE: actual admitted single local rotation-log chart radius".into());
        }
        let log=expression::<3>(&joint["rotationLog"],state,program,b,c)?;
        // Do not infer quaternion branch continuity from matching
        // sampled orientations on opposite sides of its logarithm.
        let margin=Range::exact(radius).square().sub(norm_sq(log));
        let chart=if !margin.defined{Verdict::Unresolved}
            else if margin.low>0.{Verdict::Proved}
            else if margin.high<=0.{Verdict::Violating}else{Verdict::Unresolved};
        result=result.add(chart);
    }
    let envelope=&joint["authoredEnvelope"];
    if !envelope.is_null(){
        if envelope["schema"]!="asterion.native-joint-envelope/1"{
            return Err("E_TYPE: unknown authored joint envelope schema".into());
        }
        result=result.add(ranges(&envelope["translationMetres"],translation)?).add(ranges(&envelope["scale"],scale)?);
        if !envelope["rotation"].is_null(){
            let cone=&envelope["rotation"];
            let reference=array::<4>(&cone["referenceQuaternion"])?.map(Range::exact);
            let cutoff=real(&cone["minimumAbsoluteCosHalfAngle"])?;
            let base_norm=norm_sq(reference);
            if !(0. ..=1.).contains(&cutoff)||!base_norm.defined||base_norm.low<=1e-24{
                return Err("E_TYPE: actual joint reference orientation or rotation envelope".into());
            }
            // q and -q represent the same orientation. Compare squared dot
            // against the squared norm product without dividing by the norm.
            let margin=dot(quaternion,reference).square().sub(Range::exact(cutoff).square().mul(norm).mul(base_norm));
            result=result.add(inside(margin,0.,f64::INFINITY));
        }
        if !envelope["swingTwist"].is_null(){result=result.add(swing_twist(&envelope["swingTwist"],quaternion,b,c)?);}
        if !envelope["ellipticalSwing"].is_null(){result=result.add(elliptical_swing(&envelope["ellipticalSwing"],quaternion,b,c)?);}
        result=result.add(velocity_envelope(envelope,joint,quaternion,state,acceleration,program,b,c)?);
        result=result.add(acceleration_envelope(envelope,joint,quaternion,state,acceleration,Some(jerk),program,b,c)?);
    }
    if !joint["hingeLimits"].is_null(){
        // Signed hinge limits are not interchangeable with a quaternion cone.
        // Do not guess through the canonical branch cut.
        let [low,high]=array::<2>(&joint["hingeLimits"])?;
        if low>high{return Err("E_TYPE: actual signed hinge limits".into());}
        result=result.add(verify_hinge(joint,quaternion,[low,high],b,c)?);
    }
    Ok(result)
}

fn verify_hinge(joint:&Value,mut q:[Range;4],limits:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Verdict>{
    if joint["hingeAxis"].is_null()||limits[0] < -std::f64::consts::PI||limits[1]>std::f64::consts::PI{
        return Ok(Verdict::Unresolved);
    }
    let raw=array::<3>(&joint["hingeAxis"])?;
    let raw=raw.map(Range::exact);
    let magnitude=super::interval::sqrt_range(norm_sq(raw),b,c)?;
    if !magnitude.defined||magnitude.low<=0.{return Err("E_TYPE: actual finite nonzero hinge axis".into());}
    if q[3].defined&&q[3].high<0.{q=q.map(Range::neg);}
    if !q[3].defined||q[3].low<=0.{return Ok(Verdict::Unresolved);}
    let axis=raw.map(|v|v.div(magnitude));
    let imaginary=[q[0],q[1],q[2]];
    let axial=dot(imaginary,axis);
    let perpendicular=std::array::from_fn::<_,3,_>(|i|imaginary[i].sub(axial.mul(axis[i])));
    let off_axis=inside(norm_sq(perpendicular).sub(Range::exact(1e-12).mul(norm_sq(q))),f64::NEG_INFINITY,0.);
    if off_axis!=Verdict::Proved{return Ok(off_axis);}
    let angle=super::interval::atan2_range(axial,q[3],b,c)?.mul(Range::exact(2.));
    Ok(inside(angle,limits[0],limits[1]))
}

pub(super) fn verify(program:&Value,inputs:&Value,path:&Path<'_>,start:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(joints)=inputs["collisionGeometry"].get("jointEnvelopes")else{return Ok(None);};
    let joints=joints.as_array().ok_or("E_TYPE: enumerated retained joint envelopes")?;
    let policy=&program["continuous"];
    let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;
    let width=real(&policy["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.{return Err("E_TYPE: bounded joint envelope partition policy".into());}
    b.reserve(bytes(joints.len(),1024)?.checked_add(4096).ok_or("E_LIMIT: joint proof admission")?)?;
    let mut total=Verdict::Proved;
    let mut reports=Vec::new();reports.try_reserve_exact(joints.len())?;
    let mut identities=BTreeSet::new();
    for joint in joints{
        let id=joint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual joint identity")?;
        if !identities.insert(id){return Err("E_BINDING: duplicate derived joint envelope".into());}
        let lift=prepare_rotation_lift(joint,&inputs["collisionGeometry"]["sourceBindings"],id,b,c)?;
        let chain_norm=prepare_rotation_chain(joint,&inputs["collisionGeometry"]["sourceBindings"],id,b,c)?;
        let scratch=bytes(depth+2,32)?;b.reserve(scratch)?;
        let mut pending=Vec::new();pending.try_reserve_exact(depth+2)?;pending.push((0f64,1f64,0usize));
        let mut intervals=Vec::new();let mut used=0usize;let mut result=Verdict::Proved;let mut cursor=0.;
        while let Some((a,z,level))=pending.pop(){
            b.charge(32,c)?;
            let bound=if used==maximum{Verdict::Unresolved}else{
                used+=1;let u=Range::interval(a,z);
                let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(start).add(u.mul(Range::exact(path.dt))))};
                let acceleration=|i|path.acceleration(i,u);
                let jerk=|i|path.jerk(i);
                evaluate_joint(joint,lift,chain_norm,&state,&acceleration,&jerk,program,b,c)?
            };
            if bound==Verdict::Unresolved&&used<maximum&&level<depth&&z-a>width{
                let middle=a+(z-a)*0.5;
                if middle>a&&middle<z{pending.push((middle,z,level+1));pending.push((a,middle,level+1));continue;}
            }
            if a!=cursor||z<=a{return Err("E_INVARIANT: incomplete joint path interval enumeration".into());}
            cursor=z;result=result.add(bound);b.reserve(768)?;
            intervals.push(json!({"parameter":[a,z],"state":bound.text()}));
        }
        if cursor!=1.{return Err("E_INVARIANT: joint interval enumeration did not reach the endpoint".into());}
        total=total.add(result);drop(pending);b.release(scratch);
        reports.push(json!({"joint":id,"state":result.text(),"intervals":intervals,
             "rotationAuthority":if lift.is_some(){"exact-bound-fixed-axis-lift-across-principal-chart"}
                else if chain_norm.is_some(){"exact-ordered-composed-local-charts-with-transported-rates"}else{"native-retained-joint-chart"}}));
    }
    Ok(Some(json!({"state":total.text(),"joints":reports,"scope":"all supplied native joint envelopes on the full retained coordinate path",
        "coverageComplete":true,"independentAuthorityBinding":"native scene playback joint enumeration",
         "accelerationScope":"per-segment analytic second derivatives of actual translation and quaternion paths; no cross-knot impulse or load proof"})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn quaternion_factor_check_binds_both_actual_local_axes_and_bounds_transported_rates(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let program=json!({"maximumExpressionNodes":2048,"maximumExpressionDepth":64,
            "continuous":{"maximumIntervals":128,"maximumDepth":8,"minimumParameterWidth":0.001}});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let coord=|i|json!({"op":"coordinate","index":i});
        let x=[coord(0),constant(0.),constant(0.)];let y=[constant(0.),coord(1),constant(0.)];
        let reference=[constant(0.),constant(0.),constant(0.),constant(1.)];
        let raw=exact_quaternion_product(&exact_quaternion_product(&reference,&exact_log_increment(&x)),&exact_log_increment(&y));
        let mut inputs=json!({"collisionGeometry":{"sourceBindings":[
            {"id":"wrist","kind":"joint","path":"rotation-log-factor","factor":0,"axis":0,"frame":"local","unit":"rad","maximumRadiusRadians":2.5},
            {"id":"wrist","kind":"joint","path":"rotation-log-factor","factor":1,"axis":1,"frame":"local","unit":"rad","maximumRadiusRadians":2.5}],
            "jointEnvelopes":[{"id":"wrist","rawRotation":raw,
                "rotationChain":{"referenceQuaternion":[0.,0.,0.,1.],"factors":[
                    {"scope":{"schema":"asterion.native-local-rotation-factor/1","factor":0,"maximumRadiusRadians":2.5},"log":x},
                    {"scope":{"schema":"asterion.native-local-rotation-factor/1","factor":1,"maximumRadiusRadians":2.5},"log":y}]},
                "scale":[1.,1.,1.],"translation":[0.,0.,0.],
                "authoredEnvelope":{"schema":"asterion.native-joint-envelope/1",
                    "maximumAngularSpeedRadiansPerSecond":2.1,"maximumAngularAccelerationRadiansPerSecondSquared":2.1}}]}});
        let path=Path{previous:&[1.,1.],previous_velocity:&[1.,1.],current:&[2.,2.],current_velocity:&[1.,1.],dt:1.,cubic:true};
        let verified=verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap();
        assert_eq!(verified["state"],"proved");
        assert_eq!(verified["joints"][0]["rotationAuthority"],"exact-ordered-composed-local-charts-with-transported-rates");
        inputs["collisionGeometry"]["sourceBindings"][0]["axis"]=json!(2);
        assert!(verify(&program,&inputs,&path,0.,&mut b,&c).is_err());
    }
    #[test]
    fn actual_unwrapped_rotation_uses_the_bound_joint_coordinate_across_pi(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let program=json!({"maximumExpressionNodes":256,"maximumExpressionDepth":16,
            "continuous":{"maximumIntervals":128,"maximumDepth":8,"minimumParameterWidth":0.001}});
        let coordinate=json!({"op":"coordinate","index":0});
        let half=json!({"op":"mul","args":[{"op":"constant","value":0.5},coordinate]});
        let zero=json!({"op":"constant","value":0.});
        let mut inputs=json!({"collisionGeometry":{"sourceBindings":[{"kind":"joint","id":"wheel","path":"rotation-axis-lift",
            "axis":2,"unit":"rad","frame":"local","maximumAbsRadians":7.}],
            "jointEnvelopes":[{"id":"wheel","rawRotation":[zero,zero,{"op":"sin","args":[half]},{"op":"cos","args":[half]}],
                "rotationLog":[zero,zero,coordinate],"rotationLift":{"scope":{"schema":"asterion.native-joint-axis-lift/1","axis":2,"maximumAbsRadians":7.},
                    "coordinate":coordinate,"referenceQuaternion":[0.,0.,0.,1.]},"scale":[1.,1.,1.],"translation":[0.,0.,0.],
                "authoredEnvelope":{"schema":"asterion.native-joint-envelope/1","maximumAngularSpeedRadiansPerSecond":1.1,
                    "maximumAngularAccelerationRadiansPerSecondSquared":0.1}}]}});
        let path=Path{previous:&[3.],previous_velocity:&[1.],current:&[4.],current_velocity:&[1.],dt:1.,cubic:true};
        let result=verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["joints"][0]["rotationAuthority"],"exact-bound-fixed-axis-lift-across-principal-chart");
        let outside=Path{previous:&[8.],previous_velocity:&[0.],current:&[8.],current_velocity:&[0.],dt:1.,cubic:true};
        assert_eq!(verify(&program,&inputs,&outside,0.,&mut b,&c).unwrap().unwrap()["state"],"violating");
        inputs["collisionGeometry"]["jointEnvelopes"][0]["rawRotation"][2]=json!({"op":"cos","args":[half]});
        assert!(verify(&program,&inputs,&path,0.,&mut b,&c).is_err());
    }
    #[test]
    fn bounded_joint_rotation_detects_an_interior_overshoot_with_legal_endpoints(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let program=json!({"maximumExpressionNodes":256,"maximumExpressionDepth":16,
            "continuous":{"maximumIntervals":1024,"maximumDepth":12,"minimumParameterWidth":0.001}});
        let inputs=json!({"collisionGeometry":{"jointEnvelopes":[{
            "id":"wrist","rawRotation":[0.,0.,{"op":"coordinate","index":0},1.],
            "scale":[1.,1.,1.],"translation":[0.,0.,0.],
            "authoredEnvelope":{"schema":"asterion.native-joint-envelope/1",
                "rotation":{"referenceQuaternion":[0.,0.,0.,1.],"minimumAbsoluteCosHalfAngle":0.9}}
        }]}});
        let path=Path{previous:&[0.],previous_velocity:&[4.],current:&[0.],current_velocity:&[-4.],dt:1.,cubic:true};
        let result=verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"violating");
        assert_eq!(result["coverageComplete"],true);
        let resting=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:true};
        let result=verify(&program,&inputs,&resting,0.,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"proved");
    }
}

#[cfg(test)]
mod anatomical_envelope_tests{
    use super::*;
    #[test]
    fn actual_quaternion_acceleration_differs_from_raw_linear_coordinate_acceleration(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[1.],
            current_velocity:&[0.],dt:1.,cubic:false};
        let u=Range::exact(1.);
        let position=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
        let acceleration=|i|path.acceleration(i,u);
        let state=State{coordinate:&position,velocity:&velocity,time:Some(u)};
        let joint=json!({"rawRotation":[0.,0.,{"op":"coordinate","index":0},1.],"translation":[0.,0.,0.]});
        let q=[Range::exact(0.),Range::exact(0.),Range::exact(1.),Range::exact(1.)];
        assert_eq!(acceleration(0).unwrap().low,0.);
        let permissive=json!({"maximumAngularAccelerationRadiansPerSecondSquared":1.1});
        let strict=json!({"maximumAngularAccelerationRadiansPerSecondSquared":0.9});
        assert!(acceleration_envelope(&permissive,&joint,q,&state,&acceleration,None,&json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8}),&mut b,&c).unwrap()==Verdict::Proved);
        assert!(acceleration_envelope(&strict,&joint,q,&state,&acceleration,None,&json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8}),&mut b,&c).unwrap()==Verdict::Violating);
    }

    #[test]
    fn derived_joint_envelope_applies_to_between_key_physical_translation_acceleration(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[1.],
            current_velocity:&[0.],dt:1.,cubic:true};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":128,"maximumDepth":8,"minimumParameterWidth":0.001}});
        let mut inputs=json!({"collisionGeometry":{"jointEnvelopes":[{"id":"wrist",
            "rawRotation":[0.,0.,0.,1.],"translation":[{"op":"coordinate","index":0},0.,0.],
            "scale":[1.,1.,1.],"authoredEnvelope":{"schema":"asterion.native-joint-envelope/1",
                "maximumTranslationAccelerationMetresPerSecondSquared":3.}}]}});
        assert_eq!(verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap()["state"],"violating");
        inputs["collisionGeometry"]["jointEnvelopes"][0]["authoredEnvelope"]["maximumTranslationAccelerationMetresPerSecondSquared"]=json!(7.);
        assert_eq!(verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap()["state"],"proved");
    }

    #[test]
    fn chart_checks_actual_between_key_excursions_and_signed_one_axis_velocity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let program=json!({"maximumExpressionNodes":128,"maximumExpressionDepth":12,
            "continuous":{"maximumIntervals":128,"maximumDepth":8,"minimumParameterWidth":0.001}});
        let mut inputs=json!({"collisionGeometry":{"jointEnvelopes":[{"id":"log-joint","rawRotation":[0.,0.,0.,1.],
            "translation":[0.,0.,0.],"scale":[1.,1.,1.],"rotationLog":[{"op":"coordinate","index":0},0.,0.],
            "rotationLogMaximumRadians":1.,"authoredEnvelope":{"schema":"asterion.native-joint-envelope/1",
                "maximumAngularSpeedRadiansPerSecond":2.}}]}});
        let q0=[0.];let q1=[0.5];let v=[0.];
        let linear=Path{previous:&q0,previous_velocity:&v,current:&q1,current_velocity:&v,dt:1.,cubic:false};
        assert_eq!(verify(&program,&inputs,&linear,0.,&mut b,&c).unwrap().unwrap()["state"],"proved");
        inputs["collisionGeometry"]["jointEnvelopes"][0]["authoredEnvelope"]["maximumAngularSpeedRadiansPerSecond"]=json!(0.1);
        assert_eq!(verify(&program,&inputs,&linear,0.,&mut b,&c).unwrap().unwrap()["state"],"violating");
        inputs["collisionGeometry"]["jointEnvelopes"][0]["authoredEnvelope"]=Value::Null;
        let outside=Path{previous:&q0,previous_velocity:&[8.],current:&q0,current_velocity:&[-8.],dt:1.,cubic:true};
        assert_eq!(verify(&program,&inputs,&outside,0.,&mut b,&c).unwrap().unwrap()["state"],"violating");
    }
    #[test]
    fn generalized_chart_acceleration_bound_cannot_turn_an_inconclusive_upper_bound_into_violation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let coordinate=|_:usize|Ok(Range::exact(0.));
        let velocity=|_:usize|Ok(Range::exact(0.25));
        let acceleration=|_:usize|Ok(Range::exact(0.125));
        let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(0.))};
        let joint=json!({"rotationLog":[{"op":"coordinate","index":0},{"op":"coordinate","index":1},0.]});
        let q=[Range::exact(0.),Range::exact(0.),Range::exact(0.),Range::exact(1.)];
        let high=json!({"maximumAngularAccelerationRadiansPerSecondSquared":0.3});
        let low=json!({"maximumAngularAccelerationRadiansPerSecondSquared":0.1});
        assert!(acceleration_envelope(&high,&joint,q,&state,&acceleration,None,&json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8}),&mut b,&c).unwrap()==Verdict::Proved);
        assert!(acceleration_envelope(&low,&joint,q,&state,&acceleration,None,&json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8}),&mut b,&c).unwrap()==Verdict::Unresolved);
    }
    #[test]
    fn actual_nonlinear_translation_with_stationary_endpoint_acceleration_is_not_certified_inside(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[1.],
            current_velocity:&[1.],dt:1.,cubic:false};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":192,"maximumDepth":9,"minimumParameterWidth":0.001}});
        let arc=json!({"op":"sin","args":[{"op":"mul","args":[std::f64::consts::PI,{"op":"coordinate","index":0}]}]});
        let mut inputs=json!({"collisionGeometry":{"jointEnvelopes":[{"id":"wrist",
            "rawRotation":[0.,0.,0.,1.],"translation":[arc,0.,0.],"scale":[1.,1.,1.],
            "authoredEnvelope":{"schema":"asterion.native-joint-envelope/1",
                "maximumTranslationSpeedMetresPerSecond":4.,"maximumTranslationAccelerationMetresPerSecondSquared":9.}}]}});
        assert_eq!(verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap()["state"],"violating");
        inputs["collisionGeometry"]["jointEnvelopes"][0]["authoredEnvelope"]["maximumTranslationAccelerationMetresPerSecondSquared"]=json!(11.);
        assert_eq!(verify(&program,&inputs,&path,0.,&mut b,&c).unwrap().unwrap()["state"],"proved");
    }
    #[test]
    fn analytic_quaternion_rate_uses_the_second_derivative_of_actual_trigonometric_source(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let q=|_:usize|Ok(Range::exact(0.5));
        let dq=|_:usize|Ok(Range::exact(1.));
        let ddq=|_:usize|Ok(Range::exact(0.));
        let state=State{coordinate:&q,velocity:&dq,time:Some(Range::exact(0.5))};
        let t=json!({"op":"coordinate","index":0});
        let half=json!({"op":"mul","args":[0.5,{"op":"mul","args":[t,t]}]});
        let joint=json!({"rawRotation":[0.,0.,{"op":"sin","args":[half]},{"op":"cos","args":[half]}]});
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8});
        let (q,_,_)=observed_expression::<4>(&joint["rawRotation"],&state,&ddq,None,&program,&mut b,&c).unwrap().unwrap();
        let permissive=json!({"maximumAngularAccelerationRadiansPerSecondSquared":2.1});
        let strict=json!({"maximumAngularAccelerationRadiansPerSecondSquared":1.9});
        assert!(acceleration_envelope(&permissive,&joint,q,&state,&ddq,None,&program,&mut b,&c).unwrap()==Verdict::Proved);
        assert!(acceleration_envelope(&strict,&joint,q,&state,&ddq,None,&program,&mut b,&c).unwrap()==Verdict::Violating);
    }
    #[test]
    fn relative_swing_and_twist_are_independently_admitted_and_quaternion_sign_invariant(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let profile=json!({"referenceQuaternion":[0.,0.,0.,1.],"axisInReferenceFrame":[0.,0.,1.],
            "twistRadians":[-0.2,0.2],"minimumSwingCosHalfAngle":0.99});
        let mut observe=|q:[f64;4]|swing_twist(&profile,q.map(Range::exact),&mut b,&c).unwrap();
        assert_eq!(observe([0.02,0.,0.03,1.]).text(),"proved");
        assert_eq!(observe([-0.02,0.,-0.03,-1.]).text(),"proved");
        assert_eq!(observe([0.25,0.,0.,1.]).text(),"violating");
        assert_eq!(observe([0.,0.,0.25,1.]).text(),"violating");
    }
}

#[cfg(test)]
mod wp04_directional_joint_source_tests{
    use super::*;
    #[test]
    fn anisotropic_native_joint_envelope_distinguishes_swing_directions(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let profile=json!({"referenceQuaternion":[0,0,0,1],"axisInReferenceFrame":[0,0,1],
            "majorDirectionInReferenceFrame":[1,0,0],"maximumSwingTangents":[0.5,0.1]});
        let a=[0.,0.15,0.,1.].map(Range::exact);let z=[0.15,0.,0.,1.].map(Range::exact);
        assert!(elliptical_swing(&profile,a,&mut b,&c).unwrap()==Verdict::Proved);
        assert!(elliptical_swing(&profile,a.map(Range::neg),&mut b,&c).unwrap()==Verdict::Proved);
        assert!(elliptical_swing(&profile,z,&mut b,&c).unwrap()==Verdict::Violating);
    }

    #[test]
    fn joint_angular_speed_is_not_computed_from_radial_quaternion_derivative(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let coordinate=|i:usize|Ok(Range::exact([0.,0.,0.,1.,0.][i]));
        let velocity=|i:usize|Ok(Range::exact([0.,0.,1.,100.,3.][i]));
        let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(0.))};
        let joint=json!({"rawRotation":(0..4).map(|i|json!({"op":"coordinate","index":i})).collect::<Vec<_>>(),
            "translation":[{"op":"coordinate","index":4},0,0]});
        let q=[0.,0.,0.,1.].map(Range::exact);
        let mut envelope=json!({"maximumAngularSpeedRadiansPerSecond":2.01,"maximumTranslationSpeedMetresPerSecond":3.01});
        assert!(velocity_envelope(&envelope,&joint,q,&state,&|_|Ok(Range::exact(0.)),
            &json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8}),&mut b,&c).unwrap()==Verdict::Proved);
        envelope["maximumAngularSpeedRadiansPerSecond"]=json!(1.99);
        assert!(velocity_envelope(&envelope,&joint,q,&state,&|_|Ok(Range::exact(0.)),
            &json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8}),&mut b,&c).unwrap()==Verdict::Violating);
    }
}
