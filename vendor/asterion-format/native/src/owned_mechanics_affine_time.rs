//! Signed affine-time physical forcing. The contained source expressions
//! remain authoritative: recover their slope, integrate the actual cubic
//! drift, then independently compare its acceleration with the originals.
use super::{bytes,continuous::Path,interval::{self,Range},optional,real,size,vector,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

enum FixedMetric<'a>{InverseDiagonal(&'a [Value]),InverseDense(&'a [Value]),DirectDense(&'a [Value])}
fn actual_constant(v:&Value)->Option<&Value>{
    if v.is_number(){Some(v)}
    else if v["op"]=="constant"&&v["value"].is_number(){Some(&v["value"])}
    else{None}
}
pub(super) struct ForceLaw<'a>{rows:&'a [Value],pub slope:Vec<f64>,metric:FixedMetric<'a>,base:Vec<f64>,tolerance:f64,source_time:[Range;2]}
pub(super) fn parse(expr:&Value,depth:usize,remaining:&mut usize,maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;2],bool)>>{
    b.charge(16,c)?;
    *remaining=remaining.checked_sub(1).ok_or("E_LIMIT: bounded signed affine time-force source")?;
    if depth>maximum_depth{return Err("E_LIMIT: signed affine time-force expression depth".into());}
    if expr.is_number()||expr["op"]=="constant"{
        return Ok(Some(([real(if expr.is_number(){expr}else{&expr["value"]})?,0.],false)));
    }
    if expr["op"]=="time"{return Ok(Some(([0.,1.],true)));}
    let Some(op)=expr["op"].as_str()else{return Ok(None);};
    let Some(args)=expr["args"].as_array().filter(|v|!v.is_empty())else{return Ok(None);};
    let Some((mut result,mut has_time))=parse(&args[0],depth+1,remaining,maximum_depth,b,c)?else{return Ok(None);};
    if op=="neg"&&args.len()==1{return Ok(Some((result.map(|v|-v),has_time)));}
    if !matches!(op,"add"|"sub"|"mul"|"div")||matches!(op,"sub"|"div")&&args.len()!=2{return Ok(None);}
    for term in &args[1..]{
        let Some((next,next_time))=parse(term,depth+1,remaining,maximum_depth,b,c)?else{return Ok(None);};
        result=match op{
            "add"=>[result[0]+next[0],result[1]+next[1]],
            "sub"=>[result[0]-next[0],result[1]-next[1]],
            "mul" if !has_time||!next_time=>[result[0]*next[0],result[0]*next[1]+result[1]*next[0]],
            "div" if !next_time&&next[0]!=0.=>result.map(|v|v/next[0]),
            _=>return Ok(None)
        };
        has_time|=next_time;
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite signed affine time-force coefficients".into());}
    }
    Ok(Some((result,has_time)))
}
impl<'a> ForceLaw<'a>{
    pub(super) fn read(inputs:&'a Value,program:&Value,n:usize,damping:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if program["continuous"]["allowAffineTimeForceIntegration"]!=true||damping!=0.||inputs["trajectory"]["interpolation"]!="cubic-hermite"
            ||optional(inputs,"potentialExpression").is_some()||
            inputs["signedBallisticFlight"]==true||!inputs["clock"].is_object()||
            inputs["constraints"].as_array().is_some_and(|rows|rows.iter().any(|r|optional(r,super::metric::NORMAL_DASHPOT).is_some()||optional(r,"prescribedCompliance").is_some()))||
            ["coordinateUnits","forceUnits"].into_iter().zip(["m","N"]).any(|(key,unit)|
                inputs[key].as_array().is_none_or(|rows|rows.len()!=n||rows.iter().any(|v|v!=unit))){
            return Ok(None);
        }
        let Some(rows)=optional(inputs,"forceExpressions").and_then(Value::as_array).filter(|rows|rows.len()==n)else{return Ok(None);};
        let source=&inputs["inverseMass"];
        let metric=if let Some(direct)=optional(inputs,"massMatrix"){
            // A dynamic metric stays on the coupled solver. Only explicit
            // constant source entries make this verification a linear law.
            if program["continuous"]["allowConstantDirectMassForAffineFlight"]!=true{return Ok(None);}
            if !source.is_null(){return Err("E_INCONSISTENT: simultaneous direct and inverse kinetic authority".into());}
            let rows=direct["entries"].as_array().filter(|v|v.len()==n)
                .ok_or("E_TYPE: exact time-force direct mass domain")?;
            for row in rows{
                let entries=row.as_array().filter(|v|v.len()==n).ok_or("E_TYPE: exact square time-force direct mass row")?;
                for coefficient in entries{
                    b.charge(16,c)?;
                    if actual_constant(coefficient).is_none(){return Ok(None);}
                }
            }
            FixedMetric::DirectDense(rows)
        }else{match (source.get("diagonal"),source.get("matrix")){
            (Some(row),None)=>FixedMetric::InverseDiagonal(row.as_array().filter(|v|v.len()==n)
                .ok_or("E_TYPE: exact time-force diagonal inverse metric domain")?),
            (None,Some(matrix))=>FixedMetric::InverseDense(matrix.as_array().filter(|rows|rows.len()==n&&rows.iter()
                .all(|row|row.as_array().is_some_and(|v|v.len()==n))).ok_or("E_TYPE: exact time-force dense inverse metric domain")?),
            (None,None)=>return Ok(None),
            _=>return Err("E_INCONSISTENT: ambiguous fixed inverse metric for actual affine-time force".into()),
        }};
        let direct=matches!(&metric,FixedMetric::DirectDense(_));
        let tolerance=real(&program["continuous"][if direct{"maximumAffineForceResidualNewtons"}
            else{"maximumAffineAccelerationErrorMetresPerSecondSquared"}])?;
        if tolerance<=0.||!direct&&tolerance>0.001{return Err("E_SCOPE: finite explicit physical residual tolerance for the authored force".into());}
        b.charge(128,c)?;
        super::cycle::validate_step_clock(inputs)?;
        let exact=&inputs["clock"];
        let source_time=["start","end"].map(|key|super::cycle::rational(&exact[key]).map(interval::rational_clock_key));
        let [left,right]=source_time;
        let source_time=[left?,right?];
        if source_time.iter().any(|t|!t.defined){return Err("E_CLOCK: finite directed affine-time source endpoints".into());}
        let ceiling=size(&program["maximumExpressionNodes"])?;
        let depth=size(&program["maximumExpressionDepth"])?;
        let mut slope=Vec::new();b.reserve(bytes(n,8)?)?;slope.try_reserve_exact(n)?;
        for expr in rows{
            let mut remaining=ceiling;
            let Some(([_,gradient],_))=parse(expr,0,&mut remaining,depth,b,c)?else{drop(slope);b.release(bytes(n,8)?);return Ok(None);};
            slope.push(gradient);
        }
        if slope.iter().all(|v|*v==0.){drop(slope);b.release(bytes(n,8)?);return Ok(None);}
        let base=if let Some(source)=inputs.get("forces"){vector(source,n,b)?}else{b.reserve(bytes(n,8)?)?;vec![0.;n]};
        Ok(Some(Self{rows,metric,base,slope,tolerance,source_time}))
    }

    pub(super) fn verify(&self,program:&Value,path:&Path<'_>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let missing=|_|Err("E_SCOPE: affine time-force proof encountered a hidden state coordinate".into());
        let maximum=b.with_live_scope(|b|->Result<f64>{
            b.reserve(bytes(self.rows.len(),2*std::mem::size_of::<Range>())?)?;
            let mut rows=Vec::new();rows.try_reserve_exact(self.rows.len())?;
            let mut accelerations=Vec::new();accelerations.try_reserve_exact(self.rows.len())?;
            let mut maximum=0.0f64;
            for (u,at) in [0.,1.].into_iter().zip(self.source_time){
                let u=Range::exact(u);
                rows.clear();accelerations.clear();
                for (i,original) in self.rows.iter().enumerate(){
                    b.charge(48,c)?;
                    let force=interval::evaluate(original,&interval::State{coordinate:&missing,velocity:&missing,time:Some(at)},program,b,c)?;
                    rows.push(force.add(Range::exact(self.base[i])));
                    accelerations.push(path.acceleration(i,u)?);
                }
                for i in 0..self.rows.len(){
                    b.charge(96,c)?;
                    let residual=match &self.metric{
                        FixedMetric::InverseDiagonal(inverse)=>accelerations[i].sub(rows[i].mul(Range::exact(real(&inverse[i])?))),
                        FixedMetric::InverseDense(matrix)|FixedMetric::DirectDense(matrix)=>{
                            let direct=matches!(&self.metric,FixedMetric::DirectDense(_));
                            let row=matrix[i].as_array().ok_or("E_TYPE: actual dense kinetic row")?;
                            let mut sum=Range::exact(0.);
                            for (coefficient,value) in row.iter().zip(if direct{&accelerations}else{&rows}){
                                b.charge(48,c)?;
                                let coefficient=if direct{actual_constant(coefficient).ok_or("E_BINDING: direct mass is not fixed")?}
                                    else{coefficient};
                                sum=sum.add(Range::exact(real(coefficient)?).mul(*value));
                            }
                            if direct{sum.sub(rows[i])}else{accelerations[i].sub(sum)}
                        }
                    };
                    if !residual.defined||residual.low< -self.tolerance||residual.high>self.tolerance{
                        return Err("E_EVIDENCE: actual continuous cubic momentum law does not match the signed affine-time source force".into());
                    }
                    maximum=maximum.max(residual.low.abs().max(residual.high.abs()));
                }
            }
            Ok(maximum)
        })?;
        b.reserve(2048)?;
        let direct=matches!(&self.metric,FixedMetric::DirectDense(_));
        Ok(json!({"state":"independently-observed-actual-affine-time-force-and-cubic-drift",
            "maximumAccelerationErrorMetresPerSecondSquared":(!direct).then_some(maximum),
            "maximumForceResidualNewtons":direct.then_some(maximum),
            "fixedInverseMetric":match &self.metric{
                FixedMetric::InverseDense(_)=>Some("full-dense-coupling"),FixedMetric::InverseDiagonal(_)=>Some("diagonal"),_=>None},
            "usesAuthoredDirectConstantMass":direct,
            "scope":"entire cubic Hermite interval; source and drift acceleration are affine and independently rebound at both endpoints",
            "independentSourceForceExpressionsReopened":true,"outwardEnclosedOriginalRationalClockKeys":true,
            "stateDependentConstitutiveLawInferred":false}))
    }
}

#[cfg(test)]
mod future_affine_force_source{
    use super::*;
    #[test]
    fn linearly_changing_actual_force_has_true_cubic_position_and_independent_force_balance(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let clock=|n|json!({"numerator":n,"denominator":1});
        let force=json!({"op":"mul","args":[12.,{"op":"time"}]});
        let input=json!({"state":{"coordinates":[0.],"velocity":[0.],"multipliers":[]},"coordinateUnits":["m"],"forceUnits":["N"],
            "forceExpressions":[force],"forces":[0.],"inverseMass":{"diagonal":[0.5]},"time":0.,"dt":1.,"damping":0.,
            "stateScale":[1.,1.],"forceScale":[1.],"constraints":[],"trajectory":{"interpolation":"cubic-hermite"},
            "clock":{"start":clock(0),"end":clock(1),"units":"s"}});
        let mut program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":64,"maximumExpressionDepth":8,"maximumIterations":4,"residualTolerance":1e-8,"warmStart":false,
            "continuous":{"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,"scaledTolerance":1e-8,
                "allowAffineTimeForceIntegration":true,"maximumAffineAccelerationErrorMetresPerSecondSquared":1e-8}});
        let actual=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(actual["state"]["coordinates"],json!([1.]));
        assert_eq!(actual["state"]["velocity"],json!([3.]));
        assert_eq!(actual["forceVerification"]["evaluatedForces"],json!([12.]));
        assert_eq!(actual["integration"]["affineTimeForceObservation"]["independentSourceForceExpressionsReopened"],true);
        let forged=Path{previous:&[0.],previous_velocity:&[0.],current:&[2.],current_velocity:&[3.],dt:1.,cubic:true};
        let law=ForceLaw::read(&input,&program,1,0.,&mut b,&c).unwrap().unwrap();
        assert!(law.verify(&program,&forged,&mut b,&c).is_err());
        // A rounded zero in a time-dependent slope never authorizes a
        // nonlinear product as an affine source.
        let nested=json!({"op":"mul","args":[{"op":"sub","args":[{"op":"time"},{"op":"time"}]},{"op":"time"}]});
        assert!(parse(&nested,0,&mut 20,8,&mut b,&c).unwrap().is_none());
        program["continuous"]["allowAffineTimeForceIntegration"]=json!(false);
        assert!(ForceLaw::read(&input,&program,1,0.,&mut b,&c).unwrap().is_none());
    }
    #[test]
    fn authored_dense_inverse_couples_both_cubic_flights_without_discarding_the_cross_term(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let clock=|n|json!({"numerator":n,"denominator":1});
        let force=|gain|json!({"op":"mul","args":[gain,{"op":"time"}]});
        let mut input=json!({"state":{"coordinates":[0.,0.],"velocity":[0.,0.],"multipliers":[]},
            "coordinateUnits":["m","m"],"forceUnits":["N","N"],"forceExpressions":[force(12.),force(-6.)],"forces":[2.,0.],
            "inverseMass":{"matrix":[[0.5,0.125],[0.125,0.75]]},"time":0.,"dt":1.,"damping":0.,
            "stateScale":[1.,1.,1.,1.],"forceScale":[1.,1.],"constraints":[],"trajectory":{"interpolation":"cubic-hermite"},
            "clock":{"start":clock(0),"end":clock(1),"units":"s"}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":64,"maximumExpressionDepth":8,"maximumIterations":4,"residualTolerance":1e-8,"warmStart":false,
            "continuous":{"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,"scaledTolerance":1e-8,
                "allowAffineTimeForceIntegration":true,"maximumAffineAccelerationErrorMetresPerSecondSquared":1e-8}});
        let actual=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(actual["state"]["coordinates"],json!([1.375,-0.375]));
        assert_eq!(actual["state"]["velocity"],json!([3.625,-1.25]));
        assert_eq!(actual["integration"]["affineTimeForceObservation"]["fixedInverseMetric"],"full-dense-coupling");
        let actual_path=Path{previous:&[0.,0.],previous_velocity:&[0.,0.],current:&[1.375,-0.375],
            current_velocity:&[3.625,-1.25],dt:1.,cubic:true};
        input["inverseMass"]["matrix"]=json!([[0.5,0.],[0.,0.75]]);
        let wrong=ForceLaw::read(&input,&program,2,0.,&mut b,&c).unwrap().unwrap();
        assert!(wrong.verify(&program,&actual_path,&mut b,&c).is_err());
    }

    #[test]
    fn constant_direct_mass_observes_the_cubic_force_balance_without_treating_it_as_an_inverse(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let clock=|n|json!({"numerator":n,"denominator":1});
        let mut input=json!({"state":{"coordinates":[0.,0.],"velocity":[0.,0.],"multipliers":[]},
            "coordinateUnits":["m","m"],"forceUnits":["N","N"],"forceExpressions":[{"op":"mul","args":[12.,{"op":"time"}]},0.],
            "forces":[0.,0.],"massMatrix":{"entries":[[{"op":"constant","value":2.},1.],[1.,2.]]},
            "time":0.,"dt":1.,"damping":0.,"stateScale":[1.,1.,1.,1.],"forceScale":[1.,1.],
            "constraints":[],"trajectory":{"interpolation":"cubic-hermite"},
            "clock":{"start":clock(0),"end":clock(1),"units":"s"}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":64,"maximumExpressionDepth":8,"maximumIterations":4,"residualTolerance":1e-8,"warmStart":false,
            "continuous":{"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,"scaledTolerance":1e-8,
                "allowAffineTimeForceIntegration":true,"allowConstantDirectMassForAffineFlight":true,"maximumAffineForceResidualNewtons":1e-8}});
        let actual=super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(actual["converged"],true);
        for (index,x) in [4./3.,-2./3.].into_iter().enumerate(){
            assert!((actual["state"]["coordinates"][index].as_f64().unwrap()-x).abs()<1e-10);
        }
        assert_eq!(actual["integration"]["affineTimeForceObservation"]["usesAuthoredDirectConstantMass"],true);
        assert!(actual["integration"]["affineTimeForceObservation"]["maximumForceResidualNewtons"].as_f64().unwrap()<1e-8);
        input["massMatrix"]["entries"][0][0]=json!({"op":"time"});
        assert!(ForceLaw::read(&input,&program,2,0.,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn independently_enclosed_keys_do_not_call_a_rounded_large_clock_exact(){
        let within=interval::rational_clock_key(crate::operative::contracts::Rational::new(9_007_199_254_740_993,1).unwrap());
        assert_eq!(within.low,9_007_199_254_740_992.);
        assert_eq!(within.high,9_007_199_254_740_994.);
        let negative=interval::rational_clock_key(crate::operative::contracts::Rational::new(-9_007_199_254_740_993,1).unwrap());
        assert_eq!(negative.low,-within.high);assert_eq!(negative.high,-within.low);
        let exact=interval::rational_clock_key(crate::operative::contracts::Rational::new(1,1<<60).unwrap());
        assert_eq!(exact.low,exact.high);
        let third=interval::rational_clock_key(crate::operative::contracts::Rational::new(1,3).unwrap());
        // The nearest binary64 to 1/3 is below the exact rational.
        // Require the tight adjacent enclosing pair, not a gratuitous ULP
        // on both sides of the already-rounded floating-point expression.
        assert_eq!(third.low.to_bits(),0x3fd5_5555_5555_5555);
        assert_eq!(third.high.to_bits(),0x3fd5_5555_5555_5556);
        let minus=interval::rational_clock_key(crate::operative::contracts::Rational::new(-1,3).unwrap());
        assert_eq!(minus.low,-third.high);assert_eq!(minus.high,-third.low);
    }

}
