//! Signed one-way forcing from retargeted K06 laws to a fixed fluid domain.
//! Force is converted to uniform horizontal acceleration via an explicit
//! effective mass. No solid reaction or spatially distributed load is inferred.
use super::*;
#[path="owned_mechanics_fluid_smooth_drive.rs"]mod smooth;
use smooth::Smooth;

pub(super) struct Resolved{
    pub config:Value,pub receipts:Value,pub schedules:Vec<Schedule>,
}
pub(super) struct Schedule{
    pub initial:[f64;2],pub rate:[f64;2],pub peak:[f64;2],
    initial_range:[interval::Range;2],rate_range:[interval::Range;2],
    smooth:Option<Smooth>,
}
const ZERO:interval::Range=interval::Range{low:0.,high:0.,defined:true};
impl Schedule{
    fn with_direct(initial:[f64;2])->Self{
        Self{initial,rate:[0.;2],peak:initial.map(f64::abs),
            initial_range:initial.map(interval::Range::exact),rate_range:[ZERO;2],smooth:None}
    }
    fn add(&mut self,lane:usize,law:Law,mass:f64)->Result<()>{
        use interval::Range;
        self.initial[lane]+=law.begin/mass;
        self.rate[lane]+=law.rate/mass;
        self.initial_range[lane]=self.initial_range[lane].add(law.begin_range.div(Range::exact(mass)));
        self.rate_range[lane]=self.rate_range[lane].add(law.rate_range.div(Range::exact(mass)));
        if !self.initial[lane].is_finite()||!self.rate[lane].is_finite()||
            !self.initial_range[lane].defined||!self.rate_range[lane].defined{
            return Err("E_NUMERIC: aggregate K06 liquid acceleration".into());
        }
        Ok(())
    }
    fn certify(&mut self,width:interval::Range)->Result<()>{
        for k in 0..2{
            let end=self.initial_range[k].add(self.rate_range[k].mul(width));
            if !end.defined{return Err("E_NUMERIC: complete affine liquid forcing range".into());}
            let start=self.initial_range[k];
            let affine=[start.low,start.high,end.low,end.high].into_iter().map(f64::abs).fold(0.,f64::max);
            self.peak[k]=if let Some(row)=&self.smooth{
                let bound=interval::Range::exact(affine).add(interval::Range::exact(row.magnitude(k,0)));
                if !bound.defined{return Err("E_NUMERIC: combined original smooth liquid forcing peak".into());}
                bound.high
            }else{affine};
        }
        Ok(())
    }
    pub(super) fn time_varying(&self)->bool{
        self.smooth.is_some()||self.rate_range.iter().any(|bound|bound.low!=0.||bound.high!=0.)
    }
    pub(super) fn numerical_impulse(&self,elapsed:f64,drag:f64,dt:f64,alpha:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
        let product=drag*dt;
        let beta=if product<0.5{
            let(mut term,mut sum)=(0.5,0.5);
            for k in 1..=16{b.charge(4,c)?;term*= -product/f64::from(k+2);sum+=term;}
            dt*dt*sum
        }else{(dt-alpha)/drag};
        let mut values=std::array::from_fn(|k|alpha*(self.initial[k]+elapsed*self.rate[k])+beta*self.rate[k]);
        if let Some(row)=&self.smooth{
            let added=row.numerical(elapsed,drag,dt,b,c)?;
            for k in 0..2{values[k]+=added[k];}
        }
        if values.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual affine liquid body impulse".into());}
        Ok(values)
    }
    pub(super) fn independent_impulse(&self,elapsed:f64,drag:f64,dt:f64,alpha:interval::Range,
        b:&mut Budget,c:&AtomicBool)->Result<[interval::Range;2]>{
        use interval::Range;
        let x=Range::exact(drag).mul(Range::exact(dt));
        let beta=if x.defined&&x.high<=0.5{
            let mut term=Range::exact(0.5);let mut sum=term;
            for k in 1..=24{b.charge(16,c)?;term=term.mul(x.neg()).div(Range::exact(f64::from(k+2)));sum=sum.add(term);}
            let next=term.mul(x).div(Range::exact(27.));
            let tail=next.low.abs().max(next.high.abs());
            sum.add(Range::interval(-tail,tail)).mul(Range::exact(dt).square())
        }else{Range::exact(dt).sub(alpha).div(Range::exact(drag))};
        let mut out=std::array::from_fn(|k|self.initial_range[k].add(self.rate_range[k].mul(Range::exact(elapsed)))
            .mul(alpha).add(self.rate_range[k].mul(beta)));
        if let Some(row)=&self.smooth{
            let added=row.independent(elapsed,drag,dt,b,c)?;
            for k in 0..2{out[k]=out[k].add(added[k]);}
        }
        if out.iter().any(|v|!v.defined){return Err("E_EVIDENCE: independently enclosed affine liquid body impulse".into());}
        Ok(out)
    }
}
#[derive(Clone,Copy)]
struct Law{
    begin:f64,rate:f64,begin_range:interval::Range,rate_range:interval::Range,whole:interval::Range,
}

pub(super) fn resolve(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Resolved>>{
    let raw=&input["clippedForceWindows"];
    if raw.is_null(){return Ok(None);}
    let windows=array(raw)?;
    if windows.is_empty(){return Ok(None);}
    let config=&input["channel"];
    // Do not publish a force receipt for an unobserved reaction on the
    // fluid. The existing independent operators validate their complete
    // signed parameters again against the actual admitted cell domain.
    if config["momentumVerification"].is_null()||config["energyVerification"].is_null(){
        return Err("E_EVIDENCE: clipped liquid force needs independent momentum and energy observations".into());
    }
    let times=array(&input["times"])?;
    if windows.len()+1!=times.len(){return Err("E_CLOCK: complete clipped-force liquid schedule".into());}
    let policy=&program["fluid"]["clippedForcePolicy"];
    let allow_affine=policy["schema"]=="asterion.native-liquid-clipped-affine-force/1";
    let allow_smooth=policy["schema"]=="asterion.native-liquid-clipped-smooth-force/1";
    if !allow_affine&&!allow_smooth&&policy["schema"]!="asterion.native-liquid-clipped-constant-force/1"{
        return Err("E_SCOPE: liquid has no signed clipped-force conversion authority".into());
    }
    let routes=array(&policy["routes"])?;
    let bindings=array(&input["bindings"])?;
    if routes.is_empty(){return Err("E_SCOPE: nonempty signed liquid force routes".into());}
    let vertical=size(&config["verticalAxis"])?;
    if vertical>=3{return Err("E_BINDING: liquid vertical axis".into());}
    let across=!config["grid"].is_null();
    let mut horizontal=(0..3).filter(|axis|*axis!=vertical);
    let primary=horizontal.next().ok_or("E_BINDING: first liquid horizontal axis")?;
    let secondary=horizontal.next().ok_or("E_BINDING: second liquid horizontal axis")?;
    let mut indexed=std::collections::BTreeMap::new();
    b.reserve(bytes(routes.len(),256)?)?;
    for route in routes{
        b.charge(96,c)?;
        let source=&route["source"];
        let ns=label(&source["namespace"],b,c)?;
        let revision=label(&source["revision"],b,c)?;
        let object=label(&source["object"],b,c)?;
        let driver=label(&route["driver"],b,c)?;
        let coordinate=size(&route["coordinate"])?;
        let bind=bindings.get(coordinate).ok_or("E_BINDING: liquid driver receiver coordinate")?;
        let axis=size(&bind["axis"])?;
        let lane=if axis==primary{Some(0)}else if across&&axis==secondary{Some(1)}else{None};
        let mass=real(&route["effectiveMassKg"])?;
        let cap=real(&route["maximumAbsoluteForceNewtons"])?;
        if bind["kind"]!="component"||bind["id"]!=config["component"]||
            bind["frame"]!="world"||bind["unit"]!="m"||axis>=3||mass<=0.||cap<=0.||
            indexed.insert((ns,revision,object,driver,coordinate),(axis,lane,mass,cap)).is_some(){
            return Err("E_BINDING: unique signed native-world liquid force route with positive mass and limit".into());
        }
    }
    let along=array(&config["accelerationMetresPerSecondSquared"])?;
    let transverse=if across{Some(array(&config["grid"]["accelerationAcrossMetresPerSecondSquared"])?)}else{None};
    if along.len()!=windows.len()||transverse.is_some_and(|v|v.len()!=windows.len()){
        return Err("E_CLOCK: base liquid acceleration has one value per signed interval".into());
    }
    let mut resolved=super::super::copy(config,b,c)?;
    b.reserve(bytes(windows.len(),768)?)?;
    let mut receipts=Vec::with_capacity(windows.len());
    b.reserve(bytes(windows.len(),std::mem::size_of::<Schedule>())?)?;
    let mut schedules=Vec::with_capacity(windows.len());
    for (i,window) in windows.iter().enumerate(){
        b.charge(96,c)?;
        let clock=&window["clock"];
        let (start,_)=cycle::clock_projection(&times[i],&times[i+1])?;
        let source_begin=interval::rational_clock_key(cycle::rational(&times[i])?);
        let source_end=interval::rational_clock_key(cycle::rational(&times[i+1])?);
        if clock["units"]!="s"||clock["start"]!=times[i]||clock["end"]!=times[i+1]{
            return Err("E_CLOCK: clipped liquid force does not cover its exact original interval".into());
        }
        let forces=array(&window["forces"])?;
        if forces.len()!=routes.len(){return Err("E_SCOPE: every actual liquid force and every signed route must be accounted for".into());}
        let (schedule,observed,at_start,initial_rate)=b.with_live_scope(|b|->Result<_>{
            b.reserve(bytes(forces.len(),1280)?)?;
            let mut observed=std::collections::BTreeMap::new();
            for force in forces{
                b.charge(96,c)?;
                let source=&force["source"];
                let key=(label(&source["namespace"],b,c)?,label(&source["revision"],b,c)?,
                    label(&source["object"],b,c)?,label(&force["driver"],b,c)?,size(&force["coordinate"])?);
                let &(axis,lane,mass,cap)=indexed.get(&key).ok_or("E_BINDING: unadmitted pinned K06 force or coordinate in liquid")?;
                if force["forceUnit"]!="N"{return Err("E_BINDING: liquid force conversion requires native newtons".into());}
                let expression=&force["expression"];
                let (law,jets)=if allow_smooth{
                    let (begin,rate,begin_range,whole)=smooth::admit(expression,program,start,source_begin,source_end,b,c)?;
                    (Law{begin,rate,begin_range,rate_range:whole[1],whole:whole[0]},Some(whole))
                }else if allow_affine{
                    (affine_force(expression,program,start,source_begin,source_end,b,c)?,None)
                }else{(constant_law(expression,program,b,c)?,None)};
                if lane.is_none()&&(law.whole.low!=0.||law.whole.high!=0.||law.begin!=0.||law.rate!=0.){
                    return Err("E_SCOPE: nonzero clipped force on an unsupported liquid axis".into());
                }
                if law.whole.low< -cap||law.whole.high>cap||
                    observed.insert(key,(axis,lane,law,mass,expression,jets)).is_some(){
                    return Err("E_RANGE: bounded and unique actual K06 liquid force contribution".into());
                }
            }
            if !window["observers"].is_null(){
                let mut drivers=std::collections::BTreeSet::new();
                for &(ns,revision,object,driver,_) in observed.keys(){
                    b.charge(32,c)?;b.reserve(128)?;drivers.insert((ns,revision,object,driver));
                }
                for control in array(&window["observers"])?{
                    b.charge(24,c)?;
                    for field in array(&control["fields"])?{
                        b.charge(48,c)?;
                        let source=&field["source"];
                        let key=(label(&source["namespace"],b,c)?,label(&source["revision"],b,c)?,
                            label(&source["object"],b,c)?,label(&field["id"],b,c)?);
                        if !drivers.remove(&key){
                            return Err("E_BINDING: duplicate or unadmitted clipped liquid observer".into());
                        }
                    }
                }
            }
            // Sum in signed-key order so changing equivalent selection order
            // cannot change the numerical trajectory or reproducibility.
            let mut schedule=Schedule::with_direct([real(&along[i])?,transverse.map(|v|real(&v[i])).transpose()?.unwrap_or(0.)]);
            let mut receipt=Vec::with_capacity(observed.len());
            let mut at_start=schedule.initial;let mut initial_rate=schedule.rate;
            let smooth=if allow_smooth{b.reserve(1024)?;Some(Smooth::new(policy,program,source_begin,start)?)}else{None};
            schedule.smooth=smooth;
            for ((namespace,revision,object,driver,coordinate),(axis,lane,law,mass,expression,jets)) in observed{
                b.charge(48,c)?;
                if let Some(lane)=lane{
                    at_start[lane]+=law.begin/mass;initial_rate[lane]+=law.rate/mass;
                    if let Some(smooth)=&mut schedule.smooth{
                        smooth.add(lane,expression,mass,jets.ok_or("E_INTEGRITY: admitted original smooth force jet")?,b,c)?;
                    }else{schedule.add(lane,law,mass)?;}
                }
                for label in [namespace,revision,object,driver]{b.reserve(label.len() as u64)?;}
                receipt.push(json!({"source":{"namespace":namespace,"revision":revision,"object":object},
                    "driver":driver,"coordinate":coordinate,"forceNewtons":law.begin,"forceRateNewtonsPerSecond":law.rate,
                    "effectiveMassKg":mass,"worldAxis":axis,"effectiveLane":lane,
                    "sourceForceEnclosureNewtons":[law.whole.low,law.whole.high],
                    "accelerationMetresPerSecondSquared":law.begin/mass}));
            }
            if at_start.iter().chain(&initial_rate).any(|v|!v.is_finite()){
                return Err("E_NUMERIC: combined initial clipped force acceleration and rate".into());
            }
            schedule.certify(source_end.sub(source_begin))?;
            Ok((schedule,receipt,at_start,initial_rate))
        })?;
        let observed=Value::Array(observed);
        let retained=super::super::held(&observed,b,c)?;b.reserve(retained)?;
        if let Some(smooth)=&schedule.smooth{b.reserve(smooth.footprint())?;}
        resolved["accelerationMetresPerSecondSquared"][i]=json!(at_start[0]);
        if across{resolved["grid"]["accelerationAcrossMetresPerSecondSquared"][i]=json!(at_start[1]);}
        let mut receipt=json!({"start":times[i],"end":times[i+1],"sources":observed,
            "effectiveAlongAcrossAcceleration":at_start,"effectiveAlongAcrossAccelerationRate":initial_rate});
        if let Some(smooth)=&schedule.smooth{receipt["actualSmoothForceIntegration"]=smooth.receipt();}
        receipts.push(receipt);
        schedules.push(schedule);
    }
    Ok(Some(Resolved{config:resolved,receipts:Value::Array(receipts),schedules}))
}

/// Retargeting can wrap even a constant source in a full rotation/scale
/// tree. Admit the actual expression with no state or clock available to
/// either evaluator; do not identify constancy from matching samples.
fn constant_force(expression:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,interval::Range)>{
    b.with_live_scope(|b|{
        fn check(node:&Value,depth:usize,maximum_depth:usize,left:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
            b.charge(16,c)?;
            *left=left.checked_sub(1).ok_or("E_LIMIT: actual clipped force expression work")?;
            if depth>maximum_depth{return Err("E_LIMIT: actual clipped force expression depth".into());}
            if node.is_number(){return Ok(());}
            let op=node["op"].as_str().ok_or("E_TYPE: actual clipped force opcode")?;
            if op=="constant"{return Ok(());}
            if matches!(op,"time"|"coordinate"|"velocity"|"field"|"field-derivative"){
                return Err("E_SCOPE: liquid drive must be constant over the entire interval, not sampled from a state/time law".into());
            }
            for child in array(&node["args"])?{check(child,depth+1,maximum_depth,left,b,c)?;}
            Ok(())
        }
        let mut left=size(&program["maximumExpressionNodes"])?;
        let depth=size(&program["maximumExpressionDepth"])?;
        check(expression,0,depth,&mut left,b,c)?;
        let forbidden=|_|Err("E_SCOPE: no receiving state in a constant liquid force".into());
        let bound=interval::evaluate(expression,&interval::State{coordinate:&forbidden,velocity:&forbidden,time:None},program,b,c)?;
        let actual=super::super::expression::scalar(expression,super::super::expression::State{
            coordinates:&[],velocity:&[],time:None},program,b,c)?;
        if !bound.defined||actual<bound.low||actual>bound.high{
            return Err("E_EVIDENCE: clipped native force does not agree with an independent enclosing evaluation".into());
        }
        Ok((actual,bound))
    })
}

fn constant_law(expression:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Law>{
    let (begin,bound)=constant_force(expression,program,b,c)?;
    Ok(Law{begin,rate:0.,begin_range:bound,rate_range:ZERO,whole:bound})
}

fn affine_force(expression:&Value,program:&Value,start:f64,first:interval::Range,end:interval::Range,
    b:&mut Budget,c:&AtomicBool)->Result<Law>{
    use interval::Range;
    b.with_live_scope(|b|{
        let mut left=size(&program["maximumExpressionNodes"])?;
        let depth=size(&program["maximumExpressionDepth"])?;
        let Some((_,has_time))=super::super::affine_time::parse(expression,0,&mut left,depth,b,c)?else{
            // State-free constant operators may have no affine grammar
            // representation. They still use the existing independent gate.
            return constant_law(expression,program,b,c);
        };
        if !has_time{return constant_law(expression,program,b,c);}
        let forbidden=|_|Err("E_SCOPE: liquid force is not a function of receiver state".into());
        let eval=|time,b:&mut Budget|interval::evaluate_with_second(expression,
            &interval::State{coordinate:&forbidden,velocity:&forbidden,time:Some(time)},&forbidden,None,program,b,c);
        let (begin_range,_,_)=eval(first,b)?;
        let (whole,rate_range,curvature)=eval(Range::interval(first.low,end.high),b)?;
        let scalars=super::super::expression::State{coordinates:&[],velocity:&[],time:Some(start)};
        let (begin,gradient)=super::super::expression::sparse(expression,scalars,program,b,c)?;
        let rate=gradient.time;
        if !curvature.defined||curvature.low!=0.||curvature.high!=0.||
            !whole.defined||!begin_range.defined||!rate_range.defined||
            begin<begin_range.low||begin>begin_range.high||rate<rate_range.low||rate>rate_range.high{
            return Err("E_EVIDENCE: actual time-affine force and its zero curvature must be independently enclosed".into());
        }
        Ok(Law{begin,rate,begin_range,rate_range,whole})
    })
}

fn label<'a>(value:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<&'a str>{
    let s=value.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual pinned liquid force identity")?;
    b.charge(1+s.len() as u64,c)?;
    Ok(s)
}

#[cfg(test)]
mod future_affine_source_fixtures{
    use super::*;
    #[test]
    fn exact_ramp_impulse_includes_the_within_step_force_and_weighted_drag(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut schedule=Schedule::with_direct([0.,0.]);
        let law=Law{begin:1.,rate:2.,begin_range:interval::Range::exact(1.),rate_range:interval::Range::exact(2.),
            whole:interval::Range::interval(1.,3.)};
        schedule.add(0,law,1.).unwrap();
        schedule.certify(interval::Range::exact(1.)).unwrap();
        let elapsed=0.25;
        let dt=0.25;
        let expected=1.5*dt+dt*dt;
        let numerical=schedule.numerical_impulse(elapsed,0.,dt,dt,&mut b,&c).unwrap();
        assert_eq!(numerical,[expected,0.]);
        let a=schedule.independent_impulse(elapsed,0.,dt,interval::Range::exact(dt),&mut b,&c).unwrap();
        assert!(a[0].low<=expected&&expected<=a[0].high);
        for drag in [1e-14,0.125,2.,4.]{
            let (_,alpha)=source_integral(drag,dt).unwrap();
            let numerical=schedule.numerical_impulse(elapsed,drag,dt,alpha,&mut b,&c).unwrap();
            assert!(numerical[0]>1.5*alpha&&numerical[0]<expected);
            // The independently recovered constant kernel is bracketed here;
            // the production momentum observer obtains its directed value
            // from decay_and_drive, never from source_integral above.
            let alpha_bound=interval::Range::interval(alpha-1e-15,alpha+1e-15);
            let proof=schedule.independent_impulse(elapsed,drag,dt,alpha_bound,&mut b,&c).unwrap();
            assert!(proof[0].low<=numerical[0]&&numerical[0]<=proof[0].high);
        }
    }
}
