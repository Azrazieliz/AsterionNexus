//! Generic, bounded structural and continuous mechanism induction.
//! E09 supplies the signed observation scope, not executable candidate guesses.
//! Selection data never changes fitted coefficients. This kernel emits ordinary
//! native.program ASTs, not an interpreter, model wrapper or accepted claim.
use super::{numeric,value_bytes};
use crate::{operative::{self,Budget,contracts::{self,Contract,Truth}},Result};
use serde_json::{json,Map,Value};
use std::borrow::Cow;
use std::collections::{BTreeMap,BTreeSet};
#[path="native_mechanism_paths.rs"]mod paths;
#[path="native_mechanism_paths_numeric.rs"]mod numeric_paths;
#[path="native_mechanism_memory.rs"]mod memory;
#[path="native_mechanism_abstraction.rs"]mod abstraction;
#[path="native_mechanism_composition.rs"]mod composition;
#[path="native_mechanism_row_laws.rs"]mod row_laws;
#[path="native_mechanism_affine.rs"]mod affine;
#[path="native_mechanism_sparse.rs"]mod sparse;
#[path="native_mechanism_reuse.rs"]mod reuse;
#[path="native_mechanism_derived.rs"]mod derived;
#[path="native_mechanism_regimes.rs"]mod regimes;
#[path="native_mechanism_segments.rs"]mod segments;
#[path="native_mechanism_interactions.rs"]mod interactions;
#[path="native_mechanism_radial.rs"]mod radial;
#[path="native_mechanism_harmonic.rs"]mod harmonic;

#[path="native_mechanism_observations.rs"]mod observations;

const MAX_SOURCE_ALIASES:usize=256;
const MAX_FIELDS:usize=48;
const MAX_CANDIDATES:usize=768;
const NONLINEAR_CANDIDATES:usize=768;
const BEAM:usize=12;
const DEPTH:usize=4;
const MAX_SWITCHES:usize=8;
const SWITCH_SEARCH:usize=96;
const MAX_JOIN_ATTEMPTS:usize=128;
const MAX_ROW_PORTS:usize=16;
const MAX_PAIRED_ROWS:usize=4096;
const MAX_TEMPORAL_STATES:usize=8;
const MAX_JOINT_TERMS:usize=128;
const MAX_DIMENSIONAL_PAIRS:usize=4096;
const MAX_JOINT_RANK:usize=6;
const MAX_COUPLED_ROLLOUTS:usize=24;

// Ports are measurement semantics declared by the same pinned source as
// the enclosing field. Equality of incidental IDs or scalar values is
// insufficient to propose a semantic join across unrelated types.
#[derive(Clone)]
struct RowPort<'a>{path:&'a str,kind:&'a str,semantic:&'a str,unit:&'a Value,tolerance:Option<f64>}
fn row_ports(v:&Value,output:bool)->Result<Vec<RowPort<'_>>>{
    let Some(rows)=v.get("rowPorts")else{return Ok(Vec::new());};
    let rows=rows.as_array().filter(|v|v.len()<=MAX_ROW_PORTS).ok_or("E_LIMIT: induction row ports")?;
    let mut seen=BTreeSet::new();
    rows.iter().map(|r|{
        let path=operative::field(r,"path")?;
        let kind=operative::field(r,"kind")?;
        let semantic=operative::field(r,"semanticType")?;
        let unit=r.get("unit").ok_or("E_TYPE: row port unit")?;
        if (!path.is_empty()&&!path.starts_with('/'))||path.len()>512||
            !seen.insert(path)||semantic.is_empty()||!matches!(kind,"string"|"integer"|"number"|"boolean"){
            return Err("E_TYPE: exact typed relation port".into());
        }
        let tolerance=r.get("tolerance").map(numeric).transpose()?;
        if tolerance.is_some_and(|t|!output||kind!="number"||t<0.0){return Err("E_TYPE: row tolerance requires a finite nonnegative measured output coordinate".into());}
        Ok(RowPort{path,kind,semantic,unit,tolerance})
    }).collect()
}
fn compatible_ports(a:&RowPort<'_>,b:&RowPort<'_>)->bool{
    a.kind==b.kind&&a.semantic==b.semantic&&a.unit==b.unit
}
fn port_value<'a>(row:&'a Value,port:&RowPort<'_>)->Result<&'a Value>{
    let value=row.pointer(port.path).ok_or("E_EVIDENCE: missing measured relation port")?;
    let valid=match port.kind{"string"=>value.is_string(),"integer"=>value.is_i64()||value.is_u64(),
        "number"=>numeric(value).is_ok(),"boolean"=>value.is_boolean(),_=>false};
    if !valid{return Err("E_TYPE: relation port violates measured type".into());}Ok(value)
}

#[derive(Clone)]
struct Field<'a>{path:&'a str,kind:&'a str,semantic:&'a str,unit:&'a Value,tolerance:f64,row_ports:Vec<RowPort<'a>>,temporal:Option<Temporal<'a>>,graph_search:Option<paths::Scope>,row_laws:Option<row_laws::Scope>}
#[derive(Clone)]
struct TemporalPort<'a>{initial:&'a str,state:&'a str,tolerance:f64}
#[derive(Clone)]
struct Temporal<'a>{schedule:&'a str,time:Option<&'a str>,states:Vec<TemporalPort<'a>>}
fn temporal_scope<'a>(r:&'a Value,output:bool,kind:&str,ports:&[RowPort<'a>])->Result<Option<Temporal<'a>>>{
    let Some(v)=r.get("temporal")else{return Ok(None);};
    if !output||kind!="array"{return Err("E_TYPE: temporal law must declare an observed output trajectory".into());}
    let schedule=operative::field(v,"schedule")?;
    let time=v.get("scheduleTime").map(|v|v.as_str().ok_or("E_TYPE: temporal schedule time path")).transpose()?;
    if !schedule.starts_with('/')||time.is_some_and(|p|!p.is_empty()&&!p.starts_with('/')){
        return Err("E_TYPE: exact measured schedule binding".into());
    }
    let declarations=if let Some(states)=v.get("states"){
        if v.get("initial").is_some()||v.get("state").is_some()||v.get("tolerance").is_some(){
            return Err("E_TYPE: conflicting scalar and coupled state declaration".into());
        }
        states.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=MAX_TEMPORAL_STATES)
            .ok_or("E_LIMIT: bounded coupled temporal state ports")?.iter().collect::<Vec<_>>()
    }else{vec![v]};
    let mut states=Vec::<TemporalPort<'a>>::new();
    for row in declarations{
        let initial=operative::field(row,"initial")?;
        let state=operative::field(row,"state")?;
        let tolerance=numeric(&row["tolerance"])?;
        if !initial.starts_with('/')||initial==schedule||(!state.is_empty()&&!state.starts_with('/'))||
            tolerance<0.0||!ports.iter().any(|p|p.path==state&&p.kind=="number")||
            states.iter().any(|p|p.initial==initial||p.state==state||
                state.strip_prefix(p.state).is_some_and(|x|x.starts_with('/'))||
                p.state.strip_prefix(state).is_some_and(|x|x.starts_with('/'))){
            return Err("E_TYPE: unique nonoverlapping measured temporal state and initial input".into());
        }
        states.push(TemporalPort{initial,state,tolerance});
    }
    Ok(Some(Temporal{schedule,time,states}))
}
#[derive(Clone,Copy)]
struct Sample<'a>{input:&'a Value,output:&'a Value,selection:bool,id:&'a str,root:&'a str}

fn fields(v:&Value,output:bool)->Result<Vec<Field<'_>>>{
    let rows=v.as_array().filter(|v|!v.is_empty()&&v.len()<=MAX_FIELDS).ok_or("E_LIMIT: induction field scope")?;
    let mut seen=BTreeSet::new();
    rows.iter().map(|r|{
        let path=operative::field(r,"path")?;
        let kind=operative::field(r,"kind")?;
        let semantic=operative::field(r,"semanticType")?;
        let unit=r.get("unit").ok_or("E_TYPE: explicit induction unit")?;
        let tolerance=if output&&kind=="number"{numeric(&r["tolerance"])?}else{0.0};
        if !path.starts_with('/')||path.len()>512||!seen.insert(path)||semantic.is_empty()||
            !matches!(kind,"number"|"integer"|"string"|"boolean"|"object"|"array"|"null")||tolerance<0.0{
            return Err("E_TYPE: bounded and uniquely typed induction field".into());
        }
        let row_ports=row_ports(r,output)?;
        if kind!="array"&&!row_ports.is_empty(){return Err("E_TYPE: row ports require a native collection".into());}
        let temporal=temporal_scope(r,output,kind,&row_ports)?;
        let graph_search=paths::Scope::from_declaration(r,output,kind)?;
        let row_laws=row_laws::Scope::from_declaration(r,output,kind)?;
        if row_laws.is_some(){
            if temporal.is_some()||!row_ports.iter().any(|p|matches!(p.kind,"string"|"integer"))||
                !row_ports.iter().any(|p|p.kind=="number")||
                row_ports.iter().any(|p|p.kind=="number"&&p.tolerance.is_none())||
                row_ports.iter().enumerate().any(|(i,p)|row_ports.iter().skip(i+1).any(|q|
                    p.path.strip_prefix(q.path).is_some_and(|tail|tail.starts_with('/'))||
                    q.path.strip_prefix(p.path).is_some_and(|tail|tail.starts_with('/')))){
                return Err("E_TYPE: keyed row law search requires disjoint measured keys and explicit numeric port tolerances".into());
            }
        }else if row_ports.iter().any(|p|p.tolerance.is_some()){
            return Err("E_TYPE: row tolerance requires an explicitly measured row law search".into());
        }
        Ok(Field{path,kind,semantic,unit,tolerance,row_ports,temporal,graph_search,row_laws})
    }).collect()
}
fn same_type(a:&Field<'_>,b:&Field<'_>)->bool{a.kind==b.kind&&a.semantic==b.semantic&&a.unit==b.unit}
fn typed<'a>(v:&'a Value,f:&Field<'_>)->Result<&'a Value>{
    let x=v.pointer(f.path).ok_or("E_EVIDENCE: missing measured induction field")?;
    let ok=match f.kind{"number"=>numeric(x).is_ok(),"integer"=>x.is_i64()||x.is_u64(),"string"=>x.is_string(),
        "boolean"=>x.is_boolean(),"object"=>x.is_object(),"array"=>x.is_array(),"null"=>x.is_null(),_=>false};
    if !ok{return Err("E_TYPE: induction sample violates its source type".into());}Ok(x)
}
fn input(path:&str)->Value{json!({"op":"input","path":path})}
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn ar(op:&str,args:Vec<Value>)->Value{json!({"op":"arithmetic","operator":op,"args":args})}

#[derive(Clone)]
struct Candidate{expr:Value,values:Vec<f64>,fit:f64,complexity:usize}
fn error(values:&[f64],target:&[f64],samples:&[Sample<'_>],selection:bool)->f64{
    // Max error preserves individual counterexamples instead of letting an
    // average conceal failure. No normalization using selection observations.
    let mut maximum=0.0f64;
    for ((v,t),s) in values.iter().zip(target).zip(samples){
        if s.selection!=selection{continue;}
        let residual=(v-t).abs();if !residual.is_finite(){return f64::INFINITY;}maximum=maximum.max(residual);
    }maximum
}
fn order(a:&Candidate,b:&Candidate)->std::cmp::Ordering{
    a.fit.total_cmp(&b.fit).then(a.complexity.cmp(&b.complexity))
}
fn offer(beam:&mut Vec<Candidate>,expr:Value,values:Vec<f64>,complexity:usize,target:&[f64],samples:&[Sample<'_>]){
    // Do not filter the training frontier on unseen selection predictions.
    if values.iter().zip(samples).any(|(v,s)|!s.selection&&!v.is_finite()){return;}
    let fit=error(&values,target,samples,false);
    if !fit.is_finite()||beam.iter().any(|c|c.expr==expr){return;}
    let c=Candidate{expr,values,fit,complexity};
    let pos=beam.partition_point(|other|order(other,&c).is_le());
    if pos<BEAM{beam.insert(pos,c);if beam.len()>BEAM{beam.pop();}}
}
fn regression(x:&[f64],y:&[f64],s:&[Sample<'_>])->Option<(f64,f64)>{
    // Centered scalar least squares; only the fit partition is consumed.
    let mut n=0.0;let mut mx=0.0;let mut my=0.0;
    for ((x,y),s) in x.iter().zip(y).zip(s){if !s.selection{n+=1.0;mx+=(*x-mx)/n;my+=(*y-my)/n;}}
    let(mut xx,mut xy)=(0.0,0.0);
    for ((x,y),s) in x.iter().zip(y).zip(s){if !s.selection{xx+=(*x-mx)*(*x-mx);xy+=(*x-mx)*(*y-my);}}
    if !xx.is_finite()||xx<=0.0{return None;}
    let a=xy/xx;let b=my-a*mx;if a.is_finite()&&b.is_finite(){Some((a,b))}else{None}
}
// Use the actual shared Unit contract, including exact rational scale
// and offset. A legacy opaque unit may participate only by exact equality;
// never invent a dimension from its spelling. Affine units cannot be
// multiplied or divided. Pair terms are generated without output labels.
#[derive(Clone)]
struct MeasuredNumeric{expr:Value,values:Vec<f64>,unit:Value}
struct MeasuredStructural{expr:Value,values:Vec<Value>,declaration:Value}
fn linear_unit(v:&Value)->Result<Option<contracts::Unit>>{
    if v==&json!("1"){
        return Ok(Some(contracts::Unit{dimensions:BTreeMap::new(),
            scale:contracts::Rational::new(1,1)?,offset:contracts::Rational::new(0,1)?}));
    }
    if !v.is_object(){return Ok(None);}
    let u:contracts::Unit=serde_json::from_value(v.clone())?;
    u.scale.validate()?;u.offset.validate()?;
    if u.scale.numerator<=0||u.dimensions.len()>32||u.dimensions.iter().any(|(k,p)|k.is_empty()||*p==0){
        return Err("E_TYPE: exact canonical measured unit".into());
    }
    Ok((u.offset.numerator==0).then_some(u))
}
fn scale_value(r:&contracts::Rational)->f64{r.numerator as f64/r.denominator as f64}
fn dimensional_conversion(a:&Value,b:Option<(&Value,bool)>,target:&Value)->Result<Option<f64>>{
    if b.is_none()&&a==target{return Ok(Some(1.0));}
    let(Some(a),Some(target))=(linear_unit(a)?,linear_unit(target)?)else{return Ok(None);};
    let mut dimensions=a.dimensions.clone();let mut scale=scale_value(&a.scale);
    if let Some((unit,divide))=b{
        let Some(unit)=linear_unit(unit)?else{return Ok(None);};
        for (axis,exponent) in &unit.dimensions{
            let current=dimensions.get(axis).copied().unwrap_or(0);
            let result=if divide{current.checked_sub(*exponent)}else{current.checked_add(*exponent)}.ok_or("E_LIMIT: derived unit exponent")?;
            if result==0{dimensions.remove(axis);}else{dimensions.insert(axis.clone(),result);}
        }
        let factor=scale_value(&unit.scale);scale=if divide{scale/factor}else{scale*factor};
    }
    if dimensions!=target.dimensions{return Ok(None);}
    let result=scale/scale_value(&target.scale);
    Ok((result.is_finite()&&result>0.0).then_some(result))
}
fn scaled_expression(expr:Value,scale:f64)->Value{
    if scale==1.0{expr}else{ar("mul",vec![constant(json!(scale)),expr])}
}
fn measured_terms(features:&[MeasuredNumeric],unit:&Value,samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<(Vec<(Value,Vec<f64>)>,Vec<(Value,Vec<f64>)>,usize)>{
    let mut terms=Vec::new();let mut factors=Vec::new();let mut tried=0usize;
    let cap=budget.limits.memory_bytes/8;let mut extent=0u64;
    let mut admit=|expr:Value,values:Vec<f64>,dest:&mut Vec<(Value,Vec<f64>)>,budget:&mut Budget<'_>|->Result<()>{
        if dest.len()>=MAX_JOINT_TERMS||dest.iter().any(|(v,_)|v==&expr)||
            values.iter().zip(samples).any(|(x,s)|!s.selection&&!x.is_finite()){return Ok(());}
        let bytes=value_bytes(&expr,cap,0)?.checked_add((values.len()as u64).checked_mul(8).ok_or("E_LIMIT: measured vector")?).ok_or("E_LIMIT: measured basis extent")?;
        extent=extent.checked_add(bytes).filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: dimensional basis workspace")?;
        budget.charge(values.len()as u64+1,0)?;dest.push((expr,values));Ok(())
    };
    for feature in features{
        for (target,dest) in [(unit,&mut terms),(&json!("1"),&mut factors)]{
            budget.branch()?;
            if let Some(scale)=dimensional_conversion(&feature.unit,None,target)?{
                admit(scaled_expression(feature.expr.clone(),scale),feature.values.iter().map(|x|x*scale).collect(),dest,budget)?;
            }
        }
    }
    // A compatible dimensional product or quotient becomes an ordinary
    // target-unit term. Source-variable identity remains in the emitted AST.
    // The pair enumeration is finite, cancellable and independent of selection.
    'pairs:for (i,left) in features.iter().enumerate(){
        for (j,right) in features.iter().enumerate(){
            for divide in [false,true]{
                if (!divide&&j<i)||(divide&&i==j){continue;}
                if tried>=MAX_DIMENSIONAL_PAIRS{break 'pairs;}
                tried+=1;budget.branch()?;
                for (target,dest) in [(unit,&mut terms),(&json!("1"),&mut factors)]{
                    let Some(scale)=dimensional_conversion(&left.unit,Some((&right.unit,divide)),target)?else{continue;};
                    let expr=scaled_expression(ar(if divide{"div"}else{"mul"},vec![left.expr.clone(),right.expr.clone()]),scale);
                    let values=left.values.iter().zip(&right.values).map(|(x,y)|if divide{scale*x/y}else{scale*x*y}).collect();
                    admit(expr,values,dest,budget)?;
                }
            }
        }
    }
    Ok((terms,factors,tried))
}
// Rank-revealing, fit-only orthogonal matching pursuit. All admitted bases
// already have the measured target unit. Each added term is selected by
// its independent residual direction, not by a fixed variable priority.
// Retain the successive fitted native expressions as distinct alternatives.
fn greedy_joint_affine(target:&[f64],samples:&[Sample<'_>],base:&[(Value,Vec<f64>)],budget:&mut Budget<'_>)->Result<Vec<Candidate>>{
    let fit=samples.iter().enumerate().filter(|(_,s)|!s.selection).map(|(i,_)|i).collect::<Vec<_>>();
    if fit.len()<3||base.len()<2{return Ok(Vec::new());}
    let mean=|values:&[f64]|fit.iter().enumerate().fold(0.0,|m,(n,i)|m+(values[*i]-m)/(n+1)as f64);
    let center=mean(target);if !center.is_finite(){return Ok(Vec::new());}
    let y=fit.iter().map(|i|target[*i]-center).collect::<Vec<_>>();
    let mut residual=y.clone();let mut chosen=Vec::<usize>::new();let mut q=Vec::<Vec<f64>>::new();
    let mut r=Vec::<Vec<f64>>::new();let mut projections=Vec::<f64>::new();let mut means=Vec::<f64>::new();
    let dot=|a:&[f64],b:&[f64]|a.iter().zip(b).map(|(x,y)|x*y).sum::<f64>();
    let norm=|a:&[f64]|libm::sqrt(dot(a,a));
    let mut result=Vec::new();
    for _ in 0..MAX_JOINT_RANK.min(fit.len()-2){
        budget.check()?;
        let mut best:Option<(usize,f64,Vec<f64>,Vec<f64>,f64,f64)>=None;
        for (index,(_,values)) in base.iter().enumerate(){
            if chosen.contains(&index)||values.len()!=target.len(){continue;}
            budget.branch()?;budget.charge((fit.len()as u64).saturating_mul(8+4*q.len()as u64),0)?;
            let m=mean(values);if !m.is_finite(){continue;}
            let mut column=fit.iter().map(|i|values[*i]-m).collect::<Vec<_>>();
            let original=norm(&column);if !original.is_finite()||original<=0.0{continue;}
            let mut coefficients=vec![0.0;q.len()];
            // Reorthogonalize to avoid accepting nearly dependent columns.
            for _ in 0..2{
                for (i,direction) in q.iter().enumerate(){
                    let projection=dot(direction,&column);
                    coefficients[i]+=projection;
                    for (x,u) in column.iter_mut().zip(direction){*x-=projection*u;}
                }
            }
            let length=norm(&column);
            if !length.is_finite()||length<=original*1e-10{continue;}
            for x in &mut column{*x/=length;}
            let score=dot(&column,&residual).abs();
            if !score.is_finite()||score<=0.0{continue;}
            if best.as_ref().is_none_or(|old|score>old.1){
                best=Some((index,score,column,coefficients,length,m));
            }
        }
        let Some((index,_,direction,coefficients,length,m))=best else{break;};
        let projected=dot(&direction,&y);
        if !projected.is_finite(){break;}
        for (x,u) in residual.iter_mut().zip(&direction){*x-=projected*u;}
        for (i,row) in r.iter_mut().enumerate(){row.push(coefficients[i]);}
        let mut row=vec![0.0;chosen.len()];row.push(length);r.push(row);
        chosen.push(index);q.push(direction);projections.push(projected);means.push(m);
        if chosen.len()<2{continue;}
        let n=chosen.len();let mut coefficients=vec![0.0;n];
        for i in (0..n).rev(){
            let remainder=(i+1..n).map(|j|r[i][j]*coefficients[j]).sum::<f64>();
            coefficients[i]=(projections[i]-remainder)/r[i][i];
        }
        let intercept=center-dot(&means,&coefficients);
        if !intercept.is_finite()||coefficients.iter().any(|v|!v.is_finite()){continue;}
        let mut args=vec![constant(json!(intercept))];
        let mut predictions=vec![intercept;target.len()];
        for (index,coefficient) in chosen.iter().zip(&coefficients){
            args.push(scaled_expression(base[*index].0.clone(),*coefficient));
            for (prediction,value) in predictions.iter_mut().zip(&base[*index].1){*prediction+=coefficient*value;}
        }
        let fit_error=error(&predictions,target,samples,false);
        if fit_error.is_finite(){result.push(Candidate{expr:ar("add",args),values:predictions,fit:fit_error,complexity:3*n+1});}
    }
    Ok(result)
}
fn joint_affine(target:&[f64],samples:&[Sample<'_>],base:&[(Value,Vec<f64>)],budget:&mut Budget<'_>)->Result<Vec<Candidate>>{
    // Greedy orthogonal fitting remains the incumbent. Separately retain
    // complementary measured supports that it may never visit.
    let mut result=greedy_joint_affine(target,samples,base,budget)?;
    for alternative in sparse::complementary_pairs(target,samples,base,budget)?{
        if !result.iter().any(|c|c.expr==alternative.expr){result.push(alternative);}
    }
    Ok(result)
}
// The same fit-only expression search is reused for isolated observations
// and recurrent transition proposals. The caller must exercise a temporal
// proposal on complete free-running trajectories before it can survive.
fn numeric_frontier(target:&[f64],samples:&[Sample<'_>],base:&[(Value,Vec<f64>)],dimensionless:&[(Value,Vec<f64>)],attempt_limit:usize,budget:&mut Budget<'_>)->Result<(Vec<Candidate>,usize)>{
    let mut beam=Vec::new();let mut attempted=0usize;
    // The constant baseline competes with the discovered mechanisms. If the
    // fit observations do not vary, do not claim an identified variable law.
    let first=target.iter().zip(samples).find(|(_,s)|!s.selection).ok_or("E_EVIDENCE: numeric fitting partition")?.0;
    let first=*first;offer(&mut beam,constant(json!(first)),vec![first;samples.len()],1,target,samples);
    for (expr,values) in base{
        budget.charge(samples.len()as u64,0)?;
        offer(&mut beam,expr.clone(),values.clone(),1,target,samples);
    }
    for _ in 0..DEPTH{
        budget.check()?;let previous=beam.clone();let before=attempted;
        for c in &previous{
            if attempted>=attempt_limit{break;}
            attempted+=1;budget.branch()?;budget.charge(samples.len()as u64*4,0)?;
            if let Some((a,b))=regression(&c.values,target,samples){
                let expr=ar("add",vec![ar("mul",vec![constant(json!(a)),c.expr.clone()]),constant(json!(b))]);
                let values=c.values.iter().map(|x|a*x+b).collect();
                offer(&mut beam,expr,values,c.complexity+4,target,samples);
            }
            for (right,values) in base{
                for op in ["add","sub","min","max"]{
                    if attempted>=attempt_limit{break;}
                    attempted+=1;budget.branch()?;budget.charge(samples.len()as u64,0)?;
                    let predicted=c.values.iter().zip(values).map(|(a,b)|match op{"add"=>a+b,"sub"=>a-b,"min"=>a.min(*b),_=>a.max(*b)}).collect();
                    offer(&mut beam,ar(op,vec![c.expr.clone(),right.clone()]),predicted,c.complexity+2,target,samples);
                }
            }
            for (right,values) in dimensionless{
                for op in ["mul","div"]{
                    if attempted>=attempt_limit{break;}
                    attempted+=1;budget.branch()?;budget.charge(samples.len()as u64,0)?;
                    let predicted=c.values.iter().zip(values).map(|(a,b)|if op=="mul"{a*b}else{a/b}).collect();
                    offer(&mut beam,ar(op,vec![c.expr.clone(),right.clone()]),predicted,c.complexity+2,target,samples);
                }
            }
        }
        if before==attempted||attempted>=attempt_limit{break;}
    }
    Ok((beam,attempted))
}
// Dimensionless nonlinear factors are ordinary typed terms, not an
// external model. A factor with invalid fit-domain values is not admitted.
// Selection-domain failures stay in the prediction vector for falsification.
fn expand_dimensionless(base:&mut Vec<(Value,Vec<f64>)>,samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<()>{
    let original=base.len();
    // Bound the expression/measurement workspace independently of the size
    // of the provider's source collections.
    for index in 0..original.min(16){
        let (expr,values)=base[index].clone();
        for op in ["abs","sqrt","sin","cos","exp","log"]{
            budget.branch()?;budget.charge(samples.len()as u64*4,0)?;
            let predicted=values.iter().map(|x|match op{
                "abs"=>x.abs(),"sqrt"=>libm::sqrt(*x),"sin"=>libm::sin(*x),
                "cos"=>libm::cos(*x),"exp"=>libm::exp(*x),_=>libm::log(*x),
            }).collect::<Vec<_>>();
            if predicted.iter().zip(samples).all(|(v,s)|s.selection||v.is_finite()){
                base.push((ar(op,vec![expr.clone()]),predicted));
            }
        }
        let square=values.iter().map(|x|x*x).collect::<Vec<_>>();
        budget.charge(samples.len()as u64,0)?;
        if square.iter().zip(samples).all(|(v,s)|s.selection||v.is_finite()){
            base.push((ar("mul",vec![expr.clone(),expr]),square));
        }
    }
    Ok(())
}
fn references_variable(expr:&Value,name:&str)->bool{
    if expr["op"]=="const"{return false;}
    if expr["op"]=="var"&&expr["name"]==name{return true;}
    match expr{
        Value::Object(o)=>o.values().any(|v|references_variable(v,name)),
        Value::Array(a)=>a.iter().any(|v|references_variable(v,name)),_=>false,
    }
}
// Infer switches from measured, discrete control values. Both arms are
// fitted separately on fit works and tested on selection works in the
// ordinary numeric-law gate. No label from selection creates a condition.
fn switch_laws(ins:&[Field<'_>],samples:&[Sample<'_>],target:&[f64],base:&[(Value,Vec<f64>)],dimensionless:&[(Value,Vec<f64>)],budget:&mut Budget<'_>)->Result<(Vec<Candidate>,usize)>{
    let mut result=Vec::new();let mut tried=0usize;let mut searched=0usize;
    for field in ins.iter().filter(|f|matches!(f.kind,"boolean"|"integer"|"string")){
        let mut values=Vec::<Value>::new();
        for s in samples.iter().filter(|s|!s.selection){
            budget.charge(1,0)?;
            let v=typed(s.input,field)?;
            if !values.contains(v){values.push(v.clone());}
            if values.len()>MAX_SWITCHES{break;}
        }
        if values.len()<2||values.len()>MAX_SWITCHES{continue;}
        for value in values{
            if tried>=MAX_SWITCHES{return Ok((result,searched));}
            tried+=1;budget.branch()?;
            let membership=samples.iter().map(|s|Ok(typed(s.input,field)?==&value)).collect::<Result<Vec<bool>>>()?;
            let fit_counts=[false,true].map(|arm|samples.iter().zip(&membership).filter(|(s,m)|!s.selection&&**m==arm).count());
            let selection_counts=[false,true].map(|arm|samples.iter().zip(&membership).filter(|(s,m)|s.selection&&**m==arm).count());
            if fit_counts.iter().any(|n|*n<2)||selection_counts.contains(&0){continue;}
            let mut arms=Vec::new();
            for arm in [true,false]{
                let indices=membership.iter().enumerate().filter(|(_,m)|**m==arm).map(|(i,_)|i).collect::<Vec<_>>();
                let subset=indices.iter().map(|i|samples[*i]).collect::<Vec<_>>();
                let observed=indices.iter().map(|i|target[*i]).collect::<Vec<_>>();
                let project=|terms:&[(Value,Vec<f64>)]|terms.iter().map(|(expr,values)|(expr.clone(),indices.iter().map(|i|values[*i]).collect::<Vec<_>>())).collect::<Vec<_>>();
                let local_base=project(base);let local_factors=project(dimensionless);
                let (frontier,attempts)=numeric_frontier(&observed,&subset,&local_base,&local_factors,SWITCH_SEARCH,budget)?;
                searched+=attempts;
                // The first arm is chosen strictly by fit ranking; selection
                // values are predictions only and never select an arm.
                let Some(best)=frontier.into_iter().next()else{break;};
                arms.push((best,indices));
            }
            if arms.len()!=2{continue;}
            let mut predicted=vec![f64::NAN;samples.len()];
            for (candidate,indices) in &arms{for (i,v) in indices.iter().zip(&candidate.values){predicted[*i]=*v;}}
            let expr=json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[input(field.path),constant(value)]},
                "then":arms[0].0.expr,"else":arms[1].0.expr});
            let fit=error(&predicted,target,samples,false);
            if fit.is_finite(){result.push(Candidate{expr,values:predicted,fit,complexity:arms[0].0.complexity+arms[1].0.complexity+4});}
        }
    }
    Ok((result,searched))
}
fn numeric_law_with_basis(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],reused:&[MeasuredNumeric],structural:&[MeasuredStructural],contract:Option<&Contract>,budget:&mut Budget<'_>)->Result<(Value,Value,bool)>{
    if let Some(actual)=affine::hypothesis(out,ins,samples,budget)?{return Ok(actual);}
    let target=samples.iter().map(|s|numeric(typed(s.output,out)?)).collect::<Result<Vec<_>>>()?;
    let varying=target.iter().zip(samples).filter(|(_,s)|!s.selection).map(|(v,_)|*v).collect::<Vec<_>>();
    let variable=varying.iter().any(|v|*v!=varying[0]);
    let mut base=Vec::new();let mut dimensionless=Vec::new();
    for field in ins{
        if field.kind!="number"{continue;}
        budget.charge(samples.len()as u64,0)?;
        let values=samples.iter().map(|s|numeric(typed(s.input,field)?)).collect::<Result<Vec<_>>>()?;
        if same_type(field,out){base.push((input(field.path),values.clone()));}
        if field.unit==&json!("1"){dimensionless.push((input(field.path),values));}
    }
    // Preserve the established linear/compositional frontier before
    // introducing nonlinear bases. Expanded factors must not consume
    // every attempt of an older applicable native hypothesis.
    let (mut beam,attempted)=numeric_frontier(&target,samples,&base,&dimensionless,MAX_CANDIDATES,budget)?;
    let mut measured=ins.iter().filter(|f|f.kind=="number").map(|field|{
        let values=samples.iter().map(|s|numeric(typed(s.input,field)?)).collect::<Result<Vec<_>>>()?;
        Ok(MeasuredNumeric{expr:input(field.path),values,unit:field.unit.clone()})
    }).collect::<Result<Vec<_>>>()?;
    // A prior discovered term becomes a typed input to the same numerical
    // composition search. New discoveries can therefore depend on whole
    // previous mechanisms rather than restarting from scalar primitives.
    measured.extend(reused.iter().cloned());
    // Collection statistics are measured features, not a domain-specific
    // output guess. Search over them jointly with direct native ports.
    let (aggregate_terms,mut aggregate_report)=composition::aggregates(ins,samples,budget)?;
    measured.extend(aggregate_terms);
    let (typed_terms,typed_factors,dimensional_attempted)=measured_terms(&measured,out.unit,samples,budget)?;
    let (higher_terms,higher_factors,higher_report)=composition::higher(&measured,out.unit,samples,budget)?;
    for (expr,values) in typed_terms{if !base.iter().any(|(term,_)|term==&expr){base.push((expr,values));}}
    for (expr,values) in typed_factors{if !dimensionless.iter().any(|(term,_)|term==&expr){dimensionless.push((expr,values));}}
    let joint=joint_affine(&target,samples,&base,budget)?;let joint_count=joint.len();
    for c in joint{if !beam.iter().any(|v|v.expr==c.expr){beam.push(c);}}
    expand_dimensionless(&mut dimensionless,samples,budget)?;
    if dimensional_conversion(out.unit,None,&json!("1"))?==Some(1.0){
        for (expr,values) in &dimensionless{if !base.iter().any(|(term,_)|term==expr){base.push((expr.clone(),values.clone()));}}
    }
    let (nonlinear,nonlinear_attempted)=numeric_frontier(&target,samples,&base,&dimensionless,NONLINEAR_CANDIDATES,budget)?;
    for c in nonlinear{if !beam.iter().any(|v|v.expr==c.expr){beam.push(c);}}
    // Preserve a separate high-order frontier. It cannot consume the
    // established scalar, dimensional or nonlinear search allocations.
    let mut expanded=base.clone();let mut expanded_factors=dimensionless.clone();
    for (expr,values) in higher_terms{if !expanded.iter().any(|(term,_)|term==&expr){expanded.push((expr,values));}}
    for (expr,values) in higher_factors{if !expanded_factors.iter().any(|(term,_)|term==&expr){expanded_factors.push((expr,values));}}
    // Rank actual high-order basis terms directly, including those whose
    // intermediate unit is not the target. Fit labels rank but never
    // generate the terms. Selection labels are still withheld.
    let (higher_candidates,higher_attempted)=numeric_frontier(&target,samples,&expanded,&expanded_factors,NONLINEAR_CANDIDATES,budget)?;
    let higher_joint=joint_affine(&target,samples,&expanded,budget)?;
    for c in higher_candidates.into_iter().chain(higher_joint){if !beam.iter().any(|v|v.expr==c.expr){beam.push(c);}}
    let (switches,switch_attempted)=switch_laws(ins,samples,&target,&base,&dimensionless,budget)?;
    // The branch frontier is constructed using fit data only; preserve it
    // separately rather than letting an already-good scalar beam erase it.
    beam.extend(switches);
    let regime_report=if beam.iter().all(|c|c.fit>out.tolerance){
        regimes::extend(&mut beam,&measured,&target,samples,out.tolerance,budget)?
    }else{Value::Null};
    let segmented=if beam.iter().all(|c|c.fit>out.tolerance){
        segments::extend(&mut beam,&measured,&expanded,&target,samples,out.tolerance,budget)?
    }else{Value::Null};
    let interactions=if beam.iter().all(|c|c.fit>out.tolerance){
        interactions::extend(&mut beam,&expanded,&expanded_factors,&target,samples,out.tolerance,budget)?
    }else{Value::Null};
    let radial=if beam.iter().all(|c|c.fit>out.tolerance){
        radial::extend(&mut beam,&measured,out.unit,&target,samples,out.tolerance,budget)?
    }else{Value::Null};
    let harmonic=if beam.iter().all(|c|c.fit>out.tolerance){
        harmonic::extend(&mut beam,&measured,out.unit,&target,samples,out.tolerance,budget)?
    }else{Value::Null};
    let mut paths=if beam.iter().all(|c|c.fit>out.tolerance){
        numeric_paths::extend(&mut beam,ins,out.unit,&target,samples,out.tolerance,budget)?
    }else{Value::Null};
    if paths.is_object()&&beam.iter().all(|c|c.fit>out.tolerance){
        let temporal=memory::extend(&mut beam,ins,out.unit,&target,samples,out.tolerance,budget)?;
        if !temporal.is_null(){paths["memorySearch"]=temporal;}
    }
    if !structural.is_empty()&&beam.iter().all(|c|c.fit>out.tolerance){
        let transferred=derived::extend(&mut beam,structural,&measured,out,&target,samples,budget)?;
        if !transferred.is_null(){aggregate_report["derivedObservations"]=transferred;}
    }
    // Freeze the fit-only ranked frontier before reading selection labels.
    // Selection may falsify or distinguish hypotheses, never refit them.
    let mut candidates=Vec::new();
    for c in beam{
        budget.charge(samples.len()as u64,0)?;
        let selection=error(&c.values,&target,samples,true);
        candidates.push((c,selection));
    }
    candidates.sort_by(|(a,ae),(b,be)|ae.total_cmp(be).then(order(a,b)));
    let (best,selection)=candidates.iter().find(|(c,e)|c.fit<=out.tolerance&&*e<=out.tolerance)
        .ok_or("E_UNIDENTIFIED: continuous fragment has no supported law within the observed tolerance")?;
    if best.fit>out.tolerance||*selection>out.tolerance{
        return Err("E_UNIDENTIFIED: continuous fragment has no supported law within the observed tolerance".into());
    }
    let alternatives=candidates.iter().filter(|(c,e)|c.fit<=out.tolerance&&*e<=out.tolerance)
        .map(|(c,e)|json!({"body":c.expr,"fitMaximumError":c.fit,"selectionMaximumError":e})).collect::<Vec<_>>();
    let experiment=if let Some(contract)=contract{
        interactions::experiment(out,ins,samples,contract,&alternatives,budget)?
    }else{Value::Null};
    let rejected=observations::rejected(&candidates,&target,samples,out.tolerance,budget)?;
    let residuals=samples.iter().zip(best.values.iter().zip(&target)).map(|(s,(v,t))|
        json!({"observation":s.id,"root":s.root,"partition":if s.selection{"selection"}else{"fit"},"residual":v-t})).collect::<Vec<_>>();
    Ok((best.expr.clone(),json!({"path":out.path,"kind":"continuous","attempted":attempted,"dimensionalPairAttempts":dimensional_attempted,"jointAffineAlternatives":joint_count,"nonlinearSearchAttempts":nonlinear_attempted,"switchSearchAttempts":switch_attempted,"higherOrderSearchAttempts":higher_attempted,
        "residualRegimes":regime_report,"segmentedResponse":segmented,"interactionSearch":interactions,"radialSearch":radial,"harmonicSearch":harmonic,"orderedPathSearch":paths,"discriminatingInput":experiment,"aggregateBasis":aggregate_report,"higherOrderBasis":higher_report,"fitMaximumError":best.fit,
        "selectionMaximumError":selection,"tolerance":out.tolerance,"alternatives":alternatives,"rejected":rejected,"residuals":residuals,
        "uncertainty":if !variable{"unidentified-variable-response"}else{"bounded-observational-law-not-causal-proof"}}),variable))
}

// Induce variable-size typed relational fragments from fitting works only.
// A graph represented by native vertex/edge rows can learn selection and
// endpoint/attribute transformation without freezing observed graph sizes.
// The exact held-out selection works falsify the resulting ordinary AST.
fn variable_path(name:&str,path:&str)->Value{
    if path.is_empty(){json!({"op":"var","name":name})}
    else{json!({"op":"get","value":{"op":"var","name":name},"path":path})}
}
fn row_value(path:&str)->Value{variable_path("measuredRow",path)}
fn row_paths(value:&Value,prefix:&str,paths:&mut Vec<String>,budget:&mut Budget<'_>,depth:u32)->Result<()>{
    budget.charge(1,0)?;
    if paths.len()>=64||depth>budget.limits.depth.min(8){return Ok(());}
    paths.push(prefix.into());
    if let Some(fields)=value.as_object(){for(k,v)in fields{
        row_paths(v,&format!("{prefix}/{}",escape(k)),paths,budget,depth+1)?;
    }}Ok(())
}
// Least-general native output construction from aligned measured rows.
// The second row is optional; the same abstraction engine serves unary
// transformations and multi-source relational constructions without
// copying source rows or turning graph identifiers into fitted constants.
type AlignedRow<'a>=(&'a Value,Option<&'a Value>,&'a Value);
fn row_abstraction(pairs:&[AlignedRow<'_>],budget:&mut Budget<'_>,depth:u32)->Result<Option<Value>>{
    budget.branch()?;
    if pairs.is_empty()||depth>budget.limits.depth.min(8){return Ok(None);}
    let(first_left,first_right,first_output)=pairs[0];
    for (column,first,name) in [(0,Some(first_left),"measuredRow"),(1,first_right,"joinedRow")]{
        let Some(first)=first else{continue;};
        let mut paths=Vec::new();row_paths(first,"",&mut paths,budget,0)?;
        for path in paths{
            budget.charge(pairs.len()as u64,0)?;
            if pairs.iter().all(|(left,right,output)|{
                let row=if column==0{Some(*left)}else{*right};
                row.and_then(|row|row.pointer(&path))==Some(*output)
            }){return Ok(Some(variable_path(name,&path)));}
        }
    }
    budget.charge(pairs.len()as u64,0)?;
    if pairs.iter().all(|(_,_,output)|*output==first_output){return Ok(Some(constant(first_output.clone())));}
    if let Some(fields)=first_output.as_object(){
        let mut result=Map::new();
        if pairs.iter().any(|(_,_,v)|v.as_object().is_none_or(|o|o.len()!=fields.len()||o.keys().ne(fields.keys()))){return Ok(None);}
        for key in fields.keys(){
            let children=pairs.iter().map(|(left,right,output)|(*left,*right,&output[key])).collect::<Vec<_>>();
            let Some(expr)=row_abstraction(&children,budget,depth+1)?else{return Ok(None);};
            result.insert(key.clone(),expr);
        }return Ok(Some(json!({"op":"record","fields":result})));
    }
    if let Some(items)=first_output.as_array(){
        if pairs.iter().any(|(_,_,v)|v.as_array().is_none_or(|a|a.len()!=items.len())){return Ok(None);}
        let mut result=Vec::new();for index in 0..items.len(){
            let children=pairs.iter().map(|(left,right,output)|(*left,*right,&output[index])).collect::<Vec<_>>();
            let Some(expr)=row_abstraction(&children,budget,depth+1)?else{return Ok(None);};result.push(expr);
        }return Ok(Some(json!({"op":"array","items":result})));
    }
    Ok(None)
}
fn relational_laws(field:&Field<'_>,out:&Field<'_>,samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<Vec<Value>>{
    if field.kind!="array"||out.kind!="array"||!same_type(field,out){return Ok(Vec::new());}
    let mut observations=Vec::new();let mut exemplars=Vec::new();
    for sample in samples.iter().filter(|s|!s.selection){
        let inputs=typed(sample.input,field)?.as_array().ok_or("E_TYPE: relational input")?;
        let outputs=typed(sample.output,out)?.as_array().ok_or("E_TYPE: relational output")?;
        if inputs.len()>256||outputs.len()>512{return Ok(Vec::new());}
        budget.charge((inputs.len()+outputs.len())as u64+1,0)?;
        exemplars.extend(inputs.iter().take(64usize.saturating_sub(exemplars.len())));
        observations.push((inputs,outputs));
    }
    if exemplars.is_empty(){return Ok(Vec::new());}
    let mut conditions=vec![(None,Value::Null,false)];
    let mut paths=Vec::new();row_paths(exemplars[0],"",&mut paths,budget,0)?;
    for path in paths{
        if path.is_empty()||conditions.len()>=128{continue;}
        let mut distinct=Vec::new();
        for row in &exemplars{
            budget.charge(1,0)?;
            let Some(v)=row.pointer(&path).filter(|v|v.is_boolean()||v.is_string()||v.is_null()||v.is_number())else{continue;};
            if !distinct.contains(v)&&distinct.len()<8{distinct.push(v.clone());}
        }
        // Only propose predicates whose measured path exists throughout fit.
        if observations.iter().any(|(rows,_)|rows.iter().any(|row|row.pointer(&path).is_none())){continue;}
        for value in distinct{
            for negate in [false,true]{
                if conditions.len()>=128{break;}
                conditions.push((Some(path.clone()),value.clone(),negate));
            }
        }
    }
    let mut candidates=Vec::new();
    for (path,value,negate) in conditions{
        budget.branch()?;
        let mut paired=Vec::new();let mut admissible=true;
        for (inputs,outputs) in &observations{
            budget.charge(inputs.len()as u64+1,0)?;
            let selected=inputs.iter().filter(|row|path.as_ref().is_none_or(|p|(row.pointer(p)==Some(&value))!=negate)).collect::<Vec<_>>();
            if selected.len()!=outputs.len(){admissible=false;break;}
            paired.extend(selected.into_iter().zip(outputs.iter()).map(|(left,output)|(left,None,output)));
            if paired.len()>4096{admissible=false;break;}
        }
        if !admissible||paired.is_empty(){continue;}
        let Some(body)=row_abstraction(&paired,budget,0)?else{continue;};
        let collection=if let Some(path)=path{json!({"op":"filter","value":input(field.path),"itemName":"measuredRow",
            "body":{"op":"compare","operator":if negate{"ne"}else{"eq"},"args":[row_value(&path),constant(value)]}})}
            else{input(field.path)};
        let expr=json!({"op":"map","value":collection,"itemName":"measuredRow","body":body});
        if !candidates.contains(&expr){candidates.push(expr);}
        if candidates.len()>=32{break;}
    }
    Ok(candidates)
}

// Discover typed variable-cardinality edge construction, including joins
// between different relation collections and self joins. Port identities
// and units constrain which comparisons are meaningful. Only fitting
// works choose the key pairing and generalized output construction.
// The candidate is an ordinary portable fold/filter/map composition;
// it executes on new native collections, not a stored list of edges.
fn joined_laws(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<(Vec<Value>,usize,bool)>{
    if out.kind!="array"{return Ok((Vec::new(),0,false));}
    let mut terms=Vec::new();let mut attempted=0;
    for left in ins.iter().filter(|f|f.kind=="array"){
        for right in ins.iter().filter(|f|f.kind=="array"){
            for a in &left.row_ports{for b in &right.row_ports{
                budget.check()?;
                if !compatible_ports(a,b){continue;}
                if attempted>=MAX_JOIN_ATTEMPTS||terms.len()>=32{return Ok((terms,attempted,true));}
                attempted+=1;budget.branch()?;
                let mut aligned:Vec<AlignedRow<'_>>=Vec::new();let mut admissible=true;
                for sample in samples.iter().filter(|s|!s.selection){
                    let ls=typed(sample.input,left)?.as_array().ok_or("E_TYPE: left relation collection")?;
                    let rs=typed(sample.input,right)?.as_array().ok_or("E_TYPE: right relation collection")?;
                    let target=typed(sample.output,out)?.as_array().ok_or("E_TYPE: induced edge collection")?;
                    if ls.len()>256||rs.len()>256||target.len()>512||aligned.len()+target.len()>MAX_PAIRED_ROWS{admissible=false;break;}
                    budget.charge((ls.len()as u64).checked_mul(rs.len()as u64).and_then(|n|n.checked_add((ls.len()+rs.len())as u64+1)).ok_or("E_LIMIT: relation pairing work")?,0)?;
                    let right_keys=rs.iter().map(|row|port_value(row,b)).collect::<Result<Vec<_>>>()?;
                    let mut index=0;
                    'left_rows:for l in ls{
                        let key=port_value(l,a)?;
                        for (r,other) in rs.iter().zip(&right_keys){
                            if key!=*other{continue;}
                            let Some(y)=target.get(index)else{admissible=false;break 'left_rows;};
                            aligned.push((l,Some(r),y));index+=1;
                        }
                    }
                    if !admissible||index!=target.len(){admissible=false;break;}
                }
                if !admissible||aligned.is_empty(){continue;}
                let Some(body)=row_abstraction(&aligned,budget,0)?else{continue;};
                let filter=json!({"op":"filter","value":input(right.path),"itemName":"joinedRow",
                    "body":{"op":"compare","operator":"eq","args":[variable_path("measuredRow",a.path),variable_path("joinedRow",b.path)]}});
                let mapped=json!({"op":"map","value":filter,"itemName":"joinedRow","body":body});
                let term=json!({"op":"fold","value":input(left.path),"itemName":"measuredRow","accumulatorName":"joinedResult",
                    "initial":constant(json!([])),"body":{"op":"concat","args":[variable_path("joinedResult",""),mapped]}});
                if !terms.contains(&term){terms.push(term);}
            }}
        }
    }
    Ok((terms,attempted,false))
}

// Typed graph rewriting extends simple joins: remove or retain matched
// relations, replace affected neighborhoods while preserving unmatched
// rows, or append newly induced port-glued relations to the original graph.
// These ordinary collection terms are synthesized from fit observations;
// no selected sample or output graph is embedded as a rewrite table.
fn graph_rewrite_laws(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<(Vec<Value>,usize,bool)>{
    if out.kind!="array"{return Ok((Vec::new(),0,false));}
    let mut terms=Vec::new();let mut attempted=0;
    for left in ins.iter().filter(|f|f.kind=="array"){
        for right in ins.iter().filter(|f|f.kind=="array"){
            for a in &left.row_ports{for b in &right.row_ports{
                if !compatible_ports(a,b){continue;}
                for mode in ["retain-matched","remove-matched","replace-matched","append-joined"]{
                    budget.check()?;
                    if matches!(mode,"replace-matched"|"append-joined")&&!same_type(left,out){continue;}
                    if attempted>=MAX_JOIN_ATTEMPTS||terms.len()>=32{return Ok((terms,attempted,true));}
                    attempted+=1;budget.branch()?;
                    let mut aligned:Vec<AlignedRow<'_>>=Vec::new();let mut admissible=true;
                    let mut untouched=0usize;let mut affected=0usize;
                    'fit:for sample in samples.iter().filter(|s|!s.selection){
                        let ls=typed(sample.input,left)?.as_array().ok_or("E_TYPE: rewrite left graph")?;
                        let rs=typed(sample.input,right)?.as_array().ok_or("E_TYPE: rewrite right graph")?;
                        let target=typed(sample.output,out)?.as_array().ok_or("E_TYPE: observed graph rewrite")?;
                        if ls.len()>256||rs.len()>256||target.len()>512||aligned.len()+target.len()>MAX_PAIRED_ROWS{admissible=false;break;}
                        budget.charge((ls.len()as u64).checked_mul(rs.len()as u64).and_then(|n|n.checked_add((ls.len()+rs.len())as u64+1)).ok_or("E_LIMIT: typed rewrite work")?,0)?;
                        let right_keys=rs.iter().map(|row|port_value(row,b)).collect::<Result<Vec<_>>>()?;
                        let mut index=0;
                        if mode=="append-joined"{
                            if target.len()<ls.len()||target[..ls.len()]!=ls[..]{admissible=false;break;}
                            index=ls.len();untouched+=ls.len();
                        }
                        for l in ls{
                            let key=port_value(l,a)?;
                            let matches=rs.iter().zip(&right_keys).filter(|(_,r)|key==**r).map(|(r,_)|r).collect::<Vec<_>>();
                            if matches!(mode,"retain-matched"|"remove-matched"){
                                let keep=if mode=="retain-matched"{!matches.is_empty()}else{matches.is_empty()};
                                if !keep{affected+=1;continue;}
                                let Some(y)=target.get(index)else{admissible=false;break 'fit;};
                                aligned.push((l,None,y));index+=1;untouched+=1;
                            }else if matches.is_empty(){
                                if mode=="replace-matched"{
                                    if target.get(index)!=Some(l){admissible=false;break 'fit;}
                                    index+=1;untouched+=1;
                                }
                            }else{
                                for r in matches{
                                    let Some(y)=target.get(index)else{admissible=false;break 'fit;};
                                    aligned.push((l,Some(r),y));index+=1;affected+=1;
                                }
                            }
                        }
                        if index!=target.len(){admissible=false;break;}
                    }
                    // Both a retained and affected neighborhood must have
                    // actual evidence before inferring this structural form.
                    if !admissible||aligned.is_empty()||untouched==0||affected==0{continue;}
                    let Some(body)=row_abstraction(&aligned,budget,0)?else{continue;};
                    let filter=json!({"op":"filter","value":input(right.path),"itemName":"joinedRow",
                        "body":{"op":"compare","operator":"eq","args":[variable_path("measuredRow",a.path),variable_path("joinedRow",b.path)]}});
                    let nonempty=json!({"op":"compare","operator":"gt","args":[{"op":"length","value":filter.clone()},constant(json!(0))]});
                    let term=if matches!(mode,"retain-matched"|"remove-matched"){
                        let condition=if mode=="retain-matched"{nonempty}else{json!({"op":"not","value":nonempty})};
                        let selected=json!({"op":"filter","value":input(left.path),"itemName":"measuredRow","body":condition});
                        json!({"op":"map","value":selected,"itemName":"measuredRow","body":body})
                    }else{
                        let mapped=json!({"op":"map","value":filter,"itemName":"joinedRow","body":body});
                        let inserted=if mode=="replace-matched"{
                            json!({"op":"if","condition":nonempty,"then":mapped,"else":{"op":"array","items":[variable_path("measuredRow","")]}})
                        }else{mapped};
                        let initial=if mode=="append-joined"{input(left.path)}else{constant(json!([]))};
                        json!({"op":"fold","value":input(left.path),"itemName":"measuredRow","accumulatorName":"rewriteResult",
                            "initial":initial,"body":{"op":"concat","args":[variable_path("rewriteResult",""),inserted]}})
                    };
                    if !terms.contains(&term){terms.push(term);}
                }
            }}
        }
    }
    Ok((terms,attempted,false))
}

// Compare the numeric state of a whole trajectory within the source's
// declared tolerance while requiring exact non-state content and shape.
fn exact_except(a:&Value,b:&Value,path:&str,states:&[TemporalPort<'_>],budget:&mut Budget<'_>,depth:u32)->Result<bool>{
    budget.charge(1,0)?;
    if depth>budget.limits.depth.min(48){return Err("E_LIMIT: trajectory observation depth".into());}
    if states.iter().any(|s|path==s.state){return Ok(true);}
    if !states.iter().any(|s|s.state.strip_prefix(path).is_some_and(|p|p.starts_with('/'))){return Ok(a==b);}
    match(a,b){
        (Value::Object(a),Value::Object(b))if a.len()==b.len()=>{
            for(k,v)in a{
                let Some(other)=b.get(k)else{return Ok(false);};
                if !exact_except(v,other,&format!("{path}/{}",escape(k)),states,budget,depth+1)?{return Ok(false);}
            }Ok(true)
        },
        (Value::Array(a),Value::Array(b))if a.len()==b.len()=>{
            for(i,(v,w))in a.iter().zip(b).enumerate(){
                if !exact_except(v,w,&format!("{path}/{i}"),states,budget,depth+1)?{return Ok(false);}
            }Ok(true)
        },_=>Ok(false)
    }
}
fn trajectory_residual(observed:&Value,predicted:&Value,t:&Temporal<'_>,budget:&mut Budget<'_>)->Result<Option<Vec<f64>>>{
    let(Some(a),Some(b))=(observed.as_array(),predicted.as_array())else{return Ok(None);};
    if a.len()!=b.len(){return Ok(None);}
    let mut maximum=vec![0.0f64;t.states.len()];
    for (a,b) in a.iter().zip(b){
        budget.charge(t.states.len()as u64,0)?;
        for (state,max) in t.states.iter().zip(&mut maximum){
            let(Some(x),Some(y))=(a.pointer(state.state),b.pointer(state.state))else{return Ok(None);};
            let(Ok(x),Ok(y))=(numeric(x),numeric(y))else{return Ok(None);};
            let residual=(x-y).abs();
            if !residual.is_finite(){return Ok(None);}
            *max=(*max).max(residual);
        }
        if !exact_except(a,b,"",&t.states,budget,0)?{return Ok(None);}
    }
    Ok(Some(maximum))
}
fn measured_match(out:&Field<'_>,a:&Value,b:&Value,tolerance_scale:f64,budget:&mut Budget<'_>)->Result<bool>{
    if out.kind=="number"{return Ok((numeric(a)?-numeric(b)?).abs()<=tolerance_scale*out.tolerance);}
    if let Some(t)=&out.temporal{
        return Ok(trajectory_residual(a,b,t,budget)?.is_some_and(|errors|errors.iter().zip(&t.states).all(|(error,state)|*error<=tolerance_scale*state.tolerance)));
    }
    if out.row_laws.is_some(){return row_laws::matches(out,a,b,tolerance_scale,budget);}
    Ok(a==b)
}
// State coordinates are replaced together, while the other row fields
// must be abstracted from the actual schedule. Each next coordinate reads
// the same old state vector, never an updated coordinate or observed target.
fn temporal_row(pairs:&[AlignedRow<'_>],path:&str,states:&[TemporalPort<'_>],budget:&mut Budget<'_>,depth:u32)->Result<Option<Value>>{
    if depth>budget.limits.depth.min(8)||pairs.is_empty(){return Ok(None);}
    budget.branch()?;
    if let Some(index)=states.iter().position(|s|s.state==path){return Ok(Some(variable_path("temporalNext",&format!("/{index}"))));}
    if !states.iter().any(|s|s.state.strip_prefix(path).is_some_and(|v|v.starts_with('/'))){return row_abstraction(pairs,budget,depth);}
    let first=pairs[0].2;
    if let Some(fields)=first.as_object(){
        if pairs.iter().any(|(_,_,row)|row.as_object().is_none_or(|o|o.len()!=fields.len()||o.keys().ne(fields.keys()))){return Ok(None);}
        let mut result=Map::new();for key in fields.keys(){
            let children=pairs.iter().map(|(left,right,output)|(*left,*right,&output[key])).collect::<Vec<_>>();
            let Some(expr)=temporal_row(&children,&format!("{path}/{}",escape(key)),states,budget,depth+1)?else{return Ok(None);};
            result.insert(key.clone(),expr);
        }return Ok(Some(json!({"op":"record","fields":result})));
    }
    if let Some(items)=first.as_array(){
        if pairs.iter().any(|(_,_,row)|row.as_array().is_none_or(|a|a.len()!=items.len())){return Ok(None);}
        let mut result=Vec::new();for index in 0..items.len(){
            let children=pairs.iter().map(|(left,right,output)|(*left,*right,&output[index])).collect::<Vec<_>>();
            let Some(expr)=temporal_row(&children,&format!("{path}/{index}"),states,budget,depth+1)?else{return Ok(None);};result.push(expr);
        }return Ok(Some(json!({"op":"array","items":result})));
    }
    Ok(None)
}
fn temporal_laws(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<(Vec<(Value,bool)>,usize)>{
    let Some(t)=&out.temporal else{return Ok((Vec::new(),0));};
    let schedule=ins.iter().find(|f|f.path==t.schedule&&f.kind=="array").ok_or("E_TYPE: temporal schedule input")?;
    let mut states=Vec::new();let mut initials=Vec::new();
    for port in &t.states{
        let initial=ins.iter().find(|f|f.path==port.initial&&f.kind=="number").ok_or("E_TYPE: temporal initial state input")?;
        let state=out.row_ports.iter().find(|p|p.path==port.state&&p.kind=="number").ok_or("E_TYPE: temporal measured state port")?;
        if initial.semantic!=state.semantic||initial.unit!=state.unit{return Err("E_TYPE: temporal initial/output state semantics or units differ".into());}
        initials.push(initial);states.push(state);
    }
    let time=t.time.map(|path|schedule.row_ports.iter().find(|p|p.path==path&&matches!(p.kind,"number"|"integer"))
        .ok_or("E_TYPE: declared numeric schedule time port")).transpose()?;
    let controls=schedule.row_ports.iter().filter(|p|matches!(p.kind,"number"|"integer")).collect::<Vec<_>>();
    let mut fitting=Vec::new();let mut previous=vec![Vec::<f64>::new();states.len()];let mut targets=previous.clone();
    let mut pairs=Vec::new();let mut features=vec![Vec::<f64>::new();controls.len()];
    let mut fit_trajectories=0usize;
    for sample in samples{
        let steps=typed(sample.input,schedule)?.as_array().ok_or("E_TYPE: ordered schedule")?;
        let observations=typed(sample.output,out)?.as_array().ok_or("E_TYPE: observed trajectory")?;
        if steps.len()!=observations.len(){return Err("E_EVIDENCE: actual schedule and trajectory must correspond one-to-one".into());}
        if steps.len()>MAX_PAIRED_ROWS{return Err("E_RESOURCE_EXHAUSTED: temporal observation steps".into());}
        if let Some(time)=time{
            let mut last=None;
            for step in steps{
                budget.charge(1,0)?;
                let current=numeric(port_value(step,time)?)?;
                if last.is_some_and(|v|current<=v){return Err("E_EVIDENCE: nonincreasing temporal schedule".into());}
                last=Some(current);
            }
        }
        if sample.selection||steps.is_empty(){continue;}
        fit_trajectories+=1;
        if fitting.len()+steps.len()>MAX_PAIRED_ROWS{return Err("E_RESOURCE_EXHAUSTED: temporal fitting frontier".into());}
        let mut prior=initials.iter().map(|f|numeric(typed(sample.input,f)?)).collect::<Result<Vec<_>>>()?;
        for (step,observed) in steps.iter().zip(observations){
            budget.charge((controls.len()+states.len()*2)as u64+1,0)?;
            for (index,state) in states.iter().enumerate(){
                let next=numeric(port_value(observed,state)?)?;
                previous[index].push(prior[index]);targets[index].push(next);prior[index]=next;
            }
            for (p,values) in controls.iter().zip(&mut features){values.push(numeric(port_value(step,p)?)?);}
            pairs.push((step,None,observed));
            fitting.push(Sample{input:sample.input,output:sample.output,selection:false,id:sample.id,root:sample.root});
        }
    }
    if fit_trajectories<2||fitting.len()<3||!previous.iter().any(|v|v.iter().any(|x|*x!=v[0])){return Ok((Vec::new(),0));}
    let Some(row)=temporal_row(&pairs,"",&t.states,budget,0)?else{return Ok((Vec::new(),0));};
    let mut measured=Vec::new();
    for (index,state) in states.iter().enumerate(){
        measured.push(MeasuredNumeric{expr:variable_path("temporalState",&format!("/previous/{index}")),values:previous[index].clone(),unit:state.unit.clone()});
    }
    for (control,values) in controls.iter().zip(features){
        measured.push(MeasuredNumeric{expr:variable_path("measuredRow",control.path),values,unit:control.unit.clone()});
    }
    let mut frontiers=Vec::<Vec<Candidate>>::new();let mut total_attempts=0usize;
    for (index,state) in states.iter().enumerate(){
        budget.check()?;
        let target=&targets[index];
        let (mut base,mut factors,dimensional)=measured_terms(&measured,state.unit,&fitting,budget)?;
        let (mut beam,attempted)=numeric_frontier(target,&fitting,&base,&factors,MAX_CANDIDATES,budget)?;
        for candidate in joint_affine(target,&fitting,&base,budget)?{
            if !beam.iter().any(|v|v.expr==candidate.expr){beam.push(candidate);}
        }
        expand_dimensionless(&mut factors,&fitting,budget)?;
        if dimensional_conversion(state.unit,None,&json!("1"))?==Some(1.0){
            for (expr,values) in &factors{if !base.iter().any(|(term,_)|term==expr){base.push((expr.clone(),values.clone()));}}
        }
        let (nonlinear,additional)=numeric_frontier(target,&fitting,&base,&factors,NONLINEAR_CANDIDATES,budget)?;
        for c in nonlinear{if !beam.iter().any(|v|v.expr==c.expr){beam.push(c);}}
        total_attempts=total_attempts.checked_add(dimensional).and_then(|v|v.checked_add(attempted)).and_then(|v|v.checked_add(additional)).ok_or("E_LIMIT: coupled trajectory attempts")?;
        beam.retain(|c|c.fit<=t.states[index].tolerance);
        beam.sort_by(|a,b|order(a,b));
        if beam.is_empty(){return Ok((Vec::new(),total_attempts));}
        frontiers.push(beam);
    }
    // Freeze candidate combinations using fit rank only, then let the
    // caller exercise the complete native rollouts on every source work.
    // Alternative coordinates are explored independently and jointly;
    // a bounded Cartesian frontier never claims exhaustive discovery.
    let mut combinations=vec![vec![0usize;states.len()]];
    for offset in 1..MAX_COUPLED_ROLLOUTS{
        let mut added=false;
        for index in 0..states.len(){
            if combinations.len()>=MAX_COUPLED_ROLLOUTS{break;}
            if offset>=frontiers[index].len(){continue;}
            let mut selection=vec![0usize;states.len()];selection[index]=offset;
            combinations.push(selection);added=true;
        }
        if combinations.len()<MAX_COUPLED_ROLLOUTS&&states.len()>1{
            let joint=frontiers.iter().map(|c|offset.min(c.len()-1)).collect::<Vec<_>>();
            if !combinations.contains(&joint){combinations.push(joint);added=true;}
        }
        if !added||combinations.len()>=MAX_COUPLED_ROLLOUTS{break;}
    }
    let initial=json!({"op":"array","items":initials.iter().map(|f|input(f.path)).collect::<Vec<_>>()});
    let mut result=Vec::new();
    for selection in combinations{
        budget.branch()?;
        let terms=selection.iter().enumerate().map(|(i,j)|frontiers[i][*j].expr.clone()).collect::<Vec<_>>();
        let recurrence=terms.iter().any(|term|references_variable(term,"temporalState"));
        let rollout=json!({"op":"fold","value":input(schedule.path),"itemName":"measuredRow","accumulatorName":"temporalState",
            "initial":{"op":"record","fields":{"previous":initial,"rows":constant(json!([]))}},
            "body":{"op":"let","bindings":[{"name":"temporalNext","value":{"op":"array","items":terms}}],
                "body":{"op":"record","fields":{"previous":variable_path("temporalNext",""),
                    "rows":{"op":"concat","args":[variable_path("temporalState","/rows"),{"op":"array","items":[row.clone()]}]}}}}});
        result.push((json!({"op":"get","value":rollout,"path":"/rows"}),recurrence));
    }
    Ok((result,total_attempts))
}

fn structural_law(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<(Value,Value,bool)>{
    structural_law_with_substitutions(out,ins,samples,&BTreeMap::new(),budget)
}
fn structural_law_with_substitutions(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],substitutions:&BTreeMap<String,Value>,budget:&mut Budget<'_>)->Result<(Value,Value,bool)>{
    let target=samples.iter().map(|s|typed(s.output,out)).collect::<Result<Vec<_>>>()?;
    let first=*target.iter().zip(samples).find(|(_,s)|!s.selection).ok_or("E_EVIDENCE: fit partition")?.0;
    let variable=target.iter().zip(samples).any(|(v,s)|!s.selection&&*v!=first);
    let mut hypotheses=Vec::new();
    // Fit-only generation for every hypothesis, including simple projections
    // and constants. Selection can reject but never propose a new term.
    for field in ins.iter().filter(|f|same_type(f,out)){
        let mut valid=true;
        for (s,v) in samples.iter().zip(&target).filter(|(s,_)|!s.selection){
            budget.charge(1+value_bytes(v,budget.limits.memory_bytes,0)?.div_ceil(32),0)?;
            if typed(s.input,field)?!=*v{valid=false;break;}
        }
        if valid{hypotheses.push(input(field.path));}
    }
    if !variable{hypotheses.push(constant(first.clone()));}
    let mut join_attempted=0;let mut join_capped=false;let mut rewrite_attempted=0;let mut rewrite_capped=false;
    let mut connected_search=Value::Null;let mut closure_count=0;
    if out.kind=="array"&&variable{
        for field in ins.iter().filter(|f|same_type(f,out)){
            for term in relational_laws(field,out,samples,budget)?{
                if !hypotheses.contains(&term)&&hypotheses.len()<128{hypotheses.push(term);}
            }
        }
        let(joined,attempted,capped)=joined_laws(out,ins,samples,budget)?;
        join_attempted=attempted;join_capped=capped;
        for term in joined{
            if !hypotheses.contains(&term)&&hypotheses.len()<160{hypotheses.push(term);}
        }
        let(rewrites,attempts,capped)=graph_rewrite_laws(out,ins,samples,budget)?;
        rewrite_attempted=attempts;rewrite_capped=capped;
        for term in rewrites{if !hypotheses.contains(&term)&&hypotheses.len()<192{hypotheses.push(term);}}
        // Both structural families are derived exclusively from fitting
        // observations. Selection never chooses the graph topology.
        let (connected,witness)=paths::discover(out,ins,samples,budget)?;
        connected_search=witness;
        for term in connected{if !hypotheses.contains(&term){hypotheses.push(term);}}
        let closures=paths::closure_terms(out,ins,samples,budget)?;closure_count=closures.len();
        for term in closures{if !hypotheses.contains(&term){hypotheses.push(term);}}
    }
    // Separately bounded continuous laws over keyed heterogeneous measured
    // collections. Fit chooses alignment and terms; ordinary selection
    // replay below compares the complete new collections.
    let (row_terms,row_law_report)=row_laws::discover(out,ins,samples,budget)?;
    for term in row_terms{if !hypotheses.contains(&term){hypotheses.push(term);}}
    let(temporal,temporal_attempted)=temporal_laws(out,ins,samples,budget)?;
    // Keep stateless explanations as alternatives, but record separately
    // which hypotheses actually exercise a discovered transition.
    let temporal_terms=temporal.iter().filter(|(_,recurrent)|*recurrent).map(|(term,_)|term.clone()).collect::<Vec<_>>();
    for (term,_) in temporal{if !hypotheses.contains(&term){hypotheses.push(term);}}
    let mut candidates=Vec::new();let mut rejected=Vec::new();let mut trajectory_replays=Vec::new();let mut recurrent_survivors=Vec::new();
    let witness_cap=budget.limits.memory_bytes/4;let mut witness_extent=0u64;
    for expr in hypotheses{
        budget.branch()?;
        let recurrent=temporal_terms.contains(&expr);
        // Private derived ports are construction scaffolding only. Every
        // proposed alternative is expanded to real prior native computation
        // before replay, witness retention and subsequent independent use.
        let expr=if substitutions.is_empty(){expr}else{reuse::substitute(&expr,substitutions,budget,0)?};
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":expr});
        let mut counterexamples=Vec::new();let mut residuals=Vec::new();
        let cap=budget.limits.memory_bytes/4;
        for (sample,expected) in samples.iter().zip(&target){
            let actual=budget.with_memory_cap(cap,|b|super::execute(&program,sample.input,b,&mut |_,_,_,_|Err("E_EFFECT: relational law cannot call a host".into())));
            match actual{
                Ok(v)=>{
                    if let Some(t)=&out.temporal{
                        let residual=trajectory_residual(expected,&v,t,budget)?;
                        residuals.push(json!({"observation":sample.id,"root":sample.root,"partition":if sample.selection{"selection"}else{"fit"},
                            "rolloutMaximumError":residual.as_ref().filter(|r|r.len()==1).map(|r|r[0]),
                            "stateResiduals":residual.as_ref().map(|r|r.iter().zip(&t.states).map(|(error,state)|json!({"path":state.state,"maximumError":error,"tolerance":state.tolerance})).collect::<Vec<_>>())}));
                    }
                    if !measured_match(out,expected,&v,1.0,budget)?{counterexamples.push(json!({"observation":sample.id,"root":sample.root,"partition":if sample.selection{"selection"}else{"fit"},"reason":"nonmatching-output"}));}
                },
                Err(e)if ["E_PATH","E_TYPE","E_NUMERIC","E_RANGE"].iter().any(|prefix|e.to_string().starts_with(*prefix))=>counterexamples.push(json!({"observation":sample.id,"root":sample.root,"partition":if sample.selection{"selection"}else{"fit"},"reason":"unsupported-row-domain"})),
                Err(e)=>return Err(e)
            }
        }
        let accepted=counterexamples.is_empty();
        let witness=json!({"body":expr,"counterexamples":counterexamples,"trajectoryResiduals":residuals,"transitionHypothesis":recurrent});
        // Account the retained expression, diagnostic and duplicated
        // alternative/recurrent views before extending the frontier.
        let extent=value_bytes(&witness,witness_cap,0)?.checked_mul(3).ok_or("E_LIMIT: induction witness extent")?;
        witness_extent=witness_extent.checked_add(extent).filter(|n|*n<=witness_cap).ok_or("E_RESOURCE_EXHAUSTED: induction witness frontier")?;
        budget.charge(extent.div_ceil(32)+1,0)?;
        if accepted{
            if out.temporal.is_some(){trajectory_replays.push(witness);}
            if recurrent{recurrent_survivors.push(expr.clone());}
            candidates.push(expr);
        }else{rejected.push(witness);}
    }
    let best=if out.temporal.is_some(){recurrent_survivors.first().or_else(||candidates.first())}else{candidates.first()}
        .ok_or("E_UNIDENTIFIED: no typed structural mapping explains every observed fragment")?.clone();
    let transition_supported=!recurrent_survivors.is_empty();
    let stateless_alternative=candidates.iter().any(|term|!recurrent_survivors.contains(term));
    Ok((best,json!({"path":out.path,"kind":"structural","alternatives":candidates,"rejected":rejected,
        "joinAttempts":join_attempted,"joinFrontierCapped":join_capped,"graphRewriteAttempts":rewrite_attempted,"graphRewriteFrontierCapped":rewrite_capped,"temporalAttempts":temporal_attempted,
        "connectedRelationSearch":connected_search,"transitiveRelationAlternatives":closure_count,"keyedRowLawSearch":row_law_report,
        "trajectoryReplays":trajectory_replays,"temporalScope":out.temporal.as_ref().map(|t|json!({"schedule":t.schedule,"scheduleTime":t.time,
            "states":t.states.iter().map(|s|json!({"initial":s.initial,"state":s.state,"tolerance":s.tolerance})).collect::<Vec<_>>(),
            "simultaneousStateUpdates":true,"causalIdentification":false,
            "transitionSupported":transition_supported,"statelessAlternativeSurvives":stateless_alternative,"recurrenceIdentified":false})),
        "searchComplete":false,
        "uncertainty":if variable{"observationally-equivalent-structural-mappings"}else{"invariant-observed-fragment"}}),variable))
}
fn escape(key:&str)->String{key.replace('~',"~0").replace('/',"~1")}
fn assemble(value:&Value,path:&str,laws:&BTreeMap<String,Value>,used:&mut BTreeSet<String>,budget:&mut Budget<'_>,depth:u32)->Result<Value>{
    budget.charge(1,0)?;if depth>budget.limits.depth.min(48){return Err("E_LIMIT: induced structural depth".into());}
    if let Some(law)=laws.get(path){used.insert(path.into());return Ok(law.clone());}
    match value{
        Value::Object(o)=>{let mut fields=Map::new();for (k,v) in o{
            fields.insert(k.clone(),assemble(v,&format!("{path}/{}",escape(k)),laws,used,budget,depth+1)?);
        }Ok(json!({"op":"record","fields":fields}))},
        Value::Array(a)=>{let mut items=Vec::new();for(i,v)in a.iter().enumerate(){items.push(assemble(v,&format!("{path}/{i}"),laws,used,budget,depth+1)?);}
            Ok(json!({"op":"array","items":items}))},
        _=>Err("E_UNIDENTIFIED: output leaf has no measured semantic type or learned law".into()),
    }
}
fn shape_matches(a:&Value,b:&Value,path:&str,laws:&BTreeMap<String,Value>,budget:&mut Budget<'_>,depth:u32)->Result<bool>{
    budget.charge(1,0)?;if depth>budget.limits.depth.min(48){return Err("E_LIMIT: measured structural depth".into());}
    if laws.contains_key(path){return Ok(true);}
    match(a,b){
        (Value::Object(a),Value::Object(b)) if a.len()==b.len()=>{
            for(k,v)in a{if let Some(other)=b.get(k){if !shape_matches(v,other,&format!("{path}/{}",escape(k)),laws,budget,depth+1)?{return Ok(false);}}else{return Ok(false);}}
            Ok(true)
        },
        (Value::Array(a),Value::Array(b)) if a.len()==b.len()=>{
            for(i,(v,w))in a.iter().zip(b).enumerate(){if !shape_matches(v,w,&format!("{path}/{i}"),laws,budget,depth+1)?{return Ok(false);}}Ok(true)
        },_=>Ok(false)
    }
}

/// Actual source rows, already retrieved under the Creator's evidence grant.
/// Recompute signed record digests; a decoder cannot invent samples or relax
/// the exact operation contract, measured types, tolerances or split.
// An observed controlled contrast is different from substituting a feature
// in the discovered model. Only exact source-declared pairs with measured
// outcomes and an unchanged remainder of the complete contract input enter
// this witness. It remains source-scoped, not proof of an unrestricted causal
// graph or an independent release evaluation.
fn controlled_input_paths(baseline:&Value,intervention:&Value,paths:&[Value],ins:&[Field<'_>],budget:&mut Budget<'_>)->Result<Vec<String>>{
    if paths.is_empty()||paths.len()>MAX_FIELDS{return Err("E_EVIDENCE: bounded controlled intervention paths".into());}
    let mut patched=baseline.clone();let mut changed=BTreeSet::<String>::new();
    for p in paths{
        budget.branch()?;
        let path=p.as_str().ok_or("E_EVIDENCE: controlled input path")?;
        let field=ins.iter().find(|f|f.path==path).ok_or("E_EVIDENCE: intervention outside measured input fields")?;
        if changed.iter().any(|old|old==path||path.starts_with(&format!("{old}/"))||old.starts_with(&format!("{path}/"))){
            return Err("E_EVIDENCE: overlapping controlled intervention paths".into());
        }
        let a=typed(baseline,field)?;let z=typed(intervention,field)?;
        if a==z{return Err("E_EVIDENCE: declared intervention did not change measured input".into());}
        *patched.pointer_mut(path).ok_or("E_PATH: controlled intervention binding")?=z.clone();
        changed.insert(path.into());
    }
    if &patched!=intervention{return Err("E_EVIDENCE: uncontrolled input difference outside declared intervention".into());}
    Ok(changed.into_iter().collect())
}
fn controlled_contrasts(declarations:&[(&str,&Value)],sample_works:&BTreeMap<&str,(&str,usize)>,samples:&[Sample<'_>],
    ins:&[Field<'_>],outs:&[Field<'_>],program:&Value,replay_limit:u64,budget:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut witnesses=Vec::new();let mut seen=BTreeSet::new();
    for (root,d) in declarations{
        budget.branch()?;
        let id=operative::field(d,"id")?;let baseline=operative::field(d,"baseline")?;let intervention=operative::field(d,"intervention")?;
        let work=operative::field(d,"sourceWork")?;let measurement_receipt=operative::field(d,"measurementReceipt")?;
        if id.is_empty()||work.is_empty()||measurement_receipt.is_empty()||baseline==intervention||!seen.insert((*root,id)){
            return Err("E_EVIDENCE: unique source-scoped measured intervention".into());
        }
        let resolve=|name:&str|sample_works.get(name).and_then(|&(w,i)|samples.get(i)
            .filter(|s|w==work&&s.id==name&&s.root==*root));
        let a=resolve(baseline).ok_or("E_EVIDENCE: exact intervention baseline observation")?;
        let z=resolve(intervention).ok_or("E_EVIDENCE: exact intervention outcome observation")?;
        if a.selection!=z.selection{
            return Err("E_EVIDENCE: controlled pair crosses a work or fit/selection partition".into());
        }
        let paths=d["changedInputs"].as_array().ok_or("E_EVIDENCE: measured controlled input roles")?;
        let changed=controlled_input_paths(a.input,z.input,paths,ins,budget)?;
        let replay=|sample:&Sample<'_>,budget:&mut Budget<'_>|budget.with_memory_cap(replay_limit,|b|
            super::execute(program,sample.input,b,&mut |_,_,_,_|Err("E_EFFECT: induced program cannot call a host".into())));
        let prediction_a=replay(a,budget)?;let prediction_z=replay(z,budget)?;
        let mut outcomes=Vec::new();let mut supports=true;
        for out in outs{
            budget.branch()?;
            let measured_a=typed(a.output,out)?;let measured_z=typed(z.output,out)?;
            let predicted_a=typed(&prediction_a,out)?;let predicted_z=typed(&prediction_z,out)?;
            let compatible=measured_match(out,measured_a,predicted_a,1.0,budget)?&&measured_match(out,measured_z,predicted_z,1.0,budget)?;
            supports&=compatible;
            if out.kind=="number"{
                let observed_delta=numeric(measured_z)?-numeric(measured_a)?;
                let predicted_delta=numeric(predicted_z)?-numeric(predicted_a)?;
                if !observed_delta.is_finite()||!predicted_delta.is_finite(){return Err("E_NUMERIC: non-finite observed controlled effect".into());}
                let delta_error=(observed_delta-predicted_delta).abs();
                let within=delta_error.is_finite()&&delta_error<=2.0*out.tolerance;
                supports&=within;
                outcomes.push(json!({"path":out.path,"unit":out.unit,"observedDelta":observed_delta,
                    "predictedDelta":predicted_delta,"maximumContrastError":2.0*out.tolerance,
                    "contrastError":delta_error,"supported":compatible&&within}));
            }else{
                let observed_changed=!measured_match(out,measured_a,measured_z,2.0,budget)?;
                let predicted_changed=!measured_match(out,predicted_a,predicted_z,2.0,budget)?;
                outcomes.push(json!({"path":out.path,"observedChangedBeyondTolerance":observed_changed,
                    "predictedChangedBeyondTolerance":predicted_changed,"supported":compatible,
                    "observedBaseline":operative::digest("mechanism-observed-contrast",measured_a)?,
                    "observedIntervention":operative::digest("mechanism-observed-contrast",measured_z)?,
                    "predictedBaseline":operative::digest("mechanism-predicted-contrast",predicted_a)?,
                    "predictedIntervention":operative::digest("mechanism-predicted-contrast",predicted_z)?}));
            }
        }
        witnesses.push(json!({"id":id,"root":root,"sourceWork":work,"measurementReceipt":measurement_receipt,
            "partition":if a.selection{"selection"}else{"fit"},"baseline":baseline,"intervention":intervention,
            "changedInputs":changed,"allOtherInputsExactlyMatched":true,"outcomes":outcomes,"supported":supports,
            "status":"source-attested-observed-controlled-contrast","causalIdentification":false,"independentReleaseVerification":false}));
    }
    Ok(witnesses)
}
// A retained, signed measurement declaration identifies roles in actual
// native observations. It cannot provide a fabricated input or target
// value. A role is selected from a granted original source's measured
// observation or a separately retained signed native record.
pub(crate) fn declaration(source:&Value)->Result<Option<&Value>>{
    if source["epistemic"]!="retained-signed-native-source"{return Ok(None);}
    let direct=source.pointer("/native/payload/mechanismEvidence");
    let plan=source.pointer("/native/payload/mechanismMeasurementPlan");
    match(direct,plan){
        (Some(_),Some(_))=>Err("E_EVIDENCE: ambiguous direct and extracted mechanism observation".into()),
        (Some(v),None)if v["schema"]=="asterion.mechanism-observation/1"=>Ok(Some(v)),
        (None,Some(v))if v["schema"]=="asterion.mechanism-measurement-plan/1"=>Ok(Some(v)),
        (None,None)=>Ok(None),
        _=>Err("E_EVIDENCE: unsupported signed mechanism observation declaration".into())
    }
}
pub(crate) fn measurement_roots(package:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if package["schema"]!="asterion.mechanism-measurement-plan/1"{return Ok(BTreeSet::new());}
    let rows=package["sourceRoots"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: exact declared original measurement roots")?;
    let mut roots=BTreeSet::new();let mut extent=0u64;
    for row in rows{
        let root=row.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: original measurement root")?;
        b.charge(1+(root.len()as u64).div_ceil(16),0)?;
        extent=extent.checked_add(256+root.len()as u64).filter(|n|*n<=b.limits.memory_bytes/32)
            .ok_or("E_RESOURCE_EXHAUSTED: declared original measurement root index")?;
        if !roots.insert(root.to_owned()){return Err("E_EVIDENCE: duplicate declared measurement source".into());}
    }
    Ok(roots)
}
fn source_groups(source:&Value)->Result<BTreeSet<String>>{
    let rows=source["groups"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=MAX_SOURCE_ALIASES)
        .ok_or("E_EVIDENCE: bounded original measurement work groups")?;
    let mut groups=BTreeSet::new();
    for row in rows{
        let group=row.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact measurement work group")?;
        if !groups.insert(group.to_owned()){return Err("E_EVIDENCE: duplicate source work alias".into());}
    }
    Ok(groups)
}
struct MeasuredPackage<'a>{root:&'a str,groups:BTreeSet<String>,package:Cow<'a,Value>,references:BTreeSet<String>,bindings:Vec<Value>,observation_groups:BTreeMap<String,BTreeSet<String>>}
struct MeasurementContext<'a,'b,'c>{
    sources:&'a BTreeMap<String,&'b Value>,allowed:&'a BTreeSet<String>,plan_root:&'a str,work:&'a str,observation:&'a str,
    used:&'c mut BTreeSet<String>,groups:&'c mut BTreeSet<String>,bindings:&'c mut Vec<Value>,extent:&'c mut u64,cap:u64
}
fn measurement_copy_size(bytes:u64,extent:&mut u64,cap:u64,b:&mut Budget<'_>)->Result<()>{
    *extent=extent.checked_add(bytes).filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: bounded extracted measurement workspace")?;
    b.charge(bytes.div_ceil(32)+1,0)
}
// Measurement operators are bounded deterministic observations of the exact
// retained source value. The declaration supplies an operator/coordinate,
// never its measured result; the ordinary typed induction contract still
// decides whether a resulting value has the required meaning and unit.
fn measurement_extract(value:&Value,extract:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.branch()?;
    let fields=extract.as_object().ok_or("E_TYPE: actual measurement extractor")?;
    let kind=operative::field(extract,"kind")?;
    let exact=|keys:&[&str]|fields.len()==keys.len()&&keys.iter().all(|key|fields.contains_key(*key));
    let index=|key:&str|->Result<usize>{Ok(usize::try_from(extract[key].as_u64().ok_or("E_TYPE: bounded measured index")?)?)};
    let numeric=|v:&Value|->Result<f64>{
        if v.is_u64()&&v.as_u64().unwrap()>(1u64<<53)||v.is_i64()&&v.as_i64().unwrap().unsigned_abs()>(1u64<<53){
            return Err("E_TYPE: measured number exceeds exact scalar representation".into());
        }
        v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite actual measured number required".into())
    };
    let sequence=||->Result<&Vec<Value>>{value.as_array().ok_or_else(||"E_TYPE: measured native sequence required".into())};
    match kind{
        "length" if exact(&["kind"])=>{
            let count=if let Some(rows)=value.as_array(){rows.len()}else if let Some(text)=value.as_str(){b.charge(text.len()as u64,0)?;text.chars().count()}
                else{return Err("E_TYPE: measured sequence or literal text length".into());};
            Ok(json!(count))
        },
        "component" if exact(&["kind","index"])=>{
            let row=sequence()?.get(index("index")?).ok_or("E_RANGE: actual measurement component")?;
            value_bytes(row,b.limits.memory_bytes/8,0)?;Ok(row.clone())
        },
        "semantic-row" if exact(&["kind","key","identity","field"])=>{
            let key=operative::field(extract,"key")?;
            let field=operative::field(extract,"field")?;
            let identity=&extract["identity"];
            if key.is_empty()||key.len()>256||field.is_empty()||field.len()>256||
                !(identity.is_string()||identity.is_u64()||identity.is_i64()){
                return Err("E_TYPE: exact measured semantic row identity".into());
            }
            let mut selected=None;
            for row in sequence()?{
                b.branch()?;
                if row.get(key)==Some(identity){
                    if selected.is_some(){return Err("E_EVIDENCE: ambiguous measured semantic row".into());}
                    selected=Some(row.get(field).ok_or("E_PATH: actual semantic measurement field")?);
                }
            }
            let selected=selected.ok_or("E_EVIDENCE: actual semantic measurement row absent")?;
            value_bytes(selected,b.limits.memory_bytes/8,0)?;Ok(selected.clone())
        },
        "scalar-range" if exact(&["kind","start","end"])=>{
            let text=value.as_str().ok_or("E_TYPE: exact literal measured text")?;
            let start=index("start")?;let end=index("end")?;
            b.charge(text.len()as u64,0)?;
            if start>=end||end>text.chars().count(){return Err("E_RANGE: actual literal scalar range".into());}
            let selected=text.chars().skip(start).take(end-start).collect::<String>();
            if selected.len()as u64>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: measured literal range".into());}
            Ok(json!(selected))
        },
        "mean"|"rms"|"mask-fraction" if exact(&["kind"])=>{
            let rows=sequence()?;
            if rows.is_empty(){return Err("E_EVIDENCE: empty actual measured sequence".into());}
            let mut scale=0.0f64;let mut positive=0usize;
            for row in rows{
                b.charge(1,0)?;
                if kind=="mask-fraction"{
                    if row.as_bool().ok_or("E_TYPE: actual boolean region mask")?{positive+=1;}
                }else{scale=scale.max(numeric(row)?.abs());}
            }
            if kind=="mask-fraction"{return Ok(json!(positive as f64/rows.len()as f64));}
            if scale==0.0{return Ok(json!(0.0));}
            let mut sum=0.0;
            for row in rows{
                b.charge(1,0)?;let x=numeric(row)?/scale;
                sum+=(if kind=="rms"{x*x}else{x})/rows.len()as f64;
            }
            let measured=scale*if kind=="rms"{sum.max(0.0).sqrt()}else{sum};
            if !measured.is_finite(){return Err("E_NUMERIC: extracted measurement is not finite".into());}
            Ok(json!(measured))
        },
        "difference"|"point-distance" if exact(&["kind","left","right"])=>{
            let rows=sequence()?;
            let left=rows.get(index("left")?).ok_or("E_RANGE: first actual measured sample")?;
            let right=rows.get(index("right")?).ok_or("E_RANGE: second actual measured sample")?;
            let measured=if kind=="difference"{numeric(right)?-numeric(left)?}else{
                let a=left.as_array().ok_or("E_TYPE: first actual point")?;
                let z=right.as_array().ok_or("E_TYPE: second actual point")?;
                if a.len()!=z.len()||a.is_empty()||a.len()>16{return Err("E_TYPE: equal bounded measured point dimension".into());}
                let mut distance=0.0f64;
                for (x,y) in a.iter().zip(z){b.charge(1,0)?;distance=distance.hypot(numeric(y)?-numeric(x)?);}
                distance
            };
            if !measured.is_finite(){return Err("E_NUMERIC: extracted sample relationship is not finite".into());}
            Ok(json!(measured))
        },
        _=>Err("E_TYPE: unsupported or malformed bounded source measurement extractor".into())
    }
}
fn measurement_value(template:&Value,role:&str,context:&mut MeasurementContext<'_,'_,'_>,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.branch()?;
    if depth>b.limits.depth.min(48){return Err("E_LIMIT: measured role structure depth".into());}
    if let Some(fields)=template.as_object(){
        if fields.contains_key("sourceRoot")&&fields.contains_key("pointer"){
            if fields.len()!=2&&!(fields.len()==3&&fields.contains_key("extract")){return Err("E_EVIDENCE: measured role references contain no candidate values".into());}
            let root=operative::field(template,"sourceRoot")?;
            let pointer=operative::field(template,"pointer")?;
            if !context.allowed.contains(root)||root==context.plan_root||pointer.len()>4096{
                return Err("E_PERMISSION: measured role is outside the signed original source binding".into());
            }
            let source=*context.sources.get(root).ok_or("E_EVIDENCE: granted original measurement source is not retained")?;
            if source["rightsReceipt"].as_str().is_none_or(str::is_empty){return Err("E_PERMISSION: retained measurement source rights".into());}
            let groups=source_groups(source)?;
            if !groups.contains(context.work){return Err("E_EVIDENCE: measured role crosses unrelated source works".into());}
            let native=&source["native"];
            let (kind,receipt)=if source["epistemic"]=="retained-signed-native-source"{
                if operative::digest("native-creator-evidence-record",native)?!=root||
                    !pointer.starts_with("/native/payload/")||
                    pointer.starts_with("/native/payload/mechanismEvidence")||
                    pointer.starts_with("/native/payload/mechanismMeasurementPlan"){
                    return Err("E_EVIDENCE: exact independent signed native measurement value required".into());
                }
                ("signed-native-record",Value::Null)
            }else{
                let perception=&native["perception"];
                if native["epistemic"]!="inferred-from-observed-source"||source["sha256"]!=root||
                    native["nativeResource"]["descriptor"]["sha256"]!=root||
                    !pointer.starts_with("/native/observations/")||!perception["receipt"].is_object()||
                    ["namespace","revision","operation"].iter().any(|key|perception[*key].as_str().is_none_or(str::is_empty)){
                    return Err("E_EVIDENCE: actual original-media observer receipt and measured value required".into());
                }
                ("native-original-observation",json!(operative::digest("native-measurement-observer-receipt",perception)?))
            };
            let value=source.pointer(pointer).ok_or("E_PATH: declared original measurement is unavailable")?;
            let raw_bytes=value_bytes(value,context.cap,0)?;
            let extracted=template.get("extract").map(|extract|measurement_extract(value,extract,b)).transpose()?;
            let actual=extracted.as_ref().unwrap_or(value);
            let mut binding=json!({"planRoot":context.plan_root,"observation":context.observation,"role":role,
                "sourceRoot":root,"sourceWork":context.work,"pointer":pointer,"kind":kind,
                "valueDigest":operative::digest("native-measured-role-value",actual)?,"observerReceiptDigest":receipt});
            if let Some(extract)=template.get("extract"){
                b.charge(raw_bytes.div_ceil(16)+1,0)?;
                binding["extraction"]=extract.clone();
                binding["originalValueDigest"]=json!(operative::digest("native-measured-original-value",value)?);
            }
            let bytes=value_bytes(actual,context.cap,0)?.checked_add(value_bytes(&binding,context.cap,0)?)
                .ok_or("E_LIMIT: extracted role extent")?;
            measurement_copy_size(bytes,context.extent,context.cap,b)?;
            context.used.insert(root.to_owned());context.groups.extend(groups);context.bindings.push(binding);
            return Ok(actual.clone());
        }
        if fields.is_empty(){return Err("E_EVIDENCE: empty measurement role must come from an observed source".into());}
        let mut result=Map::new();
        for (key,value) in fields{
            measurement_copy_size(key.len()as u64+256,context.extent,context.cap,b)?;
            result.insert(key.clone(),measurement_value(value,&format!("{role}/{}",escape(key)),context,b,depth+1)?);
        }
        return Ok(Value::Object(result));
    }
    if let Some(rows)=template.as_array(){
        if rows.is_empty(){return Err("E_EVIDENCE: empty measurement array must come from an observed source".into());}
        measurement_copy_size((rows.len()as u64).checked_mul(64).ok_or("E_LIMIT: measured role array")?,context.extent,context.cap,b)?;
        let mut result=Vec::new();for(i,row)in rows.iter().enumerate(){result.push(measurement_value(row,&format!("{role}/{i}"),context,b,depth+1)?);}
        return Ok(Value::Array(result));
    }
    Err("E_EVIDENCE: a measurement declaration cannot author a literal observation".into())
}
fn measured_packages<'a>(evidence:&'a [Value],id:&str,derivative:&str,contract:&Value,b:&mut Budget<'_>)->Result<(Vec<MeasuredPackage<'a>>,u64)>{
    let mut sources=BTreeMap::new();
    for row in evidence{
        b.charge(1,0)?;let root=operative::field(row,"root")?;
        if root.is_empty()||sources.insert(root.to_owned(),row).is_some(){return Err("E_EVIDENCE: duplicate retained measurement source identity".into());}
    }
    let mut packages=Vec::new();let mut extent=0u64;let cap=b.limits.memory_bytes/8;
    for source in evidence{
        b.check()?;
        let Some(declared)=declaration(source)?else{continue;};
        if declared["mechanism"]!=id||declared["derivative"]!=derivative{continue;}
        let root=operative::field(source,"root")?;
        if &declared["contract"]!=contract||operative::digest_metered("native-creator-evidence-record",&source["native"],&mut |n|b.charge(n.div_ceil(32),0))?!=root||
            source["rightsReceipt"].as_str().is_none_or(str::is_empty){
            return Err("E_EVIDENCE: exact pinned mechanism observation and contract required".into());
        }
        let mut groups=source_groups(source)?;
        let declared_groups=groups.clone();
        let references=measurement_roots(declared,b)?;
        if declared["schema"]=="asterion.mechanism-observation/1"{
            packages.push(MeasuredPackage{root,groups,package:Cow::Borrowed(declared),references,bindings:Vec::new(),observation_groups:BTreeMap::new()});
            continue;
        }
        if references.contains(root){return Err("E_EVIDENCE: circular measured source declaration".into());}
        let rows=declared["observations"].as_array().filter(|rows|!rows.is_empty())
            .ok_or("E_EVIDENCE: bounded measured role assignments")?;
        let mut observations=Vec::new();let mut bindings=Vec::new();let mut used=BTreeSet::new();
        let mut observation_groups=BTreeMap::new();
        for row in rows{
            b.branch()?;
            let work=operative::field(row,"sourceWork")?;
            let observation=operative::field(row,"id")?;
            let partition=operative::field(row,"partition")?;
            if !declared_groups.contains(work)||observation.is_empty()||!matches!(partition,"fit"|"selection"){
                return Err("E_EVIDENCE: signed source work and measurement partition".into());
            }
            // A signed declaration may span different original works.
            // Its own administrative lineage cannot make those original
            // observations dependent. Conversely, every actual source's
            // complete alias set must remain in the measured row's group.
            let mut row_groups=BTreeSet::new();let mut row_roots=BTreeSet::new();
            let (input,output)={
                let mut context=MeasurementContext{sources:&sources,allowed:&references,plan_root:root,work,observation,
                    used:&mut row_roots,groups:&mut row_groups,bindings:&mut bindings,extent:&mut extent,cap};
                (measurement_value(&row["input"],"/input",&mut context,b,0)?,
                    measurement_value(&row["output"],"/output",&mut context,b,0)?)
            };
            if row_groups.is_empty()||row_roots.is_empty()||!row_groups.contains(work){
                return Err("E_EVIDENCE: actual measurement observation has no original work lineage".into());
            }
            // The same exact original cannot enter different partitions,
            // even if two grants use different work-group spellings.
            row_groups.extend(row_roots.iter().map(|root|format!("native-measurement-root:{root}")));
            if observation_groups.insert(observation.to_owned(),row_groups.clone()).is_some(){
                return Err("E_EVIDENCE: duplicate measured observation identity".into());
            }
            used.extend(row_roots);groups.extend(row_groups);
            if !input.is_object()||!output.is_object(){return Err("E_TYPE: actual measured contract role objects".into());}
            observations.push(json!({"id":observation,"sourceWork":work,"partition":partition,"input":input,"output":output}));
        }
        if used!=references{return Err("E_EVIDENCE: declared original measurements differ from actual consumed source roots".into());}
        let mut package=json!({"schema":"asterion.mechanism-observation/1","mechanism":id,"derivative":derivative,
            "contract":contract,"inputs":declared["inputs"],"outputs":declared["outputs"],"observations":observations});
        if let Some(contrasts)=declared.get("controlledInterventions"){package["controlledInterventions"]=contrasts.clone();}
        measurement_copy_size(value_bytes(&package,cap,0)?,&mut extent,cap,b)?;
        packages.push(MeasuredPackage{root,groups,package:Cow::Owned(package),references,bindings,observation_groups});
    }
    Ok((packages,extent))
}

// A checkpoint is a private candidate search frontier, not a proof.
// The signed E09 work journal is its authority. The pure continuation
// operation also accepts ordinary data, so never allow a resumed expression
// to introduce effects, arbitrary calls or another discovery evaluator.
fn check_discovered_term(value:&Value,budget:&mut Budget<'_>,depth:u32)->Result<()>{
    budget.charge(1,0)?;
    if depth>budget.limits.depth.min(96){return Err("E_LIMIT: retained discovery term depth".into());}
    match value{
        Value::Object(fields)=>{
            if let Some(op)=fields.get("op").and_then(Value::as_str){
                if op=="const"{return Ok(());}
                if op=="assert"&&(fields.len()!=4||value["code"]!=affine::GUARD&&value["code"]!=affine::RANK_GUARD){
                    return Err("E_PERMISSION: retained induction can use only its admitted affine applicability guard".into());
                }
                if op=="linear.solve"&&(fields.len()!=4||value["pivotTolerance"]!=1e-10){
                    return Err("E_PERMISSION: retained affine induction must use the exact guarded pure solve".into());
                }
                if op=="linear.rowProjection"&&(fields.len()!=(if fields.contains_key("weightMatrix"){6}else{5})||
                    value["rankTolerance"]!=1e-10||value["residualTolerance"]!=1e-12){
                    return Err("E_PERMISSION: retained rank-aware affine term changed its guarded solver scope".into());
                }
                if op=="statistics.row-correlation"{super::row_correlation::check(value)?;}
                if op=="statistics.row-path"{super::row_path::check(value)?;}
                if !matches!(op,"statistics.row-correlation"|"statistics.row-path"|"linear.solve"|"linear.rowProjection"|"assert"|"input"|"var"|"get"|"array"|"record"|"if"|"compare"|"not"|"and"|"or"|
                    "arithmetic"|"map"|"filter"|"fold"|"concat"|"let"|"length"|"sort"|"unique"|"group"|"at"){
                    return Err("E_PERMISSION: retained induction expression is outside the native discovery grammar".into());
                }
            }
            for child in fields.values(){check_discovered_term(child,budget,depth+1)?;}
        },
        Value::Array(items)=>for child in items{check_discovered_term(child,budget,depth+1)?;},
        _=>{}
    }
    Ok(())
}
fn observed_variation(out:&Field<'_>,samples:&[Sample<'_>])->Result<bool>{
    let mut fit=samples.iter().filter(|s|!s.selection);
    let first=typed(fit.next().ok_or("E_EVIDENCE: fit partition")?.output,out)?;
    for s in fit{
        let next=typed(s.output,out)?;
        if if out.kind=="number"{numeric(first)?!=numeric(next)?}else{first!=next}{return Ok(true);}
    }
    Ok(false)
}
/// Compare the complete independently measured result, using exactly the
/// original declaration's numeric and trajectory tolerances. An unmeasured
/// member is not exempt from comparison, and no reviewer may relax the
/// discovered contract's tolerance after observing the candidate.
pub(crate) fn independent_output_match(scope:&Value,expected:&Value,actual:&Value,budget:&mut Budget<'_>)->Result<bool>{
    let outputs=fields(scope,true)?;
    let mut normalized=actual.clone();
    if value_bytes(&normalized,budget.limits.memory_bytes,0)?>budget.limits.memory_bytes/4{
        return Err("E_RESOURCE_EXHAUSTED: independent measured comparison extent".into());
    }
    for field in &outputs{
        budget.branch()?;
        let a=typed(expected,field)?;
        let z=typed(actual,field)?;
        if !measured_match(field,a,z,1.0,budget)?{return Ok(false);}
        *normalized.pointer_mut(field.path).ok_or("E_EVIDENCE: independently observed output path")?=a.clone();
    }
    Ok(&normalized==expected)
}

/// Reconstruct the exact pre-abstraction term for the independent
/// retained-search audit. No caller-supplied witness can substitute for
/// expansion of the actual portable function body.
pub(crate) fn expanded_induced_body(program:&Value,budget:&mut Budget<'_>)->Result<Value>{
    let body=abstraction::expand(program,budget)?;
    check_discovered_term(&body,budget,0)?;
    if program["induction"]["expandedBodyDigest"]!=operative::digest("induced-expanded-body",&body)?{
        return Err("E_INTEGRITY: emitted abstraction changes its discovered native term".into());
    }
    Ok(body)
}
pub(crate) fn reused_source_lineage(source:&Value,budget:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    reuse::lineage(source,budget)
}
fn selected_alternative(body:&Value,witness:&Value,out:&Field<'_>)->bool{
    witness["path"]==out.path&&witness["alternatives"].as_array().is_some_and(|rows|rows.iter().any(|row|
        if out.kind=="number"{row["body"]==*body}else{row==body}))
}
pub(super) fn induce(evidence:&Value,id:&str,derivative:&str,contract:&Value,budget:&mut Budget<'_>)->Result<Value>{
    induce_search(evidence,id,derivative,contract,&Value::Null,budget)
}
pub(super) fn induce_search(evidence:&Value,id:&str,derivative:&str,contract:&Value,search:&Value,budget:&mut Budget<'_>)->Result<Value>{
    let action=if search.is_null(){"atomic"}else{operative::field(search,"operation")?};
    if !matches!(action,"atomic"|"advance"|"finalize")||(!search.is_null()&&action=="atomic"){
        return Err("E_OPERATION: bounded native mechanism discovery continuation".into());
    }
    let prior=&search["checkpoint"];
    if contract["effects"]!=json!([])||contract["owner_revision"]!="self"||contract["numeric_policy"]!="strict-reference-v1"{
        return Err("E_PERMISSION: mechanism induction requires a pure self-owned native contract".into());
    }
    let typed_contract:Contract=serde_json::from_value(contract.clone())?;
    let sources=evidence.as_array().ok_or("E_TYPE: signed induction evidence roster")?;
    if (sources.len()as u64).saturating_mul(1024)>budget.limits.memory_bytes/32||
        sources.len()as u64>budget.limits.work.saturating_sub(budget.work){
        return Err("E_RESOURCE_EXHAUSTED: signed induction source index".into())
    }
    let mut samples=Vec::new();let mut declaration:Option<(&Value,&Value)>=None;
    let mut sample_works=BTreeMap::new();let mut controlled_declarations=Vec::new();
    let mut inputs_seen=BTreeMap::new();let mut group_split=BTreeMap::new();let mut roots=BTreeSet::new();
    let mut lineage=observations::Families::default();
    // Bound the simultaneously live source copies, expression beam, prediction
    // vectors and retained witnesses before allocating. The enclosing Machine
    // lends only its free shared memory; work and cancellation remain shared.
    let extent=value_bytes(evidence,budget.limits.memory_bytes,0)?;
    let checkpoint_extent=value_bytes(prior,budget.limits.memory_bytes,0)?;
    let base_ceiling=extent.checked_mul(8).and_then(|v|v.checked_add(32<<20))
        .and_then(|v|v.checked_add(checkpoint_extent.checked_mul(3)?)).ok_or("E_LIMIT: induction workspace")?;
    if base_ceiling>budget.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: bounded mechanism discovery workspace".into());}
    let (packages,extracted_extent)=measured_packages(sources,id,derivative,contract,budget)?;
    let frontier=observations::workspace(&packages,budget)?;
    let ceiling=base_ceiling.checked_add(extracted_extent.checked_mul(2).ok_or("E_LIMIT: extracted measurement workspace")?)
        .and_then(|v|v.checked_add(frontier.saturating_sub(32<<20))).ok_or("E_LIMIT: induction workspace")?;
    if ceiling>budget.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: bounded mechanism discovery workspace".into());}
    budget.charge(extent.div_ceil(8)+1,0)?;
    let mut measurement_sources=BTreeSet::new();let mut measurement_bindings=Vec::new();
    for measured in &packages{
        budget.check()?;
        let package=measured.package.as_ref();
        let root=measured.root;
        if !roots.insert(root){return Err("E_EVIDENCE: duplicate measured declaration root".into());}
        measurement_sources.extend(measured.references.iter().cloned());
        measurement_bindings.extend(measured.bindings.iter().cloned());
        let scope=(&package["inputs"],&package["outputs"]);
        if declaration.is_some_and(|d|d!=scope){return Err("E_EVIDENCE: conflicting observed mechanism scopes".into());}
        declaration=Some(scope);
        let rows=package["observations"].as_array().ok_or("E_EVIDENCE: actual mechanism observations")?;
        for row in rows{
            budget.branch()?;
            let selection=match operative::field(row,"partition")?{"fit"=>false,"selection"=>true,_=>return Err("E_EVIDENCE: mechanism partition".into())};
            let work=operative::field(row,"sourceWork")?;
            let name=operative::field(row,"id")?;
            let groups=measured.observation_groups.get(name).unwrap_or(&measured.groups);
            if !groups.contains(work){return Err("E_EVIDENCE: observation outside granted source work".into());}
            for group in groups{
                if group_split.insert(group.as_str(),selection).is_some_and(|p|p!=selection){
                    return Err("E_EVIDENCE: overlapping induction partitions".into());
                }
            }
            // Count connected lineage components, not the number of aliases.
            // Merge transitive overlaps before enforcing independent works.
            lineage.insert(selection,groups,budget)?;
            if name.is_empty()||sample_works.insert(name,(work,samples.len())).is_some(){
                return Err("E_EVIDENCE: duplicate observation identity".into());
            }
            let input=row.get("input").filter(|v|v.is_object()).ok_or("E_TYPE: observed mechanism input")?;
            let output=row.get("output").filter(|v|v.is_object()).ok_or("E_TYPE: observed mechanism output")?;
            let key=operative::digest_metered("mechanism-observed-input",input,&mut |n|budget.charge(n.div_ceil(32),0))?;
            if inputs_seen.insert(key,selection).is_some(){return Err("E_EVIDENCE: duplicated mechanism input is not independent evidence".into());}
            samples.push(Sample{input,output,selection,id:name,root});
        }
        if let Some(declared)=package.get("controlledInterventions"){
            let declarations=declared.as_array().ok_or("E_EVIDENCE: declared controlled measurements")?;
            controlled_declarations.extend(declarations.iter().map(|d|(root,d)));
        }
    }
    let lineage_components=lineage.finish(budget)?;
    if samples.iter().filter(|s|!s.selection).count()<3||samples.iter().filter(|s|s.selection).count()<2||
        lineage_components.iter().filter(|(s,_)|!*s).count()<2||lineage_components.iter().filter(|(s,_)|*s).count()<2{
        return Err("E_EVIDENCE: insufficient distinct fitting and selection works".into());
    }
    let (input_fields,output_fields)=declaration.ok_or("E_EVIDENCE: no pinned mechanism measurements")?;
    let ins=fields(input_fields,false)?;let outs=fields(output_fields,true)?;
    // Every declared port is validated across the measured data, including
    // selection works. Validation does not choose fitted hypotheses.
    for sample in &samples{
        for (fields,record) in [(&ins,sample.input),(&outs,sample.output)]{
            for field in fields.iter().filter(|f|!f.row_ports.is_empty()){
                let rows=typed(record,field)?.as_array().ok_or("E_TYPE: typed relation collection")?;
                for row in rows{for port in &field.row_ports{budget.charge(1,0)?;port_value(row,port)?;}}
            }
        }
    }
    // Detect observational aliasing before fitting: identical measured input
    // fields but incompatible outcomes require an additional explanatory
    // variable rather than a fictitious deterministic mechanism.
    let representation_deficiency=reuse::deficiency(&ins,&outs,&samples,budget)?;
    let fit_conflicts=representation_deficiency["conflicts"].as_array().is_some_and(|rows|!rows.is_empty());
    if fit_conflicts&&action!="advance"{
        return Err("E_UNIDENTIFIED: declared inputs alias conflicting measured outcomes; advance discovery for grounded missing-variable witnesses".into());
    }
    let mut projected=BTreeMap::new();
    for s in &samples{
        let x=ins.iter().map(|f|typed(s.input,f)).collect::<Result<Vec<_>>>()?;
        let key=operative::digest("mechanism-measured-features",&json!(x))?;
        if let Some(old)=projected.insert(key,s.output){
            for f in &outs{
                let a=typed(old,f)?;let b=typed(s.output,f)?;
                if !measured_match(f,a,b,2.0,budget)?&&!fit_conflicts{
                    return Err("E_UNIDENTIFIED: measured input equivalence has conflicting outcomes; additional explanatory variables required".into());
                }
            }
        }
        budget.charge(ins.len()as u64+outs.len()as u64,0)?;
    }
    let expected_inputs=typed_contract.inputs.keys().collect::<BTreeSet<_>>();
    let expected_outputs=typed_contract.outputs.keys().collect::<BTreeSet<_>>();
    for s in &samples{
        budget.check()?;
        if s.input.as_object().unwrap().keys().collect::<BTreeSet<_>>()!=expected_inputs||s.output.as_object().unwrap().keys().collect::<BTreeSet<_>>()!=expected_outputs{
            return Err("E_EVIDENCE: measurement ports differ from operative contract".into());
        }
    }
    let(reusable_basis,structural_basis,cumulative_basis)=reuse::acquire(sources,&ins,&samples,&group_split,budget)?;
    let mut scope_value=json!({
        "mechanism":id,"derivative":derivative,"contract":contract,"inputs":input_fields,"outputs":output_fields,
        "roots":roots,"measurementSourceRoots":measurement_sources,"measurementBindings":measurement_bindings,
        "partitions":group_split,"lineageComponents":lineage_components,
        "observationOrder":samples.iter().map(|s|json!([s.root,s.id,s.selection])).collect::<Vec<_>>()
    });
    // Historical searches with no reusable primitives keep their exact
    // scope digest. A changed cumulative basis requires an explicit rebase.
    if !reusable_basis.is_empty()||!structural_basis.is_empty(){
        scope_value["cumulativeBasis"]=cumulative_basis.clone();
    }
    let scope=operative::digest_metered("native-mechanism-search-scope/1",&scope_value,&mut |n|budget.charge(n.div_ceil(32),0))?;
    drop(scope_value);
    let mut checkpoint=if prior.is_null(){
        json!({"schema":"asterion.mechanism-search/1","scope":scope,"mechanism":id,"derivative":derivative,
            "sourceRoots":roots,"measurementSourceRoots":measurement_sources,
            "fieldCount":outs.len(),"nextField":0,"completed":[],"state":"searching",
            "canonicalWrite":false,"independentlyAccepted":false})
    }else{
        if prior["schema"]!="asterion.mechanism-search/1"||prior["scope"]!=scope||prior["mechanism"]!=id||
            prior["derivative"]!=derivative||prior["sourceRoots"]!=json!(roots)||
            prior["measurementSourceRoots"]!=json!(measurement_sources)||prior["fieldCount"]!=outs.len()||
            prior["independentlyAccepted"]!=false||prior["canonicalWrite"]!=false{
            return Err("E_REBASE_REQUIRED: discovery checkpoint differs from exact observed mechanism scope".into());
        }
        prior.clone()
    };
    let completed=checkpoint["completed"].as_array().filter(|rows|rows.len()<=outs.len()).ok_or("E_INTEGRITY: bounded ordered discovery field frontier")?;
    let cursor=completed.len();
    if checkpoint["nextField"]!=cursor||checkpoint["state"]!=if cursor==outs.len(){"ready"}else{"searching"}{
        return Err("E_INTEGRITY: discovery checkpoint cursor".into());
    }
    if fit_conflicts{
        return Ok(json!({"schema":"asterion.mechanism-discovery-result/1","state":"unidentified",
            "checkpoint":checkpoint,"failure":{"reason":"additional-explanatory-variables-required",
                "representationDiagnosis":representation_deficiency,"additionalEvidenceOrSearchRequired":true},
            "independentlyAccepted":false,"canonicalWrite":false}));
    }
    let mut laws=BTreeMap::new();let mut witnesses=Vec::new();let mut variable=false;
    for (out,row) in outs.iter().zip(completed){
        budget.branch()?;
        if row["path"]!=out.path||!row["body"].is_object()||!selected_alternative(&row["body"],&row["witness"],out){
            return Err("E_INTEGRITY: retained discovered field does not match its measured alternative".into());
        }
        check_discovered_term(&row["body"],budget,0)?;
        if row["variable"]!=observed_variation(out,&samples)?{
            return Err("E_INTEGRITY: retained variable response differs from the measured fit".into());
        }
        variable|=row["variable"]==true;
        laws.insert(out.path.to_owned(),row["body"].clone());witnesses.push(row["witness"].clone());
    }
    if action=="finalize"&&cursor!=outs.len(){
        return Err("E_PENDING: all measured fields must complete their discovery frontier before final replay".into());
    }
    if action=="advance"{
        if let Some(out)=outs.get(cursor){
            budget.check()?;
            let found=if out.kind=="number"{numeric_law_with_basis(out,&ins,&samples,&reusable_basis,&structural_basis,Some(&typed_contract),budget)}else{reuse::compose_structural(out,&ins,&samples,&structural_basis,budget)};
            let (body,witness,changes)=match found{
                Ok(found)=>found,
                Err(error)if ["E_UNIDENTIFIED","E_FALSIFIED"].iter().any(|prefix|error.to_string().starts_with(*prefix))=>{
                    // Return the actual exhausted field without destroying
                    // completed searches or claiming an invented mechanism.
                    return Ok(json!({"schema":"asterion.mechanism-discovery-result/1","state":"unidentified",
                        "checkpoint":checkpoint,"failure":{"path":out.path,"reason":error.to_string(),
                            "additionalEvidenceOrSearchRequired":true},"independentlyAccepted":false,"canonicalWrite":false}));
                },
                Err(error)=>return Err(error)
            };
            check_discovered_term(&body,budget,0)?;
            if !selected_alternative(&body,&witness,out)||changes!=observed_variation(out,&samples)?{
                return Err("E_INTEGRITY: newly discovered field lacks its actual measured alternative".into());
            }
            checkpoint["completed"].as_array_mut().ok_or("E_INTEGRITY: discovery frontier")?
                .push(json!({"path":out.path,"body":body,"witness":witness,"variable":changes}));
            checkpoint["nextField"]=json!(cursor+1);
            checkpoint["state"]=json!(if cursor+1==outs.len(){"ready"}else{"searching"});
        }
        let result=json!({"schema":"asterion.mechanism-discovery-result/1","state":checkpoint["state"],
            "checkpoint":checkpoint,"independentlyAccepted":false,"canonicalWrite":false});
        value_bytes(&result,budget.limits.memory_bytes/2,0)?;
        return Ok(result);
    }
    if action=="atomic"{
        for out in &outs{
            budget.check()?;
            let (body,witness,changes)=if out.kind=="number"{numeric_law_with_basis(out,&ins,&samples,&reusable_basis,&structural_basis,Some(&typed_contract),budget)?}else{reuse::compose_structural(out,&ins,&samples,&structural_basis,budget)?};
            variable|=changes;laws.insert(out.path.to_owned(),body);witnesses.push(witness);
        }
    }
    if !variable{return Err("E_UNIDENTIFIED: observations contain no variable output response".into());}
    let checkpoint_digest=if action=="finalize"{Some(operative::digest("native-mechanism-search-checkpoint/1",&checkpoint)?)}else{None};
    let first=samples.iter().find(|s|!s.selection).ok_or("E_EVIDENCE: fit partition")?.output;
    for s in &samples{if !shape_matches(first,s.output,"",&laws,budget,0)?{
        return Err("E_UNIDENTIFIED: changing output topology lacks an observed structural law".into());
    }}
    let mut used=BTreeSet::new();
    let shared=affine::share(&outs,&laws,budget)?;
    let joint=shared.is_some();
    let body=if let Some((inner,mut shell))=shared{
        let body=assemble(first,"",&inner,&mut used,budget,0)?;
        *shell.pointer_mut("/body/value/body").ok_or("E_INTEGRITY: actual joint affine body")?=body;
        shell
    }else{assemble(first,"",&laws,&mut used,budget,0)?};
    if used.len()!=laws.len(){return Err("E_EVIDENCE: overlapping or unused measured output fields".into());}
    let original=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body});
    let (compact,functions,mut abstractions)=if joint{
        (BTreeMap::new(),json!({}),json!({"state":"typed-shared-affine-hypothesis",
            "factorizationPerformedOncePerInvocation":true,"independentCostReviewRequired":true}))
    }else{abstraction::mine(&laws,&outs,&ins,budget)?};
    let mut result=original.clone();
    if functions.as_object().is_some_and(|m|!m.is_empty()){
        let mut compact_used=BTreeSet::new();
        let compact_body=assemble(first,"",&compact,&mut compact_used,budget,0)?;
        if compact_used.len()!=laws.len(){return Err("E_INTEGRITY: compact abstraction lost an actual output law".into());}
        result["body"]=compact_body;result["functions"]=functions;
        if abstraction::expand(&result,budget)?!=original["body"]{
            return Err("E_INTEGRITY: learned portable abstraction does not expand to the actual measured terms".into());
        }
    }
    let expanded_digest=operative::digest("induced-expanded-body",&original["body"])?;
    let mut abstraction_replays=Vec::new();
    // Execute the emitted ordinary AST itself on the original observations.
    // This is a construction-stage replay, not an independent acceptance.
    // No dynamic source program is evaluated: the AST above was constructed
    // entirely by this bounded compiler and has no external effects.
    let replay_limit=budget.limits.memory_bytes.checked_sub(ceiling).ok_or("E_RESOURCE_EXHAUSTED: induction replay workspace")?;
    let mut replays=Vec::new();
    for s in &samples{
        budget.check()?;
        contracts::require_all(&typed_contract.preconditions,s.input,budget)?;
        let before=budget.work;
        let evaluated=budget.with_memory_cap(replay_limit,|b|super::execute(&result,s.input,b,&mut |_,_,_,_|Err("E_EFFECT: induced program cannot call a host".into())))?;
        let compact_work=budget.work.saturating_sub(before);
        if result["functions"].as_object().is_some_and(|m|!m.is_empty()){
            let before=budget.work;
            let unfactored=budget.with_memory_cap(replay_limit,|b|super::execute(&original,s.input,b,&mut |_,_,_,_|Err("E_EFFECT: unfactored induced law is pure".into())))?;
            if unfactored!=evaluated{return Err("E_INTEGRITY: emitted native abstraction changes exact numerical behavior".into());}
            abstraction_replays.push(json!({"observation":s.id,"root":s.root,"partition":if s.selection{"selection"}else{"fit"},
                "compactWork":compact_work,"unfactoredWork":budget.work.saturating_sub(before),"exactOutput":true}));
        }
        contracts::require_all(&typed_contract.postconditions,&evaluated,budget)?;
        if !shape_matches(s.output,&evaluated,"",&laws,budget,0)?{return Err("E_INTEGRITY: emitted mechanism changes measured output shape".into());}
        for f in &outs{
            let observed=typed(s.output,f)?;let predicted=typed(&evaluated,f)?;
            if !measured_match(f,observed,predicted,1.0,budget)?{
                return Err("E_INTEGRITY: emitted mechanism does not realize its measured hypothesis".into());
            }
        }
        replays.push(json!({"observation":s.id,"root":s.root,"partition":if s.selection{"selection"}else{"fit"},
            "actualInputDigest":operative::digest("independent-mechanism-input",s.input)?,"actualOutputDigest":operative::digest("induced-mechanism-replay",&evaluated)?}));
    }
    // Probe one-feature substitutions from observed works. These are explicit
    // model counterfactuals, not observed physical outcomes. Contract-invalid
    // combinations are retained as unavailable, never as negative evidence.
    let anchor=samples.iter().find(|s|s.selection).ok_or("E_EVIDENCE: selection partition")?;
    let baseline=replays.iter().find(|row|row["observation"]==anchor.id&&row["root"]==anchor.root)
        .and_then(|row|row["actualOutputDigest"].as_str()).ok_or("E_INTEGRITY: missing actual counterfactual baseline replay")?;
    let mut interventions=Vec::new();
    for f in &ins{
        budget.branch()?;
        let original=typed(anchor.input,f)?;
        let mut donor=None;
        for sample in samples.iter().filter(|s|!s.selection){if typed(sample.input,f)?!=original{donor=Some(sample);break;}}
        let Some(donor)=donor else{interventions.push(json!({"inputPath":f.path,"state":"unvaried-observed-feature"}));continue;};
        let mut counterfactual=anchor.input.clone();
        *counterfactual.pointer_mut(f.path).ok_or("E_PATH: measured counterfactual feature")?=typed(donor.input,f)?.clone();
        let mut applicable=true;
        for p in &typed_contract.preconditions{if contracts::predicate(p,&counterfactual,budget)?!=Truth::True{applicable=false;break;}}
        if !applicable{interventions.push(json!({"inputPath":f.path,"state":"outside-proven-contract-domain","anchor":anchor.id,"donor":donor.id}));continue;}
        // Evaluate only declared pure, finite expressions. A missing-domain
        // numeric result is unresolved; resource, cancellation and other
        // infrastructure failures must still propagate.
        let outcome=budget.with_memory_cap(replay_limit,|b|super::execute(&result,&counterfactual,b,&mut |_,_,_,_|Err("E_EFFECT: induced program cannot call a host".into())));
        match outcome{
            Ok(value)=>{
                let mut valid=true;for p in &typed_contract.postconditions{if contracts::predicate(p,&value,budget)?!=Truth::True{valid=false;break;}}
                if valid{interventions.push(json!({"inputPath":f.path,"anchor":anchor.id,"donor":donor.id,"state":"predicted-not-observed",
                    "replacementDigest":operative::digest("mechanism-counterfactual-value",typed(donor.input,f)?)?,
                    "outputDigest":operative::digest("induced-mechanism-replay",&value)?,"baselineOutputDigest":baseline,"outputChanged":operative::digest("induced-mechanism-replay",&value)?!=baseline}));}
                else{interventions.push(json!({"inputPath":f.path,"state":"unresolved-output-constraint","anchor":anchor.id,"donor":donor.id}));}
            },
            Err(error)if error.to_string().starts_with("E_NUMERIC")||error.to_string().starts_with("E_RANGE")||
                joint&&super::owned_predicate_marker(error.as_ref()).is_some_and(|marker|matches!(marker,affine::GUARD|affine::RANK_GUARD))=>
                interventions.push(json!({"inputPath":f.path,"state":"unresolved-numeric-domain","anchor":anchor.id,"donor":donor.id})),
            Err(error)=>return Err(error),
        }
    }
    let controlled=controlled_contrasts(&controlled_declarations,&sample_works,&samples,&ins,&outs,&result,replay_limit,budget)?;
    // A real source-attested contrast that refutes this hypothesis must
    // prevent admission, not be relegated to a descriptive warning.
    if controlled.iter().any(|w|w["supported"]!=true){return Err("E_FALSIFIED: measured controlled contrast refutes the induced mechanism".into());}
    abstractions["measuredReplays"]=json!(abstraction_replays);
    abstractions["independentCostReviewRequired"]=json!(true);
    result["induction"]=json!({"schema":"asterion.induced-mechanism/1","mechanism":id,"derivative":derivative,
        "sourceRoots":roots,"measurementSourceRoots":measurement_sources,"measurementBindings":measurement_bindings,
        "sourceWorkPartitions":group_split,"sourceLineageComponents":lineage_components,"measurementScope":{"inputs":input_fields,"outputs":output_fields},"measurements":witnesses,"constructionReplays":replays,
        "searchCheckpointDigest":checkpoint_digest,"searchScope":scope,"expandedBodyDigest":expanded_digest,"abstractions":abstractions,
        "cumulativeBasis":cumulative_basis,"representationDiagnosis":representation_deficiency,
        "counterfactuals":interventions,"observedControlledContrasts":controlled,"independentlyAccepted":false,"canonicalWrite":false,
        "unresolved":["causal identifiability","unobserved-domain extrapolation","independent operative review"]});
    value_bytes(&result,budget.limits.memory_bytes,0)?;Ok(result)
}

#[cfg(test)]
mod discovery_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn native_join_generalizes_to_unseen_graph_sizes_and_retains_ports()->Result<()>{
        let input_declaration=json!([
            {"path":"/nodes","kind":"array","semanticType":"nodes","unit":"1",
                "rowPorts":[{"path":"/id","kind":"string","semanticType":"node-reference","unit":"1"}]},
            {"path":"/edges","kind":"array","semanticType":"edges","unit":"1",
                "rowPorts":[{"path":"/from","kind":"string","semanticType":"node-reference","unit":"1"}]}
        ]);
        let output_declaration=json!([{"path":"/relations","kind":"array","semanticType":"labeled-edges","unit":"1"}]);
        let ins=fields(&input_declaration,false)?;let outs=fields(&output_declaration,true)?;
        let inputs=[
            json!({"nodes":[{"id":"a","label":"A"}],"edges":[{"from":"a","to":"b"}]}),
            json!({"nodes":[{"id":"c","label":"C"},{"id":"d","label":"D"}],"edges":[{"from":"d","to":"x"},{"from":"c","to":"y"}]}),
            json!({"nodes":[{"id":"e","label":"E"}],"edges":[{"from":"e","to":"r"},{"from":"e","to":"s"}]}),
            json!({"nodes":[{"id":"f","label":"F"},{"id":"g","label":"G"},{"id":"h","label":"H"}],
                "edges":[{"from":"f","to":"q"},{"from":"h","to":"m"},{"from":"f","to":"n"},{"from":"z","to":"k"}]})
        ];
        let outputs=[
            json!({"relations":[{"label":"A","destination":"b"}]}),
            json!({"relations":[{"label":"C","destination":"y"},{"label":"D","destination":"x"}]}),
            json!({"relations":[{"label":"E","destination":"r"},{"label":"E","destination":"s"}]}),
            json!({"relations":[{"label":"F","destination":"q"},{"label":"F","destination":"n"},{"label":"H","destination":"m"}]})
        ];
        let names=["fit-a","fit-b","fit-c","selection-a"];
        let samples=(0..4).map(|i|Sample{input:&inputs[i],output:&outputs[i],selection:i==3,id:names[i],root:names[i]}).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:50_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let (body,witness,variable)=structural_law(&outs[0],&ins,&samples,&mut budget)?;
        assert!(variable);assert!(witness["joinAttempts"].as_u64().unwrap_or(0)>0);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body});
        let actual=super::super::execute(&program,&inputs[3],&mut budget,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert_eq!(actual,outputs[3]["relations"]);
        Ok(())
    }
    #[test]
    fn typed_rewrite_removes_only_relations_with_matched_port_on_new_graph()->Result<()>{
        let d=json!([
            {"path":"/edges","kind":"array","semanticType":"edges","unit":"1","rowPorts":[{"path":"/to","kind":"string","semanticType":"node-reference","unit":"1"}]},
            {"path":"/removed","kind":"array","semanticType":"deleted-nodes","unit":"1","rowPorts":[{"path":"/id","kind":"string","semanticType":"node-reference","unit":"1"}]}
        ]);
        let output=json!([{"path":"/remaining","kind":"array","semanticType":"edges","unit":"1"}]);
        let ins=fields(&d,false)?;let outs=fields(&output,true)?;
        let inputs=[
            json!({"edges":[{"from":"a","to":"b"},{"from":"a","to":"c"}],"removed":[{"id":"b"}]}),
            json!({"edges":[{"from":"d","to":"e"},{"from":"f","to":"g"},{"from":"e","to":"h"}],"removed":[{"id":"g"}]}),
            json!({"edges":[{"from":"i","to":"j"},{"from":"k","to":"l"},{"from":"m","to":"n"}],"removed":[{"id":"j"},{"id":"n"}]})
        ];
        let outputs=[
            json!({"remaining":[{"from":"a","to":"c"}]}),
            json!({"remaining":[{"from":"d","to":"e"},{"from":"e","to":"h"}]}),
            json!({"remaining":[{"from":"k","to":"l"}]})
        ];
        let names=["fit-a","fit-b","selection-a"];
        let samples=(0..3).map(|i|Sample{input:&inputs[i],output:&outputs[i],selection:i==2,id:names[i],root:names[i]}).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:100_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let (body,witness,variable)=structural_law(&outs[0],&ins,&samples,&mut budget)?;
        assert!(variable);assert!(witness["graphRewriteAttempts"].as_u64().unwrap_or(0)>0);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body});
        let actual=super::super::execute(&program,&inputs[2],&mut budget,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert_eq!(actual,outputs[2]["remaining"]);Ok(())
    }
    #[test]
    fn controlled_pair_rejects_an_unmeasured_context_change()->Result<()>{
        let declaration=json!([{"path":"/force","kind":"number","semanticType":"force","unit":"N"}]);
        let ins=fields(&declaration,false)?;
        let a=json!({"force":1,"context":"same"});
        let b=json!({"force":2,"context":"same"});
        let confounded=json!({"force":2,"context":"different"});
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let paths=vec![json!("/force")];
        assert_eq!(controlled_input_paths(&a,&b,&paths,&ins,&mut budget)?,vec!["/force".to_owned()]);
        assert!(controlled_input_paths(&a,&confounded,&paths,&ins,&mut budget).is_err());
        Ok(())
    }
    #[test]
    fn signed_measurement_role_extracts_actual_original_observation_and_rejects_literals()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let root="original";let plan="declaration";let source=json!({"root":root,"sha256":root,"rightsReceipt":"granted","groups":["work"],
            "native":{"epistemic":"inferred-from-observed-source","nativeResource":{"descriptor":{"sha256":root}},
                "observations":{"measured":{"value":7}},"perception":{"namespace":"observer","revision":"revision","operation":"measure","receipt":{"actual":true}}}});
        let sources=BTreeMap::from([(root.to_owned(),&source)]);
        let allowed=BTreeSet::from([root.to_owned()]);let mut used=BTreeSet::new();let mut groups=BTreeSet::new();
        let mut bindings=Vec::new();let mut extent=0;
        let mut context=MeasurementContext{sources:&sources,allowed:&allowed,plan_root:plan,work:"work",observation:"row",
            used:&mut used,groups:&mut groups,bindings:&mut bindings,extent:&mut extent,cap:1<<20};
        let selected=measurement_value(&json!({"actual":{"sourceRoot":root,"pointer":"/native/observations/measured/value"}}),"/input",&mut context,&mut b,0)?;
        assert_eq!(selected,json!({"actual":7}));
        assert!(measurement_value(&json!({"actual":99}),"/output",&mut context,&mut b,0).is_err());
        assert!(measurement_value(&json!({"sourceRoot":root,"pointer":"/native/perception/receipt"}),"/output",&mut context,&mut b,0).is_err());
        assert!(measurement_value(&json!({"sourceRoot":"ungranted","pointer":"/native/observations/measured/value"}),"/output",&mut context,&mut b,0).is_err());
        Ok(())
    }
    #[test]
    fn source_measurement_extracts_actual_multimodal_values_without_fabricated_observations()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        assert_eq!(measurement_extract(&json!([3.0,3.0]),&json!({"kind":"rms"}),&mut b)?,json!(3.0));
        assert_eq!(measurement_extract(&json!([true,false,true,false]),&json!({"kind":"mask-fraction"}),&mut b)?,json!(0.5));
        assert_eq!(measurement_extract(&json!([[0,0],[3,4]]),&json!({"kind":"point-distance","left":0,"right":1}),&mut b)?,json!(5.0));
        assert_eq!(measurement_extract(&json!([1,4,9]),&json!({"kind":"difference","left":1,"right":2}),&mut b)?,json!(5.0));
        assert_eq!(measurement_extract(&json!("aé日b"),&json!({"kind":"scalar-range","start":1,"end":3}),&mut b)?,json!("é日"));
        assert_eq!(measurement_extract(&json!([{"id":"b","value":7},{"id":"a","value":9}]),&json!({"kind":"semantic-row","key":"id","identity":"a","field":"value"}),&mut b)?,json!(9));
        assert!(measurement_extract(&json!([1,2]),&json!({"kind":"mean","result":99}),&mut b).is_err());
        assert!(measurement_extract(&json!([{"id":"a","value":1},{"id":"a","value":2}]),&json!({"kind":"semantic-row","key":"id","identity":"a","field":"value"}),&mut b).is_err());
        Ok(())
    }
    #[test]
    fn retained_discovery_grammar_rejects_effects_but_preserves_literal_data()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        check_discovered_term(&json!({"op":"const","value":{"op":"native.invoke","literal":"ordinary source data"}}),&mut b,0)?;
        assert!(check_discovered_term(&json!({"op":"native.invoke","request":{"op":"const","value":{}}}),&mut b,0).is_err());
        assert!(check_discovered_term(&json!({"op":"record","fields":{"bad":{"op":"mechanism.induce"}}}),&mut b,0).is_err());
        Ok(())
    }
    #[test]
    fn dimensionally_typed_product_and_joint_affine_are_discovered_from_fit_only()->Result<()>{
        let unit=|dimensions:Value|json!({"dimensions":dimensions,"scale":{"numerator":1,"denominator":1},"offset":{"numerator":0,"denominator":1}});
        let distance=unit(json!({"length":1}));let speed=unit(json!({"length":1,"time":-1}));let time=unit(json!({"time":1}));
        let source=[json!({}),json!({}),json!({}),json!({}),json!({}),json!({})];
        let samples=source.iter().enumerate().map(|(i,v)|Sample{input:v,output:v,selection:i>=4,id:"measured",root:"work"}).collect::<Vec<_>>();
        let measured=vec![
            MeasuredNumeric{expr:input("/position"),values:vec![0.,3.,1.,4.,8.,-2.],unit:distance.clone()},
            MeasuredNumeric{expr:input("/velocity"),values:vec![1.,2.,4.,3.,5.,-1.],unit:speed},
            MeasuredNumeric{expr:input("/duration"),values:vec![2.,1.,3.,4.,2.,3.],unit:time}
        ];
        let target=vec![2.,5.,13.,16.,18.,-5.];
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(operative::Limits{work:100_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let (terms,_,_)=measured_terms(&measured,&distance,&samples,&mut budget)?;
        assert!(terms.iter().any(|(e,_)|e["operator"]=="mul"));
        let candidates=joint_affine(&target,&samples,&terms,&mut budget)?;
        assert!(candidates.iter().any(|c|c.fit<1e-8&&error(&c.values,&target,&samples,true)<1e-8));
        Ok(())
    }
    #[test]
    fn coupled_trajectory_uses_simultaneous_old_state_and_unseen_rollout()->Result<()>{
        let unit=|dimensions:Value|json!({"dimensions":dimensions,"scale":{"numerator":1,"denominator":1},"offset":{"numerator":0,"denominator":1}});
        let position=unit(json!({"length":1}));let velocity=unit(json!({"length":1,"time":-1}));let duration=unit(json!({"time":1}));
        let inputs_decl=json!([
            {"path":"/p","kind":"number","semanticType":"position","unit":position},
            {"path":"/v","kind":"number","semanticType":"velocity","unit":velocity},
            {"path":"/steps","kind":"array","semanticType":"schedule","unit":"1","rowPorts":[
                {"path":"/dt","kind":"number","semanticType":"duration","unit":duration},
                {"path":"/kick","kind":"number","semanticType":"velocity","unit":velocity}]}
        ]);
        let outputs_decl=json!([{"path":"/trajectory","kind":"array","semanticType":"coupled-trajectory","unit":"1","rowPorts":[
            {"path":"/p","kind":"number","semanticType":"position","unit":position},
            {"path":"/v","kind":"number","semanticType":"velocity","unit":velocity}],
            "temporal":{"schedule":"/steps","states":[{"initial":"/p","state":"/p","tolerance":1e-7},
                {"initial":"/v","state":"/v","tolerance":1e-7}]}}]);
        let ins=fields(&inputs_decl,false)?;let outs=fields(&outputs_decl,true)?;
        let cases=[(1.,2.,vec![(1.,1.),(2.,-1.),(3.,2.)]),(4.,-1.,vec![(2.,2.),(1.,3.),(2.,-2.)]),
            (-3.,4.,vec![(0.5,-1.),(1.5,2.),(2.5,-4.),(1.,0.5)])];
        let mut inputs=Vec::new();let mut outputs=Vec::new();
        for (p,v,steps) in cases{
            let(mut x,mut y)=(p,v);let mut rows=Vec::new();let mut schedule=Vec::new();
            for (dt,kick) in steps{schedule.push(json!({"dt":dt,"kick":kick}));x+=y*dt;y+=kick;rows.push(json!({"p":x,"v":y}));}
            inputs.push(json!({"p":p,"v":v,"steps":schedule}));outputs.push(json!({"trajectory":rows}));
        }
        let names=["fit-a","fit-b","selection-a"];
        let samples=(0..3).map(|i|Sample{input:&inputs[i],output:&outputs[i],selection:i==2,id:names[i],root:names[i]}).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(operative::Limits{work:250_000_000,memory_bytes:128<<20,..Default::default()},&cancel);
        let(body,witness,_)=structural_law(&outs[0],&ins,&samples,&mut budget)?;
        assert_eq!(witness["temporalScope"]["states"].as_array().unwrap().len(),2);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body});
        let actual=super::super::execute(&program,&inputs[2],&mut budget,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert!(measured_match(&outs[0],&outputs[2]["trajectory"],&actual,1.0,&mut budget)?);
        Ok(())
    }
    #[test]
    fn recurrent_transition_is_selected_by_free_rollout_not_teacher_forcing()->Result<()>{
        let input_declaration=json!([
            {"path":"/initial","kind":"number","semanticType":"position","unit":"m"},
            {"path":"/steps","kind":"array","semanticType":"controls","unit":"1",
                "rowPorts":[{"path":"/forceStep","kind":"number","semanticType":"position","unit":"m"},
                    {"path":"/time","kind":"number","semanticType":"time","unit":"s"}]}
        ]);
        let output_declaration=json!([{"path":"/trajectory","kind":"array","semanticType":"position-trajectory","unit":"1",
            "rowPorts":[{"path":"/position","kind":"number","semanticType":"position","unit":"m"}],
            "temporal":{"initial":"/initial","schedule":"/steps","state":"/position","scheduleTime":"/time","tolerance":1e-8}}]);
        let ins=fields(&input_declaration,false)?;let outs=fields(&output_declaration,true)?;
        let inputs=[
            json!({"initial":2,"steps":[{"forceStep":3,"time":1},{"forceStep":4,"time":2}]}),
            json!({"initial":-2,"steps":[{"forceStep":1,"time":1},{"forceStep":-3,"time":2},{"forceStep":2,"time":3}]}),
            json!({"initial":1,"steps":[{"forceStep":-1,"time":1},{"forceStep":1,"time":2},{"forceStep":3,"time":3},{"forceStep":-2,"time":4}]})
        ];
        let outputs=[
            json!({"trajectory":[{"position":5,"time":1},{"position":9,"time":2}]}),
            json!({"trajectory":[{"position":-1,"time":1},{"position":-4,"time":2},{"position":-2,"time":3}]}),
            json!({"trajectory":[{"position":0,"time":1},{"position":1,"time":2},{"position":4,"time":3},{"position":2,"time":4}]})
        ];
        let names=["fit-a","fit-b","selection-a"];
        let samples=(0..3).map(|i|Sample{input:&inputs[i],output:&outputs[i],selection:i==2,id:names[i],root:names[i]}).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:100_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let(body,witness,variable)=structural_law(&outs[0],&ins,&samples,&mut budget)?;
        assert!(variable);assert!(witness["temporalAttempts"].as_u64().unwrap_or(0)>0);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body});
        let actual=super::super::execute(&program,&inputs[2],&mut budget,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert!(measured_match(&outs[0],&outputs[2]["trajectory"],&actual,1.0,&mut budget)?);
        Ok(())
    }

}
