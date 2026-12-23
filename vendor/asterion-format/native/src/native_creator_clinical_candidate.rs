//! A reviewed pair can seed a *new* ordinary K01. Nothing mutates the
//! original private observation, promotes its inferred body or publishes it.
use super::*;
use sha2::{Digest as HashDigest,Sha256};

const ROLES:[&str;2]=["fit","heldout"];
const READS:[&str;3]=["fit","heldout","model"];

fn single<'a>(native:&'a Value,role:&str)->Result<&'a str>{
    let value=&native["content"][role];
    value.as_str().or_else(||value.as_array().filter(|v|v.len()==1).and_then(|v|
        v[0].as_str().or_else(||v[0]["id"].as_str()))).ok_or_else(||"E_INCOMPLETE: exact Character singleton".into())
}

fn review_plan(state:&Value)->Result<()>{
    let inspections=state["plan"]["inspections"].as_array().ok_or("E_EVALUATION: independent Character inspections")?;
    if state["request"]["obligations"].as_array().is_none_or(|v|!v.iter().any(|k|k=="clinical_pair"))||
        READS.iter().any(|key|!inspections.iter().any(|row|{
            let q=&row["query"];
            q["operation"]=="get"&&q["kind"]=="objects"&&q.get("pointer").is_none()&&
                q["id"]==json!({"$observed":format!("/candidate/clinicalStudies/{key}")})
        })){
        return Err("E_EVALUATION: freeze independent reads of both new clinical drawings and the actual Character model before construction".into());
    }
    Ok(())
}

pub(in crate::native_session::creator) fn require_clinical_review(state:&Value,witness:Option<&Value>)->Result<()>{
    review_plan(state)?;
    let candidate=&state["candidate"];
    let ids=&candidate["clinicalStudies"];
    let inspections=state["inspection"].as_array().ok_or("E_EVALUATION: actual independent Character inspections")?;
    if witness.is_none_or(|w|w["verdict"]!="true")||!state["clinicalPreparation"]["assessmentDigest"].is_string()||
        state["clinicalPreparation"]["assessmentDigest"]!=state["native"]["data"]["clinicalStudyPair"]["assessmentDigest"]||
        ids["fit"]==ids["heldout"]||READS.iter().any(|key|!ids[*key].is_string()||!inspections.iter().any(|row|{
            let q=&row["query"];
            row["complete"]==true&&q["operation"]=="get"&&q["kind"]=="objects"&&q.get("pointer").is_none()&&
            q["revision"]==candidate["revision"]&&q["namespace"]==candidate["namespace"]&&q["id"]==ids[*key]&&
            row["pages"].as_array().is_some_and(|pages|pages.iter().any(|page|
                page["records"].as_array().is_some_and(|rows|rows.len()==1&&rows[0]["id"]==ids[*key]&&
                    rows[0]["kind"]=="Object"&&rows[0]["payload"].is_object())))
        })){
        return Err("E_EVALUATION: no exact independent whole-pair witness and reopened studies/model for this candidate".into());
    }
    Ok(())
}

impl NativeSession{
    pub(in crate::native_session::creator) fn creator_check_clinical_signatures(&self,configuration:&Value,
            prepared:&Value,b:&mut Budget<'_>)->Result<String>{
        let a=&prepared["assessment"];
        let owner=operative::field(configuration,"clinicalPreparationOwner")?;
        let judge=operative::field(&configuration["evaluator"],"namespace")?;
        let annotator=operative::field(&a["report"]["reviewer"],"namespace")?;
        let maker=operative::field(&configuration["privateClinicalProducer"],"namespace")?;
        let target=operative::field(a,"namespace")?;
        if a["schema"]!="asterion.clinical-pair-assessment/1"||a["scope"]!="prepare-only"||
            a["owner"]!=owner||a["reviewer"]!=judge||a["planDigest"]!=configuration["approvedPlanDigest"]{
            return Err("E_PERMISSION: clinical consent must name this owner, independent judge and exact candidate-only purpose".into());
        }
        // An author signing under a different namespace is still an author.
        // The owner consent key is never the automatic K01 file signing key.
        for (one,two) in [(owner,judge),(owner,annotator),(owner,maker),(owner,target),(owner,self.source.namespace()),
                (judge,maker),(judge,target),(judge,self.source.namespace()),(annotator,maker),(annotator,target),
                (annotator,self.source.namespace())]{
            let left=self.trust.keys.get(&NamespaceId::from_str(one)?).ok_or("E_AUTHORITY: enrolled clinical authority")?;
            let right=self.trust.keys.get(&NamespaceId::from_str(two)?).ok_or("E_AUTHORITY: enrolled clinical authority")?;
            b.charge(left.len()as u64+1,0)?;
            if one==two||left.iter().any(|key|right.contains(key)){return Err("E_AUTHORITY: clinical authorities overlap".into());}
        }
        let size=crate::native_program::value_bytes(a,b.limits.memory_bytes,0)?;
        if size>configuration["maximumInspectionBytes"].as_u64().unwrap_or(0)||size>b.limits.memory_bytes/8{
            return Err("E_RESOURCE_EXHAUSTED: signed independent clinical assessment".into());
        }
        b.charge(12_800_000,0)?;
        let digest=verify_statement_with(&self.trust,judge,&prepared["reviewerProof"],||
            operative::digest_metered("native-k01-independent-clinical-assessment/v1",a,&mut |n|b.charge(n.max(1),0)))?;
        verify_statement_with(&self.trust,owner,&prepared["ownerProof"],||
            operative::digest_metered("native-k01-owner-clinical-preparation-only/v1",a,&mut |n|b.charge(n.max(1),0)))?;
        if prepared.get("assessmentDigest").is_some_and(|pin|pin!=&digest){
            return Err("E_INTEGRITY: retained clinical approval digest changed".into());
        }
        Ok(digest)
    }

    fn checked_clinical_observations(&self,a:&Value,native:&Value,b:&mut Budget<'_>)->Result<()>{
        let r=&a["report"];let p=&a["clinicalPanel"];
        let authority=&r["reviewer"];
        let source=self.source_at(operative::field(authority,"namespace")?,operative::field(authority,"revision")?)?;
        let body=&r["body"];
        if source.authority()!=AuthorityState::Authorized||source.manifest().chunk_digest()?.to_string()!=authority["signedManifestChunk"]||
            r["schema"]!="asterion.independently-measured-private-clinical-pairs/1"||
            r["panel"]!=json!({"namespace":a["namespace"],"revision":p["revision"],"object":p["object"],"manifestChunk":p["manifestChunk"]})||
            r["scope"]!="registered-landmarks-and-visible-palette-only"||r["wholeBodyEstablished"]!=false||
            r["canonicalMutation"]!=false||r["empiricalAcceptance"]!=false||
            body["mesh"]!=native["data"]["creatorEditableBodyPreview"]["object"]||
            body["report"]!=native["data"]["creatorClinicalObservation"]["object"]||
            body["cameras"].as_array().is_none_or(|v|v.len()!=2||v[0]==v[1])||
            r["studies"].as_array().is_none_or(|v|v.len()!=2||v[0]["rgbaSha256"]==v[1]["rgbaSha256"]||
                v[0]["pngSha256"]==v[1]["pngSha256"]||v[0]["object"]==v[1]["object"])||
            r["atlas"]["slot"]!="character.clinical"||r["atlas"]["measurements"].as_array().is_none_or(|v|v.len()!=2)||
            a["model"]!=single(native,"character.model")?||a["model"]==body["mesh"]{
            return Err("E_EVIDENCE: need actual private observer, signed paired registrations, atlas and separate canonical model".into());
        }
        Digest::from_str(operative::field(&r["atlas"],"sha256")?)?;
        let signed=PackageSnapshot::new(source);
        let observed=r["observed"].as_array().filter(|v|!v.is_empty()&&v.len()<=8)
            .ok_or("E_EVIDENCE: actual independently paired feature measurements")?;
        let mut seen=BTreeSet::new();
        for pair in observed{
            if !seen.insert(operative::field(pair,"feature")?)||pair["triangleMetres"].as_array().is_none_or(|v|v.len()!=3)||
                pair["barycentricEnclosure"].as_array().is_none_or(|v|v.len()!=3){
                return Err("E_EVIDENCE: unique independently registered body locations".into());
            }
            let mut roots=BTreeSet::new();let mut originals=BTreeSet::new();
            for (i,role) in ROLES.into_iter().enumerate(){
                let id=operative::field(&pair["registrations"],role)?;
                let row=signed.record("objects",id,b)?.ok_or("E_EVIDENCE: independent signed clinical registration")?;
                let registration=&row["payload"];let study=&r["studies"][i];let samples=&r["atlas"]["measurements"][i];
                let capture=operative::field(registration,"captureRoot")?;
                let enrollment=operative::field(registration,"evidenceRoot")?;
                let original=operative::field(registration,"sourceMediaSha256")?;
                Digest::from_str(original)?;Digest::from_str(operative::field(study,"rgbaSha256")?)?;
                if registration["schema"]!="asterion.character-original-to-study-registration/1"||
                    registration["studyRevision"]!=p["revision"]||registration["studyObject"]!=study["object"]||
                    registration["studyPngSha256"]!=study["pngSha256"]||registration["studyFrame"]!=study["frame"]||
                    registration["studyUnits"]!="px"||registration["feature"]!=pair["feature"]||
                    ["component","triangle","role","rgba16"].iter().any(|k|registration["clinicalLegend"][*k]!=pair["legend"][*k])||
                    samples["role"]!=role||samples["legendInk"]!=true||samples["imageSamples"].as_u64().unwrap_or(0)==0||
                    !originals.insert(original.to_owned())||!roots.insert(capture.to_owned())||!roots.insert(enrollment.to_owned())||
                    [capture,enrollment].iter().any(|root|body["cameras"][0]==*root||body["cameras"][1]==*root){
                    return Err("E_EVIDENCE: actual registration, pigment or distinct held-out image changed".into());
                }
            }
        }
        // The measurement report is deliberately insufficient. These separate
        // findings belong to the independent reviewer, not to the constructor.
        for item in ["identityAndIntrinsicProportions","neutralPoseIndependentOfCostume","ageAppropriateNonsexual",
                "fullBodyAndPerspectives","agreementWithActualModel","paletteMaterialsAndLegends",
                "artisticQualityAndIndependence","provenanceAndUncertainty"]{
            let finding=&a["findings"][item];
            if finding["verdict"]!="accept-for-candidate"||operative::field(finding,"rationale")?.trim().is_empty(){
                return Err("E_EVALUATION: full independent clinical and artistic assessment is required".into());
            }
        }
        Ok(())
    }

    pub(in crate::native_session::creator) fn creator_prepare_clinical(&mut self,work:&Work,configuration:&Value,
            state:&mut Value,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let a=&q["assessment"];let pins=&a["clinicalPanel"];
        let prior=&state["candidate"];let t=target(configuration,&state["request"])?;
        if q.as_object().is_none_or(|v|v.keys().any(|key|!matches!(key.as_str(),
                "method"|"operation"|"job"|"assessment"|"reviewerProof"|"ownerProof"|"consumerRevision"|"budget"|"maximumReplyBytes")))||
            pins.as_object().is_none_or(|v|v.len()!=6||v.contains_key("retainedAfter"))||
            state["phase"]!="rejected"||prior["privateClinicalDraft"]!=true||prior["nativeProfileValid"]!=false||
            state["pending"]["missingRole"]!="character.clinical"||state["pending"]["privatePanelAvailableForConstruction"]!=true||
            !state["clinicalPreparation"].is_null()||!state["review"].is_null()||!state["closure"].is_null()||
            state["inspection"]!=json!([])||state["observations"]!=json!([])||
            !state["experienceCapturePending"].is_null()||experience::pending(state)?!=0||
            a["job"]!=state["id"]||a["identity"]!=state["request"]["identity"]||a["namespace"]!=prior["namespace"]||
            !store::initial_clinical_source(configuration,state,t,b)?{
            return Err("E_PERMISSION: exact rejected no-plate source, resolved memory and explicit clinical approvals required".into());
        }
        let (plan,digest)=self.creator_plan(configuration,&state["request"],b)?;
        if state["planDigest"]!=digest||state["plan"]!=plan{return Err("E_STALE: signed clinical review policy changed".into());}
        drop(plan);review_plan(state)?;
        let approval=self.creator_check_clinical_signatures(configuration,q,b)?;
        self.creator_check_evidence_grants(configuration,state,b)?;
        let root=Path::new(operative::field(prior,"candidateFile")?);
        if root.parent()!=Some(work.root.as_path())||!std::fs::symlink_metadata(root)?.file_type().is_file(){
            return Err("E_AUTHORITY: original private clinical parent must be a retained job file".into());
        }
        let (hash,size)=store::digest_file(root,configuration["maximumCandidateBytes"].as_u64().unwrap_or(0),b)?;
        if prior["candidateSha256"]!=hash||prior["candidateBytes"]!=size{return Err("E_STALE: private K01 parent bytes".into());}
        let inspected=json!({"method":"nativeCreator","operation":"preview","job":state["id"],"clinicalPanel":pins});
        self.preview_clinical_panel(work,configuration,state,&inspected,b)?;
        let child=self.candidate_preview.take().ok_or("E_UNAVAILABLE: reopened private clinical panel")?;
        let retained=child.resident_bytes()?;
        let _child=self.reserve_external(retained)?;
        let free=b.limits.memory_bytes.checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: clinical observation metadata")?
            .min(self.available_memory()?);
        let workspace=free/2;
        let _workspace=self.reserve_external(workspace)?;
        let views=b.with_memory_cap(workspace/8,|b|{
            self.checked_clinical_observations(a,&state["native"],b)?;
            assemble_clinical_pair(&child.source,work,configuration,&mut state["native"],a,&approval,b)
        })?;
        drop(child);drop(_child);
        state["clinicalPreparation"]=json!({"assessment":a,"assessmentDigest":approval,"reviewerProof":q["reviewerProof"],
            "ownerProof":q["ownerProof"],"privateSource":state["candidate"],"privateSourceDigest":state["candidateDigest"]});
        // Input spans, the unchanged original, the signed pair and their
        // approvals remain separately recoverable after a failed write.
        b.with_memory_cap(free-workspace,|b|self.creator_materialize(work,configuration,state,b,cancel))?;
        if state["candidate"]["nativeProfileValid"]!=true||state["candidate"]["published"]!=false||
            state["candidate"]["privateClinicalDraft"]==true||state["candidate"]["revision"]==pins["revision"]||
            state["candidate"]["revision"]==state["clinicalPreparation"]["privateSource"]["revision"]{
            return Err("E_INTEGRITY: expected a new independently inspectable ordinary K01 only".into());
        }
        state["candidate"]["clinicalStudies"]=views;
        state["phase"]=json!("inspection");state["pending"]=Value::Null;
        b.check()
    }
}

// Authenticated bounded spans, not a caller path, an unbounded JSON PNG
// expansion or an alias to a private source file in a published package.
fn retain_png(work:&Work,source:&PackageSnapshot,native:&mut Value,asset:&Value,b:&mut Budget<'_>)->Result<()>{
    let mut hash=Sha256::new();let mut logical=0u64;
    let size=asset["size"].as_u64().filter(|n|*n>0).ok_or("E_MEDIA: signed clinical artifact extent")?;
    for span in asset["chunks"].as_array().ok_or("E_MEDIA: signed clinical PNG segments")?{
        let pin=operative::field(span,"chunk")?;
        let digest=Digest::from_str(pin)?;
        let info=source.reader.reference(digest)?;
        let n=info.raw_bytes;
        if span.as_object().is_none_or(|v|v.len()!=3)||span["kind"]!=ChunkKind::NATIVE.0||span["bytes"]!=n||
            info.kind!=ChunkKind::NATIVE||n==0||n>b.limits.memory_bytes/4{
            return Err("E_INTEGRITY: complete bounded native clinical PNG chunk required".into());
        }
        logical=logical.checked_add(n).filter(|v|*v<=size).ok_or("E_INTEGRITY: signed clinical PNG coverage")?;
        let chunk={
            let maximum=b.limits.memory_bytes/2;let cancel=b.cancellation();
            let debit=std::cell::RefCell::new(&mut *b);
            source.reader.get_metered(digest,maximum,cancel,&|work,bytes|debit.borrow_mut().charge(work,bytes))?
        };
        b.charge(n.checked_mul(3).ok_or("E_LIMIT: clinical artifact digest")?,0)?;
        hash.update(&chunk.bytes);
        let sha=format!("{:x}",Sha256::digest(&chunk.bytes));let path=work.root.join(format!("candidate-span-{pin}"));
        match std::fs::symlink_metadata(&path){
            Ok(m) if m.file_type().is_file()=>{
                if store::digest_file(&path,n,b)?!=(sha.clone(),n){return Err("E_INTEGRITY: retained clinical PNG span changed".into());}
            },
            Err(e) if e.kind()==std::io::ErrorKind::NotFound=>{
                work.admit_growth(n.checked_mul(2).ok_or("E_LIMIT: signed clinical span staging")?,b)?;
                input_store::retain_output(b,n)?;operative::durable::create_immutable(&path,&chunk.bytes)?;
            },
            _=>return Err("E_PERMISSION: clinical artifact staging requires a regular private file".into()),
        }
        let parts=native["chunks"].as_array_mut().ok_or("E_INCOMPLETE: K01 candidate chunks")?;
        parts.push(json!({"kind":ChunkKind::NATIVE.0,"expectedDigest":pin,
            "acquisitionCandidateSpan":{"sha256":sha,"nativeDigest":pin,"bytes":n}}));
        if native["evidenceRoots"].is_null(){native["evidenceRoots"]=json!([]);}
        native["evidenceRoots"].as_array_mut().ok_or("E_INCOMPLETE: K01 evidence roots")?.push(json!(pin));
        let roots=&mut native["exports"]["asterion.profile"]["closureRoots"];
        if roots.is_null(){*roots=json!([]);}
        roots.as_array_mut().ok_or("E_INCOMPLETE: signed profile closure")?.push(projection(&ChunkRef::from_chunk(&chunk).value())?);
    }
    if logical!=size||format!("{:x}",hash.finalize())!=asset["sha256"]{return Err("E_INTEGRITY: actual clinical PNG digest".into());}
    Ok(())
}

fn assemble_clinical_pair(source:&PackageSnapshot,work:&Work,configuration:&Value,native:&mut Value,
        a:&Value,approval:&str,b:&mut Budget<'_>)->Result<Value>{
    let ns=source.namespace();let pins=&a["clinicalPanel"];let r=&a["report"];
    let panel=source.record("objects",operative::field(pins,"object")?,b)?.ok_or("E_INCOMPLETE: signed private clinical panel")?;
    let views=panel["payload"]["studies"].as_array().filter(|rows|rows.len()==2).ok_or("E_EVIDENCE: exact retained pair")?;
    let identity=single(native,"character.identity")?.to_owned();
    let canonical=single(native,"character.canonical")?.to_owned();
    let profile=operative::field(native,"profile_id")?.to_owned();
    let model=operative::field(a,"model")?;
    if native["data"]["clinicalStudyPair"].is_object()||native["data"]["character"]["identity"]["canonicalForm"]!=a["identity"]||
        native["records"]["objects"][&identity]["kind"]!="Object"||
        !native["records"]["objects"][&identity]["payload"].is_object()||identity==profile||identity==canonical||
        model==identity||model==canonical||native["records"]["objects"][model]["kind"]!="Object"||
        !native["records"]["objects"][model]["payload"].is_object()||
        panel["payload"]["source"]["semanticDigest"]!=native["data"]["creatorClinicalObservation"]["digest"]{
        return Err("E_INTEGRITY: original-bound clinical source or canonical Character model changed".into());
    }
    let ids=json!({"fit":study_id(ns,approval,"candidate-fit")?,"heldout":study_id(ns,approval,"candidate-heldout")?,"model":model});
    for (i,role) in ROLES.into_iter().enumerate(){
        let view=&views[i];let observed=&r["studies"][i];
        let id=operative::field(&ids,role)?;
        let resource=study_id(ns,approval,&format!("candidate-{role}-png"))?;
        let drawing=source.record("objects",operative::field(view,"study")?,b)?.ok_or("E_INCOMPLETE: actual original clinical drawing")?;
        let mut media=source.record("objects",operative::field(view,"resource")?,b)?.ok_or("E_INCOMPLETE: actual clinical PNG")?;
        let data=&drawing["payload"];let editable=&data["native"];let artifact=&media["payload"];
        let live=crate::native_program::value_bytes(&drawing,b.limits.memory_bytes,0)?;
        b.charge(live,0)?;
        if view["role"]!=role||view["study"]!=study_id(ns,operative::field(pins,"panelPin")?,role)?||
            view["resource"]!=study_id(ns,operative::field(pins,"panelPin")?,&format!("{role}-png"))?||
            view["study"]!=observed["object"]||view["resource"]!=observed["resource"]||view["canvas"]!=observed["canvas"]||
            drawing["type"]!="character:unaccepted-native-clinical-view"||data["resource"]!=view["resource"]||
            data["sourceCandidate"]!=panel["payload"]["source"]||data["producer"]!=configuration["privateClinicalProducer"]||
            data["camera"]["view"]!=role||data["camera"]["capture"]!=r["body"]["cameras"][i]||
            data["frame"]!=format!("native-private-clinical-{role}-pixels")||data["frame"]!=observed["frame"]||data["units"]!="px"||
            data["editableDrawingDigest"]!=view["editableDrawingDigest"]||drawing_digest(editable,b)?!=view["editableDrawingDigest"]||
            editable["nativeConstruction"]["schema"]!="asterion.analytic-drawing-state/1"||
            !editable["nativeConstruction"]["state"].is_object()||data["empiricalAcceptance"]!=false||
            PIXEL_FIELDS.iter().any(|k|data.get(*k)!=editable.get(*k))||
            data["palette"]!=editable["palette"]||data["legend"]!=editable["legend"]||
            data["palette"]["swatches"].as_array().is_none_or(|v|v.is_empty()||
                data["legend"]["entries"].as_array().is_none_or(|entries|entries.len()!=v.len())||
                r["atlas"]["measurements"][i]["signedLegendEntries"]!=v.len()as u64)||
            media["type"]!="media:image"||artifact["origin"]!="asterion-developed-unaccepted-clinical-study"||
            artifact["mime"]!="image/png"||artifact["sha256"]!=observed["pngSha256"]||
            artifact["width"]!=data["width"]||artifact["height"]!=data["height"]||
            view["canvas"]!=json!([data["width"],data["height"]])||
            ["paths","layers"].iter().all(|k|data[*k].as_array().is_none_or(Vec::is_empty))||
            native["records"]["objects"].get(id).is_some()||native["records"]["objects"].get(&resource).is_some(){
            return Err("E_INTEGRITY: approved perspectives differ from the signed learned views or collide with existing content".into());
        }
        retain_png(work,source,native,artifact,b)?;
        // The raw PNG is a distinct provenance attachment. It is neither
        // a copied layer nor the source of the editable study presentation.
        let mut plate=json!({"title":if i==0{"Anatomical study · Fit view"}else{"Anatomical study · Held-out view"},
            "clinicalPerspective":role,"clinicalPeer":ids[ROLES[1-i]],"independent":true,
            "construction":{"method":"owned-E01-native-drawing","producer":data["producer"],
                "receiptDigest":data["producerReceiptDigest"],"drawingDigest":data["editableDrawingDigest"]},
            "provenance":{"rawPng":resource,"rawSha256":artifact["sha256"],"panelRevision":pins["revision"],
                "panelPin":pins["panelPin"],"assessmentDigest":approval,"sourceCandidate":data["sourceCandidate"]}});
        for field in PIXEL_FIELDS.into_iter().chain(["frame","units","palette","legend","camera"]){
            plate[field]=data[field].clone();
        }
        plate["nativeConstruction"]=editable["nativeConstruction"].clone();
        // Keep both E09 identity catalogs in sync for later frozen
        // operation selection and enrichment. Do not rewrite the original
        // producer proposal or replace an existing semantic key.
        for (key,value) in [(format!("creator-clinical-{role}"),id),(format!("creator-clinical-{role}-png"),resource.as_str())]{
            if native["identities"].get(&key).is_some()||native["data"]["constructionIdentityMap"].get(&key).is_some(){
                return Err("E_CONFLICT: an earlier construction already owns this clinical identity".into());
            }
            if !native["identities"].is_object()||!native["data"]["constructionIdentityMap"].is_object(){
                return Err("E_INCOMPLETE: prepared clinical content needs the original E09 identity catalogs".into());
            }
            native["identities"][&key]=json!(value);
            native["data"]["constructionIdentityMap"][&key]=json!(value);
        }
        media["id"]=json!(resource);
        native["records"]["objects"][&resource]=media;
        native["records"]["objects"][id]=json!({"id":id,"kind":"Object","type":"native:representation","authority":ns,"payload":plate});
    }
    // Preserve the clinical singleton. The independent second perspective
    // is also an ordinary selectable, expandable signed detail illustration.
    native["content"]["character.clinical"]=json!([ids["fit"]]);
    let details=&mut native["content"]["character.details"];
    if details.is_string(){*details=json!([details.as_str()]);}
    details.as_array_mut().ok_or("E_INCOMPLETE: actual pre-existing detail illustrations")?.push(ids["heldout"].clone());
    if let Some(labels)=native["data"]["character"]["detailRoles"].as_array_mut(){
        if labels.iter().any(|v|v=="clinical-heldout"){return Err("E_CONFLICT: Character detail identity already occupied".into());}
        labels.push(json!("clinical-heldout"));
    }
    for office in ["domain","identity"]{
        let reps=if office=="domain"{&mut native["data"]["character"]["identity"]["representations"]}
            else{&mut native["records"]["objects"][&identity]["payload"]["representations"]};
        if reps.is_null(){*reps=json!({});}
        if !reps.is_object()||(!reps["canonical"].is_null()&&reps["canonical"]!=canonical)||
            (!reps["model"].is_null()&&reps["model"]!=model)||
            !reps["clinical"].is_null()||!reps["detail/clinical-heldout"].is_null(){
            return Err("E_CONFLICT: cannot overwrite any original Character representation".into());
        }
        reps["canonical"]=json!(canonical);reps["model"]=json!(model);
        reps["clinical"]=ids["fit"].clone();reps["detail/clinical-heldout"]=ids["heldout"].clone();
    }
    native["data"]["clinicalStudyPair"]=json!({"schema":"asterion.clinical-study-pair/1","studies":ids,
        "panelRevision":pins["revision"],"panelPin":pins["panelPin"],"assessmentDigest":approval,
        "annotationRevision":r["reviewer"]["revision"],"annotationNamespace":r["reviewer"]["namespace"]});
    for field in ["data","content"]{
        native["records"]["objects"][&profile]["payload"][field]=native[field].clone();
    }
    Ok(ids)
}
