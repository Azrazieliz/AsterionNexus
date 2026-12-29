//! Independently authored first-acquisition path, not an E09 invocation.
//!
//! The trusted Android host verifies the signed request and private continuation
//! before crossing JNI. No document, authorized parent, network or filesystem
//! capability is read from the request. The stored form receives only a private
//! host work directory. Learning is real; the result has **no**
//! authority to construct, publish, sign or independently qualify any package.
//! In particular an E09 training result cannot replace the K06/D23 trial.
use crate::{
    host,
    native_kernels::tensor_for,
    native_program::value_bytes,
    neutral::identity::{Digest, NamespaceId, Profile},
    operative::{self, Budget, Limits},
    owned_graph,
    owned_inference::{Budget as Numeric, ParameterSource, Tensor},
    owned_json::StrictValue,
    owned_training, Result,
};
use jni::{
    objects::{JByteArray, JClass},
    sys::jbyteArray,
    JNIEnv,
};
use serde_json::{json, Value};
use sha2::{Digest as Hash, Sha256};
use std::{
    collections::BTreeSet,
    panic::{catch_unwind, AssertUnwindSafe},
    sync::atomic::AtomicBool,
};

#[path = "initial_sequence.rs"]
mod sequence;
#[path = "initial_laboratory_eval.rs"]
mod laboratory_eval;
#[path = "initial_recognition_supervision.rs"]
mod recognition_supervision;
#[path = "initial_visual_pretraining.rs"]
mod visual_pretraining;
#[path = "initial_e08_paired_growth.rs"]
mod paired_visual_growth;
#[path = "initial_acquisition_store.rs"]
mod storage;
#[path = "initial_seed_prefix.rs"]
mod seed_prefix;
pub(crate) use storage::{visual_fields,visual_field_pages,visual_selected_page,visual_relational_pages,visual_scoped_relational_pages,visual_relational_selected_page,visual_spatial_selected_page,RELATIONAL_PAGES,typed_geometry};
#[path = "voice_acoustic_correction.rs"]mod acoustic_correction;
#[path = "voice_supervised_correction.rs"]mod voice_supervised_correction;
#[path = "initial_refinement.rs"]
mod refinement;
#[path = "initial_text_foundation.rs"]
mod text_foundation;
#[path = "initial_architecture_growth.rs"]
mod architecture_growth;
/// Rebuild a requested growth from the actual authenticated predecessor;
/// callers must still compare the whole resulting architecture and evidence
/// contract before admitting inherited tensors.
pub(crate) fn rebuild_neutral_architecture(proposal:&Value,plan:&Value,b:&mut Budget<'_>)->Result<Value>{
    architecture_growth::construct(proposal,plan,b)
}
pub(crate) fn configure_sparse_specialist_training(checked:&mut crate::owned_graph::Checked,plan:&Value,b:&mut Budget<'_>)->Result<()>{
    architecture_growth::apply_optional_training_routes(checked,plan,b)
}
#[path = "initial_recovery.rs"]
mod recovery;
#[path = "initial_portable_recovery.rs"]
mod portable_recovery;
#[path = "initial_architecture_bridge.rs"]
mod architecture_bridge;
use crate::owned_training::CheckpointStorage;
use storage::Grant;
#[path = "initial_journal_budget.rs"]
mod journal_budget;
use journal_budget::JournalBudget;

// These are the legacy inline wire limits. The sample-page ABI retains
// its own 1 MiB numerical bound independently of stored journal metadata.
const REQUEST: usize = 1 << 20;
const PROGRESS: usize = 2 << 20;
// Only legacy in-memory requests and unmetered compatibility hosts retain
// the former ceiling. A stored Android job always owns an aggregate lease.
const MEMORY: u64 = 128 << 20;
fn learning_memory(granted:u64)->u64 {
    if granted==u64::MAX { MEMORY } else { granted }
}
const DOMAIN: &str = "asterion.initial-native-acquisition/1";
const RECEIPT: &str = "asterion.initial-native-progress/1";

/// Pure source construction. The host signs the resulting proposal through
/// the same acquisition authority; this confers no qualification or activation.
pub(crate) fn construct_architecture(proposal:&Value,plan:&Value,b:&mut Budget<'_>)->Result<Value>{
    if plan["schema"]==paired_visual_growth::PLAN{return paired_visual_growth::construct(proposal,plan,b);}
    architecture_growth::construct(proposal,plan,b)
}

/// Portable restore runs inside an independently authorized session, not
/// the standalone JNI acquisition lease. Grant only its remaining headroom.
pub(super) fn portable_metadata(memory:u64)->(u64,u64){
    let journal=JournalBudget::from_memory(memory);
    (journal.request as u64,journal.progress as u64)
}

/// Historical P-256 signatures have already crossed the same trusted Java
/// boundary as ordinary acquisition. The selected, authenticated edition is
/// the independent native anchor; an imported public key is never authority.
pub(super) fn verify_portable_journal(request:&[u8],progress:&[u8],origin:&Value,
    blueprint:Option<&Value>,profile:&str,historical_signer:&str,b:&mut Budget<'_>)->Result<Value>{
    // Fix the window *before* reserving the input buffers, just like JNI.
    // Recomputing it afterwards spuriously rejects valid near-limit records.
    let journal=JournalBudget::from_memory(b.limits.memory_bytes);
    let wire=(request.len()as u64).checked_add(progress.len()as u64).ok_or("E_LIMIT: portable wire size")?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(wire).ok_or("E_RESOURCE_EXHAUSTED: portable journal buffers")?;
    let result=portable_recovery::authenticate(request,progress,origin,blueprint,profile,historical_signer,journal,b);
    b.limits.memory_bytes=b.limits.memory_bytes.checked_add(wire).ok_or("E_LIMIT: release portable wire")?;
    result
}

struct NoParents;
impl ParameterSource for NoParents {
    fn load(&self, _: &str, _: &Value, _: &mut Numeric, _: &AtomicBool) -> Result<Tensor> {
        Err("E_PERMISSION: direct initial acquisition has no parent registry".into())
    }
}

fn exact(record: &Value, keys: &[&str]) -> Result<()> {
    if record
        .as_object()
        .is_none_or(|m| m.len() != keys.len() || keys.iter().any(|k| !m.contains_key(*k)))
    {
        return Err("E_TYPE: exact initial acquisition fields required".into());
    }
    Ok(())
}

fn parse(bytes: &[u8], b: &mut Budget<'_>) -> Result<Value> {
    b.charge(bytes.len() as u64, bytes.len() as u64)?;
    operative::transactions::json_extent(bytes, b)?;
    let StrictValue(value) = serde_json::from_slice(bytes)?;
    let used = value_bytes(&value, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(used)
        .ok_or("E_RESOURCE_EXHAUSTED: initial acquisition envelope")?;
    b.check()?;
    Ok(value)
}

fn roots(value: &Value) -> Result<BTreeSet<Digest>> {
    let list = value
        .as_array()
        .filter(|v| !v.is_empty() && v.len() <= 16)
        .ok_or("E_EVIDENCE: expected one to sixteen distinct actual original hashes")?;
    let mut keys = BTreeSet::new();
    for item in list {
        let digest: Digest = item
            .as_str()
            .ok_or("E_EVIDENCE: original digest")?
            .parse()?;
        if digest == Digest::default() || !keys.insert(digest) {
            return Err("E_EVIDENCE: zero or duplicate original digest".into());
        }
    }
    Ok(keys)
}

fn lineage_roots(value:&Value)->Result<BTreeSet<Digest>>{
    let rows=value.as_array().filter(|v|!v.is_empty()&&v.len()<=4096).ok_or("E_LIMIT: cumulative evidence lineage")?;
    let mut out=BTreeSet::new();
    for value in rows{
        let digest:Digest=value.as_str().ok_or("E_TYPE: cumulative original pin")?.parse()?;
        if digest==Digest::default()||!out.insert(digest){return Err("E_INTEGRITY: cumulative original pin set".into());}
    }Ok(out)
}
fn inherited_roots(proof:&Value)->Result<BTreeSet<Digest>>{
    let mut out=BTreeSet::new();
    if let Some(origin)=proof.get("recoveryBase"){
        out.extend(lineage_roots(&origin["sourceEvidence"])?);
    }
    if let Some(evidence)=proof["refinementBase"].get("priorEvidence"){
        out.extend(lineage_roots(evidence)?);
    }
    if let Some(rows)=proof["refinementBase"]["parameters"].as_object(){
        for row in rows.values(){
            if row["origin"]=="initialized-component/1"{
                if row["step"]!=0||row["acquisition"]!=json!({"updates":0,"evidence":[],"objectives":[]}){
                    return Err("E_INTEGRITY: new component cannot carry inherited evidence".into())
                }
                continue
            }
            out.extend(lineage_roots(&row["acquisition"]["evidence"])?);
        }
    }Ok(out)
}

// A large byte grant does not itself enlarge computation. Only the exact
// top-level signed request may opt in. Inherited jobs and paired resolvers
// are checked for consistency but cannot enlarge their caller's slice.
fn private_work(request:&Value,grant:&Grant)->Result<u64>{
    const STANDARD:u64=16_000_000_000;
    let Some(value)=request["authority"].get("maximumSliceWork")else{return Ok(STANDARD)};
    // Bound the increment by the cost envelope of eight storage passes
    // including hashing, conversion, optimizer scans and finite checks.
    let ceiling=STANDARD.saturating_add(grant.maximum.saturating_mul(64)).min(9_007_199_254_740_991);
    value.as_u64().filter(|n|(STANDARD..=ceiling).contains(n))
        .ok_or_else(||"E_PERMISSION: slice work outside storage-derived ceiling".into())
}

fn authorize(request: &Value, grant: Option<&Grant>, b: &mut Budget<'_>) -> Result<()> {
    exact(
        request,
        &[
            "schema",
            "job",
            "profile",
            "authority",
            "proposal",
            "samples",
        ],
    )?;
    let _: NamespaceId = operative::field(request, "job")?.parse()?;
    let profile = Profile::parse(operative::field(request, "profile")?)?;
    let authority = &request["authority"];
    let domain = if let Some(g) = grant {
        let mut allowed=vec!["partition","learningAllowed","sealedTruth","originals","maximumStorageBytes"];
        if text_foundation::selected(request){text_foundation::authorize(request)?;allowed.push("textFoundationTransfer");}
        if authority.get("refinementFocus").is_some(){
            operative::field(authority,"refinementFocus")?;
            allowed.push("refinementFocus");
        }
        if authority.get("adapterFocus").is_some(){
            architecture_growth::adapter_roster(request)?;
            allowed.push("adapterFocus");
        }
        if authority.get("maximumSliceWork").is_some(){
            private_work(request,g)?;
            allowed.push("maximumSliceWork");
        }
        if let Some(mode)=authority.get("optimizerInvestigation"){
            if mode!="paired-step/1"&&mode!="component-step/1"{return Err("E_PERMISSION: unknown diagnostic intervention".into())}
            allowed.push("optimizerInvestigation");
        }
        if let Some(mode)=authority.get("matrixDeviceCheck"){
            crate::native_acceleration::matrix_trial_policy(mode)?;
            allowed.push("matrixDeviceCheck");
        }
        if let Some(mode)=authority.get("trainingAcceleration"){
            if authority.get("matrixDeviceCheck").is_some(){return Err("E_PERMISSION: ordinary training and strict matrix observation are separate policies".into())}
            crate::native_acceleration::training_policy(mode)?;
            allowed.push("trainingAcceleration");
        }
        exact(authority,&allowed)?;
        if authority["maximumStorageBytes"].as_u64() != Some(g.maximum) {
            return Err("E_PERMISSION: private storage grant differs from signed envelope".into());
        }
        storage::DOMAIN
    } else {
        exact(
            authority,
            &["partition", "learningAllowed", "sealedTruth", "originals"],
        )?;
        DOMAIN
    };
    if request["schema"] != domain
        || !matches!(profile, Profile::Executable(_))
        || authority["partition"] != "construction"
        || authority["sealedTruth"] != false
        || authority["learningAllowed"] != true
    {
        return Err("E_PERMISSION: authorized unsealed executable construction only".into());
    }
    let proposal = &request["proposal"];
    exact(proposal, &["architecture", "acquisition"])?;
    let arch = &proposal["architecture"];
    if arch["profile"] != request["profile"] {
        return Err("E_PERMISSION: component profile mismatch".into());
    }
    // Do not let caller-supplied chunks, invented optimizer state or descriptive
    // acquisition lineage enter the kernel in place of its own initializers.
    for row in arch["parameters"]
        .as_object()
        .ok_or("E_TYPE: native parameters")?
        .values()
    {
        exact(row, &["shape", "dtype", "trainable", "initializer"])?;
        if row["trainable"] != true || row["initializer"]["kind"] == "owned-parent" {
            return Err(
                "E_PERMISSION: inherited parameters require the normal package route".into(),
            );
        }
    }
    let originals = roots(&authority["originals"])?;
    let mut observed = BTreeSet::new();
    // A real stored Voice acoustic window may use the existing V2 sample
    // span envelope. The in-memory and historical curricula retain their
    // original smaller wire grant; this is not an unlimited parser budget.
    let sample_limit=if grant.is_some() && request["profile"]=="E06" &&
        proposal["architecture"]["source"]["voiceProfile"]["id"]=="nexus.voice.library48k.v2" {storage::SAMPLE_WIRE}else{REQUEST as u64};
    let maximum = proposal["acquisition"]["maximum_sample_bytes"]
        .as_u64()
        .filter(|n| *n <= sample_limit)
        .ok_or("E_LIMIT: input sample grant")?;
    let samples = request["samples"]
        .as_array()
        .filter(|s| !s.is_empty() && s.len() <= 4096)
        .ok_or("E_EVIDENCE: actual bounded acquisition samples required")?;
    for row in samples {
        b.branch()?;
        if grant.is_some() {
            storage::check_reference(row)?;
        } else {
            exact(row, &["stage", "fields", "evidence"])?;
        }
        let evidence = roots(&row["evidence"])?;
        if !evidence.is_subset(&originals) {
            return Err("E_EVIDENCE: original outside the authorized source set".into());
        }
        observed.extend(evidence);
        if grant.is_none() {
            check_fields(row, maximum, b)?;
        }
    }
    if observed != originals {
        return Err("E_EVIDENCE: selected original has no prepared observations".into());
    }
    Ok(())
}

fn check_fields(row: &Value, maximum: u64, b: &mut Budget<'_>) -> Result<()> {
    let fields = row["fields"]
        .as_object()
        .filter(|f| !f.is_empty())
        .ok_or("E_TYPE: actual prepared sample fields")?;
    let mut size = 0u64;
    for data in fields.values() {
        exact(data, &["shape", "dtype", "values"])?;
        let signature = match data["dtype"].as_str() {
            Some("f32le") => Value::Null,
            // The selected graph must independently permit this exact
            // lossless integer conversion at execution.
            Some("int32") => {
                json!({"conversion":{"from":["int32"],"to":"f32","purpose":"lossless-integer-index","rounding":"exact"}})
            }
            _ => return Err("E_TYPE: expected measured f32le or exact int32 index".into()),
        };
        let n = data["values"]
            .as_array()
            .ok_or("E_TYPE: actual native scalar values")?
            .len() as u64;
        size = size
            .checked_add(n * 4)
            .filter(|n| *n <= maximum)
            .ok_or("E_LIMIT: sample exceeds the signed numerical grant")?;
        b.charge(n + 1, 0)?;
        b.with_memory_cap(b.limits.memory_bytes, |scope| {
            if n * 4 + 16384 > scope.limits.memory_bytes {
                return Err("E_RESOURCE_EXHAUSTED: sample preflight".into());
            }
            tensor_for(data, &signature)?;
            Ok(())
        })?;
    }
    Ok(())
}

// The application may narrow this policy in its signed proposal, never widen
// it. This entry is a bounded component curriculum, not a bulk model import.
fn admit(request: &Value, b: &mut Budget<'_>) -> Result<owned_graph::Checked> {
    bootstrap_lower::writing_library_teacher::admit(request,b)?;
    recognition_supervision::admit_batch(request,b)?;
    if visual_pretraining::selected(request){visual_pretraining::admit(request,b)?;}
    if refinement::raw_writing_component(request){refinement::admit_writing_component(request)?;}
    refinement::admit_studio_voice_component(request)?;
    let limits = architecture_growth::limits(request,b);
    let mut enrollment = json!({"derivatives":[request["profile"]],"architectureLimits":limits,
        "policy":{"maximumStepsPerCall":64,"optimizer":{"kind":"adamw","beta1":0.9,
                    "beta2":0.999,"epsilon":1e-8}}});
    if let Some(mode)=request["authority"].get("matrixDeviceCheck"){
        if request["schema"]!=storage::DOMAIN || request["proposal"]["acquisition"]["device"]!="native"
            || request["proposal"]["architecture"]["source"]["purpose"]!="initial-owned-acquisition" {
            return Err("E_PERMISSION: private matrix check requires a signed native stored curriculum".into());
        }
        enrollment["policy"]["acceleration"]=crate::native_acceleration::matrix_trial_policy(mode)?;
        enrollment["policy"]["matrixDeviceCheck"]=mode.clone();
    }
    if let Some(mode)=request["authority"].get("trainingAcceleration"){
        if request["schema"]!=storage::DOMAIN||request["proposal"]["acquisition"]["device"]!="native"||
            !matches!(request["proposal"]["architecture"]["source"]["purpose"].as_str(),Some("initial-owned-acquisition"|"private-component-study"))||
            request["proposal"]["acquisition"].get("acceleration").is_some(){
            return Err("E_PERMISSION: ordinary accelerator policy requires signed native stored curriculum".into())
        }
        enrollment["policy"]["acceleration"]=crate::native_acceleration::training_policy(mode)?;
        enrollment["policy"]["trainingAcceleration"]=mode.clone();
    }
    let sample_limit=if request["schema"]==storage::DOMAIN&&request["profile"]=="E06"&&
        request["proposal"]["architecture"]["source"]["voiceProfile"]["id"]=="nexus.voice.library48k.v2" {storage::SAMPLE_WIRE}else{REQUEST as u64};
    let authority = json!({"devices":["cpu","native"],"architectureLimits":limits,
        "maximumSteps":10000000,"maximumSampleBytes":sample_limit,"maximumStages":128,
        "maximumScheduleWeight":1048576,"learningRateRange":[1e-10,1.0],
        "weightDecayRange":[0.0,1.0],"gradientClipRange":[1e-9,10000.0]});
    let mut checked=owned_graph::admit(&request["proposal"], &enrollment, &authority, &json!({}), b)?;
    if voice_supervised_correction::selected(request){
        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        voice_supervised_correction::configure(request,&mut checked.recipe,&checked.graphs,&|n|{
            b.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: Voice corrective incidence")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: Voice corrective incidence".into())}used.set(next);Ok(())})?;
        b.charge(used.get(),0)?;
    }
    let acoustic_incumbent=request["proposal"]["architecture"]["source"].get("voiceIncumbentAcoustic").is_some();
    let acoustic_corrective=acoustic_correction::validate(request)?;
    if acoustic_incumbent&&(!refinement::spectral_voice_component(request)||acoustic_corrective||
        request["authority"].get("refinementFocus").is_some()||request["authority"].get("adapterFocus").is_some()){
        return Err("E_PERMISSION: private compatible incumbent acoustic continuation".into());
    }
    if acoustic_corrective||acoustic_incumbent{
        // For a full-incumbent descendant, preserve the complete prior
        // reconstruction branch and its optimizer. Train only the actual
        // future-exclusive numerical ancestry; this is not a claimed
        // defect witness or a replacement of the full Voice.
        let graph=checked.graphs.get("voice.waveform-continuation").ok_or("E_MODEL: exact acoustic corrective graph")?;
        let used=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
        let local=acoustic_correction::select(graph,&|w|{b.check()?;let next=used.get().checked_add(w).ok_or("E_LIMIT: acoustic correction ancestry")?;
            if next>remaining{return Err("E_RESOURCE_EXHAUSTED: acoustic correction ancestry".into())}used.set(next);Ok(())})?;
        b.charge(used.get(),0)?;
        let selected=local.iter().map(|name|operative::field(&graph["parameters"][*name],"acquisitionKey").map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
        let selected_graph=checked.recipe["stages"].as_array().and_then(|v|v.first()).ok_or("E_MODEL: exact acoustic corrective stage")?;
        if selected_graph["graph"]!="voice.waveform-continuation"{return Err("E_MODEL: actual corrective graph differs".into())}
        checked.recipe["exclusiveParameters"]=json!(selected);
        checked.recipe["refinementFocus"]=json!(if acoustic_incumbent{refinement::VOICE_EXTRACT}else{acoustic_correction::POLICY});
        checked.recipe["refinementGraphs"]=json!(["voice.waveform-continuation"]);
    }
    if let Some(component)=request["authority"]["refinementFocus"].as_str(){
        // Select by graph incidence, never by a parameter-name prefix.
        // An edge reached by another component freezes the entire tensor,
        // including its decay, optimizer clocks and evidence.
        let group:&[&str]=match (request["profile"].as_str(),component){
            (Some("E07"),"planning")=>&["discourse-plan","discourse-revision"],
            (Some("E07"),"revision")=>&["document-revision","semantic-repair"],
            _=>&[]
        };
        let mut selected=BTreeSet::new();
        let mut protected=BTreeSet::new();
        let stages=checked.recipe["stages"].as_array().ok_or("E_MODEL: acquisition stages")?;
        for stage in stages{
            let graph=checked.graphs.get(operative::field(stage,"graph")?).ok_or("E_MODEL: unresolved component")?;
            for parameter in graph["parameters"].as_object().ok_or("E_MODEL: component bank")?.values(){
                b.branch()?;
                let key=operative::field(parameter,"acquisitionKey")?.to_owned();
                if stage["corpus"]==component||group.iter().any(|c|stage["corpus"]==*c){selected.insert(key);}else{protected.insert(key);}
            }
        }
        selected.retain(|name|!protected.contains(name));
        if selected.is_empty()||protected.is_empty(){
            return Err("E_INCOMPATIBLE: no independently trainable component for this focus".into())
        }
        if !group.is_empty(){checked.recipe["refinementGroup"]=json!(group);}
        checked.recipe["exclusiveParameters"]=json!(selected);
        checked.recipe["refinementFocus"]=json!(component);
    }
    if request["authority"].get("adapterFocus").is_some(){
        let selected=architecture_growth::adapter_roster(request)?;
        let mut group=BTreeSet::new();
        for stage in checked.recipe["stages"].as_array().ok_or("E_MODEL: actual adapter curriculum")?{
            let graph=checked.graphs.get(operative::field(stage,"graph")?).ok_or("E_MODEL: actual adapter graph")?;
            if graph["parameters"].as_object().ok_or("E_MODEL: adapter bank")?.values().any(|d|
                d["acquisitionKey"].as_str().is_some_and(|key|selected.contains(key))){
                group.insert(operative::field(stage,"corpus")?.to_owned());
            }
        }
        if group.is_empty(){return Err("E_MODEL: independently trainable adapter has no teaching stage".into())}
        checked.recipe["exclusiveParameters"]=json!(selected);
        checked.recipe["refinementFocus"]=request["authority"]["adapterFocus"].clone();
        checked.recipe["refinementGroup"]=json!(group);
        architecture_growth::apply_optional_training_routes(&mut checked,
            &request["proposal"]["architecture"]["source"]["nativeEvolution"]["plan"],b)?;
    }
    Ok(checked)
}

fn checkpoint(
    prior: &mut Value,
    request: &Value,
    revision: &str,
    signer: &str,
    grant: Option<&Grant>,
) -> Result<Value> {
    let schema = if let Some(g) = grant {
        if prior["storage"] != "native-spans"
            || prior["maximumStorageBytes"].as_u64() != Some(g.maximum)
        {
            return Err("E_STALE: wrong private checkpoint representation".into());
        }
        storage::RECEIPT
    } else {
        RECEIPT
    };
    if prior["schema"] != schema
        || prior["job"] != request["job"]
        || prior["profile"] != request["profile"]
        || prior["requestSha256"] != revision
        || prior["signerSha256"] != signer
        || prior["sourceRevision"] != revision
        || prior["accepted"] != false
        || prior["qualityVerified"] != false
        || prior["canonicalWrite"] != false
        || prior["sealedTruthConsumed"] != false
        || prior["packageCreated"] != false
        || prior["acquisitionPerformed"] != true
        || (!grant.is_some_and(|g| g.verify) && prior["complete"] != false)
        || prior["complete"]
            != (prior["checkpoint"]["step"] == request["proposal"]["acquisition"]["steps"])
        || prior["checkpoint"]["sourceRevision"] != revision
        || prior["checkpoint"]["step"].as_u64().is_none_or(|s| s == 0)
        || prior["last"]["step"] != prior["checkpoint"]["step"]
    {
        return Err("E_STALE: expected this job's prior exact private acquisition receipt".into());
    }
    if grant.is_some() {
        storage::check_catalog(prior, request)?;
    }
    Ok(prior["checkpoint"].take())
}

fn memo_moment_signal(digest:&str,value:Option<bool>,limit:u64)->Option<bool>{
    static CACHE:std::sync::OnceLock<std::sync::Mutex<std::collections::BTreeMap<String,bool>>>=std::sync::OnceLock::new();
    let capacity=usize::try_from(limit/64/128).unwrap_or(usize::MAX);
    if capacity==0{return None}
    let mut cache=CACHE.get_or_init(||std::sync::Mutex::new(std::collections::BTreeMap::new())).lock().ok()?;
    if let Some(known)=cache.get(digest){return Some(*known)}
    if let Some(signal)=value{
        while cache.len()>=capacity{
            let Some(key)=cache.keys().next().cloned()else{break};cache.remove(&key);
        }
        cache.insert(digest.to_owned(),signal);
    }
    None
}

fn measure(
    output: &mut Value,
    parameters: &Value,
    seed: &Value,
    disk: Option<&dyn CheckpointStorage>,
    seed_origins:Option<&Value>,
    b: &mut Numeric,
    c: &AtomicBool,
) -> Result<()> {
    // Count exact movement from the original initializer separately from the
    // kernel's optimizer step count. A zero gradient is not evidence of learning.
    let mut moved = Vec::new();
    let mut digests = serde_json::Map::new();
    let mut total = 0u64;
    let mut gradient_signal = false;
    for (name, descriptor) in parameters.as_object().ok_or("E_TYPE: parameter catalog")? {
        let row = &output["checkpoint"]["parameters"][name];
        let n = crate::owned_inference::extent(&crate::owned_inference::integers(
            &descriptor["shape"],
        )?)? as u64;
        let held=if disk.is_some(){4096}else{n.checked_mul(8).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: initializer comparison")?};
        b.reserve(held)?;
        let origin=if let Some(origins)=seed_origins{
            let expected=operative::field(origins,name)?;let _:Digest=expected.parse()?;expected.to_owned()
        }else{owned_training::initializer_digest(name, descriptor, seed, b, c)?};
        let hash = |tensor: &Tensor| {
            let mut digest = Sha256::new();
            for v in &tensor.values {
                digest.update(v.to_le_bytes());
            }
            format!("{:x}", digest.finalize())
        };
        let (digest, signal) = if let Some(store) = disk {
            let record = &row["tensor"];
            let digest = operative::field(record, "sha256")?.to_owned();
            let second_digest=operative::field(&row["second"],"sha256")?;
            b.charge(1,c)?;
            let previous=memo_moment_signal(second_digest,None,b.max_bytes);
            let mut signal=previous.unwrap_or(false);
            if previous.is_none(){for (i, span) in row["second"]["nativeSpans"]
                .as_array()
                .ok_or("E_INTEGRITY: stored second moments")?
                .iter()
                .enumerate()
            {
                let size = span["bytes"]
                    .as_u64()
                    .filter(|n| *n <= 1 << 20)
                    .ok_or("E_LIMIT: second moment span")?;
                b.reserve(size + 1024)?;
                signal = store
                    .read_numeric_span(&row["second"], i, b, c)?
                    .iter()
                    .any(|v| *v > 0.0);
                b.release(size + 1024);
                if signal {
                    break;
                }
            }
                memo_moment_signal(second_digest,Some(signal),b.max_bytes);
            }
            (digest, signal)
        } else {
            let tensor = tensor_for(&row["tensor"], &Value::Null)?;
            if json!(tensor.shape) != descriptor["shape"] {
                return Err("E_INTEGRITY: acquired component topology".into());
            }
            let signal = row["second"]["bytes"]["nativeBytes"]
                .as_array()
                .ok_or("E_TYPE: AdamW second moment")?
                .chunks_exact(8)
                .any(|word| word.iter().any(|x| x.as_u64().is_some_and(|v| v > 0)));
            (hash(&tensor), signal)
        };
        let changed = digest != origin;
        if changed && signal {
            moved.push(name.clone());
            gradient_signal = true;
        }
        total=total.checked_add(n).ok_or("E_LIMIT: measured parameter extent")?;
        digests.insert(name.clone(), json!(digest));
        b.release(held);
    }
    output["tensorSha256"] = Value::Object(digests);
    output["movedParameters"] = json!(moved);
    output["gradientMovement"] = json!(gradient_signal);
    output["parameterElements"] = json!(total);
    Ok(())
}

fn advance(
    bytes:&[u8],previous:&[u8],signer:Digest,memory:u64,journal:JournalBudget,grant:Option<&Grant>,prompt:Option<&[u8]>,
    parent:Option<&refinement::Parent<'_>>,cancel:&AtomicBool,
)->Result<Vec<u8>>{
    advance_with_recovery(bytes,previous,signer,memory,journal,grant,prompt,parent,None,cancel)
}

/// Called only after the trusted host verifies and pins its signed recovery
/// receipt. The native boundary independently verifies every persisted span.
fn advance_recovered(
    bytes:&[u8],previous:&[u8],signer:Digest,memory:u64,journal:JournalBudget,root:&std::path::Path,maximum:u64,
    recovered:&[u8],cancel:&AtomicBool,
)->Result<Vec<u8>>{
    if recovered.is_empty()||recovered.len()>journal.progress{return Err("E_LIMIT: signed embedded recovery receipt".into())}
    let grant=Grant{root:root.to_path_buf(),maximum,verify:false};
    advance_with_recovery(bytes,previous,signer,memory,journal,Some(&grant),None,None,Some(recovered),cancel)
}

fn advance_with_recovery(
    bytes: &[u8],
    previous: &[u8],
    signer: Digest,
    memory: u64,
    journal: JournalBudget,
    grant: Option<&Grant>,
    prompt: Option<&[u8]>,
    parent: Option<&refinement::Parent<'_>>,
    recovered: Option<&[u8]>,
    cancel: &AtomicBool,
) -> Result<Vec<u8>> {
    if bytes.is_empty()
        || bytes.len() > journal.request
        || previous.len() > journal.progress
        || signer == Digest::default()
    {
        return Err("E_LIMIT: signed initial acquisition envelope".into());
    }
    if prompt.is_some() && (!grant.is_some_and(|g| g.verify) || previous.is_empty()) {
        return Err("E_PERMISSION: private sequence requires read-only signed state".into());
    }
    let resident = if grant.is_some(){learning_memory(memory)}else{memory.min(MEMORY)};
    let available = journal.available(resident, &[
        bytes.len(), previous.len(), parent.map_or(0, |p|p.request.len()),
        parent.map_or(0, |p|p.progress.len()), recovered.map_or(0, |raw|raw.len()),
    ], 16 << 20)?;
    let mut b = Budget::new(
        Limits {
            work: if grant.is_some() {
                16_000_000_000
            } else {
                500_000_000
            },
            read_bytes: if let Some(g)=grant {
                storage::read_window(g.maximum)?
            } else {
                64 << 20
            },
            memory_bytes: available,
            depth: 64,
            output_bytes: journal.progress as u64,
            branches: journal.branches(),
        },
        cancel,
    );
    let mut request = parse(bytes, &mut b)?;
    authorize(&request, grant, &mut b)?;
    if let Some(g)=grant{b.limits.work=private_work(&request,g)?;}
    if (request["authority"].get("refinementFocus").is_some()||request["authority"].get("adapterFocus").is_some()||request["proposal"]["architecture"]["source"].get("voiceAcousticCorrection").is_some()||request["proposal"]["architecture"]["source"].get("voiceIncumbentAcoustic").is_some()||voice_supervised_correction::selected(&request)||text_foundation::selected(&request)&&!grant.is_some_and(|g|g.verify))&&parent.is_none(){
        return Err("E_PERMISSION: targeted acquisition requires an authenticated predecessor".into())
    }
    let revision = format!("{:x}", Sha256::digest(bytes));
    let signer = signer.to_string();
    let mut base=Value::Null;
    let mut recovery_base=Value::Null;
    let mut warm=None;let mut prior_seed=None;let mut seed_origins=None;
    let saved = if previous.is_empty() {
        Value::Null
    } else {
        let mut prior = parse(previous, &mut b)?;
        if prior["schema"]==seed_prefix::SCHEMA{
            if !seed_prefix::selected(&request)||!grant.is_some_and(|g|!g.verify)||parent.is_some()||recovered.is_some()||prompt.is_some(){
                return Err("E_PERMISSION: a seed receipt is only fresh private preparation".into());
            }
            prior_seed=Some(prior);Value::Null
        }else{
        seed_origins=prior.get("seedOrigins").cloned();
        if prompt.is_some()
            && (prior["complete"] != true
                || prior["gradientMovement"] != true
                || prior["last"]["sample"]
                    .as_u64()
                    .and_then(|i| i.checked_add(1))
                    != prior["checkpoint"]["step"].as_u64())
        {
            return Err("E_INCOMPLETE: private sequence requires exact completed optimizer movement and sample".into());
        }
        base=prior.get("refinementBase").cloned().unwrap_or(Value::Null);
        recovery_base=prior.get("recoveryBase").cloned().unwrap_or(Value::Null);
        checkpoint(&mut prior, &request, &revision, &signer, grant)?
        }
    };
    let checked = admit(&request, &mut b)?;
    if let Some(origins)=&seed_origins{
        let keys=checked.recipe["trainable"].as_array().ok_or("E_MODEL: seed-origin roster")?;
        if !seed_prefix::selected(&request)||origins.as_object().is_none_or(|rows|rows.len()!=keys.len()||
            keys.iter().any(|key|key.as_str().is_none_or(|name|rows.get(name).and_then(Value::as_str).is_none_or(|s|s.parse::<Digest>().map_or(true,|d|d==Digest::default()))))){
            return Err("E_INTEGRITY: exact signed fresh initialized origin roster".into());
        }
    }
    let mut held = value_bytes(&checked.program, b.limits.memory_bytes, 0)?;
    for v in checked
        .graphs
        .values()
        .chain([&checked.recipe, &checked.parameters])
    {
        held = held
            .checked_add(value_bytes(v, b.limits.memory_bytes, 0)?)
            .ok_or("E_LIMIT: owned graph footprint")?;
    }
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(held)
        .ok_or("E_RESOURCE_EXHAUSTED: acquisition memory after topology")?;
    let private = if let Some(g) = grant {
        let work = g.open(&request, &mut b)?;
        if !g.verify&&saved.is_null()&&parent.is_none()&&recovered.is_none()&&seed_prefix::selected(&request){
            match seed_prefix::prepare(&work,&request,&checked,&revision,&signer,prior_seed.as_ref(),&mut b,cancel)?{
                seed_prefix::Preparation::Pending(receipt)=>{
                    let length=host::count_json(&receipt,journal.progress as u64,cancel)?;
                    b.charge((length as u64).div_ceil(4),0)?;
                    return host::encode_json(&receipt,length,cancel);
                },
                seed_prefix::Preparation::Ready(bank,origins)=>{warm=Some(bank);seed_origins=Some(origins);}
            }
        }
        if g.verify {
            storage::verify(&work, &request, &saved, &mut b)?;
            if let Some(text) = prompt {
                return sequence::run(
                    &work, &request, &saved, &checked, previous, text, &mut b, cancel,
                );
            }
            return Ok(vec![]);
        }
        if let Some(parent)=parent{
            if recovered.is_some()||!recovery_base.is_null(){return Err("E_PERMISSION: one exact inherited learning origin required".into())}
            if !saved.is_null()&&base.is_null(){return Err("E_STALE: an initial job cannot become a refinement midway".into());}
            let continued=(!saved.is_null()).then_some(&base);
            let (parameters,inheritance)=refinement::prepare(parent,&request,&checked,signer.parse()?,&work,continued,&mut b)?;
            if continued.is_some_and(|expected|expected!=&inheritance){
                return Err("E_STALE: refinement parent differs from the signed continued revision".into());
            }
            base=inheritance;
            if !parameters.is_null(){warm=Some(parameters);}
        }else if !base.is_null(){return Err("E_PERMISSION: continued refinement requires its exact authenticated parent".into());}
        if let Some(raw)=recovered{
            if request["authority"].get("refinementFocus").is_some(){return Err("E_PERMISSION: recovery requires full current-evidence acquisition".into())}
            let (parameters,origin)=recovery::prepare(raw,&request,&checked,&signer,&work,saved.is_null(),&mut b)?;
            if !recovery_base.is_null()&&recovery_base!=origin{return Err("E_STALE: recovered origin differs from the signed continued revision".into())}
            if !saved.is_null()&&recovery_base.is_null(){return Err("E_STALE: an initial job cannot become recovered midway".into())}
            recovery_base=origin;if !parameters.is_null(){warm=Some(parameters);}
        }else if !recovery_base.is_null(){return Err("E_PERMISSION: recovery resumption requires its exact signed origin".into())}
        Some(storage::Window::open(
            work,
            &request,
            &revision,
            &checked,
            &saved,
            warm.as_ref(),
            &mut b,
        )?)
    } else {
        None
    };
    if !base.is_null()||!recovery_base.is_null(){
        let warm_metadata=warm.as_ref().map(|v|value_bytes(v,b.limits.memory_bytes,0)).transpose()?.unwrap_or(0);
        let metadata=value_bytes(&base,b.limits.memory_bytes,0)?.checked_add(value_bytes(&recovery_base,b.limits.memory_bytes,0)?)
            .and_then(|n|n.checked_add(warm_metadata))
            .ok_or("E_LIMIT: inherited state workspace")?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(metadata).ok_or("E_RESOURCE_EXHAUSTED: inherited state residency")?;
    }
    let scratch = b.limits.memory_bytes;
    let disk = private.as_ref().map(|w| &w.store as &dyn CheckpointStorage);
    let mut inputs = json!({"revision":revision});
    inputs["samples"] = if disk.is_some() {
        json!([])
    } else {
        request["samples"].take()
    };
    inputs["recipe"] = checked.recipe;
    inputs["checkpoint"] = saved;
    let mut numeric = Numeric::new(scratch, b.limits.work - b.work);
    if base.get("optimizerRestart").is_some(){
        if let Some(bank)=warm.as_mut(){
            let store=disk.ok_or("E_PERMISSION: restart requires private storage")?;
            for (name,row) in bank["parameters"].as_object_mut().ok_or("E_TYPE: restart weights")?{
                if base["parameters"][name].get("priorUpdates").is_none(){continue}
                if row["step"]!=0||!row["first"].is_null()||!row["second"].is_null(){return Err("E_INTEGRITY: nonempty restart".into())}
                let shape:Vec<usize>=serde_json::from_value(row["tensor"]["shape"].clone())?;
                let zero=store.zero_f64(&shape,&mut numeric,cancel)?;
                row["first"]=zero.clone();row["second"]=zero;
            }
        }
    }
    let mut output = owned_training::acquire_seeded(
        &checked.program,
        &checked.graphs,
        &inputs,
        &NoParents,
        &mut numeric,
        cancel,
        &tensor_for,
        disk,
        private.as_ref().map(|w| &w.samples),
        warm.as_ref(),
        owned_training::response_spec(&base["capacityMigration"]),
        request["authority"]["optimizerInvestigation"].as_str(),
    )?;
    if let Some(window) = &private {
        window.store.verify_result(&output, &mut b)?;
        window.verify_checkpoint(&output, &mut b)?;
    }
    let retained = value_bytes(&output, scratch, 0)?;
    numeric.reserve(retained)?;
    measure(
        &mut output,
        &checked.parameters,
        &inputs["recipe"]["seed"],
        disk,
        seed_origins.as_ref(),
        &mut numeric,
        cancel,
    )?;
    if let Some(window) = &private {
        b.observed_precharged_reads(window.reads.used())?;
        output["schema"] = json!(storage::RECEIPT);
        output["storage"] = json!("native-spans");
        output["maximumStorageBytes"] = json!(window.maximum());
        output["bytesWritten"] = json!(window.store.written());
        output["bytesRead"] = json!(b.read_bytes);
        if let Some(mode)=request["authority"].get("matrixDeviceCheck"){
            output["matrixDeviceCheck"]=mode.clone();
            crate::native_acceleration::check_matrix_receipt(&request,&output)?;
        }
        if let Some(mode)=request["authority"].get("trainingAcceleration"){
            if output["checkpoint"]["numericalPolicy"]["acceleration"]!=crate::native_acceleration::training_policy(mode)?{
                return Err("E_INTEGRITY: training numerical policy differs from signed authority".into());
            }
            output["trainingAcceleration"]=mode.clone();
            crate::native_acceleration::check_training_receipt(&request,&output)?;
        }
        if request["authority"].get("maximumSliceWork").is_some(){
            output["maximumSliceWork"]=json!(b.limits.work);
        }
    } else {
        output["schema"] = json!(RECEIPT);
    }
    if !base.is_null(){
        let changed=output["tensorSha256"].as_object().ok_or("E_TYPE: refined parameter hashes")?.iter()
            .filter(|(name,sha)|sha.as_str()!=base["parameters"][name.as_str()]["tensorSha256"].as_str()).map(|(name,_)|name.clone()).collect::<Vec<_>>();
        if request["authority"].get("adapterFocus").is_some(){
            let adapters=architecture_growth::adapter_roster(&request)?;
            if changed.iter().any(|name|!adapters.contains(name))||output["complete"]==true&&changed.is_empty(){
                return Err("E_EVIDENCE: selected new component did not produce an isolated learned change".into());
            }
        }
        output["refinementMovedParameters"]=json!(changed);
        output["refinementBase"]=base;
        output["improvementEvaluated"]=json!(false);
    }
    if !recovery_base.is_null(){output["recoveryBase"]=recovery_base;output["improvementEvaluated"]=json!(false);}
    if let Some(origins)=seed_origins{output["seedOrigins"]=origins;}
    output["job"] = request["job"].take();
    output["profile"] = request["profile"].take();
    output["requestSha256"] = json!(revision);
    output["previousSha256"] = if previous.is_empty()||prior_seed.is_some() {
        Value::Null
    } else {
        json!(format!("{:x}", Sha256::digest(previous)))
    };
    output["signerSha256"] = json!(signer);
    output["packageCreated"] = json!(false);
    output["phase"] = json!("private-component-acquisition");
    b.charge(numeric.work, 0)?;
    output["work"] = json!(b.work);
    output["peakBytes"] = json!(resident - scratch + numeric.peak_bytes);
    let length = host::count_json(&output, journal.progress as u64, cancel)?;
    b.charge((length as u64).div_ceil(4), 0)?;
    host::encode_json(&output, length, cancel)
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_advance0(
    env: JNIEnv,
    _: JClass,
    request: JByteArray,
    previous: JByteArray,
    key: JByteArray,
) -> jbyteArray {
    call(env, request, previous, key, None, None)
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_stored0(
    env: JNIEnv,
    _: JClass,
    request: JByteArray,
    previous: JByteArray,
    key: JByteArray,
    root: JByteArray,
    maximum: jni::sys::jlong,
    verify: jni::sys::jboolean,
) -> jbyteArray {
    call(
        env,
        request,
        previous,
        key,
        Some((root, maximum, verify != 0)),
        None,
    )
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_sequence0(
    env: JNIEnv,
    _: JClass,
    request: JByteArray,
    previous: JByteArray,
    key: JByteArray,
    root: JByteArray,
    maximum: jni::sys::jlong,
    prompt: JByteArray,
) -> jbyteArray {
    call(
        env,
        request,
        previous,
        key,
        Some((root, maximum, true)),
        Some(prompt),
    )
}

fn call(
    mut env: JNIEnv,
    request: JByteArray,
    previous: JByteArray,
    key: JByteArray,
    stored: Option<(JByteArray, i64, bool)>,
    prompt: Option<JByteArray>,
) -> jbyteArray {
    let run = catch_unwind(AssertUnwindSafe(|| -> Result<jbyteArray> {
        let admission = if stored.is_some(){host::begin_learning_admission()?}else{host::begin_abi_admission()?};
        let journal = if stored.is_some(){ JournalBudget::jni(&mut env, admission.memory_limit())? }
            else { JournalBudget::LEGACY };
        if admission.memory_limit() < (16 << 20)
            || !(1..=journal.request as i32).contains(&env.get_array_length(&request)?)
            || !(0..=journal.progress as i32).contains(&env.get_array_length(&previous)?)
            || env.get_array_length(&key)? != 32
        {
            return Err("E_LIMIT: private acquisition wire".into());
        }
        let signer = Digest(
            env.convert_byte_array(&key)?
                .try_into()
                .map_err(|_| "E_TYPE: local signing key digest")?,
        );
        let grant = if let Some((root, maximum, verify)) = stored {
            if !(1..=4096).contains(&env.get_array_length(&root)?) {
                return Err("E_LIMIT: private work path".into());
            }
            Some(Grant {
                root: String::from_utf8(env.convert_byte_array(&root)?)?.into(),
                maximum: u64::try_from(maximum)?,
                verify,
            })
        } else {
            None
        };
        let text = if let Some(input) = prompt {
            if !(1..=512).contains(&env.get_array_length(&input)?) {
                return Err("E_LIMIT: bounded sequence prompt".into());
            }
            Some(env.convert_byte_array(&input)?)
        } else {
            None
        };
        let bytes = advance(
            &env.convert_byte_array(&request)?,
            &env.convert_byte_array(&previous)?,
            signer,
            admission.memory_limit(),
            journal,
            grant.as_ref(),
            text.as_deref(),
            None,
            &AtomicBool::new(false),
        )?;
        Ok(env.byte_array_from_slice(&bytes)?.into_raw())
    }));
    match run {
        Ok(Ok(reply)) => reply,
        failure => {
            let message = match failure {
                Ok(Err(e)) => e.to_string(),
                _ => "E_INTERNAL: acquisition error".to_owned(),
            };
            #[cfg(target_os = "android")]
            crate::android::report_diagnostic(&mut env, &message);
            #[cfg(not(target_os = "android"))]
            {
                let _ = env.throw_new("java/io/IOException", message);
            }
            std::ptr::null_mut()
        }
    }
}
#[path = "bootstrap_component_admission.rs"]
mod bootstrap_component_admission;
#[path = "bootstrap_authority.rs"]
mod bootstrap_authority;
#[path = "bootstrap_registry.rs"]
mod bootstrap_registry;
#[path = "bootstrap_lower.rs"]
mod bootstrap_lower;
pub(crate) use bootstrap_lower::{animation_spatial_source_successor,sound_corpus_publication_heads,sound_corpus_auxiliary_operations,animation_corpus_publication_heads,animation_corpus_auxiliary_operations,geometry_corpus_publication_heads,geometry_corpus_auxiliary_operations,standalone_sound_seed_plan,standalone_animation_seed_plan,standalone_geometry_seed_plan,standalone_image_seed_plan,artwork_corpus_publication_heads,artwork_corpus_tokenizer,artwork_corpus_auxiliary_operations,verify_artwork_corpus_heads};
pub(crate) use bootstrap_component_admission::verify_artwork_corpus_texture;
