//! Signed private retention of actual Creator-generated clinical views.
//! Study registration/qualification is independent and never implied here.
use super::*;

#[path="native_creator_clinical_candidate.rs"]mod candidate;
pub(super) use candidate::require_clinical_review;

const PIXEL_FIELDS:[&str;7]=["width","height","background","colorSpace","regions","paths","layers"];

fn drawn_native<'a>(capture:&'a Value,construction:&str)->Result<&'a Value>{
    let rows=capture["result"]["objects"].as_array().ok_or("E_TYPE: actual editable drawing rows")?;
    let row=rows.iter().find(|r|r["id"]==construction&&r["type"]=="owned:E01-construction")
        .ok_or("E_EVIDENCE: actual editable clinical construction is unavailable")?;
    Ok(&row["payload"]["native"])
}

fn drawing_digest(native:&Value,b:&mut Budget<'_>)->Result<String>{
    operative::digest_metered("native-private-clinical-editable-drawing",native,&mut |n|{b.charge(n.max(1),0)?;b.check()})
}

fn editable_canvas(native:&Value,art:&Value)->Result<(u64,u64)>{
    if native["nativeConstruction"]["schema"]!="asterion.analytic-drawing-state/1"||
        !native["nativeConstruction"]["state"].is_object()||native["background"].is_null()||
        native["colorSpace"]!="srgb"||["regions","paths","layers"].iter().any(|key|!native[*key].is_array())||
        ["regions","paths","layers"].iter().all(|key|native[*key].as_array().is_none_or(|rows|rows.is_empty())){
        return Err("E_EVIDENCE: actual finished E01 analytic drawing and editable canvas are required".into());
    }
    let width=native["width"].as_u64().filter(|n|*n>0&&*n<=16384).ok_or("E_MEDIA: native clinical canvas width")?;
    let height=native["height"].as_u64().filter(|n|*n>0&&*n<=16384).ok_or("E_MEDIA: native clinical canvas height")?;
    let header=art["bytes"]["nativeBytes"].as_array().and_then(|bytes|bytes.get(..24))
        .ok_or("E_MEDIA: actual E01 PNG header is unavailable")?;
    let mut png=[0u8;24];
    for (out,value) in png.iter_mut().zip(header){
        *out=value.as_u64().and_then(|n|u8::try_from(n).ok()).ok_or("E_TYPE: actual E01 PNG header octet")?;
    }
    if &png[..16]!=b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR"||
        u64::from(u32::from_be_bytes(png[16..20].try_into()?))!=width||
        u64::from(u32::from_be_bytes(png[20..24].try_into()?))!=height{
        return Err("E_INTEGRITY: actual finished E01 editable canvas differs from its PNG IHDR".into());
    }
    Ok((width,height))
}

struct TemporaryStudy(PathBuf);
impl Drop for TemporaryStudy{
    fn drop(&mut self){let _=std::fs::remove_file(&self.0);}
}

fn study_id(owner:&str,pin:&str,label:&str)->Result<String>{
    let value=operative::digest("native-private-clinical-study-object",&json!([owner,pin,label]))?;
    let id=format!("{owner}:{}-{}-4{}-8{}-{}",&value[0..8],&value[8..12],&value[13..16],&value[17..20],&value[20..32]);
    SemanticId::from_str(&id)?;
    Ok(id)
}

fn atlas_marker(panel:&str,pin:&str,parent:&str)->Value{
    json!({"schema":"asterion.private-clinical-draft/1","phase":"retained-pair","slot":"character.clinical",
        "panel":panel,"panelPin":pin,"parent":parent,"canonical":false})
}
fn has_atlas_marker(read:&Reader,marker:&Value)->Result<bool>{
    let signed=crate::native_construct::clinical_draft(&read.manifest().manifest)
        .ok_or("E_INTEGRITY: missing signed private clinical atlas locator")?;
    Ok(projection_bounded(signed,16384)?==*marker)
}

impl NativeSession{
    // Mobile hosts may re-open a retained pair after the authoring session
    // ended. Cycle by exact signed pin; neither directory order nor mtime
    // grants authority. A cursor only changes ordering. Hold one selection.
    fn retained_clinical_panel(&self,work:&Work,owner:&str,parent:&str,after:&str,maximum:u64,
            b:&mut Budget<'_>)->Result<Value>{
        if !after.is_empty()&&(after.len()!=64||Digest::from_str(after)?.to_string()!=after){
            return Err("E_TYPE: private study cursor must be an exact panel pin".into());
        }
        let mut selected:Option<(String,Value)>=None;
        let mut entries=0u64;
        let lift=b.limits.memory_bytes.min(self.available_memory()?).checked_sub(65536)
            .ok_or("E_RESOURCE_EXHAUSTED: private atlas lookup")?;
        for entry in std::fs::read_dir(&work.root)?{
            b.check()?;b.charge(1024,0)?;entries+=1;
            if entries>100_000{return Err("E_RESOURCE_EXHAUSTED: private Creator job frontier".into());}
            let entry=entry?;
            let name=entry.file_name();
            let Some(pin)=name.to_str().and_then(|v|v.strip_prefix("clinical-panel-"))
                    .and_then(|v|v.strip_suffix(".asterion")) else{continue};
            if pin.len()!=64||!pin.bytes().all(|v|v.is_ascii_hexdigit()&&!v.is_ascii_uppercase()){continue;}
            if selected.as_ref().is_some_and(|(old,_)|(old.as_str()<=after,old.as_str())<=(pin<=after,pin)){continue;}
            if !entry.file_type()?.is_file()||entry.metadata()?.len()>maximum{
                return Err("E_PERMISSION: private clinical child must be an ordinary bounded file".into());
            }
            let read=b.with_memory_cap(lift,|b|memory::open_reader(&entry.path(),None,false,&self.trust,0,b))?;
            let manifest=&read.manifest().manifest;
            // Keep historical pre-atlas revisions intact, never project
            // them under the newer two-view presentation contract.
            if crate::native_construct::clinical_draft(manifest).is_none()||
                manifest.parents!=vec![Digest::from_str(parent)?]{continue;}
            let id=study_id(owner,pin,"panel")?;
            if read.authority()!=AuthorityState::Authorized||manifest.namespace.to_string()!=owner||
                !has_atlas_marker(&read,&atlas_marker(&id,pin,parent))?{
                return Err("E_INTEGRITY: private clinical atlas locator and parent differ".into());
            }
            selected=Some((pin.to_owned(),json!({"panelPin":pin,"object":id,
                "revision":read.revision().to_string(),"manifestChunk":read.manifest().chunk_digest()?.to_string(),
                "candidateBytes":read.commit().committed_end})));
        }
        selected.map(|(_,v)|v).ok_or_else(||"E_PENDING: no signed private pair has been retained for this Character yet.".into())
    }

    // Reopen exactly the child under its frozen job. This is inspection,
    // not enrollment. No request path, independent verdict or write key.
    pub(super) fn preview_clinical_panel(&mut self,work:&Work,configuration:&Value,state:&Value,q:&Value,
            b:&mut Budget<'_>)->Result<Value>{
        let requested=&q["clinicalPanel"];
        let cursor=requested.get("retainedAfter");
        let candidate=&state["candidate"];
        let owner=operative::field(candidate,"namespace")?;
        let parent=operative::field(candidate,"revision")?;
        let root=Path::new(operative::field(candidate,"candidateFile")?);
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
                "method"|"operation"|"job"|"clinicalPanel"|"consumerRevision"|"budget"|"maximumReplyBytes")))||
            requested.as_object().is_none_or(|fields|fields.len()!=if cursor.is_some(){1}else{6})||
            configuration["privateClinicalPanelStageGrant"]!=true||configuration["privateClinicalStudyGrant"]!=true||
            state["publication"]["published"]==true||candidate["state"]!="private_unpublished_candidate"||
            candidate["profile"]!="K01"||root.parent()!=Some(work.root.as_path())||
            target(configuration,&state["request"])?["namespace"]!=owner||owner==self.source.namespace(){
            return Err("E_PERMISSION: private clinical preview requires the unchanged unpublished owner job".into());
        }
        let maximum=configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: signed clinical preview extent")?;
        let located;
        let pinning=if let Some(after)=cursor{
            located=self.retained_clinical_panel(work,owner,parent,
                after.as_str().ok_or("E_TYPE: private atlas cursor")?,maximum,b)?;
            &located
        }else{requested};
        let pin=operative::field(pinning,"panelPin")?;
        let revision=operative::field(pinning,"revision")?;
        if Digest::from_str(pin)?.to_string()!=pin||Digest::from_str(revision)?.to_string()!=revision{
            return Err("E_TYPE: exact private clinical child pin".into());
        }
        let id=study_id(owner,pin,"panel")?;
        let path=work.root.join(format!("clinical-panel-{pin}.asterion"));
        if pinning["object"]!=id||!std::fs::symlink_metadata(&path)?.file_type().is_file()||
            Path::new(operative::field(target(configuration,&state["request"])?,"path")?)==path.as_path(){
            return Err("E_AUTHORITY: private clinical preview must remain in this job".into());
        }
        let (hash,size)=store::digest_file(&path,maximum,b)?;
        if (cursor.is_none()&&pinning["candidateSha256"]!=hash)||pinning["candidateBytes"]!=size{
            return Err("E_STALE: private clinical preview bytes changed".into());
        }
        self.candidate_preview=None;
        let (child,reservation)=self.creator_child(&path,revision,configuration,b,Some(&json!({
            "compute":false,"edit":false,"caller":"private-candidate-inspection"})))?;
        let read=&child.source.reader;
        if read.authority()!=AuthorityState::Authorized||child.source.namespace()!=owner||
            read.manifest().manifest.profile!=Some(Profile::Knowledge(1))||read.commit().committed_end!=size||
            read.manifest().manifest.parents!=vec![Digest::from_str(parent)?]||
            read.manifest().chunk_digest()?.to_string()!=pinning["manifestChunk"]||
            !has_atlas_marker(read,&atlas_marker(&id,pin,parent))?||
            read.manifest().manifest.exports.get("asterion.profile").is_none_or(|entry|entry.object.to_string()!=candidate["object"]){
            return Err("E_STALE: private clinical child differs from the signed candidate and exact parent".into());
        }
        let panel=child.source.record("objects",&id,b)?.ok_or("E_INCOMPLETE: actual private anatomical panel")?;
        let source=&panel["payload"]["source"];
        if panel["type"]!="character:unaccepted-native-clinical-panel"||panel["payload"]["canonical"]!=false||
            ["namespace","revision","manifestChunk","candidateSha256"].iter().any(|key|source[*key]!=candidate[*key]){
            return Err("E_INTEGRITY: reopened clinical panel does not bind this exact unpublished source".into());
        }
        let result=json!({"namespace":owner,"revision":revision,"object":candidate["object"],"profile":"K01",
            "hostView":true,"privateCandidate":true,"readOnly":true,"published":false,
            "privateClinicalPanel":id,"clinicalParent":parent,"canonicalMutation":false,"empiricalAcceptance":false,
            "preview":{"object":id,"panelPin":pin,"candidateSha256":hash,"candidateBytes":size,
                "revision":revision,"manifestChunk":pinning["manifestChunk"]}});
        b.output(&result)?;b.check()?;
        drop(reservation);self.candidate_preview=Some(Box::new(child));Ok(result)
    }

    pub(super) fn creator_clinical_panel(&self,work:&Work,configuration:&Value,state:&Value,q:&Value,
            b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if configuration["privateClinicalPanelStageGrant"]!=true||
            q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
                "method"|"operation"|"job"|"attachments"|"seed"|"budget"|"maximumReplyBytes"))){
            return Err("E_PERMISSION: separately owner-granted private clinical study staging".into());
        }
        let candidate=&state["candidate"];
        let ns=operative::field(candidate,"namespace")?;
        let revision=operative::field(candidate,"revision")?;
        let base=Path::new(operative::field(candidate,"candidateFile")?);
        let target=target(configuration,&state["request"])?;
        if state["publication"]["published"]==true||candidate["state"]!="private_unpublished_candidate"||
            candidate["profile"]!="K01"||base.parent()!=Some(work.root.as_path())||
            target["namespace"]!=ns||Path::new(operative::field(target,"path")?)==base{
            return Err("E_AUTHORITY: panel staging may extend only the exact existing unpublished Character copy".into());
        }
        let maximum=configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: native clinical panel extent")?;
        let seed=q["seed"].as_i64().ok_or("E_TYPE: exact common independently constructed study seed")?;
        let clips=q["attachments"].as_object().filter(|rows|rows.len()==2&&
                rows.get("fit").is_some_and(Value::is_object)&&rows.get("heldout").is_some_and(Value::is_object))
            .ok_or("E_PERMISSION: separately signed fit and held-out clinical clip attachments required")?;
        let lease_id=|clip:&Value|clip["policy"]["activeLease"].as_str().filter(|id|!id.is_empty()).map(str::to_owned);
        let fit_lease=lease_id(&clips["fit"]).ok_or("E_PERMISSION: exact fit clinical clip lease")?;
        let hold_lease=lease_id(&clips["heldout"]).ok_or("E_PERMISSION: exact held-out clinical clip lease")?;
        if fit_lease==hold_lease{
            return Err("E_PERMISSION: independent clinical production cannot reuse one grant across two isolated sessions".into());
        }
        let step=|view:&str|json!({"method":"nativeCreator","operation":"clinicalCandidateStudy",
            "job":q["job"],"seed":seed,"view":view,"attachment":clips[view]});
        // Each perspective is authored by its own actual owned drawing
        // invocation, never a bitmap projection of the fitted body.
        let mut fit=self.creator_clinical_candidate_study(work,configuration,state,&step("fit"),b,cancel)?;
        let limit=b.limits.memory_bytes.min(self.available_memory()?);
        let first=crate::native_program::value_bytes(&fit,limit,0)?;
        let second_grant=limit.checked_sub(first).filter(|n|*n>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: two retained native clinical views")?;
        let _first=self.reserve_external(first)?;
        let mut held=b.with_memory_cap(second_grant,|b|
            self.creator_clinical_candidate_study(work,configuration,state,&step("heldout"),b,cancel))?;
        let second=crate::native_program::value_bytes(&held,second_grant,0)?;
        let _second=self.reserve_external(second)?;
        let live=second.checked_add(first)
            .ok_or("E_LIMIT: retained clinical panel memory")?;
        let stage_memory=limit.checked_sub(live).filter(|n|*n>=1<<20)
            .ok_or("E_RESOURCE_EXHAUSTED: panel staging while native views remain live")?;
        let lineage=fit["sourceCandidate"].clone();
        let authority=fit["producer"].clone();
        let raw_digest=|capture:&Value|->Result<String>{
            Ok(operative::field(&capture["result"]["artifacts"][0],"sha256")?.to_owned())
        };
        let images=[raw_digest(&fit)?,raw_digest(&held)?];
        if held["sourceCandidate"]!=lineage||held["producer"]!=authority||lineage["revision"]!=revision||
            lineage["namespace"]!=ns||fit["cameraProvenance"]["view"]!="fit"||held["cameraProvenance"]["view"]!="heldout"||
            fit["cameraProvenance"]["capture"]==held["cameraProvenance"]["capture"]||images[0]==images[1]{
            return Err("E_EVIDENCE: independently authored clinical views must use the same body and two distinct actual cameras and results".into());
        }
        let construction_ids=[operative::field(&fit["result"],"construction")?.to_owned(),
            operative::field(&held["result"],"construction")?.to_owned()];
        let fit_drawing=drawn_native(&fit,&construction_ids[0])?;
        let held_drawing=drawn_native(&held,&construction_ids[1])?;
        let canvases=[editable_canvas(fit_drawing,&fit["result"]["artifacts"][0])?,
            editable_canvas(held_drawing,&held["result"]["artifacts"][0])?];
        let drawing_pins=[drawing_digest(fit_drawing,b)?,drawing_digest(held_drawing,b)?];
        let bind=json!({"source":lineage,"producer":authority,"images":images,
            "editableDrawings":drawing_pins,"producerConstructions":construction_ids,"seed":seed,
            "originalCameras":[fit["cameraProvenance"],held["cameraProvenance"]]});
        // Separate deterministic generation from older private copies
        // without an atlas locator. Never mutate or shadow a retained copy.
        let pin=operative::digest("native-private-clinical-panel-atlas/v1",&bind)?;
        let panel_id=study_id(ns,&pin,"panel")?;
        let marker=atlas_marker(&panel_id,&pin,revision);
        let stable=work.root.join(format!("clinical-panel-{pin}.asterion"));
        let missing=match std::fs::symlink_metadata(&stable){
            Ok(m)if m.file_type().is_file()=>false,
            Ok(_)=>return Err("E_PERMISSION: private clinical panel is not an ordinary retained file".into()),
            Err(e)if e.kind()==std::io::ErrorKind::NotFound=>true,
            Err(e)=>return Err(e.into())
        };
        if missing{
            work.admit_growth(maximum.checked_mul(2).ok_or("E_LIMIT: private panel staging overlap")?,b)?;
            let temp=work.root.join(format!("clinical-stage-{pin}-{}",NamespaceId::mint()?));
            let _clean=TemporaryStudy(temp.clone());
            let mut chunks=Vec::new();let mut roots=Vec::new();let mut projected_bytes=4096u64;
            let mut objects=serde_json::Map::new();let mut views=Vec::new();
            for (index,capture) in [&mut fit,&mut held].into_iter().enumerate(){
                let role=["fit","heldout"][index];
                let construction=&construction_ids[index];
                let rows=capture["result"]["objects"].as_array_mut().ok_or("E_TYPE: actual editable drawing rows")?;
                let row=rows.iter_mut().find(|r|r["id"]==construction.as_str()&&r["type"]=="owned:E01-construction")
                    .ok_or("E_EVIDENCE: actual editable clinical construction is unavailable")?;
                let mut native=row["payload"]["native"].take();
                let (width,height)=canvases[index];
                b.charge(width.checked_mul(height).ok_or("E_LIMIT: retained clinical canvas")?.div_ceil(64),0)?;
                let art=&mut capture["result"]["artifacts"][0];
                let values=art["bytes"]["nativeBytes"].take();
                let raw=values.as_array().ok_or("E_EVIDENCE: original produced clinical PNG bytes")?;
                let block=(stage_memory/256).min(1<<20);
                if block<4096||raw.len()as u64>maximum/4{
                    return Err("E_RESOURCE_EXHAUSTED: actual clinical PNG write grant".into());
                }
                let mut spans=Vec::new();
                for slice in raw.chunks(usize::try_from(block)?){
                    projected_bytes=projected_bytes.checked_add((slice.len()as u64).checked_mul(64)
                        .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: projected clinical PNG write")?)
                        .filter(|n|*n<=stage_memory/2).ok_or("E_RESOURCE_EXHAUSTED: bounded clinical artifact staging")?;
                    b.charge((slice.len()as u64).checked_mul(8).ok_or("E_LIMIT: clinical PNG staging work")?,0)?;
                    let bytes:Vec<u8>=slice.iter().map(|x|x.as_u64().and_then(|v|u8::try_from(v).ok())
                        .ok_or_else(||"E_TYPE: actual clinical PNG octet".into())).collect::<Result<_>>()?;
                    let digest=Digest::chunk(ChunkKind::NATIVE,&bytes).to_string();
                    use sha2::{Digest as HashDigest,Sha256};
                    let hash=format!("{:x}",Sha256::digest(&bytes));
                    chunks.push(json!({"kind":ChunkKind::NATIVE.0,"bytes":bytes,
                        "expectedDigest":digest,"expectedSha256":hash}));
                    roots.push(digest.clone());
                    spans.push(json!({"chunk":digest,"kind":ChunkKind::NATIVE.0,"bytes":slice.len()}));
                }
                let resource=study_id(ns,&pin,&format!("{role}-png"))?;
                let object=study_id(ns,&pin,role)?;
                objects.insert(resource.clone(),json!({"id":resource,"kind":"Object","type":"media:image","authority":ns,
                    "payload":{"mime":"image/png","size":raw.len(),"sha256":images[index],"chunks":spans,
                        "width":width,"height":height,"origin":"asterion-developed-unaccepted-clinical-study"}}));
                // These are the already materialized image-plane primitives
                // of this new drawing. Do not relabel its 3D analytic state
                // or project the original body to manufacture a study path.
                let visible=json!({"title":if index==0{"Draft · Fit view"}else{"Draft · Held-out view"},
                    "frame":format!("native-private-clinical-{role}-pixels"),"units":"px",
                    "width":width,"height":height,"background":native["background"],"colorSpace":native["colorSpace"],
                    "regions":native["regions"],"paths":native["paths"],"layers":native["layers"]});
                let mut editable=visible;
                // The normal native card reader consumes per-view attachments
                // directly. Do not copy the other perspective's pigment key.
                let colors=native["palette"]["swatches"].as_array().filter(|v|!v.is_empty())
                    .ok_or("E_EVIDENCE: ordinary clinical drawing has no authored pigment roles")?;
                if native["legend"]["entries"].as_array().is_none_or(|rows|rows.len()!=colors.len()){
                    return Err("E_EVIDENCE: original clinical drawing has no matching pigment legend".into());
                }
                for key in ["palette","legend"]{
                    let extent=crate::native_program::value_bytes(&native[key],stage_memory,0)?;
                    projected_bytes=projected_bytes.checked_add(extent).filter(|n|*n<=stage_memory/2)
                        .ok_or("E_RESOURCE_EXHAUSTED: clinical pigment attachment workspace")?;
                    b.charge(extent.max(1),0)?;
                    editable[key]=native[key].clone();
                }
                editable["native"]=native.take();editable["resource"]=json!(resource);
                editable["editableDrawingDigest"]=json!(drawing_pins[index]);
                editable["camera"]=capture["cameraProvenance"].clone();
                editable["sourceCandidate"]=lineage.clone();editable["producer"]=authority.clone();
                editable["producerConstruction"]=json!(construction);
                editable["producerReceiptDigest"]=json!(operative::digest("native-clinical-producer-receipt",&capture["nativeReceipt"])?);
                editable["appearanceAndLandmarkRegistration"]=json!("awaiting-independent-enrollment");
                editable["empiricalAcceptance"]=json!(false);
                objects.insert(object.clone(),json!({"id":object,"kind":"Object","type":"character:unaccepted-native-clinical-view","authority":ns,
                    "payload":editable}));
                views.push(json!({"role":role,"study":object,"resource":resource,
                    "bounds":[if index==0{10}else{512},10,478,980],"canvas":[width,height],
                    "editableDrawingDigest":drawing_pins[index]}));
            }
            objects.insert(panel_id.clone(),json!({"id":panel_id,"kind":"Object","type":"character:unaccepted-native-clinical-panel",

                "authority":ns,"payload":{"title":"Private anatomical studies","source":lineage,"studies":views,"layout":"retained-two-native-editable-viewports",
                    "canonical":false,"independentAnatomicalAndPaletteAcceptance":"pending"}}));
            let mut options=trust_options(&self.trust);
            options["construct"]=json!(true);options["edit"]=json!(true);
            options["signingKeyFile"]=target["signingKeyFile"].clone();options["authorityEpoch"]=target["authorityEpoch"].clone();
            options["path"]=json!(base);options["baseFile"]=json!(base);options["expectedRevision"]=json!(revision);
            options["stagingPath"]=json!(temp);options["namespace"]=json!(ns);options["profile"]=json!("K01");
            options["maximumCandidateBytes"]=json!(maximum);
            options["chunks"]=json!(chunks);options["ownedRoots"]=json!(roots);options["evidenceRoots"]=json!([]);
            options["validationReceipts"]=json!([]);options["exports"]=json!({});
            options["records"]=json!({"objects":objects,"assertions":{},"relations":{},"mechanisms":{}});
            options["budget"]=serde_json::to_value(&b.limits)?;
            let staging_extent=crate::native_program::value_bytes(&options,stage_memory,0)?;
            let spare=stage_memory.checked_sub(staging_extent).filter(|n|*n>=1<<20)
                .ok_or("E_RESOURCE_EXHAUSTED: signed private clinical panel request and staging workspace")?;
            let _retained=self.reserve_external(staging_extent)?;
            let staged=b.with_memory_cap(spare,|b|crate::native_construct::stage_clinical_panel(&options,&marker,cancel,b))?;
            if staged["published"]!=false||staged["namespace"]!=ns{return Err("E_INTEGRITY: only a private same-owner clinical panel copy may be staged".into());}
            std::fs::hard_link(&temp,&stable)?;operative::durable::sync_directory(&work.root)?;
        }
        let read=memory::open_reader(&stable,None,false,&self.trust,0,b)?;
        if read.authority()!=AuthorityState::Authorized||read.manifest().manifest.namespace.to_string()!=ns||
            read.manifest().manifest.profile!=Some(Profile::Knowledge(1))||
            read.manifest().manifest.parents!=vec![Digest::from_str(revision)?]||
            !has_atlas_marker(&read,&marker)?{
            return Err("E_INTEGRITY: private clinical panel lost its exact independently inspectable Character parent".into());
        }
        let read=PackageSnapshot::new(Arc::new(read));
        let panel=read.record("objects",&panel_id,b)?.ok_or("E_INCOMPLETE: signed private clinical panel")?;
        if panel["type"]!="character:unaccepted-native-clinical-panel"||panel["payload"]["source"]!=lineage||
            panel["payload"]["canonical"]!=false||panel["payload"]["studies"].as_array().is_none_or(|rows|rows.len()!=2){
            return Err("E_INTEGRITY: private clinical panel is not the actual signed unaccepted pair".into());
        }
        for (i,view) in panel["payload"]["studies"].as_array().unwrap().iter().enumerate(){
            let resource=read.record("objects",operative::field(view,"resource")?,b)?.ok_or("E_INCOMPLETE: retained clinical bytes")?;
            let art=read.record("objects",operative::field(view,"study")?,b)?.ok_or("E_INCOMPLETE: retained editable clinical object")?;
            let payload=&art["payload"];
            let native=&payload["native"];
            let role=["fit","heldout"][i];
            let (width,height)=canvases[i];
            if art["type"]!="character:unaccepted-native-clinical-view"||view["role"]!=role||
                native["palette"]["swatches"].as_array().is_none_or(|rows|rows.is_empty())||
                payload["palette"]!=native["palette"]||payload["legend"]!=native["legend"]||
                payload["frame"]!=format!("native-private-clinical-{role}-pixels")||payload["units"]!="px"||
                resource["payload"]["sha256"]!=images[i]||payload["resource"]!=view["resource"]||
                payload["sourceCandidate"]!=lineage||payload["producer"]!=authority||
                payload["producerConstruction"]!=construction_ids[i]||
                payload["empiricalAcceptance"]!=false||
                view["canvas"]!=json!([width,height])||view["editableDrawingDigest"]!=drawing_pins[i]||
                payload["editableDrawingDigest"]!=drawing_pins[i]||drawing_digest(native,b)?!=drawing_pins[i]||
                PIXEL_FIELDS.iter().any(|key|payload.get(*key)!=native.get(*key)){

                return Err("E_INTEGRITY: private clinical panel changed its exact editable views or native artifact lineage".into());
            }
        }
        let (sha,bytes)=store::digest_file(&stable,maximum,b)?;
        let result=json!({"schema":"asterion.native-creator-private-clinical-panel/1","job":state["id"],
            "candidateFile":stable,"candidateSha256":sha,"candidateBytes":bytes,"namespace":ns,
            "revision":read.revision(),"manifestChunk":read.reader.manifest().chunk_digest()?.to_string(),
            "object":panel_id,"panelPin":pin,"sourceCandidate":lineage,"views":panel["payload"]["studies"],
            "preview":{"object":panel_id,"panelPin":pin,"candidateSha256":sha,"candidateBytes":bytes,
                "revision":read.revision(),"manifestChunk":read.reader.manifest().chunk_digest()?.to_string()},
            "published":false,"canonicalMutation":false,"independentAnatomicalAndPaletteAcceptance":"pending"});
        b.output(&result)?;b.check()?;
        Ok(result)
    }
}
