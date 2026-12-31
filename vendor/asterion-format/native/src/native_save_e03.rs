//! Explicit owner-only publication of an actual locally retained E03 scene.
//! The same native staging and append writer build both candidate and commit;
//! conventional GLB bytes are streamed from the verified, live artifact.
//! A measured native optical scene survives independently, with no invented GLB.
use super::*;
use sha2::{Digest as HashDigest,Sha256};
const PAGE:u64=1<<20;
#[derive(Clone,Copy,PartialEq,Eq)]
enum ConventionalAuthority{Local,CalibratedStereo,DirectCharacter,CalibratedSheet}
impl ConventionalAuthority{
    fn foreign(self)->Option<&'static str>{
        match self{
            Self::Local=>None,Self::CalibratedStereo=>Some("independently-observed-calibrated-original-stereo"),
            Self::DirectCharacter=>Some("explicitly-shareable-direct-signed-k01-editable-scene"),
            Self::CalibratedSheet=>Some("independently-observed-calibrated-original-portable-sheet"),
        }
    }
}

/// An independently inspectable native mesh deliberately has no primary
/// media resource. Its single conventional alternate is still saveable.
/// Never confuse that alternate with the native viewport's authority.
fn conventional_glb_export(result:&Value)->Result<&Value>{
    let export=result["exports"].as_array().filter(|rows|rows.len()==1).and_then(|rows|rows.first())
        .filter(|row|row["format"]=="glb"&&row["resource"].as_str().is_some_and(|s|!s.is_empty()))
        .ok_or("E_EVIDENCE: exact single retained producer GLB export")?;
    if result.get("resource").is_some_and(|value|!value.is_null()&&*value!=export["resource"]){
        return Err("E_INTEGRITY: primary mesh resource and conventional alternate disagree".into());
    }
    if result["resource"].is_null()&&result["nativeStateRetained"]!=true{
        return Err("E_EVIDENCE: missing native primary media requires actual retained editable scene state".into());
    }
    Ok(export)
}

fn retire_unselected_character_view_offer(value:&mut Value){
    for pointer in ["/nativeCharacterSource","/asset/nativeCharacterSource","/surfaceSourceAsset/nativeCharacterSource"]{
        if let Some(record)=value.pointer_mut(pointer).and_then(Value::as_object_mut){
            if record.get("defaultConventionalDiffuseView").is_some_and(|v|!v.is_null()){
                record.remove("defaultConventionalDiffuseView");
            }
        }
    }
}

fn compatible_retained_root(value:&Value,depth:usize,b:&mut Budget<'_>)->Result<()>{
    if depth>64{return Err("E_LIMIT: deeply nested provenance in retained E03 scene".into());}
    b.charge(1,0)?;
    match value{
        Value::Object(map)=>{
            if map.get("lease").is_some_and(|v|!v.is_null())&&
                (map.contains_key("lease_epoch")||map.contains_key("generation")){
                return Err("E_PERMISSION: a durable E03 Character scene cannot contain a live source capability handle".into());
            }
            for nested in map.values(){compatible_retained_root(nested,depth+1,b)?;}
        },
        Value::Array(rows)=>for nested in rows{compatible_retained_root(nested,depth+1,b)?;},
        _=>{},
    }
    Ok(())
}

enum MeasuredOptic{Absorption,AffineAbsorption,DirectionalConductor,IdealMirror,DielectricSlab,ParticipatingMedium}

fn save_id(owner:NamespaceId,origin:&str,role:&str)->SemanticId{
    let hash=Digest::domain(b"ordinary-e03-saved-scene-id/v1",format!("{origin}\0{role}").as_bytes());
    let mut local=[0u8;16];local.copy_from_slice(&hash.0[..16]);
    local[6]=(local[6]&15)|0x40;local[8]=(local[8]&63)|0x80;
    SemanticId{namespace:owner,local}
}
fn record(owner:&str,id:&str,kind:&str,payload:Value)->Value{
    json!({"id":id,"kind":"Object","type":kind,"authority":owner,"payload":payload})
}

fn append_laboratory_result(content:&mut Value,id:&str,b:&mut Budget<'_>)->Result<()>{
    let map=content.as_object_mut().ok_or("E_TYPE: actual staged E03 Laboratory content")?;
    let results=map.entry("executable.results").or_insert(Value::Array(Vec::new()));
    if results.is_string(){let prior=results.take();*results=Value::Array(vec![prior]);}
    if results.is_null(){*results=Value::Array(Vec::new());}
    let list=results.as_array_mut().ok_or("E_TYPE: actual staged E03 Laboratory result list")?;
    // The staged document and writer already reserve their exact memory
    // and output extents. A historical result count is not a storage limit.
    // Charge every existing identity before changing the retained list.
    for prior in list.iter(){
        b.charge(1,0)?;
        if prior.as_str().or_else(||prior["id"].as_str())==Some(id){
            return Err("E_CONFLICT: signed Laboratory already names this exact native result".into());
        }
    }
    b.charge(1,0)?;
    if (std::mem::size_of::<Value>() as u64).checked_add(u64::try_from(id.len())?)
        .is_none_or(|bytes|bytes>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: appended E03 Laboratory identity memory".into());
    }
    list.try_reserve_exact(1)?;list.push(Value::String(id.to_owned()));Ok(())
}

impl NativeSession{
    /// Recognition is narrowed to this actual signed producer and the matching
    /// retained original observation. A general "unavailable" export flag
    /// cannot authorize publication of an arbitrary generated record.
    fn measured_native_e03<'a>(&'a self,id:&str,result:&Value)->Result<(&'a Value,&'a Value,MeasuredOptic)>{
        self.retained_output_right(id,result,"local")?;
        self.retained_output_right(id,result,"share")?;
        let old=operative::field(result,"construction")?;
        let construction=self.generated.get(old).ok_or("E_REFERENT: actual measured E03 construction")?;
        let payload=&construction["payload"];let asset=&payload["asset"];
        let producer=operative::field(payload,"surfaceProducer")?;
        self.retained_output_right(old,payload,"local")?;
        self.retained_output_right(old,payload,"share")?;
        if !self.source.reader.manifest().manifest.exports.contains_key(producer)||
            construction["type"]!="owned:E03-construction"||asset["lengthUnit"]!="m"||
            asset["components"].as_array().is_none_or(Vec::is_empty)||
            result["consumption"]!=payload["consumption"]||
            result["outputRights"]["originRevision"]!=self.source.revision()||
            payload["outputRights"]["originRevision"]!=self.source.revision()||
            result["conventionalExportAvailable"]!=false||result.get("resource").is_some()||
            result.get("exports").is_some()||payload["conventionalExport"]["state"]!="unavailable"{
            return Err("E_EVIDENCE: exact independently observed native E03 optic construction and origin".into());
        }
        if producer.strip_prefix("produce/measured-varying-absorption/").is_some_and(|label|!label.is_empty()){
            let proof=&payload["measuredNativeAffineAbsorption"];
            if proof!=&asset["extras"]["asterionMeasuredAffineAbsorption"]||
                proof["schema"]!="asterion.observed-native-affine-absorption/1"||proof["worldChordMomentRank"]!=4||
                proof["worldAnchoredMeasuredField"]!=true||proof["heldoutUsedForFitting"]!=false||
                proof["sealedReopenDigest"].as_str().is_none_or(|s|s.len()!=64)||
                proof["retainedHeldoutRayWitnesses"].as_array().is_none_or(Vec::is_empty)||
                payload["conventionalExport"]["reason"]!="not-claimed-for-spatially-affine-world-chord-length"{
                return Err("E_EVIDENCE: exact world-anchored native affine optical law and independent original rays".into());
            }
            return Ok((payload,asset,MeasuredOptic::AffineAbsorption));
        }
        if producer.strip_prefix("produce/measured-participating-medium/").is_some_and(|label|!label.is_empty()){
            let proof=&payload["measuredNativeScattering"];
            if proof!=&asset["extras"]["asterionMeasuredScattering"]||
                proof["schema"]!="asterion.observed-native-homogeneous-single-scattering/1"||proof["actualCameraTransportVerified"]!=true||
                proof["heldoutUsedForFitting"]!=false||proof["sealedReplayDigest"].as_str().is_none_or(|s|s.len()!=64)||
                proof["originalWitnesses"].as_array().is_none_or(|v|!(3..=64).contains(&v.len()))||
                payload["conventionalExport"]["reason"]!="not-claimed-for-native-participating-medium-source-radiance"{
                return Err("E_EVIDENCE: exact sealed native single-scattering material and independently observed original radiometry".into());
            }
            return Ok((payload,asset,MeasuredOptic::ParticipatingMedium));
        }
        if producer.strip_prefix("produce/measured-dielectric-slab/").is_some_and(|label|!label.is_empty()){
            let proof=&payload["measuredNativeDielectricSlab"];
            if proof!=&asset["extras"]["asterionMeasuredDielectricSlab"]||
                proof["schema"]!="asterion.observed-native-parallel-dielectric-slab/1"||proof["actualCameraTransportVerified"]!=true||
                proof["heldoutUsedForFitting"]!=false||proof["sealedReplayDigest"].as_str().is_none_or(|s|s.len()!=64)||
                proof["originalWitnesses"].as_array().is_none_or(|v|!(3..=64).contains(&v.len()))||
                payload["conventionalExport"]["reason"]!="not-claimed-for-native-angular-dielectric-transmission"{
                return Err("E_EVIDENCE: exact sealed metered native dielectric and original camera transmission evidence".into());
            }
            return Ok((payload,asset,MeasuredOptic::DielectricSlab));
        }
        if producer.strip_prefix("produce/measured-ideal-mirror/").is_some_and(|label|!label.is_empty()){
            let proof=&payload["measuredNativeIdealMirror"];
            if proof!=&asset["extras"]["asterionMeasuredIdealMirror"]||
                proof["schema"]!="asterion.observed-native-ideal-mirror/1"||proof["actualReflectedRayUsedByRenderer"]!=true||
                proof["heldoutUsedForFitting"]!=false||
                proof["sealedReplayDigest"].as_str().is_none_or(|s|s.len()!=64)||
                proof["worldSurfaceSha256"].as_str().is_none_or(|s|s.len()!=64)||
                proof["retainedMeteringWitnesses"].as_array().is_none_or(|v|!(3..=64).contains(&v.len()))||
                payload["conventionalExport"]["reason"]!="not-claimed-for-native-delta-reflection"{
                return Err("E_EVIDENCE: exact sealed measured ideal mirror and independently held-out metering witnesses".into());
            }
            return Ok((payload,asset,MeasuredOptic::IdealMirror));
        }
        if producer.strip_prefix("produce/measured-uv-conductor/").is_some_and(|label|!label.is_empty()){
            let proof=&payload["measuredNativeDirectionalConductor"];
            if proof!=&asset["extras"]["asterionMeasuredDirectionalConductor"]||
                proof["schema"]!="asterion.observed-native-directional-conductor/1"||
                proof["nativeRenderedOriginalRadianceVerified"]!=true||proof["heldoutUsedForFitting"]!=false||
                proof["sealedReplayDigest"].as_str().is_none_or(|s|s.len()!=64)||
                proof["observations"].as_array().is_none_or(|v|!(4..=32).contains(&v.len()))||
                payload["conventionalExport"]["reason"]!="not-claimed-for-native-uv-conductor-law"{
                return Err("E_EVIDENCE: exact sealed native conductor, not a portable approximation".into());
            }
            return Ok((payload,asset,MeasuredOptic::DirectionalConductor));
        }
        let proof=&payload["measuredNativeAbsorption"];
        if !producer.strip_prefix("produce/measured-transparent-material/").is_some_and(|label|!label.is_empty())||
            payload["conventionalExport"]["reason"]!="not-claimed-for-variable-world-chord-length"||
            proof["schema"]!="asterion.observed-native-homogeneous-absorption/1"||
            proof!=&asset["extras"]["asterionMeasuredAbsorption"]||
            proof["heldoutUsedForFitting"]!=false||proof["exactGeometryPathUsedByRenderer"]!=true||
            proof["fitOriginals"].as_array().is_none_or(|v|v.len()<2)||
            proof["heldoutOriginals"].as_array().is_none_or(Vec::is_empty)||
            proof["retainedOriginals"].as_array().is_none_or(|v|v.len()<3)||
            proof["actualWorldBoundarySha256"].as_str().is_none_or(|v|v.len()!=64)||
            proof["acquisitionPolicy"].is_null()||proof["policyFromOriginals"].as_bool().is_none()||
            result["nativeOpticalInspection"]["lighting"]!=proof["renderLighting"]||
            result["nativeOpticalInspection"]["measuredShell"]!=proof["component"]{
            return Err("E_EVIDENCE: exact independently observed native E03 absorption construction is required".into());
        }
        Ok((payload,asset,MeasuredOptic::Absorption))
    }

    /// Reopen only named ordinary foreign-derived authorities with exact
    /// independent conventional readback and *current* persistence grants.
    /// A signed producer name, a historic source pin, or a portable preview
    /// can never confer authority to seal a broader editable scene.
    fn admit_conventional_save(&self,id:&str,result:&Value,construction:&str,payload:&Value,
        resource:&str,artifact:&Value,cancel:&AtomicBool)->Result<ConventionalAuthority>{
        let consumption=result["consumption"].as_array().ok_or("E_EVIDENCE: exact E03 source consumption receipts")?;
        if payload["consumption"]!=result["consumption"]||artifact["consumption"]!=result["consumption"]{
            return Err("E_EVIDENCE: one exact source scope for saved native geometry and conventional artifact".into());
        }
        let producer=operative::field(payload,"surfaceProducer")?;
        let is_character=producer.strip_prefix("produce/from-character/").is_some_and(|label|!label.is_empty());
        let is_sheet=producer.strip_prefix("produce/measured-portable-sheet/").is_some_and(|label|!label.is_empty());
        if is_sheet{
            let proof=&payload["exportVerification"];
            let asset=&payload["asset"];
            if proof!=&asset["extras"]["asterionMeasuredPortableSheet"]||
                proof["state"]!="verified-structure"||proof["sourceSha256"]!=artifact["sha256"]||
                proof["sameWorldTriangles"]!=true||proof["sameStandardUnlitBlend"]!=true||
                proof["heldoutUsedForFitting"]!=false||
                proof["actualWorldBoundarySha256"].as_str().is_none_or(|v|v.len()!=64)||
                proof["retainedOriginals"].as_array().is_none_or(|v|v.len()<3)||
                proof["observedOriginals"].as_array().is_none_or(|v|v.len()!=proof["retainedOriginals"].as_array().map_or(0,Vec::len))||
                asset.as_object().is_none_or(|fields|fields.iter().any(|(name,value)|result.get(name)!=Some(value))){
                return Err("E_EVIDENCE: exact native measured sheet and its calibrated conventional observations must be retained".into());
            }
        }
        if consumption.is_empty(){
            if is_character{return Err("E_EVIDENCE: ordinary direct Character retention needs its original live K01 consumption".into());}
            return Ok(ConventionalAuthority::Local);
        }
        if result["outputRights"]["originRevision"]!=self.source.revision()||payload["outputRights"]["originRevision"]!=self.source.revision(){
            return Err("E_STALE: exact source-derived result revision must remain live before publication".into());
        }
        let authority=if is_character{
            let proof=&payload["exportVerification"];
            let pin=&payload["nativeCharacterSource"];
            let ns=operative::field(pin,"namespace")?;let revision=operative::field(pin,"revision")?;
            let operation=operative::field(pin,"providerOperation")?;
            let exact_hex=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()));
            if ns==self.source.namespace()||revision=="self"||!operation.starts_with("character.surface.read-")||
                pin["object"].as_str().is_none_or(str::is_empty)||
                !exact_hex(&pin["candidateDigest"])||!exact_hex(&pin["bindingGeometryDigest"])||
                pin["receiverTrainingRequired"]!=false||
                payload["receiverTrainingRequired"]!=false||payload["canonicalMutation"]!=false||payload["learnedProposalUsed"]!=false||
                result["conventionalPurpose"]!="editable-interchange"||result["nativeCharacterSource"]!=*pin||
                payload["asset"]["nativeCharacterSource"]!=*pin||payload["surfaceSourceAsset"]["nativeCharacterSource"]!=*pin||
                proof["state"]!="verified-structure"||proof["sourceSha256"]!=artifact["sha256"]||
                proof["explicitGeometryReopened"]!=true||proof["nativeResultUnchanged"]!=true||
                ["components","materials","joints","inverse_bind_matrices","frame","lengthUnit","matrixConvention","timeline",
                    "semanticBindings","extras","componentCoordinates","skinConvention","sourceGltf"].iter()
                    .any(|&field|result[field]!=payload["asset"][field])||
                !consumption.iter().any(|receipt|receipt["namespace"]==ns&&receipt["revision"]==revision&&
                    receipt["consumerRevision"]==self.source.revision()&&receipt["leaseOperation"]=="invoke"&&receipt["operation"]==operation){
                return Err("E_EVIDENCE: exact independently reopened editable K01 scene under its actual signed original authority; a diffuse preview is not an edit source".into());
            }
            ConventionalAuthority::DirectCharacter
        }else if is_sheet{
            ConventionalAuthority::CalibratedSheet
        }else{
            let native=&payload["independentlyMeasuredDepth"];
            let reopened=&payload["independentReopenedDepth"];
            if !producer.strip_prefix("produce/calibrated-stereo/").is_some_and(|label|!label.is_empty())||
                payload["stereoEvidence"]["heldout"]["sha256"].as_str().is_none_or(|s|s.len()!=64)||
                native["state"]!="independent-original-depth-first-hits"||native["preparedNativeSurface"]!=true||
                reopened["state"]!="independent-original-depth-first-hits"||reopened["usedActualActiveScene"]!=true||
                reopened["heldoutUsedForFitting"]!=false||reopened["nativeDepthObservation"]!=*native||
                reopened["reopenedGlbSha256"]!=artifact["sha256"]{
                return Err("E_SCOPE: foreign evidence may be retained only by exact independently observed stereo, measured portable sheet or direct editable K01 publication".into());
            }
            ConventionalAuthority::CalibratedStereo
        };
        // At least these three separate permissions must have been granted
        // both when the result was materialized and at the current decision.
        for mode in ["local","share","export"]{
            self.retained_output_right(id,result,mode)?;
            self.retained_output_right(construction,payload,mode)?;
            self.retained_output_right(resource,artifact,mode)?;
            self.check_output_retention(&result["consumption"],mode,cancel)?;
        }
        Ok(authority)
    }

    fn recheck_conventional_media(&self,media:&Value,resource:&str,actual:&Value,cancel:&AtomicBool)->Result<()>{
        if actual["consumption"].as_array().is_some_and(Vec::is_empty){
            if media.get("retainedAuthorizedOutput").is_some()||media.get("retainedConventionalAuthority").is_some(){
                return Err("E_EVIDENCE: an ordinary local output carries an unexpected external publication authority".into());
            }
            return Ok(());
        }
        let id=operative::field(media,"retainedAuthorizedOutput")?;
        let result=&self.generated.get(id).ok_or("E_REFERENT: exact authorized source-derived output retired")?["payload"];
        let construction=operative::field(result,"construction")?;
        let payload=&self.generated.get(construction).ok_or("E_REFERENT: exact independently verified source-derived geometry retired")?["payload"];
        if conventional_glb_export(result)?["resource"]!=resource||actual["construction"]!=construction{
            return Err("E_EVIDENCE: the same retained source asset and GLB must still authorize publication".into());
        }
        let authority=self.admit_conventional_save(id,result,construction,payload,resource,actual,cancel)?;
        if authority.foreign()!=media["retainedConventionalAuthority"].as_str(){
            return Err("E_EVIDENCE: exact staged external publication authority changed".into());
        }
        Ok(())
    }

    pub(super) fn native_scene_save_offer(&self,result:&Value)->Option<Value>{
        if !self.edit||self.signing.is_none()||self.output_only||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(3))||
            result["namespace"]!=self.source.namespace()||result["revision"]!=self.source.revision(){return None;}
        let outputs=result["outputs"].as_array().filter(|rows|rows.len()==1)?;
        let id=outputs[0]["object"].as_str()?;
        let item=self.generated.get(id)?;
        let body=&item["payload"];
        if item["type"]!="media:mesh"{return None;}
        if body["conventionalExportAvailable"]==false{
            self.measured_native_e03(id,body).ok()?;
            let cancel=AtomicBool::new(false);
            self.check_output_retention(&body["consumption"],"local",&cancel).ok()?;
            self.check_output_retention(&body["consumption"],"share",&cancel).ok()?;
            return Some(json!({"object":id,"namespace":self.source.namespace(),"revision":self.source.revision(),"nativeOnly":true}));
        }
        self.retained_output_right(id,body,"local").ok()?;
        self.retained_output_right(id,body,"export").ok()?;
        let resource=conventional_glb_export(body).ok()?["resource"].as_str()?;
        let construction=body["construction"].as_str()?;
        let (artifact,_)=self.retained_local_e03_media(resource).ok()?;
        let constructed=self.generated.get(construction)?;
        let payload=&constructed["payload"];
        if constructed["type"]!="owned:E03-construction"||
            artifact["construction"]!=construction||payload["exportVerification"]["state"]!="verified-structure"||
            payload["exportVerification"]["sourceSha256"]!=artifact["sha256"]||payload["asset"]["lengthUnit"]!="m"||
            payload["asset"]["components"].as_array().is_none_or(Vec::is_empty)||
            !self.source.reader.manifest().manifest.exports.contains_key(payload["surfaceProducer"].as_str()?){
            return None;
        }
        let cancel=AtomicBool::new(false);
        self.admit_conventional_save(id,body,construction,payload,resource,artifact,&cancel).ok()?;
        Some(json!({"object":id,"namespace":self.source.namespace(),"revision":self.source.revision()}))
    }

    fn retained_local_e03_media(&self,id:&str)->Result<(&Value,&NativeBuffer)>{
        let row=self.generated.get(id).ok_or("E_REFERENT: actual locally retained geometry artifact")?;
        let payload=&row["payload"];
        if row["type"]!="native:resource"||payload["mime"]!="model/gltf-binary"||
            payload["originRevision"]!=self.source.revision()||!payload["consumption"].is_array(){
            return Err("E_SCOPE: exact source-owned GLB production with recorded consumption is required".into());
        }
        self.retained_output_right(id,payload,"local")?;
        self.retained_output_right(id,payload,"export")?;
        let buffer=self.artifacts.get(id).ok_or("E_REFERENT: actual locally retained GLB bytes")?;
        if payload["size"].as_u64()!=Some(buffer.len())||buffer.len()<28{return Err("E_INTEGRITY: actual retained E03 GLB extent".into());}
        Ok((payload,buffer))
    }

    /// Reopen the exact host-owned transient artifact on both candidate
    /// staging and guarded publication. Never accept bytes or a pathname
    /// supplied by the file, or encode the complete GLB into a JSON array.
    pub(super) fn write_saved_e03_media(&self,writer:&mut Writer,snapshot:&Value,b:&mut Budget<'_>)->Result<()>{
        let Some(media)=snapshot.get("retainedE03Media")else{return Ok(());};
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(3)){
            return Err("E_SCOPE: retained native scene Save is an E03-only owner effect".into());
        }
        let origin=operative::field(media,"actualResource")?;
        let target=operative::field(media,"savedResource")?;
        let (actual,buffer)=self.retained_local_e03_media(origin)?;
        self.recheck_conventional_media(media,origin,actual,b.cancellation())?;
        let saved=&snapshot["objects"][target];
        let descriptor=&saved["payload"];
        if saved["type"]!="native:resource"||saved["authority"]!=self.source.namespace()||
            descriptor["mime"]!=actual["mime"]||descriptor["size"]!=actual["size"]||
            descriptor["sha256"]!=actual["sha256"]||descriptor["sourceProduction"]["resource"]!=origin||
            descriptor["sourceProduction"]["derivedSceneAuthority"]!=media["retainedConventionalAuthority"]{
            return Err("E_INTEGRITY: exact staged native scene byte binding".into());
        }
        let rows=descriptor["chunks"].as_array().ok_or("E_TYPE: saved E03 GLB page descriptors")?;
        if rows.len() as u64!=buffer.len().div_ceil(PAGE){return Err("E_INTEGRITY: saved GLB page count".into());}
        let mut total=Sha256::new();
        for (i,row) in rows.iter().enumerate(){
            b.check()?;
            let start=(i as u64).checked_mul(PAGE).ok_or("E_LIMIT: saved GLB page offset")?;
            let end=start.checked_add(PAGE).ok_or("E_LIMIT: saved GLB page end")?.min(buffer.len());
            let _page=self.reserve_external((end-start).checked_mul(2).ok_or("E_LIMIT: simultaneous saved GLB input and encoder")?)?;
            let bytes=buffer.read(start,end,b)?;
            b.charge((end-start).checked_mul(2).ok_or("E_LIMIT: native GLB validation work")?,0)?;
            let hash=Digest::chunk(ChunkKind::NATIVE,&bytes);
            if row["chunk"]!=hash.to_string()||row["kind"]!=ChunkKind::NATIVE.0||row["bytes"]!=end-start{
                return Err("E_INTEGRITY: saved GLB page digest or extent changed before publication".into());
            }
            total.update(&bytes);
            if crate::native_storage::put(writer,ChunkKind::NATIVE,&bytes,b)?!=hash{
                return Err("E_INTEGRITY: staged GLB page digest differs".into());
            }
        }
        if actual["sha256"]!=format!("{:x}",total.finalize()){
            return Err("E_INTEGRITY: whole actual retained GLB digest changed".into());
        }
        // Streaming can take long enough for a source lease to expire.
        self.recheck_conventional_media(media,origin,actual,b.cancellation())

    }

    /// Observe the original optical cohort on the exact retained conventional
    /// bytes and editable native asset before preparing or committing Save.
    fn verify_saved_portable_sheet(&self,payload:&Value,buffer:&NativeBuffer,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        let available=self.available_memory()?.min(b.limits.memory_bytes);
        let room=(available/2).min(crate::scene_asset::RenderBudget::default().decoded_bytes as u64);
        if room<65536{return Err("E_RESOURCE_EXHAUSTED: measured portable sheet replay workspace".into());}
        let _held=self.reserve_external(room)?;
        let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
        let replay=match buffer{
            NativeBuffer::Inline(raw)=>crate::scene_asset::thin_optical_acquisition::verify_saved(
                &payload["asset"],raw,&payload["exportVerification"],&mut numerical,cancel),
            NativeBuffer::Checkpoint(_)=>{
                let size=buffer.len();
                numerical.reserve(size.checked_mul(2).ok_or("E_LIMIT: retained portable sheet replay bytes")?)?;
                let mut raw=Vec::new();raw.try_reserve_exact(usize::try_from(size)?)?;
                let mut start=0u64;
                let page=PAGE.min(b.limits.output_bytes).min(b.limits.memory_bytes/4);
                if page==0{return Err("E_RESOURCE_EXHAUSTED: measured portable sheet readback page".into());}
                while start<size{
                    b.check()?;
                    let end=start.saturating_add(page).min(size);
                    raw.extend_from_slice(&buffer.read(start,end,b)?);
                    start=end;
                }
                // The host-side resource reads above have their own budget.
                // Rebind the remaining numerical work before actual replay.
                numerical.max_work=numerical.max_work.min(b.limits.work.saturating_sub(b.work));
                crate::scene_asset::thin_optical_acquisition::verify_saved(
                    &payload["asset"],&raw,&payload["exportVerification"],&mut numerical,cancel)
            }
        };
        b.record_observed(numerical.work,0,true)?;
        replay
    }

    pub(super) fn save_local_e03_scene(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if !self.edit||self.signing.is_none()||self.foreign_request(q)||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(3)){
            return Err("E_AUTHORITY: native retained scene Save needs the current E03 source owner".into());
        }
        let operation=operative::field(q,"operation")?;
        if !matches!(operation,"prepare"|"commit"){return Err("E_OPERATION: native scene Save".into());}
        if operation=="commit"&&q["publicationGrant"]!=true{return Err("E_PERMISSION: explicit owner grant for native scene publication".into());}
        let expected=operative::field(q,"expected")?.to_owned();
        if expected!=self.source.revision(){return Err("E_STALE: select the exact live source revision before Save".into());}
        let output_id=operative::field(q,"object")?;
        let output=self.generated.get(output_id).ok_or("E_REFERENT: select an actual current E03 production")?;
        let result=&output["payload"];
        if output["type"]=="media:mesh"&&result["conventionalExportAvailable"]==false{
            return self.save_measured_native_e03(output_id,&expected,operation,q,b,cancel);
        }
        if output["type"]!="media:mesh"{
            return Err("E_SCOPE: this Save can publish only an actual source-owned editable geometry production".into());
        }
        self.retained_output_right(output_id,result,"local")?;
        self.retained_output_right(output_id,result,"export")?;
        let old_construction=operative::field(result,"construction")?;
        let export=conventional_glb_export(result)?;
        let old_resource=operative::field(export,"resource")?;
        let (artifact,buffer)=self.retained_local_e03_media(old_resource)?;
        let construction=self.generated.get(old_construction).ok_or("E_REFERENT: actual verified E03 construction")?;
        let payload=&construction["payload"];
        let producer=operative::field(payload,"surfaceProducer")?;
        if construction["type"]!="owned:E03-construction"||
            !self.source.reader.manifest().manifest.exports.contains_key(producer)||
            payload["exportVerification"]["state"]!="verified-structure"||payload["exportVerification"]["sourceSha256"]!=artifact["sha256"]||
            artifact["construction"]!=old_construction||payload["asset"]["lengthUnit"]!="m"||
            payload["asset"]["components"].as_array().is_none_or(Vec::is_empty){
            return Err("E_EVIDENCE: the exact independent conventional readback and native metric construction must be retained".into());
        }
        let authority=self.admit_conventional_save(output_id,result,old_construction,payload,old_resource,artifact,&cancel)?;
        let measured_sheet_verification=if producer.strip_prefix("produce/measured-portable-sheet/").is_some_and(|label|!label.is_empty()){
            Some(self.verify_saved_portable_sheet(payload,buffer,b,&cancel)?)
        }else{None};
        let owner=self.source.reader.manifest().manifest.namespace;
        let namespace=owner.to_string();
        let output_id_new=save_id(owner,output_id,"result").to_string();
        let construction_id=save_id(owner,output_id,"construction").to_string();
        let resource_id=save_id(owner,output_id,"glb").to_string();
        let catalogue_id=save_id(owner,output_id,"catalogue").to_string();
        let pages=buffer.len().div_ceil(PAGE);
        let projection=[result,payload,artifact,export].iter().try_fold(0u64,|held,value|->Result<u64>{
            let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
            held.checked_add(extent).ok_or_else(||"E_LIMIT: owned scene Save payload projection".into())
        })?;
        let admission=projection.checked_mul(5).and_then(|n|n.checked_add(pages.checked_mul(3072)?))
            .and_then(|n|n.checked_add(65536)).filter(|n|*n<=b.limits.memory_bytes/2)
            .ok_or("E_RESOURCE_EXHAUSTED: actual native scene, GLB pages and coexistence with staging")?;
        let projected=self.reserve_external(admission)?;
        b.charge(admission.div_ceil(16)+1,0)?;
        let mut chunks=Vec::new();chunks.try_reserve_exact(usize::try_from(pages)?)?;
        for index in 0..pages{
            let start=index.checked_mul(PAGE).ok_or("E_LIMIT: native Save GLB page offset")?;
            let end=start.checked_add(PAGE).ok_or("E_LIMIT: native Save GLB page end")?.min(buffer.len());
            let _page=self.reserve_external(end-start)?;
            let bytes=buffer.read(start,end,b)?;b.charge((end-start).div_ceil(16)+1,0)?;
            chunks.push(json!({"chunk":Digest::chunk(ChunkKind::NATIVE,&bytes).to_string(),"kind":ChunkKind::NATIVE.0,"bytes":end-start}));
        }
        let mut origin=json!({"namespace":namespace,"revision":expected,"producer":producer,"object":output_id,
            "construction":old_construction,"resource":old_resource,"glbSha256":artifact["sha256"]});
        if let Some(retention)=authority.foreign(){
            origin["derivedSceneAuthority"]=json!(retention);
            let mut revisions=BTreeSet::new();
            for receipt in result["consumption"].as_array().ok_or("E_EVIDENCE: retained independently authorized source consumption")?{
                b.charge(1,0)?;
                revisions.insert((operative::field(receipt,"namespace")?,operative::field(receipt,"revision")?));
            }
            origin["consumedRevisions"]=json!(revisions);
        }
        if authority==ConventionalAuthority::DirectCharacter{
            let pin=&payload["nativeCharacterSource"];
            origin["canonicalCharacterMutation"]=json!(false);
            origin["unselectedLiveDiffuseViewOfferRetained"]=json!(false);
            origin["characterProvider"]=json!({"namespace":pin["namespace"],"revision":pin["revision"],
                "object":pin["object"],"candidateDigest":pin["candidateDigest"],"bindingGeometryDigest":pin["bindingGeometryDigest"],
                "providerOperation":pin["providerOperation"]});
        }
        let mut saved_mesh=result.clone();
        let mut saved_native=payload.clone();
        if let Some(verification)=measured_sheet_verification{
            saved_native["nativeSaveVerification"]=verification;
        }
        for item in [&mut saved_mesh,&mut saved_native]{
            let object=item.as_object_mut().ok_or("E_TYPE: saved actual E03 result")?;
            for field in ["consumption","outputRights"]{object.remove(field);}
            object.insert("sourceProduction".into(),origin.clone());
            if authority==ConventionalAuthority::DirectCharacter{
                // The ordinary result may include an unused, live opt-in
                // for a different bounded preview. It owns no editable
                // scene state and is not retained as publishable data.
                retire_unselected_character_view_offer(item);
                compatible_retained_root(item,0,b)?;
            }
        }
        if !result["resource"].is_null(){saved_mesh["resource"]=json!(resource_id);}
        saved_mesh["construction"]=json!(construction_id);
        saved_mesh["exports"][0]["resource"]=json!(resource_id);
        let resource=record(&namespace,&resource_id,"native:resource",json!({"size":artifact["size"],"mime":artifact["mime"],
            "sha256":artifact["sha256"],"filename":export["filename"],"construction":construction_id,"chunks":chunks,
            "sourceProduction":origin}));
        let catalogue=record(&namespace,&catalogue_id,"owned:E03-editable-scene-reference",json!({
            "title":result["title"],"construction":construction_id,"producer":producer,"representation":"editable-metric-scene",
            "sourceProduction":origin}));
        let rows=[record(&namespace,&output_id_new,"media:mesh",saved_mesh),
            record(&namespace,&construction_id,"owned:E03-construction",saved_native),resource,catalogue];
        let ids=json!({"object":output_id_new,"construction":construction_id,"catalogue":catalogue_id,"resource":resource_id});
        let mut media=json!({"actualResource":old_resource,"savedResource":resource_id});
        if let Some(retention)=authority.foreign(){
            media["retainedAuthorizedOutput"]=json!(output_id);
            media["retainedConventionalAuthority"]=json!(retention);
        }
        self.stage_local_e03_scene(q,&expected,operation,&namespace,ids,rows,Some(media),
            None,admission,projected,b,cancel)
    }

    fn save_measured_native_e03(&mut self,id:&str,expected:&str,operation:&str,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let source=&self.generated.get(id).ok_or("E_REFERENT: actual measured native result")?["payload"];
        let (payload,asset,optic)=self.measured_native_e03(id,source)?;
        self.check_output_retention(&source["consumption"],"local",&cancel)?;
        self.check_output_retention(&source["consumption"],"share",&cancel)?;
        let size=[source,payload].iter().try_fold(0u64,|held,value|->Result<u64>{
            held.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)
                .ok_or_else(||"E_LIMIT: measured native E03 save records".into())
        })?;
        let admission=size.checked_mul(5).and_then(|n|n.checked_add(65536)).filter(|n|*n<=b.limits.memory_bytes/2)
            .ok_or("E_RESOURCE_EXHAUSTED: actual measured native scene and publication workspace")?;
        let projected=self.reserve_external(admission)?;
        b.charge(admission.div_ceil(16)+1,0)?;
        // The selectable result is a projection of this same scene. Persist no
        // independent editable-looking payload that deviates from the proof.
        if asset.as_object().is_none_or(|fields|fields.iter().any(|(name,value)|source.get(name)!=Some(value))){
            return Err("E_INTEGRITY: exact native selectable mesh and measured construction differ".into());
        }
        // The ordinary view expands semantic targets from this signed local
        // package. A transient or foreign target must be preserved by an
        // independently authorized mechanism, never lost during this Save.
        let bindings=asset["semanticBindings"].as_array().into_iter().flatten();
        for binding in bindings{
            b.check()?;
            let target=operative::field(binding,"target")?;
            let scope=SemanticId::from_str(target)?;
            let cap=self.available_memory()?.min(b.limits.memory_bytes.saturating_sub(admission))/2;
            if scope.namespace!=self.source.reader.manifest().manifest.namespace||
                b.with_memory_cap(cap,|b|self.source.record("objects",target,b))?.is_none(){
                return Err("E_DEPENDENCY: measured native scene has no durable local semantic target".into());
            }
        }
        // Re-prepare the exact native representation without using a transient,
        // foreign or unrecorded texture source. A material whose surrounding
        // geometry needs such a dependency is not silently saved broken.
        let mut render=crate::scene_asset::RenderBudget::default();
        let room=self.available_memory()?.min(b.limits.memory_bytes.saturating_sub(admission))/2;
        let room=room.min(render.decoded_bytes as u64);
        if room<65536{return Err("E_RESOURCE_EXHAUSTED: measured native scene preparation workspace".into());}
        let (verification,representation)={
            let _render=self.reserve_external(room)?;
            render.decoded_bytes=usize::try_from(room)?;
            render.fragment_work=render.fragment_work.min(b.limits.work.saturating_sub(b.work));
            let work=std::cell::Cell::new(0u64);
            let native=crate::scene_asset::NativeAsset::from_mesh_resources_observed(asset,json!({}),&render,
                &|_,_,_|Err("E_DEPENDENCY: measured native-only Save must retain all actual media in its own construction".into()),
                &cancel,&work);
            b.record_observed(work.get(),0,true)?;
            let native=native?;
            let resident=native.resident_bytes()?;
            if resident>room{return Err("E_RESOURCE_EXHAUSTED: actual reopened native optical state".into());}
            match optic{
                MeasuredOptic::Absorption=>{
                    if native.describe().get("measuredNativeVolumePreview").is_none(){
                        return Err("E_EVIDENCE: cannot reopen measured native material in the saved editable representation".into());
                    }
                    let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
                    numerical.reserve(resident)?;
                    let replay=crate::scene_asset::volume_acquisition::verify_saved(asset,&native,&mut numerical,&cancel);
                    b.record_observed(numerical.work,0,true)?;
                    (replay?,"native-inspectable-metric-scene")
                }
                MeasuredOptic::AffineAbsorption=>{
                    let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
                    numerical.reserve(resident)?;
                    let replay=crate::scene_asset::volume_acquisition::verify_saved_affine(asset,&native,&mut numerical,&cancel);
                    b.record_observed(numerical.work,0,true)?;
                    (replay?,"native-inspectable-affine-optical-scene")
                }
                MeasuredOptic::ParticipatingMedium=>{
                    let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
                    numerical.reserve(resident)?;
                    let replay=crate::scene_asset::scattering_acquisition::verify_saved(asset,&native,&mut numerical,&cancel);
                    b.record_observed(numerical.work,0,true)?;
                    (replay?,"native-inspectable-participating-medium")
                }
                MeasuredOptic::DielectricSlab=>{
                    let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
                    numerical.reserve(resident)?;
                    let replay=crate::scene_asset::dielectric_acquisition::verify_saved(asset,&native,&mut numerical,&cancel);
                    b.record_observed(numerical.work,0,true)?;
                    (replay?,"native-inspectable-dielectric-slab")
                }
                MeasuredOptic::IdealMirror=>{
                    let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
                    numerical.reserve(resident)?;
                    let replay=crate::scene_asset::measured_mirror::verify_saved(asset,&native,&mut numerical,&cancel);
                    b.record_observed(numerical.work,0,true)?;
                    (replay?,"native-inspectable-ideal-mirror")
                }
                MeasuredOptic::DirectionalConductor=>{
                    let mut numerical=crate::owned_inference::Budget::new(room,b.limits.work.saturating_sub(b.work));
                    numerical.reserve(resident)?;
                    let replay=crate::scene_asset::anisotropic_acquisition::verify_saved(asset,&native,&mut numerical,&cancel);
                    b.record_observed(numerical.work,0,true)?;
                    (replay?,"native-inspectable-uv-conductor")
                }
            }
        };
        let owner=self.source.reader.manifest().manifest.namespace;
        let namespace=owner.to_string();
        let output_id=save_id(owner,id,"result").to_string();
        let construction_id=save_id(owner,id,"construction").to_string();
        let catalogue_id=save_id(owner,id,"catalogue").to_string();
        let producer=operative::field(payload,"surfaceProducer")?;
        let original=operative::field(source,"construction")?;
        let mut revisions=BTreeSet::new();
        for receipt in source["consumption"].as_array().ok_or("E_EVIDENCE: saved native optical consumption receipts")?{
            b.charge(1,0)?;
            revisions.insert((operative::field(receipt,"namespace")?,operative::field(receipt,"revision")?));
        }
        let origin=json!({"namespace":namespace,"revision":expected,"producer":producer,"object":id,
            "construction":original,"conventionalExportAvailable":false,"consumedRevisions":revisions});
        let mut saved_mesh=source.clone();
        let mut saved_native=payload.clone();
        for item in [&mut saved_mesh,&mut saved_native]{
            let object=item.as_object_mut().ok_or("E_TYPE: saved measured native E03 scene")?;
            object.remove("consumption");object.remove("outputRights");
            object.insert("sourceProduction".into(),origin.clone());
        }
        saved_mesh["construction"]=json!(construction_id);
        saved_native["nativeSaveVerification"]=verification;
        let catalogue=record(&namespace,&catalogue_id,"owned:E03-editable-scene-reference",json!({
            "title":source["title"],"construction":construction_id,"producer":producer,
            "representation":representation,"conventionalExportAvailable":false,"sourceProduction":origin}));
        let rows=[record(&namespace,&output_id,"media:mesh",saved_mesh),
            record(&namespace,&construction_id,"owned:E03-construction",saved_native),catalogue];
        let ids=json!({"object":output_id,"construction":construction_id,"catalogue":catalogue_id});
        self.stage_local_e03_scene(q,expected,operation,&namespace,ids,rows,None,Some(id),admission,projected,b,cancel)
    }

    #[allow(clippy::too_many_arguments)]
    fn stage_local_e03_scene(&mut self,q:&Value,expected:&str,operation:&str,namespace:&str,ids:Value,
        rows:impl IntoIterator<Item=Value>,media:Option<Value>,native_only:Option<&str>,admission:u64,
        projected:memory::Reservation,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let baseline_budget=b.limits.memory_bytes.checked_sub(admission).filter(|n|*n>=65536)
            .ok_or("E_RESOURCE_EXHAUSTED: staged baseline and owned scene outputs")?;
        let before=b.with_memory_cap(baseline_budget,|b|self.snapshot_source_bounded(&self.source,None,b))?;
        let needed=crate::native_program::value_bytes(&before,baseline_budget,0)?.checked_mul(2)
            .filter(|n|n.checked_add(admission).is_some_and(|total|total<=b.limits.memory_bytes/2))
            .ok_or("E_RESOURCE_EXHAUSTED: staged baseline and owned scene outputs")?;
        let reserved=self.reserve_external(needed)?;
        let mut candidate=before.clone();
        let objects=candidate["objects"].as_object_mut().ok_or("E_TYPE: current E03 profile objects")?;
        let mut affected=BTreeSet::new();
        for item in rows{
            let id=operative::field(&item,"id")?.to_owned();
            if self.generated.contains_key(&id)||self.source.record("objects",&id,b)?.is_some()||objects.insert(id.clone(),item).is_some(){
                return Err("E_CONFLICT: saved geometry identity already exists; inspect the current head before reattempting".into());
            }
            affected.insert(id);
        }
        if native_only.is_some()||media.as_ref().and_then(|m|m["retainedAuthorizedOutput"].as_str()).is_some(){
            let root=self.source.reader.manifest().manifest.exports.get("asterion.profile")
                .ok_or("E_INCOMPLETE: signed E03 profile root")?.object.to_string();
            let content=objects.get_mut(&root).and_then(|record|record.pointer_mut("/payload/content"))
                .ok_or("E_TYPE: actual staged E03 Laboratory content")?;
            let saved=operative::field(&ids,"object")?;
            append_laboratory_result(content,saved,b)?;
            append_laboratory_result(&mut candidate["content"],saved,b)?;
            affected.insert(root);
        }
        if let Some(media)=media{candidate["retainedE03Media"]=media;}
        let required=before["mandatoryReconciliation"].as_array().into_iter().flatten().map(|value|
            value.as_str().map(str::to_owned).ok_or("E_TYPE: signed E03 reconciliation operation")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        // Private staging takes its own exact reservation for these same
        // two trees and the native writer, without double-counting copies.
        drop(projected);drop(reserved);
        let protected=self.validate_staged_behavior(&before,&candidate,&affected,&required,b,cancel.clone())?;
        candidate["stagedBehaviorAdmission"]=protected;
        let candidate_revision=candidate["stagedBehaviorAdmission"]["candidate"].clone();
        if let Some(id)=native_only{
            let result=&self.generated.get(id).ok_or("E_REFERENT: measured native Save source retired before decision")?["payload"];
            self.check_output_retention(&result["consumption"],"local",&cancel)?;
            self.check_output_retention(&result["consumption"],"share",&cancel)?;
        }
        if let Some(media)=candidate.get("retainedE03Media"){
            let origin=operative::field(media,"actualResource")?;
            let (retained,_)=self.retained_local_e03_media(origin)?;
            self.recheck_conventional_media(media,origin,retained,&cancel)?;
        }
        if operation=="prepare"{
            let mut result=json!({"status":"staged","namespace":namespace,"revision":expected,"candidateRevision":candidate_revision,
                "savedScene":ids,"published":false});
            if native_only.is_some(){result["nativeOnly"]=json!(true);}
            b.output(&result)?;return Ok(result);
        }
        if q["candidateRevision"]!=candidate_revision{return Err("E_CONFLICT: confirm the exact privately staged scene revision before publishing".into());}
        drop(before);
        let mut result=self.publish(&candidate,expected,b)?;
        result["savedScene"]=ids;result["candidateRevision"]=candidate_revision;
        Ok(result)
    }
}

#[cfg(test)]
mod conventional_save_authority_tests{
    use super::*;
    #[test]
    fn exact_alternate_glb_does_not_replace_independent_native_view_authority()->Result<()>{
        let independent=json!({"nativeStateRetained":true,"exports":[{"format":"glb","resource":"exact"}]});
        assert_eq!(conventional_glb_export(&independent)?["resource"],"exact");
        let primary=json!({"resource":"exact","exports":[{"format":"glb","resource":"exact"}]});
        assert_eq!(conventional_glb_export(&primary)?["resource"],"exact");
        let mut changed=independent.clone();changed["resource"]=json!("foreign");
        assert!(conventional_glb_export(&changed).is_err());
        let mut changed=independent.clone();changed["nativeStateRetained"]=json!(false);
        assert!(conventional_glb_export(&changed).is_err());
        let mut changed=independent.clone();changed["exports"][0]["format"]=json!("png");
        assert!(conventional_glb_export(&changed).is_err());
        let mut changed=independent.clone();changed["exports"].as_array_mut().unwrap().push(json!({"format":"glb","resource":"another"}));
        assert!(conventional_glb_export(&changed).is_err());
        Ok(())
    }
    #[test]
    fn retained_geometry_publication_extends_large_laboratory_under_grant_without_duplicate_or_truncation()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut content=json!({"executable.results":(0..100_001).map(|i|format!("old-{i}")).collect::<Vec<_>>()});
        let mut limited=Budget::new(operative::Limits{work:10,..operative::Limits::default()},&cancel);
        assert!(append_laboratory_result(&mut content,"new",&mut limited).is_err());
        assert_eq!(content["executable.results"].as_array().unwrap().len(),100_001);
        let mut allowed=Budget::new(operative::Limits::default(),&cancel);
        append_laboratory_result(&mut content,"new",&mut allowed)?;
        assert_eq!(content["executable.results"].as_array().unwrap().len(),100_002);
        assert_eq!(content["executable.results"][100_001],"new");
        assert_eq!(content["executable.results"][100_000],"old-100000");
        assert!(append_laboratory_result(&mut content,"old-42",&mut allowed).is_err());
        assert_eq!(content["executable.results"].as_array().unwrap().len(),100_002);
        Ok(())
    }

}
