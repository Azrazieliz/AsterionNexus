//! Exact signed-window admission for endpoint XPBD. The caller must supply
//! one actual retained solver clock cell; it must not straddle a handoff.
use super::{json,BTreeMap,Value,Budget,Result,AtomicBool};

pub(super) fn roster<'a>(program:&'a Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<BTreeMap<&'a str,bool>>>{
    let mixed=super::super::viscous::finite_window_policy(program)?;
    let policy=mixed.unwrap_or(&program["continuous"]["forceBalance"]);
    if policy["requireFiniteLoadSupportWindows"]!=true{return Ok(None);}
    if mixed.is_none()&&policy["schema"]!="asterion.native-affine-manifold-force-balance-policy/1"{
        return Err("E_SCOPE: timed projection needs an independent native finite load observer".into());
    }
    let collision=&program["collision"];
    let rows=collision["contactLawWindows"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_SCOPE: timed finite projection requires source-owned contact-law windows")?;
    if rows.iter().any(|row|row.get("startClock").is_none()||row.get("endClock").is_none()){
        return Err("E_CLOCK: generated finite contact steps need exact absolute signed clocks, never phase-relative windows".into());
    }
    let resolved=super::super::collision::contact_windows(collision,inputs,b,c)?;
    let mut roster=BTreeMap::new();
    for (id,phase) in resolved{
        b.charge(16,c)?;b.reserve(128)?;
        let admitted=match phase{
            None=>false,
            Some(range) if range==[0.,1.]=>true,
            Some(_)=>return Err("E_CLOCK: split this XPBD step at the exact authorized finite contact handoff before solving".into()),
        };
        roster.insert(id,admitted);
    }
    Ok(Some(roster))
}

use crate::operative::contracts::Rational;
use std::cmp::Ordering;

// Compare full source rationals before forming any local numerical clock.
// In particular an exact absolute key may lie at a nondyadic outer phase
// (e.g. t=1 in [0,3]); it still becomes an exact endpoint of both children.
fn exact_order(first:&Rational,second:&Rational)->Ordering{
    (i128::from(first.numerator)*i128::from(second.denominator))
        .cmp(&(i128::from(second.numerator)*i128::from(first.denominator)))
}

fn native_clock(first:Rational,second:Rational,b:&mut Budget,c:&AtomicBool)->Result<(f64,f64,Value)>{
    use super::super::interval::rational_clock_key;
    let [a,z]=[first,second].map(rational_clock_key);
    if !a.defined||!z.defined||a.low!=a.high||z.low!=z.high||a.low>=z.low{
        return Err("E_CLOCK: signed finite handoff child endpoints need exact distinct native binary64 keys".into());
    }
    let duration=crate::native_geometry::exact_affine_enclosure(&[-1.,1.],&[a.low,z.low],0.,b,c)?;
    if duration[0]!=duration[1]||duration[0]<=0.||a.low+duration[0]!=z.low{
        return Err("E_CLOCK: signed finite handoff child duration is not exact in the native interval".into());
    }
    b.reserve(1024)?;
    let clock=json!({"start":first,"end":second,"units":"s"});
    let (start,dt)=super::super::cycle::clock_projection(&clock["start"],&clock["end"])?;
    if start!=a.low||dt!=duration[0]{
        return Err("E_CLOCK: signed finite handoff differs from the native source-clock projection".into());
    }
    Ok((start,dt,clock))
}

struct Plan{first:Rational,last:Rational,keys:Vec<Rational>,clocks:Vec<(f64,f64,Value)>,constraints:usize,
    seating_at_first_child:bool,phase_forces:Option<Vec<Vec<f64>>>,phase_impacts:BTreeMap<usize,Value>}

fn plan(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Plan>>{
    let mixed=super::super::viscous::finite_window_policy(program)?;
    let policy=mixed.unwrap_or(&program["continuous"]["forceBalance"]);
    let Some(grant)=super::super::optional(policy,"automaticFiniteContactSubdivision")else{return Ok(None);};
    if mixed.is_some()&&(grant.get("phaseImpacts").is_some()||super::super::optional(inputs,"initialContactImpact").is_some()){
        return Err("E_SCOPE: exact mixed viscous contact subdivision cannot execute impulses".into());
    }
    if policy["requireFiniteLoadSupportWindows"]!=true||
        (mixed.is_none()&&policy["schema"]!="asterion.native-affine-manifold-force-balance-policy/1")||
        grant.as_object().is_none_or(|fields|!fields.contains_key("maximumSegments")||
            fields.keys().any(|key|!matches!(key.as_str(),"maximumSegments"|"phaseForces"|"phaseImpacts"))){
        return Err("E_SCOPE: automatic finite subdivision needs a signed positive segment grant and finite force observer".into());
    }
    let maximum=super::super::size(&grant["maximumSegments"])?;
    if maximum==0||maximum>8193{return Err("E_LIMIT: actual finite subdivision segment grant".into());}
    let collision=&program["collision"];
    if collision["allowBoundSurfaceContact"]!=true{
        return Err("E_SCOPE: finite subdivision cannot supply authority absent a signed bound contact".into());
    }
    let rows=collision["contactLawWindows"].as_array().filter(|v|!v.is_empty()&&v.len()<=4096)
        .ok_or("E_SCOPE: bounded signed absolute finite contact windows")?;
    let clock=&inputs["clock"];
    if clock["units"]!="s"{return Err("E_CLOCK: automatic finite subdivision requires its exact source clock".into());}
    super::super::cycle::validate_step_clock(inputs)?;
    let rational=super::super::cycle::rational;
    let [first,last]=[rational(&clock["start"])?,rational(&clock["end"])?];
    let capacity=rows.len().checked_mul(2).and_then(|v|v.checked_add(2)).ok_or("E_LIMIT: signed finite contact clock cuts")?;
    let mut keys=Vec::new();
    b.reserve(super::super::bytes(capacity,64)?)?;
    keys.try_reserve_exact(capacity)?;
    keys.extend([first,last]);
    let mut names=super::BTreeSet::new();
    for row in rows{
        b.charge(32,c)?;
        let name=row["constraint"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: finite cut source constraint identity")?;
        if row.as_object().is_none_or(|v|v.len()!=3)||!names.insert(name){
            return Err("E_SCOPE: finite cuts are uniquely enrolled exact absolute contact clocks".into());
        }
        let [a,z]=[rational(&row["startClock"])?,rational(&row["endClock"])?];
        if exact_order(&a,&z)!=Ordering::Less{return Err("E_CLOCK: finite support enrollment must advance".into());}
        for key in [a,z]{
            if exact_order(&first,&key)==Ordering::Less&&exact_order(&key,&last)==Ordering::Less{
                keys.push(key);
            }
        }
    }
    b.charge(u64::try_from(keys.len())?.checked_mul(u64::from(usize::BITS)).ok_or("E_LIMIT: exact finite cut ordering")?,c)?;
    keys.sort_unstable_by(exact_order);
    keys.dedup();
    // The same signed E04 mechanics profile is used for every outer
    // Motion step. Localize its global force/impact catalog to this
    // exact half-open phase, otherwise unrelated earlier/later steps
    // would reject valid calibration or accidentally consume an event.
    let mut local_forces=Vec::new();
    if let Some(raw)=super::super::optional(grant,"phaseForces"){
        let rows=raw.as_array().filter(|v|!v.is_empty()&&v.len()<=8193)
            .ok_or("E_CLOCK: bounded original signed Newton force schedule")?;
        b.reserve(super::super::bytes(rows.len(),std::mem::size_of::<&Value>())?)?;
        local_forces.try_reserve_exact(rows.len())?;
        let mut previous_end=None;
        for row in rows{
            b.charge(32,c)?;
            if row.as_object().is_none_or(|v|v.len()!=3)||!row["forces"].is_array(){
                return Err("E_BINDING: exact signed Newton force row fields".into());
            }
            let [a,z]=[rational(&row["startClock"])?,rational(&row["endClock"])?];
            if exact_order(&a,&z)!=Ordering::Less||
                previous_end.is_some_and(|end|exact_order(&end,&a)==Ordering::Greater){
                return Err("E_CLOCK: original signed Newton force windows must advance without overlap".into());
            }
            previous_end=Some(z);
            if exact_order(&a,&last)==Ordering::Less&&exact_order(&z,&first)==Ordering::Greater{
                if exact_order(&a,&first)==Ordering::Less||exact_order(&z,&last)==Ordering::Greater{
                    return Err("E_CLOCK: actual outer Motion key cuts through an indivisible signed Newton force window".into());
                }
                local_forces.push(row);
            }
        }
    }
    let mut local_impacts=Vec::new();
    if let Some(raw)=super::super::optional(grant,"phaseImpacts"){
        if policy["allowSignedFixedNormalContactTransitions"]!=true{
            return Err("E_SCOPE: scheduled child impulses need separately authorized inelastic finite seating".into());
        }
        let rows=raw.as_array().filter(|v|!v.is_empty()&&v.len()<=8193)
            .ok_or("E_CLOCK: bounded original signed child impulse roster")?;
        b.reserve(super::super::bytes(rows.len(),std::mem::size_of::<(Rational,&Value)>())?)?;
        local_impacts.try_reserve_exact(rows.len())?;
        let mut previous=None;
        for row in rows{
            b.charge(24,c)?;
            if row.as_object().is_none_or(|fields|fields.len()!=2)||!row["law"].is_object(){
                return Err("E_BINDING: authored child impulse requires exactly its signed source key and law".into());
            }
            let at=rational(&row["startClock"])?;
            if previous.is_some_and(|old|exact_order(&old,&at)!=Ordering::Less){
                return Err("E_CLOCK: original scheduled impacts require exactly one law per increasing clock".into());
            }
            previous=Some(at);
            if exact_order(&first,&at)!=Ordering::Greater&&exact_order(&at,&last)==Ordering::Less{
                local_impacts.push((at,&row["law"]));
            }
        }
    }
    if keys.len()==2&&local_forces.is_empty()&&local_impacts.is_empty(){return Ok(None);}
    if keys.len()-1>maximum{return Err("E_BUDGET: signed finite contact subdivision exceeds its segment grant".into());}
    if inputs["signedBallisticFlight"]==true{
        return Err("E_SCOPE: finite subdivision cannot reuse an independently admitted ballistic step".into());
    }
    if super::super::optional(inputs,"discoverContactImpact").is_some(){
        return Err("E_SCOPE: finite subdivision cannot reuse an independently discovered impact path".into());
    }
    let seating_at_first_child=super::super::optional(inputs,"initialContactImpact").is_some();
    if seating_at_first_child{
        if policy["allowSignedFixedNormalContactTransitions"]!=true||
            !super::super::optional(inputs,"contactImpactBoundary").is_none_or(|key|key==&clock["start"]){
            return Err("E_SCOPE: a subdivided initial impact must be authorized at the exact first seated phase".into());
        }
    }else if super::super::optional(inputs,"contactImpactBoundary").is_some(){
        return Err("E_SCOPE: a detached impact boundary does not authorize a duplicated impulse".into());
    }
    // Validate every exact numerical child key before doing this operation's
    // first physical projection. Approximate/indistinct child clocks fail.
    let mut clocks=Vec::new();
    b.reserve(super::super::bytes(keys.len(),128)?)?;
    clocks.try_reserve_exact(keys.len()-1)?;
    for pair in keys.windows(2){clocks.push(native_clock(pair[0],pair[1],b,c)?);}
    let constraints=inputs["constraints"].as_array().ok_or("E_TYPE: finite subdivision actual constraint roster")?.len();
    let phase_forces=if !local_forces.is_empty(){
        if ["forceExpressions","potentialExpression","viscousMetric"].into_iter().any(|key|super::super::optional(inputs,key).is_some()){
            return Err("E_SCOPE: signed child Newton forces cannot shadow an already owned continuous force or viscous law".into());
        }
        let count=inputs["state"]["coordinates"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_TYPE: actual signed finite phase coordinate roster")?.len();
        if local_forces.len()!=clocks.len(){
            return Err("E_CLOCK: in-scope signed Newton forces must identify every exact child of the current outer Motion phase".into());
        }
        let mut forces=Vec::new();
        b.reserve(super::super::bytes(local_forces.len(),std::mem::size_of::<Vec<f64>>())?)?;
        forces.try_reserve_exact(local_forces.len())?;
        for (row,keys) in local_forces.into_iter().zip(keys.windows(2)){
            b.charge(32,c)?;
            if rational(&row["startClock"])?!=keys[0]||rational(&row["endClock"])?!=keys[1]{
                return Err("E_CLOCK: signed Newton force row belongs to a different physical phase".into());
            }
            forces.push(super::super::vector(&row["forces"],count,b)?);
        }
        Some(forces)
    }else{None};
    let mut phase_impacts=BTreeMap::new();
    b.reserve(super::super::bytes(local_impacts.len(),384)?)?;
    for (key,law) in local_impacts{
        b.charge(32,c)?;
        let index=keys[..clocks.len()].binary_search_by(|candidate|exact_order(candidate,&key))
            .map_err(|_|"E_CLOCK: impulse must begin one actual signed finite child")?;
        if index==0&&seating_at_first_child||phase_impacts.contains_key(&index){
            return Err("E_BINDING: one authorized instantaneous law at each original signed finite boundary".into());
        }
        let requests=match law["schema"].as_str(){
            Some("asterion.native-initial-coulomb-contact-impact/1")=>std::slice::from_ref(law),
            Some("asterion.native-initial-coulomb-impact-manifold/1")=>law["contacts"].as_array().filter(|v|v.len()>=2&&v.len()<=4096)
                .map(Vec::as_slice).ok_or("E_SCOPE: bounded actually enrolled simultaneous child contacts")?,
            _=>return Err("E_SCOPE: unknown signed finite child impact law".into()),
        };
        let mut names=super::BTreeSet::new();
        b.reserve(super::super::bytes(requests.len(),128)?)?;
        for requested in requests{
            b.charge(16,c)?;
            let name=requested["constraint"].as_str().filter(|v|!v.is_empty())
                .ok_or("E_BINDING: child impact needs its actual signed finite relation identity")?;
            if !names.insert(name)||super::super::real(&requested["restitution"])?!=0.{
                return Err("E_SCOPE: unique inelastic finite seating relation per signed child".into());
            }
            let mut found=false;
            for original in rows{
                b.charge(12,c)?;
                if original["constraint"]==name&&rational(&original["startClock"])?==key{found=true;}
            }
            if !found{return Err("E_CLOCK: child impact cannot move a signed seat to another original clock".into());}
        }
        phase_impacts.insert(index,super::super::copy(law,b,c)?);
    }
    Ok(Some(Plan{first,last,keys,clocks,constraints,seating_at_first_child,phase_forces,phase_impacts}))
}
fn child_input(inputs:&Value,plan:&Plan,index:usize,previous:Option<&Value>,frontier:Option<&Value>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let (time,dt,source_clock)=plan.clocks.get(index).ok_or("E_SCOPE: actual finite child clock")?;
    let fields=inputs.as_object().ok_or("E_TYPE: actual finite subdivision source fields")?;
    b.reserve(super::super::bytes(fields.len(),192)?)?;
    let mut child=serde_json::Map::new();
    for (name,value) in fields{
        if name=="frontier"||name=="state"||name=="time"||name=="dt"||name=="clock"||
            index!=0&&matches!(name.as_str(),"initialContactImpact"|"contactImpactBoundary")||
            name=="forces"&&plan.phase_forces.is_some(){continue;}
        b.reserve(u64::try_from(name.len())?)?;child.insert(name.clone(),super::super::copy(value,b,c)?);
    }
    let mut state=super::super::copy(previous.map_or(&inputs["state"],|v|&v["state"]),b,c)?;
    if !state.is_object(){return Err("E_TYPE: complete actual finite subdivision phase state".into());}
    // XPBD multipliers are scaled by the containing time-step. Do not copy
    // old warm impulses to a new duration or a different finite seat.
    b.reserve(super::super::bytes(plan.constraints,256)?.checked_add(1024).ok_or("E_LIMIT: subdivision phase state")?)?;
    state["multipliers"]=json!(vec![0.;plan.constraints]);
    state["frictionMultipliers"]=json!(vec![[0.;2];plan.constraints]);
    if let Some(forces)=&plan.phase_forces{
        let actual=forces.get(index).ok_or("E_INVARIANT: actual source-owned child force roster")?;
        b.reserve(super::super::bytes(actual.len(),128)?.checked_add(1024).ok_or("E_LIMIT: signed child force binding")?)?;
        child.insert("forces".into(),json!(actual));
    }
    if let Some(impact)=plan.phase_impacts.get(&index){
        child.insert("initialContactImpact".into(),super::super::copy(impact,b,c)?);
        child.insert("contactImpactBoundary".into(),super::super::copy(&source_clock["start"],b,c)?);
    }
    child.insert("state".into(),state);
    child.insert("time".into(),json!(time));child.insert("dt".into(),json!(dt));
    child.insert("clock".into(),super::super::copy(source_clock,b,c)?);
    if let Some(frontier)=frontier{child.insert("frontier".into(),super::super::copy(frontier,b,c)?);}
    Ok(Value::Object(child))
}
fn require_complete(frame:&Value)->Result<()>{
    if frame["converged"]!=true||frame["continuousVerification"]["state"]!="proved"
        ||frame["forceVerification"]["finiteContactProjection"]["state"]!="proved"
        ||!frame["segmentFrames"].is_null(){
        let proof=&frame["continuousVerification"];
        let clock=&frame["integration"]["sourceClock"];
        let finite=&frame["forceVerification"]["finiteContactProjection"];
        let focal=&frame["integration"]["originalSweptFocalSelection"];
        let manifold=&proof["continuousManifoldForceBalance"];
        return Err(format!("E_EVIDENCE: an actual independently checked finite contact child did not converge; no stitched path published (clock {clock}, continuous {:.64}, geometry {:.64}, projection {:.64}, focal {:.64}, manifold {:.96}{})",
            proof["state"].as_str().unwrap_or("missing"),proof["geometry"]["state"].as_str().unwrap_or("missing"),
            finite["state"].as_str().unwrap_or("missing"),focal["state"].as_str().unwrap_or("not enrolled"),
            manifold["reason"].as_str().unwrap_or("no rejection reason"),
            super::super::continuous::failure_location(proof)).into());
    }
    Ok(())
}
fn actual_automatic_feature_handoffs(frames:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut result=Vec::new();
    for cells in frames.windows(2){
        b.charge(16,c)?;
        let (left,right)=(&cells[0],&cells[1]);
        let key=&left["integration"]["sourceClock"]["end"];
        if key!=&right["integration"]["sourceClock"]["start"]{
            return Err("E_INVARIANT: sequential finite contact cells lost their exact adjacent source clock".into());
        }
        let link=|seat:&Value,flight:&Value,starts:bool,b:&mut Budget,c:&AtomicBool,result:&mut Vec<Value>|->Result<()>{
            let selected=seat["integration"]["originalSweptFocalSelection"]["selectedFiniteRelations"].as_array().map(Vec::as_slice).unwrap_or(&[]);
            for endpoint in flight["integration"]["signedFixedNormalSeatTransition"]["detachedFiniteBoundaries"].as_array().into_iter().flatten(){
                b.charge(16,c)?;
                if endpoint["independentlyAcquiredOriginalFocal"]!=true||endpoint["atInitialBoundary"]!=starts{continue;}
                let name=&endpoint["constraint"];
                let candidate=selected.iter().find(|candidate|&candidate["constraint"]==name)
                    .ok_or("E_EVIDENCE: acquired detached endpoint is not connected to its adjacent signed active finite seat")?;
                if candidate["chosenOriginalCorner"]!=endpoint["vertexCorner"]||
                    candidate["independentlyVerifiedResolvedSweep"]["completeContinuousCoverage"]!=true{
                    return Err("E_BINDING: adjacent active and detached original sweeps disagree on the actual boundary corner".into());
                }
                let impact=&seat["integration"]["initialContactImpact"];
                let named_impulse=!starts&&impact["state"]=="independently-observed-native-initial-normal-impulse"&&
                    (&impact["signedConstraint"]==name||impact["coupledContacts"].as_array().is_some_and(|contacts|
                        contacts.iter().any(|row|&row["signedConstraint"]==name)));
                b.reserve(2048)?;
                result.push(json!({"sourceClock":key,"constraint":name,"resolvedOriginalCorner":endpoint["vertexCorner"],
                    "handoff":if starts{"active-seat-to-certified-open-flight"}else{"certified-open-flight-to-active-seat"},
                    "activeAndDetachedProofsIndependentlyBound":true,"actualNamedMomentumImpulseAtHandoff":named_impulse}));
            }
            Ok(())
        };
        link(left,right,true,b,c,&mut result)?;
        link(right,left,false,b,c,&mut result)?;
    }
    Ok(result)
}

fn finish(plan:&Plan,frames:Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if frames.len()!=plan.clocks.len(){return Err("E_INVARIANT: complete exact finite subdivision before publication".into());}
    let mut independently_observed_impacts=Vec::new();
    b.reserve(super::super::bytes(plan.phase_impacts.len(),std::mem::size_of::<usize>())?)?;
    independently_observed_impacts.try_reserve_exact(plan.phase_impacts.len())?;
    for (index,frame) in frames.iter().enumerate(){
        b.charge(12,c)?;
        let scheduled=plan.phase_impacts.contains_key(&index);
        let authorized_outer=index==0&&plan.seating_at_first_child;
        let actual=&frame["integration"]["initialContactImpact"];
        if scheduled||authorized_outer{
            if actual["state"]!="independently-observed-native-initial-normal-impulse"||actual["exactOriginalFiniteSheetContact"]!=true||
                actual["solverMultipliersUsed"]!=false||actual["originalClock"]!=plan.clocks[index].2["start"]{
                return Err("E_BINDING: the actual independently observed original finite momentum jump is absent from its authorized child".into());
            }
            if scheduled{independently_observed_impacts.push(index);}
        }else if !actual.is_null(){
            return Err("E_BINDING: an unassigned child cannot introduce an instantaneous contact impulse".into());
        }
    }
    let handoffs=actual_automatic_feature_handoffs(&frames,b,c)?;
    let mut terminal=super::super::copy(frames.last().ok_or("E_INVARIANT: nonempty exact finite subdivision")?,b,c)?;
    b.reserve(super::super::bytes(plan.keys.len(),1024)?.checked_add(4096).ok_or("E_LIMIT: actual finite subdivision receipt")?)?;
    terminal["integration"]["finiteContactSubdivision"]=json!({"state":"proved","sourceClock":{
        "start":plan.first,"end":plan.last,"units":"s"},"exactKeys":plan.keys,"segmentCount":frames.len(),
        "terminalFieldsScope":"last independently verified child; complete path and per-child impulses are in segmentFrames",
        "warmMultipliersResetPerChild":true,"seatingImpulseScopedToFirstChild":plan.seating_at_first_child,
        "independentlyReboundOriginalFiniteFeatureHandoffs":handoffs,
        "usesSignedOriginalChildNewtonForces":plan.phase_forces.is_some(),
        "independentlyVerifiedScheduledImpulseChildIndices":independently_observed_impacts,
        "coverageComplete":true});
    terminal["segmentFrames"]=Value::Array(frames);
    Ok(terminal)
}
/// Ordinary constrained-step: retained path is atomic at the outer boundary.
pub(super) fn split(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(plan)=plan(program,inputs,b,c)?else{return Ok(None);};
    if super::super::optional(inputs,"frontier").is_some(){
        return Err("E_SCOPE: atomic finite subdivision does not resume a staged frontier".into());
    }
    let mut frames=Vec::new();
    b.reserve(super::super::bytes(plan.clocks.len(),64)?)?;
    frames.try_reserve_exact(plan.clocks.len())?;
    for index in 0..plan.clocks.len(){
        let frame=b.with_live_scope(|b|{
            let child=child_input(inputs,&plan,index,frames.last(),None,b,c)?;
            let frame=super::step(program,&child,b,c)?;
            require_complete(&frame)?;
            Ok(frame)
        })?;
        let amount=super::super::held(&frame,b,c)?;b.reserve(amount)?;
        frames.push(frame);
    }
    Ok(Some(finish(&plan,frames,b,c)?))
}

const FRONTIER:&str="asterion.native-finite-contact-subdivision-frontier/1";
fn actual_vector_eq(first:&Value,second:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(a)=first.as_array().filter(|v|v.len()==n)else{return Ok(false);};
    let Some(z)=second.as_array().filter(|v|v.len()==n)else{return Ok(false);};
    for (x,y) in a.iter().zip(z){
        b.charge(16,c)?;
        if super::super::real(x)?.to_bits()!=super::super::real(y)?.to_bits(){return Ok(false);}
    }
    Ok(true)
}
fn bind_restored(program:&Value,inputs:&Value,plan:&Plan,index:usize,previous:Option<&Value>,frame:&Value,
    reobserve:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    require_complete(frame)?;
    let (time,dt,clock)=&plan.clocks[index];
    let start=previous.map_or(&inputs["state"],|item|&item["state"]);
    let end=&frame["state"];let result=&frame["continuousVerification"];
    let path=&result["path"];let integration=&frame["integration"];
    let boundary_impulse=index==0&&plan.seating_at_first_child||plan.phase_impacts.contains_key(&index);
    let receipt=&integration["initialContactImpact"];
    let start_phase_velocity=if boundary_impulse{&receipt["actualPostImpactVelocity"]}else{&start["velocity"]};
    let n=inputs["state"]["coordinates"].as_array().ok_or("E_TYPE: actual finite resume phase")?.len();
    b.charge(128,c)?;
    if integration["sourceClock"]!=*clock||path["sourceClock"]!=*clock||
        super::super::real(&integration["startTime"])?!=*time||super::super::real(&integration["dt"])?!=*dt||
        super::super::real(&integration["endTime"])?!=*time+*dt||
        path["parameter"]!=json!([0.,1.])||result["coverageComplete"]!=true||
        receipt.is_null()==boundary_impulse||!integration["terminalContactImpact"].is_null()||
        boundary_impulse&&!actual_vector_eq(&receipt["originalVelocity"],&start["velocity"],n,b,c)?||
        frame["forceVerification"]["state"]!="converged"||frame["coordinateUnits"]!=inputs["coordinateUnits"]||
        !actual_vector_eq(&start["coordinates"],&path["startCoordinates"],n,b,c)?||
        !actual_vector_eq(start_phase_velocity,&path["startVelocity"],n,b,c)?||
        !actual_vector_eq(&end["coordinates"],&path["endCoordinates"],n,b,c)?||
        !actual_vector_eq(&end["velocity"],&path["endVelocity"],n,b,c)?{
        return Err("E_BINDING: restored finite contact child does not match the exact clock and adjacent phases".into());
    }
    if reobserve{
        b.with_live_scope(|b|{
            let original_child=child_input(inputs,plan,index,previous,None,b,c)?;
            let selected=super::focal_selection::prepare(program,&original_child,b,c)?;
            let child=selected.as_ref().map_or(&original_child,|v|&v.input);
            let previous=super::super::vector(&start["coordinates"],n,b)?;
            let original=super::super::vector(&start["velocity"],n,b)?;
            let previous_velocity=if boundary_impulse{
                let actual=roster(program,child,b,c)?.ok_or("E_BINDING: restored signed seated phase clock roster")?;
                if !super::super::cartesian_face_slide::admits_seating_impulse(program,child,&actual,b,c)?{
                    return Err("E_BINDING: restored impulse is not authorized at this exact seated start".into());
                }
                let (post,independent)=super::super::initial_impact::apply(child,program,&previous,&original,b,c)?
                    .ok_or("E_BINDING: restored seated child lacks its signed original impact")?;
                if independent!=*receipt{
                    return Err("E_BINDING: restored seated child does not reproduce the original instantaneous momentum law".into());
                }
                post
            }else{original};
            let current=super::super::vector(&end["coordinates"],n,b)?;
            let velocity=super::super::vector(&end["velocity"],n,b)?;
            // Do not trust a serialized producer success flag: reproduce the
            // real directed path, finite geometry, Coulomb loads and actual
            // spatial observations independently of retained XPBD diagnostics.
            let observed=super::super::continuous::verify(program,child,&previous,&previous_velocity,&current,&velocity,b,c)?;
            // The directed mixed-load observer has its own integration
            // envelope outside continuousVerification. Reproduce that
            // certificate from this exact restored path and original force
            // authority rather than trusting a serialized proof or rerunning
            // the numerical producer.
            let (mixed_metric,mixed_load)=if let Some(metric)=super::super::viscous::Viscous::read(child,program,n,b,c)?{
                let path=super::super::continuous::Path{previous:&previous,previous_velocity:&previous_velocity,
                    current:&current,current_velocity:&velocity,dt:*dt,
                    cubic:child["trajectory"]["interpolation"]=="cubic-hermite"};
                let proof=metric.observe_continuous(child,program,&path,&observed["geometry"],b,c)?;
                (metric.receipt(),proof)
            }else{(Value::Null,Value::Null)};
            let mixed_work=super::super::held(&mixed_metric,b,c)?.checked_add(super::super::held(&mixed_load,b,c)?)
                .ok_or("E_LIMIT: restored independent mixed load evidence size")?;
            b.charge(mixed_work,c)?;
            if integration["viscousMetric"]!=mixed_metric||integration["independentViscousContinuousBalance"]!=mixed_load||
                !mixed_load.is_null()&&mixed_load["wholeIntervalCovered"]!=true{
                return Err("E_BINDING: restored finite mixed contact loads do not reobserve from their original trajectory and geometry".into());
            }
            let endpoints=super::super::cartesian_face_slide::detached_endpoints(program,child,&observed["geometry"],b,c)?
                .ok_or("E_BINDING: restored signed approach/release did not reach its original physical endpoint")?;
            // Absence is evidence too. In a retained active child with no
            // authorized boundary jump, a producer envelope may not claim
            // a detached feature that the original collision did not see.
            // A real seating-only child still retains an empty endpoint list.
            let transition=&integration["signedFixedNormalSeatTransition"];
            let detached=!endpoints.is_empty();
            if detached||boundary_impulse{
                let endpoint_work=super::super::held(transition,b,c)?;
                b.charge(endpoint_work,c)?;
                if transition["detachedFiniteBoundaries"]!=Value::Array(endpoints)||
                    transition["independentlyBound"]!=true||
                    transition["detachedRowsApplyNoLoad"]!=detached||
                    transition["oneSeatingImpulseAtAuthorizedStart"]!=boundary_impulse{
                    return Err("E_BINDING: restored finite approach/release evidence differs from original collision observation".into());
                }
            }else if !transition.is_null(){
                return Err("E_BINDING: restored finite child claims an absent original approach, release or seating boundary".into());
            }
            let observations=super::super::observation::step(program,child,&previous,&previous_velocity,&current,&velocity,b,c)?;
            if let Some(selected)=selected.as_ref(){
                let expected=selected.actual(program,frame,b,c)?;
                if expected["state"]!="proved"||integration["originalSweptFocalSelection"]!=expected{
                    return Err("E_BINDING: restored finite contact candidate does not reobserve on the independently bound original resolved sweep".into());
                }
            }else if !integration["originalSweptFocalSelection"].is_null(){
                return Err("E_BINDING: restored finite contact claims an unauthorized automatic focal choice".into());
            }
            let observed_work=super::super::held(&observed,b,c)?;
            b.charge(observed_work,c)?;
            if observed!=*result||observations!=integration["observations"]{
                return Err("E_BINDING: restored finite contact geometry, loads or observations do not reobserve".into());
            }
            Ok(())
        })?;
    }
    Ok(())
}
fn yield_frontier(digest:&str,frames:Vec<Value>,substep:Value,b:&mut Budget)->Result<Value>{
    b.reserve(8192)?;
    let mut result=json!({"state":"yielded","frontier":{"schema":FRONTIER,"originalEquationDigest":digest,
        "nextSegment":frames.len(),"frames":null,"childFrontier":null},"solution":null});
    result["frontier"]["frames"]=Value::Array(frames);
    result["frontier"]["childFrontier"]=substep;
    Ok(result)
}

/// Existing authenticated spatial continuation can retain this discriminator.
/// Preceding cells are never generated again; before final publication their
/// independent proofs are re-observed from exact adjacent retained states.
pub(super) fn split_stage(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(plan)=plan(program,inputs,b,c)?else{
        if inputs["frontier"]["schema"]==FRONTIER{
            return Err("E_BINDING: retained finite subdivision no longer has its original exact clock partition".into());
        }
        return Ok(None);
    };
    let digest=super::journal_digest(program,inputs,b,c)?;
    let saved=&inputs["frontier"];
    let mut previous_rows=&[][..];let mut substep=None;
    if !saved.is_null(){
        if saved["schema"]!=FRONTIER||saved["originalEquationDigest"]!=digest||
            saved.as_object().is_none_or(|v|v.len()!=5){
            return Err("E_BINDING: finite subdivision frontier belongs to another original step or policy".into());
        }
        previous_rows=saved["frames"].as_array().filter(|rows|rows.len()<plan.clocks.len()).map(Vec::as_slice)
            .ok_or("E_SHAPE: ordered finite subdivision prefix precedes completion")?;
        if super::super::size(&saved["nextSegment"])?!=previous_rows.len(){
            return Err("E_BINDING: finite subdivision cursor is not its retained complete prefix".into());
        }
        substep=super::super::optional(saved,"childFrontier");
        if substep.is_some_and(|v|v["schema"]!="asterion.native-force-solve-frontier/1")||
            previous_rows.is_empty()&&substep.is_none(){
            return Err("E_SCOPE: one valid in-progress XPBD child or a completed finite prefix is required".into());
        }
    }
    let index=previous_rows.len();
    let mut frames=Vec::new();
    b.reserve(super::super::bytes(index.checked_add(1).ok_or("E_LIMIT: restored finite segment count")?,64)?)?;
    frames.try_reserve_exact(index+1)?;
    for (i,frame) in previous_rows.iter().enumerate(){
        bind_restored(program,inputs,&plan,i,frames.last(),frame,false,b,c)?;
        frames.push(super::super::copy(frame,b,c)?);
    }
    let native=b.with_live_scope(|b|{
        let child=child_input(inputs,&plan,index,frames.last(),substep,b,c)?;
        super::stage(program,&child,b,c)
    })?;
    let amount=super::super::held(&native,b,c)?;b.reserve(amount)?;
    let mut native=native;
    if native["state"]=="yielded"{
        return yield_frontier(&digest,frames,native["frontier"].take(),b).map(Some);
    }
    if native["state"]!="completed"||!native["frontier"].is_null(){
        return Err("E_INVARIANT: actual XPBD substep did not expose a native stage boundary".into());
    }
    let frame=native["solution"].take();require_complete(&frame)?;
    if index+1<plan.clocks.len(){
        frames.push(frame);
        return yield_frontier(&digest,frames,Value::Null,b).map(Some);
    }
    // Final directed audit is charged against the same stage resource grant.
    // It does not rerun or guess any previous producer solve.
    for (i,frame) in frames.iter().enumerate(){
        let previous=if i==0{None}else{frames.get(i-1)};
        bind_restored(program,inputs,&plan,i,previous,frame,true,b,c)?;
    }
    frames.push(frame);
    let solution=finish(&plan,frames,b,c)?;
    b.reserve(1024)?;
    let mut result=json!({"state":"completed","frontier":null,"solution":null});
    result["solution"]=solution;
    Ok(Some(result))
}
