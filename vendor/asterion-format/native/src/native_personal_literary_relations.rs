//! Compact relationship observations for the personal Knowledge authority.
//! Only the agreed, independently literal-checked claims from the selected
//! acquired Writing parser enter. Book-scoped opaque entity/scope/speaker
//! keys preserve exact recurrence, not alias/coreference guesses or text.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeMap;

fn exact_sha(s:&str)->bool{
    s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||matches!(b,b'a'..=b'f'))
}
fn key(book:&str,domain:&str,fields:&[&str])->String{
    let mut hash=Sha256::new();
    for field in [domain,book].into_iter().chain(fields.iter().copied()){
        hash.update((field.len() as u64).to_le_bytes());
        hash.update(field.as_bytes());
    }
    format!("{:x}",hash.finalize())
}
#[derive(Clone,Debug,Eq,PartialEq,Ord,PartialOrd)]
struct Pattern{
    predicate:String,roles:Vec<String>,entities:Vec<Option<String>>,
    commitment:String,negative:bool,scope:Option<String>,speaker:Option<String>,
}
pub(super) fn profile(book:&str,compact:Option<&Value>,charge:&mut impl FnMut(u64)->Result<()>)->Result<Vec<Value>>{
    if !exact_sha(book){return Err("E_INTEGRITY: exact original book pin required for relationship observations".into())}
    let mut counts=BTreeMap::<Pattern,u64>::new();
    if let Some(compact)=compact{
        if compact["schema"]!="asterion.writing-narrative-observation/1"||
            compact["canonicalWrite"]!=false||compact["independentAcceptance"]!=false{
            return Err("E_INTEGRITY: exact noncanonical literary observations required".into())
        }
        let claims=compact["claims"].as_array().ok_or("E_TYPE: actual literary claims")?;
        for claim in claims{
            charge(1)?;
            let span=claim["spanSha256"].as_str().filter(|v|exact_sha(v)).ok_or("E_INTEGRITY: exact literary claim span")?;
            charge(span.len() as u64)?;
            let atom=&claim["atom"];
            let predicate=atom["predicate"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual literary predicate")?;
            let args=atom["arguments"].as_array().ok_or("E_TYPE: actual literary arguments")?;
            let commitment=claim["commitment"].as_str().filter(|v|matches!(*v,"asserted"|"quoted"|"hypothetical"))
                .ok_or("E_TYPE: actual literary commitment")?;
            let negative=atom["negative"].as_bool().ok_or("E_TYPE: actual literary polarity")?;
            charge(predicate.len() as u64+commitment.len() as u64)?;
            let mut roles=Vec::with_capacity(args.len());
            let mut entities=Vec::with_capacity(args.len());
            for arg in args{
                let role=arg["type"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual literary argument role")?;
                charge(role.len() as u64+1)?;
                roles.push(role.to_owned());
                // Nonentity literals and claim references are not recoverable
                // identities; preserve their argument position as unknown.
                let entity=arg["entity"].as_str().filter(|v|!v.is_empty());
                if let Some(v)=entity{charge(v.len() as u64)?;}
                entities.push(entity.map(|v|key(book,"asterion.personal-literary-entity/1",&[role,v])));
            }
            let scope=atom["scope"].as_str().filter(|v|!v.is_empty());
            if let Some(v)=scope{charge(v.len() as u64)?;}
            let speaker=claim["speaker"].as_str().filter(|v|!v.is_empty());
            if (commitment=="quoted")!=speaker.is_some(){
                return Err("E_INTEGRITY: actual literary speaker/commitment mismatch".into())
            }
            if let Some(v)=speaker{charge(v.len() as u64)?;}
            let item=Pattern{predicate:predicate.to_owned(),roles,entities,commitment:commitment.to_owned(),negative,
                scope:scope.map(|v|key(book,"asterion.personal-literary-scope/1",&[v])),
                speaker:speaker.map(|v|key(book,"asterion.personal-literary-speaker/1",&[v]))};
            let count=counts.entry(item).or_default();
            *count=count.checked_add(1).ok_or("E_LIMIT: literary relationship count")?;
        }
    }
    Ok(counts.into_iter().map(|(p,count)|json!({
        "predicate":p.predicate,"argumentRoles":p.roles,"entities":p.entities,
        "commitment":p.commitment,"negative":p.negative,"scopeDigest":p.scope,"speakerDigest":p.speaker,"count":count
    })).collect())
}

#[cfg(test)]
mod tests{
    use super::*;
    fn claim(entity:&str,scope:&str,quoted:bool)->Value{
        json!({"spanSha256":"a".repeat(64),"atom":{"predicate":"relation","scope":scope,"negative":false,
          "arguments":[{"entity":entity,"type":"character"},{"literal":"private literal","type":"object"}]},
          "commitment":if quoted{"quoted"}else{"asserted"},"speaker":if quoted{json!(entity)}else{Value::Null}})
    }
    fn checked(claims:Vec<Value>)->Value{
        json!({"schema":"asterion.writing-narrative-observation/1","canonicalWrite":false,"independentAcceptance":false,"claims":claims})
    }
    #[test]fn exact_source_scoped_recurring_entities_are_not_plaintext_or_guessed(){
        let a=checked(vec![claim("private identity","scene A",false),claim("private identity","scene A",false)]);
        let b=checked(vec![claim("private identity","scene B",true)]);
        let x=profile(&"1".repeat(64),Some(&a),&mut |_|Ok(())).unwrap();
        let y=profile(&"1".repeat(64),Some(&b),&mut |_|Ok(())).unwrap();
        let other=profile(&"2".repeat(64),Some(&b),&mut |_|Ok(())).unwrap();
        assert_eq!(x[0]["count"],2);
        assert_eq!(x[0]["entities"][0],y[0]["entities"][0]);
        assert_ne!(y[0]["entities"][0],other[0]["entities"][0]);
        assert_ne!(x[0]["scopeDigest"],y[0]["scopeDigest"]);
        assert_eq!(x[0]["entities"][1],Value::Null);
        assert_eq!(x[0]["speakerDigest"],Value::Null);
        assert!(y[0]["speakerDigest"].is_string());
        assert!(!json!(x).to_string().contains("private identity"));
        assert!(!json!(y).to_string().contains("private literal"));
    }
    #[test]fn unverified_or_missing_sources_never_produce_relationships(){
        let mut a=checked(vec![claim("A","S",false)]);
        a["independentAcceptance"]=json!(true);
        assert!(profile(&"1".repeat(64),Some(&a),&mut |_|Ok(())).is_err());
        assert!(profile("unknown",None,&mut |_|Ok(())).is_err());
        assert!(profile(&"1".repeat(64),None,&mut |_|Ok(())).unwrap().is_empty());
    }
}
