//! Rebuild a garment's authorized finite contact roster from each true input
//! pose and a bounded swept predictor. Prediction proposes rows; actual XPBD
//! and its original-scene continuous verifier remain the only acceptance.
use super::*;
use super::super::{continuous::Path,interval::{self,Range}};

const SOURCE:&str="sweptBodyContacts";
type FaceKey<'a>=(&'a str,usize);
struct Envelope{bounds:SurfaceBounds,samples:Vec<Vector>}
#[derive(Clone,Copy)]
struct Candidate{fraction:f64,distance:f64,corner:usize,weight:Vector}

pub(in super::super) fn enrolled(inputs:&Value)->bool{
    super::super::optional(&inputs["collisionGeometry"],SOURCE).is_some()
}
fn predict(inputs:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Vec<f64>,Vec<f64>,Vec<f64>,f64,f64,&'static str)>{
    let n=rows(&inputs["state"]["coordinates"],"E_SHAPE: actual incoming deformable-contact phase")?.len();
    let mut read=|field:&str|super::super::vector(&inputs["state"][field],n,b);
    let q=read("coordinates")?;let v=read("velocity")?;
    let time=real(&inputs["time"])?;let dt=real(&inputs["dt"])?;let damping=real(&inputs["damping"])?;
    if n==0||dt<=0.||!((time+dt).is_finite())||damping<0.||!((damping*dt).is_finite()){
        return Err("E_CLOCK: finite incoming actual garment/body step for swept rediscovery".into());
    }
    use super::super::{affine_time::ForceLaw,metric};
    let (z,p,law)=b.with_live_scope(|b|->Result<(Vec<f64>,Vec<f64>,&'static str)>{
        // Use the physical contact-free target that motivates this same
        // XPBD step, not a second start-time inertia/force interpretation.
        // The actual constrained solve and its geometry still decide.
        let endpoint=expression::State{coordinates:&q,velocity:&v,time:Some(time+dt)};
        let kinetic=metric::Metric::parse(inputs,endpoint,program,b,c)?;
        b.reserve(bytes(n,16)?)?;
        if let Some(affine)=ForceLaw::read(inputs,program,n,damping,b,c)?{
            let initial=expression::State{coordinates:&q,velocity:&v,time:Some(time)};
            let force=metric::forces(inputs,initial,program,b,c)?;
            let start=kinetic.inverse(&force,b,c)?;let jerk=kinetic.inverse(&affine.slope,b,c)?;
            let p=(0..n).map(|i|v[i]+dt*(start[i]+0.5*dt*jerk[i])).collect::<Vec<_>>();
            let z=(0..n).map(|i|q[i]+dt*(v[i]+dt*(0.5*start[i]+dt/6.*jerk[i]))).collect::<Vec<_>>();
            return Ok((z,p,"original-affine-time-unconstrained-cubic"));
        }
        let mut force=metric::forces(inputs,endpoint,program,b,c)?;
        for (f,inertial) in force.iter_mut().zip(&kinetic.inertial){
            b.charge(4,c)?;*f-=inertial;
        }
        let drift=kinetic.inverse(&force,b,c)?;
        let factor=libm::exp(-damping*dt);
        let p=v.iter().zip(&drift).map(|(&v,&a)|factor*v+dt*a).collect::<Vec<_>>();
        let z=q.iter().zip(&p).map(|(&q,&v)|q+dt*v).collect::<Vec<_>>();
        Ok((z,p,"original-kinetic-first-free-iterate"))
    })?;
    if p.iter().chain(&z).any(|x|!x.is_finite()){return Err("E_NUMERIC: finite actual rest/drive swept predictor".into());}
    b.reserve(bytes(n,16)?)?;Ok((q,v,z,p,time,dt,law))
}
fn at(u:f64,path:&Path<'_>,coordinate:&mut [f64],velocity:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(bytes(coordinate.len(),48)?,c)?;
    let dt=path.dt;
    for i in 0..coordinate.len(){
        let a=path.previous[i];let z=path.current[i];
        let da=path.previous_velocity[i];let dz=path.current_velocity[i];
        if !path.cubic{
            coordinate[i]=if u==0.{a}else if u==1.{z}else{a+(z-a)*u};
            velocity[i]=(z-a)/dt;
        }else if u==0.||u==1.{
            (coordinate[i],velocity[i])=if u==0.{(a,da)}else{(z,dz)};
        }else{
            let u2=u*u;let u3=u2*u;
            coordinate[i]=(2.*u3-3.*u2+1.)*a+(u3-2.*u2+u)*dt*da+(-2.*u3+3.*u2)*z+(u3-u2)*dt*dz;
            velocity[i]=((6.*u2-6.*u)*(a-z))/dt+(3.*u2-4.*u+1.)*da+(3.*u2-2.*u)*dz;
        }
        if !coordinate[i].is_finite()||!velocity[i].is_finite(){return Err("E_NUMERIC: actual finite swept predictor phase".into());}
    }
    Ok(())
}
fn material_poses<'a>(geometry:&Geometry<'a>,needed:&BTreeSet<&'a str>,path:&Path<'_>,time:f64,steps:usize,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<FaceKey<'a>,Envelope>>{
    let length=path.previous.len();
    b.reserve(bytes(steps,128)?.checked_add(bytes(length,16)?.checked_mul(u64::try_from(steps)?)
        .ok_or("E_LIMIT: actual shared swept phase vectors")?).ok_or("E_LIMIT: actual shared swept phase receipt")?)?;
    let mut phases=Vec::new();phases.try_reserve_exact(steps)?;
    for phase in 0..steps{
        let fraction=phase as f64/(steps-1)as f64;
        let mut coordinates=vec![0.;length];let mut velocity=vec![0.;length];
        at(fraction,path,&mut coordinates,&mut velocity,b,c)?;
        phases.push((time+path.dt*fraction,coordinates,velocity));
    }
    let u=Range::interval(0.,1.);
    let position=|i|path.value(i,u,false);let rate=|i|path.value(i,u,true);
    let state=interval::State{coordinate:&position,velocity:&rate,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
    let mut posed=BTreeMap::new();
    for (&(component,index),&point) in &geometry.vertices{
        b.charge(16,c)?;
        if !needed.contains(component){continue;}
        b.reserve(bytes(steps,24)?.checked_add(128).ok_or("E_LIMIT: actual swept material sample storage")?)?;
        let source=triple(point)?;
        let mut directed=SurfaceBounds{lo:[f64::NEG_INFINITY;3],hi:[f64::INFINITY;3]};
        for (axis,term) in source.iter().enumerate(){
            let v=b.with_live_scope(|b|interval::evaluate(term,&state,program,b,c))?;
            if v.defined{directed.lo[axis]=v.low;directed.hi[axis]=v.high;}
        }
        let mut values=Vec::new();values.try_reserve_exact(steps)?;
        for (clock,coordinates,velocity) in &phases{
            let state=expression::State{coordinates,velocity,time:Some(*clock)};
            let mut xyz=[0.;3];for k in 0..3{xyz[k]=expression::scalar(&source[k],state,program,b,c)?;}
            values.push(xyz);
        }
        posed.insert((component,index),Envelope{bounds:directed,samples:values});
    }
    Ok(posed)
}
fn triangle<'a,'k>(poses:&'a BTreeMap<FaceKey<'k>,Envelope>,component:&'k str,face:[usize;3])->Result<[&'a Envelope;3]>{
    Ok([poses.get(&(component,face[0])).ok_or("E_BINDING: original swept vertex")?,
        poses.get(&(component,face[1])).ok_or("E_BINDING: original swept vertex")?,
        poses.get(&(component,face[2])).ok_or("E_BINDING: original swept vertex")?])
}
fn bounds(points:[&Envelope;3])->SurfaceBounds{
    SurfaceBounds{lo:std::array::from_fn(|i|points.iter().map(|p|p.bounds.lo[i]).fold(f64::INFINITY,f64::min)),
        hi:std::array::from_fn(|i|points.iter().map(|p|p.bounds.hi[i]).fold(f64::NEG_INFINITY,f64::max))}
}
fn sample(points:[&Envelope;3],time:usize)->[Vector;3]{points.map(|one|one.samples[time])}
fn signed_plane_distance(point:Vector,face:[Vector;3])->Option<f64>{
    let n=cross(sub(face[1],face[0]),sub(face[2],face[0]));
    let extent=norm(n);
    let value=dot(sub(point,face[0]),n)/extent;
    (extent>0.&&extent.is_finite()&&value.is_finite()).then_some(value)
}
fn feature(a:[&Envelope;3],body:[&Envelope;3],steps:usize,offset:f64,reach:f64,tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Candidate>>{
    let begin=sample(body,0);let origin=sample(a,0);
    let mut result:Option<Candidate>=None;
    for i in 0..steps{
        let face=sample(body,i);
        for (corner,point) in sample(a,i).into_iter().enumerate(){
            b.charge(32,c)?;
            // Never install a persistent infinite-plane halfspace for
            // a garment arriving from the back of this finite face.
            if signed_plane_distance(origin[corner],begin).is_none_or(|v|v<offset-tolerance){continue;}
            if let Some((distance,weight))=rest_contact_seat(point,face,offset+reach,-reach,tolerance,b,c)?{
                // Most threatening admitted actual face point. If multiple
                // points tie, retain the first source phase/local corner
                // only as a deterministic nominated equation, not pressure.
                if result.is_none_or(|r|distance<r.distance){
                    result=Some(Candidate{fraction:i as f64/(steps-1)as f64,distance,corner,weight});
                }
            }
        }
    }
    Ok(result)
}
type Pair<'a>=(FaceKey<'a>,FaceKey<'a>);
fn canonical(a:FaceKey<'_>,z:FaceKey<'_>)->bool{a<=z}
fn signed_pairs<'a>(rows:&'a [Value],b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<Pair<'a>>>{
    let mut result=BTreeSet::new();
    for row in rows{
        b.charge(32,c)?;
        let enrollment=&row["friction"]["geometryBinding"];
        let key=|side:&str|->Option<FaceKey<'a>>{
            let face=&enrollment[side];
            Some((face["component"].as_str()?,usize::try_from(face["triangle"].as_u64()?).ok()?))
        };
        let (Some(a),Some(z))=(key("first"),key("second"))else{continue;};
        b.reserve(128)?;result.insert(if canonical(a,z){(a,z)}else{(z,a)});
    }
    Ok(result)
}
pub(in super::super) fn prepare(inputs:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let (expanded,receipt)=b.with_live_scope(|b|{
        let active=&inputs["collisionGeometry"];let authority=&active[SOURCE];
        if authority["schema"]!="asterion.native-swept-garment-body-contact-sources/1"||
            program["collision"]["allowBoundSurfaceContact"]!=true||program["continuous"].is_null()||program["warmStart"]==true||
            program["collision"]["contactLawWindows"].is_array()||
            program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true||
            ["initialContactImpact","discoverContactImpact","contactImpactBoundary","viscousMetric"].iter()
                .any(|k|super::super::optional(inputs,k).is_some())||inputs["signedBallisticFlight"]==true{
            return Err("E_SCOPE: moving garment contact needs signed non-warm-started inertia, no competing finite-clock or ballistic response".into());
        }
        let profiles=rows(&authority["profiles"],"E_SCOPE: actual swept material enrollment")?;
        let authored=rows(&inputs["constraints"],"E_TYPE: actual original XPBD constraints")?;
        let limit=size(&authority["maximumConstraints"])?;
        if profiles.is_empty()||authored.is_empty()||authored.len()>limit{return Err("E_SCOPE: complete bounded original XPBD objective and swept contact enrollment".into());}
        let already=signed_pairs(authored,b,c)?;
        let (q,v,z,p,time,dt,predictor_law)=predict(inputs,program,b,c)?;
        let cubic=match inputs["trajectory"]["interpolation"].as_str(){
            Some("cubic-hermite")=>true,Some("linear")=>false,_=>return Err("E_TYPE: actual swept material clock interpolation".into())};
        let path=Path{previous:&q,previous_velocity:&v,current:&z,current_velocity:&p,dt,cubic};
        let geometry=Geometry::read(active,b,c)?;
        let mut required=BTreeSet::new();let mut unique=BTreeSet::new();let mut steps=3;
        for profile in profiles{
            b.charge(64,c)?;b.reserve(256)?;
            let component=identity(profile,"component")?;
            let role=size(&profile["materialProfileIndex"])?;
            let prefix=format!("native-deformable:{role}:");
            let mut authored_material=false;
            for row in authored{
                b.charge(24,c)?;
                if row["nativeMaterialComponent"]==component&&row["kind"]=="equal"&&row["id"].as_str().is_some_and(|v|v.starts_with(&prefix)){
                    authored_material=true;break;
                }
            }
            if !unique.insert(component)||!authored_material||
                geometry.faces.range((component,0)..=(component,usize::MAX)).next().is_none(){
                return Err("E_BINDING: actual distinct independently materialized deformable component required".into());
            }
            required.insert(component);
            let request=&profile["contactInduction"];
            if request["schema"]!="asterion.native-rest-enrolled-body-contact/1"||request["rediscoverEachStep"]!=true{
                return Err("E_BINDING: signed original moving enrollment requires explicit continuous rediscovery".into());
            }
            let extent=size(&request["minimumPredictorSamples"])?;
            if !(3..=17).contains(&extent){return Err("E_SCOPE: bounded predictive finite-face samples".into());}
            steps=steps.max(extent);
            let scoped=rows(&request["bodyComponents"],"E_SCOPE: actual reviewed physical body components")?;
            if scoped.is_empty(){return Err("E_SCOPE: swept garment contact needs original body scope".into());}
            let mut bodies=BTreeSet::new();
            for body in scoped{
                b.charge(16,c)?;b.reserve(128)?;
                let body=body.as_str().ok_or("E_BINDING: original physical body identity")?;
                if body==component||!bodies.insert(body)||geometry.faces.range((body,0)..=(body,usize::MAX)).next().is_none(){
                    return Err("E_BINDING: unique independently nominated body triangle roster".into());
                }
                required.insert(body);
            }
        }
        let posed=material_poses(&geometry,&required,&path,time,steps,program,b,c)?;
        let mut admitted=Vec::new();let mut receipts=Vec::new();
        for row in authored{admitted.try_reserve(1)?;b.reserve(64)?;admitted.push(copy(row,b,c)?);}
        for profile in profiles{
            let cloth=identity(profile,"component")?;
            let role=size(&profile["materialProfileIndex"])?;
            let source=&profile["contactInduction"];
            let reach=real(&source["searchDistanceMetres"])?;
            let tolerance=real(&source["maximumProjectionMismatchMetres"])?;
            let padding=real(&source["sweptBroadPhasePaddingMetres"])?;
            let residual=nonnegative(source,"continuousGapToleranceMetres")?;
            let material_friction=super::terminal_friction::read_policy(source,&program["frictionSolve"],b,c)?;
            let max_pairs=size(&source["maximumExaminedPairs"])?;
            let max_rows=size(&source["maximumContacts"])?;
            if reach<=0.||tolerance<=0.||tolerance>=reach||padding<0.||max_pairs==0||max_rows==0||max_rows>limit{
                return Err("E_SCOPE: bounded traced material candidate union and physically calibrated tolerance".into());
            }
            let cloth_radius=real(&active["surfacePhysics"][cloth]["thickness"])?;
            let (mut examined,mut broad,mut unresolved,mut induced,mut externally_bound)=(0usize,0usize,0usize,0usize,0usize);
            for (slot,owner) in rows(&source["bodyComponents"],"E_BINDING: enrolled exact source body IDs")?.iter().enumerate(){
                let body=owner.as_str().ok_or("E_BINDING: actual original body ID")?;
                let radius=real(&active["surfacePhysics"][body]["thickness"])?;
                let offset=radius+cloth_radius;let expansion=Range::exact(offset).add(Range::exact(reach)).add(Range::exact(padding));
                if radius<0.||cloth_radius<0.||!offset.is_finite()||!expansion.defined{
                    return Err("E_NUMERIC: actual swept physical radii or prediction padding".into());
                }
                for (&(_,body_face),&body_vertices) in geometry.faces.range((body,0)..=(body,usize::MAX)){
                    let body_source=triangle(&posed,body,body_vertices)?;let sweeping=bounds(body_source);
                    let body_terms=[geometry.point(body,body_vertices[0])?,geometry.point(body,body_vertices[1])?,geometry.point(body,body_vertices[2])?];
                    for (&(_,cloth_face),&cloth_vertices) in geometry.faces.range((cloth,0)..=(cloth,usize::MAX)){
                        b.charge(192,c)?;
                        if examined==max_pairs{return Err("E_LIMIT: complete original body/garment swept pair union exceeds signed work bound".into());}
                        examined+=1;
                        let cloth_source=triangle(&posed,cloth,cloth_vertices)?;
                        if !sweeping.overlaps(bounds(cloth_source),expansion.high){continue;}
                        broad+=1;
                        let (a,z)=((cloth,cloth_face),(body,body_face));
                        b.charge(u64::from(usize::BITS),c)?;
                        if already.contains(&(if canonical(a,z){(a,z)}else{(z,a)})){externally_bound+=1;continue;}
                        let Some(pick)=feature(cloth_source,body_source,steps,offset,reach,tolerance,b,c)?else{unresolved+=1;continue;};
                        if induced==max_rows||admitted.len()==limit{return Err("E_LIMIT: actual moving garment contact union exceeds signed XPBD extent".into());}
                        let anchor=[geometry.point(cloth,cloth_vertices[0])?,geometry.point(cloth,cloth_vertices[1])?,geometry.point(cloth,cloth_vertices[2])?];
                        let identity=format!("native-deformable:{role}:swept-contact:{slot}:{cloth_face}:{body_face}");
                        let law=compile_contact(active,cloth,cloth_face,anchor,body,body_face,body_terms,pick.corner,pick.weight,offset,residual,
                            &identity,json!({"predictorParameter":pick.fraction,"predictorSignedDistanceMetres":pick.distance,
                                "independentSweptVerificationRequired":true,"dynamicFirstImpactOrLoadedPressureAsserted":false}),material_friction,b,c)?;
                        let extent=held(&law,b,c)?;b.reserve(extent.checked_add(896).ok_or("E_LIMIT: actual rediscovered contact law")?)?;
                        receipts.try_reserve(1)?;
                        receipts.push(json!({"constraint":identity,"cloth":{"component":cloth,"triangle":cloth_face,"corner":pick.corner},
                            "body":{"component":body,"triangle":body_face,"weights":pick.weight},"predictedPhase":pick.fraction}));
                        admitted.try_reserve(1)?;admitted.push(law);induced+=1;
                    }
                }
            }
            b.reserve(1024)?;
            receipts.push(json!({"component":cloth,"allScopedPairsExamined":examined,"sweptCandidatePairs":broad,
                "existingAuthorizedPairsReused":externally_bound,"inducedFinitePairs":induced,"candidatePairsWithoutFiniteNomination":unresolved}));
        }
        let mut expanded=serde_json::Map::new();
        for (key,value) in inputs.as_object().ok_or("E_TYPE: actual original mechanical input")?{
            if key!="constraints"{b.reserve(128)?;expanded.insert(key.clone(),copy(value,b,c)?);}
        }
        expanded.insert("constraints".into(),Value::Array(admitted));
        let mut receipt=json!({"schema":"asterion.native-swept-garment-body-contact-result/1","wholePredictorClock":[0.,1.],"predictorLaw":predictor_law,
            "scope":"original interval predictor union nominates finite constraints; actual XPBD path separately verified",
            "contactFrame":"actual source world body triangle","frictionComputed":false,"predictorCertifiedAsActualTrajectory":false});
        receipt.as_object_mut().ok_or("E_INVARIANT: actual moving garment contact receipt")?.insert("scopedNominations".into(),Value::Array(receipts));
        Ok((Value::Object(expanded),receipt))
    })?;
    let bytes=held(&expanded,b,c)?.checked_add(held(&receipt,b,c)?).ok_or("E_LIMIT: actual live swept contact inputs")?;
    b.reserve(bytes)?;Ok((expanded,receipt))
}

#[cfg(test)]
mod future_migration {
    use super::*;
    #[test]
    fn original_configuration_inertia_moves_the_actual_swept_garment_candidate_envelope()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let program=json!({"maximumExpressionDepth":12,"maximumExpressionNodes":128});
        let inputs=json!({"time":1.,"dt":1.,"damping":0.,"state":{"coordinates":[0.],"velocity":[1.]},
            "forces":[5.],"massMatrix":{"entries":[[
                {"op":"add","args":[{"op":"constant","value":2.},{"op":"time"}]}]]}});
        let (q,v,z,p,time,dt,law)=predict(&inputs,&program,&mut b,&cancel)?;
        // M(2)=4 and dM/dt * v = 1; the actual nominal free endpoint
        // reaches x=2, not the old start-force/inertia endpoint 8/3.
        assert_eq!((z[0],p[0],law),(2.,2.,"original-kinetic-first-free-iterate"));
        let path=Path{previous:&q,previous_velocity:&v,current:&z,current_velocity:&p,dt,cubic:false};
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
            "vertices":[
                {"id":0,"source":{"component":"cloth","vertex":0},"position":[{"op":"coordinate","index":0},0.,0.]},
                {"id":1,"source":{"component":"cloth","vertex":1},"position":[0.,1.,0.]},
                {"id":2,"source":{"component":"cloth","vertex":2},"position":[0.,0.,1.]}],
            "triangles":[{"id":"cloth","source":{"component":"cloth","triangle":0},"vertices":[0,1,2],"thickness":0.}],
            "surfacePhysics":{"cloth":{"domain":"surface","thickness":0.}}});
        let geometry=Geometry::read(&geometry,&mut b,&cancel)?;
        let poses=material_poses(&geometry,&BTreeSet::from(["cloth"]),&path,time,3,&program,&mut b,&cancel)?;
        let observed=&poses[&("cloth",0)];
        assert_eq!(observed.samples[2],[2.,0.,0.]);
        assert!(observed.bounds.hi[0]>=2.&&observed.bounds.hi[0]<8./3.);
        Ok(())
    }

    fn migration_fixture()->Result<(Value,Value,Value,Value,Value,Value)>{
        let (mut scene,mut geometry,mut rest,mut materials,mut program,mut inputs)=super::super::future_workflow::fixture();
        let body=[[0.,0.,0.],[0.5,0.,0.],[0.,1.,0.],[0.8125,0.,0.],[1.8125,0.,0.],[0.8125,1.,0.]];
        scene["components"][1]["vertices"]=json!(body);
        scene["components"][1]["triangles"]=json!([[0,1,2],[3,4,5]]);
        for (i,p) in body.into_iter().enumerate(){
            let posed=json!({"id":i+4,"source":{"component":"torso","vertex":i},"position":[
                {"op":"add","args":[p[0],{"op":"coordinate","index":12}]},p[1],p[2]]});
            let source=json!({"id":i+4,"source":{"component":"torso","vertex":i},"position":p});
            if i<3{geometry["vertices"][i+4]=posed;rest["vertices"][i+4]=source;}
            else{geometry["vertices"].as_array_mut().unwrap().push(posed);rest["vertices"].as_array_mut().unwrap().push(source);}
        }
        let face=json!({"id":3,"source":{"component":"torso","triangle":1},"vertices":[7,8,9],"thickness":0.02});
        geometry["triangles"].as_array_mut().unwrap().push(face.clone());rest["triangles"].as_array_mut().unwrap().push(face);
        materials[0]["attachments"][0]["support"]["barycentric"]=json!([0.25,0.5,0.25]);
        materials[0]["warpCompliance"]=json!(0.8);
        materials[0]["weftCompliance"]=json!(0.8);
        materials[0]["shearCompliance"]=json!(0.8);
        materials[0]["contactInduction"]=json!({"schema":"asterion.native-rest-enrolled-body-contact/1",
            "bodyComponents":["torso"],"maximumExaminedPairs":4,"maximumContacts":4,"searchDistanceMetres":0.2,
            "maximumProjectionMismatchMetres":1e-8,"continuousGapToleranceMetres":1e-6,
            "rediscoverEachStep":true,"minimumPredictorSamples":5,"sweptBroadPhasePaddingMetres":0.001});
        inputs["state"]["velocity"][3]=json!(1.03125);inputs["state"]["velocity"][9]=json!(1.03125);
        inputs["collisionGeometry"]=geometry.clone();
        program["allowNativeBodyContactInduction"]=json!(true);
        program["allowNativeBodyContactRediscovery"]=json!(true);
        program["collision"]["allowBoundSurfaceContact"]=json!(true);
        program["collision"]["maximumVertices"]=json!(10);
        program["frictionSolve"]=json!({"basisTolerance":0.08,"pivotTolerance":1e-10,"maximumIterations":32,"multiplierTolerance":1e-9});
        Ok((scene,geometry,rest,materials,program,inputs))
    }

    #[test]
    fn exact_new_anatomical_face_not_in_rest_roster_is_nominated_and_checked_in_direct_and_reopened_xpbd()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (scene,geometry,rest,materials,mut program,mut inputs)=migration_fixture()?;
        let mut static_material=materials.clone();static_material[0]["contactInduction"]["rediscoverEachStep"]=json!(false);
        let stationary=assemble(&scene,&geometry,&rest,&static_material,&program,&mut b,&cancel)?;
        assert!(!stationary["constraints"].as_array().unwrap().iter().any(|row|
            row["friction"]["geometryBinding"]["second"]["triangle"]==1));
        let active=assemble(&scene,&geometry,&rest,&materials,&program,&mut b,&cancel)?;
        inputs["constraints"]=active["constraints"].clone();
        inputs["collisionGeometry"][SOURCE]=active["sweptBodyContacts"].clone();
        let (expanded,nomination)=prepare(&inputs,&program,&mut b,&cancel)?;
        assert!(expanded["constraints"].as_array().unwrap().iter().any(|row|
            row["friction"]["geometryBinding"]["second"]["triangle"]==1));
        assert!(nomination["scopedNominations"].as_array().unwrap().iter().any(|row|
            row["body"]["triangle"]==1&&row["predictedPhase"].as_f64().is_some_and(|v|v>0.)));
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let proof=&direct["continuousVerification"];
        assert_eq!(proof["geometry"]["state"],"proved");
        assert_eq!(proof["geometry"]["coverageComplete"],true);
        assert_eq!(direct["integration"]["deformableBodyContactRediscovery"]["frictionComputed"],false);
        program["operation"]=json!("constrained-step-stage");
        program["forceSolve"]["maximumProjectionSweepsPerStage"]=json!(1);
        let mut staged=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        if staged["state"]=="yielded"{
            let mut forged=inputs.clone();
            forged["frontier"]=staged["frontier"].clone();
            forged["collisionGeometry"][SOURCE]["profiles"][0]["contactInduction"]["minimumPredictorSamples"]=json!(9);
            assert!(super::super::super::execute(&program,&forged,&mut b,&cancel).is_err());
        }
        for _ in 0..64{
            if staged["state"]=="completed"{break;}
            assert_eq!(staged["state"],"yielded");
            inputs["frontier"]=staged["frontier"].clone();
            staged=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        }
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*proof);
        assert_eq!(staged["solution"]["integration"]["deformableBodyContactRediscovery"],nomination);
        Ok(())
    }
}
