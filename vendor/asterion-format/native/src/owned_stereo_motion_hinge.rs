//! Reconstruct real scalar hinge samples from two separately pinned original
//! camera observations. Observers select locators but cannot supply angles;
//! all metric rays, arm checks and unwrapped coordinates come from the originals.
use super::{add,cross,dot,finite_row,length,real,scale,sub,Budget,Camera,Result,V3};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

type Clock=(i128,i128);
fn reduced(n:i128,d:i128)->Clock{
    let (mut a,mut z)=(n.abs(),d);
    while z!=0{(a,z)=(z,a%z);}
    (n/a,d/a)
}
fn clock(v:&Value)->Result<Clock>{
    if let Some(x)=v.as_f64().filter(|x|x.is_finite()&&x.abs()<=1.0e12){
        if x==0.{return Ok((0,1));}
        let bits=x.abs().to_bits();let exponent=((bits>>52)as i32)-1023-52;
        if bits>>52==0{return Err("E_LIMIT: subnormal original phase clock".into());}
        let fraction=(bits&((1u64<<52)-1))|(1u64<<52);
        let shift=fraction.trailing_zeros();
        let mantissa=i128::from(fraction>>shift);
        let signed=if x<0.{-mantissa}else{mantissa};
        let exponent=exponent+shift as i32;
        if exponent>=0{return Ok((signed.checked_shl(exponent as u32).ok_or("E_LIMIT: original time numerator")?,1));}
        if exponent< -62{return Err("E_LIMIT: original clock requires a bounded dyadic denominator or measured rational clock".into());}
        return Ok((signed,1i128<<exponent.unsigned_abs()));
    }
    let (a,z)=if let Some(row)=v.as_array().filter(|row|row.len()==2){(&row[0],&row[1])}else{(&v["numerator"],&v["denominator"])};
    let n=a.as_i64().filter(|v|v.unsigned_abs()<=1<<53).ok_or("E_EVIDENCE: exact original stereo clock numerator")?;
    let d=z.as_u64().filter(|v|*v>0&&*v<=1<<53).ok_or("E_EVIDENCE: exact original stereo clock denominator")?;
    Ok(reduced(i128::from(n),i128::from(d)))
}
fn triangulate(a:Camera,z:Camera,u:[f64;2],v:[f64;2],minimum:f64,gap:f64,pixels:f64)->Result<V3>{
    let d=a.ray(u[0],u[1]);let e=z.ray(v[0],v[1]);
    let (dn,en)=(length(d),length(e));
    if dn<=0.||en<=0.||!dn.is_finite()||!en.is_finite(){return Err("E_EVIDENCE: actual nonzero original stereo hinge rays".into());}
    let d=scale(d,dn.recip());let e=scale(e,en.recip());
    let o=sub(z.origin,a.origin);
    let common=dot(d,e);
    let determinant=1.-common*common;
    if determinant<minimum*minimum||!determinant.is_finite(){return Err("E_UNIDENTIFIED: original hinge triangulation ray leverage".into());}
    let (q,w)=(dot(d,o),dot(e,o));
    let forward=(q-common*w)/determinant;let other=(common*q-w)/determinant;
    if forward<=0.||other<=0.||!forward.is_finite()||!other.is_finite(){
        return Err("E_EVIDENCE: triangulated original hinge sample must be visible to both actual cameras".into());
    }
    let left=add(a.origin,scale(d,forward));
    let right=add(z.origin,scale(e,other));
    if length(sub(left,right))>gap{return Err("E_UNACCEPTED: calibrated original hinge rays disagree".into());}
    let midpoint=scale(add(left,right),0.5);
    let l=a.project(midpoint).ok_or("E_UNACCEPTED: original hinge left camera does not reopen")?;
    let r=z.project(midpoint).ok_or("E_UNACCEPTED: original hinge right camera does not reopen")?;
    if (l[0]-u[0]).hypot(l[1]-u[1]).max((r[0]-v[0]).hypot(r[1]-v[1]))>pixels{
        return Err("E_UNACCEPTED: actual reprojected hinge marker differs from its calibrated observation".into());
    }
    Ok(midpoint)
}
fn observed_world_point(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let chart=&request["chart"];
    let role=chart["featureRole"].as_str().filter(|x|!x.is_empty()&&x.len()<=128)
        .ok_or("E_EVIDENCE: exact original stereo material point role")?;
    if chart["geometricAuthority"]!="independently-calibrated-original-stereo-world-frame"||
        chart["clockAuthority"]!="actual-original-camera-clock-calibration"||
        chart["frame"].as_str().is_none_or(str::is_empty){
        return Err("E_EVIDENCE: signed metric point trajectory and original-clock calibration".into());
    }
    let gauge=clock(&chart["secondsPerClockUnit"])?;
    let coordinates=chart["clockField"].as_str().filter(|s|matches!(*s,"time"|"phase"))
        .ok_or("E_EVIDENCE: exact original material-point clock field")?;
    let reference=finite_row::<3>(&chart["referenceMetres"])?;
    let sigma=real(&chart["positionMeasurementSigmaMetres"])?;
    let gap=real(&policy["maximumRayGapMetres"])?;
    let leverage=real(&policy["minimumTriangulationSine"])?;
    let reprojection=real(&policy["maximumReprojectionPixels"])?;
    if gauge.0<=0||sigma<gap||sigma>real(&policy["maximumPositionSigmaMetres"])?||gap<=0.||reprojection<=0.||leverage<=0.||leverage>=1.{
        return Err("E_TYPE: bounded measured point uncertainty, synchronized camera units and independent metrology".into());
    }
    let views=request["views"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: two actual camera recordings")?;
    if views[0]["sourceRoot"]==views[1]["sourceRoot"]||views[0]["sourceSha256"]==views[1]["sourceSha256"]{
        return Err("E_EVIDENCE: measured world-point Motion requires two distinct originals".into());
    }
    let left=Camera::new(&views[0]["projection"])?;let right=Camera::new(&views[1]["projection"])?;
    if length(sub(left.origin,right.origin))<real(&policy["minimumBaselineMetres"])?{
        return Err("E_UNIDENTIFIED: actual world-point stereo baselines are indistinguishable".into());
    }
    let min=policy["minimumTrackSamples"].as_u64().ok_or("E_TYPE: original stereo point observation floor")?;
    let mx=policy["maximumObservations"].as_u64().ok_or("E_TYPE: original stereo point observation ceiling")?;
    let a=views[0]["frames"].as_array().filter(|v|(min..=mx).contains(&(v.len()as u64))).ok_or("E_EVIDENCE: bounded original point frames")?;
    let z=views[1]["frames"].as_array().filter(|v|v.len()==a.len()).ok_or("E_EVIDENCE: original point clocks have different extents")?;
    b.reserve(u64::try_from(a.len())?.checked_mul(1024).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: actual world-point track")?)?;
    let mut previous:Option<Clock>=None;
    let mut observed=0u64;
    let mut samples=Vec::with_capacity(a.len());
    for (x,y) in a.iter().zip(z){
        b.charge(896,c)?;
        let time=clock(&x[coordinates])?;
        if clock(&y[coordinates])?!=time||time.0<0||(coordinates=="phase"&&time.0>time.1)||
            previous.is_some_and(|p|time.0*p.1<=p.0*time.1){
            return Err("E_EVIDENCE: both complete visible original point clocks must align exactly".into());
        }
        let scaled=reduced(time.0.checked_mul(gauge.0).ok_or("E_LIMIT: physical point clock numerator")?,
            time.1.checked_mul(gauge.1).ok_or("E_LIMIT: physical point clock denominator")?);
        let exact=json!({"numerator":i64::try_from(scaled.0)?,"denominator":i64::try_from(scaled.1)?});
        previous=Some(time);
        let original_coordinate=|row:&Value|->Result<Option<[f64;2]>>{
            let value=&row["points"][role];if value.is_null(){Ok(None)}else{Ok(Some(finite_row::<2>(value)?))}
        };
        let point=match (original_coordinate(x)?,original_coordinate(y)?){
            (Some(p),Some(q))=>Some(sub(triangulate(left,right,p,q,leverage,gap,reprojection)?,reference)),
            _=>None,
        };
        if point.is_some(){observed+=1;}
        samples.push(json!({"time":exact,"value":point.unwrap_or([0.;3]),"visible":([point.is_some();3]),"sigma":sigma}));
    }
    if min<3||observed<min{return Err("E_EVIDENCE: insufficient simultaneously observed raw material-point geometry".into());}
    Ok(json!({"samples":samples,"phaseOrigin":samples.first().ok_or("E_EVIDENCE: original point clock origin")?["time"],
        "sourceRoots":[views[0]["sourceRoot"],views[1]["sourceRoot"]],"sourceSha256":[views[0]["sourceSha256"],views[1]["sourceSha256"]],
        "state":"actual-observed-stereo-world-point","forceEvidence":false,"canonicalMutation":false,"observedSamples":observed,
        "trackedOriginalRole":role,"occludedOriginalSamples":a.len()as u64-observed,"hiddenTrajectoryObserved":false}))
}

#[path="owned_stereo_motion_orientation.rs"]mod orientation;
pub(crate) fn observe(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let chart=&request["chart"];
    if chart["schema"]=="asterion.native-stereo-local-orientation-chart/1"{return orientation::observe(request,policy,b,c);}
    if chart["schema"]=="asterion.native-stereo-world-point-chart/1"{return observed_world_point(request,policy,b,c);}
    if chart["schema"]!="asterion.native-stereo-hinge-chart/1"||chart["geometricAuthority"]!="independently-measured-hinge-frame-and-arms"||
        chart["clockAuthority"]!="actual-original-camera-clock-calibration"||
        chart["frame"].as_str().is_none_or(str::is_empty){
        return Err("E_EVIDENCE: actual signed metric and clock gauge for original stereo Motion".into());
    }
    let coordinates=chart["clockField"].as_str().filter(|s|matches!(*s,"time"|"phase"))
        .ok_or("E_EVIDENCE: actual original hinge clock field")?;
    let delta=clock(&chart["secondsPerClockUnit"])?;
    if delta.0<=0{return Err("E_EVIDENCE: positive original Motion clock gauge".into());}
    let f=finite_row::<3>(&chart["frameBasis"]["forward"])?;
    let l=finite_row::<3>(&chart["frameBasis"]["lateral"])?;
    let n=finite_row::<3>(&chart["frameBasis"]["normal"])?;
    let arms=finite_row::<2>(&chart["armLengthsMetres"])?;
    let (moving_reference,moving_plane)=match chart["referenceMode"].as_str(){
        Some("observed-first-arm")=>(true,false),
        Some("observed-first-arm-moving-plane")=>(true,true),
        Some("fixed-calibrated-forward")=>(false,false),
        None if chart["referenceMode"].is_null()=>(false,false),
        _=>return Err("E_TYPE: actual measured hinge reference mode".into()),
    };
    let gap=real(&policy["maximumRayGapMetres"])?;
    let reprojection=real(&policy["maximumReprojectionPixels"])?;
    let tolerance=real(&policy["maximumArmErrorMetres"])?;
    let leverage=real(&policy["minimumTriangulationSine"])?;
    let swing=real(&policy["maximumUnaliasedAnglePerKnot"])?;
    let axis_length=if moving_plane{let span=real(&chart["axisMarkerDistanceMetres"])?;
        if span<4.*tolerance{return Err("E_UNIDENTIFIED: actual hinged axis marker is too close to distinguish its direction".into());}
        Some(span)
    }else{None};
    let sigma=real(&chart["angularMeasurementSigmaRad"])?;
    if (dot(cross(f,l),n)-1.).abs()>1.0e-7||
        [f,l,n].into_iter().any(|v|(dot(v,v)-1.).abs()>1.0e-7)||
        [dot(f,l),dot(f,n),dot(l,n)].into_iter().any(|v|v.abs()>1.0e-7)||
        arms.iter().any(|v|*v<=0.||*v<4.*tolerance)||gap<=0.||reprojection<=0.||tolerance<=0.||
        !(0. ..1.).contains(&leverage)||leverage==0.||swing<=0.||swing>=std::f64::consts::PI||
        sigma<=0.||sigma>real(&policy["maximumAngularSigmaRad"])?||sigma<(gap/arms[1]).atan(){
        return Err("E_TYPE: bounded measured hinge frame, ray error, uncertainty and arm resolution".into());
    }
    let views=request["views"].as_array().filter(|v|v.len()==2)
        .ok_or("E_EVIDENCE: exact two independently recorded stereo originals")?;
    if views[0]["sourceRoot"]==views[1]["sourceRoot"]||views[0]["sourceSha256"]==views[1]["sourceSha256"]{
        return Err("E_EVIDENCE: stereo Motion inputs cannot share an original occurrence".into());
    }
    struct RelativeRest{clock:Clock,forward:V3,axis:V3,reference:f64}
    let fixed_binding=if request["requireFixedHingeBinding"]==true{
        let a=&views[0]["fixedHingeBinding"];let z=&views[1]["fixedHingeBinding"];
        let fields=a.as_object().ok_or("E_EVIDENCE: exact original fixed-hinge chart fields")?;
        let relative=a["schema"]=="asterion.native-relative-joint-source-chart/1";
        let wrong_reference=if relative{!moving_reference||!moving_plane}else{moving_reference||moving_plane};
        if a!=z||a["frame"]!=chart["frame"]||wrong_reference{
            return Err("E_EVIDENCE: both signed camera originals must bind the same fixed component or joint and stationary metrology chart".into());
        }
        let axis=finite_row::<3>(&a["axis"])?;let pivot=finite_row::<3>(&a["pivot"])?;
        let max=real(&a["maximumPivotErrorMetres"])?;
        if length(sub(axis,n))>1.0e-9||max<gap||max>tolerance{
            return Err("E_UNACCEPTED: signed fixed-hinge axis or pivot envelope disagrees with the calibrated acquisition chart".into());
        }
        let valid_id=|v:&Value|v.as_str().is_some_and(|s|!s.is_empty()&&s.len()<=512);
        let mut relative_rest=None;
        let domain=match a["schema"].as_str(){
            Some("asterion.native-fixed-hinge-source-chart/1") if fields.len()==7
                && fields.keys().all(|key|matches!(key.as_str(),"schema"|"authority"|"frame"|"component"|"axis"|"pivot"|"maximumPivotErrorMetres"))
                && a["authority"]=="independently-measured-fixed-component-hinge"&&valid_id(&a["component"])=>{
                json!({"quantity":"component-hinge-angle","axis":a["axis"],"pivot":a["pivot"],"component":a["component"]})
            },
            Some("asterion.native-fixed-joint-source-chart/1") if fields.len()==8
                && fields.keys().all(|key|matches!(key.as_str(),"schema"|"authority"|"frame"|"joint"|"axis"|"pivot"|"maximumPivotErrorMetres"|"referenceAngleRadians"))
                && a["authority"]=="independently-measured-fixed-skeleton-joint"&&valid_id(&a["joint"])=>{
                // The camera gauge measures absolute angle from its forward
                // axis. Reference angle declares what measured angle
                // corresponds to the receiver's retained rest pose.
                let reference=real(&a["referenceAngleRadians"])?;
                if reference.abs()>std::f64::consts::PI{
                    return Err("E_EVIDENCE: original joint rest reference must lie on the calibrated principal branch".into());
                }
                json!({"quantity":"joint-hinge-angle","axis":a["axis"],"pivot":a["pivot"],
                    "joint":a["joint"],"referenceAngleRadians":reference,"maximumPivotErrorMetres":max})
            },
            Some("asterion.native-relative-joint-source-chart/1") if fields.len()==10
                && fields.keys().all(|key|matches!(key.as_str(),"schema"|"authority"|"frame"|"joint"|"axis"|"pivot"|"maximumPivotErrorMetres"|"referenceAngleRadians"|"restTime"|"restParentForward"))
                && a["authority"]=="independently-measured-parent-relative-skeleton-joint"&&valid_id(&a["joint"])=>{
                let reference=real(&a["referenceAngleRadians"])?;
                let rest_clock=clock(&a["restTime"])?;
                let forward=finite_row::<3>(&a["restParentForward"])?;
                if reference.abs()>std::f64::consts::PI||rest_clock.0<0||
                    (dot(forward,forward)-1.).abs()>1.0e-7||dot(forward,axis).abs()>1.0e-7{
                    return Err("E_EVIDENCE: valid separate native joint rest angle, forward and exact acquisition clock required".into());
                }
                relative_rest=Some(RelativeRest{clock:rest_clock,forward,axis,reference});
                json!({"quantity":"relative-joint-hinge-angle","axis":a["axis"],"pivot":a["pivot"],
                    "joint":a["joint"],"referenceAngleRadians":reference,"maximumPivotErrorMetres":max,
                    "restParentForward":a["restParentForward"],"restParentLengthMetres":arms[0],
                    "maximumRestParentGeometryErrorMetres":tolerance})
            },
            _=>return Err("E_EVIDENCE: exact signed original component or skeleton joint binding".into()),
        };
        Some((pivot,max,domain,relative_rest))
    }else{None};
    let mut maximum_pivot_error=0.0f64;
    let mut relative_branch_shift=None;
    let a=Camera::new(&views[0]["projection"])?;let z=Camera::new(&views[1]["projection"])?;
    if length(sub(a.origin,z.origin))<real(&policy["minimumBaselineMetres"])?{
        return Err("E_EVIDENCE: actual original camera centers must be separately resolved".into());
    }
    let maximum=policy["maximumObservations"].as_u64().ok_or("E_TYPE: stereo hinge observation extent")?;
    let min=policy["minimumTrackSamples"].as_u64().ok_or("E_TYPE: stereo hinge sample floor")?;
    let view_rows=|i:usize|views[i]["frames"].as_array().filter(|v|v.len()as u64>=min&&v.len()as u64<=maximum)
        .ok_or("E_EVIDENCE: actual bounded original hinge frame series");
    let left=view_rows(0)?;let right=view_rows(1)?;
    if min<3||left.len()!=right.len(){return Err("E_EVIDENCE: independently observed camera clocks need the complete aligned hinge series".into());}
    b.reserve(u64::try_from(left.len())?.checked_mul(768).and_then(|n|n.checked_add(8192))
        .ok_or("E_LIMIT: actual observed stereo hinge output and source pin residency")?)?;
    let mut previous_clock:Option<Clock>=None;
    let mut previous_visible:Option<(Clock,f64)>=None;
    let mut missing=0usize;let mut gap_since_last=false;
    let mut output=Vec::with_capacity(left.len());
    for (x,y) in left.iter().zip(right){
        b.charge(2500,c)?;
        let raw=clock(&x[coordinates])?;
        if clock(&y[coordinates])?!=raw||(coordinates=="phase"&&(raw.0<0||raw.0>raw.1)){
            return Err("E_EVIDENCE: actual coobserved original camera times must agree".into());
        }
        if raw.0<0||previous_clock.is_some_and(|last|raw.0*last.1<=last.0*raw.1){
            return Err("E_EVIDENCE: strictly ordered exact original stereo Motion clock".into());
        }
        previous_clock=Some(raw);
        let time=reduced(raw.0.checked_mul(delta.0).ok_or("E_LIMIT: original calibrated stereo time numerator")?,
            raw.1.checked_mul(delta.1).ok_or("E_LIMIT: original calibrated stereo time denominator")?);
        let exact_time=json!({"numerator":i64::try_from(time.0)?,"denominator":i64::try_from(time.1)?});
        if ["root","hinge","tip"].into_iter().any(|key|x[key].is_null()||y[key].is_null())||
            moving_plane&&(x["axis"].is_null()||y["axis"].is_null()){
            missing+=1;gap_since_last|=previous_visible.is_some();
            output.push(json!({"time":exact_time,"value":[0.0],"visible":[false],"sigma":sigma,
                "availability":"unobserved-original-marker","placeholderNotAValueOrObservation":true}));
            continue;
        }
        let point=|key:&str|triangulate(a,z,finite_row::<2>(&x[key])?,finite_row::<2>(&y[key])?,leverage,gap,reprojection);
        let root=point("root")?;let hinge=point("hinge")?;let tip=point("tip")?;
        if let Some((fixed,tolerance,_,None))=fixed_binding.as_ref(){
            let error=length(sub(hinge,*fixed));
            if !error.is_finite()||error>*tolerance{
                return Err("E_UNACCEPTED: actual visible original hinge marker leaves the independently signed stationary pivot".into());
            }
            maximum_pivot_error=maximum_pivot_error.max(error);
        }
        let (first,second)=(sub(hinge,root),sub(tip,hinge));
        let axis=if let Some(span)=axis_length{
            let p=sub(point("axis")?,hinge);let size=length(p);
            if !size.is_finite()||size<=0.||(size-span).abs()>tolerance{
                return Err("E_UNACCEPTED: actual original hinge-axis attachment did not retain its calibrated metric distance".into());
            }
            scale(p,size.recip())
        }else{n};
        if [first,second].into_iter().zip(arms).any(|(v,len)|
            (length(v)-len).abs()>tolerance||dot(axis,v).abs()>tolerance)||
            !moving_reference&&(dot(f,first)<=0.||dot(l,first).abs()>tolerance){
            return Err("E_UNACCEPTED: triangulated original edge does not match the independently calibrated hinge chart".into());
        }
        let mut angle=if moving_reference{
            // The proximal arm can move and rotate in its calibrated plane.
            // Use independently triangulated directions at this acquired
            // clock; neither world yaw nor the base translation becomes a
            // fictitious motion of the hinge.
            let proximal=sub(first,scale(axis,dot(axis,first)));
            let distal=sub(second,scale(axis,dot(axis,second)));
            dot(axis,cross(proximal,distal)).atan2(dot(proximal,distal))
        }else{dot(l,second).atan2(dot(f,second))};
        if let Some((before,last))=previous_visible{
            angle+=( (last-angle)/std::f64::consts::TAU).round()*std::f64::consts::TAU;
            let angular_distance=(angle-last).abs()+2.*sigma;
            if angular_distance>swing{
                return Err("E_UNIDENTIFIED: original Motion hinge branch changes faster than its measured clock".into());
            }
            if gap_since_last{
                let rate=real(&chart["independentlyBoundedAngularSpeedRadPerSecond"])?;
                let phase_distance=(raw.0*before.1-before.0*raw.1)as f64/(raw.1*before.1)as f64;
                let maximum=rate*phase_distance*(delta.0 as f64/delta.1 as f64);
                if rate<=0.||!maximum.is_finite()||maximum+2.*sigma>=swing||angular_distance>maximum+4.*sigma{
                    return Err("E_UNIDENTIFIED: independently bounded Motion clock cannot disambiguate a hidden hinge revolution".into());
                }
            }
        }
        if let Some((pivot,maximum,_,Some(rest)))=fixed_binding.as_ref(){
            if raw==rest.clock{
                let error=length(sub(hinge,*pivot));
                let span=axis_length.ok_or("E_EVIDENCE: relative joint needs the actual moving axis marker")?;
                let shift=((rest.reference-angle)/std::f64::consts::TAU).round()*std::f64::consts::TAU;
                if error>*maximum||length(sub(axis,rest.axis))>2.*gap/span||
                    dot(rest.forward,first)<=0.||length(cross(rest.forward,first))>tolerance||
                    (angle+shift-rest.reference).abs()>2.*sigma{
                    return Err("E_UNACCEPTED: actual original registered rest parent frame and neutral angle disagree".into());
                }
                maximum_pivot_error=error;
                relative_branch_shift=Some(shift);
            }
        }
        gap_since_last=false;
        previous_visible=Some((raw,angle));
        output.push(json!({"time":exact_time,"value":[angle],"visible":[true],"sigma":sigma}));
    }
    if ((output.len()-missing)as u64)<min{
        return Err("E_EVIDENCE: too few independently observed original stereo hinge samples".into());
    }
    if fixed_binding.as_ref().is_some_and(|(_,_,_,rest)|rest.is_some()){
        let shift=relative_branch_shift.ok_or("E_EVIDENCE: independently signed original relative joint rest clock was not observed")?;
        if shift!=0.{
            for row in &mut output{
                b.charge(96,c)?;
                if row["visible"][0]==true{row["value"][0]=json!(real(&row["value"][0])?+shift);}
            }
        }
    }
    Ok(json!({"samples":output,"phaseOrigin":output.first().ok_or("E_EVIDENCE: actual first original hinge frame")?["time"],
        "sourceRoots":[views[0]["sourceRoot"],views[1]["sourceRoot"]],"sourceSha256":[views[0]["sourceSha256"],views[1]["sourceSha256"]],
        "state":"actual-observed-stereo-hinge","occludedOriginalSamples":missing,
        "fixedHingeDomain":fixed_binding.as_ref().map(|(_,_,domain,_)|domain),
        "fixedHingeWitness":fixed_binding.as_ref().map(|(_,tolerance,domain,rest)|json!({
            "state":if rest.is_some(){"verified-original-relative-joint-binding"}else{"verified-original-fixed-hinge-binding"},"domain":domain,"frame":chart["frame"],
            "originalRoots":[views[0]["sourceRoot"],views[1]["sourceRoot"]],
            "originalSha256":[views[0]["sourceSha256"],views[1]["sourceSha256"]],
            "observedPivotResidualMetres":maximum_pivot_error,"maximumPivotErrorMetres":tolerance,
            "visiblePivotObservations":if rest.is_some(){1}else{output.len()-missing},"occludedPivotProved":false,
            "restParentCoobserved":rest.is_some(),"worldPivotStationary":rest.is_none()})),
        "usedActualMovingProximalArmReference":moving_reference,"usedActualMovingAxisMarker":moving_plane,"hiddenTrajectoryObserved":false,
        "forceEvidence":false,"canonicalMutation":false}))
}


#[cfg(test)]
mod future_calibrated_stereo_hinge_source{
    use super::*;
    #[test]
    fn original_visible_material_point_yields_owned_metric_motion_without_filling_gaps(){
        let a=json!([[200.,0.,80.,0.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let z=json!([[200.,0.,80.,-40.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let positions=|camera:Camera| (0..5).map(|i|{
            let p=[0.1*f64::from(i),0.05,2.];
            json!({"time":[i,10],"points":{"actual-material-mark":if i==2{None}else{camera.project(p)}}})
        }).collect::<Vec<_>>();
        let request=json!({"chart":{"schema":"asterion.native-stereo-world-point-chart/1","frame":"bench-metric",
            "geometricAuthority":"independently-calibrated-original-stereo-world-frame","clockAuthority":"actual-original-camera-clock-calibration",
            "clockField":"time","secondsPerClockUnit":[1,1],"positionMeasurementSigmaMetres":0.001,
            "referenceMetres":[0.,0.05,2.],"featureRole":"actual-material-mark"},
            "views":[{"sourceRoot":"left-root","sourceSha256":"a".repeat(64),"projection":a,"frames":positions(Camera::new(&a).unwrap())},
            {"sourceRoot":"right-root","sourceSha256":"b".repeat(64),"projection":z,"frames":positions(Camera::new(&z).unwrap())}]});
        let policy=json!({"maximumRayGapMetres":0.0001,"maximumReprojectionPixels":0.1,
            "minimumTriangulationSine":0.025,"minimumBaselineMetres":0.1,"maximumPositionSigmaMetres":0.1,
            "maximumObservations":24,"minimumTrackSamples":4});
        let result=observe(&request,&policy,&mut Budget::new(1<<24,1<<28),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["samples"][2]["visible"],json!([false,false,false]));
        assert!((result["samples"][3]["value"][0].as_f64().unwrap()-0.3).abs()<1.0e-9);
        assert_eq!(result["hiddenTrajectoryObserved"],false);
    }

    #[test]
    fn original_axis_marker_allows_the_entire_hinge_plane_to_move(){
        let a=json!([[200.,0.,80.,0.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let z=json!([[200.,0.,80.,-40.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let samples=|camera:Camera|(0..5).map(|i|{
            let angle=0.11+f64::from(i)*0.07;
            let turn=0.12+f64::from(i)*0.02;
            let hinge=[0.1+f64::from(i)*0.02,0.,2.];
            let root=add(hinge,[-0.3,0.,0.]);
            let distal=add(hinge,[0.3*turn.cos(),0.3*turn.sin()*angle.cos(),0.3*turn.sin()*angle.sin()]);
            let axis=add(hinge,[0.,-0.2*angle.sin(),0.2*angle.cos()]);
            json!({"time":[i,10],"root":camera.project(root),"hinge":camera.project(hinge),
                "tip":camera.project(distal),"axis":camera.project(axis)})
        }).collect::<Vec<_>>();
        let mut request=json!({"chart":{"schema":"asterion.native-stereo-hinge-chart/1","frame":"bench-metric","referenceMode":"observed-first-arm-moving-plane",
            "geometricAuthority":"independently-measured-hinge-frame-and-arms","clockAuthority":"actual-original-camera-clock-calibration",
            "clockField":"time","secondsPerClockUnit":[1,1],"angularMeasurementSigmaRad":0.002,"armLengthsMetres":[0.3,0.3],"axisMarkerDistanceMetres":0.2,
            "frameBasis":{"forward":[1.,0.,0.],"lateral":[0.,1.,0.],"normal":[0.,0.,1.]}},
            "views":[{"sourceRoot":"left-root","sourceSha256":"a".repeat(64),"projection":a,"frames":samples(Camera::new(&a).unwrap())},
            {"sourceRoot":"right-root","sourceSha256":"b".repeat(64),"projection":z,"frames":samples(Camera::new(&z).unwrap())}]});
        let policy=json!({"maximumRayGapMetres":0.0001,"maximumReprojectionPixels":0.1,"maximumArmErrorMetres":0.005,
            "minimumTriangulationSine":0.025,"maximumUnaliasedAnglePerKnot":0.4,"maximumAngularSigmaRad":0.02,
            "minimumBaselineMetres":0.1,"maximumObservations":24,"minimumTrackSamples":4});
        let run=|x:&Value|observe(x,&policy,&mut Budget::new(1<<24,1<<28),&AtomicBool::new(false));
        let out=run(&request).unwrap();
        assert_eq!(out["usedActualMovingAxisMarker"],true);
        assert!((out["samples"][3]["value"][0].as_f64().unwrap()-0.18).abs()<1.0e-9);
        let mut relative=request.clone();
        let tilt=0.11f64;
        relative["chart"]["frameBasis"]=json!({"forward":[1.,0.,0.],"lateral":[0.,tilt.cos(),tilt.sin()],
            "normal":[0.,-tilt.sin(),tilt.cos()]});
        relative["requireFixedHingeBinding"]=json!(true);
        let source=json!({"schema":"asterion.native-relative-joint-source-chart/1",
            "authority":"independently-measured-parent-relative-skeleton-joint","frame":"bench-metric","joint":"wrist",
            "axis":[0.,-tilt.sin(),tilt.cos()],"pivot":[0.1,0.,2.],"maximumPivotErrorMetres":0.001,
            "restParentForward":[1.,0.,0.],"referenceAngleRadians":0.12,"restTime":[0,1]});
        for view in relative["views"].as_array_mut().unwrap(){view["fixedHingeBinding"]=source.clone();}
        let measured=run(&relative).unwrap();
        assert_eq!(measured["fixedHingeDomain"]["quantity"],"relative-joint-hinge-angle");
        assert_eq!(measured["fixedHingeWitness"]["worldPivotStationary"],false);
        assert_eq!(measured["fixedHingeWitness"]["restParentCoobserved"],true);
        assert!((measured["samples"][4]["value"][0].as_f64().unwrap()-0.20).abs()<1.0e-9);
        let mut unseen=relative.clone();
        for view in unseen["views"].as_array_mut().unwrap(){view["fixedHingeBinding"]["restTime"]=json!([1,100]);}
        assert!(run(&unseen).unwrap_err().to_string().contains("rest clock was not observed"));
        for view in relative["views"].as_array_mut().unwrap(){view["fixedHingeBinding"]["restParentForward"]=json!([-1.,0.,0.]);}
        assert!(run(&relative).unwrap_err().to_string().contains("rest parent frame"));
        request["chart"]["axisMarkerDistanceMetres"]=json!(0.08);
        assert!(run(&request).is_err());
    }

    #[test]
    fn proximal_arm_motion_is_not_mistaken_for_joint_rotation(){
        let a=json!([[200.,0.,80.,0.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let z=json!([[200.,0.,80.,-40.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let capture=|camera:Camera| (0..5).map(|i|{
            let base=0.1+f64::from(i)*0.12;
            let turn=0.05+f64::from(i)*0.02;
            let shift=f64::from(i)*0.01;
            let root=[shift,0.02,2.];
            let pivot=add(root,[0.3*base.cos(),0.3*base.sin(),0.]);
            let distal=add(pivot,[0.3*(base+turn).cos(),0.3*(base+turn).sin(),0.]);
            json!({"time":[i,10],"root":camera.project(root),"hinge":camera.project(pivot),"tip":camera.project(distal)})
        }).collect::<Vec<_>>();
        let mut request=json!({"chart":{"schema":"asterion.native-stereo-hinge-chart/1","frame":"bench-metric","referenceMode":"observed-first-arm",
            "geometricAuthority":"independently-measured-hinge-frame-and-arms","clockAuthority":"actual-original-camera-clock-calibration",
            "clockField":"time","secondsPerClockUnit":[1,1],"angularMeasurementSigmaRad":0.002,"armLengthsMetres":[0.3,0.3],
            "frameBasis":{"forward":[1.,0.,0.],"lateral":[0.,1.,0.],"normal":[0.,0.,1.]}},
            "views":[{"sourceRoot":"left-root","sourceSha256":"a".repeat(64),"projection":a,"frames":capture(Camera::new(&a).unwrap())},
            {"sourceRoot":"right-root","sourceSha256":"b".repeat(64),"projection":z,"frames":capture(Camera::new(&z).unwrap())}]});
        let policy=json!({"maximumRayGapMetres":0.0001,"maximumReprojectionPixels":0.1,"maximumArmErrorMetres":0.005,
            "minimumTriangulationSine":0.025,"maximumUnaliasedAnglePerKnot":0.4,"maximumAngularSigmaRad":0.02,
            "minimumBaselineMetres":0.1,"maximumObservations":24,"minimumTrackSamples":4});
        let report=|v:&Value|observe(v,&policy,&mut Budget::new(1<<24,1<<28),&AtomicBool::new(false));
        let out=report(&request).unwrap();
        assert_eq!(out["usedActualMovingProximalArmReference"],true);
        assert!((out["samples"][3]["value"][0].as_f64().unwrap()-0.11).abs()<1.0e-9);
        request["chart"]["referenceMode"]=json!("fixed-calibrated-forward");
        assert!(report(&request).is_err());
    }

    #[test]
    fn actual_two_camera_rays_and_clock_recover_kinematic_hinge_samples(){
        let a=json!([[200.,0.,80.,0.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let z=json!([[200.,0.,80.,-40.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let motion=|camera:Camera| (0..5).map(|i|{
            let angle=0.1*(f64::from(i)*std::f64::consts::FRAC_PI_2).sin();
            let root=[0.,0.,2.];let hinge=[0.3,0.,2.];
            let tip=[0.3+0.3*angle.cos(),0.3*angle.sin(),2.];
            json!({"phase":[i,4],"root":camera.project(root),"hinge":camera.project(hinge),"tip":camera.project(tip)})
        }).collect::<Vec<_>>();
        let mut request=json!({"chart":{"schema":"asterion.native-stereo-hinge-chart/1","frame":"bench-metric",
            "geometricAuthority":"independently-measured-hinge-frame-and-arms","clockAuthority":"actual-original-camera-clock-calibration",
            "clockField":"phase","secondsPerClockUnit":[2,1],"angularMeasurementSigmaRad":0.002,"armLengthsMetres":[0.3,0.3],
            "frameBasis":{"forward":[1.,0.,0.],"lateral":[0.,1.,0.],"normal":[0.,0.,1.]}},
            "views":[{"sourceRoot":"left-root","sourceSha256":"a".repeat(64),"projection":a,"frames":motion(Camera::new(&a).unwrap())},
            {"sourceRoot":"right-root","sourceSha256":"b".repeat(64),"projection":z,"frames":motion(Camera::new(&z).unwrap())}]});
        let policy=json!({"maximumRayGapMetres":0.0001,"maximumReprojectionPixels":0.1,"maximumArmErrorMetres":0.005,
            "minimumTriangulationSine":0.025,"maximumUnaliasedAnglePerKnot":0.4,"maximumAngularSigmaRad":0.02,
            "minimumBaselineMetres":0.1,"maximumObservations":24,"minimumTrackSamples":4});
        let check=|v:&Value|observe(v,&policy,&mut Budget::new(1<<24,1<<28),&AtomicBool::new(false));
        let out=check(&request).unwrap();
        assert_eq!(out["samples"][1]["time"],json!({"numerator":1,"denominator":2}));
        assert!((out["samples"][1]["value"][0].as_f64().unwrap()-0.1).abs()<1.0e-9);
        assert_eq!(out["forceEvidence"],false);
        assert!(out["fixedHingeWitness"].is_null());
        let mut fixed=request.clone();
        fixed["requireFixedHingeBinding"]=json!(true);
        let original_binding=json!({"schema":"asterion.native-fixed-hinge-source-chart/1",
            "authority":"independently-measured-fixed-component-hinge","frame":"bench-metric",
            "component":"observed-panel","axis":[0.,0.,1.],"pivot":[0.3,0.,2.],
            "maximumPivotErrorMetres":0.001});
        fixed["views"][0]["fixedHingeBinding"]=original_binding.clone();
        fixed["views"][1]["fixedHingeBinding"]=original_binding;
        let observed=check(&fixed).unwrap();
        assert_eq!(observed["fixedHingeDomain"]["component"],json!("observed-panel"));
        assert_eq!(observed["fixedHingeWitness"]["visiblePivotObservations"],json!(5));
        assert!(observed["fixedHingeWitness"]["observedPivotResidualMetres"].as_f64().unwrap()<1.0e-9);
        let mut alias=fixed.clone();
        alias["views"][1]["fixedHingeBinding"]["component"]=json!("unrelated-panel");
        assert!(check(&alias).unwrap_err().to_string().contains("same fixed component"));
        let mut rig=fixed.clone();
        let original_joint=json!({"schema":"asterion.native-fixed-joint-source-chart/1",
            "authority":"independently-measured-fixed-skeleton-joint","frame":"bench-metric","joint":"root-pivot",
            "axis":[0.,0.,1.],"pivot":[0.3,0.,2.],"maximumPivotErrorMetres":0.001,"referenceAngleRadians":0.04});
        for view in rig["views"].as_array_mut().unwrap(){view["fixedHingeBinding"]=original_joint.clone();}
        let measured=check(&rig).unwrap();
        assert_eq!(measured["fixedHingeDomain"]["quantity"],"joint-hinge-angle");
        assert_eq!(measured["fixedHingeDomain"]["joint"],"root-pivot");
        assert_eq!(measured["fixedHingeDomain"]["referenceAngleRadians"],json!(0.04));
        assert!(measured["fixedHingeDomain"]["component"].is_null());
        rig["views"][1]["fixedHingeBinding"]["referenceAngleRadians"]=json!(0.02);
        assert!(check(&rig).is_err());
        let mut displaced=fixed.clone();
        for view in displaced["views"].as_array_mut().unwrap(){
            view["fixedHingeBinding"]["pivot"]=json!([0.33,0.,2.]);
        }
        assert!(check(&displaced).unwrap_err().to_string().contains("stationary pivot"));
        request["views"][1]["frames"][1]["phase"]=json!([126,500]);
        assert!(check(&request).is_err());
    }
}
