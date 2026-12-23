//! Nonlinear periodic shooting against the actual coupled integration map.
//! A gauge helps locate a candidate; it never replaces the final seam check.
use super::{bytes,copy,dot,held,integration,real,size,vector,Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
use crate::operative::contracts::Rational;

pub(super) fn exact_float(value:&Value)->Result<f64>{
    let bits=value.as_str().filter(|v|v.len()==16&&v.bytes().all(|v|v.is_ascii_hexdigit()&&!v.is_ascii_uppercase()))
        .ok_or("E_TYPE: actual exact periodic binary64 checkpoint value")?;
    let value=f64::from_bits(u64::from_str_radix(bits,16)?);
    if !value.is_finite(){return Err("E_TYPE: finite actual periodic checkpoint value".into());}
    Ok(value)
}

pub(super) fn rational(value:&Value)->Result<Rational>{
    let fields=value.as_object().filter(|v|v.len()==2&&v.contains_key("numerator")&&v.contains_key("denominator")).ok_or("E_CLOCK: exact native rational clock fields")?;
    let numerator=fields["numerator"].as_i64().ok_or("E_CLOCK: signed exact native clock numerator")?;
    let denominator=fields["denominator"].as_u64().ok_or("E_CLOCK: exact native clock denominator")?;let result=Rational::new(numerator,denominator)?;
    if result.numerator!=numerator||result.denominator!=denominator{return Err("E_CLOCK: actual source clock must use reduced rational values".into());}Ok(result)
}
fn clock_duration(start:Rational,end:Rational)->Result<f64>{
    let numerator=i128::from(end.numerator).checked_mul(i128::from(start.denominator)).and_then(|v|v.checked_sub(i128::from(start.numerator).checked_mul(i128::from(end.denominator))?)).filter(|n|*n>0).ok_or("E_CLOCK: positive representable rational step interval")?;
    let denominator=u128::from(start.denominator)*u128::from(end.denominator);let(mut a,mut z)=(numerator as u128,denominator);while z!=0{let r=a%z;a=z;z=r;}
    let numerator=numerator/(a as i128);let denominator=denominator/a;
    // This is the same explicit rational-to-binary64 projection as the native
    // expression bridge; it does not silently compare against a decimal clock.
    let duration=numerator as f64/denominator as f64;if !duration.is_finite()||duration<=0.{return Err("E_CLOCK: numerical projection of source interval".into());}Ok(duration)
}
pub(super) fn validate_step_clock(input:&Value)->Result<()>{
    let Some(source)=input.get("clock")else{return Ok(());};if source["units"]!="s"{return Err("E_CLOCK: exact mechanical clock units".into());}
    let start=rational(&source["start"])?;let end=rational(&source["end"])?;
    if real(&input["time"])?!=start.numerator as f64/start.denominator as f64||real(&input["dt"])?!=clock_duration(start,end)?{
        return Err("E_CLOCK: retained numerical start/dt is not the actual exact source clock projection".into());}Ok(())
}
pub(super) fn clock_projection(start:&Value,end:&Value)->Result<(f64,f64)>{let start=rational(start)?;let end=rational(end)?;
    Ok((start.numerator as f64/start.denominator as f64,clock_duration(start,end)?))}

fn eliminate_column(matrix:&mut[f64],right:&mut[f64],n:usize,column:usize,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(u64::try_from(n.checked_mul(n).ok_or("E_LIMIT: periodic Newton elimination")?)?,c)?;
    let mut pivot=column;for row in column+1..n{if matrix[row*n+column].abs()>matrix[pivot*n+column].abs(){pivot=row;}}
    let scale=matrix[pivot*n..(pivot+1)*n].iter().map(|value|value.abs()).fold(0.,f64::max);
    if scale==0.||matrix[pivot*n+column].abs()<=tolerance*scale{return Err("E_NUMERIC: periodic Jacobian is singular or ill-conditioned".into());}
    if pivot!=column{for item in 0..n{matrix.swap(column*n+item,pivot*n+item);}right.swap(column,pivot);}
    for row in column+1..n{
        let multiplier=matrix[row*n+column]/matrix[column*n+column];
        for item in column+1..n{let next=matrix[row*n+item]-multiplier*matrix[column*n+item];matrix[row*n+item]=next;
            if !next.is_finite(){return Err("E_NUMERIC: periodic Newton elimination overflow".into());}}
        matrix[row*n+column]=0.;let next=right[row]-multiplier*right[column];right[row]=next;
        if !next.is_finite(){return Err("E_NUMERIC: periodic right-hand side overflow".into());}
    }
    Ok(())
}
fn back_substitute_row(matrix:&[f64],right:&mut[f64],n:usize,row:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(u64::try_from(n-row)?,c)?;
    let mut value=right[row];
    for column in row+1..n{value-=matrix[row*n+column]*right[column];}
    right[row]=value/matrix[row*n+row];
    if !right[row].is_finite(){return Err("E_NUMERIC: periodic Newton solution overflow".into());}
    Ok(())
}
pub(super) fn eliminate(matrix:&mut[f64],right:&mut[f64],n:usize,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for column in 0..n{eliminate_column(matrix,right,n,column,tolerance,b,c)?;}
    for row in (0..n).rev(){back_substitute_row(matrix,right,n,row,b,c)?;}
    Ok(())
}

#[path="owned_mechanics_shooting_journal.rs"]mod newton_journal;
#[path="owned_mechanics_rotation_seam.rs"]mod rotation_seam;
#[path="owned_mechanics_multiple_shooting.rs"]mod multiple_shooting;
#[path="owned_mechanics_hybrid_pattern.rs"]mod hybrid_pattern;
#[path="owned_mechanics_matrix_free.rs"]mod matrix_free;

struct Schedule<'a>{program:&'a Value,steps:&'a[Value],inputs:&'a Value,n:usize,scale:&'a[f64],fixed:Vec<(usize,f64)>,start_time:f64,clocks:Option<Vec<(f64,f64)>>,hybrid:bool,windings:rotation_seam::Windings<'a>}
impl Schedule<'_>{
    fn single(&self,sample:usize,current:&[f64],time:f64,retain:bool,b:&mut Budget,c:&AtomicBool)->Result<(Value,f64)>{
        b.charge(1,c)?;
        let definition=self.steps.get(sample).ok_or("E_SCOPE: actual periodic replay interval")?;
        let mut input=copy(definition,b,c)?;if !input.is_object(){return Err("E_TYPE: actual periodic step definition".into());}
        let count=definition["constraints"].as_array().ok_or("E_TYPE: actual cycle constraints")?.len();
        b.reserve(bytes(current.len().checked_add(count).ok_or("E_LIMIT: periodic state record")?,80)?.checked_add(8192).ok_or("E_LIMIT: periodic state input")?)?;
        input["state"]=json!({"coordinates":&current[..self.n],"velocity":&current[self.n..],"multipliers":vec![0.;count]});
        let actual_time=self.clocks.as_ref().map_or(time,|clocks|clocks[sample].0);
        if let Some(declared)=input.get("time"){if real(declared)?!=actual_time{return Err("E_CLOCK: actual step time disagrees with its admitted exact source clock".into());}}else{input["time"]=json!(actual_time);}
        if input.get("stateScale").is_none(){b.reserve(bytes(self.scale.len(),64)?.checked_add(1024).ok_or("E_LIMIT: periodic scales")?)?;input["stateScale"]=json!(self.scale);}
        if input.get("forceScale").is_none(){if let Some(source)=self.inputs.get("forceScale"){input["forceScale"]=copy(source,b,c)?;}}
        let dt=real(&input["dt"])?;if self.clocks.as_ref().is_some_and(|clocks|clocks[sample].1!=dt){return Err("E_CLOCK: numerical step differs from the actual rational source interval".into());}
        let next=actual_time+dt;if dt<=0.||!next.is_finite()||next<=actual_time{return Err("E_CLOCK: representable increasing actual cycle time".into());}
        let response=if self.hybrid&&super::optional(&input,"discoverContactImpact").is_some(){
            if !retain{return Err("E_INVARIANT: exact hybrid cycle cannot substitute an unverified trial for an event flight".into());}
            super::affine_impact::solve(self.program,&input,b,c)?
        }else if self.hybrid&&retain&&self.program["shooting"]["allowBoundedInwardEventCycle"]==true&&
            super::affine_impact::admits_bounded_event_policy(self.program)?{
            integration::bounded_hybrid_window(self.program,&input,b,c)?
        }else if retain{integration::step(self.program,&input,b,c)?}else{integration::trial(self.program,&input,b,c)?};
        Ok((response,next))
    }
    fn integrate(&self,state:&[f64],retain:bool,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Vec<Value>,bool)>{
        let baseline=b.live_bytes;
        let result=(||->Result<_>{
            b.reserve(bytes(state.len(),8)?.checked_add(if retain{bytes(self.steps.len(),std::mem::size_of::<Value>())?}else{0}).ok_or("E_LIMIT: periodic state/history admission")?)?;
            let mut current=state.to_vec();let mut history=Vec::new();if retain{history.try_reserve_exact(self.steps.len())?;}let mut time=self.start_time;let mut all_converged=true;
            for sample in 0..self.steps.len(){let live=b.live_bytes;
                let(response,next)=self.single(sample,&current,time,retain,b,c)?;
                let coordinates=response["state"]["coordinates"].as_array().ok_or("E_INVARIANT: actual integrated coordinates")?;
                let velocity=response["state"]["velocity"].as_array().ok_or("E_INVARIANT: actual integrated velocity")?;
                if coordinates.len()!=self.n||velocity.len()!=self.n{return Err("E_INVARIANT: cycle changed its actual phase space".into());}
                for(index,value)in coordinates.iter().chain(velocity).enumerate(){b.charge(1,c)?;current[index]=real(value)?;}
                // A finite unresolved substep is still an actual candidate.
                // Shooting may explore its residual, while final acceptance
                // separately requires every retained coupled solve to close.
                if response["converged"]!=true{all_converged=false;}
                time=next;
                // Input and typed step scratch have been dropped. The actual
                // retained response is admitted before adding its stage index.
                b.live_bytes=live;
                if retain{let amount=held(&response,b,c)?;b.reserve(amount.checked_add(512).ok_or("E_LIMIT: retained periodic frame")?)?;let mut response=response;response["step"]=json!(sample);history.push(response);}else{drop(response);}
            }Ok((current,history,all_converged))
        })();
        b.live_bytes=baseline;
        if let Ok((state,history,_))=&result{b.reserve(bytes(state.capacity(),8)?.checked_add(bytes(history.capacity(),std::mem::size_of::<Value>())?).ok_or("E_LIMIT: periodic retained output")?)?;
            for frame in history{let amount=held(frame,b,c)?;b.reserve(amount)?;}}
        result
    }
    fn phase_error(&self,state:&[f64],returned:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        b.reserve(bytes(state.len(),8)?)?;
        let mut error=Vec::new();error.try_reserve_exact(state.len())?;
        for(i,((returned,initial),scale))in returned.iter().zip(state).zip(self.scale).enumerate(){
            b.charge(2,c)?;let target=self.windings.get(&i).map_or(0.,|winding|winding.target());
            let value=(returned-initial-target)/scale;
            if !value.is_finite(){return Err("E_NUMERIC: actual cycle residual overflow".into());}error.push(value);
        }
        for(index,value)in &self.fixed{
            error[*index]=(state[*index]-value)/self.scale[*index];
            if !error[*index].is_finite(){return Err("E_NUMERIC: actual fixed phase-space residual".into());}
        }
        Ok(error)
    }
    fn residual(&self,state:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        let before=b.live_bytes;
        let result=(||->Result<_>{let(returned,_,_)=self.integrate(state,false,b,c)?;self.phase_error(state,&returned,b,c)})();
        b.live_bytes=before;if let Ok(value)=&result{b.reserve(bytes(value.capacity(),8)?)?;}result
    }

}

// Rebind every retained flight, not just the two ends of an aggregate.
fn same_phase(left:&Value,right:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let row=|value:&Value|value.as_array().is_some_and(|v|v.len()==n);
    if !row(left)||!row(right){return Err("E_BINDING: complete exact hybrid phase vectors".into());}
    for i in 0..n{
        b.charge(16,c)?;
        if real(&left[i])?.to_bits()!=real(&right[i])?.to_bits(){
            return Err("E_BINDING: restored native hybrid flight changes its exact phase incidence".into());
        }
    }
    Ok(())
}

fn bind_retained_hybrid(frame:&Value,definition:&Value,previous:Option<&Value>,initial:&[f64],n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let original=&definition["clock"];
    let path_kind=match definition["trajectory"]["interpolation"].as_str(){
        Some("linear")=>"linear-coordinate",Some("cubic-hermite")=>"cubic-hermite-coordinate",
        _=>return Err("E_BINDING: original hybrid step must retain its actual path interpolation".into()),
    };
    let start=rational(&original["start"])?;
    let finish=rational(&original["end"])?;
    let cells=match super::optional(frame,"segmentFrames"){
        Some(value)=>value.as_array().filter(|frames|!frames.is_empty()).ok_or("E_BINDING: nonempty restored hybrid flight partition")?.as_slice(),
        None=>std::slice::from_ref(frame),
    };
    let mut cursor=start;
    let mut prior:Option<&Value>=None;
    let mut all_cells_converged=true;
    for (i,cell) in cells.iter().enumerate(){
        b.charge(256,c)?;
        let integration=&cell["integration"];
        let clock=&integration["sourceClock"];
        let proof=&cell["continuousVerification"];
        let path=&proof["path"];
        let end=rational(&clock["end"])?;
        let dt=clock_duration(cursor,end)?;
        let time=cursor.numerator as f64/cursor.denominator as f64;
        let converged=cell["converged"].as_bool().ok_or("E_BINDING: actual restored hybrid flight completion decision")?;
        if real(&integration["startTime"])?!=time||real(&integration["dt"])?!=dt
            ||real(&integration["endTime"])?!=time+dt||real(&path["startTime"])?!=time||real(&path["dt"])?!=dt
            ||path["kind"]!=path_kind||path["parameter"]!=json!([0.,1.]){
            return Err("E_BINDING: restored flight loses its original rational-to-native path clock".into());
        }
        if converged&&(proof["state"]!="proved"||proof["coverageComplete"]!=true
            ||cell["forceVerification"]["state"]!="converged"){
            return Err("E_BINDING: restored converged hybrid flight is missing its independent force or continuous proof".into());
        }
        all_cells_converged&=converged;
        let last=i+1==cells.len();
        let impulse=&integration["initialContactImpact"];
        let terminal=&integration["terminalContactImpact"];
        if clock["units"]!="s"||rational(&clock["start"])?!=cursor||(!last&&!terminal.is_null())||last&&end!=finish{
            return Err("E_BINDING: restored flights must partition the exact hybrid step in order".into());
        }
        if let Some(old)=prior{
            let old_path=&old["continuousVerification"]["path"];
            let bounded=&old["integration"]["boundedInwardEvent"];
            let correct_clock=if bounded.is_null(){
                integration["discoveredImpactClock"]==clock["start"]&&integration["incomingBoundedInwardEvent"].is_null()
            }else{
                bounded["schema"]=="asterion.native-executed-bounded-inward-event/1"&&
                bounded["executionClock"]==clock["start"]&&bounded["executionClockIsPhysicalRoot"]==false&&
                bounded["incomingContinuousCollisionAndConstraintProof"]==true&&
                integration["incomingBoundedInwardEvent"]==*bounded&&
                integration["discoveredImpactClock"].is_null()&&
                integration["discoveredImpactExecutionClock"]==clock["start"]&&bounded["representativeImpulse"]==*impulse
            };
            if old["integration"]["discoveredImpactSourceClock"]!=old["integration"]["sourceClock"]
                ||!correct_clock
                ||impulse["originalClock"]!=clock["start"]||impulse["trajectoryStartsWithPostImpactState"]!=true
                ||impulse["state"]!="independently-observed-native-initial-normal-impulse"{
                return Err("E_BINDING: restored interior flight has no corresponding exact observed boundary jump".into());
            }
            same_phase(&path["startCoordinates"],&old_path["endCoordinates"],n,b,c)?;
            same_phase(&impulse["originalVelocity"],&old_path["endVelocity"],n,b,c)?;
            same_phase(&impulse["actualPostImpactVelocity"],&path["startVelocity"],n,b,c)?;
        }else{
            if !impulse.is_null(){return Err("E_BINDING: restored first flight reapplies an entry boundary impulse".into());}
            if let Some(old)=previous{
                same_phase(&path["startCoordinates"],&old["state"]["coordinates"],n,b,c)?;
                same_phase(&path["startVelocity"],&old["state"]["velocity"],n,b,c)?;
            }else{
                if ["startCoordinates","startVelocity"].into_iter().any(|key|
                    path[key].as_array().is_none_or(|v|v.len()!=n)){
                    return Err("E_BINDING: restored hybrid flight changes the original phase extent".into());
                }
                for (axis,(&q,&v)) in initial[..n].iter().zip(&initial[n..]).enumerate(){
                    b.charge(32,c)?;
                    if real(&path["startCoordinates"][axis])?.to_bits()!=q.to_bits()
                        ||real(&path["startVelocity"][axis])?.to_bits()!=v.to_bits(){
                        return Err("E_BINDING: restored hybrid flight changes its fixed original phase".into());
                    }
                }
            }
        }
        same_phase(&path["endCoordinates"],&cell["state"]["coordinates"],n,b,c)?;
        same_phase(&path["endVelocity"],&cell["state"]["velocity"],n,b,c)?;
        if last{
            let out=if terminal.is_null(){&path["endVelocity"]}else{
                if terminal["terminalFlightBoundary"]!=true||terminal["trajectoryStartsWithPostImpactState"]!=false
                    ||terminal["state"]!="independently-observed-native-initial-normal-impulse"||terminal["originalClock"]!=clock["end"]
                    ||integration["discoveredImpactSourceClock"]!=*clock{
                    return Err("E_BINDING: restored terminal jump changes the exact flight boundary".into());
                }
                same_phase(&terminal["originalVelocity"],&path["endVelocity"],n,b,c)?;
                &terminal["actualPostImpactVelocity"]
            };
            if frame["integration"]["sourceClock"]!=*clock
                ||frame["integration"]["terminalContactImpact"].is_null()!=terminal.is_null()
                ||frame["converged"]!=cell["converged"]||frame["converged"]!=all_cells_converged
                ||frame["continuousVerification"]["state"]!=proof["state"]
                ||frame["forceVerification"]["state"]!=cell["forceVerification"]["state"]{
                return Err("E_BINDING: restored hybrid aggregate disagrees with its final flight".into());
            }
            if !terminal.is_null(){
                let aggregate=&frame["integration"]["terminalContactImpact"];
                for key in ["originalClock","terminalFlightBoundary","trajectoryStartsWithPostImpactState","state"]{
                    if aggregate[key]!=terminal[key]{
                        return Err("E_BINDING: restored aggregate changed its exact terminal jump".into());
                    }
                }
                same_phase(&aggregate["originalVelocity"],&terminal["originalVelocity"],n,b,c)?;
                same_phase(&aggregate["actualPostImpactVelocity"],out,n,b,c)?;
            }
            same_phase(&path["endCoordinates"],&frame["state"]["coordinates"],n,b,c)?;
            same_phase(out,&frame["state"]["velocity"],n,b,c)?;
        }
        cursor=end;prior=Some(cell);
    }
    Ok(())
}

pub(super) fn solve(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    shooting(program,inputs,false,b,c)
}
pub(super) fn stage(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    shooting(program,inputs,true,b,c)
}
fn shooting(program:&Value,inputs:&Value,staged:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=inputs["initial"]["coordinates"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: periodic native coordinates")?;
    let n=rows.len();let variables=n.checked_mul(2).ok_or("E_LIMIT: periodic phase space")?;b.charge(variables as u64,c)?;
    b.reserve(bytes(variables,8)?)?;let mut initial=Vec::new();initial.try_reserve_exact(variables)?;
    for key in ["coordinates","velocity"]{let source=inputs["initial"][key].as_array().filter(|rows|rows.len()==n).ok_or("E_TYPE: actual periodic phase-space extent")?;for item in source{initial.push(real(item)?);}}
    let steps=inputs["steps"].as_array().filter(|steps|!steps.is_empty()).ok_or("E_TYPE: actual complete cycle schedule")?;
    let settings=&program["shooting"];
    let mut hybrid=false;
    for step in steps{
        b.charge(4,c)?;
        if super::optional(step,"initialContactImpact").is_some()||super::optional(step,"contactImpactBoundary").is_some(){
            return Err("E_SCOPE: one-shot normal impulses cannot enter repeating native shooting".into());
        }
        hybrid|=super::optional(step,"discoverContactImpact").is_some();
    }
    if hybrid&&settings["allowExactHybridCycle"]!=true{
        return Err("E_SCOPE: exact repeating automatic impact replay needs an explicit native hybrid cycle grant".into());
    }
let tolerance=real(&settings["residualTolerance"])?;let difference=real(&settings["differenceStep"])?;
    let pivot=real(&settings["pivotTolerance"])?;let iterations=size(&settings["maximumIterations"])?;let searches=size(&settings["maximumLineSearch"])?;
    if tolerance<=0.||difference<=0.||pivot<=0.||pivot>=1.||iterations==0||searches==0{return Err("E_TYPE: explicit periodic solve policy".into());}
    let scale=vector(&inputs["stateScale"],variables,b)?;if scale.iter().any(|value|*value<=0.){return Err("E_TYPE: positive actual phase-space residual scales".into());}
    let fixed=inputs["fixed"].as_array().ok_or("E_TYPE: actual periodic gauges")?;b.reserve(bytes(fixed.len(),160)?)?;let mut fixed_values=Vec::new();fixed_values.try_reserve_exact(fixed.len())?;let mut unique=BTreeSet::new();
    for boundary in fixed{b.charge(1,c)?;let index=size(&boundary["index"])?;let value=real(&boundary["value"])?;if index>=variables||!unique.insert(index){return Err("E_TYPE: actual periodic boundary identity".into());}fixed_values.push((index,value));}
    let start_time=inputs.get("time").map(real).transpose()?.unwrap_or(0.);
    let clocks=if steps.iter().any(|step|step.get("clock").is_some()){
        b.reserve(bytes(steps.len(),std::mem::size_of::<(f64,f64)>())?)?;let mut result=Vec::new();result.try_reserve_exact(steps.len())?;let mut previous=None;
        for definition in steps{b.charge(32,c)?;let source=&definition["clock"];if source["units"]!="s"{return Err("E_CLOCK: every exact step clock must declare seconds".into());}
            let start=rational(&source["start"])?;let end=rational(&source["end"])?;if previous.is_some_and(|last|last!=start){return Err("E_CLOCK: exact source schedule has a gap or overlap".into());}
            let numeric=start.numerator as f64/start.denominator as f64;if !numeric.is_finite()||result.is_empty()&&numeric!=start_time{return Err("E_CLOCK: exact source origin differs from the actual initial time".into());}
            let duration=clock_duration(start,end)?;if real(&definition["dt"])?!=duration{return Err("E_CLOCK: actual numerical dt is not the source rational interval projection".into());}
            if definition.get("time").is_some_and(|value|value.as_f64()!=Some(numeric)){return Err("E_CLOCK: step time is not the source rational start projection".into());}
            result.push((numeric,duration));previous=Some(end);
        }Some(result)
    }else{None};
    let windings=rotation_seam::read(steps,n,program,b,c)?;
    if hybrid&&(clocks.is_none()||!windings.is_empty()){
        return Err("E_SCOPE: exact repeating impact replay requires a complete rational clock and Euclidean phase-space seam".into());
    }
    let derived_elastic=settings["deriveElasticAffineOrbitSeed"]==true;
    let pattern=hybrid_pattern::Policy::read(settings)?;
    if pattern.is_none()&&super::optional(&inputs["frontier"],"hybridPatternFrontier").is_some(){
        return Err("E_BINDING: no signed native hybrid search authority for this resumed checkpoint".into());
    }
    if pattern.is_some()&&(!hybrid||derived_elastic){
        return Err("E_SCOPE: signed hybrid pattern search requires actual repeating impacts and no competing seed authority".into());
    }
    if derived_elastic{
        if !hybrid||n!=1||steps.len()!=1{
            return Err("E_SCOPE: elastic candidate derivation needs one signed scalar hybrid source window".into());
        }
        let candidate=super::affine_impact::elastic_orbit_seed(program,&steps[0],b,c)?;
        if fixed_values.iter().any(|&(i,value)|candidate[i]!=value){
            return Err("E_BINDING: independently derived elastic phase conflicts with an actual fixed phase coordinate".into());
        }
        initial.copy_from_slice(&candidate);
    }
    if let Some(seed)=settings.get("linearHarmonicSeed"){
        if hybrid||!windings.is_empty()||clocks.is_none(){
            return Err("E_SCOPE: measured harmonic preconditioning needs the exact Euclidean nonhybrid source cycle".into());
        }
        if !staged||inputs["frontier"].is_null(){
            super::harmonic_seed::propose(seed,steps,&fixed_values,&scale,&mut initial,b,c)?;
        }
    }
    b.charge(u64::try_from(fixed_values.len())?.checked_mul(u64::from(usize::BITS))
        .ok_or("E_LIMIT: actual signed phase gauge ordering")?,c)?;
    fixed_values.sort_unstable_by_key(|row|row.0);
    let schedule=Schedule{program,steps,inputs,n,scale:&scale,fixed:fixed_values,start_time,clocks,hybrid,windings};
    let replay_binding=if staged&&hybrid{Some(integration::journal_digest(program,inputs,b,c)?)}else{None};
    if let Some(policy)=&pattern{
        let frontier=&inputs["frontier"];
        let search=super::optional(frontier,"hybridPatternFrontier");
        if !staged||frontier.is_null()||search.is_some(){
            if search.is_some()&&(!staged||frontier["schema"]!="asterion.native-periodic-shooting-frontier/1"
                ||frontier["hybridReplayBinding"].as_str()!=replay_binding.as_deref()||
                frontier["finalize"]!=false||!frontier["replay"].is_null()||!frontier["newton"].is_null()
                ||!frontier["multipleShooting"].is_null()||!frontier["multipleShootingFrontier"].is_null()){
                return Err("E_BINDING: a resumable hybrid phase search cannot masquerade as a final replay".into());
            }
            let limit=if staged{policy.stage_probes}else{None};
            match hybrid_pattern::select(policy,&schedule,&initial,search.unwrap_or(&Value::Null),limit,b,c)?{
                hybrid_pattern::Progress::Candidate(retained)=>{
                    let released=bytes(initial.capacity(),8)?;
                    initial=retained;b.release(released);
                    if staged&&!frontier.is_null(){
                        b.reserve(bytes(variables,96)?.checked_add(8192).ok_or("E_LIMIT: exact hybrid replay frontier")?)?;
                        return Ok(json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
                            "candidateBits":initial.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>(),
                            "trace":[],"finalize":true,"hybridReplayBinding":replay_binding,"replay":null},"solution":null}));
                    }
                },
                hybrid_pattern::Progress::Yielded(search)=>{
                    b.reserve(8192)?;
                    return Ok(json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
                        "hybridPatternFrontier":search,"trace":[],"finalize":false,"hybridReplayBinding":replay_binding,
                        "replay":null},"solution":null}));
                }
            }
        }
    }
    let allow_boundary=multiple_shooting::allowed(settings)?;
    let krylov=matrix_free::Policy::read(settings)?;
    if hybrid&&krylov.is_some(){return Err("E_SCOPE: a smooth matrix-free derivative cannot replace exact hybrid event replay".into());}
    let krylov_binding=if staged&&krylov.is_some(){Some(integration::journal_digest(program,inputs,b,c)?)}else{None};
    if staged&&!inputs["frontier"].is_null()&&
        inputs["frontier"]["matrixFreePhaseBinding"].as_str()!=krylov_binding.as_deref(){
        return Err("E_BINDING: matrix-free phase frontier no longer matches the exact signed source and solver".into());
    }
    let trial_steps=super::optional(settings,"maximumTrialStepsPerStage").map(size).transpose()?;
    if trial_steps==Some(0){return Err("E_TYPE: positive native trial step checkpoint budget".into());}
    b.reserve(bytes(iterations,std::mem::size_of::<(usize,f64)>())?)?;let mut trace=Vec::new();trace.try_reserve_exact(iterations)?;
    let mut finalize=hybrid;
    if staged&&!inputs["frontier"].is_null(){
        let frontier=&inputs["frontier"];
        if frontier["schema"]!="asterion.native-periodic-shooting-frontier/1"{return Err("E_TYPE: actual periodic frontier".into());}
        finalize=frontier["finalize"].as_bool().ok_or("E_TYPE: explicit periodic final replay decision")?;
        let rows=frontier["trace"].as_array().filter(|v|v.len()<=iterations&&(hybrid||!v.is_empty()||
            trial_steps.is_some()&&!frontier["newton"].is_null()&&!finalize))
            .ok_or("E_TYPE: bounded periodic iteration history")?;
        if !frontier["newton"].is_null()&&(finalize||trial_steps.is_none()||krylov.is_some()||!frontier["replay"].is_null()){
            return Err("E_SCOPE: unfinished native Newton checkpoint cannot masquerade as final replay".into());
        }
        if rows.len()==iterations&&!finalize{return Err("E_SCOPE: periodic iteration grant exhausted".into());}
        if hybrid&&(frontier["hybridReplayBinding"].as_str()!=replay_binding.as_deref()
            ||!finalize||!rows.is_empty()||!frontier["newton"].is_null()||
            (!allow_boundary&&(!frontier["multipleShooting"].is_null()||!frontier["multipleShootingFrontier"].is_null()))||
            !frontier["hybridPatternFrontier"].is_null()){
            return Err("E_BINDING: exact hybrid replay cannot restore a smooth Newton frontier".into());
        }
        for (index,row) in rows.iter().enumerate(){
            b.charge(4,c)?;
            if size(&row["iteration"])?!=index{return Err("E_SCOPE: exact ordered periodic iteration history".into());}
            let residual=exact_float(&row["residualBits"])?;
            if residual<0.{return Err("E_TYPE: nonnegative actual periodic residual".into());}
            trace.push((index,residual));
        }
        let candidate=frontier["candidateBits"].as_array().filter(|v|v.len()==variables).ok_or("E_SHAPE: exact retained periodic phase space")?;
        for (i,value) in candidate.iter().enumerate(){
            b.charge(16,c)?;
            let decoded=exact_float(value)?;
            if hybrid{
                if allow_boundary&&!frontier["multipleShooting"].is_null(){
                    let receipt=&frontier["multipleShooting"];
                    if receipt["state"]!="independent-hybrid-periodic-boundary-seed-found"||
                        receipt["seedBits"].as_array()!=Some(candidate)||
                        schedule.fixed.iter().any(|&(index,pin)|index==i&&pin.to_bits()!=decoded.to_bits()){
                        return Err("E_BINDING: hybrid boundary seed no longer matches the retained phase and signed gauges".into());
                    }
                }else if let Some(policy)=&pattern{
                    if !policy.admitted(&schedule,&initial,i,decoded){
                        return Err("E_BINDING: restored hybrid search candidate outside the signed native phase extent".into());
                    }
                }else if initial[i].to_bits()!=decoded.to_bits(){
                    return Err("E_BINDING: restored exact hybrid replay changed its native initial phase state".into());
                }
            }
            initial[i]=decoded;
        }
    }
    if staged&&hybrid&&inputs["frontier"].is_null(){
        b.reserve(bytes(variables,96)?.checked_add(8192).ok_or("E_LIMIT: exact hybrid replay frontier")?)?;
        return Ok(json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
            "candidateBits":initial.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>(),
            "trace":[],
            "finalize":true,"hybridReplayBinding":replay_binding,"replay":null},"solution":null}));
    }
    if staged&&!finalize&&krylov.is_none(){
        if let Some(step_limit)=trial_steps{
            return newton_journal::stage(&schedule,&initial,&mut trace,settings,step_limit,&inputs["frontier"]["newton"],b,c);
        }
    }
    let from=trace.len();
    let until=if hybrid{from}else if !staged{iterations}else if finalize{from}else{(from+1).min(iterations)};
    for iteration in from..until{let before=b.live_bytes;
        let updated=(||->Result<Option<Vec<f64>>>{
            let mut remaining=if staged&&krylov.is_some(){trial_steps.map(|steps|steps/schedule.steps.len())}else{None};
            let mut evaluate=|candidate:&[f64],b:&mut Budget|->Result<Option<Vec<f64>>>{
                if let Some(count)=&mut remaining{
                    if *count==0{return Err("E_LIMIT: signed residual budget cannot complete this matrix-free stage".into());}
                    *count-=1;
                }
                schedule.residual(candidate,b,c).map(Some)
            };
            let Some(error)=evaluate(&initial,b)?else{
                return Err("E_LIMIT: signed matrix-free phase stage must admit at least one actual complete residual replay".into());
            };
            let maximum=error.iter().map(|value|value.abs()).fold(0.,f64::max);
            trace.push((iteration,maximum));if maximum<=tolerance{return Ok(None);}
            let change=if let Some(policy)=&krylov{
                let Some(change)=matrix_free::correction(policy,&initial,&scale,&error,difference,pivot,&mut evaluate,b,c)?else{
                    return Ok(None);
                };
                change
            }else{
                let matrix_count=variables.checked_mul(variables).ok_or("E_LIMIT: periodic Jacobian extent")?;
                b.reserve(bytes(matrix_count,8)?)?;let mut jacobian=vec![0.;matrix_count];
                for column in 0..variables{b.charge(variables as u64,c)?;let temporary=b.live_bytes;
                    let derivative=(||->Result<Vec<f64>>{
                        let delta=difference*scale[column].max(initial[column].abs());if !delta.is_finite()||delta<=0.||initial[column]+delta==initial[column]||initial[column]-delta==initial[column]{return Err("E_NUMERIC: periodic difference step cannot resolve the actual state".into());}
                        b.reserve(bytes(variables,24)?)?;let mut high=initial.clone();let mut low=initial.clone();high[column]+=delta;low[column]-=delta;
                        if !high[column].is_finite()||!low[column].is_finite(){return Err("E_NUMERIC: periodic difference state overflow".into());}
                        let plus=schedule.residual(&high,b,c)?;let minus=schedule.residual(&low,b,c)?;let mut result=Vec::new();result.try_reserve_exact(variables)?;
                        for row in 0..variables{b.charge(2,c)?;let value=(plus[row]-minus[row])/(2.*delta);if !value.is_finite(){return Err("E_NUMERIC: actual periodic Jacobian entry".into());}result.push(value);}Ok(result)
                    })()?;
                    for(row,value)in derivative.iter().copied().enumerate(){jacobian[row*variables+column]=value;}drop(derivative);b.live_bytes=temporary;
                }
                b.reserve(bytes(variables,8)?)?;let mut change=error.iter().map(|value|-value).collect::<Vec<_>>();
                if let Err(error)=eliminate(&mut jacobian,&mut change,variables,pivot,b,c){
                    if allow_boundary&&error.to_string().starts_with("E_NUMERIC: periodic Jacobian is singular"){return Ok(None);}
                    return Err(error);
                }
                change
            };
            b.charge(variables as u64,c)?;let previous=dot(&error,&error)?;let mut fraction=1.;
            for _ in 0..searches{b.charge(1,c)?;let temporary=b.live_bytes;
                let proposal=(||->Result<_>{b.reserve(bytes(variables,8)?)?;let proposal=initial.iter().zip(&change).map(|(value,change)|value+fraction*change).collect::<Vec<_>>();if proposal.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: periodic candidate state overflow".into());}
                    let candidate=evaluate(&proposal,b)?.ok_or("E_LIMIT: actual signed staged residual budget exhausted before line-search verification")?;
                    b.charge(variables as u64,c)?;Ok((proposal,dot(&candidate,&candidate)?))})();
                b.live_bytes=temporary;let(proposal,error)=proposal?;if error<previous{b.reserve(bytes(proposal.capacity(),8)?)?;return Ok(Some(proposal));}drop(proposal);fraction*=0.5;
            }Ok(None)
        })()?;
        b.live_bytes=before;
        if let Some(value)=updated{let old=bytes(initial.capacity(),8)?;drop(initial);b.release(old);b.reserve(bytes(value.capacity(),8)?)?;initial=value;}
        else{finalize=true;break;}
    }
    if staged&&from!=until{
        // A Newton candidate is not an accepted set of seam observations.
        b.reserve(bytes(variables,96)?.checked_add(bytes(trace.len(),1024)?).and_then(|v|v.checked_add(8192))
            .ok_or("E_LIMIT: retained periodic shooting frontier")?)?;
        return Ok(json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
            "candidateBits":initial.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>(),
            "trace":trace.iter().map(|(iteration,maximum)|json!({"iteration":iteration,"residualBits":format!("{:016x}",maximum.to_bits())}))
                .collect::<Vec<_>>(),"finalize":finalize||trace.len()==iterations,"replay":null,"matrixFreePhaseBinding":krylov_binding},"solution":null}));
    }
    static EMPTY_BOUNDARY:Value=Value::Null;
    let restored_boundary=if staged{&inputs["frontier"]["multipleShooting"]}else{&EMPTY_BOUNDARY};
    let mut boundary_receipt=if restored_boundary.is_null(){Value::Null}else{copy(restored_boundary,b,c)?};
    let boundary_frontier=if staged{super::optional(&inputs["frontier"],"multipleShootingFrontier")}else{None};
    if boundary_frontier.is_some()&&(!allow_boundary||!finalize||!inputs["frontier"]["replay"].is_null()||!boundary_receipt.is_null()){
        return Err("E_BINDING: an unfinished multiple-shooting frontier cannot masquerade as final replay".into());
    }
    if allow_boundary&&boundary_receipt.is_null()&&(!staged||inputs["frontier"]["replay"].is_null()){
        let boundary=if staged{multiple_shooting::run(&schedule,settings,&initial,boundary_frontier,true,b,c)?}
        else{match multiple_shooting::try_close(&schedule,settings,&initial,b,c)?{
            Some((seed,receipt))=>multiple_shooting::Progress::Seed(seed,receipt),
            None=>multiple_shooting::Progress::Unresolved,
        }};
        match boundary{
            multiple_shooting::Progress::Seed(candidate,receipt)=>{
                let retained=bytes(initial.capacity(),8)?;drop(initial);b.release(retained);
                initial=candidate;boundary_receipt=receipt;
            },
            multiple_shooting::Progress::Yielded(frontier)=>{
                b.reserve(bytes(variables,96)?.checked_add(bytes(trace.len(),1024)?).and_then(|v|v.checked_add(8192))
                    .ok_or("E_LIMIT: actual retained periodic boundary checkpoint owner")?)?;
                return Ok(json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
                    "candidateBits":initial.iter().map(|value|format!("{:016x}",value.to_bits())).collect::<Vec<_>>(),
                    "trace":inputs["frontier"]["trace"],"finalize":true,"replay":null,"multipleShootingFrontier":frontier,
                    "matrixFreePhaseBinding":krylov_binding,"hybridReplayBinding":replay_binding},
                    "solution":null}));
            },
            multiple_shooting::Progress::Unresolved=>{},
        }
    }
    let(final_state,history,steps_converged,error)=if staged{
        let restored=&inputs["frontier"]["replay"];
        b.reserve(bytes(variables,8)?)?;
        let mut current=initial.clone();let mut time=start_time;let mut frames=Vec::new();
        if !restored.is_null(){
            let input=restored["currentBits"].as_array().filter(|v|v.len()==variables).ok_or("E_SHAPE: actual journaled periodic replay coordinates")?;
            for (i,v) in input.iter().enumerate(){b.charge(16,c)?;current[i]=exact_float(v)?;}
            time=exact_float(&restored["timeBits"])?;
            let previous=restored["frames"].as_array().filter(|v|!v.is_empty()&&v.len()<=steps.len())
                .ok_or("E_SHAPE: actual periodic replay history length")?;
            b.reserve(bytes(previous.len(),std::mem::size_of::<Value>())?)?;
            frames.try_reserve_exact(previous.len())?;
            for (index,frame) in previous.iter().enumerate(){
                if size(&frame["step"])?!=index{return Err("E_SCOPE: journaled periodic replay frame is out of order".into());}
                if hybrid{
                    bind_retained_hybrid(frame,&steps[index],
                        index.checked_sub(1).and_then(|old|previous.get(old)),&initial,n,b,c)?;
                }
                frames.push(copy(frame,b,c)?);
            }
            if hybrid{
                let last=frames.last().ok_or("E_BINDING: exact restored hybrid replay state needs a retained verified frame")?;
                let at=frames.len()-1;
                let (start,duration)=schedule.clocks.as_ref().and_then(|all|all.get(at)).copied()
                    .ok_or("E_BINDING: actual hybrid replay logical clock frame")?;
                let q=last["state"]["coordinates"].as_array().filter(|q|q.len()==n).ok_or("E_BINDING: actual retained hybrid coordinates")?;
                let v=last["state"]["velocity"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual retained hybrid velocities")?;
                if (start+duration).to_bits()!=time.to_bits(){
                    return Err("E_BINDING: exact restored hybrid phase clock changed".into());
                }
                for (&checked,source) in current.iter().zip(q.iter().chain(v)){
                    b.charge(16,c)?;
                    if checked.to_bits()!=real(source)?.to_bits(){
                        return Err("E_BINDING: exact hybrid checkpoint changed its last verified phase state".into());
                    }
                }
            }
        }
        let count=frames.len();
        if count<steps.len(){
            let pre_step=b.live_bytes;
            let (mut verified,next_time)=schedule.single(count,&current,time,true,b,c)?;
            let coordinates=verified["state"]["coordinates"].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: actual certified replay coordinates")?;
            let velocity=verified["state"]["velocity"].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: actual certified replay velocities")?;
            for (index,value) in coordinates.iter().chain(velocity).enumerate(){b.charge(1,c)?;current[index]=real(value)?;}
            b.live_bytes=pre_step;
            let measured=held(&verified,b,c)?;
            b.reserve(bytes(variables,96)?.checked_add(bytes(trace.len(),1024)?).and_then(|v|v.checked_add(measured))
                .and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: actual retained periodic replay state")?)?;
            verified["step"]=json!(count);frames.push(verified);
            let mut output=json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
                "candidateBits":initial.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>(),
                "trace":inputs["frontier"]["trace"],"finalize":true,"multipleShooting":boundary_receipt,
                "replay":{"currentBits":current.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>(),
                    "timeBits":format!("{:016x}",next_time.to_bits()),"frames":null}},"solution":null});
            if let Some(binding)=&replay_binding{output["frontier"]["hybridReplayBinding"]=json!(binding);}
            output["frontier"]["replay"]["frames"]=Value::Array(frames);
            return Ok(output);
        }
        let error=schedule.phase_error(&initial,&current,b,c)?;
        let converged=frames.iter().all(|frame|frame["converged"]==true);
        (current,frames,converged,error)
    }else if hybrid{
        let (returned,frames,converged)=schedule.integrate(&initial,true,b,c)?;
        let error=schedule.phase_error(&initial,&returned,b,c)?;
        (returned,frames,converged,error)
    }else{
        let error=schedule.residual(&initial,b,c)?;
        let (returned,frames,converged)=schedule.integrate(&initial,true,b,c)?;
        (returned,frames,converged,error)
    };
    let shooting_maximum=error.iter().map(|value|value.abs()).fold(0.,f64::max);
    b.reserve(bytes(variables,8)?)?;
    let mut closure=Vec::new();closure.try_reserve_exact(variables)?;
    for(i,((returned,initial),scale))in final_state.iter().zip(&initial).zip(&scale).enumerate(){
        b.charge(2,c)?;
        let target=schedule.windings.get(&i).map_or(0.,|winding|winding.target());
        let value=(returned-initial-target)/scale;
        if !value.is_finite(){return Err("E_NUMERIC: actual full phase-space seam".into());}
        closure.push(value);
    }
    let winding=if schedule.windings.is_empty(){None}else{
        Some(rotation_seam::witness(&schedule.windings,&initial,&final_state,&scale,tolerance,b,c)?)
    };
    let maximum=closure.iter().map(|value|value.abs()).fold(0.,f64::max).max(winding.as_ref().map_or(0.,|(bound,_)|*bound));
    let bounded_event_replay=hybrid&&history.iter().any(|frame|{
        frame["segmentFrames"].as_array().map_or_else(
            ||!frame["integration"]["boundedInwardEvent"].is_null(),
            |cells|cells.iter().any(|cell|!cell["integration"]["boundedInwardEvent"].is_null()))
    });
    let physical_replay=if !bounded_event_replay{Value::Null}
        else if settings["allowBoundedInwardEventCycle"]!=true{
            json!({"state":"unresolved","reason":"missing separate signed physical replay authority"})
        }else{
            // Use the entire verified replay, including restored cells, not
            // serialized claims of an already accepted global certificate.
            match super::affine_impact::verify_bounded_cycle(program,steps,&initial,&history,b,c){
                Ok(proof)=>proof,
                Err(error) if error.to_string().starts_with("E_EVIDENCE:")||error.to_string().starts_with("E_SCOPE:")=>
                    json!({"state":"unresolved","reason":error.to_string()}),
                Err(error)=>return Err(error),
            }
        };
    let physical_replay_proved=physical_replay["state"]=="proved";
    let hybrid_seam=!hybrid||history.last().is_some_and(|last|last["integration"]["terminalContactImpact"].is_null())
        &&initial.iter().zip(&final_state).all(|(a,z)|a.to_bits()==z.to_bits())
        &&schedule.fixed.iter().all(|&(index,value)|initial[index]==value);
    let converged=steps_converged&&shooting_maximum<=tolerance&&maximum<=tolerance&&hybrid_seam&&
        (!bounded_event_replay||physical_replay_proved);
    b.reserve(bytes(variables,256)?.checked_add(bytes(trace.len(),1024)?).and_then(|v|v.checked_add(16384)).ok_or("E_LIMIT: actual periodic result")?)?;
    let force_complete=history.iter().all(|frame|frame["forceVerification"]["state"]=="converged");
    let continuous_state=if program.get("continuous").is_none(){"not-requested"}else if history.iter().all(|frame|frame["continuousVerification"]["state"]=="proved"){"proved"}
        else if history.iter().any(|frame|frame["continuousVerification"]["state"]=="violating"){"violating"}else{"unresolved"};
    let mut output=json!({"initial":{"coordinates":&initial[..n],"velocity":&initial[n..]},"final":{"coordinates":&final_state[..n],"velocity":&final_state[n..]},
        "converged":converged,"maximumScaledClosureResidual":maximum,"scaledClosureResidual":closure,
        "maximumScaledShootingResidual":shooting_maximum,"scaledShootingResidual":error,
        "trace":trace.iter().map(|(iteration,maximum)|json!({"iteration":iteration,"maximumScaledShootingResidual":maximum})).collect::<Vec<_>>(),"frames":history,
        "method":if bounded_event_replay{"bounded-inward-event-hybrid-cycle-replay"}else if hybrid{"exact-hybrid-cycle-replay"}else if !boundary_receipt.is_null(){"bounded-multiple-shooting-then-actual-coupled-replay"}
            else if krylov.is_some(){"matrix-free-periodic-shooting"}else{"nonlinear-periodic-shooting"},
        "endpointBlending":false,"empiricalAcceptance":"pending",
        "forceVerification":{"state":if force_complete{"converged"}else{"unresolved"},"scope":"every-retained-actual-substep","integrationTruncationErrorBounded":false},
        "continuousVerification":{"schema":"asterion.mechanical-cycle-continuous-verification/1","state":continuous_state,
            "scope":"every-retained-actual-substep","certificateLocation":"frames/*/continuousVerification","empiricalAcceptance":"pending"}});
    if hybrid{
        output["continuousVerification"]["hybridSeam"]=json!({"state":if hybrid_seam{if bounded_event_replay{if physical_replay_proved{"exact-native-phase-with-proved-global-physical-replay"}else{"unresolved"}}else{"exact-same-native-phase"}}else{"unresolved"},
            "boundedEventReplay":bounded_event_replay,"globalPhysicalErrorBounded":physical_replay_proved,
            "physicalReplay":physical_replay,
            "interiorImpactReplayEnabled":true,"terminalSeamJumpAllowed":false,"smoothNewtonTrialsUsed":false,
            "initialPhaseSource":if derived_elastic{"derived-from-actual-barrier-force-metric-and-period"}
                else if !boundary_receipt.is_null(){"independent-nonsmooth-block-seed-with-exact-final-replay"}else if pattern.is_some(){"bounded-derived-phase-candidate-with-exact-final-replay"}else{"supplied-native-phase"}});
    }
    if let Some((_,witness))=winding{output["continuousVerification"]["liftedRotationSeam"]=witness;}
    if !boundary_receipt.is_null(){output["continuousVerification"]["multipleShooting"]=boundary_receipt;}
    if staged{Ok(json!({"state":"completed","frontier":null,"solution":output}))}else{Ok(output)}
}

// This future D10 subfixture drives the real coupled shooting and
// force iteration, not the harmonic predictor's isolated answer.
#[cfg(test)]
mod future_d10_garment_replay{
    use super::*;

    #[test]
    fn steady_garment_is_replayed_over_the_complete_rational_render_clock()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<29,2_000_000_000);
        let n=180i64;
        let omega=std::f64::consts::PI;
        let dynamics=json!({"op":"add","args":[
            {"op":"mul","args":[2.,{"op":"cos","args":[{"op":"mul","args":[omega,{"op":"time"}]}]}]},
            {"op":"mul","args":[-40.,{"op":"coordinate","index":0}]},
            {"op":"mul","args":[-0.7,{"op":"velocity","index":0}]}]});
        let mut steps=Vec::new();
        for i in 0..n{
            let start=Rational::new(i,30)?;
            let end=Rational::new(i+1,30)?;
            steps.push(json!({"clock":{"start":start,"end":end,"units":"s"},
                "dt":clock_duration(start,end)?,"trajectory":{"interpolation":"cubic-hermite"},
                "coordinateUnits":["m"],"inverseMass":{"diagonal":[1.]},"forceExpressions":[dynamics],"damping":0.,
                "constraints":[],"stateScale":[0.1,0.3],"forceScale":[3.]}));
        }
        let seed=json!({"schema":"asterion.native-linear-harmonic-phase-seed/1","maximumTerms":4,
            "minimumResponseMagnitudeNewtonsPerMetre":1e-9,"maximumScaledSeedDisplacement":3.,
            "coordinateProfiles":[{"coordinate":0,"massKilograms":1.,"stiffnessNewtonsPerMetre":40.,
                "viscousDampingNewtonSecondsPerMetre":0.7,"meanPositionMetres":0.,
                "harmonics":[{"cyclesPerSourcePeriod":3,"cosineForceNewtons":2.,"sineForceNewtons":0.}]}]});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"periodic-cycle",
            "maximumExpressionNodes":96,"maximumExpressionDepth":16,"maximumIterations":12,"warmStart":false,
            "residualTolerance":1e-10,"forceSolve":{"maximumIterations":32,"residualTolerance":1e-10,"relaxation":1.},
            "shooting":{"maximumIterations":6,"maximumLineSearch":6,"residualTolerance":1e-7,"differenceStep":1e-5,
                "pivotTolerance":1e-11,"linearHarmonicSeed":seed}});
        let input=json!({"initial":{"coordinates":[0.],"velocity":[0.]},"stateScale":[0.1,0.3],"fixed":[],"steps":steps});
        let result=super::super::execute(&program,&input,&mut budget,&cancel)?;
        assert_eq!(result["method"],"nonlinear-periodic-shooting");
        assert_eq!(result["converged"],true);
        assert_eq!(result["endpointBlending"],false);
        let actual=result["frames"].as_array().unwrap();
        assert_eq!(actual.len(),n as usize);
        let amplitude=2./(40.-omega*omega).hypot(0.7*omega);
        let phase=(0.7*omega).atan2(40.-omega*omega);
        let reference=|seconds:f64|{
            let argument=omega*seconds-phase;
            [amplitude*argument.cos(),-omega*amplitude*argument.sin()]
        };
        let opening=real(&result["initial"]["coordinates"][0])?;
        assert!((opening-reference(0.)[0]).abs()<0.01);
        for (i,frame) in actual.iter().enumerate(){
            let end=Rational::new(i64::try_from(i)?+1,30)?;
            assert_eq!(frame["integration"]["sourceClock"]["end"],json!(end));
            assert_eq!(frame["forceVerification"]["state"],"converged");
            let truth=reference(end.numerator as f64/end.denominator as f64);
            assert!((real(&frame["state"]["coordinates"][0])?-truth[0]).abs()<0.01);
            assert!((real(&frame["state"]["velocity"][0])?-truth[1]).abs()<0.04);
        }
        let mut transient=input["steps"][0].clone();
        transient["state"]=json!({"coordinates":[0.],"velocity":[0.]});
        transient["time"]=json!(0.);
        let cold=integration::step(&program,&transient,&mut budget,&cancel)?;
        assert!((real(&cold["state"]["coordinates"][0])?-reference(1./30.)[0]).abs()>0.04);
        assert_eq!(result["empiricalAcceptance"],"pending");
        let mut matrix_free=program.clone();
        matrix_free["shooting"]["matrixFreeNewton"]=json!({"schema":"asterion.native-periodic-matrix-free-newton/1",
            "maximumKrylovVectors":2,"maximumKrylovRestarts":2,"maximumRelativeLinearResidual":1e-4});
        let solved=super::super::execute(&matrix_free,&input,&mut Budget::new(1<<29,2_000_000_000),&cancel)?;
        assert_eq!(solved["method"],"matrix-free-periodic-shooting");
        assert_eq!(solved["converged"],true);
        assert_eq!(solved["frames"].as_array().unwrap().len(),n as usize);
        assert!((real(&solved["initial"]["coordinates"][0])?-opening).abs()<1e-6);
        assert_eq!(solved["empiricalAcceptance"],"pending");
        let checkpoint=stage(&matrix_free,&input,&mut Budget::new(1<<28,2_000_000_000),&cancel)?;
        assert_eq!(checkpoint["state"],"yielded");
        assert!(checkpoint["frontier"]["matrixFreePhaseBinding"].as_str().is_some());
        let mut tampered=input.clone();tampered["frontier"]=checkpoint["frontier"].clone();
        tampered["initial"]["coordinates"]=json!([0.001]);
        assert!(stage(&matrix_free,&tampered,&mut Budget::new(1<<28,1<<30),&cancel).unwrap_err().to_string()
            .contains("no longer matches"));
        matrix_free["shooting"]["maximumTrialStepsPerStage"]=json!(1);
        let unadmitted=stage(&matrix_free,&input,&mut Budget::new(1<<28,1<<30),&cancel);
        assert!(unadmitted.unwrap_err().to_string().contains("signed residual budget"));
        Ok(())
    }
}
