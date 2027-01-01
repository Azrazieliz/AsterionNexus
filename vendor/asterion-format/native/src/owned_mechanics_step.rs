//! Coupled same-state force integration and sparse XPBD projection. The
//! constitutive functions and their identities remain actual file-owned input.
use super::{bytes,expression,metric,real,size,vector,Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_mechanics_force_acceleration.rs"]mod acceleration;
#[path="owned_mechanics_timed_projection.rs"]mod timed_projection;
#[path="owned_mechanics_focal_selection.rs"]mod focal_selection;
#[path="owned_mechanics_joint_finite_projection.rs"]mod joint_finite_projection;

use super::deformable_surface::terminal_friction;
struct Constraint<'a>{source:&'a Value,id:&'a str,alpha:f64,scale:f64,unilateral:bool,projection_active:bool,finite_window:bool,
    material_normal_gap:Option<super::cartesian_face_slide::FixedNormalGap<'a>>,
    deforming_edge:Option<super::deforming_edge_transport::EdgeMaterial<'a>>,
    rotating_bearing:bool,
    finite_transition:Option<super::cartesian_face_slide::Transition>}
impl Constraint<'_>{
    fn actual_gap(&self,state:expression::State<'_>,velocity_scale:f64,gradient:bool,program:&Value,b:&mut Budget,c:&AtomicBool)
        ->Result<(f64,Vec<(usize,f64)>)>{
        if let Some(row)=&self.material_normal_gap{return row.evaluate(state,velocity_scale,gradient,program,b,c);}
        if gradient{expression::position_gradient(&self.source["expression"],state,velocity_scale,program,b,c)}
        else{Ok((expression::scalar(&self.source["expression"],state,program,b,c)?,Vec::new()))}
    }
}
#[derive(Clone,Copy)]struct Residual{value:f64,compliant:f64,scaled:f64,satisfied:bool,friction:Option<super::friction::Residual>}
struct Projection{coordinates:Vec<f64>,velocity:Vec<f64>,velocity_change:Vec<f64>,multipliers:Vec<f64>,friction:Vec<[f64;2]>,impulses:Vec<f64>,residuals:Vec<Residual>,trace:Vec<f64>,converged:bool,joint_normals:bool}
impl Projection{
    fn bytes(&self)->Result<u64>{let numeric=self.coordinates.capacity().checked_add(self.velocity.capacity()).and_then(|v|v.checked_add(self.velocity_change.capacity())).and_then(|v|v.checked_add(self.multipliers.capacity())).and_then(|v|v.checked_add(self.impulses.capacity())).and_then(|v|v.checked_add(self.trace.capacity())).ok_or("E_LIMIT: retained physical projection extent")?;
        bytes(numeric,8)?.checked_add(bytes(self.residuals.capacity(),std::mem::size_of::<Residual>())?).and_then(|v|v.checked_add(bytes(self.friction.capacity(),16).ok()?)).ok_or_else(||"E_LIMIT: retained mechanical projection".into())}
}
fn sparse_bytes(values:&Vec<(usize,f64)>)->Result<u64>{bytes(values.capacity(),std::mem::size_of::<(usize,f64)>())}
// A contradiction between independently clipped hard assignments is
// a binding conflict, not a residual to minimize or average away.
fn admit_prescribed_assignments(constraints:&[Constraint<'_>],inputs:&Value,program:&Value,end:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    use super::interval::{evaluate,rational_clock_key,Range,State};
    if constraints.len()<2{return Ok(());}
    let unavailable_state=|_:usize|Ok(Range::interval(f64::NAN,f64::NAN));
    let time=if inputs["clock"].is_null(){end.map(Range::exact)}
        else{Some(rational_clock_key(super::cycle::rational(&inputs["clock"]["end"])?))};
    let state=State{coordinate:&unavailable_state,velocity:&unavailable_state,time};
    let tolerance=Range::exact(real(&program["residualTolerance"])?);
    b.with_live_scope(|b|{
        let mut channels=BTreeMap::<usize,Vec<(&Constraint<'_>,&Value)>>::new();
        for row in constraints{
            b.charge(12,c)?;
            let scope=&row.source["source"];
            if row.unilateral||row.alpha!=0.||scope["pin"]["namespace"].as_str().is_none()
                ||scope["pin"]["revision"].as_str().is_none()||scope["driver"].as_str().is_none(){
                continue;
            }
            let expression=&row.source["expression"];
            if expression["op"]!="sub"{continue;}
            let Some(operands)=expression["args"].as_array().filter(|v|v.len()==2)else{continue;};
            if operands[0]["op"]!="coordinate"{continue;}
            let coordinate=size(&operands[0]["index"])?;
            b.reserve(192)?;
            channels.entry(coordinate).or_default().push((row,&operands[1]));
        }
        for (coordinate,group) in channels.into_iter().filter(|(_,rows)|rows.len()>1){
            let mut common=None::<(f64,&str,f64,&str)>;
            for (row,law) in group{
                let target=b.with_live_scope(|b|evaluate(law,&state,program,b,c))?;
                // A general state-dependent expression is not a prescribed
                // position. Defer it to the existing coupled solve/observer.
                if !target.defined{continue;}
                let base=tolerance.mul(Range::exact(row.scale));
                let band=target.add(Range::interval(-base.high,base.high));
                if !base.defined||base.low<0.||!band.defined{
                    return Err("E_NUMERIC: actual prescribed assignment tolerance domain".into());
                }
                if let Some((low,low_id,high,high_id))=&mut common{
                    if band.low>*low{*low=band.low;*low_id=row.id;}
                    if band.high<*high{*high=band.high;*high_id=row.id;}
                    if *low>*high{
                        return Err(format!("E_CONFLICT: clipped hard assignments {low_id} and {high_id} cannot share native coordinate {coordinate}").into());
                    }
                }else{common=Some((band.low,row.id,band.high,row.id));}
            }
        }
        Ok(())
    })
}
enum ProjectionOutcome{Complete(Projection),Yielded(Value)}
struct ProjectionJournal<'a>{remaining:&'a mut usize,received:&'a Value}
fn restore_numeric(source:&Value,target:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let values=source.as_array().filter(|v|v.len()==target.len()).ok_or("E_SHAPE: actual journaled XPBD projection extent")?;
    for (out,value) in target.iter_mut().zip(values){b.charge(16,c)?;*out=super::cycle::exact_float(value)?;}
    Ok(())
}
fn encode_bits(values:&[f64])->Vec<String>{values.iter().copied().map(checkpoint_bits).collect()}
fn project(inputs:&Value,program:&Value,constraints:&[Constraint<'_>],previous:&[f64],predicted:&[f64],ballistic:Option<&[f64]>,metric:&metric::Metric,
    start:expression::State<'_>,time:Option<f64>,dt:f64,mut journal:Option<ProjectionJournal<'_>>,b:&mut Budget,c:&AtomicBool)->Result<ProjectionOutcome>{
    let n=previous.len();let iterations=size(&program["maximumIterations"])?;let tolerance=real(&program["residualTolerance"])?;
    if iterations==0||tolerance<=0.{return Err("E_TYPE: actual constraint convergence policy".into());}
    b.reserve(bytes(n,32)?.checked_add(bytes(constraints.len(),24+std::mem::size_of::<Residual>())?).and_then(|v|v.checked_add(bytes(iterations,8).ok()?)).ok_or("E_LIMIT: physical projection admission")?)?;
    let mut coordinates=if let Some(exact)=ballistic{exact.to_vec()}else{previous.iter().zip(predicted).map(|(q,v)|q+dt*v).collect::<Vec<_>>()};
    let mut velocity=predicted.to_vec();let mut multipliers=vec![0.;constraints.len()];let mut friction=vec![[0.;2];constraints.len()];let mut impulses=vec![0.;n];
    let mut residuals=Vec::new();residuals.try_reserve_exact(constraints.len())?;let mut trace=Vec::new();trace.try_reserve_exact(iterations)?;
    if coordinates.iter().any(|q|!q.is_finite()){return Err("E_NUMERIC: actual unconstrained coordinate prediction".into());}
    let update=|coordinates:&mut[f64],velocity:&mut[f64],impulses:&mut[f64],gradient:&[(usize,f64)],direction:&[(usize,f64)],delta:f64,b:&mut Budget|->Result<()>{
        for(index,value)in direction{b.charge(4,c)?;coordinates[*index]+=value*delta;
            velocity[*index]=if let Some(exact)=ballistic{predicted[*index]+(coordinates[*index]-exact[*index])/dt}
                else{(coordinates[*index]-previous[*index])/dt};
            if !coordinates[*index].is_finite()||!velocity[*index].is_finite(){return Err("E_NUMERIC: actual constrained state update".into());}}
        for(index,value)in gradient{b.charge(2,c)?;impulses[*index]+=value*delta/dt;if !impulses[*index].is_finite(){return Err("E_NUMERIC: actual constraint impulse accumulation".into());}}Ok(())
    };
    let saved=journal.as_ref().map(|value|value.received).filter(|v|!v.is_null());
    if let Some(saved)=saved{
        if saved["schema"]!="asterion.native-xpbd-sweep-frontier/1"{return Err("E_TYPE: actual ordered XPBD projection journal".into());}
        restore_numeric(&saved["coordinatesBits"],&mut coordinates,b,c)?;
        restore_numeric(&saved["velocitiesBits"],&mut velocity,b,c)?;
        restore_numeric(&saved["normalMultipliersBits"],&mut multipliers,b,c)?;
        restore_numeric(&saved["impulsesBits"],&mut impulses,b,c)?;
        let tangent=saved["tangentMultipliersBits"].as_array().filter(|v|v.len()==constraints.len())
            .ok_or("E_SHAPE: actual journaled XPBD tangent extent")?;
        for (pair,row) in friction.iter_mut().zip(tangent){restore_numeric(row,pair,b,c)?;}
        let sweeps=saved["sweepResidualBits"].as_array().filter(|v|!v.is_empty()&&v.len()<iterations)
            .ok_or("E_SCOPE: actual XPBD sweep journal precedes completion")?;
        for value in sweeps{
            b.charge(16,c)?;let value=super::cycle::exact_float(value)?;
            if value<=tolerance{return Err("E_SCOPE: a completed XPBD projection cannot masquerade as suspended".into());}
            trace.push(value);
        }
        for (i,constraint) in constraints.iter().enumerate(){
            b.charge(4,c)?;
            if !constraint.projection_active&&(multipliers[i]!=0.||friction[i]!=[0.;2]){
                return Err("E_BINDING: inactive finite contact cannot carry a resumed projection multiplier".into());
            }
            if constraint.unilateral&&multipliers[i]<0.{
                return Err("E_BINDING: negative unilateral multiplier in actual XPBD resume state".into());
            }
            if super::optional(constraint.source,"friction").is_none()&&friction[i]!=[0.;2]{
                return Err("E_BINDING: XPBD resume supplied an unowned friction multiplier".into());
            }
        }
    }else if program["warmStart"]==true{
        let source=inputs["state"]["multipliers"].as_array().filter(|v|v.len()==constraints.len()).ok_or("E_TYPE: complete actual multiplier warm start")?;
        for(index,constraint)in constraints.iter().enumerate(){b.charge(1,c)?;let value=real(&source[index])?;
            if !constraint.projection_active{continue;}
            if constraint.unilateral&&value<0.{return Err("E_TYPE: negative actual unilateral warm multiplier".into());}multipliers[index]=value;
            if value!=0.{let(_,gradient)=constraint.actual_gap(expression::State{coordinates:&coordinates,velocity:&velocity,time},1./dt,true,program,b,c)?;
                let(_,direction)=metric.direction(&gradient,b,c)?;update(&mut coordinates,&mut velocity,&mut impulses,&gradient,&direction,value,b)?;
                let held=sparse_bytes(&gradient)?.checked_add(sparse_bytes(&direction)?).ok_or("E_LIMIT: warm projection scratch")?;drop(gradient);drop(direction);b.release(held);}
        }
        if constraints.iter().any(|constraint|constraint.projection_active&&super::optional(constraint.source,"friction").is_some()){
            let source=inputs["state"]["frictionMultipliers"].as_array().filter(|v|v.len()==constraints.len()).ok_or("E_TYPE: complete actual tangential multiplier warm start")?;
            for(index,constraint)in constraints.iter().enumerate(){
                if !constraint.projection_active{continue;}
                let Some(law)=super::optional(constraint.source,"friction")else{continue;};let row=source[index].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual tangent warm-start pair")?;
                friction[index]=[real(&row[0])?,real(&row[1])?];let expressions=law["expressions"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual tangent equations")?;
                for axis in 0..2{let(_,gradient)=expression::position_gradient(&expressions[axis],expression::State{coordinates:&coordinates,velocity:&velocity,time},1./dt,program,b,c)?;
                    let(_,direction)=metric.direction(&gradient,b,c)?;update(&mut coordinates,&mut velocity,&mut impulses,&gradient,&direction,friction[index][axis],b)?;
                    let held=sparse_bytes(&gradient)?.checked_add(sparse_bytes(&direction)?).ok_or("E_LIMIT: actual friction warm scratch")?;drop(gradient);drop(direction);b.release(held);}
            }
        }
    }
    let joint=joint_finite_projection::Plan::read(program,constraints,n,b,c)?;
    let mut joint_normals=false;
    let mut converged=false;
    let from=trace.len();
    let until=journal.as_ref().map_or(iterations,|stage|from.saturating_add(*stage.remaining).min(iterations));
    for _ in from..until{
        b.charge(1,c)?;
        if let Some(stage)=journal.as_mut(){*stage.remaining-=1;}
        joint_normals=if let Some(plan)=&joint{
            plan.project(constraints,&mut coordinates,&mut velocity,&mut multipliers,&mut impulses,
                previous,predicted,ballistic,time,dt,metric,program,tolerance,b,c)?
        }else{false};
        for(index,constraint)in constraints.iter().enumerate(){
            if !constraint.projection_active||joint_normals&&joint.as_ref().is_some_and(|plan|plan.includes(index)){b.charge(1,c)?;continue;}
            let(value,gradient)=constraint.actual_gap(expression::State{coordinates:&coordinates,velocity:&velocity,time},1./dt,true,program,b,c)?;
            let(weight,direction)=metric.direction(&gradient,b,c)?;let denominator=weight+constraint.alpha;let desired=-value-constraint.alpha*multipliers[index];
            if !denominator.is_finite()||!desired.is_finite(){return Err("E_NUMERIC: actual compliant projection denominator or residual".into());}
            // A finite immovable violated equation is a real unclosed
            // candidate. Preserve its residual for the owned correction
            // mechanism; do not erase it by aborting numerical search.
            if denominator>0.{let proposed=multipliers[index]+desired/denominator;let next=if constraint.unilateral{proposed.max(0.)}else{proposed};let delta=next-multipliers[index];
                if !next.is_finite()||!delta.is_finite(){return Err("E_NUMERIC: actual constraint multiplier update".into());}multipliers[index]=next;update(&mut coordinates,&mut velocity,&mut impulses,&gradient,&direction,delta,b)?;}
            let held=sparse_bytes(&gradient)?.checked_add(sparse_bytes(&direction)?).ok_or("E_LIMIT: local constraint scratch")?;drop(gradient);drop(direction);b.release(held);
        }
        for(index,constraint)in constraints.iter().enumerate(){
            if !constraint.projection_active{b.charge(1,c)?;continue;}
            let Some(law)=super::optional(constraint.source,"friction")else{continue;};
            if super::edge_impact_binding::transient(constraint.source,program)||terminal_friction::uses(constraint.source)||
                constraint.rotating_bearing{
                if friction[index]!=[0.;2]{return Err("E_BINDING: position sweeps cannot retain an unowned or terminal-only tangent impulse".into());}
                continue;
            }
            let state=expression::State{coordinates:&coordinates,velocity:&velocity,time};
            let normal=metric::normal_friction_multiplier(constraint.source,multipliers[index],state,dt,program,b,c)?;
            let actual=super::friction::project(law,constraint.source,normal,friction[index],state,start,constraint.deforming_edge,metric,dt,program,b,c)?;
            for axis in 0..2{update(&mut coordinates,&mut velocity,&mut impulses,&actual.gradients[axis],&actual.directions[axis],actual.delta[axis],b)?;}friction[index]=actual.multipliers;
            let held=actual.bytes()?;drop(actual);b.release(held);
        }
        residuals.clear();let mut maximum=0f64;
        for(index,constraint)in constraints.iter().enumerate(){
            if !constraint.projection_active{
                b.charge(1,c)?;residuals.push(Residual{value:0.,compliant:0.,scaled:0.,satisfied:false,friction:None});continue;
            }
            let value=constraint.actual_gap(expression::State{coordinates:&coordinates,velocity:&velocity,time},1./dt,false,program,b,c)?.0;
            let compliant=value+constraint.alpha*multipliers[index];let residual=if constraint.unilateral&&multipliers[index]==0.{compliant.min(0.).abs()}else{compliant.abs()};let scaled=residual/constraint.scale;
            if !compliant.is_finite()||!scaled.is_finite(){return Err("E_NUMERIC: actual compliant residual verification".into());}maximum=maximum.max(scaled);
            let tangent=super::optional(constraint.source,"friction")
                .filter(|_|!super::edge_impact_binding::transient(constraint.source,program)&&!terminal_friction::uses(constraint.source)).map(|law|->Result<_>{
                if constraint.rotating_bearing{return Ok(None);}
                let state=expression::State{coordinates:&coordinates,velocity:&velocity,time};
                let normal=metric::normal_friction_multiplier(constraint.source,multipliers[index],state,dt,program,b,c)?;
                super::friction::residual(law,constraint.source,normal,friction[index],state,start,constraint.deforming_edge,dt,program,b,c).map(Some)
            }).transpose()?.flatten();
            if let Some(tangent)=tangent{maximum=maximum.max(tangent.maximum);}
            residuals.push(Residual{value,compliant,scaled,satisfied:if constraint.unilateral{value>=0.}else{value==0.},friction:tangent});
        }
        trace.push(maximum);if maximum<=tolerance{converged=true;break;}
    }
    if !converged&&until<iterations{
        if until==from{return Err("E_INVARIANT: XPBD resume did not receive an actual positive sweep grant".into());}
        let workspace=bytes(n,352)?.checked_add(bytes(constraints.len(),448)?).and_then(|v|v.checked_add(bytes(trace.len(),96).ok()?))
            .and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: actual retained XPBD sweep state")?;
        b.reserve(workspace)?;
        return Ok(ProjectionOutcome::Yielded(json!({"schema":"asterion.native-xpbd-sweep-frontier/1",
            "coordinatesBits":encode_bits(&coordinates),"velocitiesBits":encode_bits(&velocity),"normalMultipliersBits":encode_bits(&multipliers),
            "tangentMultipliersBits":friction.iter().map(|v|encode_bits(v)).collect::<Vec<_>>(),
            "impulsesBits":encode_bits(&impulses),"sweepResidualBits":encode_bits(&trace)})));
    }
    let mut velocity_change=Vec::new();velocity_change.try_reserve_exact(n)?;
    for (actual,prediction) in velocity.iter().zip(predicted){b.charge(1,c)?;let value=actual-prediction;if !value.is_finite(){return Err("E_NUMERIC: retained constraint velocity change".into());}velocity_change.push(value);}
    Ok(ProjectionOutcome::Complete(Projection{coordinates,velocity,velocity_change,multipliers,friction,impulses,residuals,trace,converged,joint_normals}))
}
fn same_state_verification(inputs:&Value,program:&Value,state:expression::State<'_>,previous_velocity:&[f64],damping_factor:f64,dt:f64,impulses:&[f64],scale:&[f64],initial_force:Option<&[f64]>,
    b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Vec<f64>,f64)>{
    let metric=metric::Metric::parse(inputs,state,program,b,c)?;let forces=metric::forces(inputs,state,program,b,c)?;b.reserve(bytes(state.velocity.len(),16)?)?;
    let acceleration=state.velocity.iter().zip(previous_velocity).map(|(v,old)|(v-damping_factor*old)/dt).collect::<Vec<_>>();let inertia=metric.momentum(&acceleration,b,c)?;
    let mut residual=Vec::new();residual.try_reserve_exact(forces.len())?;let mut maximum=0f64;
    for index in 0..forces.len(){b.charge(8,c)?;
        let applied=initial_force.map_or(forces[index],|initial|0.5*initial[index]+0.5*forces[index]);
        let value=inertia[index]+metric.inertial[index]-applied-impulses[index]/dt;
        if !value.is_finite(){return Err("E_NUMERIC: actual discrete force-balance verification".into());}
        if !metric.fixed(index){maximum=maximum.max(value.abs()/scale[index]);}residual.push(value);
    }
    Ok((forces,residual,maximum))
}
pub(super) fn journal_digest(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    use sha2::{Digest,Sha256};
    let mut hash=Sha256::new();
    hash.update(b"asterion-native-force-solve-stage-input-v1\0");
    let mut absorb=|value:&Value,b:&mut Budget|->Result<()>{
        let maximum=b.max_bytes.saturating_sub(b.live_bytes);
        let (native,canonical)=crate::native_program::canonical_extent(value,maximum,0)?;
        let workspace=native.checked_mul(2).and_then(|v|v.checked_add(canonical.checked_mul(2)?))
            .and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: exact force stage input digest workspace")?;
        b.reserve(workspace)?;
        let result=(||->Result<()>{
            b.charge(native.checked_add(canonical).ok_or("E_LIMIT: exact force stage input digest work")?,c)?;
            let exact=crate::operative::canonical(value)?;
            hash.update(u64::try_from(exact.len())?.to_be_bytes());hash.update(exact);Ok(())
        })();
        b.release(workspace);result
    };
    absorb(program,b)?;
    let fields=inputs.as_object().ok_or("E_TYPE: actual force stage solver input")?;
    let key_storage=bytes(fields.len(),std::mem::size_of::<&String>())?;
    b.reserve(key_storage)?;
    let mut keys=fields.keys().filter(|v|v.as_str()!="frontier").collect::<Vec<_>>();keys.sort_unstable();
    absorb(&json!(keys.len()),b)?;
    for key in &keys{absorb(&json!(key),b)?;absorb(&fields[*key],b)?;}
    drop(keys);b.release(key_storage);
    Ok(format!("{:x}",hash.finalize()))
}
fn checkpoint_bits(value:f64)->String{format!("{:016x}",value.to_bits())}
fn force_yield(digest:&str,guess:&[f64],guess_velocity:&[f64],trace:&[(usize,f64,f64)],projection:Value,accelerator:&acceleration::History,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(bytes(guess.len(),192)?.checked_add(bytes(trace.len(),1024)?).and_then(|v|v.checked_add(4096))
        .ok_or("E_LIMIT: actual retained native force-solve checkpoint")?)?;
    let mut result=json!({"state":"yielded","frontier":{"schema":"asterion.native-force-solve-frontier/1","equationDigest":digest,
        "coordinatesBits":encode_bits(guess),"velocitiesBits":encode_bits(guess_velocity),"projection":null,
        "trace":trace.iter().map(|&(i,maximum,change)|json!({"iteration":i,"maximumBits":checkpoint_bits(maximum),
            "changeBits":checkpoint_bits(change)})).collect::<Vec<_>>()},"solution":null});
    result["frontier"]["projection"]=projection;
    if let Some(record)=accelerator.checkpoint(b,c)?{result["frontier"]["nonlinearCorrection"]=record;}
    Ok(result)
}
#[derive(Clone,Copy)]struct StageLimits{force_iterations:usize,projection_sweeps:Option<usize>}
enum ForceWork{Complete(Projection,Vec<f64>,Vec<f64>,f64,f64),Yielded(Value)}
pub(super) fn step(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{integrate(program,inputs,b,c,true,None,None,false)}
// An ordinary sibling of an admitted exact hybrid impact, never an authored override.
pub(super) fn bounded_hybrid_window(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    integrate(program,inputs,b,c,true,None,None,true)
}
pub(super) fn step_timed_window(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let result=b.with_live_scope(|b|timed_projection::split(program,inputs,b,c))?;
    if let Some(value)=result.as_ref(){let amount=super::held(value,b,c)?;b.reserve(amount)?;}
    Ok(result)
}
pub(super) fn stage_timed_window(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let result=b.with_live_scope(|b|timed_projection::split_stage(program,inputs,b,c))?;
    if let Some(value)=result.as_ref(){let amount=super::held(value,b,c)?;b.reserve(amount)?;}
    Ok(result)
}
pub(super) fn trial(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{integrate(program,inputs,b,c,false,None,None,false)}
pub(super) fn stage(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let force=super::optional(&program["forceSolve"],"maximumForceIterationsPerStage").map(size).transpose()?;
    let projection_sweeps=super::optional(&program["forceSolve"],"maximumProjectionSweepsPerStage").map(size).transpose()?;
    if force==Some(0)||projection_sweeps==Some(0)||force.is_none()&&projection_sweeps.is_none(){
        return Err("E_TYPE: positive staged actual force/projection solver work grant".into());
    }
    integrate(program,inputs,b,c,true,Some(StageLimits{force_iterations:force.unwrap_or(1),projection_sweeps}),None,false)
}
// Internal only: a separately certified bounded physical event may propose
// its exact spatial contact coordinate. No authored JSON can override drift.
pub(super) fn event_flight(program:&Value,inputs:&Value,terminal:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    integrate(program,inputs,b,c,true,None,Some(terminal),false)
}
fn integrate(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool,verify_continuous:bool,staged:Option<StageLimits>,event_terminal:Option<&[f64]>,bounded_hybrid:bool)->Result<Value>{
    use super::deformable_surface::rediscovery;
    if focal_selection::enrolled(program){
        if !verify_continuous||event_terminal.is_some()||rediscovery::enrolled(inputs){
            return Err("E_SCOPE: actual automatic focal selection requires a separately verified signed finite-contact solve".into());
        }
        let result=b.with_live_scope(|b|{
            let selected=focal_selection::prepare(program,inputs,b,c)?;
            let effective=selected.as_ref().map_or(inputs,|v|&v.input);
            let mut solved=integrate_owned_rows(program,effective,b,c,true,staged,None,false)?;
            if solved["state"]!="yielded"{
                if let Some(selected)=selected.as_ref(){
                    let frame=if staged.is_some(){&mut solved["solution"]}else{&mut solved};
                    let receipt=selected.actual(program,frame,b,c)?;
                    if receipt["state"]!="proved"{frame["converged"]=Value::Bool(false);}
                    frame["integration"]["originalSweptFocalSelection"]=receipt;
                }
            }
            Ok(solved)
        })?;
        let retained=super::held(&result,b,c)?;b.reserve(retained)?;return Ok(result);
    }
    if !rediscovery::enrolled(inputs){return integrate_owned_rows(program,inputs,b,c,verify_continuous,staged,event_terminal,bounded_hybrid);}
    if !verify_continuous||event_terminal.is_some(){
        return Err("E_SCOPE: moving garment/body rediscovery requires verified original path, not unobserved trial or bounded event override".into());
    }
    let result=b.with_live_scope(|b|{
        let (actual,receipt)=rediscovery::prepare(inputs,program,b,c)?;
        let mut solved=integrate_owned_rows(program,&actual,b,c,true,staged,None,false)?;
        if solved["state"]!="yielded"{
            let retained=if staged.is_some(){&mut solved["solution"]}else{&mut solved};
            if retained["continuousVerification"]["geometry"]["state"]!="proved"{retained["converged"]=Value::Bool(false);}
            retained["integration"]["deformableBodyContactRediscovery"]=receipt;
        }
        Ok(solved)
    })?;
    let retained=super::held(&result,b,c)?;b.reserve(retained)?;Ok(result)
}

fn integrate_owned_rows(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool,verify_continuous:bool,staged:Option<StageLimits>,event_terminal:Option<&[f64]>,bounded_hybrid:bool)->Result<Value>{
    b.charge(1,c)?;let rows=inputs["state"]["coordinates"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual mechanical coordinate state")?;let n=rows.len();
    if inputs.get("clock").is_some(){b.charge(32,c)?;super::cycle::validate_step_clock(inputs)?;}
    b.charge((n as u64).checked_mul(8).ok_or("E_LIMIT: mechanical state work")?,c)?;
    let timed=timed_projection::roster(program,inputs,b,c)?;
    let mut seating_impulse=false;
    if let Some(rows)=timed.as_ref(){
        if super::optional(inputs,"initialContactImpact").is_some(){
            seating_impulse=super::cartesian_face_slide::admits_seating_impulse(program,inputs,rows,b,c)?;
            if !seating_impulse{return Err("E_SCOPE: only independently enrolled inelastic seating at this exact signed start may enter finite projection".into());}
        }
        if event_terminal.is_some()||inputs["signedBallisticFlight"]==true{
            return Err("E_SCOPE: arbitrary ballistic event overrides cannot enter sustained finite-contact projection".into());
        }
    }
    let previous=vector(&inputs["state"]["coordinates"],n,b)?;let original_velocity=vector(&inputs["state"]["velocity"],n,b)?;
    let viscous=super::viscous::Viscous::read(inputs,program,n,b,c)?;
    let (old_velocity,initial_impact)=if let Some((after,witness))=super::initial_impact::apply(inputs,program,&previous,&original_velocity,b,c)?{
        let released=bytes(original_velocity.capacity(),8)?;drop(original_velocity);b.release(released);
        (after,witness)
    }else{(original_velocity,Value::Null)};
    let units=inputs["coordinateUnits"].as_array().filter(|v|v.len()==n&&v.iter().all(|u|u.as_str().is_some_and(|s|!s.is_empty()))).ok_or("E_TYPE: actual generalized coordinate units")?;
    let dt=real(&inputs["dt"])?;let damping=real(&inputs["damping"])?;if dt<=0.||damping<0.||!(dt*dt).is_finite()||dt*dt==0.||!(damping*dt).is_finite(){return Err("E_TYPE: representable actual mechanical time/damping policy".into());}
    let damping_factor=libm::exp(-damping*dt);let start_time=inputs.get("time").map(real).transpose()?;let time=start_time.map(|t|t+dt);if time.is_some_and(|t|!t.is_finite()){return Err("E_CLOCK: mechanical end time overflow".into());}
    let source=inputs["constraints"].as_array().ok_or("E_TYPE: actual coupled constraints")?;b.reserve(bytes(source.len(),std::mem::size_of::<Constraint<'_>>()+128)?)?;
    let mut constraints=Vec::new();constraints.try_reserve_exact(source.len())?;let mut identities=BTreeSet::new();
    let mut signed_impact_template=false;
    for constraint in source{b.charge(1,c)?;let id=constraint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual constraint identity")?;if !identities.insert(id){return Err("E_TYPE: duplicate actual constraint identity".into());}
        let unilateral=match constraint["kind"].as_str(){Some("equal")=>false,Some("nonnegative")=>true,_=>return Err("E_TYPE: actual constraint relation".into())};
        let declared=real(&constraint["compliance"])?;
        let finite=timed.as_ref().and_then(|windows|windows.get(id)).copied();
        let impact_template=super::cartesian_face_slide::impact_chart(&constraint["friction"])?;
        signed_impact_template|=impact_template.is_some();
        if impact_template.is_some()&&finite.is_some(){
            return Err("E_SCOPE: a signed rotating impact template cannot enroll as a sustained force clock".into());
        }
        if super::friction::uses_edge_cross_binding(constraint)&&finite.is_none(){
            return Err("E_SCOPE: sustained edge-cross law needs its signed finite load clock".into());
        }
        if timed.is_some(){
            let geometry_bound=super::optional(&constraint["friction"],"geometryBinding").is_some();
            if finite.is_some(){
                if !super::friction::independently_admits_sustained_boundary(
                    constraint,&inputs["collisionGeometry"],&program["collision"],b,c)?{
                    return Err("E_SCOPE: timed XPBD row does not bind the actual signed rigid finite contact".into());
                }
            }else if geometry_bound&&impact_template.is_none(){
                return Err("E_SCOPE: geometry-bound XPBD row omitted from the signed contact clock roster".into());
            }
        }
        let compliance=if let Some(profile)=metric::declared_prescribed_compliance(constraint,program,b,c)?{
            profile.at(time,program,b,c)?
        }else{declared};
        let scale=real(&constraint["residualScale"])?;let alpha=compliance/(dt*dt);
        if compliance<0.||scale<=0.||!alpha.is_finite(){return Err("E_TYPE: actual compliance and residual units".into());}
        let mut material_normal_gap=None;
        let mut finite_transition=None;
        let mut rotating_bearing=false;
        if let Some(law)=super::optional(constraint,"friction"){
            super::friction::admit_incremental_transport(constraint,law,&inputs["collisionGeometry"],program,b,c)?;
            if let Some(feature)=super::cartesian_face_slide::Feature::read(law)?{
                if finite.is_some()&&feature.rotating_scope().is_none(){finite_transition=super::cartesian_face_slide::transition(program,inputs,id,b,c)?;}
                if finite_transition.is_some()&&(!verify_continuous||inputs["trajectory"]["interpolation"]!="cubic-hermite"){
                    return Err("E_SCOPE: a fixed-normal contact transition requires an independently verified cubic retained phase".into());
                }
                if feature.fixed_normal_direction().is_some()||feature.rotating_scope().is_some(){
                    if !verify_continuous||finite.is_none()||declared!=0.||compliance!=0.{
                        return Err("E_SCOPE: moving fixed-normal face law needs a hard signed original continuously verified window".into());
                    }
                    material_normal_gap=feature.prepare_normal_gap(program,b,c)?;
                }
            }
            if let Some(chart)=super::cartesian_face_slide::bearing_chart(law)?{
                if !verify_continuous||finite.is_none()||declared!=0.||compliance!=0.||
                    program["warmStart"]==true{
                    return Err("E_SCOPE: rotating bearing needs a hard signed directly verified finite clock and no warm-started tangent state".into());
                }
                material_normal_gap=Some(super::collision::prepare_rotating_deforming_bearing(
                    constraint,&inputs["collisionGeometry"],chart,program,b,c)?);
                rotating_bearing=true;
            }
            if impact_template.is_some()&&(!verify_continuous||declared!=0.||compliance!=0.||
                !super::friction::independently_admits_boundary(constraint,&inputs["collisionGeometry"],b,c)?){
                return Err("E_SCOPE: signed rotating impact is independently observed transient geometry, never a sustained constraint".into());
            }
            terminal_friction::admits(constraint,inputs,program,b,c)?;
            if terminal_friction::uses(constraint)&&!verify_continuous{
                return Err("E_SCOPE: measured terminal Coulomb cannot execute as an unverified periodic trial".into());
            }
        }
        let deforming_edge=super::deforming_edge_transport::EdgeMaterial::read(
            &constraint["friction"],&inputs["collisionGeometry"],b,c)?;
        constraints.push(Constraint{source:constraint,id,alpha,scale,unilateral,
            projection_active:finite.unwrap_or(true)&&impact_template.is_none(),material_normal_gap,deforming_edge,rotating_bearing,finite_window:finite.is_some(),finite_transition});
    }
    if timed.as_ref().is_some_and(|windows|windows.keys().any(|id|!identities.contains(id))){
        return Err("E_SCOPE: timed XPBD clock references no actual source constraint".into());
    }
    admit_prescribed_assignments(&constraints,inputs,program,time,b,c)?;
    let dependent=viscous.is_some()||super::optional(inputs,"forceExpressions").is_some()||super::optional(inputs,"potentialExpression").is_some()||
        super::optional(inputs,"massMatrix").is_some()||source.iter().any(|constraint|super::optional(constraint,metric::NORMAL_DASHPOT).is_some());
    let affine_time=if viscous.is_some(){None}else{super::affine_time::ForceLaw::read(inputs,program,n,damping,b,c)?};
    let coupled=dependent&&affine_time.is_none();
    let requires_state_iteration=coupled&&super::optional(inputs,"massMatrix").is_some();
    let caller_ballistic=inputs["signedBallisticFlight"]==true;
    if caller_ballistic&&(dependent||damping!=0.||staged.is_some()||program["warmStart"]==true||
        program["continuous"]["allowConstantForceBallisticDiscovery"]!=true||inputs["trajectory"]["interpolation"]!="cubic-hermite"){
        return Err("E_SCOPE: exact ballistic phase must match signed constant force, mass and cubic playback authority".into());
    }
    use super::cartesian_face_slide::Transition;
    let detached_flight=constraints.iter().any(|row|matches!(row.finite_transition,Some(Transition::Approach|Transition::Release)));
    let exact_detached_drift=detached_flight&&!dependent&&damping==0.&&
        constraints.iter().all(|row|row.finite_window&&!row.projection_active);
    // An ordinary window inside a signed physical replay, or a separately
    // reopened rotating impact departure, must preserve the same analytic
    // constant-force phase as an automatic-impact child. Keep projection
    // and continuous collision/constraint verification on the real rows.
    let original_constant_force_window=verify_continuous&&timed.is_none()&&!dependent&&damping==0.&&
        program["warmStart"]!=true&&program["continuous"]["allowConstantForceBallisticDiscovery"]==true&&
        inputs["trajectory"]["interpolation"]=="cubic-hermite"&&inputs["clock"]["units"]=="s"&&
        super::optional(inputs,"initialContactImpact").is_none()&&super::optional(inputs,"contactImpactBoundary").is_none()&&
        !inputs["controlReceipts"].as_array().is_some_and(|rows|!rows.is_empty())&&
        [("coordinateUnits","m"),("forceUnits","N")].into_iter().all(|(key,unit)|
            inputs[key].as_array().is_some_and(|rows|rows.len()==n&&rows.iter().all(|row|row==unit)));
    let rotating_departure=signed_impact_template&&constraints.iter().all(|row|!row.projection_active)&&
        program["continuous"]["automaticFiniteFaceFeatures"].is_object();
    let bounded_replay_window=bounded_hybrid&&!constraints.is_empty()&&
        super::optional(inputs,"massMatrix").is_none()&&inputs["inverseMass"]["diagonal"].is_array()&&
        constraints.iter().all(|row|row.unilateral&&row.alpha==0.&&
            row.source["friction"]["coefficient"].as_f64()==Some(0.)&&
            row.source["friction"]["geometryBinding"].is_object());
    let ballistic=caller_ballistic||exact_detached_drift||
        original_constant_force_window&&(rotating_departure||bounded_replay_window);
    if let Some(q)=event_terminal{
        let independently_admitted_affine=affine_time.is_some()&&timed.is_none()&&
            super::optional(inputs,"inverseMass").is_some()&&
            super::optional(inputs,"massMatrix").is_none();
        if q.len()!=n||q.iter().any(|x|!x.is_finite())||(dependent&&!independently_admitted_affine)||damping!=0.||
            staged.is_some()||!verify_continuous||program["warmStart"]==true||
            program["continuous"]["boundedInwardEventExecution"].is_null()||
            inputs["trajectory"]["interpolation"]!="cubic-hermite"{
            return Err("E_SCOPE: independently admitted bounded spatial event flight".into());
        }
    }
    let policy=&program["forceSolve"];let iterations=if coupled{size(&policy["maximumIterations"])?}else{1};let tolerance=if coupled{real(&policy["residualTolerance"])?}else{real(&program["residualTolerance"])?};
    let relaxation=if coupled{real(&policy["relaxation"])?}else{1.};if iterations==0||tolerance<=0.||relaxation<=0.||relaxation>1.{return Err("E_TYPE: actual coupled force convergence policy".into());}
    let state_scale=if let Some(source)=inputs.get("stateScale"){vector(source,n.checked_mul(2).ok_or("E_LIMIT: phase-space scale extent")?,b)?}else{if dependent{return Err("E_TYPE: state-dependent dynamics requires actual phase-space scales".into());}b.reserve(bytes(n,16)?)?;vec![1.;n*2]};
    let force_scale=if let Some(source)=inputs.get("forceScale"){vector(source,n,b)?}else{if dependent{return Err("E_TYPE: state-dependent dynamics requires actual generalized force scales".into());}b.reserve(bytes(n,8)?)?;vec![1.;n]};
    if state_scale.iter().chain(&force_scale).any(|s|*s<=0.){return Err("E_TYPE: positive declared physical residual scales".into());}
    b.reserve(bytes(n,16)?.checked_add(bytes(iterations,128)?).ok_or("E_LIMIT: coupled force state admission")?)?;let mut guess=previous.clone();let mut guess_velocity=old_velocity.clone();let mut force_trace=Vec::new();force_trace.try_reserve_exact(iterations)?;
    let digest=if staged.is_some(){Some(journal_digest(program,inputs,b,c)?)}else{None};
    let mut accelerator=acceleration::History::new(n,coupled,iterations,b)?;
    static EMPTY:Value=Value::Null;
    let mut received_projection=&EMPTY;
    let mut projection_budget=staged.and_then(|limits|limits.projection_sweeps);
    if let Some(digest)=&digest{
        let frontier=&inputs["frontier"];
        if !frontier.is_null(){
            if frontier["schema"]!="asterion.native-force-solve-frontier/1"||frontier["equationDigest"].as_str()!=Some(digest.as_str()){
                return Err("E_BINDING: actual native force checkpoint belongs to a different step or numerical grant".into());
            }
            received_projection=&frontier["projection"];
            if !received_projection.is_null()&&projection_budget.is_none(){
                return Err("E_SCOPE: unexpected XPBD sweep state outside the accepted projection budget".into());
            }
            let trace=frontier["trace"].as_array().filter(|v|v.len()<iterations&&(!v.is_empty()||!received_projection.is_null()))
                .ok_or("E_SCOPE: actual force solve frontier must precede the final iteration")?;
            for (index,row) in trace.iter().enumerate(){
                b.charge(32,c)?;
                if size(&row["iteration"])?!=index{return Err("E_SCOPE: unordered native force iteration history".into());}
                let maximum=super::cycle::exact_float(&row["maximumBits"])?;
                let change=super::cycle::exact_float(&row["changeBits"])?;
                if maximum<0.||change<0.{return Err("E_NUMERIC: actual nonnegative force iteration residuals".into());}
                force_trace.push((index,maximum,change));
            }
            accelerator.restore(&frontier["nonlinearCorrection"],trace.len(),b,c)?;
            for (key,values) in [("coordinatesBits",&mut guess),("velocitiesBits",&mut guess_velocity)]{
                let bits=frontier[key].as_array().filter(|rows|rows.len()==n).ok_or("E_SHAPE: actual journaled force iterate extent")?;
                for (value,bits) in values.iter_mut().zip(bits){b.charge(16,c)?;*value=super::cycle::exact_float(bits)?;}
            }
        }
    }
    let from=force_trace.len();
    let until=if let Some(maximum)=staged{from.checked_add(maximum.force_iterations).ok_or("E_LIMIT: actual force iteration staging extent")?.min(iterations)}else{iterations};
    let mut selected:Option<Projection>=None;let mut force_residual=Vec::new();let mut evaluated_forces=Vec::new();let mut force_maximum=f64::INFINITY;let mut state_maximum=f64::INFINITY;
    let mut done=false;
    let mut advanced=from;
    for iteration in from..until{
        if projection_budget==Some(0){break;}
        let start=b.live_bytes;
        let work=(||->Result<ForceWork>{
            let context=expression::State{coordinates:&guess,velocity:&guess_velocity,time};
            let kinetic=if let Some(viscous)=&viscous{viscous.effective(dt,b,c)?}
                else{metric::Metric::parse(inputs,context,program,b,c)?};
            let source_forces=metric::forces(inputs,context,program,b,c)?;
            let acceleration=if viscous.is_some(){Vec::new()}else{
                b.reserve(bytes(n,16)?)?;
                let effective=source_forces.iter().zip(&kinetic.inertial).map(|(f,inertial)|f-inertial).collect::<Vec<_>>();
                kinetic.inverse(&effective,b,c)?
            };
            let initial_force=if affine_time.is_some(){
                Some(metric::forces(inputs,expression::State{coordinates:&previous,velocity:&old_velocity,time:start_time},program,b,c)?)
            }else{None};
            let journal=projection_budget.as_mut().map(|remaining|ProjectionJournal{remaining,received:received_projection});
            let (predicted,exact)=if let Some(viscous)=&viscous{
                (viscous.predict(&kinetic,&old_velocity,&source_forces,dt,b,c)?,None)
            }else if let (Some(law),Some(initial))=(&affine_time,&initial_force){
                let start=kinetic.inverse(initial,b,c)?;let jerk=kinetic.inverse(&law.slope,b,c)?;
                b.reserve(bytes(n,8)?)?;
                let predicted=(0..n).map(|i|old_velocity[i]+dt*(start[i]+0.5*dt*jerk[i])).collect::<Vec<_>>();
                let positions=(0..n).map(|i|previous[i]+dt*(old_velocity[i]+dt*(0.5*start[i]+dt/6.*jerk[i]))).collect::<Vec<_>>();
                (predicted,Some(positions))
            }else{
                let predicted=old_velocity.iter().zip(&acceleration).map(|(v,a)|damping_factor*v+dt*a).collect::<Vec<_>>();
                let exact=if ballistic{
                    b.reserve(bytes(n,8)?)?;
                    Some((0..n).map(|i|previous[i]+dt*old_velocity[i]+(0.5*dt*dt)*acceleration[i]).collect::<Vec<_>>())
                }else{None};
                (predicted,exact)
            };
            if predicted.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual coupled velocity prediction".into());}
            let projection=match project(inputs,program,&constraints,&previous,&predicted,event_terminal.or(exact.as_deref()),&kinetic,
                expression::State{coordinates:&previous,velocity:&old_velocity,time:start_time},time,dt,journal,b,c)?{
                ProjectionOutcome::Complete(value)=>value,
                ProjectionOutcome::Yielded(value)=>return Ok(ForceWork::Yielded(value)),
            };
            let mut change=0f64;for index in 0..n{b.charge(4,c)?;change=change.max((projection.coordinates[index]-guess[index]).abs()/state_scale[index]).max((projection.velocity[index]-guess_velocity[index]).abs()/state_scale[n+index]);}
            let actual=expression::State{coordinates:&projection.coordinates,velocity:&projection.velocity,time};
            let(forces,residual,maximum)=if let Some(viscous)=&viscous{
                viscous.observe(inputs,program,actual,&old_velocity,dt,&projection.impulses,&force_scale,b,c)?
            }else{same_state_verification(inputs,program,actual,&old_velocity,damping_factor,dt,&projection.impulses,&force_scale,initial_force.as_deref(),b,c)?};
            Ok(ForceWork::Complete(projection,forces,residual,maximum,change))
        })()?;
        let (projection,forces,residual,maximum,change)=match work{
            ForceWork::Complete(projection,forces,residual,maximum,change)=>(projection,forces,residual,maximum,change),
            ForceWork::Yielded(value)=>{
                b.live_bytes=start;let retained=super::held(&value,b,c)?;b.reserve(retained)?;
                let digest=digest.as_ref().ok_or("E_INVARIANT: actual bounded XPBD force stage")?;
                return force_yield(digest,&guess,&guess_velocity,&force_trace,value,&accelerator,b,c);
            },
        };
        received_projection=&EMPTY;advanced=iteration+1;
        // All trial metrics/tapes are dead. Only this concrete candidate and
        // its measured residual vectors remain live; peak/work are preserved.
        let retained=projection.bytes()?.checked_add(bytes(forces.capacity().checked_add(residual.capacity()).ok_or("E_LIMIT: physical verification extent")?,8)?).ok_or("E_LIMIT: retained physical candidate")?;
        b.live_bytes=start;b.reserve(retained)?;
        if let Some(old)=selected.take(){let old_bytes=old.bytes()?;drop(old);b.release(old_bytes);}let old_bytes=bytes(evaluated_forces.capacity().checked_add(force_residual.capacity()).ok_or("E_LIMIT: prior force state")?,8)?;drop(evaluated_forces);drop(force_residual);b.release(old_bytes);
        force_maximum=maximum;state_maximum=change;force_trace.push((iteration,maximum,change));
        let ready=projection.converged&&maximum<=tolerance&&(!requires_state_iteration||change<=tolerance);
        if !ready{
            let constraint_error=projection.trace.last().copied().unwrap_or(0.);
            let merit=maximum.max(change).max(constraint_error);
            // Work on the full actual projected phase map. An acceleration
            // proposal has no physical authority: it must be evaluated by
            // another real metric/force/contact solve and independent check.
            accelerator.advance(&mut guess,&mut guess_velocity,&projection.coordinates,&projection.velocity,
                &state_scale,relaxation,merit,b,c)?;
        }
        selected=Some(projection);evaluated_forces=forces;force_residual=residual;if ready{done=true;break;}
    }
    if !done&&advanced<iterations{
        if guess.iter().chain(&guess_velocity).any(|v|!v.is_finite()){
            return Err("E_NUMERIC: actual finite coupled force proposal required at checkpoint".into());
        }
        let digest=digest.as_ref().ok_or("E_INVARIANT: actual bounded force scheduler")?;
        return force_yield(digest,&guess,&guess_velocity,&force_trace,Value::Null,&accelerator,b,c);
    }
    let selected=selected.ok_or("E_INVARIANT: actual coupled physical candidate is absent")?;let force_converged=force_maximum<=tolerance&&(!requires_state_iteration||state_maximum<=tolerance);
    let output_bytes=bytes(n,1024)?.checked_add(bytes(source.len(),4096)?).and_then(|v|v.checked_add(bytes(iterations.checked_add(selected.trace.len())?,2048).ok()?)).and_then(|v|v.checked_add(32768)).ok_or("E_LIMIT: actual mechanical output projection")?;b.reserve(output_bytes)?;
    for constraint in &constraints{b.reserve(u64::try_from(constraint.id.len())?.checked_mul(4).ok_or("E_LIMIT: actual constraint label extent")?)?;}
    for unit in units{b.charge(1,c)?;b.reserve(u64::try_from(unit.as_str().ok_or("E_TYPE: actual coordinate unit")?.len())?.checked_mul(2).ok_or("E_LIMIT: coordinate unit projection")?)?;}
    let continuous=if verify_continuous{super::continuous::verify(program,inputs,&previous,&old_velocity,&selected.coordinates,&selected.velocity,b,c)?}
        else{b.reserve(2048)?;json!({"schema":"asterion.mechanical-continuous-verification/1","state":"trial-not-certified","scope":"numerical-shooting-trial-only"})};
    let transition_evidence=if detached_flight&&verify_continuous{
        super::cartesian_face_slide::detached_endpoints(program,inputs,&continuous["geometry"],b,c)?
    }else if detached_flight{None}else{Some(Vec::new())};
    let transition_closed=transition_evidence.is_some();
    let mut timed_projection_bound=true;
    let mixed_timed=super::viscous::finite_window_policy(program)?.is_some();
    if verify_continuous&&timed.is_some()&&!mixed_timed{
        let proof=&continuous["continuousManifoldForceBalance"];
        timed_projection_bound=proof["finiteSupportClockConstrained"]==true&&transition_closed;
        let cells=proof["intervals"].as_array();
        for (i,constraint) in constraints.iter().enumerate(){
            if !constraint.finite_window||selected.multipliers[i]==0.&&selected.friction[i]==[0.;2]{continue;}
            let Some(cells)=cells else{timed_projection_bound=false;break;};
            for row in cells{
                b.charge(12,c)?;
                let seats=row["actualFiniteLoadSupport"].as_array().map(Vec::as_slice).unwrap_or(&[]);
                b.charge(u64::try_from(seats.len())?,c)?;
                timed_projection_bound&=row["state"]=="proved"&&seats.iter().any(|v|v["constraint"]==constraint.id);
            }
            timed_projection_bound&=!cells.is_empty();
        }
    }
    let affine_observation=if let Some(law)=affine_time.filter(|_|verify_continuous){
        if selected.impulses.iter().any(|value|*value!=0.){
            return Err("E_EVIDENCE: signed affine-time drift cannot absorb an unobserved continuous constraint impulse".into());
        }
        let path=super::continuous::Path{previous:&previous,previous_velocity:&old_velocity,current:&selected.coordinates,
            current_velocity:&selected.velocity,dt,cubic:true};
        law.verify(program,&path,b,c)?
    }else{Value::Null};
    let viscous_continuous=if let Some(row)=&viscous{
        if verify_continuous{
            let path=super::continuous::Path{previous:&previous,previous_velocity:&old_velocity,current:&selected.coordinates,
                current_velocity:&selected.velocity,dt,cubic:inputs["trajectory"]["interpolation"]=="cubic-hermite"};
            row.observe_continuous(inputs,program,&path,&continuous["geometry"],b,c)?
        }else{Value::Null}
    }else{Value::Null};
    if verify_continuous&&mixed_timed{
        let proof=&viscous_continuous["timedFiniteNormalRoster"];
        timed_projection_bound=transition_closed&&timed.is_some()&&viscous_continuous["finiteSupportClockConstrained"]==true
            &&proof["wholeActiveLoadProof"]==true&&proof["actualExactSourceClock"]==inputs["clock"];
        let active=proof["active"].as_array().map(Vec::as_slice).unwrap_or(&[]);
        let inactive=proof["inactive"].as_array().map(Vec::as_slice).unwrap_or(&[]);
        for constraint in constraints.iter().filter(|row|row.finite_window){
            b.charge(u64::try_from(active.len())?.checked_add(u64::try_from(inactive.len())?)
                .and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: exact mixed seat roster proof")?,c)?;
            timed_projection_bound&=if constraint.projection_active{
                active.iter().any(|row|row["constraint"]==constraint.id&&row["exactFiniteBoundaryThroughout"]==true)
            }else{inactive.iter().any(|row|row==constraint.id)};
        }
    }
    let continuous_converged=!verify_continuous||program.get("continuous").is_none()||
        continuous["state"]=="proved"&&timed_projection_bound;
    let mixed_continuous_converged=viscous_continuous.is_null()||viscous_continuous["wholeIntervalCovered"]==true;
    let source_clock=inputs.get("clock").map(|value|super::copy(value,b,c)).transpose()?;
    let observations=if verify_continuous{super::observation::step(program,inputs,&previous,&old_velocity,&selected.coordinates,&selected.velocity,b,c)?}else{Value::Null};
    let uses_material_terminal=source.iter().any(terminal_friction::uses);
    let measured_terminal=if uses_material_terminal&&verify_continuous&&selected.converged&&force_converged&&continuous_converged{
        terminal_friction::apply(program,inputs,&continuous["geometry"],&selected.coordinates,&selected.velocity,&selected.multipliers,
            dt,time.ok_or("E_CLOCK: exact measured terminal friction clock")?,b,c)?
    }else{None};
    let residuals=constraints.iter().zip(&selected.residuals).enumerate().map(|(index,(constraint,residual))|json!({"id":constraint.id,"value":residual.value,"compliantResidual":residual.compliant,"scaledResidual":residual.scaled,"multiplier":selected.multipliers[index],"geometricallySatisfied":residual.satisfied,
        "projectionActive":constraint.projection_active,
        "retainedGapInterpreted":constraint.projection_active,
        "friction":residual.friction.map(|value|json!({"multipliers":value.multiplier,"coneRadius":value.radius,"stationarity":value.stationarity,"complementarity":value.complementarity,"coneViolation":value.cone_violation,"maximumScaledResidual":value.maximum,"basisResidual":value.basis_residual,
             "basisScope":if super::cartesian_face_slide::uses(&constraint.source["friction"]){
                "actual-current-face-point-weighted-material-increment-without-barycentric-gauge-motion"
            }else if constraint.deforming_edge.is_some(){
                "actual-current-crossed-original-edge-parameters-frozen-in-material-increment"
            }else if super::friction::uses_incremental_transport(&constraint.source["friction"]){
                "actual-world-anchor-increment-projected-into-prescribed-end-tangent"}else{"actual-corrected-state"}}))})).collect::<Vec<_>>();
    let mut result=json!({"state":{"coordinates":selected.coordinates,"velocity":selected.velocity,"multipliers":selected.multipliers,"frictionMultipliers":selected.friction},"coordinateUnits":units,
        "converged":selected.converged&&force_converged&&continuous_converged&&mixed_continuous_converged,"residuals":residuals,"trace":selected.trace.iter().enumerate().map(|(iteration,maximum)|json!({"iteration":iteration,"maximumScaledResidual":maximum})).collect::<Vec<_>>(),
        "constraintVelocityChange":selected.velocity_change,"constraintGeneralizedImpulse":selected.impulses,
        "forceVerification":{"state":if force_converged{"converged"}else{"unresolved"},"evaluatedForces":evaluated_forces,"discreteBalanceResidual":force_residual,"maximumScaledResidual":force_maximum,"maximumScaledStateChange":state_maximum,
            "trace":force_trace.iter().map(|(iteration,force,state)|json!({"iteration":iteration,"maximumScaledForceResidual":force,"maximumScaledStateChange":state})).collect::<Vec<_>>(),"time":time,"residualScale":force_scale,"integrationTruncationErrorBounded":false},
        "continuousVerification":continuous,
         "integration":{"method":if viscous.is_some(){"mixed-inertial-and-overdamped-implicit-step-with-directed-balance"}else if !affine_observation.is_null(){"actual-affine-time-force-cubic-drift-with-directed-independent-balance"}else if ballistic{"exact-constant-force-ballistic-drift-and-sparse-position-projection"}else{"same-state-force-and-sparse-compliant-position-projection"},"dt":dt,"startTime":start_time,"endTime":time,"sourceClock":source_clock,
             "observations":observations,"initialContactImpact":initial_impact,"affineTimeForceObservation":affine_observation,
            "clockProjection":"explicit-binary64-start-and-dt; exact-source-clock-retained","forceOwnership":"actual-file-owned-expression-at-common-state","expressionOwnership":"file-owned-native-construction","empiricalAcceptance":"pending"}});
    if detached_flight||seating_impulse{
        b.reserve(2048)?;
        result["integration"]["signedFixedNormalSeatTransition"]=json!({
            "detachedFiniteBoundaries":transition_evidence,"independentlyBound":continuous_converged,
            "exactConstantForceDetachedDrift":exact_detached_drift,
            "oneSeatingImpulseAtAuthorizedStart":seating_impulse,
            "detachedRowsApplyNoLoad":detached_flight,
            "scope":"signed original finite face approach, inelastic seating or release; no new impact authorization"});
    }
    if let Some((post,receipt))=measured_terminal{
        b.reserve(bytes(post.len(),64)?)?;
        result["state"]["velocity"]=json!(post);
        result["integration"]["terminalMaterialFriction"]=receipt;
        result["forceVerification"]["scopeBeforeSeparateTerminalMaterialImpulse"]=Value::Bool(true);
    }
    if timed.is_some(){
        result["forceVerification"]["finiteContactProjection"]=json!({"state":if !verify_continuous{"trial-not-certified"}
                else if timed_projection_bound{"proved"}else{"unresolved"},
            "scope":"absolute-clock endpoint projection and independent retained-path finite geometry",
            "inactiveMultipliersCarried":false,
            "lastProjectionSweepUsedJointNormalSolve":selected.joint_normals,
            "jointCandidateVerifiedByIndependentManifold":!mixed_timed&&selected.joint_normals&&selected.converged&&verify_continuous&&continuous_converged,
            "jointCandidateVerifiedByIndependentMixedLoad":mixed_timed&&selected.joint_normals&&selected.converged&&verify_continuous&&continuous_converged});
    }
    if coupled{result["forceVerification"]["nonlinearCorrection"]=accelerator.receipt();}
    if let Some(viscous)=&viscous{
        result["integration"]["viscousMetric"]=viscous.receipt();
        if !viscous_continuous.is_null(){result["integration"]["independentViscousContinuousBalance"]=viscous_continuous;}
    }
    if staged.is_some(){b.reserve(4096)?;Ok(json!({"state":"completed","frontier":null,"solution":result}))}else{Ok(result)}
}

#[cfg(test)]
mod timed_projection_tests{
    use super::*;
    fn fixture()->(Value,Value){
        let (mut program,mut inputs)=super::super::reactions::manifold::tests::finite_support_fixture(false);
        let point=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        program["collision"]["contactLawWindows"]=json!([
            {"constraint":"early-contact","startClock":point(0,1),"endClock":point(1,2)},
            {"constraint":"late-contact","startClock":point(1,2),"endClock":point(1,1)}]);
        program["maximumIterations"]=json!(4);
        program["residualTolerance"]=json!(1e-8);
        program["warmStart"]=json!(true);
        inputs["state"]=json!({"coordinates":[0.],"velocity":[0.],"multipliers":[0.5,0.],
            "frictionMultipliers":[[0.,0.],[0.,0.]]});
        inputs["time"]=json!(0.5);inputs["dt"]=json!(0.5);
        inputs["clock"]=json!({"start":point(1,2),"end":point(1,1),"units":"s"});
        (program,inputs)
    }
    #[test]
    fn exact_boundary_step_clears_the_previous_seat_and_verifies_new_actual_projection(){
        let (program,inputs)=fixture();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let output=step(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(output["converged"],true);
        assert_eq!(output["residuals"][0]["projectionActive"],false);
        assert_eq!(output["residuals"][1]["projectionActive"],true);
        assert_eq!(output["state"]["multipliers"][0],0.);
        assert!(output["state"]["multipliers"][1].as_f64().unwrap()>0.);
        assert_eq!(output["continuousVerification"]["constraints"][0]["state"],
            "inactive-outside-signed-finite-contact-clock");
        assert_eq!(output["forceVerification"]["finiteContactProjection"]["state"],"proved");
    }
    #[test]
    fn mixed_native_generation_changes_seat_at_exact_absolute_child_boundary()->Result<()>{
        let (mut program,mut inputs)=fixture();
        let point=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");
        program["continuous"].as_object_mut().ok_or("actual trajectory policy")?.remove("forceBalance");
        program["forceSolve"]=json!({"allowMixedInertialViscousMetric":true,"maximumIterations":64,
            "residualTolerance":1e-9,"relaxation":1.,"maximumForceIterationsPerStage":1});
        let triangles=["loaded","support"].map(|component|json!({"component":component,"triangle":0}));
        let reaction=|constraint|json!({"schema":"asterion.native-independent-mixed-unilateral-normal-reaction/1",
            "constraint":constraint,"pivotCoordinate":0,"maximumAbsoluteReactionNewtons":4.,
            "maximumConstraintResidualMetres":0.001,"minimumAbsolutePivotGradient":0.5,"sourceTriangles":triangles});
        program["forceSolve"]["independentViscousContinuousBalance"]=json!({
            "schema":"asterion.native-independent-mixed-viscous-continuous-balance/1",
            "requireFiniteLoadSupportWindows":true,"automaticFiniteContactSubdivision":{"maximumSegments":2},
            "coordinates":[0],"maximumAbsoluteResidualNewtons":1e-8,"maximumIntervals":64,"maximumDepth":8,
            "activeUnilateralReactions":[reaction("early-contact"),reaction("late-contact")]});
        program["collision"]["contactLawWindows"][0]["endClock"]=point(1,1);
        program["collision"]["contactLawWindows"][1]["startClock"]=point(1,1);
        program["collision"]["contactLawWindows"][1]["endClock"]=point(3,1);
        inputs.as_object_mut().ok_or("actual mechanics input")?.remove("inverseMass");
        inputs["viscousMetric"]=json!({"schema":"asterion.native-mixed-inertial-viscous-metric/1",
            "diagonalMassKg":[0.],"diagonalDragKgPerSecond":[4.]});
        inputs["time"]=json!(0.);inputs["dt"]=json!(3.);
        inputs["clock"]=json!({"start":point(0,1),"end":point(3,1),"units":"s"});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let rejected=super::super::execute(&program,&inputs,&mut b,&c);
        assert!(rejected.err().is_some_and(|error| error.to_string().contains("actual phase-space scales")));
        // The signed mixed dynamics contract requires explicit physical
        // normalization. This metre/Newton fixture uses unit metre and
        // metre-per-second state scales and one Newton generalized scales.
        inputs["stateScale"]=json!([1.,1.]);
        inputs["forceScale"]=json!([1.]);
        let mut b=Budget::new(1<<28,1<<30);
        let output=super::super::execute(&program,&inputs,&mut b,&c)?;
        let children=output["segmentFrames"].as_array().ok_or("actual checked mixed contact children")?;
        assert_eq!(children.len(),2);
        for (index,child) in children.iter().enumerate(){
            let id=["early-contact","late-contact"][index];
            let receipt=&child["integration"]["independentViscousContinuousBalance"]["timedFiniteNormalRoster"];
            assert_eq!(receipt["active"][0]["constraint"],id);
            assert_eq!(receipt["active"][0]["exactFiniteBoundaryThroughout"],true);
            assert_eq!(receipt["wholeActiveLoadProof"],true);
            assert_eq!(child["forceVerification"]["finiteContactProjection"]["state"],"proved");
        }
        assert_eq!(children[0]["integration"]["sourceClock"]["end"],point(1,1));
        assert_eq!(children[1]["integration"]["sourceClock"]["start"],point(1,1));
        // The mixed proof lives outside the common continuous record.
        // A forged retained prefix must not survive final independent replay.
        program["operation"]=json!("constrained-step-stage");
        let run=|request:&Value|super::super::execute(&program,request,&mut Budget::new(1<<28,1<<30),&c);
        let mut prefix=None;
        let mut staged=inputs;
        for _ in 0..64{
            let reply=run(&staged)?;
            assert_eq!(reply["state"],"yielded");
            staged["frontier"]=reply["frontier"].clone();
            if reply["frontier"]["nextSegment"]==1{prefix=Some(staged.clone());break;}
        }
        let prefix=prefix.ok_or("actual original mixed child prefix did not yield")?;
        let mut forged=prefix.clone();
        forged["frontier"]["frames"][0]["integration"]["independentViscousContinuousBalance"]
            ["actualCoordinateReports"][0]["maximumObservedAbsoluteSimultaneousReactionNewtons"]=json!(123.);
        for (mut request,changed) in [(prefix,false),(forged,true)]{
            let mut completed=false;
            for _ in 0..64{
                match run(&request){
                    Ok(reply) if reply["state"]=="yielded"=>request["frontier"]=reply["frontier"].clone(),
                    Ok(reply)=>{assert!(!changed);assert_eq!(reply["state"],"completed");
                        assert_eq!(reply["solution"]["segmentFrames"][0]["integration"]["independentViscousContinuousBalance"],
                            output["segmentFrames"][0]["integration"]["independentViscousContinuousBalance"]);completed=true;break;},
                    Err(error)=>{assert!(changed);assert!(error.to_string().contains("mixed contact loads do not reobserve"));
                        completed=true;break;},
                }
            }
            assert!(completed,"actual staged mixed-load replay did not settle");
        }
        Ok(())
    }

    #[test]
    fn actual_native_generation_inserts_a_nondyadic_outer_phase_as_exact_native_cells(){
        let (mut program,mut inputs)=fixture();
        let point=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");
        program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]=json!({"maximumSegments":2});
        program["collision"]["contactLawWindows"][0]["endClock"]=point(1,1);
        program["collision"]["contactLawWindows"][1]["startClock"]=point(1,1);
        program["collision"]["contactLawWindows"][1]["endClock"]=point(3,1);
        inputs["time"]=json!(0.);inputs["dt"]=json!(3.);
        inputs["clock"]=json!({"start":point(0,1),"end":point(3,1),"units":"s"});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let output=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        let cells=output["segmentFrames"].as_array().unwrap();
        assert_eq!(cells.len(),2);
        assert!(cells.iter().all(|cell|cell["converged"]==true&&cell["continuousVerification"]["state"]=="proved"));
        assert_eq!(cells[0]["integration"]["sourceClock"]["end"],point(1,1));
        assert_eq!(cells[1]["integration"]["sourceClock"]["start"],point(1,1));
        assert_eq!(cells[1]["continuousVerification"]["path"]["startCoordinates"],cells[0]["state"]["coordinates"]);
        assert_eq!(cells[0]["residuals"][0]["projectionActive"],true);
        assert_eq!(cells[1]["residuals"][0]["projectionActive"],false);
        assert_eq!(output["integration"]["finiteContactSubdivision"]["exactKeys"],json!([point(0,1),point(1,1),point(3,1)]));
        program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]["maximumSegments"]=json!(1);
        assert!(super::super::execute(&program,&inputs,&mut b,&c).unwrap_err().to_string().contains("exceeds its segment grant"));
    }
    #[test]
    fn automatic_generation_does_not_round_a_nonrepresentable_absolute_handoff_key(){
        let (mut program,mut inputs)=fixture();
        let point=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]=json!({"maximumSegments":2});
        program["collision"]["contactLawWindows"][0]["endClock"]=point(1,3);
        program["collision"]["contactLawWindows"][1]["startClock"]=point(1,3);
        inputs["time"]=json!(0.);inputs["dt"]=json!(1.);
        inputs["clock"]["start"]=point(0,1);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        assert!(step_timed_window(&program,&inputs,&mut b,&c).unwrap_err().to_string().contains("exact distinct native binary64 keys"));
    }

    #[test]
    fn actual_native_stage_reopens_handoff_prefix_and_reobserves_before_publishing(){
        let (mut program,mut inputs)=fixture();
        let point=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step-stage");
        program["forceSolve"]=json!({"maximumProjectionSweepsPerStage":1});
        program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]=json!({"maximumSegments":2});
        inputs["time"]=json!(0.);inputs["dt"]=json!(1.);
        inputs["clock"]=json!({"start":point(0,1),"end":point(1,1),"units":"s"});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let first=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(first["state"],"yielded");
        assert_eq!(first["frontier"]["schema"],"asterion.native-finite-contact-subdivision-frontier/1");
        assert_eq!(first["frontier"]["nextSegment"],1);
        assert!(first["solution"].is_null());
        let mut forged=inputs.clone();
        forged["frontier"]=first["frontier"].clone();
        forged["frontier"]["frames"][0]["continuousVerification"]["continuousManifoldForceBalance"]
            ["intervals"][0]["actualFiniteLoadSupport"][0]["normalLoadNewtons"]=json!([42.,42.]);
        assert!(super::super::execute(&program,&forged,&mut b,&c).unwrap_err().to_string().contains("do not reobserve"));
        inputs["frontier"]=first["frontier"].clone();
        let done=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(done["state"],"completed");
        assert!(done["frontier"].is_null());
        assert_eq!(done["solution"]["segmentFrames"].as_array().unwrap().len(),2);
        program["operation"]=json!("constrained-step");
        inputs.as_object_mut().unwrap().remove("frontier");
        let direct=super::super::execute(&program,&inputs,&mut b,&c).unwrap();
        assert_eq!(done["solution"]["segmentFrames"],direct["segmentFrames"]);
    }

    #[test]
    fn no_single_projection_can_straddle_the_signed_support_boundary(){
        let (program,mut inputs)=fixture();
        inputs["time"]=json!(0.);inputs["dt"]=json!(1.);
        inputs["clock"]["start"]=json!({"numerator":0,"denominator":1});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let error=step(&program,&inputs,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("split this XPBD step"));
    }
}

#[cfg(test)]
mod force_stage_source_fixtures{
    use super::*;
    #[test]
    fn actual_xpbd_state_reopens_inside_one_force_iteration_without_reapplying_earlier_sweeps(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut program=json!({"schema":"asterion.mechanics/1","operation":"constrained-step","numericPolicy":"strict-reference-v1",
            "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":40,"residualTolerance":1e-8,"warmStart":false,
            "forceSolve":{"maximumProjectionSweepsPerStage":2}});
        let x=json!({"op":"coordinate","index":0});let y=json!({"op":"coordinate","index":1});
        let mut input=json!({"state":{"coordinates":[0.,0.],"velocity":[0.,0.]},"coordinateUnits":["m","m"],"time":0.,"dt":1.,
            "damping":0.,"inverseMass":{"diagonal":[1.,1.]},"forces":[0.,0.],"constraints":[
                {"id":"fixed-x","kind":"equal","compliance":0.,"residualScale":1.,"expression":{"op":"sub","args":[x,1.]}},
                {"id":"coupled-xy","kind":"equal","compliance":0.,"residualScale":1.,
                    "expression":{"op":"sub","args":[{"op":"add","args":[x,y]},3.]}}]});
        let ordinary=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(ordinary["converged"],true);
        program["operation"]=json!("constrained-step-stage");
        let mut yielded=0;
        for _ in 0..21{
            let reply=super::super::execute(&program,&input,&mut b,&c).unwrap();
            if reply["state"]=="completed"{
                assert!(yielded>1);assert_eq!(reply["solution"],ordinary);return;
            }
            yielded+=1;
            assert_eq!(reply["state"],"yielded");assert!(reply["solution"].is_null());
            assert_eq!(reply["frontier"]["trace"],json!([]));
            assert_eq!(reply["frontier"]["projection"]["sweepResidualBits"].as_array().unwrap().len(),yielded*2);
            input["frontier"]=serde_json::from_slice(&serde_json::to_vec(&reply["frontier"]).unwrap()).unwrap();
        }
        panic!("source fixture did not resume the actual admitted XPBD sweep sequence");
    }

    #[test]
    fn actual_stiff_coupled_feedback_converges_through_projected_multisecants_and_exact_resume(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut program=json!({"schema":"asterion.mechanics/1","operation":"constrained-step","numericPolicy":"strict-reference-v1",
            "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
            "forceSolve":{"maximumIterations":16,"residualTolerance":1e-9,"relaxation":1.,"maximumForceIterationsPerStage":1}});
        let coord=|i|json!({"op":"coordinate","index":i});
        let mul=|a:f64,e:Value|json!({"op":"mul","args":[a,e]});
        // Positive definite coupled stiffness [[100,20],[20,70]].
        // Endpoint implicit equations are (I+K)q=[1,2], v=q.
        let mut input=json!({"state":{"coordinates":[0.,0.],"velocity":[0.,0.]},"coordinateUnits":["m","m"],
            "time":0.,"dt":1.,"damping":0.,"inverseMass":{"diagonal":[1.,1.]},"forces":[1.,2.],
            "forceExpressions":[{"op":"sub","args":[mul(-100.,coord(0)),mul(20.,coord(1))]},
                {"op":"sub","args":[mul(-70.,coord(1)),mul(20.,coord(0))]}],
            "forceScale":[1.,1.],"stateScale":[1.,1.,1.,1.],"constraints":[]});
        let ordinary=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(ordinary["converged"],true);
        let det=101.*71.-400.;
        for (i,wanted) in [(71.-40.)/det,(202.-20.)/det].into_iter().enumerate(){
            assert!((ordinary["state"]["coordinates"][i].as_f64().unwrap()-wanted).abs()<1e-9);
            assert!((ordinary["state"]["velocity"][i].as_f64().unwrap()-wanted).abs()<1e-9);
        }
        assert!(ordinary["forceVerification"]["nonlinearCorrection"]["proposals"].as_u64().unwrap()>0);
        program["operation"]=json!("constrained-step-stage");
        let mut resumed=None;
        for _ in 0..16{
            let r=super::super::execute(&program,&input,&mut b,&c).unwrap();
            if r["state"]=="completed"{resumed=Some(r["solution"].clone());break;}
            assert!(r["solution"].is_null());
            assert!(!r["frontier"]["nonlinearCorrection"].is_null());
            input["frontier"]=serde_json::from_slice(&serde_json::to_vec(&r["frontier"]).unwrap()).unwrap();
        }
        assert_eq!(resumed,Some(ordinary));
        // A forged numerical frontier cannot change the equation authority.
        input["forces"][0]=json!(2.);
        assert!(super::super::execute(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn actual_nonlinear_force_iteration_reopens_the_same_step_without_publishing_a_trial(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut program=json!({"schema":"asterion.mechanics/1","operation":"constrained-step","numericPolicy":"strict-reference-v1",
            "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
            "forceSolve":{"maximumIterations":12,"residualTolerance":1e-10,"relaxation":0.5,"maximumForceIterationsPerStage":1}});
        let mut input=json!({"state":{"coordinates":[0.],"velocity":[0.]},"coordinateUnits":["m"],
            "time":0.,"dt":1.,"damping":0.,"inverseMass":{"diagonal":[1.]},"forces":[0.],
            "forceExpressions":[{"op":"sub","args":[2.,{"op":"coordinate","index":0}]}],"forceScale":[1.],"stateScale":[1.,1.],"constraints":[]});
        let full=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(full["state"]["coordinates"],json!([1.]));
        program["operation"]=json!("constrained-step-stage");
        let yielded=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(yielded["state"],"yielded");assert!(yielded["solution"].is_null());
        let frontier=serde_json::from_slice::<Value>(&serde_json::to_vec(&yielded["frontier"]).unwrap()).unwrap();
        input["frontier"]=frontier.clone();
        let recovered=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(recovered["state"],"completed");assert_eq!(recovered["solution"],full);
        input["forces"][0]=json!(1.);
        assert!(super::super::execute(&program,&input,&mut b,&c).err().unwrap().to_string().contains("E_BINDING"));
    }
}

#[cfg(test)]
mod future_d05_source_conflict{
    use super::*;

    #[test]
    fn actual_breathing_position_and_wind_force_cannot_average_a_third_hard_source()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,
            "maximumIterations":8,"residualTolerance":1e-8});
        let prescribed=|name:&str,target|json!({"id":name,"kind":"equal","compliance":0.,
            "residualScale":1.,"expression":{"op":"sub","args":[{"op":"coordinate","index":0},target]},
            "source":{"driver":"root-position","pin":{"namespace":name,"revision":"immutable-source"}}});
        let mut input=json!({"state":{"coordinates":[0.,0.],"velocity":[0.,0.]},"time":0.,"dt":0.125,
            "inverseMass":{"diagonal":[1.,1.]},"coordinateUnits":["m","m"],"forces":[0.,0.24],"damping":0.,
            "trajectory":{"interpolation":"linear"},
            "constraints":[prescribed("breathing-root",0.008),prescribed("third-source-root",0.03)]});
        let error=step(&program,&input,&mut b,&c).unwrap_err().to_string();
        assert!(error.starts_with("E_CONFLICT:"));
        assert!(error.contains("breathing-root")&&error.contains("third-source-root")&&error.contains("coordinate 0"));
        input["constraints"][1]=prescribed("compatible-third-source",0.008);
        let response=step(&program,&input,&mut b,&c)?;
        assert_eq!(response["converged"],true);
        assert!((response["state"]["coordinates"][0].as_f64().unwrap()-0.008).abs()<1e-12);
        assert!(response["state"]["coordinates"][1].as_f64().unwrap()>0.);
        Ok(())
    }
}
