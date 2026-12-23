//! Independent continuous dynamics for explicitly admitted diagonal,
//! Cartesian, axis-aligned unilateral systems. Discrete XPBD multipliers
//! and solver acceptance are not taken as actual continuous contact loads.
use super::{bytes,continuous::Path,interval::{Range,State,evaluate},real,size,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;
#[path="owned_mechanics_axis_friction.rs"]mod axis_friction;
#[path="owned_mechanics_manifold.rs"]pub(super) mod manifold;

#[derive(Clone,Copy)]struct AxisGap<'a>{id:&'a str,threshold:f64,sign:f64}
fn coordinate(value:&Value)->Result<Option<usize>>{
    if value["op"]=="coordinate"{Ok(Some(size(&value["index"])?))}else{Ok(None)}
}
fn number(value:&Value)->Result<Option<f64>>{
    if value.is_number(){Ok(Some(real(value)?))}
    else if value["op"]=="constant"{Ok(Some(real(&value["value"])?))}
    else{Ok(None)}
}
fn gap(source:&Value)->Result<Option<(usize,AxisGap<'_>)>>{
    if source["kind"]!="nonnegative"||real(&source["compliance"])?!=0.||
        source["unit"]!="m"||super::optional(source,"friction").is_some(){return Ok(None);}
    let id=source["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual unilateral coordinate authority")?;
    let expression=&source["expression"];
    if let Some(i)=coordinate(expression)?{return Ok(Some((i,AxisGap{id,threshold:0.,sign:1.}))); }
    let Some(operands)=expression["args"].as_array().filter(|v|v.len()==2&&expression["op"]=="sub") else{return Ok(None);};
    if let (Some(i),Some(threshold))=(coordinate(&operands[0])?,number(&operands[1])?){
        return Ok(Some((i,AxisGap{id,threshold,sign:1.})));
    }
    if let (Some(i),Some(threshold))=(coordinate(&operands[1])?,number(&operands[0])?){
        return Ok(Some((i,AxisGap{id,threshold,sign:-1.})));
    }
    Ok(None)
}
fn affine_gap(value:Range,g:AxisGap<'_>)->Range{
    if value.defined&&value.low==g.threshold&&value.high==g.threshold{return Range::exact(0.);}
    value.sub(Range::exact(g.threshold)).mul(Range::exact(g.sign))
}
fn bounds(value:Range)->Option<[f64;2]>{value.defined.then_some([value.low,value.high])}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Status{Bound,Unknown,Violating}
impl Status{
    fn text(self)->&'static str{match self{Self::Bound=>"proved",Self::Unknown=>"unresolved",Self::Violating=>"violating"}}
    fn merge(self,z:Self)->Self{
        if self==Self::Violating||z==Self::Violating{Self::Violating}
        else if self==Self::Unknown||z==Self::Unknown{Self::Unknown}else{Self::Bound}
    }
}
fn residual(value:Range,tolerance:f64)->Status{
    if !value.defined{Status::Unknown}
    else if value.low>=-tolerance&&value.high<=tolerance{Status::Bound}
    else if value.high< -tolerance||value.low>tolerance{Status::Violating}else{Status::Unknown}
}
fn unknown(reason:&str,b:&mut Budget)->Result<Option<Value>>{
    b.reserve(1024)?;
    Ok(Some(json!({"state":"unresolved","reason":reason,"scope":"explicit Cartesian diagonal axis-unilateral native dynamics"})))
}
pub(super) fn observe(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,geometry:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(policy)=super::optional(&program["continuous"],"forceBalance")else{return Ok(None);};
    if policy["schema"]=="asterion.native-affine-manifold-force-balance-policy/1"{
        return manifold::observe_on_geometry(program,inputs,path,time,policy,geometry,b,c);
    }
    if policy["schema"]=="asterion.native-axis-friction-balance-policy/1"{
        return axis_friction::observe(program,inputs,path,time,policy,b,c);
    }
    if policy["schema"]!="asterion.native-axis-force-balance-policy/1"{
        return Err("E_TYPE: actual independent continuous axis-force policy".into());
    }
    let tolerance=real(&policy["absoluteToleranceNewtons"])?;
    if tolerance<0.{return Err("E_TYPE: nonnegative actual continuous balance tolerance".into());}
    let partition=&program["continuous"];
    let maximum=size(&partition["maximumIntervals"])?;let depth=size(&partition["maximumDepth"])?;
    let width=real(&partition["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.{return Err("E_TYPE: actual continuous reaction-force partition".into());}
    if super::optional(inputs,"massMatrix").is_some()||super::optional(inputs,"potentialExpression").is_some(){
        return unknown("state-dependent-or-coupled-kinetic-and-potential-laws-need-separate-observers",b);
    }
    let n=path.previous.len();
    let ratio=inputs["inverseMass"]["diagonal"].as_array().filter(|r|r.len()==n);
    let units=inputs["coordinateUnits"].as_array().filter(|r|r.len()==n);
    let (Some(ratio),Some(units))=(ratio,units)else{return unknown("missing-complete-Cartesian-diagonal-authority",b);};
    if n==0||units.iter().any(|v|v!="m"){return unknown("non-Cartesian-generalized-coordinates",b);}
    let force_units=inputs.get("forceUnits").and_then(Value::as_array).filter(|r|r.len()==n);
    if force_units.is_none_or(|v|v.iter().any(|unit|unit!="N")){
        return unknown("actual-Newton-force-units-not-admitted",b);
    }
    let damping=real(&inputs["damping"])?;
    if damping<0.{return Err("E_TYPE: valid velocity damping rate".into());}
    let base=super::optional(inputs,"forces").map(|v|v.as_array().filter(|r|r.len()==n)
        .ok_or("E_TYPE: actual diagonal force extent")).transpose()?;
    let laws=super::optional(inputs,"forceExpressions").map(|v|v.as_array().filter(|r|r.len()==n)
        .ok_or("E_TYPE: actual diagonal force expression extent")).transpose()?;
    if base.is_none()&&laws.is_none(){return unknown("missing-actual-force-authority",b);}
    let baseline=b.live_bytes;
    let result=(||->Result<Option<Value>>{
        b.reserve(bytes(n,1024)?.checked_add(bytes(depth+2,64)?).ok_or("E_LIMIT: diagonal reaction observer workspace")?)?;
        let mut gaps=vec![None;n];
        let constraints=inputs["constraints"].as_array().ok_or("E_TYPE: actual axis constraints")?;
        for source in constraints{
            let extent=crate::native_program::value_bytes(source,b.max_bytes,0)?;
            b.charge(extent,c)?;
            let Some((index,boundary))=gap(source)?else{return unknown("contact-gradient-or-tangent-force-is-outside-diagonal-scope",b);};
            let slot=gaps.get_mut(index).ok_or("E_BINDING: actual unilateral coordinate")?;
            if slot.replace(boundary).is_some(){return unknown("coupled-or-competing-signed-axis-reactions-not-independent",b);}
        }
        let mut results=Vec::new();results.try_reserve_exact(n)?;
        let mut result=Status::Bound;
        for i in 0..n{
            b.charge(48,c)?;
            let inverse=real(&ratio[i])?;
            if inverse<=0.{return unknown("pinned-or-invalid-inverse-mass-needs-separate-support-law",b);}
            let damping=Range::exact(damping);
            let mass=Range::exact(1.).div(Range::exact(inverse));
            let exact_active=gaps[i].is_some_and(|g|path.previous[i]==g.threshold&&path.current[i]==g.threshold&&
                (!path.cubic||path.previous_velocity.get(i)==Some(&0.)&&path.current_velocity.get(i)==Some(&0.)));
            let base_force=Range::exact(base.map(|v|real(&v[i])).transpose()?.unwrap_or(0.));
            let mut queue=Vec::new();queue.try_reserve_exact(depth+2)?;queue.push((0.,1.,0usize));
            let mut rows=Vec::new();let mut visited=0usize;let mut end=0.;
            while let Some((left,right,level))=queue.pop(){
                b.charge(256,c)?;
                let u=Range::interval(left,right);
                let mut status=Status::Unknown;let mut load=None;let mut signed_gap=None;let mut error=None;
                if visited<maximum{
                    visited+=1;
                    let coord=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
                    let state=State{coordinate:&coord,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                    let external=if let Some(source)=laws{base_force.add(evaluate(&source[i],&state,program,b,c)?)}else{base_force};
                    if exact_active{
                        let g=gaps[i].ok_or("E_INVARIANT: actual active diagonal support")?;
                        // With exact zero native gap throughout the cell
                        // the coordinate is stationary. F + s * lambda=0.
                        let reaction=external.mul(Range::exact(-g.sign));
                        if reaction.defined&&reaction.low>=0.{status=Status::Bound;}
                        else if reaction.defined&&reaction.high<0.{status=Status::Violating;}
                        signed_gap=Some([0.,0.]);load=bounds(reaction);
                    }else{
                        let corrected=mass.mul(path.acceleration(i,u)?.add(damping.mul(velocity(i)?))).sub(external);
                        error=bounds(corrected);load=Some([0.,0.]);
                        status=residual(corrected,tolerance);
                        if let Some(g)=gaps[i]{
                            let clearance=affine_gap(coord(i)?,g);
                            signed_gap=bounds(clearance);
                            if clearance.defined&&clearance.high<0.{status=Status::Violating;}
                            else if !clearance.defined||clearance.low<0.{
                                // Failure of the free equation is not by
                                // itself a proof of failure while the gap
                                // classification (active/open) is unknown.
                                status=Status::Unknown;
                            }else if clearance.low==0.&&status==Status::Violating{status=Status::Unknown;}
                        }
                    }
                }
                if status==Status::Unknown&&visited<maximum&&level<depth&&right-left>width{
                    let mid=left+(right-left)*0.5;
                    if left<mid&&mid<right{queue.push((mid,right,level+1));queue.push((left,mid,level+1));continue;}
                }
                if end!=left||left>=right{return Err("E_INVARIANT: continuous axis-force path coverage".into());}
                end=right;result=result.merge(status);
                b.reserve(1536)?;
                rows.push(json!({"parameter":[left,right],"state":status.text(),"gapMetres":signed_gap,
                    "reactionNewtons":if status==Status::Bound{load}else{None},"freeBalanceResidualNewtons":error}));
            }
            if end!=1.{return Err("E_INVARIANT: complete continuous axis-force path coverage".into());}
            results.push(json!({"coordinate":i,"constraint":gaps[i].map(|g|g.id),"intervals":rows}));
        }
        Ok(Some(json!({"state":result.text(),"coordinates":results,"coverageComplete":true,
            "scope":"admitted Cartesian diagonal force balance and independent axis-unilateral normal reaction",
            "method":"actual path derivatives; exact stationary gap or zero reaction; no solver multipliers",
            "absoluteToleranceNewtons":tolerance,"tangentOrGeneralManifoldLoadProved":false})))
    })();
    b.live_bytes=baseline;
    if let Ok(Some(value))=&result{let retained=super::held(value,b,c)?;b.reserve(retained)?;}
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_stationary_support_needs_a_nonnegative_continuous_reaction_not_a_solver_multiplier(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let q=[2.];let still=[0.];
        let path=Path{previous:&q,previous_velocity:&still,current:&q,current_velocity:&still,dt:1.,cubic:true};
        let p=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":16,"maximumDepth":4,"minimumParameterWidth":0.001,
                "forceBalance":{"schema":"asterion.native-axis-force-balance-policy/1","absoluteToleranceNewtons":1e-9}}});
        let mut inputs=json!({"damping":1.,"inverseMass":{"diagonal":[0.5]},"coordinateUnits":["m"],"forceUnits":["N"],
            "forces":[-9.],"constraints":[{"id":"support","kind":"nonnegative","unit":"m","compliance":0.,
                "expression":{"op":"sub","args":[{"op":"coordinate","index":0},2.]}}]});
        let witness=observe(&p,&inputs,&path,0.,None,&mut b,&c).unwrap().unwrap();
        assert_eq!(witness["state"],"proved");
        let reaction=&witness["coordinates"][0]["intervals"][0]["reactionNewtons"];
        assert!(reaction[0].as_f64().unwrap()<=9.&&reaction[1].as_f64().unwrap()>=9.);
        inputs["forces"][0]=json!(9.);
        assert_eq!(observe(&p,&inputs,&path,0.,None,&mut b,&c).unwrap().unwrap()["state"],"violating");
        inputs["constraints"][0]["friction"]=json!({"coefficient":0.5});
        assert_eq!(observe(&p,&inputs,&path,0.,None,&mut b,&c).unwrap().unwrap()["state"],"unresolved");
    }

    #[test]
    fn actual_open_axis_must_still_satisfy_continuous_force_balance(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let q0=[2.];let q1=[3.];let start=[0.];let end=[2.];
        let path=Path{previous:&q0,previous_velocity:&start,current:&q1,current_velocity:&end,dt:1.,cubic:true};
        let p=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":16,"maximumDepth":4,"minimumParameterWidth":0.001,
                "forceBalance":{"schema":"asterion.native-axis-force-balance-policy/1","absoluteToleranceNewtons":1e-9}}});
        let mut inputs=json!({"damping":0.,"inverseMass":{"diagonal":[0.5]},"coordinateUnits":["m"],"forceUnits":["N"],
            "forces":[4.],"constraints":[{"id":"outside","kind":"nonnegative","unit":"m","compliance":0.,
                "expression":{"op":"coordinate","index":0}}]});
        assert_eq!(observe(&p,&inputs,&path,0.,None,&mut b,&c).unwrap().unwrap()["state"],"proved");
        inputs["forces"][0]=json!(1.);
        assert_eq!(observe(&p,&inputs,&path,0.,None,&mut b,&c).unwrap().unwrap()["state"],"violating");
    }
}
