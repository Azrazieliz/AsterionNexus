//! Independent Coulomb stick/slip for one exactly bound Cartesian material
//! frame with diagonal inertia and a stationary hard normal surface.
//! Reactions are deduced from the actual continuous trajectory and external
//! forces, never from discrete correction multipliers.
use super::{bounds,coordinate,number,residual,unknown,Status};
use super::super::{bytes,continuous::Path,interval::{Range,State,evaluate,sqrt_range},real,size,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

fn args<'a>(expr:&'a Value,op:&str,n:usize)->Option<&'a [Value]>{
    expr["args"].as_array().filter(|v|v.len()==n&&expr["op"]==op).map(Vec::as_slice)
}
fn axis(expr:&Value)->Result<Option<(usize,f64)>>{
    let Some(rows)=expr.as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let mut selected=None;
    for (column,item) in rows.iter().enumerate(){
        match number(item)?{
            Some(v) if v==0.=>{},
            Some(v) if v==1.||v== -1.=>if selected.replace((column,v)).is_some(){return Ok(None);},
            _=>return Ok(None),
        }
    }
    Ok(selected)
}
fn dot_bound(expr:&Value,axis:&Value,displacement:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(rows)=args(expr,"add",3)else{return Ok(false);};
    for k in 0..3{
        let Some(pair)=args(&rows[k],"mul",2)else{return Ok(false);};
        let sum=crate::native_program::value_bytes(&pair[0],b.max_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&pair[1],b.max_bytes,0)?).ok_or("E_LIMIT: exact Coulomb projection comparison")?;
        b.charge(sum,c)?;
        if pair[0]!=axis[k]||pair[1]!=displacement[k]{return Ok(false);}
    }
    Ok(true)
}
fn exact_add(a:f64,z:f64)->Option<f64>{
    let value=a+z;
    if !value.is_finite(){return None;}
    let v=value-a;
    (((a-(value-v))+(z-v))==0.).then_some(value)
}
struct Contact<'a>{id:&'a str,coordinates:[usize;3],direction:[f64;3],coefficient:f64,gap_position:f64}
fn contact<'a>(source:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Contact<'a>>>{
    if source["kind"]!="nonnegative"||source["unit"]!="m"||real(&source["compliance"])?!=0.{return Ok(None);}
    let Some(friction)=super::super::optional(source,"friction")else{return Ok(None);};
    // A nonlinear moving 3D geometric frame is not certified by this fixed
    // Cartesian witness. Actual surface collision proofs remain separate.
    if super::super::optional(friction,"geometryBinding").is_some()||friction["basis"]!="orthonormal-material-displacement"||
        friction["unit"]!="m"||real(&friction["compliance"])?!=0.{return Ok(None);}
    let mu=real(&friction["coefficient"])?;
    if mu<0.{return Err("E_TYPE: actual nonnegative physical friction coefficient".into());}
    let Some(tangent)=friction["basisVectors"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let normal=&friction["normalVector"];
    let(Some(a),Some(z),Some(n))=(axis(&tangent[0])?,axis(&tangent[1])?,axis(normal)?)else{return Ok(None);};
    let [x,y,j]=[a.0,z.0,n.0];
    if y!=(x+1)%3||j!=(y+1)%3{
        if x==y||x==j||y==j||y!=(x+2)%3||j!=(y+2)%3||a.1*z.1*n.1!= -1.{return Ok(None);}
    }else if a.1*z.1*n.1!=1.{return Ok(None);}
    let displacement=&friction["relativeDisplacement"];
    let Some(rows)=displacement.as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let mut coords=[0usize;3];let mut references=[0.;3];
    for (k,v) in rows.iter().enumerate(){
        if let Some(q)=coordinate(v)?{coords[k]=q;}
        else if let Some(terms)=args(v,"sub",2){
            let (Some(q),Some(reference))=(coordinate(&terms[0])?,number(&terms[1])?)else{return Ok(None);};
            coords[k]=q;references[k]=reference;
        }else{return Ok(None);}
    }
    if coords[0]==coords[1]||coords[1]==coords[2]||coords[2]==coords[0]{return Ok(None);}
    let Some(equations)=friction["expressions"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let Some(normal_law)=args(&source["expression"],"add",2)else{return Ok(None);};
    let Some(offset)=number(&friction["normalOffset"])?else{return Ok(None);};
    let Some(equation_offset)=number(&normal_law[1])?else{return Ok(None);};
    if offset!=equation_offset||!dot_bound(&equations[0],&tangent[0],displacement,b,c)?||
        !dot_bound(&equations[1],&tangent[1],displacement,b,c)?||!dot_bound(&normal_law[0],normal,displacement,b,c)?{return Ok(None);}
    let Some(gap_position)=exact_add(references[j],-n.1*offset)else{return Ok(None);};
    let id=source["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual Coulomb contact authority")?;
    Ok(Some(Contact{id,coordinates:[coords[x],coords[y],coords[j]],direction:[a.1,z.1,n.1],coefficient:mu,gap_position}))
}
pub(super) fn observe(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if path.previous.len()!=3||super::super::optional(inputs,"massMatrix").is_some()||super::super::optional(inputs,"potentialExpression").is_some(){
        return unknown("actual-Cartesian-Coulomb-profile-needs-one-diagonal-three-coordinate-component",b);
    }
    let constraints=inputs["constraints"].as_array().filter(|v|v.len()==1);
    let Some(source)=constraints.and_then(|rows|rows.first())else{
        return unknown("continuous-Coulomb-profile-needs-a-unique-authored-contact",b);
    };
    let Some(binding)=contact(source,b,c)?else{
        return unknown("contact-does-not-bind-an-exact-fixed-orthogonal-Cartesian-frame",b);
    };
    let force_units=inputs["forceUnits"].as_array().filter(|v|v.len()==3&&v.iter().all(|v|v=="N"));
    let coordinate_units=inputs["coordinateUnits"].as_array().filter(|v|v.len()==3&&v.iter().all(|v|v=="m"));
    let Some(diagonal)=inputs["inverseMass"]["diagonal"].as_array().filter(|v|v.len()==3)else{return unknown("missing-actual-diagonal-Coulomb-mass",b);};
    if force_units.is_none()||coordinate_units.is_none()||binding.coordinates.iter().any(|i|*i>=3){
        return unknown("missing-actual-Cartesian-coordinate-or-force-authority",b);
    }
    let stationary=|index:usize|path.previous[index]==path.current[index]&&(!path.cubic||
        path.previous_velocity.get(index)==Some(&0.)&&path.current_velocity.get(index)==Some(&0.));
    if !stationary(binding.coordinates[2])||path.previous[binding.coordinates[2]]!=binding.gap_position{
        return unknown("continuous-Coulomb-profile-needs-a-zero-gap-stationary-normal-axis",b);
    }
    let stick=stationary(binding.coordinates[0])&&stationary(binding.coordinates[1]);
    let damping=Range::exact(real(&inputs["damping"])?);
    let tolerance=real(&policy["absoluteToleranceNewtons"])?;
    if tolerance<0.||damping.low<0.{return Err("E_TYPE: nonnegative authored Coulomb tolerance and damping".into());}
    let continuous=&program["continuous"];
    let max=size(&continuous["maximumIntervals"])?;let depth=size(&continuous["maximumDepth"])?;
    let min_width=real(&continuous["minimumParameterWidth"])?;
    if max==0||depth==0||depth>53||min_width<=0.||min_width>1.{return Err("E_TYPE: actual Coulomb proof partition".into());}
    let mut masses=[Range::exact(0.);3];
    for (i,mass) in masses.iter_mut().enumerate(){
        let value=real(&diagonal[binding.coordinates[i]])?;
        if value<=0.{return unknown("static-Coulomb-proof-cannot-infer-pinned-mass-reactions",b);}
        *mass=Range::exact(1.).div(Range::exact(value));
    }
    let baseline=b.live_bytes;
    let result=(||->Result<Option<Value>>{
        let bases=super::super::optional(inputs,"forces").map(|v|v.as_array().filter(|r|r.len()==3)
            .ok_or("E_TYPE: actual Cartesian external force components")).transpose()?;
        let expressions=super::super::optional(inputs,"forceExpressions").map(|v|v.as_array().filter(|r|r.len()==3)
            .ok_or("E_TYPE: actual Cartesian external force expression components")).transpose()?;
        if bases.is_none()&&expressions.is_none(){return unknown("missing-complete-Cartesian-external-force-authority",b);}
        b.reserve(bytes(depth+2,64)?.checked_add(4096).ok_or("E_LIMIT: actual Coulomb interval workspace")?)?;
        let mut pending=Vec::new();pending.try_reserve_exact(depth+2)?;pending.push((0.,1.,0usize));
        let mut intervals=Vec::new();let mut visited=0;let mut end=0.;
        let mut overall=Status::Bound;
        while let Some((lo,hi,level))=pending.pop(){
            b.charge(768,c)?;
            let mut status=Status::Unknown;let mut observed=None;
            if visited<max{
                visited+=1;
                let u=Range::interval(lo,hi);
                let coord=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                let state=State{coordinate:&coord,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                let mut required=[Range::exact(0.);3];let mut tangent_velocity=[Range::exact(0.);2];
                for axis in 0..3{
                    let i=binding.coordinates[axis];let sign=Range::exact(binding.direction[axis]);
                    let external=Range::exact(bases.map(|v|real(&v[i])).transpose()?.unwrap_or(0.));
                    let external=if let Some(source)=expressions{external.add(evaluate(&source[i],&state,program,b,c)?)}else{external};
                    let rate=velocity(i)?;
                    required[axis]=masses[axis].mul(path.acceleration(i,u)?.add(damping.mul(rate))).sub(external).mul(sign);
                    if axis<2{tangent_velocity[axis]=rate.mul(sign);}
                }
                let radius=Range::exact(binding.coefficient).mul(required[2]);
                let mut friction_state="unresolved";
                if required[2].defined&&required[2].high<0.{status=Status::Violating;}
                else if required[2].defined&&required[2].low>=0.{
                    if stick{
                        let tangent_sq=required[0].square().add(required[1].square());
                        let cone=tangent_sq.sub(radius.square());
                        status=if cone.defined&&cone.high<=0.{friction_state="static-cone";Status::Bound}
                            else if cone.defined&&cone.low>0.{Status::Violating}else{Status::Unknown};
                    }else{
                        let speed=sqrt_range(tangent_velocity[0].square().add(tangent_velocity[1].square()),b,c)?;
                        if speed.defined&&speed.low>0.{
                            friction_state="running-opposed-to-actual-slip";
                            status=(0..2).fold(Status::Bound,|out,i|{
                                let predicted=radius.mul(tangent_velocity[i].div(speed)).neg();
                                out.merge(residual(required[i].sub(predicted),tolerance))
                            });
                        }
                    }
                }
                observed=Some(json!({"basis":"exact-fixed-Cartesian-contact-frame","normalReactionNewtons":bounds(required[2]),
                    "tangentReactionNewtons":[bounds(required[0]),bounds(required[1])],"tangentVelocityMetresPerSecond":tangent_velocity.map(bounds),
                    "frictionRadiusNewtons":bounds(radius),"regime":friction_state}));
            }
            if status==Status::Unknown&&visited<max&&level<depth&&hi-lo>min_width{
                let middle=lo+(hi-lo)*0.5;
                if middle>lo&&middle<hi{pending.push((middle,hi,level+1));pending.push((lo,middle,level+1));continue;}
            }
            if end!=lo||hi<=lo{return Err("E_INVARIANT: Coulomb interval partition has a gap".into());}
            end=hi;overall=overall.merge(status);b.reserve(2048)?;
            intervals.push(json!({"parameter":[lo,hi],"state":status.text(),"contactForceEvidence":observed}));
        }
        if end!=1.{return Err("E_INVARIANT: actual Coulomb partition did not reach the endpoint".into());}
        Ok(Some(json!({"state":overall.text(),"scope":"single exact fixed Cartesian stationary-normal Coulomb contact",
            "contact":binding.id,"continuousCoverage":true,"frames":intervals,"absoluteToleranceNewtons":tolerance,
            "source":"actual derivatives and forces, not XPBD impulses","generalLoadTransferProved":false})))
    })();
    b.live_bytes=baseline;
    if let Ok(Some(value))=&result{let retained=super::super::held(value,b,c)?;b.reserve(retained)?;}
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    fn profile()->Value{json!({"maximumExpressionNodes":256,"maximumExpressionDepth":12,
        "continuous":{"maximumIntervals":16,"maximumDepth":4,"minimumParameterWidth":0.001,
            "forceBalance":{"schema":"asterion.native-axis-friction-balance-policy/1","absoluteToleranceNewtons":1e-8}}})}
    fn input(forces:[f64;3])->Value{
        let d=(0..3).map(|i|json!({"op":"coordinate","index":i})).collect::<Vec<_>>();
        let x=[1.,0.,0.];let y=[0.,1.,0.];let z=[0.,0.,1.];
        let dot=|v:[f64;3]|json!({"op":"add","args":(0..3).map(|i|json!({"op":"mul","args":[v[i],d[i]]})).collect::<Vec<_>>()});
        json!({"forces":forces,"damping":0.,"inverseMass":{"diagonal":[1.,1.,1.]},
            "coordinateUnits":["m","m","m"],"forceUnits":["N","N","N"],"constraints":[
                {"id":"bound-floor","kind":"nonnegative","unit":"m","compliance":0.,
                 "expression":{"op":"add","args":[dot(z),0.]},
                 "friction":{"basis":"orthonormal-material-displacement","unit":"m","compliance":0.,"coefficient":0.5,
                    "basisVectors":[x,y],"normalVector":z,"relativeDisplacement":d,"normalOffset":0.,
                    "expressions":[dot(x),dot(y)]}}]})
    }
    #[test]
    fn actual_static_cone_rejects_excess_tangential_load_and_stale_anchor_expression(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let q=[0.;3];let p=profile();
        let path=Path{previous:&q,previous_velocity:&q,current:&q,current_velocity:&q,dt:1.,cubic:true};
        let mut i=input([1.,0.,-4.]);
        let good=super::super::observe(&p,&i,&path,0.,None,&mut b,&c).unwrap().unwrap();
        assert_eq!(good["state"],"proved");
        assert_eq!(good["frames"][0]["contactForceEvidence"]["regime"],"static-cone");
        i["forces"][0]=json!(3.);
        assert_eq!(super::super::observe(&p,&i,&path,0.,None,&mut b,&c).unwrap().unwrap()["state"],"violating");
        i["constraints"][0]["friction"]["expressions"][1]=json!({"op":"coordinate","index":0});
        assert_eq!(super::super::observe(&p,&i,&path,0.,None,&mut b,&c).unwrap().unwrap()["state"],"unresolved");
    }
    #[test]
    fn actual_sliding_force_balances_only_when_opposed_to_the_measured_velocity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let q0=[0.;3];let q1=[1.,0.,0.];let v=[1.,0.,0.];let p=profile();
        let path=Path{previous:&q0,previous_velocity:&v,current:&q1,current_velocity:&v,dt:1.,cubic:false};
        let good=super::super::observe(&p,&input([2.,0.,-4.]),&path,0.,None,&mut b,&c).unwrap().unwrap();
        assert_eq!(good["state"],"proved");
        assert_eq!(good["frames"][0]["contactForceEvidence"]["regime"],"running-opposed-to-actual-slip");
        let bad=super::super::observe(&p,&input([-2.,0.,-4.]),&path,0.,None,&mut b,&c).unwrap().unwrap();
        assert_eq!(bad["state"],"violating");
    }
}
