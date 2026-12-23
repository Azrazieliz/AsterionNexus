//! A periodic closure may return through a signed integer turn on a
//! genuinely unwrapped local-axis coordinate, but never by treating an
//! arbitrary Cartesian or principal-log endpoint as periodic modulo 2π.
use super::super::{bytes,interval::Range,optional,real,size,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct Winding<'a>{id:&'a str,turns:i64,maximum:f64,axis:usize,reference:&'a Value}
impl Winding<'_>{
    pub(super) fn target(self)->f64{std::f64::consts::TAU*self.turns as f64}
    fn exact_target(self)->Range{
        let nominal=std::f64::consts::TAU;let bits=nominal.to_bits();
        // Adjacent binary64 endpoints enclose the mathematical 2π; do
        // not treat the nominal solver coefficient as exact physical 2π.
        Range::interval(f64::from_bits(bits-1),f64::from_bits(bits+1)).mul(Range::exact(self.turns as f64))
    }
}
pub(super) type Windings<'a>=BTreeMap<usize,Winding<'a>>;

fn source<'a>(step:&'a Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Windings<'a>>{
    let geometry=&step["collisionGeometry"];
    let mut result=Windings::new();
    let Some(rows)=geometry["jointEnvelopes"].as_array()else{return Ok(result);};
    for joint in rows{
        b.charge(6,c)?;
        let lift=&joint["rotationLift"];let scope=&lift["scope"];
        let Some(turns)=optional(scope,"periodicTurns")else{continue;};
        let turns=turns.as_i64().filter(|v|v.unsigned_abs()<=(1u64<<53)).ok_or("E_TYPE: exact signed integer turn winding")?;
        if turns==0{continue;}
        let id=joint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual lifted joint identity")?;
        let index=size(&lift["coordinate"]["index"])?;let axis=size(&scope["axis"])?;
        let maximum=real(&scope["maximumAbsRadians"])?;
        let row=geometry["sourceBindings"].as_array().and_then(|v|v.get(index)).ok_or("E_BINDING: bound angular winding coordinate")?;
        if scope["schema"]!="asterion.native-joint-axis-lift/1"||lift["coordinate"]["op"]!="coordinate"||index>=n||axis>=3||maximum<=0.
            ||row["id"].as_str()!=Some(id)||row["kind"]!="joint"||row["path"]!="rotation-axis-lift"||row["unit"]!="rad"||row["frame"]!="local"
            ||row["axis"]!=scope["axis"]||row["maximumAbsRadians"]!=scope["maximumAbsRadians"]||!joint["hingeLimits"].is_null()
            ||step["coordinateUnits"][index]!="rad"||lift["referenceQuaternion"].as_array().is_none_or(|v|v.len()!=4){
            return Err("E_BINDING: integer winding lacks its actual signed native fixed-axis coordinate".into());
        }
        let winding=Winding{id,turns,maximum,axis,reference:&lift["referenceQuaternion"]};
        if winding.target().abs()*0.5>maximum{return Err("E_SCOPE: signed return winding cannot fit in the admitted unwrapped joint range".into());}
        b.reserve(128)?;
        if result.insert(index,winding).is_some(){return Err("E_BINDING: a winding coordinate has conflicting joint authorities".into());}
    }
    Ok(result)
}
fn literal_integer(value:&Value)->Result<Option<i64>>{
    let literal=if value["op"]=="constant"{&value["value"]}else{value};
    if !literal.is_number(){return Ok(None);}
    let value=real(literal)?;
    Ok((value.fract()==0.&&value.abs()<=4_503_599_627_370_496.).then_some(value as i64))
}

/// Prove the expression translates by an integer multiple of mathematical
/// 2π under the authorized winding. A sin/cos consumes that shift exactly.
/// Other nonlinear operators must see invariant operands.
struct Algebra<'a,'b,'c>{windings:&'a Windings<'b>,budget:&'c mut Budget,cancel:&'c AtomicBool,nodes:usize,maximum_nodes:usize,maximum_depth:usize}
impl Algebra<'_,'_,'_>{
    fn walk(&mut self,v:&Value,depth:usize)->Result<Option<i64>>{
        self.budget.charge(4,self.cancel)?;self.nodes=self.nodes.checked_add(1).ok_or("E_LIMIT: actual winding-law node count")?;
        if self.nodes>self.maximum_nodes||depth>self.maximum_depth{return Err("E_BUDGET: actual angular equivalence source expression".into());}
        if v.is_number(){return Ok(Some(0));}
        let op=v["op"].as_str().ok_or("E_TYPE: actual angular-equivalence expression")?;
        match op{
            "constant"|"velocity"|"time"=>return Ok(Some(0)),
            "coordinate"=>return Ok(Some(self.windings.get(&size(&v["index"])?).map_or(0,|x|x.turns))),
            _=>(),
        }
        let args=v["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual winding-law operands")?;
        let mut shift=0i64;let mut shifted=None;
        for (i,arg) in args.iter().enumerate(){
            let Some(s)=self.walk(arg,depth+1)?else{return Ok(None);};
            match op{
                "add"=>{let Some(next)=shift.checked_add(s)else{return Ok(None);};shift=next;},
                "sub" if args.len()==2=>{if i==0{shift=s;}else{
                    let Some(next)=shift.checked_sub(s)else{return Ok(None);};shift=next;
                }},
                "neg" if args.len()==1=>{let Some(next)=s.checked_neg()else{return Ok(None);};shift=next;},
                "sin"|"cos" if args.len()==1=>(),
                "mul"|"div"=>{
                    if s!=0{
                        if shifted.replace(i).is_some(){return Ok(None);}
                        shift=s;
                    }
                }
                _ if s==0=>(),
                _=>return Ok(None),
            }
        }
        if let Some(i)=shifted{
            if op=="div"{
                if i!=0||args.len()!=2{return Ok(None);}
                let Some(divisor)=literal_integer(&args[1])? else{return Ok(None);};
                if divisor==0||shift.checked_rem(divisor)!=Some(0){return Ok(None);}
                return Ok(shift.checked_div(divisor));
            }
            for (j,arg) in args.iter().enumerate(){
                if j==i{continue;}
                let Some(k)=literal_integer(arg)? else{return Ok(None);};
                let Some(next)=shift.checked_mul(k)else{return Ok(None);};
                shift=next;
            }
        }
        Ok(Some(shift))
    }
    fn check(&mut self,v:&Value,depth:usize)->Result<bool>{
        if depth>self.maximum_depth{return Err("E_BUDGET: actual source schedule nesting for winding check".into());}
        self.budget.charge(2,self.cancel)?;
        if v.is_null(){return Ok(true);}
        if let Some(rows)=v.as_array(){
            for row in rows{if !self.check(row,depth+1)?{return Ok(false);}}
            return Ok(true);
        }
        self.nodes=0;
        Ok(self.walk(v,0)?==Some(0))
    }
}
pub(super) fn read<'a>(steps:&'a[Value],n:usize,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Windings<'a>>{
    let mut canonical=None;
    for step in steps{
        b.charge(8,c)?;
        let live=b.live_bytes;
        let found=source(step,n,b,c)?;
        if let Some(expected)=&canonical{
            if expected!=&found{return Err("E_SCOPE: authored lifted winding changes between retained cycle intervals".into());}
            drop(found);b.live_bytes=live;
        }else{canonical=Some(found);}
    }
    let windings=canonical.unwrap_or_default();
    if windings.is_empty(){return Ok(windings);}
    if program["continuous"].is_null(){return Err("E_SCOPE: a lifted rotational return seam requires independent full native interval geometry".into());}
    let maximum_nodes=size(&program["maximumExpressionNodes"])?;let maximum_depth=size(&program["maximumExpressionDepth"])?;
    let mut checked=Algebra{windings:&windings,budget:b,cancel:c,nodes:0,maximum_nodes,maximum_depth};
    for step in steps{
        for law in [&step["forceExpressions"],&step["potentialExpression"],&step["massMatrix"]["entries"]]{
            if !checked.check(law,0)?{return Err("E_SCOPE: actual force or kinetic equation is not invariant under the signed angular winding".into());}
        }
        let rows=step["constraints"].as_array().ok_or("E_TYPE: actual winding continuity constraints")?;
        for constraint in rows{
            if !checked.check(&constraint["expression"],0)?{
                return Err("E_SCOPE: actual constraint equation is not invariant under the signed angular winding".into());
            }
            if let Some(friction)=optional(constraint,"friction"){
                for key in ["basisVectors","normalVector","relativeDisplacement","normalOffset","expressions"]{
                    if !checked.check(&friction[key],0)?{
                        return Err("E_SCOPE: actual friction law crosses the signed angular replay gauge".into());
                    }
                }
            }
        }
    }
    Ok(windings)
}

pub(super) fn witness(windings:&Windings<'_>,initial:&[f64],returned:&[f64],scale:&[f64],tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<(f64,Value)>{
    b.reserve(bytes(windings.len(),2048)?)?;
    let mut rows=Vec::new();rows.try_reserve_exact(windings.len())?;
    let mut maximum=0f64;
    for (&i,&winding) in windings{
        b.charge(64,c)?;
        let difference=Range::exact(returned[i]).sub(Range::exact(initial[i])).sub(winding.exact_target());
        let scaled=difference.div(Range::exact(scale[i]));
        let velocity_index=initial.len()/2+i;
        let velocity=Range::exact(returned[velocity_index]).sub(Range::exact(initial[velocity_index])).div(Range::exact(scale[velocity_index]));
        if !scaled.defined||!velocity.defined{return Err("E_NUMERIC: unresolved exact directed lifted seam residual".into());}
        let residual=scaled.low.abs().max(scaled.high.abs()).max(velocity.low.abs()).max(velocity.high.abs());
        maximum=maximum.max(residual);
        rows.push(json!({"joint":winding.id,"axis":winding.axis,"coordinate":i,"exactIntegerTurns":winding.turns,
            "actualStartRadians":initial[i],"actualEndRadians":returned[i],
            "orientationErrorRadiansEnclosure":[difference.low,difference.high],
            "scaledVelocityErrorEnclosure":[velocity.low,velocity.high],
            "maximumDirectedScaledResidual":residual,"state":if residual<=tolerance{"proved"}else{"unresolved"}}));
    }
    Ok((maximum,json!({"rotationWindings":rows,
        "method":"signed integer 2π lift; actual native position and velocity endpoints; equivalent file-owned laws",
        "scope":"mechanical angular seam only; geometric, material, contact and visible repeat gates remain independent"})))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_unwrapped_replay_closes_a_signed_turn_but_rejects_nonperiodic_laws(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<28);
        let turn=std::f64::consts::TAU;
        let x=json!({"op":"coordinate","index":0});
        let half=json!({"op":"mul","args":[{"op":"constant","value":0.5},x]});
        let zero=json!({"op":"constant","value":0.});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"periodic-cycle",
            "maximumExpressionNodes":128,"maximumExpressionDepth":32,"maximumIterations":16,"residualTolerance":1e-10,"warmStart":false,
            "shooting":{"maximumIterations":4,"maximumLineSearch":4,"residualTolerance":1e-8,"differenceStep":1e-5,"pivotTolerance":1e-12},
            "continuous":{"maximumIntervals":128,"maximumDepth":8,"minimumParameterWidth":0.001,"scaledTolerance":0.}});
        let step=json!({"dt":1.,"damping":0.,"inverseMass":{"diagonal":[1.]},"forces":[0.],"coordinateUnits":["rad"],
            "constraints":[],"trajectory":{"interpolation":"linear"},
            "collisionGeometry":{"sourceBindings":[{"kind":"joint","id":"wheel","path":"rotation-axis-lift","axis":2,
                "unit":"rad","frame":"local","maximumAbsRadians":7.}],
                "jointEnvelopes":[{"id":"wheel","rawRotation":[zero,zero,{"op":"sin","args":[half]},{"op":"cos","args":[half]}],
                    "rotationLog":[zero,zero,x],"rotationLift":{"scope":{"schema":"asterion.native-joint-axis-lift/1","axis":2,
                        "maximumAbsRadians":7.,"periodicTurns":1},"coordinate":x,"referenceQuaternion":[0.,0.,0.,1.]},
                    "scale":[1.,1.,1.],"translation":[0.,0.,0.]}]}});
        let mut input=json!({"initial":{"coordinates":[0.],"velocity":[turn]},"stateScale":[1.,1.],
            "fixed":[{"index":0,"value":0.},{"index":1,"value":turn}],"steps":[step]});
        let out=super::super::super::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(out["converged"],true);
        assert!(out["final"]["coordinates"][0].as_f64().unwrap()>6.);
        let seam=&out["continuousVerification"]["liftedRotationSeam"]["rotationWindings"][0];
        assert_eq!(seam["exactIntegerTurns"],1);assert_eq!(seam["state"],"proved");
        input["steps"][0]["forceExpressions"]=json!([{"op":"sin","args":[half]}]);
        assert!(super::super::super::execute(&program,&input,&mut b,&c).err().unwrap().to_string().contains("not invariant"));
        input["steps"][0]["forceExpressions"]=json!([{"op":"sin","args":[x]}]);
        assert!(read(input["steps"].as_array().unwrap(),1,&program,&mut b,&c).is_ok());
    }
}
