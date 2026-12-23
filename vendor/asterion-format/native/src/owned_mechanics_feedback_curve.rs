//! Bound the actual source-law resultant on the retained E04 Hermite curve.
//! This is an independent interval observer, not a balance law, contact
//! reaction witness, or error bound for the discrete trajectory solver.
use super::{constant,cubic,operands,source_matches,template_matches,Window};
use super::super::{bytes,clock_projection,continuous::Path,interval::{evaluate,Range,State},real,size,Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
#[path="owned_mechanics_feedback_seam.rs"]mod seam;
use seam::Cut;

struct Term<'a>{coordinate:usize,expression:&'a Value,soft:bool,cut:Cut}
fn state(source:&Value,q:&mut [f64],v:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()> {
    for (field,write) in [("coordinates",q),("velocity",v)]{
        let read=source[field].as_array().filter(|row|row.len()==write.len()).ok_or("E_SHAPE: actual planar Hermite state")?;
        for (x,y) in write.iter_mut().zip(read){b.charge(1,c)?;*x=real(y)?;}
    }
    Ok(())
}
fn bind_soft<'a>(expression:&'a Value,index:usize,k:f64,d:f64)->Result<(&'a Value,&'a Value)>{
    let terms=operands(expression,"add",2)?;
    let spring=operands(&terms[0],"mul",2)?;
    let damper=operands(&terms[1],"mul",2)?;
    let position=operands(&spring[1],"sub",2)?;
    let speed=operands(&damper[1],"sub",2)?;
    if !constant(&spring[0],k)?||!constant(&damper[0],d)?
        ||position[1]["op"]!="coordinate"||size(&position[1]["index"])?!=index
        ||speed[1]["op"]!="velocity"||size(&speed[1]["index"])?!=index{
        return Err("E_INTEGRITY: actual planar soft feedback changed gains or receiver channels".into());
    }
    Ok((&position[0],&speed[0]))
}
fn member<T:Clone>(n:usize,value:T)->Result<Vec<T>>{
    let mut result=Vec::new();result.try_reserve_exact(n)?;result.resize(n,value);Ok(result)
}
fn include(result:&mut [Option<Range>],values:&[Range]){
    for (stored,value) in result.iter_mut().zip(values){
        *stored=match *stored{
            Some(old) if value.defined=>Some(Range::interval(old.low.min(value.low),old.high.max(value.high))),
            _=>None,
        };
    }
}

pub(super) fn observe(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let time=input["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: retained planar force-curve time")?;
    let states=input["states"].as_array().filter(|v|v.len()==time.len()).ok_or("E_INTEGRITY: actual retained state and rational time cardinality")?;
    let clocks=input["stepClocks"].as_array().filter(|v|v.len()==time.len()-1).ok_or("E_CLOCK: actual solved planar clock coverage")?;
    let laws=input["laws"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual planar load laws")?;
    let sums=input["coupledForces"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual coupled planar load expressions")?;
    let coordinates=sums.len();
    let (first_start,first_dt)=clock_projection(&time[0],&time[1])?;
    let (last_start,last_dt)=clock_projection(&time[time.len()-2],&time[time.len()-1])?;
    let terminal=&time[time.len()-1];
    let last_projected=terminal["numerator"].as_i64().ok_or("E_CLOCK: retained projected terminal numerator")? as f64
        /terminal["denominator"].as_u64().ok_or("E_CLOCK: retained projected terminal denominator")? as f64;
    let end_matches=seam::actual_end_matches_projection(last_start,last_dt,last_projected,b,c)?;
    let domains=[Range::exact(first_start),Range::interval(last_start,last_projected.max(last_start+last_dt))];
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    let requested=size(&program["continuous"]["maximumIntervals"])?;
    if requested==0{return Err("E_BUDGET: actual retained planar interval partition".into());}
    let partitions=if requested>=4{4}else if requested>=2{2}else{1};
    let mut total_terms=0usize;
    for sum in sums{
        b.charge(2,c)?;
        let terms=sum["args"].as_array().filter(|v|!v.is_empty()&&sum["op"]=="add").ok_or("E_TYPE: actual additive planar force rows")?;
        if !constant(&terms[0],0.)?{return Err("E_INTEGRITY: actual planar load zero base".into());}
        total_terms=total_terms.checked_add(terms.len()-1).ok_or("E_LIMIT: actual planar load terms")?;
    }
    b.reserve(bytes(total_terms,std::mem::size_of::<Term>())?.checked_add(bytes(coordinates,512)?)
        .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: planar retained feedback and observation storage")?)?;
    let mut terms=Vec::new();terms.try_reserve_exact(total_terms)?;
    let mut cursor=member(coordinates,1usize)?;
    let mut found_soft=false;
    let mut found_external=false;
    for law in laws{
        b.charge(12,c)?;
        let soft=match law["kind"].as_str(){Some("soft")=>true,Some("external")=>false,
            _=>return Err("E_TYPE: only independently enrolled additive external and soft laws".into())};
        found_soft|=soft;found_external|=!soft;
        let source=law["source"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact owner phase values or external force functions")?;
        let incidence=law["indices"].as_array().filter(|v|v.len()==source.len()).ok_or("E_TYPE: retained load incidence")?;
        let rates=if soft{Some(law["sourceRates"].as_array().filter(|v|v.len()==source.len()).ok_or("E_TYPE: exact owner target velocity functions")?)}else{None};
        let (k,d)=if soft{(real(&law["stiffness"])?,real(&law["damping"])?)}else{(0.,0.)};
        if k<0.||d<0.{return Err("E_TYPE: retained restoring feedback gains".into());}
        let shift=if law["identityClock"]==true{
            if !law["window"].is_null()||real(&law["shift"])?!=0.{return Err("E_INTEGRITY: invalid retained identity clock".into());}
            None
        }else{Some(real(&law["shift"])?)};
        let gate=if law["window"].is_null(){None}else{Some(Window::read(&law["window"])?)};
        let zero_cuts=if let Some(window)=gate{
            seam::covers_zero_cuts(window.start,window.stop,first_start,last_start,last_dt,b,c)?
        }else{false};
        let periodic=if gate.is_none()&&end_matches&&(!soft||d==0.)&&!law["cubic"].is_null(){
            Some(cubic::Cubic::bind(&law["cubic"],time,&domains,shift.unwrap_or(0.),source.len(),b,c)?)
        }else{None};
        for (local,(signed,index)) in source.iter().zip(incidence).enumerate(){
            b.charge(10,c)?;
            let index=size(index)?;
            let at=cursor.get_mut(index).ok_or("E_INTEGRITY: actual load channel outside retained planar receiver")?;
            let actual=sums[index]["args"].as_array().ok_or("E_INVARIANT: validated additive planar force")?
                .get(*at).ok_or("E_INTEGRITY: original load not in retained solver sum")?;
            *at+=1;
            let body=if let Some(window)=gate{
                let enacted=operands(actual,"mul",2)?;
                b.reserve(32_768)?;
                let expected=window.enacted();
                let same=template_matches(&enacted[0],&expected);
                drop(expected);b.release(32_768);
                if !same?{return Err("E_INTEGRITY: actual feedback/force envelope differs from the signed clip".into());}
                &enacted[1]
            }else{actual};
            let mut visits=0usize;
            if let Some(raw_rates)=rates{
                let (desired,rate)=bind_soft(body,index,k,d)?;
                source_matches(signed,desired,shift,0,&mut visits,limits,b,c)?;
                let mut visits=0;
                source_matches(&raw_rates[local],rate,shift,0,&mut visits,limits,b,c)?;
            }else{source_matches(signed,body,shift,0,&mut visits,limits,b,c)?;}
            // No regularity is inferred from a raw name or the AST matcher:
            // min/max can still give valid force enclosures even without a
            // separately qualified analytic derivative at a source join.
            if terms.len()>=total_terms{return Err("E_INTEGRITY: extra signed solver law".into());}
            let periodic_cuts=if let Some(field)=&periodic{
                field.match_program(signed,local,b,c)?;
                field.complete_support&&field.exact_periodic_endpoint_phase
            }else{false};
            let cut=if zero_cuts{Cut::ZeroGain}else if gate.is_some(){Cut::Unresolved}
                else if periodic_cuts{
                    if soft{Cut::ExactTargetJet{stiffness:k,damping:d}}else{Cut::ExactExternalJet}
                }else if !seam::time_free(signed,b,c)?{Cut::Unresolved}
                else if let Some(raw_rates)=rates{
                    if seam::time_free(&raw_rates[local],b,c)?{Cut::ExactTargetJet{stiffness:k,damping:d}}else{Cut::Unresolved}
                }else{Cut::ExactExternalJet};
            terms.push(Term{coordinate:index,expression:actual,soft,cut});
        }
    }
    if terms.len()!=total_terms{return Err("E_INTEGRITY: incomplete additive soft/resultant scope".into());}
    for (sum,next) in sums.iter().zip(cursor){
        if sum["args"].as_array().is_none_or(|rows|rows.len()!=next){return Err("E_INTEGRITY: unenumerated retained solver force".into());}
    }
    let mut q0=member(coordinates,0.)?;let mut v0=member(coordinates,0.)?;
    let mut q1=member(coordinates,0.)?;let mut v1=member(coordinates,0.)?;
    state(&states[0],&mut q0,&mut v0,b,c)?;
    let zero=Range::exact(0.);
    let mut all=member(coordinates,zero)?;let mut soft_only=member(coordinates,zero)?;
    let mut full_hull=member(coordinates,Some(Range::interval(f64::MAX,-f64::MAX)))?;
    let mut soft_hull=member(coordinates,Some(Range::interval(f64::MAX,-f64::MAX)))?;
    for (i,pair) in time.windows(2).enumerate(){
        b.charge(40,c)?;
        let (start,dt)=clock_projection(&pair[0],&pair[1])?;
        let clock=&clocks[i];
        if clock["start"]!=pair[0]||clock["end"]!=pair[1]||clock["units"]!="s"||start+dt<=start||!(start+dt).is_finite(){
            return Err("E_INTEGRITY: exact retained Hermite force clock does not match actual solved clock".into());
        }
        state(&states[i+1],&mut q1,&mut v1,b,c)?;
        let path=Path{previous:&q0,previous_velocity:&v0,current:&q1,current_velocity:&v1,dt,cubic:true};
        for part in 0..partitions{
            let u=Range::interval(part as f64/partitions as f64,(part+1)as f64/partitions as f64);
            let time=Range::exact(start).add(u.mul(Range::exact(dt)));
            // A dyadic tiling covers the entire retained Hermite parameter.
            // Use one state enclosure for every source in the same interval.
            let position=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
            let state=State{coordinate:&position,velocity:&velocity,time:Some(time)};
            b.charge(u64::try_from(coordinates)?.checked_mul(4).ok_or("E_LIMIT: planar interval reset work")?,c)?;
            all.fill(zero);soft_only.fill(zero);
            for term in &terms{
                let force=evaluate(term.expression,&state,program,b,c)?;
                let index=term.coordinate;
                all[index]=all[index].add(force);
                if term.soft{soft_only[index]=soft_only[index].add(force);}
            }
            include(&mut full_hull,&all);include(&mut soft_hull,&soft_only);
        }
        std::mem::swap(&mut q0,&mut q1);std::mem::swap(&mut v0,&mut v1);
    }
    let proved=full_hull.iter().all(Option::is_some)&&soft_hull.iter().all(Option::is_some);
    let mut exact_cut_terms=0usize;
    if proved{for term in &terms{
        if seam::agrees(term.cut,term.coordinate,states,first_dt,last_dt,b,c)?{exact_cut_terms+=1;}
    }}
    let exact_source_cut=proved&&exact_cut_terms==terms.len();
    let channels=full_hull.into_iter().zip(soft_hull).enumerate().map(|(index,(all,soft))|json!({
        "coordinate":index,"sourceLawResultant":all.map(|x|[x.low,x.high]),"softFeedback":soft.map(|x|[x.low,x.high]),
        "state":if all.is_some()&&soft.is_some(){"proved"}else{"unresolved"}
    })).collect::<Vec<_>>();
    Ok(json!({"observation":{"state":if proved{"proved"}else{"unresolved"},
         "scope":if found_external&&found_soft{"external-and-soft-source-law-resultant"}else if found_soft{"soft-source-feedback"}else{"external-source-loads"},
        "actualRetainedCurve":"cubic-Hermite-through-actual-solved-coordinate-and-velocity-states",
        "timeProjection":"exact-solved-rational-step-lattice-with-actual-binary64-start-and-duration",
        "checkedStepCount":clocks.len(),"analyticCellsPerStep":partitions,"channels":channels,
        "sourceLawSeam":{"state":if exact_source_cut{"proved"}else{"unresolved"},
            "oneSidedValueAndFirstDerivativeEqual":exact_source_cut,"qualifiedTermCount":exact_cut_terms,
            "actualTermCount":terms.len(),"visibleRepeatAuthorized":false},
        "dynamicalBalanceProved":false,"discreteActuatorLoadsIncluded":false,"constraintReactionsIncluded":false,
        "integrationErrorBounded":false,"deviceRoundoffBounded":false}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use super::super::{args,lit};
    fn clock(n:i64)->Value{json!({"numerator":n,"denominator":1})}
    fn native_program()->Value{json!({"maximumExpressionDepth":32,"maximumExpressionNodes":2048,"continuous":{"maximumIntervals":8}})}
    fn input()->Value{
        let feedback=args("add",vec![args("mul",vec![lit(2.),args("sub",vec![lit(0.),json!({"op":"coordinate","index":0})])]),
            args("mul",vec![lit(0.5),args("sub",vec![lit(0.),json!({"op":"velocity","index":0})])])]);
        json!({"times":[clock(0),clock(1)],"stepClocks":[{"start":clock(0),"end":clock(1),"units":"s"}],
            "states":[{"coordinates":[0.],"velocity":[4.]},{"coordinates":[0.],"velocity":[-4.]}],
            "laws":[{"kind":"soft","indices":[0],"source":[lit(0.)],"sourceRates":[lit(0.)],
                "stiffness":2.,"damping":0.5,"shift":0.,"identityClock":true},
                {"kind":"external","indices":[0],"source":[lit(3.)],"shift":0.,"identityClock":true}],
            "coupledForces":[args("add",vec![lit(0.),feedback,lit(3.)])]})
    }
    #[test]fn encloses_unseen_arc_and_actual_mixed_resultant_on_common_path(){
        let mut b=Budget::new(1_000_000,1_000_000);let c=AtomicBool::new(false);
        let result=observe(&native_program(),&input(),&mut b,&c).unwrap();
        let receipt=&result["observation"];
        assert_eq!(receipt["state"],"proved");
        assert_eq!(receipt["dynamicalBalanceProved"],false);
        let soft=&receipt["channels"][0]["softFeedback"];
        let full=&receipt["channels"][0]["sourceLawResultant"];
        for i in 0..=32{
            let u=f64::from(i)/32.;
            let q=4.*u*(1.-u);let velocity=4.-8.*u;
            let f=-2.*q-0.5*velocity;
            assert!(real(&soft[0]).unwrap()<=f&&f<=real(&soft[1]).unwrap());
            assert!(real(&full[0]).unwrap()<=3.+f&&3.+f<=real(&full[1]).unwrap());
        }
        // Both actual endpoint coordinates are zero while the source force
        // becomes more negative inside the cubic Hermite path.
        assert!(real(&soft[0]).unwrap()<=-2.5);
    }
    #[test]fn result_never_rescues_a_changed_feedback_axis_or_actual_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut law=input();
        law["coupledForces"][0]["args"][1]["args"][1]["args"][1]["args"][1]["index"]=json!(1);
        assert!(observe(&native_program(),&law,&mut b,&c).is_err());
        let mut clocked=input();clocked["stepClocks"][0]["start"]=clock(1);
        let mut b=Budget::new(1_000_000,1_000_000);
        assert!(observe(&native_program(),&clocked,&mut b,&c).is_err());
    }
    #[test]fn actual_taper_forces_close_despite_a_source_clock_or_state_difference(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut request=input();
        let gate=Window{start:0.,stop:1.,fade_in:0.25,fade_out:0.25,gain:0.5};
        let law=request["coupledForces"][0]["args"][1].clone();
        request["laws"][0]["identityClock"]=json!(false);
        request["laws"][0]["window"]=json!({"start":0.,"stop":1.,"fadeIn":0.25,"fadeOut":0.25,"gain":0.5});
        request["coupledForces"][0]["args"][1]=args("mul",vec![gate.enacted(),law]);
        let result=observe(&native_program(),&request,&mut b,&c).unwrap();
        let seam=&result["observation"]["sourceLawSeam"];
        assert_eq!(seam["state"],"proved");
        assert_eq!(seam["qualifiedTermCount"],2);
        // Actual receiver endpoint velocities differ. Repeating playback
        // independently still needs matching observed receiver and pixels.
        assert_eq!(seam["visibleRepeatAuthorized"],false);
    }
    #[test]fn unseen_singularity_between_ticks_never_becomes_a_finite_force_proof(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut request=input();
        let rational=args("div",vec![lit(1.),args("sub",vec![json!({"op":"time"}),lit(0.5)])]);
        request["laws"][1]["source"][0]=rational.clone();request["coupledForces"][0]["args"][2]=rational;
        let result=observe(&native_program(),&request,&mut b,&c).unwrap();
        assert_eq!(result["observation"]["state"],"unresolved");
        assert!(result["observation"]["channels"][0]["sourceLawResultant"].is_null());
        assert!(!result["observation"]["channels"][0]["softFeedback"].is_null());
    }
}
