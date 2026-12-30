//! Host-only private component storage. The signed index selects hashes, never
//! paths. Reuse the learning journal lock, weighted corpus schedule and native
//! immutable span/optimizer machinery without opening a Creator document.
use super::{check_fields, exact, json, operative, parse, Budget, Digest, Result, Value};
use crate::{
    native_session::{
        acquisition_storage::{verify_retained_checkpoint, Storage},
        corpus_acquisition::expected_window,
        learning_cycle::Work,
    },
    owned_training::SampleBatch,
};
use sha2::{Digest as Hash, Sha256};
use std::{
    collections::BTreeMap,
    fs::{self, File},
    io::Read,
    path::PathBuf,
    sync::Arc,
};

#[path = "initial_geometry.rs"]
mod geometry;
#[path = "initial_animation.rs"]
mod animation;
#[path = "initial_image.rs"]
mod image;
pub(crate) use image::{visual_fields,visual_field_pages,visual_selected_page,visual_relational_pages,visual_scoped_relational_pages,visual_relational_selected_page,visual_spatial_selected_page,RELATIONAL_PAGES,typed_geometry};
#[path = "initial_original.rs"]
mod original;
#[path = "initial_recognition.rs"]
mod recognition;
#[path = "initial_creator_text.rs"]
mod creator_text;

pub(super) fn project_held_creator(request:&Value,role:&str,row:&mut Value,b:&mut Budget<'_>)->Result<()>{
    creator_text::project(request,role,row,b)
}

pub(super) const DOMAIN: &str = "asterion.initial-native-acquisition/2";
pub(super) const RECEIPT: &str = "asterion.initial-native-progress/2";
#[path = "initial_voice.rs"]
mod voice;
pub(super) use voice::spoken_flow::{verify as verify_spoken_flow,verify_performance as verify_spoken_performance,performance_options as spoken_performance_options};
#[path = "initial_voice_labels.rs"]
pub(super) mod voice_labels;
pub(super) struct Grant {
    pub root: PathBuf,
    pub maximum: u64,
    pub verify: bool,
}
// Authentication, optimizer readback, verification and lowering can each
// traverse the checkpoint. Meter logical reads independently of resident RAM.
// Preserve existing small-job policy and never use this to grow a write grant.
pub(super) fn read_window(maximum:u64)->Result<u64>{
    if !(4<<20..=9_007_199_254_740_991u64).contains(&maximum){
        return Err("E_PERMISSION: private job byte count outside exact signed wire range".into());
    }
    Ok((maximum*8).max(2u64<<30))
}
impl Grant {
    pub fn open(&self, request: &Value, b: &mut Budget<'_>) -> Result<Work> {
        let job = operative::field(request, "job")?;
        let directory = self
            .root
            .parent()
            .ok_or("E_PERMISSION: private component directory")?;
        if !(4 << 20..=9_007_199_254_740_991u64).contains(&self.maximum)
            || !self.root.is_absolute()
            || self.root.file_name().and_then(|v| v.to_str()) != Some("spans")
            || directory.file_name().and_then(|v| v.to_str()) != Some(job)
            || directory
                .parent()
                .and_then(|v| v.file_name())
                .and_then(|v| v.to_str())
                != Some("nexus-creator-components")
            || self.root.canonicalize()? != self.root
            || !self.root.is_dir()
        {
            return Err("E_PERMISSION: exact dedicated private job storage required".into());
        }
        match fs::symlink_metadata(self.root.join("LOCK")) {
            Ok(info) if info.file_type().is_file() => {}
            Err(e) if !self.verify && e.kind() == std::io::ErrorKind::NotFound => {}
            _ => return Err("E_PERMISSION: missing or invalid private journal lock".into()),
        }
        let work = Work::open(
            &json!({"journal":directory,"maximumJournalBytes":self.maximum,"maximumStateBytes":self.maximum.min(super::JournalBudget::from_memory(b.limits.memory_bytes).progress as u64)}),
            "spans",
            !self.verify,
        )?;
        if work.root != self.root {
            return Err("E_INTEGRITY: acquired journal root changed".into());
        }
        if work.storage_footprint(b)?.bytes > self.maximum {
            return Err("E_RESOURCE_EXHAUSTED: private job storage".into());
        }
        Ok(work)
    }
}

// Existing V2 signed wire maximum. The sample's tensor envelope, source
// checks and the process's live parser workspace remain separate grants.
pub(super) const SAMPLE_WIRE:u64=4<<20;

pub(super) fn check_reference(row: &Value) -> Result<()> {
    exact(row, &["stage", "evidence", "sampleSha256", "sampleBytes"])?;
    let digest: Digest = operative::field(row, "sampleSha256")?.parse()?;
    if digest == Digest::default()
        || row["sampleBytes"]
            .as_u64()
            .is_none_or(|n| n == 0 || n > SAMPLE_WIRE)
    {
        return Err("E_TYPE: bounded immutable sample reference".into());
    }
    Ok(())
}

// Check the signed last observation independently of the optimizer state.
// A valid signature may predate the streamed node/sample counter correction.
// Never rewrite that history or use a stale receipt as a continuation.
fn check_last_sample(receipt: &Value, request: &Value, step: u64) -> Result<()> {
    let stages = request["proposal"]["acquisition"]["stages"]
        .as_array()
        .filter(|s| !s.is_empty() && s.len() <= 128)
        .ok_or("E_MODEL: bounded acquisition curriculum")?;
    let cursors = receipt["checkpoint"]["cursors"]
        .as_object()
        .filter(|c| c.len() == stages.len() && step != 0)
        .ok_or("E_STALE: exact stage cursor set required")?;
    let samples = request["samples"]
        .as_array()
        .ok_or("E_TYPE: signed sample index")?;
    let total = stages.iter().try_fold(0u64, |sum, s| {
        s["weight"]
            .as_u64()
            .filter(|w| *w > 0)
            .and_then(|w| sum.checked_add(w))
            .ok_or("E_MODEL: positive bounded schedule weights")
    })?;
    let teacher=crate::owned_training::response_spec(&receipt["refinementBase"]["capacityMigration"]);
    let mut matched=0u64;
    let mut start = 0;
    let last = &receipt["last"];
    for (i, stage) in stages.iter().enumerate() {
        let name = format!("stage-{i}");
        let weight = stage["weight"].as_u64().ok_or("E_MODEL: stage weight")?;
        // A stage consumes its contiguous weighted interval in each cycle.
        // All products and partial sums are bounded by step or total.
        let consumed = (step / total) * weight + (step % total).saturating_sub(start).min(weight);
        if cursors.get(&name).and_then(Value::as_u64) != Some(consumed) {
            return Err("E_STALE: stage cursor disagrees with signed curriculum".into());
        }
        if teacher.is_some_and(|t|t["graph"]==stage["entry"]){
            let cadence=request["proposal"]["acquisition"]["checkpoint_every"].as_u64().filter(|v|*v>0)
                .ok_or("E_INTEGRITY: missing transfer cadence")?;
            let prior=((step-1)/cadence)*cadence;
            matched+=consumed-((prior/total)*weight+(prior%total).saturating_sub(start).min(weight));
        }
        let end = start + weight;
        if (start..end).contains(&((step - 1) % total)) {
            let mut selected = samples
                .iter()
                .filter(|row| row["stage"].as_str() == Some(name.as_str()));
            let count = selected.clone().count();
            if count == 0 || consumed == 0 {
                return Err("E_EVIDENCE: selected stage has no observed sample".into());
            }
            let ordinal = (consumed - 1) % count as u64;
            let source = selected
                .nth(ordinal as usize)
                .ok_or("E_EVIDENCE: missing selected sample")?;
            if last["stage"] != name
                || last["sample"].as_u64() != Some(ordinal)
                || last["evidence"] != source["evidence"]
            {
                return Err(
                    "E_STALE: last observation differs from the signed sample cursor".into(),
                );
            }
        }
        start = end;
    }
    if let Some(spec)=teacher{
        let record=&receipt["responseTransfer"];
        if record["schema"]!="asterion.activation-replay/1"||record["observations"]!=matched||
            record["operator"]!=spec["matchResponse"]||record["component"]!=spec["id"]||
            record["graph"]!=spec["graph"]||record["preservationEstablished"]!=false||
            record["sumWeightedLoss"].as_f64().is_none_or(|v|!v.is_finite()||v<0.0||matched==0&&v!=0.0){
            return Err("E_INTEGRITY: response observation differs from the signed teaching window".into())
        }
    }else if receipt.get("responseTransfer").is_some(){
        return Err("E_PERMISSION: unexpected response replay".into())
    }
    Ok(())
}

pub(super) fn check_catalog(receipt: &Value, request: &Value) -> Result<()> {
    crate::native_acceleration::check_matrix_receipt(request,receipt)?;
    crate::native_acceleration::check_training_receipt(request,receipt)?;
    let saved = &receipt["checkpoint"];
    let catalog = request["proposal"]["architecture"]["parameters"]
        .as_object()
        .ok_or("E_TYPE: component topology")?;
    let rows = saved["parameters"]
        .as_object()
        .ok_or("E_TYPE: retained parameters")?;
    let step = saved["step"].as_u64().ok_or("E_TYPE: acquired step")?;
    if rows.len() != catalog.len()
        || saved["schema"] != "asterion.native-acquisition-checkpoint/1"
        || step
            > request["proposal"]["acquisition"]["steps"]
                .as_u64()
                .ok_or("E_TYPE: steps")?
    {
        return Err("E_INTEGRITY: exact private acquired checkpoint".into());
    }
    check_last_sample(receipt, request, step)?;
    if let Some(origin)=receipt.get("recoveryBase"){
        if !receipt["refinementBase"].is_null(){return Err("E_INTEGRITY: competing inherited learning origins".into())}
        super::recovery::check_base(origin,request,&receipt["signerSha256"])?;
    }
    let base=&receipt["refinementBase"];
    let mut fresh=std::collections::BTreeSet::new();
    if !base.is_null(){
        let mut fields=vec!["schema","requestSha256","checkpointSha256","signerSha256","parameters"];
        if let Some(evidence)=base.get("priorEvidence"){
            super::lineage_roots(evidence)?;fields.push("priorEvidence");
        }
        if let Some(growth)=base.get("capacityMigration"){
            if growth["schema"]!=super::architecture_growth::RECORD&&growth["schema"]!=super::refinement::VOICE_TRANSFER&&growth["schema"]!=super::refinement::WRITING_TRANSFER&&growth["schema"]!=super::visual_pretraining::TRANSFER&&growth["schema"]!=super::paired_visual_growth::RECORD&&growth["schema"]!=super::text_foundation::SCHEMA&&growth["newLearnedParameters"]!=0{return Err("E_INTEGRITY: incompatible parameter growth".into())}
            match growth["schema"].as_str(){
                Some(super::architecture_growth::RECORD)=>{
                    fresh=super::architecture_growth::check_record(growth,request)?;
                },
                Some(super::refinement::VOICE_EXTRACT)=>{
                    super::refinement::check_voice_extract_record(growth,request)?;
                    if growth["source"]["requestSha256"]!=base["requestSha256"]||growth["source"]["checkpointSha256"]!=base["checkpointSha256"]{return Err("E_INTEGRITY: full Acoustic parent changed".into())}
                },
                Some(super::refinement::VOICE_TRANSFER)=>{
                    fresh=super::refinement::check_voice_transfer_record(growth,request)?;
                    if growth["source"]["requestSha256"]!=base["requestSha256"]||growth["source"]["checkpointSha256"]!=base["checkpointSha256"]{
                        return Err("E_INTEGRITY: acoustic initialization parent receipt changed".into())
                    }
                },
                Some(super::refinement::WRITING_TRANSFER)=>{
                    fresh=super::refinement::check_writing_transfer_record(growth,request)?;
                    if growth["source"]["requestSha256"]!=base["requestSha256"]||growth["source"]["checkpointSha256"]!=base["checkpointSha256"]{
                        return Err("E_INTEGRITY: Writing initialization parent receipt changed".into());
                    }
                },
                Some(super::text_foundation::SCHEMA)=>{
                    fresh=super::text_foundation::check_record_roster(growth,request)?;
                    if growth["source"]["requestSha256"]!=base["requestSha256"]||growth["source"]["checkpointSha256"]!=base["checkpointSha256"]{return Err("E_INTEGRITY: exact signed text transfer ancestor".into());}
                },
                Some(super::visual_pretraining::TRANSFER)=>{
                    fresh=super::visual_pretraining::check_transfer(growth,request)?;
                    if growth["source"]["requestSha256"]!=base["requestSha256"]||growth["source"]["checkpointSha256"]!=base["checkpointSha256"]{
                        return Err("E_INTEGRITY: visual initialization parent receipt changed".into())
                    }
                },
                Some(super::paired_visual_growth::RECORD)=>{
                    fresh=super::paired_visual_growth::check_record(growth,request)?;
                },
                Some(super::refinement::ACOUSTIC_CODEC_WINDOW)=>{
                    super::refinement::check_acoustic_codec_window_record(growth,request)?;
                    let pin=&request["proposal"]["architecture"]["source"]["componentAcousticParent"];
                    if pin["requestSha256"]!=base["requestSha256"]||pin["checkpointSha256"]!=base["checkpointSha256"]{
                        return Err("E_INTEGRITY: acoustic codec window parent changed".into())
                    }
                },
                Some(super::refinement::ACOUSTIC_WINDOW)=>{
                    super::refinement::check_acoustic_window_record(growth,request)?;
                    let pin=&request["proposal"]["architecture"]["source"]["componentAcousticParent"];
                    if pin["requestSha256"]!=base["requestSha256"]||pin["checkpointSha256"]!=base["checkpointSha256"]{
                        return Err("E_INTEGRITY: acoustic window parent changed".into())
                    }
                },
                Some("asterion.writing-window-growth/1"|"asterion.writing-window-growth/2"|"asterion.writing-window-growth/3") if request["profile"]=="E07"=>{
                    let expanded=growth["schema"]=="asterion.writing-window-growth/2";
                    let teaching=growth["schema"]=="asterion.writing-window-growth/3";
                    if teaching{exact(growth,&["schema","previous","next","newLearnedParameters","qualityEvaluated","resourceDerived","previousTeaching","nextTeaching"])?;}
                    else if expanded{exact(growth,&["schema","previous","next","newLearnedParameters","qualityEvaluated","resourceDerived"])?;}
                    else{exact(growth,&["schema","previous","next","newLearnedParameters","qualityEvaluated"])?;}
                    let from:[u64;2]=serde_json::from_value(growth["previous"].clone())?;
                    let to:[u64;2]=serde_json::from_value(growth["next"].clone())?;
                    let programs=&request["proposal"]["architecture"]["programs"];
                    if (!teaching&&from==to)||from[0]<2944||from[1]<256||(!teaching&&expanded!=(to[0]>8192||to[1]>2048))||(expanded||teaching)&&growth["resourceDerived"]!=true||growth["qualityEvaluated"]!=false||
                        (0..2).any(|i|from[i]>to[i]||to[i]%128!=0||programs[["request-encoder","request-decoder"][i]]["inputs"]["tokens"]["shape"][1]!=to[i]){
                        return Err("E_INTEGRITY: Writing migration".into())
                    }
                    if teaching{
                        let old=growth["previousTeaching"].as_u64().filter(|n|*n>=256&&*n%128==0).ok_or("E_SHAPE: old Writing teaching positions")?;
                        let new=growth["nextTeaching"].as_u64().filter(|n|*n>=256&&*n%128==0).ok_or("E_SHAPE: next Writing teaching positions")?;
                        if old==new||growth["newLearnedParameters"]!=0{return Err("E_INTEGRITY: Writing teaching migration".into())}
                        for role in ["discourse-plan","discourse-revision","language-realization","document-revision","semantic-repair","duplex-semantic-parser","semantic-entailment"]{
                            let ports=programs[role]["inputs"].as_object().ok_or("E_MODEL: Writing teaching ports")?;
                            if ports.is_empty()||ports.values().any(|port|port["shape"]!=json!([1,new])){
                                return Err("E_INTEGRITY: Writing teaching migration port".into())
                            }
                        }
                    }
                },
                Some("asterion.visual-grid-growth/1"|"asterion.causal-window-growth/1") if matches!(request["profile"].as_str(),Some("E01"|"E02"))=>{
                    exact(growth,&["schema","changes","newLearnedParameters"])?;
                    let changes=growth["changes"].as_array().filter(|v|!v.is_empty()&&v.len()<=3).ok_or("E_LIMIT: growth record")?;
                    let mut graphs=std::collections::BTreeSet::new();
                    for change in changes{
                        let graph=operative::field(change,"graph")?;
                        if !graphs.insert(graph){return Err("E_INTEGRITY: duplicate growth".into())}
                        if graph=="visual-lattice"{
                            let from:[u64;2]=serde_json::from_value(change["oldGrid"].clone())?;
                            let to:[u64;2]=serde_json::from_value(change["newGrid"].clone())?;
                            if from==to||(0..2).any(|i|from[i]<16||from[i]>to[i]||to[i]>128||from[i]%8!=0||to[i]%8!=0)||
                                to[0]*to[1]>8192||change["oldLatentCells"]!=from[0]*from[1]/4||change["newLatentCells"]!=to[0]*to[1]/4||
                                change["qualityEvaluated"]!=false||change["newGrid"]!=request["proposal"]["architecture"]["source"]["imageProfile"]["extent"]{
                                return Err("E_INTEGRITY: visual lattice migration".into())
                            }
                        }else{
                            let from=change["oldWindow"].as_u64().ok_or("E_SHAPE: old query window")?;
                            let to=change["newWindow"].as_u64().ok_or("E_SHAPE: new query window")?;
                            if !matches!(graph,"analytic-drawing"|"radiometric-construction"|"radiometric-inverse")||from<2||from>=to||to>512||to%32!=0||
                                request["proposal"]["architecture"]["programs"][graph]["inputs"]["tokens"]["shape"][1]!=to{
                                return Err("E_INTEGRITY: visual token migration".into())
                            }
                        }
                    }
                    if graphs.contains("visual-lattice")!=(growth["schema"]=="asterion.visual-grid-growth/1"){
                        return Err("E_INTEGRITY: inconsistent growth kind".into())
                    }
                }
                _=>return Err("E_INTEGRITY: unsupported growth record".into())
            }
            fields.push("capacityMigration");
        }
        if let Some(origin)=base.get("optimizerRestart"){
            let resets=base["parameters"].as_object().ok_or("E_TYPE: optimizer restart catalog")?.values()
                .filter(|row|row.get("priorUpdates").is_some()).count();
            let text=base["capacityMigration"]["schema"]==super::text_foundation::SCHEMA;
            let expected=if text{"cross-profile-foundation-new-moments/1"}else if resets==catalog.len(){"authenticated-weights-missing-moments/1"}else{"component-moment-restart/1"};
            if resets==0||origin!=expected||(!text&&base.get("capacityMigration").is_some())||
                (text&&(resets!=33||catalog.keys().any(|name|base["parameters"][name].get("priorUpdates").is_some()==fresh.contains(name))))||
                request["authority"].get("refinementFocus").is_some(){return Err("E_INTEGRITY: incompatible restart".into())}
            fields.push("optimizerRestart");
        }
        exact(base,&fields)?;
        if base["schema"]!="asterion.native-refinement-base/1"||base["signerSha256"]!=receipt["signerSha256"]
            ||base["parameters"].as_object().is_none_or(|r|r.len()!=catalog.len()){
            return Err("E_INTEGRITY: exact authenticated refinement base".into());
        }
        for field in ["requestSha256","checkpointSha256","signerSha256"]{
            if operative::field(base,field)?.parse::<Digest>()?==Digest::default(){return Err("E_INTEGRITY: refinement pin".into());}
        }
    }
    let inherited=super::recovery::optimizer_origin(receipt);
    let adapter=if request["authority"].get("adapterFocus").is_some(){
        let roster=super::architecture_growth::adapter_roster(request)?;
        if base.is_null()||roster!=fresh{return Err("E_INTEGRITY: exact authenticated selective adapter predecessor".into())}
        Some(roster)
    }else{None};
    for (name, descriptor) in catalog {
        let row = rows
            .get(name)
            .ok_or("E_INTEGRITY: missing acquired parameter")?;
        if !base.is_null(){
            let prior=&base["parameters"][name];
            if base.get("optimizerRestart").is_some()&&prior.get("priorUpdates").is_some(){
                if prior["step"]!=0||prior["acquisition"]["updates"]!=0||prior["priorUpdates"].as_u64().unwrap_or(0)==0||
                    (base["capacityMigration"]["schema"]==super::text_foundation::SCHEMA&&prior["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]}))||
                    operative::field(prior,"tensorSha256")?.parse::<Digest>()?==Digest::default(){
                    return Err("E_INTEGRITY: missing restart provenance".into())
                }
            }else if fresh.contains(name){
                exact(prior,&["origin","step","acquisition","tensorSha256"])?;
                if prior["origin"]!="initialized-component/1"||prior["step"]!=0||
                    prior["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]})||
                    operative::field(prior,"tensorSha256")?.parse::<Digest>()?==Digest::default(){
                    return Err("E_INTEGRITY: fresh component cannot inherit fabricated learning history".into())
                }
            }else if prior.get("origin").is_some()||prior.get("priorUpdates").is_some()||prior["step"]==0{
                return Err("E_INTEGRITY: unmarked optimizer restart".into())
            }
        }
        if adapter.as_ref().is_some_and(|roster|!roster.contains(name)){
            let prior=&base["parameters"][name];
            if row["step"]!=prior["step"]||row["acquisition"]!=prior["acquisition"]||
                row["tensor"]["sha256"]!=prior["tensorSha256"]||row["first"]["sha256"]!=prior["firstSha256"]||
                row["second"]["sha256"]!=prior["secondSha256"]{
                return Err("E_INTEGRITY: selective component modified preserved parent weights or optimizer history".into());
            }
        }
        if row["tensor"]["sha256"] != receipt["tensorSha256"][name]
            || row["tensor"]["shape"] != descriptor["shape"]
            || row["step"].as_u64().is_none_or(|n| {
                let prior=if inherited.is_null(){Some(0)}else{inherited["parameters"][name]["step"].as_u64()};
                prior.is_none_or(|old|n<old||old.checked_add(step).is_none_or(|end|n>end))
            })
            || row["acquisition"]["updates"] != row["step"]
            || (receipt["complete"] == true
                && (row["step"] == 0
                    || row["acquisition"]["evidence"]
                        .as_array()
                        .is_none_or(Vec::is_empty)
                    || row["acquisition"]["objectives"]
                        .as_array()
                        .is_none_or(Vec::is_empty)))
        {
            return Err("E_INTEGRITY: retained parameter topology, lineage or digest".into());
        }
    }
    Ok(())
}

pub(super) fn read(work: &Work, index: &Value, b: &mut Budget<'_>) -> Result<Vec<u8>> {
    check_reference(index)?;
    let sha = operative::field(index, "sampleSha256")?;
    let bytes = index["sampleBytes"].as_u64().ok_or("E_TYPE: sample size")?;
    let path = work.root.join(format!("sample-{sha}.json"));
    let meta = fs::symlink_metadata(&path)?;
    if !meta.file_type().is_file() || meta.len() != bytes {
        return Err("E_INTEGRITY: selected sample changed type or size".into());
    }
    if bytes > b.limits.memory_bytes / 2 {
        return Err("E_RESOURCE_EXHAUSTED: signed sample read window".into());
    }
    b.charge(bytes * 3, bytes + 1)?;
    let mut file = File::open(path)?;
    let mut buffer = Vec::new();
    buffer.try_reserve_exact(bytes as usize)
        .map_err(|_|"E_RESOURCE_EXHAUSTED: signed sample buffer")?;
    buffer.resize(bytes as usize,0u8);
    let mut hash=Sha256::new();
    for block in buffer.chunks_mut(64<<10){
        b.check()?;
        file.read_exact(block)?;
        hash.update(&*block);
    }
    let mut extra=[0u8;1];
    if file.read(&mut extra)?!=0 || format!("{:x}",hash.finalize())!=sha {
        return Err("E_INTEGRITY: mismatched signed sample digest".into());
    }
    Ok(buffer)
}

fn read_parsed(work:&Work,index:&Value,b:&mut Budget<'_>)->Result<Value>{
    let raw=read(work,index,b)?;
    // Charge both the live wire and strict parsed representation until
    // ownership has passed. Only the parsed object's charge survives.
    let wire=u64::try_from(raw.capacity())?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(wire)
        .ok_or("E_RESOURCE_EXHAUSTED: signed sample wire")?;
    let parsed=parse(&raw,b);
    drop(raw);
    b.limits.memory_bytes=b.limits.memory_bytes.checked_add(wire)
        .ok_or("E_LIMIT: signed sample wire release")?;
    parsed
}

pub(super) fn verify(
    work: &Work,
    request: &Value,
    saved: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    if saved.is_null() {
        return Err("E_PERMISSION: signed progress required for readback".into());
    }
    let mut voice_observations=voice::ObservationMemo::reserve(request,b)?;
    for (index,row) in request["samples"]
        .as_array()
        .ok_or("E_TYPE: signed sample index")?.iter().enumerate()
    {
        let raw = read(work, row, b)?;
        if super::bootstrap_lower::writing_library_teacher::selected(request){
            let records=request["proposal"]["architecture"]["source"]["libraryDerivedWriting"]["rows"].as_array()
                .filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: exact narrative source records")?.len();
            let memory=b.limits.memory_bytes.saturating_sub(raw.len()as u64);
            b.with_memory_cap(memory,|b|{
                let sample=parse(&raw,b)?;
                if sample["stage"]!=row["stage"]||sample["evidence"]!=row["evidence"]{
                    return Err("E_INTEGRITY: narrative sample differs from signed index".into());
                }
                super::bootstrap_lower::writing_library_teacher::check_sample(request,index%records,&sample,b)
            })?;
        }
        geometry::verify(request, row, &raw, b)?;
        voice::verify_cached(request, row, &raw, &mut voice_observations,b)?;
        animation::verify(request, row, &raw, b)?;
        recognition::verify(request, row, &raw, b)?;
        creator_text::verify(request, row, &raw, b)?;
        image::verify(request, row, &raw, b)?;
    }
    voice_observations.release(b)?;
    verify_retained_checkpoint(&work.root, saved, b)
}

pub(super) struct Window {
    pub store: Storage,
    pub samples: SampleBatch,
    pub reads: Arc<operative::ReadMeter>,
    // Keep the exclusive lock alive until the span capability has dropped.
    work: Work,
}
impl Window {
    pub fn maximum(&self) -> u64 {
        self.work.storage
    }
    pub fn verify_checkpoint(&self, result: &Value, b: &mut Budget<'_>) -> Result<()> {
        verify_retained_checkpoint(&self.work.root, &result["checkpoint"], b)
    }
    pub fn open(
        work: Work,
        request: &Value,
        revision: &str,
        checked: &crate::owned_graph::Checked,
        saved: &Value,
        warm: Option<&Value>,
        b: &mut Budget<'_>,
    ) -> Result<Self> {
        let recipe = &checked.recipe;
        let mut stage_map = BTreeMap::new();
        for row in recipe["stages"].as_array().ok_or("E_TYPE: stages")? {
            stage_map.insert(
                operative::field(row, "name")?,
                (operative::field(row, "corpus")?, Vec::new()),
            );
        }
        for item in request["samples"]
            .as_array()
            .ok_or("E_TYPE: signed sample index")?
        {
            stage_map
                .get_mut(operative::field(item, "stage")?)
                .ok_or("E_TYPE: unknown sample stage")?
                .1
                .push(item);
        }
        let counts = stage_map
            .iter()
            .map(|(k, (_, list))| (k.to_string(), list.len() as u64))
            .collect();
        let wanted = expected_window(recipe, saved, &counts)?;
        let mut rows = BTreeMap::new();
        let maximum = request["proposal"]["acquisition"]["maximum_sample_bytes"]
            .as_u64()
            .ok_or("E_TYPE: prepared extent")?;
        let mut voice_observations=voice::ObservationMemo::reserve(request,b)?;
        for (stage, ordinal) in wanted {
            b.branch()?;
            let (corpus, refs) = stage_map.get(stage.as_str()).ok_or("E_TYPE: stage")?;
            let item = refs
                .get(usize::try_from(ordinal)?)
                .ok_or("E_TYPE: sample ordinal")?;
            let mut sample = read_parsed(&work,item,b)?;
            super::bootstrap_lower::writing_library_teacher::check_sample(request,usize::try_from(ordinal)?,&sample,b)?;
            geometry::project(request, corpus, &mut sample, b)?;
            voice::project_cached(request, corpus, &mut sample, &mut voice_observations,b)?;
            if matches!(*corpus,"waveform-flow"|"performance"){
                if let Some(wave)=voice::compact_source_wave(request,corpus,&sample,b)?{
                    // Read the same independently enrolled original used by
                    // codec acquisition. Do not copy a supplied target tensor.
                    let codec=stage_map.values().find(|(role,_)|*role=="waveform-codec")
                        .ok_or("E_EVIDENCE: missing selected Voice codec bank")?;
                    let candidates=codec.1.iter().filter(|row|row["evidence"]==json!([wave])).collect::<Vec<_>>();
                    if candidates.len()!=1{return Err("E_EVIDENCE: exact compact Voice source is ambiguous".into())}
                    let mut original=read_parsed(&work,candidates[0],b)?;
                    voice::project_cached(request,"waveform-codec",&mut original,&mut voice_observations,b)?;
                    if *corpus=="performance"{
                        if voice::spoken_flow::selected_performance(request,&sample){
                            sample["fields"]["media_valid"]=original["fields"]["media_valid"].take();
                        }
                        voice::performance::derive(request,&mut sample,&original["fields"]["media"],b)?;
                    }else{
                        sample["fields"]["media"]=original["fields"]["media"].take();
                        if voice::spoken_flow::selected(request,&sample){
                            sample["fields"]["media_valid"]=original["fields"]["media_valid"].take();
                        }
                    }
                }
            }
            recognition::project(request, &mut sample, b)?;
            creator_text::project(request, corpus, &mut sample, b)?;
            image::project(request, corpus, &mut sample, maximum, b)?;
            exact(&sample, &["stage", "evidence", "fields"])?;
            if sample["stage"] != stage || sample["evidence"] != item["evidence"] {
                return Err("E_INTEGRITY: sample source or stage differs from signed index".into());
            }
            animation::derive(request, corpus, &mut sample, maximum, b)?;
            check_fields(&sample, maximum, b)?;
            animation::check(request, corpus, &sample, b)?;
            let fields = sample.as_object_mut().ok_or("E_TYPE: sample")?;
            fields.remove("stage");
            fields.insert("corpus".into(), json!(corpus));
            fields.insert("partition".into(), json!("construction"));
            fields.insert("ordinal".into(), json!(ordinal));
            rows.insert((stage, ordinal), Arc::new(sample));
        }
        voice_observations.release(b)?;
        let mut samples = SampleBatch {
            identity: json!({"schema":DOMAIN,"requestSha256":revision}),
            counts,
            rows,
        };
        let parameter_state=warm.unwrap_or(saved);
        // This reservation covers just the authenticated live index. The
        // numerical spans and prior generations remain on disk.
        let metadata = b.limits.memory_bytes / 8;
        let store = Storage::open(
            &work.root,
            work.storage,
            (!parameter_state.is_null()).then_some(parameter_state),
            b,
        )?;
        store.admit_metadata(metadata)?;
        b.limits.memory_bytes = b
            .limits
            .memory_bytes
            .checked_sub(metadata + (1 << 20))
            .ok_or("E_RESOURCE_EXHAUSTED: span index")?;
        let reads = b.nested_read_meter((b.limits.read_bytes - b.read_bytes) / 2);
        store.grant(reads.clone(), work.storage)?;
        // The acquired codec is read through the same metered storage
        // capability as the optimizer. Never use an embedded teacher tensor.
        image::flow::derive(request, checked, parameter_state, &store, &mut samples, b)?;
        // Use the previous committed codec epoch for all detached Voice
        // targets in this slice. No unsigned weights or reference playback.
        voice::flow::derive(request, checked, saved, &store, &mut samples, b)?;
        Ok(Self {
            work,
            reads,
            samples,
            store,
        })
    }
}

#[cfg(test)]
#[test]
fn verified_sample_pressure_is_not_a_damaged_source(){
    use std::sync::atomic::AtomicBool;
    let folder=tempfile::tempdir().unwrap();
    let work=Work::open(&json!({"journal":folder.path(),"maximumJournalBytes":8388608,
        "maximumStateBytes":4194304}),"spans",true).unwrap();
    let raw=serde_json::to_vec(&json!({"example":"a".repeat((1<<20)+17)})).unwrap();
    let sha=format!("{:x}",Sha256::digest(&raw));
    let path=work.root.join(format!("sample-{sha}.json"));
    let row=json!({"stage":"stage-0","evidence":[],"sampleSha256":sha,"sampleBytes":raw.len()});
    fs::write(&path,&raw).unwrap();
    let cancel=AtomicBool::new(false);
    let mut limits=operative::Limits::default();
    limits.memory_bytes=raw.len() as u64;
    let mut tight=Budget::new(limits,&cancel);
    assert!(read(&work,&row,&mut tight).unwrap_err().to_string().starts_with("E_RESOURCE_EXHAUSTED:"));
    let mut normal=Budget::new(operative::Limits{work:raw.len() as u64*3,..operative::Limits::default()},&cancel);
    assert_eq!(read(&work,&row,&mut normal).unwrap(),raw);
    fs::write(&path,b"changed").unwrap();
    assert!(read(&work,&row,&mut tight).unwrap_err().to_string().starts_with("E_INTEGRITY:"));
    let mut malformed=row;malformed["sampleBytes"]=json!(SAMPLE_WIRE+1);
    assert!(check_reference(&malformed).unwrap_err().to_string().starts_with("E_TYPE:"));
}
