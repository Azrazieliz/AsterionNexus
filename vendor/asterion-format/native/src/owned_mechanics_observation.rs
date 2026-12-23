//! Actual source-owned observables on the retained receiving trajectory.
//! Storage is measured from the computed endpoints; flux is independently
//! enclosed over the entire same linear/Hermite path. No balance residual is
//! inserted as an invented source/sink. An exhausted enclosure stays unknown.
use super::{bytes,continuous::Path,copy,interval,real,size,Budget,Result};
use interval::Range;
use serde_json::{json,Map,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

#[derive(Clone,Copy)]struct Slice{low:f64,high:f64,depth:usize}
struct Bound{range:Range,partitions:usize,complete:bool,method:&'static str}
fn scope<'a>(value:&'a Value,name:&str)->Result<&'a str>{value[name].as_str().filter(|v|!v.is_empty()).ok_or_else(||format!("E_TYPE: actual observation {name}").into())}
fn numeric(value:Range)->Value{if value.defined{json!([value.low,value.high])}else{Value::Null}}
fn center(value:Range)->Option<f64>{if !value.defined{return None;}let middle=value.low*0.5+value.high*0.5;middle.is_finite().then_some(middle)}
fn radius(value:Range,middle:f64)->f64{let deviation=Range::exact(middle).sub(value);deviation.low.abs().max(deviation.high.abs())}
fn state_digest(coordinates:&[f64],velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.charge(u64::try_from(coordinates.len().checked_add(velocity.len()).ok_or("E_LIMIT: actual path identity extent")?)?,c)?;
    let mut hash=Sha256::new();hash.update(b"asterion.actual-motion-path-state/1\0");hash.update((coordinates.len()as u64).to_le_bytes());
    for value in coordinates.iter().chain(velocity){hash.update(value.to_bits().to_le_bytes());}b.reserve(128)?;Ok(format!("{:x}",hash.finalize()))
}
fn evaluate(expr:&Value,path:&Path<'_>,start:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let coordinate=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
    interval::evaluate(expr,&interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(start).add(u.mul(Range::exact(path.dt))))},program,b,c)
}
// Integrate source-affine rates from the actual receiving trajectory
// analytically. Otherwise a wide rate interval used as a Riemann rectangle
// can make a simple exactly supported conservation check computationally
// infeasible even with separately verified linear/cubic solver state.
fn integral_affine(expr:&Value,path:&Path<'_>,start:f64,depth:usize,limits:[usize;2],visited:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    b.charge(1,c)?;
    *visited=visited.checked_add(1).ok_or("E_LIMIT: analytic flux expression extent")?;
    if depth>limits[0]||*visited>limits[1]{return Ok(None);}
    let dt=Range::exact(path.dt);
    if expr.is_number(){return Ok(Some(Range::exact(real(expr)?).mul(dt)));}
    match expr["op"].as_str(){
        Some("constant")=>Ok(Some(Range::exact(real(&expr["value"])?).mul(dt))),
        Some("time")=>Ok(Some(Range::exact(start).add(dt.mul(Range::exact(0.5))).mul(dt))),
        Some("coordinate"|"velocity")=>{
            let index=size(&expr["index"])?;
            let q0=path.value(index,Range::exact(0.),false)?;
            let q1=path.value(index,Range::exact(1.),false)?;
            if expr["op"]=="velocity"{
                return Ok(Some(if q0.low==q1.low{Range::exact(0.)}else{q1.sub(q0)}));
            }
            let mean=q0.mul(Range::exact(0.5)).add(q1.mul(Range::exact(0.5))).mul(dt);
            if !path.cubic{return Ok(Some(mean));}
            let v0=path.value(index,Range::exact(0.),true)?;
            let v1=path.value(index,Range::exact(1.),true)?;
            let impulse=if v0.low==v1.low{Range::exact(0.)}else{v0.sub(v1)};
            Ok(Some(mean.add(impulse.mul(dt.square()).div(Range::exact(12.)))))
        }
        Some("add"|"sub"|"neg")=>{
            let op=expr["op"].as_str().unwrap_or_default();
            let Some(args)=expr["args"].as_array()else{return Ok(None);};
            if args.is_empty()||op=="sub"&&args.len()!=2||op=="neg"&&args.len()!=1{return Ok(None);}
            let mut value=Range::exact(0.);
            for(i,arg) in args.iter().enumerate(){
                let Some(term)=integral_affine(arg,path,start,depth+1,limits,visited,b,c)?else{return Ok(None);};
                value=value.add(if op=="neg"||op=="sub"&&i==1{term.neg()}else{term});
            }
            Ok(Some(value))
        }
        Some("mul")=>{
            let Some(args)=expr["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
            let constant=|v:&Value|if v.is_number(){v.as_f64()}else if v["op"]=="constant"{v["value"].as_f64()}else{None};
            for i in 0..2{
                if let Some(scale)=constant(&args[i]){
                    b.charge(1,c)?;
                    *visited=visited.checked_add(1).ok_or("E_LIMIT: analytic flux constant extent")?;
                    if *visited>limits[1]||depth>=limits[0]{return Ok(None);}
                    return Ok(integral_affine(&args[1-i],path,start,depth+1,limits,visited,b,c)?
                        .map(|term|term.mul(Range::exact(scale))));
                }
            }
            Ok(None)
        }
        _=>Ok(None),
    }
}
const POLYNOMIAL_DEGREE:usize=12;
const ZERO:Range=Range{low:0.,high:0.,defined:true};
#[derive(Clone,Copy)]
struct Polynomial{terms:[Range;POLYNOMIAL_DEGREE+1],degree:usize}
impl Polynomial{
    fn with(values:&[Range])->Self{
        let mut terms=[ZERO;POLYNOMIAL_DEGREE+1];terms[..values.len()].copy_from_slice(values);
        Self{terms,degree:values.len()-1}
    }
    fn add(mut self,other:Self,negative:bool)->Self{
        self.degree=self.degree.max(other.degree);
        for k in 0..=other.degree{
            self.terms[k]=self.terms[k].add(if negative{other.terms[k].neg()}else{other.terms[k]});
        }
        self
    }
    fn multiply(self,other:Self,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let degree=self.degree+other.degree;
        if degree>POLYNOMIAL_DEGREE{return Ok(None);}
        let mut terms=[ZERO;POLYNOMIAL_DEGREE+1];
        for i in 0..=self.degree{for j in 0..=other.degree{
            b.charge(6,c)?;terms[i+j]=terms[i+j].add(self.terms[i].mul(other.terms[j]));
        }}
        Ok(Some(Self{terms,degree}))
    }
    fn integral(self,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        let mut sum=ZERO;
        for (i,coefficient) in self.terms[..=self.degree].iter().enumerate(){
            b.charge(8,c)?;sum=sum.add(coefficient.div(Range::exact((i+1)as f64)));
        }
        Ok(sum.mul(Range::exact(dt)))
    }
}
// Directed coefficient construction for actual source-polynomial flux,
// such as velocity-times-position or quadratic energy rates. Unsupported
// operations keep independent partitioned bounds; nothing is approximated
// into the polynomial input to force a result.
fn flux_polynomial(expr:&Value,path:&Path<'_>,time:f64,depth:usize,limits:[usize;2],visited:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    b.charge(8,c)?;
    *visited=visited.checked_add(1).ok_or("E_LIMIT: actual flux polynomial source size")?;
    if depth>limits[0]||*visited>limits[1]{return Ok(None);}
    if expr.is_number(){return Ok(Some(Polynomial::with(&[Range::exact(real(expr)?)])));}
    let dt=Range::exact(path.dt);
    match expr["op"].as_str(){
        Some("constant")=>Ok(Some(Polynomial::with(&[Range::exact(real(&expr["value"])?)]))),
        Some("time")=>Ok(Some(Polynomial::with(&[Range::exact(time),dt]))),
        Some("coordinate"|"velocity")=>{
            b.charge(144,c)?;
            let index=size(&expr["index"])?;
            let q0=path.value(index,Range::exact(0.),false)?;
            let q1=path.value(index,Range::exact(1.),false)?;
            let delta=if q0.defined&&q1.defined&&q0.low==q1.low{ZERO}else{q1.sub(q0)};
            let velocity=expr["op"]=="velocity";
            if !path.cubic{
                return Ok(Some(if velocity{Polynomial::with(&[delta.div(dt)])}else{Polynomial::with(&[q0,delta])}));
            }
            let v0=path.value(index,Range::exact(0.),true)?;
            let v1=path.value(index,Range::exact(1.),true)?;
            let first=dt.mul(v0);
            let second=delta.mul(Range::exact(3.)).sub(dt.mul(v0.mul(Range::exact(2.)).add(v1)));
            let third=delta.mul(Range::exact(-2.)).add(dt.mul(v0.add(v1)));
            Ok(Some(if velocity{Polynomial::with(&[v0,second.mul(Range::exact(2.)).div(dt),third.mul(Range::exact(3.)).div(dt)])}
                else{Polynomial::with(&[q0,first,second,third])}))
        }
        Some("add"|"sub"|"neg"|"mul")=>{
            let op=expr["op"].as_str().unwrap_or_default();
            let Some(args)=expr["args"].as_array()else{return Ok(None);};
            if args.is_empty()||op=="sub"&&args.len()!=2||op=="neg"&&args.len()!=1{return Ok(None);}
            let mut value=Polynomial::with(&[if op=="mul"{Range::exact(1.)}else{ZERO}]);
            for(i,arg) in args.iter().enumerate(){
                let Some(term)=flux_polynomial(arg,path,time,depth+1,limits,visited,b,c)?else{return Ok(None);};
                if op=="mul"{
                    let Some(product)=value.multiply(term,b,c)?else{return Ok(None);};value=product;
                }else{value=value.add(term,op=="neg"||op=="sub"&&i==1);}
            }
            Ok(Some(value))
        }
        _=>Ok(None),
    }
}
fn analytic_rate(expr:&Value,path:&Path<'_>,start:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let baseline=b.live_bytes;
    let coordinate=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
    let acceleration=|index|path.acceleration(index,u);
    let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(start).add(u.mul(Range::exact(path.dt))))};
    let result=interval::evaluate_with_rate(expr,&state,&acceleration,program,b,c).map(|(_,rate)|rate);
    b.live_bytes=baseline;result
}
fn analytic_centered_integral(expr:&Value,path:&Path<'_>,start:f64,slice:Slice,span:Range,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    // At depth <= 51 both ends and their dyadic midpoint are exact binary64
    // subdivision addresses. A coincident midpoint cannot carry a proof.
    if slice.depth>=52{return Ok(None);}
    let middle=slice.low+(slice.high-slice.low)*0.5;
    if !(slice.low<middle&&middle<slice.high){return Ok(None);}
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let u=Range::interval(slice.low,slice.high);
        let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
        let acceleration=|i|path.acceleration(i,u);let jerk=|i|path.jerk(i);
        let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(start).add(u.mul(Range::exact(path.dt))))};
        let(_,_,rate)=interval::evaluate_with_second(expr,&state,&acceleration,Some(&jerk),program,b,c)?;
        if !rate.defined{return Ok(None);}
        let mid=evaluate(expr,path,start,Range::exact(middle),program,b,c)?;
        if !mid.defined{return Ok(None);}
        let physical_width=span.mul(Range::exact(path.dt));
        let magnitude=Range::exact(rate.low.abs().max(rate.high.abs()));
        // Integral of the Taylor remainder about the cell midpoint is
        // bounded by h^3 sup |f''| / 24 in actual SI seconds.
        let error=magnitude.mul(physical_width.square()).mul(physical_width).div(Range::exact(24.));
        if !error.defined||error.high<0.{return Ok(None);}
        let interval=mid.mul(physical_width).add(Range::interval(-error.high,error.high));
        Ok(interval.defined.then_some(interval))
    })();
    b.live_bytes=baseline;result
}
fn integrate(expr:&Value,path:&Path<'_>,start:f64,tolerance:f64,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Bound>{
    let policy=&program["continuous"];let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;let width=real(&policy["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.||tolerance<0.{return Err("E_TYPE: bounded real native flux enclosure policy".into());}
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    let mut visited=0;
    if let Some(range)=integral_affine(expr,path,start,0,limits,&mut visited,b,c)?{
        if center(range).is_some_and(|middle|radius(range,middle)<=tolerance){
            return Ok(Bound{range,partitions:1,complete:true,method:"analytic-outward-affine-on-exact-native-coordinate-path"});
        }
    }
    let supported_depth=limits[0].min(64);
    let held_poly=bytes(supported_depth+1,2048)?;
    if held_poly<=b.max_bytes.saturating_sub(b.live_bytes){
        b.reserve(held_poly)?;
        let polynomial=(||->Result<Option<Range>>{
            let mut count=0usize;
            flux_polynomial(expr,path,start,0,[supported_depth,limits[1]],&mut count,b,c)?
                .map(|form|form.integral(path.dt,b,c)).transpose()
        })();
        b.release(held_poly);
        if let Some(range)=polynomial?{
            if center(range).is_some_and(|middle|radius(range,middle)<=tolerance){
                return Ok(Bound{range,partitions:1,complete:true,method:"analytic-outward-actual-native-polynomial"});
            }
        }
    }
    let held=bytes(depth+2,std::mem::size_of::<Slice>())?;b.reserve(held)?;let mut pending=Vec::new();pending.try_reserve_exact(depth+2)?;pending.push(Slice{low:0.,high:1.,depth:0});
    let mut total=Range::exact(0.);let mut visited=0usize;let mut partitions=0usize;let mut cursor=0.;let mut complete=true;let mut analytic=false;
    while let Some(slice)=pending.pop(){b.charge(1,c)?;let parameter=Range::interval(slice.low,slice.high);
        let admitted=visited<maximum;
        let bound=if admitted{visited+=1;evaluate(expr,path,start,parameter,program,b,c)?}else{Range::interval(f64::NEG_INFINITY,f64::INFINITY)};
        let span=Range::exact(slice.high).sub(Range::exact(slice.low));let mut integral=bound.mul(span).mul(Range::exact(path.dt));
        let allowed=tolerance*(slice.high-slice.low);
        let sufficiently_precise=|enclosure|center(enclosure).is_some_and(|middle|radius(enclosure,middle)<=allowed);
        let mut used_center=false;
        if admitted&&integral.defined&&!sufficiently_precise(integral){
            if let Some(tighter)=analytic_centered_integral(expr,path,start,slice,span,program,b,c)?{
                let intersection=Range::interval(tighter.low.max(integral.low),tighter.high.min(integral.high));
                if !intersection.defined{return Err("E_INVARIANT: independent whole-cell flux bounds disagree".into());}
                integral=intersection;used_center=true;
            }
        }
        let precise=sufficiently_precise(integral);
        if !precise&&visited<maximum&&slice.depth<depth&&slice.high-slice.low>width{
            let middle=slice.low+(slice.high-slice.low)*0.5;if middle>slice.low&&middle<slice.high{
                pending.push(Slice{low:middle,high:slice.high,depth:slice.depth+1});pending.push(Slice{low:slice.low,high:middle,depth:slice.depth+1});continue;}}
        if slice.low!=cursor||slice.high<=slice.low{return Err("E_INVARIANT: actual native flux partition has a gap".into());}cursor=slice.high;partitions+=1;
        total=total.add(integral);complete&=precise;analytic|=used_center;
    }
    b.release(held);if cursor!=1.{return Err("E_INVARIANT: actual flux does not cover the whole retained interval".into());}
    complete&=center(total).is_some_and(|middle|radius(total,middle)<=tolerance);
    Ok(Bound{range:total,partitions,complete,method:if analytic{"partitioned-outward-midpoint-and-original-range-enclosure"}
        else{"partitioned-outward-enclosure-of-actual-retained-coordinate-path"}})
}
fn phase(clock:&Value,period:&Value)->Result<f64>{
    let pair=period.as_array().filter(|v|v.len()==2).ok_or("E_CLOCK: exact owned observable period")?;
    let numerator=clock["numerator"].as_i64().ok_or("E_CLOCK: actual observable clock numerator")?;
    let denominator=clock["denominator"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: actual observable clock denominator")?;
    let pn=pair[0].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: positive owned event period")?;let pd=pair[1].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: positive owned event period denominator")?;
    let top=i128::from(numerator).checked_mul(i128::from(pd)).ok_or("E_LIMIT: exact event phase numerator")?;
    let bottom=i128::from(denominator).checked_mul(i128::from(pn)).ok_or("E_LIMIT: exact event phase denominator")?;
    let remainder=top.rem_euclid(bottom);let projected=remainder as f64/bottom as f64;
    if !projected.is_finite()||projected<0.||projected>=1.{return Err("E_NUMERIC: exact event phase is unresolved at binary64 boundary".into());}Ok(projected)
}
fn classification(value:Range,threshold:f64)->Option<bool>{if !value.defined{None}else if value.high<=threshold{Some(true)}else if value.low>threshold{Some(false)}else{None}}
// A derivative enclosure of the actual retained scalar event law. No
// derivative is inferred from signs or from a discrete frame difference.
fn event_rate(expr:&Value,path:&Path<'_>,u:Range,depth:usize,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    b.charge(1,c)?;
    if depth>maximum{return Ok(None);}
    if expr.is_number()||expr["op"]=="constant"{return Ok(Some(Range::exact(0.)));}
    match expr["op"].as_str(){
        Some("time")=>Ok(Some(Range::exact(1.))),
        Some("coordinate")=>{b.charge(144,c)?;Ok(Some(path.value(size(&expr["index"])?,u,true)?))},
        Some("velocity")=>{b.charge(144,c)?;Ok(Some(path.acceleration(size(&expr["index"])?,u)?))},
        Some("add"|"sub"|"neg")=>{
            let Some(args)=expr["args"].as_array()else{return Ok(None);};
            let op=expr["op"].as_str().unwrap_or_default();
            if args.is_empty()||op=="sub"&&args.len()!=2||op=="neg"&&args.len()!=1{return Ok(None);}
            let mut value=Range::exact(0.);
            for (i,arg) in args.iter().enumerate(){
                let Some(rate)=event_rate(arg,path,u,depth+1,maximum,b,c)?else{return Ok(None);};
                value=value.add(if op=="neg"||op=="sub"&&i==1{rate.neg()}else{rate});
            }
            Ok(Some(value))
        },
        Some("mul")=>{
            let Some(args)=expr["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
            let constant=|v:&Value|if v.is_number(){v.as_f64()}else if v["op"]=="constant"{v["value"].as_f64()}else{None};
            for i in 0..2{
                if let Some(scale)=constant(&args[i]){
                    return Ok(event_rate(&args[1-i],path,u,depth+1,maximum,b,c)?.map(|v|v.mul(Range::exact(scale))));
                }
            }
            Ok(None)
        },
        _=>Ok(None),
    }
}
fn choose(n:usize,k:usize)->usize{
    (0..k).fold(1,|acc,i|acc*(n-i)/(i+1))
}
fn polynomial_rate(expr:&Value,path:&Path<'_>,time:f64,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    let max_depth=limits[0].min(64);
    let allocation=bytes(max_depth+1,2048)?;
    if allocation>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
    b.reserve(allocation)?;
    let result=(||->Result<Option<Range>>{
        let mut visited=0;
        let Some(form)=flux_polynomial(expr,path,time,0,[max_depth,limits[1]],&mut visited,b,c)?else{return Ok(None);};
        let Some(degree)=form.degree.checked_sub(1)else{return Ok(Some(ZERO));};
        let dt=Range::exact(path.dt);
        let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;
        // Express the derivative in Bernstein form over the full retained
        // physical interval. The convex hull of these outward controls is
        // a real enclosure, not a sampled derivative sign check.
        for j in 0..=degree{
            let mut coefficient=ZERO;
            for k in 0..=j{
                b.charge(16,c)?;
                let weight=Range::exact(choose(j,k)as f64).div(Range::exact(choose(degree,k)as f64));
                let power=form.terms[k+1].mul(Range::exact((k+1)as f64)).div(dt);
                coefficient=coefficient.add(power.mul(weight));
            }
            if !coefficient.defined{return Ok(None);}
            low=low.min(coefficient.low);high=high.max(coefficient.high);
        }
        Ok(Some(Range::interval(low,high)))
    })();
    b.release(allocation);result
}
fn monotone_transition(row:&Value,path:&Path<'_>,start:f64,ends:[Option<bool>;2],threshold:f64,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(width)=row.get("maximumTransitionParameterWidth").map(real).transpose()?else{return Ok(None);};
    if width<=0.||width>=1.{return Err("E_TYPE: actual monotone event enclosure width in (0,1)".into());}
    let [Some(before),Some(after)]=ends else{return Ok(None);};
    if before==after{return Ok(None);}
    let depth=size(&program["continuous"]["maximumDepth"])?;
    if depth==0||depth>53{return Err("E_TYPE: actual monotone event enclosure depth".into());}
    let maximum=size(&program["maximumExpressionDepth"])?;
    let strict=|rate:Range|rate.defined&&(if before{rate.low>0.}else{rate.high<0.});
    let simple=event_rate(&row["expression"],path,Range::interval(0.,1.),0,maximum.min(64),b,c)?;
    let polynomial=match simple{
        Some(value) if strict(value)=>Some(value),
        _=>polynomial_rate(&row["expression"],path,start,[maximum,size(&program["maximumExpressionNodes"])?],b,c)?,
    };
    let rate=if let Some(source)=polynomial.filter(|value|strict(*value)){source}else{
        let full=analytic_rate(&row["expression"],path,start,Range::interval(0.,1.),program,b,c)?;
        if !strict(full){return Ok(None);}
        full
    };
    let (mut lo,mut hi)=(0.,1.);
    for _ in 0..depth{
        b.charge(8,c)?;
        let span=Range::exact(hi).sub(Range::exact(lo));
        if span.defined&&span.high<=width{break;}
        let Some((next_lo,next_hi))=(||->Result<Option<(f64,f64)>>{
            // A midpoint can be exactly on the threshold, with directed
            // evaluation unable to choose a side. Two quarter probes can
            // still keep a strictly classified bracket around the root.
            let step=(hi-lo)*0.25;let mut left=lo;let mut right=hi;
            for x in [lo+step,lo+2.*step,lo+3.*step]{
                if x<=left||x>=right{continue;}
                let actual=evaluate(&row["expression"],path,start,Range::exact(x),program,b,c)?;
                match classification(actual,threshold){
                    Some(side) if side==before=>left=x,
                    Some(side) if side==after=>right=x,
                    _=>{},
                }
            }
            Ok((left>lo||right<hi).then_some((left,right)))
        })()?else{break;};
        (lo,hi)=(next_lo,next_hi);
    }
    let final_width=Range::exact(hi).sub(Range::exact(lo));
    if !final_width.defined||final_width.high>width{return Ok(None);}
    let seconds=Range::exact(start).add(Range::interval(lo,hi).mul(Range::exact(path.dt)));
    b.reserve(2048)?;
    Ok(Some(json!({"parameter":[lo,hi],"secondsEnclosure":numeric(seconds),
        "derivativeEnclosurePerSecond":numeric(rate),"transition":if before{"exit"}else{"enter"},
        "continuousRootCount":1,"predicate":"outward strict monotonicity on actual retained trajectory",
        "scope":"unique threshold crossing, not independently proved physical contact or impulse"})))
}

fn events(plan:&Value,path:&Path<'_>,start:f64,clock:&Value,period:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if plan.get("eventUnits").is_none_or(Value::is_null)||plan.get("eventFrame").is_none_or(Value::is_null){return Err("E_TYPE: actual event measurement units and frame".into());}
    let rows=plan["events"].as_array().ok_or("E_TYPE: explicit owned event observer set")?;let mut ids=BTreeSet::new();let mut before=Vec::new();let mut after=Vec::new();let mut traces=Vec::new();let mut boundaries=true;let mut resolved=true;
    b.reserve(bytes(rows.len(),4096)?)?;let policy=&program["continuous"];let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;let width=real(&policy["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.{return Err("E_TYPE: finite owned event observation partitions".into());}
    for row in rows{let id=scope(row,"id")?;if !ids.insert(id){return Err("E_TYPE: duplicate actual event observer identity".into());}let kind=scope(row,"kind")?;let threshold=real(&row["activeAtOrBelow"])?;
        let left=evaluate(&row["expression"],path,start,Range::exact(0.),program,b,c)?;let right=evaluate(&row["expression"],path,start,Range::exact(1.),program,b,c)?;
        let active_start=classification(left,threshold);let active_end=classification(right,threshold);boundaries&=active_start.is_some()&&active_end.is_some();
        if active_start==Some(true){before.push(json!({"id":id,"kind":kind,"phase":phase(&clock["start"],period)?,"predicateEnclosure":numeric(left)}));}
        if active_end==Some(true){after.push(json!({"id":id,"kind":kind,"phase":phase(&clock["end"],period)?,"predicateEnclosure":numeric(right)}));}
        let crossing=monotone_transition(row,path,start,[active_start,active_end],threshold,program,b,c)?;
        let mut unresolved_leaves=false;
        let held=bytes(depth+2,std::mem::size_of::<Slice>())?;b.reserve(held)?;let mut queue=Vec::new();queue.try_reserve_exact(depth+2)?;queue.push(Slice{low:0.,high:1.,depth:0});let mut visited=0usize;let mut leaves=Vec::new();let mut cursor=0.;
        while let Some(slice)=queue.pop(){b.charge(1,c)?;let range=if visited<maximum{visited+=1;evaluate(&row["expression"],path,start,Range::interval(slice.low,slice.high),program,b,c)?}else{Range::interval(f64::NEG_INFINITY,f64::INFINITY)};
            let active=classification(range,threshold);if active.is_none()&&visited<maximum&&slice.depth<depth&&slice.high-slice.low>width{
                let middle=slice.low+(slice.high-slice.low)*0.5;if middle>slice.low&&middle<slice.high{queue.push(Slice{low:middle,high:slice.high,depth:slice.depth+1});queue.push(Slice{low:slice.low,high:middle,depth:slice.depth+1});continue;}}
            if cursor!=slice.low||slice.high<=slice.low{return Err("E_INVARIANT: complete event observation partition".into());}cursor=slice.high;unresolved_leaves|=active.is_none();b.reserve(1024)?;
            leaves.push(json!({"parameter":[slice.low,slice.high],"predicateEnclosure":numeric(range),"active":active,"state":if active.is_some(){"known"}else{"unresolved-transition-window"}}));
        }b.release(held);if cursor!=1.{return Err("E_INVARIANT: native event timeline omitted an interval".into());}
        resolved&=!unresolved_leaves||crossing.is_some();
        traces.push(json!({"id":id,"kind":kind,"clock":clock,"parameterCoverage":[0,1],"coverageComplete":true,
            "intervals":leaves,"before":active_start,"after":active_end,"certifiedTransition":crossing}));
    }
    let status=if boundaries{"known"}else{"unknown"};Ok(json!({"start":{"value":before,"units":plan["eventUnits"],"frame":plan["eventFrame"],"status":status},
        "end":{"value":after,"units":plan["eventUnits"],"frame":plan["eventFrame"],"status":status},"timeline":{"events":traces,"coverageComplete":true,"allTransitionsResolved":resolved,"transitionTimesAreEnclosures":true}}))
}
fn ledger(plan:&Value,path:&Path<'_>,start:f64,clock:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let _=scope(plan,"id")?;if plan.get("units").is_none()||plan.get("frame").is_none(){return Err("E_TYPE: actual conserved quantity units and frame".into());}
    let expressions=plan["storageExpressions"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual source-owned conserved storage")?;let count=expressions.len();let tolerance=real(&plan["absoluteIntegralTolerance"])?;
    if tolerance<0.{return Err("E_TYPE: nonnegative actual flow integration tolerance".into());}
    b.reserve(bytes(count,2048)?)?;let mut before=Vec::new();let mut after=Vec::new();let mut before_error=Vec::new();let mut after_error=Vec::new();let mut known=true;
    for expression in expressions{let left=evaluate(expression,path,start,Range::exact(0.),program,b,c)?;let right=evaluate(expression,path,start,Range::exact(1.),program,b,c)?;
        let a=center(left);let z=center(right);let ae=a.map(|v|radius(left,v)).filter(|v|v.is_finite());let ze=z.map(|v|radius(right,v)).filter(|v|v.is_finite());
        known&=a.is_some()&&z.is_some()&&ae.is_some()&&ze.is_some();before.push(a);after.push(z);before_error.push(ae);after_error.push(ze);}
    let channels=plan["channels"].as_array().ok_or("E_TYPE: complete declared conservation boundary/source channels")?;let mut names=BTreeSet::new();let mut result=Vec::new();b.reserve(bytes(channels.len(),2048)?)?;
    for channel in channels{let id=scope(channel,"id")?;let kind=scope(channel,"kind")?;if !names.insert(id)||!matches!(kind,"inflow"|"outflow"|"source"|"sink"){return Err("E_TYPE: distinct directed actual conserved-flow channels".into());}
        let rates=channel["rateExpressions"].as_array().filter(|v|v.len()==count).ok_or("E_TYPE: actual flux/storage coordinate correspondence")?;let mut amounts=Vec::new();let mut errors=Vec::new();let mut enclosures=Vec::new();let mut partitions=Vec::new();let mut methods=Vec::new();let mut supported=true;b.reserve(bytes(count,1024)?)?;
        for expression in rates{let actual=integrate(expression,path,start,tolerance,program,b,c)?;let middle=center(actual.range);supported&=actual.complete&&middle.is_some();amounts.push(middle);errors.push(middle.map(|v|radius(actual.range,v)));enclosures.push(numeric(actual.range));partitions.push(actual.partitions);methods.push(actual.method);}
        known&=supported;result.push(json!({"id":id,"kind":kind,"intervals":[{"start":clock["start"],"end":clock["end"],"quantity":"integrated","units":plan["units"],"frame":plan["frame"],
            "status":if supported{"known"}else{"unknown"},"amount":amounts,"absoluteError":errors,"integralEnclosure":enclosures,"partitions":partitions,
            "integration":"outward-real-enclosure-of-actual-retained-coordinate-path","componentIntegrationMethods":methods,"clockProjection":"exact-source-clock-with-declared-binary64-numerical-map"}]}));}
    let law=copy(plan,b,c)?;Ok(json!({"value":{"storedStart":before,"storedEnd":after,"storedStartAbsoluteError":before_error,"storedEndAbsoluteError":after_error,"units":plan["units"],"frame":plan["frame"],"channels":result},
        "units":plan["units"],"frame":plan["frame"],"status":if known{"known"}else{"unknown"},"sourceLaw":law,"scope":"actual-retained-trajectory;physical-model-validity-remains-independent"}))
}
pub(super) fn step(program:&Value,inputs:&Value,previous:&[f64],previous_velocity:&[f64],current:&[f64],current_velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let controls=inputs["controlReceipts"].as_array();let mut observed=Vec::new();let mut unique=BTreeSet::new();
    if let Some(controls)=controls{for control in controls{let fields=control.get("result").and_then(|v|v.get("fields")).or_else(||control.get("fields")).and_then(Value::as_array).ok_or("E_TYPE: actual source field receipt")?;
        for field in fields{let Some(plan)=field.get("observationPlan").filter(|v|!v.is_null())else{continue;};let id=scope(field,"id")?;
            let source_extent=super::held(&field["source"],b,c)?;
            let temporary=source_extent.checked_mul(8).and_then(|v|v.checked_add((id.len()as u64).checked_mul(8)?.checked_add(1024)?)).ok_or("E_LIMIT: exact observation source scope")?;b.reserve(temporary)?;
            let source_key=crate::operative::canonical(&json!({"source":field["source"],"driver":id}))?;b.charge(source_key.len()as u64,c)?;
            b.release(temporary);b.reserve(source_key.len()as u64+128)?;
            if !unique.insert(source_key){return Err("E_INCONSISTENT: duplicate source-owned mechanical observation scope".into());}
            if plan["schema"]!="asterion.motion-observation-plan/1"||plan["coordinateScope"]!="receiver-native"||plan["source"]!=field["source"]||plan["driver"]!=id||plan["evidence"].as_array().is_none_or(|v|v.is_empty()){
                return Err("E_SCOPE: observations must remain bound to the actual transformed Motion source".into());}
            if inputs["clock"]["units"]!="s"{return Err("E_CLOCK: owned observables need the exact complete source clock".into());}super::cycle::validate_step_clock(inputs)?;
            let path=Path{previous,previous_velocity,current,current_velocity,dt:real(&inputs["dt"])?,cubic:match inputs["trajectory"]["interpolation"].as_str(){Some("linear")=>false,Some("cubic-hermite")=>true,_=>return Err("E_TYPE: retained observable trajectory".into())}};
            let start=real(&inputs["time"])?;let declarations=plan["ledgers"].as_array().ok_or("E_TYPE: actual source-owned conserved quantities")?;let mut ledgers=Map::new();
            for declaration in declarations{let key=scope(declaration,"id")?;if ledgers.contains_key(key){return Err("E_TYPE: duplicate owned conserved quantity".into());}let actual=ledger(declaration,&path,start,&inputs["clock"],program,b,c)?;ledgers.insert(key.to_owned(),actual);}
            let events=if plan.get("events").is_some_and(|value|!value.is_null()){events(plan,&path,start,&inputs["clock"],&field["nativeDriver"]["period"],program,b,c)?}else{Value::Null};
            let source=copy(&field["source"],b,c)?;let clock=copy(&inputs["clock"],b,c)?;b.reserve(4096+id.len()as u64)?;
            let start_digest=state_digest(previous,previous_velocity,b,c)?;let end_digest=state_digest(current,current_velocity,b,c)?;
            observed.push(json!({"source":source,"driver":id,"clock":clock,"startStateDigest":start_digest,"endStateDigest":end_digest,"ledgers":ledgers,"events":events,"measuredFrom":"actual-receiving-solver-path","sourceAuthorityUnchanged":true}));
        }
    }}Ok(json!({"schema":"asterion.actual-motion-step-observations/1","fields":observed,"canonicalWrite":false,"empiricalAcceptance":false}))
}

#[cfg(test)]mod source_authored_tests{
    #[test]fn actual_affine_cubic_flux_is_enclosed_without_sampling_or_rectangle_subdivision(){
        let q0=[1.];let q1=[3.];let v0=[4.];let v1=[-2.];let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1_000_000);
        let path=Path{previous:&q0,previous_velocity:&v0,current:&q1,current_velocity:&v1,dt:2.,cubic:true};
        let rate=json!({"op":"add","args":[{"op":"coordinate","index":0},{"op":"velocity","index":0}]});
        let mut p=program();p["continuous"]["maximumIntervals"]=json!(1);
        let actual=integrate(&rate,&path,0.,1e-10,&p,&mut b,&c).unwrap();
        assert_eq!(actual.partitions,1);
        assert!(actual.complete&&actual.range.low<=8.&&actual.range.high>=8.);
        assert_eq!(actual.method,"analytic-outward-affine-on-exact-native-coordinate-path");
        let nonlinear=json!({"op":"mul","args":[{"op":"coordinate","index":0},{"op":"coordinate","index":0}]});
        let actual=integrate(&nonlinear,&path,0.,1e-10,&p,&mut b,&c).unwrap();
        assert!(actual.complete&&actual.range.low<=286./15.&&actual.range.high>=286./15.);
        assert_eq!(actual.method,"analytic-outward-actual-native-polynomial");
    }
    #[test]fn actual_smooth_nonlinear_flux_gets_a_certified_bound_under_small_fixed_partition_budget(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let path=Path{previous:&[0.],previous_velocity:&[1.],current:&[1.],current_velocity:&[1.],dt:1.,cubic:false};
        let rate=json!({"op":"sin","args":[{"op":"coordinate","index":0}]});
        let mut policy=program();policy["continuous"]["maximumIntervals"]=json!(128);
        let actual=integrate(&rate,&path,0.,0.00002,&policy,&mut b,&c).unwrap();
        let expected=1.-libm::cos(1.);
        assert!(actual.complete&&actual.range.low<=expected&&actual.range.high>=expected);
        assert!(actual.partitions<=64);
        assert_eq!(actual.method,"partitioned-outward-midpoint-and-original-range-enclosure");
    }
    #[test]fn actual_trigonometric_event_only_certifies_a_unique_crossing_with_a_strict_rate_proof(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let path=Path{previous:&[0.],previous_velocity:&[1.],current:&[1.],current_velocity:&[1.],dt:1.,cubic:false};
        let expression=json!({"op":"sin","args":[{"op":"time"}]});
        let row=json!({"maximumTransitionParameterWidth":0.001,"expression":expression});
        let crossing=monotone_transition(&row,&path,0.,[Some(true),Some(false)],0.5,&program(),&mut b,&c).unwrap().unwrap();
        let time=std::f64::consts::PI/6.;
        assert!(crossing["parameter"][0].as_f64().unwrap()<=time&&crossing["parameter"][1].as_f64().unwrap()>=time);
        let nonmonotone=json!({"maximumTransitionParameterWidth":0.001,
            "expression":{"op":"sin","args":[{"op":"mul","args":[4.,{"op":"time"}]}]}});
        assert!(monotone_transition(&nonmonotone,&path,0.,[Some(false),Some(true)],0.5,&program(),&mut b,&c).unwrap().is_none());
    }
    #[test]fn actual_nonlinear_polynomial_predicate_can_have_a_unique_verified_exit(){
        let q0=[1.];let q1=[3.];let v=[2.];let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let path=Path{previous:&q0,previous_velocity:&v,current:&q1,current_velocity:&v,dt:1.,cubic:false};
        let clock=json!({"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1}});
        let term=json!({"op":"coordinate","index":0});
        let plan=json!({"eventUnits":"event","eventFrame":"world","events":[{
            "id":"distance-squared-limit","kind":"exit","activeAtOrBelow":4.,"maximumTransitionParameterWidth":0.001,
            "expression":{"op":"mul","args":[term,term]}}]});
        let actual=events(&plan,&path,0.,&clock,&json!([1,1]),&program(),&mut b,&c).unwrap();
        let crossing=&actual["timeline"]["events"][0]["certifiedTransition"];
        assert_eq!(crossing["transition"],"exit");
        assert!(crossing["parameter"][0].as_f64().unwrap()<=0.5);
        assert!(crossing["parameter"][1].as_f64().unwrap()>=0.5);
    }
    #[test]fn a_strict_actual_event_crossing_has_one_certified_time_but_sampled_or_nonmonotone_evidence_does_not(){
        let q0=[0.];let q1=[3.];let v=[3.];let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let path=Path{previous:&q0,previous_velocity:&v,current:&q1,current_velocity:&v,dt:1.,cubic:false};
        let clock=json!({"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1}});
        let mut plan=json!({"eventUnits":"event","eventFrame":"world","events":[{
            "id":"surface-exit","kind":"exit","activeAtOrBelow":1.5,"maximumTransitionParameterWidth":0.001,
            "expression":{"op":"coordinate","index":0}}]});
        let observed=events(&plan,&path,0.,&clock,&json!([1,1]),&program(),&mut b,&c).unwrap();
        let crossing=&observed["timeline"]["events"][0]["certifiedTransition"];
        assert_eq!(crossing["transition"],"exit");
        assert_eq!(crossing["continuousRootCount"],1);
        assert!(crossing["parameter"][0].as_f64().unwrap()<=0.5);
        assert!(crossing["parameter"][1].as_f64().unwrap()>=0.5);
        assert_eq!(observed["timeline"]["allTransitionsResolved"],true);
        plan["events"][0]["expression"]=json!({"op":"mul","args":[{"op":"coordinate","index":0},{"op":"coordinate","index":0}]});
        let observed=events(&plan,&path,0.,&clock,&json!([1,1]),&program(),&mut b,&c).unwrap();
        assert_eq!(observed["timeline"]["allTransitionsResolved"],false);
        assert!(observed["timeline"]["events"][0]["certifiedTransition"].is_null());
    }

    use super::*;
    fn program()->Value{json!({"maximumExpressionNodes":4096,"maximumExpressionDepth":64,"continuous":{"maximumIntervals":4096,"maximumDepth":24,"minimumParameterWidth":1e-8,"scaledTolerance":1e-9}})}
    #[test]fn a_true_flux_integral_does_not_replace_the_actual_storage_difference(){
        let q0=[0.];let q1=[3.];let v=[2.];let path=Path{previous:&q0,previous_velocity:&v,current:&q1,current_velocity:&v,dt:1.,cubic:false};let mut b=Budget::new(1<<24,1_000_000);let c=AtomicBool::new(false);
        let declaration=json!({"id":"quantity","units":"u","frame":"source","absoluteIntegralTolerance":1e-10,"storageExpressions":[{"op":"coordinate","index":0}],"channels":[{"id":"in","kind":"inflow","rateExpressions":[{"op":"constant","value":2.}]}]});
        let actual=ledger(&declaration,&path,0.,&json!({"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1}}),&program(),&mut b,&c).unwrap();
        assert_eq!(actual["value"]["storedStart"][0],0.);assert_eq!(actual["value"]["storedEnd"][0],3.);assert_eq!(actual["value"]["channels"][0]["intervals"][0]["amount"][0],2.);
    }
    #[test]fn unseen_singular_flux_remains_unknown_over_its_complete_interval(){
        let q0=[-1.];let q1=[1.];let v=[2.];let path=Path{previous:&q0,previous_velocity:&v,current:&q1,current_velocity:&v,dt:1.,cubic:false};let mut b=Budget::new(1<<24,10_000_000);let c=AtomicBool::new(false);
        let source=json!({"op":"div","args":[{"op":"constant","value":1.},{"op":"coordinate","index":0}]});let actual=integrate(&source,&path,0.,1e-9,&program(),&mut b,&c).unwrap();assert!(!actual.complete);assert!(!actual.range.defined);
    }
    #[test]fn exact_source_clock_closes_event_phase_without_wrapping_away_an_extra_frame(){assert_eq!(phase(&json!({"numerator":1001,"denominator":300}),&json!([1001,600])).unwrap(),0.);}
}
