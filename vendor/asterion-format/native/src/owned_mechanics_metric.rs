//! Actual generalized-coordinate kinetic metrics. The file supplies M(q,t)
//! or a compatible fixed inverse metric; derivatives of that same M produce
//! the inertial terms. No rigid-body or garment model is inferred here.
use super::{bytes,dot,expression,real,vector,Budget,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

enum Kind{InverseDiagonal(Vec<f64>),InverseDense{values:Vec<f64>,factor:Vec<f64>},MassDense{values:Vec<f64>,factor:Vec<f64>}}
pub(super) struct Metric{kind:Kind,pub inertial:Vec<f64>,length:usize,pub state_dependent:bool}
fn factor(values:&[f64],n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    b.reserve(bytes(values.len(),8)?)?;let mut result=vec![0.;values.len()];
    for row in 0..n{for column in 0..=row{b.charge(column as u64+2,c)?;
        if values[row*n+column]!=values[column*n+row]{return Err("E_TYPE: actual kinetic metric must be exactly symmetric".into());}
        let mut value=values[row*n+column];for k in 0..column{value-=result[row*n+k]*result[column*n+k];}
        if !value.is_finite(){return Err("E_NUMERIC: kinetic factorization overflow".into());}
        result[row*n+column]=if row==column{if value<=0.{return Err("E_INCONSISTENT: actual kinetic metric is not positive definite".into());}libm::sqrt(value)}else{value/result[column*n+column]};
        if !result[row*n+column].is_finite(){return Err("E_NUMERIC: kinetic factorization is unrepresentable".into());}
    }}Ok(result)
}
fn solve(factor:&[f64],right:&[f64],n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    b.reserve(bytes(n,8)?)?;let mut result=right.to_vec();
    for row in 0..n{b.charge(row as u64+1,c)?;let mut value=result[row];for column in 0..row{value-=factor[row*n+column]*result[column];}result[row]=value/factor[row*n+row];}
    for row in(0..n).rev(){b.charge((n-row)as u64,c)?;let mut value=result[row];for column in row+1..n{value-=factor[column*n+row]*result[column];}result[row]=value/factor[row*n+row];
        if !result[row].is_finite(){return Err("E_NUMERIC: actual kinetic solve overflow".into());}}
    Ok(result)
}
fn no_velocity(value:&Value,depth:usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;if depth>maximum{return Err("E_BUDGET: kinetic expression depth".into());}
    if value["op"]=="velocity"{return Err("E_TYPE: M(q,t) cannot silently stand for a velocity-dependent nonquadratic kinetic law".into());}
    if let Some(args)=value["args"].as_array(){for argument in args{no_velocity(argument,depth+1,maximum,b,c)?;}}Ok(())
}
fn matrix(value:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let rows=value.as_array().filter(|v|v.len()==n).ok_or("E_TYPE: actual square kinetic array")?;let count=n.checked_mul(n).ok_or("E_LIMIT: kinetic array extent")?;
    b.reserve(bytes(count,8)?)?;let mut values=Vec::new();values.try_reserve_exact(count)?;for row in rows{let row=row.as_array().filter(|v|v.len()==n).ok_or("E_TYPE: complete square kinetic row")?;
        for value in row{b.charge(1,c)?;values.push(real(value)?);}}Ok(values)
}
impl Metric{
    pub(super) fn from_effective_inverse(values:Vec<f64>,b:&mut Budget)->Result<Self>{
        let n=values.len();
        b.reserve(bytes(n,8)?)?;
        Ok(Self{kind:Kind::InverseDiagonal(values),inertial:vec![0.;n],length:n,state_dependent:false})
    }
    pub fn parse(inputs:&Value,state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let n=state.coordinates.len();if state.velocity.len()!=n{return Err("E_TYPE: actual kinetic phase-space extent".into());}b.reserve(bytes(n,8)?)?;let mut inertial=vec![0.;n];
        if let Some(source)=super::optional(inputs,"massMatrix"){
            if super::optional(inputs,"inverseMass").is_some(){return Err("E_INCONSISTENT: two independent kinetic metric authorities".into());}
            let rows=source["entries"].as_array().filter(|rows|rows.len()==n).ok_or("E_TYPE: actual M(q,t) expression rows")?;
            if rows.iter().any(|row|row.as_array().map(Vec::len)!=Some(n)){return Err("E_TYPE: actual square M(q,t) expression extent".into());}
            let count=n.checked_mul(n).ok_or("E_LIMIT: coupled kinetic metric extent")?;b.reserve(bytes(count,8)?)?;let mut values=vec![0.;count];
            let depth=super::size(&program["maximumExpressionDepth"])?;
            for i in 0..n{for j in 0..=i{b.charge(1,c)?;no_velocity(&rows[i][j],0,depth,b,c)?;
                let(value,gradient)=expression::sparse(&rows[i][j],state,program,b,c)?;
                if i!=j{no_velocity(&rows[j][i],0,depth,b,c)?;let(other,transpose)=expression::sparse(&rows[j][i],state,program,b,c)?;
                    let consistent=value==other&&gradient.coordinates==transpose.coordinates&&gradient.time==transpose.time;
                    let held=transpose.bytes()?;drop(transpose);b.release(held);if !consistent{return Err("E_INCONSISTENT: kinetic matrix and its actual derivatives are not symmetric at this state".into());}
                }
                values[i*n+j]=value;values[j*n+i]=value;
                let vi=state.velocity[i];let vj=state.velocity[j];
                // Euler–Lagrange inertial term for L=1/2 v^T M(q,t) v:
                // C_i = (dM_ij/dq_k)v_jv_k - 1/2(dM_jk/dq_i)v_jv_k
                //       + (dM_ij/dt)v_j. Both symmetric entries are included.
                inertial[i]+=gradient.time*vj;if i!=j{inertial[j]+=gradient.time*vi;}
                for(k,derivative)in &gradient.coordinates{b.charge(8,c)?;let vk=state.velocity[*k];inertial[i]+=derivative*vj*vk;inertial[*k]-=0.5*derivative*vi*vj;
                    if i!=j{inertial[j]+=derivative*vi*vk;inertial[*k]-=0.5*derivative*vi*vj;}}
                let held=gradient.bytes()?;drop(gradient);b.release(held);
            }}
            if inertial.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual inertial force overflow".into());}let factor=factor(&values,n,b,c)?;
            return Ok(Self{kind:Kind::MassDense{values,factor},inertial,length:n,state_dependent:true});
        }
        let source=&inputs["inverseMass"];let kind=if let Some(source)=source.get("diagonal"){
            if inputs["inverseMass"].get("matrix").is_some(){return Err("E_INCONSISTENT: ambiguous inverse kinetic representation".into());}
            let values=vector(source,n,b)?;b.charge(n as u64,c)?;if values.iter().any(|v|*v<0.){return Err("E_TYPE: nonnegative actual inverse mass".into());}Kind::InverseDiagonal(values)
        }else{let values=matrix(&source["matrix"],n,b,c)?;let factor=factor(&values,n,b,c)?;Kind::InverseDense{values,factor}};
        Ok(Self{kind,inertial,length:n,state_dependent:false})
    }
    pub fn inverse(&self,right:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        if right.len()!=self.length{return Err("E_TYPE: actual generalized-force extent".into());}
        match &self.kind{
            Kind::InverseDiagonal(values)=>{b.reserve(bytes(right.len(),8)?)?;let mut result=Vec::new();result.try_reserve_exact(right.len())?;for(v,r)in values.iter().zip(right){b.charge(1,c)?;let value=v*r;if !value.is_finite(){return Err("E_NUMERIC: actual mass inverse product".into());}result.push(value);}Ok(result)},
            Kind::InverseDense{values,..}=>{b.reserve(bytes(right.len(),8)?)?;let mut result=Vec::new();result.try_reserve_exact(right.len())?;for row in values.chunks_exact(self.length){b.charge(self.length as u64,c)?;result.push(dot(row,right)?);}Ok(result)},
            Kind::MassDense{factor,..}=>solve(factor,right,self.length,b,c),
        }
    }
    pub fn momentum(&self,velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        if velocity.len()!=self.length{return Err("E_TYPE: actual momentum phase-space extent".into());}
        match &self.kind{
            // Pinned coordinates carry an independent support reaction; zero
            // below is an excluded storage slot, not a finite inferred mass.
            Kind::InverseDiagonal(values)=>{b.reserve(bytes(velocity.len(),8)?)?;let mut result=Vec::new();result.try_reserve_exact(velocity.len())?;for(v,x)in values.iter().zip(velocity){b.charge(1,c)?;let p=if *v==0.{0.}else{x/v};if !p.is_finite(){return Err("E_NUMERIC: actual momentum overflow".into());}result.push(p);}Ok(result)},
            Kind::InverseDense{factor,..}=>solve(factor,velocity,self.length,b,c),
            Kind::MassDense{values,..}=>{b.reserve(bytes(velocity.len(),8)?)?;let mut result=Vec::new();result.try_reserve_exact(velocity.len())?;for row in values.chunks_exact(self.length){b.charge(self.length as u64,c)?;result.push(dot(row,velocity)?);}Ok(result)},
        }
    }
    pub(super) fn coordinate_diagonal(&self)->bool{matches!(&self.kind,Kind::InverseDiagonal(_))}
    pub(super) fn exact_source_inverse_entry(&self,i:usize,j:usize)->Option<f64>{
        if i>=self.length||j>=self.length{return None;}
        match &self.kind{
            Kind::InverseDiagonal(values)=>Some(if i==j{values[i]}else{0.}),
            Kind::InverseDense{values,..}=>Some(values[i*self.length+j]),
            Kind::MassDense{..}=>None,
        }
    }
    /// Only exact input inverse entries can establish a structural zero
    /// here. The inverse of a state-evaluated forward M(q,t) is not inferred
    /// block-diagonal from rounded values or the sparsity of its factor.
    pub(super) fn visit_exact_inverse_links(&self,mut visit:impl FnMut(usize,usize,&mut Budget)->Result<()>,
        b:&mut Budget,c:&AtomicBool)->Result<bool>{
        match &self.kind{
            Kind::InverseDiagonal(_)=>Ok(true),
            Kind::InverseDense{values,..}=>{
                for i in 0..self.length{for j in 0..i{
                    b.charge(4,c)?;
                    if values[i*self.length+j]!=0.{visit(i,j,b)?;}
                }}
                Ok(true)
            },
            Kind::MassDense{..}=>Ok(false),
        }
    }
    pub fn fixed(&self,index:usize)->bool{matches!(&self.kind,Kind::InverseDiagonal(values) if values[index]==0.)}
    /// Local cloth constraints retain local work under a diagonal metric. A
    /// genuinely coupled dense metric uses its actual nonlocal response.
    pub fn direction(&self,gradient:&[(usize,f64)],b:&mut Budget,c:&AtomicBool)->Result<(f64,Vec<(usize,f64)>)>{
        if gradient.iter().any(|(index,_)|*index>=self.length)||gradient.windows(2).any(|p|p[0].0>=p[1].0){return Err("E_TYPE: sorted distinct actual generalized gradient".into());}
        if let Kind::InverseDiagonal(values)=&self.kind{b.reserve(bytes(gradient.len(),std::mem::size_of::<(usize,f64)>())?)?;let mut direction=Vec::new();direction.try_reserve_exact(gradient.len())?;let mut denominator=0.;
            for(index,value)in gradient{b.charge(3,c)?;let weighted=value*values[*index];denominator+=value*weighted;if !weighted.is_finite()||!denominator.is_finite(){return Err("E_NUMERIC: local mechanical projection overflow".into());}if weighted!=0.{direction.push((*index,weighted));}}
            return Ok((denominator,direction));
        }
        b.reserve(bytes(self.length,8)?)?;let mut dense=vec![0.;self.length];for(index,value)in gradient{dense[*index]=*value;}let weighted=self.inverse(&dense,b,c)?;let denominator=dot(&dense,&weighted)?;
        b.reserve(bytes(self.length,std::mem::size_of::<(usize,f64)>())?)?;let mut direction=Vec::new();direction.try_reserve_exact(self.length)?;
        for(index,value)in weighted.iter().copied().enumerate(){b.charge(1,c)?;if value!=0.{direction.push((index,value));}}
        drop(dense);drop(weighted);b.release(bytes(self.length,16)?);Ok((denominator,direction))
    }
}

pub(super) struct PrescribedCompliance<'a>{pub expression:&'a Value,pub minimum:f64,pub maximum:f64}
pub(super) fn declared_prescribed_compliance<'a>(constraint:&'a Value,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<PrescribedCompliance<'a>>>{
    let Some(source)=super::optional(constraint,"prescribedCompliance")else{return Ok(None);};
    let policy=&program["continuous"]["forceBalance"];
    if source["schema"]!="asterion.native-prescribed-compliance/1"||source.as_object().is_none_or(|v|v.len()!=4)||
        constraint["unit"]!="m"||real(&constraint["compliance"])?<=0.||
        policy["schema"]!="asterion.native-affine-manifold-force-balance-policy/1"||policy["allowPrescribedComplianceTime"]!=true{
        return Err("E_SCOPE: signed time-prescribed compliance needs a positive dimensional bound and independent force observer".into());
    }
    let (minimum,maximum)=(real(&source["minimumMetresPerNewton"])?,real(&source["maximumMetresPerNewton"])?);
    if minimum<=0.||maximum<minimum{return Err("E_SCOPE: actual time-compliance bounds must remain positive and ordered".into());}
    fn time_only(value:&Value,depth:usize,remaining:&mut usize,max:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(16,c)?;
        *remaining=remaining.checked_sub(1).ok_or("E_LIMIT: bounded prescribed compliance expression")?;
        if depth>max{return Err("E_LIMIT: bounded prescribed compliance depth".into());}
        if matches!(value["op"].as_str(),Some("velocity"|"coordinate")){
            return Err("E_SCOPE: a prescribed compliance law cannot depend on the body state".into());
        }
        if let Some(args)=value["args"].as_array(){for arg in args{time_only(arg,depth+1,remaining,max,b,c)?;}}
        Ok(())
    }
    let mut limit=super::size(&program["maximumExpressionNodes"])?;
    let expression=&source["expression"];
    time_only(expression,0,&mut limit,super::size(&program["maximumExpressionDepth"])?,b,c)?;
    Ok(Some(PrescribedCompliance{expression,minimum,maximum}))
}
impl PrescribedCompliance<'_>{
    pub(super) fn at(&self,time:Option<f64>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let time=time.ok_or("E_CLOCK: actual authored time for prescribed compliance")?;
        let value=expression::scalar(self.expression,expression::State{coordinates:&[],velocity:&[],time:Some(time)},program,b,c)?;
        if !(self.minimum..=self.maximum).contains(&value){
            return Err("E_EVIDENCE: actual time-prescribed compliance left its signed dimensional bounds".into());
        }
        Ok(value)
    }
}

pub(super) const NORMAL_DASHPOT:&str="normalDampingNewtonSecondsPerMetre";
pub(super) fn declared_dashpot(constraint:&Value,program:&Value)->Result<Option<f64>>{
    let Some(source)=super::optional(constraint,NORMAL_DASHPOT)else{return Ok(None);};
    let coefficient=real(source)?;
    let policy=&program["continuous"]["forceBalance"];
    if coefficient<0.||constraint["unit"]!="m"||real(&constraint["compliance"])?<=0.||
        !matches!(constraint["kind"].as_str(),Some("equal"|"nonnegative"))||
        policy["schema"]!="asterion.native-affine-manifold-force-balance-policy/1"||policy["allowCompliantDashpot"]!=true{
        return Err("E_SCOPE: signed metric compliant dashpot requires an independent admitted force observer".into());
    }
    if super::optional(constraint,"friction").is_some()&&
        (constraint["kind"]!="nonnegative"||policy["allowCompliantDashpotFrictionCoupling"]!=true){
        return Err("E_SCOPE: viscous and tangential contact need an explicitly signed shared normal load".into());
    }
    Ok(Some(coefficient))
}
fn relative_dashpot(constraint:&Value,coefficient:f64,gap:f64,gradient:&expression::SparseGradient,
    state:expression::State<'_>,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut rate=gradient.time;
    for &(i,direction) in &gradient.coordinates{b.charge(16,c)?;rate+=direction*state.velocity[i];}
    if !rate.is_finite(){return Err("E_NUMERIC: actual signed material gap speed".into());}
    let unload=constraint["kind"]=="nonnegative"&&(gap>0.||rate>=0.);
    let force=if unload{0.}else{-coefficient*rate};
    if !force.is_finite(){return Err("E_NUMERIC: actual compliant viscous normal load".into());}
    Ok(force)
}

pub(super) fn normal_friction_multiplier(constraint:&Value,elastic:f64,state:expression::State<'_>,dt:f64,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let Some(coefficient)=declared_dashpot(constraint,program)?else{return Ok(elastic);};
    if coefficient==0.{return Ok(elastic);}
    let load=b.with_live_scope(|b|{
        let expr=&constraint["expression"];
        no_velocity(expr,0,super::size(&program["maximumExpressionDepth"])?,b,c)?;
        let (gap,gradient)=expression::sparse(expr,state,program,b,c)?;
        relative_dashpot(constraint,coefficient,gap,&gradient,state,b,c)
    })?;
    let multiplier=elastic+load*(dt*dt);
    if !multiplier.is_finite()||multiplier<0.{return Err("E_NUMERIC: actual combined elastic and viscous XPBD cone normal load".into());}
    Ok(multiplier)
}

fn add_contact_damping(inputs:&Value,state:expression::State<'_>,program:&Value,output:&mut[f64],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    for constraint in inputs["constraints"].as_array().into_iter().flatten(){
        let Some(coefficient)=declared_dashpot(constraint,program)? else{continue;};
        let expression=&constraint["expression"];let depth=super::size(&program["maximumExpressionDepth"])?;
        no_velocity(expression,0,depth,b,c)?;
        b.with_live_scope(|b|{
            let (gap,gradient)=expression::sparse(expression,state,program,b,c)?;
            let load=relative_dashpot(constraint,coefficient,gap,&gradient,state,b,c)?;
            if load!=0.{
                for &(i,direction) in &gradient.coordinates{
                    b.charge(16,c)?;output[i]+=load*direction;
                }
            }
            Ok(())
        })?;
    }
    Ok(())
}

pub(super) fn forces(inputs:&Value,state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let n=state.coordinates.len();b.charge(n as u64,c)?;let mut result=if let Some(source)=inputs.get("forces"){vector(source,n,b)?}else{
        if super::optional(inputs,"forceExpressions").is_none()&&super::optional(inputs,"potentialExpression").is_none(){return Err("E_TYPE: actual native force authority is absent".into());}b.reserve(bytes(n,8)?)?;vec![0.;n]};
    if let Some(expressions)=super::optional(inputs,"forceExpressions"){let expressions=expressions.as_array().filter(|rows|rows.len()==n).ok_or("E_TYPE: actual state-dependent force extent")?;
        for(index,expr)in expressions.iter().enumerate(){result[index]+=expression::scalar(expr,state,program,b,c)?;}}
    if let Some(potential)=super::optional(inputs,"potentialExpression"){let(_,gradient)=expression::sparse(potential,state,program,b,c)?;
        if !gradient.velocity.is_empty(){return Err("E_TYPE: velocity-dependent potential requires an explicit generalized force law".into());}
        for(index,value)in &gradient.coordinates{b.charge(1,c)?;result[*index]-=value;}let held=gradient.bytes()?;drop(gradient);b.release(held);
    }
    add_contact_damping(inputs,state,program,&mut result,b,c)?;
    if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: same-state coupled force sum overflow".into());}Ok(result)
}

#[cfg(test)]
mod future_combined_cone_source{
    use super::*;
    use serde_json::json;
    #[test]
    fn viscous_load_uses_physical_units_in_the_actual_coulomb_cone(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let mut policy=json!({"maximumExpressionDepth":8,"maximumExpressionNodes":32,"continuous":{"forceBalance":{
            "schema":"asterion.native-affine-manifold-force-balance-policy/1","allowCompliantDashpot":true,
            "allowCompliantDashpotFrictionCoupling":true}}});
        let constraint=json!({"kind":"nonnegative","unit":"m","compliance":1.,"normalDampingNewtonSecondsPerMetre":2.,
            "expression":{"op":"coordinate","index":0},"friction":{"coefficient":0.5}});
        let observed=|q,v,policy:&Value,b:&mut Budget|normal_friction_multiplier(&constraint,0.5,
            expression::State{coordinates:&[q],velocity:&[v],time:Some(0.)},0.25,policy,b,&c);
        assert_eq!(observed(-1.,-1.,&policy,&mut b).unwrap(),0.625);
        assert_eq!(observed(-1.,1.,&policy,&mut b).unwrap(),0.5);
        assert_eq!(observed(1.,-1.,&policy,&mut b).unwrap(),0.5);
        policy["continuous"]["forceBalance"]["allowCompliantDashpotFrictionCoupling"]=json!(false);
        assert!(observed(-1.,-1.,&policy,&mut b).is_err());
    }
}
