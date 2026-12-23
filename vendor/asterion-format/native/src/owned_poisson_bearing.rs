//! Source-bound bearing reconstruction over actual registered raw depth.
//! Pixel annotations select pre-existing ring and angular fiducials, never
//! supply their metric 3D positions, native mesh seams, or joint controls.
use super::*;

struct Camera<'a>{source:&'a Value,value:&'a Value,inverse:[Point;3],origin:Point,width:usize,height:usize,
    registration:Option<frame_registration::Registered>}
struct Sample{point:Point,error:f64,ray:crate::native_geometry::Ray,receipt:Value}
fn identity<'a>(source:&'a Value,p:&Policy)->Result<Vec<&'a str>>{
    let v=&source["value"];let part=&v["independentPartition"];
    if part["schema"]!="asterion.depth-independent-partition/1"||v["measurementState"]!="source-asserted-measured"{
        return Err("E_EVIDENCE: actual calibrated original depth and immutable independent partition required".into());
    }
    let mut ids=vec![digest(&source["sha256"])?,original_depth_label(&v["sourceGroup"],p)?,original_depth_label(&part["sourceWork"],p)?];
    for id in array(&part["captureLineage"])?.iter(){ids.push(original_depth_label(id,p)?);}
    if ids.len()<4{return Err("E_EVIDENCE: actual registered depth capture lineage missing".into());}Ok(ids)
}
fn camera<'a>(source:&'a Value,frame:&Value,protected:&BTreeSet<&str>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Camera<'a>>{
    let v=&source["value"];
    if source["sha256"]!=source["resourcePin"]["sha256"]||source["resourcePin"]["revision"].as_str().is_none_or(|v|v.is_empty()||v=="self")||v["schema"]!="asterion.depth-observations/1"
        ||v["lengthUnit"]!="m"||v["depthConvention"]!="projective-denominator"||v["imageOrigin"]!="top-left-pixel-centers"
        ||v["calibration"].as_object().is_none_or(|m|m.is_empty()){
        return Err("E_EVIDENCE: exact verified original depth byte and calibration convention".into());
    }
    let width=count(&v["width"])?;let height=count(&v["height"])?;
    let count=width.checked_mul(height).filter(|n|*n>0&&*n<=p.pixels).ok_or("E_LIMIT: actual bearing depth image extent")?;
    for field in ["depth","sigma","confidence","valid"]{if array(&v[field])?.len()!=count{return Err("E_EVIDENCE: exact original bearing depth raster incidence".into());}}
    let rows=array(&v["projection"])?;
    if rows.len()!=3{return Err("E_CAMERA: actual bearing original projection".into());}
    let native=[vector::<4>(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?];
    let registration=frame_registration::measure(source,native,protected,p,b,c)?;
    let rows=if let Some(found)=&registration{
        if frame.as_str()!=Some(found.frame.as_str()){return Err("E_FRAME: bearing depth registration leaves actual reconstructed frame".into());}found.rows
    }else{
        if v["frame"]!=*frame{return Err("E_FRAME: bearing originals require an actual common calibrated metric frame".into());}native
    };
    let inverse=inverse(rows.map(|r|[r[0],r[1],r[2]]),p)?;
    Ok(Camera{source,value:v,inverse,origin:scale(mul(inverse,rows.map(|r|r[3])),-1.),width,height,registration})
}
fn observe(camera:&Camera<'_>,pixel:&Value,sigma_limit:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Sample>{
    b.charge(96,c)?;
    let row=array(pixel)?;
    if row.len()!=2{return Err("E_EVIDENCE: actual enrolled bearing pixel tuple".into());}
    let (x,y)=(count(&row[0])?,count(&row[1])?);
    if x>=camera.width||y>=camera.height{return Err("E_EVIDENCE: measured bearing sample outside authenticated original image".into());}
    let index=y*camera.width+x;
    if camera.registration.as_ref().is_some_and(|p|p.excluded.contains(&index))||camera.value["valid"][index]!=true{
        return Err("E_EVIDENCE: bearing cannot use missing depth or excluded original calibration pixels".into());
    }
    let z=positive(&camera.value["depth"][index])?;let sigma=positive(&camera.value["sigma"][index])?;
    let confidence=real(&camera.value["confidence"][index])?;
    let ray=mul(camera.inverse,[x as f64,y as f64,1.]);let point=add(camera.origin,scale(ray,z));
    let error=norm(ray)*sigma;
    if !point.iter().all(|v|v.is_finite())||z<=p.min_depth||(!confidence.is_finite()||confidence<p.min_confidence||confidence>1.)||!error.is_finite()||error>sigma_limit{
        return Err("E_EVIDENCE: original bearing marker depth exceeds admitted metric uncertainty".into());
    }
    b.reserve(1024)?;
    Ok(Sample{point,error,ray:crate::native_geometry::Ray{origin:camera.origin,direction:ray},receipt:json!({"pixel":[x,y],"originalSha256":camera.source["sha256"],"sourcePin":camera.source["resourcePin"],
        "actualObservedPointMetres":point,"axialToWorldSigmaMetres":error})})
}
fn source_at<'a>(bank:&'a[Value],row:&Value)->Result<&'a Value>{
    let id=count(&row["source"])?;
    let actual=bank.get(id).ok_or("E_EVIDENCE: chosen actual bearing original not present")?;
    if row["sha256"]!=actual["sha256"]{return Err("E_STALE: bearing enrollment must resolve to its exact actual original depth SHA-256".into());}Ok(actual)
}
fn as_role(source:&Value,name:&str)->bool{source["value"]["independentPartition"]["role"]==name}
fn unit(x:Point)->Result<Point>{let z=norm(x);if !z.is_finite()||z<=0.{return Err("E_EVIDENCE: actual nondegenerate reconstructed bearing direction".into());}Ok(scale(x,1./z))}
fn transverse(v:Point,a:Point)->Point{sub(v,scale(a,dot(v,a)))}
fn qmul(a:[f64;4],z:[f64;4])->[f64;4]{let v=[a[0],a[1],a[2]];let u=[z[0],z[1],z[2]];let x=add(add(scale(v,z[3]),scale(u,a[3])),cross(v,u));[x[0],x[1],x[2],a[3]*z[3]-dot(v,u)]}

fn rotate(v:Point,axis:Point,sin:f64,cos:f64)->Point{
    add(add(scale(v,cos),scale(cross(axis,v),sin)),scale(axis,dot(axis,v)*(1.-cos)))
}

/// Global first-hit order observes the actual closed emitted geometry, not
/// just the selected shaft. Sleeve or unrelated geometry can veto a marker.
fn geometry_bank(asset:&Value,inner:&str,origin:Point,axis:Point,sin:f64,cos:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<([Point;3],bool)>,crate::native_geometry::Bvh,crate::native_geometry::Bvh)>{
    let mut geometry=Vec::new();
    for component in array(&asset["components"])?{
        if !component["transform"].is_null(){return Err("E_SCOPE: bearing first-hit verification needs actual materialized world positions".into());}
        let points=array(&component["vertices"])?;
        let moving=component["id"]==inner;
        for face in array(&component["triangles"])?{
            b.charge(96,c)?;b.reserve(128)?;
            if geometry.len()>=p.faces{return Err("E_LIMIT: actual reconstructed bearing first-hit triangle roster".into());}
            let row=array(face)?;if row.len()!=3{return Err("E_GEOMETRY: actual reconstructed radial triangle extent".into());}
            let mut xyz=[[0.;3];3];for (i,corner) in row.iter().enumerate(){xyz[i]=vector::<3>(points.get(count(corner)?)
                .ok_or("E_GEOMETRY: independently decoded bearing index outside its source surface")?)?;}
            geometry.push((xyz,moving));
        }
    }
    let rest=crate::native_geometry::Bvh::build(geometry.len(),8,|i|Ok(geometry[i].0),b,c)?;
    let moved=crate::native_geometry::Bvh::build(geometry.len(),8,|i|{
        let (points,is_pin)=geometry[i];
        Ok(if is_pin{points.map(|v|add(origin,rotate(sub(v,origin),axis,sin,cos)))}else{points})
    },b,c)?;
    Ok((geometry,rest,moved))
}
fn reopened_hit(sample:&Sample,geometry:&[([Point;3],bool)],tree:&crate::native_geometry::Bvh,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let hit=tree.closest(sample.ray,crate::native_geometry::Interval::open(0.,f64::INFINITY),&[],b,c)?
        .ok_or("E_EVIDENCE: original hinge marker has no actual reopened surface first hit")?;
    let error=norm(std::array::from_fn(|i|(hit.position_bounds[i][0]-sample.point[i]).abs().max((hit.position_bounds[i][1]-sample.point[i]).abs())))+sample.error;
    if !geometry[hit.index].1||!hit.front_facing||!error.is_finite()||error>tolerance{
        return Err("E_EVIDENCE: independently observed bearing marker is not an outward first hit of the actual reconstructed moving shaft".into());
    }
    Ok(json!({"globalTriangle":hit.index,"actualPositionEnclosureMetres":hit.position_bounds,"residualWithUncertaintyMetres":error}))
}

/// Produce actual native asset and requirements after independently checked
/// closed rest-surface reconstruction. Never replace its vertices or incidence.
pub(crate) fn recover(asset:&Value,surface:&Value,rest:&Value,moved:&Value,request:&Value,poisson:&Value,
    surface_policy:&Value,rig_policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|->Result<Value>{
        if request["schema"]!="asterion.depth-measured-bearing/1"||asset["lengthUnit"]!="m"||!array(&asset["joints"])?.is_empty()
            ||surface["radialInterfaces"].as_array().is_some_and(|v|!v.is_empty()){
            return Err("E_SCOPE: directly reconstructed unrigged measured bearing, not competing authored hinge authority".into());
        }
        let p=Policy::read(poisson)?;
        let (rest,moved)=(array(rest)?,array(moved)?);
        if rest.is_empty()||moved.is_empty()||rest.len().checked_add(moved.len()).is_none_or(|n|n>p.sources){
            return Err("E_LIMIT: total retained bearing rest and alternate source depth roster".into());
        }
        let (_,rest_roles)=admitted_depth_partitions(rest,&p,b,c)?;
        let (_,moved_roles)=admitted_depth_partitions(moved,&p,b,c)?;
        if !rest_roles.iter().any(|r|*r)||!moved_roles.iter().any(|r|*r){return Err("E_EVIDENCE: both observed radial depth and alternate pose require held-out original evidence".into());}
        let (outer,inner)=(label(&request["outerComponent"],&p)?,label(&request["innerComponent"],&p)?);
        let subject=label(&request["registeredSubject"],&p)?;
        let joint_id=label(&request["joint"],&p)?;
        if outer==inner||joint_id=="bearing-world-fixed"{return Err("E_SCOPE: distinct shaft and sleeve identities and owned leaf joint".into());}
        let sigma=positive(&request["maximumWorldDepthSigmaMetres"])?;
        let ring_tolerance=positive(&request["maximumRingResidualMetres"])?;
        let axis_tolerance=positive(&request["maximumAxisNormalSine"])?;
        let pivot_tolerance=positive(&request["maximumAxisLineResidualMetres"])?;
        let min_center=positive(&request["minimumFitRingSeparationMetres"])?;
        let min_radial=positive(&request["minimumClearanceMetres"])?;
        let pose_tolerance=positive(&request["maximumPosePointResidualMetres"])?;
        let min_angle=positive(&request["minimumObservedAngleRadians"])?;
        if sigma>=ring_tolerance.min(pose_tolerance)||axis_tolerance>=1.||min_angle>=std::f64::consts::PI{
            return Err("E_SCOPE: actual calibrated uncertainty and bounded identifiable bearing pose".into());
        }
        let bound=count(&request["maximumMarkerSamples"])?;
        if !(15..=16384).contains(&bound){return Err("E_LIMIT: total original bearing pixel allowance".into());}
        let mut used=0usize;let mut protections=BTreeSet::new();let mut fit_work=BTreeSet::new();let mut check_work=BTreeSet::new();
        let mut rest_work=BTreeSet::new();let mut moved_work=BTreeSet::new();let mut total_pixels=0usize;
        for (is_moved,(src,held)) in rest.iter().zip(rest_roles).map(|p|(false,p)).chain(moved.iter().zip(moved_roles).map(|p|(true,p))){
            b.charge(24,c)?;
            let scope=&src["value"]["bearingScope"];
            if scope["schema"]!="asterion.measured-bearing-depth-scope/1"||scope["registeredSubject"]!=subject
                ||!(scope["component"]==outer||scope["component"]==inner){
                return Err("E_EVIDENCE: bearing captures must identify the exact enrolled subject and original component".into());
            }
            let pixels=count(&src["value"]["width"])?.checked_mul(count(&src["value"]["height"])?)
                .ok_or("E_LIMIT: exact original bearing raster extent")?;
            total_pixels=total_pixels.checked_add(pixels).filter(|n|*n<=p.pixels).ok_or("E_LIMIT: simultaneous bearing reconstruction and pose raster grants")?;
            for id in identity(src,&p)?{
                b.reserve(224)?;protections.insert(id);
                if held{check_work.insert(id);}else{fit_work.insert(id);}
                if is_moved{moved_work.insert(id);}else{rest_work.insert(id);}
            }
        }
        if !check_work.is_disjoint(&fit_work)||!rest_work.is_disjoint(&moved_work){
            return Err("E_EVIDENCE: original bearing capture, work or lineage leaked into held-out or alternate pose".into());
        }
        let ring_rows=array(&request["rings"])?;
        if ring_rows.len()<4||ring_rows.len()>16{return Err("E_EVIDENCE: two fit sleeve rings and independent sleeve and shaft checks required".into());}
        let mut fit=Vec::new();let mut checks=Vec::new();let mut sampled=BTreeSet::new();let mut fit_groups=[None,None];
        for spec in ring_rows{
            let src=source_at(rest,spec)?;
            let role=spec["role"].as_str().ok_or("E_EVIDENCE: exact signed ring role")?;
            let component=label(&spec["component"],&p)?;
            if !matches!(role,"fit"|"heldout")||!as_role(src,role)||src["value"]["bearingScope"]["component"]!=component
                ||component!=outer&&component!=inner||role=="fit"&&component!=outer{
                return Err("E_EVIDENCE: exact radial component and original fit/holdout ring role".into());
            }
            let camera=camera(src,&asset["frame"],&protections,&p,b,c)?;
            let pixels=array(&spec["pixels"])?;
            used=used.checked_add(pixels.len()).filter(|n|*n<=bound).ok_or("E_LIMIT: complete original radial circumference observations")?;
            let mut xyz=Vec::new();let mut measured=Vec::new();let mut uncertainty=0f64;
            for pixel in pixels{
                let selected=observe(&camera,pixel,sigma,&p,b,c)?;
                let xy=array(pixel)?;
                if !sampled.insert((digest(&src["sha256"])?,count(&xy[0])?,count(&xy[1])?)){
                    return Err("E_EVIDENCE: fitted and excluded ring observations cannot reuse actual original pixels".into());
                }
                uncertainty=uncertainty.max(selected.error);xyz.push(selected.point);measured.push(selected.receipt);
            }
            let (centre,normal,radius,error)=crate::owned_surface::fit_radial_observation_circle(&xyz,ring_tolerance-uncertainty,b,c)?;
            if !radius.is_finite()||radius<4.*uncertainty||error+uncertainty>ring_tolerance{return Err("E_EVIDENCE: observed bearing ring below sensor resolution".into());}
            let data=(centre,normal,radius,error+uncertainty,component,measured);
            if role=="fit"{
                if fit.len()>=2{return Err("E_SCOPE: exactly two resolved sleeve-ring centres determine the native bearing orientation".into());}
                fit_groups[fit.len()]=Some(original_depth_label(&src["value"]["independentPartition"]["sourceWork"],&p)?);fit.push(data);
            }else{checks.push(data);}
        }
        if fit.len()!=2||fit_groups[0]==fit_groups[1]||!checks.iter().any(|z|z.4==outer)||!checks.iter().any(|z|z.4==inner){
            return Err("E_EVIDENCE: missing independent fitted bearing span, bore or shaft check captures".into());
        }
        let origin=fit[0].0;let delta=sub(fit[1].0,origin);
        if norm(delta)<min_center{return Err("E_EVIDENCE: separated measured bearing centre baseline is too small".into());}
        let mut axis=unit(delta)?;let gauge=unit(vector::<3>(&request["orientationGauge"])?)?;
        let sign=dot(axis,gauge);if sign.abs()<0.25{return Err("E_EVIDENCE: source axis has no stable requested directional gauge".into());}
        if sign<0.{axis=scale(axis,-1.);}
        let mut excluded_residual=0f64;let mut rings=Vec::new();let mut outer_min=f64::INFINITY;let mut inner_max=0f64;
        for (held,(centre,normal,radius,uncertainty,component,observed)) in fit.into_iter().map(|r|(false,r)).chain(checks.into_iter().map(|r|(true,r))){
            let tilt=norm(cross(unit(normal)?,axis));let offset=norm(transverse(sub(centre,origin),axis));
            if tilt>axis_tolerance||held&&offset+uncertainty>pivot_tolerance{return Err("E_EVIDENCE: independent original ring contradicts recovered bearing line".into());}
            if held{excluded_residual=excluded_residual.max(offset+uncertainty);}
            if component==outer{outer_min=outer_min.min(radius-offset-uncertainty);}else{inner_max=inner_max.max(radius+offset+uncertainty);}
            rings.push(json!({"centreMetres":centre,"normal":normal,"radiusMetres":radius,"measurementAllowanceMetres":uncertainty,
                "component":component,"role":if held{"heldout"}else{"fit"},"originalSamples":observed}));
        }
        if outer_min-inner_max<min_radial{return Err("E_EVIDENCE: actual independently observed original bore and shaft rings do not support required gap".into());}
        let pose=&request["alternatePose"];
        let pose_sha=digest(&pose["registeredPoseSha256"])?;
        for src in rest{if src["value"]["bearingScope"]["registeredPoseSha256"]!=request["registeredRestPoseSha256"]{
            return Err("E_EVIDENCE: bearing rest captured depth sources do not share the exact registered rest state".into());
        }}
        if digest(&request["registeredRestPoseSha256"])?==pose_sha{return Err("E_EVIDENCE: observed bearing alternate pose must not reuse the registered rest state".into());}
        let pairs=array(&pose["markers"])?;
        if !(2..=64).contains(&pairs.len()){return Err("E_LIMIT: original alternate pose fit and withheld marker pairs".into());}
        let mut angle=None;let mut validations=Vec::new();
        for pair in pairs{
            let role=pair["role"].as_str().ok_or("E_EVIDENCE: actual alternate bearing fit/check role")?;
            let refsrc=source_at(rest,&pair["reference"])?;let movesrc=source_at(moved,&pair["observed"])?;
            if !matches!(role,"fit"|"heldout")||!as_role(refsrc,role)||!as_role(movesrc,role)
                ||refsrc["value"]["bearingScope"]["component"]!=inner||movesrc["value"]["bearingScope"]["component"]!=inner
                ||movesrc["value"]["bearingScope"]["registeredPoseSha256"]!=pose["registeredPoseSha256"]{
                return Err("E_EVIDENCE: distinct authentic shaft captures must bind one exact measured alternate state".into());
            }
            used=used.checked_add(2).filter(|n|*n<=bound).ok_or("E_LIMIT: complete bearing alternate capture grant")?;
            let a=observe(&camera(refsrc,&asset["frame"],&protections,&p,b,c)?,&pair["reference"]["pixel"],sigma,&p,b,c)?;
            let z=observe(&camera(movesrc,&asset["frame"],&protections,&p,b,c)?,&pair["observed"]["pixel"],sigma,&p,b,c)?;
            let from=sub(a.point,origin);let to=sub(z.point,origin);let u=transverse(from,axis);let v=transverse(to,axis);
            if norm(u)<4.*(a.error+z.error)||norm(v)<4.*(a.error+z.error){return Err("E_EVIDENCE: alternate pose fiducial lies on its rotation axis".into());}
            if role=="fit"{
                if angle.is_some(){return Err("E_SCOPE: the explicit angular fit fiducial is unique; other originals remain independent checks".into());}
                let measured=libm::atan2(dot(axis,cross(u,v)),dot(u,v));
                if !measured.is_finite()||measured.abs()<min_angle{
                    return Err("E_EVIDENCE: actual nontrivial observed hinge rotation lacks a distinguishable angle".into());
                }
                angle=Some(measured);
            }
            validations.push((role,from,to,a,z));
        }
        let angle=angle.ok_or("E_EVIDENCE: observed shaft has no independent moving-pose fit support")?;
        if !validations.iter().any(|entry|entry.0=="heldout"){return Err("E_EVIDENCE: actual bearing pose has no independent original angular validation".into());}
        let (sin,cos)=(libm::sin(angle),libm::cos(angle));
        let pose_proof=b.with_live_scope(|b|->Result<Vec<Value>>{
            let (geometry,rest_bvh,moved_bvh)=geometry_bank(asset,&inner,origin,axis,sin,cos,&p,b,c)?;
            let mut proof=Vec::new();
            for (role,from,to,a,z) in validations{
                let expected=rotate(from,axis,sin,cos);
                let error=norm(sub(expected,to))+a.error+z.error;
                if !error.is_finite()||error>pose_tolerance{return Err("E_EVIDENCE: recovered hinge control fails actual withheld shaft position".into());}
                let rest_hit=reopened_hit(&a,&geometry,&rest_bvh,pose_tolerance,b,c)?;
                let moved_hit=reopened_hit(&z,&geometry,&moved_bvh,pose_tolerance,b,c)?;
                b.reserve(4096)?;
                proof.push(json!({"role":role,"originalRest":a.receipt,"originalAlternative":z.receipt,
                    "actualRestShaftFirstHit":rest_hit,"actualMovedShaftFirstHit":moved_hit,"residualWithUncertaintyMetres":error}));
            }
            Ok(proof)
        })?;
        let pose_proof=Value::Array(pose_proof);
        b.reserve(crate::native_program::value_bytes(&pose_proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let q0=if axis[2]<=-1.+f64::EPSILON{[1.,0.,0.,0.]}else{
            let q=[-axis[1],axis[0],0.,1.+axis[2]];let norm=q.iter().fold(0f64,|sum,&v|sum.hypot(v));q.map(|v|v/norm)
        };
        let unit_z=[0.,0.,1.];let u=[q0[0],q0[1],q0[2]];let v=scale(cross(u,unit_z),2.);
        let actual_axis=add(unit_z,add(scale(v,q0[3]),cross(u,v)));
        if norm(sub(actual_axis,axis))>positive(&rig_policy["matrixTolerance"])?{return Err("E_EVIDENCE: stored native hinge quaternion does not align its observed line".into());}
        let source_size=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(source_size.checked_mul(3).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: recovered hinge native rest surface and pose state")?)?;
        let mut output=asset.clone();let stationary=json!({"id":"bearing-world-fixed","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let local=json!({"id":joint_id,"parent":0,"translation":origin,"rotation":q0,"scale":[1.,1.,1.]});
        let mut rotated=local.clone();rotated["rotation"]=json!(qmul(q0,[0.,0.,libm::sin(angle*0.5),libm::cos(angle*0.5)]));
        let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let joints=json!([stationary,local]);output["joints"]=joints.clone();
        let world=crate::owned_skin::native_reopen_joint_worlds(&output,&joints,rig_policy,b,c)?;
        let m=world[1];let r=[[m[0][0],m[1][0],m[2][0]],[m[0][1],m[1][1],m[2][1]],[m[0][2],m[1][2],m[2][2]]];
        let trans=scale(mul(r,origin),-1.);
        let inverse:[[f64;4];4]=std::array::from_fn(|i|if i==3{[0.,0.,0.,1.]}else{[r[i][0],r[i][1],r[i][2],trans[i]]});
        output["inverse_bind_matrices"]=json!([identity,inverse]);output["matrixConvention"]=json!("row-major");
        let mut components=Vec::new();let mut saw=[false,false];
        for part in output["components"].as_array_mut().ok_or("E_INVARIANT: independently reconstructed bearing native parts")?{
            let moving=part["id"]==inner;saw[0]|=moving;saw[1]|=part["id"]==outer;
            if moving{let n=array(&part["vertices"])?.len();b.reserve(u64::try_from(n)?.checked_mul(224).ok_or("E_LIMIT: attached hinge per-vertex palette")?)?;
                part["joint_indices"]=json!(vec![[1];n]);part["weights"]=json!(vec![[1.];n]);}
            components.push(json!({"component":part["id"],"mode":if moving{"articulated"}else{"rigid-independent"}}));
        }
        if saw!=[true,true]{return Err("E_SCOPE: actual reconstructed bearing surface parts not present".into());}
        let evidence=array(&pose_proof)?.iter().filter(|row|row["role"]=="heldout").map(|row|&row["originalAlternative"]["originalSha256"]).collect::<Vec<_>>();
        let required=json!({"components":components,"jointAnchors":[],"poses":[{"id":pose["registeredPoseSha256"],
            "partition":"heldout","independent":true,"evidence":evidence,"joints":[stationary,rotated]}]});
        let observation=json!({"schema":"asterion.original-depth-bearing-axis/1","fitAndHeldoutOriginalRings":rings,
            "excludedAxisResidualUpperMetres":excluded_residual,"originalRadialClearanceLowerMetres":outer_min-inner_max,
            "heldoutUsedForAxisFit":false,"independentOriginalCaptureQualification":true});
        let interface=json!({"outerComponent":outer,"innerComponent":inner,"axisOriginMetres":origin,"axisDirection":axis,
            "minimumRadialClearanceMetres":min_radial,"sourceDepthAxisObservation":observation,
            "bindHinge":{"joint":joint_id,"localAxis":"z","maximumReopenedPivotDistanceMetres":request["maximumReopenedPivotDistanceMetres"],
                "maximumReopenedAxisSine":request["maximumReopenedAxisSine"]}});
        let mut requirements=surface.clone();requirements["radialInterfaces"]=json!([interface]);
        let proof=crate::owned_surface::verify_radial_interfaces(&output,&requirements,surface_policy,b,c)?;
        let checked=crate::owned_skin::execute(&output,&required,rig_policy,false,b,c)?;
        if checked["state"]!="native-rig-predicates-satisfied"{return Err("E_EVIDENCE: native reconstructed bearing hinge does not preserve independent pose geometry".into());}
        Ok(json!({"state":"measured-native-hinges-bound","asset":output,"rigRequirements":required,"surfaceRequirements":requirements,
            "radialInterfaceVerification":proof,"hinges":[{"joint":joint_id,"pin":inner,"bore":outer,"localAxis":[0.,0.,1.],
            "worldAxis":axis,"actualMeasuredAxisOriginMetres":origin,"alignedPivotMetres":origin,"alternateMeasuredAngleRadians":angle,
            "originalAlternatePoseObservations":pose_proof,"independentlyReexpressedHeldoutPoses":true,
            "independentOriginalCaptureQualification":true,"jointEnvelopeEmpiricallyQualified":false}]}))
    })?;
    b.reserve(crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(out)
}
