//! Select the unique actual finite load-bearing source corner over each
//! retained phase, rather than treating an authored example anchor as a
//! perpetual closest feature. No sampled closeness gives contact authority.
use crate::owned_mechanics as mechanics;
use super::super::{bytes,collision,continuous::Path,expression,metric,real,size,vector,Budget,Result,Value};
use super::{AtomicBool,BTreeMap,BTreeSet,json};

const PRIVATE_DIGEST:&str="compiledOriginalFiniteFocalSelectionDigest";
struct Choice<'a>{id:&'a str,chart:mechanics::cartesian_face_slide::Chart,points:[[&'a Value;3];6],corner:usize,preview:Value,impact_weights:Option<[f64;3]>}

pub(super) struct Prepared<'a>{pub input:Value,choices:Vec<Choice<'a>>,limits:[usize;2],source_digest:String,
    free_preview_law:&'static str}
pub(super) fn enrolled(program:&Value)->bool{
    !program["continuous"]["forceBalance"]["automaticFiniteFocalSelection"].is_null()
}

/// Reproduce the actual contact-free step predictor under the original
/// physical metric. Its output proposes a finite focal row only; independent
/// swept geometry and finite traction on the solved path still decide.
fn free_preview_velocity(inputs:&Value,program:&Value,state:expression::State<'_>,dt:f64,
    b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,&'static str)>{
    let n=state.coordinates.len();
    if mechanics::optional(inputs,"massMatrix").is_some(){
        // Match the native nonlinear solve's first contact-free target:
        // the initial iterate is the original q and v, evaluated on the
        // physical endpoint clock. Nomination is not a converged iterate.
        let end=state.time.ok_or("E_CLOCK: original focal preview start")?+dt;
        if !end.is_finite(){return Err("E_CLOCK: original focal preview end overflow".into());}
        let endpoint=expression::State{coordinates:state.coordinates,velocity:state.velocity,time:Some(end)};
        let metric=metric::Metric::parse(inputs,endpoint,program,b,c)?;
        let mut applied=metric::forces(inputs,endpoint,program,b,c)?;
        for (f,inertial) in applied.iter_mut().zip(&metric.inertial){
            b.charge(4,c)?;*f-=inertial;
        }
        let acceleration=metric.inverse(&applied,b,c)?;
        b.reserve(bytes(n,8)?)?;
        let velocity=state.velocity.iter().zip(acceleration).map(|(&v,a)|v+dt*a).collect::<Vec<_>>();
        return Ok((velocity,"original-configuration-inertia-first-free-iterate"));
    }
    let force=metric::forces(inputs,state,program,b,c)?;
    if let Some(viscous)=mechanics::viscous::Viscous::read(inputs,program,n,b,c)?{
        let effective=viscous.effective(dt,b,c)?;
        let next=viscous.predict(&effective,state.velocity,&force,dt,b,c)?;
        return Ok((next,"original-diagonal-inertia-and-viscous-free-step"));
    }
    let metric=metric::Metric::parse(inputs,state,program,b,c)?;
    let a=metric.inverse(&force,b,c)?;
    b.reserve(bytes(n,8)?)?;
    let velocity=state.velocity.iter().zip(a).map(|(&v,a)|v+dt*a).collect::<Vec<_>>();
    Ok((velocity,"original-fixed-inertial-free-step"))
}

pub(super) fn prepare<'a>(program:&Value,inputs:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Prepared<'a>>>{
    if inputs.get(PRIVATE_DIGEST).is_some(){return Err("E_AUTHORITY: external inputs cannot forge a compiled focal selection".into());}
    if !enrolled(program){return Ok(None);}
    let force_policy=&program["continuous"]["forceBalance"];
    let profile=&force_policy["automaticFiniteFocalSelection"];
    if force_policy["requireFiniteLoadSupportWindows"]!=true||
        profile.as_object().is_none_or(|v|v.len()!=3){
        return Err("E_SCOPE: actual automatic finite focal selection requires signed constraint identities and a bounded continuous force observer".into());
    }
    let [maximum,depth]=[size(&profile["maximumIntervalsPerPair"])?,size(&profile["maximumDepth"])?];
    let roster=super::timed_projection::roster(program,inputs,b,c)?.ok_or("E_SCOPE: exact original focal seat clocks")?;
    let names=profile["constraints"].as_array().filter(|v|!v.is_empty()&&v.len()<=256)
        .ok_or("E_SCOPE: bounded actual signed focal-pair candidates")?;
    if maximum==0||maximum>4096||depth==0||depth>24{
        return Err("E_LIMIT: bounded dyadic sweep to resolve original finite focal candidates".into());
    }
    let mut active=BTreeSet::new();let mut identities=BTreeSet::new();
    b.reserve(bytes(names.len(),384)?)?;
    for row in names{
        b.charge(24,c)?;
        let id=row.as_str().filter(|name|!name.is_empty()&&name.len()<=256).ok_or("E_SCOPE: exact original focal constraint identity")?;
        if !identities.insert(id){return Err("E_BINDING: duplicate focal selection authority".into());}
        let Some(&admitted)=roster.get(id)else{return Err("E_SCOPE: nominated original pair has no signed finite seat window".into());};
        if admitted{active.insert(id);}
    }
    if active.is_empty(){return Ok(None);}
    let mixed=mechanics::optional(inputs,"viscousMetric").is_some();
    let configuration=mechanics::optional(inputs,"massMatrix").is_some();
    if ["discoverContactImpact","forceExpressions","potentialExpression",
        "sweptBodyContacts"].into_iter().any(|key|mechanics::optional(inputs,key).is_some())||
        program["warmStart"]==true||inputs["signedBallisticFlight"]==true||real(&inputs["damping"])?!=0.||
        mixed&&(configuration||force_policy["allowMixedViscousFiniteManifold"]!=true){
        return Err("E_SCOPE: auto focal nomination needs a cold signed finite phase with a verified physical step metric and constant source forces; event handling is separate".into());
    }
    let impact=mechanics::optional(inputs,"initialContactImpact");
    if (mixed||configuration)&&impact.is_some(){
        return Err("E_SCOPE: this mixed or configuration-inertia finite focal nomination may not authorize a seating impulse".into());
    }
    if impact.is_some(){
        if !mechanics::cartesian_face_slide::admits_seating_impulse(program,inputs,&roster,b,c)?{
            return Err("E_SCOPE: nominated physical corner may receive only an authorized inelastic seat impulse at its exact signed boundary".into());
        }
    }else if mechanics::optional(inputs,"contactImpactBoundary").is_some(){
        return Err("E_SCOPE: an exact boundary alone does not authorize a focal impact".into());
    }
    let impacting=|id:&str|impact.is_some_and(|law|law["constraint"]==id||
        law["contacts"].as_array().is_some_and(|rows|rows.iter().any(|row|row["constraint"]==id)));
    let maximum_coordinates=size(&force_policy["maximumCoordinates"])?;
    let n=inputs["state"]["coordinates"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum_coordinates)
        .ok_or("E_LIMIT: bounded actual focal projection phase extent")?.len();
    let q=vector(&inputs["state"]["coordinates"],n,b)?;let v=vector(&inputs["state"]["velocity"],n,b)?;
    let time=real(&inputs["time"])?;let dt=real(&inputs["dt"])?;
    let cubic=match inputs["trajectory"]["interpolation"].as_str(){
        Some("linear")=>false,Some("cubic-hermite")=>true,_=>return Err("E_SCOPE: actual retained native coordinate interpolation".into()),
    };
    let state=expression::State{coordinates:&q,velocity:&v,time:Some(time)};
    if dt<=0.{return Err("E_CLOCK: positive original finite focal child duration".into());}
    let (v1,free_preview_law)=b.with_live_scope(|b|free_preview_velocity(inputs,program,state,dt,b,c))?;
    b.reserve(bytes(n,16)?)?;
    // The ordinary XPBD free target is symplectic drift with the actual
    // free velocity update. This path never supplies acceptance.
    let q1=(0..n).map(|i|q[i]+dt*v1[i]).collect::<Vec<_>>();
    if q1.iter().chain(&v1).any(|x|!x.is_finite()){return Err("E_NUMERIC: actual free focal nomination preview".into());}
    let preview=Path{previous:&q,previous_velocity:&v,current:&q1,current_velocity:&v1,dt,cubic};
    let geometry=&inputs["collisionGeometry"];
    let sources=inputs["constraints"].as_array().ok_or("E_BINDING: actual nominated original mechanics rows")?;
    let mut matched=BTreeMap::new();
    b.reserve(bytes(sources.len(),160)?)?;
    for (i,row) in sources.iter().enumerate(){
        b.charge(24,c)?;
        let id=row["id"].as_str().ok_or("E_BINDING: original constraint identity")?;
        if matched.insert(id,i).is_some(){return Err("E_BINDING: overlapping original constraint identities".into());}
    }
    let mut input=mechanics::copy(inputs,b,c)?;
    let mut choices=Vec::new();
    b.reserve(bytes(active.len(),std::mem::size_of::<Choice<'_>>())?)?;choices.try_reserve_exact(active.len())?;
    for requested in active{
        let index=*matched.get(requested).ok_or("E_BINDING: nominated original source law absent")?;
        let original=&sources[index];
        let law=&original["friction"];
        let chart=mechanics::cartesian_face_slide::chart(law)?
            .ok_or("E_SCOPE: actual moving focal material law required for candidate handoff")?;
        if !mechanics::friction::independently_admits_boundary(original,geometry,b,c)?||
            !law["normalOffset"]["value"].as_f64().is_some_and(|v|v==0.){
            return Err("E_SCOPE: original signed zero-thickness finite focal material authority".into());
        }
        let corners=mechanics::affine_impact::original_signed_finite_corners(geometry,&law["geometryBinding"],b,c)?;
        let points=std::array::from_fn(|i|std::array::from_fn(|k|&corners[i/3][i%3][k]));
        let candidate=b.with_live_scope(|b|collision::nominate_swept_source_focal(points,chart,&preview,time,[maximum,depth],program,b,c))?;
        let Some((corner,proof))=candidate else{
            return Err(format!("E_UNIDENTIFIED: no single certified interior original focal corner throughout signed phase {requested}; retain prior checked phases").into());
        };
        let proof_size=mechanics::held(&proof,b,c)?;b.reserve(proof_size)?;
        let impact_weights=if impacting(requested){
            let weights=b.with_live_scope(|b|reopen_instantaneous_material_point(points,corner,state,b,c,program))?;
            Some(weights.ok_or("E_UNIDENTIFIED: actually nominated initial impact point lacks exact finite source weights at the signed event clock")?)
        }else{None};
        let bary=if let Some(real)=impact_weights{real}else{
            let prior=&law["geometryBinding"]["anchors"]["second"]["barycentric"];
            [real(&prior[0])?,real(&prior[1])?,real(&prior[2])?]
        };
        let rebuilt=b.with_live_scope(|b|mechanics::affine_impact::rebind_signed_finite_corner(original,geometry,corners,corner,bary,b,c))?;
        let added=mechanics::held(&rebuilt,b,c)?;
        let removed=mechanics::held(&input["constraints"][index],b,c)?;
        b.reserve(added)?;
        input["constraints"][index]=rebuilt;
        b.release(removed);
        let id=original["id"].as_str().ok_or("E_BINDING: actual focal source identity")?;
        choices.push(Choice{id,chart,points,corner,preview:proof,impact_weights});
    }
    let source_digest=super::journal_digest(program,inputs,b,c)?;
    b.reserve(512)?;
    input[PRIVATE_DIGEST]=json!(&source_digest);
    Ok(Some(Prepared{input,choices,limits:[maximum,depth],source_digest,free_preview_law}))
}

fn reopen_instantaneous_material_point(points:[[&Value;3];6],corner:usize,state:expression::State<'_>,
    b:&mut Budget,c:&AtomicBool,program:&Value)->Result<Option<[f64;3]>>{
    let position=|terms:[&Value;3],b:&mut Budget|->Result<[f64;3]>{
        let mut actual=[0.;3];
        for (out,term) in actual.iter_mut().zip(terms){
            *out=mechanics::initial_impact::rest_position(term,state,true,program,b,c)?;
        }
        Ok(actual)
    };
    let vertex=position(points[corner],b)?;
    let face=[position(points[3],b)?,position(points[4],b)?,position(points[5],b)?];
    let Some(root)=crate::native_geometry::exact_triangle_weights(vertex,face,b,c)?else{return Ok(None);};
    if root.iter().any(|v|v[0]!=v[1]||v[0]<=0.||v[1]>=1.){return Ok(None);}
    let weights=root.map(|range|range[0]);
    if !crate::native_geometry::exact_barycentric_point(vertex,face,weights,b,c)?{return Ok(None);}
    Ok(Some(weights))
}

// Check exact finite seating and continuous force attendance over the
// entire final phase. Lowest-corner nomination by itself is *not* contact.
fn original_seat_coverage(result:&Value,id:&str,corner:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<bool>>{
    let pairs=result["geometry"]["pairs"].as_array().ok_or("E_EVIDENCE: actual original finite geometry proof rows")?;
    let mut roster=None;
    for pair in pairs{
        b.charge(8,c)?;
        let cells=pair["intervals"].as_array().ok_or("E_EVIDENCE: actual original pair interval partition")?;
        let mut from=0.;let mut covered=false;
        for row in cells{
            b.charge(12,c)?;
            let load=&row["exactFiniteLoadSupport"];
            if load["constraint"]!=id{continue;}
            let focal=&row["movingVertexFaceContact"];
            let [a,z]=[real(&row["parameter"][0])?,real(&row["parameter"][1])?];
            let typed_rotating=matches!(load["kind"].as_str(),Some(
                collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND|collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND));
            if a!=from||z<=a||!matches!(load["kind"].as_str(),
                Some(collision::FINITE_CARTESIAN_FACE_SLIDE_KIND|collision::FINITE_OBLIQUE_FACE_SLIDE_KIND|
                    collision::FINITE_ROTATING_FACE_SLIDE_KIND|collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND|
                    collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND))||
                focal["admittedConstraint"]!=id||size(&focal["vertexCorner"])?!=corner||
                typed_rotating&&!collision::sliding_fixed_normal_face_receipt_matches_cell(load,row,pair,b,c)?{
                return Ok(None);
            }
            from=z;covered=true;
        }
        if covered&&(from!=1.||roster.replace(&pair["triangles"]).is_some()){return Ok(None);}
    }
    let Some(pair)=roster else{return Ok(None);};
    let force=&result["continuousManifoldForceBalance"];
    if force["finiteSupportClockConstrained"]!=true||force["solverMultipliersUsed"]!=false{return Ok(None);}
    let mut cursor=0.;let mut compressed=true;
    for cell in force["intervals"].as_array().into_iter().flatten(){
        b.charge(12,c)?;
        let [a,z]=[real(&cell["parameter"][0])?,real(&cell["parameter"][1])?];
        if a!=cursor||z<=a||cell["state"]!="proved"{return Ok(None);}
        let mut actual=None;
        for support in cell["actualFiniteLoadSupport"].as_array().into_iter().flatten(){
            b.charge(8,c)?;
            if support["constraint"]==id&&actual.replace(support).is_some(){return Ok(None);}
        }
        let Some(actual)=actual else{return Ok(None);};
        if &actual["actualTriangles"]!=pair{return Ok(None);}
        compressed&=actual["normalLoadNewtons"][0].as_f64().is_some_and(|value|value>0.);
        cursor=z;
    }
    Ok((cursor==1.).then_some(compressed))
}

impl Prepared<'_>{
    /// Reconstruct from solved, independently retained adjacent native
    /// states; the free-path nomination never substitutes for this proof.
    pub(super) fn actual(&self,program:&Value,solution:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let retained=&solution["continuousVerification"];
        let observed=&retained["path"];
        let n=self.input["state"]["coordinates"].as_array().ok_or("E_BINDING: actual nominated phase coordinates")?.len();
        let mut records=Vec::new();
        b.reserve(bytes(self.choices.len(),640)?.checked_add(2048).ok_or("E_LIMIT: complete selected actual swept focal proof")?)?;
        records.try_reserve_exact(self.choices.len())?;
        if retained["state"]!="proved"||retained["geometry"]["state"]!="proved"||retained["coverageComplete"]!=true||
            observed["sourceClock"]!=self.input["clock"]{
            return Ok(json!({"state":"unresolved-after-solve","originalSourceDigest":self.source_digest,"switching":false}));
        }
        let q=vector(&observed["startCoordinates"],n,b)?;let v=vector(&observed["startVelocity"],n,b)?;
        let z=vector(&observed["endCoordinates"],n,b)?;let w=vector(&observed["endVelocity"],n,b)?;
        let path=Path{previous:&q,previous_velocity:&v,current:&z,current_velocity:&w,dt:real(&self.input["dt"])?,
            cubic:self.input["trajectory"]["interpolation"]=="cubic-hermite"};
        let time=real(&self.input["time"])?;
        for row in &self.choices{
            let Some(compressive)=original_seat_coverage(retained,row.id,row.corner,b,c)?else{
                return Ok(json!({"state":"unresolved-finite-seating","constraint":row.id,"originalSourceDigest":self.source_digest,"switching":false}));
            };

            let actual=b.with_live_scope(|b|collision::nominate_swept_source_focal(row.points,row.chart,&path,time,self.limits,program,b,c))?;
            let Some((corner,witness))=actual else{
                return Ok(json!({"state":"unresolved-original-sweep","constraint":row.id,"originalSourceDigest":self.source_digest,"switching":false}));
            };
            if corner!=row.corner{
                return Ok(json!({"state":"unresolved-feature-change","constraint":row.id,"originalSourceDigest":self.source_digest,"switching":false}));
            }
            let retained=mechanics::held(&witness,b,c)?.checked_add(mechanics::held(&row.preview,b,c)?)
                .ok_or("E_LIMIT: retained original focal sweep evidence")?;b.reserve(retained)?;
            records.push(json!({"constraint":row.id,"chosenOriginalCorner":corner,"freeDriftNomination":row.preview,
                "resolvedCompressiveLoadThroughout":compressive,"actualInstantaneousImpactFaceWeights":row.impact_weights,
                "independentlyVerifiedResolvedSweep":witness}));
        }
        Ok(json!({"state":"proved","originalSourceDigest":self.source_digest,"completeActualCoverage":true,
            "originalFreePreviewLaw":self.free_preview_law,"freePredictionUsedAsAcceptedContact":false,
            "closestFeatureSwitchingCertified":false,"selectedFiniteRelations":records}))
    }
}

#[cfg(test)]
mod mixed_free_prediction_source_tests{
    use super::*;
    #[test]
    fn focal_preview_uses_original_finite_viscous_step_not_artificial_inertia()->Result<()>{
        let program=json!({
            "continuous":{"forceBalance":{"schema":"asterion.native-affine-manifold-force-balance-policy/1",
                "requireFiniteLoadSupportWindows":true,"allowMixedViscousFiniteManifold":true}},
            "forceSolve":{"allowMixedInertialViscousMetric":true}});
        let inputs=json!({"coordinateUnits":["m","m"],"forceUnits":["N","N"],"damping":0.,"forces":[2.,3.],
            "viscousMetric":{"schema":"asterion.native-mixed-inertial-viscous-metric/1",
                "diagonalMassKg":[0.,2.],"diagonalDragKgPerSecond":[4.,0.]}});
        let q=[0.,0.];let v=[123.,1.];
        let state=expression::State{coordinates:&q,velocity:&v,time:Some(0.)};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let (actual,law)=free_preview_velocity(&inputs,&program,state,0.125,&mut b,&c)?;
        assert_eq!(law,"original-diagonal-inertia-and-viscous-free-step");
        assert_eq!(actual,[0.5,1.1875]);
        Ok(())
    }

    #[test]
    fn focal_preview_observes_original_configuration_inertial_force_at_end_clock()->Result<()>{
        let program=json!({"maximumExpressionDepth":12,"maximumExpressionNodes":128});
        let inputs=json!({"forces":[5.],"massMatrix":{"entries":[[
            {"op":"add","args":[{"op":"constant","value":2.},{"op":"time"}]}]]}});
        let q=[0.];let v=[1.];
        let state=expression::State{coordinates:&q,velocity:&v,time:Some(1.)};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let (actual,law)=free_preview_velocity(&inputs,&program,state,1.,&mut b,&c)?;
        assert_eq!(law,"original-configuration-inertia-first-free-iterate");
        assert_eq!(actual,[2.]); // 1 + (5 - dM/dt * 1)/M(2)
        Ok(())
    }
}
