//! E04 time-only force observer. The admitted solver tree is bound to the
//! original continuous Motion expression by structural clock substitution.
//! Analytic C1 taper bounds are evaluated independently in Bernstein form.
use super::{bytes,clock_projection,interval::{evaluate_with_rate,Range,State},real,size,Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
#[path="owned_mechanics_force_cubic.rs"]pub(super) mod cubic;
#[path="owned_mechanics_feedback_curve.rs"]mod feedback_curve;

pub(super) fn observe_feedback(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    feedback_curve::observe(program,input,b,c)
}

fn operands<'a>(tree:&'a Value,op:&str,n:usize)->Result<&'a [Value]>{
    tree["args"].as_array().filter(|v|tree["op"]==op&&v.len()==n)
        .map(Vec::as_slice).ok_or_else(||"E_INTEGRITY: enacted native force operator or arity".into())
}

fn exactly(v:&Value,x:f64)->Result<bool>{Ok(real(v)?.to_bits()==x.to_bits())}
fn constant(tree:&Value,x:f64)->Result<bool>{Ok(tree["op"]=="constant"&&exactly(&tree["value"],x)?)}
fn args(op:&str,values:Vec<Value>)->Value{json!({"op":op,"args":values})}
fn lit(v:f64)->Value{json!({"op":"constant","value":v})}
fn template_matches(actual:&Value,known:&Value)->Result<bool>{
    if known.is_number(){return if actual.is_number(){exactly(actual,real(known)?)}else{Ok(false)};}
    if let Some(keys)=known.as_object(){
        let Some(given)=actual.as_object().filter(|v|v.len()==keys.len())else{return Ok(false);};
        for (key,value) in keys{
            let Some(found)=given.get(key)else{return Ok(false);};
            if !template_matches(found,value)?{return Ok(false);}
        }
        return Ok(true);
    }
    if let Some(sequence)=known.as_array(){
        let Some(given)=actual.as_array().filter(|v|v.len()==sequence.len())else{return Ok(false);};
        for (left,right) in given.iter().zip(sequence){if !template_matches(left,right)?{return Ok(false);}}
        return Ok(true);
    }
    Ok(actual==known)
}

#[derive(Clone,Copy)]
struct Window{start:f64,stop:f64,fade_in:f64,fade_out:f64,gain:f64}
impl Window{
    fn read(value:&Value)->Result<Self>{
        let row=Self{start:real(&value["start"])?,stop:real(&value["stop"])?,fade_in:real(&value["fadeIn"])?,
            fade_out:real(&value["fadeOut"])?,gain:real(&value["gain"])?};
        if row.stop<=row.start||row.fade_in<=0.||row.fade_out<=0.||row.gain<=0.||row.gain>1.{
            return Err("E_TYPE: admitted positive force support, fades and attenuation".into());
        }
        Ok(row)
    }
    fn enacted(self)->Value{
        let time=json!({"op":"time"});
        let ease=|distance:Value,duration:f64|{
            let progress=args("div",vec![distance,lit(duration)]);
            let nonnegative=json!({"op":"max","args":[lit(0.),progress],"tieDerivative":"left"});
            let u=json!({"op":"min","args":[lit(1.),nonnegative],"tieDerivative":"left"});
            args("mul",vec![u.clone(),u.clone(),args("sub",vec![lit(3.),args("mul",vec![lit(2.),u])])])
        };
        args("mul",vec![lit(self.gain),
            ease(args("sub",vec![time.clone(),lit(self.start)]),self.fade_in),
            ease(args("sub",vec![lit(self.stop),time]),self.fade_out)])
    }
    fn exterior(self,t:Range)->bool{t.high<=self.start||t.low>=self.stop}
    fn independent_bounds(self,t:Range)->(Range,Range){
        if self.exterior(t){return (Range::exact(0.),Range::exact(0.));}
        let one=Range::exact(1.);let three=Range::exact(3.);let six=Range::exact(6.);
        let clamp=|u:Range|Range::interval(u.low.clamp(0.,1.),u.high.clamp(0.,1.));
        let in_d=Range::exact(self.fade_in);let out_d=Range::exact(self.fade_out);
        let x=clamp(t.sub(Range::exact(self.start)).div(in_d));
        let y=clamp(Range::exact(self.stop).sub(t).div(out_d));
        let bound=|u:Range|{
            if !u.defined{return u;}
            // Evaluate monotone cubic Bernstein at lower and upper parameters.
            let endpoint=|p:f64|{
                let p=Range::exact(p);let p2=p.mul(p);
                three.mul(one.sub(p)).mul(p2).add(p2.mul(p))
            };
            Range::interval(endpoint(u.low).low.max(0.),endpoint(u.high).high.min(1.))
        };
        let dx=six.mul(x).mul(one.sub(x)).div(in_d);
        let dy=six.mul(y).mul(one.sub(y)).div(out_d);
        let a=bound(x);let z=bound(y);let gain=Range::exact(self.gain);
        (gain.mul(a).mul(z),gain.mul(dx.mul(z).sub(a.mul(dy))))
    }
}

fn source_matches(source:&Value,actuated:&Value,shift:Option<f64>,depth:usize,nodes:&mut usize,
    limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(6,c)?;*nodes=nodes.checked_add(1).ok_or("E_LIMIT: external force source tree extent")?;
    if depth>limits[0]||*nodes>limits[1]{return Err("E_BUDGET: external force source tree extent".into());}
    if source.is_number(){if !actuated.is_number()||!exactly(actuated,real(source)?)?{
        return Err("E_INTEGRITY: actual external force numeric literal changed".into());}return Ok(true);}
    let op=source["op"].as_str().ok_or("E_TYPE: owned source force opcode")?;
    if op=="time"{
        let same=if let Some(value)=shift{
            let shifted=operands(actuated,"add",2)?;
            &shifted[0]==source&&constant(&shifted[1],value)?
        }else{actuated==source};
        if !same{return Err("E_INTEGRITY: external force clock substitution".into());}
        return Ok(true);
    }
    if op=="constant"{
        if !constant(actuated,real(&source["value"])?)?{return Err("E_INTEGRITY: external force constant changed".into());}
        return Ok(true);
    }
    // A generic min/max tree cannot claim C1. Only a separate, authenticated
    // cyclic basis proof can override this negative smoothness result.
    let mut smooth=match op{"add"|"sub"|"mul"|"div"|"neg"|"sin"|"cos"=>true,"min"|"max"=>false,
        _=>return Err("E_TYPE: only the authorized time-only external force alphabet".into())};
    let children=source["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: external force operands")?;
    let submitted=operands(actuated,op,children.len())?;
    if matches!(op,"min"|"max")&&source["tieDerivative"]!=actuated["tieDerivative"]{
        return Err("E_INTEGRITY: external force derivative branch changed".into());
    }
    for (a,z) in children.iter().zip(submitted){
        smooth&=source_matches(a,z,shift,depth+1,nodes,limits,b,c)?;
    }
    Ok(smooth)
}

fn include(hull:&mut Option<(Range,Range)>,new:(Range,Range)){
    *hull=Some(match *hull{Some((x,dx))=>(Range::interval(x.low.min(new.0.low),x.high.max(new.0.high)),
        Range::interval(dx.low.min(new.1.low),dx.high.max(new.1.high))),None=>new});
}

pub(super) fn observe(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let clock=input["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: retained external force steps")?;
    let laws=input["laws"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual external force laws")?;
    let coupled=input["coupledForces"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual solver force components")?;
    let extent=coupled.len();
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    // Compact output and per-coordinate cursors are retained until return.
    b.reserve(bytes(extent,192)?.checked_add(bytes(clock.len(),32)?).and_then(|v|v.checked_add(4096))
        .ok_or("E_LIMIT: native continuous force clocks and output")?)?;
    let mut cells=Vec::new();cells.try_reserve_exact(clock.len()-1)?;
    let mut past=None;
    for pair in clock.windows(2){
        b.charge(32,c)?;
        let (lo,dt)=clock_projection(&pair[0],&pair[1])?;
        let hi=pair[1]["numerator"].as_i64().ok_or("E_CLOCK: retained projected numerator")? as f64
            /pair[1]["denominator"].as_u64().ok_or("E_CLOCK: retained projected denominator")? as f64;
        let actual_end=lo+dt;
        if !hi.is_finite()||hi<=lo||!actual_end.is_finite()||actual_end<=lo||past.is_some_and(|x|x!=lo){
            return Err("E_CLOCK: continuous force cannot use an aliased projected clock".into());
        }
        // Include both the projected authored boundary and the actual
        // mechanical t+dt endpoint, which may differ by one rounding step.
        cells.push(Range::interval(lo,hi.max(actual_end)));
        past=Some(hi);
    }
    let no_shape=|_:usize|->Result<Range>{Err("E_INTEGRITY: time-only force depended on physical state".into())};
    let mut written=Vec::new();written.try_reserve_exact(extent)?;written.resize(extent,1usize);
    let mut hulls=Vec::new();hulls.try_reserve_exact(extent)?;hulls.resize(extent,Some((Range::exact(0.),Range::exact(0.))));
    let mut source_certificates=Vec::new();
    let scoped=!laws[0]["solverOrdinals"].is_null();
    let mut selected_count=0usize;
    b.reserve(bytes(laws.len(),256)?)?;source_certificates.try_reserve_exact(laws.len())?;
    for law in laws{
        b.charge(12,c)?;
        let policy=if law["window"].is_null(){None}else{Some(Window::read(&law["window"])?)};
        let shift=if law["identityClock"]==true{
            if policy.is_some()||real(&law["shift"])?!=0.{return Err("E_INTEGRITY: invalid identity source clock".into());}
            None
        }else{Some(real(&law["shift"])?) };
        let source=law["source"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: original continuous force components")?;
        let mapped=law["indices"].as_array().filter(|v|v.len()==source.len()).ok_or("E_TYPE: actual retargeted force incidence")?;
        let positions=if scoped{Some(law["solverOrdinals"].as_array().filter(|v|v.len()==source.len())
            .ok_or("E_TYPE: all scoped forces must bind the actual summed force ordinal")?)}
        else if law["solverOrdinals"].is_null(){None}
        else{return Err("E_TYPE: cannot mix whole-force and subset force evidence".into());};
        let cubic=if law["cubic"].is_null(){None}else{
            Some(cubic::Cubic::bind(&law["cubic"],clock,&cells,shift.unwrap_or(0.),source.len(),b,c)?)};
        let mut verified=true;
        let mut exterior=0usize;
        for &t in &cells{b.charge(1,c)?;if policy.is_some_and(|w|w.exterior(t)){exterior+=1;}}
        for (component,(original,target)) in source.iter().zip(mapped).enumerate(){
            b.charge(12,c)?;
            let index=size(target)?;
            let next=written.get_mut(index).ok_or("E_INTEGRITY: placed force outside native coordinates")?;
            let sum=coupled[index]["args"].as_array().filter(|_|coupled[index]["op"]=="add").ok_or("E_INTEGRITY: actual additive force tree")?;
            if !constant(sum.first().ok_or("E_INTEGRITY: missing native force zero base")?,0.)?{
                return Err("E_INTEGRITY: actual force zero base changed".into());}
            let position=if let Some(row)=positions{size(&row[component])?}else{*next};
            if position<*next{return Err("E_INTEGRITY: duplicate or reordered source ordinal in actual coupled force".into());}
            let actual=sum.get(position).ok_or("E_INTEGRITY: source force omitted from actual coupled expression")?;
            *next=position.checked_add(1).ok_or("E_LIMIT: actual source force ordinal")?;
            selected_count=selected_count.checked_add(1).ok_or("E_LIMIT: actual retained force count")?;
            let source_body=if let Some(window)=policy{
                let node=operands(actual,"mul",2)?;
                // Constant-size independent recognition, not trusting a
                // self-reported C1 or user-declared source basis.
                b.reserve(32_768)?;
                let expected=window.enacted();
                let same=template_matches(&node[0],&expected)?;
                drop(expected);b.release(32_768);
                if !same{return Err("E_INTEGRITY: actual native force differs from authorized C1 taper".into());}
                &node[1]
            }else{actual};
            let mut nodes=0;
            let smooth=source_matches(original,source_body,shift,0,&mut nodes,limits,b,c)?;
            let mut channel=None;
            if let Some(field)=&cubic{field.match_program(original,component,b,c)?;}
            if smooth||cubic.as_ref().is_some_and(|field|field.complete_support){
                for &t in &cells{
                    b.charge(10,c)?;
                    // Verify the source is nonsingular even outside the
                    // taper support: native multiplication is not lazy.
                    let (force,rate)=if let Some(field)=&cubic{field.bounds(t,component,b,c)?}
                        else{evaluate_with_rate(source_body,&State{coordinate:&no_shape,velocity:&no_shape,time:Some(t)},
                            &no_shape,program,b,c)?};
                    let (gain,gain_rate)=policy.map_or((Range::exact(1.),Range::exact(0.)),|w|w.independent_bounds(t));
                    let bounded=(gain.mul(force),gain.mul(rate).add(gain_rate.mul(force)));
                    if !bounded.0.defined||!bounded.1.defined{channel=None;break;}
                    include(&mut channel,bounded);
                }
            }
            hulls[index]=match (hulls[index],channel){
                (Some((a,da)),Some((z,dz)))=>{let both=(a.add(z),da.add(dz));
                    (both.0.defined&&both.1.defined).then_some(both)},
                _=>None,
            };
            verified&=channel.is_some();
        }
        source_certificates.push(json!({"state":if verified{"proved"}else{"unresolved"},
            "sourceWindowIndex":source_certificates.len(),
            "provedExteriorZeroSteps":if verified{exterior}else{0},
            "taperJetsAgreeByIndependentBernsteinIdentity":verified&&policy.is_some(),
            "cyclicControlJets":if let Some(field)=&cubic{json!({
                "sameValueAndOneSidedTimeDerivative":true,
                "completeControlSupportOverActualClock":field.complete_support,
                "exactProjectedAuthoredEndpointPhaseCloses":field.complete_support&&field.exact_periodic_endpoint_phase,
                "untaperedSourceOnly":true})}else{Value::Null}}));
    }
    let mut actual_count=0usize;
    for (sum,last) in coupled.iter().zip(written){
        b.charge(8,c)?;
        let row=if scoped{sum["args"].as_array().filter(|v|sum["op"]=="add"&&v.len()>=last)
            .map(Vec::as_slice).ok_or("E_INTEGRITY: selected forces must come from the actual additive sum")?}
        else{operands(sum,"add",last)?};
        if !constant(&row[0],0.)?{
            return Err("E_INTEGRITY: missing actual coupled external force zero base".into());}
        actual_count=actual_count.checked_add(row.len()-1).ok_or("E_LIMIT: actual coupled force extent")?;
    }
    let omitted=actual_count.checked_sub(selected_count).ok_or("E_INTEGRITY: source force ordinals exceed the actual sum")?;
    if scoped&&omitted==0{return Err("E_INTEGRITY: scoped force observer must not impersonate a whole-sum proof".into());}
    let proved=hulls.iter().all(Option::is_some);
    let channels=hulls.into_iter().enumerate().map(|(index,hull)|match hull{
        Some((force,rate))=>json!({"coordinate":index,"force":[force.low,force.high],"timeDerivative":[rate.low,rate.high]}),
        None=>json!({"coordinate":index,"state":"unresolved"}),
    }).collect::<Vec<_>>();
    Ok(json!({"observation":{"state":if proved{"proved"}else{"unresolved"},
        "continuousPhysicalIntegrationProved":false,"actualSolverExpressionBound":true,
        "roundoffProved":false,"functionSemantics":"real-extension-of-retained-binary64-expression",
        "clockPolicy":"exact-rational-step-order-with-outward-binary64-numerical-domain",
        "scope":if scoped{"specified-external-addends-of-actual-coupled-solver-excludes-soft-feedback-and-actuator-loads"}
            else{"sum-of-placed-source-external-forces-excludes-separate-actuator-loads"},
        "unexaminedCoupledAddendCount":omitted,
        "checkedStepCount":cells.len(),"channels":channels,"sources":source_certificates}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn rationals()->Value{
        json!([{"numerator":0,"denominator":1},{"numerator":1,"denominator":1},
            {"numerator":2,"denominator":1},{"numerator":3,"denominator":1},
            {"numerator":4,"denominator":1},{"numerator":5,"denominator":1}])
    }
    fn budget()->Budget{Budget::new(2_000_000,2_000_000)}
    fn fixture()->Value{
        let window=Window{start:1.,stop:4.,fade_in:1.,fade_out:1.,gain:0.5};
        json!({"times":rationals(),"laws":[{"window":{"start":1.,"stop":4.,"fadeIn":1.,"fadeOut":1.,"gain":0.5},
            "source":[{"op":"sin","args":[{"op":"time"}]}],"indices":[0],"shift":0.25,"identityClock":false}],
            "coupledForces":[args("add",vec![lit(0.),args("mul",vec![window.enacted(),
                args("sin",vec![args("add",vec![json!({"op":"time"}),lit(0.25)])])])])]})
    }
    #[test]fn bounds_actual_force_and_rate_at_off_clock_probes(){
        let mut b=budget();let c=AtomicBool::new(false);
        let result=observe(&json!({"maximumExpressionDepth":30,"maximumExpressionNodes":2048}),&fixture(),&mut b,&c).unwrap();
        let row=&result["observation"];
        assert_eq!(row["state"],"proved");
        assert_eq!(row["sources"][0]["provedExteriorZeroSteps"],2);
        let f=&row["channels"][0]["force"];let df=&row["channels"][0]["timeDerivative"];
        for i in 0..=1250{let t=f64::from(i)/250.;
            let u=(t-1.).clamp(0.,1.);let z=(4.-t).clamp(0.,1.);
            let s=|x:f64|x*x*(3.-2.*x);let ds=|x:f64|6.*x*(1.-x);
            let gain=0.5*s(u)*s(z);let d_gain=0.5*(ds(u)*s(z)-s(u)*ds(z));
            let (f_actual,d_actual)=(gain*libm::sin(t+0.25),d_gain*libm::sin(t+0.25)+gain*libm::cos(t+0.25));
            assert!(real(&f[0]).unwrap()<=f_actual&&f_actual<=real(&f[1]).unwrap());
            assert!(real(&df[0]).unwrap()<=d_actual&&d_actual<=real(&df[1]).unwrap());
        }
    }
    #[test]fn mixed_force_observer_binds_the_external_addend_at_its_real_solver_ordinal(){
        let mut input=fixture();
        input["coupledForces"][0]["args"].as_array_mut().unwrap().insert(1,
            args("mul",vec![lit(-3.),json!({"op":"coordinate","index":0})]));
        input["laws"][0]["solverOrdinals"]=json!([2]);
        let mut b=budget();let c=AtomicBool::new(false);
        let program=json!({"maximumExpressionDepth":30,"maximumExpressionNodes":2048});
        let observed=observe(&program,&input,&mut b,&c).unwrap();
        assert_eq!(observed["observation"]["state"],"proved");
        assert_eq!(observed["observation"]["unexaminedCoupledAddendCount"],1);
        assert!(observed["observation"]["scope"].as_str().unwrap().contains("excludes-soft-feedback"));
        input["laws"][0]["solverOrdinals"]=json!([1]);
        assert!(observe(&program,&input,&mut b,&c).is_err());
    }
    #[test]fn endpoint_agreement_cannot_authorize_an_extra_unbound_force(){
        let mut input=fixture();
        // The real sine at exact integer multiples of pi hides between knots.
        input["coupledForces"][0]["args"].as_array_mut().unwrap().push(
            args("sin",vec![args("mul",vec![lit(std::f64::consts::PI),json!({"op":"time"})])]));
        let mut b=budget();let c=AtomicBool::new(false);
        assert!(observe(&json!({"maximumExpressionDepth":30,"maximumExpressionNodes":2048}),&input,&mut b,&c).is_err());
    }
}
