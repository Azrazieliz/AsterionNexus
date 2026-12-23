//! Directional semantic contracts and exact, bounded obligation evaluation.
use super::{digest, Budget};
use crate::Result;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

#[derive(Clone,Copy,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct Rational { pub numerator:i64, pub denominator:u64 }
impl Rational {
    pub fn new(numerator:i64,denominator:u64)->Result<Self> {
        if denominator==0 {return Err("E_TYPE: zero rational denominator".into());}
        let (mut a,mut b)=(numerator.unsigned_abs(),denominator);
        while b!=0 {let r=a%b;a=b;b=r;}
        let g=a.max(1);
        Ok(Self{numerator:i64::try_from(i128::from(numerator)/i128::from(g))?,denominator:denominator/g})
    }
    pub fn validate(&self)->Result<()> {
        if *self!=Self::new(self.numerator,self.denominator)? {return Err("E_ENCODING: unreduced rational".into());}Ok(())
    }
    pub fn compare(&self,other:&Self)->Result<std::cmp::Ordering> {
        self.validate()?;other.validate()?;
        Ok((i128::from(self.numerator)*i128::from(other.denominator))
            .cmp(&(i128::from(other.numerator)*i128::from(self.denominator))))
    }
}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct Interval { pub lower:Option<Rational>,pub upper:Option<Rational> }
impl Interval {
    pub fn validate(&self)->Result<()> {
        if let Some(x)=self.lower {x.validate()?;}if let Some(x)=self.upper {x.validate()?;}
        if let (Some(a),Some(b))=(self.lower,self.upper) {
            if a.compare(&b)?.is_gt() {return Err("E_TYPE: reversed interval".into());}
        }Ok(())
    }
    pub fn contains(&self,other:&Self)->Result<bool> {
        self.validate()?;other.validate()?;
        let lower=match (self.lower,other.lower){(None,_)=>true,(Some(_),None)=>false,(Some(a),Some(b))=>!a.compare(&b)?.is_gt()};
        let upper=match (self.upper,other.upper){(None,_)=>true,(Some(_),None)=>false,(Some(a),Some(b))=>!a.compare(&b)?.is_lt()};
        Ok(lower&&upper)
    }
}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct Axis {pub name:String,pub minimum:u64,pub maximum:u64}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct Unit {
    pub dimensions:BTreeMap<String,i16>,pub scale:Rational,pub offset:Rational,
}
#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct Role {
    pub semantic_id:String,pub native_type:String,pub schema_revision:String,
    pub shape:Vec<Axis>,pub unit:Option<Unit>,pub frame:Option<String>,
    pub orientation:Option<String>,pub range:Interval,pub statuses:BTreeSet<String>,
}
impl Role {
    fn covers(&self,other:&Self)->Result<bool> {
        if self.semantic_id!=other.semantic_id || self.native_type!=other.native_type ||
            self.schema_revision!=other.schema_revision || self.unit!=other.unit ||
            self.frame!=other.frame || self.orientation!=other.orientation ||
            self.shape.len()!=other.shape.len() || !self.range.contains(&other.range)? ||
            !other.statuses.is_subset(&self.statuses) {return Ok(false);}
        for (a,b) in self.shape.iter().zip(&other.shape) {
            if a.minimum>a.maximum || b.minimum>b.maximum || a.name!=b.name ||
                a.minimum>b.minimum || a.maximum<b.maximum {return Ok(false);}
        }
        Ok(true)
    }
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Contract {
    pub id:String,pub version:u32,pub owner_revision:String,
    pub inputs:BTreeMap<String,Role>,pub outputs:BTreeMap<String,Role>,
    pub effects:BTreeSet<String>,pub preconditions:Vec<Value>,pub postconditions:Vec<Value>,
    pub numeric_policy:String,pub fidelity:BTreeMap<String,Interval>,
    pub reference_checks:BTreeSet<String>,pub applicability:String,
}
impl Contract {
    pub fn fingerprint(&self)->Result<String>{digest("contract",&serde_json::to_value(self)?)}
    /// A signed export may retain the original owned representation or the
    /// exact typed serialization emitted by the constructor. Only schema-set
    /// normalization (statuses, effects and reference checks) is introduced;
    /// the ordered predicate vectors, role shapes, numeric policy and owner
    /// revision must still match. The caller has parsed the owned contract.
    pub(crate) fn matches_signed_representation(&self,owned:&Value,signed:&Value)->Result<bool>{
        Ok(signed==owned||*signed==serde_json::to_value(self)?)
    }
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct BindingWitness {
    pub offer:String,pub requirement:String,pub source_revision:String,
    pub evaluator_revision:String,pub applicability:String,pub evidence:BTreeSet<String>,
    pub checks:BTreeSet<String>,pub dependency_fingerprint:String,pub epoch:u64,
    pub signature:String,
}
/// Directional structural admission before independently observed conformance.
/// Passing this check never creates a binding witness or grants execution.
pub fn compatible(offer:&Contract,required:&Contract,allowed_effects:&BTreeSet<String>)->Result<()> {
    if offer.id!=required.id || offer.version!=required.version {
        return Err("E_INCOMPATIBLE: contract requires explicit version/semantic adapter".into());
    }
    if offer.inputs.len()!=required.inputs.len() || offer.outputs.len()!=required.outputs.len() {
        return Err("E_INCOMPATIBLE: contract ports".into());
    }
    for (name,input) in &required.inputs {
        if !offer.inputs.get(name).ok_or("E_INCOMPATIBLE: missing input")?.covers(input)? {
            return Err(format!("E_INCOMPATIBLE: input meaning/range {name}").into());
        }
    }
    for (name,output) in &required.outputs {
        if !output.covers(offer.outputs.get(name).ok_or("E_INCOMPATIBLE: missing output")?)? {
            return Err(format!("E_INCOMPATIBLE: output guarantee {name}").into());
        }
    }
    if !offer.effects.is_subset(allowed_effects) || !offer.effects.is_subset(&required.effects) ||
        offer.numeric_policy!=required.numeric_policy {return Err("E_INCOMPATIBLE: effects/numeric policy".into());}
    for (name,range) in &required.fidelity {
        if !range.contains(offer.fidelity.get(name).ok_or("E_INCOMPATIBLE: missing fidelity")?)? {
            return Err("E_INCOMPATIBLE: output fidelity".into());
        }
    }
    Ok(())
}
pub fn bind(offer:&Contract,required:&Contract,allowed_effects:&BTreeSet<String>,
            witness:&BindingWitness,dependency_fingerprint:&str,epoch:u64,
            verify:impl FnOnce(&BindingWitness)->Result<()>)->Result<Value> {
    compatible(offer,required,allowed_effects)?;
    // Richer logical preconditions cannot be assumed equivalent on type match.
    // The pinned independent witness covers the actual bound applicability.
    if witness.offer!=offer.fingerprint()? || witness.requirement!=required.fingerprint()? ||
        witness.source_revision!=offer.owner_revision || witness.epoch!=epoch ||
        witness.dependency_fingerprint!=dependency_fingerprint ||
        witness.applicability!=required.applicability || witness.evidence.is_empty() ||
        !required.reference_checks.is_subset(&witness.checks) {
        return Err("E_STALE: missing or invalidated conformance witness".into());
    }
    verify(witness)?;
    Ok(json!({"offer":witness.offer,"requirement":witness.requirement,
        "sourceRevision":offer.owner_revision,"applicability":witness.applicability,
        "effects":offer.effects,"evaluator":witness.evaluator_revision,"evidence":witness.evidence}))
}

#[derive(Clone,Copy,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(rename_all="snake_case")]
pub enum Truth {True,False,Unknown}
fn observed(value:&Value)->bool {
    !value.is_null() && !value.get("status").and_then(Value::as_str).is_some_and(|s|
        matches!(s,"unknown"|"missing_evidence"|"unavailable_source"|"not_visible"|"occluded"|"unsupported"|"inapplicable"|"alternatives"|"conflict"))
}
fn operand<'a>(term:&'a Value,state:&'a Value)->Result<&'a Value> {
    if let Some(path)=term.get("path") {
        let path=path.as_str().ok_or("E_TYPE: predicate pointer")?;
        if !path.is_empty()&&!path.starts_with('/') {return Err("E_TYPE: non-pointer predicate path".into());}
        Ok(state.pointer(path).unwrap_or(&Value::Null))
    }else if let Some(literal)=term.get("literal") {Ok(literal)}
    else {Ok(term)}
}
fn number_compare(a:&Value,b:&Value)->Result<Option<std::cmp::Ordering>> {
    if a.is_object()&&a.get("numerator").is_some() && b.is_object()&&b.get("numerator").is_some() {
        let a:Rational=serde_json::from_value(a.clone())?;let b:Rational=serde_json::from_value(b.clone())?;
        return Ok(Some(a.compare(&b)?));
    }
    if let (Some(a),Some(b))=(a.as_i64(),b.as_i64()){return Ok(Some(a.cmp(&b)));}
    if let (Some(a),Some(b))=(a.as_u64(),b.as_u64()){return Ok(Some(a.cmp(&b)));}
    if let (Some(a),Some(b))=(a.as_i64(),b.as_u64()){return Ok(Some(i128::from(a).cmp(&i128::from(b))));}
    if let (Some(a),Some(b))=(a.as_u64(),b.as_i64()){return Ok(Some(i128::from(a).cmp(&i128::from(b))));}
    // IEEE comparisons apply only when both sides explicitly use the same
    // floating representation; mixed wide-integer rounding is not permitted.
    if a.as_number().is_some_and(|n|n.is_f64())&&b.as_number().is_some_and(|n|n.is_f64()) {
        return Ok(a.as_f64().and_then(|a|b.as_f64().and_then(|b|a.partial_cmp(&b))));
    }
    Ok(None)
}
/// Explicit ordering of represented real numbers, without converting a wide
/// integer to binary64 or forcing a subnormal into the bounded Rational type.
/// Equality of typed native values remains a separate canonical-byte predicate.
pub(crate) fn exact_real_compare(a:&Value,b:&Value)->Result<Option<std::cmp::Ordering>>{
    use std::cmp::Ordering;
    struct Real{negative:bool,numerator:u128,denominator:u128,exponent:i32}
    fn parts(value:&Value)->Result<Option<Real>>{
        if value.is_object()&&value.get("numerator").is_some(){
            let fields=value.as_object().ok_or("E_TYPE: native rational object")?;
            if fields.len()!=2{return Err("E_TYPE: exact rational requires only numerator and denominator".into());}
            let rational=Rational{numerator:value["numerator"].as_i64().ok_or("E_TYPE: exact rational numerator")?,
                denominator:value["denominator"].as_u64().ok_or("E_TYPE: exact rational denominator")?};
            rational.validate()?;
            return Ok(Some(Real{negative:rational.numerator<0,numerator:rational.numerator.unsigned_abs()as u128,
                denominator:rational.denominator as u128,exponent:0}));
        }
        if let Some(value)=value.as_i64(){return Ok(Some(Real{negative:value<0,numerator:value.unsigned_abs()as u128,denominator:1,exponent:0}));}
        if let Some(value)=value.as_u64(){return Ok(Some(Real{negative:false,numerator:value as u128,denominator:1,exponent:0}));}
        if !value.as_number().is_some_and(|number|number.is_f64()){return Ok(None);}
        let value=value.as_f64().filter(|value|value.is_finite()).ok_or("E_NUMERIC: finite exact-real operand")?;
        let bits=value.to_bits();let exponent=((bits>>52)&0x7ff)as i32;let fraction=bits&((1u64<<52)-1);
        let(significand,exponent)=if exponent==0{(fraction,-1074)}else{(fraction|(1u64<<52),exponent-1023-52)};
        Ok(Some(Real{negative:bits>>63!=0&&significand!=0,numerator:significand as u128,denominator:1,exponent}))
    }
    let(Some(a),Some(b))=(parts(a)?,parts(b)?)else{return Ok(None);};
    if a.negative!=b.negative{return Ok(Some(if a.negative{Ordering::Less}else{Ordering::Greater}));}
    let left=a.numerator.checked_mul(b.denominator).ok_or("E_NUMERIC: exact-real cross product")?;
    let right=b.numerator.checked_mul(a.denominator).ok_or("E_NUMERIC: exact-real cross product")?;
    let order=if left==0||right==0{left.cmp(&right)}else{
        let left_bits=128-left.leading_zeros()as i32;let right_bits=128-right.leading_zeros()as i32;
        let order=(left_bits+a.exponent).cmp(&(right_bits+b.exponent));
        if order!=Ordering::Equal{order}
        else if a.exponent>=b.exponent{left.checked_shl((a.exponent-b.exponent)as u32).ok_or("E_NUMERIC: exact-real alignment")?.cmp(&right)}
        else{left.cmp(&right.checked_shl((b.exponent-a.exponent)as u32).ok_or("E_NUMERIC: exact-real alignment")?)}
    };
    Ok(Some(if a.negative{order.reverse()}else{order}))
}
pub fn predicate(expression:&Value,state:&Value,budget:&mut Budget<'_>)->Result<Truth> {
    fn eval(e:&Value,s:&Value,b:&mut Budget<'_>,depth:u32)->Result<Truth> {
        b.charge(1,0)?;
        if depth>b.limits.depth {return Err("E_LIMIT: predicate depth".into());}
        if let Some(v)=e.as_bool(){return Ok(if v{Truth::True}else{Truth::False});}
        let op=e["op"].as_str().ok_or("E_TYPE: predicate operator")?;
        match op {
            "and"|"or" => {
                let mut unknown=false;
                for term in e["terms"].as_array().ok_or("E_TYPE: predicate terms")? {
                    match eval(term,s,b,depth+1)? {
                        Truth::False if op=="and"=>return Ok(Truth::False),
                        Truth::True if op=="or"=>return Ok(Truth::True),
                        Truth::Unknown=>unknown=true,_=>{},
                    }
                }
                Ok(if unknown{Truth::Unknown}else if op=="and"{Truth::True}else{Truth::False})
            }
            "not"=>Ok(match eval(&e["term"],s,b,depth+1)?{Truth::True=>Truth::False,Truth::False=>Truth::True,Truth::Unknown=>Truth::Unknown}),
            "present"=>Ok(if observed(operand(&e["value"],s)?){Truth::True}else{Truth::Unknown}),
            "all"|"any"=>{
                let values=operand(&e["values"],s)?;
                let Some(values)=values.as_array() else{return Ok(Truth::Unknown);};
                let mut unknown=false;
                for value in values {
                    match eval(&e["predicate"],value,b,depth+1)? {
                        Truth::False if op=="all"=>return Ok(Truth::False),
                        Truth::True if op=="any"=>return Ok(Truth::True),
                        Truth::Unknown=>unknown=true,_=>{},
                    }
                }
                Ok(if unknown{Truth::Unknown}else if op=="all"{Truth::True}else{Truth::False})
            }
            "eq"|"ne"|"lt"|"le"|"gt"|"ge"|"in"=>{
                let a=operand(&e["left"],s)?;let c=operand(&e["right"],s)?;
                if !observed(a)||!observed(c){return Ok(Truth::Unknown);}
                let result=match op {
                    "eq"=>super::canonical(a)?==super::canonical(c)?,
                    "ne"=>super::canonical(a)?!=super::canonical(c)?,
                    "in"=>c.as_array().ok_or("E_TYPE: membership set")?.contains(a),
                    _=>{let Some(order)=number_compare(a,c)? else{return Ok(Truth::Unknown);};
                        match op{"lt"=>order.is_lt(),"le"=>!order.is_gt(),"gt"=>order.is_gt(),_=>!order.is_lt()}},
                };
                Ok(if result{Truth::True}else{Truth::False})
            }
            _=>Err("E_UNSUPPORTED: exact predicate".into()),
        }
    }
    eval(expression,state,budget,0)
}
pub fn require_all(predicates:&[Value],state:&Value,budget:&mut Budget<'_>)->Result<()> {
    for (i,p) in predicates.iter().enumerate(){
        match predicate(p,state,budget)? {
            Truth::True=>{},Truth::False=>return Err(format!("E_CONSTRAINT: mandatory predicate {i}").into()),
            Truth::Unknown=>return Err(format!("E_INDETERMINATE: mandatory predicate {i}").into()),
        }
    }Ok(())
}

#[cfg(test)]
mod signed_contract_representation_regressions {
    use super::*;
    #[test]
    fn signed_constructor_sets_do_not_change_owned_contract_authority()->Result<()> {
        let role=json!({"semantic_id":"native:input","native_type":"native:number","schema_revision":"native/1",
            "shape":[],"unit":null,"frame":null,"orientation":null,"range":{"lower":null,"upper":null},
            "statuses":["known","unknown","conflicted","inapplicable"]});
        let raw=json!({"id":"native:law","version":1,"owner_revision":"self","inputs":{"x":role},"outputs":{},
            "effects":["z","a"],"preconditions":[true,false],"postconditions":[],"numeric_policy":"strict-reference-v1",
            "fidelity":{},"reference_checks":["z","a"],"applicability":"owned-law"});
        let owned:Contract=serde_json::from_value(raw.clone())?;
        let canonical=serde_json::to_value(&owned)?;
        assert_ne!(canonical,raw);
        assert!(owned.matches_signed_representation(&raw,&raw)?);
        assert!(owned.matches_signed_representation(&raw,&canonical)?);
        let mut modified=canonical.clone();modified["effects"]=json!(["a"]);
        assert!(!owned.matches_signed_representation(&raw,&modified)?);
        modified=canonical.clone();modified["preconditions"]=json!([false,true]);
        assert!(!owned.matches_signed_representation(&raw,&modified)?);
        modified=canonical.clone();modified["inputs"]["x"]["statuses"]=json!(["known"]);
        assert!(!owned.matches_signed_representation(&raw,&modified)?);
        modified=canonical.clone();modified["owner_revision"]=json!("foreign");
        assert!(!owned.matches_signed_representation(&raw,&modified)?);
        Ok(())
    }
}
