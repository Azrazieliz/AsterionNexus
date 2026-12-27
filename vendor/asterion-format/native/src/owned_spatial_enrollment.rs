//! Exact authored E03 V7→V8 curriculum succession.  No changes to the
//! actual topology, acquisition graph, parameter identities or Adam slots.
use crate::{Result,operative::{self,Budget},native_session::{native_value,projection},
    owned_artwork_corpus::enrollment::{refs,record,native_hash,closure,protected_manifest},
    neutral::{self,cbor,ChunkKind,container::{Reader,AuthorityState},identity::{Digest,SemanticId,Profile}}};
use serde_json::{json,Value,Map};
use std::collections::BTreeMap;
pub(crate) const RECEIPT:&str="asterion.verified-spatial-source-enrollment/1";
const MARKER:&str="asterion.spatial-source-enrollment-successor/1";
const HIER:&str=crate::owned_geometry_hierarchy::MARKER;
const ART_REF:&str=crate::owned_geometry_articulated_hierarchy::REFERENCE_MARKER;
const ART:&str=crate::owned_geometry_articulated_hierarchy::MARKER;
const BRIEF:&str="actual-authored-and-measured-surface-brief/7";
fn successor(tier:&str)->Result<String>{
    let base=tier.strip_suffix("-source-brief-v7").filter(|v|matches!(*v,"professional"|"large"|"studio"))
        .ok_or("E_SCOPE: direct supported E03 V7 source required")?;
    Ok(format!("{base}-hierarchy-v8"))
}
fn records(profile:&Value,program:&Value)->Result<(Value,Value,Value)>{
    let mut p=profile.clone();let mut a=program.clone();
    if p["type"]!="asterion:profile"||program["type"]!="owned:native-program"{
        return Err("E_INTEGRITY: actual E03 source record types".into());
    }
    let data=&mut p["payload"]["data"];
    let old=data["standaloneGeometrySeed"].clone();
    if data["domain"]!="E03"||data["ownedModelState"]!="untrained-source"||
        old["schema"]!="asterion.standalone-geometry-training-source/1"||old["profile"]!="E03"{
        return Err("E_SCOPE: actual independent E03 V7 source".into());
    }
    let tier=operative::field(&old["sourceTier"],"id")?;let next=successor(tier)?;
    let architecture=data["architectureProviderOperations"]["E03"].as_array().filter(|v|v.len()==1)
        .and_then(|v|v[0].as_str()).ok_or("E_MODEL: actual geometry provider")?.to_owned();
    let source=a["payload"]["body"]["bindings"].as_array_mut().and_then(|r|r.iter_mut().find(|v|v["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: actual source graph metadata")?;
    if source["nativeSourceBriefTraining"]!=BRIEF||source.get("nativeHierarchyTraining").is_some(){
        return Err("E_INTEGRITY: actual absent hierarchy and existing V7 authored brief".into());
    }
    let (layout,_)=crate::owned_geometry_hierarchy::schemas(&source["geometryProduction"]["schema"])?;
    let names=layout["properties"]["parts"]["items"]["properties"]["name"]["maxLength"].as_u64().ok_or("E_MODEL: actual source hierarchy names")?;
    source["nativeHierarchyTraining"]=json!(HIER);
    let selection=&mut data["geometryCorpusTrainingProfiles"][&architecture]["rolePreparations"]["native-surface"];
    let selection=selection.as_array_mut().filter(|v|v.len()==1).ok_or("E_MODEL: actual native surface curriculum")?;
    let study=&mut selection[0]["selection"]["geometryViewStudy"];
    if !study.is_object()||study.get("hierarchicalSurfaceCurriculum").is_some()||study.get("hierarchyNameCapacity").is_some(){
        return Err("E_INTEGRITY: actual V7 surface preparation delta".into());
    }
    study["hierarchyNameCapacity"]=json!(names);study["hierarchicalSurfaceCurriculum"]=json!(HIER);
    let mut marker=old.clone();marker["sourceTier"]["id"]=json!(next);
    marker["sourceTier"]["derivedFromSourceTier"]=json!(tier);marker["sourceTier"]["nativeHierarchyCurriculum"]=json!(HIER);
    data["standaloneGeometrySeed"]=marker.clone();
    Ok((p,a,marker))
}
fn articulated_records(profile:&Value,program:&Value)->Result<(Value,Value,Value)>{
    let old=&profile["payload"]["data"]["standaloneGeometrySeed"];
    let tier=operative::field(&old["sourceTier"],"id")?;
    let (mut p,mut a,mut marker)=if tier.ends_with("-source-brief-v7"){records(profile,program)?}
        else if tier.strip_suffix("-hierarchy-v8").is_some_and(|base|matches!(base,"professional"|"large"|"studio")){
            (profile.clone(),program.clone(),old.clone())
        }else{return Err("E_SCOPE: actual V7 or V8 articulated source".into())};
    let previous=operative::field(&marker["sourceTier"],"id")?.to_owned();
    let base=previous.strip_suffix("-hierarchy-v8").ok_or("E_SCOPE: retained geometry hierarchy")?;
    let d=&mut p["payload"]["data"];
    let provider=d["architectureProviderOperations"]["E03"].as_array().filter(|v|v.len()==1)
        .and_then(|v|v[0].as_str()).ok_or("E_MODEL: articulated provider")?.to_owned();
    let source=a["payload"]["body"]["bindings"].as_array_mut().and_then(|r|r.iter_mut().find(|v|v["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: actual articulated provider source")?;
    if source["nativeHierarchyTraining"]!=HIER||source["nativeRiggedSurfaceTraining"]!="actual-original-bind-palette/2"||
        source.get("nativeArticulatedHierarchyTraining").is_some(){return Err("E_INTEGRITY: actual articulation prerequisite".into())}
    crate::owned_geometry_articulated_hierarchy::schemas(&source["geometryProduction"]["schema"])?;
    source["nativeArticulatedHierarchyTraining"]=json!(ART);
    let study=&mut d["geometryCorpusTrainingProfiles"][&provider]["rolePreparations"]["native-surface"][0]["selection"]["geometryViewStudy"];
    if study["hierarchicalSurfaceCurriculum"]!=HIER||study.get("articulatedHierarchyCurriculum").is_some(){
        return Err("E_INTEGRITY: retained geometry hierarchy curriculum".into())
    }
    study["articulatedHierarchyCurriculum"]=json!(ART);
    marker["sourceTier"]["id"]=json!(format!("{base}-articulated-hierarchy-v9"));
    marker["sourceTier"]["derivedFromSourceTier"]=json!(previous);
    marker["sourceTier"]["nativeArticulatedHierarchyCurriculum"]=json!(ART);
    d["standaloneGeometrySeed"]=marker.clone();Ok((p,a,marker))
}
fn articulated_reference_records(profile:&Value,program:&Value)->Result<(Value,Value,Value)>{
    let old=&profile["payload"]["data"]["standaloneGeometrySeed"];
    let tier=operative::field(&old["sourceTier"],"id")?;
    let(mut p,mut a,mut marker)=if tier.ends_with("-source-brief-v7")||tier.ends_with("-hierarchy-v8"){articulated_records(profile,program)?}
        else if tier.strip_suffix("-articulated-hierarchy-v9").is_some_and(|base|matches!(base,"professional"|"large"|"studio")){
            (profile.clone(),program.clone(),old.clone())
        }else{return Err("E_SCOPE: actual retained V7–V9 geometry source".into())};
    let previous=operative::field(&marker["sourceTier"],"id")?.to_owned();
    let base=previous.strip_suffix("-articulated-hierarchy-v9").ok_or("E_SCOPE: actual V9 reference prerequisite")?;
    let d=&mut p["payload"]["data"];
    let provider=d["architectureProviderOperations"]["E03"].as_array().filter(|v|v.len()==1)
        .and_then(|v|v[0].as_str()).ok_or("E_MODEL: actual reference articulation provider")?.to_owned();
    let source=a["payload"]["body"]["bindings"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: actual V9 provider source")?;
    if source["nativeArticulatedHierarchyTraining"]!=ART||source["nativeReferenceSurfaceTraining"]!="actual-image-conditioned-native-surface/1"||
        source.get("nativeArticulatedReferenceTraining").is_some(){return Err("E_INTEGRITY: actual native reference prerequisite".into())}
    source["nativeArticulatedReferenceTraining"]=json!(ART_REF);
    let study=&mut d["geometryCorpusTrainingProfiles"][&provider]["rolePreparations"]["native-surface"][0]["selection"]["geometryViewStudy"];
    if study["articulatedHierarchyCurriculum"]!=ART||study.get("articulatedReferenceCurriculum").is_some(){return Err("E_INTEGRITY: actual V9 recipe".into())}
    study["articulatedReferenceCurriculum"]=json!(ART_REF);
    marker["sourceTier"]["id"]=json!(format!("{base}-reference-articulation-v10"));
    marker["sourceTier"]["derivedFromSourceTier"]=json!(previous);
    marker["sourceTier"]["nativeArticulatedReferenceCurriculum"]=json!(ART_REF);
    d["standaloneGeometrySeed"]=marker.clone();Ok((p,a,marker))
}
fn animation_records(profile:&Value,program:&Value,prep:&Value,target:&str,b:&mut Budget<'_>)->Result<(Value,Value,Value,Value)>{
    let mut p=profile.clone();let mut a=program.clone();let mut prep=prep.clone();
    if p["type"]!="asterion:profile"||a["type"]!="owned:native-program"||prep["type"]!="owned:native-program"{
        return Err("E_INTEGRITY: exact independent E04 source record types".into());
    }
    let data=&mut p["payload"]["data"];let old=data["standaloneAnimationSeed"].clone();
    if data["domain"]!="E04"||data["ownedModelState"]!="untrained-source"||
        old["schema"]!="asterion.standalone-animation-training-source/1"||old["profile"]!="E04"{
        return Err("E_SCOPE: exact independently signed E04 appearance source".into());
    }
    let tier=operative::field(&old["sourceTier"],"id")?;
    let from_v1=tier.ends_with("-appearance-memory-v1");
    let base=tier.strip_suffix("-appearance-memory-v1").or_else(||tier.strip_suffix(crate::owned_spatial_rotation::SUFFIX))
        .filter(|base|matches!(*base,"professional"|"large"|"studio")).ok_or("E_SCOPE: retained E04 appearance or rotation edition")?;
    let next=format!("{base}{}",crate::owned_spatial_translation::SUFFIX);
    let architecture=data["architectureProviderOperations"]["E04"].as_array().filter(|v|v.len()==1)
        .and_then(|v|v[0].as_str()).ok_or("E_MODEL: actual E04 provider")?.to_owned();
    let sources=&mut data["animationCorpusTrainingProfiles"][&architecture];
    let preparation=operative::field(sources,"preparation")?.to_owned();
    // Apply exactly the same deterministic versioned source transformation
    // as a fresh V2 seed, to the actual historical signed program bytes.
    let mut definition=json!({"profile":"E04","sourceTier":old["sourceTier"],"architecture":architecture,"preparation":preparation,
        "animationProfile":sources["animationProfile"],"animationSourcePolicy":sources["animationSourcePolicy"],
        "programs":[{"operation":architecture,"program":a["payload"]},{"operation":preparation,"program":prep["payload"]}]});
    if from_v1{crate::native_session::animation_spatial_source_successor(&mut definition,&format!("{base}{}",crate::owned_spatial_rotation::SUFFIX),b)?;}
    if target==crate::owned_spatial_translation::MARKER{crate::native_session::animation_spatial_source_successor(&mut definition,&next,b)?;}
    else if !from_v1||target!=crate::owned_spatial_rotation::MARKER{return Err("E_SCOPE: exact E04 source succession".into())}
    a["payload"]=definition["programs"][0]["program"].take();prep["payload"]=definition["programs"][1]["program"].take();
    sources["animationProfile"]=definition["animationProfile"].take();sources["animationSourcePolicy"]=definition["animationSourcePolicy"].take();
    let mut marker=old.clone();marker["sourceTier"]=definition["sourceTier"].take();data["standaloneAnimationSeed"]=marker.clone();
    Ok((p,a,prep,marker))
}
struct Change{id:SemanticId,old:Digest,new:Digest,value:Value}
struct Patch{changes:Vec<Change>,marker:Value,discovery:Value}
fn patch(old:&Reader,target:Option<&str>,b:&mut Budget<'_>)->Result<Patch>{
    let m=&old.manifest().manifest;
    let (domain,seed_key,curriculum)=match m.profile{Some(Profile::Executable(3))=>("E03","standaloneGeometrySeed",target.unwrap_or(ART_REF)),
        Some(Profile::Executable(4))=>("E04","standaloneAnimationSeed",target.unwrap_or(crate::owned_spatial_translation::MARKER)),_=>return Err("E_SCOPE: exact spatial source only".into())};
    if (domain=="E03"&&!matches!(curriculum,HIER|ART|ART_REF))||(domain=="E04"&&!matches!(curriculum,crate::owned_spatial_rotation::MARKER|crate::owned_spatial_translation::MARKER)){return Err("E_SCOPE: exact versioned spatial curriculum".into());}
    if old.authority()!=AuthorityState::Authorized||
        old.manifest().signatures.len()!=1||!m.validation_receipts.is_empty(){return Err("E_AUTHORITY: exact authorized standalone E03 source required".into());}
    let mut discovery=projection(&m.discovery)?;
    if discovery.get("spatialEnrollmentSuccessor").is_some(){
        let previous=&discovery["spatialEnrollmentSuccessor"];
        if previous["profile"]!=domain||previous["newTier"]!=discovery[seed_key]["sourceTier"]["id"]||
            previous["newTier"].as_str().is_none_or(|tier|!((domain=="E04"&&curriculum==crate::owned_spatial_translation::MARKER&&tier.ends_with(crate::owned_spatial_rotation::SUFFIX))||
                (domain=="E03"&&matches!(curriculum,ART|ART_REF)&&tier.ends_with("-hierarchy-v8"))||
                (domain=="E03"&&curriculum==ART_REF&&tier.ends_with("-articulated-hierarchy-v9")))){
            return Err("E_SCOPE: retained source already evolved".into());
        }
    }
    let profile_id=m.exports.get("asterion.profile").ok_or("E_MODEL: actual E03 profile export")?.object;
    let objects=refs(old,"objects",b)?;let mechanisms=refs(old,"mechanisms",b)?;
    let profile_hash=*objects.get(&profile_id.key().to_vec()).ok_or("E_MODEL: actual E03 profile")?;
    let profile=record(old,profile_hash,ChunkKind::OBJECT,b)?;
    let data=&profile["payload"]["data"];
    if profile["id"]!=profile_id.to_string()||data[seed_key]!=discovery[seed_key]{
        return Err("E_INTEGRITY: actual E03 source discovery/profile".into());}
    let provider=data["architectureProviderOperations"][domain].as_array().filter(|r|r.len()==1)
        .and_then(|r|r[0].as_str()).ok_or("E_MODEL: actual E03 provider")?;
    let mechanism_id=m.exports.get(provider).ok_or("E_MODEL: actual E03 provider export")?.object;
    let mechanism_hash=*mechanisms.get(&mechanism_id.key().to_vec()).ok_or("E_MODEL: actual E03 provider mechanism")?;
    let mechanism=record(old,mechanism_hash,ChunkKind::MECHANISM,b)?;
    if mechanism["id"]!=mechanism_id.to_string()||profile["payload"]["operations"][provider]!=mechanism_id.to_string(){
        return Err("E_INTEGRITY: exact geometry provider linkage".into());
    }
    let program_id:SemanticId=operative::field(&mechanism["payload"],"program")?.parse()?;
    if program_id.namespace!=m.namespace{return Err("E_SCOPE: exact local geometry source program".into());}
    let program_hash=*objects.get(&program_id.key().to_vec()).ok_or("E_MODEL: actual E03 provider program")?;
    let program=record(old,program_hash,ChunkKind::OBJECT,b)?;
    if program["id"]!=program_id.to_string(){return Err("E_INTEGRITY: actual E03 provider program identity".into());}
    let mut extra=None;
    let(p,a,next)=if domain=="E03"{if curriculum==ART_REF{articulated_reference_records(&profile,&program)?}else if curriculum==ART{articulated_records(&profile,&program)?}else{records(&profile,&program)?}}else{
        let prep_name=operative::field(&data["animationCorpusTrainingProfiles"][provider],"preparation")?;
        let mid=m.exports.get(prep_name).ok_or("E_MODEL: exact signed E04 preparation export")?.object;
        let mh=*mechanisms.get(&mid.key().to_vec()).ok_or("E_MODEL: actual preparation mechanism")?;
        let mr=record(old,mh,ChunkKind::MECHANISM,b)?;
        if mr["id"]!=mid.to_string()||profile["payload"]["operations"][prep_name]!=mid.to_string(){
            return Err("E_INTEGRITY: exact prior preparation linkage".into());}
        let id:SemanticId=operative::field(&mr["payload"],"program")?.parse()?;
        if id.namespace!=m.namespace||id==program_id||id==profile_id{return Err("E_SCOPE: exact distinct preparation program".into());}
        let previous=*objects.get(&id.key().to_vec()).ok_or("E_MODEL: actual preparation program")?;
        let record=record(old,previous,ChunkKind::OBJECT,b)?;
        if record["id"]!=id.to_string(){return Err("E_INTEGRITY: actual E04 preparation program identity".into());}
        let(p,a,new_prep,next)=animation_records(&profile,&program,&record,curriculum,b)?;
        extra=Some(Change{id,old:previous,new:native_hash(&new_prep,ChunkKind::OBJECT,b)?,value:new_prep});
        (p,a,next)
    };
    let mut changes=vec![Change{id:profile_id,old:profile_hash,new:native_hash(&p,ChunkKind::OBJECT,b)?,value:p},
        Change{id:program_id,old:program_hash,new:native_hash(&a,ChunkKind::OBJECT,b)?,value:a}];
    let mut marker=json!({"schema":MARKER,"profile":domain,"parentRevision":old.revision().to_string(),
        "parentManifestChunk":old.commit().manifest_digest.to_string(),"oldTier":data[seed_key]["sourceTier"]["id"],
        "newTier":next["sourceTier"]["id"],"oldProfileRecord":changes[0].old.to_string(),"newProfileRecord":changes[0].new.to_string(),
        "oldProviderRecord":changes[1].old.to_string(),"newProviderRecord":changes[1].new.to_string(),
        "exactChangedCurriculum":curriculum,"sourceTopologyUnchanged":true,"numericalAllocation":false,"checkpointTransferred":false});
    if let Some(ch)=extra{marker["oldPreparationRecord"]=json!(ch.old.to_string());marker["newPreparationRecord"]=json!(ch.new.to_string());changes.push(ch);}
    discovery[seed_key]=next;discovery["spatialEnrollmentSuccessor"]=marker.clone();
    Ok(Patch{changes,marker,discovery})
}
pub(crate) fn validate(old:&Reader,new:&Reader,b:&mut Budget<'_>)->Result<Value>{
    let resident=old.resident_bytes()?.checked_add(new.resident_bytes()?).ok_or("E_LIMIT: exact spatial source readers")?;
    let available=b.limits.memory_bytes.checked_sub(resident).filter(|v|*v>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: exact spatial source equivalence")?;
    b.with_memory_cap(available,|b|{
        let actual=projection(&new.manifest().manifest.discovery)?;
        let target=operative::field(&actual["spatialEnrollmentSuccessor"],"exactChangedCurriculum")?;
        let p=patch(old,Some(target),b)?;let a=&old.manifest().manifest;let z=&new.manifest().manifest;let sig=&new.manifest().signatures;
        if new.authority()!=AuthorityState::Authorized||sig.len()!=1||sig[0].key!=old.manifest().signatures[0].key||
            sig[0].scope!=old.manifest().signatures[0].scope||z.parents!=vec![old.revision()]||!protected_manifest(a,z)||
            cbor::encode(&native_value(&p.discovery)?,Default::default())?!=cbor::encode(&z.discovery,Default::default())?{
            return Err("E_INTEGRITY: independent exact signed E03 source successor".into());
        }
        for table in a.semantic_roots.keys(){
            if table!="objects"{if a.semantic_roots[table]!=z.semantic_roots[table]{return Err("E_INTEGRITY: unrelated source semantic table changed".into());}continue;}
            let mut expected=refs(old,table,b)?;
            for ch in &p.changes{if expected.insert(ch.id.key().to_vec(),ch.new)!=Some(ch.old){return Err("E_INTEGRITY: exact prior source record".into());}}
            if expected!=refs(new,table,b)?{return Err("E_INTEGRITY: unrelated signed source records changed".into());}
        }
        let mut replacements=BTreeMap::new();for ch in &p.changes{
            if record(new,ch.new,ChunkKind::OBJECT,b)?!=ch.value{return Err("E_INTEGRITY: actual expected new source program".into());}
            replacements.insert(ch.old,new.reference(ch.new)?);
        }
        for(name,export)in &a.exports{b.branch()?;let next=&z.exports[name];
            if export.object!=next.object||export.contract!=next.contract||export.policy!=next.policy{return Err("E_INTEGRITY: source export authority changed".into());}
            let mut wanted=closure(old,export.closure,b)?;
            for edge in &mut wanted.roots{if let Some(ch)=replacements.get(&edge.target.digest){edge.target=*ch;}}
            if Digest::chunk(ChunkKind::CLOSURE,&wanted.bytes()?)!=next.closure||closure(new,next.closure,b)?.bytes()?!=wanted.bytes()?{
                return Err("E_INTEGRITY: exact operative source closure substitution".into());
            }
        }
        for reader in [old,new]{let memory=b.limits.memory_bytes/2;
            let policy=neutral::closure::Limits{chunks:usize::try_from((memory/256).max(1))?,bytes:b.limits.read_bytes.saturating_sub(b.read_bytes),
                include_replay:true,memory_bytes:memory,..Default::default()};
            crate::native_storage::plan(reader,&reader.manifest().manifest.required_roots(true),policy,b)?;
        }
        Ok(json!({"schema":RECEIPT,"profile":p.marker["profile"],"namespace":a.namespace.to_string(),"parentRevision":old.revision().to_string(),
            "successorRevision":new.revision().to_string(),"parentManifestChunk":old.commit().manifest_digest.to_string(),
            "successorManifestChunk":new.commit().manifest_digest.to_string(),"enrollment":p.marker,
            "actualSourceTopologyUnchanged":true,"checkpointTransferred":false}))
    })
}
pub(crate) fn stage_plan(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    if q["construct"]!=true||q["edit"]!=true||q["standaloneSpatialEnrollmentSuccessor"]!=true||!matches!(q["profile"].as_str(),Some("E03"|"E04"))||
        q.as_object().is_none_or(|r|r.keys().any(|k|!matches!(k.as_str(),"construct"|"edit"|"standaloneSpatialEnrollmentSuccessor"|"namespace"|"profile"|
            "baseFile"|"expectedRevision"|"path"|"stagingPath"|"maximumCandidateBytes"|"budget"|"trustedKeys"|"revokedKeys"|"minimumEpochs"|"signingKeyFile"|"authorityEpoch"))){
        return Err("E_PERMISSION: exact private E03 source successor request".into());
    }
    let trust=crate::native_construct::trust(q)?;
    let old=crate::native_open::reader(std::path::Path::new(operative::field(q,"baseFile")?),crate::native_storage::limits(b.limits.memory_bytes)?,
        Some(operative::field(q,"expectedRevision")?.parse()?),Some(&trust),b)?;
    if old.manifest().manifest.namespace.to_string()!=operative::field(q,"namespace")?||old.manifest().manifest.profile.map(|v|v.to_string()).as_deref()!=q["profile"].as_str(){return Err("E_AUTHORITY: exact source owner and profile".into());}
    let available=b.limits.memory_bytes.checked_sub(old.resident_bytes()?).filter(|v|*v>=1<<20).ok_or("E_RESOURCE_EXHAUSTED: actual source owner reader")?;
    b.with_memory_cap(available,|b|{
        let p=patch(&old,None,b)?;let m=&old.manifest().manifest;let mut exports=Map::new();
        for(name,export)in &m.exports{b.branch()?;let original=closure(&old,export.closure,b)?;
            if !original.roots.iter().any(|e|p.changes.iter().any(|ch|e.target.digest==ch.old)){continue;}
            if original.operation!=*name||original.roots.iter().any(|e|e.scope!=*name||e.class!=neutral::identity::DependencyClass::Operative){
                return Err("E_MODEL: actual spatial source closure".into());}
            let roots=original.roots.iter().map(|edge|->Result<Value>{
                if let Some(ch)=p.changes.iter().find(|ch|ch.old==edge.target.digest){Ok(json!({"table":"objects","id":ch.id.to_string()}))}
                else{projection(&edge.target.value())}
            }).collect::<Result<Vec<_>>>()?;
            exports.insert(name.clone(),json!({"object":export.object.to_string(),"contract":export.contract.to_string(),"policy":projection(&export.policy)?,"closureRoots":roots}));
        }
        if !exports.contains_key("asterion.profile"){return Err("E_MODEL: actual source profile closure".into());}
        let mut result=q.clone();result.as_object_mut().unwrap().remove("standaloneSpatialEnrollmentSuccessor");
        result["spatialEnrollmentCandidate"]=json!(true);result["authorityEpoch"]=json!(old.manifest().signatures[0].scope.epoch);
        let changed=p.changes.into_iter().map(|ch|(ch.id.to_string(),ch.value)).collect::<Map<_,_>>();
        result["records"]=json!({"objects":changed,"mechanisms":{},"assertions":{},"relations":{}});
        result["chunks"]=json!([]);result["exports"]=Value::Object(exports);result["discovery"]=p.discovery;
        Ok(result)
    })
}


#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn curriculum_delta_preserves_every_other_program_and_source_field()->Result<()>{
        let schema=json!({"properties":{"components":{"maxItems":20,"items":{"properties":{"id":{"type":"string","maxLength":64}}}},
            "materials":{"maxItems":10,"items":{"properties":{"id":{"type":"string","maxLength":64}}}},
            "surfaceConstruction":{"properties":{"components":{"items":{"properties":{"component":{"type":"string"}}}}}}}});
        let profile=json!({"type":"asterion:profile","payload":{"data":{"domain":"E03","ownedModelState":"untrained-source",
            "standaloneGeometrySeed":{"schema":"asterion.standalone-geometry-training-source/1","profile":"E03",
                "sourceTier":{"id":"professional-source-brief-v7","declaredTrainableParameters":627367224}},
            "architectureProviderOperations":{"E03":["provider"]},"geometryCorpusTrainingProfiles":{"provider":{
                "rolePreparations":{"native-surface":[{"selection":{"geometryViewStudy":{"role":"surface-assembly"}}}],
                    "native-conditioning":[{"selection":{"original":"unchanged"}}]}}}}}});
        let provider=json!({"type":"owned:native-program","payload":{"body":{"bindings":[{"name":"source","value":{"args":[{"value":{
            "nativeSourceBriefTraining":BRIEF,"geometryProduction":{"schema":schema},"existingCompetence":"retained"}}]}},
            {"name":"actualGraph","value":{"parameters":{"large":{"shape":[300,700],"initializer":"same"}}}}]}}});
        let (mut next_profile,mut next_provider,marker)=records(&profile,&provider)?;
        assert_eq!(marker["sourceTier"]["id"],"professional-hierarchy-v8");
        assert_eq!(marker["sourceTier"]["declaredTrainableParameters"],627367224);
        let study=&mut next_profile["payload"]["data"]["geometryCorpusTrainingProfiles"]["provider"]["rolePreparations"]["native-surface"][0]["selection"]["geometryViewStudy"];
        assert_eq!(study["hierarchicalSurfaceCurriculum"],HIER);assert_eq!(study["hierarchyNameCapacity"],64);
        study.as_object_mut().unwrap().remove("hierarchicalSurfaceCurriculum");study.as_object_mut().unwrap().remove("hierarchyNameCapacity");
        next_profile["payload"]["data"]["standaloneGeometrySeed"]=profile["payload"]["data"]["standaloneGeometrySeed"].clone();
        next_provider["payload"]["body"]["bindings"][0]["value"]["args"][0]["value"].as_object_mut().unwrap().remove("nativeHierarchyTraining");
        assert_eq!(next_profile,profile);assert_eq!(next_provider,provider);
        Ok(())
    }
}
