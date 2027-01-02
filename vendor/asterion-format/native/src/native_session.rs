//! Checkpoint 19 files use the existing host/C/JNI session and viewer surfaces.
//! This is an indexed package binding, not another application or service.
use crate::{neutral::{self,cbor,ChunkRead,ChunkWrite,ChunkKind,
    container::{Reader,Writer,ReadLimits,AuthorityState},identity::{Digest,SemanticId,NamespaceId,TrustedKeys,Profile,SignedManifest,AuthorityScope},
    merkle::{MerkleMap,RangeCursor},closure::ChunkRef},operative::{self,Budget,Limits,Snapshot},Result};
use serde_json::{json,Value};
use unicode_normalization::UnicodeNormalization;
use std::{collections::{BTreeMap,BTreeSet},io::Read,path::{Path,PathBuf},str::FromStr,
    sync::{Arc,Mutex,atomic::{AtomicBool,Ordering}}};
#[path="native_edit.rs"]mod edit;
#[path="native_art_comparison.rs"]mod art_comparison;
#[path="native_save_e03.rs"]mod save_e03;
#[path="native_task_stage.rs"]mod task_stage;
#[path="native_mechanism_continuation.rs"]mod mechanism_continuation;
#[path="native_action_tasks.rs"]mod action_tasks;
#[path="native_action_forms.rs"]mod action_forms;
#[path="native_structural_correction.rs"]mod structural_correction;
#[path="native_recognition_correction.rs"]mod recognition_correction;
#[path="native_recognition_concepts.rs"]pub(crate) mod recognition_concepts;
#[path="native_temporal_study.rs"]mod temporal_study;
#[path="native_identification_route.rs"]mod identification_route;
#[path="native_identification_sequence.rs"]mod identification_sequence;
#[path="native_animation_interface.rs"]mod animation_interface;
#[path="native_planar_animation_interface.rs"]mod planar_animation_interface;
#[path="native_spatial_animation_interface.rs"]mod spatial_animation_interface;
#[path="native_surface_interface.rs"]mod surface_interface;
#[path="native_task_cache.rs"]mod task_cache;
#[path="native_projection_head.rs"]mod projection_head;
#[path="native_projection_cache.rs"]mod projection_execution;
#[path="native_candidate_postings.rs"]mod candidate_postings;
#[path="native_e08_perception_cache.rs"]mod e08_perception_cache;
#[path="native_memory.rs"]mod memory;
#[path="native_registration.rs"]mod registration;
#[path="native_input_store.rs"]pub(super) mod input_store;
#[path="native_input.rs"]mod input;
#[path="native_callbacks.rs"]mod callbacks;
#[path="native_library_port.rs"]pub(crate) mod library_port;
#[path="native_production.rs"]mod production;
#[path="native_resource_buffer.rs"]mod resource_buffer;
#[path="owned_image_resource.rs"]mod image_resource;
#[cfg(target_os="android")]
pub(crate) use image_resource::{DecodedFrame as DecodedVideoFrame,measure_decoded_frame as measure_decoded_video_frame};
#[cfg(target_os="android")]
#[path="owned_video_frame_measurement.rs"]pub(crate) mod video_frame_measurement;
#[path="native_raster_survey.rs"]mod raster_survey;
#[path="native_canvas.rs"]mod canvas;
pub(crate) use canvas::literal_direction::selected_training_page as artwork_literal_training_page;
#[path="native_methodology_bound_execution.rs"]mod methodology_bound_execution;
#[path="native_nexus_signed_task.rs"]mod nexus_signed_task;
#[path="native_animation_sequence.rs"]mod animation_sequence;
#[path="native_sound_sequence.rs"]pub(crate) mod sound_sequence;
#[path="text_specialist_plan.rs"]pub(crate) mod text_specialists;
#[path="native_sound_riff.rs"]mod sound_riff;
#[path="native_voice_phrase.rs"]mod voice_phrase;
#[path="native_learning_origin.rs"]mod learning_origin;
#[path="native_stereo_window.rs"]mod stereo_window;
#[path="native_production_probe.rs"]mod production_probe;
#[path="owned_audio_resource.rs"]mod audio_resource;
#[path="owned_video_resource.rs"]mod video_resource;
#[path="owned_video_spatial_source.rs"]mod spatial_video_resource;
#[cfg(target_os="android")]
pub(crate) fn observe_original_video(q:&Value,info:&Value,b:&mut Budget<'_>,read:impl FnMut(u64,u64,&mut Budget<'_>)->Result<Vec<u8>>)->Result<Value>{
    video_resource::condition(q,info,b,read)
}
use resource_buffer::{NativeBuffer,RestoredProduction,RestoredBuffers};
#[path="native_snapshot.rs"]mod scoped_snapshot;
#[path="native_conformance.rs"]mod conformance;
#[path="native_semantic_conformance.rs"]mod semantic_conformance;
#[path="native_invocation.rs"]mod invocation;
#[path="native_wire.rs"]mod wire;
#[path="native_graph.rs"]mod graph;
#[path="native_staged_reads.rs"]mod staged_reads;
#[path="native_canonical_session.rs"]mod canonical_session;
#[path="native_k07_evolution.rs"]pub(crate) mod k07_evolution;
#[path="native_knowledge_evolution_direct.rs"]mod knowledge_evolution_direct;
#[path="native_nexus_receipt.rs"]mod nexus_receipt;
#[path="native_experience.rs"]mod experience;
#[path="native_direct_experience.rs"]mod direct_experience;
#[path="native_creative_tasks.rs"]mod creative_tasks;
#[path="native_quality_review.rs"]mod quality_review;
#[path="native_text_selection.rs"]mod text_selection;
#[path="native_experience_publish.rs"]mod experience_publish;
#[path="native_learning_cycle.rs"]mod learning_cycle;
#[path="native_manifest_metadata.rs"]mod manifest_metadata;
#[path="native_character_identity_facts.rs"]mod character_identity_facts;
#[path="native_acquisition.rs"]mod acquisition;
#[path="native_acquisition_storage.rs"]pub(crate) mod acquisition_storage;
#[path="initial_acquisition.rs"]mod initial_acquisition;
pub(crate) use initial_acquisition::construct_architecture;
#[cfg(test)] pub(crate) use initial_acquisition::{rebuild_neutral_architecture,artwork_corpus_publication_heads};
pub(crate) use initial_acquisition::{animation_spatial_source_successor,standalone_sound_seed_plan,standalone_animation_seed_plan,standalone_geometry_seed_plan,standalone_image_seed_plan,artwork_corpus_tokenizer,verify_artwork_corpus_heads,verify_artwork_corpus_texture,visual_fields,visual_selected_page,visual_relational_selected_page,visual_spatial_selected_page,typed_geometry};
#[path="native_acquisition_corpus.rs"]mod acquisition_corpus;
#[path="native_corpus_acquisition.rs"]mod corpus_acquisition;
#[path="native_visual_foundation.rs"]mod visual_foundation;
#[path="native_creator.rs"]mod creator;
#[path="native_collection.rs"]mod collection;
#[path="native_research.rs"]mod research;
#[path="native_portrait_reference.rs"]mod portrait_reference;

// Only expose recorded source use, never arbitrary caller-supplied receipt
// data, tokens, or a new operation lease. The caller still needs a scoped
// source grant to open any object identified by this page.
fn optional_page_integer(q:&Value,key:&str,default:usize)->Result<usize>{
    match q.get(key){
        None|Some(Value::Null)=>Ok(default),
        Some(value)=>Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: exact nonnegative consumption page ordinal")?)?),
    }
}
fn result_consumption_rows(value:&Value)->Result<&[Value]>{
    if value.is_null(){return Ok(&[]);}
    value.as_array().map(Vec::as_slice).ok_or_else(||"E_INTEGRITY: retained result consumption roster".into())
}
fn project_result_consumption(rows:&[Value],after:usize,limit:usize,b:&mut Budget<'_>)->Result<Value>{
    if limit==0||limit>16||after>rows.len(){return Err("E_RANGE: retained consumption page".into());}
    let end=after.saturating_add(limit).min(rows.len());
    let mut admitted=Vec::new();
    let mut memory=4096u64;
    for row in &rows[after..end]{
        b.check()?;
        let access=operative::field(row,"leaseOperation")?;
        if !matches!(access,"query"|"invoke")||row["consistency"]!="historically_verified"{
            return Err("E_INTEGRITY: retained consumption observation".into());
        }
        let namespace=operative::field(row,"namespace")?;
        let revision=operative::field(row,"revision")?;
        let mut extent=namespace.len().checked_add(revision.len()).ok_or("E_LIMIT: retained consumption source")?;
        for key in ["operation","object","selector"]{
            match row.get(key){
                None|Some(Value::Null)=>{},
                Some(value)=>{
                    let field=value.as_str().ok_or("E_INTEGRITY: recorded consumption locator")?;
                    extent=extent.checked_add(field.len()).ok_or("E_LIMIT: retained consumption locator")?;
                }
            }
        }
        let bytes=u64::try_from(extent)?;
        memory=memory.checked_add(bytes.checked_mul(4).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: consumption row projection")?)
            .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: retained consumption page memory")?;
        b.charge(bytes.div_ceil(16)+1,0)?;
        admitted.push(json!({"namespace":namespace,"revision":revision,"access":access,
            "operation":row["operation"],"object":row["object"],"selector":row["selector"]}));
    }
    Ok(json!({"recordedUses":admitted,"after":if end<rows.len(){Some(end)}else{None}}))
}

#[cfg(test)]
mod result_consumption_projection_fixtures{
    use super::*;
    #[test]
    fn exact_recorded_uses_page_without_revealing_or_regranting_source_authority(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        let actual=json!([{"namespace":"source-character","revision":"exact-older","lease":"private-token","lease_epoch":3,
            "generation":6,"caller":"private-caller","leaseOperation":"query","consistency":"historically_verified",
            "operation":"read","object":"source-character:feature","selector":"/geometry/left"},
            {"namespace":"source-motion","revision":"exact-motion","leaseOperation":"invoke","consistency":"historically_verified",
            "operation":"motion/sample","sourcePath":"private-original"}]);
        let rows=result_consumption_rows(&actual).unwrap();
        let first=project_result_consumption(rows,0,1,&mut budget).unwrap();
        assert_eq!(first["recordedUses"],json!([{"namespace":"source-character","revision":"exact-older","access":"query",
            "operation":"read","object":"source-character:feature","selector":"/geometry/left"}]));
        assert_eq!(first["after"],1);
        let second=project_result_consumption(rows,1,1,&mut budget).unwrap();
        assert_eq!(second["recordedUses"][0]["operation"],"motion/sample");
        assert!(second["recordedUses"][0].get("sourcePath").is_none());
        assert!(second["after"].is_null());
        assert!(project_result_consumption(rows,3,1,&mut budget).is_err());
        assert!(project_result_consumption(rows,0,17,&mut budget).is_err());
        let forged=json!([{"namespace":"source-character","revision":"exact-older","leaseOperation":"edit",
            "consistency":"historically_verified"}]);
        assert!(project_result_consumption(result_consumption_rows(&forged).unwrap(),0,1,&mut budget).is_err());
    }
}

// Strip routing metadata before entering the already restricted child,
// then return the exact read-only route with its document cursor/selection.
// Without it, a subsequent page request goes to the receiver as a foreign
// query instead of to the retained-output session that owns these text bytes.
fn retain_forwarded_text_route(request:&Value,result:&mut Value)->Result<()>{
    if result["protocol"]!="asterion.native-text/1"||result["operation"]!=request["operation"].as_str().unwrap_or("read")||
        result["conversationAvailable"]!=false||result["retainedCorrectionAvailable"]!=false||result.get("commandPrompt").is_some(){
        return Err("E_PERMISSION: retained written result is an inspection route only".into());
    }
    for key in ["namespace","revision","object"]{
        if request[key].as_str().is_none_or(str::is_empty)||result[key]!=request[key]{
            return Err("E_SCOPE: retained written result changed its exact source pin".into());
        }
    }
    if result["operation"]=="select"{
        let selected=result["selection"].as_object_mut().ok_or("E_INTEGRITY: exact retained text selection")?;
        for key in ["namespace","revision","object"]{
            if selected.get(key)!=request.get(key){return Err("E_SCOPE: forwarded selection changed its exact written source".into());}
        }
        selected.insert("outputView".into(),json!(true));
    }
    result["outputView"]=json!(true);
    Ok(())
}

#[cfg(test)]
mod forwarded_text_route_fixtures{
    use super::*;
    #[test]
    fn retained_text_read_and_selected_passage_keep_read_only_route_without_extra_rights(){
        let mut request=json!({"namespace":"owner","revision":"exact","object":"document","outputView":true,"operation":"read"});
        let mut page=json!({"protocol":"asterion.native-text/1","operation":"read","namespace":"owner",
            "revision":"exact","object":"document","conversationAvailable":false,"retainedCorrectionAvailable":false});
        retain_forwarded_text_route(&request,&mut page).unwrap();
        assert_eq!(page["outputView"],true);
        request["operation"]=json!("select");
        page["operation"]=json!("select");
        page["selection"]=json!({"namespace":"owner","revision":"exact","object":"document"});
        retain_forwarded_text_route(&request,&mut page).unwrap();
        assert_eq!(page["selection"]["outputView"],true);
        let mut wrong=page.clone();
        wrong["selection"]["revision"]=json!("other");
        assert!(retain_forwarded_text_route(&request,&mut wrong).is_err());
        let mut privileged=page;
        privileged["conversationAvailable"]=json!(true);
        assert!(retain_forwarded_text_route(&request,&mut privileged).is_err());
    }
}

/// Reuse the Creator's existing preservation rule at the neutral writer too.
/// Integrated E09 materialization must not lose actual playable Character
/// voice when revising a different part of its Knowledge profile.
pub(crate) fn preserve_character_voice(previous:&Value,next:&Value)->Result<()>{
    creator::store::preserve_observed_voice(previous,next)
}
pub(crate) fn protect_operational_memory(previous:Option<&Value>,next:&Value)->Result<()>{
    experience::protect_generic_change(previous,next)
}

pub(crate) fn decode_hex<const N:usize>(text:&str)->Result<[u8;N]> {
    if text.len()!=N*2{return Err("E_TYPE: key/digest extent".into());}
    let mut result=[0;N];
    for (i,pair) in text.as_bytes().chunks_exact(2).enumerate(){
        result[i]=u8::from_str_radix(std::str::from_utf8(pair)?,16)?;
    }Ok(result)
}
pub fn recognizes(path:&Path)->Result<bool>{
    let mut f=std::fs::File::open(path)?;let mut head=[0;32];
    let n=f.read(&mut head)?;Ok(neutral::container::is_neutral_header(&head[..n]))
}
// Exact literal text is a transient native-call wire value, never a new
// canonical package record type. Text in signed package CBOR stays NFC.
const LITERAL_UTF8_CALL_TAG:u64=60_004;
pub fn projection(value:&cbor::Value)->Result<Value>{projection_mode(value,false)}
fn projection_mode(value:&cbor::Value,literal_call:bool)->Result<Value>{
    Ok(match value {
        cbor::Value::Tag(LITERAL_UTF8_CALL_TAG,inner) if literal_call=>{
            let text=std::str::from_utf8(inner.bytes()?)?;
            if text.nfc().eq(text.chars()){return Err("E_ENCODING: noncanonical literal UTF8 call tag".into());}
            Value::String(text.to_owned())
        },
        cbor::Value::Tag(neutral::identity::SEMANTIC_ID_TAG,_)=>Value::String(SemanticId::from_value(value)?.to_string()),
        cbor::Value::Tag(neutral::identity::NAMESPACE_TAG,_)=>Value::String(NamespaceId::from_value(value)?.to_string()),
        cbor::Value::Tag(neutral::identity::DIGEST_TAG,_)=>Value::String(Digest::from_value(value)?.to_string()),
        cbor::Value::Tag(neutral::closure::CHUNK_REF_TAG,_)=>{
            let r=ChunkRef::from_value(value)?;let mut fields=serde_json::Map::new();fields.insert("chunk".into(),Value::String(r.digest.to_string()));fields.insert("kind".into(),json!(r.kind.0));fields.insert("bytes".into(),json!(r.raw_bytes));Value::Object(fields)
        }
        cbor::Value::Tag(tag,inner)=>{let mut fields=serde_json::Map::new();fields.insert("nativeTag".into(),json!(tag));fields.insert("value".into(),projection_mode(inner,literal_call)?);Value::Object(fields)},
        cbor::Value::Bytes(bytes)=>json!({"nativeBytes":bytes}),
        cbor::Value::Array(a)=>Value::Array(a.iter().map(|v|projection_mode(v,literal_call)).collect::<Result<_>>()?),
        cbor::Value::Map(m)=>{
            let mut out=serde_json::Map::new();
            for (k,v) in m {
                let k=k.string()?.to_owned();if out.insert(k,projection_mode(v,literal_call)?).is_some(){return Err("E_ENCODING: duplicate map key".into());}
            }Value::Object(out)
        }
        _=>value.to_json()?,
    })
}
fn projected_bytes(value:&cbor::Value,maximum:u64,depth:u32)->Result<u64>{projected_bytes_mode(value,maximum,depth,false)}
fn projected_bytes_mode(value:&cbor::Value,maximum:u64,depth:u32,literal_call:bool)->Result<u64>{
    if depth>128{return Err("E_RESOURCE_EXHAUSTED: native projection depth".into());}
    let unit=std::mem::size_of::<Value>()as u64;
    let sum=|a:u64,b:u64|a.checked_add(b).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: native projection memory");
    let size=match value{
        cbor::Value::Tag(neutral::identity::SEMANTIC_ID_TAG,_)=>sum(unit,73)?,
        cbor::Value::Tag(neutral::identity::NAMESPACE_TAG,_)=>sum(unit,36)?,
        cbor::Value::Tag(neutral::identity::DIGEST_TAG,_)=>sum(unit,64)?,
        cbor::Value::Tag(neutral::closure::CHUNK_REF_TAG,_)=>sum(unit,1024+3*256+14+64)?,
        cbor::Value::Tag(LITERAL_UTF8_CALL_TAG,inner) if literal_call=>sum(unit,inner.bytes()?.len()as u64)?,
        cbor::Value::Tag(_,inner)=>sum(unit+1024+2*256+14,projected_bytes_mode(inner,maximum,depth+1,literal_call)?.saturating_sub(unit))?,
        cbor::Value::Bytes(bytes)=>sum(unit+1024+256+11,(bytes.len()as u64).checked_mul(unit).ok_or("E_LIMIT: native byte projection")?)?,
        cbor::Value::Text(text)=>sum(unit,text.len()as u64)?,
        cbor::Value::Array(values)=>{let mut total=sum(unit,(values.len()as u64).checked_mul(unit).ok_or("E_LIMIT: native projected array")?)?;for value in values{total=sum(total,projected_bytes_mode(value,maximum,depth+1,literal_call)?.saturating_sub(unit))?;}total},
        cbor::Value::Map(values)=>{let mut total=sum(unit+if values.is_empty(){0}else{1024},(values.len()as u64).checked_mul(256).ok_or("E_LIMIT: native projected map")?)?;for(key,value)in values{total=sum(total,key.string()?.len()as u64)?;total=sum(total,projected_bytes_mode(value,maximum,depth+1,literal_call)?.saturating_sub(unit))?;}total},
        _=>unit,
    };if size>maximum{return Err("E_RESOURCE_EXHAUSTED: native projection memory".into());}Ok(size)
}
pub(crate) fn projection_bounded(value:&cbor::Value,maximum:u64)->Result<Value>{projected_bytes(value,maximum,0)?;projection(value)}
impl NativeSession{
    pub(super) fn standalone_image_training_source(&self)->Option<String>{
        let manifest=&self.source.reader.manifest().manifest;
        let profile=manifest.profile?.to_string();
        if !matches!(profile.as_str(),"E01"|"E02"){return None;}
        let discovery=projection_bounded(&manifest.discovery,64*1024).ok()?;
        let seed=&discovery["standaloneImageSeed"];
        if seed["schema"]=="asterion.standalone-image-training-source/1"&&seed["profile"]==profile{
            Some(profile)
        }else{None}
    }
    pub(super) fn standalone_geometry_training_source(&self)->Option<String>{
        let manifest=&self.source.reader.manifest().manifest;
        if manifest.profile?.to_string()!="E03"{return None;}
        let discovery=projection_bounded(&manifest.discovery,64*1024).ok()?;
        let seed=&discovery["standaloneGeometrySeed"];
        if seed["schema"]=="asterion.standalone-geometry-training-source/1"&&seed["profile"]=="E03"{Some("E03".into())}else{None}
    }
    pub(super) fn standalone_animation_training_source(&self)->Option<String>{
        let manifest=&self.source.reader.manifest().manifest;
        if manifest.profile?.to_string()!="E04"{return None;}
        let discovery=projection_bounded(&manifest.discovery,64*1024).ok()?;
        let seed=&discovery["standaloneAnimationSeed"];
        if seed["schema"]=="asterion.standalone-animation-training-source/1"&&seed["profile"]=="E04"{Some("E04".into())}else{None}
    }
    pub(super) fn standalone_sound_training_source(&self)->Option<String>{
        let manifest=&self.source.reader.manifest().manifest;
        if manifest.profile?.to_string()!="E05"{return None;}
        let discovery=projection_bounded(&manifest.discovery,64*1024).ok()?;
        let seed=&discovery["standaloneSoundSeed"];
        if seed["schema"]=="asterion.standalone-sound-training-source/1"&&seed["profile"]=="E05"{Some("E05".into())}else{None}
    }

}

/// Input, decoded native tree and host projection share this one live-memory
/// grant. In particular a byte string cannot expand to millions of JSON number
/// slots before the host notices its decoded size.
/// Transient typed calls share the real admitted memory grant, not the
/// neutral persisted-record decoder's fixed item count. Each CBOR item
/// occupies at least one byte; actual heap allocations are bounded separately.
pub(crate) fn literal_call_codec(maximum:u64)->Result<cbor::Limits>{
    let bytes=usize::try_from(maximum)?;
    Ok(cbor::Limits{bytes:bytes/4,items:bytes/4,depth:128})
}
pub(crate) fn decode_projection(bytes:&[u8],maximum:u64)->Result<Value>{decode_projection_mode(bytes,maximum,false)}
pub(crate) fn decode_literal_call_projection(bytes:&[u8],maximum:u64)->Result<Value>{decode_projection_mode(bytes,maximum,true)}
fn decode_projection_mode(bytes:&[u8],maximum:u64,literal_call:bool)->Result<Value>{
    let available=maximum.checked_sub(bytes.len()as u64).ok_or("E_RESOURCE_EXHAUSTED: native decode input memory")?;
    let codec=if literal_call{literal_call_codec(maximum)?}else{cbor::Limits::default()};
    let native=cbor::decode_bounded(bytes,codec,usize::try_from(available)?)?;
    let remaining=available.checked_sub(cbor::value_bytes(&native,available)?).ok_or("E_RESOURCE_EXHAUSTED: native decode/projection memory")?;
    projected_bytes_mode(&native,remaining,0,literal_call)?;projection_mode(&native,literal_call)
}
/// Reverse the explicit host projection without turning arbitrary digest text
/// into dependencies. Only the typed chunk wrapper becomes a closure reference.
pub fn native_value(value:&Value)->Result<cbor::Value>{native_value_mode(value,false)}
pub(crate) fn native_call_value(value:&Value)->Result<cbor::Value>{native_value_mode(value,true)}
fn native_value_mode(value:&Value,literal_call:bool)->Result<cbor::Value>{
    if literal_call {
        if let Some(text)=value.as_str(){
            if !text.is_ascii()&&!text.nfc().eq(text.chars()){
                return Ok(cbor::Value::Tag(LITERAL_UTF8_CALL_TAG,Box::new(cbor::Value::Bytes(text.as_bytes().to_vec()))));
            }
        }
    }
    if let Some(o)=value.as_object(){
        if o.len()==3 && o.contains_key("chunk")&&o.contains_key("kind")&&o.contains_key("bytes") {
            return Ok(ChunkRef{digest:Digest::from_str(operative::field(value,"chunk")?)?,
                kind:ChunkKind(u16::try_from(value["kind"].as_u64().ok_or("E_TYPE: chunk kind")?)?),
                raw_bytes:value["bytes"].as_u64().ok_or("E_TYPE: chunk bytes")?}.value());
        }
        if o.len()==1&&o.contains_key("nativeBytes") {
            let bytes=value["nativeBytes"].as_array().ok_or("E_TYPE: native byte projection")?.iter()
                .map(|value|Ok(u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?)).collect::<Result<Vec<_>>>()?;
            return Ok(cbor::Value::Bytes(bytes));
        }
        if o.len()==2&&o.contains_key("nativeTag")&&o.contains_key("value") {
            let tag=value["nativeTag"].as_u64().ok_or("E_TYPE: native tag")?;
            if literal_call&&tag==LITERAL_UTF8_CALL_TAG{return Err("E_TYPE: reserved native literal call tag".into());}
            return Ok(cbor::Value::Tag(tag,Box::new(native_value_mode(&value["value"],literal_call)?)));
        }
        return Ok(cbor::Value::Map(o.iter().map(|(k,v)|{
            // These are semantic positions in the host projection, rather
            // than an inference that every digest-looking string is a link.
            let value=if k=="id"&&v.as_str().is_some_and(|s|SemanticId::from_str(s).is_ok()) {
                SemanticId::from_str(v.as_str().ok_or("E_TYPE: semantic ID")?)?.value()
            }else{native_value_mode(v,literal_call)?};
            if literal_call&&!k.is_ascii()&&!k.nfc().eq(k.chars()){return Err("E_ENCODING: non-NFC native call field key".into());}
            Ok((cbor::Value::text(k),value))
        }).collect::<Result<_>>()?));
    }
    if let Some(a)=value.as_array(){return Ok(cbor::Value::Array(a.iter().map(|v|native_value_mode(v,literal_call)).collect::<Result<_>>()?));}
    cbor::Value::from_json(value)
}
pub(super) fn contains_noncanonical_literal(value:&Value,b:&mut Budget<'_>)->Result<bool>{
    b.check()?;b.charge(1,0)?;
    match value{
        Value::String(text)=>{b.charge(text.len()as u64,0)?;Ok(!text.is_ascii()&&!text.nfc().eq(text.chars()))},
        Value::Array(values)=>{for item in values{if contains_noncanonical_literal(item,b)?{return Ok(true);}}Ok(false)},
        Value::Object(values)=>{for(key,item)in values{b.charge(key.len()as u64,0)?;if (!key.is_ascii()&&!key.nfc().eq(key.chars()))||contains_noncanonical_literal(item,b)?{return Ok(true);}}Ok(false)},
        _=>Ok(false)
    }
}
/// Preserve native tag and byte distinctions on unchanged portions of an edit.
/// Human projections cannot silently erase a type just by round-tripping JSON.
fn merge_native(before:&cbor::Value,after:&Value)->Result<cbor::Value>{
    if projection(before)?==*after{return Ok(before.clone());}
    match (before,after) {
        (cbor::Value::Map(old),Value::Object(new))=>Ok(cbor::Value::Map(new.iter().map(|(key,value)|{
            let old=old.iter().find(|(k,_)|matches!(k,cbor::Value::Text(s) if s==key));
            Ok((cbor::Value::text(key),match old{Some((_,v))=>merge_native(v,value)?,None=>native_value(value)?}))
        }).collect::<Result<_>>()?)),
        (cbor::Value::Array(old),Value::Array(new))=>Ok(cbor::Value::Array(new.iter().enumerate().map(|(i,v)|{
            match old.get(i){Some(b)=>merge_native(b,v),None=>native_value(v)}
        }).collect::<Result<_>>()?)),
        _=>native_value(after),
    }
}
pub(crate) fn verify_statement(trust:&TrustedKeys,issuer:&str,domain:&str,body:&Value,proof:&Value)->Result<String>{
    verify_statement_with(trust,issuer,proof,||operative::digest(domain,body))
}
fn verify_statement_with(trust:&TrustedKeys,issuer:&str,proof:&Value,fingerprint:impl FnOnce()->Result<String>)->Result<String>{
    let namespace=NamespaceId::from_str(issuer)?;
    let key=decode_hex::<32>(operative::field(proof,"publicKey")?)?;
    if trust.revoked.contains(&key)||!trust.keys.get(&namespace).is_some_and(|keys|keys.contains(&key)){
        return Err("E_AUTHORITY: signed statement issuer is not trusted".into());
    }
    let fingerprint=fingerprint()?;
    let signature=ed25519_dalek::Signature::from_bytes(&decode_hex::<64>(operative::field(proof,"signature")?)?);
    ed25519_dalek::VerifyingKey::from_bytes(&key)?.verify_strict(fingerprint.as_bytes(),&signature)?;
    Ok(fingerprint)
}
fn kind(name:&str)->Result<ChunkKind>{
    match name{"objects"=>Ok(ChunkKind::OBJECT),"assertions"=>Ok(ChunkKind::ASSERTION),
        "relations"=>Ok(ChunkKind::RELATION),"mechanisms"=>Ok(ChunkKind::MECHANISM),_=>Err("E_TYPE: semantic kind".into())}
}
pub struct PackageSnapshot {pub reader:Arc<Reader>,namespace:String,revision:String}
impl PackageSnapshot {
    pub fn new(reader:Arc<Reader>)->Self{
        Self{namespace:reader.manifest().manifest.namespace.to_string(),revision:reader.revision().to_string(),reader}
    }
    fn index(&self,kind:&str)->MerkleMap{MerkleMap{root:self.reader.manifest().manifest.semantic_roots.get(kind).copied()}}
    fn decode_record(&self,expected:ChunkKind,id:&str,hash:Digest,b:&mut Budget<'_>)->Result<Value>{
        let reference=self.reader.reference(hash)?;b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;
        let chunk=self.reader.get_bounded(hash,b.limits.memory_bytes,b.cancellation())?;
        if chunk.kind!=expected{return Err("E_INTEGRITY: semantic kind disagrees with table".into());}
        let value=decode_projection(&chunk.bytes,b.limits.memory_bytes)?;
        if value["id"]!=id{return Err("E_INTEGRITY: stable record ID".into());}Ok(value)
    }
}
impl Snapshot for PackageSnapshot {
    fn namespace(&self)->&str{&self.namespace}
    fn revision(&self)->&str{&self.revision}
    fn record(&self,table:&str,id:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        let record_kind=kind(table)?;let id=SemanticId::from_str(id)?;
        if id.namespace.to_string()!=self.namespace{return Err("E_SCOPE: foreign namespace record".into());}
        b.charge(1,0)?;
        let memory=b.limits.memory_bytes;let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;let cancel=b.cancellation();
        let store=self.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory)},cancel);
        self.reader.verify_semantic_index(table,&store,maximum,usize::try_from(memory)?,cancel)?;
        let hash=self.index(table).get(&store,&id.key())?;drop(store);
        hash.map(|h|self.decode_record(record_kind,&id.to_string(),h,b)).transpose()
    }
    fn scan(&self,table:&str,after:Option<&str>,limit:usize,b:&mut Budget<'_>)->Result<Vec<(String,Value)>>{
        let record_kind=kind(table)?;let map=self.index(table);
        let after=after.map(SemanticId::from_str).transpose()?;
        if after.is_some_and(|id|id.namespace.to_string()!=self.namespace){return Err("E_SCOPE: range namespace".into());}
        let cursor=after.map(|id|RangeCursor{root:map.root,after:id.key().to_vec(),end_exclusive:None});
        let cancel=b.cancellation();let memory=b.limits.memory_bytes;let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;
        let store=self.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory)},cancel);
        self.reader.verify_semantic_index(table,&store,maximum,usize::try_from(memory)?,cancel)?;
        let page=map.range(&store,&[],None,cursor.as_ref(),limit.min(100_000),maximum,cancel)?;drop(store);
        let mut live=(page.entries.capacity()as u64).checked_mul(96).filter(|n|*n<=memory).ok_or("E_RESOURCE_EXHAUSTED: semantic page storage")?;page.entries.into_iter().map(|(key,hash)|{
            if key.len()!=32{return Err("E_INTEGRITY: semantic index key extent".into());}
            let id=SemanticId{namespace:NamespaceId(key[..16].try_into()?),local:key[16..].try_into()?};id.validate()?;
            let text=id.to_string();let available=b.limits.memory_bytes.checked_sub(live).ok_or("E_RESOURCE_EXHAUSTED: retained scan page")?;
            let saved=b.limits.memory_bytes;b.limits.memory_bytes=available;let decoded=self.decode_record(record_kind,&text,hash,b);b.limits.memory_bytes=saved;let value=decoded?;
            live=live.checked_add(crate::native_program::value_bytes(&value,memory,0)?+text.capacity()as u64+64).filter(|n|*n<=memory).ok_or("E_RESOURCE_EXHAUSTED: scan page memory")?;Ok((text,value))
        }).collect()
    }
    fn related(&self,id:&str,role:Option<&str>,b:&mut Budget<'_>)->Result<Vec<Value>>{
        let mut result=Vec::new();let mut after=None;let memory=b.limits.memory_bytes;let mut retained=0u64;
        // A missing disposable adjacency index retains an exact canonical scan.
        // It must exhaust the pinned range or report the resource boundary.
        loop {
            b.limits.memory_bytes=memory.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: retained relation selection")?;
            let scanned=self.scan("relations",after.as_deref(),256,b);b.limits.memory_bytes=memory;let page=scanned?;
            if page.is_empty(){break;}
            let page_bytes=page.iter().try_fold((page.capacity()as u64)*64,|sum,(key,value)|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(value,memory,0)?).and_then(|n|n.checked_add(key.capacity()as u64)).filter(|n|*n<=memory).ok_or_else(||"E_RESOURCE_EXHAUSTED: relation page memory".into())})?;
            for (key,relation) in &page {
                after=Some(key.clone());
                let body=relation.get("payload").unwrap_or(relation);
                let applicable=body["ports"].as_object().is_some_and(|p|p.values().any(|v|v==id||v["object"]==id||v.as_array().is_some_and(|a|a.iter().any(|v|v==id||v["object"]==id))));
                if applicable&&role.is_none_or(|r|body["role"]==r||relation["type"]==r){
                    let extent=crate::native_program::value_bytes(body,memory,0)?.checked_add(key.len()as u64+256).ok_or("E_LIMIT: relation projection extent")?;
                    if retained.checked_add(page_bytes).and_then(|n|n.checked_add(extent)).is_none_or(|n|n>memory){return Err("E_RESOURCE_EXHAUSTED: selected relations memory".into());}
                    b.charge(extent.div_ceil(64),0)?;retained=retained.checked_add(extent).ok_or("E_LIMIT: retained relation extent")?;
                    let mut projection=body.clone();projection["id"]=json!(key);result.push(projection);
                }
            }
            if page.len()<256{break;}
        }Ok(result)
    }
}

/// Verify each contributing chunk under the caller's live resource grant.
/// A range read may select a few bytes, but hashing/decompression still charges
/// the complete native chunk that was actually needed to authenticate them.
#[derive(Clone,Copy)]
struct ResourceSpan{digest:Digest,first:u64,end:u64,offset:u64}
/// Operation-local lookup for a single authorized immutable resource. The
/// table derives only from the actual package descriptor and reader; it is
/// never reused across revisions or returned as original evidence itself.
pub(crate) struct ResourceReadPlan{reader:Arc<Reader>,size:u64,spans:Vec<ResourceSpan>}
impl ResourceReadPlan{
    pub(crate) fn memory(&self)->Result<u64>{
        u64::try_from(self.spans.capacity())?.checked_mul(std::mem::size_of::<ResourceSpan>()as u64)
            .and_then(|n|n.checked_add(512)).ok_or_else(||"E_LIMIT: packed original span table".into())
    }
    fn compile(source:&PackageSnapshot,resource:&Value,b:&mut Budget<'_>)->Result<Option<Self>>{
        resource["size"].as_u64().ok_or("E_TYPE: resource size")?;
        let chunks=resource["chunks"].as_array().ok_or("E_TYPE: resource chunks")?;
        if chunks.len()<=8{return Ok(None);}
        let held=crate::native_program::value_bytes(resource,b.limits.memory_bytes,0)?;
        Self::build(source,resource,b.limits.memory_bytes.saturating_sub(held),b)
    }
    // One query only. Condense the already clipped descriptor into checked
    // spans before decoding any original. Do not reduce decoder headroom:
    // replace the chunk list only when its complete index fits the vacated
    // space AND the two fit together during conversion.
    fn for_projection(source:&PackageSnapshot,record:&mut Value,b:&mut Budget<'_>)->Result<Option<Self>>{
        let held=crate::native_program::value_bytes(record,b.limits.memory_bytes,0)?;
        let info=&record["payload"];
        let reclaim=crate::native_program::value_bytes(&info["chunks"],held,0)?
            .saturating_sub(std::mem::size_of::<Value>()as u64);
        let free=reclaim.min(b.limits.memory_bytes.saturating_sub(held));
        let plan=Self::build(source,info,free,b)?;
        if plan.is_some(){drop(record["payload"]["chunks"].take());}
        Ok(plan)
    }
    fn build(source:&PackageSnapshot,resource:&Value,free:u64,b:&mut Budget<'_>)->Result<Option<Self>>{
        let size=resource["size"].as_u64().ok_or("E_TYPE: resource size")?;
        let chunks=resource["chunks"].as_array().ok_or("E_TYPE: resource chunks")?;
        let planned=u64::try_from(chunks.len())?.checked_mul(std::mem::size_of::<ResourceSpan>()as u64)
            .and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: packed original resource span table")?;
        if planned>free{return Ok(None);}
        let mut plan=Self{reader:Arc::clone(&source.reader),size,spans:Vec::new()};
        plan.spans.try_reserve_exact(chunks.len())?;
        if plan.memory()?>free{return Ok(None);}
        let mut logical=0u64;
        for chunk in chunks{
            let span=resource_span(&plan.reader,chunk,logical,size,b)?;
            logical=span.end;plan.spans.push(span);
        }
        if logical!=size{return Err("E_INTEGRITY: resource slice coverage".into());}
        Ok(Some(plan))
    }
    /// The caller reserves memory() for the complete reader lifetime. The
    /// range and actual selected physical records remain checked on each use.
    pub(crate) fn read(&self,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        self.project(start,end,b,None)
    }
    fn project(&self,start:u64,end:u64,b:&mut Budget<'_>,mut memo:Option<&mut MediaRecord>)->Result<Vec<u8>>{
        b.check()?;
        let length=end.checked_sub(start).filter(|n|end<=self.size&&*n<=b.limits.output_bytes&&*n<=b.limits.memory_bytes/4)
            .ok_or("E_RESOURCE_EXHAUSTED: native resource range output")?;
        if length==0{return Ok(Vec::new());}
        let available=b.limits.memory_bytes.checked_sub(length).filter(|n|*n>0)
            .ok_or("E_RESOURCE_EXHAUSTED: original resource range result memory")?;
        if let Some(m)=memo.as_deref_mut(){m.keep_within(available);}
        let mut result=Vec::new();result.try_reserve_exact(usize::try_from(length)?)?;
        b.charge(u64::from(usize::BITS-self.spans.len().leading_zeros())+1,0)?;
        let at=self.spans.partition_point(|span|span.end<=start);
        for span in self.spans[at..].iter().take_while(|span|span.first<end){
            b.charge(1,0)?;
            if let Some(m)=memo.as_deref_mut(){
                m.append(&self.reader,*span,start,end,available,&mut result,b)?;
            }else{append_resource_span(&self.reader,*span,start,end,available,&mut result,b)?;}
        }
        if u64::try_from(result.len())?!=length{return Err("E_INTEGRITY: packed original resource slice coverage".into());}
        Ok(result)
    }
}
fn resource_span(reader:&Reader,item:&Value,logical:u64,size:u64,b:&mut Budget<'_>)->Result<ResourceSpan>{
    b.charge(1,0)?;
    let declared=item.get("reference").unwrap_or(item);
    let reference=reader.reference(Digest::from_str(operative::field(declared,"chunk")?)?)?;
    if declared["kind"].as_u64()!=Some(u64::from(reference.kind.0))||declared["bytes"].as_u64()!=Some(reference.raw_bytes){
        return Err("E_INTEGRITY: resource reference".into());
    }
    let count=item["length"].as_u64().unwrap_or(reference.raw_bytes);
    let offset=item["offset"].as_u64().unwrap_or(0);
    if offset.checked_add(count).is_none_or(|value|value>reference.raw_bytes){return Err("E_RANGE: native chunk subrange".into());}
    let end=logical.checked_add(count).filter(|value|*value<=size).ok_or("E_INTEGRITY: resource declared extent")?;
    Ok(ResourceSpan{digest:reference.digest,first:logical,end,offset})
}
// Owned by one clipped media query under a fixed read partition. The
// decoder drops its logical block before requesting the next one. A
// previously authenticated physical record can therefore back consecutive
// subranges without re-reading and inflating the same record each time.
// Never shared across leases, host calls, snapshots or measurement tiles.
#[derive(Default)]
struct MediaRecord(Option<(Digest,Vec<u8>)>);
impl MediaRecord{
    fn keep_within(&mut self,available:u64){
        if self.0.as_ref().is_some_and(|(_,raw)|raw.capacity()as u64>available){self.0=None;}
    }
    fn append(&mut self,reader:&Reader,span:ResourceSpan,start:u64,end:u64,available:u64,out:&mut Vec<u8>,b:&mut Budget<'_>)->Result<()>{
        let from=span.offset.checked_add(start.saturating_sub(span.first)).ok_or("E_LIMIT: original range")?;
        let until=span.offset.checked_add(end.min(span.end)-span.first).ok_or("E_LIMIT: original range")?;
        b.check()?;
        self.keep_within(available);
        if self.0.as_ref().is_none_or(|(digest,_)|*digest!=span.digest){
            self.0=None; // No two decoded physical records overlap.
            let cancel=b.cancellation();
            let debit=std::cell::RefCell::new(&mut *b);
            let charge=|work,bytes|debit.borrow_mut().charge(work,bytes);
            if reader.requires_native_stream(span.digest,available)?{
                // The provisional result lives only in the caller's private
                // output buffer. No byte reaches a decoder until the entire
                // raw or Zstandard record has passed framing and digest checks.
                let mut offset=0u64;let old=out.len();
                reader.visit_native_metered(span.digest,available,cancel,&charge,&mut |block|{
                    let next=offset.checked_add(block.len()as u64).ok_or("E_LIMIT: streamed resource position")?;
                    let lo=from.max(offset);let hi=until.min(next);
                    if hi>lo{
                        charge((hi-lo).div_ceil(64),0)?;
                        out.extend_from_slice(&block[usize::try_from(lo-offset)?..usize::try_from(hi-offset)?]);
                    }
                    offset=next;Ok(())
                })?;
                if out.len().checked_sub(old)!=Some(usize::try_from(until-from)?){
                    return Err("E_INTEGRITY: streamed resource coverage".into())
                }
                return Ok(())
            }
            let raw=reader.get_metered(span.digest,available,cancel,&charge)?.bytes;
            if raw.capacity()as u64>available{return Err("E_RESOURCE_EXHAUSTED: retained media record".into())}
            self.0=Some((span.digest,raw));
        }
        let bytes=self.0.as_ref().and_then(|(_,raw)|raw.get(usize::try_from(from).ok()?..usize::try_from(until).ok()?))
            .ok_or("E_INTEGRITY: exact authenticated original slice")?;
        for block in bytes.chunks(65536){b.charge((block.len()as u64).div_ceil(64),0)?;out.extend_from_slice(block);}
        Ok(())
    }
}
fn append_resource_span(reader:&Reader,span:ResourceSpan,start:u64,end:u64,available:u64,out:&mut Vec<u8>,b:&mut Budget<'_>)->Result<()>{
    MediaRecord::default().append(reader,span,start,end,available,out,b)
}
pub(crate) fn read_resource(source:&PackageSnapshot,resource:&Value,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let size=resource["size"].as_u64().ok_or("E_TYPE: resource size")?;
    let length=end.checked_sub(start).filter(|length|end<=size&&*length<=b.limits.output_bytes).ok_or("E_RANGE: native resource range")?;
    let descriptor_bytes=crate::native_program::value_bytes(resource,b.limits.memory_bytes,0)?;
    let available=b.limits.memory_bytes.checked_sub(descriptor_bytes).and_then(|bytes|bytes.checked_sub(length))
        .filter(|bytes|*bytes>0).ok_or("E_RESOURCE_EXHAUSTED: resource descriptor and result memory")?;
    let mut result=Vec::new();result.try_reserve_exact(usize::try_from(length)?)?;let mut logical=0u64;
    for item in resource["chunks"].as_array().ok_or("E_TYPE: resource chunks")?{
        let span=resource_span(&source.reader,item,logical,size,b)?;
        if length!=0&&span.end>start&&span.first<end{
            append_resource_span(&source.reader,span,start,end,available,&mut result,b)?;
        }
        logical=span.end;
    }
    if logical!=size||result.len()as u64!=length{return Err("E_INTEGRITY: resource slice coverage".into());}Ok(result)
}

// Caller has already checked the exact resource selector in its query
// lease, or resolved the immutable K01 parent slot during construction.
// No arbitrary locator, path, package or grant can enter this helper.
fn project_original(snapshot:&PackageSnapshot,mut record:Value,transient_bytes:Option<&NativeBuffer>,
                    q:&Value,b:&mut Budget<'_>,_media_scratch:Option<(&Path,u64,&Mutex<Option<VideoSpool>>)>)->Result<Value>{
    let size=record["payload"]["size"].as_u64().ok_or("E_TYPE: resource size")?;
    let plan=if transient_bytes.is_none(){ResourceReadPlan::for_projection(snapshot,&mut record,b)?}else{None};
    let extra=plan.as_ref().map(ResourceReadPlan::memory).transpose()?.unwrap_or(0);
    let held=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
    let available=b.limits.memory_bytes.checked_sub(held).and_then(|n|n.checked_sub(extra)).filter(|n|*n>=65536)
        .ok_or("E_RESOURCE_EXHAUSTED: original resource descriptor and conditioning memory")?;
    let info=&record["payload"];
    b.with_memory_cap(available,|b|{
        // Single-decoder queries reserve a disjoint fixed
        // reader partition for their entire lifetime.
        // Multi-phase region measurements share the span
        // plan only, never a decoded record across phases.
        let mut memo=(q["operation"]!="measureImageRegions").then(MediaRecord::default);
        let mut read=|start,end,b:&mut Budget<'_>|{
            if let Some(bytes)=transient_bytes{
                if bytes.len()!=size{return Err("E_INTEGRITY: retained native resource extent".into());}
                bytes.read(start,end,b)
            }else if let Some(plan)=&plan{plan.project(start,end,b,memo.as_mut())}
            else{read_resource(snapshot,info,start,end,b)}
        };
        if matches!(q["operation"].as_str(),Some("conditionVideoFrame"|"measureVideoFrameRegions")){
            #[cfg(target_os="android")]
            {
                let(path,limit,spool)=_media_scratch.ok_or("E_PERMISSION: private frame decoder host directory")?;
                return crate::android_video_decode::decode_frame(q,info,path,limit,spool,b,read);
            }
            #[cfg(not(target_os="android"))]
            {return Err("E_CAPABILITY: native platform-presented SDR frame observation requires the actual platform decoder".into());}
        }
        else if q["operation"]=="conditionAudio"{audio_resource::condition(q,info,b,read)}
        else if q["operation"]=="conditionVideo"{
            if q["nativeSpatialGlb"]==crate::owned_spatial_rotation::MARKER&&info["mime"]=="model/gltf-binary"{
                return spatial_video_resource::condition(q,info,b,read);
            }
            #[cfg(target_os="android")]
            if q["platformVideoDecode"]==true&&crate::android_video_decode::platform_candidate(info["mime"].as_str().unwrap_or("")){
                let(path,limit,_spool)=_media_scratch.ok_or("E_PERMISSION: private decoder host directory")?;
                match crate::android_video_decode::decode(q,info,path,limit,b,&mut read){
                    Ok(observed)=>return Ok(observed),
                    Err(e) if e.to_string().contains("E_CAPABILITY:")=>{
                        // Some authored PNG MOV / raw codecs have native
                        // exact support even when MediaCodec cannot read them.
                        // Both preserve the immutable original and clock pin.
                        return video_resource::condition(q,info,b,read).map_err(|other|{
                            let message=other.to_string();if message.contains("E_CAPABILITY:")||message.contains("E_CLOCK:"){format!("{} | native decoder: {}",e,other).into()}else{other}
                        });
                    },
                    Err(e)=>return Err(e),
                }
            }
            video_resource::condition(q,info,b,read)
        }
        else if q["operation"]=="measureImageRegions"{image_resource::measure_regions(q,info,b,read)}
        else{image_resource::condition(q,info,b,read)}
    })
}

#[path="native_character_anchor.rs"]mod character_anchor;
pub(crate) use character_anchor::verify as verify_character_anchor;

#[cfg(test)]
mod resource_read_observation{
    use super::*;
    #[test]
    fn larger_than_working_memory_media_record_requires_complete_authentication()->Result<()>{
        use crate::neutral::{container::{Codec,RECORD_BYTES},identity::{Genesis,RevisionManifest}};
        let dir=tempfile::tempdir()?;let path=dir.path().join("resource-stream.asterion");
        let cancel=AtomicBool::new(false);let key=ed25519_dalek::SigningKey::from_bytes(&[76;32]);
        let mut id=[76;16];id[6]=0x4c;id[8]=0x8c;let namespace=NamespaceId(id);
        let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let physical=ReadLimits::default();let mut writer=Writer::create(&path,physical)?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"resource-reader",&key)?.bytes()?)?;
        let raw=(0..(1usize<<20)).map(|i|(i%241)as u8).collect::<Vec<_>>();
        let chunk=writer.put_chunk(ChunkKind::NATIVE,&raw,Codec::Raw)?;
        let signed=SignedManifest::sign(RevisionManifest::new(namespace,genesis,None)?,AuthorityScope::publication(namespace,0),&key)?;
        writer.commit(signed,|m|trust.authorize(m),&cancel)?;drop(writer);
        let snapshot=PackageSnapshot::new(Arc::new(Reader::open(&path,physical,|m|trust.authorize(m))?));
        let resource=json!({"size":raw.len(),"chunks":[{"chunk":chunk.digest.to_string(),"kind":chunk.kind.0,"bytes":raw.len()}]});
        let full=RECORD_BYTES+raw.len()as u64;
        let limits=Limits{memory_bytes:512<<10,read_bytes:full,work:100_000_000,..Limits::default()};
        let mut budget=Budget::new(limits.clone(),&cancel);
        assert_eq!(read_resource(&snapshot,&resource,65530,65546,&mut budget)?,raw[65530..65546]);
        assert_eq!(budget.read_bytes,full);
        let mut denied=Budget::new(Limits{read_bytes:full-1,..limits},&cancel);
        assert!(read_resource(&snapshot,&resource,0,1,&mut denied).is_err());
        Ok(())
    }

    #[test]
    fn short_native_slice_accounts_for_its_physical_envelope_and_failed_payload_admission()->Result<()>{
        use crate::neutral::{container::{Codec,RECORD_BYTES},identity::{Genesis,RevisionManifest}};
        let dir=tempfile::tempdir()?;let path=dir.path().join("resource-meter.asterion");
        let cancel=AtomicBool::new(false);let key=ed25519_dalek::SigningKey::from_bytes(&[76;32]);
        let mut id=[76;16];id[6]=0x4c;id[8]=0x8c;let namespace=NamespaceId(id);
        let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        let physical=ReadLimits::default();let mut writer=Writer::create(&path,physical)?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"resource-meter",&key)?.bytes()?)?;
        let chunk=writer.put_chunk(ChunkKind::NATIVE,b"abcd",Codec::Raw)?;
        let signed=SignedManifest::sign(RevisionManifest::new(namespace,genesis,None)?,AuthorityScope::publication(namespace,0),&key)?;
        writer.commit(signed,|m|trust.authorize(m),&cancel)?;drop(writer);
        let snapshot=PackageSnapshot::new(Arc::new(Reader::open(&path,physical,|m|trust.authorize(m))?));
        let resource=json!({"size":4,"chunks":[{"chunk":chunk.digest.to_string(),"kind":chunk.kind.0,"bytes":4}]});
        let mut budget=Budget::new(Limits::default(),&cancel);
        assert!(read_resource(&snapshot,&resource,2,2,&mut budget)?.is_empty());
        assert_eq!(budget.read_bytes,0);
        assert_eq!(read_resource(&snapshot,&resource,1,3,&mut budget)?,b"bc");
        assert_eq!(budget.read_bytes,RECORD_BYTES+4);
        let shared=Arc::new(operative::ReadMeter::new(RECORD_BYTES));
        let mut deny=Budget::with_reads(Limits{read_bytes:RECORD_BYTES,..Limits::default()},&cancel,shared.clone());
        assert!(read_resource(&snapshot,&resource,1,3,&mut deny).is_err());
        assert_eq!(deny.read_bytes,RECORD_BYTES);assert_eq!(shared.used(),RECORD_BYTES);
        assert!(deny.work>=4*32+4*8+512,"already-admitted decode tariff survives denied payload");

        let repeated=json!({"size":28,"chunks":(0..14).map(|index|{
            json!({"reference":{"chunk":chunk.digest.to_string(),"kind":chunk.kind.0,"bytes":4},
                "offset":index%3,"length":2})
        }).collect::<Vec<_>>()});
        let plan=ResourceReadPlan::compile(&snapshot,&repeated,&mut budget)?.ok_or("fixture packed original span table")?;
        let mut life=Budget::new(Limits::default(),&cancel);
        let mut comparison=Budget::new(Limits::default(),&cancel);
        for (start,end) in [(23,28),(3,9),(0,1),(8,8),(13,15)]{
            let projected=life.with_memory_cap(life.limits.memory_bytes-plan.memory()?,|b|plan.read(start,end,b))?;
            let reference=read_resource(&snapshot,&repeated,start,end,&mut comparison)?;
            assert_eq!(projected,reference);
        }
        assert_eq!(life.read_bytes,comparison.read_bytes);
        let mut projection=json!({"payload":repeated});
        let indexed=ResourceReadPlan::for_projection(&snapshot,&mut projection,&mut budget)?
            .ok_or("fixture indexed media")?;
        assert!(projection["payload"]["chunks"].is_null());
        let mut memo=MediaRecord::default();
        let mut media=Budget::new(Limits{read_bytes:RECORD_BYTES+4,..Limits::default()},&cancel);
        let first=indexed.project(3,13,&mut media,Some(&mut memo))?;
        assert_eq!(first,read_resource(&snapshot,&repeated,3,13,&mut comparison)?);
        let second=indexed.project(13,27,&mut media,Some(&mut memo))?;
        assert_eq!(second,read_resource(&snapshot,&repeated,13,27,&mut comparison)?);
        assert_eq!(media.read_bytes,RECORD_BYTES+4);
        // No reuse after the decoder is closed, even at the same revision.
        assert!(indexed.project(10,11,&mut media,Some(&mut MediaRecord::default())).is_err());
        let cancelled=AtomicBool::new(true);
        let mut stopped=Budget::new(Limits::default(),&cancelled);
        assert!(indexed.project(0,1,&mut stopped,Some(&mut memo)).is_err());
        let mut bad=repeated.clone();bad["chunks"][13]["reference"]["bytes"]=json!(99);
        assert!(ResourceReadPlan::compile(&snapshot,&bad,&mut budget).is_err());
        let mut deny=Budget::new(Limits{read_bytes:RECORD_BYTES,..Limits::default()},&cancel);
        assert!(plan.read(6,7,&mut deny).is_err());
        assert_eq!(deny.read_bytes,RECORD_BYTES);
        Ok(())
    }
}

struct PublicationSnapshot{journal:PathBuf,participant:String,vector:operative::transactions::HeadVector,coherence:Option<Value>}
impl PublicationSnapshot{
    fn published(&self,namespace:&str)->Option<&str>{match &self.coherence{
        Some(state)if state["status"]=="coherent_current"=>state["heads"][namespace].as_str(),Some(_)=>None,
        None=>self.vector.heads.get(namespace).map(String::as_str),
    }}
}
#[derive(Clone)]
struct LazyDependency {
    path:PathBuf, sha:Digest, manifest:Digest, profile:Profile,
}
/// One source-sized, anonymous authenticated codec spool per live native
/// session. Never exposed as an input or retained result. Access authorization
/// is still checked on every router query, and input release drops the spool.
pub(crate) struct VideoSpool {
    pub(crate) file:std::fs::File,
    pub(crate) sha:String,
    pub(crate) mime:String,
    pub(crate) bytes:u64,
}
type VideoSpoolCache=Arc<Mutex<Option<VideoSpool>>>;
pub struct NativeSession {
    pub source:PackageSnapshot,pub view_state:Value,
    pub host_limits:Limits,
    pub scene_cache:std::cell::RefCell<crate::scene_asset::NativeAssetCache>,
    pub media_cache:std::cell::RefCell<crate::neutral_view::NativeMediaCache>,
    path:PathBuf,trust:Arc<TrustedKeys>,edit:bool,compute:bool,caller:String,now:u64,
    dependencies:BTreeMap<String,Arc<Reader>>,signing:Option<ed25519_dalek::SigningKey>,
    pinned_sources:BTreeMap<(String,String),Arc<Reader>>,
    lazy_dependencies:BTreeMap<(String,String),LazyDependency>,
    lazy_context_grants:Option<Value>,
    staged:BTreeMap<String,Value>,resolved:BTreeMap<String,Value>,
    leases:Arc<Mutex<operative::leases::LeaseBook>>,
    generated:Arc<BTreeMap<String,Value>>,artifacts:Arc<BTreeMap<String,NativeBuffer>>,
    clips:Arc<Mutex<BTreeMap<(String,String,String,String),Value>>>,
    incoming:Vec<tempfile::TempDir>,live_clock:bool,
    registered_views:BTreeMap<String,Box<NativeSession>>,
    candidate_preview:Option<Box<NativeSession>>,
    output_views:BTreeMap<(String,String),Box<NativeSession>>,output_only:bool,
    publication:Option<PublicationSnapshot>,dependency_paths:BTreeMap<String,PathBuf>,
    continuations:Arc<Mutex<BTreeMap<String,Value>>>,
    task_runtime:Option<Value>,
    media_scratch_bytes:Option<u64>,
    video_spool:VideoSpoolCache,
    embedded_library:Option<library_port::EmbeddedLibrary>,
    acceleration_qualifications:Arc<Value>,
    inference_scratch:Option<Arc<acquisition_storage::InferenceScratchGrant>>,
    projection_cache:Option<Arc<candidate_postings::ProjectionCache>>,
    learning_recovery:Option<Arc<learning_origin::RecoveryGrant>>,
    artist_originals:Option<Value>,
    development_audio:Option<Value>,
    competence_authorities:Option<Arc<TrustedKeys>>,
    cut_frame:Option<Box<identification_sequence::Frame>>,
    external_memory:Arc<std::sync::atomic::AtomicU64>,
    artwork_context_cache:std::cell::RefCell<Option<canvas::ArtworkContextCache>>,
    artwork_global_reference_cache:std::cell::RefCell<Option<canvas::ArtworkGlobalReferenceCache>>,
    artwork_physical_detail_cache:std::cell::RefCell<Option<canvas::ArtworkPhysicalDetailCache>>,
    artwork_physical_feature_cache:std::cell::RefCell<Option<canvas::ArtworkPhysicalFeatureCache>>,
    artwork_k01_reference_cache:std::cell::RefCell<BTreeMap<String,canvas::ArtworkK01ReferenceCache>>,
    e04_opening_appearance_cache:std::cell::RefCell<Option<canvas::ArtworkContextCache>>,
    e04_verified_regional_motion:std::cell::RefCell<Option<animation_sequence::RegionalCustody>>,
    e04_verified_cyclic_motion:std::cell::RefCell<Option<String>>,
}
impl NativeSession {
    /// Reuse only an exact locally computed, process-attested E09
    /// context fragment. The durable source request can resume after
    /// interruption without repeating these forwards in the same process;
    /// loss of process attestation is deliberately a cold numerical miss.
    /// No host input can supply a feature vector or authorize a cache hit.
    pub(crate) fn visual_purpose_window(&self,operation:&str,fragment:&str,b:&mut Budget<'_>,
        calculate:impl FnOnce(&mut Budget<'_>)->Result<(Value,bool)>)->Result<(Value,bool)>{
        if self.output_only||!self.compute||
            self.source.reader.authority()!=AuthorityState::Authorized||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9)){
            return Err("E_PERMISSION: current signed E09 purpose context required".into());
        }
        if self.edit{return calculate(b).map(|(value,_)|(value,false));}
        let Some(cache)=&self.projection_cache else{return calculate(b).map(|(value,_)|(value,false));};
        b.charge((fragment.len()as u64).div_ceil(8)+1,0)?;
        let key=operative::digest("asterion.visual-purpose-fragment/1",&json!({
            "namespace":self.source.namespace(),"revision":self.source.revision(),"operation":operation,"text":fragment}))?;
        let hit=projection_execution::with_allowance(b,|meter|cache.purpose_lookup(&key,meter))?;
        if let Some(value)=hit{return Ok((value,true));}
        let (actual,pure)=calculate(b)?;
        if pure{projection_execution::with_allowance(b,|meter|{cache.purpose_retain(&key,&actual,meter)?;Ok(Some(()))})?;}
        Ok((actual,false))
    }

    pub(super) fn opening_limits(options:&Value)->Result<Limits>{
        if let Some(value)=options.get("budget"){Ok(<Limits as serde::Deserialize>::deserialize(value)?)}
        else{let mut limits=Limits::default();limits.work=100_000_000;Ok(limits)}
    }
    pub fn open(path:&Path,options:&Value)->Result<Self>{
        crate::host::admit_independent_rust_open()?;
        let cancelled=AtomicBool::new(false);let mut opening=Budget::new(Self::opening_limits(options)?,&cancelled);
        Self::open_metered(path,options,&mut opening)
    }
    /// A nested host opening spends the caller's existing meter. Registration
    /// must not obtain a fresh read/work grant by opening another native view.
    pub(super) fn open_metered(path:&Path,options:&Value,opening:&mut Budget<'_>)->Result<Self>{
        opening.check()?;
        let host_limits=Self::opening_limits(options)?.intersection(&opening.limits);
        let mut retained=crate::native_program::value_bytes(options,host_limits.memory_bytes,0)?.checked_mul(3).and_then(|bytes|bytes.checked_add(65536))
            .filter(|bytes|*bytes<=host_limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: native opening options and trust retention")?;
        let trust=if options["trustedKeys"].is_object(){crate::native_construct::trust(options)?}else{TrustedKeys::default()};
        let trust=Arc::new(trust);
        let inspect=options["inspectUntrusted"]==true;
        // Independent qualification is an opening-host capability. A native
        // program, imported Knowledge record or operation input cannot grant it.
        let qualification=options.get("accelerationQualifications").cloned().unwrap_or(Value::Null);
        if !qualification.is_null()&&(inspect||!qualification.is_object()||!qualification["authorities"].is_array()||!qualification["receipts"].is_array()){
            return Err("E_AUTHORITY: accelerator qualification belongs to a trusted opening host".into());
        }
        let acceleration_qualifications=Arc::new(qualification);
        // Only a trusted compute-enabled opening host can grant disposable
        // numerical disk residency. It is not a file-owned program property.
        let inference_scratch=options.get("inferenceScratch").filter(|v|!v.is_null()).map(|v|{
            if inspect||options["compute"]!=true{return Err("E_AUTHORITY: inference scratch belongs to a trusted compute host".into());}
            acquisition_storage::InferenceScratchGrant::new(v).map(Arc::new)
        }).transpose()?;
        let projection_cache=options.get("projectionCache").filter(|v|!v.is_null()).map(|v|{
            if inspect||options["compute"]!=true{return Err("E_AUTHORITY: disposable projections belong to a trusted compute host".into());}
            candidate_postings::ProjectionCache::new(v).map(Arc::new)
        }).transpose()?;
        let learning_recovery=options.get("learningRecovery").filter(|v|!v.is_null()).map(|value|{
            if inspect||options["compute"]!=true{return Err("E_AUTHORITY: embedded learning recovery belongs to the trusted opening host".into());}
            learning_origin::RecoveryGrant::new(value).map(Arc::new)
        }).transpose()?;
        // Whitelist for one exact K05 source order. Never inherited by
        // output viewers, package code, inspectors or nested sessions.
        let artist_originals=options.get("artistOriginals").filter(|v|!v.is_null()).cloned();
        if let Some(v)=&artist_originals{
            if inspect||options["compute"]!=true||options["edit"]!=false||!options["preservedBaselineSha256"].is_string()||
                v["schema"]!="asterion.artist-originals/1"||!v["expected"].is_string()||v["expected"]!=options["revision"]{
                return Err("E_AUTHORITY: exact read-only Artist source host required".into())
            }
        }
        // Exact source roster for the ordinary Sound/Voice comparison.
        // Does not authorize Library access, independent evidence or learning.
        let development_audio=options.get("developmentAudio").filter(|v|!v.is_null()).cloned();
        if let Some(v)=&development_audio{
            if inspect||options["compute"]!=true||options["edit"]!=false||artist_originals.is_some()||
                !options["preservedBaselineSha256"].is_string()||v["producer"]!=options["preservedBaselineSha256"]||
                v["schema"]!="nexus.development-wave/1"||!v["expected"].is_string()||v["expected"]!=options["revision"]||
                !matches!(v["profile"].as_str(),Some("E05"|"E06"))||v["cases"].as_object().is_none_or(|m|m.is_empty()){
                return Err("E_AUTHORITY: exact read-only comparison source roster required".into())
            }
        }
        // These roots are selected independently by the opening host and are
        // usable only for qualification statements, never package admission,
        // source reads, execution, publication or file-owned imports.
        let competence_authorities=options.get("competenceAuthorities").filter(|v|!v.is_null()).map(|value|{
            if inspect||options["compute"]!=true{return Err("E_AUTHORITY: qualification roots belong to the trusted opening host".into());}
            crate::native_construct::trust(value).map(Arc::new)
        }).transpose()?;
        let task_runtime=if let Some(configuration)=options.get("taskRuntime").filter(|value|!value.is_null()){
            if inspect||!configuration.is_object(){return Err("E_AUTHORITY: durable task configuration belongs to a trusted opening host".into());}
            operative::field(configuration,"journal")?;operative::field(configuration,"worker")?;
            let _:operative::tasks::Resources=serde_json::from_value(configuration["resources"].clone())?;
            Some(configuration.clone())
        }else{None};
        // A saved Methodology can use its own durable Laboratory without
        // ever opening its immutable Knowledge bytes for mutation. All other
        // preserved-revision openings retain the original no-task rule.
        let methodology_laboratory=options["preservedMethodologyLaboratory"]==true;
        let theme_workspace=options["preservedThemeWorkspace"]==true;
        let style_workspace=options["preservedStyleWorkspace"]==true;
        let artist_workspace=options["preservedArtistWorkspace"]==true;
        let motion_workspace=options["preservedMotionWorkspace"]==true;
        let creative_workspace=methodology_laboratory||theme_workspace||style_workspace||artist_workspace||motion_workspace;
        let executable_retention=options["preservedExecutableRetention"]==true;
        let e04_motion=options["preservedE04MotionDependencies"]==true;
        if e04_motion&&(inspect||options["compute"]!=true||options["edit"]!=false||
            !options["preservedBaselineSha256"].is_string()||options["dependencies"].as_array().is_none_or(|rows|rows.is_empty())||
            !options["taskRuntime"].is_null()||options["construct"]==true||!options["publication"].is_null()){
            return Err("E_PERMISSION: exact read-only E04 Motion source opening".into());
        }
        // The catalog contains private opening-host paths, never file-owned
        // instructions or a request-supplied path. A descriptor confers no
        // foreign lease, and its original is not opened until selected.
        let mut lazy_dependencies=BTreeMap::new();
        let lazy_context_grants=options.get("lazyContextGrants").filter(|v|!v.is_null()).cloned();
        if let Some(catalog)=options.get("lazyDependencies").filter(|v|!v.is_null()){
            if !creative_workspace||inspect||options["compute"]!=true||options["edit"]!=false||
                !options["preservedBaselineSha256"].is_string(){
                return Err("E_PERMISSION: lazy retained dependencies belong to an exact read-only Knowledge workspace".into());
            }
            for entry in catalog.as_array().ok_or("E_TYPE: exact lazy dependency catalog")?{
                opening.check()?;
                if entry.as_object().is_none_or(|fields|fields.len()!=6||fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"revision"|"path"|"preservedSha256"|"manifestChunk"|"profile"))){
                    return Err("E_TYPE: exact host dependency descriptor".into());
                }
                let namespace=operative::field(entry,"namespace")?;
                let revision=operative::field(entry,"revision")?;
                let owner=NamespaceId::from_str(namespace)?;
                let revision_digest=Digest::from_str(revision)?;
                let path=PathBuf::from(operative::field(entry,"path")?);
                let profile=Profile::parse(operative::field(entry,"profile")?)?;
                if owner.to_string()!=namespace||revision_digest.to_string()!=revision||!path.is_absolute()||
                    !trust.keys.contains_key(&owner){return Err("E_AUTHORITY: exact locally trusted dependency descriptor required".into());}
                let sha=Digest::from_str(operative::field(entry,"preservedSha256")?)?;
                let manifest=Digest::from_str(operative::field(entry,"manifestChunk")?)?;
                if lazy_dependencies.insert((namespace.into(),revision.into()),LazyDependency{path,sha,manifest,profile}).is_some(){
                    return Err("E_CONFLICT: duplicate exact lazy dependency".into());
                }
                opening.charge(1,0)?;
            }
        }else if lazy_context_grants.is_some(){return Err("E_SCOPE: lazy grants require their exact host dependency catalog".into());}

        if task_runtime.as_ref().is_some_and(|host|host["directRetention"]==true)&&!executable_retention{
            return Err("E_PERMISSION: direct output retention requires the exact preserved Executable opening".into());
        }
        if [methodology_laboratory,theme_workspace,style_workspace,artist_workspace,motion_workspace,executable_retention].into_iter().filter(|enabled|*enabled).count()>1{return Err("E_SCOPE: select one exact preserved Knowledge workspace".into());}
        if creative_workspace{
            let runtime=task_runtime.as_ref().ok_or("E_PERMISSION: explicit Methodology Laboratory journal required")?;
            if inspect||options["compute"]!=true||options["edit"]!=false||options["construct"]==true||
                !options["signingKeyFile"].is_null()||!options["publication"].is_null()||
                !options["preservedBaselineSha256"].is_string()||runtime["taskGrant"]!=true||runtime["executionAuthorized"]!=true||
                runtime.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
                    "journal"|"worker"|"resources"|"schedulerPolicy"|"taskGrant"|"executionAuthorized"))){
                return Err("E_PERMISSION: preserved Methodology Laboratory permits only trusted local production tasks".into());
            }
        }
        if executable_retention{
            let runtime=task_runtime.as_ref().ok_or("E_PERMISSION: exact Executable output-retention journal required")?;
            if inspect||options["compute"]!=true||options["edit"]!=false||options["construct"]==true||
                !options["signingKeyFile"].is_null()||!options["publication"].is_null()||
                !options["preservedBaselineSha256"].is_string()||runtime["taskGrant"]!=true||
                runtime["executionAuthorized"]!=true||runtime["directRetention"]!=true||
                runtime.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
                    "journal"|"worker"|"resources"|"schedulerPolicy"|"taskGrant"|"executionAuthorized"|"directRetention"))){
                return Err("E_PERMISSION: preserved Executable permits only exact ordinary output retention, no learning or publication".into());
            }
        }
        let preserved=options.get("preservedBaselineSha256").filter(|value|!value.is_null()).map(|value|->Result<Digest>{
            if inspect||options["revision"].as_str().is_none()||options["edit"]==true||options["construct"]==true||
                !options["publication"].is_null()||(!options["taskRuntime"].is_null()&&!creative_workspace&&!executable_retention){
                return Err("E_PERMISSION: preserved baseline opens require an exact trusted read-only revision".into());
            }
            Ok(Digest::from_str(value.as_str().ok_or("E_TYPE: exact preserved baseline digest")?)?)
        }).transpose()?;
        let mut reader=if !options["canonicalRead"].is_null(){
            if inspect||preserved.is_some()||options["compute"]!=false||options["edit"]!=false||
                !options["signingKeyFile"].is_null()||!options["dependencies"].is_null()||
                options["construct"]==true||!options["publication"].is_null()||task_runtime.is_some(){
                return Err("E_PERMISSION: canonical history is a trusted read-only opening".into());
            }
            let cap=opening.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: canonical read options")?;
            let limits=edit::read_limits(cap)?;
            let pin=&options["canonicalRead"];
            let opened=opening.with_memory_cap(cap,|b|match pin["mode"].as_str(){
                Some("head") if options["revision"].is_null()=>crate::native_open::reader_current_locked(path,limits,&trust,b),
                Some("prefix")=>{
                    let revision=Digest::from_str(operative::field(options,"revision")?)?;
                    let expected=Digest::from_str(operative::field(pin,"sha256")?)?;
                    let end=pin["bytes"].as_u64().ok_or("E_TYPE: retained K07 commit extent")?;
                    crate::native_open::reader_catalog_prefix(path,limits,revision,end,expected,&trust,b)
                },
                _=>Err("E_SCOPE: exact retained K07 prefix or current head required".into()),
            })?;
            if opened.manifest().manifest.profile!=Some(Profile::Knowledge(7)){return Err("E_SCOPE: canonical reads require K07".into());}
            opened
        }else if let Some(expected)=preserved{
            let cap=opening.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: preserved baseline opening options")?;
            let revision=Digest::from_str(operative::field(options,"revision")?)?;
            let limits=edit::read_limits(cap)?;
            opening.with_memory_cap(cap,|b|crate::native_open::reader_preserved(path,limits,revision,expected,&trust,b))?
        }else{memory::open_reader(path,options["revision"].as_str(),inspect,&trust,retained,opening)?};
        if e04_motion&&reader.manifest().manifest.profile!=Some(Profile::Executable(4)){return Err("E_PERMISSION: Motion dependencies belong to E04".into());}
        if executable_retention&&!matches!(reader.manifest().manifest.profile,Some(Profile::Executable(1..=9))){
            return Err("E_SCOPE: the preserved ordinary output journal belongs to an Executable".into());
        }
        if methodology_laboratory&&reader.manifest().manifest.profile!=Some(Profile::Knowledge(2)){
            return Err("E_SCOPE: the preserved Laboratory opening belongs to K02".into());
        }
        if theme_workspace&&reader.manifest().manifest.profile!=Some(Profile::Knowledge(3)){
            return Err("E_SCOPE: the preserved Theme workspace opening belongs to K03".into());
        }
        if style_workspace&&reader.manifest().manifest.profile!=Some(Profile::Knowledge(4)){
            return Err("E_SCOPE: the preserved Art Style studio opening belongs to K04".into());
        }
        if artist_workspace&&reader.manifest().manifest.profile!=Some(Profile::Knowledge(5)){
            return Err("E_SCOPE: the preserved Artist studio opening belongs to K05".into());
        }
        if motion_workspace&&reader.manifest().manifest.profile!=Some(Profile::Knowledge(6)){
            return Err("E_SCOPE: the preserved Motion studio opening belongs to K06".into());
        }
        let publication=if options["publication"].is_object(){
            if inspect{return Err("E_AUTHORITY: untrusted inspection cannot claim a coherent published vector".into());}
            let journal=PathBuf::from(operative::field(&options["publication"],"journal")?);
            let occupied=retained.checked_add(reader.resident_bytes()?).ok_or("E_LIMIT: opening publication workspace")?;
            let old_memory=opening.limits.memory_bytes;
            opening.limits.memory_bytes=old_memory.checked_sub(occupied).filter(|bytes|*bytes>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: opening publication metadata")?;
            let participant=operative::field(&options["publication"],"participant")?.to_owned();
            let joint=(||->Result<(operative::transactions::HeadVector,Option<Value>)>{
                let local=operative::transactions::Journal::open_readonly(&journal)?.current_bounded(opening)?;
                if let Some(configuration)=options["publication"].get("coherence"){
                    let state=crate::native_transactions::coherent_session_state(configuration,&trust,&participant,&journal,opening)?;
                    if state["status"]!="coherent_current"{return Err("E_PENDING: unresolved joint current publication".into());}
                    let vector=serde_json::from_value(state["participants"][&participant]["vector"].clone())?;
                    if vector!=local{return Err("E_CONFLICT: publication vector advanced during native session opening".into());}
                    Ok((vector,Some(state)))
                }else{Ok((local,None))}
            })();
            opening.limits.memory_bytes=old_memory;
            let (vector,coherence)=joint?;
            let publication_bytes=crate::native_program::value_bytes(&serde_json::to_value(&vector)?,old_memory,0)?
                .checked_add(coherence.as_ref().map(|state|crate::native_program::value_bytes(state,old_memory,0)).transpose()?.unwrap_or(0))
                .and_then(|bytes|bytes.checked_add(4096)).ok_or("E_LIMIT: retained publication snapshot")?;
            retained=retained.checked_add(publication_bytes).filter(|bytes|*bytes<=old_memory)
                .ok_or("E_RESOURCE_EXHAUSTED: retained coherent publication metadata")?;
            let namespace=reader.manifest().manifest.namespace.to_string();
            let revision=vector.heads.get(&namespace).ok_or("E_UNAVAILABLE: file has no published head in this commit domain")?;
            if coherence.as_ref().is_some_and(|state|state["heads"][&namespace]!=*revision){return Err("E_SCOPE: opened file is outside the actual common-decision footprint".into());}
            if options["revision"].as_str().is_some_and(|pin|pin!=revision){return Err("E_STALE: historical pin differs from the requested current commit epoch".into());}
            if reader.revision().to_string()!=*revision{
                let occupied=retained.checked_add(reader.resident_bytes()?).ok_or("E_LIMIT: opening pinned metadata")?;
                reader=memory::open_reader(path,Some(revision),false,&trust,occupied,opening)?;
            }
            Some(PublicationSnapshot{journal,participant,vector,coherence})
        }else{None};
        retained=retained.checked_add(reader.resident_bytes()?).ok_or("E_LIMIT: opened source metadata")?;
        if publication.is_some()||task_runtime.is_some()||options["construct"]==true{
            crate::native_construct::deny_clinical_publication(&reader.manifest().manifest)?;
        }
        let signing=if options["edit"]==true {
            if let Some(path)=options["signingKeyFile"].as_str(){
                opening.charge(6_400_000,33)?;
                let mut raw=Vec::new();std::fs::File::open(path)?.take(33).read_to_end(&mut raw)?;
                if raw.len()!=32{return Err("E_AUTHORITY: signing key must be 32 raw bytes".into());}
                let key=ed25519_dalek::SigningKey::from_bytes(raw.as_slice().try_into()?);raw.fill(0);
                if !trust.keys.get(&reader.manifest().manifest.namespace).is_some_and(|keys|keys.contains(&key.verifying_key().to_bytes())) {
                    return Err("E_AUTHORITY: signing key not authorized for namespace".into());
                }Some(key)
            }else{None}
        }else{None};
        let mut dependencies=BTreeMap::new();let mut dependency_paths=BTreeMap::new();let mut pinned_sources=BTreeMap::new();
        if let Some(paths)=options["dependencies"].as_array(){
            for entry in paths {
                let path=entry.as_str().or_else(||entry["path"].as_str()).ok_or("E_TYPE: dependency file path")?;
                let mut r=if (creative_workspace||executable_retention||e04_motion)&&entry["preservedSha256"].is_string(){
                    let revision=Digest::from_str(operative::field(entry,"revision")?)?;
                    let sha=Digest::from_str(operative::field(entry,"preservedSha256")?)?;
                    let cap=opening.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: saved Laboratory dependency")?;
                    let limits=edit::read_limits(cap)?;
                    opening.with_memory_cap(cap,|b|crate::native_open::reader_preserved(Path::new(path),limits,revision,sha,&trust,b))?
                }else{memory::open_reader(Path::new(path),entry["revision"].as_str(),false,&trust,retained,opening)?};
                if e04_motion&&(!entry["preservedSha256"].is_string()||r.authority()!=AuthorityState::Authorized||
                    r.manifest().manifest.profile!=Some(Profile::Knowledge(6))||!r.manifest().manifest.dependencies.is_empty()){
                    return Err("E_PERMISSION: E04 Motion dependency must be exact and independently signed".into())
                }
                let namespace=r.manifest().manifest.namespace.to_string();
                let published=publication.as_ref().and_then(|state|state.published(&namespace));
                if publication.as_ref().and_then(|state|state.coherence.as_ref()).is_some()&&published.is_none()&&entry["revision"].as_str().is_none(){
                    return Err("E_SCOPE: dependency outside a coherent current footprint needs an explicit historical revision".into());
                }
                let exact=entry["revision"].as_str().or(published);
                if let Some(exact)=exact{if r.revision().to_string()!=exact{
                    let occupied=retained.checked_add(r.resident_bytes()?).ok_or("E_LIMIT: opening dependency metadata")?;
                    r=memory::open_reader(Path::new(path),Some(exact),false,&trust,occupied,opening)?;
                }}
                if published.is_some_and(|pin|pin!=r.revision().to_string()){return Err("E_STALE: dependency pin differs from common commit epoch".into());}
                dependency_paths.insert(namespace.clone(),PathBuf::from(path));
                retained=retained.checked_add(r.resident_bytes()?).and_then(|bytes|bytes.checked_add(path.len()as u64+namespace.len()as u64+1024))
                    .filter(|bytes|*bytes<=host_limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: aggregate pinned source registry")?;
                let revision=r.revision().to_string();let r=Arc::new(r);
                if lazy_dependencies.contains_key(&(namespace.clone(),revision.clone())){return Err("E_CONFLICT: eager and lazy source selection overlap".into());}
                if pinned_sources.insert((namespace.clone(),revision),r.clone()).is_some(){return Err("E_CONFLICT: duplicate exact dependency pin".into());}
                dependencies.entry(namespace).or_insert(r);
            }
        }
        // A private codec spool is an explicit host storage allowance, not
        // part of numerical output. It does not confer any source authority.
        let media_scratch_bytes=options.get("mediaScratchBytes").map(|v|->Result<u64>{
            if inspect||options["compute"]!=true{return Err("E_AUTHORITY: private codec scratch requires a trusted compute opening".into());}
            v.as_u64().filter(|n|*n>0).ok_or_else(||"E_RESOURCE: private codec scratch grant".into())
        }).transpose()?;
        let source=PackageSnapshot::new(Arc::new(reader));
        let session=Self{source,host_limits,path:path.to_owned(),trust,edit:options["edit"]==true,
            compute:options["compute"]==true&&!inspect,caller:options["caller"].as_str().unwrap_or("local-owner").into(),
            now:options["observedTime"].as_u64().unwrap_or(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()),dependencies,pinned_sources,lazy_dependencies,lazy_context_grants,signing,staged:BTreeMap::new(),resolved:BTreeMap::new(),
            leases:Arc::new(Mutex::new(Default::default())),scene_cache:Default::default(),media_cache:Default::default(),
            generated:Arc::new(BTreeMap::new()),artifacts:Arc::new(BTreeMap::new()),
            clips:Arc::new(Mutex::new(BTreeMap::new())),
            incoming:Vec::new(),live_clock:options.get("observedTime").is_none(),
            registered_views:BTreeMap::new(),candidate_preview:None,
            output_views:BTreeMap::new(),output_only:false,
            publication,dependency_paths,task_runtime,media_scratch_bytes,video_spool:Default::default(),acceleration_qualifications,inference_scratch,projection_cache,learning_recovery,artist_originals,development_audio,competence_authorities,embedded_library:None,
            cut_frame:None,continuations:Arc::new(Mutex::new(BTreeMap::new())),external_memory:Arc::new(std::sync::atomic::AtomicU64::new(0)),artwork_context_cache:Default::default(),artwork_global_reference_cache:Default::default(),artwork_physical_detail_cache:Default::default(),artwork_physical_feature_cache:Default::default(),artwork_k01_reference_cache:Default::default(),e04_opening_appearance_cache:Default::default(),e04_verified_regional_motion:Default::default(),e04_verified_cyclic_motion:Default::default(),
            view_state:json!({"section":0,"selected":null,"version":null,"yaw":0.35,"pitch":0.15,"zoom":1.0,"mode":"surface","isolation":[],"tick":0})};
        session.resident_bytes()?;Ok(session)
    }
    fn lease(&self)->operative::leases::Lease{
        operative::leases::Lease{id:format!("local:{}",self.source.revision()),namespace:self.source.namespace().into(),
            revision:self.source.revision().into(),caller:self.caller.clone(),purpose:"host-authorized file inspection".into(),
            operations:["query","invoke"].into_iter().map(str::to_owned).collect(),
            selectors:vec![operative::leases::Selector{object:"*".into(),path:String::new()}],
            effects:if self.edit{["candidate.write"].into_iter().map(str::to_owned).collect()}else{BTreeSet::new()},
            not_before:self.now,expires:u64::MAX,cost:u64::MAX,retention:["local"].into_iter().map(str::to_owned).collect(),
            delegate:false,epoch:0,parent:None,issuer:"host".into()}
    }
    fn source_at(&self,namespace:&str,revision:&str)->Result<Arc<Reader>>{
        if namespace==self.source.namespace()&&revision==self.source.revision(){return Ok(self.source.reader.clone());}
        self.pinned_sources.get(&(namespace.into(),revision.into())).cloned().ok_or_else(||"E_UNAVAILABLE: exact source revision was not selected by the host".into())
    }
    /// Admit a single catalog original using its real read/work/memory
    /// grant. Whole-file identity and native trust are checked before any
    /// router can see it. No collection of physical readers exists at rest.
    fn open_lazy_dependency(&mut self,namespace:&str,revision:&str,expected_manifest:&Value,b:&mut Budget<'_>)->Result<bool>{
        if self.source_at(namespace,revision).is_ok(){return Ok(false);}
        let key=(namespace.to_owned(),revision.to_owned());
        let Some(pin)=self.lazy_dependencies.get(&key).cloned()else{return Ok(false);};
        if expected_manifest!=&json!(pin.manifest.to_string()){return Err("E_STALE: lazy source manifest grant differs from host descriptor".into());}
        let cap=b.limits.memory_bytes.min(self.available_memory()?);
        let limits=edit::read_limits(cap)?;
        // Native preserved opening checks the complete original bytes under
        // a physical read lock, not a catalog assertion or a host projection.
        let reader=b.with_memory_cap(cap,|b|crate::native_open::reader_preserved(&pin.path,limits,Digest::from_str(revision)?,pin.sha,&self.trust,b))?;
        if reader.authority()!=AuthorityState::Authorized||reader.manifest().manifest.namespace.to_string()!=namespace||
            reader.revision().to_string()!=revision||reader.manifest().chunk_digest()?!=pin.manifest||reader.manifest().manifest.profile!=Some(pin.profile){
            return Err("E_INTEGRITY: lazy dependency original differs from exact signed selection".into());
        }
        let held=reader.resident_bytes()?.checked_add((namespace.len()+revision.len()+pin.path.as_os_str().len())as u64+1024)
            .ok_or("E_LIMIT: lazy dependency residency")?;
        if held>self.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: selected dependency reader residency".into());}
        let reader=Arc::new(reader);
        self.pinned_sources.insert(key,reader.clone());
        if !self.dependencies.contains_key(namespace){
            self.dependency_paths.insert(namespace.to_owned(),pin.path);
            self.dependencies.insert(namespace.to_owned(),reader);
        }
        Ok(true)
    }
    fn release_idle_lazy_dependency(&mut self,namespace:&str,revision:&str)->Result<()>{
        let key=(namespace.to_owned(),revision.to_owned());
        if !self.lazy_dependencies.contains_key(&key){return Ok(());}
        if self.clips.lock().map_err(|_|"E_INTERNAL: selected dependency leases")?.keys().any(|(consumer,consumer_rev,source,source_rev)|
            (consumer==namespace&&consumer_rev==revision)||(source==namespace&&source_rev==revision)){return Ok(());}
        self.pinned_sources.remove(&key);
        if self.dependencies.get(namespace).is_some_and(|reader|reader.revision().to_string()==revision){
            self.dependencies.remove(namespace);self.dependency_paths.remove(namespace);
            if let Some((_,replacement))=self.pinned_sources.iter().find(|((owner,_),_)|owner==namespace){
                if let Some(path)=replacement.restart_path(){self.dependency_paths.insert(namespace.into(),path.to_path_buf());}
                self.dependencies.insert(namespace.into(),replacement.clone());
            }
        }
        Ok(())
    }
    fn foreign_request(&self,q:&Value)->bool{
        q["namespace"].as_str().is_some_and(|namespace|namespace!=self.source.namespace())||
            q["revision"].as_str().is_some_and(|revision|revision!=self.source.revision())
    }
    fn limits_for(&self,q:&Value)->Result<Limits>{
        let mut limits=q.get("budget").map(|value|serde_json::from_value::<Limits>(value.clone())).transpose()?.unwrap_or_else(||self.host_limits.clone());
        if limits.work>self.host_limits.work||limits.read_bytes>self.host_limits.read_bytes||limits.output_bytes>self.host_limits.output_bytes||
            limits.memory_bytes>self.host_limits.memory_bytes||limits.depth>self.host_limits.depth||limits.branches>self.host_limits.branches{
            return Err("E_PERMISSION: requested resource profile exceeds the host grant".into());
        }
        limits.memory_bytes=limits.memory_bytes.min(self.available_memory()?);
        if limits.memory_bytes<65536{return Err("E_RESOURCE_EXHAUSTED: no working memory after native session retention".into());}
        Ok(limits)
    }
    pub fn snapshot(&self,cancel:&AtomicBool)->Result<Value>{
        let mut budget=Budget::new(self.limits_for(&json!({}))?,cancel);
        self.snapshot_metered(&mut budget,None)
    }
    fn snapshot_metered(&self,budget:&mut Budget<'_>,router_cancel:Option<Arc<AtomicBool>>)->Result<Value>{
        if self.output_only{
            budget.check()?;
            let mut resources=BTreeMap::new();
            for id in self.artifacts.keys(){budget.check()?;resources.insert(id.clone(),self.generated[id]["payload"].clone());}
            let mut outputs=Vec::new();
            for(id,record)in self.generated.iter(){budget.check()?;if record["payload"]["role"]=="executable.results"{outputs.push(id.clone());}}
            return Ok(json!({"profile":self.source.reader.manifest().manifest.profile.map(|profile|profile.to_string()),"namespace":self.source.namespace(),
                "revision":self.source.revision(),"objects":self.generated.as_ref(),"assertions":{},"relations":[],"mechanisms":{},"resources":resources,"data":{},
                "content":{"executable.results":outputs},"operations":{},"viewState":self.view_state,"outputView":true,"canonicalPublication":false}));
        }
        let mut snapshot=self.snapshot_source_bounded(&self.source,None,budget)?;
        let clips=self.contextual_clips_metered(router_cancel,budget)?;
        budget.check()?;
        snapshot["contextualOffers"]=json!(clips.iter().flat_map(|clip|clip["offers"].as_array().into_iter().flatten().cloned()).collect::<Vec<_>>());
        snapshot["clips"]=json!(clips);
        for(id,record)in self.generated.iter(){
            budget.check()?;
            snapshot["objects"][id]=record.clone();
            if self.artifacts.contains_key(id){snapshot["resources"][id]=record["payload"].clone();}
        }
        if let Some(publication)=&self.publication{
            snapshot["publicationEpoch"]=json!(publication.vector.epoch);
            snapshot["publicationHeads"]=json!(publication.vector.heads);
            if let Some(coherence)=&publication.coherence{snapshot["jointPublication"]=coherence.clone();}
        }
        Ok(snapshot)
    }
    // Context choices are session-local selections of existing, signed grants.
    // The human interface never creates a lease, supplies a path, or copies a
    // grant to a different receiver merely by choosing a Knowledge card.
    // A contextual grant is an exact signed policy already present in the
    // receiving manifest or enrolled by the trusted opening host. A file
    // picker supplies bytes, never permission to query/invoke the source.
    fn context_grants(&self,namespace:Option<&str>,page:Option<&BTreeSet<(String,String)>>,b:&mut Budget<'_>)->Result<BTreeMap<(String,String),Value>>{
        let mut grants=BTreeMap::new();let mut retained=0u64;
        let mut add=|namespace:String,revision:String,manifest:String,policy:Value,enrolled_catalog:bool,b:&mut Budget<'_>|->Result<()>{
            if policy["activeLease"].as_str().is_none_or(str::is_empty){return Ok(());}
            let key=(namespace.clone(),revision.clone());
            let request=json!({"namespace":namespace,"revision":revision,"manifestChunk":manifest,"policy":policy});
            let extent=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?;
            retained=retained.checked_add(extent).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact contextual grant catalog")?;
            b.charge(extent.div_ceil(32)+1,0)?;
            if let Some(previous)=grants.insert(key,request.clone()){
                // The exact independently enrolled root grant remains the
                // owner's explicit selection (same source manifest only);
                // an arbitrary or conflicting revision never replaces it.
                if previous!=request&&(!enrolled_catalog||previous["manifestChunk"]!=request["manifestChunk"]){
                    return Err("E_AMBIGUOUS: multiple policies for an exact contextual source".into());
                }
            }
            Ok(())
        };
        for pin in &self.source.reader.manifest().manifest.dependencies{
            b.charge(1,0)?;let owner=pin.namespace.to_string();
            if namespace.is_some_and(|wanted|wanted!=owner)||page.is_some_and(|keys|!keys.contains(&(owner.clone(),pin.revision.to_string()))){continue;}
            let extent=projected_bytes(&pin.policy,b.limits.memory_bytes,0)?;
            if extent>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: contextual manifest policy".into());}
            add(owner,pin.revision.to_string(),pin.manifest_chunk.to_string(),projection(&pin.policy)?,false,b)?;
        }
        for (config,enrolled_catalog) in [(self.task_runtime.as_ref().and_then(|host|host.get("contextGrants")),false),(self.lazy_context_grants.as_ref(),true)]{
            let Some(config)=config.filter(|v|!v.is_null())else{continue;};
            for grant in config.as_array().ok_or("E_TYPE: opening-host contextual source grants")?{
                b.charge(1,0)?;
                if grant["recipient"]["namespace"]!=self.source.namespace()||grant["recipient"]["revision"]!=self.source.revision(){continue;}
                let owner=operative::field(grant,"namespace")?;let revision=operative::field(grant,"revision")?;
                if namespace.is_some_and(|wanted|wanted!=owner)||page.is_some_and(|keys|!keys.contains(&(owner.to_owned(),revision.to_owned()))){continue;}
                if enrolled_catalog&&!self.lazy_dependencies.get(&(owner.to_owned(),revision.to_owned())).is_some_and(|pin|grant["manifestChunk"]==pin.manifest.to_string()){
                    return Err("E_SCOPE: enrolled catalog grant does not match an exact retained host source".into());
                }
                NamespaceId::from_str(owner)?;Digest::from_str(revision)?;Digest::from_str(operative::field(grant,"manifestChunk")?)?;
                let extent=crate::native_program::value_bytes(&grant["policy"],b.limits.memory_bytes,0)?;
                if extent>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: host contextual grant policy".into());}
                add(owner.to_owned(),revision.to_owned(),operative::field(grant,"manifestChunk")?.to_owned(),grant["policy"].clone(),enrolled_catalog,b)?;
            }
        }
        Ok(grants)
    }

    fn context_clips(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||!matches!(self.source.reader.manifest().manifest.profile,Some(Profile::Executable(_)|Profile::Knowledge(2..=6))){
            return Err("E_PERMISSION: contextual Knowledge selection belongs to a human production workspace".into());
        }
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"operation"|"sourceNamespace"|"sourceRevision"|"expected"|"after"|"limit"|"budget"))){
            return Err("E_PERMISSION: context selection cannot supply a source grant or host path".into());
        }
        if q["expected"]!=self.source.revision(){return Err("E_STALE: exact receiving workspace revision required".into());}
        let op=operative::field(q,"operation")?;
        if op=="select"||op=="detach"{
            let namespace=operative::field(q,"sourceNamespace")?.to_owned();
            let revision=operative::field(q,"sourceRevision")?.to_owned();
            let key=(self.source.namespace().to_owned(),self.source.revision().to_owned(),namespace.clone(),revision.clone());
            if op=="detach"{
                let removed=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.remove(&key).is_some();
                if removed{self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.invalidate_handles()?;}
                self.release_idle_lazy_dependency(&namespace,&revision)?;
                return Ok(json!({"protocol":"asterion.context-clips/1","selected":false,"detached":removed,"sourceNamespace":namespace,"sourceRevision":revision,"receiverUnchanged":true,
                    "canonicalDependencyRevoked":false}));
            }
            // Only a manifest-pinned owner policy can be selected here. The
            // existing host clipAttach path remains the way to admit a new
            // independently signed grant supplied by the opening host.
            if self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.contains_key(&key){
                return Err("E_CONFLICT: this exact source is already selected; detach before selecting a different grant".into());
            }
            let mut grants=self.context_grants(Some(&namespace),None,b)?;
            let request=grants.remove(&(namespace.clone(),revision.clone())).ok_or("E_PERMISSION: no enrolled signed context policy for this source")?;
            let extent=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?;
            let _retained=self.reserve_external(extent.checked_mul(8).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: context grant selection")?)?;
            b.check()?;
            // A historical matched study may select a signed earlier revision
            // of this same producer. Reopen only the exact authorized revision
            // from the existing container, without replacing the receiver.
            let historical=namespace==self.source.namespace()&&revision!=self.source.revision()&&self.source_at(&namespace,&revision).is_err();
            if historical{
                let reader=memory::open_reader(&self.path,Some(&revision),false,&self.trust,self.resident_bytes()?,b)?;
                if reader.authority()!=AuthorityState::Authorized||reader.manifest().manifest.namespace.to_string()!=namespace||
                    reader.revision().to_string()!=revision||reader.manifest().chunk_digest()?.to_string()!=request["manifestChunk"]{
                    return Err("E_STALE: exact trusted historical source revision".into());
                }
                self.pinned_sources.insert((namespace.clone(),revision.clone()),Arc::new(reader));
            }
            let lazy_opened=if historical{false}else{self.open_lazy_dependency(&namespace,&revision,&request["manifestChunk"],b)?};
            let result=self.attach_clip(&request,cancel);
            if historical&&result.is_err(){self.pinned_sources.remove(&(namespace.clone(),revision.clone()));}
            if lazy_opened&&result.is_err(){self.release_idle_lazy_dependency(&namespace,&revision)?;}
            return result;
        }
        if op!="list"{return Err("E_OPERATION: contextual Knowledge selection".into());}
        let limit=q["limit"].as_u64().unwrap_or(16);
        if limit==0||limit>64{return Err("E_LIMIT: context choice page".into());}
        let after=q["after"].as_array().filter(|v|v.len()==2).map(|v|->Result<(String,String)>{
            Ok((v[0].as_str().ok_or("E_TYPE: context cursor namespace")?.to_owned(),v[1].as_str().ok_or("E_TYPE: context cursor revision")?.to_owned()))
        }).transpose()?;
        if !q["after"].is_null()&&after.is_none(){return Err("E_TYPE: context choice cursor".into());}
        let manifest=&self.source.reader.manifest().manifest;
        let catalog=!self.lazy_dependencies.is_empty();
        // Catalog pages hold only the next ordered keys, not thousands of
        // physical Reader handles or all projected policies. Every later
        // page applies the same stable namespace/revision cursor.
        let mut keys=BTreeSet::new();
        if catalog{
            let mut add_key=|key:(String,String)|{
                if after.as_ref().is_none_or(|cursor|&key>cursor){
                    keys.insert(key);
                    if keys.len()as u64>limit+1{let _=keys.pop_last();}
                }
            };
            for key in self.lazy_dependencies.keys(){b.charge(1,0)?;add_key(key.clone());}
            for pin in &manifest.dependencies{b.charge(1,0)?;add_key((pin.namespace.to_string(),pin.revision.to_string()));}
            if let Some(config)=self.task_runtime.as_ref().and_then(|host|host.get("contextGrants")).and_then(Value::as_array){
                for grant in config{b.charge(1,0)?;if grant["recipient"]["namespace"]==self.source.namespace()&&grant["recipient"]["revision"]==self.source.revision(){
                    add_key((operative::field(grant,"namespace")?.into(),operative::field(grant,"revision")?.into()));
                }}
            }
            let clips=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?;
            for (consumer,consumer_revision,namespace,revision) in clips.keys(){
                b.charge(1,0)?;
                if consumer==self.source.namespace()&&consumer_revision==self.source.revision(){add_key((namespace.clone(),revision.clone()));}
            }
        }
        let grants=self.context_grants(None,if catalog{Some(&keys)}else{None},b)?;
        let grant_bytes=grants.values().try_fold(0u64,|sum,value|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)
            .ok_or_else(||"E_LIMIT: context policy catalog".into())})?;
        let _grant_memory=self.reserve_external(grant_bytes)?;
        if !catalog{
            keys=grants.keys().cloned().collect::<BTreeSet<_>>();
            let clips=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?;
            for (consumer,consumer_revision,namespace,revision) in clips.keys(){
                b.charge(1,0)?;
                if consumer==self.source.namespace()&&consumer_revision==self.source.revision(){
                    keys.insert((namespace.clone(),revision.clone()));
                    if (keys.len()as u64).saturating_mul(512)>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: context choice index".into());}
                }
            }
        }
        let router=self.router(cancel);let mut entries=Vec::new();let mut next=None;
        for (namespace,revision) in keys.into_iter().filter(|key|after.as_ref().is_none_or(|cursor|key>cursor)){
            b.check()?;
            if entries.len()as u64==limit{next=entries.last().map(|row:&Value|json!([row["namespace"],row["revision"]]));break;}
            let key=(self.source.namespace().to_owned(),self.source.revision().to_owned(),namespace.clone(),revision.clone());
            let attached=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.contains_key(&key);
            let mut row=json!({"namespace":namespace,"revision":revision,"selected":attached,"available":false,"state":"source-unavailable"});
            if let Ok(source)=self.source_at(&namespace,&revision){
                let manifest_grant=manifest.dependencies.iter().any(|pin|pin.namespace.to_string()==namespace&&pin.revision.to_string()==revision);
                if !attached&&!manifest_grant{
                    if let Some(grant)=grants.get(&(namespace.clone(),revision.clone())){
                        // No temporary query authority is exposed until the
                        // owner selects and the actual lease book admits it.
                        row["title"]=grant["policy"]["title"].clone();row["purpose"]=grant["policy"]["purpose"].clone();
                        row["profile"]=json!(source.manifest().manifest.profile.map(|p|p.to_string()));
                        row["state"]=json!("enrolled-grant-select-to-verify");
                        row["available"]=json!(grant["manifestChunk"]==source.manifest().chunk_digest()?.to_string());
                    }
                    b.output(&row)?;entries.push(row);continue;
                }
                let extent=router.foreign_policy_extent(&namespace,&revision,b.limits.memory_bytes)?;
                let reservation=extent.checked_mul(8).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: context policy")?;
                if reservation>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: context policy".into());}
                let _scope=self.reserve_external(reservation)?;
                b.charge(reservation.div_ceil(32)+1,0)?;
                let policy=router.foreign_policy(&namespace,&revision)?;
                row["state"]=json!("grant-unavailable");
                // Validate the actual active grant using its declared scope,
                // not an assumed invocation capability on every source.
                let operation=policy["leases"].as_array().and_then(|chain|chain.iter().find(|signed|signed["lease"]["id"]==policy["activeLease"]))
                    .and_then(|signed|signed["lease"]["operations"].as_array()).and_then(|ops|ops.first()).and_then(Value::as_str);
                if let Some(operation)=operation{
                    if let Ok(lease)=router.foreign_lease(&namespace,&revision,operation,"",0){
                        row["available"]=json!(true);row["state"]=json!("available");
                        row["title"]=policy["title"].clone();row["profile"]=json!(source.manifest().manifest.profile.map(|profile|profile.to_string()));
                        row["purpose"]=json!(lease.purpose);row["operations"]=json!(lease.operations);
                        if let Some(object)=policy["object"].as_str(){
                            if let Ok(read)=router.foreign_lease(&namespace,&revision,"query",object,0){
                                row["readHandle"]=json!({"namespace":namespace,"revision":revision,"object":object,"lease":read.id,"lease_epoch":read.epoch,
                                    "generation":self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.generation()});
                            }
                        }
                    }
                }
            }else if let Some(pin)=self.lazy_dependencies.get(&(namespace.clone(),revision.clone())){
                row["profile"]=json!(pin.profile.to_string());row["state"]=json!("catalog-source-needs-signed-grant");row["sourceVerified"]=json!(false);
                if let Some(grant)=grants.get(&(namespace.clone(),revision.clone())){
                    if grant["manifestChunk"]==pin.manifest.to_string(){
                        row["title"]=grant["policy"]["title"].clone();row["purpose"]=grant["policy"]["purpose"].clone();
                        row["profile"]=json!(pin.profile.to_string());
                        row["state"]=json!("catalog-source-select-to-verify");row["available"]=json!(true);
                        row["sourceVerified"]=json!(false);
                    }
                }
            }else if namespace==self.source.namespace()&&revision!=self.source.revision(){
                if let Some(grant)=grants.get(&(namespace.clone(),revision.clone())){
                    row["title"]=grant["policy"]["title"].clone();row["purpose"]=grant["policy"]["purpose"].clone();
                    row["state"]=json!("enrolled-historical-revision-select-to-verify");
                    row["available"]=json!(true);
                }
            }
            b.output(&row)?;entries.push(row);
        }
        let result=json!({"protocol":"asterion.context-clips/1","receiverRevision":self.source.revision(),"entries":entries,"after":next,"complete":next.is_none(),
            "scope":"existing signed dependency or independently enrolled host grant","receiverUnchanged":true,
            "maximumAttachmentBytes":self.context_attachment_limit(),"attachmentAvailable":!grants.is_empty()});
        b.output(&result)?;Ok(result)
    }
    fn contextual_clips_metered(&self,router_cancel:Option<Arc<AtomicBool>>,budget:&mut Budget<'_>)->Result<Vec<Value>>{
        // Count without cloning. Session residency itself walks the Clip
        // table, so reserve external memory only after releasing this lock.
        let selected_entry=|(consumer,consumer_revision,_,_):&(String,String,String,String)|
            consumer==self.source.namespace()&&consumer_revision==self.source.revision();
        let cap=budget.limits.memory_bytes;
        let entry_extent=|owner:&str,revision:&str,policy:&Value|->Result<u64>{
            let policy_bytes=crate::native_program::value_bytes(policy,cap,0)?;
            let names=u64::try_from(owner.len().checked_add(revision.len()).ok_or("E_LIMIT: Clip pin names")?)?;
            policy_bytes.checked_add(names).and_then(|v|v.checked_add(256)).ok_or_else(||"E_LIMIT: Clip metadata".into())
        };
        let (bytes,count)={
            let table=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?;
            let mut bytes=0u64;
            let mut count=0usize;
            for(key,policy)in table.iter().filter(|(key,_)|selected_entry(key)){
                budget.check()?;
                let extent=entry_extent(&key.2,&key.3,policy)?;
                bytes=bytes.checked_add(extent).filter(|total|*total<=cap).ok_or("E_RESOURCE_EXHAUSTED: contextual Clip roster")?;
                budget.charge(extent.div_ceil(32)+1,0)?;
                count=count.checked_add(1).ok_or("E_LIMIT: Clip roster count")?;
            }
            (bytes,count)
        };
        let _reservation=if bytes==0{None}else{Some(self.reserve_external(bytes)?)};
        // The table may have changed between measurement and reserve. Clone
        // one generation within the existing allowance, or refuse its growth.
        let selected={
            let table=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?;
            let mut rows=Vec::new();rows.try_reserve_exact(count)?;
            let mut remaining=bytes;
            for(key,policy)in table.iter().filter(|(key,_)|selected_entry(key)){
                let extent=entry_extent(&key.2,&key.3,policy)?;
                remaining=remaining.checked_sub(extent).ok_or("E_RESOURCE_EXHAUSTED: contextual Clip roster changed")?;
                if rows.len()==count{return Err("E_RESOURCE_EXHAUSTED: contextual Clip roster changed".into());}
                budget.charge(extent.div_ceil(32)+1,0)?;
                rows.push((key.2.clone(),key.3.clone(),policy.clone()));
            }
            rows
        };
        let router=self.router(router_cancel.unwrap_or_else(||Arc::new(AtomicBool::new(false))));
        let mut clips=Vec::new();
        for(namespace,revision,policy)in selected{
            budget.check()?;
            let mut clip=json!({"namespace":namespace,"revision":revision,"title":policy["title"],"object":policy["object"],
                "purpose":policy["purpose"],"lease":policy["activeLease"],"offers":[]});
            let source=match self.source_at(&namespace,&revision){Ok(source)=>source,Err(_)=>{clip["state"]=json!("source_unavailable");clips.push(clip);continue;}};
            if source.revision().to_string()!=revision{clip["state"]=json!("source_revision_unavailable");clips.push(clip);continue;}
            clip["profile"]=json!(source.manifest().manifest.profile.map(|profile|profile.to_string()));
            let lease=match router.foreign_lease(&namespace,&revision,"invoke","",0){Ok(lease)=>lease,Err(error)=>{
                clip["state"]=json!("no_active_invocation_grant");clip["reason"]=json!(error.to_string());clips.push(clip);continue;
            }};
            clip["lease_epoch"]=json!(lease.epoch);clip["generation"]=json!(self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.generation());
            let profile_object=source.manifest().manifest.exports.get("asterion.profile").map(|export|export.object.to_string())
                .filter(|id|router.foreign_lease(&namespace,&revision,"query",id,0).is_ok());
            let before_work=budget.work;
            let reservation=self.leases.lock().map_err(|_|"E_INTERNAL: lease accounting")?.reserve_cost(&lease.id,&router.root,"invoke",router.observed_authority_time()?,budget.limits.work.saturating_sub(budget.work))?;
            let mut charge=LeaseCharge{book:self.leases.clone(),reservation:Some(reservation)};
            let mut offers=Vec::new();let pinned=PackageSnapshot::new(source.clone());
            for(operation,export)in &source.manifest().manifest.exports{
                budget.check()?;
                if lease.select(&export.object.to_string(),"").is_err(){continue;}
                let Some(record)=pinned.record("mechanisms",&export.object.to_string(),budget)?else{continue;};
                let mut contract:operative::contracts::Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
                if contract.owner_revision=="self"{contract.owner_revision=revision.clone();}
                let roles=contract.inputs.iter().filter(|(_,role)|matches!(role.semantic_id.as_str(),"asterion:native/construction"|"asterion:sound/score"|"asterion:sound/source-performance"|"asterion:voice/performance"|"asterion:motion/sample-times"|"asterion:motion/observation"|"asterion:motion/start"|"asterion:style/native"|"asterion:taxonomy/revision"|"asterion:taxonomy/observations"|"asterion:taxonomy/candidates"|"asterion:character/observed"|"asterion:character/feature"|"asterion:character/element"|"asterion:character/mesh"|"asterion:theme/version"|"asterion:artwork/planar-drawing-source"|"asterion:spatial/retained-scene"|"asterion:character/spatialSceneSource"|"asterion:character/portableDiffuseView"|"asterion:recognition/approved-grouped-fit-scope"))
                    .map(|(name,role)|(name.clone(),role.semantic_id.clone())).collect::<Vec<_>>();
                if roles.is_empty(){continue;}
                let binding=router.bind_foreign(&namespace,&revision,operation,&lease,budget);
                budget.check()?;
                for(construction_role,semantic_role)in roles{
                budget.check()?;
                let mut offer=json!({"namespace":namespace,"revision":revision,"operation":operation,"mechanism":export.object.to_string(),
                    "constructionRole":construction_role,"semanticRole":semantic_role,"contract":contract,"contractFingerprint":contract.fingerprint()?,"lease":lease.id,
                    "lease_epoch":lease.epoch,"generation":clip["generation"],"profile":clip["profile"],"title":policy["title"],"grantedOperations":lease.operations,"inputs":record["payload"]["inputDefaults"]});
                if let Some(id)=&profile_object{offer["readableProfileObject"]=json!(id);}
                match &binding{
                    Ok(binding)=>{offer["bindingStatus"]=json!("bound");offer["binding"]=binding.clone();},
                    Err(error)=>{offer["bindingStatus"]=json!("unavailable");offer["reason"]=json!(error.to_string());},
                }
                budget.output(&offer)?;offers.push(offer);
                }
            }
            self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.authorize(&lease.id,&router.root,"invoke",router.observed_authority_time()?)?;
            charge.finish(budget.work.checked_sub(before_work).ok_or("E_INTERNAL: contextual offer cost")?)?;
            clip["state"]=json!("pinned");clip["offers"]=json!(offers);budget.check()?;clips.push(clip);
        }Ok(clips)
    }
    fn snapshot_source(&self,source:&PackageSnapshot,lease:Option<&operative::leases::Lease>,cancel:&AtomicBool)->Result<Value>{
        let mut budget=Budget::new(self.limits_for(&json!({}))?,cancel);self.snapshot_source_bounded(source,lease,&mut budget)
    }
    fn snapshot_source_bounded(&self,source:&PackageSnapshot,lease:Option<&operative::leases::Lease>,b:&mut Budget<'_>)->Result<Value>{
        let memory=b.limits.memory_bytes;
        let m=&source.reader.manifest().manifest;
        let profile=m.profile.ok_or("E_UNSUPPORTED: neutral file has no derivative profile")?.to_string();
        let export=m.exports.get("asterion.profile").ok_or("E_INCOMPLETE: derivative profile content missing")?;
        let root_id=export.object.to_string();if let Some(lease)=lease{lease.select(&root_id,"")?;}
        let root=source.record("objects",&root_id,b)?.ok_or("E_INCOMPLETE: profile root missing")?;
        let extent=crate::native_program::value_bytes(&root,memory,0)?;
        if extent.checked_mul(5).and_then(|bytes|bytes.checked_add(65536)).is_none_or(|bytes|bytes>memory){return Err("E_RESOURCE_EXHAUSTED: derivative profile projection memory".into());}
        let body=root.get("payload").or_else(||root.get("value")).ok_or("E_TYPE: profile native payload")?;
        let mut snapshot=json!({"profile":profile,"namespace":source.namespace(),"revision":source.revision(),
            "content":body["content"],"data":body["data"],"operations":body["operations"],
            "objects":{},"assertions":{},"relations":[],"mechanisms":{},"resources":{},"viewState":self.view_state});
        if let Some(data)=body["data"].as_object(){for(key,value)in data{if snapshot.get(key).is_none(){snapshot[key]=value.clone();}}}
        fn references(value:&Value,out:&mut BTreeSet<String>,b:&mut Budget<'_>,depth:u32)->Result<()>{
            b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: profile semantic reference depth".into());}
            match value{
                Value::String(text)=>{if SemanticId::from_str(text).is_ok()&&!out.contains(text){
                    if (out.len()as u64+1).checked_mul(384).is_none_or(|bytes|bytes>b.limits.memory_bytes/8){return Err("E_RESOURCE_EXHAUSTED: profile semantic reference frontier".into());}
                    out.insert(text.clone());
                }},
                Value::Array(values)=>for value in values{references(value,out,b,depth+1)?;},
                Value::Object(values)=>for value in values.values(){references(value,out,b,depth+1)?;},_=>{},
            }Ok(())
        }
        let mut queue=BTreeSet::new();references(body,&mut queue,b,0)?;
        snapshot["objects"][&root_id]=root;
        let mut seen=BTreeSet::from([root_id]);let mut retained=crate::native_program::value_bytes(&snapshot,memory,0)?;
        while let Some(id)=queue.pop_first(){
            b.charge(1,0)?;if !seen.insert(id.clone()){continue;}
            let index_bytes=(queue.len()as u64+seen.len()as u64).checked_mul(384).ok_or("E_RESOURCE_EXHAUSTED: profile semantic index extent")?;
            let available=memory.checked_sub(retained).and_then(|bytes|bytes.checked_sub(index_bytes)).filter(|bytes|*bytes>=4096).ok_or("E_RESOURCE_EXHAUSTED: retained native profile and index memory")?;
            let Ok(semantic)=SemanticId::from_str(&id)else{continue;};
            if semantic.namespace.to_string()!=source.namespace(){continue;}
            if let Some(lease)=lease{lease.select(&id,"")?;}
            for table in ["objects","assertions","relations","mechanisms"]{
                b.limits.memory_bytes=available/3;let read=source.record(table,&id,b);b.limits.memory_bytes=memory;
                if let Some(record)=read?{
                    let extent=crate::native_program::value_bytes(&record,available/3,0)?;
                    let body=record.get("payload").or_else(||record.get("value")).unwrap_or(&Value::Null);
                    let resource=body["chunks"].is_array()&&body["size"].is_u64();
                    references(&record,&mut queue,b,0)?;
                    let additional=extent.checked_mul(if resource{2}else{1}).and_then(|bytes|bytes.checked_add(id.len()as u64+1024)).ok_or("E_RESOURCE_EXHAUSTED: profile record projection extent")?;
                    retained=retained.checked_add(additional).filter(|bytes|bytes.checked_add(index_bytes).is_some_and(|sum|sum<=memory)).ok_or("E_RESOURCE_EXHAUSTED: aggregate native profile memory")?;
                    if resource{snapshot["resources"][&id]=body.clone();}
                    if table=="relations"{snapshot[table].as_array_mut().ok_or("E_INTERNAL: relation profile projection")?.push(record);}
                    else{snapshot[table][&id]=record;}
                    break;
                }
            }
        }
        snapshot["authorityStatus"]=json!(if source.reader.authority()==AuthorityState::Authorized{"authorized"}else{"verified_origin_only"});
        snapshot["accessReceipt"]=b.receipt();Ok(snapshot)
    }
    fn foreign_snapshot(&self,q:&Value,cancel:Arc<AtomicBool>)->Result<Value>{
        let namespace=q["namespace"].as_str().unwrap_or(self.source.namespace());let revision=operative::field(q,"revision")?;
        let source=self.source_at(namespace,revision)?;
        if source.revision().to_string()!=revision{return Err("E_STALE: target file revision".into());}
        let router=self.router(cancel.clone());
        let root=source.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: target profile")?.object.to_string();
        let lease=router.foreign_lease(namespace,revision,"query",&root,0)?;
        if q.get("lease").is_some_and(|id|id!=&lease.id)||q.get("lease_epoch").is_some_and(|epoch|epoch.as_u64()!=Some(lease.epoch))||
            q.get("generation").is_some_and(|generation|generation.as_u64()!=self.leases.lock().ok().map(|book|book.generation())){
            return Err("E_PERMISSION: stale target native handle".into());
        }
        let reservation=self.leases.lock().map_err(|_|"E_INTERNAL: lease accounting")?.reserve_cost(&lease.id,&router.root,"query",router.observed_authority_time()?,self.host_limits.work)?;
        let mut charge=LeaseCharge{book:self.leases.clone(),reservation:Some(reservation)};
        let mut snapshot=self.snapshot_source(&PackageSnapshot::new(source.clone()),Some(&lease),&cancel)?;
        self.leases.lock().map_err(|_|"E_INTERNAL: lease accounting")?.authorize(&lease.id,&router.root,"query",router.observed_authority_time()?)?;
        charge.finish(snapshot["accessReceipt"]["work"].as_u64().ok_or("E_INTERNAL: missing native read receipt")?)?;
        snapshot["viewState"]=q.get("viewState").cloned().unwrap_or_else(||json!({"section":0,"selected":null,"version":null,"tick":0}));
        snapshot["readLease"]=json!({"lease":lease.id,"lease_epoch":lease.epoch,"generation":self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.generation()});
        Ok(snapshot)
    }
    pub fn resource_info(&self,id:&str)->Result<Value>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(self.host_limits.clone(),&cancel);self.resource_info_bounded(id,&mut b)
    }
    pub fn resource_info_bounded(&self,id:&str,b:&mut Budget<'_>)->Result<Value>{
        if self.artifacts.contains_key(id){let info=&self.generated.get(id).ok_or("E_INCOMPLETE: generated resource")?["payload"];
            let extent=crate::native_program::value_bytes(info,b.limits.memory_bytes,0)?;b.charge(extent.div_ceil(64)+1,0)?;return Ok(info.clone());}
        if self.output_only{return Err("E_PERMISSION: retained output view does not grant source-file reads".into());}
        let record=self.source.record("objects",id,b)?.ok_or("E_UNAVAILABLE: native resource")?;
        let payload=record.get("payload").or_else(||record.get("value")).ok_or("E_TYPE: resource payload")?;
        if payload["size"].as_u64().is_none()||payload["chunks"].as_array().is_none(){return Err("E_TYPE: resource extent/chunks".into());}
        let extent=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
        if extent.checked_mul(2).is_none_or(|bytes|bytes>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: resource descriptor copy".into());}
        b.charge(extent.div_ceil(64)+1,0)?;
        Ok(payload.clone())
    }
    pub(crate) fn prepare_resource_read(&self,id:&str,b:&mut Budget<'_>)->Result<(u64,Option<ResourceReadPlan>)>{
        b.check()?;
        let resource=self.resource_info_bounded(id,b)?;
        let size=resource["size"].as_u64().ok_or("E_TYPE: media resource extent")?;
        let plan=if self.artifacts.contains_key(id){None}else{ResourceReadPlan::compile(&self.source,&resource,b)?};
        Ok((size,plan))
    }
    pub fn resource(&self,id:&str,start:u64,end:u64)->Result<Vec<u8>>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(self.host_limits.clone(),&cancel);self.resource_bounded(id,start,end,&mut b)
    }
    pub fn resource_bounded(&self,id:&str,start:u64,end:u64,b:&mut Budget<'_>)->Result<Vec<u8>>{
        b.check()?;
        end.checked_sub(start).filter(|length|*length<=b.limits.output_bytes&&*length<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: native resource range output")?;
        if let Some(bytes)=self.artifacts.get(id){
            return bytes.read(start,end,b);
        }
        if self.output_only{return Err("E_PERMISSION: retained output view does not grant source-file reads".into());}
        let resource=self.resource_info_bounded(id,b)?;read_resource(&self.source,&resource,start,end,b)
    }
    pub fn request(&mut self,request:&Value,cancel:Arc<AtomicBool>)->Result<Value>{
        self.request_after_host(request,cancel,0,false)
    }
    /// The host may already hold this exact input tree and charge work for
    /// parsing plus its bounded response transfer. Do not duplicate its
    /// reservation, or let the native handler reuse that precharged work.
    /// Presentation capability for the actual enrolled WP07 research runtime.
    /// No source paths, journal keys, signing secrets, or writable source
    /// configuration are exposed to the human interface.
    pub(crate) fn research_view_capability(&self)->Value{
        let manifest=&self.source.reader.manifest().manifest;
        let config=self.task_runtime.as_ref().and_then(|v|v.get("research"));
        let available=self.compute&&self.edit&&self.signing.is_some()&&!self.output_only
            &&self.source.reader.authority()==AuthorityState::Authorized&&manifest.profile==Some(Profile::Executable(9))
            &&manifest.exports.contains_key("creator.research.reason")&&manifest.exports.contains_key("creator.research.reconcile")
            &&config.is_some_and(|v|v["executionAuthorized"]==true&&v["researchGrant"]==true);
        let population=config.filter(|v|available&&v["populationResearchGrant"]==true)
            .and_then(|v|v["maximumPopulationSeries"].as_u64()).filter(|n|*n>0&&*n<=65_536);
        json!({"protocol":"asterion.research-view/1","available":available,
            "namespace":self.source.namespace(),"revision":self.source.revision(),
            "ownerSubmission":available&&config.is_some_and(|v|v["ownerSubmissionGrant"]==true),
            "canonicalAdmission":available&&config.is_some_and(|v|v["canonicalAdmissionGrant"]==true),
            "populationResearch":population.is_some(),"maximumPopulationSeries":population})
    }
    pub(crate) fn request_after_host(&mut self,request:&Value,cancel:Arc<AtomicBool>,
        host_work:u64,projection_held:bool)->Result<Value>{
        request.as_object().ok_or("E_TYPE: native request envelope")?;
        if request.get("params").is_some_and(|value|!value.is_null()&&!value.is_object()){return Err("E_TYPE: native request parameters".into());}
        let declared=request["params"].get("budget").or_else(||request.get("budget"))
            .map(<Limits as serde::Deserialize>::deserialize).transpose()?;
        let work_limit=declared.as_ref().map_or(self.host_limits.work,|grant|grant.work.min(self.host_limits.work));
        let maximum=declared.as_ref().map_or(self.host_limits.memory_bytes,|grant|grant.memory_bytes.min(self.host_limits.memory_bytes));
        let request_bytes=crate::native_program::value_bytes(request,self.available_memory()?.min(maximum),0)?;
        let host_work=host_work.checked_add(request_bytes.div_ceil(16)+1).filter(|used|*used<=work_limit)
            .ok_or("E_RESOURCE_EXHAUSTED: host request flattening work")?;
        let peak=request_bytes.checked_mul(if projection_held{2}else{3}).and_then(|bytes|bytes.checked_add(4096))
            .filter(|bytes|*bytes<=maximum).ok_or("E_RESOURCE_EXHAUSTED: flattened request memory")?;
        let mut request_memory=self.reserve_external(peak)?;
        if self.live_clock{self.now=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs();}
        let mut q=request.clone();
        if let Some(params)=request["params"].as_object(){for(k,v)in params{if k=="method"{return Err("E_TYPE: method override".into());}q[k]=v.clone();}}
        // The envelope is flattened once. Retaining it would let a forwarded
        // child request restore an obsolete revision or a broader old budget.
        if let Some(fields)=q.as_object_mut(){fields.remove("params");}
        let live=(if projection_held{0}else{request_bytes}).checked_add(crate::native_program::value_bytes(&q,peak,0)?).and_then(|bytes|bytes.checked_add(4096)).ok_or("E_LIMIT: live native request memory")?;
        request_memory.shrink(live)?;
        if q["outputView"]==true&&!self.output_only{
            let _forward=self.reserve_external(crate::native_program::value_bytes(&q,self.available_memory()?,0)?.checked_add(4096).ok_or("E_LIMIT: forwarded request")?)?;
            let forwarded=self.limits_for(&q)?;
            let key=(operative::field(&q,"namespace")?.to_owned(),operative::field(&q,"revision")?.to_owned());
            let target=self.output_views.get_mut(&key).ok_or("E_UNAVAILABLE: actual retained production view")?;
            let forwarded=forwarded.intersection(&target.host_limits);
            let _scope=target.restrict_external_to(forwarded.memory_bytes)?;
            q["budget"]=serde_json::to_value(forwarded)?;
            let mut selected=q.clone();let fields=selected.as_object_mut().ok_or("E_TYPE: output view request")?;
            fields.remove("consumerRevision");fields.remove("outputView");fields.remove("hostView");
            let mut result=target.request_after_host(&selected,cancel,host_work,false)?;
            if matches!(q["method"].as_str(),Some("derivativeDescribe"|"derivativeSelect"|"derivativeValidate")){result["readLease"]=json!({"outputView":true});}
            if q["method"]=="resultPick"&&result["target"].is_object(){result["target"]["outputView"]=json!(true);}
            if q["method"]=="nativeText"{retain_forwarded_text_route(&q,&mut result)?;}
            return Ok(result);
        }
        // A newly constructed target is an independently authorized native
        // session in the same existing host. Only human/host requests enter
        // this boundary; file-originated calls still use scoped NativeRouter.
        if q["hostView"]==true{
          if let Some(namespace)=q["namespace"].as_str().filter(|n|*n!=self.source.namespace()).map(str::to_owned){
            let _forward=self.reserve_external(crate::native_program::value_bytes(&q,self.available_memory()?,0)?.checked_add(4096).ok_or("E_LIMIT: forwarded request")?)?;
            let forwarded=self.limits_for(&q)?;
            let revision=operative::field(&q,"revision")?;
            let preview=self.candidate_preview.as_ref().is_some_and(|target|target.source.namespace()==namespace&&target.source.revision()==revision);
            if preview&&!matches!(q["method"].as_str(),Some("capabilities"|"inspect"|"packages"|"nativeQuery"|"query"|"nativeResourceRead"|"resourceInfo"|"derivativeSelect"|"derivativeDescribe"|"derivativeValidate"|"derivativeView"|"viewState"|"resultPick"|"resultPresentation"|"resultConsumption"|"sceneDescribe"|"scenePick"|"imagePick"|"viewSelect"|"viewSection"|"viewOrbit"|"viewMode"|"viewIsolate"|"viewImage"|"viewPalette"|"viewMenu"|"viewScroll"|"viewGraph"|"mediaInfo"|"mediaWaveform"|"mediaSelect"|"mediaSeek"|"audio"|"toggle"|"tick"|"textScale"|"nativeText"|"viewStudy"|"mediaCompare"|"viewScore"|"mediaStem"|"viewEditorial"|"viewRecognitionEvidence")){
                return Err("E_PERMISSION: private candidate preview grants inspection only".into());
            }
            let target=if preview{self.candidate_preview.as_mut()}else{self.registered_views.get_mut(&namespace).filter(|target|target.source.revision()==revision)};
            if let Some(target)=target{
                let forwarded=forwarded.intersection(&target.host_limits);
                let _scope=target.restrict_external_to(forwarded.memory_bytes)?;
                q["budget"]=serde_json::to_value(forwarded)?;
                let mut selected=q.clone();selected.as_object_mut().ok_or("E_TYPE: host target request")?.remove("consumerRevision");
                let mut result=target.request_after_host(&selected,cancel,host_work,false)?;
                if matches!(q["method"].as_str(),Some("derivativeDescribe"|"derivativeSelect"|"derivativeValidate")){
                    result["readLease"]=json!({"hostView":true});
                }
                return Ok(result);
            }
          }
        }
        let method=operative::field(&q,"method")?.to_owned();
        if self.task_runtime.as_ref().is_some_and(|host|host["directRetention"]==true)&&
            (matches!(method.as_str(),"nativeTask"|"derivativeTask"|"nativeMethodologyTask")||
            (method=="nativeExperience"&&!matches!(q["operation"].as_str(),Some("retainedOutputList"|"observeState"|"observeResult")))){
            return Err("E_PERMISSION: ordinary output retention is not a general task or learning grant".into());
        }
        if self.output_only&&!matches!(method.as_str(),"capabilities"|"inspect"|"packages"|"nativeQuery"|"query"|"nativeResourceRead"|"resourceInfo"|"nativeExport"|
            "derivativeSelect"|"derivativeDescribe"|"derivativeView"|"viewState"|"resultPick"|"resultPresentation"|"resultConsumption"|"sceneDescribe"|"scenePick"|"imagePick"|"viewSelect"|"viewOrbit"|"viewMode"|
            "viewIsolate"|"viewImage"|"viewPalette"|"viewScroll"|"viewGraph"|"mediaInfo"|"mediaWaveform"|"mediaSelect"|"mediaSeek"|"audio"|"toggle"|"tick"|"textScale"|"nativeText"|"viewStudy"|"mediaCompare"|"viewScore"|"mediaStem"|"viewEditorial"|"viewRecognitionEvidence"){
            return Err("E_PERMISSION: retained production view conveys inspection/export rights, not source owner authority".into());
        }
        if q.get("consumerRevision").is_some_and(|revision|revision!=self.source.revision()){return Err("E_STALE: receiver revision changed".into());}
        // Host construction/task/evolution envelopes name their target owner,
        // not an already clipped foreign invocation. Their own typed target
        // CAS, authority and transaction guards remain in the native handler.
        let receiver_operation=matches!(method.as_str(),"clipIssue"|"clipAttach"|"clipDetach"|"clipRevoke"|"nativeRegisterConstructed"|"nativeImport"|"nativeReleaseInput"|
            "nativeConstruct"|"nativeStageCandidate"|"nativePublishCandidate"|"nativeTransaction"|"nativeEvolution"|"nativeTask"|"nativeConformance"|"nativeAcquisition"|"nativeCreator"|"nativeCollection"|"nativeResearch"|"nativeCalibrationReference"|"nativeConstructedView"|"nativeReview"|"nativeCanonicalSync"|"nativeCanonicalObserved"|"nativeCanonicalMigrate");
        let selected_revision=if !receiver_operation&&self.foreign_request(&q){
            q["revision"].as_str().ok_or("E_STALE: foreign request needs an exact revision")?
        }else{self.source.revision()};
        if q.get("expected").is_some_and(|v|v!=selected_revision){
            return Err("E_REVISION_CONFLICT: selected native revision changed".into());
        }
        let mut b=Budget::new(self.limits_for(&q)?,&cancel);
        b.charge(host_work,0)?;
        match method.as_str(){
            "nativeConformance"=>self.conformance(&q,&mut b,cancel.clone()),
            "nativeExperience"=>self.experience(&q,&mut b,cancel.clone()),
            "nativeReview"=>self.quality_review(&q,&mut b),
            "nativeText"=>self.native_text(&q,&mut b,cancel.clone()),
            "nativeLearningCycle"=>self.learning_cycle(&q,&mut b,cancel.clone()),
            "nativeAcquisition"=>self.corpus_acquisition(&q,&mut b,cancel.clone()),
            "nativeVisualStudy"=>self.visual_study(&q,&mut b,cancel.clone()),
            "nativeArtComparison"=>art_comparison::compare(self,&q,&mut b),
            "nativeRegionalComparison"=>{
                if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
                    self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||q["expected"]!=self.source.revision(){
                    return Err("E_PERMISSION: current signed E08 required".into())
                }
                crate::knowledge_appearance::regional_comparison(&q,&mut b)
            }
            "nativeRecognitionConcepts"=>{
                if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
                    self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||q["expected"]!=self.source.revision(){
                    return Err("E_PERMISSION: current signed E08 concept evidence scope required".into());
                }
                let mut numerical=crate::owned_inference::Budget::new(b.limits.memory_bytes.min(self.available_memory()?),b.limits.work.saturating_sub(b.work));
                let result=match q["mode"].as_str(){
                    Some("project")=>json!({"embedding":if q["measurements"].is_array(){
                        recognition_concepts::project_measured(&q["features"],&q["regions"],&q["measurements"],&mut numerical,&cancel)?
                    }else{recognition_concepts::project(&q["features"],&q["regions"],&mut numerical,&cancel)?}}),
                    Some("ordinaryRegionProject")=>recognition_concepts::ordinary_motifs::project(&q,&mut numerical,&cancel)?,
                    Some("ordinaryMotifFit")=>recognition_concepts::ordinary_motifs::fit(&q,&mut numerical,&cancel)?,
                    Some("ordinaryMotifObserve")=>recognition_concepts::ordinary_motifs::observe(&q,&mut numerical,&cancel)?,
                    Some("ordinaryMotifTopics")=>recognition_concepts::ordinary_motifs::associate(&q,&mut numerical,&cancel)?,
                    Some("ordinarySemanticFit")=>{
                        if let Some(priors)=q["priorModels"].as_array(){for item in priors{
                            if item["model"]["producerRevision"]!=self.source.revision()||item["model"]["producerNamespace"]!=self.source.namespace(){
                                return Err("E_EVIDENCE: prior semantic mode belongs to another E08 revision".into());
                            }
                        }}
                        let mut result=recognition_concepts::ordinary_motifs::semantic_fit(&q,&mut numerical,&cancel)?;
                        for model in result["models"].as_array_mut().ok_or("E_SHAPE: semantic model roster")?{
                            model["producerRevision"]=json!(self.source.revision());
                            model["producerNamespace"]=json!(self.source.namespace());
                        }
                        result
                    },
                    Some("ordinarySemanticObserve")=>{
                        for item in q["models"].as_array().ok_or("E_SHAPE: semantic model roster")?{
                            if item["model"]["producerRevision"]!=self.source.revision()||item["model"]["producerNamespace"]!=self.source.namespace(){
                                return Err("E_EVIDENCE: semantic vocabulary belongs to another E08 revision".into());
                            }
                        }
                        recognition_concepts::ordinary_motifs::semantic_observe(&q,&mut numerical,&cancel)?
                    },
                    Some("ordinaryMotifOpenContext")=>recognition_concepts::ordinary_motifs::associate_open_context(&q,&mut numerical,&cancel)?,
                    Some("temporalResidualObserve")=>temporal_study::observe(&q,&mut numerical,&cancel)?,
                    Some("temporalResidualFit")=>temporal_study::fit(&q,&mut numerical,&cancel)?,
                    Some("videoJunkVisualFit")=>temporal_study::junk_fit(&q,&mut numerical,&cancel)?,
                    Some("videoJunkVisualSuggest")=>temporal_study::junk_suggest(&q,&mut numerical,&cancel)?,
                    Some("fit")=>{
                        let mut model=recognition_concepts::fit(&q,&mut numerical,&cancel)?;
                        model["producerNamespace"]=json!(self.source.namespace());
                        model["producerRevision"]=json!(self.source.revision());model
                    },
                    Some("populationOnly")=>{
                        let edition=operative::field(&q,"edition")?;
                        if edition.len()!=64||!edition.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')){
                            return Err("E_SCOPE: exact reviewed E08 feature edition".into());
                        }
                        json!({"schema":"asterion.e08-population-moments/1","edition":edition,
                            "producerNamespace":self.source.namespace(),"producerRevision":self.source.revision(),
                            "population":recognition_concepts::population_model(&q["population"])?})
                    },
                    Some("adaptPopulation")=>{
                        let mut model=q["model"].clone();
                        if model["schema"]!="asterion.e08-concept-retrieval/1"||model["edition"]!=q["edition"]||
                            model["producerNamespace"]!=self.source.namespace()||model["producerRevision"]!=self.source.revision()||
                            model["canonicalWrite"]!=false||model["calibrated"]!=false{
                            return Err("E_STALE: same reviewed E08 feature model required".into());
                        }
                        model["population"]=recognition_concepts::population_model(&q["population"])?;model
                    },
                    Some("predict")=>recognition_concepts::predict(&q,&mut numerical,&cancel)?,
                    Some("predictBatch")=>recognition_concepts::predict_batch(&q,&mut numerical,&cancel)?,
                    _=>return Err("E_TYPE: E08 concept evidence operation".into()),
                };
                b.charge(numerical.work,0)?;
                b.output(&result)?;Ok(result)
            },
            "nativeRasterSurvey"=>self.raster_survey(&q,&mut b),
            "nexusSignedTask"=>self.nexus_signed_task(&q,&mut b),
            "nexusRunSignedGeometry"=>self.run_nexus_signed_geometry(&q,&mut b,cancel.clone()),
            "nativeCanvas"=>self.canvas(&q,&mut b,cancel.clone()),
            "nativeAnimationSequence"=>self.animation_sequence(&q,&mut b,cancel.clone()),
            "nativeWritingSection"=>self.writing_section(&q,&mut b,cancel.clone()),
            "nativeWritingRepresentation"=>self.writing_representation(&q,&mut b),
            "nativeWritingLexicalObservation"=>self.writing_lexical_observation(&q,&mut b),
            "nativeLiteraryObservation"=>self.literary_observation(&q,&mut b,cancel.clone()),
            "nativeMethodologyTask"=>{
                let manifest=&self.source.reader.manifest().manifest;
                if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
                    q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
                    !matches!(manifest.profile,Some(Profile::Executable(1..=7))){
                    return Err("E_PERMISSION: current signed production task required".into())
                }
                let result=if q["mode"]=="execute-bound-step"{self.methodology_bound_execution(&q,&mut b,&cancel)?}else if q["mode"]=="describe-causal-alternative"{self.causal_alternative_contract(&mut b)?}else if q["mode"]=="compare-causal-alternative"{self.causal_alternative_trial(&q,&mut b,&cancel)?}else if q["mode"]=="describe-bound-alternative"{self.methodology_alternative_contract(&q,&mut b)?}else if q["mode"]=="compare-bound-alternative"{self.methodology_alternative_trial(&q,&mut b,&cancel)?}else{
                    let source=q["source"].as_str().ok_or("E_TYPE: exact Methodology source")?;
                    crate::native_program::methodology_procedure::plan(source,&q["intent"],&q["facts"],&q["completed"],&mut b)?
                };
                b.output(&result)?;Ok(result)
            },

            "nativeWrittenMethodologyLiteral"=>self.written_methodology_literal(&q,&mut b,cancel.clone()),
            "nativeTextSpecialistPlan"=>self.text_specialist_plan(&q,&mut b),
            "nativeIdentificationEvidence" if q.get("timeline").is_some()=>self.identification_frame(&q,&mut b,cancel.clone()),
            "nativeIdentificationEvidence"=>self.identification_evidence(&q,&mut b,cancel.clone()),
            "nativeSoundSequence" if q.get("riffWordAligned").is_some()=>{
                if q["mode"]!="grid"||q["riffWordAligned"]!=true{
                    return Err("E_TYPE: PCM24 word alignment applies only to the native Sound grid".into());
                }
                let already=b.output_bytes;
                let mut grid=self.sound_sequence(&q,&mut b,cancel.clone())?;
                sound_riff::align_grid(&mut grid)?;
                // The old grid was buffered, not sent. Meter only the
                // actual wire output, while keeping all work already charged.
                b.output_bytes=already;
                b.output(&grid)?;
                Ok(grid)
            },
            "nativeSoundSequence"=>self.sound_sequence(&q,&mut b,cancel.clone()),
            "nativeVoicePhrase"=>self.voice_phrase(&q,&mut b,cancel.clone()),
            "nativeLearningOrigin"=>self.learning_origin(&q,&mut b),
            "nativeRecoverLearning"=>self.recover_learning_state(&q,&mut b),
            "nativeStereoWindow"=>self.stereo_window(&q,&mut b,&cancel),
            "nativeRoutedEntailment"=>self.routed_entailment(&q,&mut b,cancel.clone()),
            "nativeMeasuredCreator"=>self.measured_creator(&q,&mut b,cancel.clone()),
            "nativeMeasuredGeometry"=>self.measured_geometry(&q,&mut b,cancel.clone()),
            "nativeScopedProduction"=>self.scoped_production(&q,&mut b,cancel.clone()),
            "nativeProductionProbe"=>self.production_probe(&q,&mut b,cancel.clone()),
            "nativeCompetenceReview"|"nativeLearningDiagnosisReview"=>{
                if self.output_only||self.source.reader.authority()!=AuthorityState::Authorized {
                    return Err("E_PERMISSION: authenticated producer opening required".into());
                }
                use sha2::{Digest,Sha256};
                let mut file=std::fs::File::open(&self.path)?;
                let before=file.metadata()?;let mut digest=Sha256::new();let mut bytes=0u64;let mut block=[0u8;65536];
                while bytes<before.len(){
                    b.check()?;let extent=usize::try_from((before.len()-bytes).min(block.len()as u64))?;
                    b.charge(extent as u64,extent as u64)?;
                    let n=file.read(&mut block[..extent])?;if n==0{return Err("E_IO: producer shortened during qualification verification".into());}
                    digest.update(&block[..n]);
                    bytes=bytes.checked_add(n as u64).ok_or("E_LIMIT: producer bytes")?;
                }
                let after=file.metadata()?;
                if bytes!=before.len()||after.len()!=before.len()||after.modified()?!=before.modified()? {return Err("E_STALE: producer changed during qualification verification".into());}
                let diagnostic=method=="nativeLearningDiagnosisReview";
                if diagnostic&&q["expected"]!=self.source.revision(){return Err("E_STALE: exact candidate revision required for independent diagnosis import".into());}
                let envelope=if diagnostic{&q["diagnosis"]}else{&q["certificate"]};
                let key=decode_hex::<32>(operative::field(&envelope["proof"],"publicKey")?)?;
                let owner:NamespaceId=self.source.namespace().parse()?;
                if self.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&key)){
                    return Err("E_AUTHORITY: producer signing key cannot certify its own competence".into());
                }
                {
                    let review_key=decode_hex::<32>(operative::field(&envelope["body"]["review"]["proof"],"publicKey")?)?;
                    if self.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&review_key)){
                        return Err("E_AUTHORITY: producer signing key cannot supply its own independent review".into());
                    }
                }
                if diagnostic{
                    crate::native_evolution::diagnosis::verify(envelope,self.source.namespace(),self.source.revision(),
                        &format!("{:x}",digest.finalize()),false,self.competence_authorities.as_deref().unwrap_or(&self.trust),&mut b)
                }else{
                    let trust=self.competence_authorities.as_deref().unwrap_or(&self.trust);
                    let verified=crate::native_competence::verify_certificate(envelope,self.source.namespace(),self.source.revision(),
                        &format!("{:x}",digest.finalize()),trust,&mut b)?;
                    if let Some(prior)=q.get("predecessorCertificate"){
                        for proof in [&prior["proof"],&prior["body"]["review"]["proof"]]{
                            let key=decode_hex::<32>(operative::field(proof,"publicKey")?)?;
                            if self.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&key)){
                                return Err("E_AUTHORITY: predecessor certificate uses a producer key".into())
                            }
                        }
                        let next:crate::native_competence::Contract=serde_json::from_value(envelope["body"]["contract"].clone())?;
                        let previous=crate::native_competence::verify_certificate(prior,self.source.namespace(),
                            &next.baseline,&next.baseline_sha256,trust,&mut b)?;
                        if next.predecessor_profile.as_deref()!=previous["certificateDigest"].as_str(){
                            return Err("E_STALE: exact predecessor qualification required".into())
                        }
                        let old:crate::native_competence::Contract=serde_json::from_value(prior["body"]["contract"].clone())?;
                        next.preserves_inventory(&old)?;
                    }
                    Ok(verified)
                }
            }
            "nativeCharacterEnvelope"=>self.character_envelope(&q,&mut b,cancel.clone()),
            "nativeArtistEnvelope"=>self.artist_envelope(&q,&mut b,cancel.clone()),
            "nativeCreator"=>self.creator(&q,&mut b,cancel.clone()),
            "nativeOriginalCharacter"=>self.original_character(&q,&mut b,cancel.clone()),
            "nativeCollection"=>self.collection(&q,&mut b,cancel.clone()),
            "nativeResearch"=>self.research(&q,&mut b,cancel.clone()),
            "nativeCalibrationReference"=>self.calibration_reference(&q,&mut b,cancel.clone()),
            "nativeConstructedView"=>self.constructed_view(&q,&mut b),
            "derivativeTask"=>self.action_task(&q,&mut b,cancel.clone()),
            "derivativeAction"=>self.action_form(&q,&mut b,cancel.clone()),
            "nativeResultCorrection"|"nativeRefinementComparison"=>self.result_correction(&q,&mut b,cancel.clone()),
            "nativeStructuralCorrection"=>self.structural_correction(&q,&mut b,cancel.clone()),
            "nativeRetainedAnimationCorrection"=>self.retained_animation_correction(&q,&mut b,cancel.clone()),
            "nativeRecognitionCorrection"=>self.recognition_correction(&q,&mut b,cancel.clone()),
            "nativeRetainedSpatialAnimationCorrection"=>self.retained_spatial_animation_correction(&q,&mut b,cancel.clone()),
            "nativeRetainedSurfaceCorrection"=>self.retained_surface_correction(&q,&mut b,cancel.clone()),
            "nativeAudioCorrection"=>self.retained_audio_correction(&q,&mut b,cancel.clone()),
            "nativeContextClips"=>self.context_clips(&q,&mut b,cancel.clone()),
            "nativeContextAttach"=>self.context_attach_source(&q,&mut b,cancel.clone()),
            "nativeTask"|"nativeConstruct"|"nativeStageCandidate"|"nativePublishCandidate"|"nativeTransaction"|"nativeEvolution"=>{
                if method!="nativeTask"&&!self.edit{return Err("E_PERMISSION: host session has no construction/publication authority".into());}
                let added=crate::native_program::value_bytes(&q,b.limits.memory_bytes,0)?.checked_add(4096)
                    .ok_or("E_LIMIT: delegated host envelope")?;
                let _host=self.reserve_external(added)?;
                b.charge(added.div_ceil(16),0)?;
                let mut limits=self.limits_for(&q)?;
                let scoped_memory=limits.memory_bytes;
                // These host entrypoints create their own Budget. Only lend
                // the remaining work rather than spending the parent wire and
                // argument-copy allowances again in the child.
                if matches!(method.as_str(),"nativeTask"|"nativeTransaction"|"nativeEvolution")&&
                    !(method=="nativeTask"&&q["operation"]=="run"){
                    limits.work=limits.work.checked_sub(b.work).ok_or("E_RESOURCE_EXHAUSTED: delegated host work")?;
                }
                let mut host=q.clone();host["budget"]=serde_json::to_value(limits)?;
                match method.as_str(){
                    "nativeTask" if host["operation"]=="run"=>{
                        if !self.compute{return Err("E_PERMISSION: trusted native execution capability required for a task stage".into());}
                        let mut execute=|call:&operative::tasks::StageCall,live:Arc<AtomicBool>,available:&Limits,reads:Arc<operative::ReadMeter>|self.task_stage(&host,call,live,available,reads);
                        crate::native_tasks::run_next_metered(&host,cancel.clone(),&mut b,&mut execute)
                    }
                    "nativeTask"=>crate::native_tasks::request_attached(&host,&cancel),
                    "nativeConstruct"=>b.with_memory_cap(scoped_memory,|b|crate::native_construct::construct_metered(&host,&cancel,b)),
                    "nativeStageCandidate"=>b.with_memory_cap(scoped_memory,|b|crate::native_construct::stage_candidate_metered(&host,&cancel,b)),
                    "nativePublishCandidate"=>b.with_memory_cap(scoped_memory,|b|crate::native_construct::publish_candidate_metered(&host,&cancel,b)),
                    "nativeTransaction"=>crate::native_transactions::request_attached(&host,&cancel),
                    _=>crate::native_evolution::request_attached(&host,&cancel),
                }
            }
            "capabilities"=>{
                let retention=self.task_runtime.as_ref().is_some_and(|host|host["directRetention"]==true);
                let mut report=json!({"protocol":"asterion.native/1","profile":self.source.reader.manifest().manifest.profile.map(|p|p.to_string()),
                    "namespace":self.source.namespace(),"revision":self.source.revision(),"authority":format!("{:?}",self.source.reader.authority()),
                    "compute":self.compute,"edit":self.edit,"tasks":self.task_runtime.is_some()&&!retention,"research":self.research_view_capability(),"trainedOrValidated":false});
                if retention{report["ordinaryOutputRetention"]=json!(true);}
                if let Some(sha)=self.source.reader.preserved_sha256(){report["preservedBaselineSha256"]=json!(sha.to_string());}
                Ok(report)
            },
            "nativeResearchSurface"=>{
                if q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){return Err("E_STALE: research view receiver".into());}
                let surface=self.research_view_capability();
                if surface["available"]!=true{return Err("E_PERMISSION: actual enrolled E09 research and opening-host grant required".into());}
                b.output(&surface)?;Ok(surface)
            },
            "inspect"|"packages"=>Ok(json!({"revision":self.source.revision(),"namespace":self.source.namespace(),
                "profile":self.source.reader.manifest().manifest.profile.map(|p|p.to_string()),
                "discovery":projection(&self.source.reader.manifest().manifest.discovery)?,"viewState":self.view_state})),
            "nativeNexusReceipt"=>self.nexus_receipt(&q,&mut b),
            "nativeCanonicalObserved"=>self.external_canonical_observed(&q,&mut b),
            "nativeCanonicalSync"=>self.synchronize_external_canonical(&q,&mut b),
            "nativeCanonicalMigrate"=>self.migrate_legacy_canonical(&q,&mut b),
            "nativeIndependentK01Intake"=>self.independent_k01_intake(&q,&mut b),
            "nativeK07LivingIndex"=>self.evolve_k07(&q,&mut b),
            "nativeKnowledgeDirectEvolution"=>self.evolve_knowledge_direct(&q,&mut b,cancel.clone()),
            "nativeRendererCache"=>{
                if self.source.reader.authority()!=AuthorityState::Authorized||q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){
                    return Err("E_PERMISSION: exact signed renderer cache receiver required".into());
                }
                let operation=operative::field(&q,"operation")?;
                if !matches!(operation,"state"|"evict"){return Err("E_TYPE: renderer workspace operation".into());}
                b.charge(32,0)?;let mut cache=self.scene_cache.borrow_mut();
                let before=cache.preparation_state();let after=if operation=="state"{before.clone()}else{json!({"compiledScene":false,"rasterFrame":false})};
                let workspace_before=cache.preparation_evidence(&mut b)?;
                let workspace_after=if operation=="state"{workspace_before.clone()}
                    else{crate::scene_asset::NativeAssetCache::empty_preparation_evidence()};
                let mut out=json!({"operation":operation,"backend":"native-cpu-scene","namespace":self.source.namespace(),
                    "revision":self.source.revision(),"before":before,"after":after,
                    "workspaceBefore":workspace_before,"workspaceAfter":workspace_after,"canonicalWrite":false});
                // Admit the exact receipt before unlinking the in-memory cache
                // entries. Independently re-read the actually empty workspace.
                b.output(&out)?;b.check()?;
                if operation=="evict"{
                    cache.clear();
                    if out["workspaceAfter"]!=cache.preparation_evidence(&mut b)?{
                        return Err("E_INTEGRITY: native renderer cache eviction did not leave an empty workspace".into());
                    }
                }
                out["budget"]=b.receipt();Ok(out)
            },
            "searchEmbeddingCache"=>{
                let cache=self.projection_cache.as_deref().ok_or("E_PERMISSION: no host-granted disposable search embedding cache")?;
                let remove=match q["operation"].as_str(){Some("state")=>false,Some("evict")=>true,_=>return Err("E_TYPE: disposable embedding cache operation".into())};
                cache.embedding_state(remove,&mut b)
            },
            "projectionCache"=>{
                let cache=self.projection_cache.as_deref().ok_or("E_PERMISSION: no host-granted disposable projection cache")?;
                let remove=match q["operation"].as_str(){Some("state")=>false,Some("evict")=>true,_=>return Err("E_TYPE: disposable cache operation".into())};
                cache.state(remove,&mut b)
            }
            "nativeQuery"|"query"=>{
                let foreign=self.foreign_request(&q);
                if !foreign&&q["operation"]=="getGroupedPregraphReview"{
                    if self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||q["kind"]!="objects"||
                        q.get("revision").is_some_and(|pin|pin!=self.source.revision()){
                        return Err("E_PERMISSION: immutable authorized grouped review file pin required".into());
                    }
                    let id=operative::field(&q,"id")?;let lease=self.lease();
                    lease.check(self.source.namespace(),self.source.revision(),"query",self.now)?;lease.select(id,"")?;
                    let record=self.source.record("objects",id,&mut b)?.ok_or("E_REFERENT: exact signed grouped review case")?;
                    if record["type"]!="recognition:grouped-pregraph-case"||
                        record["payload"]["schema"]!="asterion.independently-reviewed-pregraph-case/1"{
                        return Err("E_EVIDENCE: exact signed grouped pregraph review case required".into());
                    }
                    let(native,encoded)=crate::native_program::canonical_extent(&record,b.limits.memory_bytes/4,0)?;
                    if encoded.checked_mul(4).and_then(|bytes|bytes.checked_add(native)).is_none_or(|bytes|bytes>b.limits.memory_bytes){
                        return Err("E_RESOURCE_EXHAUSTED: grouped review case digest workspace".into());
                    }
                    b.charge(encoded.checked_mul(4).ok_or("E_LIMIT: grouped review digest work")?,0)?;
                    let digest=operative::digest("independently-reviewed-pregraph-case",&record)?;
                    let out=json!({"records":[record],"complete":true,"signedRecordDigest":digest,"revision":self.source.revision()});
                    b.output(&out)?;Ok(out)
                }else if !foreign&&q["operation"]=="resourceInfo"{
                    if q.get("revision").is_some_and(|pin|pin!=self.source.revision()){return Err("E_STALE: native resource pin".into());}
                    let info=self.resource_info_bounded(operative::field(&q,"id")?,&mut b)?;
                    Ok(json!({"info":info,"namespace":self.source.namespace(),"revision":self.source.revision(),"budget":b.receipt()}))
                }else if foreign||matches!(q["operation"].as_str(),Some("characterGraphMatch"|"characterAffineEvidence"|"callbackOffers"|"canonicalSeries"|"canonicalCatalog"|"experience"|"manifestMetadata"|"characterIdentityFacts"|"characterAssetPair"|"acquisitionCorpus"|"candidatePostings"|"conditionImage"|"conditionAudio"|"conditionVideo"|"measureImageRegions"|"conditionVideoFrame"|"measureVideoFrameRegions")){
                    self.query_metered(&q,&mut b,cancel.clone())
                }else if self.output_only{
                    let retained=RetainedOutputRecords{namespace:self.source.namespace(),revision:self.source.revision(),records:&self.generated};
                    operative::query(&retained,&q,&self.lease(),self.now,&mut b)
                }else{
                    let transient=TaskObjects{records:self.generated.clone(),buffers:self.artifacts.clone()};
                    operative::query(&RuntimeSnapshot{source:&self.source,transient:Some(&transient)},&q,&self.lease(),self.now,&mut b)
                }
            }
            "nativeResourceRead"=>{
                if !self.foreign_request(&q){
                    if q.get("revision").is_some_and(|pin|pin!=self.source.revision()){return Err("E_STALE: native resource pin".into());}
                    let id=operative::field(&q,"id")?;let start=q["start"].as_u64().ok_or("E_TYPE: range start")?;let end=q["end"].as_u64().ok_or("E_TYPE: range end")?;
                    if start>end||end-start>1<<20{return Err("E_RANGE: native resource request extent".into());}
                    if (end-start).checked_mul(96).is_none_or(|extent|extent>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: resource JSON projection".into());}
                    let info=self.resource_info_bounded(id,&mut b)?;
                    if q["retention"]=="export"{self.retained_output_right(id,&info,"export")?;}
                    let bytes=self.resource_bounded(id,start,end,&mut b)?;
                    return Ok(json!({"bytes":bytes,"namespace":self.source.namespace(),"revision":self.source.revision(),"resource":id,"start":start,"end":end,"sha256":info["sha256"],"mime":info["mime"],"budget":b.receipt()}));
                }
                let copied=crate::native_program::value_bytes(&q,b.limits.memory_bytes,0)?.checked_add(4096).ok_or("E_LIMIT: resource request copy")?;
                let _copy=self.reserve_external(copied)?;b.charge(copied.div_ceil(32)+1,0)?;
                let mut request=q.clone();request["operation"]=json!("readResource");
                self.query_metered(&request,&mut b,cancel.clone())
            }
            "nativeImport"=>self.import_resource(&q,&mut b,&cancel),
            "nativeReleaseInput"=>self.release_input(&q,&mut b),
            "nativeRegisterConstructed"=>self.register_constructed(&q,&mut b,cancel.clone()),
            "nativeVerify"=>{
                let mut results=Vec::new();for item in q["predicates"].as_array().ok_or("E_TYPE: exact predicates")?{
                    let truth=operative::contracts::predicate(&item["predicate"],&q["state"],&mut b)?;
                    results.push(json!({"id":item["id"],"verdict":match truth{operative::contracts::Truth::True=>"true",operative::contracts::Truth::False=>"false",operative::contracts::Truth::Unknown=>"unknown"}}));
                }Ok(json!({"results":results,"revision":self.source.revision(),"budget":b.receipt()}))
            }
            "characterGraphMatch"=>self.graph_match(&q,&mut b,cancel.clone()),
            "clipIssue"=>self.issue_clip(&q),
            "clipAttach"=>{
                let owner=operative::field(&q,"namespace")?.to_owned();let revision=operative::field(&q,"revision")?.to_owned();
                let opened=self.open_lazy_dependency(&owner,&revision,&q["manifestChunk"],&mut b)?;
                let result=self.attach_clip(&q,cancel);
                if opened&&result.is_err(){self.release_idle_lazy_dependency(&owner,&revision)?;}
                result
            },
            "clipRevoke"=>self.revoke_clip(&q),
            "clipDetach"=>{
                let namespace=operative::field(&q,"namespace")?;let revision=operative::field(&q,"revision")?;
                let (recipient,recipient_revision)=self.clip_recipient(&q)?;
                self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.remove(&(recipient.clone(),recipient_revision.clone(),namespace.into(),revision.into()));
                self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.invalidate_handles()?;
                self.release_idle_lazy_dependency(namespace,revision)?;
                Ok(json!({"detached":true,"namespace":namespace,"revision":revision,"recipient":{"namespace":recipient,"revision":recipient_revision},"receiverUnchanged":true}))
            }
            "resourceInfo"=>self.resource_info_bounded(operative::field(&q,"id")?,&mut b),
            "viewState"=>Ok(self.view_state.clone()),
            "derivativeView"=>{
                for key in ["section","selected","version","yaw","pitch","zoom","mode","isolation","tick"] {
                    if let Some(value)=q.get(key){self.view_state[key]=value.clone();}
                }Ok(self.view_state.clone())
            }
            "derivativeSelect"=>{
                let foreign=self.foreign_request(&q);
                let snapshot=self.snapshot_derivative_bounded(&q,&mut b,cancel.clone())?;
                let memory=crate::native_program::value_bytes(&snapshot,b.limits.memory_bytes,0)?;
                let _snapshot=self.reserve_external(memory)?;
                b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(memory).filter(|bytes|*bytes>=65536).ok_or("E_RESOURCE_EXHAUSTED: selected snapshot and derivative projection")?;
                let selected=crate::derivatives::select_bounded(&snapshot,&q,&mut b)?;
                b.output(&selected)?;
                if !foreign{
                    let selection=crate::native_program::value_bytes(&selected["selection"],b.limits.memory_bytes,0)?;
                    let retained=crate::native_program::value_bytes(&selected,b.limits.memory_bytes,0)?;
                    if selection.checked_add(retained).is_none_or(|bytes|bytes>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: selected view-state retention".into());}
                    self.view_state["selected"]=selected["selection"].clone();
                }Ok(selected)
            }
            "derivativeDescribe"|"derivativeValidate"=>{
                let snapshot=self.snapshot_derivative_bounded(&q,&mut b,cancel.clone())?;
                let memory=crate::native_program::value_bytes(&snapshot,b.limits.memory_bytes,0)?;
                let _snapshot=self.reserve_external(memory)?;
                b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(memory).filter(|bytes|*bytes>=65536).ok_or("E_RESOURCE_EXHAUSTED: native snapshot and derivative projection")?;
                let mut result=if method=="derivativeDescribe"{crate::derivatives::describe_bounded(&snapshot,&q,&mut b)?}
                    else{crate::derivatives::validate_bounded(&snapshot,&q,&mut b)?};
                let mut retained=crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?;
                for key in ["readLease","contextualOffers"]{if let Some(value)=snapshot.get(key){
                    let extra=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?.checked_add(512).ok_or("E_LIMIT: derivative authority/offer projection")?;
                    retained=retained.checked_add(extra).filter(|bytes|*bytes<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: complete derivative descriptor")?;
                    b.charge(extra.div_ceil(32)+1,0)?;result[key]=value.clone();
                }}
                if method=="derivativeDescribe"&&q["section"]=="evolution"&&!self.foreign_request(&q)&&
                    q["hostView"]!=true&&q["outputView"]!=true&&q["headerOnly"]!=true{
                    let cap=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: Evolution description")?;
                    let _held=self.reserve_external(retained)?;
                    if let Some(view)=b.with_memory_cap(cap,|b|self.matched_evolution_study(b))?{
                        result["matchedEvolution"]=view;
                    }
                }
                b.output(&result)?;
                Ok(result)
            }
            "derivativeProfiles"=>crate::derivatives::request(&Value::Null,&q),
            "motionStudyPreview"=>{
                let signed=self.source.reader.manifest();
                if self.output_only||!self.compute||self.foreign_request(&q)||
                    self.source.reader.authority()!=AuthorityState::Authorized||
                    signed.manifest.profile!=Some(Profile::Knowledge(6))||!signed.manifest.dependencies.is_empty()||
                    q["namespace"]!=self.source.namespace()||q["expected"]!=self.source.revision()||
                    q["manifestChunk"]!=signed.chunk_digest()?.to_string(){
                    return Err("E_PERMISSION: select the exact self-contained signed Motion study".into())
                }
                let root=signed.manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K06 profile")?;
                let mut profile=self.source.record("objects",&root.object.to_string(),&mut b)?
                    .ok_or("E_INCOMPLETE: K06 profile record")?;
                let key=operative::field(&q,"driver")?;
                if let Some(driver)=self.read_motion_driver(&profile["payload"]["data"],key,&mut b)?{
                    profile["payload"]["data"]["motion"]["drivers"]=json!({(key):driver.clone()});
                    profile["payload"]["data"]["visualStudy"]["evaluation"]["motion"]["drivers"]=json!({(key):driver});
                }else if let Some(report)=self.read_motion_temporal_report(&profile["payload"]["data"]["visualStudy"]["evaluation"],&mut b)?{
                    profile["payload"]["data"]["visualStudy"]["evaluation"]=report;
                }
                let bytes=crate::native_program::value_bytes(&profile,b.limits.memory_bytes,0)?;
                let _held=self.reserve_external(bytes)?;
                let cap=b.limits.memory_bytes.checked_sub(bytes).filter(|v|*v>=1<<20)
                    .ok_or("E_RESOURCE_EXHAUSTED: Motion study and read-only target")?;
                let mut result=b.with_memory_cap(cap,|b|crate::knowledge_native::motion_preview(&profile["payload"]["data"],&q,b))?;
                result["namespace"]=json!(self.source.namespace());
                result["revision"]=json!(self.source.revision());
                b.output(&result)?;
                Ok(result)
            }
            "characterFit"=>{
                // This fit consumes only supplied calibrated observations.
                // It does not need the package's graph, priors or attachments.
                if self.foreign_request(&q)||self.source.reader.manifest().manifest.profile.is_none()||
                    !self.source.reader.manifest().manifest.exports.contains_key("asterion.profile"){
                    return Err("E_PERMISSION: open the exact derivative for Character correspondence".into());
                }
                let pin=json!({"namespace":self.source.namespace(),"revision":self.source.revision()});
                let result=crate::knowledge_native::character_fit_bounded(&pin,&q,&mut b)?;
                b.output(&result)?;Ok(result)
            }
            "methodologySelect"|"themeCreationPlan"=>{
                // A selection cannot borrow a different file's taxonomy or
                // expose its fragments through a retained output-only view.
                if self.output_only||self.foreign_request(&q)||
                    self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2)){
                    return Err("E_PERMISSION: open the exact Methodology for selection".into())
                }
                if q.get("expected").is_some_and(|v|v!=self.source.revision()){
                    return Err("E_REVISION_CONFLICT: Methodology selection changed".into())
                }
                let exports=&self.source.reader.manifest().manifest.exports;
                if method=="themeCreationPlan"&&(!self.compute||self.source.reader.authority()!=AuthorityState::Authorized){
                    return Err("E_AUTHORITY: exact authorized Theme Creation Methodology".into());
                }
                if method=="methodologySelect"&&q["selections"].as_array().is_some_and(|rows|rows.iter().any(|v|v.get("kind").is_some())){
                    // Use the signed draw for a Laboratory-format selection,
                    // including its own branch resolution and seed policy.
                    // No grants, predecessor handles or unrequested controls
                    // are synthesized when the operation needs more inputs.
                    if !exports.contains_key("methodology.select")||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized||
                        q.get("controls").is_some()||q.get("phase").is_some()||
                        q["selections"].as_array().is_none_or(|v|v.iter().any(|r|!r["kind"].is_string())){
                        return Err("E_SCOPE: use the complete signed Laboratory form".into())
                    }
                    let mut task=json!({"operation":"methodology.select","inputs":{}});
                    for name in ["selections","count","seed"]{task["inputs"][name]=q[name].take();}
                    let mut invocation=self.invoke_metered(&task,&mut b,cancel.clone())?;
                    let mut result=invocation["result"].take();
                    if result["producedArtwork"]!=false||result["taxonomyUnchanged"]!=true||!result["candidates"].is_array(){
                        return Err("E_INTEGRITY: signed selection must be nonproducing".into())
                    }
                    result["pin"]=json!({"namespace":self.source.namespace(),"revision":self.source.revision()});
                    b.output(&result)?;
                    Ok(result)
                }else{
                    // Historical inspection requests use the selector only,
                    // not a snapshot of every object, result, clip and task.
                    let export=exports.get("asterion.profile").ok_or("E_INCOMPLETE: Methodology profile")?;
                    let mut root=self.source.record("objects",&export.object.to_string(),&mut b)?
                        .ok_or("E_INCOMPLETE: Methodology profile record")?;
                    let bytes=crate::native_program::value_bytes(&root,b.limits.memory_bytes,0)?;
                    let _held=self.reserve_external(bytes)?;
                    let cap=b.limits.memory_bytes.checked_sub(bytes).filter(|n|*n>=65536)
                        .ok_or("E_RESOURCE_EXHAUSTED: Methodology selector profile")?;
                    let mut snapshot=json!({"namespace":self.source.namespace(),"revision":self.source.revision()});
                    let name=if root.get("payload").is_some(){"payload"}else{"value"};
                    snapshot["data"]=root.get_mut(name).and_then(|v|v.get_mut("data"))
                        .ok_or("E_INCOMPLETE: Methodology data")?.take();
                    let result=b.with_memory_cap(cap,|b|if method=="themeCreationPlan"{
                        crate::knowledge_native::theme_creation::plan(&snapshot,&q,b)
                    }else{crate::knowledge_native::methodology_select_bounded(&snapshot,&q,b)})?;
                    b.output(&result)?;
                    Ok(result)
                }
            }
            "themeConstructRealized"=>{
                // Resolve an actual signed K03 scene exactly once, then
                // derive its optional source-bound atom scene effects from
                // that same native result. Preserve the signed invocation
                // body/receipt; the independent projection is separate.
                if self.output_only||self.foreign_request(&q)||!self.compute||
                    self.source.reader.authority()!=AuthorityState::Authorized||
                    self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(3))||
                    q["operation"]!="theme.construct"||q["expected"]!=self.source.revision(){
                    return Err("E_AUTHORITY: exact signed K03 scene realization".into());
                }
                let version=q["inputs"]["version"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: selected Theme version")?;
                let export=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K03 profile")?;
                let mut record=self.source.record("objects",&export.object.to_string(),&mut b)?.ok_or("E_INCOMPLETE: K03 source record")?;
                let versions=&mut record["payload"]["data"]["theme"]["versions"];
                let composition=if let Some(rows)=versions.as_object_mut(){
                    rows.get_mut(version).ok_or("E_REFERENT: selected K03 version")?["composition"].take()
                }else{versions.as_array_mut().and_then(|rows|rows.iter_mut().find(|row|row["id"]==version))
                    .ok_or("E_REFERENT: selected K03 version")?["composition"].take()};
                drop(record);
                if composition["sceneRealization"].is_null()&&composition["learnedSceneRealization"].is_null(){return Err("E_SCOPE: selected Theme has no scene-effect realization".into());}
                crate::knowledge_native::theme_creation::validate(&composition,&mut b)?;
                let composition_digest=operative::digest_metered("signed-Theme-scene-effect-composition/1",&composition,&mut|n|b.charge(n,0))?;
                let memory=crate::native_program::value_bytes(&composition,b.limits.memory_bytes,0)?;
                let _composition=self.reserve_external(memory)?;
                let mut response=self.invoke_metered(&q,&mut b,cancel.clone())?;
                if response["result"]["version"]!=version||response["result"]["receiverModified"]!=false||
                    response["result"]["source"]["composition"].is_object()&&(response["result"]["source"]["composition"]["sceneRealization"]!=composition["sceneRealization"]||response["result"]["source"]["composition"]["learnedSceneRealization"]!=composition["learnedSceneRealization"]){
                    return Err("E_INTEGRITY: exact native Theme construction result".into());}
                let rows=response["result"]["solutions"].as_array().ok_or("E_TYPE: native Theme solutions")?;
                let response_bytes=crate::native_program::value_bytes(&response,b.limits.memory_bytes,0)?;
                let mut remaining=b.limits.memory_bytes.checked_sub(response_bytes).and_then(|v|v.checked_sub(memory))
                    .ok_or("E_RESOURCE_EXHAUSTED: Theme result and independent realization")?;
                let mut witnesses=Vec::new();
                for (index,row) in rows.iter().enumerate(){
                    if row["verification"]["hardValid"]!=true||row["support"]["valid"]!=true||row["authority"]["accepted"]!=true{continue;}
                    let result=b.with_memory_cap(remaining,|b|crate::knowledge_native::theme_creation::project_scene(&composition,&row["native"],b));
                    let witness=match result{
                        Ok(Some(v))=>v,Ok(None)=>return Err("E_INTEGRITY: selected Theme realization missing".into()),
                        Err(e) if ["E_UNOBSERVED:","E_SHAPE:","E_RANGE:","E_TYPE:","E_CONFLICT:"].iter().any(|prefix|e.to_string().starts_with(*prefix))=>
                            json!({"state":"unresolved-native-scene-binding","reason":e.to_string(),"qualityAccepted":false,"canonicalWrite":false}),
                        Err(e)=>return Err(e)
                    };
                    let witness=json!({"solutionIndex":index,"sourceRevision":self.source.revision(),"version":version,
                        "sourceCompositionDigest":composition_digest,"witness":witness});
                    let extent=crate::native_program::value_bytes(&witness,remaining,0)?;
                    remaining=remaining.checked_sub(extent).ok_or("E_RESOURCE_EXHAUSTED: retained Theme scene realizations")?;
                    witnesses.push(witness);
                }
                let witnesses=json!(witnesses);b.output(&witnesses)?;
                response["interpretationRealizations"]=witnesses;response["budget"]=b.receipt();
                Ok(response)
            }
            "themeCompositionValidate"=>{
                if self.output_only||self.foreign_request(&q)||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized{
                    return Err("E_AUTHORITY: exact Theme construction validation".into())
                }
                crate::knowledge_native::theme_creation::validate_frozen(&q["composition"],&q["selection"],&q["scores"],&mut b)?;
                let mut result=json!({"validated":true,"frozenAtomsPreserved":true,"scoresPreserved":true,"artisticQualityVerified":false});
                if let Some(interpretation)=q.get("interpretation"){
                    result["interpretationWitness"]=crate::knowledge_native::theme_creation::interpretation_witness(&q["composition"],interpretation,&mut b)?;
                }
                b.output(&result)?;Ok(result)
            }
            // Actual K02 constructions go through the same file-owned gate
            // as direct and resumed Laboratory production. Preserve the legacy
            // projection only for descriptor-only non-Broad diagnostics.
            "methodologyPopulation" if !self.foreign_request(&q)
                &&matches!(self.source.reader.manifest().manifest.profile,Some(Profile::Knowledge(2)))
                &&self.source.reader.manifest().manifest.exports.contains_key("methodology.population")
                &&q["candidates"].as_array().is_some_and(|rows|rows.iter().all(|row|row.get("native").is_some()))=>{
                let mut request=json!({"operation":"methodology.population","inputs":{}});
                request["inputs"]["candidates"]=q["candidates"].take();
                request["inputs"]["requested"]=q["requested"].take();
                // This diagnostic starts an independent comparison. Only a
                // trusted Laboratory variation can extend a retained family.
                let export=&self.source.reader.manifest().manifest.exports["methodology.population"];
                let record=self.source.record("mechanisms",&export.object.to_string(),&mut b)?
                    .ok_or("E_INTEGRITY: population mechanism")?;
                if record["payload"]["contract"]["inputs"].get("comparisonHistory").is_some(){
                    request["inputs"]["comparisonHistory"]=json!([]);
                }
                let mut invocation=self.invoke_metered(&request,&mut b,cancel.clone())?;
                let mut result=invocation["result"].take();
                if !result.is_object()||!result["dimensions"].is_array(){return Err("E_EVIDENCE: owned population measurement".into());}
                let coverage=result.as_object_mut().and_then(|object|object.remove("dimensions"))
                    .ok_or("E_EVIDENCE: owned population dimensions")?;
                result["coverage"]=coverage;
                result["pin"]=json!({"namespace":self.source.namespace(),"revision":self.source.revision()});
                b.output(&result)?;
                Ok(result)
            },
            "nativeInvoke"=>self.invoke_metered(&q,&mut b,cancel.clone()),
            "nativeSaveE03Scene"=>self.save_local_e03_scene(&q,&mut b,cancel.clone()),
            "derivativeInvoke"=>self.derivative_invoke(&q,&mut b,cancel.clone()),
            "conversationResolve"|"contextCommand"=>self.resolve(&q,&mut b,cancel.clone()),
            "conversationCommit"=>self.commit_conversation(&q,&mut b,cancel.clone()),
            "nativeStagePatch"=>{
                if !self.edit{return Err("E_PERMISSION: host candidate write grant".into());}
                let patch:operative::conversation::Patch=serde_json::from_value(q["patch"].clone())?;
                let snapshot=self.patch_snapshot(&patch,&mut b)?;
                let staged=operative::conversation::stage_patch(&snapshot,&patch,&NativeEditAuthority{session:self,cancel:cancel.clone(),artist_recording_measurement:false},&mut b)?;
                let id=operative::field(&staged,"patchId")?.to_owned();self.staged.insert(id,staged.clone());
                let mut result=staged;result["budget"]=b.receipt();Ok(result)
            }
            "nativeCommitPatch"=>{
                if !self.edit||q["publicationGrant"]!=true{return Err("E_PERMISSION: host canonical publication grant".into());}
                let id=operative::field(&q,"patchId")?;
                let recorded=self.staged.get(id).ok_or("E_CONTEXT: staged native patch unavailable")?;
                let patch:operative::conversation::Patch=serde_json::from_value(recorded["patch"].clone())?;
                let snapshot=self.patch_snapshot(&patch,&mut b)?;
                let staged=operative::conversation::stage_patch(&snapshot,&patch,&NativeEditAuthority{session:self,cancel:cancel.clone(),artist_recording_measurement:false},&mut b)?;
                let mut result=self.publish(&staged["snapshot"],&patch.expected_revision,&mut b)?;
                result["patchId"]=json!(id);result["budget"]=b.receipt();Ok(result)
            }
            "conversationPrompt"=>Ok(json!({"commandPrompt":{"native":true,"revision":self.source.revision(),
                "hint":"Ask about the selected native knowledge or describe the precise change.","selection":self.view_state["selected"],"version":self.view_state["version"]}})),
            "viewOperation"=>{
                let operation=crate::neutral_view::request_bounded(self,&q,&mut b)?;
                if operation["operationRequest"]["method"]=="derivativeTask"{return self.action_task(&operation["operationRequest"],&mut b,cancel.clone());}
                if operation["operationRequest"]["method"]=="derivativeAction"{return self.action_form(&operation["operationRequest"],&mut b,cancel.clone());}
                let result=self.invoke_metered(&operation["operationRequest"],&mut b,cancel.clone())?;self.accept_production_metered(&result,&mut b,&cancel)
            }
            "resultConsumption"=>self.result_consumption(&q,&mut b,&cancel),
            "resultPick"|"resultPresentation"|"sceneDescribe"|"scenePick"|"imagePick"|"viewSection"|"viewSelect"|"viewOrbit"|"viewMode"|"viewIsolate"|
            "viewImage"|"viewPalette"|"viewScroll"|"viewGraph"|"viewVersion"|"viewMenu"|"mediaInfo"|"mediaWaveform"|"mediaSelect"|"mediaSeek"|"audio"|"toggle"|"tick"|"textScale"|"viewStudy"|"mediaCompare"|"viewScore"|"mediaStem"|"viewEditorial"|"viewRecognitionEvidence"=>
                crate::neutral_view::request_bounded(self,&q,&mut b),
            "history"=>self.history(&q,&mut b),
            "compare"=>self.compare(&q,&mut b),
            "nativeExport"=>self.export(&q,cancel.clone(),&mut b),
            "verifyClosure"=>self.observe_neutral(&q,&mut b,&cancel),
            "nativeMaterializePortable"=>{
                let expected=operative::field(&q,"revision")?;
                if q["materializationGrant"]!=true||self.output_only||self.foreign_request(&q)
                    || expected!=self.source.revision(){
                    return Err("E_PERMISSION: separately granted exact portable materialization source".into());
                }
                let target=Path::new(operative::field(&q,"path")?);
                let root=Path::new(operative::field(&q,"materializationRoot")?);
                let parent=target.parent().ok_or("E_PATH: portable target parent")?;
                if !target.is_absolute()||!root.is_absolute()||root.canonicalize()?!=root
                    ||parent.canonicalize()?!=parent||target==self.path.as_path()||!target.starts_with(root){
                    return Err("E_PATH: portable output is not its independently granted separate disposable path".into());
                }
                let maximum=q["maximumPortableBytes"].as_u64().filter(|n|*n>0)
                    .ok_or("E_LIMIT: exact authorized portable file extent")?;
                let source_manifest=self.source.reader.manifest().chunk_digest()?;
                let manifest=source_manifest.to_string();
                let mut result=json!({"state":"native_portable_materialization","namespace":self.source.namespace(),
                    "revision":expected,"manifestChunk":manifest,"bytes":maximum,"sourceUnchanged":true,
                    "includedReplay":true,"includedOptional":false});
                // Reserve the small receipt before any output is promoted.
                b.output(&result)?;
                let committed=crate::native_storage::materialize(&self.source.reader,target,&self.trust,&mut b,maximum)?;
                if committed.manifest_digest!=source_manifest{ return Err("E_INTEGRITY: portable output changed the exact signed manifest".into()); }
                result["bytes"]=json!(committed.committed_end);
                result["budget"]=b.receipt();
                Ok(result)
            },
            _=>{
                if !crate::knowledge_native::accepts_request(&method){return Err("E_OPERATION: native Knowledge request".into());}
                if self.foreign_request(&q){return Err("E_STALE: open the exact native Knowledge revision for this analytic operation".into());}
                // Analytic calls never consult contextual offers. Avoid
                // allocating or consuming an attached foreign capability in
                // order to inspect an unrelated local retained calculation.
                if method=="motionEvaluate"&&self.source.reader.manifest().manifest.profile==Some(Profile::Knowledge(6)){
                    let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K06 profile")?;
                    let profile=self.source.record("objects",&root.object.to_string(),&mut b)?.ok_or("E_INCOMPLETE: K06 profile record")?;
                    let data=&profile["payload"]["data"];
                    if data["visualStudy"]["evaluation"]["motionReport"]["driverRanges"].is_object(){
                        let header=data["motion"]["drivers"].as_object().ok_or("E_INTEGRITY: signed Motion driver roster")?;
                        let mut keys=header.keys().collect::<Vec<_>>();keys.sort_unstable();
                        let extent=crate::native_program::value_bytes(&profile,b.limits.memory_bytes,0)?;
                        let _held=self.reserve_external(extent)?;
                        let cap=b.limits.memory_bytes.checked_sub(extent).ok_or("E_RESOURCE_EXHAUSTED: compact Motion roster")?;
                        let output=b.with_memory_cap(cap,|b|{
                            let time=q["time"].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite number")?;
                            let mut input=q.clone();let mut results=vec![];let mut retained=0u64;
                            for key in keys{
                                b.check()?;
                                let remaining=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: Motion evaluation results")?;
                                let driver=b.with_memory_cap(remaining,|b|self.read_motion_driver(data,key,b))?.ok_or("E_INTEGRITY: scoped Motion driver")?;
                                let bytes=crate::native_program::value_bytes(&driver,b.limits.memory_bytes,0)?;
                                let _held=self.reserve_external(bytes)?;
                                let view=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"data":{"motion":{"drivers":{(key):driver}}}});
                                let mut row=crate::knowledge_native::motion_evaluate(&view,&input)?;
                                let rows=row["drivers"].as_array_mut().ok_or("E_INTEGRITY: selected driver result")?;
                                if rows.len()!=1{return Err("E_INTEGRITY: selected driver result count".into())}
                                let item=rows.remove(0);let extent=crate::native_program::value_bytes(&item,remaining,0)?;
                                retained=retained.checked_add(extent).filter(|v|*v<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: complete Motion evaluation results")?;
                                results.push(item);
                                input["native"]=row["native"].take();
                            }
                            Ok(json!({"pin":{"namespace":self.source.namespace(),"revision":self.source.revision()},"time":time,
                                "drivers":results,"native":input["native"],"scope":"task-state","hiddenCompletion":"not-inferred-by-driver-evaluation"}))
                        })?;
                        b.output(&output)?;return Ok(output)
                    }
                }
                let cap=b.limits.memory_bytes;
                let mut view=self.snapshot_source_bounded(&self.source,None,&mut b)?;
                if method=="methodologyRewrite"&&crate::knowledge_native::has_written_policy(&view)&&
                    (self.output_only||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized||
                     self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(2))){
                    return Err("E_PERMISSION: written rules require the exact authorized Methodology".into());
                }
                let extent=crate::native_program::value_bytes(&view,cap,0)?;
                let _projection=self.reserve_external(extent)?;
                let available=cap.checked_sub(extent).ok_or("E_RESOURCE_EXHAUSTED: analytic Knowledge projection")?;
                let ids=b.with_memory_cap(available,|b|crate::knowledge_native::retained_analytic_ids(&view,&q,b))?;
                let mut used=0u64;
                for id in &ids{
                    b.check()?;
                    if let Some(record)=self.generated.get(id){
                        let extent=crate::native_program::value_bytes(record,available,0)?
                            .checked_add(id.len()as u64+512).ok_or("E_LIMIT: retained analytic input")?;
                        used=used.checked_add(extent).filter(|v|*v<=available).ok_or("E_RESOURCE_EXHAUSTED: selected native analytic inputs")?;
                        b.charge(extent.div_ceil(32)+1,0)?;
                    }
                }
                let _retained=if used==0{None}else{Some(self.reserve_external(used)?)};
                for id in ids{
                    b.check()?;
                    if let Some(record)=self.generated.get(&id){view["objects"][&id]=record.clone();}
                }
                let available=available.checked_sub(used).filter(|v|*v>0).ok_or("E_RESOURCE_EXHAUSTED: remaining analytic work memory")?;
                let result=b.with_memory_cap(available,|b|{
                    b.check()?;
                    let result=match method.as_str(){
                        "characterDeform"=>crate::knowledge_native::character_deform_bounded(&view,&q,b)?,
                        "methodologyRewrite"=>crate::knowledge_native::methodology_rewrite_bounded(&view,&q,b)?,
                        _=>crate::knowledge_native::request(&view,&q)?,
                    };
                    b.output(&result)?;Ok(result)
                })?;
                Ok(result)
            },
        }
    }
    fn graph_match(&self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let extent=crate::native_program::value_bytes(q,budget.limits.memory_bytes,0)?.checked_add(4096).ok_or("E_LIMIT: graph host envelope")?;
        let _copy=self.reserve_external(extent)?;budget.charge(extent.div_ceil(32)+1,0)?;
        let mut selected=q.clone();selected["operation"]=json!("characterGraphMatch");
        self.query_metered(&selected,budget,cancel)
    }
    fn router(&self,cancel:Arc<AtomicBool>)->NativeRouter{
        let mut sources=self.pinned_sources.clone();sources.insert((self.source.namespace().into(),self.source.revision().into()),self.source.reader.clone());
        let mut transients=BTreeMap::new();transients.insert((self.source.namespace().into(),self.source.revision().into()),TaskObjects{records:self.generated.clone(),buffers:self.artifacts.clone()});
        for(pin,view)in &self.output_views{transients.insert(pin.clone(),TaskObjects{records:view.generated.clone(),buffers:view.artifacts.clone()});}
        NativeRouter{video_spool:self.video_spool.clone(),media_scratch:self.path.parent().unwrap_or(Path::new(".")).to_path_buf(),media_scratch_limit:self.task_runtime.as_ref().and_then(|v|v["acquisition"]["maximumJournalBytes"].as_u64()).or(self.media_scratch_bytes).unwrap_or(self.host_limits.output_bytes),sources,root:self.source.namespace().into(),root_revision:self.source.revision().into(),path:Vec::new(),now:self.now,
            caller:self.caller.clone(),trust:self.trust.clone(),leases:self.leases.clone(),acceleration_qualifications:self.acceleration_qualifications.clone(),inference_scratch:self.inference_scratch.clone(),projection_cache:self.projection_cache.clone(),
            clips:self.clips.clone(),mechanism:None,cancel,continuations:self.continuations.clone(),live_clock:self.live_clock,
            active_projection_source:None,
            projection_cache_enabled:false,projection_execution:None,
            consumption:Arc::new(Mutex::new(ConsumptionLog::default())),transients,resources:self.host_limits.clone(),reads:Arc::new(operative::ReadMeter::new(self.host_limits.read_bytes)),task_read:None,mechanism_continuations:None,staged_reads:None,acquisition_scope:None,acquisition_storage:None,acquisition_context:None,embedded_library:self.embedded_library.clone()}
    }
    fn issue_clip(&self,q:&Value)->Result<Value>{
        use ed25519_dalek::Signer;
        let key=self.signing.as_ref().filter(|_|self.edit).ok_or("E_AUTHORITY: source owner capability required to issue a clip")?;
        let caller=operative::field(q,"caller")?;NamespaceId::from_str(caller)?;
        let mut lease:operative::leases::Lease=serde_json::from_value(q["lease"].clone())?;
        if lease.namespace!=self.source.namespace()||lease.revision!=self.source.revision()||lease.caller!=caller||lease.parent.is_some(){return Err("E_PERMISSION: owner clip pin or consumer".into());}
        lease.issuer=self.source.namespace().into();
        if lease.not_before<self.now||lease.expires<=lease.not_before||lease.operations.is_empty()||lease.selectors.is_empty(){return Err("E_PERMISSION: clip lifetime/scope".into());}
        let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
        let hex=|bytes:&[u8]|bytes.iter().map(|b|format!("{b:02x}")).collect::<String>();
        Ok(json!({"lease":lease,"proof":{"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(fingerprint.as_bytes()).to_bytes())},
            "manifestChunk":self.source.reader.manifest().chunk_digest()?.to_string(),"receiverUnchanged":true}))
    }
    pub fn render_object(&self,q:&Value,width:u32,height:u32,cancel:&AtomicBool)->Result<crate::scene::Frame>{
        if q["outputView"]==true&&!self.output_only{
            let key=(operative::field(q,"namespace")?.to_owned(),operative::field(q,"revision")?.to_owned());
            let target=self.output_views.get(&key).ok_or("E_UNAVAILABLE: retained output viewport")?;
            let mut selected=q.clone();selected.as_object_mut().ok_or("E_TYPE: retained viewport")?.remove("outputView");
            return target.render_object(&selected,width,height,cancel);
        }
        if let Some(namespace)=q["namespace"].as_str().filter(|n|*n!=self.source.namespace()){
            if let Some(target)=self.candidate_preview.as_ref().filter(|target|target.source.namespace()==namespace&&q["revision"]==target.source.revision()){return target.render_object(q,width,height,cancel);}
            if let Some(target)=self.registered_views.get(namespace).filter(|target|q["revision"]==target.source.revision()){return target.render_object(q,width,height,cancel);}
            return Err("E_PERMISSION: a scoped foreign viewport must be explicitly opened by its host grant".into());
        }
        if q.get("revision").is_some_and(|revision|revision!=self.source.revision()){return Err("E_STALE: native viewport revision".into());}
        crate::neutral_view::render_object(self,q,width,height,cancel)
    }
    fn attach_clip(&mut self,q:&Value,cancel:Arc<AtomicBool>)->Result<Value>{
        let namespace=operative::field(q,"namespace")?.to_owned();let revision=operative::field(q,"revision")?.to_owned();
        let (recipient,recipient_revision)=self.clip_recipient(q)?;
        let source=self.source_at(&namespace,&revision)?;
        if source.revision().to_string()!=revision||q["manifestChunk"]!=source.manifest().chunk_digest()?.to_string(){return Err("E_STALE: selected source manifest".into());}
        let policy_extent=crate::native_program::value_bytes(&q["policy"],self.host_limits.memory_bytes,0)?;
        let available=self.available_memory()?;
        if policy_extent.checked_mul(8).and_then(|bytes|bytes.checked_add(65536)).is_none_or(|bytes|bytes>available){return Err("E_RESOURCE_EXHAUSTED: clip policy and lease admission memory".into());}
        let policy=q["policy"].clone();let key=(recipient.clone(),recipient_revision.clone(),namespace.clone(),revision.clone());
        let operation=policy["leases"].as_array().and_then(|chain|chain.iter().find(|signed|signed["lease"]["id"]==policy["activeLease"]))
            .and_then(|signed|signed["lease"]["operations"].as_array()).and_then(|operations|operations.first()).and_then(Value::as_str)
            .ok_or("E_PERMISSION: active clip has no declared operation")?.to_owned();
        let old=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.insert(key.clone(),policy.clone());
        let admitted=self.router(cancel).foreign_lease_for(&recipient,&recipient_revision,&namespace,&revision,&operation,"");
        let admitted=match admitted{Ok(lease)=>lease,Err(error)=>{
            let mut clips=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?;
            if let Some(old)=old{clips.insert(key,old);}else{clips.remove(&key);}return Err(error);
        }};
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: admitted clip generation")?.generation();
        Ok(json!({"attached":true,"namespace":namespace,"revision":revision,"lease":admitted.id,"lease_epoch":admitted.epoch,"generation":generation,
            "recipient":{"namespace":recipient,"revision":recipient_revision},"receiverUnchanged":true}))
    }
    fn revoke_clip(&mut self,q:&Value)->Result<Value>{
        let statement=&q["statement"];let issuer=operative::field(statement,"issuer")?;
        verify_statement(&self.trust,issuer,"lease-revocation",statement,&q["proof"])?;
        let id=operative::field(statement,"lease")?;
        self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.revoke(id,issuer)?;
        Ok(json!({"revoked":id,"issuer":issuer}))
    }
    fn conversation_scope(&self)->(BTreeMap<String,String>,BTreeMap<String,BTreeSet<String>>,BTreeMap<String,String>){
        let mut revisions=BTreeMap::from([(self.source.namespace().to_owned(),self.source.revision().to_owned())]);
        for(namespace,source)in &self.dependencies{revisions.insert(namespace.clone(),source.revision().to_string());}
        let mut revision_pins:BTreeMap<String,BTreeSet<String>>=revisions.iter().map(|(namespace,revision)|(namespace.clone(),BTreeSet::from([revision.clone()]))).collect();
        for(namespace,revision)in self.pinned_sources.keys(){revision_pins.entry(namespace.clone()).or_default().insert(revision.clone());}
        let versions=self.source.reader.manifest().manifest.exports.iter().map(|(name,export)|(name.clone(),export.contract.to_string())).collect();
        (revisions,revision_pins,versions)
    }
    fn validate_conversation_scope(&self,context:&operative::conversation::Context,pin:&str,lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<()>{
        // A replay's captured time is semantic input, not a way to revive a
        // revoked lease. All actual dependencies and contract pins must still
        // be available under the current host capability.
        lease.check(self.source.namespace(),self.source.revision(),"query",self.now)?;
        let(revisions,pins,contracts)=self.conversation_scope();
        b.charge((pins.values().map(BTreeSet::len).sum::<usize>()+contracts.len()+revisions.len())as u64+1,0)?;
        if context.revisions!=revisions||context.revision_pins!=pins||context.contract_versions!=contracts||
            context.resolver_revision!=pin||context.renderer_revision!="asterion.typed-answer/1"||
            context.lease!=lease.id||context.lease_epoch!=lease.epoch{
            return Err("E_STALE: complete captured conversation revision, contract or authority scope changed".into());
        }
        if let Some(selected)=&context.selection{
            let generation=self.leases.lock().map_err(|_|"E_INTERNAL: captured conversation lease book")?.generation();
            if selected.generation!=generation||selected.namespace!=self.source.namespace()||
                selected.revision!=self.source.revision()||selected.lease!=lease.id||selected.lease_epoch!=lease.epoch{
                return Err("E_STALE: actual captured selection is no longer admitted".into());
            }
            lease.select(&selected.object,&selected.selector)?;
            let record=self.source.record("objects",&selected.object,b)?.or_else(||self.generated.get(&selected.object).cloned())
                .ok_or("E_REFERENT: actual captured selected object")?;
            if record["type"]!=selected.native_type||record.pointer(&selected.selector).is_none()||
                context.referents.get("selection")!=Some(&vec![selected.object.clone()]){
                return Err("E_CONTEXT: captured selected identity, field or referent differs from actual native object".into());
            }
        }else if context.referents.contains_key("selection"){
            return Err("E_CONTEXT: cleared selection cannot retain the previous selected referent".into());
        }
        let mut actions=self.creator_conversation_actions(&context.utterance,b)?;
        for(id,descriptor)in self.writing_conversation_actions(&context.utterance,context.selection.as_ref(),b)?{
            if actions.insert(id,descriptor).is_some(){return Err("E_IDENTITY: captured conversational action identity".into());}
        }
        if actions!=context.construction_actions{return Err("E_STALE: captured construction action scope changed".into());}
        Ok(())
    }
    fn capture_context(&self,q:&Value,pin:&str,lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<operative::conversation::Context>{
        use unicode_normalization::UnicodeNormalization;
        let utterance=q["utterance"].as_str().or_else(||q["text"].as_str()).ok_or("E_CONTEXT: request text")?.nfc().collect::<String>();
        // An explicitly cleared selection is not an omitted selection.
        // Never silently fall back to the prior selected item when the caller
        // captured a context with no antecedent.
        let selected=q.get("selection").unwrap_or(&self.view_state["selected"]);
        let selected_id=selected.as_str().or_else(||selected["object"].as_str());
        let mut referents=BTreeMap::new();
        let text_selection=selected.get("textRange").filter(|value|!value.is_null())
            .map(|value|serde_json::from_value::<operative::text::Selection>(value.clone())).transpose()?;
        let selection=if let Some(id)=selected_id{
            if selected.get("namespace").is_some_and(|namespace|namespace!=self.source.namespace())||
                selected.get("revision").is_some_and(|revision|revision!=self.source.revision()){
                return Err("E_CONTEXT: native selection does not belong to this exact conversational owner".into());
            }
            let record=self.source.record("objects",id,b)?.or_else(||self.generated.get(id).cloned()).ok_or("E_REFERENT: selected native object")?;
            let selector=if let Some(range)=&text_selection{range.path.clone()}
                else if let Some(path)=selected["nativePath"].as_str(){
                    if (!path.is_empty()&&!path.starts_with('/'))||path.len()>4096{return Err("E_CONTEXT: actual native field pointer".into());}
                    let(root,native)=operative::text::body(&record);b.charge(path.len()as u64+1,0)?;
                    native.pointer(path).ok_or("E_CONTEXT: selected native field no longer exists")?;format!("{root}{path}")
                }else{String::new()};
            lease.select(id,&selector)?;
            referents.insert("selection".into(),vec![id.to_owned()]);
            if let Some(feature)=selected["feature"].as_str(){referents.insert("feature".into(),vec![feature.to_owned()]);}
            Some(operative::NativeHandle{namespace:self.source.namespace().into(),revision:self.source.revision().into(),object:id.into(),
                native_type:operative::field(&record,"type")?.into(),lease:lease.id.clone(),lease_epoch:lease.epoch,
                generation:self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.generation(),
                selector})
        }else{None};
        let (revisions,revision_pins,versions)=self.conversation_scope();
        let units=if q["context"]["units"].is_object(){serde_json::from_value(q["context"]["units"].clone())?}else{BTreeMap::new()};
        let mut construction_actions=self.creator_conversation_actions(&utterance,b)?;
        for(id,descriptor)in self.writing_conversation_actions(&utterance,selection.as_ref(),b)?{
            if construction_actions.insert(id,descriptor).is_some(){return Err("E_IDENTITY: captured conversational action identity".into());}
        }
        operative::conversation::Context{utterance,selection,
            version:q["context"]["version"].as_str().or_else(||self.view_state["version"].as_str()).map(str::to_owned),
            playback_position:Some(operative::contracts::Rational::new(i64::try_from(self.view_state["tick"].as_u64().unwrap_or(0))?,20)?),
            referents,confirmed:Vec::new(),locale:q["context"]["locale"].as_str().unwrap_or("und").into(),units,revisions,
            lease:lease.id.clone(),lease_epoch:lease.epoch,revision_pins,contract_versions:versions,resolver_revision:pin.into(),
            renderer_revision:"asterion.typed-answer/1".into(),numeric_policy:"strict-reference-v1".into(),explicit_time:Some(self.now),
            creative_authorization:q.get("creativeAuthorization").filter(|v|!v.is_null()).map(|v|serde_json::from_value(v.clone())).transpose()?,
            construction_actions,text_selection,
        }.capture()
    }
    fn history(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let maximum=usize::try_from(q["limit"].as_u64().unwrap_or(256).min(100_000))?;
        if maximum==0{return Err("E_RANGE: history page must contain at least one revision".into());}
        let mut queue=BTreeSet::from([self.source.reader.revision()]);let mut seen=BTreeSet::new();let mut result=Vec::new();let mut retained=0u64;
        while let Some(revision)=queue.pop_first(){
            if !seen.insert(revision){continue;}b.charge(1,0)?;
            if result.len()>=maximum{queue.insert(revision);break;}
            let mut limits=ReadLimits::default();limits.live_decode_bytes=limits.live_decode_bytes.min(b.limits.memory_bytes/4);limits.directory_entries=limits.directory_entries.min(usize::try_from(b.limits.memory_bytes/2048)?);
            let reader=crate::native_open::reader(&self.path,limits,Some(revision),Some(&self.trust),b)?;
            let manifest=&reader.manifest().manifest;
            let available=(b.limits.memory_bytes/2).checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: history projection memory")?;
            let discovery=projection_bounded(&manifest.discovery,available/2)?;
            let entry=json!({"revision":revision.to_string(),"parents":manifest.parents.iter().map(ToString::to_string).collect::<Vec<_>>(),
                "profile":manifest.profile.map(|p|p.to_string()),"discovery":discovery});
            retained=retained.checked_add(crate::native_program::value_bytes(&entry,b.limits.memory_bytes,0)?).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: retained history result")?;
            result.push(entry);
            queue.extend(manifest.parents.iter().copied());
            if (queue.len()+seen.len())as u64*256>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: revision traversal memory".into());}
        }
        let mut response=serde_json::Map::new();response.insert("revisions".into(),Value::Array(result));response.insert("complete".into(),json!(queue.is_empty()));
        response.insert("remaining".into(),Value::Array(queue.iter().map(|revision|Value::String(revision.to_string())).collect()));let response=Value::Object(response);b.output(&response)?;Ok(response)
    }
    fn compare(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        struct Rows<'a>{reader:&'a Reader,map:MerkleMap,cursor:Option<RangeCursor>,rows:std::collections::VecDeque<(Vec<u8>,Digest)>,done:bool}
        impl Rows<'_>{fn next(&mut self,b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Digest)>>{
            if self.rows.is_empty()&&!self.done{
                let memory=b.limits.memory_bytes/4;let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;let cancel=b.cancellation();
                let store=self.reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory)},cancel);
                let page=self.map.range(&store,&[],None,self.cursor.as_ref(),256,maximum,cancel)?;
                if page.entries.iter().any(|(key,_)|key.len()!=32){return Err("E_INTEGRITY: semantic difference ID extent".into());}
                self.cursor=page.next;self.done=self.cursor.is_none();self.rows=page.entries.into();
            }Ok(self.rows.pop_front())
        }}
        let mut limits=ReadLimits::default();limits.live_decode_bytes=limits.live_decode_bytes.min(b.limits.memory_bytes/4);limits.directory_entries=limits.directory_entries.min(usize::try_from(b.limits.memory_bytes/2048)?);
        let before=crate::native_open::reader(&self.path,limits,Some(operative::field(q,"before")?.parse()?),Some(&self.trust),b)?;
        let after=crate::native_open::reader(&self.path,limits,Some(operative::field(q,"after")?.parse()?),Some(&self.trust),b)?;
        let mut changes=Vec::new();let mut retained=0u64;
        for table in ["objects","assertions","relations","mechanisms"]{
            let maps=[MerkleMap{root:before.manifest().manifest.semantic_roots.get(table).copied()},MerkleMap{root:after.manifest().manifest.semantic_roots.get(table).copied()}];
            for reader in [&before,&after]{
                let memory=b.limits.memory_bytes/4;let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;let cancel=b.cancellation();
                let store=reader.checked(|reference|{b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory)},cancel);
                reader.verify_semantic_index(table,&store,maximum,usize::try_from(memory)?,cancel)?;
            }
            if maps[0].root==maps[1].root{continue;}
            let mut left=Rows{reader:&before,map:maps[0],cursor:None,rows:Default::default(),done:false};let mut right=Rows{reader:&after,map:maps[1],cursor:None,rows:Default::default(),done:false};
            let mut a=left.next(b)?;let mut z=right.next(b)?;
            while a.is_some()||z.is_some(){
                b.charge(1,0)?;
                let order=match (&a,&z){(Some((key,_)),Some((other,_)))=>key.cmp(other),(Some(_),None)=>std::cmp::Ordering::Less,(None,Some(_))=>std::cmp::Ordering::Greater,_=>break};
                let(key,old,new)=match order{
                    std::cmp::Ordering::Less=>{let(key,hash)=a.take().ok_or("E_INTERNAL: left difference row")?;a=left.next(b)?;(key,Some(hash),None)},
                    std::cmp::Ordering::Greater=>{let(key,hash)=z.take().ok_or("E_INTERNAL: right difference row")?;z=right.next(b)?;(key,None,Some(hash))},
                    std::cmp::Ordering::Equal=>{let(key,old)=a.take().ok_or("E_INTERNAL: paired difference row")?;let(_,new)=z.take().ok_or("E_INTERNAL: paired difference row")?;a=left.next(b)?;z=right.next(b)?;(key,Some(old),Some(new))},
                };
                if old==new{continue;}
                let id=SemanticId{namespace:NamespaceId(key[..16].try_into()?),local:key[16..].try_into()?};id.validate()?;
                if id.namespace.to_string()!=self.source.namespace(){return Err("E_SCOPE: foreign semantic difference row".into());}
                if retained.checked_add(4096).is_none_or(|n|n>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: retained differences memory".into());}
                let change=json!({"kind":table,"object":id.to_string(),"before":old.map(|h|h.to_string()),"after":new.map(|h|h.to_string())});retained+=crate::native_program::value_bytes(&change,b.limits.memory_bytes,0)?;changes.push(change);
            }
        }
        let mut result=serde_json::Map::new();result.insert("before".into(),Value::String(before.revision().to_string()));result.insert("after".into(),Value::String(after.revision().to_string()));
        result.insert("changes".into(),Value::Array(changes));result.insert("complete".into(),json!(true));drop(before);drop(after);let result=Value::Object(result);b.output(&result)?;Ok(result)
    }
    fn retained_output_session(&self,reader:Arc<Reader>)->Self{
        let namespace=reader.manifest().manifest.namespace.to_string();let path=self.dependency_paths.get(&namespace).cloned().unwrap_or_else(||self.path.clone());
        Self{source:PackageSnapshot::new(reader),host_limits:self.host_limits.clone(),view_state:json!({"section":0,"selected":null,"version":null,"tick":0}),
            scene_cache:Default::default(),media_cache:Default::default(),path,trust:self.trust.clone(),edit:false,compute:false,caller:self.caller.clone(),now:self.now,
            dependencies:BTreeMap::new(),pinned_sources:BTreeMap::new(),lazy_dependencies:BTreeMap::new(),lazy_context_grants:None,signing:None,staged:BTreeMap::new(),resolved:BTreeMap::new(),leases:self.leases.clone(),
            generated:Arc::new(BTreeMap::new()),artifacts:Arc::new(BTreeMap::new()),clips:Arc::new(Mutex::new(BTreeMap::new())),incoming:Vec::new(),live_clock:self.live_clock,
            registered_views:BTreeMap::new(),candidate_preview:None,output_views:BTreeMap::new(),output_only:true,publication:None,dependency_paths:BTreeMap::new(),continuations:Arc::new(Mutex::new(BTreeMap::new())),
            cut_frame:None,task_runtime:None,media_scratch_bytes:None,video_spool:Default::default(),embedded_library:None,acceleration_qualifications:self.acceleration_qualifications.clone(),inference_scratch:None,projection_cache:None,learning_recovery:None,artist_originals:None,development_audio:None,competence_authorities:None,external_memory:Arc::new(std::sync::atomic::AtomicU64::new(0)),artwork_context_cache:Default::default(),artwork_global_reference_cache:Default::default(),artwork_physical_detail_cache:Default::default(),artwork_physical_feature_cache:Default::default(),artwork_k01_reference_cache:Default::default(),e04_opening_appearance_cache:Default::default(),e04_verified_regional_motion:Default::default(),e04_verified_cyclic_motion:Default::default()}
    }
    fn result_consumption(&self,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        if q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){
            return Err("E_STALE: retained consumption requires the exact result owner and revision".into());
        }
        let id=operative::field(q,"object")?;
        let limit=optional_page_integer(q,"limit",12)?;
        let after=optional_page_integer(q,"after",0)?;
        let record=self.generated.get(id).ok_or("E_REFERENT: selected object is not an actual retained production result")?;
        let body=&record["payload"];
        self.retained_output_right(id,body,"local")?;
        let dependencies=&body["consumption"];
        let rows=result_consumption_rows(dependencies)?;
        // Local output rights do not grant continuing access to receipts from a
        // revoked source. Account for the whole validation scan, even for one page.
        b.charge(u64::try_from(rows.len())?.checked_mul(128).ok_or("E_LIMIT: retained consumption validation")?,0)?;
        self.check_output_retention(dependencies,"local",cancel)?;
        let page=project_result_consumption(rows,after,limit,b)?;
        let result=json!({"protocol":"asterion.result-consumption/1","namespace":self.source.namespace(),
            "revision":self.source.revision(),"object":id,"recordedUses":page["recordedUses"],"after":page["after"],
            "scope":"observed-cross-file-use-not-feature-causality"});
        b.output(&result)?;
        self.check_output_retention(dependencies,"local",cancel)?;b.check()?;Ok(result)
    }
    fn retained_output_right(&self,id:&str,body:&Value,retention:&str)->Result<()>{
        if self.generated.contains_key(id)&&!body["outputRights"]["modes"].as_array().is_some_and(|modes|modes.iter().any(|mode|mode==retention)){
            return Err("E_PERMISSION: requested use was not granted when this output was retained".into());
        }Ok(())
    }
    fn export(&mut self,q:&Value,cancel:Arc<AtomicBool>,budget:&mut Budget<'_>)->Result<Value>{
        let id=operative::field(q,"object")?;
        let format=operative::field(q,"format")?;
        if q.get("revision").is_some_and(|pin|pin!=self.source.revision())||
            q.get("namespace").is_some_and(|pin|pin!=self.source.namespace()){
            return Err("E_STALE: native export pin".into());
        }
        // A retained conventional artifact already contains the exact encoder
        // output. Do not rerun an encoder or read a canonical source object in
        // its place. Export rights are those captured at native admission.
        if format=="retained-artifact"{
            if !self.artifacts.contains_key(id){return Err("E_REFERENT: actual retained artifact".into());}
            let info=self.export_resource(id,budget)?;
            let result=json!({"resource":id,"mime":info["mime"],"size":info["size"],"sha256":info["sha256"],
                "filename":info["filename"],"namespace":self.source.namespace(),"revision":self.source.revision(),
                "outputView":self.output_only,"published":false});
            budget.output(&result)?;return Ok(result);
        }
        // Export of a retained object is a keyed lookup, not a reconstruction
        // of the complete edition. Canonical fallback remains confined to the
        // original signed profile graph, not arbitrary IDs or clipped scopes.
        let canonical=if self.generated.contains_key(id){None}else{
            if self.output_only{return Err("E_PERMISSION: retained output view cannot export source objects".into());}
            Some(self.snapshot_source_bounded(&self.source,None,budget)?)
        };
        let object=self.generated.get(id).or_else(||canonical.as_ref().and_then(|view|view["objects"].get(id)))
            .ok_or("E_REFERENT: native output object")?;
        let body=&object["payload"];
        self.retained_output_right(id,body,"export")?;
        let mut declared=None;
        if let Some(exports)=body["exports"].as_array(){
            for descriptor in exports{
                budget.charge(1,0)?;
                if descriptor["format"]==format{declared=Some(descriptor);break;}
            }
        }
        let descriptor=declared.ok_or("E_UNSUPPORTED: object has no declared export format")?;
        let cap=budget.limits.memory_bytes;
        let extent=crate::native_program::value_bytes(descriptor,cap,0)?;
        if canonical.is_some(){
            // Count the current projection plus the declaration until the
            // unrelated records disappear, then leave computation its grant.
            let live=crate::native_program::value_bytes(canonical.as_ref().expect("known canonical projection"),cap,0)?;
            if live.checked_add(extent).is_none_or(|v|v>cap){return Err("E_RESOURCE_EXHAUSTED: export descriptor projection".into());}
        }
        budget.charge(extent.div_ceil(32)+1,0)?;
        let descriptor=descriptor.clone();drop(canonical);
        if let Some(resource)=descriptor["resource"].as_str(){
            let info=self.export_resource(resource,budget)?;
            let result=json!({"resource":resource,"mime":info["mime"],"size":info["size"],
                "previewObject":descriptor["previewObject"],"filename":descriptor["filename"],
                "package":self.source.namespace(),"revision":self.source.revision()});
            budget.output(&result)?;return Ok(result);
        }
        if self.output_only{return Err("E_PERMISSION: retained output view cannot execute a new export operator".into());}
        let operation=operative::field(&descriptor,"operation")?.to_owned();
        let invocation=self.invoke_metered(&json!({"operation":operation,"inputs":{"object":id,"format":format,"revision":self.source.revision()}}),budget,cancel.clone())?;
        self.check_output_retention(&invocation["dependencies"],"export",&cancel)?;
        let result=self.accept_production_metered(&invocation,budget,&cancel)?;
        let resource=operative::field(&result,"resource")?;let info=self.export_resource(resource,budget)?;
        let response=json!({"resource":resource,"mime":info["mime"],"size":info["size"],"previewObject":result["previewObject"],
            "filename":result["filename"],"package":self.source.namespace(),"revision":self.source.revision(),"construction":result["construction"]});
        budget.output(&response)?;Ok(response)
    }
    fn export_resource<'a>(&'a self,id:&str,b:&mut Budget<'_>)->Result<std::borrow::Cow<'a,Value>>{
        b.charge(1,0)?;
        let info=if self.artifacts.contains_key(id){
            let record=self.generated.get(id).ok_or("E_INCOMPLETE: generated export resource")?;
            std::borrow::Cow::Borrowed(&record["payload"])
        }else{std::borrow::Cow::Owned(self.resource_info_bounded(id,b)?)};
        self.retained_output_right(id,&info,"export")?;Ok(info)
    }
    fn check_output_retention(&self,dependencies:&Value,retention:&str,cancel:&AtomicBool)->Result<()>{
        if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: output retention".into());}
        let now=if self.live_clock{std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()}else{self.now};
        let book=self.leases.lock().map_err(|_|"E_INTERNAL: output lease accounting")?;
        production::validate_retention(dependencies,retention,now,&book)
    }
    fn resolve(&mut self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let resolver=self.source.reader.manifest().manifest.exports.get("asterion.request.resolve")
            .ok_or("E_UNAVAILABLE: file-owned language resolver closure")?.object.to_string();
        let resolver_hash={
            let memory=budget.limits.memory_bytes;let maximum=usize::try_from(budget.limits.work.saturating_sub(budget.work))?;
            let checked=self.source.reader.checked(|reference|{budget.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory/2)},&cancel);
            self.source.reader.verify_semantic_index("mechanisms",&checked,maximum,usize::try_from(memory/2)?,&cancel)?;
            self.source.index("mechanisms").get(&checked,&SemanticId::from_str(&resolver)?.key())?.ok_or("E_INCOMPLETE: owned resolver record")?
        };
        let pin=format!("{}:{}",self.source.revision(),resolver_hash);
        let lease=self.lease();
        let mut context=if q["context"]["revisions"].is_object(){serde_json::from_value::<operative::conversation::Context>(q["context"].clone())?}
            else{self.capture_context(q,&pin,&lease,budget)?};
        context=context.capture()?;
        self.verify_text_context(&context,budget,cancel.clone())?;
        self.validate_conversation_scope(&context,&pin,&lease,budget)?;
        let transient=TaskObjects{records:self.generated.clone(),buffers:self.artifacts.clone()};
        let actual=RuntimeSnapshot{source:&self.source,transient:Some(&transient)};
        let mut confirmed=None;
        if let Some(choice)=q["clarification"]["choice"].as_str(){
            let previous=q["clarification"]["resolution"].as_str().or_else(||q["previous"].as_str()).ok_or("E_CONTEXT: clarification identity")?;
            let original=self.resolved.get(previous).ok_or("E_CONTEXT: clarification receipt unavailable")?;
            let before:operative::conversation::Context=serde_json::from_value(original["context"].clone())?;
            if before.revisions!=context.revisions||before.utterance!=context.utterance||before.resolver_revision!=pin||before.selection!=context.selection{
                return Err("E_CONTEXT: clarification scope changed".into());
            }
            let mut selected=original["alternatives"].as_array().ok_or("E_CONTEXT: no recorded alternatives")?.iter()
                .find(|candidate|operative::digest("resolved-operation",candidate).is_ok_and(|hash|hash==choice))
                .ok_or("E_CONTEXT: choice is not a recorded interpretation")?.clone();
            // A clarification selects a recorded meaning under the same full
            // scope. Locale, units, authority and pinned dependencies cannot
            // change behind a choice that was prepared for another context.
            let mut comparison=context.clone();comparison.confirmed=before.confirmed.clone();
            if serde_json::to_value(&comparison)?!=serde_json::to_value(&before)?{return Err("E_CONTEXT: clarification complete context changed".into());}
            context.confirmed=before.confirmed.clone();context.confirmed.push(json!({"resolution":previous,"operation":choice}));
            if selected["kind"]=="canonical"{
                let prepared:operative::conversation::Interpretation=serde_json::from_value(selected.clone())?;
                operative::conversation::ground(&prepared,&before,&actual,&lease,budget)?;
                selected["action"]["preparedContextId"]=json!(before.fingerprint()?);
                selected["action"]["contextId"]=json!(context.fingerprint()?);
                selected["action"]["confirmation"]=json!({"resolution":previous,"operation":choice});
                selected["action"]["evidence"]=json!([format!("owner-context:{}",context.fingerprint()?),format!("recorded-clarification:{previous}:{choice}")]);
            }
            let typed:operative::conversation::Interpretation=serde_json::from_value(selected.clone())?;
            operative::conversation::ground(&typed,&context,&actual,&lease,budget)?;
            confirmed=Some(json!({"status":"resolved","context":context,"contextId":context.fingerprint()?,
                "operationId":operative::digest("resolved-operation",&selected)?,"confirmedOperationId":choice,"operation":selected}));
        }
        let live_now=self.now;
        let mut callback=|input:&Value,call_budget:&mut Budget<'_>|{
            let result=self.invoke_metered(&json!({"operation":resolver,"inputs":input}),call_budget,cancel.clone())?;
            Ok(result["result"].clone())
        };
        let mut language=operative::conversation::NativeResolver{pin,invoke:&mut callback};
        let result=match confirmed{Some(result)=>result,None=>operative::conversation::resolve_at(context.clone(),&mut language,&actual,&lease,live_now,budget)?};
        drop(language);drop(callback);drop(actual);
        let id=operative::field(&result,"contextId")?.to_owned();
        if self.resolved.get(&id).is_some_and(|previous|previous!=&result){
            return Err("E_CONFLICT: strict captured conversation replay changed its typed interpretation; no alternative authorized".into());
        }
        self.resolved.insert(id.clone(),result.clone());
        if result["status"]=="resolved" {
            let operation:operative::conversation::Interpretation=serde_json::from_value(result["operation"].clone())?;
            // The Knowledge question surface is retrieval only, even when
            // the file owns an independently capable authoring resolver.
            if q["questionOnly"]==true && !matches!(&operation,operative::conversation::Interpretation::Query{..}){
                return Ok(json!({"resolution":id,"record":result,"state":"unresolved",
                    "reason":"The selected Knowledge has no read-only answer for this request.","revision":self.source.revision()}));
            }
            if let operative::conversation::Interpretation::Query{query,..}=operation {
                let typed=if query["operation"]=="canonicalCatalog"{
                    let mut typed=crate::canonical_catalog::query(&self.source.reader,&query,&lease,self.now,budget)?;
                    typed["records"]=json!(typed["entries"].as_array().ok_or("E_TYPE: canonical answer entries")?.iter()
                        .map(|entry|json!({"value":entry,"status":"canonical-record"})).collect::<Vec<_>>());typed
                }else{operative::query(&RuntimeSnapshot{source:&self.source,transient:Some(&transient)},&query,&lease,self.now,budget)?};
                let answer=operative::conversation::render_answer(&context,&typed)?;
                return Ok(json!({"resolution":id,"record":result,"state":"answered","answer":answer,"revision":self.source.revision()}));
            }else if let operative::conversation::Interpretation::Canonical{namespace,expected_revision,action,..}=operation{
                // The captured host edit grant and the owner's unambiguous
                // command already authorize this exact canonical action.
                let published=self.maintain_canonical(&context,&namespace,&expected_revision,&action,budget)?;
                return Ok(json!({"resolution":id,"record":result,"state":published["status"].as_str().unwrap_or("unchanged"),
                    "answer":published["answer"],"revision":published["revision"],"result":published}));
            }else if let operative::conversation::Interpretation::Edit{patch}=operation{
                let selected=self.patch_snapshot(&patch,budget)?;
                let staged=operative::conversation::stage_patch(&selected,&patch,&NativeEditAuthority{session:self,cancel:cancel.clone(),artist_recording_measurement:false},budget)?;
                self.staged.insert(id.clone(),staged);
                return Ok(json!({"resolution":id,"record":result,"state":"awaiting-authorization","patch":patch,
                    "answer":{"text":patch.interpreted_intent},"revision":self.source.revision()}));
            }else if let operative::conversation::Interpretation::Construction{action,parameters,..}=operation{
                let selected=context.construction_actions.get(&action).ok_or("E_CONTEXT: recorded construction action is absent")?;
                if selected["kind"]=="writing-revision"{
                    let live=self.writing_conversation_actions(&context.utterance,context.selection.as_ref(),budget)?;
                    if live.get(&action)!=Some(selected){return Err("E_CONTEXT: exact signed Writing action or selected document changed".into());}
                    let handle=context.selection.as_ref().ok_or("E_CONTEXT: actual selected Writing document")?;
                    let mut selection=serde_json::to_value(handle)?;
                    if let Some(range)=&context.text_selection{selection["textRange"]=serde_json::to_value(range)?;}
                    let mut inputs=parameters;
                    inputs["deterministic"]=json!(true);
                    inputs["seed"]=json!(operative::digest("writing-conversation-revision-seed",&json!({"context":id,"action":action}))?);
                    let started=self.action_task(&json!({"operation":"start","namespace":self.source.namespace(),
                        "revision":self.source.revision(),"object":selected["object"],"action":selected["action"],
                        "selection":selection,"inputs":inputs}),budget,cancel.clone())?;
                    return Ok(json!({"resolution":id,"record":result,"state":"revising","result":started,"revision":self.source.revision(),
                        "answer":{"text":"The revision is queued. The original document stays unchanged."}}));
                }
                let started=self.action_form(&json!({"operation":"invoke","namespace":self.source.namespace(),"revision":self.source.revision(),
                    "object":selected["object"],"action":selected["action"],"inputs":parameters}),budget,cancel.clone())?;
                return Ok(json!({"resolution":id,"record":result,"state":"constructing","result":started,"revision":self.source.revision(),
                    "answer":{"text":"Construction started from the selected authorized evidence and destination. The actual file must pass independent review before publication."}}));
            }else if let operative::conversation::Interpretation::Creative{operation,inputs,..}=operation{
                let submitted=self.submit_creative_set(&context,&operation,&inputs,budget,&cancel)?;
                return Ok(json!({"resolution":id,"record":result,"state":"creative-tasks","result":submitted,"revision":self.source.revision(),
                    "answer":{"text":"The authorized creative candidate obligations are recorded in the native task journal."}}));
            }
        }
        let alternatives=result["alternatives"].as_array().map(|a|a.iter().map(|v|Ok(json!({"id":operative::digest("resolved-operation",v)?,"intent":v}))).collect::<Result<Vec<_>>>()).transpose()?.unwrap_or_default();
        Ok(json!({"resolution":id,"record":result,"state":if result["status"]=="clarification_required"{"ambiguous"}else{"unresolved"},
            "alternatives":alternatives,"question":result["question"],"reason":result["reasons"],"revision":self.source.revision()}))
    }
    fn commit_conversation(&mut self,q:&Value,budget:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if !self.edit{return Err("E_PERMISSION: host edit grant".into());}
        let id=q["contextId"].as_str().or_else(||q["resolution"].as_str()).ok_or("E_CONTEXT: resolution identity")?.to_owned();
        let resolved=self.resolved.get(&id).ok_or("E_CONTEXT: recorded resolution missing")?.clone();
        let captured:operative::conversation::Context=serde_json::from_value(resolved["context"].clone())?;
        self.verify_text_context(&captured,budget,cancel.clone())?;
        let operation:operative::conversation::Interpretation=serde_json::from_value(resolved["operation"].clone())?;
        if let operative::conversation::Interpretation::Canonical{namespace,expected_revision,action,..}=&operation{
            let context:operative::conversation::Context=serde_json::from_value(resolved["context"].clone())?;
            operative::conversation::ground(&operation,&context,&self.source,&self.lease(),budget)?;
            let mut result=self.maintain_canonical(&context,namespace,expected_revision,action,budget)?;
            result["contextId"]=json!(id);return Ok(result);
        }
        let operative::conversation::Interpretation::Edit{patch}=operation else{return Err("E_CONTEXT: not a resolved edit".into());};
        if q.get("patch").is_some_and(|submitted|serde_json::to_value(&patch).is_ok_and(|recorded|*submitted!=recorded)){return Err("E_CONTEXT: submitted patch differs from recorded interpretation".into());}
        let snapshot=self.patch_snapshot(&patch,budget)?;
        let authority=NativeEditAuthority{session:self,cancel:cancel.clone(),artist_recording_measurement:false};
        let staged=operative::conversation::stage_patch(&snapshot,&patch,&authority,budget)?;
        let candidate=operative::field(&staged,"patchId")?.to_owned();
        self.staged.insert(candidate.clone(),staged.clone());
        // Reconciled authoritative publication uses the actual signed package
        // append, whose guard checks the expected head under the writer lock.
        let mut result=self.publish(&staged["snapshot"],&patch.expected_revision,budget)?;
        result["operation"]=json!(candidate);result["contextId"]=json!(id);Ok(result)
    }
    fn patch_snapshot(&self,patch:&operative::conversation::Patch,budget:&mut Budget<'_>)->Result<Value>{
        if self.output_only{return Err("E_PERMISSION: a transient production view is not canonical edit authority".into());}
        // Canonical reconciliation needs actual native records and explicitly
        // named targets. Contextual menu offers, media caches and generated
        // task outputs are not canonical records and cannot authorize edits.
        let mut snapshot=self.snapshot_source_bounded(&self.source,None,budget)?;
        if let Some(publication)=&self.publication{
            snapshot["publicationEpoch"]=json!(publication.vector.epoch);snapshot["publicationHeads"]=json!(publication.vector.heads);
        }
        for change in &patch.targets{
            let present=match &snapshot[&change.kind]{Value::Object(records)=>records.contains_key(&change.id),
                Value::Array(records)=>records.iter().any(|record|record["id"]==change.id),_=>false};
            if present{continue;}
            let held=crate::native_program::value_bytes(&snapshot,budget.limits.memory_bytes,0)?;
            let maximum=budget.limits.memory_bytes;
            budget.limits.memory_bytes=maximum.checked_sub(held).filter(|bytes|*bytes>=65536).ok_or("E_RESOURCE_EXHAUSTED: patch snapshot and target record")?;
            let record=self.source.record(&change.kind,&change.id,budget);budget.limits.memory_bytes=maximum;
            let record=record?.ok_or("E_REFERENT: selected patch record")?;
            let added=crate::native_program::value_bytes(&record,maximum,0)?.checked_add(change.id.len()as u64+1024).ok_or("E_LIMIT: selected patch target")?;
            if held.checked_add(added).is_none_or(|bytes|bytes>maximum){return Err("E_RESOURCE_EXHAUSTED: retained canonical patch targets".into());}
            budget.charge(added.div_ceil(32)+1,0)?;
            if change.kind=="relations"{snapshot[&change.kind].as_array_mut().ok_or("E_TYPE: relation snapshot")?.push(record);}
            else{snapshot[&change.kind][&change.id]=record;}
        }
        Ok(snapshot)
    }
    fn publish(&mut self,snapshot:&Value,expected:&str,budget:&mut Budget<'_>)->Result<Value> {
        let held=crate::native_program::value_bytes(snapshot,budget.limits.memory_bytes,0)?;
        let _snapshot=self.reserve_external(held)?;
        let available=self.available_memory()?;
        let memory=budget.limits.memory_bytes.checked_sub(held).map(|memory|memory.min(available))
            .filter(|memory|*memory>=8<<20).ok_or("E_RESOURCE_EXHAUSTED: publication snapshot and actual native writer")?;
        // The snapshot reservation persists through commit/reopen, while a
        // failed attempt must not mutate the caller's ambient memory ceiling.
        budget.with_memory_cap(memory,|budget|self.publish_reserved(snapshot,expected,budget))
    }
    fn publish_reserved(&mut self,snapshot:&Value,expected:&str,budget:&mut Budget<'_>)->Result<Value>{
        let limits=edit::read_limits(budget.limits.memory_bytes/2)?;
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: host signing capability unavailable")?;
        if let Some(publication)=&self.publication{
            if operative::transactions::Journal::open_readonly(&publication.journal)?.current_bounded(budget)?!=publication.vector{
                return Err("E_CONFLICT: common publication vector moved; reconcile the pinned edit".into());
            }
        }
        let storage_revision=if self.publication.is_some(){
            let storage=memory::open_reader(&self.path,None,false,&self.trust,0,budget)?;Some(storage.revision())
        }else{None};
        let writer_ceiling=(limits.directory_entries as u64).checked_mul(512).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: publication locator workspace")?;
        let writer_memory=self.reserve_external(writer_ceiling)?;
        let phase_memory=budget.limits.memory_bytes;
        budget.limits.memory_bytes=phase_memory.checked_sub(writer_ceiling).filter(|bytes|*bytes>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: publication writer and record transformation")?;
        let mut writer=crate::native_open::append(&self.path,limits,storage_revision.unwrap_or(Digest::from_str(expected)?),
            storage_revision.map(|_|Digest::from_str(expected)).transpose()?,&self.trust,budget)?;
        let(signed,writes)=self.write_snapshot(&mut writer,snapshot,expected,budget)?;
        let revision=crate::native_storage::revision(&signed.manifest,budget)?;
        let admission=&snapshot["stagedBehaviorAdmission"];
        if admission["protocol"]!="asterion.staged-coherence/1"||admission["baseline"]!=expected||admission["candidate"]!=revision.to_string()||admission["localCoherence"]!=true{
            return Err("E_PENDING: exact staged native behavior admission is required before publication".into());
        }
        let joint_candidate=if let Some(publication)=self.publication.as_ref().filter(|state|state.coherence.is_some()){
            // A joint session can create a locally reconciled candidate, but
            // only the actual coordinator may advance the authoritative head
            // vector. Return exact inputs for a subsequently authorized joint
            // proposal; do not make up other owners' writes or witness grants.
            let common=publication.coherence.as_ref().ok_or("E_INVARIANT: joint publication state")?;
            let roots=signed.manifest.required_roots(true).into_iter().map(|root|root.to_string()).collect::<BTreeSet<_>>();
            Some(json!({"status":"awaiting-joint-publication","namespace":self.source.namespace(),"revision":expected,
                "candidateRevision":revision.to_string(),"published":false,
                "answer":{"text":"The reconciled candidate is retained. The current revision has not changed; the common publication decision is required."},
                "proposalFragment":{"parent":publication.vector,"heads":{(self.source.namespace()):revision.to_string()},
                    "writes":{(self.source.namespace()):writes},"retention_roots":roots,
                    "coordinator":common["coordinator"],"baselineCommonDecision":common["commonDecisionDigest"],
                    "baselineHeads":common["heads"],"participant":publication.participant,
                    "stagedBehaviorAdmission":admission}}))
        }else{None};
        let checking_memory=budget.limits.memory_bytes;
        budget.charge(writer.directory_resident_bytes()?.checked_mul(4).and_then(|work|work.checked_add(65536)).ok_or("E_LIMIT: native publication locator work")?,0)?;
        crate::native_storage::commit_in_workspace(&mut writer,signed,&self.trust,budget,checking_memory,u64::MAX)?;drop(writer);drop(writer_memory);
        budget.limits.memory_bytes=phase_memory;
        if let Some(candidate)=joint_candidate{budget.output(&candidate)?;return Ok(candidate);}
        let namespace=self.source.namespace().to_owned();let committed_revision=revision.to_string();
        if let Some(publication)=&mut self.publication{
            let parent=publication.vector.clone();
            let transaction=crate::native_transactions::local_publication_id(
                &publication.participant,&parent,&namespace,&committed_revision)?;
            let fallback=||json!({"status":"candidate-retained","namespace":namespace,"revision":expected,
                "candidateRevision":committed_revision,"transaction":transaction,"candidateDurable":true,
                "published":Value::Null,"publicationState":"common-decision-unconfirmed","sessionState":"recovery-required"});
            let journal=match operative::transactions::Journal::open(&publication.journal){Ok(journal)=>journal,Err(_)=>return Ok(fallback())};
            let mut files=self.dependency_paths.clone();files.insert(namespace.clone(),self.path.clone());
            let decision=crate::native_transactions::publish_local_bounded(&journal,&publication.participant,parent.clone(),&namespace,
                &committed_revision,files,self.trust.as_ref().clone(),key,writes,budget);
            let current=match decision{
                Ok(vector) if crate::native_transactions::confirms_local_publication(&vector,&parent,&transaction,&namespace,&committed_revision)=>vector,
                // On an error there may be a signed decision already. Do not
                // infer either commit or abort from an incomplete invocation.
                _=>return Ok(fallback()),
            };
            publication.vector=current;
        }
        // Beyond this point a standalone file head, or the exact common
        // vector, is already durable. Failure to reopen cannot turn that
        // outcome into a precommit error or authorize a second write.
        let reopen=||json!({"status":"committed","namespace":namespace,"revision":committed_revision,
            "published":true,"sessionState":"reopen-required"});
        self.resolved.clear();self.staged.clear();
        let cleared=(||->Result<()>{
            self.continuations.lock().map_err(|_|"E_INTERNAL: continuation storage")?.clear();
            self.leases.lock().map_err(|_|"E_INTERNAL: lease book")?.invalidate_handles()?;
            Ok(())
        })();
        if cleared.is_err(){return Ok(reopen());}
        let opened=(||->Result<Reader>{
            let opened=memory::open_reader(&self.path,Some(&committed_revision),false,&self.trust,0,budget)?;
            opened.inherit_semantic_admission(&self.source.reader)?;
            if opened.resident_bytes()? > self.available_memory()?{
                return Err("E_RESOURCE_EXHAUSTED: committed revision needs a fresh bounded session to inspect its head".into());
            }
            Ok(opened)
        })();
        let opened=match opened{Ok(opened)=>opened,Err(_)=>return Ok(reopen())};
        self.pinned_sources.insert((namespace.clone(),expected.into()),self.source.reader.clone());
        self.source=PackageSnapshot::new(Arc::new(opened));
        self.scene_cache=Default::default();self.media_cache=Default::default();self.view_state["selected"]=Value::Null;
        Ok(json!({"status":"committed","namespace":namespace,"revision":committed_revision,"published":true}))
    }
}

struct NativeEditAuthority<'a>{session:&'a NativeSession,cancel:Arc<AtomicBool>,artist_recording_measurement:bool}
impl operative::conversation::EditAuthority for NativeEditAuthority<'_>{
    fn authorize(&self,c:&operative::conversation::Change)->Result<()>{
        if self.session.signing.is_none()||c.authority!=self.session.source.namespace(){return Err("E_AUTHORITY: proposition edit owner".into());}
        let manifest=&self.session.source.reader.manifest().manifest;
        const PATH:&str="/payload/data/artist/acousticDynamics";
        if manifest.exports.contains_key("artist.acoustic-dynamics")&&c.kind=="objects"&&
            manifest.exports.get("asterion.profile").is_some_and(|root|root.object.to_string()==c.id)&&
            (c.pointer==PATH||c.pointer.strip_prefix(PATH).is_some_and(|tail|tail.starts_with('/'))||
                PATH.strip_prefix(&c.pointer).is_some_and(|tail|tail.starts_with('/'))){
            if !self.artist_recording_measurement||!["quietRelativeRms","medianRelativeRms","strongRelativeRms"].iter()
                .any(|metric|c.pointer==format!("{PATH}/{metric}")){
                return Err("E_EVIDENCE: enrolled Artist acoustic history can change only through exact independent recording learning".into())
            }
        }
        Ok(())
    }
    fn reconcile(&self,before:&Value,staged:&Value,affected:&BTreeSet<String>,required:&BTreeSet<String>,budget:&mut Budget<'_>)->Result<Value>{
        let input_memory=crate::native_program::value_bytes(before,budget.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(staged,budget.limits.memory_bytes,0)?)
            .filter(|bytes|*bytes<=budget.limits.memory_bytes/3).ok_or("E_RESOURCE_EXHAUSTED: before and staged native edit state")?;
        let mut candidate=staged.clone();let mut witnesses=Vec::new();
        let mut required=required.clone();
        for operation in before["mandatoryReconciliation"].as_array().into_iter().flatten(){required.insert(operation.as_str().ok_or("E_TYPE: mandatory reconciliation binding")?.to_owned());}
        for operation in &required {
            budget.charge(1,0)?;
            let mut limits=budget.limits.clone();limits.work=limits.work.saturating_sub(budget.work);limits.read_bytes=limits.read_bytes.saturating_sub(budget.read_bytes);
            limits.memory_bytes=limits.memory_bytes.checked_sub(input_memory).filter(|bytes|*bytes>0).ok_or("E_RESOURCE_EXHAUSTED: native reconciliation retained state")?;
            let candidate_bytes=crate::native_program::value_bytes(&candidate,budget.limits.memory_bytes,0)?;
            let witness_bytes=witnesses.iter().try_fold(1024u64,|sum,value|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(value,budget.limits.memory_bytes,0)?)
                .ok_or_else(||"E_LIMIT: retained reconciliation witnesses".into())})?;
            let affected_bytes=affected.iter().try_fold(4096u64,|sum,id|sum.checked_add(id.len()as u64+256).ok_or("E_LIMIT: affected proposition inputs"))?;
            let request_bytes=crate::native_program::value_bytes(before,budget.limits.memory_bytes,0)?.checked_add(candidate_bytes)
                .and_then(|bytes|bytes.checked_add(affected_bytes)).and_then(|bytes|bytes.checked_add(operation.len()as u64+8192)).ok_or("E_LIMIT: actual reconciliation input copy")?;
            let live=input_memory.checked_add(candidate_bytes).and_then(|bytes|bytes.checked_add(witness_bytes)).and_then(|bytes|bytes.checked_add(request_bytes))
                .ok_or("E_LIMIT: complete reconciliation live state")?;
            let _retained=self.session.reserve_external(live)?;budget.charge(request_bytes.div_ceil(32)+1,0)?;
            let request=json!({"operation":operation,"budget":limits,"inputs":{"before":before,"candidate":candidate,"affected":affected}});
            let invocation=self.session.invoke_metered(&request,budget,self.cancel.clone())?;
            let result=&invocation["result"];
            if result["complete"]!=true||result["valid"]!=true{return Err("E_PENDING: required native reconciliation witness".into());}
            // The owned K01 reconciliation acquired actual original-bound
            // content for a portable signed record, not a local preview.
            if (operation=="character.surface.reconcile-reconstructed-semantics"&&result["sourceDerivedExport"]==true)
                ||(operation=="character.surface.reconcile-inferred-reconstruction-adjustment"&&result["derivedAdjustment"]==true)
                ||(operation=="character.plate.reconcile-original-backing"&&result["originalBackedPlatePublished"]==true){
                self.session.check_output_retention(&invocation["dependencies"],"export",self.cancel.as_ref())?;
            }
            let returned=crate::native_program::value_bytes(&invocation,budget.limits.memory_bytes,0)?;
            let replacement=result.get("candidate").map(|value|crate::native_program::value_bytes(value,budget.limits.memory_bytes,0)).transpose()?.unwrap_or(0);
            let retained=returned.checked_add(replacement).and_then(|bytes|bytes.checked_add(crate::native_program::value_bytes(result,budget.limits.memory_bytes,0).ok()?))
                .ok_or("E_LIMIT: actual reconciliation result retention")?;
            let _result=self.session.reserve_external(retained)?;budget.charge(retained.div_ceil(32)+1,0)?;
            candidate=result.get("candidate").cloned().unwrap_or(candidate);witnesses.push(result.clone());
        }
        // Relations that promise canonical coherence require an owned check.
        if required.is_empty()&&before["relations"].as_array().is_some_and(|r|r.iter().any(|r|r["mandatoryCoherence"]==true||r["payload"]["mandatoryCoherence"]==true)){
            return Err("E_PENDING: coherence mechanism required for canonical edit".into());
        }
        for operation in candidate["mandatoryReconciliation"].as_array().into_iter().flatten(){required.insert(operation.as_str().ok_or("E_TYPE: staged mandatory coherence operation")?.to_owned());}
        let admission=self.session.validate_staged_behavior(before,&candidate,affected,&required,budget,self.cancel.clone())?;
        candidate["stagedBehaviorAdmission"]=admission.clone();witnesses.push(admission);
        Ok(json!({"complete":true,"snapshot":candidate,"witnesses":witnesses}))
    }
}

struct NativeRouter {
    video_spool:VideoSpoolCache,
    media_scratch:PathBuf,
    media_scratch_limit:u64,
    sources:BTreeMap<(String,String),Arc<Reader>>,root:String,root_revision:String,path:Vec<String>,now:u64,caller:String,
    trust:Arc<TrustedKeys>,leases:Arc<Mutex<operative::leases::LeaseBook>>,
    acceleration_qualifications:Arc<Value>,
    inference_scratch:Option<Arc<acquisition_storage::InferenceScratchGrant>>,
    projection_cache:Option<Arc<candidate_postings::ProjectionCache>>,
    mechanism:Option<String>,cancel:Arc<AtomicBool>,
    active_projection_source:Option<Arc<projection_head::ActiveProjectionSource>>,
    projection_cache_enabled:bool,
    projection_execution:Option<Arc<projection_execution::Execution>>,
    clips:Arc<Mutex<BTreeMap<(String,String,String,String),Value>>>,
    continuations:Arc<Mutex<BTreeMap<String,Value>>>,
    live_clock:bool,
    consumption:Arc<Mutex<ConsumptionLog>>,
    transients:BTreeMap<(String,String),TaskObjects>,
    resources:Limits,reads:Arc<operative::ReadMeter>,
    task_read:Option<Arc<operative::tasks::TaskReadBinding>>,
    mechanism_continuations:Option<Arc<mechanism_continuation::Registry>>,
    // Exists only while the host validates one owner-authorized private
    // revision. It never mutates the canonical or session clip registry.
    staged_reads:Option<Arc<staged_reads::StagedReadScope>>,
    // Installed only by an authorized host acquisition call. File arguments,
    // clips and nested unrelated invocations cannot manufacture this scope.
    acquisition_scope:Option<(String,String,String)>,
    acquisition_storage:Option<Arc<acquisition_storage::Storage>>,
    acquisition_context:Option<Arc<crate::owned_training::AcquisitionContext>>,
    embedded_library:Option<library_port::EmbeddedLibrary>,
}
#[derive(Clone)]
struct TaskObjects{records:Arc<BTreeMap<String,Value>>,buffers:Arc<BTreeMap<String,NativeBuffer>>}
/// The retained-output view is isolated from its source package. Do not
/// build a second copy of every retained record just to open one resource
/// receipt or the next result page, or fall through to source lookup.
struct RetainedOutputRecords<'a>{
    namespace:&'a str,revision:&'a str,records:&'a BTreeMap<String,Value>,
}
impl RetainedOutputRecords<'_>{
    fn admits(kind:&str)->Result<bool>{
        match kind{
            "objects"=>Ok(true),"relations"|"assertions"|"mechanisms"=>Ok(false),
            _=>Err("E_TYPE: semantic kind".into()),
        }
    }
    fn cost(id:&str,value:&Value,remaining:u64,b:&mut Budget<'_>)->Result<u64>{
        b.check()?;
        let(memory,encoded)=crate::native_program::canonical_extent(value,remaining,0)?;
        let extent=memory.checked_add(id.len() as u64).and_then(|v|v.checked_add(256)).filter(|v|*v<=remaining)
            .ok_or("E_RESOURCE_EXHAUSTED: retained output result page")?;
        b.charge(memory.div_ceil(64)+1,encoded)?;
        Ok(extent)
    }
}
impl Snapshot for RetainedOutputRecords<'_>{
    fn namespace(&self)->&str{self.namespace}
    fn revision(&self)->&str{self.revision}
    fn record(&self,kind:&str,id:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        b.charge(1,0)?;
        if !Self::admits(kind)?{return Ok(None);}
        let Some(value)=self.records.get(id)else{return Ok(None);};
        Self::cost(id,value,b.limits.memory_bytes,b)?;
        Ok(Some(value.clone()))
    }
    fn scan(&self,kind:&str,after:Option<&str>,limit:usize,b:&mut Budget<'_>)->Result<Vec<(String,Value)>>{
        use std::ops::Bound::{Excluded,Unbounded};
        b.check()?;
        if !Self::admits(kind)?{return Ok(Vec::new());}
        let mut page=Vec::new();
        let mut remaining=b.limits.memory_bytes;
        for(id,value)in self.records.range::<str,_>((after.map_or(Unbounded,Excluded),Unbounded)).take(limit){
            remaining-=Self::cost(id,value,remaining,b)?;
            page.try_reserve(1)?;
            page.push((id.clone(),value.clone()));
        }
        Ok(page)
    }
    fn related(&self,_id:&str,_role:Option<&str>,b:&mut Budget<'_>)->Result<Vec<Value>>{
        b.check()?;Ok(Vec::new())
    }
}
#[cfg(test)]
mod retained_output_query_fixtures{
    use super::*;
    #[test]
    fn small_page_and_single_get_do_not_materialize_unrequested_outputs(){
        let records=BTreeMap::from([
            ("a".into(),json!({"payload":"one"})),
            ("b".into(),json!({"payload":"two"})),
            ("c".into(),json!({"payload":"x".repeat(64*1024)})),
        ]);
        let source=RetainedOutputRecords{namespace:"asterion:neutral",revision:"test",records:&records};
        let mut limits=Limits::default();limits.memory_bytes=4096;
        let cancel=AtomicBool::new(false);let mut b=Budget::new(limits,&cancel);
        assert_eq!(source.scan("objects",Some("a"),1,&mut b).unwrap()[0].0,"b");
        assert_eq!(source.record("objects","a",&mut b).unwrap().unwrap()["payload"],"one");
        assert!(source.record("objects","c",&mut b).is_err());
        assert!(source.scan("mechanisms",None,5,&mut b).unwrap().is_empty());
        assert!(source.related("a",None,&mut b).unwrap().is_empty());
        cancel.store(true,Ordering::Release);
        assert!(source.record("objects","missing",&mut b).is_err());
    }
}
struct RuntimeSnapshot<'a>{source:&'a PackageSnapshot,transient:Option<&'a TaskObjects>}
impl Snapshot for RuntimeSnapshot<'_>{
    fn namespace(&self)->&str{self.source.namespace()}fn revision(&self)->&str{self.source.revision()}
    fn record(&self,kind:&str,id:&str,budget:&mut Budget<'_>)->Result<Option<Value>>{
        if kind=="objects"{if let Some(record)=self.transient.and_then(|objects|objects.records.get(id)){
            let bytes=crate::native_program::value_bytes(record,budget.limits.memory_bytes,0)?;budget.charge(bytes.div_ceil(64)+1,0)?;
            return Ok(Some(record.clone()));
        }}self.source.record(kind,id,budget)
    }
    fn scan(&self,kind:&str,after:Option<&str>,limit:usize,budget:&mut Budget<'_>)->Result<Vec<(String,Value)>>{self.source.scan(kind,after,limit,budget)}
    fn related(&self,id:&str,role:Option<&str>,budget:&mut Budget<'_>)->Result<Vec<Value>>{self.source.related(id,role,budget)}
}
#[derive(Default)]
struct ConsumptionLog{entries:BTreeMap<String,Value>,productions:BTreeMap<String,Value>,bytes:u64}
/// A failed foreign call consumes its admitted ceiling only if observed
/// settlement itself is unavailable. The checked path otherwise settles
/// actual work on success, error or cancellation, then releases the unused
/// reservation. Failure never grants an unmetered retry.
struct LeaseCharge {book:Arc<Mutex<operative::leases::LeaseBook>>,reservation:Option<operative::leases::Reservation>}
impl LeaseCharge {
    fn finish(&mut self,actual:u64)->Result<()>{
        if let Some(reservation)=self.reservation.as_ref(){self.book.lock().map_err(|_|"E_INTERNAL: lease accounting")?.settle(reservation.token,actual)?;}
        self.reservation=None;Ok(())
    }
}
impl Drop for LeaseCharge{
    fn drop(&mut self){if let Some(reservation)=self.reservation.take(){if let Ok(mut book)=self.book.lock(){let _=book.settle(reservation.token,reservation.maximum);}}}
}
impl NativeRouter {
    fn restrict(&mut self,limits:Limits){self.reads=Arc::new(operative::ReadMeter::new(limits.read_bytes));self.resources=limits;}
    fn retain_original_resource_consumption(&self,info:&Value,available:u64,b:&mut Budget<'_>)->Result<()>{
        // Transient production artifacts can be valid inputs to another
        // operation. Reading a derived local alias must not turn its
        // restricted original leases into unrestricted export authority.
        if info["outputRights"]["effect"]!="retain-already-computed-output"{return Ok(());}
        if !info["outputRights"]["modes"].as_array().is_some_and(|modes|modes.iter().any(|mode|mode=="local")){
            return Err("E_PERMISSION: retained original does not permit local consumption".into());
        }
        let receipts=&info["consumption"];
        let bytes=crate::native_program::value_bytes(receipts,available,0)?;
        b.charge(bytes.div_ceil(8)+1,0)?;
        {
            let book=self.leases.lock().map_err(|_|"E_INTERNAL: retained original resource authority")?;
            production::validate_retention(receipts,"local",self.observed_authority_time()?,&book)?;
        }
        let mut log=self.consumption.lock().map_err(|_|"E_INTERNAL: retained original resource consumption")?;
        for receipt in receipts.as_array().into_iter().flatten(){
            b.check()?;
            // Historical resource provenance cannot carry forward an
            // earlier request's live-head observation.
            let mut receipt=std::borrow::Cow::Borrowed(receipt);
            if receipt.get("liveProjectionHead").is_some(){
                receipt.to_mut().as_object_mut().ok_or("E_TYPE: inherited native consumption record")?.remove("liveProjectionHead");
            }
            let key=operative::digest("native-consumption",&receipt)?;
            if !log.entries.contains_key(&key){
                let size=crate::native_program::value_bytes(&receipt,available,0)?.checked_add(512)
                    .ok_or("E_LIMIT: inherited resource consumption receipt")?;
                log.bytes=log.bytes.checked_add(size).filter(|n|*n<=available/8)
                    .ok_or("E_RESOURCE_EXHAUSTED: inherited source authority retention")?;
                log.entries.insert(key,receipt.into_owned());
            }
        }
        Ok(())
    }
    fn source(&self,namespace:&str,revision:&str)->Result<&Arc<Reader>>{
        self.sources.get(&(namespace.into(),revision.into())).ok_or_else(||"E_UNAVAILABLE: exact pinned native source".into())
    }
    fn observed_authority_time(&self)->Result<u64>{
        if self.live_clock{Ok(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs())}else{Ok(self.now)}
    }
    fn foreign_lease(&self,namespace:&str,revision:&str,operation:&str,id:&str,_maximum_work:u64)->Result<operative::leases::Lease>{
        self.foreign_lease_for(&self.root,&self.root_revision,namespace,revision,operation,id)
    }
    fn foreign_policy_extent(&self,namespace:&str,revision:&str,maximum:u64)->Result<u64>{
        let source=self.source(namespace,revision)?;let owner=self.source(&self.root,&self.root_revision)?;
        if let Some(policy)=self.clips.lock().map_err(|_|"E_INTERNAL: scoped policy extent")?.get(&(self.root.clone(),self.root_revision.clone(),namespace.into(),revision.into())){
            return crate::native_program::value_bytes(policy,maximum,0);
        }
        if let Some(pin)=owner.manifest().manifest.dependencies.iter().find(|pin|pin.namespace.to_string()==namespace&&pin.revision==source.revision()){
            // Canonical dependency resolution also reencodes/verifies the
            // source's signed manifest to check its exact manifest pin. Its
            // discovery/signature payload can be larger than the clip policy.
            let directory=(source.inventory().len()as u64).checked_mul(256)
                .and_then(|bytes|bytes.checked_add(if source.inventory().is_empty(){0}else{1024})).ok_or("E_LIMIT: source locator extent")?;
            let manifest=source.resident_bytes()?.checked_sub(directory).ok_or("E_INVARIANT: source manifest ownership")?;
            return projected_bytes(&pin.policy,maximum,0)?.checked_add(manifest).filter(|bytes|*bytes<=maximum)
                .ok_or_else(||"E_RESOURCE_EXHAUSTED: exact source manifest and clip policy".into());
        }
        if let Some(scope)=&self.staged_reads{
            if let Some(extent)=scope.policy_extent(self,&self.root,&self.root_revision,namespace,revision,maximum)?{return Ok(extent);}
        }
        Err("E_PERMISSION: actual scoped foreign source policy is unavailable".into())
    }
    fn foreign_lease_for(&self,recipient:&str,recipient_revision:&str,namespace:&str,revision:&str,operation:&str,id:&str)->Result<operative::leases::Lease>{
        self.source(recipient,recipient_revision)?;
        let source=self.source(namespace,revision)?;
        let(policy,staged_query)=self.foreign_policy_resolution(recipient,recipient_revision,namespace,revision)?;
        if staged_query&&operation!="query"{return Err("E_PERMISSION: private staged read scope cannot invoke or delegate".into());}
        let chain=policy["leases"].as_array().ok_or("E_PERMISSION: authenticated lease chain missing")?;
        let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: lease lock")?;
        for signed in chain {
            let lease:operative::leases::Lease=serde_json::from_value(signed["lease"].clone())?;
            if lease.namespace!=namespace||lease.revision!=source.revision().to_string()||
                lease.epoch<self.trust.minimum_epoch.get(&source.manifest().manifest.namespace).copied().unwrap_or(0){
                return Err("E_PERMISSION: lease epoch or namespace pin".into());
            }
            if lease.parent.is_none()&&lease.issuer!=namespace{return Err("E_AUTHORITY: source owner must issue root lease".into());}
            let issuer=lease.issuer.clone();
            book.admit(lease,&signed["proof"],|body,proof|verify_statement(&self.trust,&issuer,"lease-authority",body,proof))?;
        }
        let lease_id=operative::field(&policy,"activeLease")?;
        let lease=book.authorize(lease_id,recipient,operation,self.observed_authority_time()?)?;
        if !id.is_empty(){lease.select(id,"")?;}Ok(lease)
    }
    fn foreign_policy(&self,namespace:&str,revision:&str)->Result<Value>{
        self.foreign_policy_for(&self.root,&self.root_revision,namespace,revision)
    }
    fn foreign_policy_for(&self,recipient:&str,recipient_revision:&str,namespace:&str,revision:&str)->Result<Value>{
        Ok(self.foreign_policy_resolution(recipient,recipient_revision,namespace,revision)?.0)
    }
    fn foreign_policy_resolution(&self,recipient:&str,recipient_revision:&str,namespace:&str,revision:&str)->Result<(Value,bool)>{
        let source=self.source(namespace,revision)?;
        let owner=self.source(recipient,recipient_revision)?;
        if let Some(policy)=self.clips.lock().map_err(|_|"E_INTERNAL: clip table")?.get(&(recipient.into(),recipient_revision.into(),namespace.into(),source.revision().to_string())){return Ok((policy.clone(),false));}
        if let Some(pin)=owner.manifest().manifest.dependencies.iter().find(|p|p.namespace.to_string()==namespace&&p.revision==source.revision()){
            if pin.manifest_chunk!=source.manifest().chunk_digest()?{return Err("E_INTEGRITY: dependency manifest pin".into());}
            return Ok((projection(&pin.policy)?,false));
        }
        if let Some(scope)=&self.staged_reads{
            if let Some(policy)=scope.policy(self,recipient,recipient_revision,namespace,revision)?{return Ok((policy,true));}
        }
        Err("E_PERMISSION: dependency clip pin unavailable".into())
    }
    /// Independently authorize an exact ordinary E08 likelihood application.
    /// The carrier code and its own signature cannot confer this authority:
    /// the evaluator was already separately pinned in the receiver's signed
    /// cooperation policy and must sign this exact fit and evidence cohort.
    fn verify_pregraph_fit_approval(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        const OFFER:&str="identification.approved-pregraph-group-fit";
        let carrier=&q["carrier"];
        let carrier_ns=operative::field(carrier,"namespace")?;
        let carrier_rev=operative::field(carrier,"revision")?;
        let tax_ns=operative::field(&q["taxonomy"],"namespace")?;
        let tax_rev=operative::field(&q["taxonomy"],"revision")?;
        let source=self.source(&self.root,&self.root_revision)?;
        let producer_operation=operative::field(&q["producer"],"mechanism")?;
        let export=source.manifest().manifest.exports.get(producer_operation)
            .ok_or("E_INTEGRITY: exact approved E08 producer export")?;
        if carrier["operation"]!=OFFER||carrier_ns==self.root||carrier_ns==tax_ns||
            self.root==tax_ns||q["producer"]["namespace"]!=self.root||q["producer"]["revision"]!=self.root_revision||
            source.manifest().manifest.profile!=Some(Profile::Executable(8))||
            self.mechanism.as_deref()!=Some(export.object.to_string().as_str())||
            self.source(tax_ns,tax_rev)?.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
            return Err("E_AUTHORITY: exact approved E08 consumer and independent carrier and K07 required".into());
        }

        let approval=&q["approval"];
        let body=&approval["body"];
        let proof=&approval["proof"];
        let receipt=operative::field(body,"reportDigest")?;
        for pin in [receipt,operative::field(&q,"fitRevision")?,operative::field(&q,"fitEvidenceDigest")?]{
            Digest::from_str(pin)?;
        }
        let reviewer=operative::field(&q["caseReviewer"],"namespace")?;
        NamespaceId::from_str(reviewer)?;
        Digest::from_str(operative::field(&q["caseReviewer"],"revision")?)?;
        let evaluator_ns=operative::field(&body["evaluator"],"namespace")?;
        let evaluator_rev=operative::field(&body["evaluator"],"revision")?;
        if body!=&json!({"schema":"asterion.independent-pregraph-fit-approval/1","state":"approved-after-independent-evaluation",
            "carrierNamespace":carrier_ns,"producer":q["producer"],"taxonomy":q["taxonomy"],"caseReviewer":q["caseReviewer"],
            "evaluator":{"namespace":evaluator_ns,"revision":evaluator_rev},"fitRevision":q["fitRevision"],
            "fitEvidenceDigest":q["fitEvidenceDigest"],"reportDigest":receipt})||
            [carrier_ns,tax_ns,self.root.as_str()].contains(&evaluator_ns)||
            [carrier_ns,tax_ns,self.root.as_str()].contains(&reviewer){
            return Err("E_AUTHORITY: independent approval does not attest the exact fit, scope and case reviewer".into());
        }

        let extent=self.foreign_policy_extent(carrier_ns,carrier_rev,b.limits.memory_bytes)?;
        if extent.checked_mul(12).and_then(|n|n.checked_add(65536)).is_none_or(|n|n>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: grouped fit approval authority workspace".into());
        }
        b.charge(extent.checked_mul(128).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: grouped fit approval authority work")?,0)?;
        let policy=self.foreign_policy(carrier_ns,carrier_rev)?;
        let declaration=&policy["bindings"][OFFER];
        // Enroll this evaluator in the actual clip conformance policy, not
        // inside caller-provided fit data. Its immutable source was admitted
        // and its witness signature is re-verified below.
        if declaration["evaluatorNamespace"]!=evaluator_ns||
            declaration["witness"]["evaluator_revision"]!=evaluator_rev{
            return Err("E_AUTHORITY: grouped fit approval signer is not the receiver's enrolled independent evaluator".into());
        }
        let authority_key=decode_hex::<32>(operative::field(proof,"publicKey")?)?;
        for namespace in [carrier_ns,tax_ns,self.root.as_str()]{
            let owner=NamespaceId::from_str(namespace)?;
            if self.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&authority_key)){
                return Err("E_AUTHORITY: grouped fit approval key is not independent of production and canonical authority".into());
            }
        }
        drop(policy);
        let lease=self.foreign_lease(carrier_ns,carrier_rev,"invoke","",0)?;
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: grouped fit approval lease")?.generation();
        let binding=self.bind_foreign(carrier_ns,carrier_rev,OFFER,&lease,b)?;
        // The fit report precedes the signed carrier. Do not equate its
        // hash with the later carrier-conformance observation envelope (which
        // necessarily already contains this approval).
        if carrier["lease"]!=lease.id||carrier["lease_epoch"]!=lease.epoch||carrier["generation"]!=generation||
            carrier["binding"]!=binding{
            return Err("E_AUTHORITY: grouped fit approval does not match the live independently evaluated carrier clip".into());
        }
        let statement=verify_statement(&self.trust,evaluator_ns,"independent-pregraph-fit-approval",body,proof)?;
        let book=self.leases.lock().map_err(|_|"E_INTERNAL: grouped fit approval lease")?;
        book.authorize(&lease.id,&self.root,"invoke",self.observed_authority_time()?)?;
        if book.generation()!=generation{return Err("E_REVOKED: grouped fit approval lease generation changed".into());}
        b.check()?;
        Ok(json!({"approved":true,"statementDigest":statement,"reportDigest":receipt}))
    }
    fn bind_foreign(&self,namespace:&str,revision:&str,operation:&str,lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<Value>{
        self.bind_foreign_for(&self.root,&self.root_revision,namespace,revision,operation,lease,b)
    }
    fn bind_foreign_for(&self,recipient:&str,recipient_revision:&str,namespace:&str,revision:&str,operation:&str,lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<Value>{
        let policy=self.foreign_policy_for(recipient,recipient_revision,namespace,revision)?;
        let declaration=policy["bindings"].get(operation).ok_or("E_INCOMPATIBLE: native semantic conformance binding missing")?;
        let source=self.source(namespace,revision)?;
        let export=source.manifest().manifest.exports.get(operation).ok_or("E_PERMISSION: clipped invocation must use a declared export")?;
        let snapshot=PackageSnapshot::new(source.clone());
        let record=snapshot.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: offered native mechanism")?;
        let reference=source.reference(export.contract)?;b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;
        let actual=source.get_bounded(reference.digest,b.limits.memory_bytes/8,b.cancellation())?;
        let mut offer:operative::contracts::Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
        if actual.kind!=ChunkKind::NATIVE||!offer.matches_signed_representation(&record["payload"]["contract"],&decode_projection(&actual.bytes,b.limits.memory_bytes/4)?)?{
            return Err("E_INTEGRITY: bound export contract differs from its owned mechanism".into());
        }
        if offer.owner_revision=="self"{offer.owner_revision=source.revision().to_string();}
        let required:operative::contracts::Contract=serde_json::from_value(declaration["requirement"].clone())?;
        let witness:operative::contracts::BindingWitness=serde_json::from_value(declaration["witness"].clone())?;
        let fingerprint=operative::digest("native-binding-dependencies",&json!({"source":source.revision().to_string(),"consumer":recipient_revision,
            "operation":operation,"requirement":required.fingerprint()?,"offer":offer.fingerprint()?,"leaseEpoch":lease.epoch}))?;
        operative::contracts::bind(&offer,&required,&lease.effects,&witness,&fingerprint,lease.epoch,|witness|{
            let evaluator=operative::field(declaration,"evaluatorNamespace")?;
            let evaluator_file=self.source(evaluator,&witness.evaluator_revision)?;
            if evaluator==namespace||witness.evaluator_revision!=evaluator_file.revision().to_string(){return Err("E_INCOMPATIBLE: evaluator independence or revision".into());}
            let mut body=serde_json::to_value(witness)?;body.as_object_mut().ok_or("E_INTERNAL")?.remove("signature");
            let proof:Value=serde_json::from_str(&witness.signature)?;
            verify_statement(&self.trust,evaluator,"conformance-witness",&body,&proof)?;Ok(())
        })
    }
}
// A portable E08 receives a typed unavailable result only for the exact
// whole K01 profile lookup. This is not a catch-all query/invoke exception.
fn recognition_character_profile_read(q:&Value,kind:u32,receiver:&str,active_e08:bool)->Result<bool>{
    let Some(marker)=q.get("recognitionCharacterProfile")else{return Ok(false);};
    if !active_e08||kind!=0||marker.as_bool()!=Some(true)||q["operation"]!="get"||q["kind"]!="objects"||
        q["pointer"]!=""||q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
            "recognitionCharacterProfile"|"operation"|"kind"|"pointer"|"namespace"|"revision"|"id"|
            "lease"|"lease_epoch"|"generation"|"selector"|"binding"))){
        return Err("E_PERMISSION: typed K01 availability belongs only to an active E08 exact whole-profile lookup".into());
    }
    let namespace=operative::field(q,"namespace")?;
    let owner=NamespaceId::from_str(namespace)?;
    Digest::from_str(operative::field(q,"revision")?)?;
    let object=SemanticId::from_str(operative::field(q,"id")?)?;
    if namespace==receiver||object.namespace!=owner||
        q.get("lease").is_some_and(|v|v.as_str().is_none_or(str::is_empty))||
        q.get("lease_epoch").is_some_and(|v|v.as_u64().is_none())||
        q.get("generation").is_some_and(|v|v.as_u64().is_none()){
        return Err("E_SCOPE: exact independent Character owner and native handle required".into());
    }
    Ok(true)
}
fn recognition_character_profile_state(q:&Value,state:&str)->Value{
    json!({"schema":"asterion.recognition-character-profile-source/1","state":state,
        "namespace":q["namespace"],"revision":q["revision"],"object":q["id"]})
}
fn encode_native_call_return(result:&Value,available:u64,codec:cbor::Limits,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let output=crate::native_program::value_bytes(result,available,0)?;
    let(_,encoded)=crate::native_program::canonical_extent(result,available,0)?;
    if output.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).is_none_or(|n|n>available){
        return Err("E_RESOURCE_EXHAUSTED: native return encoding scratch".into());
    }
    b.charge(output.checked_mul(4).ok_or("E_LIMIT: native wire return work")?,0)?;
    b.output(result)?;
    let bytes=cbor::encode(&native_call_value(result)?,codec)?;
    b.check()?;Ok(bytes)
}
impl operative::sandbox::NativeCalls for NativeRouter {
    fn call(&mut self,kind:u32,input:&[u8],maximum_work:u64,cancel:&AtomicBool)->Result<(Vec<u8>,u64)>{
        self.call_bounded(kind,input,maximum_work,Limits::default().memory_bytes,cancel)
    }
    fn call_bounded(&mut self,kind:u32,input:&[u8],maximum_work:u64,maximum_memory:u64,cancel:&AtomicBool)->Result<(Vec<u8>,u64)>{
        let maximum_work=maximum_work.min(self.resources.work);let maximum_memory=maximum_memory.min(self.resources.memory_bytes);
        let read_start=self.reads.used();
        let mut limits=self.resources.clone();limits.work=maximum_work;limits.memory_bytes=maximum_memory;
        let mut b=Budget::with_reads(limits,cancel,self.reads.clone());
        let mut charge=LeaseCharge{book:self.leases.clone(),reservation:None};
        let mut live_projection:Option<projection_head::HeadGuard>=None;
        let mut projected_kernel:Option<Arc<projection_execution::Execution>>=None;
        let mut pending_graph_cache:Option<(Arc<candidate_postings::ProjectionCache>,String,String)>=None;
        let outcome=(||->Result<Vec<u8>>{
        b.check()?;
        let decoding_work=(input.len()as u64).checked_mul(8).and_then(|work|work.checked_add(1)).filter(|work|*work<=maximum_work)
            .ok_or("E_RESOURCE_EXHAUSTED: native call decode work")?;
        let size=usize::try_from(maximum_memory)?;
        if input.len()>size/8{return Err("E_RESOURCE_EXHAUSTED: nested request decoding reservation".into());}
        let codec=literal_call_codec(maximum_memory)?;
        b.charge(decoding_work,0)?;
        let mut q=decode_literal_call_projection(input,maximum_memory)?;
        let decoded=crate::native_program::value_bytes(&q,maximum_memory,0)?.checked_add(input.len() as u64).ok_or("E_RESOURCE_EXHAUSTED: nested projection extent")?;
        let mut available=maximum_memory.checked_sub(decoded).filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: nested projection memory")?;
        let namespace=q["namespace"].as_str().unwrap_or(&self.root).to_owned();
        if namespace==self.root&&(q["revision"]=="self"||q.get("revision").is_none()){q["revision"]=json!(self.root_revision);}
        let revision=operative::field(&q,"revision")?.to_owned();
        b.limits.memory_bytes=available;b.limits.output_bytes=b.limits.output_bytes.min(available/4);
        let recognition_profile=if q.get("recognitionCharacterProfile").is_some(){
            let receiver=self.source(&self.root,&self.root_revision)?;
            recognition_character_profile_read(&q,kind,&self.root,self.mechanism.is_some()&&
                receiver.manifest().manifest.profile==Some(Profile::Executable(8))&&receiver.authority()==AuthorityState::Authorized)?
        }else{false};
        let source=if recognition_profile{
            let Some(source)=self.sources.get(&(namespace.clone(),revision.clone()))else{
                let status=recognition_character_profile_state(&q,"source-not-mounted");
                return encode_native_call_return(&json!({"comparisonSource":status}),available,codec,&mut b);
            };
            if source.authority()!=AuthorityState::Authorized||source.manifest().manifest.profile!=Some(Profile::Knowledge(1))||
                source.manifest().manifest.exports.get("asterion.profile").is_none_or(|export|q["id"]!=export.object.to_string()){
                return Err("E_AUTHORITY: mounted comparison source is not the exact signed K01 profile".into());
            }
            source.clone()
        }else{self.source(&namespace,&revision)?.clone()};
        if (kind!=2||q.get("revision").is_some())&&q["revision"]!=source.revision().to_string(){return Err("E_STALE: native call revision".into());}
        let foreign=if namespace!=self.root||revision!=self.root_revision{
            if kind==2{return Err("E_PERMISSION: kernels execute only the caller's owned program".into());}
            let operation=if kind==0{"query"}else{"invoke"};
            let id=if kind==0{String::new()}else{
                source.manifest().manifest.exports.get(operative::field(&q,"operation")?).map(|e|e.object.to_string())
                    .unwrap_or_else(||q["operation"].as_str().unwrap_or("").into())
            };
            let extent=self.foreign_policy_extent(&namespace,&revision,available)?;
            let peak=extent.checked_mul(12).and_then(|bytes|bytes.checked_add(65536)).ok_or("E_LIMIT: exact foreign authority admission")?;
            if peak>available{return Err("E_RESOURCE_EXHAUSTED: signed foreign policy and lease projection workspace".into());}
            // These are declared primitive work units for canonical hashing,
            // signature checks, exact policy copies and lease ancestry. They
            // are part of the caller grant, not an unmetered authority side
            // channel or an assertion of measured CPU/process cost.
            b.charge(extent.checked_mul(128).and_then(|work|work.checked_add(65536)).ok_or("E_LIMIT: actual foreign authority work")?,0)?;
            let lease=self.foreign_lease(&namespace,&revision,operation,&id,maximum_work)?;
            let retention=extent.checked_mul(4).and_then(|bytes|bytes.checked_add(16384)).ok_or("E_LIMIT: live foreign lease metadata")?;
            available=available.checked_sub(retention).filter(|bytes|*bytes>=65536).ok_or("E_RESOURCE_EXHAUSTED: admitted foreign grant and callee workspace")?;
            b.limits.memory_bytes=available;b.limits.output_bytes=b.limits.output_bytes.min(available/4);
            Some(lease)
        }else{None};
        let mut observed_generation=None;
        if let Some(lease)=&foreign{
            let operation=if kind==0{"query"}else{"invoke"};
            let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: lease accounting")?;
            let stale_generation=q.get("generation").is_some_and(|generation|generation.as_u64()!=Some(book.generation()));
            if q.get("lease").is_some_and(|id|id!=&lease.id)||q.get("lease_epoch").is_some_and(|epoch|epoch.as_u64()!=Some(lease.epoch))||
                stale_generation&&!recognition_profile{return Err("E_PERMISSION: stale native handle lease or generation".into());}
            if let Some(id)=q["id"].as_str(){
                let path=if kind==0&&q["operation"]=="get"{q["pointer"].as_str().unwrap_or("")}else{q["selector"].as_str().unwrap_or("")};
                lease.select(id,path)?;
            }
            if stale_generation{
                // The exact active lease and its selected whole object have
                // already been authenticated. Expose only stale generation,
                // not an apparent observation or a consumption receipt.
                drop(book);
                let status=recognition_character_profile_state(&q,"stale-handle-generation");
                return encode_native_call_return(&json!({"comparisonSource":status}),available,codec,&mut b);
            }
            charge.reservation=Some(book.reserve_cost(&lease.id,&self.root,operation,self.observed_authority_time()?,maximum_work)?);
            observed_generation=Some(book.generation());
        }
        let snapshot=PackageSnapshot::new(source);
        let mut result=match kind {
            0=>{
                let lease=foreign.clone().unwrap_or_else(||operative::leases::Lease{id:"native-call".into(),namespace:namespace.clone(),revision:snapshot.revision().into(),
                    caller:self.caller.clone(),purpose:"native typed query".into(),operations:["query"].into_iter().map(str::to_owned).collect(),
                    selectors:vec![operative::leases::Selector{object:"*".into(),path:String::new()}],effects:BTreeSet::new(),
                    not_before:self.now,expires:u64::MAX,cost:maximum_work,retention:BTreeSet::new(),delegate:false,epoch:0,parent:None,issuer:self.root.clone()});
                if foreign.is_some()&&q["retention"]=="export"&&!lease.retention.contains("export"){
                    return Err("E_PERMISSION: exported native source data requires actual export retention".into());
                }
                if q["operation"]=="embeddedLibraryRead"{
                    if foreign.is_some(){return Err("E_PERMISSION: the caller cannot borrow another file's embedded Library authority".into());}
                    let library=self.embedded_library.as_ref().ok_or("E_UNAVAILABLE: no local Nexus Library read capability")?;
                    library_port::query(library,&q,&mut b)?
                }else if matches!(q["operation"].as_str(),Some("taskReadArtifact"|"taskContext")){
                    if foreign.is_some(){return Err("E_PERMISSION: task-local artifact access is a separately bound input capability".into());}
                    let binding=self.task_read.as_ref().ok_or("E_PERMISSION: no task-local capability")?;
                    if q["operation"]=="taskContext"{binding.context(&mut b)?}else{binding.request(&q,&mut b)?}
                }else if q["operation"]=="recognitionApprovedPregraphFit"{
                    if foreign.is_some(){return Err("E_PERMISSION: grouped fit approval belongs to the actual local E08 receiver".into());}
                    self.verify_pregraph_fit_approval(&q,&mut b)?
                }else if q["operation"]=="recognitionSearchEmbeddingAvailable"{
                    if foreign.is_some()||snapshot.reader.manifest().manifest.profile!=Some(Profile::Executable(8)){
                        return Err("E_PERMISSION: active owned E08 producer scope required".into());
                    }
                    json!(self.projection_cache.is_some())
                }else if q["operation"]=="recognitionSearchEmbeddingOrder"{
                    let operation=operative::field(&q["producer"],"mechanism")?;
                    let export=snapshot.reader.manifest().manifest.exports.get(operation).ok_or("E_EVIDENCE: exact E08 search producer export")?;
                    if foreign.is_some()||snapshot.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||
                        q["producer"]["namespace"]!=self.root||q["producer"]["revision"]!=self.root_revision||
                        self.mechanism.as_deref()!=Some(export.object.to_string().as_str())||!operation.starts_with("produce/"){
                        return Err("E_PERMISSION: ordinary executing E08 producer scope required".into());
                    }
                    if self.projection_cache.is_some(){
                        let ns=operative::field(&q["taxonomy"],"namespace")?;
                        let rev=operative::field(&q["taxonomy"],"revision")?;
                        let tax=self.source(ns,rev)?;
                        let compare=operative::field(&q,"taxonomyOperation")?;
                        let compare_export=tax.manifest().manifest.exports.iter().find(|(name,export)|
                            (name.as_str()=="taxonomy.compare-page"||name.starts_with("taxonomy.compare-page/"))&&
                            (name.as_str()==compare||export.object.to_string()==compare)).map(|(_,export)|export)
                            .ok_or("E_EVIDENCE: exact signed K07 comparison export")?;
                        if ns==self.root||tax.authority()!=AuthorityState::Authorized||tax.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
                            return Err("E_AUTHORITY: independent signed K07 search signature source required".into());
                        }
                        let extent=self.foreign_policy_extent(ns,rev,b.limits.memory_bytes)?;
                        if extent.checked_mul(12).and_then(|n|n.checked_add(65536)).is_none_or(|peak|peak>b.limits.memory_bytes){
                            return Err("E_RESOURCE_EXHAUSTED: exact K07 search authority projection workspace".into());
                        }
                        b.charge(extent.checked_mul(128).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: actual K07 comparison authority work")?,0)?;
                        self.foreign_lease(ns,rev,"invoke",&compare_export.object.to_string(),maximum_work)?;
                    }
                    candidate_postings::embedding_order(self.projection_cache.as_deref(),&q["taxonomy"],&q["comparison"],&q["subject"],&mut b)?
                }else if q["operation"]=="recognitionProducerScope"{
                    if foreign.is_some()||snapshot.reader.manifest().manifest.profile.map(|profile|profile.to_string()).as_deref()!=Some("E08"){
                        return Err("E_PERMISSION: active owned E08 producer scope required".into());
                    }
                    let operation=operative::field(&q,"producerOperation")?;
                    if !operation.starts_with("produce/")||!snapshot.reader.manifest().manifest.exports.contains_key(operation){
                        return Err("E_PERMISSION: actual signed direct E08 production export required".into());
                    }
                    json!({"namespace":snapshot.namespace(),"revision":snapshot.revision(),"mechanism":operation})
                }else if q["operation"]=="mechanismContinuation"{
                    if foreign.is_some(){return Err("E_PERMISSION: mechanism continuation belongs only to the actual invoking owner".into());}
                    self.mechanism_continuation(&q,&mut b)?
                }else if q["operation"]=="callbackOffers"{
                    if foreign.is_some(){return Err("E_PERMISSION: callback discovery is restricted to the caller's own exports".into());}
                    self.callback_offers(&q,&mut b)?
                }else if q["operation"]=="characterGraphMatch"{self.graph_query(&snapshot,&q,&lease,&mut b)?}
                else if q["operation"]=="characterAffineEvidence"{self.affine_view_query(&snapshot,&q,&lease,&mut b)?}
                else if q["operation"]=="canonicalSeries"{
                    crate::canonical_series::query(&snapshot.reader,&q,&lease,self.now,&mut b)?
                }
                else if q["operation"]=="candidatePostings"{
                    candidate_postings::project(&snapshot,&q,&lease,self.now,self.projection_cache.as_deref(),&mut b)?
                }
                else if q["operation"]=="canonicalCatalog"{
                    crate::canonical_catalog::query(&snapshot.reader,&q,&lease,self.now,&mut b)?
                }
                else if q["operation"]=="experience"{
                    experience::query(&snapshot.reader,&q,&lease,self.now,&mut b)?
                }
                else if q["operation"]=="acquisitionCorpus"{
                    acquisition_corpus::query(&snapshot.reader,&q,&lease,self.now,&mut b)?
                }
                else if q["operation"]=="manifestMetadata"{
                    manifest_metadata::query(&snapshot.reader,&q,&lease,self.now,&mut b)?
                }
                else if q["operation"]=="characterIdentityFacts"{
                    character_identity_facts::query(&snapshot,&q,&lease,self.now,&mut b)?
                }
                else if q["operation"]=="characterAssetPair"{
                    character_identity_facts::asset_pair(&snapshot,&q,&lease,self.now,&mut b)?
                }
                else if matches!(q["operation"].as_str(),Some("readResource"|"resourceInfo"|"conditionImage"|"conditionAudio"|"conditionVideo"|"measureImageRegions"|"conditionVideoFrame"|"measureVideoFrameRegions")){
                    lease.check(snapshot.namespace(),snapshot.revision(),"query",self.now)?;
                    let id=operative::field(&q,"id")?;lease.select(id,"")?;
                    let transient=self.transients.get(&(namespace.clone(),revision.clone()));
                    let runtime=RuntimeSnapshot{source:&snapshot,transient};
                    let record=runtime.record("objects",id,&mut b)?.ok_or("E_UNAVAILABLE: clipped native resource")?;
                    let info=record.get("payload").ok_or("E_TYPE: native resource payload")?;
                    if transient.is_some_and(|objects|objects.buffers.contains_key(id)){
                        self.retain_original_resource_consumption(info,available,&mut b)?;
                    }
                    let size=info["size"].as_u64().ok_or("E_TYPE: resource size")?;
                    if q["operation"]=="resourceInfo"{json!({"info":info,"revision":snapshot.revision(),"namespace":snapshot.namespace()})}
                    else if matches!(q["operation"].as_str(),Some("conditionImage"|"conditionAudio"|"conditionVideo"|"measureImageRegions"|"conditionVideoFrame"|"measureVideoFrameRegions")){
                        // Use the identical read lease, whole-resource
                        // selector, immutable revision and native resource
                        // reader as readResource. No host paths or receiver
                        // model mutation enter this generic media projection.
                        let transient_bytes=transient.and_then(|objects|objects.buffers.get(id));
                        // Current task resource selector/lease and immutable
                        // buffer admission have already been checked above.
                        // Ordinary nativeImport produces an independent
                        // signed profile-less input package. It is not a
                        // receiver-local transient; its current foreign
                        // query lease is checked above and again at return.
                        let receiver=self.source(&self.root,&self.root_revision)?;
                        let authorized_original=snapshot.reader.authority()==AuthorityState::Authorized&&record["type"]=="native:resource"&&
                            ((namespace==self.root&&revision==self.root_revision&&transient_bytes.is_some_and(|bytes|bytes.len()==size))||
                            (foreign.is_some()&&snapshot.reader.manifest().manifest.profile.is_none()&&lease.retention.contains("local")));
                        if matches!(q["operation"].as_str(),Some("conditionVideoFrame"|"measureVideoFrameRegions"))&&
                            (!authorized_original||receiver.manifest().manifest.profile!=Some(Profile::Executable(8))||
                                receiver.authority()!=AuthorityState::Authorized){
                            return Err("E_PERMISSION: exact authorized E08 original-video observation required".into());
                        }
                        let cache=self.projection_cache.as_deref().filter(|_|authorized_original&&
                            receiver.manifest().manifest.profile==Some(Profile::Executable(8))&&
                            receiver.authority()==AuthorityState::Authorized&&
                            self.task_read.as_ref().is_some_and(|task|task.owned_by(&self.root,&self.root_revision)));
                        let key=if cache.is_some(){projection_execution::with_allowance(&mut b,|b|
                            e08_perception_cache::resource_key(&self.root,&self.root_revision,&q,info,b))?}else{None};
                        let cached=if let (Some(cache),Some(key))=(cache,key.as_deref()){
                            projection_execution::with_allowance(&mut b,|b|cache.recognition_lookup(key,b))?
                        }else{None};
                        let cached=if let Some(value)=cached.filter(|value|e08_perception_cache::valid_resource(&q,info,value)){
                            // Reopen the current actual bytes, not the old
                            // task's lease, before using an attested result.
                            // If optional replay verification cannot fit its
                            // bounded allowance, preserve the cold path.
                            let verified=projection_execution::with_allowance(&mut b,|b|{
                                if let Some(buffer)=transient_bytes{e08_perception_cache::verify_original(buffer,info,b)?;}
                                else{e08_perception_cache::verify_imported_original(info,b,|start,end,b|read_resource(&snapshot,info,start,end,b))?;}
                                Ok(Some(()))
                            })?.is_some();
                            verified.then_some(value)
                        }else{None};
                        if let Some(value)=cached{value}else{
                            let value=project_original(&snapshot,record,transient_bytes,&q,&mut b,Some((&self.media_scratch,self.media_scratch_limit,&self.video_spool)))?;
                            if let (Some(cache),Some(key))=(cache,key.as_deref()){
                                projection_execution::with_allowance(&mut b,|b|{cache.recognition_retain(key,&value,b)?;Ok(Some(()))})?;
                            }
                            value
                        }
                    }else{
                        let start=q["start"].as_u64().ok_or("E_TYPE: range start")?;let end=q["end"].as_u64().ok_or("E_TYPE: range end")?;
                        if start>end||end>size||end-start>1<<20{return Err("E_RANGE: native resource slice".into());}
                        if (end-start).checked_mul(96).is_none_or(|extent|extent>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: native resource JSON projection".into());}
                        if let Some(bytes)=transient.and_then(|objects|objects.buffers.get(id)){
                            if bytes.len()!=size{return Err("E_INTEGRITY: retained native resource extent".into());}
                            let bytes=bytes.read(start,end,&mut b)?;
                            json!({"bytes":bytes,"resource":id,"revision":snapshot.revision(),"namespace":snapshot.namespace(),"start":start,"end":end,"sha256":info["sha256"],"mime":info["mime"],"state":"retained-native-production"})
                        }else{
                        let output=read_resource(&snapshot,info,start,end,&mut b)?;
                        json!({"bytes":output,"resource":id,"revision":snapshot.revision(),"namespace":snapshot.namespace(),"start":start,"end":end,"sha256":info["sha256"],"mime":info["mime"]})
                        }
                    }
                }else{operative::query(&RuntimeSnapshot{source:&snapshot,transient:self.transients.get(&(namespace.clone(),revision.clone()))},&q,&lease,self.now,&mut b)?}
            }
            1=>{
                let operation=operative::field(&q,"operation")?;
                // File-authored expectations narrow an existing signed clip. In
                // particular, a same-shaped export of another derivative cannot
                // stand in for the pinned receiver's actual K04 requirement.
                let expected_profile=q.get("expectedProfile");
                let expected_requirement=q.get("expectedRequiredContract");
                if (expected_profile.is_some()||expected_requirement.is_some())&&foreign.is_none(){
                    return Err("E_SCOPE: a scoped derivative invocation requires independent clipped authority".into());
                }
                if let Some(expected)=expected_profile{
                    let actual=snapshot.reader.manifest().manifest.profile.ok_or("E_INCOMPATIBLE: clipped derivative profile missing")?.to_string();
                    if expected.as_str()!=Some(actual.as_str()){return Err("E_INCOMPATIBLE: signed clipped derivative profile differs from required profile".into());}
                }
                if let Some(lease)=&foreign{
                    let binding=self.bind_foreign(&namespace,&revision,operation,lease,&mut b)?;
                    if let Some(expected)=expected_requirement{
                        let extent=crate::native_program::value_bytes(expected,available/8,0)?;
                        b.charge(extent.checked_mul(8).ok_or("E_LIMIT: exact caller conformance requirement work")?,0)?;
                        let required:operative::contracts::Contract=serde_json::from_value(expected.clone())?;
                        let fingerprint=required.fingerprint()?;
                        if binding["requirement"].as_str()!=Some(fingerprint.as_str()){
                            return Err("E_INCOMPATIBLE: actual lease conformance differs from required receiver contract".into());
                        }
                    }
                }
                // Source-owned typed cooperation may additionally require one
                // exact public contract, rather than merely any callable
                // mechanism with similarly named fields. The assertion never
                // grants authority; the existing lease/binding check precedes it.
                if let Some(expected)=q.get("expectedContract"){
                    let expected=expected.as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: expected native contract identity")?;
                    let export=snapshot.reader.manifest().manifest.exports.get(operation).ok_or("E_PERMISSION: typed cooperation requires a declared export")?;
                    let mechanism=snapshot.record("mechanisms",&export.object.to_string(),&mut b)?.ok_or("E_INTEGRITY: typed cooperation mechanism")?;
                    if mechanism["payload"]["contract"]["id"].as_str()!=Some(expected){
                        return Err("E_INCOMPATIBLE: actual source contract differs from the selected native cooperation contract".into());
                    }
                }
                // This is a separate host-observed live head status, never a
                // replacement for the existing clipped invocation authority.
                if foreign.is_some()&&operation==projection_head::PROJECTOR{
                    if let Some(active)=self.active_projection_source.as_deref(){
                        let receiver=self.source(&self.root,&self.root_revision)?;
                        if receiver.manifest().manifest.profile==Some(Profile::Executable(4))&&active.owns(&snapshot){
                            let export=snapshot.reader.manifest().manifest.exports.get(operation)
                                .ok_or("E_INTEGRITY: exact leased projection export")?;
                            let mechanism=snapshot.record("mechanisms",&export.object.to_string(),&mut b)?
                                .ok_or("E_INTEGRITY: exact leased projection mechanism")?;
                            if mechanism["payload"]["contract"]["id"]==projection_head::CONTRACT{
                                live_projection=active.try_current(&snapshot,&self.trust,&mut b)?;
                            }
                            if let Some(head)=&live_projection{
                                available=available.checked_sub(head.resident_bytes()?).filter(|n|*n>=65536)
                                    .ok_or("E_RESOURCE_EXHAUSTED: active head guard and ordinary native invocation")?;
                                b.limits.memory_bytes=available;b.limits.output_bytes=b.limits.output_bytes.min(available/4);
                            }
                        }
                    }
                }
                if self.projection_cache_enabled{
                    if let (Some(head),Some(lease))=(&live_projection,&foreign){
                        projected_kernel=projection_execution::with_allowance(&mut b,|b|
                            projection_execution::Execution::select(self,&snapshot,head,lease,&q["inputs"],b))?;
                    }
                }
                if projected_kernel.is_some(){
                    available=available.checked_sub(256<<10).filter(|n|*n>=65536)
                        .ok_or("E_RESOURCE_EXHAUSTED: exact live projector retained kernel workspace")?;
                    b.limits.memory_bytes=available;b.limits.output_bytes=b.limits.output_bytes.min(available/4);
                }
                // Exact graph proof reuse is limited to the currently
                // bound read-only K01 export in an authenticated E08 task.
                // All lease, contract and live generation checks outside
                // this block still run, even for an attested result.
                let graph_cache=self.projection_cache.clone().filter(|_|projected_kernel.is_none()&&
                    foreign.as_ref().is_some_and(|lease|lease.retention.contains("local"))&&
                    snapshot.reader.authority()==AuthorityState::Authorized&&
                    self.acceleration_qualifications.is_null()&&
                    self.task_read.as_ref().is_some_and(|task|task.owned_by(&self.root,&self.root_revision))&&
                    self.source(&self.root,&self.root_revision).is_ok_and(|receiver|receiver.authority()==AuthorityState::Authorized&&
                        receiver.manifest().manifest.profile==Some(Profile::Executable(8))));
                let graph_key=if graph_cache.is_some(){projection_execution::with_allowance(&mut b,|b|
                    e08_perception_cache::character_graph_key(&self.root,&self.root_revision,&snapshot,operation,&q,b))?}else{None};
                let cached=if let (Some(cache),Some(key))=(graph_cache.as_deref(),graph_key.as_deref()){
                    projection_execution::with_allowance(&mut b,|b|cache.recognition_lookup(key,b))?
                }else{None};
                let cached=cached.and_then(|value|snapshot.reader.manifest().manifest.exports.get(operation)
                    .and_then(|export|e08_perception_cache::reopen_character_graph(value,&namespace,&revision,&export.object.to_string(),b.work)));
                if let Some(mut invocation)=cached{
                    // Keep the actual current task lineage, never the old
                    // invocation's lease or historical production log.
                    let log=self.consumption.lock().map_err(|_|"E_INTERNAL: current graph replay lineage")?;
                    invocation["productions"]=json!(log.productions.values().collect::<Vec<_>>());
                    invocation
                }else{
                    let work=maximum_work.saturating_sub(b.work);
                    let previous=std::mem::replace(&mut self.projection_execution,projected_kernel.clone());
                    let invocation=self.invoke_metered_work(&namespace,&revision,operative::field(&q,"operation")?,&q["inputs"],q.get("seed"),
                        self.cancel.clone(),work,available,&mut b);
                    self.projection_execution=previous;
                    let invocation=invocation?;
                    if let Some(projected)=&projected_kernel{projected.wrapper_result(&invocation["result"])?;}
                    if let (Some(cache),Some(key))=(graph_cache.as_ref(),graph_key.as_deref()){
                        if e08_perception_cache::valid_character_graph(&invocation["result"],&revision){
                            // Only a small pending key crosses result encoding.
                            // The actual settled reply supplies the compact
                            // proof afterwards, not an extra live graph clone.
                            pending_graph_cache=Some((cache.clone(),key.to_owned(),revision.clone()));
                        }
                    }
                    invocation
                }
            },
            2=>{
                let mechanism_id=self.mechanism.clone().ok_or("E_CONTEXT: invoking mechanism")?;
                if q["kernel"]=="native.program"{
                    let mechanism=snapshot.record("mechanisms",&mechanism_id,&mut b)?.ok_or("E_INCOMPLETE: invoking mechanism")?;
                    let program_id=operative::field(&mechanism["payload"],"program")?;
                    if q["program"]!=program_id{return Err("E_PERMISSION: substitution of owned symbolic program".into());}
                    let record=snapshot.record("objects",program_id,&mut b)?.ok_or("E_INCOMPLETE: owned symbolic program")?;
                    let program=record.get("payload").ok_or("E_TYPE: symbolic program body")?;
                    let execution=self.projection_execution.clone();
                    let eligible=if let Some(execution)=&execution{
                        projection_execution::with_allowance(&mut b,|b|
                            Ok(Some(execution.matches_kernel(self,&mechanism_id,program,&q["inputs"],b)?)))?.unwrap_or(false)
                    }else{false};
                    let cached=if let Some(execution)=execution.as_ref().filter(|_|eligible){
                        projection_execution::with_allowance(&mut b,|b|execution.lookup(b))?
                    }else{None};
                    if let Some(cached)=cached{b.output(&cached)?;cached}else{
                        let live_cancel=self.cancel.clone();
                        let mut nested=|kind:u32,input:&Value,maximum:u64,memory:u64|->Result<(Value,u64)>{
                            self.call_value_bounded(kind,input,maximum,memory,&live_cancel)
                        };
                        let value=crate::native_program::execute(program,&q["inputs"],&mut b,&mut nested)?;
                        if let Some(execution)=execution.as_ref().filter(|_|eligible){execution.cold(&value,&mut b)?;}
                        value
                    }
                }else{
                    let acquisition=self.acquisition_scope.as_ref().is_some_and(|(namespace,revision,mechanism)|
                        namespace==&self.root&&revision==&self.root_revision&&mechanism==&mechanism_id);
                    let storage=if acquisition{self.acquisition_storage.as_deref().map(|storage|storage as &dyn crate::owned_training::CheckpointStorage)}else{None};
                    let context=if acquisition{self.acquisition_context.as_deref()}else{None};
                    let cache=self.projection_cache.as_deref().filter(|_|!acquisition&&self.acceleration_qualifications.is_null()&&
                        snapshot.reader.authority()==AuthorityState::Authorized&&snapshot.reader.manifest().manifest.profile==Some(Profile::Executable(8))&&
                        self.task_read.as_ref().is_some_and(|task|task.owned_by(&self.root,&self.root_revision)));
                    let key=if cache.is_some(){projection_execution::with_allowance(&mut b,|b|
                        e08_perception_cache::graph_key(&snapshot,&mechanism_id,&q,b))?}else{None};
                    let cached=if let (Some(cache),Some(key))=(cache,key.as_deref()){
                        projection_execution::with_allowance(&mut b,|b|cache.recognition_lookup(key,b))?
                    }else{None};
                    if let Some(value)=cached.filter(e08_perception_cache::valid_graph){
                        e08_perception_cache::graph_replay(value,b.work)
                    }else{
                        let value=crate::native_kernels::request(&q,&snapshot,&mechanism_id,&mut b,acquisition,storage,context,self.task_read.as_deref(),&self.acceleration_qualifications,self.inference_scratch.as_deref(),&self.trust,self.observed_authority_time()?)?;
                        if let (Some(cache),Some(key))=(cache,key.as_deref()){
                            if e08_perception_cache::valid_graph(&value){
                                projection_execution::with_allowance(&mut b,|b|{cache.recognition_retain(key,&value,b)?;Ok(Some(()))})?;
                            }
                        }
                        value
                    }
                }
            },
            _=>return Err("E_PERMISSION: native call kind".into()),
        };
        if let Some(lease)=&foreign{
            let operation=if kind==0{"query"}else{"invoke"};
            let book=self.leases.lock().map_err(|_|"E_INTERNAL: lease accounting")?;
            book.authorize(&lease.id,&self.root,operation,self.observed_authority_time()?)?;
            if observed_generation!=Some(book.generation()){return Err("E_PERMISSION: native task handle generation changed before result promotion".into());}
            let mut receipt=json!({"namespace":lease.namespace,"revision":lease.revision,"caller":self.root,"consumerRevision":self.root_revision,"lease":lease.id,"lease_epoch":lease.epoch,
                "generation":book.generation(),"leaseOperation":operation,"operation":q["operation"],"object":q["id"],"selector":q["pointer"],
                "retention":lease.retention,"consistency":"historically_verified"});
            drop(book);
            if let Some(head)=&live_projection{receipt["liveProjectionHead"]=head.observation();}
            if let Some(kernel)=&projected_kernel{
                if let Some(warm)=kernel.warm_witness(&mut b)?{
                    receipt["liveProjectionHead"]["retainedSymbolicResult"]=json!(true);
                    receipt["liveProjectionHead"]["retainedProjection"]=warm;
                }
            }
            let key=operative::digest("native-consumption",&receipt)?;
            let mut log=self.consumption.lock().map_err(|_|"E_INTERNAL: native consumption receipt")?;
            if !log.entries.contains_key(&key){
                let bytes=crate::native_program::value_bytes(&receipt,available,0)?.checked_add(512).ok_or("E_LIMIT: dependency receipt memory")?;
                log.bytes=log.bytes.checked_add(bytes).filter(|n|*n<=available/8).ok_or("E_RESOURCE_EXHAUSTED: dependency receipt retention")?;
                log.entries.insert(key,receipt);
            }
            if kind==1{result["dependencies"]=json!(log.entries.values().collect::<Vec<_>>());}
        }
        // Metering observations belong to the host execution receipt. A
        // file-owned query receives the same native facts on cold/warm reads;
        // it cannot branch on disposable index-cache accounting counters.
        if kind==0{if let Some(object)=result.as_object_mut(){object.remove("budget");}}
        if recognition_profile{
            let object=result.as_object_mut().ok_or("E_INTEGRITY: actual K01 profile response envelope")?;
            if object.insert("comparisonSource".into(),recognition_character_profile_state(&q,"available")).is_some(){
                return Err("E_INTEGRITY: duplicate typed comparison source observation".into());
            }
        }
        encode_native_call_return(&result,available,codec,&mut b)
        })();
        // Keep the reservation through policy/receipt validation. Reconcile
        // admitted lease spend even when decoding, execution, revocation or
        // result promotion returned an error; no result is released on error.
        let settled=charge.finish(b.work);
        let mut outcome=match outcome{Ok(bytes)=>settled.map(|()|bytes),Err(error)=>match settled{Ok(())=>Err(error),Err(error)=>Err(error)}};
        if outcome.is_ok(){
            if let Some((cache,key,revision))=pending_graph_cache.take(){
                // Prior live computation, current lease generation and
                // exact result return all succeeded; only now retain it.
                let bytes=outcome.as_ref().expect("verified native graph result");
                if let Err(error)=projection_execution::with_allowance(&mut b,|b|{
                    if bytes.len()as u64>b.limits.memory_bytes/8{return Ok(None);}
                    b.charge((bytes.len()as u64).checked_mul(8).ok_or("E_LIMIT: settled graph proof decoding work")?,0)?;
                    let actual=decode_literal_call_projection(bytes,b.limits.memory_bytes/2)?;
                    if let Some(value)=e08_perception_cache::retain_character_graph(&actual,&revision)?{
                        cache.recognition_retain(&key,&value,b)?;
                    }
                    Ok(Some(()))
                }){outcome=Err(error);}
            }
            if let Some(kernel)=&projected_kernel{
                // The ordinary foreign result and lease have already
                // succeeded. Optional durable bookkeeping is host work, not
                // another use or extension of the foreign lease allowance.
                if let Err(error)=projection_execution::with_allowance(&mut b,|b|{kernel.settled(b)?;Ok(Some(()))}){
                    outcome=Err(error);
                }
            }
        }
        outcome.map(|bytes|(bytes,b.work)).map_err(|error|
            operative::sandbox::with_failed_work(error,b.work,self.reads.used().saturating_sub(read_start)))
    }
}

#[cfg(test)]
mod authored_recognition_character_profile_scope{
    use super::*;
    #[test]fn unavailable_observation_is_only_an_active_exact_e08_k01_profile_read(){
        let receiver="bb18d9ac-df1d-4473-99dc-2b49e0247c66";
        let owner="92b24d28-f821-4a14-8df9-7aea5b2de1fc";
        let object=format!("{owner}:b22d8e05-1c71-4040-8354-8e74397879dc");
        let mut q=json!({"recognitionCharacterProfile":true,"operation":"get","kind":"objects","pointer":"",
            "namespace":owner,"revision":"a".repeat(64),"id":object,"lease":"approved","lease_epoch":1,"generation":2});
        assert!(recognition_character_profile_read(&q,0,receiver,true).unwrap());
        assert!(recognition_character_profile_read(&q,1,receiver,true).is_err());
        assert!(recognition_character_profile_read(&q,0,receiver,false).is_err());
        assert!(recognition_character_profile_read(&q,0,owner,true).is_err());
        let unavailable=recognition_character_profile_state(&q,"source-not-mounted");
        assert_eq!(unavailable["object"],q["id"]);
        assert_eq!(unavailable["revision"],q["revision"]);
        assert!(unavailable.get("records").is_none());
        q["pointer"]=json!("/payload");
        assert!(recognition_character_profile_read(&q,0,receiver,true).is_err());
        q["pointer"]=json!("");
        q["lease_epoch"]=json!("1");
        assert!(recognition_character_profile_read(&q,0,receiver,true).is_err());
    }
}


#[cfg(test)]
mod literal_call_tests{
    use super::*;
    #[test]fn full_image_wire_is_limited_by_actual_memory_not_the_file_decoder_item_count()->Result<()>{
        let count=4*512*512;
        let image=cbor::Value::Array((0..count).map(|i|cbor::Value::float((i%255)as f64/256.)).collect());
        assert!(cbor::encode(&image,Default::default()).is_err());
        let raw=cbor::encode(&image,literal_call_codec(256<<20)?)?;
        assert_eq!(decode_literal_call_projection(&raw,256<<20)?.as_array().unwrap().len(),count);
        assert!(decode_literal_call_projection(&raw,8<<20).is_err());
        assert!(decode_projection(&raw,256<<20).is_err());Ok(())
    }

    #[test]fn exact_literal_utf8_is_wire_only_and_keeps_canonical_records_unchanged()->Result<()>{
        let literal=json!({"text":"Áda 雪","nested":["é",{"nativeBytes":[0,1,255]}]});
        assert!(native_value(&literal).is_err());
        let wire=native_call_value(&literal)?;
        let bytes=cbor::encode(&wire,Default::default())?;
        assert_eq!(decode_literal_call_projection(&bytes,1<<20)?,literal);
        assert_ne!(decode_projection(&bytes,1<<20)?,literal);
        let canonical=json!({"text":"Áda 雪"});
        assert_eq!(native_call_value(&canonical)?,native_value(&canonical)?);
        let malformed=cbor::encode(&cbor::Value::Tag(LITERAL_UTF8_CALL_TAG,Box::new(cbor::Value::Bytes(vec![255]))),Default::default())?;
        assert!(decode_literal_call_projection(&malformed,1<<20).is_err());
        assert!(native_call_value(&json!({"nativeTag":LITERAL_UTF8_CALL_TAG,"value":{"nativeBytes":[65]}})).is_err());
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        assert!(contains_noncanonical_literal(&literal,&mut b)?);
        assert!(!contains_noncanonical_literal(&canonical,&mut b)?);
        let (__,extent)=crate::native_program::canonical_extent(&literal,1<<20,0)?;
        assert!(extent>=serde_json::to_vec(&literal)?.len()as u64);
        Ok(())
    }
}
