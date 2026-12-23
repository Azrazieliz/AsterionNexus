//! Recover a genuine local rotation from independently co-observed metric
//! parent and child axes, not an angle guessed from a moving image plane.
//! Each marker can have a different set of supporting original cameras.
use super::{clock,cross,dot,finite_row,length,real,reduced,scale,sub,triangulate,Budget,Camera,Clock,Result,V3};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn normal(v:V3)->Result<V3>{
    let n=length(v);
    if !n.is_finite()||n<1e-12{return Err("E_UNIDENTIFIED: visible original orientation direction has no metric lever".into());}
    Ok(scale(v,n.recip()))
}
fn basis(origin:V3,x:V3,y:V3,arms:[f64;2],tolerance:f64)->Result<[V3;3]>{
    let (a,z)=(sub(x,origin),sub(y,origin));
    let forward=normal(a)?;let second=normal(z)?;
    if (length(a)-arms[0]).abs()>tolerance||(length(z)-arms[1]).abs()>tolerance||
        dot(forward,second).abs()*arms[0].min(arms[1])>tolerance{
        return Err("E_UNACCEPTED: actual original rigid local basis changed length or orthogonality".into());
    }
    let right=normal(sub(second,scale(forward,dot(second,forward))))?;
    Ok([forward,right,cross(forward,right)])
}
fn quaternion(m:[[f64;3];3])->Result<[f64;4]>{
    let trace=m[0][0]+m[1][1]+m[2][2];
    let mut q=[0.;4];
    if trace>0.{
        q[3]=0.5*(1.+trace).sqrt();
        let d=4.*q[3];
        q[0]=(m[2][1]-m[1][2])/d;q[1]=(m[0][2]-m[2][0])/d;q[2]=(m[1][0]-m[0][1])/d;
    }else{
        let i=(0..3).max_by(|&a,&b|m[a][a].total_cmp(&m[b][b])).ok_or("E_INTERNAL: original quaternion diagonal")?;
        let (j,k)=((i+1)%3,(i+2)%3);
        q[i]=0.5*(1.+m[i][i]-m[j][j]-m[k][k]).sqrt();
        let d=4.*q[i];
        q[j]=(m[j][i]+m[i][j])/d;q[k]=(m[k][i]+m[i][k])/d;q[3]=(m[k][j]-m[j][k])/d;
    }
    unit(q)
}
fn qdot(a:[f64;4],z:[f64;4])->f64{a.into_iter().zip(z).map(|(x,y)|x*y).sum()}
fn unit(q:[f64;4])->Result<[f64;4]>{
    let norm=qdot(q,q).sqrt();
    if !norm.is_finite()||(norm-1.).abs()>1e-6{return Err("E_EVIDENCE: unit original orientation authority".into());}
    Ok(q.map(|v|v/norm))
}
fn canonical(q:[f64;4])->[f64;4]{
    let mut pivot=0;
    for i in 1..4{if q[i].abs()>q[pivot].abs(){pivot=i;}}
    if q[pivot]<0.{q.map(|v|-v)}else{q}
}
const MARKERS:[&str;5]=["origin","parentX","parentY","childX","childY"];
// Matching is exact in calibrated original clock units. An unaligned frame
// is never moved to a neighboring timestamp to manufacture a simultaneous
// multiview observation.
fn clock_order(a:Clock,z:Clock)->std::cmp::Ordering{(a.0*z.1).cmp(&(z.0*a.1))}

#[derive(Clone,Copy)]
struct CameraSample { index:usize, pixel:[f64;2], ray:V3 }
#[derive(Clone,Copy)]
struct Geometry { baseline:f64, gap:f64, leverage:f64, pixels:f64 }

fn corroborated(cameras:&[Camera],samples:&[Option<CameraSample>],point:V3,
    geometry:Geometry,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Every actual visible camera is authority. Never discard an
    // inconvenient readback to manufacture a good pair.
    for sample in samples.iter().flatten(){
        b.charge(192,c)?;
        let camera=cameras[sample.index];
        let arm=sub(point,camera.origin);
        if dot(arm,sample.ray)<=0.||length(cross(arm,sample.ray))>geometry.gap||
            !camera.project(point).is_some_and(|p|
                (p[0]-sample.pixel[0]).hypot(p[1]-sample.pixel[1])<=geometry.pixels){
            return Ok(false);
        }
    }
    Ok(true)
}

fn extend_enclosure((lo,hi):&mut (V3,V3),point:V3){
    for axis in 0..3{
        lo[axis]=lo[axis].min(point[axis]);
        hi[axis]=hi[axis].max(point[axis]);
    }
}
const EMPTY_ENCLOSURE:(V3,V3)=([f64::INFINITY;3],[f64::NEG_INFINITY;3]);
fn fits_enclosure((lo,hi):(V3,V3),extent:f64)->bool{
    use crate::owned_mechanics::interval::Range;
    let bound=(0..3).fold(Range::exact(0.),|radius,k|
        radius.add(Range::exact(hi[k]).sub(Range::exact(lo[k])).square()));
    let maximum=Range::exact(extent).square();
    bound.defined&&maximum.defined&&bound.high<=maximum.low
}

fn measure_point(cameras:&[Camera],active:&[Option<&Value>],marker:&str,
    geometry:Geometry,b:&mut Budget,c:&AtomicBool)->Result<Option<(V3,u16)>>{
    b.with_live_scope(|b|{
        if cameras.len()!=active.len()||cameras.len()>16{return Err("E_LIMIT: exact original camera sample roster".into());}
        b.reserve(u64::try_from(std::mem::size_of::<[Option<CameraSample>;16]>()+
            std::mem::size_of::<[(V3,f64);120]>())?)?;
        let mut support=[None;16];
        let mut count=0usize;
        let mut mask=0u16;
        for (index,row) in active.iter().enumerate(){
            b.charge(96,c)?;
            let Some(row)=row else{continue};
            if row[marker].is_null(){continue;}
            let pixel=finite_row::<2>(&row[marker])?;
            let ray=normal(cameras[index].ray(pixel[0],pixel[1]))?;
            support[count]=Some(CameraSample{index,pixel,ray});
            count+=1;
            mask|=1u16<<index;
        }
        let candidates=&support[..count];
        // Pairs are bounded by the signed <=16-camera roster. Retain their
        // finite point candidates once and prove when exploring every other
        // candidate cannot widen the set of possible accepted positions.
        let mut proposals=[([0.;3],0.);120];
        let mut n=0usize;
        let mut maximum=0usize;
        let mut possible=EMPTY_ENCLOSURE;
        for (i,u) in candidates.iter().flatten().enumerate(){
            for v in candidates[i+1..].iter().flatten(){
                b.charge(640,c)?;
                let (a,z)=(cameras[u.index],cameras[v.index]);
                let angle=length(cross(u.ray,v.ray));
                if length(sub(a.origin,z.origin))<geometry.baseline||angle<geometry.leverage{continue;}
                let Ok(point)=triangulate(a,z,u.pixel,v.pixel,geometry.leverage,geometry.gap,geometry.pixels)
                    else{continue};
                extend_enclosure(&mut possible,point);
                proposals[n]=(point,angle);
                if angle>proposals[maximum].1{maximum=n;}
                n+=1;
            }
        }
        if n==0{return Ok(None);}
        let tight=fits_enclosure(possible,geometry.gap);
        if tight&&corroborated(cameras,candidates,proposals[maximum].0,geometry,b,c)?{
            return Ok(Some((proposals[maximum].0,mask)));
        }
        let mut proven=EMPTY_ENCLOSURE;
        let mut best:Option<(V3,f64)>=None;
        for (i,&(point,angle)) in proposals[..n].iter().enumerate(){
            if tight&&i==maximum{continue;} // this candidate was actually rejected above
            if corroborated(cameras,candidates,point,geometry,b,c)?{
                extend_enclosure(&mut proven,point);
                if !fits_enclosure(proven,geometry.gap){return Ok(None);}
                if best.is_none_or(|(_,prior_angle)|angle>prior_angle){best=Some((point,angle));}
            }
        }
        Ok(best.map(|(point,_)|(point,mask)))
    })
}

pub(super) fn observe(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|observe_scoped(request,policy,b,c))
}
fn observe_scoped(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(16384)?;
    let chart=&request["chart"];
    if chart["schema"]!="asterion.native-stereo-local-orientation-chart/1"||
        chart["geometricAuthority"]!="independently-registered-parent-and-joint-frame-markers"||
        chart["clockAuthority"]!="actual-original-camera-clock-calibration"||
        chart.get("clockField").is_some_and(|field|field!="time")||
        chart["frame"].as_str().is_none_or(str::is_empty){
        return Err("E_EVIDENCE: real signed metric local orientation and camera clocks".into());
    }
    let maximum_views=policy.get("maximumCameraViews").map_or(Some(2),Value::as_u64)
        .filter(|n|(2..=16).contains(n)).ok_or("E_LIMIT: admitted native Motion camera count")? as usize;
    let views=request["views"].as_array().filter(|v|(2..=maximum_views).contains(&v.len()))
        .ok_or("E_EVIDENCE: independently authorized bounded camera originals")?;
    let nonempty_root=|v:&Value|v.as_str().is_some_and(|s|!s.is_empty());
    let digest=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_hexdigit()&&!b.is_ascii_uppercase()));
    let video=views[0].get("videoRoot").is_some();
    for (i,view) in views.iter().enumerate(){
        b.charge(256,c)?;
        if !nonempty_root(&view["sourceRoot"])||!digest(&view["sourceSha256"])||
            view.get("videoRoot").is_some()!=video||
            video&&(!nonempty_root(&view["videoRoot"])||!digest(&view["videoSha256"]))||
            views[..i].iter().any(|prior|prior["sourceRoot"]==view["sourceRoot"]||prior["sourceSha256"]==view["sourceSha256"])||
            video&&views.iter().any(|other|other["sourceRoot"]==view["videoRoot"]||other["sourceSha256"]==view["videoSha256"])||
            video&&views[..i].iter().any(|prior|prior["videoRoot"]==view["videoRoot"]||prior["videoSha256"]==view["videoSha256"]){
            return Err("E_EVIDENCE: physically independent camera originals for local orientation".into());
        }
    }
    let a=&views[0]["fixedHingeBinding"];
    let keys=["schema","authority","frame","joint","parent","receiverRigCatalogDigest","restQuaternion",
        "restTime","maximumRestDeviationRadians","maximumAngularSpeedRadiansPerSecond"];
    if views.iter().any(|view|&view["fixedHingeBinding"]!=a)||
        a.as_object().is_none_or(|o|o.len()!=keys.len()||keys.iter().any(|k|!o.contains_key(*k)))||
        a["schema"]!="asterion.native-original-skeleton-orientation-chart/1"||
        a["authority"]!="independently-registered-original-joint-orientation"||a["frame"]!=chart["frame"]||
        a["joint"].as_str().is_none_or(|s|s.is_empty()||s.len()>512)||
        !a["parent"].is_null()&&a["parent"].as_str().is_none_or(|s|s.is_empty()||s.len()>512)||
        a["receiverRigCatalogDigest"].as_str().is_none_or(|s|s.len()!=64||!s.bytes().all(|b|b.is_ascii_hexdigit()&&!b.is_ascii_uppercase())){
        return Err("E_EVIDENCE: all original cameras must bind the same immutable joint, parent and rest register".into());
    }
    let rest=canonical(unit(finite_row::<4>(&a["restQuaternion"])?)?);
    let rest_clock=clock(&a["restTime"])?;
    let cap=real(&a["maximumRestDeviationRadians"])?;
    let speed=real(&a["maximumAngularSpeedRadiansPerSecond"])?;
    let gauge=clock(&chart["secondsPerClockUnit"])?;
    let pa=finite_row::<2>(&chart["parentArmsMetres"])?;
    let ca=finite_row::<2>(&chart["childArmsMetres"])?;
    let gap=real(&policy["maximumRayGapMetres"])?;
    let tolerance=real(&policy["maximumArmErrorMetres"])?;
    let leverage=real(&policy["minimumTriangulationSine"])?;
    let pixel=real(&policy["maximumReprojectionPixels"])?;
    let sigma=real(&chart["angularMeasurementSigmaRad"])?;
    let arm=pa.into_iter().chain(ca).fold(f64::INFINITY,f64::min);
    if rest_clock.0<0||gauge.0<=0||cap<=0.||cap>=std::f64::consts::PI||speed<=0.||
        gap<=0.||tolerance<=0.||pixel<=0.||leverage<=0.||leverage>=1.||arm<4.*tolerance||
        sigma<2.*(gap/arm).atan()||sigma>=cap||sigma>real(&policy["maximumAngularSigmaRad"])?{
        return Err("E_EVIDENCE: physically resolved original markers, clock, and angular uncertainty".into());
    }
    let baseline=real(&policy["minimumBaselineMetres"])?;
    if baseline<=0.{return Err("E_EVIDENCE: positive physical camera baseline".into());}
    let geometry=Geometry{baseline,gap,leverage,pixels:pixel};
    let mut cameras=Vec::new();
    cameras.try_reserve_exact(views.len())?;
    for view in views{cameras.push(Camera::new(&view["projection"])?);}
    if !cameras.iter().enumerate().any(|(i,a)|cameras[i+1..].iter().any(|z|length(sub(a.origin,z.origin))>=baseline)){
        return Err("E_UNIDENTIFIED: orientation captures have no independent baseline".into());
    }
    let min=policy["minimumTrackSamples"].as_u64().ok_or("E_TYPE: camera orientation sample floor")?;
    let max=usize::try_from(policy["maximumObservations"].as_u64().ok_or("E_TYPE: camera orientation sample ceiling")?)?;
    let mut originals=Vec::new();
    originals.try_reserve_exact(views.len())?;
    let mut available=0usize;
    for view in views{
        let rows=view["frames"].as_array().filter(|r|!r.is_empty()&&r.len()<=max)
            .ok_or("E_LIMIT: actual raw camera frame count")?;
        available=available.saturating_add(rows.len()).min(max);
        originals.push(rows.as_slice());
    }
    b.reserve(u64::try_from(available)?.checked_mul(1536)
        .ok_or("E_LIMIT: native multiview orientation output and working state residency")?)?;
    let mut output=Vec::new();output.try_reserve_exact(available)?;
    let mut cursors=[0usize;16];
    let mut timestamps=[None;16];
    for (i,rows) in originals.iter().enumerate(){
        b.charge(96,c)?;
        timestamps[i]=Some(clock(&rows[0]["time"])?);
    }
    let mut registered=false;
    let mut observed=0u64;
    let mut complementary=0u64;
    let mut asynchronous=0u64;
    let mut unilateral=0u64;
    let mut scanned=0usize;
    while let Some(time)=timestamps.iter().flatten().copied().min_by(|a,z|clock_order(*a,*z)){
        b.charge(2048,c)?;
        if time.0<0||scanned>=max{return Err("E_LIMIT: bounded nonnegative original orientation clock union".into());}
        scanned+=1;
        let mut active=[None;16];
        for (i,rows) in originals.iter().enumerate(){
            b.charge(96,c)?;
            if timestamps[i]!=Some(time){continue;}
            active[i]=Some(&rows[cursors[i]]);
            cursors[i]+=1;
            timestamps[i]=rows.get(cursors[i]).map(|row|clock(&row["time"])).transpose()?;
            if timestamps[i].is_some_and(|next|!clock_order(time,next).is_lt()){
                return Err("E_CLOCK: strictly ordered each original camera orientation timeline".into());
            }
        }
        let coobserved=active.iter().flatten().count();
        if coobserved<views.len(){asynchronous+=1;}
        // One original camera alone never observes a metric 3D knot. Its
        // independently checked stamp is not evidence that a joint actually
        // disappeared, and therefore does not become a false occlusion hole.
        if coobserved<2{unilateral+=1;continue;}
        let exact=reduced(time.0.checked_mul(gauge.0).ok_or("E_LIMIT: orientation clock numerator")?,
            time.1.checked_mul(gauge.1).ok_or("E_LIMIT: orientation clock denominator")?);
        let stamp=json!({"numerator":i64::try_from(exact.0)?,"denominator":i64::try_from(exact.1)?});
        let mut points=[[0.;3];5];
        let mut masks=[0u16;5];
        for (i,marker) in MARKERS.into_iter().enumerate(){
            if let Some((p,mask))=measure_point(&cameras,&active[..views.len()],marker,geometry,b,c)?{
                points[i]=p;masks[i]=mask;
            }
        }
        if masks.contains(&0){
            output.push(json!({"time":stamp,"value":[0.,0.,0.,0.],"visible":[false,false,false,false],"sigma":sigma,
                "availability":"unobserved-or-inconsistent-original-markers",
                "placeholderNotAValueOrObservation":true,"originalMarkerCameraMasks":masks}));
            continue;
        }
        let [o,px,py,cx,cy]=points;
        let p=basis(o,px,py,pa,tolerance)?;
        let q=basis(o,cx,cy,ca,tolerance)?;
        if masks.into_iter().fold(u16::MAX,|a,z|a&z).count_ones()<2{complementary+=1;}
        let mut local=quaternion(std::array::from_fn(|i|std::array::from_fn(|j|dot(p[i],q[j]))))?;
        let gauge_dot=qdot(local,rest);
        if gauge_dot<0.{local=local.map(|v|-v);}
        if time==rest_clock{
            if 2.*gauge_dot.abs().clamp(0.,1.).acos()>sigma{
                return Err("E_UNACCEPTED: actually observed native joint does not match registered local rest orientation".into());
            }
            registered=true;
        }
        output.push(json!({"time":stamp,"value":local,"visible":[true,true,true,true],"sigma":sigma,"originalMarkerCameraMasks":masks}));
        observed+=1;
    }
    if min<3||observed<min||!registered{
        return Err("E_EVIDENCE: actual signed camera rest orientation and enough shared original frames are required".into());
    }
    let domain=json!({"quantity":"joint-local-quaternion","joint":a["joint"],"parent":a["parent"],
        "restQuaternion":rest,"receiverRigCatalogDigest":a["receiverRigCatalogDigest"],
        "maximumRestDeviationRadians":cap,"maximumAngularSpeedRadiansPerSecond":speed});
    Ok(json!({"state":"actual-observed-stereo-local-orientation","samples":output,"phaseOrigin":output[0]["time"],
        "sourceRoots":views.iter().map(|view|&view["sourceRoot"]).collect::<Vec<_>>(),
        "sourceSha256":views.iter().map(|view|&view["sourceSha256"]).collect::<Vec<_>>(),
        "fixedHingeDomain":domain,"orientationObservation":{"actualRegisteredRestCoobserved":true,
            "actualParentAndChildAreaBases":true,"visibleCount":observed,"predictedMissingOrientations":false,
            "cameraCount":views.len(),"complementaryOcclusionSamples":complementary,"partialCameraClockSamples":asynchronous,
            "singleCameraClockSamples":unilateral,"checkedDistinctOriginalClockSamples":scanned,
            "originalMarkerCameraMaskOrder":MARKERS},
        "canonicalMutation":false,"forceEvidence":false}))
}

#[cfg(test)]
mod future_observation_cases{
    use super::*;
    use super::super::add;

    #[test]
    fn exact_many_view_consensus_checks_the_best_pair_against_every_ray_without_cubic_repetition(){
        let cameras=(0..8).map(|id|{
            let x=(f64::from(id)-3.5)*0.16;
            Camera::new(&json!([[200.,0.,80.,-200.*x],[0.,200.,60.,0.],[0.,0.,1.,0.]])).unwrap()
        }).collect::<Vec<_>>();
        let target=[0.17,0.07,2.0];
        let views=cameras.iter().map(|camera|json!({"origin":camera.project(target)})).collect::<Vec<_>>();
        let actual=views.iter().map(Some).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<28);
        let geometry=Geometry{baseline:0.1,gap:0.0001,leverage:0.025,pixels:0.05};
        let (measured,mask)=measure_point(&cameras,&actual,"origin",geometry,&mut b,&cancel).unwrap().unwrap();
        assert_eq!(mask,255);
        assert!(length(sub(measured,target))<1e-8);
        assert!(b.work<25_000); // otherwise all 28 pair hypotheses were checked against all 8 rays
        let mut broken=views.clone();
        broken[7]["origin"]=json!([101.,38.]);
        let actual=broken.iter().map(Some).collect::<Vec<_>>();
        assert!(measure_point(&cameras,&actual,"origin",geometry,&mut b,&cancel).unwrap().is_none());
    }

    #[test]
    fn actual_two_camera_rays_remove_parent_motion_and_recover_multi_axis_joint(){
        let left=json!([[200.,0.,80.,0.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let right=json!([[200.,0.,80.,-40.],[0.,200.,60.,0.],[0.,0.,1.,0.]]);
        let frames=|camera:Camera|(0..6).map(|i|{
            let t=f64::from(i);
            let world_pitch=0.1*t;
            let (s,c)=world_pitch.sin_cos();
            let world=|p:V3|[p[0],p[1]*c-p[2]*s,p[1]*s+p[2]*c];
            let pivot=[0.1+t*0.02,0.015*t,2.];
            let (b,a)=(0.06*t,0.055*t*t);
            let (bz,bc)=b.sin_cos();let (az,ac)=a.sin_cos();
            let point=|local|camera.project(add(pivot,scale(world(local),0.3)));
            json!({"time":[i,10],"origin":camera.project(pivot),"parentX":point([1.,0.,0.]),"parentY":point([0.,1.,0.]),
                "childX":point([ac*bc,az*bc,-bz]),"childY":point([-az,ac,0.])})
        }).collect::<Vec<_>>();
        let binding=json!({"schema":"asterion.native-original-skeleton-orientation-chart/1",
            "authority":"independently-registered-original-joint-orientation","frame":"bench-metric","joint":"wrist","parent":"forearm",
            "receiverRigCatalogDigest":"1".repeat(64),"restQuaternion":[0.,0.,0.,1.],"restTime":[0,1],
            "maximumRestDeviationRadians":2.,"maximumAngularSpeedRadiansPerSecond":12.});
        let mut request=json!({"chart":{"schema":"asterion.native-stereo-local-orientation-chart/1","frame":"bench-metric",
            "geometricAuthority":"independently-registered-parent-and-joint-frame-markers",
            "clockAuthority":"actual-original-camera-clock-calibration","secondsPerClockUnit":[1,1],
            "parentArmsMetres":[0.3,0.3],"childArmsMetres":[0.3,0.3],"angularMeasurementSigmaRad":0.002},
            "views":[{"sourceRoot":"left-root","sourceSha256":"a".repeat(64),"projection":left,
                "fixedHingeBinding":binding,"frames":frames(Camera::new(&left).unwrap())},
                {"sourceRoot":"right-root","sourceSha256":"b".repeat(64),"projection":right,
                "fixedHingeBinding":binding,"frames":frames(Camera::new(&right).unwrap())}]});
        let mut policy=json!({"maximumRayGapMetres":0.0001,"maximumReprojectionPixels":0.05,"maximumArmErrorMetres":0.005,
            "minimumTriangulationSine":0.025,"minimumBaselineMetres":0.1,"maximumAngularSigmaRad":0.005,
            "maximumObservations":24,"minimumTrackSamples":4});
        let solve=|r:&Value,p:&Value|super::super::observe(r,p,&mut Budget::new(1<<24,1<<28),&AtomicBool::new(false));
        let product=solve(&request,&policy).unwrap();
        assert_eq!(product["fixedHingeDomain"]["parent"],"forearm");
        let s=finite_row::<4>(&product["samples"][5]["value"]).unwrap();
        let(b,a)=(0.15f64,0.6875f64);
        let q=[-a.sin()*b.sin(),a.cos()*b.sin(),a.sin()*b.cos(),a.cos()*b.cos()];
        assert!((1.-qdot(s,q).abs()).abs()<1e-8);
        let mut bank=request.clone();
        let elevated=json!([[200.,0.,80.,-20.],[0.,200.,60.,-60.],[0.,0.,1.,0.]]);
        let mut extra=frames(Camera::new(&elevated).unwrap());
        extra[2]["childX"]=Value::Null;
        extra.remove(3); // no third-camera frame at the original 0.3 s stamp
        let mut lone=extra[2].clone();
        lone["time"]=json!([11,50]); // 0.22 s: never aligned to 0.2 or 0.3 s
        extra.insert(3,lone);
        bank["views"][0]["frames"][2]["parentX"]=Value::Null;
        bank["views"][1]["frames"][2]["parentY"]=Value::Null;
        for i in 0..2{bank["views"][i]["frames"][4]["childY"]=Value::Null;}
        bank["views"].as_array_mut().unwrap().push(json!({
            "sourceRoot":"elevated-root","sourceSha256":"c".repeat(64),"projection":elevated,
            "fixedHingeBinding":binding,"frames":extra}));
        // A contradictory observed third ray must never be treated as an
        // absent camera by the healthy pair. Preserve this point as unknown.
        bank["views"][2]["frames"][5]["childY"]=json!([207.0,66.0]);
        assert!(solve(&bank,&policy).is_err());
        policy["maximumCameraViews"]=json!(3);
        let reconstructed=solve(&bank,&policy).unwrap();
        assert_eq!(reconstructed["sourceRoots"],json!(["left-root","right-root","elevated-root"]));
        assert_eq!(reconstructed["orientationObservation"]["complementaryOcclusionSamples"],1);
        assert_eq!(reconstructed["orientationObservation"]["singleCameraClockSamples"],1);
        assert_eq!(reconstructed["orientationObservation"]["checkedDistinctOriginalClockSamples"],7);
        assert_eq!(reconstructed["samples"].as_array().unwrap().len(),6);
        assert_eq!(reconstructed["samples"][2]["originalMarkerCameraMasks"],json!([7,6,5,3,7]));
        let measured=finite_row::<4>(&reconstructed["samples"][2]["value"]).unwrap();
        let (b,a)=(0.06f64,0.11f64);
        let expected=[-a.sin()*b.sin(),a.cos()*b.sin(),a.sin()*b.cos(),a.cos()*b.cos()];
        assert!((1.-qdot(measured,expected).abs()).abs()<1e-8);
        assert_eq!(reconstructed["samples"][3]["visible"],json!([true,true,true,true]));
        assert_eq!(reconstructed["samples"][4]["availability"],"unobserved-or-inconsistent-original-markers");
        assert_eq!(reconstructed["samples"][5]["visible"],json!([false,false,false,false]));
        let duplicate=bank["views"][0]["sourceSha256"].clone();
        bank["views"][2]["sourceSha256"]=duplicate;
        assert!(solve(&bank,&policy).unwrap_err().to_string().contains("physically independent"));

        request["views"][1]["frames"][2]["childY"]=Value::Null;
        let partial=solve(&request,&policy).unwrap();
        assert_eq!(partial["samples"][2]["visible"],json!([false,false,false,false]));
        request["views"][0]["frames"][0]["parentX"]=Value::Null;
        assert!(solve(&request,&policy).unwrap_err().to_string().contains("camera rest orientation"));
    }
}
