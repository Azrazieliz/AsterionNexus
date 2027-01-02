//! Bounded reference interpreter for a file-owned typed term program.
//! This is generic computation: all domain productions, predicates, graph
//! rules, constraints and semantic mappings are immutable file content. The
//! interpreter cannot open a path, acquire data, publish, or fit a receiver.
use crate::{operative::{self,Budget,contracts::{self,Truth}},Result};
use serde_json::{json,Value};
use std::{borrow::Cow,collections::{BTreeMap,BTreeSet}};
use unicode_normalization::UnicodeNormalization;
use sha2::{Digest,Sha256};
#[path="knowledge_domain_learning.rs"]pub(crate) mod knowledge_domain_learning;
#[path="native_assignment.rs"]pub(crate) mod assignment;
#[path="native_affine.rs"]mod affine;
#[path="native_surface_fit.rs"]mod surface_fit;
#[path="owned_axis_assembly.rs"]mod axis_assembly;
#[path="native_camera_fit.rs"]pub(crate) mod camera_fit;
#[path="owned_style_mesh_cage.rs"]mod style_mesh_cage;
#[path="native_geometry_proposal.rs"]mod geometry_proposal;
#[path="native_geometry_hierarchy_frontier.rs"]mod geometry_hierarchy_frontier;
#[path="native_geometry_reference_fit.rs"]mod geometry_reference_fit;
#[path="native_geometry_skin_refinement.rs"]mod geometry_skin_refinement;
#[path="native_grammar.rs"]mod grammar;
#[path="native_acoustic_fit.rs"]mod acoustic_fit;
#[path="native_room_decay_fit.rs"]mod room_decay_fit;
#[path="native_gesture.rs"]mod gesture;
#[path="native_phonology.rs"]mod phonology;
#[path="native_vocal_alignment.rs"]mod vocal_alignment;
#[path="voice_delivery_clock.rs"]mod voice_delivery_clock;
#[path="voice_pronunciation_choice.rs"]pub(crate) mod voice_pronunciation_choice;
#[path="voice_spectral_realization.rs"]pub(crate) mod voice_spectral_realization;
#[path="voice_pitch_realization.rs"]pub(crate) mod voice_pitch_realization;
#[path="native_lyric_scansion.rs"]mod lyric_scansion;
#[path="native_vocal_identity_evidence.rs"]mod vocal_identity_evidence;
#[path="native_singing.rs"]mod singing;
#[path="native_nasal_fit.rs"]mod nasal_fit;
#[path="native_recognition_calibration.rs"]mod recognition_calibration;
#[path="native_recognition_handle_index.rs"]mod recognition_handle_index;
#[path="native_recognition_relations.rs"]mod recognition_relations;
#[path="native_joint_identity_calibration.rs"]mod joint_identity_calibration;
#[path="native_pregraph_identity_likelihood.rs"]mod pregraph_identity_likelihood;
#[path="native_linguistic_acquisition.rs"]mod linguistic_acquisition;
#[path="native_creator_composition.rs"]mod creator_composition;
#[path="native_creator_taxonomy_draft.rs"]mod creator_taxonomy_draft;
#[path="native_creator_grounding.rs"]pub(crate) mod creator_grounding;
#[path="native_creator_cross_source_teaching.rs"]pub(crate) mod creator_cross_source_teaching;
#[path="native_creator_local_repair.rs"]mod creator_local_repair;
#[path="native_creator_semantics.rs"]pub(crate) mod creator_semantics;
#[path="native_rig_cycle_law.rs"]pub(crate) mod rig_cycle_law;
#[path="native_methodology_procedure.rs"]pub(crate) mod methodology_procedure;
#[path="native_creator_physical.rs"]pub(crate) mod creator_physical;
#[path="native_creator_artist_rhythm.rs"]pub(crate) mod creator_artist_rhythm;
#[path="native_creator_usability.rs"]pub(crate) mod creator_usability;
#[path="native_row_correlation.rs"]mod row_correlation;
#[path="native_row_path.rs"]mod row_path;
#[path="native_mechanism_induction.rs"]pub(crate) mod mechanism_induction;
#[path="native_affine_row_projection.rs"]mod affine_row_projection;
#[path="native_research_reasoning.rs"]mod research_reasoning;
#[path="native_intervention_discovery.rs"]mod intervention_discovery;
#[path="native_intervention_learning.rs"]mod intervention_learning;
#[path="native_semantic_memory.rs"]pub(crate) mod semantic_memory;
#[path="scene_projected_footprint.rs"]mod projected_footprint;
type Bindings=BTreeMap<String,Value>;
/// A child scope owns only the bindings it introduces. Its immutable lexical
/// parent and borrowed values remain charged in their original live roots.
struct Scope<'a>{
    parent:Option<&'a Scope<'a>>,
    values:BTreeMap<String,Cow<'a,Value>>,
}
impl<'a> Scope<'a>{
    fn new(parent:Option<&'a Scope<'a>>)->Self{Self{parent,values:BTreeMap::new()}}
    fn insert(&mut self,key:String,value:Value){self.values.insert(key,Cow::Owned(value));}
    fn insert_borrowed(&mut self,key:String,value:&'a Value){self.values.insert(key,Cow::Borrowed(value));}
    fn get(&self,key:&str,budget:&mut Budget<'_>)->Result<&Value>{
        let mut frame=self;
        loop{
            if let Some(value)=frame.values.get(key){return Ok(value.as_ref());}
            frame=frame.parent.ok_or("E_TYPE: unbound native variable")?;
            budget.charge(1,0)?;
        }
    }
}
/// Only this interpreter's explicit owned assertion can be handled by the
/// pure attempt form. A string returned by a native provider, cancellation,
/// resource exhaustion or malformed program is never a search counterexample.
#[derive(Debug)]
struct PredicateFailure{message:String}
impl std::fmt::Display for PredicateFailure{
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{write!(f,"E_PREDICATE: {}",self.message)}
}
impl std::error::Error for PredicateFailure{}

/// Only an actual owned-program predicate (possibly wrapped by a host work
/// receipt) can enter independent native domain-failure observations.
pub(crate) fn owned_predicate_marker<'a>(mut error:&'a (dyn std::error::Error+'static))->Option<&'a str>{
    for _ in 0..16{
        if let Some(predicate)=error.downcast_ref::<PredicateFailure>(){return Some(&predicate.message);}
        error=error.source()?;
    }
    None
}
pub(crate) fn retained_owned_predicate(message:String)->Box<dyn std::error::Error>{
    Box::new(PredicateFailure{message})
}
/// The fourth argument is an ambient host memory grant, never a field of the
/// file-visible request. A nested call must fit its input projection, runtime,
/// output and transport scratch into the caller's remaining live allocation.
pub type NativeCall<'a>=dyn FnMut(u32,&Value,u64,u64)->Result<(Value,u64)>+'a;

const VALUE_BYTES:u64=std::mem::size_of::<Value>()as u64;
const MAP_BASE:u64=1024;
const MAP_ENTRY:u64=256;
/// A conservative bound on the actual owned JSON tree, including collection
/// capacity and map nodes. Serialized length alone misses large numeric trees
/// and cannot bound the simultaneous values/scopes of a nested program.
pub(crate) fn value_bytes(value:&Value,limit:u64,depth:u32)->Result<u64>{
    if depth>128{return Err("E_RESOURCE_EXHAUSTED: symbolic value nesting".into());}
    let mut bytes=VALUE_BYTES;
    let add=|total:&mut u64,n:u64|->Result<()>{*total=total.checked_add(n).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: symbolic value memory")?;Ok(())};
    match value{
        Value::String(s)=>add(&mut bytes,s.capacity()as u64)?,
        Value::Array(values)=>{add(&mut bytes,(values.capacity()as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: symbolic array extent")?)?;
            for value in values{add(&mut bytes,value_bytes(value,limit,depth+1)?.saturating_sub(VALUE_BYTES))?;}},
        Value::Object(values)=>{if !values.is_empty(){add(&mut bytes,MAP_BASE)?;}add(&mut bytes,(values.len()as u64).checked_mul(MAP_ENTRY).ok_or("E_LIMIT: symbolic object extent")?)?;
            for(key,value)in values{add(&mut bytes,key.capacity()as u64)?;add(&mut bytes,value_bytes(value,limit,depth+1)?.saturating_sub(VALUE_BYTES))?;}},
        _=>{},
    }
    if bytes>limit{return Err("E_RESOURCE_EXHAUSTED: symbolic value memory".into());}Ok(bytes)
}
struct Memory{live:u64,peak:u64,limit:u64,work:u64,reported:u64,work_limit:u64}
fn scope_bytes(scope:&Scope<'_>,limit:u64)->Result<u64>{
    let mut bytes=(scope.values.len()as u64).checked_mul(MAP_ENTRY).and_then(|n|n.checked_add(MAP_BASE)).ok_or("E_LIMIT: scope entries")?;
    for(key,value)in &scope.values{
        let owned=match value{Cow::Owned(value)=>value_bytes(value,limit,0)?,Cow::Borrowed(_)=>0};
        bytes=bytes.checked_add(key.capacity()as u64).and_then(|n|n.checked_add(owned))
            .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: scope memory")?;
    }Ok(bytes)
}
impl Memory{
    fn reserve(&mut self,bytes:u64)->Result<()>{
        let next_work=self.work.checked_add(bytes.div_ceil(VALUE_BYTES.max(1))).filter(|n|*n<=self.work_limit).ok_or("E_RESOURCE_EXHAUSTED: symbolic allocation/copy work")?;
        // A live-memory rejection does not perform the allocation/copy.
        self.retain(bytes)?;
        self.work=next_work;Ok(())
    }
    fn retain(&mut self,bytes:u64)->Result<()>{self.live=self.live.checked_add(bytes).filter(|n|*n<=self.limit).ok_or("E_RESOURCE_EXHAUSTED: aggregate symbolic live memory")?;self.peak=self.peak.max(self.live);Ok(())}
    fn copy(&mut self,value:&Value)->Result<Value>{self.reserve(value_bytes(value,self.limit,0)?)?;Ok(value.clone())}
    fn scope<'a>(&mut self,parent:Option<&'a Scope<'a>>)->Result<Scope<'a>>{
        self.reserve(MAP_BASE)?;Ok(Scope::new(parent))
    }
    fn slot(&mut self,name:&str)->Result<()>{self.reserve(MAP_ENTRY.checked_add(name.len()as u64).ok_or("E_LIMIT: scope binding")?)}
}

fn name<'a>(v:&'a Value,k:&str)->Result<&'a str>{operative::field(v,k)}
fn list(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: program list".into())}
fn boolean(v:&Value)->Result<bool>{v.as_bool().ok_or_else(||"E_TYPE: explicit program boolean".into())}
fn numeric(v:&Value)->Result<f64>{
    if v.as_i64().is_some_and(|n|n.unsigned_abs()>9_007_199_254_740_992)||v.as_u64().is_some_and(|n|n>9_007_199_254_740_992){
        return Err("E_NUMERIC: integer cannot enter binary64 arithmetic without a typed conversion".into());
    }
    v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite program number".into())
}
fn finite(x:f64)->Result<Value>{if !x.is_finite(){return Err("E_NUMERIC: nonfinite program result".into());}Ok(json!(if x==0.0{0.0}else{x}))}
fn rational(value:&Value,memory:&mut Memory)->Result<contracts::Rational>{
    if value.is_object(){let r:contracts::Rational=serde_json::from_value(memory.copy(value)?)?;r.validate()?;return Ok(r);}
    let text=match value{Value::String(s)=>{if s.len()>128{return Err("E_LIMIT: rational spelling".into());}memory.reserve(s.len()as u64+VALUE_BYTES)?;s.clone()},Value::Number(n)=>{memory.reserve(64)?;n.to_string()},_=>return Err("E_TYPE: rational input".into())};
    if text.len()>128{return Err("E_LIMIT: rational spelling".into());}
    let(effective,exponent)=if let Some(at)=text.find(['e','E']){(&text[..at],text[at+1..].parse::<i32>()?)}else{(text.as_str(),0)};
    let negative=effective.starts_with('-');let effective=effective.strip_prefix('-').or_else(||effective.strip_prefix('+')).unwrap_or(effective);
    let(whole,fraction)=effective.split_once('.').unwrap_or((effective,""));
    if whole.is_empty()||!whole.bytes().chain(fraction.bytes()).all(|b|b.is_ascii_digit()){return Err("E_TYPE: rational decimal".into());}
    let mut numerator=format!("{whole}{fraction}").parse::<i128>()?;if negative{numerator=-numerator;}
    let power=exponent.checked_sub(i32::try_from(fraction.len())?).ok_or("E_LIMIT: rational exponent")?;
    let mut denominator=1u128;
    if power>=0{numerator=numerator.checked_mul(10i128.checked_pow(power as u32).ok_or("E_NUMERIC: rational exponent")?).ok_or("E_NUMERIC: rational magnitude")?;}
    else{denominator=10u128.checked_pow(power.unsigned_abs()).ok_or("E_NUMERIC: rational denominator")?;}
    reduce_rational(numerator,denominator)
}
/// Use the same exact decimal/rational spelling at a host boundary as the
/// owned program's rational term. No binary64 tolerance or rounding is used.
pub(crate) fn exact_rational_input(value:&Value,budget:&mut Budget<'_>)->Result<contracts::Rational>{
    budget.check()?;
    let mut memory=Memory{live:0,peak:0,limit:budget.limits.memory_bytes.min(8192),work:0,
        reported:0,work_limit:budget.limits.work.saturating_sub(budget.work)};
    memory.reserve(512)?;
    let result=rational(value,&mut memory);
    budget.charge(memory.work,0)?;
    result
}
// The owned temporal law only needs the fractional exact ratio; reducing
// a centuries-long clock to binary64 first can erase an entire local phase.
fn rational_fractional_ratio(time:contracts::Rational,period:contracts::Rational)->Result<f64>{
    if period.numerator<=0{return Err("E_TYPE: rational phase period is not positive".into());}
    let numerator=i128::from(time.numerator)*i128::from(period.denominator);
    let denominator=i128::from(time.denominator)*i128::from(period.numerator);
    let remainder=numerator.rem_euclid(denominator);
    let phase=remainder as f64/denominator as f64;
    // Rounding near one must not cross into a different cycle segment.
    Ok(if phase>=1.{f64::from_bits(1f64.to_bits()-1)}else{phase})
}

fn reduce_rational(numerator:i128,denominator:u128)->Result<contracts::Rational>{
    if denominator==0{return Err("E_NUMERIC: zero rational denominator".into());}
    if numerator==0{return contracts::Rational::new(0,1);}
    let(mut a,mut b)=(numerator.unsigned_abs(),denominator);while b!=0{let r=a%b;a=b;b=r;}
    let g=a.max(1);let magnitude=numerator.unsigned_abs()/g;
    let n=if numerator<0{if magnitude==1u128<<127{i128::MIN}else{-i128::try_from(magnitude)?}}else{i128::try_from(magnitude)?};
    contracts::Rational::new(i64::try_from(n)?,u64::try_from(denominator/g)?)
}
/// Independent observers reuse the exact symbolic clock conversion. The
/// enclosing instrument reserves its numerical scratch before this call.
pub(crate) fn observation_rational(value:&Value,budget:&mut Budget<'_>)->Result<contracts::Rational>{
    let remaining=budget.limits.work.saturating_sub(budget.work);
    let mut scratch=Memory{live:0,peak:0,limit:4096,work:0,reported:0,work_limit:remaining};
    let result=rational(value,&mut scratch);
    budget.charge(scratch.work.saturating_add(32),0)?;
    result
}
fn check_type(value:&Value,kind:&str)->bool{match kind{
    "any"=>true,"number"=>value.is_number(),"integer"=>value.is_i64()||value.is_u64(),"string"=>value.is_string(),
    "boolean"=>value.is_boolean(),"array"=>value.is_array(),"object"=>value.is_object(),"null"=>value.is_null(),
    _=>value["type"]==kind||value["nativeType"]==kind,
}}
enum SortKey{Canonical(Vec<u8>),Numeric(Value)}
impl SortKey{
    fn heap_bytes(&self,limit:u64)->Result<u64>{match self{Self::Canonical(bytes)=>Ok(bytes.capacity()as u64),Self::Numeric(value)=>Ok(value_bytes(value,limit,0)?.saturating_sub(VALUE_BYTES))}}
    fn compare(&self,other:&Self,budget:&mut Budget<'_>)->Result<std::cmp::Ordering>{
        match(self,other){
            (Self::Canonical(left),Self::Canonical(right))=>{budget.charge(left.len().min(right.len())as u64+1,0)?;Ok(left.cmp(right))},
            (Self::Numeric(left),Self::Numeric(right))=>{budget.charge(256,0)?;contracts::exact_real_compare(left,right)?.ok_or_else(||"E_TYPE: numeric sort compares actual finite numbers".into())},
            _=>Err("E_INVARIANT: one declared ordering per native sort".into()),
        }
    }
}
/// A total original-index tie break makes in-place heapsort stable in the
/// exposed source order. Every comparison is cancellable and charged; an
/// untrusted key cannot enter an opaque unmetered library sort.
fn sort_values(rows:&mut[(SortKey,usize,Value)],budget:&mut Budget<'_>)->Result<()>{
    fn compare(rows:&[(SortKey,usize,Value)],left:usize,right:usize,budget:&mut Budget<'_>)->Result<std::cmp::Ordering>{
        Ok(rows[left].0.compare(&rows[right].0,budget)?.then(rows[left].1.cmp(&rows[right].1)))
    }
    fn sift(rows:&mut[(SortKey,usize,Value)],mut root:usize,end:usize,budget:&mut Budget<'_>)->Result<()>{
        loop{budget.check()?;let left=root.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: native sort heap extent")?;
            if left>=end{return Ok(());}let mut child=left;
            if left+1<end&&compare(rows,left,left+1,budget)?==std::cmp::Ordering::Less{child=left+1;}
            if compare(rows,root,child,budget)?!=std::cmp::Ordering::Less{return Ok(());}rows.swap(root,child);root=child;
        }
    }
    let length=rows.len();for root in(0..length/2).rev(){sift(rows,root,length,budget)?;}
    for tail in(1..length).rev(){rows.swap(0,tail);sift(rows,0,tail,budget)?;}Ok(())
}
fn pattern(pattern:&Value,value:&Value,bindings:&mut Bindings,b:&mut Budget<'_>,memory:&mut Memory,depth:u32)->Result<bool>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: pattern depth".into());}
    if let Some(variable)=pattern["$var"].as_str(){
        if variable.is_empty(){return Err("E_TYPE: empty pattern variable".into());}
        if pattern["$type"].as_str().is_some_and(|kind|!check_type(value,kind)){return Ok(false);}
        if let Some(previous)=bindings.get(variable){return Ok(previous==value);}
        memory.slot(variable)?;bindings.insert(variable.into(),memory.copy(value)?);return Ok(true);
    }
    match (pattern,value){
        (Value::Array(a),Value::Array(v))=>{
            if a.len()!=v.len(){return Ok(false);}
            for(p,v)in a.iter().zip(v){if !pattern_match(p,v,bindings,b,memory,depth+1)?{return Ok(false);}}Ok(true)
        }
        (Value::Object(a),Value::Object(v))=>{
            let subset=a.get("$subset")==Some(&Value::Bool(true));
            if !subset&&a.keys().filter(|k|k.as_str()!="$subset").count()!=v.len(){return Ok(false);}
            for(k,p)in a{if k=="$subset"{continue;}let Some(value)=v.get(k)else{return Ok(false);};
                if !pattern_match(p,value,bindings,b,memory,depth+1)?{return Ok(false);}}
            Ok(true)
        }
        _=>Ok(pattern==value),
    }
}
fn pattern_match(p:&Value,v:&Value,s:&mut Bindings,b:&mut Budget<'_>,memory:&mut Memory,depth:u32)->Result<bool>{pattern(p,v,s,b,memory,depth)}
fn replace_pointer(target:&mut Value,pointer:&str,replacement:Value)->Result<()> {
    if pointer.is_empty(){*target=replacement;return Ok(());}
    let at=target.pointer_mut(pointer).ok_or("E_PATH: program patch target absent")?;*at=replacement;Ok(())
}
struct Machine<'a,'b,'c>{program:&'a Value,input:&'a Value,budget:&'b mut Budget<'c>,native:&'b mut NativeCall<'a>,trace:Vec<Value>,trace_bytes:u64,memory:Memory,pure_depth:u32}
/// Inspect the complete executable subtree, including untaken alternatives and
/// every transitively called function. Constants and match patterns are data;
/// the evaluator has no dynamic eval. Rewriting is excluded because its trace
/// is an observable retained effect. Recursive pure functions are admitted by
/// a visited set and remain subject to the ordinary evaluation depth/work cap.
fn pure_expression<'a>(value:&'a Value,program:&'a Value,checked:&mut BTreeSet<&'a str>,budget:&mut Budget<'_>,memory:&mut Memory,depth:u32)->Result<()>{
    budget.charge(1,0)?;if depth>budget.limits.depth{return Err("E_RESOURCE_EXHAUSTED: pure subtree inspection depth".into());}
    match value{
        Value::Array(values)=>{for value in values{pure_expression(value,program,checked,budget,memory,depth+1)?;}},
        Value::Object(values)=>{
            let operation=values.get("op").and_then(Value::as_str);
            if let Some(operation)=operation{
                match operation{
                    "const"=>return Ok(()),
                    "native.query"|"native.invoke"|"rewrite"|"creator.repair-source-iteratively"|"creator.repair-source-iteratively-v2"|"creator.repair-source-iteratively-v3"|"creator.repair-source-iteratively-v4"=>return Err("E_EFFECT: an attempted subtree must be pure, including every called function".into()),
                    "input"|"var"|"let"|"if"|"array"|"record"|"entries"|"object"|"get"|"at"|"length"|"keys"|"statistics.row-correlation"|"statistics.row-path"|
                    "normalize"|"digest"|"identity"|"random"|"integer"|"rational"|"range"|"numeric.repeat"|"map"|"filter"|"fold"|
                    "iterate"|"attempt"|"group"|"concat"|"merge"|"sort"|"unique"|"arithmetic"|"linear.solve"|"linear.rowProjection"|"knowledge.fit-domain"|"knowledge.reconcile-artist-acoustics"|"knowledge.evaluate-written"|"knowledge.evaluate-control"|"value.map-markers"|"geometry.proportions"|"appearance.compare"|"artist.transfer"|"voice.envelope"|"animation.transfer"|"image.transfer"|"image.rgba8"|"image.tileSlice"|"image.protectedMask"|"image.extentMask"|"image.textureCondition"|"image.latentTile"|"image.pairedStatistics"|"image.compositionSignature"|"linear.assign"|"mechanism.induce"|"intervention.discover"|"intervention.learn"|"intervention.eligible"|"intervention.focused"|"intervention.mutate-aligned"|"research.reason"|"geometry.ray-query"|"geometry.fit-affine"|"geometry.fit-surface"|"geometry.fit-camera"|"geometry.estimate-camera"|"geometry.prepare-surface"|"geometry.refine-reference-texture"|"geometry.verify-export"|"geometry.fit-skin"|"geometry.verify-skin"|"geometry.isolate-element"|"geometry.reconstruct-solid"|"geometry.depth-features"|"geometry.projected-footprint"|"independent.measure"|"numeric.sum"|"numeric.compare-sums"|"numeric.bound-motion-curve"|"motion.sample-authored-finite"|"motion.sample-measured-rig-cycle"|"methodology.plan-source-procedure"|"theme.apply-source-spatial-layout"|"text.chars"|"text.slice"|"text.byte-length"|"text.realize-grammar"|"text.acquire-grammar"|"text.acquire-morphology"|"text.apply-morphology"|"statistics.fit-recognition-calibration"|"statistics.fit-joint-identity-calibration"|"statistics.apply-joint-identity-calibration"|"statistics.fit-pregraph-group-likelihood"|"statistics.apply-pregraph-group-likelihood"|"statistics.apply-pregraph-group-page"|"statistics.reviewed-concept-proposals"|"signal.fit-acoustics"|"signal.fit-room-decay"|"signal.gesture-trajectory"|"signal.fit-gesture-targets"|"geometry.same-planar-material"|"geometry.planar-ray-weights"|"geometry.assemble-attached-material"|"geometry.reference-correspondence-schema"|"geometry.refine-reference-correspondence"|"geometry.refine-reference-texture"|"geometry.refine-generated-skin"|"geometry.diagnose-proposal"|"geometry.assemble-learned-pages"|"geometry.prepare-retained-surface"|"geometry.prepare-style-cage"|"geometry.apply-style-cage"|"geometry.construct-axis-assembly"|"geometry.prepare-acquisition-patch"|"geometry.prepare-acquisition-events"|"geometry.prepare-acquisition-views"|"geometry.prepare-acquisition-surface"|"geometry.prepare-acquisition-texture"|"geometry.prepare-acquisition-motion"|"geometry.verify-radial-interfaces"|"geometry.bind-radial-hinges"|"geometry.bind-character-element-rig"|"geometry.edit-original-glb"|"media.verify-independent-element-plate"|"geometry.observe-independent-element-links"|"geometry.assemble-depth-task"|"geometry.plan-depth-surface"|"geometry.observe-reopened-depth-color"|"geometry.recover-depth-bearing"|"geometry.recover-depth-color"|"geometry.acquire-volume-absorption"|"geometry.acquire-volume-affine"|"geometry.acquire-thin-sheet"|"geometry.acquire-uv-conductor"|"geometry.acquire-ideal-mirror"|"geometry.acquire-dielectric-slab"|"geometry.acquire-participating-medium"|"geometry.prepare-metered-clip-lighting"|"geometry.infer-character-hull"|"geometry.measure-character-metric-appearance"|"geometry.bind-character-metric-rig"|"geometry.combine-character-metric-body"|"geometry.extract-character-metric-equipment"|"geometry.verify-character-metric-preview"|"geometry.evaluate-character-reflectance"|"geometry.compare-character-hulls"|"geometry.triangulate-character-landmarks"|"geometry.observe-stereo-motion-hinge"|
                    "creator.taxonomy-draft-view"|"creator.partition-context"|"creator.partition-context-v2"|"creator.partition-context-v3"|"creator.partition-context-v4"|"creator.structured-section-schema-v1"|"creator.structured-section-schema-v2"|"creator.compose-proposals"|"creator.compose-proposals-v2"|"creator.compose-proposals-v3"|"creator.compose-proposals-v4"|"creator.compose-proposals-v5"|"creator.compose-proposals-v6"|"creator.compose-proposals-v7"|"creator.compose-proposals-v8"|"creator.compose-proposals-v9"|"creator.reconcile-proposals"|"creator.ground-proposals"|"creator.ground-proposals-v2"|"creator.ground-proposals-v3"|"creator.ground-proposals-v4"|"creator.ground-proposals-v5"|"creator.ground-proposals-v6"|"creator.ground-proposals-v7"|"creator.ground-proposals-v8"|"creator.ground-proposals-v9"|"creator.ground-proposals-v10"|"creator.ground-proposals-v11"|"creator.ground-proposals-v12"|"creator.ground-proposals-v13"|"creator.ground-proposals-v14"|"creator.ground-proposals-v15"|"creator.ground-proposals-v16"|"creator.ground-proposals-v17"|"creator.ground-proposals-v18"|"creator.ground-proposals-v19"|"creator.choose-grounded"|"creator.select-theme-frontier"|"creator.structure-evidence"|"creator.structure-evidence-v2"|"creator.structure-evidence-v3"|"creator.structure-evidence-v4"|"creator.structure-evidence-v5"|"creator.structure-evidence-v6"|"creator.structure-evidence-v7"|"creator.structure-evidence-v8"|"creator.structure-evidence-v9"|"creator.structure-evidence-v10"|"creator.structure-evidence-v11"|"creator.structure-evidence-v12"|"creator.structure-evidence-v13"|"creator.structure-evidence-v14"|"creator.structure-evidence-v15"|"creator.structure-evidence-v16"|"creator.structure-evidence-v17"|"creator.structure-evidence-v18"|"creator.structure-evidence-v19"|"creator.structure-evidence-v20"|"creator.structure-evidence-v21"|"creator.structure-analogical-evidence-v1"|"creator.structure-acoustic-relations-v1"|"image.recognition-relations"|"recognition.select-pinned-handles"|"bytes.concat"|"chunk.digest"|"bytes.length"|"bytes.sha256"|"compare"|"and"|"or"|"not"|"assert"|"creator.plan-partition-recovery"|"creator.reconcile-partition-recovery"|"creator.plan-cross-source-recovery"|"creator.reconcile-cross-source-recovery"|
                    "call"|"match"|"patch"|"semantic.reason"|"semantic.observe"|"semantic.compose"|"text.resolve-pronunciation"|"text.acquire-pronunciation"|"text.align-singing"|"text.scan-artist-lyrics"|"signal.align-vocal-phones"|"signal.observe-vocal-phones"|"signal.fit-nasal-branch"|"signal.observe-vocal-envelope"|"signal.compare-vocal-evidence"|"voice.balance-delivery-clock"|"voice.select-acquired-pronunciation"|"voice.realize-learned-spectrum"|"voice.realize-learned-pitch"=>{},
                    _=>return Err("E_UNSUPPORTED: pure subtree contains an unknown generic instruction".into()),
                }
                if operation=="call"{
                    let function_name=name(value,"name")?;
                    let function=program["functions"].get(function_name).ok_or("E_TYPE: owned function unavailable")?;
                    if !checked.contains(function_name){memory.reserve(MAP_ENTRY)?;checked.insert(function_name);
                        pure_expression(&function["body"],program,checked,budget,memory,depth+1)?;}
                }
            }
            for(key,child)in values{
                if operation==Some("match")&&key=="pattern"{continue;}
                // The op selector itself is not executable syntax.
                if key=="op"&&operation.is_some(){continue;}
                pure_expression(child,program,checked,budget,memory,depth+1)?;
            }
        },_=>{},
    }Ok(())
}
/// Return a conservative JSON tree allocation and an encoded byte bound.
/// NFC inputs retain the original exact canonical count; literal non-NFC
/// input/output also accounts for its unchanged UTF-8 extent.
pub(crate) fn canonical_extent(value:&Value,limit:u64,depth:u32)->Result<(u64,u64)>{
    if depth>128{return Err("E_RESOURCE_EXHAUSTED: canonical value nesting".into());}
    let add=|a:u64,b:u64|a.checked_add(b).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: canonical value extent");
    let string=|s:&str|->Result<(u64,u64)>{let mut native=0u64;let mut encoded=2u64;for c in s.nfc(){native=add(native,c.len_utf8()as u64)?;
        encoded=add(encoded,match c{'"'|'\\'|'\n'|'\r'|'\t'|'\u{8}'|'\u{c}'=>2,c if c<'\u{20}'=>6,c=>c.len_utf8()as u64})?;}let raw=s.len()as u64;let extra=raw.saturating_sub(native);
        Ok((native.max(raw).checked_mul(2).ok_or("E_LIMIT: literal string")?,add(encoded,extra)?))};
    Ok(match value{
        Value::String(s)=>{let(n,e)=string(s)?;(add(VALUE_BYTES,n)?,e)},
        Value::Array(values)=>{let mut native=add(VALUE_BYTES,(values.len()as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: canonical array")?)?;let mut encoded=2u64;
            for(index,v)in values.iter().enumerate(){let(n,e)=canonical_extent(v,limit,depth+1)?;native=add(native,n.saturating_sub(VALUE_BYTES))?;encoded=add(encoded,e+u64::from(index>0))?;}(native,encoded)},
        Value::Object(values)=>{let mut native=add(VALUE_BYTES+if values.is_empty(){0}else{MAP_BASE},(values.len()as u64).checked_mul(MAP_ENTRY).ok_or("E_LIMIT: canonical object")?)?;let mut encoded=2u64;
            for(index,(k,v))in values.iter().enumerate(){let(kn,ke)=string(k)?;let(n,e)=canonical_extent(v,limit,depth+1)?;native=add(add(native,kn)?,n.saturating_sub(VALUE_BYTES))?;encoded=add(add(encoded,ke)?,e+1+u64::from(index>0))?;}(native,encoded)},
        Value::Null=>(VALUE_BYTES,4),Value::Bool(true)=>(VALUE_BYTES,4),Value::Bool(false)=>(VALUE_BYTES,5),Value::Number(n)=>(VALUE_BYTES,if n.is_f64()&&n.as_f64()==Some(0.0){3}else{n.to_string().len()as u64}),
    })
}
impl<'a,'b,'c> Machine<'a,'b,'c>{
    fn settle_memory_work(&mut self)->Result<()>{
        let observed=self.memory.work.checked_sub(self.memory.reported).ok_or("E_INVARIANT: symbolic allocation work receipt")?;
        let admissible=observed.min(self.budget.limits.work.saturating_sub(self.budget.work));
        self.budget.record_observed(admissible,0,false)?;
        self.memory.reported=self.memory.reported.checked_add(admissible).ok_or("E_LIMIT: symbolic work receipt")?;
        self.memory.work_limit=self.memory.work.checked_add(self.budget.limits.work.saturating_sub(self.budget.work)).ok_or("E_LIMIT: symbolic work accounting")?;
        if admissible!=observed{return Err("E_RESOURCE_EXHAUSTED: aggregate symbolic allocation and execution work".into());}
        Ok(())
    }
    fn account_memory_work(&mut self)->Result<()>{
        self.settle_memory_work()?;
        self.budget.check()
    }
    fn finish_numerical<T>(&mut self,numerical:&crate::owned_inference::Budget,result:Result<T>)->Result<T>{
        // The child's work is already spent, even when cancellation won
        // before publication. Keep the parent/child memory overlap as well.
        self.budget.record_observed(numerical.work,0,true)?;
        self.memory.peak=self.memory.peak.max(self.memory.live.checked_add(numerical.peak_bytes)
            .ok_or("E_LIMIT: combined symbolic and numerical peak")?);
        let value=result?;
        self.budget.check()?;
        Ok(value)
    }
    fn result(&mut self,v:Value)->Result<Value>{
        value_bytes(&v,self.memory.limit,0)?;Ok(v)
    }
    fn canonical(&mut self,value:&Value)->Result<Vec<u8>>{
        self.budget.check()?;let before=self.memory.live;let(native,encoded)=canonical_extent(value,self.memory.limit,0)?;
        self.memory.reserve(native.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: canonical scratch")?)?;
        let bytes=operative::canonical(value)?;if bytes.len()as u64>encoded{return Err("E_INTEGRITY: canonical size preflight".into());}
        self.memory.live=before;self.memory.retain(bytes.capacity()as u64+24)?;Ok(bytes)
    }
    fn digest(&mut self,domain:&str,value:&Value)->Result<String>{
        let before=self.memory.live;let bytes=self.canonical(value)?;let mut hash=Sha256::new();hash.update(b"ASTERION/request/v1\0");hash.update((domain.len()as u64).to_le_bytes());hash.update(domain.as_bytes());
        hash.update((bytes.len()as u64).to_le_bytes());hash.update(bytes);self.memory.live=before;self.memory.reserve(64+VALUE_BYTES)?;Ok(format!("{:x}",hash.finalize()))
    }
    fn arguments(&mut self,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Vec<Value>>{
        let items=list(&e["args"])?;self.memory.reserve((items.len()as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: argument slots")?)?;
        items.iter().map(|x|self.eval(x,scope,depth+1)).collect()
    }
    /// Scaled partial-pivot LU with a computed infinity-norm condition bound.
    /// All coefficients belong to the owning program. The interpreter supplies
    /// only bounded numerical linear algebra; it has no rig or physics model.
    fn solve(&mut self,matrix:&Value,right:&Value,tolerance:f64)->Result<Value>{
        if !tolerance.is_finite()||tolerance<=0.0||tolerance>=1.0{return Err("E_TYPE: linear.solve pivotTolerance must be finite and between zero and one".into());}
        let rows=list(matrix)?;let n=rows.len();if n==0{return Err("E_TYPE: linear.solve empty matrix".into());}
        for row in rows{if list(row)?.len()!=n{return Err("E_TYPE: linear.solve square matrix required".into());}}
        let rhs=list(right)?;if rhs.len()!=n{return Err("E_TYPE: linear.solve right-hand row count".into());}
        let vector=!rhs[0].is_array();let m=if vector{1}else{list(&rhs[0])?.len()};
        if m==0{return Err("E_TYPE: linear.solve empty right-hand columns".into());}
        if !vector{for row in rhs{if list(row)?.len()!=m{return Err("E_TYPE: linear.solve right-hand column count".into());}}}
        let nn=n.checked_mul(n).ok_or("E_LIMIT: linear.solve matrix extent")?;
        let nm=n.checked_mul(m).ok_or("E_LIMIT: linear.solve right-hand extent")?;
        let slots=nn.checked_add(nm).and_then(|v|v.checked_add(n.checked_mul(4)?)).ok_or("E_LIMIT: linear.solve scratch extent")?;
        let bytes=(slots as u64).checked_mul(8).and_then(|v|v.checked_add((n as u64).checked_mul(std::mem::size_of::<usize>()as u64)?)).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: linear.solve scratch bytes")?;
        self.memory.reserve(bytes)?;
        let work=(n as u64).checked_mul(n as u64).and_then(|n2|n2.checked_mul((n as u64).checked_mul(4)?.checked_add((m as u64).checked_mul(3)?)?.checked_add(8)?)).ok_or("E_LIMIT: linear.solve work extent")?;
        self.account_memory_work()?;self.budget.charge(work,0)?;
        let mut a=Vec::new();a.try_reserve_exact(nn)?;
        let mut x=Vec::new();x.try_reserve_exact(nm)?;
        let mut scales=Vec::new();scales.try_reserve_exact(n)?;
        let mut norm_a=0.0f64;
        for(row,values)in rows.iter().enumerate(){
            self.budget.check()?;let mut scale=0.0f64;let mut row_norm=0.0f64;
            for value in list(values)?{let value=numeric(value)?;scale=scale.max(value.abs());row_norm+=value.abs();if !row_norm.is_finite(){return Err("E_NUMERIC: linear.solve row norm overflow".into());}a.push(value);}
            if scale==0.0{return Err("E_NUMERIC: linear.solve singular matrix".into());}scales.push(scale);norm_a=norm_a.max(row_norm);
            if vector{x.push(numeric(&rhs[row])?);}else{for value in list(&rhs[row])?{x.push(numeric(value)?);}}
        }
        let mut swaps=Vec::new();swaps.try_reserve_exact(n)?;
        for k in 0..n{
            self.budget.check()?;
            let mut pivot=k;let mut score=-1.0f64;
            for i in k..n{let next=a[i*n+k].abs()/scales[i];if next>score{score=next;pivot=i;}}
            if a[pivot*n+k].abs()<=tolerance*scales[pivot]||a[pivot*n+k]==0.0{return Err("E_NUMERIC: linear.solve singular or ill-conditioned pivot".into());}
            swaps.push(pivot);
            if pivot!=k{for j in 0..n{a.swap(k*n+j,pivot*n+j);}scales.swap(k,pivot);}
            for i in k+1..n{
                self.budget.check()?;let factor=a[i*n+k]/a[k*n+k];
                if !factor.is_finite(){return Err("E_NUMERIC: linear.solve factor overflow".into());}a[i*n+k]=factor;
                for j in k+1..n{let value=a[i*n+j]-factor*a[k*n+j];if !value.is_finite(){return Err("E_NUMERIC: linear.solve elimination overflow".into());}a[i*n+j]=value;}
            }
        }
        let solve_column=|column:&mut[f64],budget:&Budget<'_>|->Result<()>{
            for(k,pivot)in swaps.iter().enumerate(){column.swap(k,*pivot);}
            for i in 0..n{budget.check()?;let mut value=column[i];for j in 0..i{value-=a[i*n+j]*column[j];}if !value.is_finite(){return Err("E_NUMERIC: linear.solve forward overflow".into());}column[i]=value;}
            for i in (0..n).rev(){budget.check()?;let mut value=column[i];for j in i+1..n{value-=a[i*n+j]*column[j];}value/=a[i*n+i];if !value.is_finite(){return Err("E_NUMERIC: linear.solve backward overflow".into());}column[i]=value;}Ok(())
        };
        let mut column=Vec::new();column.try_reserve_exact(n)?;column.resize(n,0.0);
        let mut inverse_norms=Vec::new();inverse_norms.try_reserve_exact(n)?;inverse_norms.resize(n,0.0f64);
        for j in 0..n{
            self.budget.check()?;column.fill(0.0);column[j]=1.0;solve_column(&mut column,self.budget)?;
            for(i,value)in column.iter().enumerate(){inverse_norms[i]+=value.abs();if !inverse_norms[i].is_finite(){return Err("E_NUMERIC: linear.solve inverse norm overflow".into());}}
        }
        let norm_inverse=inverse_norms.into_iter().fold(0.0f64,f64::max);
        let reciprocal_condition=(1.0/norm_a)/norm_inverse;
        if !reciprocal_condition.is_finite()||reciprocal_condition<=tolerance{return Err("E_NUMERIC: linear.solve ill-conditioned matrix".into());}
        for j in 0..m{for i in 0..n{column[i]=x[i*m+j];}solve_column(&mut column,self.budget)?;for i in 0..n{x[i*m+j]=column[i];}}
        self.memory.reserve((nm as u64).checked_add(n as u64).and_then(|v|v.checked_add(1)).and_then(|v|v.checked_mul(VALUE_BYTES)).ok_or("E_LIMIT: linear.solve output memory")?)?;
        if vector{Ok(Value::Array(x.into_iter().map(finite).collect::<Result<_>>()?))}
        else{let mut result=Vec::new();result.try_reserve_exact(n)?;for values in x.chunks_exact(m){result.push(Value::Array(values.iter().map(|v|finite(*v)).collect::<Result<_>>()?));}Ok(Value::Array(result))}
    }
    // Immutable input, constants and live lexical bindings are already
    // admitted in the retained workspace. Read-only selection does not
    // allocate another copy of their complete trees.
    fn read_operand<'v>(&mut self,e:&'v Value,scope:&'v Scope<'_>,depth:u32)->Result<Cow<'v,Value>> where 'a:'v{
        let op=name(e,"op")?;
        if !matches!(op,"input"|"const"|"var"){return Ok(Cow::Owned(self.eval(e,scope,depth)?));}
        self.account_memory_work()?;self.budget.charge(1,0)?;
        if depth>self.budget.limits.depth{return Err("E_RESOURCE_EXHAUSTED: native program depth".into());}
        let borrowed=match op{
            "input"=>{
                let path=e["path"].as_str().unwrap_or("");
                self.budget.charge(u64::try_from(path.len())?,0)?;
                self.memory.reserve(u64::try_from(path.len())?.checked_add(64).ok_or("E_LIMIT: input pointer scratch")?)?;
                self.input.pointer(path).ok_or("E_PATH: native input selection")?
            },
            "const"=>e.get("value").ok_or("E_TYPE: constant body")?,
            "var"=>scope.get(name(e,"name")?,self.budget)?,
            _=>unreachable!(),
        };
        Ok(Cow::Borrowed(borrowed))
    }
    fn eval(&mut self,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        self.account_memory_work()?;
        let before=self.memory.live;let trace_before=self.trace_bytes;let result=self.eval_inner(e,scope,depth);
        self.memory.live=before.checked_add(self.trace_bytes-trace_before).ok_or("E_LIMIT: symbolic retained trace")?;
        let value=match result{Ok(value)=>value,Err(error)=>{self.settle_memory_work()?;return Err(error);}};
        self.memory.reserve(value_bytes(&value,self.memory.limit,0)?)?;self.account_memory_work()?;Ok(value)
    }
    // Keep family scratch out of the recursive dispatcher. Otherwise each
    // literal and field lookup reserves a stack frame large enough for the
    // most demanding media instruction, before the admitted depth is reached.
    fn eval_inner(&mut self,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        self.budget.charge(1,0)?;
        if depth>self.budget.limits.depth{return Err("E_RESOURCE_EXHAUSTED: native program depth".into());}
        let op=name(e,"op")?;
        match op{
            "input"|"const"|"var"|"let"|
            "if"|"array"|"record"|"entries"|
            "object"|"get"|"at"|"length"|
            "keys"=>self.eval_values(op,e,scope,depth),
            "normalize"|"digest"|"identity"=>self.eval_identity(op,e,scope,depth),
            "random"=>self.eval_random(op,e,scope,depth),
            "integer"|"rational"|"range"|"numeric.repeat"=>self.eval_integral(op,e,scope,depth),
            "iterate"|"attempt"=>self.eval_iteration(op,e,scope,depth),
            "map"|"filter"|"fold"|"group"=>self.eval_collection(op,e,scope,depth),
            "concat"|"merge"|"sort"|"unique"=>self.eval_ordered(op,e,scope,depth),
            "arithmetic"=>self.eval_arithmetic(op,e,scope,depth),
            "value.map-markers"=>{
                let value=self.read_operand(&e["value"],scope,depth+1)?;
                let markers=self.read_operand(&e["markers"],scope,depth+1)?;
                let rules=markers.as_object().ok_or("E_TYPE: marker rules")?;
                let item=name(e,"itemName")?;
                self.map_markers(&value,rules,item,&e["body"],scope,depth+1,0)
            },
            "recognition.select-pinned-handles"=>{
                let handles=self.read_operand(&e["handles"],scope,depth+1)?;
                let candidates=self.read_operand(&e["candidates"],scope,depth+1)?;
                self.account_memory_work()?;
                let limit=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact Character handle index workspace")?;
                self.budget.with_memory_cap(limit,|b|recognition_handle_index::positions(&handles,&candidates,b))
            },
            "knowledge.evaluate-control"=>{
                let control=self.read_operand(&e["control"],scope,depth+1)?;
                let score=self.read_operand(&e["score"],scope,depth+1)?;
                self.account_memory_work()?;
                crate::knowledge_native::evaluate_methodology_control(&control,&score)
            },
            "knowledge.evaluate-written"=>{
                let policy=self.read_operand(&e["policy"],scope,depth+1)?;
                let case=self.read_operand(&e["case"],scope,depth+1)?;
                let native=self.read_operand(&e["native"],scope,depth+1)?;
                self.account_memory_work()?;
                let limit=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: written Methodology workspace")?;
                self.budget.with_memory_cap(limit,|b|crate::knowledge_native::evaluate_written_policy(&policy,&case,&native,b))
            },
            "knowledge.fit-domain"=>{
                let profile=self.eval(&e["profile"],scope,depth+1)?;
                let knowledge=self.read_operand(&e["knowledge"],scope,depth+1)?;
                let observations=self.read_operand(&e["observations"],scope,depth+1)?;
                let evidence=self.read_operand(&e["evidence"],scope,depth+1)?;
                self.account_memory_work()?;
                let limit=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Knowledge domain learning workspace")?;
                self.budget.with_memory_cap(limit,|b|knowledge_domain_learning::changes(
                    profile.as_str().ok_or("E_TYPE: Knowledge derivative")?,&knowledge,&observations,&evidence,b))
            },
            "knowledge.reconcile-artist-acoustics"=>{
                let before=self.read_operand(&e["before"],scope,depth+1)?;
                let candidate=self.read_operand(&e["candidate"],scope,depth+1)?;
                let profile=self.eval(&e["profile"],scope,depth+1)?;
                let namespace=self.eval(&e["namespace"],scope,depth+1)?;
                let strict=e["strict"].as_bool().ok_or("E_TYPE: signed acoustic reconciliation scope")?;
                self.account_memory_work()?;
                let limit=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Artist acoustic reconciliation workspace")?;
                self.budget.with_memory_cap(limit,|b|knowledge_domain_learning::reconcile_artist_acoustics(
                    &before,&candidate,profile.as_str().ok_or("E_TYPE: Artist profile object")?,
                    namespace.as_str().ok_or("E_TYPE: own Artist namespace")?,strict,b))
            },
            "geometry.proportions"|"appearance.compare"|"artist.transfer"|"voice.envelope"|
            "animation.transfer"|"image.transfer"|"image.rgba8"|"image.tileSlice"|
            "image.protectedMask"|"image.extentMask"|"image.textureCondition"=>self.eval_visual(op,e,scope,depth),
            "image.latentTile"|"image.recognition-relations"|"image.compositionSignature"|"image.pairedStatistics"=>self.eval_image_analysis(op,e,scope,depth),
            "linear.solve"|"linear.rowProjection"|"linear.assign"=>self.eval_linear(op,e,scope,depth),
            "geometry.same-planar-material"|"geometry.planar-ray-weights"|"geometry.fit-affine"|"independent.measure"=>self.eval_surface_indices(op,e,scope,depth),
            "semantic.reason"|"semantic.observe"|"semantic.compose"|"geometry.fit-camera"|
            "geometry.estimate-camera"|"geometry.fit-surface"|"geometry.projected-footprint"|"geometry.depth-features"|
            "geometry.reconstruct-solid"=>self.eval_geometry_observation(op,e,scope,depth),
            "geometry.assemble-attached-material"|"geometry.bind-render-trajectory"|"geometry.scope-surface-edit"|"geometry.complete-character-surface"|
            "geometry.assemble-depth-task"|"geometry.plan-depth-surface"|"geometry.observe-reopened-depth-color"|"geometry.recover-depth-color"|
            "geometry.prepare-metered-clip-lighting"=>self.eval_geometry_construct(op,e,scope,depth),
            "geometry.acquire-dielectric-slab"|"geometry.acquire-participating-medium"|"geometry.acquire-ideal-mirror"|"geometry.acquire-uv-conductor"|
            "geometry.acquire-thin-sheet"|"geometry.acquire-volume-affine"|"geometry.acquire-volume-absorption"=>self.eval_optics(op,e,scope,depth),
            "geometry.infer-character-hull"|"geometry.measure-character-metric-appearance"|"geometry.bind-character-metric-rig"|"geometry.bind-character-element-rig"|
            "geometry.extract-character-metric-equipment"|"geometry.combine-character-metric-body"|"geometry.verify-character-metric-preview"|"geometry.evaluate-character-reflectance"|
            "geometry.compare-character-hulls"|"geometry.triangulate-character-landmarks"|"geometry.observe-stereo-motion-hinge"=>self.eval_character(op,e,scope,depth),
            "geometry.verify-spatial-edit"|"media.verify-plate-coverage"|"media.observe-plate-contours"|"media.splice-animation"|
            "geometry.observe-independent-element-links"|"media.verify-independent-element-plate"|"geometry.isolate-element"=>self.eval_geometry_edit(op,e,scope,depth),
            "geometry.fit-skin"|"geometry.verify-skin"|"geometry.prepare-acquisition-patch"|"geometry.prepare-acquisition-events"|"geometry.prepare-acquisition-views"|"geometry.prepare-acquisition-surface"|"geometry.prepare-acquisition-texture"|"geometry.prepare-acquisition-motion"|
            "geometry.recover-depth-bearing"|"geometry.bind-radial-hinges"|"geometry.construct-axis-assembly"|"geometry.edit-original-glb"=>self.eval_rig(op,e,scope,depth),
            "geometry.reference-correspondence-schema"|"geometry.refine-reference-correspondence"|"geometry.refine-reference-texture"|"geometry.refine-generated-skin"|"geometry.diagnose-proposal"|"geometry.assemble-learned-pages"|"geometry.prepare-retained-surface"|"geometry.prepare-style-cage"|"geometry.apply-style-cage"|"geometry.prepare-surface"|
            "geometry.verify-export"|"geometry.verify-radial-interfaces"|"geometry.ray-query"=>self.eval_verify_geometry(op,e,scope,depth),
            "research.reason"|"intervention.learn"|"intervention.eligible"|"intervention.focused"|
            "intervention.mutate-aligned"|"intervention.discover"|"mechanism.induce"=>self.eval_research(op,e,scope,depth),
            "methodology.plan-source-procedure"=>{
                let raw=self.eval(&e["source"],scope,depth+1)?;
                let procedure=self.eval(&e["procedure"],scope,depth+1)?;
                let facts=self.eval(&e["facts"],scope,depth+1)?;
                let completed=self.eval(&e["completed"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE: Methodology procedure live memory")?;
                let raw=raw.as_str().ok_or("E_TYPE: exact authored Methodology source string")?;
                self.budget.with_memory_cap(available,|b|methodology_procedure::plan(raw,&procedure,&facts,&completed,b))
            },
            "theme.apply-source-spatial-layout"=>{
                let native=self.eval(&e["native"],scope,depth+1)?;let layout=self.eval(&e["layout"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE: reference Theme live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=creator_semantics::apply_theme_layout(native,&layout,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)
            },
            "motion.sample-measured-rig-cycle"=>{
                let law=self.eval(&e["law"],scope,depth+1)?;let times=self.eval(&e["times"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE: measured rig cycle live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=rig_cycle_law::sample(&law,&times,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)
            },
            "motion.sample-authored-finite"=>{
                let drivers=self.eval(&e["drivers"],scope,depth+1)?;let times=self.eval(&e["times"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE: authored Motion live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=creator_semantics::sample_authored_motion(&drivers,&times,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)
            },
            "numeric.sum"|"numeric.bound-motion-curve"|"numeric.compare-sums"=>self.eval_numeric(op,e,scope,depth),
            "text.resolve-pronunciation"|"text.acquire-pronunciation"|"signal.align-vocal-phones"|"signal.observe-vocal-phones"|"voice.balance-delivery-clock"|"voice.select-acquired-pronunciation"|"voice.realize-learned-spectrum"|"voice.realize-learned-pitch"|
            "text.scan-artist-lyrics"|"signal.observe-vocal-envelope"|"signal.compare-vocal-evidence"|"text.align-singing"|
            "signal.fit-nasal-branch"|"signal.gesture-trajectory"|"signal.fit-gesture-targets"|"signal.fit-acoustics"|
            "signal.fit-room-decay"=>self.eval_voice(op,e,scope,depth),
            "statistics.row-path"|"statistics.row-correlation"|"statistics.fit-recognition-calibration"|"statistics.fit-pregraph-group-likelihood"|
            "statistics.apply-pregraph-group-likelihood"|"statistics.apply-pregraph-group-page"|"statistics.fit-joint-identity-calibration"|"statistics.apply-joint-identity-calibration"|"statistics.reviewed-concept-proposals"=>self.eval_statistics(op,e,scope,depth),
            "creator.taxonomy-draft-view"=>{
                let decoded=self.eval(&e["decoded"],scope,depth+1)?;let context=self.eval(&e["context"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE: taxonomy draft live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=creator_taxonomy_draft::view(&decoded,&context,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)
            },
            "creator.repair-source-iteratively"|"creator.repair-source-iteratively-v2"|"creator.repair-source-iteratively-v3"|"creator.repair-source-iteratively-v4"=>self.eval_creator_iterative_repair(e,scope,depth),
            "creator.plan-partition-recovery"|"creator.reconcile-partition-recovery"|"creator.plan-cross-source-recovery"|"creator.reconcile-cross-source-recovery"=>self.eval_creator_cross_source_recovery(op,e,scope,depth),
            "creator.structured-section-schema-v1"|"creator.structured-section-schema-v2"=>self.eval_creator_section_schema(op,e,scope,depth),
            "creator.partition-context"|"creator.partition-context-v2"|"creator.partition-context-v3"|"creator.partition-context-v4"|"creator.compose-proposals"|"creator.compose-proposals-v2"|"creator.compose-proposals-v3"|"creator.compose-proposals-v4"|"creator.compose-proposals-v5"|"creator.compose-proposals-v6"|"creator.compose-proposals-v7"|"creator.compose-proposals-v8"|"creator.compose-proposals-v9"|"creator.reconcile-proposals"=>self.eval_creator_composition(op,e,scope,depth),
            "creator.ground-proposals"|"creator.ground-proposals-v2"|"creator.ground-proposals-v3"|"creator.ground-proposals-v4"|"creator.ground-proposals-v5"|"creator.ground-proposals-v6"|"creator.ground-proposals-v7"|"creator.ground-proposals-v8"|"creator.ground-proposals-v9"|"creator.ground-proposals-v10"|"creator.ground-proposals-v11"|"creator.ground-proposals-v12"|"creator.ground-proposals-v13"|"creator.ground-proposals-v14"|"creator.ground-proposals-v15"|"creator.ground-proposals-v16"|"creator.ground-proposals-v17"|"creator.ground-proposals-v18"|"creator.ground-proposals-v19"|"creator.choose-grounded"|"creator.select-theme-frontier"=>self.eval_creator_grounding(op,e,scope,depth),
            "creator.structure-evidence"|"creator.structure-evidence-v2"|"creator.structure-evidence-v3"|"creator.structure-evidence-v4"|"creator.structure-evidence-v5"|"creator.structure-evidence-v6"|"creator.structure-evidence-v7"|"creator.structure-evidence-v8"|"creator.structure-evidence-v9"|"creator.structure-evidence-v10"|"creator.structure-evidence-v11"|"creator.structure-evidence-v12"|"creator.structure-evidence-v13"|"creator.structure-evidence-v14"|"creator.structure-evidence-v15"|"creator.structure-evidence-v16"|"creator.structure-evidence-v17"|"creator.structure-evidence-v18"|"creator.structure-evidence-v19"|"creator.structure-evidence-v20"|"creator.structure-evidence-v21"|"creator.structure-analogical-evidence-v1"|"creator.structure-acoustic-relations-v1"=>self.eval_creator_semantics(e,scope,depth),
            "text.acquire-grammar"|"text.acquire-morphology"|"text.apply-morphology"|"text.realize-grammar"|
            "text.byte-length"|"text.chars"|"text.slice"=>self.eval_language(op,e,scope,depth),
            "bytes.concat"|"chunk.digest"|"bytes.length"|"bytes.sha256"=>self.eval_bytes(op,e,scope,depth),
            "compare"|"and"|"or"|"not"|
            "assert"=>self.eval_predicate(op,e,scope,depth),
            "call"=>self.eval_function(op,e,scope,depth),
            "match"|"rewrite"|"patch"=>self.eval_rules(op,e,scope,depth),
            "native.query"|"native.invoke"=>self.eval_nested(op,e,scope,depth),
            _=>return Err("E_UNSUPPORTED: file-owned native program instruction".into()),
        }
    }
    /// One structural pass: invoke file-owned relocation only on exact marker
    /// leaves. The callbacks retain their original reference/custody checks.
    /// Returned fragments are not recursively reinterpreted as new markers.
    fn map_markers(&mut self,value:&Value,rules:&serde_json::Map<String,Value>,
        item:&str,body:&Value,scope:&Scope<'_>,vm_depth:u32,tree_depth:u32)->Result<Value>{
        self.budget.charge(1,0)?;
        if tree_depth>128||tree_depth>self.budget.limits.depth{
            return Err("E_RESOURCE_EXHAUSTED: marker tree nesting".into());
        }
        match value{
            Value::Object(entries)=>{
                if entries.len()==1 {
                    let (key,payload)=entries.iter().next().unwrap();
                    if rules.get(key).is_some_and(|rule|rule.is_null()||rule==payload){
                        let before=self.memory.live;let trace_before=self.trace_bytes;
                        let mut child=self.memory.scope(Some(scope))?;
                        self.memory.slot(item)?;
                        child.insert_borrowed(item.into(),value);
                        let result=self.eval(body,&child,vm_depth)?;
                        self.memory.live=before.checked_add(self.trace_bytes-trace_before).ok_or("E_LIMIT: marker trace")?;
                        self.memory.retain(value_bytes(&result,self.memory.limit,0)?)?;
                        return Ok(result);
                    }
                }
                self.memory.reserve(MAP_BASE+VALUE_BYTES)?;
                let mut out=serde_json::Map::new();
                for (key,value) in entries {
                    self.memory.slot(key)?;
                    out.insert(key.clone(),self.map_markers(value,rules,item,body,scope,vm_depth,tree_depth+1)?);
                }
                Ok(Value::Object(out))
            }
            Value::Array(values)=>{
                self.memory.reserve((values.len() as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: marker array")?+VALUE_BYTES)?;
                let mut out=Vec::new();out.try_reserve_exact(values.len())?;
                for value in values{out.push(self.map_markers(value,rules,item,body,scope,vm_depth,tree_depth+1)?);}
                Ok(Value::Array(out))
            }
            _=>self.memory.copy(value),
        }
    }
    #[inline(never)]
    fn eval_values(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "input"=>self.memory.copy(self.input.pointer(e["path"].as_str().unwrap_or("")).ok_or("E_PATH: native input selection")?)?,
            "const"=>self.memory.copy(e.get("value").ok_or("E_TYPE: constant body")?)?,
            "var"=>self.memory.copy(scope.get(name(e,"name")?,self.budget)?)?,
            "let"=>{
                let mut local=self.memory.scope(Some(scope))?;for binding in list(&e["bindings"])?{
                    let value=self.eval(&binding["value"],&local,depth+1)?;
                    let name=name(binding,"name")?;self.memory.slot(name)?;local.insert(name.into(),value);
                }self.eval(&e["body"],&local,depth+1)?
            }
            "if"=>{
                let condition=self.eval(&e["condition"],scope,depth+1)?;
                self.eval(if boolean(&condition)?{&e["then"]}else{&e["else"]},scope,depth+1)?
            }
            "array"=>{let items=list(&e["items"])?;self.memory.reserve((items.len()as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: array slots")?)?;
                Value::Array(items.iter().map(|x|self.eval(x,scope,depth+1)).collect::<Result<_>>()?)},
            "record"=>{let fields=e["fields"].as_object().ok_or("E_TYPE: record fields")?;self.memory.reserve(MAP_BASE)?;
                Value::Object(fields.iter().map(|(k,x)|{self.memory.slot(k)?;Ok((k.clone(),self.eval(x,scope,depth+1)?))}).collect::<Result<_>>()?)},
            "entries"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;
                let values=value.as_object().ok_or("E_TYPE: object entries")?;
                self.memory.reserve((values.len()as u64).checked_mul(3*VALUE_BYTES).ok_or("E_LIMIT: entry array slots")?)?;
                let mut entries=Vec::new();entries.try_reserve_exact(values.len())?;
                for(k,v)in values{self.memory.reserve(k.len()as u64)?;entries.push(Value::Array(vec![Value::String(k.clone()),self.memory.copy(v)?]));}Value::Array(entries)
            }
            "object"=>{
                let entries=self.eval(&e["entries"],scope,depth+1)?;self.memory.reserve(MAP_BASE)?;let mut result=serde_json::Map::new();
                for entry in list(&entries)?{
                    let pair=list(entry)?;if pair.len()!=2{return Err("E_TYPE: object entry arity".into());}
                    let key=pair[0].as_str().ok_or("E_TYPE: object computed key")?;
                    self.memory.slot(key)?;if result.insert(key.into(),self.memory.copy(&pair[1])?).is_some(){return Err("E_CONFLICT: duplicate computed object key".into());}
                }Value::Object(result)
            }
            "get"=>{
                let value=self.read_operand(&e["value"],scope,depth+1)?;
                let evaluated_path;
                let path=if let Some(path)=e["path"].as_str(){path}else{evaluated_path=self.eval(&e["path"],scope,depth+1)?;evaluated_path.as_str().ok_or("E_TYPE: computed JSON pointer")?};
                if !path.is_empty()&&!path.starts_with('/'){return Err("E_PATH: JSON pointer must be empty or begin with slash".into());}
                match value.pointer(path){Some(v)=>self.memory.copy(v)?,None=>{
                    if let Some(default)=e.get("default"){self.eval(default,scope,depth+1)?}else{return Err("E_PATH: missing owned program value".into());}
                }}
            }
            "at"=>{
                let value=self.read_operand(&e["value"],scope,depth+1)?;let key=self.eval(&e["key"],scope,depth+1)?;
                let result=match (&*value,&key){
                    (Value::Object(o),Value::String(k))=>o.get(k),
                    (Value::Array(a),Value::Number(n))=>n.as_u64().and_then(|n|usize::try_from(n).ok()).and_then(|n|a.get(n)),_=>None,
                }.ok_or("E_PATH: program index")?;self.memory.copy(result)?
            }
            "length"=>{
                let value=self.read_operand(&e["value"],scope,depth+1)?;
                json!(match &*value{Value::Array(a)=>a.len(),Value::Object(o)=>o.len(),Value::String(s)=>{self.budget.charge(u64::try_from(s.len())?,0)?;s.chars().count()},_=>return Err("E_TYPE: length operand".into())})
            }
            "keys"=>{
                let value=self.read_operand(&e["value"],scope,depth+1)?;
                Value::Array(value.as_object().ok_or("E_TYPE: keys operand")?.keys().map(|k|{self.memory.slot(k)?;Ok(json!(k))}).collect::<Result<_>>()?)
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_identity(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "normalize"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;let text=value.as_str().ok_or("E_TYPE: normalized text")?;
                let stable=self.memory.live;
                let length=text.nfc().map(char::len_utf8).sum::<usize>();self.memory.reserve(length as u64+VALUE_BYTES)?;
                let mut normalized=String::with_capacity(length);normalized.extend(text.nfc());
                if e["lowercase"]==true{
                    let length=normalized.chars().flat_map(char::to_lowercase).map(char::len_utf8).sum::<usize>();self.memory.reserve(length as u64+VALUE_BYTES)?;
                    let mut lower=String::with_capacity(length);lower.extend(normalized.chars().flat_map(char::to_lowercase));normalized=lower;
                    self.memory.live=stable;self.memory.retain(normalized.capacity()as u64+VALUE_BYTES)?;
                    let length=normalized.nfc().map(char::len_utf8).sum::<usize>();self.memory.reserve(length as u64+VALUE_BYTES)?;
                    let mut canonical=String::with_capacity(length);canonical.extend(normalized.nfc());normalized=canonical;
                    self.memory.live=stable;self.memory.retain(normalized.capacity()as u64+VALUE_BYTES)?;
                }
                if e["trim"]==true{self.memory.reserve(normalized.trim().len()as u64+VALUE_BYTES)?;normalized=normalized.trim().to_owned();self.memory.live=stable;self.memory.retain(normalized.capacity()as u64+VALUE_BYTES)?;}
                Value::String(normalized)
            }
            "digest"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;
                let digest=self.digest(e["domain"].as_str().unwrap_or("owned-program"),&value)?;
                if e["bytes"]==true{self.memory.reserve(32*VALUE_BYTES)?;Value::Array((0..32).map(|i|u8::from_str_radix(&digest[i*2..i*2+2],16).map(|n|json!(n))).collect::<std::result::Result<_,_>>()?)}else{Value::String(digest)}
            }
            "identity"=>{
                let namespace=self.eval(&e["namespace"],scope,depth+1)?;
                let namespace=namespace.as_str().ok_or("E_TYPE: semantic namespace")?.parse::<crate::neutral::identity::NamespaceId>()?;
                let seed=self.eval(&e["seed"],scope,depth+1)?;
                let mut hash=Sha256::new();hash.update(b"ASTERION/owned-identity/1\0");hash.update(self.canonical(&seed)?);
                hash.update(name(e,"stream")?.as_bytes());let bytes=hash.finalize();let mut local:[u8;16]=bytes[..16].try_into()?;
                local[6]=(local[6]&15)|0x40;local[8]=(local[8]&63)|0x80;
                json!(crate::neutral::identity::SemanticId{namespace,local}.to_string())
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_random(&mut self,_op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok({
                let seed=self.eval(&e["seed"],scope,depth+1)?;let seed=self.canonical(&seed)?;
                let shape=self.eval(&e["shape"],scope,depth+1)?;
                let shape=list(&shape)?.iter().map(|n|n.as_u64().ok_or("E_TYPE: random tensor axis")).collect::<std::result::Result<Vec<_>,_>>()?;
                if shape.len()>16||shape.contains(&0){return Err("E_TYPE: random tensor shape".into());}
                let extent=shape.iter().try_fold(1u64,|a,n|a.checked_mul(*n).ok_or("E_LIMIT: random extent"))?;
                self.memory.reserve(extent.checked_mul(VALUE_BYTES).ok_or("E_RESOURCE_EXHAUSTED: random tensor memory")?)?;
                self.budget.charge(extent.checked_mul(16).ok_or("E_LIMIT: random work")?,0)?;
                let stream=name(e,"stream")?;let distribution=name(e,"distribution")?;
                if !matches!(distribution,"normal"|"uniform"){return Err("E_TYPE: random distribution".into());}
                let indexed=if e.get("origin").is_some()||e.get("globalShape").is_some(){
                    let origin=self.eval(&e["origin"],scope,depth+1)?;let global=self.eval(&e["globalShape"],scope,depth+1)?;
                    let origin=list(&origin)?.iter().map(|n|n.as_u64().ok_or("E_TYPE: exact global noise origin")).collect::<std::result::Result<Vec<_>,_>>()?;
                    let global=list(&global)?.iter().map(|n|n.as_u64().ok_or("E_TYPE: exact global noise extent")).collect::<std::result::Result<Vec<_>,_>>()?;
                    if origin.len()!=shape.len()||global.len()!=shape.len()||global.contains(&0)||(0..shape.len()).any(|i|origin[i].checked_add(shape[i]).is_none_or(|n|n>global[i])){
                        return Err("E_SCOPE: actual global-coordinate random tile incidence".into());}
                    global.iter().try_fold(1u64,|a,n|a.checked_mul(*n).ok_or("E_LIMIT: exact global noise extent"))?;
                    Some((origin,global))
                }else{None};
                let mut values=Vec::with_capacity(usize::try_from(extent)?);let mut counter=0u64;
                while values.len()<extent as usize{
                    self.budget.check()?;
                    let(global_index,hashed_counter)=if let Some((origin,global))=&indexed{
                        self.budget.charge(shape.len()as u64*4+1,0)?;let mut local=values.len()as u64;let mut global_index=0u64;let mut stride=1u64;
                        for axis in (0..shape.len()).rev(){let coordinate=local%shape[axis];local/=shape[axis];global_index=global_index.checked_add((origin[axis]+coordinate).checked_mul(stride).ok_or("E_LIMIT: global noise offset")?).ok_or("E_LIMIT: global noise offset")?;stride=stride.checked_mul(global[axis]).ok_or("E_LIMIT: global noise strides")?;}
                        (global_index,if distribution=="normal"{global_index/2}else{global_index})
                    }else{(values.len()as u64,counter)};
                    let mut hash=Sha256::new();hash.update(b"ASTERION/owned-random/1\0");hash.update(&seed);hash.update(stream.as_bytes());hash.update(counter.to_le_bytes());
                    // Indexed windows address the same immutable global random
                    // field. Shared halo samples do not receive new tile noise.
                    if indexed.is_some(){hash=Sha256::new();hash.update(b"ASTERION/owned-random/1\0");hash.update(&seed);hash.update(stream.as_bytes());hash.update(hashed_counter.to_le_bytes());}
                    counter=counter.checked_add(1).ok_or("E_LIMIT: random counter")?;
                    let raw=hash.finalize();let a=u64::from_le_bytes(raw[..8].try_into()?);let b=u64::from_le_bytes(raw[8..16].try_into()?);
                    // A 53-bit midpoint can round to one in binary64, and a
                    // subsequent binary32 cast has its own endpoint rounding.
                    // Both lattices below represent every midpoint exactly.
                    let u=((a>>12)as f64+0.5)/4_503_599_627_370_496.;let v=((b>>12)as f64+0.5)/4_503_599_627_370_496.;
                    if distribution=="uniform"{values.push(json!((((a>>41)as f64+0.5)/8_388_608.)as f32));}
                    else{
                        let radius=libm::sqrt(-2.*libm::log(u));let angle=std::f64::consts::TAU*v;
                        values.push(json!((radius*if indexed.is_some()&&global_index%2==1{libm::sin(angle)}else{libm::cos(angle)})as f32));
                        if indexed.is_none()&&values.len()<extent as usize{values.push(json!((radius*libm::sin(angle))as f32));}
                    }
                }
                self.memory.reserve((shape.len()as u64)*VALUE_BYTES+MAP_BASE+2*MAP_ENTRY)?;
                let mut result=serde_json::Map::new();result.insert("shape".into(),Value::Array(shape.into_iter().map(Value::from).collect()));result.insert("values".into(),Value::Array(values));Value::Object(result)
            })
    }
    #[inline(never)]
    fn eval_integral(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "integer"=>{
                let values=self.arguments(e,scope,depth)?;
                let args=values.iter().map(|v|v.as_i64().map(i128::from).or_else(||v.as_u64().map(i128::from)).ok_or("E_TYPE: exact integer")).collect::<std::result::Result<Vec<_>,_>>()?;
                let (a,b)=if args.len()==2{(args[0],args[1])}else{return Err("E_TYPE: exact integer arity".into());};
                let result=match name(e,"operator")?{
                    "add"=>a.checked_add(b),"sub"=>a.checked_sub(b),"mul"=>a.checked_mul(b),
                    "div"=>a.checked_div(b),"rem"=>a.checked_rem_euclid(b),
                    "and"=>Some(a&b),"or"=>Some(a|b),"xor"=>Some(a^b),
                    "shl"=>u32::try_from(b).ok().filter(|n|*n<64).and_then(|n|a.checked_shl(n)),
                    "shr"=>u32::try_from(b).ok().filter(|n|*n<64).and_then(|n|a.checked_shr(n)),
                    _=>return Err("E_UNSUPPORTED: exact integer operator".into()),
                }.ok_or("E_NUMERIC: exact integer overflow/domain")?;
                if let Ok(value)=i64::try_from(result){json!(value)}else{json!(u64::try_from(result).map_err(|_|"E_NUMERIC: integer result extent")?)}
            }
            "rational"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;let value=rational(&value,&mut self.memory)?;
                if let Some(period)=e.get("phasePeriod"){
                    if e.get("scale").is_some()||e.get("offset").is_some()||e["float"]!=true{
                        return Err("E_TYPE: exact wrapped rational phase has one typed conversion and no affine pretransform".into());
                    }
                    let actual=self.eval(period,scope,depth+1)?;
                    return finite(rational_fractional_ratio(value,rational(&actual,&mut self.memory)?)?);
                }
                let scale=if let Some(scale)=e.get("scale"){let scale=self.eval(scale,scope,depth+1)?;rational(&scale,&mut self.memory)?}else{contracts::Rational::new(1,1)?};
                let offset=if let Some(offset)=e.get("offset"){let offset=self.eval(offset,scope,depth+1)?;rational(&offset,&mut self.memory)?}else{contracts::Rational::new(0,1)?};
                let product=reduce_rational(i128::from(value.numerator)*i128::from(scale.numerator),u128::from(value.denominator)*u128::from(scale.denominator))?;
                let numerator=(i128::from(product.numerator)*i128::from(offset.denominator)).checked_add(i128::from(offset.numerator)*i128::from(product.denominator)).ok_or("E_NUMERIC: rational addition")?;
                let result=reduce_rational(numerator,u128::from(product.denominator)*u128::from(offset.denominator))?;
                if e["float"]==true{finite(result.numerator as f64/result.denominator as f64)?}else{self.memory.reserve(MAP_BASE+2*MAP_ENTRY+64)?;serde_json::to_value(result)?}
            }
            "numeric.repeat"=>{
                let scalar=self.eval(&e["value"],scope,depth+1)?;
                if scalar.as_f64().is_none_or(|value|!value.is_finite()){return Err("E_NUMERIC: repeated scalar must be finite".into());}
                let count=self.eval(&e["count"],scope,depth+1)?.as_u64().ok_or("E_TYPE: numeric repeat count")?;
                self.budget.charge(count,0)?;self.memory.reserve(count.checked_mul(VALUE_BYTES).ok_or("E_LIMIT: repeated scalar extent")?)?;
                let count=usize::try_from(count)?;let mut values=Vec::new();values.try_reserve_exact(count)?;
                // Bound cancellation latency during the actual value creation.
                while values.len()<count{self.budget.check()?;let end=(values.len()+4096).min(count);values.resize(end,scalar.clone());}
                Value::Array(values)
            }
            "range"=>{
                let start=self.eval(&e["start"],scope,depth+1)?.as_i64().ok_or("E_TYPE: range start")?;
                let end=self.eval(&e["end"],scope,depth+1)?.as_i64().ok_or("E_TYPE: range end")?;
                let n=end.checked_sub(start).filter(|n|*n>=0).ok_or("E_RANGE: native range")? as u64;
                self.budget.charge(n,0)?;
                self.memory.reserve(n.checked_mul(VALUE_BYTES).ok_or("E_RESOURCE_EXHAUSTED: range memory")?)?;
                Value::Array((start..end).map(|n|json!(n)).collect())
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_iteration(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "iterate"=>{
                let state_name=e["stateName"].as_str().unwrap_or("state");let index_name=e["indexName"].as_str().unwrap_or("iteration");
                if state_name.is_empty()||index_name.is_empty()||state_name==index_name{return Err("E_TYPE: iterate requires distinct nonempty state/index bindings".into());}
                let stable=self.memory.live;let retained_trace=self.trace_bytes;
                let state=self.eval(&e["initial"],scope,depth+1)?;
                let maximum=self.eval(&e["maximum"],scope,depth+1)?.as_u64().ok_or("E_TYPE: iterate maximum must be a nonnegative exact integer")?;
                let mut local=self.memory.scope(Some(scope))?;
                self.memory.slot(state_name)?;self.memory.slot(index_name)?;
                local.insert(state_name.into(),state);local.insert(index_name.into(),json!(0u64));
                let mut iterations=0u64;
                let complete=loop{
                    // This is the actual live state, not an array of planned
                    // iterations. Replaced state and condition temporaries are
                    // dropped between steps; observable traces remain charged.
                    self.memory.live=stable.checked_add(self.trace_bytes-retained_trace).ok_or("E_LIMIT: iterate trace memory")?;
                    self.memory.reserve(scope_bytes(&local,self.memory.limit)?)?;self.account_memory_work()?;
                    self.budget.branch()?;
                    let condition=boolean(&self.eval(&e["condition"],&local,depth+1)?)?;
                    if !condition{break true;}
                    if iterations==maximum{break false;}
                    let next=self.eval(&e["body"],&local,depth+1)?;
                    local.insert(state_name.into(),next);
                    iterations=iterations.checked_add(1).ok_or("E_LIMIT: exact iterate counter")?;
                    local.insert(index_name.into(),json!(iterations));
                };
                let state=match local.values.remove(state_name){Some(Cow::Owned(state))=>state,_=>return Err("E_INVARIANT: retained iterate state".into())};drop(local);
                self.memory.live=stable.checked_add(self.trace_bytes-retained_trace).ok_or("E_LIMIT: iterate result trace")?;
                self.memory.retain(value_bytes(&state,self.memory.limit,0)?)?;
                self.memory.reserve(MAP_BASE+3*MAP_ENTRY+3*VALUE_BYTES+64)?;
                let mut result=serde_json::Map::new();result.insert("state".into(),state);result.insert("iterations".into(),json!(iterations));result.insert("complete".into(),json!(complete));Value::Object(result)
            }
            "attempt"=>{
                let expression=e.get("value").ok_or("E_TYPE: attempted expression")?;
                let stable=self.memory.live;
                self.memory.reserve(u64::from(self.budget.limits.depth).checked_add(1).and_then(|n|n.checked_mul(256)).and_then(|n|n.checked_add(MAP_BASE)).ok_or("E_LIMIT: pure inspection stack")?)?;
                let mut checked=BTreeSet::new();
                pure_expression(expression,self.program,&mut checked,self.budget,&mut self.memory,0)?;
                drop(checked);self.memory.live=stable;self.account_memory_work()?;
                self.memory.reserve(2*MAP_BASE+5*MAP_ENTRY+6*VALUE_BYTES+128)?;
                self.pure_depth=self.pure_depth.checked_add(1).ok_or("E_LIMIT: nested pure attempts")?;
                let outcome=self.eval(expression,scope,depth+1);self.pure_depth-=1;
                // Work spent on a rejected candidate is real. It cannot be
                // reset by catching its predicate or by trying another plan.
                self.account_memory_work()?;self.budget.check()?;
                let mut result=serde_json::Map::new();
                match outcome{
                    Ok(value)=>{result.insert("accepted".into(),json!(true));result.insert("value".into(),value);result.insert("error".into(),Value::Null);},
                    Err(error)=>match error.downcast::<PredicateFailure>(){
                        Ok(failure)=>{let failure=*failure;self.memory.reserve(failure.message.capacity()as u64+VALUE_BYTES)?;
                            let mut rejection=serde_json::Map::new();rejection.insert("code".into(),json!("E_PREDICATE"));rejection.insert("message".into(),Value::String(failure.message));
                            result.insert("accepted".into(),json!(false));result.insert("value".into(),Value::Null);result.insert("error".into(),Value::Object(rejection));},
                        Err(error)=>return Err(error),
                    },
                }Value::Object(result)
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_collection(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "map"|"filter"|"fold"=>{
                let items=self.read_operand(&e["value"],scope,depth+1)?;let mut output=Vec::new();let mut output_heap=0u64;
                let stable=self.memory.live;let retained_trace=self.trace_bytes;
                let folding=e["op"]=="fold";
                let item_name=e["itemName"].as_str().unwrap_or("item");let index_name=e["indexName"].as_str().unwrap_or("index");let accumulator_name=e["accumulatorName"].as_str().unwrap_or("acc");
                // Retain the established binding precedence of existing signed
                // programs, including callers naming the iteration item "index".
                // The correction here is solely that non-fold operations do not
                // introduce a nonexistent accumulator.
                let mut accumulator=if folding{self.eval(&e["initial"],scope,depth+1)?}else{Value::Null};
                for(i,item)in list(&items)?.iter().enumerate(){
                    self.budget.charge(1,0)?;let mut local=self.memory.scope(Some(scope))?;
                    for name in [item_name,index_name]{self.memory.slot(name)?;}
                    local.insert_borrowed(item_name.into(),item);
                    local.insert(index_name.into(),json!(i));
                    // A map/filter declares only an item and an index. Do not
                    // overwrite an enclosing fold's live accumulator with null.
                    if folding{self.memory.slot(accumulator_name)?;
                        local.insert_borrowed(accumulator_name.into(),&accumulator);}
                    let result=self.eval(&e["body"],&local,depth+1)?;
                    drop(local);
                    if e["op"]=="fold"{accumulator=result;}else if e["op"]=="filter"{if boolean(&result)?{output_heap=output_heap.checked_add(value_bytes(item,self.memory.limit,0)?.saturating_sub(VALUE_BYTES)).ok_or("E_LIMIT: filter retained memory")?;self.memory.reserve(VALUE_BYTES)?;output.try_reserve_exact(1)?;output.push(self.memory.copy(item)?);}}
                    else{output_heap=output_heap.checked_add(value_bytes(&result,self.memory.limit,0)?.saturating_sub(VALUE_BYTES)).ok_or("E_LIMIT: map retained memory")?;self.memory.reserve(VALUE_BYTES)?;output.try_reserve_exact(1)?;output.push(result);}
                    self.memory.live=stable.checked_add(self.trace_bytes-retained_trace).ok_or("E_LIMIT: iteration memory")?;
                    self.memory.reserve(value_bytes(&accumulator,self.memory.limit,0)?)?;
                    self.memory.retain((output.capacity()as u64).checked_mul(VALUE_BYTES).and_then(|n|n.checked_add(output_heap)).ok_or("E_LIMIT: iteration result extent")?)?;
                }
                if e["op"]=="fold"{accumulator}else{Value::Array(output)}
            }
            "group"=>{
                // Generic keyed collection processing. Canonical keys order
                // the groups; source iteration orders each group's actual rows.
                let items=self.read_operand(&e["value"],scope,depth+1)?;let items=list(&items)?;
                let item_name=e["itemName"].as_str().unwrap_or("item");let index_name=e["indexName"].as_str().unwrap_or("index");
                if item_name==index_name{return Err("E_TYPE: group item/index bindings must differ".into());}
                let mut groups:BTreeMap<Vec<u8>,(Value,Vec<Value>)>=BTreeMap::new();
                let stable=self.memory.live;let retained_trace=self.trace_bytes;let mut retained=MAP_BASE;self.memory.reserve(MAP_BASE)?;
                for(index,item)in items.iter().enumerate(){
                    self.budget.charge(1,0)?;let mut local=self.memory.scope(Some(scope))?;
                    self.memory.slot(item_name)?;self.memory.slot(index_name)?;local.insert_borrowed(item_name.into(),item);local.insert(index_name.into(),json!(index));
                    let key=self.eval(&e["key"],&local,depth+1)?;let encoded=self.canonical(&key)?;
                    let comparisons=u64::from(usize::BITS-groups.len().max(1).leading_zeros());
                    self.budget.charge((encoded.len()as u64).checked_add(1).and_then(|n|n.checked_mul(comparisons)).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: canonical group ordering work")?,0)?;
                    let (_,rows)=match groups.entry(encoded){
                        std::collections::btree_map::Entry::Vacant(entry)=>{
                            // Parsing these already bounded canonical bytes
                            // returns a normalized actual key, not a stringified
                            // surrogate or the host's guess of its meaning.
                            let(native,spelling)=canonical_extent(&key,self.memory.limit,0)?;
                            self.memory.reserve(native.checked_mul(2).and_then(|n|n.checked_add(spelling.checked_mul(2)?)).and_then(|n|n.checked_add(MAP_ENTRY+256)).ok_or("E_LIMIT: canonical group key projection")?)?;
                            self.budget.charge((entry.key().len()as u64).checked_mul(4).ok_or("E_LIMIT: canonical group key parsing work")?,0)?;
                            let normalized:Value=serde_json::from_slice(entry.key())?;
                            let own=value_bytes(&normalized,self.memory.limit,0)?.checked_add(entry.key().capacity()as u64).and_then(|n|n.checked_add(MAP_ENTRY+128)).ok_or("E_LIMIT: group key retention")?;
                            retained=retained.checked_add(own).ok_or("E_LIMIT: grouped retained keys")?;entry.insert((normalized,Vec::new()))
                        },
                        std::collections::btree_map::Entry::Occupied(entry)=>entry.into_mut(),
                    };
                    if rows.len()==rows.capacity(){let next=rows.capacity().max(4).checked_mul(2).ok_or("E_LIMIT: grouped row capacity")?;
                        let added=((next-rows.capacity())as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: grouped row allocation")?;
                        // A reallocating allocator may keep the old buffer
                        // live while it creates the complete replacement.
                        self.memory.reserve((next as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: grouped replacement allocation")?)?;
                        self.budget.charge(rows.len()as u64,0)?;rows.try_reserve_exact(next-rows.len())?;
                        retained=retained.checked_add(added).ok_or("E_LIMIT: grouped row slots")?;
                    }
                    let item_bytes=value_bytes(item,self.memory.limit,0)?;let copy=self.memory.copy(item)?;rows.push(copy);
                    retained=retained.checked_add(item_bytes.saturating_sub(VALUE_BYTES)).ok_or("E_LIMIT: grouped row retention")?;
                    drop(key);drop(local);self.memory.live=stable.checked_add(self.trace_bytes-retained_trace).ok_or("E_LIMIT: group trace retention")?;self.memory.retain(retained)?;
                }
                self.memory.reserve((groups.len()as u64).checked_mul(VALUE_BYTES+MAP_BASE+2*MAP_ENTRY+64).ok_or("E_LIMIT: grouped output projection")?)?;
                let mut result=Vec::new();result.try_reserve_exact(groups.len())?;
                for(_, (key,items))in groups{self.budget.charge(1,0)?;let mut record=serde_json::Map::new();record.insert("key".into(),key);record.insert("items".into(),Value::Array(items));result.push(Value::Object(record));}
                Value::Array(result)
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_ordered(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "concat"=>{
                let args=self.arguments(e,scope,depth)?;
                if args.iter().all(Value::is_string){let length=args.iter().try_fold(0usize,|sum,v|sum.checked_add(v.as_str().unwrap_or("").len()).ok_or("E_LIMIT: concatenated text"))?;
                    self.memory.reserve(length as u64+VALUE_BYTES)?;let mut text=String::with_capacity(length);for value in args{text.push_str(value.as_str().ok_or("E_TYPE: concatenated text")?);}Value::String(text)}
                else{let mut items=Vec::new();for arg in args{for value in list(&arg)?{self.memory.reserve(VALUE_BYTES)?;items.try_reserve_exact(1)?;items.push(self.memory.copy(value)?);}}Value::Array(items)}
            }
            "merge"=>{
                self.memory.reserve(MAP_BASE)?;let mut merged=serde_json::Map::new();for arg in self.arguments(e,scope,depth)?{
                    for(k,v)in arg.as_object().ok_or("E_TYPE: merge operand")?{
                        if merged.get(k).is_some_and(|old|old!=v)&&e["replace"]!=true{return Err("E_CONFLICT: explicit field merge required".into());}
                        self.memory.slot(k)?;merged.insert(k.clone(),self.memory.copy(v)?);
                    }
                }Value::Object(merged)
            }
            "sort"|"unique"=>{
                let numeric_order=match e["order"].as_str(){None if e["order"].is_null()=>false,Some("canonical")=>false,Some("numeric")=>true,_=>return Err("E_TYPE: native sort order must be canonical or numeric".into())};
                let value=self.read_operand(&e["value"],scope,depth+1)?;let mut indexed=Vec::new();let stable=self.memory.live;let retained_trace=self.trace_bytes;let mut retained=0u64;
                for(i,value)in list(&value)?.iter().enumerate(){
                    let key=if let Some(key)=e.get("key"){
                        let mut local=self.memory.scope(Some(scope))?;self.memory.slot("item")?;local.insert_borrowed("item".into(),value);self.eval(key,&local,depth+1)?
                    }else{self.memory.copy(value)?};
                    let ordered=if numeric_order{
                        // Validate even a singleton sort key. Exact native rational clocks,
                        // wide integers and binary64 share the same represented-real order.
                        self.budget.charge(256,0)?;
                        if contracts::exact_real_compare(&key,&key)?.is_none(){return Err("E_TYPE: finite actual numeric sort key".into());}
                        SortKey::Numeric(self.memory.copy(&key)?)
                    }else{SortKey::Canonical(self.canonical(&key)?)};
                    let copy=self.memory.copy(value)?;
                    retained=retained.checked_add(ordered.heap_bytes(self.memory.limit)?).and_then(|n|n.checked_add(value_bytes(&copy,self.memory.limit,0).ok()?.saturating_sub(VALUE_BYTES))).ok_or("E_LIMIT: sorting retained values")?;
                    if indexed.len()==indexed.capacity(){let next=indexed.capacity().max(4).checked_mul(2).ok_or("E_LIMIT: sort index capacity")?;
                        self.memory.reserve((next as u64).checked_mul(std::mem::size_of::<(SortKey,usize,Value)>()as u64).ok_or("E_LIMIT: sort replacement allocation")?)?;
                        self.budget.charge(indexed.len()as u64,0)?;indexed.try_reserve_exact(next-indexed.len())?;
                    }indexed.push((ordered,i,copy));drop(key);
                    self.memory.live=stable.checked_add(self.trace_bytes-retained_trace).ok_or("E_LIMIT: sorting trace")?;
                    self.memory.retain(retained.checked_add((indexed.capacity()as u64).checked_mul(std::mem::size_of::<(SortKey,usize,Value)>()as u64).ok_or("E_LIMIT: sort index extent")?).ok_or("E_LIMIT: sort index memory")?)?;
                }
                self.account_memory_work()?;sort_values(&mut indexed,self.budget)?;
                if e["op"]=="unique"{let mut kept=0;for index in 0..indexed.len(){self.budget.check()?;
                    if kept==0||indexed[kept-1].0.compare(&indexed[index].0,self.budget)?!=std::cmp::Ordering::Equal{indexed.swap(kept,index);kept+=1;}}
                    indexed.truncate(kept);
                }
                self.memory.reserve((indexed.len()as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: sort result slots")?)?;
                Value::Array(indexed.into_iter().map(|(_,_,value)|value).collect())
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_arithmetic(&mut self,_op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok({
                let args=self.arguments(e,scope,depth)?.iter().map(numeric).collect::<Result<Vec<_>>>()?;
                let unary=||args.first().copied().ok_or("E_TYPE: arithmetic operand");
                let binary=||if args.len()==2{Ok((args[0],args[1]))}else{Err("E_TYPE: binary arithmetic arity")};
                let answer=match name(e,"operator")?{
                    "add"=>args.iter().sum(),"mul"=>args.iter().product(),
                    "sub"=>{let(a,b)=binary()?;a-b},"div"=>{let(a,b)=binary()?;a/b},
                    "pow"=>{let(a,b)=binary()?;libm::pow(a,b)},"min"=>args.iter().copied().reduce(f64::min).ok_or("E_TYPE: empty minimum")?,
                    "max"=>args.iter().copied().reduce(f64::max).ok_or("E_TYPE: empty maximum")?,
                    "neg"=>-unary()?,"abs"=>unary()?.abs(),"sqrt"=>libm::sqrt(unary()?),
                    "sin"=>libm::sin(unary()?),"cos"=>libm::cos(unary()?),"exp"=>libm::exp(unary()?),"log"=>libm::log(unary()?),
                    "acos"=>{if args.len()!=1||!(-1.0..=1.0).contains(&args[0]){return Err("E_RANGE: acos requires one finite operand in [-1,1]".into());}libm::acos(args[0])},
                    // Preserve tiny and large finite coordinates that a
                    // square-add-sqrt expansion would erase or overflow.
                    "hypot"=>{let(x,y)=binary()?;libm::hypot(x,y)},
                    "atan2"=>{let(y,x)=binary()?;if y==0.&&x==0.{return Err("E_RANGE: atan2 has no direction at the origin".into());}libm::atan2(y,x)},
                    "sinc-sqrt"|"cos-sqrt"=>{if args.len()!=1{return Err("E_TYPE: smooth squared-angle unary arity".into());}
                        self.budget.charge(crate::owned_mechanics::rotation::WORK,0)?;
                        crate::owned_mechanics::rotation::value_derivative(name(e,"operator")?,args[0])?.0},
                    "floor"=>libm::floor(unary()?),"ceil"=>libm::ceil(unary()?),
                    _=>return Err("E_UNSUPPORTED: arithmetic operator".into()),
                };finite(answer)?
            })
    }
    #[inline(never)]
    fn eval_visual(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.proportions"|"appearance.compare"|"artist.transfer"|"voice.envelope"|"animation.transfer"|"image.transfer"=>{
                let tensor=self.eval(&e["tensor"],scope,depth+1)?;
                let models=self.read_operand(&e["models"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: visual operator workspace")?;
                if e["op"]=="geometry.proportions"{
                    self.budget.with_memory_cap(available,|b|crate::knowledge_proportions::apply(tensor,&models,e,b))?
                }else if e["op"]=="appearance.compare"{
                    self.budget.with_memory_cap(available,|b|crate::knowledge_appearance::compare(&tensor,&models,b))?
                }else if e["op"]=="artist.transfer"||e["op"]=="voice.envelope"{
                    let rate=self.eval(&e["rate"],scope,depth+1)?.as_u64().ok_or("E_TYPE: sample rate")?;
                    let rate=u32::try_from(rate)?;
                    self.budget.with_memory_cap(available,|b|crate::knowledge_audio::apply(tensor,&models,rate,e["op"]=="voice.envelope",b))?
                }else if e["op"]=="animation.transfer"{
                    self.budget.with_memory_cap(available,|b|crate::knowledge_media::animation(tensor,&models,b))?
                }else{self.budget.with_memory_cap(available,|b|crate::visual_transfer::apply(tensor,&models,b))?}
            }
            "image.rgba8"=>{
                // Materialize the owned decoder's *actual* signed NCHW image
                // as editable HWC octets. Share the conventional codec's
                // clamping and ties-to-even rule; never draw a substitute.
                let tensor=self.read_operand(&e["tensor"],scope,depth+1)?;
                let shape=list(&tensor["shape"])?;
                if shape.len()!=4||shape[0]!=1||shape[1]!=4{
                    return Err("E_TYPE: single signed NCHW RGBA image required".into());
                }
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: image conversion memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let converted=crate::owned_codec::pixels(&json!({"layout":"NCHW","sampleDomain":"signed-unit"}),
                    tensor.as_ref(),&mut numerical,self.budget.cancellation());
                let (mut frames,width,height)=self.finish_numerical(&numerical,converted)?;
                let raw=frames.pop().ok_or("E_TYPE: empty RGBA decoder output")?;
                self.memory.reserve(u64::try_from(raw.len())?.checked_mul(VALUE_BYTES+1)
                    .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: decoded RGBA octets")?)?;
                let mut values=Vec::new();values.try_reserve_exact(raw.len())?;
                for block in raw.chunks(65536){
                    self.budget.charge(u64::try_from(block.len())?,0)?;
                    values.extend(block.iter().copied().map(Value::from));
                }
                let mut out=json!({"shape":[height,width,4],"values":null});out["values"]=Value::Array(values);out
            }
            "image.tileSlice"=>{
                // Generic deterministic NCHW incidence projection; no model,
                // external authority, resampling, or implicit tensor reshape.
                // Evaluate the source tree only once rather than copying the
                // entire band for every destination scalar.
                let tensor=self.eval(&e["tensor"],scope,depth+1)?;
                let origin=self.eval(&e["origin"],scope,depth+1)?;
                let extent=self.eval(&e["extent"],scope,depth+1)?;
                let integer=|v:&Value|->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: image tile unsigned coordinate")?)?)};
                let shape=list(&tensor["shape"])?;
                let origin=list(&origin)?;let extent=list(&extent)?;
                if shape.len()!=4||shape[0]!=1||origin.len()!=2||extent.len()!=2{return Err("E_TYPE: actual NCHW image tile projection".into());}
                let channels=integer(&shape[1])?;let h=integer(&shape[2])?;let w=integer(&shape[3])?;
                let x=integer(&origin[0])?;let y=integer(&origin[1])?;let tw=integer(&extent[0])?;let th=integer(&extent[1])?;
                if !matches!(channels,3|4)||w==0||h==0||tw==0||th==0||x.checked_add(tw).is_none_or(|z|z>w)||y.checked_add(th).is_none_or(|z|z>h){
                    return Err("E_SCOPE: actual tile is outside bounded source band".into());
                }
                let plane=w.checked_mul(h).ok_or("E_LIMIT: source image plane")?;
                let count=plane.checked_mul(channels).ok_or("E_LIMIT: source image tensor")?;
                let values=list(&tensor["values"])?;if values.len()!=count{return Err("E_INTEGRITY: complete source image tensor".into());}
                let elements=tw.checked_mul(th).and_then(|n|n.checked_mul(channels)).ok_or("E_LIMIT: destination image tile")?;
                self.memory.reserve(u64::try_from(elements)?.checked_mul(VALUE_BYTES).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: tile projection memory")?)?;
                self.account_memory_work()?;self.budget.charge(u64::try_from(elements)?.checked_mul(4).ok_or("E_LIMIT: tile projection work")?,0)?;
                let mut out=Vec::new();out.try_reserve_exact(elements)?;
                for channel in 0..channels{for row in y..y+th{
                    self.budget.check()?;
                    let start=channel*plane+row*w+x;
                    for v in &values[start..start+tw]{
                        if !v.is_number(){return Err("E_TYPE: numeric native image sample".into());}
                        let value=numeric(v)?;
                        if tensor["sampleFormat"]=="uint16-expanded-rgba"{
                            if v.as_u64().is_none_or(|n|n>65535){return Err("E_TYPE: exact source code value".into());}
                        }else if !(-1. ..=1.).contains(&value){return Err("E_TYPE: native conditioned image sample".into());}
                        out.push(v.clone());
                    }
                }}
                let mut result=json!({"shape":[1,channels,th,tw],"values":out});
                if let Some(format)=tensor.get("sampleFormat"){result["sampleFormat"]=self.memory.copy(format)?;}
                result
            }
            "image.extentMask"=>{
                let view=self.eval(&e["viewExtent"],scope,depth+1)?;
                let valid=self.eval(&e["validExtent"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual Artwork validity memory")?;
                self.budget.with_memory_cap(available,|b|crate::native_artwork_texture::extent_mask(&view,&valid,b))?
            }
            "image.textureCondition"=>{
                let tensor=self.read_operand(&e["tensor"],scope,depth+1)?;
                let valid=self.eval(&e["validExtent"],scope,depth+1)?;
                let scale=self.eval(&e["scale"],scope,depth+1)?;
                let source=self.eval(&e["sourceSha256"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Artwork texture observation memory")?;
                self.budget.with_memory_cap(available,|b|crate::native_artwork_texture::condition(tensor.as_ref(),&valid,&scale,&source,b))?
            }
            "image.protectedMask"=>{
                let selection=self.eval(&e["selection"],scope,depth+1)?;
                let digest=self.eval(&e["sourceSha256"],scope,depth+1)?;
                let window=self.eval(&e["window"],scope,depth+1)?;
                if !selection.as_object().is_some_and(|fields|fields.len()==4)
                    ||selection["schema"]!="asterion.original-image-protection/1"
                    ||selection["sourceSha256"]!=digest||selection["window"]!=window
                    ||window.as_u64().is_none()
                    ||!digest.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()&&!c.is_ascii_uppercase())){
                    return Err("E_BINDING: image protection must bind its exact original digest and chosen source window".into());
                }
                let integer=|v:&Value|->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: oriented image protection coordinate")?)?)};
                let triple=|v:&Value|->Result<[usize;3]>{
                    let v=list(v)?;let [a,b,c]=v.as_slice() else{return Err("E_TYPE: exact oriented image window triple".into());};
                    Ok([integer(a)?,integer(b)?,integer(c)?])
                };
                let [first_channel,y,x]=triple(&self.eval(&e["start"],scope,depth+1)?)?;
                let [valid_channels,valid_h,valid_w]=triple(&self.eval(&e["validExtent"],scope,depth+1)?)?;
                let [channels,h,w]=triple(&self.eval(&e["viewExtent"],scope,depth+1)?)?;
                if first_channel!=0||!matches!(channels,3|4)||valid_channels!=channels||valid_h==0||valid_w==0||valid_h>h||valid_w>w{
                    return Err("E_SCOPE: protection can mark only actual unpadded source pixels".into());
                }
                let y_end=y.checked_add(valid_h).ok_or("E_LIMIT: oriented image protection y extent")?;
                let x_end=x.checked_add(valid_w).ok_or("E_LIMIT: oriented image protection x extent")?;
                let elements=h.checked_mul(w).ok_or("E_LIMIT: original image protection window")?;
                let runs=selection["runs"].as_array().filter(|runs|(1..=4096).contains(&runs.len()))
                    .ok_or("E_LIMIT: actual image protection requires one through 4096 original pixel runs")?;
                self.memory.reserve(u64::try_from(runs.len())?.checked_mul(2*std::mem::size_of::<usize>() as u64)
                    .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: oriented image protection runs")?)?;
                self.account_memory_work()?;self.budget.charge(u64::try_from(runs.len())?.checked_mul(24).ok_or("E_LIMIT: image protection run work")?,0)?;
                let mut intervals=Vec::new();intervals.try_reserve_exact(runs.len())?;
                let mut previous=None;
                for run in runs{
                    self.budget.check()?;
                    let [row,start,len]=triple(run)?;
                    let stop=start.checked_add(len).ok_or("E_LIMIT: original protected pixel run end")?;
                    if row<y||row>=y_end||start<x||stop>x_end||len==0||previous.is_some_and(|last|(row,start)<last){
                        return Err("E_SCOPE: protected runs must be disjoint, ordered and wholly in this original window".into());
                    }
                    previous=Some((row,stop));
                    let index=(row-y).checked_mul(w).and_then(|n|n.checked_add(start-x)).ok_or("E_LIMIT: protected pixel incidence")?;
                    intervals.push((index,index.checked_add(len).ok_or("E_LIMIT: protected pixel range")?));
                }
                self.memory.reserve(u64::try_from(elements)?.checked_mul(VALUE_BYTES)
                    .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: image protection tensor memory")?)?;
                self.account_memory_work()?;self.budget.charge(u64::try_from(elements)?.checked_mul(4).ok_or("E_LIMIT: image protection tensor work")?,0)?;
                let mut values=Vec::new();values.try_reserve_exact(elements)?;
                for start in (0..elements).step_by(16384){self.budget.check()?;values.resize(start.saturating_add(16384).min(elements),json!(0));}
                for (start,end) in intervals{for block in values[start..end].chunks_mut(16384){self.budget.check()?;block.fill(json!(1));}}
                let mut result=json!({"shape":[1,1,h,w],"dtype":"f32le"});
                result["values"]=Value::Array(values);result
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_image_analysis(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "image.latentTile"=>{
                // Globally indexed bilinear projection of an actual retained
                // overview latent. Source evaluated once; no copied full
                // latent tree per scalar and no independent local overview.
                let tensor=self.eval(&e["tensor"],scope,depth+1)?;
                let origin=self.eval(&e["origin"],scope,depth+1)?;
                let canvas=self.eval(&e["canvas"],scope,depth+1)?;
                let extent=self.eval(&e["extent"],scope,depth+1)?;
                let factor=self.eval(&e["factor"],scope,depth+1)?;
                let integer=|v:&Value|->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual unsigned latent geometry")?)?)};
                let pair=|v:&Value|->Result<[usize;2]>{let row=list(v)?;if row.len()!=2{return Err("E_TYPE: actual latent coordinate pair".into());}Ok([integer(&row[0])?,integer(&row[1])?])};
                let [x,y]=pair(&origin)?;let [cw,ch]=pair(&canvas)?;let [tw,th]=pair(&extent)?;let factor=integer(&factor)?;
                let shape=list(&tensor["shape"])?;
                if shape.len()!=4||shape[0]!=1||cw==0||ch==0||x>=cw||y>=ch||tw==0||th==0||factor==0{
                    return Err("E_TYPE: actual globally indexed overview tile geometry".into());
                }
                let channels=integer(&shape[1])?;let lh=integer(&shape[2])?;let lw=integer(&shape[3])?;
                if channels==0||lh==0||lw==0{return Err("E_TYPE: positive overview latent extent".into());}
                let plane=lh.checked_mul(lw).ok_or("E_LIMIT: overview plane")?;
                let count=plane.checked_mul(channels).ok_or("E_LIMIT: overview tensor")?;
                let values=list(&tensor["values"])?;if values.len()!=count{return Err("E_INTEGRITY: complete overview latent".into());}
                let n=tw.checked_mul(th).and_then(|v|v.checked_mul(channels)).ok_or("E_LIMIT: latent tile extent")?;
                let ex=tw.checked_mul(factor).and_then(|v|v.checked_add(x)).ok_or("E_LIMIT: latent tile horizontal coordinates")?;
                let ey=th.checked_mul(factor).and_then(|v|v.checked_add(y)).ok_or("E_LIMIT: latent tile vertical coordinates")?;
                if [ex,ey,cw,ch,lw,lh].iter().any(|v|(*v as u64)>9_007_199_254_740_991){return Err("E_NUMERIC: latent coordinate conversion".into());}
                self.memory.reserve(u64::try_from(n)?.checked_mul(VALUE_BYTES).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: latent tile result memory")?)?;
                self.account_memory_work()?;self.budget.charge(u64::try_from(n)?.checked_mul(48).ok_or("E_LIMIT: latent tile projection work")?,0)?;
                let project=|origin:usize,step:usize,canvas:usize,latent:usize|->(usize,usize,f64){
                    let pos=((origin as f64+factor as f64*(step as f64+0.5))/canvas as f64*latent as f64-0.5).clamp(0.,latent as f64-1.);
                    let low=libm::floor(pos) as usize;(low,(low+1).min(latent-1),pos-low as f64)
                };
                let mut out=Vec::new();out.try_reserve_exact(n)?;
                for c in 0..channels{for row in 0..th{
                    self.budget.check()?;
                    let (y0,y1,dy)=project(y,row,ch,lh);
                    for col in 0..tw{
                        let(x0,x1,dx)=project(x,col,cw,lw);
                        let sample=|xx:usize,yy:usize|numeric(&values[c*plane+yy*lw+xx]);
                        let result=(1.-dx)*(1.-dy)*sample(x0,y0)?+dx*(1.-dy)*sample(x1,y0)?
                            +(1.-dx)*dy*sample(x0,y1)?+dx*dy*sample(x1,y1)?;
                        out.push(finite(result)?);
                    }
                }}
                json!({"shape":[1,channels,th,tw],"values":out})
            }
            "image.recognition-relations"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                let base=recognition_relations::workspace(&request)?;
                let available=self.memory.limit.saturating_sub(self.memory.live);
                let extended=recognition_relations::workspace_extended(&request).ok().filter(|n|*n<=available);
                self.memory.reserve(extended.unwrap_or(base))?;
                self.account_memory_work()?;
                recognition_relations::observe(&request,self.budget,extended.is_some())?
            }
            "image.compositionSignature"=>{
                // Cheap bounded screening of actual decoded overview paint.
                // Coarse spatial luminance, edge energy and visible coverage
                // are measurements, not semantic or artistic acceptance.
                let tensor=self.eval(&e["tensor"],scope,depth+1)?;
                let shape=list(&tensor["shape"])?;
                let integer=|v:&Value|->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual overview dimensions")?)?)};
                if shape.len()!=4||shape[0]!=1{return Err("E_TYPE: actual NCHW overview".into());}
                let channels=integer(&shape[1])?;let h=integer(&shape[2])?;let w=integer(&shape[3])?;
                const SIDE:usize=8;
                if !matches!(channels,3|4)||w<SIDE||h<SIDE{return Err("E_TYPE: actual composition overview has at least eight pixels in each axis".into());}
                let plane=w.checked_mul(h).ok_or("E_LIMIT: overview composition plane")?;
                let count=plane.checked_mul(channels).ok_or("E_LIMIT: overview composition tensor")?;
                let values=list(&tensor["values"])?;if values.len()!=count{return Err("E_INTEGRITY: complete decoded composition paint".into());}
                self.memory.reserve((SIDE*SIDE*3) as u64*VALUE_BYTES+4096)?;
                self.account_memory_work()?;self.budget.charge(u64::try_from(plane)?.checked_mul(96).ok_or("E_LIMIT: overview composition work")?,0)?;
                let mut sums=[[0.;3];SIDE*SIDE];let mut mass=[0usize;SIDE*SIDE];
                let sample=|k:usize,i:usize|->Result<f64>{let v=numeric(&values[k*plane+i])?;
                    if !(-1.0..=1.0).contains(&v){return Err("E_RANGE: actual normalized decoded paint".into());}Ok((v+1.)*0.5)};
                let luminance=|i:usize|->Result<(f64,f64)>{
                    let alpha=if channels==4{sample(3,i)?}else{1.};
                    // White-neutral background for structural comparison;
                    // retain alpha separately so an empty canvas cannot hide.
                    let l=0.2126*sample(0,i)?+0.7152*sample(1,i)?+0.0722*sample(2,i)?;
                    Ok((l*alpha+(1.-alpha),alpha))
                };
                for y in 0..h{
                    self.budget.check()?;
                    for x in 0..w{
                        let p=y*w+x;let(l,a)=luminance(p)?;
                        let dx=if x+1<w{(luminance(p+1)?.0-l).abs()}else{0.};
                        let dy=if y+1<h{(luminance(p+w)?.0-l).abs()}else{0.};
                        let cell=(y*SIDE/h)*SIDE+x*SIDE/w;
                        sums[cell][0]+=l;sums[cell][1]+=(dx+dy)*0.5;sums[cell][2]+=a;mass[cell]+=1;
                    }
                }
                let mut global=0.;
                for i in 0..SIDE*SIDE{for k in 0..3{sums[i][k]/=mass[i] as f64;}global+=sums[i][0];}
                global/=(SIDE*SIDE)as f64;
                let mut signature=Vec::with_capacity(SIDE*SIDE*3);
                for i in 0..SIDE*SIDE{signature.push(finite(sums[i][0]-global)?);signature.push(finite(sums[i][1])?);signature.push(finite(sums[i][2])?);}
                json!({"schema":"asterion.composition-overview-signature/1","grid":[SIDE,SIDE],"values":signature,
                    "scope":"actual-decoded-native-overview-spatial-contrast-edge-coverage","independentArtisticAcceptance":"pending"})
            }
            "image.pairedStatistics"=>{
                // Registered repeated capture differences, not spatial texture
                // variance. Each exact original tensor is evaluated once.
                let left=self.eval(&e["left"],scope,depth+1)?;
                let right=self.eval(&e["right"],scope,depth+1)?;
                let mask=self.eval(&e["mask"],scope,depth+1)?;
                let encoding=self.eval(&e["encoding"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                let count=list(&mask)?.len();
                let channels=count.checked_mul(4).ok_or("E_LIMIT: repeated exact RGBA capture extent")?;
                let a=list(&left["values"])?;let b=list(&right["values"])?;
                if count==0||a.len()!=channels||b.len()!=channels||left["extent"]!=right["extent"]||left["metadata"]!=right["metadata"]{
                    return Err("E_TYPE: registered exact repeat captures and mask".into());
                }
                let low=numeric(&policy["clippedLow"])?;let high=numeric(&policy["clippedHigh"])?;
                let minimum=usize::try_from(policy["minimumValidPixels"].as_u64().ok_or("E_TYPE: minimum repeated samples")?)?;
                let transfer=encoding.as_str().ok_or("E_TYPE: repeat capture transfer")?;
                if !matches!(transfer,"linear"|"sRGB")||minimum==0||!(0.<=low&&low<high&&high<=1.){
                    return Err("E_TYPE: admitted repeated capture calibration policy".into());
                }
                self.account_memory_work()?;self.budget.charge(u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: paired statistics work")?,0)?;
                let mut sums=[0.;3];let mut variances=[0.;3];let mut n=[0usize;3];
                let code=|v:&Value|->Result<u64>{v.as_u64().filter(|v|*v<=65535).ok_or_else(||"E_TYPE: exact unsigned source code".into())};
                let linear=|x:f64|->f64{if transfer=="linear"{x}else if x<=0.04045{x/12.92}else{libm::pow((x+0.055)/1.055,2.4)}};
                for (i,selected) in list(&mask)?.iter().enumerate(){
                    if i%1024==0{self.budget.check()?;}
                    let selected=selected.as_bool().ok_or("E_TYPE: exact repeated capture Boolean mask")?;
                    let alpha_a=code(&a[3*count+i])?;let alpha_b=code(&b[3*count+i])?;
                    for c in 0..3{
                        let x=code(&a[c*count+i])? as f64/65535.;let y=code(&b[c*count+i])? as f64/65535.;
                        if selected&&alpha_a==65535&&alpha_b==65535&&x>low&&x<high&&y>low&&y<high{
                            let x=linear(x);let y=linear(y);let d=x-y;
                            sums[c]+=(x+y)*0.5;variances[c]+=d*d*0.5;n[c]+=1;
                        }
                    }
                }
                let mut rows=Vec::with_capacity(3);
                for c in 0..3{
                    if n[c]<minimum{return Err("E_SCOPE: insufficient unclipped opaque repeat measurements".into());}
                    rows.push(json!({"mean":finite(sums[c]/n[c] as f64)?,"variance":finite(variances[c]/n[c] as f64)?,"count":n[c]}));
                }
                Value::Array(rows)
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_linear(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "linear.solve"=>{
                let matrix=self.eval(&e["matrix"],scope,depth+1)?;let right=self.eval(&e["right"],scope,depth+1)?;
                let tolerance=match e.get("pivotTolerance"){None=>1e-12,Some(v) if v.is_number()=>numeric(v)?,Some(v)=>numeric(&self.eval(v,scope,depth+1)?)?};
                self.solve(&matrix,&right,tolerance)?
            }
            "linear.rowProjection"=>{
                let rows=self.eval(&e["rows"],scope,depth+1)?;let right=self.eval(&e["right"],scope,depth+1)?;
                let rank=numeric(&e["rankTolerance"])?;let residual=numeric(&e["residualTolerance"])?;
                let shape=affine_row_projection::scope(&rows,&right,rank,residual)?;
                let adaptive=match e.get("adaptiveSchur"){Some(value)=>boolean(value)?,None=>false};
                let (extra_memory,extra_work)=if adaptive{affine_row_projection::adaptive_workspace(&shape)?}else{(0,0)};
                let total_memory=shape.memory.checked_add(extra_memory).ok_or("E_LIMIT: projected affine guard memory")?;
                let total_work=shape.work.checked_add(extra_work).ok_or("E_LIMIT: projected affine guard work")?;
                if let Some(declaration)=e.get("weightMatrix"){
                    let weights=self.eval(declaration,scope,depth+1)?;
                    let (memory,work)=affine_row_projection::dense_workspace(&weights,&shape)?;
                    self.memory.reserve(total_memory.checked_add(memory).ok_or("E_LIMIT: joint rank and dense weight memory")?)?;
                    self.account_memory_work()?;
                    self.budget.charge(total_work.checked_add(work).ok_or("E_LIMIT: joint rank and dense weight work")?,0)?;
                    affine_row_projection::project_weighted_policy(&rows,&right,&weights,rank,residual,&shape,self.budget,adaptive)?
                }else{
                    self.memory.reserve(total_memory)?;self.account_memory_work()?;self.budget.charge(total_work,0)?;
                    affine_row_projection::project_policy(&rows,&right,rank,residual,&shape,self.budget,adaptive)?
                }
            }
            "linear.assign"=>{
                let costs=self.eval(&e["costs"],scope,depth+1)?;
                let requirements=assignment::requirements(&costs,self.budget)?;
                self.memory.reserve(requirements.memory)?;self.account_memory_work()?;self.budget.charge(requirements.work,0)?;
                let assignment=assignment::solve(&costs,&requirements,self.budget)?;
                self.memory.reserve((assignment.columns.len()as u64).checked_mul(VALUE_BYTES).and_then(|n|n.checked_add(3*MAP_BASE+10*MAP_ENTRY+2048)).ok_or("E_LIMIT: assignment output memory")?)?;
                json!({"columns":assignment.columns,"cost":assignment.cost,"lowerBound":assignment.lower,"upperBound":assignment.upper,
                    "exactCost":{"mantissaHex":assignment.mantissa,"binaryExponent":assignment.exponent},"tieOrder":"ascending columns with stable augmenting predecessors"})
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_surface_indices(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.same-planar-material"|"geometry.planar-ray-weights"=>{
                let point=self.eval(&e["point"],scope,depth+1)?;
                fn coord(value:&Value)->Result<[f64;2]>{
                    let row=list(value)?;
                    if row.len()!=2{return Err("E_TYPE: actual planar material coordinate".into());}
                    Ok([numeric(&row[0])?,numeric(&row[1])?])
                }
                fn chart(row:&Value)->Result<[[f64;2];3]>{
                    let tri=list(row)?;
                    if tri.len()!=3{return Err("E_TYPE: actual planar affine material chart".into());}
                    Ok([coord(&tri[0])?,coord(&tri[1])?,coord(&tri[2])?])
                }
                let point=coord(&point)?;
                if e["op"]=="geometry.planar-ray-weights"{
                    let points=self.eval(&e["points"],scope,depth+1)?;
                    let points=chart(&points)?;
                    self.account_memory_work()?;
                    let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact planar material chart scratch")?;
                    let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                    let weights=crate::native_geometry::planar_material_weights(point,points,&mut numerical,self.budget.cancellation());
                    json!(self.finish_numerical(&numerical,weights)?)
                }else{
                    let first=self.eval(&e["first"],scope,depth+1)?;
                    let second=self.eval(&e["second"],scope,depth+1)?;
                    let placed=[chart(&first["points"])?,chart(&second["points"])?];
                    let original=[chart(&first["original"])?,chart(&second["original"])?];
                    let flow=[coord(&first["flow"])?,coord(&second["flow"])?];
                    self.account_memory_work()?;
                    let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact planar material chart scratch")?;
                    let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                    let agreement=crate::native_geometry::planar_inverse_maps_agree(point,placed,original,flow,&mut numerical,self.budget.cancellation());
                    json!(self.finish_numerical(&numerical,agreement)?)
                }
            }
            "geometry.fit-affine"=>{
                let fit=self.eval(&e["fit"],scope,depth+1)?;
                let heldout=self.eval(&e["heldout"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: affine live memory")?;
                let remaining=self.budget.limits.work.saturating_sub(self.budget.work);
                let mut numerical=crate::owned_inference::Budget::new(available,remaining);
                let result=affine::fit(&fit,&heldout,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "independent.measure"=>{
                let spec=self.eval(&e["spec"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.memory.reserve(crate::native_independent_metrics::workspace(&spec)?)?;
                self.account_memory_work()?;
                crate::native_independent_metrics::measure(&spec,&request,self.budget)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_geometry_observation(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "semantic.reason"|"semantic.observe"|"semantic.compose"=>{
                let state=self.eval(&e["state"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: semantic closure working set")?;
                self.budget.with_memory_cap(available,|b|match e["op"].as_str(){
                    Some("semantic.reason")=>semantic_memory::reason(&state,&request,b),
                    Some("semantic.observe")=>semantic_memory::observe(&state,&request,b),
                    _=>semantic_memory::compose(&state,&request,b),
                })?
            }
            "geometry.fit-camera"|"geometry.estimate-camera"=>{
                let fit=self.eval(&e["fit"],scope,depth+1)?;
                let heldout=if e["op"]=="geometry.fit-camera"{Some(self.eval(&e["heldout"],scope,depth+1)?)}else{None};
                let model=self.eval(&e["model"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: camera fit live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let model=model.as_str().ok_or("E_TYPE: camera projection model")?;
                let result=match heldout.as_ref(){Some(heldout)=>camera_fit::fit(&fit,heldout,model,&policy,&mut numerical,self.budget.cancellation()),
                    None=>camera_fit::estimate(&fit,model,&policy,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "geometry.fit-surface"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let cameras=self.eval(&e["cameras"],scope,depth+1)?;
                let sources=self.eval(&e["sources"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: surface fit live memory")?;
                let remaining=self.budget.limits.work.saturating_sub(self.budget.work);
                let mut numerical=crate::owned_inference::Budget::new(available,remaining);
                let result=surface_fit::fit(&asset,&cameras,&sources,&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.projected-footprint"=>{
                let camera=self.eval(&e["camera"],scope,depth+1)?;
                let vertices=self.eval(&e["vertices"],scope,depth+1)?;
                let sign=numeric(&self.eval(&e["depthSign"],scope,depth+1)?)?;
                let near=numeric(&self.eval(&e["minimumDepth"],scope,depth+1)?)?;
                self.account_memory_work()?;
                self.memory.reserve(4096)?;
                projected_footprint::measure(&camera,&vertices,sign,near,self.budget)?
            }
            "geometry.depth-features"=>{
                let sources=self.eval(&e["sources"],scope,depth+1)?;let profile=self.eval(&e["profile"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual depth perception input memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::conditioning(&sources,&profile,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.reconstruct-solid"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let request=self.eval(&e["request"],scope,depth+1)?;
                let sources=self.eval(&e["sources"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: solid field live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::reconstruct(&asset,&request,&sources,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_geometry_construct(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.assemble-attached-material"=>{
                let scene=self.eval(&e["scene"],scope,depth+1)?;
                let geometry=self.eval(&e["geometry"],scope,depth+1)?;
                let rest=self.eval(&e["unboundRestGeometry"],scope,depth+1)?;
                let profiles=self.eval(&e["profiles"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual attached material source memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_mechanics::deformable_surface::assemble(&scene,&geometry,&rest,&profiles,&policy,
                    &mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.bind-render-trajectory"=>{
                let timeline=self.eval(&e["timeline"],scope,depth+1)?;
                let verified=self.eval(&e["verified"],scope,depth+1)?;
                let geometry=self.eval(&e["geometry"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact renderer trajectory binding live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_mechanics::pose_binding::verify_continuous_binding(&timeline,&verified,&geometry,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.scope-surface-edit"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: scoped surface edit live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_surface_edit::apply(&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.complete-character-surface"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Character patch completion live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_completion::complete(&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.assemble-depth-task"=>{
                let plan=self.eval(&e["plan"],scope,depth+1)?;
                let parts=self.eval(&e["pieces"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: recoverable measured scene closure")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::task::assemble(&plan,&parts,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.plan-depth-surface"=>{
                let sources=self.eval(&e["sources"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated scene planning")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::direct_plan::plan(&sources,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.observe-reopened-depth-color"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let decoded=self.eval(&e["decoded"],scope,depth+1)?;
                let witness=self.eval(&e["witness"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: scoped decoded optical replay")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::capture_color::verify_reopened_component(&asset,&decoded,&witness,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.recover-depth-color"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let report=self.eval(&e["reconstruction"],scope,depth+1)?;
                let sources=self.eval(&e["sources"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated depth and color recovery")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::capture_color::apply(&asset,&report,&sources,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.prepare-metered-clip-lighting"=>{
                let view=self.eval(&e["view"],scope,depth+1)?;
                let frame=self.eval(&e["frame"],scope,depth+1)?;
                let duration=self.eval(&e["duration"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: metered clip lighting workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::light_calibration::prepare(&view,&frame,&duration,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_optics(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.acquire-dielectric-slab"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated slab acquisition workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::dielectric_acquisition::acquire(&asset,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.acquire-participating-medium"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated participating medium acquisition workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::scattering_acquisition::acquire(&asset,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.acquire-ideal-mirror"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: measured native ideal mirror workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::measured_mirror::acquire(&asset,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.acquire-uv-conductor"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: UV conductor acquisition workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::anisotropic_acquisition::acquire(&asset,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.acquire-thin-sheet"=>{
                let native=self.eval(&e["asset"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: original sheet acquisition memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::thin_optical_acquisition::acquire(&native,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.acquire-volume-affine"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated spatial absorption workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::volume_acquisition::acquire_affine(&asset,&originals,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.acquire-volume-absorption"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let component=self.eval(&e["component"],scope,depth+1)?;
                let originals=self.eval(&e["sources"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: original absorbing shell acquisition memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::scene_asset::volume_acquisition::acquire(&asset,&component,&originals,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_character(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.infer-character-hull"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated character hull live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::carve(&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.measure-character-metric-appearance"|"geometry.bind-character-metric-rig"=>{
                let bind_rig=e["op"]=="geometry.bind-character-metric-rig";
                let candidate=self.eval(&e["candidate"],scope,depth+1)?;let request=self.eval(&e["request"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: retained metric Character appearance workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if bind_rig{crate::owned_character_hull::bind_metric_rig(&candidate,&request,&policy,&mut numerical,self.budget.cancellation())}
                    else{crate::owned_character_hull::observe_metric_appearance(&candidate,&request,&policy,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "geometry.bind-character-element-rig"=>{
                let element=self.eval(&e["element"],scope,depth+1)?;let body=self.eval(&e["body"],scope,depth+1)?;
                let records=self.eval(&e["records"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact measured Character clothing skin workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::acquire_element_skin(&element,&body,&records,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.extract-character-metric-equipment"=>{
                let bare=self.eval(&e["bare"],scope,depth+1)?;let equipped=self.eval(&e["equipped"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact measured Character equipment workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::extract_creator_equipment(&bare,&equipped,&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.combine-character-metric-body"=>{
                let rig=self.eval(&e["rig"],scope,depth+1)?;let field=self.eval(&e["appearance"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: matched metric Character scene workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::combine_metric_body(&rig,&field,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.verify-character-metric-preview"=>{
                let preview=self.eval(&e["preview"],scope,depth+1)?;let decoded=self.eval(&e["decoded"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: reopened metric preview workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::verify_metric_preview(&preview,&decoded,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.evaluate-character-reflectance"=>{
                let candidate=self.eval(&e["candidate"],scope,depth+1)?;let request=self.eval(&e["request"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated Character material view live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::evaluate_retained_reflectance(&candidate,&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.compare-character-hulls"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated character component hull live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::compare_components(&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.triangulate-character-landmarks"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated character landmark live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_character_hull::triangulate(&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.observe-stereo-motion-hinge"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: calibrated stereo Motion live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_codec::observe_stereo_hinge(&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_geometry_edit(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.verify-spatial-edit"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact spatial edit observation live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_spatial_edit::verify(&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "media.verify-plate-coverage"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: registered plate pigment coverage live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_plate_observation::verify_coverage(&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "media.observe-plate-contours"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: registered plate observation live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_plate_observation::acquire(&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "media.splice-animation"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: animation correction live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_codec::splice_animation(&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.observe-independent-element-links"=>{
                let mesh=self.eval(&e["mesh"],scope,depth+1)?;let plate=self.eval(&e["plate"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact element links live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_element::observe_plate_links(&mesh,&plate,&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "media.verify-independent-element-plate"=>{
                let native=self.eval(&e["native"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: independent element illustration live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_element::verify_plate(&native,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.isolate-element"=>{
                let native=self.eval(&e["native"],scope,depth+1)?;let owner=self.eval(&e["owner"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual independent element live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_element::isolate(&native,&owner,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_rig(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.fit-skin"|"geometry.verify-skin"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let requirements=self.eval(&e["requirements"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual rig live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_skin::execute(&asset,&requirements,&policy,e["op"]=="geometry.fit-skin",&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.prepare-acquisition-patch"|"geometry.prepare-acquisition-events"|"geometry.prepare-acquisition-views"|"geometry.prepare-acquisition-surface"|"geometry.prepare-acquisition-texture"|"geometry.prepare-acquisition-motion"=>{
                let decoded=self.eval(&e["decoded"],scope,depth+1)?;
                let selection=self.eval(&e["selection"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let memory=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual original spatial patch workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(memory,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if e["op"]=="geometry.prepare-acquisition-motion"{
                    crate::owned_spatial_corpus_patch::original_animation(&decoded,&selection,&policy,&mut numerical,self.budget.cancellation())
                }else if e["op"]=="geometry.prepare-acquisition-events"{
                    crate::owned_spatial_corpus_events::prepare(&decoded,&selection,&policy,&mut numerical,self.budget.cancellation())
                }else if e["op"]=="geometry.prepare-acquisition-views"{
                    crate::scene_asset::geometry_corpus_views(&decoded,&selection,&policy,&mut numerical,self.budget.cancellation())
                }else if e["op"]=="geometry.prepare-acquisition-surface"{
                    crate::owned_spatial_corpus_surface::prepare(&decoded,&selection,&policy,&mut numerical,self.budget.cancellation())
                }else if e["op"]=="geometry.prepare-acquisition-texture"{
                    crate::owned_spatial_corpus_texture::prepare(&decoded,&selection,&policy,&mut numerical,self.budget.cancellation())
                }else{crate::owned_spatial_corpus_patch::extract(&decoded,&selection,&policy,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "geometry.recover-depth-bearing"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let requirements=self.eval(&e["surfaceRequirements"],scope,depth+1)?;
                let rest=self.eval(&e["rest"],scope,depth+1)?;let moved=self.eval(&e["moved"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;let depth_policy=self.eval(&e["depthPolicy"],scope,depth+1)?;
                let surface_policy=self.eval(&e["surfacePolicy"],scope,depth+1)?;let rig_policy=self.eval(&e["rigPolicy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual original depth bearing workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_poisson::bearing::recover(&asset,&requirements,&rest,&moved,&request,&depth_policy,
                    &surface_policy,&rig_policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.bind-radial-hinges"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let rig=self.eval(&e["rigRequirements"],scope,depth+1)?;
                let surface=self.eval(&e["surfaceRequirements"],scope,depth+1)?;
                let surface_policy=self.eval(&e["surfacePolicy"],scope,depth+1)?;
                let rig_policy=self.eval(&e["rigPolicy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: measured hinge live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_skin::bind_radial_hinges(&asset,&rig,&surface,&surface_policy,&rig_policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.construct-axis-assembly"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact editable assembly memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=axis_assembly::construct(&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.edit-original-glb"=>{
                let raw=self.eval(&e["bytes"],scope,depth+1)?;let digest=self.eval(&e["sourceSha256"],scope,depth+1)?;
                let request=self.eval(&e["request"],scope,depth+1)?;let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact original GLB editable graph")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let revised=crate::owned_codec::edit_original_glb(&raw,&digest,&request,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,revised)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_verify_geometry(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "geometry.reference-correspondence-schema"|"geometry.refine-reference-correspondence"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let references=self.eval(&e["references"],scope,depth+1)?;
                let decoded=if op=="geometry.refine-reference-correspondence"{Some(self.eval(&e["decoded"],scope,depth+1)?)}else{None};
                self.account_memory_work()?;let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual correspondence geometry workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let cancel=self.budget.cancellation();let result=if let Some(decoded)=decoded{
                    geometry_reference_fit::refine(&asset,&references,&decoded,&mut numerical,cancel)
                }else{let refs=list(&references)?;
                    if refs.len()<(if e["page"]==true{1}else{3})||!geometry_reference_fit::same_reference_group(refs){Ok(Value::Null)}
                    else{geometry_reference_fit::schema(&asset,refs.len(),&mut numerical,cancel)}
                };self.finish_numerical(&numerical,result)?
            }
            "geometry.refine-reference-texture"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let references=self.eval(&e["references"],scope,depth+1)?;
                let proof=self.eval(&e["sources"],scope,depth+1)?;
                self.account_memory_work()?;let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual reference UV texture workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=geometry_reference_fit::reference_texture::refine(asset,&references,&proof,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.refine-generated-skin"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual generated skin refinement workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=geometry_skin_refinement::refine(asset,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.assemble-learned-pages"=>{
                let layout=self.eval(&e["layout"],scope,depth+1)?;let pages=self.eval(&e["pages"],scope,depth+1)?;
                let frontier=if let Some(row)=e.get("frontier"){Some(self.eval(row,scope,depth+1)?)}else{None};
                let policy=if frontier.is_some(){Some(self.eval(&e["surfacePolicy"],scope,depth+1)?)}else{None};
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: actual learned page assembly memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                if let (Some(frontier),Some(policy))=(frontier,policy){
                    let selected=geometry_hierarchy_frontier::select(&layout,&frontier,&pages,&policy,&mut numerical,self.budget.cancellation());
                    return self.finish_numerical(&numerical,selected);
                }
                let assembly=if layout["joints"].is_array(){crate::owned_geometry_articulated_hierarchy::assemble(&layout,&pages,&mut numerical,self.budget.cancellation())}
                    else{crate::owned_geometry_hierarchy::assemble(&layout,&pages,&mut numerical,self.budget.cancellation())};
                let result=match assembly{
                    Err(e)if ["E_SHAPE","E_TYPE","E_EVIDENCE","E_NUMERIC"].iter().any(|code|e.to_string().starts_with(code))=>Ok(Value::Null),
                    Ok(candidate)=>{
                        let result=geometry_proposal::diagnose(&candidate["value"],false,&mut numerical,self.budget.cancellation())?;
                        if result["hardDefects"]==0{Ok(candidate)}else{Ok(Value::Null)}
                    },
                    other=>other,
                };
                self.finish_numerical(&numerical,result)?
            }
            "geometry.diagnose-proposal"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let repair=if let Some(value)=e.get("repair"){
                    boolean(&self.eval(value,scope,depth+1)?)?
                }else{false};
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: geometry proposal memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=geometry_proposal::diagnose(&asset,repair,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.prepare-retained-surface"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: exact retained editable surface memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_surface::prepare_retained(&asset,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "geometry.prepare-style-cage"|"geometry.apply-style-cage"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;
                let native=self.eval(&e["native"],scope,depth+1)?;
                let argument=self.eval(&e["argument"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: native style mesh workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let cancel=self.budget.cancellation();
                let result=if e["op"]=="geometry.prepare-style-cage"{style_mesh_cage::prepare(&asset,&native,&argument,&mut numerical,cancel)}
                    else{style_mesh_cage::apply(&asset,&native,&argument,&mut numerical,cancel)};
                self.finish_numerical(&numerical,result)?
            }
            "geometry.prepare-surface"|"geometry.verify-export"|"geometry.verify-radial-interfaces"=>{
                let asset=self.eval(&e["asset"],scope,depth+1)?;let requirements=self.eval(&e["requirements"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                let decoded=if e["op"]=="geometry.verify-export"{self.eval(&e["decoded"],scope,depth+1)?}else{Value::Null};
                let open_depth=if let Some(witness)=e.get("openDepthEvidence"){self.eval(witness,scope,depth+1)?}else{Value::Null};
                let closed_depth=if let Some(witness)=e.get("closedDepthEvidence"){self.eval(witness,scope,depth+1)?}else{Value::Null};
                let trim=if let Some(cut)=e.get("trimPlane"){self.eval(cut,scope,depth+1)?}else{Value::Null};
                let decoded_cap=if let Some(scope_value)=e.get("decodedCapPoseScope"){self.eval(scope_value,scope,depth+1)?}else{Value::Null};
                let rendered=if e["op"]=="geometry.verify-export"{
                    if let Some(request)=e.get("renderedRefinement"){self.eval(request,scope,depth+1)?}else{Value::Null}
                }else{Value::Null};
                let directional_appearance=if e["op"]=="geometry.verify-export"{
                    if let Some(request)=e.get("directionalAppearanceWitness"){self.eval(request,scope,depth+1)?}else{Value::Null}
                }else{Value::Null};
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: editable surface live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if e["op"]=="geometry.prepare-surface"{crate::owned_surface::prepare(&asset,&requirements,&policy,&mut numerical,self.budget.cancellation())}
                    else if e["op"]=="geometry.verify-radial-interfaces"{crate::owned_surface::verify_radial_interfaces(&asset,&requirements,&policy,&mut numerical,self.budget.cancellation())}
                    else{
                        let cancel=self.budget.cancellation();
                        crate::owned_surface::verify_export_with_evidence(&asset,&decoded,&requirements,&policy,&open_depth,&closed_depth,&trim,&decoded_cap,&mut numerical,cancel)
                            .and_then(|mut evidence|{
                                if let Some(appearance)=crate::owned_poisson::capture_color::verify_reopened(&asset,&decoded,&mut numerical,cancel)?{
                                    evidence["sampledCapturedAppearance"]=appearance;
                                }
                                if let Some(appearance)=crate::owned_poisson::capture_color::verify_reopened_directional(&asset,&decoded,
                                    &directional_appearance,&mut numerical,cancel)?{
                                    evidence["sampledReopenedDirectionalAppearance"]=appearance;
                                }
                                if !rendered.is_null(){
                                    let observation=crate::owned_codec::observe_protected_surface_raster(
                                        &rendered["original"],&asset,&decoded,&evidence,&rendered["request"],&rendered["archive"],
                                        &mut numerical,cancel)?;
                                    evidence["sampledProtectedLitRaster"]=observation;
                                }
                                Ok(evidence)
                            })
                    };
                self.finish_numerical(&numerical,result)?
            }
            "geometry.ray-query"=>{
                let triangles=self.eval(&e["triangles"],scope,depth+1)?;let rays=self.eval(&e["rays"],scope,depth+1)?;
                let leaf=match e.get("leafTriangles"){None=>8,Some(value)=>usize::try_from(value.as_u64().ok_or("E_TYPE: geometry leaf extent")?)?};
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: geometry live memory")?;
                let remaining=self.budget.limits.work.saturating_sub(self.budget.work);
                let mut numerical=crate::owned_inference::Budget::new(available,remaining);
                let result=crate::native_geometry::query(&triangles,&rays,leaf,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_research(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "research.reason"=>{
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                let input=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: research shared live memory")?;
                let result=self.budget.with_memory_cap(available,|b|research_reasoning::reason(&policy,&input,b))?;
                self.memory.reserve(value_bytes(&result,available,0)?)?;result
            }
            "intervention.learn"=>{
                let evidence=self.eval(&e["evidence"],scope,depth+1)?;
                let parameters=self.eval(&e["parameters"],scope,depth+1)?;
                let owner=self.eval(&e["owner"],scope,depth+1)?;
                let previous=self.eval(&e["previous"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: intervention learning shared live memory")?;
                let result=self.budget.with_memory_cap(available,|b|
                    intervention_learning::learn(&evidence,&parameters,owner.as_str().ok_or("E_TYPE: actual learning owner")?,&previous,b))?;
                self.memory.reserve(value_bytes(&result,available,0)?)?;result
            }
            "intervention.eligible"=>{
                let native=self.eval(&e["native"],scope,depth+1)?;
                let parameters=self.eval(&e["parameters"],scope,depth+1)?;
                let learned=self.eval(&e["learned"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: learned search shared live memory")?;
                let result=self.budget.with_memory_cap(available,|b|intervention_learning::eligible(&native,&parameters,&learned,b))?;
                self.memory.reserve(value_bytes(&result,available,0)?)?;result
            }
            "intervention.focused"|"intervention.mutate-aligned"=>{
                let native=self.eval(&e["native"],scope,depth+1)?;
                let parameter=self.eval(&e["parameters"],scope,depth+1)?;
                let input=self.eval(&e["input"],scope,depth+1)?;
                let learned=if e["op"]=="intervention.mutate-aligned"&&e.get("learned").is_some(){Some(self.eval(&e["learned"],scope,depth+1)?)}else{None};
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: semantic alignment shared live memory")?;
                let result=self.budget.with_memory_cap(available,|b|if e["op"]=="intervention.focused"{
                    intervention_learning::focused(&native,&parameter,&input,b)
                }else if let Some(policy)=learned.as_ref(){
                    intervention_learning::mutate_with_learning(&native,&parameter,&input,policy,b)
                }else{intervention_learning::mutate_aligned(&native,&parameter,&input,b)})?;
                self.memory.reserve(value_bytes(&result,available,0)?)?;result
            }
            "intervention.discover"=>{
                let rows=self.eval(&e["rows"],scope,depth+1)?;
                let concepts=self.eval(&e["concepts"],scope,depth+1)?;
                let declared=self.eval(&e["declared"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: intervention discovery shared live memory")?;
                let result=self.budget.with_memory_cap(available,|budget|
                    intervention_discovery::discover(&rows,&concepts,&declared,&policy,budget))?;
                self.memory.reserve(value_bytes(&result,available,0)?)?;result
            }
            "mechanism.induce"=>{
                let evidence=self.eval(&e["evidence"],scope,depth+1)?;
                let id=self.eval(&e["mechanism"],scope,depth+1)?;
                let derivative=self.eval(&e["derivative"],scope,depth+1)?;
                let contract=self.eval(&e["contract"],scope,depth+1)?;
                let search=if let Some(search)=e.get("search"){self.eval(search,scope,depth+1)?}else{Value::Null};
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: induction shared live memory")?;
                let id=id.as_str().ok_or("E_TYPE: mechanism discovery identity")?;
                let derivative=derivative.as_str().ok_or("E_TYPE: discovery derivative")?;
                let result=self.budget.with_memory_cap(available,|budget|if search.is_null(){
                    mechanism_induction::induce(&evidence,id,derivative,&contract,budget)
                }else{mechanism_induction::induce_search(&evidence,id,derivative,&contract,&search,budget)})?;
                self.memory.reserve(value_bytes(&result,available,0)?)?;result
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_numeric(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "numeric.sum"=>{
                let values=self.eval(&e["values"],scope,depth+1)?;
                let requirements=assignment::sum_requirements(&values,None,self.budget)?;
                self.memory.reserve(requirements.memory)?;self.account_memory_work()?;self.budget.charge(requirements.work,0)?;
                let sum=assignment::sum_display(&values,&requirements,self.budget)?;
                self.memory.reserve(2*MAP_BASE+8*MAP_ENTRY+2048)?;
                json!({"value":sum.value,"lowerBound":sum.lower,"upperBound":sum.upper,
                    "exactCost":{"negative":sum.negative,"mantissaHex":sum.mantissa,"binaryExponent":sum.exponent}})
            }
            "numeric.bound-motion-curve"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: directed Motion curve memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=crate::owned_mechanics::interval::bound_motion_curve(&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "numeric.compare-sums"=>{
                let left=self.eval(&e["left"],scope,depth+1)?;let right=self.eval(&e["right"],scope,depth+1)?;
                let requirements=assignment::sum_requirements(&left,Some(&right),self.budget)?;
                self.memory.reserve(requirements.memory)?;self.account_memory_work()?;self.budget.charge(requirements.work,0)?;
                json!(assignment::compare_sums(&left,&right,&requirements,self.budget)?)
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_voice(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "voice.realize-learned-pitch"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Voice pitch realization memory")?;
                let (workspace,estimate)=voice_pitch_realization::requirements(&request)?;
                let allowance=self.budget.limits.work.saturating_sub(self.budget.work)/2;
                if workspace>available||estimate>allowance{
                    voice_pitch_realization::fallback(&request,"insufficient-actual-correction-resources")
                }else{
                    self.memory.reserve(workspace)?;self.account_memory_work()?;
                    let allowance=allowance.min(self.budget.limits.work.saturating_sub(self.budget.work)/2);
                    let used=std::cell::Cell::new(0u64);
                    let correction=voice_pitch_realization::realize(&request,workspace,&|n|{
                        self.budget.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: Voice pitch realization work")?;
                        if next>allowance{return Err("E_RESOURCE_EXHAUSTED: optional Voice pitch realization".into())}
                        used.set(next);Ok(())
                    });self.budget.charge(used.get(),0)?;
                    match correction{
                        Ok(value)=>value,
                        Err(error) if error.to_string().contains("E_RESOURCE_EXHAUSTED")=>voice_pitch_realization::fallback(&request,"insufficient-actual-correction-resources"),
                        Err(error)=>return Err(error)
                    }
                }
            }
            "voice.realize-learned-spectrum"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Voice spectral realization memory")?;
                let (workspace,estimate)=voice_spectral_realization::requirements(&request)?;
                let allowance=self.budget.limits.work.saturating_sub(self.budget.work)/2;
                if workspace>available||estimate>allowance{
                    voice_spectral_realization::fallback(&request,"insufficient-actual-correction-resources")
                }else{
                    let extra=if request["residualPolicy"]==voice_spectral_realization::RESIDUAL_POLICY{voice_spectral_realization::residual_memory(&request)?}else{0};
                    let refine=extra>0&&workspace.checked_add(extra).is_some_and(|n|n<=available)&&estimate.saturating_mul(3)<=allowance;
                    let admitted=if refine{workspace.checked_add(extra).ok_or("E_LIMIT: residual spectral workspace")?}else{workspace};
                    self.memory.reserve(admitted)?;self.account_memory_work()?;
                    let allowance=allowance.min(self.budget.limits.work.saturating_sub(self.budget.work)/2);
                    let used=std::cell::Cell::new(0u64);
                    let correction=voice_spectral_realization::realize_with_residual(&request,admitted,refine,&|n|{
                        self.budget.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: Voice spectral realization work")?;
                        if next>allowance{return Err("E_RESOURCE_EXHAUSTED: optional Voice spectral realization".into())}
                        used.set(next);Ok(())
                    });self.budget.charge(used.get(),0)?;
                    match correction{
                        Ok(value)=>value,
                        Err(error) if error.to_string().contains("E_RESOURCE_EXHAUSTED")=>voice_spectral_realization::fallback(&request,"insufficient-actual-correction-resources"),
                        Err(error)=>return Err(error)
                    }
                }
            }
            "voice.select-acquired-pronunciation"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                let rows=list(&request["decoded"]["values"])?.len() as u64;
                let text=request["transcript"].as_str().ok_or("E_TYPE: literal Voice text")?.len() as u64;
                let inventory=list(&request["inventory"])?.len() as u64;
                let capacity=request["capacity"].as_u64().ok_or("E_MODEL: actual Voice pronunciation capacity")?;
                let workspace=text.checked_mul(32).and_then(|n|n.checked_add(inventory.saturating_mul(128))).and_then(|n|n.checked_add(rows.saturating_mul(64)))
                    .and_then(|n|n.checked_add(capacity.checked_mul(512)?))
                    .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: acquired pronunciation workspace")?;
                self.memory.reserve(workspace)?;self.account_memory_work()?;
                let used=std::cell::Cell::new(0u64);let remaining=self.budget.limits.work.saturating_sub(self.budget.work);
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: observed pronunciation memory")?;
                let resources=voice_pronunciation_choice::CompositionResources{memory:available,work:remaining,
                    cancel:self.budget.cancellation(),peak:std::cell::Cell::new(0)};
                let chosen=voice_pronunciation_choice::choose_with_resources(&request,Some(&resources),&|n|{
                    self.budget.check()?;let next=used.get().checked_add(n).ok_or("E_LIMIT: acquired pronunciation work")?;
                    if next>remaining{return Err("E_RESOURCE_EXHAUSTED: acquired pronunciation selection".into())}used.set(next);Ok(())
                });
                let peak=resources.peak.get();self.budget.charge(used.get(),0)?;
                if peak>0{self.memory.reserve(peak)?;self.account_memory_work()?;}
                chosen?
            }
            "voice.balance-delivery-clock"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                let rows=list(&request["durations"])?.len() as u64;
                self.memory.reserve(rows.checked_mul(VALUE_BYTES+32).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: Voice clock workspace")?)?;
                self.account_memory_work()?;
                self.budget.charge(rows.checked_mul(96).ok_or("E_LIMIT: Voice clock work")?,0)?;
                voice_delivery_clock::balance(&request,&||self.budget.check())?
            }
            "text.resolve-pronunciation"|"text.acquire-pronunciation"=>{
                let model=self.eval(&e["model"],scope,depth+1)?;
                let acquire=e["op"]=="text.acquire-pronunciation";
                let request=self.eval(if acquire{&e["observations"]}else{&e["request"]},scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: pronunciation live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if acquire{phonology::acquire(&model,&request,&policy,&mut numerical,self.budget.cancellation())}
                    else{phonology::resolve(&model,&request,&policy,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "signal.align-vocal-phones"|"signal.observe-vocal-phones"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: vocal alignment live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if e["op"]=="signal.observe-vocal-phones"{vocal_alignment::observe(&request,&mut numerical,self.budget.cancellation())}
                    else{vocal_alignment::align(&request,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "text.scan-artist-lyrics"|"signal.observe-vocal-envelope"|"signal.compare-vocal-evidence"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: vocal evidence or lyric scansion live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=match e["op"].as_str(){
                    Some("signal.observe-vocal-envelope")=>vocal_identity_evidence::observe(&request,&mut numerical,self.budget.cancellation()),
                    Some("signal.compare-vocal-evidence")=>vocal_identity_evidence::compare(&request,&mut numerical,self.budget.cancellation()),
                    _=>lyric_scansion::fit(&request,&mut numerical,self.budget.cancellation())
                };
                self.finish_numerical(&numerical,result)?
            }
            "text.align-singing"=>{
                let request=self.eval(&e["request"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: sung alignment live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=singing::align(&policy,&request,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "signal.fit-nasal-branch"=>{
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                let data=self.eval(&e["observations"],scope,depth+1)?;
                let identity=self.eval(&e["canonicalIdentity"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: nasal inverse live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=nasal_fit::fit(&identity,&policy,&data,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "signal.gesture-trajectory"|"signal.fit-gesture-targets"=>{
                let model=self.eval(&e["model"],scope,depth+1)?;
                let acquisition=e["op"]=="signal.fit-gesture-targets";
                let data=self.eval(if acquisition{&e["observations"]}else{&e["performance"]},scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: gesture live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if acquisition{gesture::fit_targets(&model,&data,&policy,&mut numerical,self.budget.cancellation())}
                    else{gesture::trajectory(&model,&data,&policy,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "signal.fit-acoustics"|"signal.fit-room-decay"=>{
                let model=self.eval(&e["model"],scope,depth+1)?;
                let observations=self.eval(&e["observations"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: acoustic fit live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if e["op"]=="signal.fit-room-decay"{room_decay_fit::fit(&model,&observations,&policy,&mut numerical,self.budget.cancellation())}
                    else{acoustic_fit::fit(&model,&observations,&policy,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_statistics(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "statistics.row-path"=>{
                row_path::check(e)?;
                self.memory.reserve(4096)?;
                let rows=self.read_operand(&e["value"],scope,depth+1)?;
                let value=row_path::measure(e,list(&rows)?,self.budget)?
                    .ok_or("E_RANGE: undefined ordered path measurement")?;
                finite(value)?
            }
            "statistics.row-correlation"=>{
                row_correlation::check(e)?;
                self.memory.reserve(4096)?;
                let rows=self.read_operand(&e["value"],scope,depth+1)?;
                let value=row_correlation::measure(e,list(&rows)?,self.budget)?
                    .ok_or("E_RANGE: undefined same-row correlation")?;
                finite(value)?
            }
            "statistics.reviewed-concept-proposals"=>{
                let input=self.eval(&e["value"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: reviewed concept feature workspace")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let scope=&input["producer"];
                let model=&input["model"];
                let result=(||->Result<Value>{
                    if model["producerNamespace"]!=scope["namespace"]||model["producerRevision"]!=scope["revision"]||
                        model["calibrated"]!=false||model["canonicalWrite"]!=false{return Err("E_STALE: reviewed concepts belong to another E08 feature producer".into());}
                    if input.get("regionGroups").is_some(){
                        return crate::native_session::recognition_concepts::predict_projected_regions(&input,&mut numerical,self.budget.cancellation());
                    }
                    let Some(features)=crate::native_session::recognition_concepts::project_measured(&input["features"],
                        &input["regions"],&input["measurements"],&mut numerical,self.budget.cancellation())? else{return Ok(json!([]));};
                    crate::native_session::recognition_concepts::predict(&json!({"edition":model["edition"],"scope":"subject",
                        "source":input["source"],"embedding":features,"model":model}),&mut numerical,self.budget.cancellation())
                })();
                self.finish_numerical(&numerical,result)?
            }
            "statistics.fit-recognition-calibration"=>{
                let observations=self.eval(&e["observations"],scope,depth+1)?;
                let policy=self.eval(&e["policy"],scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: recognition calibration live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=recognition_calibration::fit(&observations,&policy,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "statistics.fit-pregraph-group-likelihood"|"statistics.apply-pregraph-group-likelihood"|"statistics.apply-pregraph-group-page"=>{
                let fitting=e["op"]=="statistics.fit-pregraph-group-likelihood";
                let primary=self.eval(if fitting{&e["observations"]}else{&e["observation"]},scope,depth+1)?;
                let configuration=self.eval(if fitting{&e["policy"]}else{&e["calibration"]},scope,depth+1)?;self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: grouped pregraph identity calibration live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if fitting{pregraph_identity_likelihood::fit(&primary,&configuration,&mut numerical,self.budget.cancellation())}
                    else if e["op"]=="statistics.apply-pregraph-group-page"{pregraph_identity_likelihood::predict_page(&primary,&configuration,&mut numerical,self.budget.cancellation())}
                    else{pregraph_identity_likelihood::predict(&primary,&configuration,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "statistics.fit-joint-identity-calibration"|"statistics.apply-joint-identity-calibration"=>{
                let fitting=e["op"]=="statistics.fit-joint-identity-calibration";
                let primary=self.eval(if fitting{&e["observations"]}else{&e["slate"]},scope,depth+1)?;
                let configuration=self.eval(if fitting{&e["policy"]}else{&e["calibration"]},scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: joint identity calibration live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=if fitting{joint_identity_calibration::fit(&primary,&configuration,&mut numerical,self.budget.cancellation())}
                    else{joint_identity_calibration::predict(&primary,&configuration,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_creator_semantics(&mut self,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        let context=self.eval(&e["context"],scope,depth+1)?;
        let analogy=e["op"]=="creator.structure-analogical-evidence-v1";
        let acoustic=e["op"]=="creator.structure-acoustic-relations-v1";
        let (tokenizer,trained)=if analogy||acoustic{
            (self.eval(&e["tokenizer"],scope,depth+1)?,
                usize::try_from(self.eval(&e["trainedContextSlots"],scope,depth+1)?.as_u64().filter(|v|*v>0)
                    .ok_or("E_TYPE: actual Creator relation context slots")?)?)
        }else{(Value::Null,0)};
        self.account_memory_work()?;
        let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Creator semantic context live memory")?;
        let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
        let result=if acoustic{creator_semantics::structure_acoustic_relations(context,&tokenizer,trained,&mut numerical,self.budget.cancellation())}
        else if analogy{creator_semantics::structure_analogical(context,&tokenizer,trained,&mut numerical,self.budget.cancellation())}
        else if e["op"]=="creator.structure-evidence-v21"{creator_semantics::structure_theme_elaboration(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v20"{creator_semantics::structure_method_transfer(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v19"{creator_semantics::structure_method_bound(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v18"{creator_semantics::structure_style_regional(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v17"{creator_semantics::structure_style_directional(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v16"{creator_semantics::structure_artist_descriptions(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v15"{creator_semantics::structure_character_region_sets(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v14"{creator_semantics::structure_style_disjoint(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v13"{creator_semantics::structure_motion_phase(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v12"{creator_semantics::structure_character_regions(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v11"{creator_semantics::structure_artist_dynamics(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v10"{creator_semantics::structure_method_branch(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v9"{creator_semantics::structure_method_source(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v8"{creator_semantics::structure_motion(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v7"{creator_semantics::structure_style(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v6"{creator_semantics::structure_artist(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v5"{creator_semantics::structure_character(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v4"{creator_semantics::structure_physical(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v3"{creator_semantics::structure_multimodal(context,&mut numerical,self.budget.cancellation())}else if e["op"]=="creator.structure-evidence-v2"{creator_semantics::structure_cross_original(context,&mut numerical,self.budget.cancellation())}else{creator_semantics::structure(context,&mut numerical,self.budget.cancellation())};
        self.finish_numerical(&numerical,result)
    }
    #[inline(never)]
    fn eval_creator_iterative_repair(&mut self,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        if self.pure_depth>0{return Err("E_EFFECT: actual Creator decoder cannot run inside pure attempt".into())}
        let elaboration=e["op"]=="creator.repair-source-iteratively-v4";
        let transfer=elaboration||e["op"]=="creator.repair-source-iteratively-v3";
        let operational=transfer||e["op"]=="creator.repair-source-iteratively-v2";
        let mut current=self.eval(&e["original"],scope,depth+1)?;
        let context=self.eval(&e["context"],scope,depth+1)?;
        let tokenizer=self.eval(&e["tokenizer"],scope,depth+1)?;
        let trained=usize::try_from(self.eval(&e["trainedContextSlots"],scope,depth+1)?.as_u64().ok_or("E_TYPE: exact Creator correction context slots")?)?;
        let initial=current["bounded_search"]["sourceGrounding"]["recoverableContradicted"].as_u64().unwrap_or(0);
        if initial==0{return Ok(current)}
        let program=self.program;let function=program["functions"].get("decode-one").ok_or("E_MODEL: actual signed Creator correction decoder")?;
        if function["parameters"]!=json!(["context"]){return Err("E_MODEL: actual Creator correction decoder binding".into())}
        let body=&function["body"];
        self.account_memory_work()?;
        let stable=self.memory.live.checked_sub(value_bytes(&current,self.memory.limit,0)?).ok_or("E_INTEGRITY: retained Creator correction state memory")?;
        let original_limit=self.budget.limits.work;
        let remaining=original_limit.saturating_sub(self.budget.work);
        // Leave an actual work reserve for the normal compiler/closure
        // construction. Optional correction cannot consume the whole job.
        self.budget.limits.work=self.budget.work.saturating_add(remaining-remaining/3);
        let trace_base=self.trace_bytes;let mut attempted=BTreeSet::new();let mut receipts=Vec::<Value>::new();let mut stopped="no-unattempted-local-defect";
        let effort=(||->Result<()>{
            while (attempted.len()as u64)<initial&&current["bounded_search"]["sourceGrounding"]["recoverableContradicted"].as_u64().unwrap_or(0)>0{
                self.memory.live=stable.checked_add(self.trace_bytes-trace_base).ok_or("E_LIMIT: Creator repair trace")?;
                self.memory.reserve(value_bytes(&current,self.memory.limit,0)?)?;
                for receipt in &receipts{self.memory.reserve(value_bytes(receipt,self.memory.limit,0)?)?;}
                self.memory.reserve((attempted.len()as u64).saturating_mul(256))?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Creator repair live memory")?;
                let mut numeric=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let plan=creator_local_repair::plan(&current,&context,&tokenizer,trained,&attempted,operational,&mut numeric,self.budget.cancellation());
                let plan=self.finish_numerical(&numeric,plan)?;
                if plan.is_null(){break}
                self.memory.reserve(value_bytes(&plan,self.memory.limit,0)?)?;
                let key=plan["id"].as_str().ok_or("E_TYPE: actual correction plan address")?.to_owned();
                if !attempted.insert(key.clone()){return Err("E_INTEGRITY: repeated exact Creator repair attempt".into())}
                let mut local=self.memory.scope(None)?;
                self.memory.slot("context")?;local.insert_borrowed("context".into(),&plan["context"]);
                let revised=self.eval(body,&local,depth+1)?;drop(local);
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Creator repair candidate live memory")?;
                let mut numeric=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=creator_local_repair::apply(&current,&revised,&plan,&context,operational,transfer,elaboration,&mut numeric,self.budget.cancellation());
                if let Some(next)=self.finish_numerical(&numeric,result)?{
                    // Debit the accepted replacement and its retained
                    // receipt before swapping out the protected prior.
                    self.memory.reserve(value_bytes(&next,self.memory.limit,0)?)?;
                    let receipt=next["values"][0]["sourceLocalRepair"].clone();
                    self.memory.reserve(value_bytes(&receipt,self.memory.limit,0)?)?;
                    receipts.push(receipt);current=next;
                }
            }
            if current["bounded_search"]["sourceGrounding"]["recoverableContradicted"].as_u64()==Some(0){stopped="all-local-source-defects-repaired";}
            Ok(())
        })();
        self.budget.limits.work=original_limit;
        self.settle_memory_work()?;
        self.memory.live=stable.checked_add(self.trace_bytes-trace_base).ok_or("E_LIMIT: retained correction state")?;
        self.memory.reserve(value_bytes(&current,self.memory.limit,0)?)?;
        self.account_memory_work()?;
        if let Err(error)=effort{
            if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p)){stopped="actual-resource-pending";}
            else{return Err(error)}
        }
        let repaired=receipts.len();
        if repaired>0{
            let history=json!({"schema":"asterion.creator-source-local-repair/1","attempted":attempted,"accepted":receipts,
                "stop":stopped,"remainingExactDefects":current["bounded_search"]["sourceGrounding"]["recoverableContradicted"],
                "allOriginalSourcesRegrounded":true,"independentAcceptance":false,"canonicalWrite":false});
            self.memory.reserve(value_bytes(&history,self.memory.limit,0)?)?;
            current["values"][0]["composition"]=json!({"state":"source-local-iterative-recovery","sourceLocalRepairHistory":history,
                "independentlyAccepted":false,"canonicalWrite":false});
        }else if !attempted.is_empty()||stopped=="actual-resource-pending"{
            current["bounded_search"]["sourceLocalRepairAttempt"]=json!({"attempted":attempted.len(),"stop":stopped,"priorRetained":true});
        }
        Ok(current)
    }
    #[inline(never)]
    fn eval_creator_grounding(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        let choose=op=="creator.choose-grounded";
        let a=self.eval(if choose{&e["original"]}else{&e["decoded"]},scope,depth+1)?;
        let z=self.eval(if choose{&e["revised"]}else{&e["context"]},scope,depth+1)?;
        self.account_memory_work()?;
        let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Creator grounding live memory")?;
        let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
        let result=if choose{creator_grounding::choose(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.select-theme-frontier"{creator_usability::select_theme_frontier(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v19"{creator_grounding::ground_theme_elaboration(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v18"{creator_grounding::ground_methodology_transfer(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v17"{creator_grounding::ground_theme_refinement(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v16"{creator_grounding::ground_motion_readback(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v15"{creator_grounding::ground_operational_methodology(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v14"{creator_grounding::ground_theme_layout(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v13"{creator_grounding::ground_composed_motion(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v12"{creator_grounding::ground_authored_motion(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v11"{creator_grounding::ground_proportional_methodology(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v10"{creator_grounding::ground_branching_methodology(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v9"{creator_grounding::ground_character_region_sets(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v8"{creator_grounding::ground_relational_methodology(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v7"{creator_grounding::ground_artist(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v6"{creator_grounding::ground_character(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v5"{creator_grounding::ground_physical(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v4"{creator_grounding::ground_methodology(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v3"{creator_grounding::ground_multimodal(&a,&z,&mut numerical,self.budget.cancellation())}
            else if op=="creator.ground-proposals-v2"{creator_grounding::ground_cross_original(&a,&z,&mut numerical,self.budget.cancellation())}
            else{creator_grounding::ground(&a,&z,&mut numerical,self.budget.cancellation())};
        self.finish_numerical(&numerical,result)
    }
    #[inline(never)]
    fn eval_creator_cross_source_recovery(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        let original=self.eval(&e["original"],scope,depth+1)?;
        let planning=matches!(op,"creator.plan-cross-source-recovery"|"creator.plan-partition-recovery");
        let a=self.eval(if planning{&e["context"]}else{&e["revised"]},scope,depth+1)?;
        let z=self.eval(if planning{&e["tokenizer"]}else{&e["plan"]},scope,depth+1)?;
        let trained=if planning{usize::try_from(self.eval(&e["trainedContextSlots"],scope,depth+1)?.as_u64().ok_or("E_TYPE: compact Creator actual context extent")?)?}else{0};
        self.account_memory_work()?;
        let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: compact Creator context memory")?;
        let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
        let result=if op=="creator.plan-partition-recovery"{creator_composition::plan_partition_recovery(&original,&a,&z,trained,&mut numerical,self.budget.cancellation())}
            else if op=="creator.reconcile-partition-recovery"{creator_composition::recover_partition(&original,&a,&z,&mut numerical,self.budget.cancellation())}
            else if planning{creator_composition::plan_cross_source_recovery(&original,&a,&z,trained,&mut numerical,self.budget.cancellation())}
            else{creator_composition::recover_cross_source(&original,&a,&z,&mut numerical,self.budget.cancellation())};
        self.finish_numerical(&numerical,result)
    }
    #[inline(never)]
    fn eval_creator_section_schema(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        let schema=self.eval(&e["schema"],scope,depth+1)?;let context=self.eval(&e["context"],scope,depth+1)?;
        self.account_memory_work()?;
        let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Creator structured schema memory")?;
        let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
        let result=if op=="creator.structured-section-schema-v2"{
            creator_composition::structured_section_schema_v2(&schema,&context,&mut numerical,self.budget.cancellation())
        }else{creator_composition::structured_section_schema(&schema,&context,&mut numerical,self.budget.cancellation())};
        self.finish_numerical(&numerical,result)
    }
    #[inline(never)]
    fn eval_creator_composition(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        let partition=matches!(op,"creator.partition-context"|"creator.partition-context-v2"|"creator.partition-context-v3"|"creator.partition-context-v4");let reconcile=op=="creator.reconcile-proposals";
        let value=self.eval(if partition{&e["context"]}else if reconcile{&e["original"]}else{&e["fragments"]},scope,depth+1)?;
        let config=self.eval(if partition{&e["tokenizer"]}else if reconcile{&e["revised"]}else{&e["roots"]},scope,depth+1)?;
        let trained=if partition{usize::try_from(self.eval(&e["trainedContextSlots"],scope,depth+1)?.as_u64()
            .ok_or("E_TYPE: actual Creator training extent")?)?}else{0};
        let full_context=if matches!(op,"creator.compose-proposals-v5"|"creator.compose-proposals-v6"|"creator.compose-proposals-v7"|"creator.compose-proposals-v8"|"creator.compose-proposals-v9"){self.eval(&e["context"],scope,depth+1)?}else{Value::Null};
        self.account_memory_work()?;
        let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: Creator composition live memory")?;
        let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
        let result=if op=="creator.partition-context-v4"{creator_composition::partition_structured_sections(&value,&config,trained,&mut numerical,self.budget.cancellation())}
            else if op=="creator.partition-context-v3"{creator_composition::partition_documents(&value,&config,trained,&mut numerical,self.budget.cancellation())}
            else if op=="creator.partition-context-v2"{creator_composition::partition_relational(&value,&config,trained,&mut numerical,self.budget.cancellation())}
            else if partition{creator_composition::partition(&value,&config,trained,&mut numerical,self.budget.cancellation())}
            else if reconcile{creator_composition::reconcile(&value,&config,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v9"{creator_composition::compose_structured_sections(&value,&config,&full_context,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v8"{creator_composition::compose_document_frontier(&value,&config,&full_context,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v7"{creator_composition::compose_document_bridges(&value,&config,&full_context,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v6"{creator_composition::compose_documents(&value,&config,&full_context,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v5"{creator_composition::compose_grounded_frontier(&value,&config,&full_context,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v4"{creator_composition::compose_compatible(&value,&config,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v3"{creator_composition::compose_relational(&value,&config,&mut numerical,self.budget.cancellation())}
            else if op=="creator.compose-proposals-v2"{creator_composition::compose_repairable(&value,&config,&mut numerical,self.budget.cancellation())}
            else{creator_composition::compose(&value,&config,&mut numerical,self.budget.cancellation())};
        self.finish_numerical(&numerical,result)
    }
    #[inline(never)]
    fn eval_language(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "text.acquire-grammar"|"text.acquire-morphology"|"text.apply-morphology"=>{
                let acquisition=e["op"]!="text.apply-morphology";
                let value=self.eval(if acquisition{&e["observations"]}else{&e["morphology"]},scope,depth+1)?;
                let configuration=self.eval(if acquisition{&e["policy"]}else{&e["request"]},scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: linguistic acquisition live memory")?;
                let mut numerical=crate::owned_inference::Budget::new(available,self.budget.limits.work.saturating_sub(self.budget.work));
                let result=match e["op"].as_str(){
                    Some("text.acquire-grammar")=>linguistic_acquisition::acquire(&value,&configuration,&mut numerical,self.budget.cancellation()),
                    Some("text.acquire-morphology")=>linguistic_acquisition::acquire_morphology(&value,&configuration,&mut numerical,self.budget.cancellation()),
                    _=>linguistic_acquisition::apply_morphology(&value,&configuration,&mut numerical,self.budget.cancellation())};
                self.finish_numerical(&numerical,result)?
            }
            "text.realize-grammar"=>{
                let grammar_value=self.eval(&e["grammar"],scope,depth+1)?;
                let tree=self.eval(&e["tree"],scope,depth+1)?;
                let events=self.eval(&e["events"],scope,depth+1)?;
                self.account_memory_work()?;
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: grammar live memory")?;
                let remaining=self.budget.limits.work.saturating_sub(self.budget.work);
                let mut numerical=crate::owned_inference::Budget::new(available,remaining);
                let result=grammar::realize(&grammar_value,&tree,&events,&mut numerical,self.budget.cancellation());
                self.finish_numerical(&numerical,result)?
            }
            "text.byte-length"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;
                let text=value.as_str().ok_or("E_TYPE: native Unicode text")?;
                // Rust strings already retain their exact UTF-8 byte extent.
                // Do not normalize, scan scalars, encode, or allocate a copy
                // merely to determine the caller's actual storage boundary.
                self.budget.charge(1,0)?;json!(u64::try_from(text.len())?)
            }
            "text.chars"|"text.slice"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;let text=value.as_str().ok_or("E_TYPE: native Unicode text")?;
                self.budget.charge((text.len()as u64).saturating_mul(3),0)?;
                let count=text.chars().count();
                if e["op"]=="text.chars"{
                    self.memory.reserve((count as u64).checked_mul(VALUE_BYTES+4).ok_or("E_RESOURCE_EXHAUSTED: Unicode scalar array")?)?;
                    let mut scalars=Vec::with_capacity(count);
                    for(index,scalar)in text.chars().enumerate(){if index%4096==0{self.budget.check()?;}scalars.push(Value::String(scalar.to_string()));}
                    Value::Array(scalars)
                }else{
                    let start=self.eval(&e["start"],scope,depth+1)?;let end=self.eval(&e["end"],scope,depth+1)?;
                    let start=usize::try_from(start.as_u64().ok_or("E_TYPE: exact Unicode scalar start")?)?;
                    let end=usize::try_from(end.as_u64().ok_or("E_TYPE: exact Unicode scalar end")?)?;
                    if start>end||end>count{return Err("E_RANGE: Unicode scalar slice outside actual text".into());}
                    let byte_start=if start==count{text.len()}else{text.char_indices().nth(start).ok_or("E_RANGE: Unicode scalar start")?.0};
                    let byte_end=if end==count{text.len()}else{text.char_indices().nth(end).ok_or("E_RANGE: Unicode scalar end")?.0};
                    self.memory.reserve((byte_end-byte_start)as u64+VALUE_BYTES)?;Value::String(text[byte_start..byte_end].to_owned())
                }
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_bytes(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "bytes.concat"=>{
                let arguments=if let Some(parts)=e.get("parts"){
                    if e.get("args").is_some(){return Err("E_TYPE: choose fixed native byte arguments or one ordered page collection".into());}
                    match self.eval(parts,scope,depth+1)?{
                        Value::Array(values)=>values,_=>return Err("E_TYPE: native byte page collection".into()),
                    }
                }else{self.arguments(e,scope,depth)?};
                let mut length=0usize;
                for argument in &arguments{
                    let values=if argument.as_object().is_some_and(|object|object.len()==1&&object.contains_key("nativeBytes")){
                        list(&argument["nativeBytes"])?
                    }else{list(argument)?};
                    length=length.checked_add(values.len()).ok_or("E_RESOURCE_EXHAUSTED: native byte concatenation extent")?;
                }
                self.memory.reserve((length as u64).checked_mul(VALUE_BYTES).and_then(|bytes|bytes.checked_add(2*VALUE_BYTES+MAP_BASE+MAP_ENTRY+11))
                    .ok_or("E_RESOURCE_EXHAUSTED: native byte concatenation memory")?)?;
                self.account_memory_work()?;self.budget.charge(length as u64,0)?;
                let mut bytes=Vec::new();bytes.try_reserve_exact(length)?;
                for argument in arguments{
                    let values=match argument{
                        Value::Array(values)=>values,
                        Value::Object(mut wrapper)=>match wrapper.remove("nativeBytes"){
                            Some(Value::Array(values)) if wrapper.is_empty()=>values,
                            _=>return Err("E_TYPE: exact native byte page wrapper".into()),
                        },
                        _=>return Err("E_TYPE: native byte page".into()),
                    };
                    for (index,value) in values.into_iter().enumerate(){
                        if index%65536==0{self.budget.check()?;}
                        u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?;
                        bytes.push(value);
                    }
                }
                let mut wrapper=serde_json::Map::new();wrapper.insert("nativeBytes".into(),Value::Array(bytes));Value::Object(wrapper)
            }
            "chunk.digest"|"bytes.length"|"bytes.sha256"=>{
                // The previously authored original-source programs used the value operand
                // for ordinary byte hashes. Keep already persisted programs executable
                // without allowing conflicting operands to choose a different source.
                let operand=match (e.get("bytes"),e.get("value")){
                    (Some(bytes),None)=>bytes,
                    (None,Some(value)) if e["op"]!="chunk.digest"=>value,
                    _=>return Err("E_TYPE: exactly one byte operand required".into()),
                };
                let bytes=self.eval(operand,scope,depth+1)?;
                let values=if bytes.as_object().is_some_and(|object|object.len()==1&&object.contains_key("nativeBytes")){
                    list(&bytes["nativeBytes"])?
                }else{list(&bytes)?};
                self.budget.charge(values.len()as u64,0)?;
                if e["op"]=="bytes.length"{
                    for chunk in values.chunks(65536){self.budget.check()?;for value in chunk{u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?;}}
                    json!(values.len())
                }else if e["op"]=="bytes.sha256"{
                    // This is the ordinary digest of actual bytes, distinct
                    // from the neutral chunk type/length domain separation.
                    self.memory.reserve(65536+64+VALUE_BYTES)?;self.account_memory_work()?;
                    let mut raw=[0u8;65536];let mut hash=Sha256::new();
                    for chunk in values.chunks(raw.len()){
                        self.budget.check()?;
                        for(index,value)in chunk.iter().enumerate(){raw[index]=u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?;}
                        hash.update(&raw[..chunk.len()]);
                    }
                    Value::String(format!("{:x}",hash.finalize()))
                }else{
                    let kind=self.eval(&e["kind"],scope,depth+1)?;
                    let kind=crate::neutral::ChunkKind(u16::try_from(kind.as_u64().ok_or("E_TYPE: native chunk kind")?)?);
                    self.memory.reserve(values.len()as u64)?;
                    let mut raw=Vec::with_capacity(values.len());
                    for chunk in values.chunks(65536){self.budget.check()?;for value in chunk{raw.push(u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?);}}
                    let digest=crate::neutral::identity::Digest::chunk(kind,&raw).to_string();
                    self.memory.reserve(digest.capacity()as u64+VALUE_BYTES)?;Value::String(digest)
                }
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_predicate(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "compare"=>{
                let args=self.arguments(e,scope,depth)?;
                if args.len()!=2{return Err("E_TYPE: comparison arity".into());}
                if matches!(name(e,"operator")?,"eq"|"ne"|"in"){
                    let same=if e["operator"]=="in"{list(&args[1])?.contains(&args[0])}
                        else{self.canonical(&args[0])?==self.canonical(&args[1])?};
                    return self.result(json!(if e["operator"]=="ne"{!same}else{same}));
                }
                if let Some(policy)=e.get("numeric"){
                    if policy!="exact-real"{return Err("E_UNSUPPORTED: explicit numeric comparison policy".into());}
                    let order=contracts::exact_real_compare(&args[0],&args[1])?.ok_or("E_TYPE: exact-real comparison operands")?;
                    use std::cmp::Ordering::{Less,Greater};
                    return self.result(json!(match name(e,"operator")?{"lt"=>order==Less,"le"=>order!=Greater,"gt"=>order==Greater,"ge"=>order!=Less,
                        _=>return Err("E_UNSUPPORTED: exact-real relational operator".into())}));
                }
                self.memory.reserve(value_bytes(&args[0],self.memory.limit,0)?.checked_add(value_bytes(&args[1],self.memory.limit,0)?).and_then(|n|n.checked_add(3*MAP_BASE+7*MAP_ENTRY)).ok_or("E_LIMIT: predicate operand memory")?)?;
                let p=json!({"op":name(e,"operator")?,"left":{"literal":args[0]},"right":{"literal":args[1]}});
                let truth=contracts::predicate(&p,&Value::Null,self.budget)?;
                if truth==Truth::Unknown{return Err("E_UNKNOWN: exact comparison lacks applicable operands".into());}json!(truth==Truth::True)
            }
            "and"|"or"=>{
                let conjunction=e["op"]=="and";let mut answer=conjunction;
                for term in list(&e["items"])?{let x=boolean(&self.eval(term,scope,depth+1)?)?;answer=x;if x!=conjunction{break;}}
                json!(answer)
            }
            "not"=>json!(!boolean(&self.eval(&e["value"],scope,depth+1)?)?),
            "assert"=>{
                if !boolean(&self.eval(&e["condition"],scope,depth+1)?)?{
                    let message=match e.get("code"){None=>"required owned constraint",Some(value)=>value.as_str().ok_or("E_TYPE: owned predicate identifier")?};
                    self.memory.reserve(message.len()as u64+64)?;return Err(Box::new(PredicateFailure{message:message.into()}));
                }
                self.eval(&e["value"],scope,depth+1)?
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_function(&mut self,_op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok({
                let program=self.program;
                let function=program["functions"].get(name(e,"name")?).ok_or("E_TYPE: owned function unavailable")?;
                let parameters=list(&function["parameters"])?;let arguments=list(&e["args"])?;
                let mut local=self.memory.scope(None)?;
                // Preserve caller argument evaluation and its errors before
                // reporting arity/name errors, with no inherited caller scope.
                self.memory.reserve((arguments.len()as u64).checked_mul(std::mem::size_of::<Cow<'_,Value>>()as u64).ok_or("E_LIMIT: argument slots")?)?;
                let args=arguments.iter().map(|arg|self.read_operand(arg,scope,depth+1)).collect::<Result<Vec<_>>>()?;
                if parameters.len()!=args.len(){return Err("E_TYPE: owned function arity".into());}
                for(parameter,value)in parameters.iter().zip(args){let parameter=parameter.as_str().ok_or("E_TYPE: parameter name")?;self.memory.slot(parameter)?;local.values.insert(parameter.into(),value);}
                self.eval(&function["body"],&local,depth+1)?
            })
    }
    #[inline(never)]
    fn eval_rules(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "match"=>{
                let value=self.eval(&e["value"],scope,depth+1)?;self.memory.reserve(2*MAP_BASE+2*MAP_ENTRY)?;let mut bindings=Bindings::new();
                let matched=pattern(&e["pattern"],&value,&mut bindings,self.budget,&mut self.memory,depth+1)?;
                let mut out=serde_json::Map::new();out.insert("matched".into(),json!(matched));
                self.memory.reserve(MAP_BASE+(bindings.len()as u64)*MAP_ENTRY)?;
                out.insert("bindings".into(),Value::Object(if matched{bindings.into_iter().collect()}else{Default::default()}));Value::Object(out)
            }
            "rewrite"=>{
                if self.pure_depth>0{return Err("E_EFFECT: rewrite trace inside a pure attempt".into());}
                let value=self.eval(&e["value"],scope,depth+1)?;let rules=self.eval(&e["rules"],scope,depth+1)?;
                let maximum=e["maxPasses"].as_u64().ok_or("E_TYPE: rewrite pass grant")?;
                if maximum==0||maximum>self.budget.limits.branches{return Err("E_RESOURCE_EXHAUSTED: rewrite passes".into());}
                let stable=self.memory.live.checked_sub(value_bytes(&value,self.memory.limit,0)?).ok_or("E_INTERNAL: rewrite value liveness")?;let retained_trace=self.trace_bytes;
                self.memory.reserve(MAP_BASE)?;let mut current=value;let mut hashes=BTreeSet::new();let mut complete=false;
                for _ in 0..maximum{
                    self.memory.reserve(MAP_ENTRY)?;
                    if !hashes.insert(self.digest("rewrite-state",&current)?){return Err("E_CYCLE: native rewrite cycle".into());}
                    let(next,changed)=self.rewrite_node(&current,list(&rules)?,scope,depth+1)?;current=next;
                    if !changed{complete=true;break;}
                    self.memory.live=stable.checked_add(self.trace_bytes-retained_trace).ok_or("E_LIMIT: rewrite trace memory")?;
                    self.memory.retain(value_bytes(&current,self.memory.limit,0)?.checked_add((hashes.len()as u64)*192+MAP_BASE).ok_or("E_LIMIT: rewrite retained states")?)?;
                }
                if !complete{return Err("E_RESOURCE_EXHAUSTED: rewrite has not reached a normal form".into());}current
            }
            "patch"=>{
                let mut candidate=self.eval(&e["value"],scope,depth+1)?;
                for change in list(&e["changes"])?{
                    let pointer=name(change,"path")?;
                    let expected=self.eval(&change["expected"],scope,depth+1)?;
                    if candidate.pointer(pointer)!=Some(&expected){return Err("E_CONFLICT: owned patch comparison".into());}
                    let replacement=self.eval(&change["replacement"],scope,depth+1)?;
                    replace_pointer(&mut candidate,pointer,replacement)?;
                }candidate
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    #[inline(never)]
    fn eval_nested(&mut self,op:&str,e:&Value,scope:&Scope<'_>,depth:u32)->Result<Value>{
        Ok(match op{
            "native.query"|"native.invoke"=>{
                if self.pure_depth>0{return Err("E_EFFECT: native call inside a pure attempt".into());}
                let request=self.eval(&e["request"],scope,depth+1)?;self.account_memory_work()?;let maximum=self.budget.limits.work.saturating_sub(self.budget.work);
                if maximum==0{return Err("E_RESOURCE_EXHAUSTED: native nested call".into());}
                let available=self.memory.limit.checked_sub(self.memory.live).ok_or("E_RESOURCE_EXHAUSTED: nested memory grant")?;
                if available<VALUE_BYTES{return Err("E_RESOURCE_EXHAUSTED: nested memory grant".into());}
                let kind=if e["op"]=="native.query"{0}else{1};
                let response=(self.native)(kind,&request,maximum,available);
                let work=match &response{
                    Ok((_,work))=>*work,
                    Err(error)=>crate::operative::sandbox::failed_work(error.as_ref()).map_or(maximum,|(work,_)|work),
                };
                // Query/invocation I/O precharges the router's shared read
                // meter; the enclosing router settles its exact read delta.
                // Work must settle before a cancelled callback or a local
                // output-memory rejection can turn this into an error.
                self.budget.record_observed(work,0,false)?;
                let(value,_)=response?;
                self.budget.check()?;
                self.memory.reserve(value_bytes(&value,available,0)?)?;value
            }
            _=>return Err("E_INTERNAL: symbolic instruction dispatch".into()),
        })
    }
    fn rewrite_node(&mut self,value:&Value,rules:&Vec<Value>,scope:&Scope<'_>,depth:u32)->Result<(Value,bool)>{
        self.account_memory_work()?;let before=self.memory.live;let trace_before=self.trace_bytes;
        let result=self.rewrite_inner(value,rules,scope,depth);self.memory.live=before.checked_add(self.trace_bytes-trace_before).ok_or("E_LIMIT: rewrite retained memory")?;
        let(value,changed)=match result{Ok(value)=>value,Err(error)=>{self.settle_memory_work()?;return Err(error);}};
        self.memory.reserve(value_bytes(&value,self.memory.limit,0)?)?;self.account_memory_work()?;Ok((value,changed))
    }
    fn rewrite_inner(&mut self,value:&Value,rules:&Vec<Value>,scope:&Scope<'_>,depth:u32)->Result<(Value,bool)>{
        if depth>self.budget.limits.depth{return Err("E_RESOURCE_EXHAUSTED: rewrite tree depth".into());}
        self.budget.branch()?;let mut changed=false;
        let mut candidate=match value{
            Value::Array(a)=>{self.memory.reserve((a.len()as u64).checked_mul(VALUE_BYTES).ok_or("E_LIMIT: rewrite array slots")?)?;Value::Array(a.iter().map(|v|{let(v,c)=self.rewrite_node(v,rules,scope,depth+1)?;changed|=c;Ok(v)}).collect::<Result<_>>()?)},
            Value::Object(o)=>{self.memory.reserve(MAP_BASE)?;Value::Object(o.iter().map(|(k,v)|{self.memory.slot(k)?;let(v,c)=self.rewrite_node(v,rules,scope,depth+1)?;changed|=c;Ok((k.clone(),v))}).collect::<Result<_>>()?)},
            _=>self.memory.copy(value)?,
        };
        for rule in rules{
            let before=self.memory.live;let trace_before=self.trace_bytes;
            self.budget.branch()?;self.memory.reserve(MAP_BASE)?;let mut bindings=Bindings::new();
            if !pattern(&rule["pattern"],&candidate,&mut bindings,self.budget,&mut self.memory,depth+1)?{drop(bindings);self.memory.live=before;continue;}
            let mut local=self.memory.scope(Some(scope))?;self.memory.reserve((bindings.len()as u64)*MAP_ENTRY)?;local.values.extend(bindings.into_iter().map(|(key,value)|(key,Cow::Owned(value))));self.memory.slot("matched")?;local.insert_borrowed("matched".into(),&candidate);
            if let Some(guard)=rule.get("guard"){
                if !boolean(&self.eval(guard,&local,depth+1)?)?{drop(local);self.memory.live=before.checked_add(self.trace_bytes-trace_before).ok_or("E_LIMIT: rewrite guard trace")?;continue;}
            }
            let result=self.eval(&rule["replacement"],&local,depth+1)?;
            if result!=candidate{
                let before=self.digest("rewrite-value",&candidate)?;let after=self.digest("rewrite-value",&result)?;
                self.memory.reserve(MAP_BASE+3*MAP_ENTRY+256+name(rule,"id")?.len()as u64)?;
                let trace=json!({"rule":name(rule,"id")?,"before":before,"after":after});
                let bytes=value_bytes(&trace,self.memory.limit,0)?;self.memory.reserve(bytes)?;self.trace.try_reserve_exact(1)?;
                self.trace_bytes=self.trace_bytes.checked_add(bytes).ok_or("E_LIMIT: retained rewrite trace")?;self.trace.push(trace);
                drop(local);candidate=result;changed=true;break;
            }
            drop(result);drop(local);self.memory.live=before.checked_add(self.trace_bytes-trace_before).ok_or("E_LIMIT: rewrite rule trace")?;
        }Ok((candidate,changed))
    }
}
pub fn execute<'a>(program:&'a Value,input:&'a Value,budget:&mut Budget<'_>,native:&mut NativeCall<'a>)->Result<Value>{
    if program["schema"]!="asterion.program/1"||program["numericPolicy"]!="strict-reference-v1"{return Err("E_UNSUPPORTED: native program/numeric policy".into());}
    let limit=budget.limits.memory_bytes;let live=value_bytes(program,limit,0)?.checked_add(value_bytes(input,limit,0)?).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: native program and input memory")?;
    let work_limit=budget.limits.work.saturating_sub(budget.work);
    let mut machine=Machine{program,input,budget,native,trace:Vec::new(),trace_bytes:0,memory:Memory{live,peak:live,limit,work:0,reported:0,work_limit},pure_depth:0};
    let outcome=(||->Result<Value>{
        let result=machine.eval(&program["body"],&Scope::new(None),0)?;
        // Trace is returned only when requested by the owning program contract;
        // deterministic nested operation receipts remain in the Wasm host receipt.
        let result=if program["returnTrace"]==true{
            machine.memory.reserve(MAP_BASE+2*MAP_ENTRY)?;let mut out=serde_json::Map::new();out.insert("result".into(),result);out.insert("rewrites".into(),Value::Array(std::mem::take(&mut machine.trace)));Value::Object(out)
        }else{result};
        let encoded=machine.canonical(&result)?;machine.account_memory_work()?;
        machine.budget.output_bytes=machine.budget.output_bytes.checked_add(encoded.len()as u64).filter(|n|*n<=machine.budget.limits.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: complete symbolic output bytes")?;
        machine.budget.check()?;Ok(result)
    })();
    machine.settle_memory_work()?;
    outcome
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn exact_voice_pacing_native_dispatch_retains_stressed_total_sample_clock()->Result<()>{
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"voice.balance-delivery-clock","request":{"op":"input","path":""}}});
        let input=json!({"durations":[1.51,2.35,0.77,8.],"stress":[1.,0.,0.5],"pace":1.25,"emphasis":1.,"hop":160,"maximum":10000});
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let out=execute(&program,&input,&mut b,&mut|_,_,_,_|Err("no effects".into()))?;
        let total=out.as_array().unwrap()[..3].iter().map(|x|(x.as_f64().unwrap()*160.).ceil()as u64).sum::<u64>();
        let original=input["durations"].as_array().unwrap()[..3].iter().map(|x|(x.as_f64().unwrap()*160.).ceil()as u64).sum::<u64>();
        assert_eq!(total,(original as f64/1.25).ceil()as u64);assert_eq!(out[3],8.);Ok(())
    }
    #[test]fn native_acquired_pitch_realization_leaves_unvoiced_own_signal_unchanged()->Result<()>{
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"voice.realize-learned-pitch","request":{"op":"input","path":""}}});
        let input=json!({"policy":voice_pitch_realization::POLICY,"tensor":{"shape":[1,1,512],"values":vec![0.;512]},
            "sampleRate":16000,"timeline":{"end":512,"segments":[{"phone":1,"start":0,"end":512}]},
            "performance":{"acoustic":{"shape":[1,1,96],"values":vec![0.;96]}}});
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let out=execute(&program,&input,&mut b,&mut|_,_,_,_|Err("no effects".into()))?;
        assert_eq!(out["audio"],input["tensor"]);assert_eq!(out["proof"]["applied"],false);Ok(())
    }
    #[test]fn native_acquired_spectral_realization_retains_dry_signal_without_target_support()->Result<()>{
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"voice.realize-learned-spectrum","request":{"op":"input","path":""}}});
        let input=json!({"policy":voice_spectral_realization::POLICY,"tensor":{"shape":[1,1,512],"values":vec![0.;512]},
            "sampleRate":16000,"timeline":{"end":512,"segments":[{"phone":1,"start":0,"end":512}]},
            "performance":{"acoustic":{"shape":[1,1,128],"values":vec![0.;128]}}});
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let out=execute(&program,&input,&mut b,&mut|_,_,_,_|Err("no effects".into()))?;
        assert_eq!(out["audio"],input["tensor"]);assert_eq!(out["proof"]["applied"],false);Ok(())
    }
    #[test]fn acquired_pronunciation_native_dispatch_selects_complete_unicode_candidate_with_unresolved_alternatives()->Result<()>{
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"voice.select-acquired-pronunciation","request":{"op":"input","path":""}}});
        let unit=|id,start,end|json!({"phone":id,"start":start,"end":end,"stress":0.5,"boundary":"word"});
        let input=json!({"policy":voice_pronunciation_choice::POLICY,"transcript":"A 猫","language":"en","capacity":4,
            "inventory":[{"id":1,"language":"en"},{"id":2,"language":"en"}],
            "decoded":{"complete":false,"values":[
                {"value":{"language":"en","units":[unit(1,0,1)]},"tokens":[1,2],"log_probability":-0.5},
                {"value":{"language":"en","units":[unit(1,0,1),unit(2,2,3)]},"tokens":[1,2,3],"log_probability":-1.0}
            ]}});
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let out=execute(&program,&input,&mut b,&mut|_,_,_,_|Err("no effects".into()))?;
        assert_eq!(out["pronunciation"],input["decoded"]["values"][1]["value"]);
        assert_eq!(out["proof"]["frontierComplete"],false);assert_eq!(out["proof"]["phoneCount"],2);Ok(())
    }
    #[test]fn native_dispatch_composes_signed_observed_japanese_fragments_without_numerical_score()->Result<()>{
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"voice.select-acquired-pronunciation","request":{"op":"input","path":""}}});
        let inventory=json!([{"id":1,"language":"ja"},{"id":2,"language":"ja"}]);
        let doc=json!({"component":"phonology","captured_context":{"transcript":"あい"},"value":{"language":"ja","units":[
            {"phone":1,"start":0,"end":1,"stress":0.6,"boundary":"word"},
            {"phone":2,"start":1,"end":2,"stress":0.3,"boundary":"word"}]}});
        let raw=serde_json::to_string(&doc)?;let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let memory=voice_pronunciation_choice::observed_memory(&json!({(root.clone()):raw}),&inventory,4,&|_|Ok(()))?;
        let input=json!({"policy":voice_pronunciation_choice::POLICY,"transcript":"いあい","language":"ja","capacity":4,
            "inventory":inventory,"decoded":{"complete":true,"values":[]},"observedMemory":memory});
        let stop=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
        let out=execute(&program,&input,&mut b,&mut|_,_,_,_|Err("no effects".into()))?;
        assert_eq!(out["proof"]["method"],"observed-grapheme-composition");
        assert_eq!(out["proof"]["observedEvidence"],json!([root]));assert!(out["proof"]["nativeLogProbability"].is_null());
        assert_eq!(out["pronunciation"]["units"].as_array().unwrap().iter().map(|u|u["phone"].as_u64().unwrap()).collect::<Vec<_>>(),vec![2,1,2]);
        Ok(())
    }
    #[test]fn cancelled_symbolic_scope_retains_admitted_copy_work(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits::default(),&cancel);
        let program=json!({});let input=json!({});
        let mut no_call=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{Err("unused native callback".into())};
        let mut machine=Machine{program:&program,input:&input,budget:&mut budget,native:&mut no_call,trace:Vec::new(),trace_bytes:0,
            memory:Memory{live:0,peak:0,limit:8*VALUE_BYTES,work:0,reported:0,work_limit:100},pure_depth:0};
        machine.memory.reserve(3*VALUE_BYTES).unwrap();
        assert!(machine.memory.reserve(8*VALUE_BYTES).is_err());
        cancel.store(true,std::sync::atomic::Ordering::Release);
        assert!(machine.account_memory_work().is_err());
        assert_eq!(machine.budget.work,3);
        assert_eq!(machine.memory.reported,3);
        machine.settle_memory_work().unwrap();
        assert_eq!(machine.budget.work,3);
    }

    use std::sync::atomic::AtomicBool;
    fn program(body:Value)->Value{json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","body":body})}
    fn run(source:&Value,input:&Value,limits:operative::Limits,cancel:&AtomicBool)->Result<Value>{
        let mut budget=Budget::new(limits,cancel);
        let mut native=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{Err("undeclared test call".into())};
        execute(source,input,&mut budget,&mut native)
    }
    fn limits()->operative::Limits{operative::Limits{work:50_000_000,memory_bytes:8<<20,..Default::default()}}
    #[test]
    fn native_pages_join_once_in_actual_order_without_bypassing_octet_admission()->Result<()>{
        let stop=AtomicBool::new(false);
        let join=program(json!({"op":"bytes.concat","parts":{"op":"input"}}));
        assert_eq!(run(&join,&json!([{"nativeBytes":[0,17]},[],[255,10]]),limits(),&stop)?,
            json!({"nativeBytes":[0,17,255,10]}));
        assert!(run(&join,&json!([{"nativeBytes":[1],"other":0}]),limits(),&stop).is_err());
        assert!(run(&join,&json!([[1],[256]]),limits(),&stop).is_err());
        let bad=program(json!({"op":"bytes.concat","parts":{"op":"input"},"args":[]}));
        assert!(run(&bad,&json!([[0]]),limits(),&stop).is_err());
        Ok(())
    }
    #[test]
    fn interrupted_native_subcall_charges_its_observed_work_not_its_ceiling(){
        let source=program(json!({"op":"native.query","request":{"op":"const","value":{}}}));
        let input=Value::Null;
        let run=|actual:u64|{
            let stop=AtomicBool::new(false);let mut budget=Budget::new(limits(),&stop);
            let mut native=|_:u32,_:&Value,maximum:u64,_:u64|->Result<(Value,u64)>{
                assert!(actual<maximum);stop.store(true,std::sync::atomic::Ordering::Release);
                Err(crate::operative::sandbox::with_failed_work("E_CANCELLED: fixture native callback".into(),actual,0))
            };
            let error=execute(&source,&input,&mut budget,&mut native).unwrap_err();
            assert!(error.to_string().starts_with("E_CANCELLED:"));
            budget.work
        };
        assert_eq!(run(29),run(0)+29);
    }
    #[test]
    fn numerical_child_work_and_overlapping_peak_survive_revocation()->Result<()>{
        use std::sync::atomic::Ordering;
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(limits(),&cancel);
        let source=Value::Null;
        let mut native=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{Err("unexpected native call".into())};
        let mut machine=Machine{program:&source,input:&source,budget:&mut budget,native:&mut native,trace:Vec::new(),trace_bytes:0,
            memory:Memory{live:64,peak:64,limit:1024,work:0,reported:0,work_limit:100},pure_depth:0};
        let mut child=crate::owned_inference::Budget::new(960,100);
        child.charge(29,&cancel)?;child.reserve(96)?;child.release(96);
        cancel.store(true,Ordering::Release);
        let error=machine.finish_numerical::<()>(&child,Err("E_CANCELLED: fixture numerical child".into())).unwrap_err();
        assert_eq!(error.to_string(),"E_CANCELLED: fixture numerical child");
        assert_eq!(machine.budget.work,29);assert_eq!(machine.memory.peak,160);assert_eq!(machine.memory.live,64);
        let result=machine.finish_numerical(&crate::owned_inference::Budget::new(960,71),Ok(42));
        assert!(result.unwrap_err().to_string().starts_with("E_CANCELLED:"));
        assert_eq!(machine.budget.work,29);Ok(())
    }
    // Authored numeric regressions. Execution remains reserved for the
    // separately authorized qualification phase.
    #[test]
    fn owned_rgba8_keeps_signed_decoder_layout_alpha_and_exact_codes()->Result<()>{
        let source=program(json!({"op":"image.rgba8","tensor":{"op":"input","path":"/tensor"}}));
        let input=json!({"tensor":{"shape":[1,4,1,2],"values":[-2.0,2.0,0.0,1.0,1.0,-1.0,0.5,-0.5]}});
        let cancel=AtomicBool::new(false);
        assert_eq!(run(&source,&input,limits(),&cancel)?,
            json!({"shape":[1,2,4],"values":[0,128,255,191,255,255,0,64]}));
        let mut bad=input;bad["tensor"]["shape"]=json!([2,4,1,1]);
        assert!(run(&source,&bad,limits(),&cancel).is_err());
        bad["tensor"]["shape"]=json!([1,4,1,3]);
        assert!(run(&source,&bad,limits(),&cancel).is_err());Ok(())
    }
    #[test]
    fn bounded_image_tile_slicing_preserves_channel_order_and_exact_codes()->Result<()>{
        let source=program(json!({"op":"image.tileSlice","tensor":{"op":"input","path":"/tensor"},
            "origin":{"op":"const","value":[1,0]},"extent":{"op":"const","value":[2,2]}}));
        let input=json!({"tensor":{"shape":[1,4,2,3],"sampleFormat":"uint16-expanded-rgba","values":(0..24u64).collect::<Vec<_>>()}});
        let cancel=AtomicBool::new(false);
        let result=run(&source,&input,limits(),&cancel)?;
        assert_eq!(result["shape"],json!([1,4,2,2]));
        assert_eq!(result["sampleFormat"],"uint16-expanded-rgba");
        assert_eq!(result["values"],json!([1,2,4,5,7,8,10,11,13,14,16,17,19,20,22,23]));
        let mut bad=input;bad["tensor"]["values"][23]=json!(65536);
        assert!(run(&source,&bad,limits(),&cancel).is_err());Ok(())
    }
    #[test]
    fn original_image_protection_masks_only_exact_observed_window_pixels()->Result<()>{
        let source=program(json!({"op":"image.protectedMask","selection":{"op":"input","path":"/selection"},
            "sourceSha256":{"op":"input","path":"/sourceSha256"},"window":{"op":"const","value":12},
            "start":{"op":"const","value":[0,5,7]},"validExtent":{"op":"const","value":[3,2,2]},
            "viewExtent":{"op":"const","value":[3,3,4]}}));
        let digest="a".repeat(64);
        let input=json!({"sourceSha256":digest,"selection":{"schema":"asterion.original-image-protection/1",
            "sourceSha256":digest,"window":12,"runs":[[5,7,2],[6,8,1]]}});
        let cancel=AtomicBool::new(false);
        let result=run(&source,&input,limits(),&cancel)?;
        assert_eq!(result["shape"],json!([1,1,3,4]));
        assert_eq!(result["values"],json!([1,1,0,0,0,1,0,0,0,0,0,0]));
        for (window,runs) in [(12,json!([[5,7,2],[5,8,1]])),(12,json!([[6,8,2]])),(12,json!([[7,7,1]])),(13,json!([[5,7,1]]))]{
            let mut bad=input.clone();bad["selection"]["runs"]=runs;bad["selection"]["window"]=json!(window);
            assert!(run(&source,&bad,limits(),&cancel).is_err());
        }
        let mut bad=input;bad["selection"]["sourceSha256"]=json!("b".repeat(64));
        assert!(run(&source,&bad,limits(),&cancel).is_err());Ok(())
    }
    #[test]
    fn globally_projected_overview_tiles_agree_at_shared_absolute_locations()->Result<()>{
        let source=program(json!({"op":"image.latentTile","tensor":{"op":"input","path":"/tensor"},
            "origin":{"op":"input","path":"/origin"},"canvas":{"op":"const","value":[8,6]},
            "extent":{"op":"const","value":[3,2]},"factor":{"op":"const","value":2}}));
        let mut input=json!({"tensor":{"shape":[1,1,3,4],"values":[0,1,2,3,10,11,12,13,20,21,22,23]},"origin":[0,0]});
        let cancel=AtomicBool::new(false);let a=run(&source,&input,limits(),&cancel)?;
        input["origin"]=json!([4,0]);let b=run(&source,&input,limits(),&cancel)?;
        assert_eq!(a["values"],json!([0.,1.,2.,10.,11.,12.]));
        assert_eq!(b["values"],json!([2.,3.,3.,12.,13.,13.]));
        assert_eq!(a["values"][2],b["values"][0]);assert_eq!(a["values"][5],b["values"][3]);Ok(())
    }
    #[test]
    fn repeat_capture_statistics_exclude_masked_transparent_and_clipped_samples()->Result<()>{
        let source=program(json!({"op":"image.pairedStatistics","left":{"op":"input","path":"/left"},
            "right":{"op":"input","path":"/right"},"mask":{"op":"input","path":"/mask"},
            "encoding":{"op":"const","value":"linear"},"policy":{"op":"const","value":{"clippedLow":0.,"clippedHigh":1.,"minimumValidPixels":1}}}));
        let a=[10000,30000,20000,65535,10000,30000,20000,65535,10000,30000,20000,65535,65535,65535,0,65535];
        let b=[12000,50000,25000,65535,12000,50000,25000,65535,12000,50000,25000,65535,65535,65535,0,65535];
        let capture=|values:&[i32]|json!({"extent":[4,1],"metadata":{"encoding":"linear"},"values":values});
        let mut input=json!({"left":capture(&a),"right":capture(&b),"mask":[true,false,true,true]});
        let cancel=AtomicBool::new(false);let result=run(&source,&input,limits(),&cancel)?;
        for row in result.as_array().unwrap(){assert_eq!(row["count"],1);
            assert!((numeric(&row["mean"])?-11000./65535.).abs()<1e-14);
            assert!((numeric(&row["variance"])?-0.5*(2000./65535.0f64).powi(2)).abs()<1e-14);}
        input["mask"]=json!([false,false,true,true]);assert!(run(&source,&input,limits(),&cancel).is_err());Ok(())
    }
    #[test]
    fn indexed_noise_uses_one_global_field_across_odd_boundaries_and_channels()->Result<()>{
        for distribution in ["normal","uniform"]{
            let source=program(json!({"op":"random","seed":{"op":"const","value":"authored-indexed-field"},"stream":"same-global-field","distribution":distribution,
                "shape":{"op":"input","path":"/shape"},"origin":{"op":"input","path":"/origin"},"globalShape":{"op":"const","value":[1,2,3,7]}}));
            let c=AtomicBool::new(false);let full=run(&source,&json!({"shape":[1,2,3,7],"origin":[0,0,0,0]}),limits(),&c)?;
            let tile=run(&source,&json!({"shape":[1,2,2,4],"origin":[0,0,1,3]}),limits(),&c)?;
            for channel in 0..2{for y in 0..2{for x in 0..4{assert_eq!(tile["values"][channel*8+y*4+x],full["values"][channel*21+(y+1)*7+x+3]);}}}
            assert!(run(&source,&json!({"shape":[1,2,2,4],"origin":[0,0,2,5]}),limits(),&c).is_err());
        }Ok(())
    }
    #[test]
    fn text_byte_extent_is_exact_utf8_without_canonical_equivalence_and_remains_pure()->Result<()>{
        let source=program(json!({"op":"attempt","value":{"op":"text.byte-length","value":{"op":"input"}}}));
        for(text,bytes)in [("",0),("é",2),("e\u{301}",3),("𐐷\r\n\0",7),("👩\u{200d}🔬",11)]{
            assert_eq!(run(&source,&json!(text),limits(),&AtomicBool::new(false))?,json!({"accepted":true,"value":bytes,"error":null}));
        }
        assert!(run(&source,&json!([65]),limits(),&AtomicBool::new(false)).unwrap_err().to_string().starts_with("E_TYPE:"));
        Ok(())
    }
    #[test]
    fn pure_attempt_catches_only_owned_predicates_and_preserves_exact_failure_identity()->Result<()>{
        let body=json!({"op":"attempt","value":{"op":"call","name":"check","args":[{"op":"input"}]}});
        let mut source=program(body);source["functions"]=json!({"check":{"parameters":["candidate"],"body":{
            "op":"assert","condition":{"op":"get","value":{"op":"var","name":"candidate"},"path":"/valid"},
            "code":"owned-causal-edge/α","value":{"op":"var","name":"candidate"}}}});
        let accepted=json!({"valid":true,"facts":[1,2]});
        assert_eq!(run(&source,&accepted,limits(),&AtomicBool::new(false))?,json!({"accepted":true,"value":accepted,"error":null}));
        assert_eq!(run(&source,&json!({"valid":false}),limits(),&AtomicBool::new(false))?,
            json!({"accepted":false,"value":null,"error":{"code":"E_PREDICATE","message":"owned-causal-edge/α"}}));
        assert!(run(&source,&json!({"valid":"false"}),limits(),&AtomicBool::new(false)).unwrap_err().to_string().starts_with("E_TYPE:"));
        assert!(run(&source,&accepted,limits(),&AtomicBool::new(true)).is_err());
        let mut bounded=limits();bounded.work=20;
        assert!(run(&source,&json!({"valid":false}),bounded,&AtomicBool::new(false)).is_err(),"resource exhaustion is never a rejected candidate");Ok(())
    }
    #[test]
    fn attempted_subtree_rejects_indirect_and_untaken_effects_before_any_callback()->Result<()>{
        for operation in ["native.query","native.invoke","rewrite"]{
            let mut source=program(json!({"op":"attempt","value":{"op":"call","name":"first","args":[]}}));
            source["functions"]=json!({
                "first":{"parameters":[],"body":{"op":"if","condition":{"op":"const","value":false},
                    "then":{"op":"call","name":"second","args":[]},"else":{"op":"const","value":7}}},
                "second":{"parameters":[],"body":{"op":operation,"request":{"op":"const","value":{}}}}
            });
            let cancel=AtomicBool::new(false);let mut budget=Budget::new(limits(),&cancel);let mut calls=0;
            let mut native=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{calls+=1;Ok((Value::Null,1))};
            assert!(execute(&source,&Value::Null,&mut budget,&mut native).unwrap_err().to_string().starts_with("E_EFFECT:"));
            drop(native);assert_eq!(calls,0);
        }
        let literal=program(json!({"op":"attempt","value":{"op":"const","value":{"op":"native.invoke","request":"data only"}}}));
        assert_eq!(run(&literal,&Value::Null,limits(),&AtomicBool::new(false))?["value"]["op"],"native.invoke");Ok(())
    }
    #[test]
    fn lexical_iterations_borrow_retained_enclosing_values_without_copying_their_trees()->Result<()>{
        // A modest Boolean-only step must not deep-copy the large, still-live
        // earlier binding on every nested let inside a fold.
        let source=program(json!({"op":"let","bindings":[
            {"name":"retained","value":{"op":"input","path":"/retained"}},
            {"name":"count","value":{"op":"fold","value":{"op":"range",
                "start":{"op":"const","value":0},"end":{"op":"const","value":200}},
                "body":{"op":"let","bindings":[{"name":"element","value":{"op":"var","name":"item"}}],
                    "body":{"op":"integer","operator":"add",
                        "args":[{"op":"var","name":"acc"},{"op":"const","value":1}]}},
                "initial":{"op":"const","value":0}}}],
            "body":{"op":"record","fields":{"count":{"op":"var","name":"count"},
                "last":{"op":"at","value":{"op":"var","name":"retained"},"key":{"op":"const","value":2047}}}}}));
        let input=json!({"retained":vec![true;2048]});
        let mut bounded=limits();bounded.work=131_072;
        assert_eq!(run(&source,&input,bounded,&AtomicBool::new(false))?,json!({"count":200,"last":true}));
        Ok(())
    }
    #[test]
    fn bounded_iteration_distinguishes_completion_from_exhaustion_without_allocating_a_range()->Result<()>{
        let body=json!({"op":"iterate","stateName":"sum","indexName":"step","initial":{"op":"const","value":0},
            "maximum":{"op":"input","path":"/maximum"},"condition":{"op":"compare","operator":"lt",
                "args":[{"op":"var","name":"step"},{"op":"input","path":"/stop"}]},
            "body":{"op":"integer","operator":"add","args":[{"op":"var","name":"sum"},{"op":"var","name":"step"}]}});
        let source=program(body);
        assert_eq!(run(&source,&json!({"maximum":4,"stop":4}),limits(),&AtomicBool::new(false))?,json!({"state":6,"iterations":4,"complete":true}));
        assert_eq!(run(&source,&json!({"maximum":3,"stop":4}),limits(),&AtomicBool::new(false))?,json!({"state":3,"iterations":3,"complete":false}));
        assert_eq!(run(&source,&json!({"maximum":0,"stop":1}),limits(),&AtomicBool::new(false))?,json!({"state":0,"iterations":0,"complete":false}));
        assert_eq!(run(&source,&json!({"maximum":u64::MAX,"stop":0}),limits(),&AtomicBool::new(false))?,json!({"state":0,"iterations":0,"complete":true}));
        for maximum in [json!(-1),json!(1.0),json!("2")]{assert!(run(&source,&json!({"maximum":maximum,"stop":4}),limits(),&AtomicBool::new(false)).is_err());}
        let mut bounded=limits();bounded.memory_bytes=128<<10;
        assert_eq!(run(&source,&json!({"maximum":1000,"stop":1000}),bounded,&AtomicBool::new(false))?["state"],499500);
        assert!(run(&source,&json!({"maximum":1000,"stop":1000}),limits(),&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn pivoted_linear_solve_preserves_right_hand_shape_and_owned_coefficients()->Result<()>{
        let matrix=json!([[0.0,2.0],[1.0,3.0]]);let rhs=json!([4.0,5.0]);
        let source=program(json!({"op":"linear.solve","matrix":{"op":"input","path":"/matrix"},"right":{"op":"input","path":"/right"}}));
        let input=json!({"matrix":matrix,"right":rhs});let before=input.clone();
        let result=run(&source,&input,limits(),&AtomicBool::new(false))?;
        assert_eq!(result,json!([-1.0,2.0]));assert_eq!(input,before);
        let result=run(&source,&json!({"matrix":matrix,"right":[[4.0,2.0],[5.0,4.0]]}),limits(),&AtomicBool::new(false))?;
        assert_eq!(result,json!([[-1.0,1.0],[2.0,1.0]]));Ok(())
    }
    #[test]
    fn exact_rectangular_assignment_preserves_forbidden_edges_and_returns_certified_cost_bounds()->Result<()>{
        let source=program(json!({"op":"linear.assign","costs":{"op":"input","path":"/costs"}}));
        let input=json!({"costs":[[null,1,1],[0,2,null]]});let before=input.clone();
        let result=run(&source,&input,limits(),&AtomicBool::new(false))?;
        assert_eq!(result["columns"],json!([1,0]));assert_eq!(result["cost"],1.0);assert_eq!(result["lowerBound"],result["upperBound"]);assert_eq!(input,before);
        let equal=run(&source,&json!({"costs":[[1,1,1],[1,1,1]]}),limits(),&AtomicBool::new(false))?;assert_eq!(equal["columns"],json!([0,1]));
        let large=run(&source,&json!({"costs":[[9007199254740992u64,9007199254740993u64],[9007199254740994u64,9007199254740996u64]]}),limits(),&AtomicBool::new(false))?;
        assert_eq!(large["columns"],json!([1,0]),"dyadic assignment must not lose the cheaper choice by rounding integer costs");
        assert_eq!(large["exactCost"]["mantissaHex"],format!("{:x}",18014398509481987u64));assert_eq!(large["exactCost"]["binaryExponent"],0);
        assert!(large["lowerBound"].as_f64().unwrap()<large["upperBound"].as_f64().unwrap());
        for costs in [json!([[null,1],[null,2]]),json!([[1],[2]]),json!([[-1,0]]),json!([[1,2],[3]])]{assert!(run(&source,&json!({"costs":costs}),limits(),&AtomicBool::new(false)).is_err());}
        assert_eq!(run(&source,&json!({"costs":[]}),limits(),&AtomicBool::new(false))?["cost"],0.0);
        assert!(run(&source,&input,limits(),&AtomicBool::new(true)).is_err());
        let mut bounded=limits();bounded.work=100;assert!(run(&source,&input,bounded,&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]
    fn owned_geometry_expression_preserves_source_identity_without_a_domain_callback()->Result<()>{
        let source=program(json!({"op":"geometry.ray-query","triangles":{"op":"input","path":"/triangles"},"rays":{"op":"input","path":"/rays"}}));
        let input=json!({"triangles":[{"id":{"object":"retained-artwork-mesh","face":8},"vertices":[[0,0,0],[1,0,0],[0,1,0]]}],
            "rays":[{"origin":[0.25,0.25,1],"direction":[0,0,-2],"minimum":0,"maximum":1,"exclude":[]}]});
        let before=input.clone();let result=run(&source,&input,limits(),&AtomicBool::new(false))?;
        assert_eq!(result[0]["triangle"],input["triangles"][0]["id"]);assert_eq!(result[0]["parameter"],0.5);assert_eq!(input,before);
        let mut bounded=limits();bounded.memory_bytes=1<<20;assert!(run(&source,&input,bounded,&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]
    fn exact_planar_material_instruction_proves_shared_edge_without_rounding_disagreement()->Result<()>{
        let source=program(json!({"op":"geometry.same-planar-material",
            "point":{"op":"input","path":"/point"},"first":{"op":"input","path":"/first"},
            "second":{"op":"input","path":"/second"}}));
        let c=AtomicBool::new(false);
        let mut input=json!({"point":[1,2],"first":{"points":[[0,0],[3,0],[0,3]],
            "original":[[1,0],[4,0],[1,3]],"flow":[0,0]},
            "second":{"points":[[3,0],[3,3],[0,3]],"original":[[4,0],[4,3],[1,3]],"flow":[0,0]}});
        assert_eq!(run(&source,&input,limits(),&c)?,true);
        input["second"]["flow"]=json!([f64::from_bits(1),0]);
        assert_eq!(run(&source,&input,limits(),&c)?,false);
        Ok(())
    }
    #[test]
    fn exact_planar_material_incidence_retains_rounded_out_shared_edge_and_rejects_outside_ray()->Result<()>{
        let source=program(json!({"op":"geometry.planar-ray-weights",
            "point":{"op":"input","path":"/point"},"points":{"op":"input","path":"/points"}}));
        let c=AtomicBool::new(false);
        let mut input=json!({"point":[9,1],"points":[[0,0],[10,0],[0,10]]});
        let weights=run(&source,&input,limits(),&c)?;
        assert_eq!(weights[0],0.0);
        assert!(weights[1].as_f64().unwrap()>0.89);
        input["point"]=json!([9,1.0000000000000002]);
        assert!(run(&source,&input,limits(),&c)?.is_null());
        input["points"]=json!([[9,1],[9,1],[9,1]]);
        input["point"]=json!([9,1]);
        assert!(run(&source,&input,limits(),&c)?.is_null());
        Ok(())
    }
    #[test]
    fn canonical_grouping_preserves_row_order_and_wide_typed_keys()->Result<()>{
        let source=program(json!({"op":"group","value":{"op":"input"},"key":{"op":"get","value":{"op":"var","name":"item"},"path":"/edge"}}));
        let input=json!([{"edge":[2,9],"face":8},{"edge":[1,4],"face":3},{"edge":[2,9],"face":2},{"edge":[1,4],"face":7}]);
        let before=input.clone();let result=run(&source,&input,limits(),&AtomicBool::new(false))?;
        assert_eq!(result,json!([{"key":[1,4],"items":[{"edge":[1,4],"face":3},{"edge":[1,4],"face":7}]},{"key":[2,9],"items":[{"edge":[2,9],"face":8},{"edge":[2,9],"face":2}]}]));
        assert_eq!(input,before);
        let unicode=json!([{"edge":"e\u{301}","face":0},{"edge":"é","face":1}]);let normalized=run(&source,&unicode,limits(),&AtomicBool::new(false))?;
        assert_eq!(normalized[0]["key"],"é");assert_eq!(normalized[0]["items"],unicode);
        let wide=json!([{"edge":9007199254740993u64},{"edge":9007199254740992u64},{"edge":9007199254740993u64}]);let grouped=run(&source,&wide,limits(),&AtomicBool::new(false))?;
        assert_eq!(grouped[0]["key"],9007199254740992u64);assert_eq!(grouped[1]["items"].as_array().unwrap().len(),2);
        assert_eq!(run(&source,&json!([]),limits(),&AtomicBool::new(false))?,json!([]));
        assert!(run(&source,&input,limits(),&AtomicBool::new(true)).is_err());let mut bounded=limits();bounded.work=50;assert!(run(&source,&input,bounded,&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]
    fn exact_recognition_page_index_preserves_all_duplicate_pins()->Result<()>{
        let source=program(json!({"op":"recognition.select-pinned-handles","handles":{"op":"input","path":"/handles"},
            "candidates":{"op":"input","path":"/candidates"}}));
        let a=json!({"namespace":"owner","revision":"r","object":"a","lease":"first"});
        let b=json!({"namespace":"owner","revision":"r","object":"a","lease":"second"});
        let c=json!({"namespace":"owner","revision":"different","object":"a"});
        let input=json!({"handles":[a,b,c],"candidates":[{"character":{"namespace":"owner","revision":"r","object":"a"}},
            {"character":{"namespace":"owner","revision":"different","object":"a"}},{"character":null}]});
        assert_eq!(run(&source,&input,limits(),&AtomicBool::new(false))?,json!([[0,1],[2],[]]));
        assert!(run(&source,&input,limits(),&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn numeric_sort_orders_exact_signed_values_and_preserves_input_ties()->Result<()>{
        let body=json!({"op":"sort","order":"numeric","value":{"op":"input"},"key":{"op":"get","value":{"op":"var","name":"item"},"path":"/value"}});
        let source=program(body.clone());let input=json!([
            {"value":9007199254740993u64,"id":"wide-next"},{"value":2,"id":"two"},{"value":-10,"id":"negative"},
            {"value":1.0,"id":"first-one"},{"value":9007199254740992.0,"id":"wide-exact"},{"value":1,"id":"second-one"},
            {"value":f64::from_bits(1),"id":"subnormal"}]);
        let result=run(&source,&input,limits(),&AtomicBool::new(false))?;
        let ids=result.as_array().unwrap().iter().map(|row|row["id"].as_str().unwrap()).collect::<Vec<_>>();
        assert_eq!(ids,vec!["negative","subnormal","first-one","second-one","two","wide-exact","wide-next"]);
        let mut unique=body.clone();unique["op"]=json!("unique");let distinct=run(&program(unique),&input,limits(),&AtomicBool::new(false))?;
        assert_eq!(distinct.as_array().unwrap().len(),6);assert_eq!(distinct[2]["id"],"first-one");
        assert!(run(&source,&json!([{"value":"1"}]),limits(),&AtomicBool::new(false)).is_err());
        let canonical=program(json!({"op":"sort","value":{"op":"input"}}));assert_eq!(run(&canonical,&json!([2,10,1]),limits(),&AtomicBool::new(false))?,json!([1,10,2]));
        assert!(run(&source,&input,limits(),&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn numeric_sort_and_unique_keep_original_rational_clocks_exact()->Result<()>{
        let body=json!({"op":"sort","order":"numeric","value":{"op":"input"}});
        let source=program(body.clone());
        let a=json!({"numerator":9007199254740993i64,"denominator":1});
        let b=json!({"numerator":18014398509481985i64,"denominator":2});
        let c=json!({"numerator":9007199254740992i64,"denominator":1});
        let negative=json!({"numerator":-1,"denominator":3});
        let half=json!({"numerator":1,"denominator":2});
        let input=json!([a,b,negative,0.5,c,half,0]);
        assert_eq!(run(&source,&input,limits(),&AtomicBool::new(false))?,json!([negative,0,0.5,half,c,b,a]));
        let mut unique=body;unique["op"]=json!("unique");
        assert_eq!(run(&program(unique),&input,limits(),&AtomicBool::new(false))?,json!([negative,0,0.5,c,b,a]));
        for invalid in [json!({"numerator":2,"denominator":4}),json!({"numerator":1,"denominator":0}),json!({"numerator":1,"denominator":2,"extra":false}),json!({"numerator":[],"denominator":2})]{
            assert!(run(&source,&json!([invalid]),limits(),&AtomicBool::new(false)).is_err());
        }
        Ok(())
    }
    #[test]
    fn exact_numeric_sums_preserve_integer_units_cancellation_and_directed_bounds()->Result<()>{
        let source=program(json!({"op":"numeric.sum","values":{"op":"input"}}));
        let sum=run(&source,&json!([1e20,1,-1e20]),limits(),&AtomicBool::new(false))?;
        assert_eq!(sum["value"],1.0);assert_eq!(sum["lowerBound"],sum["upperBound"]);
        let exact=run(&source,&json!([9007199254740993u64,-9007199254740992i64]),limits(),&AtomicBool::new(false))?;
        assert_eq!(exact["value"],1.0);assert_eq!(exact["exactCost"]["negative"],false);
        let negative=run(&source,&json!([-9007199254740993i64]),limits(),&AtomicBool::new(false))?;
        assert_eq!(negative["lowerBound"],-9007199254740994.0);assert_eq!(negative["upperBound"],-9007199254740992.0);
        assert_eq!(negative["exactCost"]["negative"],true);
        let subnormal=f64::from_bits(1);let tiny=run(&source,&json!([subnormal,subnormal,-subnormal]),limits(),&AtomicBool::new(false))?;
        assert_eq!(tiny["value"].as_f64(),Some(subnormal));assert_eq!(tiny["lowerBound"],tiny["upperBound"]);
        let zero=run(&source,&json!([]),limits(),&AtomicBool::new(false))?;assert_eq!(zero["value"],0.0);assert_eq!(zero["exactCost"]["negative"],false);
        for invalid in [json!([null]),json!(["1"]),json!([[1]])]{assert!(run(&source,&invalid,limits(),&AtomicBool::new(false)).is_err());}
        assert!(run(&source,&json!([f64::MAX,f64::MAX]),limits(),&AtomicBool::new(false)).is_err(),"finite display overflow must be explicit");Ok(())
    }
    #[test]
    fn exact_sum_comparison_is_order_independent_and_does_not_round_large_totals()->Result<()>{
        let source=program(json!({"op":"numeric.compare-sums","left":{"op":"input","path":"/left"},"right":{"op":"input","path":"/right"}}));
        for(left,right,order)in [
            (json!([1e20,1,-1e20]),json!([1]),0),
            (json!([9007199254740993u64]),json!([9007199254740992u64]),1),
            (json!([-9007199254740993i64]),json!([-9007199254740992i64]),-1),
            (json!([f64::MAX,f64::MAX]),json!([f64::MAX]),1),
            (json!([1.0,f64::from_bits(1),-1.0]),json!([]),1),
        ]{assert_eq!(run(&source,&json!({"left":left,"right":right}),limits(),&AtomicBool::new(false))?,order);}
        assert!(run(&source,&json!({"left":[1],"right":[]}),limits(),&AtomicBool::new(true)).is_err());
        let mut bounded=limits();bounded.work=200;assert!(run(&source,&json!({"left":[1],"right":[]}),bounded,&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]
    fn radial_norm_uses_a_finite_scaled_binary_kernel()->Result<()>{
        let norm=program(json!({"op":"arithmetic","operator":"hypot","args":[{"op":"input","path":"/x"},{"op":"input","path":"/y"}]}));
        for scale in [1.0,1e-220,1e220]{
            let answer=run(&norm,&json!({"x":3.*scale,"y":4.*scale}),limits(),&AtomicBool::new(false))?;
            assert!((numeric(&answer)?/scale-5.).abs()<1e-12);
        }
        let missing=program(json!({"op":"arithmetic","operator":"hypot","args":[{"op":"input"}]}));
        assert!(run(&missing,&json!(1),limits(),&AtomicBool::new(false)).is_err());
        assert!(run(&norm,&json!({"x":f64::MAX,"y":f64::MAX}),limits(),&AtomicBool::new(false)).is_err());
        Ok(())
    }
    #[test]
    fn inverse_angle_kernels_keep_radians_and_reject_undefined_domains()->Result<()>{
        let acos=program(json!({"op":"arithmetic","operator":"acos","args":[{"op":"input"}]}));
        assert_eq!(run(&acos,&json!(1),limits(),&AtomicBool::new(false))?,0.0);
        let right=run(&acos,&json!(0),limits(),&AtomicBool::new(false))?.as_f64().ok_or("angle")?;
        assert!((right-std::f64::consts::FRAC_PI_2).abs()<1e-14);
        assert!(run(&acos,&json!(1.001),limits(),&AtomicBool::new(false)).is_err());
        let angle=program(json!({"op":"arithmetic","operator":"atan2","args":[{"op":"input","path":"/y"},{"op":"input","path":"/x"}]}));
        assert_eq!(run(&angle,&json!({"y":0,"x":-1}),limits(),&AtomicBool::new(false))?.as_f64(),Some(std::f64::consts::PI));
        assert!(run(&angle,&json!({"y":0,"x":0}),limits(),&AtomicBool::new(false)).is_err());
        assert!(run(&angle,&json!({"y":1,"x":0}),limits(),&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn singular_condition_work_and_cancellation_gates_are_explicit()->Result<()>{
        let source=program(json!({"op":"linear.solve","matrix":{"op":"input","path":"/a"},"right":{"op":"input","path":"/b"}}));
        for input in [json!({"a":[[1.0,2.0],[2.0,4.0]],"b":[1.0,2.0]}),json!({"a":[[1.0,0.0],[0.0,1e-14]],"b":[1.0,1e-14]}),json!({"a":[[1.0,0.0]],"b":[1.0]})]{
            assert!(run(&source,&input,limits(),&AtomicBool::new(false)).is_err());
        }
        let input=json!({"a":[[1.0,0.0],[0.0,1.0]],"b":[1.0,2.0]});
        let mut small=limits();small.work=10;assert!(run(&source,&input,small,&AtomicBool::new(false)).is_err());
        assert!(run(&source,&input,limits(),&AtomicBool::new(true)).is_err());
        let mut permissive=source.clone();permissive["body"]["pivotTolerance"]=json!(1e-16);
        assert_eq!(run(&permissive,&json!({"a":[[1.0,0.0],[0.0,1e-14]],"b":[1.0,1e-14]}),limits(),&AtomicBool::new(false))?,json!([1.0,1.0]));Ok(())
    }
    #[test]
    fn repeated_indexing_borrows_the_admitted_source_without_copying_the_array()->Result<()>{
        let input=json!({"owned":(0..30000).collect::<Vec<_>>()});
        let source=program(json!({"op":"map","value":{"op":"range","start":{"op":"const","value":0},"end":{"op":"const","value":512}},
            "body":{"op":"at","value":{"op":"input","path":"/owned"},"key":{"op":"var","name":"item"}}}));
        let mut bounded=limits();bounded.work=200_000;
        assert_eq!(run(&source,&input,bounded.clone(),&AtomicBool::new(false))?,json!((0..512).collect::<Vec<_>>()));
        let mut invalid=source.clone();invalid["body"]["body"]["key"]=json!({"op":"const","value":30000});
        assert!(run(&invalid,&input,bounded.clone(),&AtomicBool::new(false)).is_err());
        let mut insufficient=bounded.clone();insufficient.memory_bytes=64<<10;
        assert!(run(&source,&input,insufficient,&AtomicBool::new(false)).is_err());
        assert!(run(&source,&input,bounded,&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn computed_pointer_is_scoped_to_the_evaluated_owned_value()->Result<()>{
        let source=program(json!({"op":"get","value":{"op":"input","path":"/owned"},"path":{"op":"input","path":"/pointer"}}));
        let input=json!({"owned":{"a/b":{"~key":27}},"pointer":"/a~1b/~0key","unrelated":"secret"});
        assert_eq!(run(&source,&input,limits(),&AtomicBool::new(false))?,27);
        assert!(run(&source,&json!({"owned":{},"pointer":"/unrelated","unrelated":1}),limits(),&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]
    fn aggregate_scope_copies_cannot_evade_memory_with_small_individual_values()->Result<()>{
        let range=json!({"op":"range","start":{"op":"const","value":0},"end":{"op":"const","value":5000}});
        let mut bounded=limits();bounded.memory_bytes=800_000;
        assert_eq!(run(&program(range.clone()),&Value::Null,bounded.clone(),&AtomicBool::new(false))?.as_array().map(Vec::len),Some(5000));
        let source=program(json!({"op":"let","bindings":[{"name":"a","value":range},{"name":"b","value":{"op":"var","name":"a"}},
            {"name":"c","value":{"op":"var","name":"a"}},{"name":"d","value":{"op":"var","name":"a"}},{"name":"e","value":{"op":"var","name":"a"}}],
            "body":{"op":"const","value":true}}));
        assert!(run(&source,&Value::Null,bounded,&AtomicBool::new(false)).unwrap_err().to_string().contains("memory"));Ok(())
    }
    #[test]
    fn nested_map_and_filter_preserve_enclosing_fold_accumulator()->Result<()>{
        let body=json!({"op":"fold","value":{"op":"input","path":"/rows"},
            "itemName":"row","initial":{"op":"const","value":[0,0]},
            "body":{"op":"map","value":{"op":"const","value":[0,1]},"itemName":"axis",
                "body":{"op":"integer","operator":"add","args":[
                    {"op":"at","value":{"op":"var","name":"acc"},"key":{"op":"var","name":"axis"}},
                    {"op":"at","value":{"op":"var","name":"row"},"key":{"op":"var","name":"axis"}}]}}});
        assert_eq!(run(&program(body),&json!({"rows":[[1,2],[4,8],[16,32]]}),limits(),&AtomicBool::new(false))?,json!([21,42]));
        let body=json!({"op":"fold","value":{"op":"input","path":"/thresholds"},
            "itemName":"threshold","initial":{"op":"const","value":[1,2,3,4]},
            "body":{"op":"filter","value":{"op":"var","name":"acc"},
                "body":{"op":"and","items":[
                    {"op":"compare","operator":"gt","numeric":"exact-real","args":[{"op":"var","name":"item"},{"op":"var","name":"threshold"}]},
                    {"op":"compare","operator":"gt","numeric":"exact-real","args":[{"op":"length","value":{"op":"var","name":"acc"}},{"op":"const","value":0}]}]}}});
        assert_eq!(run(&program(body),&json!({"thresholds":[1,2]}),limits(),&AtomicBool::new(false))?,json!([3,4]));
        let existing=program(json!({"op":"fold","value":{"op":"range","start":{"op":"const","value":0},"end":{"op":"const","value":5}},
            "itemName":"index","initial":{"op":"const","value":0},"body":{"op":"integer","operator":"add",
                "args":[{"op":"var","name":"acc"},{"op":"var","name":"index"}]}}));
        assert_eq!(run(&existing,&Value::Null,limits(),&AtomicBool::new(false))?,10);
        Ok(())
    }
    #[test]
    fn fold_releases_each_iteration_and_nested_call_receives_only_remaining_memory()->Result<()>{
        let source=program(json!({"op":"fold","value":{"op":"range","start":{"op":"const","value":0},"end":{"op":"const","value":10000}},
            "initial":{"op":"const","value":0},"body":{"op":"integer","operator":"add","args":[{"op":"var","name":"acc"},{"op":"var","name":"item"}]}}));
        let mut bounded=limits();bounded.memory_bytes=512_000;
        assert_eq!(run(&source,&Value::Null,bounded,&AtomicBool::new(false))?,49_995_000);
        let nested=program(json!({"op":"native.query","request":{"op":"input"}}));let input=json!({"namespace":"owned","revision":"pin"});
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(limits(),&cancel);let maximum=budget.limits.memory_bytes;
        let mut observed=None;let mut callback=|kind:u32,request:&Value,work:u64,memory:u64|->Result<(Value,u64)>{
            assert_eq!(kind,0);assert_eq!(request,&input);assert!(work>0);assert!(memory<maximum);observed=Some(memory);Ok((json!(7),1))};
        assert_eq!(execute(&nested,&input,&mut budget,&mut callback)?,7);drop(callback);assert!(observed.is_some());Ok(())
    }
    #[test]
    fn final_trace_is_part_of_output_budget_and_hash_protocol_is_unchanged()->Result<()>{
        let mut traced=program(json!({"op":"const","value":1}));traced["returnTrace"]=json!(true);
        let mut bounded=limits();bounded.output_bytes=1;
        assert!(run(&traced,&Value::Null,bounded,&AtomicBool::new(false)).is_err());
        let value=json!({"name":"e\u{301}","order":[3,2,1],"zero":-0.0});
        let source=program(json!({"op":"digest","domain":"owned-test","value":{"op":"input"}}));
        assert_eq!(run(&source,&value,limits(),&AtomicBool::new(false))?,operative::digest("owned-test",&value)?);
        assert_eq!(reduce_rational(0,u128::MAX)?.denominator,1);assert_eq!(reduce_rational(0,u128::MAX)?.numerator,0);Ok(())
    }

    #[test]fn exact_retained_motion_phase_survives_large_and_negative_clocks()->Result<()>{
        use contracts::Rational;
        let period=Rational::new(1,1)?;
        let large=Rational::new(9_007_199_254_740_993,4)?;
        assert_eq!(rational_fractional_ratio(large,period)?,0.25);
        assert_eq!(rational_fractional_ratio(Rational::new(-1,4)?,period)?,0.75);
        assert_eq!(rational_fractional_ratio(Rational::new(i64::MAX,1)?,period)?,0.0);
        let extreme=Rational::new(-1,u64::MAX)?;
        assert!(rational_fractional_ratio(extreme,period)?<1.);
        assert!(rational_fractional_ratio(large,Rational::new(-1,1)?).is_err());
        Ok(())
    }
    #[test]
    fn compact_numeric_repeat_materializes_exact_values_and_respects_grants()->Result<()>{
        let source=program(json!({"op":"numeric.repeat","value":{"op":"const","value":0.0},"count":{"op":"input","path":""}}));
        let cancel=AtomicBool::new(false);
        assert_eq!(run(&source,&json!(4),limits(),&cancel)?,json!([0.0,0.0,0.0,0.0]));
        let mut bounded=limits();bounded.work=100;assert!(run(&source,&json!(1000),bounded,&cancel).is_err());
        assert!(run(&source,&json!(-1),limits(),&cancel).is_err());
        Ok(())
    }
    #[test]
    fn exact_phase_is_callable_through_the_real_portable_expression_machine()->Result<()>{
        use contracts::Rational;
        let cancel=AtomicBool::new(false);
        let mut source=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "functions":{},"body":{"op":"rational","value":{"op":"input","path":"/clock"},
                "phasePeriod":{"op":"input","path":"/period"},"float":true}});
        let limits=||operative::Limits{work:10_000,read_bytes:0,output_bytes:4096,memory_bytes:1<<20,branches:100,depth:32};
        let inputs=json!({"clock":Rational::new(9_007_199_254_740_993,4)?,"period":Rational::new(1,1)?});
        assert_eq!(run(&source,&inputs,limits(),&cancel)?,json!(0.25));
        source["body"]["scale"]=json!({"op":"const","value":2});
        assert!(run(&source,&inputs,limits(),&cancel).is_err());
        Ok(())
    }
}
