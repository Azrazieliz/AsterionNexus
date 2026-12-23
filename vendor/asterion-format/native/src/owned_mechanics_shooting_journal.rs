//! Recoverable intermediate evaluations within a real Newton shooting
//! iteration, including actual elimination and back-substitution. No intermediate residual, derivative column or line-search
//! proposal is a verified trajectory; final native replay remains separate.
use super::{back_substitute_row,eliminate_column,exact_float,Schedule};
use super::super::{bytes,dot,held,real,size,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

fn bits(values:&[f64])->Vec<String>{values.iter().map(|value|format!("{:016x}",value.to_bits())).collect()}
pub(super) fn read_bits(value:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let rows=value.as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: actual journaled shooting numeric vector")?;
    b.reserve(bytes(n,8)?)?;
    let mut output=Vec::new();output.try_reserve_exact(n)?;
    for item in rows{b.charge(16,c)?;output.push(exact_float(item)?);}
    Ok(output)
}
fn maximum(values:&[f64])->f64{values.iter().map(|value|value.abs()).fold(0.,f64::max)}
fn trace_record(trace:&[(usize,f64)])->Vec<Value>{
    trace.iter().map(|(i,residual)|json!({"iteration":i,"residualBits":format!("{:016x}",residual.to_bits())})).collect()
}
fn response(candidate:&[f64],trace:&[(usize,f64)],finalize:bool,newton:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let held=held(&newton,b,c)?;
    b.reserve(bytes(candidate.len(),96)?.checked_add(bytes(trace.len(),1024)?).and_then(|v|v.checked_add(held))
        .and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: actual journaled shooting response")?)?;
    Ok(json!({"state":"yielded","frontier":{"schema":"asterion.native-periodic-shooting-frontier/1",
        "candidateBits":bits(candidate),"trace":trace_record(trace),"finalize":finalize,"replay":null,"newton":newton},"solution":null}))
}
fn start(phase:&str)->Value{
    json!({"schema":"asterion.periodic-newton-journal/1","phase":phase,"trial":null,
        "columns":[],"base":null,"positive":null,"direction":null,"factorization":null,"lineSearch":0})
}
fn perturb(base:&[f64],column:usize,sign:f64,difference:f64,scale:&[f64],b:&mut Budget)->Result<(Vec<f64>,f64)>{
    b.reserve(bytes(base.len(),8)?)?;
    let mut state=base.to_vec();
    let delta=difference*scale[column].max(base[column].abs());
    if !delta.is_finite()||delta<=0.||base[column]+delta==base[column]||base[column]-delta==base[column]{
        return Err("E_NUMERIC: periodic difference step cannot resolve the actual state".into());
    }
    state[column]+=sign*delta;
    if !state[column].is_finite(){return Err("E_NUMERIC: actual periodic perturbation state".into());}
    Ok((state,delta))
}

pub(super) fn factor_frontier(matrix:&[f64],right:&[f64],pivots:usize,solved:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(u64::try_from(matrix.len().checked_add(right.len()).ok_or("E_LIMIT: exact Newton factor checkpoint extent")?)?
        .checked_mul(16).ok_or("E_LIMIT: exact Newton factor checkpoint work")?,c)?;
    b.reserve(bytes(matrix.len(),96)?.checked_add(bytes(right.len(),96)?).and_then(|v|v.checked_add(2048))
        .ok_or("E_LIMIT: actual Newton factor checkpoint")?)?;
    Ok(json!({"schema":"asterion.native-newton-factor-frontier/1","completedPivotColumns":pivots,"solvedTailRows":solved,
        "matrixBits":bits(matrix),"rightBits":bits(right)}))
}
fn continue_factor(base:&[f64],trace:&mut Vec<(usize,f64)>,mut state:Value,policy:&Value,grant:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let n=base.len();let source=&state["factorization"];
    if source["schema"]!="asterion.native-newton-factor-frontier/1"||!state["trial"].is_null()||
        state["columns"].as_array().is_none_or(|v|!v.is_empty())||state["base"].is_null()||
        !state["positive"].is_null()||!state["direction"].is_null()||size(&state["lineSearch"])?!=0||grant==0{
        return Err("E_SCOPE: exact source native Newton factor phase cannot contain another operation".into());
    }
    let mut pivots=size(&source["completedPivotColumns"])?;let mut solved=size(&source["solvedTailRows"])?;
    if pivots>n||solved>=n||solved>0&&pivots!=n{
        return Err("E_SCOPE: unfinished native Newton factor frontier cursor".into());
    }
    let extent=n.checked_mul(n).ok_or("E_LIMIT: native Newton factor square extent")?;
    let mut matrix=read_bits(&source["matrixBits"],extent,b,c)?;
    let mut right=read_bits(&source["rightBits"],n,b,c)?;
    for column in 0..pivots{
        b.charge(u64::try_from(n-column)?,c)?;
        if matrix[column*n+column]==0.||(column+1..n).any(|row|matrix[row*n+column]!=0.){
            return Err("E_BINDING: retained Newton factor does not contain its completed pivot columns".into());
        }
    }
    let pivot=real(&policy["pivotTolerance"])?;
    for _ in 0..grant.min(n.checked_mul(2).ok_or("E_LIMIT: native Newton factor row count")?){
        if pivots<n{
            if let Err(error)=eliminate_column(&mut matrix,&mut right,n,pivots,pivot,b,c){
                if super::multiple_shooting::allowed(policy)?&&error.to_string().starts_with("E_NUMERIC: periodic Jacobian is singular"){
                    let residual=read_bits(&state["base"],n,b,c)?;
                    trace.push((trace.len(),maximum(&residual)));
                    return response(base,trace,true,Value::Null,b,c);
                }
                return Err(error);
            }
            pivots+=1;
        }else if solved<n{
            back_substitute_row(&matrix,&mut right,n,n-1-solved,b,c)?;
            solved+=1;
        }else{break;}
    }
    if solved==n{
        b.reserve(bytes(n,96)?)?;
        state["factorization"]=Value::Null;state["direction"]=json!(bits(&right));state["phase"]=json!("line");
    }else{
        state["factorization"]=factor_frontier(&matrix,&right,pivots,solved,b,c)?;
    }
    response(base,trace,false,state,b,c)
}
pub(super) fn stage(schedule:&Schedule<'_>,base:&[f64],trace:&mut Vec<(usize,f64)>,policy:&Value,steps_per_stage:usize,
    received:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let n=base.len();let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        let mut state=if received.is_null(){start("base")}else{
            if received["schema"]!="asterion.periodic-newton-journal/1"{
                return Err("E_SCOPE: exact native shooting journal".into());
            }
            super::super::copy(received,b,c)?
        };
        let phase=state["phase"].as_str().ok_or("E_TYPE: actual journaled Newton phase")?.to_owned();
        if phase=="factor"{return continue_factor(base,trace,state,policy,steps_per_stage,b,c);}
        if !state["factorization"].is_null(){return Err("E_SCOPE: Newton factor state belongs only to its own phase".into());}
        let columns=state["columns"].as_array().filter(|r|r.len()<=n).ok_or("E_SHAPE: bounded actual Newton columns")?;
        let column=columns.len();
        let line=size(&state["lineSearch"])?;
        let tolerance=real(&policy["residualTolerance"])?;let difference=real(&policy["differenceStep"])?;
        let iterations=size(&policy["maximumIterations"])?;
        let searches=size(&policy["maximumLineSearch"])?;
        let mut delta=0.;
        let candidate=match phase.as_str(){
            "base" if column==0&&line==0&&state["base"].is_null()&&state["positive"].is_null()&&state["direction"].is_null()=>{
                b.reserve(bytes(n,8)?)?;base.to_vec()
            },
            "positive"|"negative" if column<n&&line==0&&!state["base"].is_null()&&state["direction"].is_null()
                &&state["positive"].is_null()==(phase=="positive")=>{
                let actual=perturb(base,column,if phase=="positive"{1.}else{-1.},difference,schedule.scale,b)?;
                delta=actual.1;actual.0
            },
            "line" if column==0&&line<searches&&!state["base"].is_null()&&state["positive"].is_null()&&!state["direction"].is_null()=>{
                let direction=read_bits(&state["direction"],n,b,c)?;
                // Match the unjournaled solver's repeated binary64 halving,
                // including the subnormal tail and an eventually zero scale.
                let fraction=f64::from_bits(match line{
                    0..=1022=>(1023u64-u64::try_from(line)?)<<52,
                    1023..=1074=>1u64<<(1074-line),
                    _=>0,
                });
                b.reserve(bytes(n,8)?)?;b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: actual line proposal work")?,c)?;
                let candidate=base.iter().zip(direction).map(|(value,change)|value+fraction*change).collect::<Vec<_>>();
                if candidate.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual journaled Newton line proposal".into());}
                candidate
            },
            _=>return Err("E_SCOPE: inconsistent or out-of-admission actual Newton journal phase".into()),
        };
        let trial=&state["trial"];
        let (mut current,mut time,next)=if trial.is_null(){
            b.reserve(bytes(n,8)?)?;(candidate.clone(),schedule.start_time,0usize)
        }else{
            let next=size(&trial["nextStep"])?;
            if next==0||next>=schedule.steps.len(){return Err("E_SCOPE: actual unfinished Newton probe step frontier".into());}
            let time=exact_float(&trial["timeBits"])?;
            let expected=if let Some(clocks)=schedule.clocks.as_ref(){
                let (start,dt)=clocks[next-1];start+dt
            }else{
                let mut expected=schedule.start_time;
                for step in &schedule.steps[..next]{
                    b.charge(4,c)?;
                    if let Some(declared)=step.get("time"){
                        if real(declared)?!=expected{return Err("E_CLOCK: retained Newton probe step start".into());}
                    }
                    let dt=real(&step["dt"])?;let end=expected+dt;
                    if dt<=0.||!end.is_finite()||end<=expected{return Err("E_CLOCK: retained Newton probe step duration".into());}
                    expected=end;
                }
                expected
            };
            if time.to_bits()!=expected.to_bits(){return Err("E_CLOCK: journaled Newton probe does not end at its actual retained step".into());}
            (read_bits(&trial["currentBits"],n,b,c)?,time,next)
        };
        let until=next.checked_add(steps_per_stage).ok_or("E_LIMIT: actual Newton probe step count")?.min(schedule.steps.len());
        for step in next..until{
            let live=b.live_bytes;
            let response=schedule.single(step,&current,time,false,b,c);
            let result=(||->Result<f64>{
                let (response,next)=response?;
                let coordinates=response["state"]["coordinates"].as_array().filter(|v|v.len()==schedule.n)
                    .ok_or("E_SHAPE: actual Newton probe coordinates")?;
                let velocity=response["state"]["velocity"].as_array().filter(|v|v.len()==schedule.n)
                    .ok_or("E_SHAPE: actual Newton probe velocity")?;
                for (i,item) in coordinates.iter().chain(velocity).enumerate(){b.charge(4,c)?;current[i]=real(item)?;}
                Ok(next)
            })();
            b.live_bytes=live;
            time=result?;
        }
        if until<schedule.steps.len(){
            b.reserve(bytes(n,96)?.checked_add(1024).ok_or("E_LIMIT: exact Newton probe checkpoint")?)?;
            state["trial"]=json!({"currentBits":bits(&current),"timeBits":format!("{:016x}",time.to_bits()),"nextStep":until});
            return response(base,trace,false,state,b,c);
        }
        let residual=schedule.phase_error(&candidate,&current,b,c)?;
        state["trial"]=Value::Null;
        match phase.as_str(){
            "base"=>{
                let value=maximum(&residual);
                if value<=tolerance{
                    trace.push((trace.len(),value));
                    return response(base,trace,true,Value::Null,b,c);
                }
                b.reserve(bytes(n,96)?)?;
                state["base"]=json!(bits(&residual));state["phase"]=json!("positive");
            },
            "positive"=>{
                b.reserve(bytes(n,96)?)?;
                state["positive"]=json!(bits(&residual));state["phase"]=json!("negative");
            },
            "negative"=>{
                let high=read_bits(&state["positive"],n,b,c)?;
                b.reserve(bytes(n,128)?)?;let mut derivative=Vec::new();
                derivative.try_reserve_exact(n)?;
                for (a,z) in high.into_iter().zip(residual){
                    b.charge(4,c)?;
                    let value=(a-z)/(2.*delta);
                    if !value.is_finite(){return Err("E_NUMERIC: exact native Jacobian entry".into());}
                    derivative.push(value);
                }
                let columns=state["columns"].as_array_mut().ok_or("E_SHAPE: native Jacobian columns")?;
                columns.push(json!(bits(&derivative)));
                state["positive"]=Value::Null;
                if column+1==n{
                    let matrix_count=n.checked_mul(n).ok_or("E_LIMIT: actual native Jacobian extent")?;
                    b.reserve(bytes(matrix_count,8)?.checked_add(bytes(n,64)?).ok_or("E_LIMIT: actual dense Newton solve workspace")?)?;
                    let mut matrix=vec![0.;matrix_count];
                    for (j,column) in state["columns"].as_array().ok_or("E_SHAPE: actual complete Jacobian")?.iter().enumerate(){
                        let live=b.live_bytes;
                        let values=read_bits(column,n,b,c)?;
                        for (i,value) in values.iter().copied().enumerate(){matrix[i*n+j]=value;}
                        drop(values);b.live_bytes=live;
                    }
                    let mut change=read_bits(&state["base"],n,b,c)?;
                    for value in &mut change{*value= -*value;}
                    state["factorization"]=factor_frontier(&matrix,&change,0,0,b,c)?;
                    state["columns"]=json!([]);state["phase"]=json!("factor");
                }else{state["phase"]=json!("positive");}
            },
            "line"=>{
                let base_residual=read_bits(&state["base"],n,b,c)?;
                b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: actual line residual comparison")?,c)?;
                if dot(&residual,&residual)?<dot(&base_residual,&base_residual)?{
                    trace.push((trace.len(),maximum(&base_residual)));
                    return response(&candidate,trace,trace.len()==iterations,Value::Null,b,c);
                }
                let next=line+1;
                if next==searches{
                    trace.push((trace.len(),maximum(&base_residual)));
                    return response(base,trace,true,Value::Null,b,c);
                }
                state["lineSearch"]=json!(next);
            },
            _=>return Err("E_INVARIANT: unknown committed Newton phase".into()),
        }
        response(base,trace,false,state,b,c)
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{let size=held(value,b,c)?;b.reserve(size)?;}
    result
}

#[cfg(test)]
mod factor_fixtures{
    use super::*;
    #[test]
    fn exact_factor_resume_recovers_pivots_then_solves_actual_right_hand_side(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut matrix=[0.,2.,3.,1.];let mut rhs=[8.,7.];
        let policy=json!({"pivotTolerance":1e-12});
        let mut state=start("factor");state["base"]=json!(bits(&[-8.,-7.]));
        state["factorization"]=factor_frontier(&matrix,&rhs,0,0,&mut b,&c).unwrap();
        let base=[0.,0.];let mut trace=Vec::new();
        for cursor in 1usize..=4{
            let out=continue_factor(&base,&mut trace,state,&policy,1,&mut b,&c).unwrap();
            assert_eq!(out["state"],"yielded");
            assert!(out["solution"].is_null());
            state=out["frontier"]["newton"].clone();
            if cursor<4{
                assert_eq!(state["factorization"]["completedPivotColumns"],cursor.min(2));
                assert_eq!(state["factorization"]["solvedTailRows"],cursor.saturating_sub(2));
            }
        }
        assert_eq!(state["phase"],"line");
        super::super::eliminate(&mut matrix,&mut rhs,2,1e-12,&mut b,&c).unwrap();
        assert_eq!(state["direction"],json!(bits(&rhs)));
        assert_eq!(rhs,[1.,4.]);assert!(trace.is_empty());
    }
    #[test]
    fn altered_finished_pivot_incidence_cannot_resume_as_a_line_direction(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut state=start("factor");state["base"]=json!(bits(&[-8.,-7.]));
        state["factorization"]=factor_frontier(&[2.,1.,3.,1.],&[8.,7.],1,0,&mut b,&c).unwrap();
        assert!(continue_factor(&[0.,0.],&mut Vec::new(),state,&json!({"pivotTolerance":1e-12}),1,&mut b,&c).is_err());
    }
}
