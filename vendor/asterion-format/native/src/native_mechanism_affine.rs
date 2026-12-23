//! Bounded affine hypothesis family for E09's ordinary measured induction.
//! The contract declares roles and units, never the successful answer. We
//! compare actual construction/selection replays of a simple residual step
//! against an inverse-cost coupled solve, and emit the existing pure ABI AST
//! only when the former is falsified and the latter survives observation.
use super::{Field,Sample,ar,constant,input,numeric,typed};
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeMap;

const INITIAL:&str="asterion:affine-projection/initial";
const WEIGHTS:&str="asterion:affine-projection/diagonal-weights";
const DENSE_WEIGHTS:&str="asterion:affine-projection/weight-matrix";
const RELATIONS:&str="asterion:affine-projection/relations";
const RHS:&str="asterion:affine-projection/right-hand";
const PROJECTED:&str="asterion:affine-projection/projected-coordinate";
const MULTIPLIER:&str="asterion:affine-projection/multiplier";
pub(super) const GUARD:&str="owned-affine-projection-positive-weight-and-shape";
pub(super) const RANK_GUARD:&str="owned-affine-projection-conflict-or-unresolved-rank";

fn variable(name:&str)->Value{json!({"op":"var","name":name})}
fn index(value:Value,i:usize)->Value{json!({"op":"get","value":value,"path":format!("/{i}")})}
fn array(items:Vec<Value>)->Value{json!({"op":"array","items":items})}
fn binding(name:&str,value:Value)->Value{json!({"name":name,"value":value})}
fn binary(op:&str,a:Value,z:Value)->Value{ar(op,vec![a,z])}
fn compare(op:&str,a:Value,z:Value)->Value{json!({"op":"compare","operator":op,"args":[a,z]})}
fn length(name:&str,n:usize)->Value{
    compare("eq",json!({"op":"length","value":variable(name)}),constant(json!(n)))
}
fn dot(a:Vec<Value>,b:Vec<Value>)->Value{
    ar("add",a.into_iter().zip(b).map(|(x,z)|binary("mul",x,z)).collect())
}
fn at(name:&str,i:usize)->Value{index(variable(name),i)}
fn row(name:&str,i:usize,n:usize)->Vec<Value>{
    (0..n).map(|j|index(at(name,i),j)).collect()
}
#[derive(Copy,Clone)]
enum Form{Residual,Schur,RankAware}
fn expression(paths:[&str;4],n:usize,m:usize,coordinate:usize,dual:bool,form:Form,dense:bool)->Value{
    let weighted=!matches!(form,Form::Residual);
    let bindings=vec![binding("affineX",input(paths[0])),binding("affineW",input(paths[1])),
        binding("affineA",input(paths[2])),binding("affineB",input(paths[3]))];
    let mut guards=vec![length("affineX",n),length("affineW",n),length("affineA",m),length("affineB",m)];
    guards.extend((0..m).map(|i|compare("eq",json!({"op":"length","value":at("affineA",i)}),constant(json!(n)))));
    if !dense{guards.extend((0..n).map(|j|compare("gt",at("affineW",j),constant(json!(0.0)))));}
    else{guards.extend((0..n).map(|j|compare("eq",json!({"op":"length","value":at("affineW",j)}),constant(json!(n)))));}
    let residual=array((0..m).map(|i|binary("sub",
        dot(row("affineA",i,n),(0..n).map(|j|at("affineX",j)).collect()),at("affineB",i))).collect());
    let mut construction=vec![binding("affineResidual",residual)];
    if matches!(form,Form::RankAware){
        let rows=if dense{variable("affineA")}else{array((0..m).map(|i|array((0..n).map(|j|
            binary("div",index(at("affineA",i),j),ar("sqrt",vec![at("affineW",j)]))).collect())).collect())};
        let mut operation=json!({"op":"linear.rowProjection","rows":rows,
            "right":variable("affineResidual"),"rankTolerance":1e-10,"residualTolerance":1e-12});
        if dense{operation["weightMatrix"]=variable("affineW");}
        construction.push(binding("affineRank",operation));
    }else if weighted{
        let schur=array((0..m).map(|i|array((0..m).map(|k|{
            let inverse_weighted=(0..n).map(|j|binary("div",index(at("affineA",k),j),at("affineW",j))).collect();
            dot(row("affineA",i,n),inverse_weighted)
        }).collect())).collect());
        construction.push(binding("affineDual",json!({"op":"linear.solve","matrix":schur,
            "right":variable("affineResidual"),"pivotTolerance":1e-10})));
    }
    let solved=if weighted{"affineDual"}else{"affineResidual"};
    let answer=if matches!(form,Form::RankAware){
        let select=|path:&str|json!({"op":"get","value":variable("affineRank"),"path":path});
        let z=if dual{index(select("/multipliers"),coordinate)}else{
            let shift=index(select("/solution"),coordinate);
            let original_units=if dense{shift}else{binary("div",shift,ar("sqrt",vec![at("affineW",coordinate)]))};
            binary("sub",at("affineX",coordinate),original_units)
        };
        json!({"op":"assert","condition":compare("eq",select("/state"),constant(json!("solved"))),"code":RANK_GUARD,"value":z})
    }else if dual{at(solved,coordinate)}else{
        let shift=dot((0..m).map(|i|index(at("affineA",i),coordinate)).collect(),
            (0..m).map(|i|at(solved,i)).collect());
        binary("sub",at("affineX",coordinate),if weighted{binary("div",shift,at("affineW",coordinate))}else{shift})
    };
    json!({"op":"let","bindings":bindings,"body":{"op":"assert","condition":{"op":"and","items":guards},
        "code":GUARD,"value":{"op":"let","bindings":construction,"body":answer}}})
}
fn port<'a,'b>(ins:&'b[Field<'a>],semantic:&str)->Result<&'b Field<'a>>{
    let mut fields=ins.iter().filter(|x|x.semantic==semantic);
    let role=fields.next().ok_or("E_EVIDENCE: missing measured typed affine role")?;
    if role.kind!="array"||fields.next().is_some(){return Err("E_EVIDENCE: ambiguous measured typed affine role".into());}
    Ok(role)
}
fn width(v:&Value,maximum:usize)->Result<usize>{
    v.as_array().map(Vec::len).filter(|n|(1..=maximum).contains(n))
        .ok_or_else(||"E_EVIDENCE: actual affine role extent is outside the bounded search".into())
}
fn program(body:&Value)->Value{
    json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body})
}
fn predict(program:&Value,sample:&Sample<'_>,budget:&mut Budget<'_>)->Result<f64>{
    let value=super::super::execute(program,sample.input,budget,&mut |_,_,_,_|Err("E_EFFECT: pure affine discovery cannot invoke a host".into()))?;
    numeric(&value)
}
fn guarded_prediction(program:&Value,sample:&Sample<'_>,budget:&mut Budget<'_>)->Result<Option<f64>>{
    match predict(program,sample,budget){
        Ok(value)=>Ok(Some(value)),
        Err(error) if super::super::owned_predicate_marker(error.as_ref())==Some(RANK_GUARD)||
            error.to_string().starts_with("E_NUMERIC: linear.solve singular")||
            error.to_string().starts_with("E_NUMERIC: linear.solve ill-conditioned")=>Ok(None),
        Err(error)=>Err(error)
    }
}
pub(super) fn hypothesis(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],budget:&mut Budget<'_>)->Result<Option<(Value,Value,bool)>>{
    if !matches!(out.semantic,PROJECTED|MULTIPLIER){return Ok(None);}
    if out.kind!="number"||samples.is_empty(){return Err("E_EVIDENCE: bounded numerical affine output scope".into());}
    let dense=ins.iter().any(|field|field.semantic==DENSE_WEIGHTS);
    if dense&&ins.iter().any(|field|field.semantic==WEIGHTS){
        return Err("E_EVIDENCE: an affine measurement cannot mix diagonal and dense weight authority".into());
    }
    let roles=[port(ins,INITIAL)?,port(ins,if dense{DENSE_WEIGHTS}else{WEIGHTS})?,port(ins,RELATIONS)?,port(ins,RHS)?];
    let dual=out.semantic==MULTIPLIER;
    if roles[0].unit!=out.unit||roles[3].unit!=out.unit||roles[1].unit!=&json!("1")||roles[2].unit!=&json!("1"){
        return Err("E_EVIDENCE: measured affine coefficient and cost roles must be dimensionless with common physical position units".into());
    }
    let coordinate=out.path.rsplit_once('/').and_then(|(parent,slot)|
        slot.parse::<usize>().ok().filter(|i|!parent.is_empty()&&i.to_string()==slot))
        .ok_or("E_EVIDENCE: typed affine coordinate must name an exact output array slot")?;
    let first=&samples[0];
    let n=width(typed(first.input,roles[0])?,12)?;
    let m=width(typed(first.input,roles[2])?,8)?;
    if coordinate>=(if dual{m}else{n}){return Err("E_EVIDENCE: observed affine quantity outside its measured axes".into());}
    let paths=roles.map(|f|f.path);
    let extent=m.checked_mul(m).and_then(|r|r.checked_mul(n)).ok_or("E_LIMIT: bounded affine expression size")?;
    let construction=(extent as u64).checked_mul(8192).and_then(|v|v.checked_add(256<<10)).ok_or("E_LIMIT: affine search workspace")?;
    if construction>budget.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: three admitted coupled affine hypotheses".into());}
    budget.charge((extent as u64).checked_mul(128).ok_or("E_LIMIT: affine term construction")?,0)?;
    let weighted=(!dense).then(||expression(paths,n,m,coordinate,dual,Form::Schur,false));
    let rank_aware=expression(paths,n,m,coordinate,dual,Form::RankAware,dense);
    let weighted_program=weighted.as_ref().map(program);
    let rank_program=program(&rank_aware);
    let simple=program(&expression(paths,n,m,coordinate,dual,Form::Residual,dense));
    let mut schur_survives=!dense;
    let mut rank_survives=true;
    let mut withheld_rank_needed=false;
    let mut measured=Vec::new();
    let mut fitted=None;
    let mut varied=false;
    let mut falsified_simple=false;
    let mut first_weights=None;
    let mut changed_weights=false;
    for sample in samples{
        budget.check()?;
        let initial=typed(sample.input,roles[0])?;
        let weights=typed(sample.input,roles[1])?;
        let relations=typed(sample.input,roles[2])?;
        let rhs=typed(sample.input,roles[3])?;
        if width(initial,12)?!=n||width(weights,12)?!=n||width(relations,8)?!=m||width(rhs,8)?!=m||
            relations.as_array().ok_or("E_EVIDENCE: typed affine matrix")?.iter().any(|r|r.as_array().is_none_or(|a|a.len()!=n)){
            return Err("E_EVIDENCE: affine dimensions changed between actual measured works".into());
        }
        let target=numeric(typed(sample.output,out)?)?;
        let schur=weighted_program.as_ref().map(|plan|guarded_prediction(plan,sample,budget)).transpose()?.flatten()
            .map(|x|(x-target).abs());
        let rank=guarded_prediction(&rank_program,sample,budget)?.map(|x|(x-target).abs());
        let penalty=predict(&simple,sample,budget)?;
        schur_survives&=schur.is_some_and(|error|error<=out.tolerance);
        rank_survives&=rank.is_some_and(|error|error<=out.tolerance);
        if sample.selection{
            falsified_simple|=(penalty-target).abs()>out.tolerance;
            withheld_rank_needed|=!dense&&schur.is_none_or(|error|error>out.tolerance)&&rank.is_some_and(|error|error<=out.tolerance);
        }else{
            if let Some(prior)=fitted{varied|=prior!=target;}else{fitted=Some(target);}
            if let Some(prior)=first_weights{changed_weights|=prior!=weights;}else{first_weights=Some(weights);}
        }
        measured.push(json!({"observation":sample.id,"root":sample.root,"partition":if sample.selection{"selection"}else{"fit"},
            "actual":target,"coupledError":schur,"rankAwareError":rank,"uncoupledError":(penalty-target).abs()}));
    }
    if !varied||!changed_weights||!falsified_simple{
        return Err("E_UNIDENTIFIED: observed affine works did not distinguish weighted coupling from the simpler penalty law".into());
    }
    let (selected,body)=if dense&&rank_survives{("dense-inverse-cost-rank-aware-row-basis",rank_aware)}
        else if schur_survives{("inverse-cost-coupled-schur",weighted.ok_or("E_INTEGRITY: exact measured Schur body")?)}
        else if rank_survives&&withheld_rank_needed{("inverse-cost-rank-aware-row-basis",rank_aware)}
        else{return Err("E_FALSIFIED: no guarded coupled affine law survives separated actual observations".into());};
    let witness=json!({"field":out.path,"role":out.semantic,"grammar":"weighted-affine-kkt",
        "hypotheses":if dense{vec!["unweighted-residual-step","dense-inverse-cost-rank-aware-row-basis"]}
            else{vec!["unweighted-residual-step","inverse-cost-coupled-schur","inverse-cost-rank-aware-row-basis"]},
        "selected":selected,"weightShape":if dense{"dense-symmetric"}else{"positive-diagonal"},
        "simpleHypothesisFalsifiedOnSelection":true,"rankAlternativeDistinguishedOnSelection":withheld_rank_needed,
        "independentOperativeAcceptanceRequired":true,"positionAxes":n,"relationAxes":m,"results":measured});
    super::super::value_bytes(&witness,budget.limits.memory_bytes/4,0)?;
    Ok(Some((body,witness,true)))
}

pub(super) fn share<'a>(outputs:&[Field<'a>],laws:&BTreeMap<String,Value>,budget:&mut Budget<'_>)->Result<Option<(BTreeMap<String,Value>,Value)>>{
    let scoped=|f:&Field<'_>|matches!(f.semantic,PROJECTED|MULTIPLIER);
    if !outputs.iter().any(scoped){return Ok(None);}
    if !outputs.iter().all(scoped){
        return Err("E_EVIDENCE: exact affine operative closure must contain only its declared coupled quantities".into());
    }
    let mut shell=None;
    let mut inner=BTreeMap::new();
    for field in outputs{
        budget.check()?;
        let original=laws.get(field.path).ok_or("E_INTEGRITY: missing actual affine expression")?;
        let extent=super::super::value_bytes(original,budget.limits.memory_bytes/8,0)?;
        budget.charge(extent.div_ceil(16)+1,0)?;
        let mut candidate=original.clone();
        let body=candidate.pointer_mut("/body/value/body").ok_or("E_INTEGRITY: missing pure joint affine scope")?.take();
        if shell.as_ref().is_some_and(|prior|prior!=&candidate){
            return Err("E_EVIDENCE: separately observed affine quantities do not bind one shared coupled solve".into());
        }
        if shell.is_none(){shell=Some(candidate);}
        inner.insert(field.path.to_owned(),body);
    }
    Ok(Some((inner,shell.ok_or("E_INTEGRITY: exact joint affine expressions")?)))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn separated_rank_observations_select_one_shared_guarded_operator(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let ins_decl=json!([{"path":"/x","kind":"array","semanticType":INITIAL,"unit":"m"},
            {"path":"/w","kind":"array","semanticType":WEIGHTS,"unit":"1"},
            {"path":"/a","kind":"array","semanticType":RELATIONS,"unit":"1"},
            {"path":"/b","kind":"array","semanticType":RHS,"unit":"m"}]);
        let outs_decl=json!([{"path":"/z/0","kind":"number","semanticType":PROJECTED,"unit":"m","tolerance":1e-10},
            {"path":"/z/1","kind":"number","semanticType":PROJECTED,"unit":"m","tolerance":1e-10}]);
        let ins=super::super::fields(&ins_decl,false).unwrap();
        let outs=super::super::fields(&outs_decl,true).unwrap();
        let cases=[
            (json!({"x":[0.0,0.0],"w":[4.,1.],"a":[[1.,0.],[0.,1.]],"b":[0.1,0.2]}),json!({"z":[0.1,0.2]}),"fit-one",false),
            (json!({"x":[0.2,0.3],"w":[1.,2.],"a":[[1.,0.],[0.,1.]],"b":[0.4,0.6]}),json!({"z":[0.4,0.6]}),"fit-two",false),
            (json!({"x":[0.4,0.0],"w":[2.,1.],"a":[[1.,0.],[0.,1.]],"b":[0.2,0.8]}),json!({"z":[0.2,0.8]}),"fit-three",false),
            (json!({"x":[0.03,0.01],"w":[4.,1.],"a":[[1.,-1.],[2.,-2.]],"b":[0.01,0.02]}),json!({"z":[0.028,0.018]}),"selection-one",true),
            (json!({"x":[0.05,0.02],"w":[1.,3.],"a":[[1.,-1.],[-1.,1.]],"b":[0.01,-0.01]}),json!({"z":[0.035,0.025]}),"selection-two",true),
        ];
        let samples=cases.iter().map(|(input,output,id,selection)|Sample{input,output,id:*id,root:*id,selection:*selection}).collect::<Vec<_>>();
        let mut laws=BTreeMap::new();
        for field in &outs{
            let(body,witness,_)=hypothesis(field,&ins,&samples,&mut budget).unwrap().unwrap();
            assert_eq!(witness["selected"],"inverse-cost-rank-aware-row-basis");
            assert_eq!(witness["rankAlternativeDistinguishedOnSelection"],true);
            laws.insert(field.path.to_owned(),body);
        }
        let (coordinates,joint)=share(&outs,&laws,&mut budget).unwrap().unwrap();
        assert_eq!(coordinates.len(),2);
        assert!(joint.pointer("/body/value/body").unwrap().is_null());
        assert_eq!(joint.to_string().matches("linear.rowProjection").count(),1);
    }

    #[test]
    fn affine_hypothesis_is_pure_weighted_coupled_algebra_with_a_real_guard(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let weighted=program(&expression(["/x","/w","/axis","/right"],3,2,0,false,Form::Schur,false));
        let input=json!({"x":[0.,0.,0.],"w":[4.,1.,2.],"axis":[[1.,1.,0.],[0.,1.,1.]],"right":[2.,2.]});
        let run=|value:&Value,budget:&mut Budget<'_>|super::super::super::execute(&weighted,value,budget,
            &mut |_,_,_,_|Err("E_EFFECT: an affinely synthesized pure operation called a host".into()));
        let actual=run(&input,&mut budget).unwrap().as_f64().unwrap();
        assert!((actual-2./7.).abs()<1e-12);
        let mut wrong=input;
        wrong["w"][0]=json!(0.0);
        let failure=run(&wrong,&mut budget).unwrap_err();
        assert_eq!(super::super::super::owned_predicate_marker(failure.as_ref()),Some(GUARD));
    }
}
