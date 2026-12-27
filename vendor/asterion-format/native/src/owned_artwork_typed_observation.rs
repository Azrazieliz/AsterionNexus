//! Actual source-bound observed Knowledge paths for the acquired image
//! construction encoder. Image-level observations are never attached to a
//! partial local crop merely because they share an original file identity.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use sha2::{Digest,Sha256};
pub(crate) const POLICY:&str="exact-observed-production-typed-fields/1";
pub(crate) const RELATIONAL_POLICY:&str="exact-observed-production-typed-fields/2";
fn literal(v:&Value)->Option<&str>{v.as_str().map(str::trim).filter(|v|!v.is_empty()&&!v.chars().any(char::is_control))}
fn whole(observation:&Value)->bool{
    let w=&observation["window"];
    if w["start"]!=json!([0,0,0]){return false;}
    if observation["artworkScale"]=="overview"&&observation["nativeWindowPreserved"]==false&&w["coordinateSystem"]=="whole-original-aspect-preserving-projection"{
        let src=w["sourceShape"].as_array().filter(|v|v.len()==3);
        let native=src.zip(observation["nativeMetadata"]["conditioning"]["sourceWindow"].as_array().filter(|v|v.len()==4));
        return native.is_some_and(|(s,z)|z[0]==0&&z[1]==0&&z[2]==s[2]&&z[3]==s[1]&&s[1].as_u64().is_some_and(|v|v>0)&&s[2].as_u64().is_some_and(|v|v>0));
    }
    observation["artworkScale"]=="detail"&&observation["nativeWindowPreserved"]==true&&w["coordinateSystem"]=="original-source-index"&&w["validExtent"]==w["sourceShape"]&&w["sourceShape"].as_array().is_some_and(|v|v.len()==3&&v.iter().all(|n|n.as_u64().is_some_and(|v|v>0)))
}
fn identities(source:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let mut seen=BTreeSet::new();let mut result=Vec::new();
    for row in source["canonicalAssociations"].as_array().into_iter().flatten(){
        b.branch()?;if row["scope"]=="image"&&row["sourceTable"]=="fusion_image_characters"{
            if let Some(id)=literal(&row["record"]["character_id"]){if seen.insert(id.to_owned()){result.push(id.to_owned());}}
        }
    }
    for row in source["observations"].as_array().into_iter().flatten(){
        b.branch()?;if row["scope"]=="image"&&row["sourceTable"]=="fusion_image_subjects"&&matches!(row["record"]["status"].as_str(),Some("resolved"|"confirmed")){
            if let Some(id)=literal(&row["record"]["resolved_character_id"]){if seen.insert(id.to_owned()){result.push(id.to_owned());}}
        }
    }Ok(result)
}
/// Return actual localized identity matches only when the separately
/// admitted positive owner-review aperture includes visible pixels here.
/// The match is a typed identity occurrence, never an inferred full bbox.
pub(crate) fn construction(mut construction:Value,source:&Value,original:&str,observation:&Value,shape:&[usize],mask:&[f32],b:&mut Budget<'_>)->Result<(Value,Value)>{
    if source["originalSha256"]!=original||observation["sha256"]!=original{return Err("E_EVIDENCE: exact original typed Artwork source identity".into());}
    let matched_binding=source["metadata"]["knowledgeStatus"]=="exact-source-and-digest-bound";
    let mut chars=if matched_binding{identities(source,b)?}else{Vec::new()};let mut tags=Vec::new();let mut local=None;let full=whole(observation);
    if full&&matched_binding{
        let mut seen=BTreeSet::new();for row in source["observations"].as_array().into_iter().flatten(){
            b.branch()?;if row["scope"]=="image"&&row["sourceTable"]=="fusion_image_canonical_tags"&&row["record"]["tag_scope"]=="illustration"{
                if let Some(tag)=literal(&row["record"]["tag_name"]){if seen.insert(tag.to_owned()){tags.push(tag.to_owned());}}
            }
        }
    }else if observation["nativeWindowPreserved"]==true&&!chars.is_empty(){
        // Reuse the exact reviewed original aperture admission; ordinary
        // image observations alone cannot attribute a partial crop to any
        // one of the source's Characters. Only identical resolved IDs can.
        local=super::reviewed_regions::matched_identities(source,original,observation,shape,mask,&chars,b)?;
        let matched=local.as_ref().and_then(|v|v["identities"].as_array());
        chars.retain(|id|matched.is_some_and(|rows|rows.iter().any(|r|r["identity"]==*id)));
    }else{chars.clear();}
    if !chars.is_empty(){construction["characters"]=json!(chars.iter().map(|id|json!({"id":id})).collect::<Vec<_>>());}
    if !tags.is_empty(){construction["scene"]=json!({"tags":tags});}
    let proof=crate::operative::digest_metered("artwork-observed-production-typed-fields",&construction,&mut |n|b.charge(n,0))?;
    Ok((construction,json!({"schema":"asterion.artwork-observed-production-typed-fields/1","originalSha256":original,
        "metadataRevision":source["metadataRevision"],"exactMetadataBinding":matched_binding,"wholeOriginal":full,"characterIdentityCount":chars.len(),"sceneTagCount":tags.len(),
        "localizedIdentityEvidence":local,"constructionDigest":proof,"claimsCanonicalTruth":false})))
}
pub(crate) fn ordinal(seed:&Value)->Result<u64>{let d=Sha256::digest(serde_json::to_vec(seed)?);Ok(u64::from_le_bytes(d[..8].try_into()?))}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let arch=&old["architecture"];
    if !matches!(arch["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let policy=&arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"];
    if policy["regions"]!=true||policy.get("typedObservedFields").is_some(){return Ok(None);}
    let graph=&arch["programs"]["native-conditioning"];
    if ["labels","fields","adjacency","valid"].iter().any(|name|graph["inputs"].get(*name).is_none()){return Err("E_MODEL: actual acquired Artwork typed inputs".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact typed Artwork curriculum metadata".into());}
    let mut next=old.clone();next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["typedObservedFields"]=json!(POLICY);Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct(old,b)?.ok_or("E_INCOMPATIBLE: no new actual typed Artwork curriculum")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: typed Artwork source extension changed unrelated graph, objectives or optimizer".into());}Ok(BTreeSet::new())
}

/// Fresh acquisition may explicitly elect the successor relationship
/// course. Historical /1 replay remains unchanged; the numerical graph,
/// optimizer and exact source admission are byte-identical.
pub(crate) fn construct_relational(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let arch=&old["architecture"];
    if !matches!(arch["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let policy=&arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"];
    if policy["regions"]!=true||policy["typedObservedFields"]!=POLICY{return Ok(None);}
    let graph=&arch["programs"]["native-conditioning"];
    if ["labels","fields","adjacency","valid"].iter().any(|name|graph["inputs"].get(*name).is_none()){return Err("E_MODEL: actual typed Artwork relational inputs".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual typed Artwork relational curriculum".into());}
    let mut next=old.clone();next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["typedObservedFields"]=json!(RELATIONAL_POLICY);Ok(Some(next))
}
pub(crate) fn exact_relational_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct_relational(old,b)?.ok_or("E_INCOMPATIBLE: actual relational Artwork curriculum not applicable")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: actual relational Artwork curriculum changed unrelated graph, source or optimizer".into());}
    Ok(BTreeSet::new())
}
#[cfg(test)]mod tests{
    use super::*;use std::{sync::atomic::AtomicBool,io::Write};
    fn original()->String{"ab".repeat(32)}
    fn source()->Value{json!({"originalSha256":original(),"metadataRevision":"real-revision","metadata":{"knowledgeStatus":"exact-source-and-digest-bound"},
        "canonicalAssociations":[{"scope":"image","sourceTable":"fusion_image_characters","record":{"character_id":"character-A"}},{"scope":"image","sourceTable":"fusion_image_characters","record":{"character_id":"character-B"}}],
        "observations":[{"scope":"image","sourceTable":"fusion_image_canonical_tags","record":{"tag_scope":"illustration","tag_name":"observed environment"}},
            {"scope":"image","sourceTable":"fusion_image_canonical_tags","record":{"tag_scope":"character_observed","tag_name":"subject characteristic"}}]})}
    fn window(whole:bool)->Value{if whole{json!({"sha256":original(),"artworkScale":"overview","nativeWindowPreserved":false,"window":{"start":[0,0,0],"sourceShape":[4,4,8],"coordinateSystem":"whole-original-aspect-preserving-projection"},"nativeMetadata":{"conditioning":{"sourceWindow":[0,0,8,4]}}})}
        else{json!({"sha256":original(),"artworkScale":"detail","nativeWindowPreserved":true,"window":{"sourceShape":[4,4,8],"start":[0,0,0],"validExtent":[4,4,4],"coordinateSystem":"original-source-index"}})}}
    #[test]fn full_original_labels_never_mislabel_partial_tile()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);let shape=vec![1,4,4,4];let mask=vec![1.;64];let base=json!({"operation":"same original refinement"});
        let (actual,p)=construction(base.clone(),&source(),&original(),&window(true),&shape,&mask,&mut b)?;
        assert_eq!(actual["characters"],json!([{"id":"character-A"},{"id":"character-B"}]));assert_eq!(actual["scene"]["tags"],json!(["observed environment"]));assert_eq!(p["wholeOriginal"],true);
        let(partial,p)=construction(base.clone(),&source(),&original(),&window(false),&shape,&mask,&mut b)?;
        assert_eq!(partial,base);assert_eq!(p["characterIdentityCount"],0);assert_eq!(p["wholeOriginal"],false);
        let mut stale=source();stale["metadata"]["knowledgeStatus"]=json!("selected-binding-unavailable");
        assert_eq!(construction(base.clone(),&stale,&original(),&window(true),&shape,&mask,&mut b)?.0,base);
        Ok(())
    }
    #[test]fn partial_tile_accepts_only_exact_reviewed_matching_identity()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);let shape=vec![1,4,4,4];let mask=vec![1.;64];
        let raw=[0u8,2];let mut enc=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::default());enc.write_all(&raw)?;let compressed=enc.finish()?;
        let hex=compressed.iter().map(|v|format!("{v:02x}")).collect::<String>();let digest=format!("{:x}",Sha256::digest(raw));
        let mut s=source();s["observations"].as_array_mut().unwrap().push(json!({"scope":"reviewed-region","sourceTable":"fusion_e08_region_teaching","record":{
            "scope":"subject","positive":1,"term":"character-A","source_sha":original(),"authority":1,"edition":"aa".repeat(32),"proof":"cd".repeat(32),"event":"review","aperture":"actual-aperture",
            "source_support_json":{"schema":"nexus.reviewed-source-region/1","encoding":"zlib-delta-varint-half-open-runs/1","sourceSha256":original(),"sourceExtent":[4,8],"sourcePixelCount":2,"runCount":1,"runDigest":digest,"runsZlibHex":hex,"aperture":"actual-aperture","actualOriginalSupport":true,"claimsCanonicalTruth":false}}}));
        let (partial,p)=construction(json!({"operation":"same original refinement"}),&s,&original(),&window(false),&shape,&mask,&mut b)?;
        assert_eq!(partial["characters"],json!([{"id":"character-A"}]));assert!(partial.get("scene").is_none());assert_eq!(p["localizedIdentityEvidence"]["identities"][0]["matchedObservedPixels"],2);
        let mut moved=window(false);moved["window"]["start"]=json!([0,0,4]);assert!(construction(json!({"operation":"same original refinement"}),&s,&original(),&moved,&shape,&mask,&mut b)?.0.get("characters").is_none());
        Ok(())
    }
}
