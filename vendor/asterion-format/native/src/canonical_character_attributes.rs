//! Separate independently authored K07 attributes from exact K01-derived
//! observations. A linked Character is not the sole authority over its
//! canonical index, and changing one source must not erase the other.
use crate::Result;
use serde_json::{json,Value,Map};
use std::collections::BTreeSet;
const SCHEMA:&str="asterion.k07-character-attribute-sources/1";

pub(crate) fn prior(payload:&Value)->Result<(Value,Value)>{
    if let Some(sources)=payload.get("attributeSources"){
        if sources["schema"]!=SCHEMA||!sources["independent"].is_object()||!sources["character"].is_object(){
            return Err("E_INTEGRITY: exact signed Character attribute sources".into());
        }
        if merge(&sources["independent"],&sources["character"])?!=payload["attributes"]{
            return Err("E_INTEGRITY: signed Character attribute projection changed".into());
        }
        return Ok((sources["independent"].clone(),sources["character"].clone()));
    }
    let empty=Map::new();
    let attrs=payload["attributes"].as_object().unwrap_or(&empty);
    let (mut independent,mut character)=(Map::new(),Map::new());
    for (family,row) in attrs{
        if !payload["character"].is_null()&&row["evidenceGrade"]=="signed-character-identity"{
            character.insert(family.clone(),row.clone());
        }else{independent.insert(family.clone(),row.clone());}
    }
    Ok((Value::Object(independent),Value::Object(character)))
}
fn terms(value:&Value)->BTreeSet<&str>{value["values"].as_array().into_iter().flatten().filter_map(Value::as_str).collect()}
/// Unknown means no assertion, so another source can supply evidence. An
/// explicit conflicting or inapplicable independent assertion is preserved
/// as unresolved rather than silently replaced by a derived positive one.
pub(crate) fn merge(independent:&Value,character:&Value)->Result<Value>{
    let mut result=independent.as_object().ok_or("E_TYPE: independent Character attributes")?.clone();
    for (family,derived) in character.as_object().ok_or("E_TYPE: derived Character attributes")?{
        let Some(old)=result.get(family).cloned()else{result.insert(family.clone(),derived.clone());continue;};
        if old["status"]=="unknown"{result.insert(family.clone(),derived.clone());continue;}
        let mut projected=old.clone();
        let consistent=old["status"]=="known"&&derived["status"]=="known"&&terms(&old)==terms(derived)&&
            (old["range"].is_null()||derived["range"].is_null()||old["range"]==derived["range"]);
        let mut evidence=old["evidence"].as_array().cloned().unwrap_or_default();
        for e in derived["evidence"].as_array().into_iter().flatten(){if !evidence.contains(e){evidence.push(e.clone());}}
        projected["evidence"]=json!(evidence);
        if !consistent{
            // Keep both exact conflicting claims in attributeSources,
            // but do not index either as a known positive or a negative.
            projected["status"]=json!("conflicted");projected["values"]=json!([]);
            if projected.get("range").is_some(){projected["range"]=Value::Null;}
            if projected.get("complete").is_some(){projected["complete"]=json!(false);}
        }
        result.insert(family.clone(),projected);
    }
    Ok(Value::Object(result))
}
pub(crate) fn projection(independent:Value,character:Value)->Result<(Value,Value)>{
    let attributes=merge(&independent,&character)?;
    Ok((attributes,json!({"schema":SCHEMA,"independent":independent,"character":character})))
}
pub(crate) fn selected_prior(prior:Option<&Value>)->Result<(Value,Value)>{
    if let Some(row)=prior{self::prior(row)}else{Ok((json!({}),json!({})))}
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn owner_source_conflict_preserves_independent_knowledge(){
        let independent=json!({"HC":{"status":"known","values":["HCblue"],"evidence":["owner"]}});
        let derived=json!({"HC":{"status":"known","values":["HCwhite"],"evidence":["K01"]},
            "EC":{"status":"known","values":["ECgreen"],"evidence":["K01"]}});
        let (attributes,sources)=projection(independent.clone(),derived.clone()).unwrap();
        let old=json!({"character":{"namespace":"old"},"attributes":attributes,"attributeSources":sources});
        let (next,custody)=conflict_projection(&old).unwrap();
        assert_eq!(next,independent);
        assert_eq!(custody["character"],json!({}));
        assert_eq!(old["attributeSources"]["character"],derived);
    }
    #[test]fn unassociated_existing_index_attributes_remain_independent(){
        let old=json!({"character":null,"attributes":{"SP":{"status":"known","values":["SPelf"],"evidence":["owner"]},
            "HC":{"status":"unknown","values":[]}}});
        let (independent,derived)=prior(&old).unwrap();
        assert_eq!(independent,old["attributes"]);assert_eq!(derived,json!({}));
        let new=json!({"HC":{"status":"known","values":["HCwhite"],"evidence":["exact-K01"],"evidenceGrade":"signed-character-identity"}});
        let (attributes,sources)=projection(independent.clone(),new.clone()).unwrap();
        assert_eq!(attributes["HC"],new["HC"]);assert_eq!(attributes["SP"],independent["SP"]);
        let mut tampered=json!({"character":{"namespace":"actual-K01"},"attributeSources":sources,"attributes":attributes});
        tampered["attributes"]["SP"]["values"]=json!(["SPother"]);
        assert!(prior(&tampered).is_err());
    }
    #[test]fn independent_and_character_sources_survive_evolution_and_restore(){
        let owner=json!({"HC":{"status":"known","values":["HCblue"],"evidence":["owner"]},
            "SP":{"status":"known","values":["SPelf"],"evidence":["owner"]}});
        let derived=json!({"HC":{"status":"known","values":["HCwhite"],"evidence":["K01"],"evidenceGrade":"signed-character-identity"},
            "EC":{"status":"known","values":["ECgreen"],"evidence":["K01"],"evidenceGrade":"signed-character-identity"}});
        let (attributes,sources)=projection(owner.clone(),derived.clone()).unwrap();
        assert_eq!(attributes["HC"]["status"],"conflicted");
        assert_eq!(attributes["HC"]["values"],json!([]));
        assert_eq!(attributes["SP"],owner["SP"]);assert_eq!(attributes["EC"],derived["EC"]);
        let row=json!({"character":{"namespace":"source"},"attributes":attributes,"attributeSources":sources});
        let (retained,old)=prior(&row).unwrap();assert_eq!(retained,owner);assert_eq!(old,derived);
        let updated=json!({"HC":{"status":"known","values":["HCblue"],"evidence":["new-K01"],"evidenceGrade":"signed-character-identity"}});
        let (next,_)=projection(retained,updated).unwrap();assert_eq!(next["HC"]["status"],"known");
        assert_eq!(next["HC"]["evidence"],json!(["owner","new-K01"]));
        assert!(next["EC"].is_null());assert_eq!(next["SP"],owner["SP"]);
    }
}


// A corrected automatic source invalidates only its imported Character facts.
pub(crate) fn conflict_projection(previous:&Value)->Result<(Value,Value)>{
    let (independent,_)=prior(previous)?;
    projection(independent,json!({}))
}
