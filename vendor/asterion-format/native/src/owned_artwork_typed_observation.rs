//! Actual source-bound observed Knowledge paths for the acquired image
//! construction encoder. Image-level observations are never attached to a
//! partial local crop merely because they share an original file identity.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use sha2::{Digest,Sha256};
pub(crate) const POLICY:&str="exact-observed-production-typed-fields/1";
pub(crate) const RELATIONAL_POLICY:&str="exact-observed-production-typed-fields/2";
pub(crate) const SPATIAL_POLICY:&str=super::reviewed_regions::SPATIAL;
/// A new signed source course can use previously unused real-number
/// channels, preserving every historical integer limb and old float field.
/// The exact same numeric projection is used by production context pages.
pub(crate) const NUMERIC_POLICY:&str="exact-finite-native-numerical-fields/1";
pub(crate) const SUBJECT_POLICY:&str="exact-authored-subject-field-partition/1";
pub(crate) fn subject_enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["subjectPartitionFields"]==SUBJECT_POLICY
}

pub(crate) fn numeric_enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["preciseNumericFields"]==NUMERIC_POLICY
}

fn literal(v:&Value)->Option<&str>{v.as_str().map(str::trim).filter(|v|!v.is_empty()&&!v.chars().any(char::is_control))}
pub(super) fn whole(observation:&Value)->bool{
    let w=&observation["window"];
    if w["start"]!=json!([0,0,0]){return false;}
    if observation["artworkScale"]=="overview"&&observation["nativeWindowPreserved"]==false&&w["coordinateSystem"]=="whole-original-aspect-preserving-projection"{
        let src=w["sourceShape"].as_array().filter(|v|v.len()==3);
        let native=src.zip(observation["nativeMetadata"]["conditioning"]["sourceWindow"].as_array().filter(|v|v.len()==4));
        return native.is_some_and(|(s,z)|z[0]==0&&z[1]==0&&z[2]==s[2]&&z[3]==s[1]&&s[1].as_u64().is_some_and(|v|v>0)&&s[2].as_u64().is_some_and(|v|v>0));
    }
    observation["artworkScale"]=="detail"&&observation["nativeWindowPreserved"]==true&&w["coordinateSystem"]=="original-source-index"&&w["validExtent"]==w["sourceShape"]&&w["sourceShape"].as_array().is_some_and(|v|v.len()==3&&v.iter().all(|n|n.as_u64().is_some_and(|v|v>0)))
}
pub(super) fn identities(source:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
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
pub(crate) fn construction(construction:Value,source:&Value,original:&str,observation:&Value,shape:&[usize],mask:&[f32],b:&mut Budget<'_>)->Result<(Value,Value)>{
    construction_mode(construction,source,original,observation,shape,mask,false,b)
}
pub(crate) fn construction_spatial(construction:Value,source:&Value,original:&str,observation:&Value,shape:&[usize],mask:&[f32],b:&mut Budget<'_>)->Result<(Value,Value)>{
    construction_mode(construction,source,original,observation,shape,mask,true,b)
}
fn construction_mode(mut construction:Value,source:&Value,original:&str,observation:&Value,shape:&[usize],mask:&[f32],spatial:bool,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if source["originalSha256"]!=original||observation["sha256"]!=original{return Err("E_EVIDENCE: exact original typed Artwork source identity".into());}
    let matched_binding=source["metadata"]["knowledgeStatus"]=="exact-source-and-digest-bound";
    let mut chars=if matched_binding{identities(source,b)?}else{Vec::new()};let mut tags=Vec::new();let mut local=None;let full=whole(observation);
    let spatial_proof=if spatial&&matched_binding{
        super::reviewed_regions::spatial_apertures(source,original,observation,shape,mask,&chars,b)?
    }else{None};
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
        local=if spatial{spatial_proof.clone()}else{super::reviewed_regions::matched_identities(source,original,observation,shape,mask,&chars,b)?};
        let matched=local.as_ref().and_then(|v|v["identities"].as_array());
        chars.retain(|id|matched.is_some_and(|rows|rows.iter().any(|r|r["identity"]==*id)));
    }else{chars.clear();}
    if !chars.is_empty(){construction["characters"]=json!(chars.iter().map(|id|json!({"id":id})).collect::<Vec<_>>());}
    if !tags.is_empty(){construction["scene"]=json!({"tags":tags});}
    let mut relation_count=0usize;
    if let Some(actual)=&spatial_proof{
        if let Some(rows)=actual["regions"].as_array().filter(|v|!v.is_empty()){
            // Keep source receipts/mask digests in the independent training
            // receipt, not thousands of incidental digest text tokens.
            let regions=rows.iter().map(|row|json!({"id":row["id"],"characterIdentity":row["characterIdentity"],"bounds":row["bounds"],
                "scope":row["scope"],"evidenceScope":row["evidenceScope"],"frame":row["frame"]})).collect::<Vec<_>>();
            let relations=spatial_relations(&regions,b)?;relation_count=relations.len();
            let key=if actual["wholeOriginal"]==true{"artworkObservation"}else{"reviewedLocalApertures"};
            construction["scene"][key]=json!({"schema":"asterion.artwork-reviewed-source-geometry/1","regions":regions,"relations":relations,
                "frame":if actual["wholeOriginal"]==true{"full-original-normalized"}else{"selected-original-window-normalized"},
                "fullSubjectBoundsInferred":false});
        }
    }
    let proof=crate::operative::digest_metered(if spatial{"artwork-observed-production-spatial-typed-fields"}else{"artwork-observed-production-typed-fields"},&construction,&mut |n|b.charge(n,0))?;
    let mut receipt=json!({"schema":"asterion.artwork-observed-production-typed-fields/1","originalSha256":original,
        "metadataRevision":source["metadataRevision"],"exactMetadataBinding":matched_binding,"wholeOriginal":full,"characterIdentityCount":chars.len(),"sceneTagCount":tags.len(),
        "localizedIdentityEvidence":local,"constructionDigest":proof,"claimsCanonicalTruth":false});
    if spatial{receipt["reviewedSpatialFields"]=json!(SPATIAL_POLICY);receipt["actualReviewedSpatialEvidence"]=json!(spatial_proof);receipt["actualSpatialRelations"]=json!(relation_count);}
    Ok((construction,receipt))
}
/// Efficient nearest strictly separated aperture relations. A relation
/// describes the actual reviewed visible/source regions, never full bodies,
/// distance in 3D, identity inference, or occlusion order.
fn spatial_relations(regions:&[Value],b:&mut Budget<'_>)->Result<Vec<Value>>{
    let bounds=regions.iter().map(|row|->Result<[f64;4]>{
        let values=row["bounds"].as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: actual reviewed aperture bounds")?;
        let mut a=[0.;4];for (i,v) in values.iter().enumerate(){a[i]=v.as_f64().filter(|n|n.is_finite()&&(0.0..=1.).contains(n)).ok_or("E_NUMERIC: actual reviewed aperture bounds")?;}
        if a[0]>=a[2]||a[1]>=a[3]{return Err("E_SHAPE: actual nonempty reviewed aperture".into())}Ok(a)
    }).collect::<Result<Vec<_>>>()?;
    let mut result=Vec::new();
    for(axis,kind)in [(0,"left"),(1,"above")]{
        b.charge((regions.len()as u64).checked_mul(regions.len().max(1).ilog2()as u64+12).ok_or("E_LIMIT: actual reviewed aperture relation ordering")?,0)?;
        let mut order=(0..regions.len()).collect::<Vec<_>>();
        order.sort_by(|a,z|bounds[*a][axis].total_cmp(&bounds[*z][axis]).then_with(||a.cmp(z)));
        for &i in &order{
            b.check()?;
            let start=order.partition_point(|&j|bounds[j][axis]<bounds[i][axis+2]);
            for &j in &order[start..]{
                b.charge(1,0)?;
                if regions[i]["characterIdentity"]==regions[j]["characterIdentity"]{continue;}
                let a=(bounds[i][axis]+bounds[i][axis+2])*0.5;let z=(bounds[j][axis]+bounds[j][axis+2])*0.5;
                if z<=a{continue;}
                result.push(json!({"id":format!("reviewed-{kind}-{i}-{j}"),"kind":kind,"from":regions[i]["id"],"to":regions[j]["id"],
                    "minimum":z-a,"evidenceScope":"strictly-separated-reviewed-apertures"}));break;
            }
        }
    }
    Ok(result)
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
pub(crate) fn construct_spatial(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let arch=&old["architecture"];
    if !matches!(arch["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let policy=&arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"];
    if policy["regions"]!=true||policy["typedObservedFields"]!=RELATIONAL_POLICY||policy.get("reviewedSpatialFields").is_some(){return Ok(None);}
    let graph=&arch["programs"]["native-conditioning"];
    if ["labels","fields","adjacency","valid"].iter().any(|name|graph["inputs"].get(*name).is_none()){return Err("E_MODEL: actual typed Artwork spatial inputs".into());}
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual typed Artwork spatial curriculum".into());}
    let mut next=old.clone();next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["reviewedSpatialFields"]=json!(SPATIAL_POLICY);Ok(Some(next))
}
pub(crate) fn exact_spatial_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct_spatial(old,b)?.ok_or("E_INCOMPATIBLE: actual spatial Artwork curriculum not applicable")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: actual spatial Artwork curriculum changed unrelated graph, source or optimizer".into());}
    Ok(BTreeSet::new())
}
pub(crate) fn construct_numeric(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let profile=&a["source"]["imageProfile"];let policy=&profile["corpusFlowProjection"]["selfSupervision"];
    if policy["reviewedSpatialFields"]!=SPATIAL_POLICY||!super::foundation_context::enabled(profile)||policy.get("preciseNumericFields").is_some(){return Ok(None);}
    // The exact same learned sixteen-component input and all prior slots
    // remain in both actual serving/acquisition paths.
    let role=if a["profile"]=="E01"{"image-flow"}else{"realistic-image-flow"};
    let fields=&a["programs"][role]["inputs"]["fields"];
    if fields!=&a["programs"]["native-conditioning"]["inputs"]["fields"]||fields["shape"][2]!=16||fields["dtype"]!="f32le"{
        return Err("E_MODEL: actual shared native numerical field input".into());}
    crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact Artwork numerical source course".into());}
    let mut next=old.clone();next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["preciseNumericFields"]=json!(NUMERIC_POLICY);Ok(Some(next))
}
pub(crate) fn exact_numeric_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct_numeric(old,b)?.ok_or("E_INCOMPATIBLE: actual numerical Artwork curriculum not applicable")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: numerical Artwork source course changed unrelated graph, source or optimizer".into());}
    Ok(BTreeSet::new())
}
pub(crate) fn construct_subject(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let p=&a["source"]["imageProfile"];let policy=&p["corpusFlowProjection"]["selfSupervision"];
    if !numeric_enabled(p)||policy["reviewedSpatialFields"]!=SPATIAL_POLICY||!super::foundation_context::enabled(p)||policy.get("subjectPartitionFields").is_some(){return Ok(None);}
    crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact Artwork subject partition curriculum".into());}
    let mut next=old.clone();next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["subjectPartitionFields"]=json!(SUBJECT_POLICY);Ok(Some(next))
}
pub(crate) fn exact_subject_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct_subject(old,b)?.ok_or("E_INCOMPATIBLE: actual subject partition course not applicable")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: actual subject partition changed unrelated graph, source or optimizer".into());}Ok(BTreeSet::new())
}
#[cfg(test)]mod tests{
    use super::*;use std::{sync::atomic::AtomicBool,io::Write};
    #[test]fn exact_numeric_source_successor_preserves_acquired_foundation_and_optimizer()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        for id in ["E01","E02"]{
            let mut old=super::super::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01","typedObservedFields":RELATIONAL_POLICY,"reviewedSpatialFields":SPATIAL_POLICY});
            let old=super::super::foundation::construct(&old,&mut b)?.unwrap();
            let old=super::super::foundation_context::construct(&old,&mut b)?.unwrap();
            let next=construct_numeric(&old,&mut b)?.unwrap();assert!(exact_numeric_successor(&old,&next,&mut b)?.is_empty());
            assert_eq!(old["architecture"]["parameters"],next["architecture"]["parameters"]);
            assert_eq!(old["architecture"]["programs"],next["architecture"]["programs"]);
            assert_eq!(old["acquisition"],next["acquisition"]);
            assert!(!numeric_enabled(&old["architecture"]["source"]["imageProfile"]));assert!(numeric_enabled(&next["architecture"]["source"]["imageProfile"]));
        }Ok(())
    }
    fn original()->String{"ab".repeat(32)}
    fn source()->Value{json!({"originalSha256":original(),"metadataRevision":"real-revision","metadata":{"knowledgeStatus":"exact-source-and-digest-bound"},
        "canonicalAssociations":[{"scope":"image","sourceTable":"fusion_image_characters","record":{"character_id":"character-A"}},{"scope":"image","sourceTable":"fusion_image_characters","record":{"character_id":"character-B"}}],
        "observations":[{"scope":"image","sourceTable":"fusion_image_canonical_tags","record":{"tag_scope":"illustration","tag_name":"observed environment"}},
            {"scope":"image","sourceTable":"fusion_image_canonical_tags","record":{"tag_scope":"character_observed","tag_name":"subject characteristic"}}]})}
    fn window(whole:bool)->Value{if whole{json!({"sha256":original(),"artworkScale":"overview","nativeWindowPreserved":false,"window":{"start":[0,0,0],"sourceShape":[4,4,8],"coordinateSystem":"whole-original-aspect-preserving-projection"},"nativeMetadata":{"conditioning":{"sourceWindow":[0,0,8,4]}}})}
        else{json!({"sha256":original(),"artworkScale":"detail","nativeWindowPreserved":true,"window":{"sourceShape":[4,4,8],"start":[0,0,0],"validExtent":[4,4,4],"coordinateSystem":"original-source-index"}})}}
    fn review(id:&str,aperture:&str,raw:&[u8])->Value{
        let mut enc=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::default());enc.write_all(raw).unwrap();let compressed=enc.finish().unwrap();
        let hex=compressed.iter().map(|v|format!("{v:02x}")).collect::<String>();
        json!({"scope":"reviewed-region","sourceTable":"fusion_e08_region_teaching","record":{"scope":"subject","positive":1,"term":id,
            "source_sha":original(),"authority":1,"edition":"aa".repeat(32),"proof":"cd".repeat(32),"event":"review","aperture":aperture,
            "source_support_json":{"schema":"nexus.reviewed-source-region/1","encoding":"zlib-delta-varint-half-open-runs/1","sourceSha256":original(),
                "sourceExtent":[4,8],"sourcePixelCount":4,"runCount":2,"runDigest":format!("{:x}",Sha256::digest(raw)),"runsZlibHex":hex,
                "aperture":aperture,"actualOriginalSupport":true,"claimsCanonicalTruth":false}}})
    }
    #[test]fn exact_reviewed_overview_spatial_relations_and_partial_coordinates_are_not_guessed()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut actual=source();let observations=actual["observations"].as_array_mut().unwrap();
        observations.push(review("character-A","A",[0,2,6,2].as_slice()));observations.push(review("character-B","B",[6,2,6,2].as_slice()));
        let mut full=window(true);
        full["window"]["validExtent"]=json!([4,2,4]);full["window"]["outputCanvas"]=json!([4,2]);
        full["nativeMetadata"]["conditioning"]["globalOutputGrid"]=json!({"canvas":[4,2],"origin":[0,0]});
        let mut mask=vec![0.;64];for k in 0..4{mask[k*16..k*16+8].fill(1.);}
        let base=json!({"operation":"same original refinement"});
        let (whole,proof)=construction_spatial(base.clone(),&actual,&original(),&full,&[1,4,4,4],&mask,&mut b)?;
        let regions=&whole["scene"]["artworkObservation"]["regions"];let relations=&whole["scene"]["artworkObservation"]["relations"];
        assert_eq!(regions[0]["bounds"],json!([0.,0.,0.25,0.5]));assert_eq!(regions[1]["bounds"],json!([0.75,0.,1.,0.5]));
        assert_eq!(relations.as_array().unwrap().len(),1);assert_eq!(relations[0]["kind"],"left");assert_eq!(relations[0]["minimum"],0.75);
        assert_eq!(whole["scene"]["artworkObservation"]["fullSubjectBoundsInferred"],false);assert_eq!(proof["actualSpatialRelations"],1);
        let (legacy,_)=construction(base.clone(),&actual,&original(),&full,&[1,4,4,4],&mask,&mut b)?;
        assert!(legacy["scene"].get("artworkObservation").is_none());
        let mut partial=window(false);partial["window"]["validExtent"]=json!([4,2,4]);
        let local_mask=vec![1.;32];
        let (local,_)=construction_spatial(base.clone(),&actual,&original(),&partial,&[1,4,2,4],&local_mask,&mut b)?;
        assert!(local["scene"].get("artworkObservation").is_none());
        assert_eq!(local["characters"],json!([{"id":"character-A"}]));
        assert_eq!(local["scene"]["reviewedLocalApertures"]["regions"][0]["bounds"],json!([0.,0.,0.5,1.]));
        let mut hidden=vec![0.;32];hidden[24..].fill(1.);
        let (invisible,_)=construction_spatial(base.clone(),&actual,&original(),&partial,&[1,4,2,4],&hidden,&mut b)?;
        assert!(invisible.get("characters").is_none()&&invisible["scene"].get("reviewedLocalApertures").is_none());
        let mut contradictory=actual.clone();
        contradictory["observations"].as_array_mut().unwrap().push(review("character-B","A",[6,2,6,2].as_slice()));
        let (conflicting,proof)=construction_spatial(base,&contradictory,&original(),&full,&[1,4,4,4],&mask,&mut b)?;
        assert_eq!(proof["actualReviewedSpatialEvidence"]["conflictingApertures"],1);assert_eq!(conflicting["scene"]["artworkObservation"]["regions"].as_array().unwrap().len(),1);
        Ok(())
    }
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
