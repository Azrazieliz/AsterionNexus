//! Open vocabulary retrieval over *actual acquired E08 query embeddings*.
//! The numerical vocabulary is the owner-confirmed canonical IDs, not a
//! fixed classifier output dimension. A prototype is retrieval evidence,
//! never an independently calibrated observation or an identity posterior.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::AtomicBool;
#[path="native_identity_metric.rs"]mod identity_metric;
#[path="native_identity_aperture.rs"]mod identity_aperture;
#[path="native_recognition_cache.rs"]mod fit_cache;
#[path="native_attribute_projection.rs"]mod attribute_projection;
#[path="native_attribute_aperture.rs"]mod attribute_aperture;
#[path="native_attribute_identity_transfer.rs"]mod attribute_identity_transfer;
#[path="native_ordinary_motifs.rs"]pub(crate) mod ordinary_motifs;
#[path="native_attribute_factor_transfer.rs"]mod attribute_factor_transfer;
#[path="native_scene_composition.rs"]mod scene_composition;
#[path="native_reviewed_association.rs"]mod reviewed_association;
#[path="native_reviewed_compound.rs"]mod reviewed_compound;
use sha2::{Digest,Sha256};

fn vector(v: &Value) -> Result<Vec<f64>> {
    let a = v.as_array().filter(|a| !a.is_empty()).ok_or("E_SHAPE: recognition embedding")?;
    a.iter().map(|x| x.as_f64().filter(|n| n.is_finite()).ok_or_else(|| "E_NUMERIC: recognition embedding".into())).collect()
}
fn normalize(v: &mut [f64]) -> bool {
    let scale = v.iter().fold(0.0f64, |a,x| a.max(x.abs()));
    if scale == 0.0 { return false; }
    let norm = v.iter().map(|x| (x / scale).powi(2)).sum::<f64>().sqrt();
    if !norm.is_finite() || norm == 0.0 { return false; }
    for x in v { *x = (*x / scale) / norm; }
    true
}
fn number(v: &Value) -> Result<usize> {
    Ok(usize::try_from(v.as_u64().ok_or("E_SHAPE: integer feature extent")?)?)
}
fn text(v: &Value) -> Result<&str> {
    v.as_str().filter(|s| !s.is_empty()).ok_or_else(|| "E_TYPE: concept evidence identifier".into())
}
fn sha(v: &Value) -> Result<&str> {
    let s = text(v)?;
    if s.len()!=64 || !s.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c)) {
        return Err("E_TYPE: source evidence digest".into());
    }
    Ok(s)
}
pub(super) fn qualification_group(row:&Value)->Result<&str>{
    let source=sha(&row["source"])?;
    if let Some(group)=row.get("qualificationGroup"){
        let group=sha(group)?;
        if group>source{return Err("E_EVIDENCE: reviewed source group is not its canonical minimum".into());}
        Ok(group)
    }else{Ok(source)}
}
fn scope(v: &Value) -> Result<&str> {
    let s=text(v)?;
    if !matches!(s,"subject"|"image"){return Err("E_SCOPE: concept observation scope".into());}
    Ok(s)
}

// Query features are [1, learned instance count, embedding channels], as
// emitted by the existing native E08 perception graph. Never substitute
// canonical attributes or the RGB statistics for the learned representation.
pub(crate) fn project(features:&Value,indices:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let shape=features["shape"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: E08 query features")?;
    let (n,d)=(number(&shape[1])?,number(&shape[2])?);
    if number(&shape[0])?!=1 || n==0 || d==0 {return Err("E_SHAPE: one actual E08 feature tensor".into());}
    let vals=features["values"].as_array().filter(|a|Some(a.len())==n.checked_mul(d)).ok_or("E_SHAPE: complete E08 query features")?;
    let indices=indices.as_array().filter(|a|!a.is_empty()).ok_or("E_EVIDENCE: exact nonempty observed regions")?;
    let bytes=(d as u64).checked_mul(16).ok_or("E_LIMIT: feature workspace")?;
    b.reserve(bytes)?;
    let mut seen=BTreeSet::new();let mut result=vec![0.0;d];
    for index in indices{
        let i=number(index)?;
        if i>=n||!seen.insert(i){return Err("E_SCOPE: invalid or repeated E08 region".into());}
        b.charge(d as u64,c)?;
        let mut row=vals[i*d..(i+1)*d].iter().map(|x|x.as_f64().filter(|n|n.is_finite())
            .ok_or("E_NUMERIC: actual E08 feature")).collect::<std::result::Result<Vec<_>,_>>()?;
        if !normalize(&mut row){b.release(bytes);return Ok(None);}
        for (sum,x) in result.iter_mut().zip(row){*sum+=x;}
    }
    let valid=normalize(&mut result);b.release(bytes);
    Ok(valid.then_some(result))
}

/// Add normalized *measured* region shape, source-code quantiles and
/// within-region texture to the learned query embedding. Presence flags
/// distinguish an occluded/unmeasured feature from an observed numeric zero.
/// The image scope remains a distinct feature space.
pub(crate) fn project_measured(features:&Value,indices:&Value,measurements:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let Some(mut learned)=project(features,indices,b,c)? else{return Ok(None)};
    let indices=indices.as_array().ok_or("E_SHAPE: observed regions")?;
    let rows=measurements.as_array().ok_or("E_SHAPE: native region measurements")?;
    const D:usize=44;
    let mut features=[0.;D];
    let mut present=[0u32;D/2];
    let mut add=|i:usize,v:&Value| {
        if let Some(n)=v.as_f64().filter(|n|n.is_finite()&&*n>=0.){
            // Bounded monotone transform also admits normalized boundary
            // lengths greater than one without giving them arbitrary weight.
            features[i*2]+=n/(1.+n);present[i]+=1;
        }
    };
    for index in indices{
        b.charge(D as u64,c)?;
        let row=rows.get(number(index)?).ok_or("E_SHAPE: current source region measures")?;
        if row.is_null(){continue;}
        let shape=&row["shape"];
        add(0,&shape["area"]);add(1,&shape["boundaryLength"]);
        add(2,&shape["covariance"][0][0]);add(3,&shape["covariance"][1][1]);
        if row["color"]["status"]=="observed-inferred"{
            for j in 0..5{
                let v=if j<3{&row["color"]["channels"][j]}else{&row["color"]["chromaticity"][j-3]};
                add(4+j*2,&v["median"]);add(5+j*2,&v["medianAbsoluteDeviation"]);
            }
        }
        let texture=&row["texture"];
        if texture["schema"]=="asterion.region-gradient/1"&&texture["samples"].as_u64().unwrap_or(0)>0{
            // The orientation histogram itself is an actual observed signal;
            // unseen textures stay absent, including a flat region's
            // undefined orientation distribution.
            for j in 0..8{add(14+j,&texture["orientations"][j]);}
        }
    }
    for i in 0..D/2{if present[i]>0{features[i*2]/=f64::from(present[i]);features[i*2+1]=1.;}}
    // Independent block normalization prevents the richer measured feature
    // dimension from drowning the learned visual representation.
    let _=normalize(&mut features);
    learned.extend(features);let _=normalize(&mut learned);Ok(Some(learned))
}

/// Unsupervised distribution learned from distinct original embeddings.
    /// No label is guessed from a file name or from a previous prediction.
pub(crate) fn population_model(population:&Value)->Result<Value>{
    let mut result=serde_json::Map::new();
    for(sc,stats)in population.as_object().into_iter().flatten(){
        if !matches!(sc.as_str(),"subject"|"image"){return Err("E_SCOPE: population feature scope".into());}
        let count=number(&stats["count"])?;
        if count<2{continue;}
        let sum=vector(&stats["sum"])?;let squares=vector(&stats["squares"])?;
        if sum.len()!=squares.len(){return Err("E_SHAPE: population moments".into());}
        let means=sum.iter().map(|n|n/count as f64).collect::<Vec<_>>();
        let variances=squares.iter().zip(&means).map(|(s,m)|(s/count as f64-m*m).max(0.0)).collect::<Vec<_>>();
        let peak=variances.iter().copied().fold(0.,f64::max);
        if !peak.is_finite()||peak==0.{continue;}
        // Shrink tiny/degenerate variances toward the observed scale. This
        // is numeric regularization, not a recognition confidence cutoff.
        let scales=variances.iter().map(|v|v.max(peak*0.01).sqrt()).collect::<Vec<_>>();
        result.insert(sc.clone(),json!({"means":means,"scales":scales,"distinctOriginals":count}));
    }
    Ok(Value::Object(result))
}
fn adapt(x:&mut [f64],model:&Value)->Result<bool>{
    if !normalize(x){return Ok(false);}
    if model.is_null(){return Ok(true);}
    let means=vector(&model["means"])?;let scales=vector(&model["scales"])?;
    if means.len()!=x.len()||scales.len()!=x.len()||scales.iter().any(|v|*v<=0.){
        return Err("E_SHAPE: exact learned population feature space".into());
    }
    let before=x.to_vec();
    for((v,m),s)in x.iter_mut().zip(means).zip(scales){*v=(*v-m)/s;}
    if !normalize(x){x.copy_from_slice(&before);}
    Ok(true)
}

// A single signed concept may have several distinct appearances: an elf's
// ears at different viewpoints, or the same species represented in very
// different art styles. Opposite directions in feature space must not
// cancel one another into an unusable global average. Keep independent
// angular modes; close observations update the same sufficient statistic,
// while genuinely different directions expand capacity on demand.
#[derive(Default)]
struct Mode {
    sum: Vec<f64>,
    direction: Vec<f64>,
    originals: u64,
}
impl Mode {
    fn new(observation:&[f64], weight:f64, b:&mut Budget)->Result<Self>{
        b.reserve((observation.len()as u64).checked_mul(16).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: concept mode")?)?;
        Ok(Self{sum:observation.iter().map(|v|v*weight).collect(),direction:observation.to_vec(),originals:1})
    }
    fn update(&mut self, observation:&[f64], weight:f64, b:&mut Budget,c:&AtomicBool)->Result<()> {
        b.charge(observation.len()as u64,c)?;
        for (sum,&v) in self.sum.iter_mut().zip(observation){*sum+=v*weight;}
        self.originals=self.originals.checked_add(1).ok_or("E_LIMIT: learned concept originals")?;
        self.direction.copy_from_slice(&self.sum);
        if !normalize(&mut self.direction){return Err("E_NUMERIC: coherent concept mode".into());}
        Ok(())
    }
}
fn retain_weighted_mode(modes:&mut Vec<Mode>,observation:&[f64],weight:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    // This is a geometric compression rule, not a recognition threshold.
    // No maximum number of modes is imposed. Merge only angularly coherent
    // inputs (within 45 degrees), and preserve the distinct modes otherwise.
    let mut best=None;
    for (i,mode) in modes.iter().enumerate(){
        b.charge(observation.len()as u64,c)?;
        let cosine=mode.direction.iter().zip(observation).map(|(x,y)|x*y).sum::<f64>();
        if best.is_none_or(|(_,score)|cosine>score){best=Some((i,cosine));}
    }
    if let Some((i,_))=best.filter(|(_,score)|*score>=std::f64::consts::FRAC_1_SQRT_2){
        modes[i].update(observation,weight,b,c)
    }else{
        modes.push(Mode::new(observation,weight,b)?);Ok(())
    }
}
fn retain_mode(modes:&mut Vec<Mode>,observation:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
    retain_weighted_mode(modes,observation,1.,b,c)
}
fn mode_rows(modes:Vec<Mode>)->Vec<Value>{
    modes.into_iter().map(|m|json!({"direction":m.direction,"distinctOriginals":m.originals})).collect()
}

#[derive(Default)]
struct Class {
    positive:Vec<f64>, negative:Vec<f64>, pos:BTreeSet<String>, neg:BTreeSet<String>,
    positive_modes:Vec<Mode>, negative_modes:Vec<Mode>,
}
pub(crate) fn fit(payload:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let edition=sha(&payload["edition"])?;
    // The host checks expected against the actual signed E08 revision.
    // Bind disposable reuse to that same producer cut, not only file bytes.
    let cache_scope=format!("{edition}/{}",payload["expected"].as_str().unwrap_or(""));
    let rows=payload["examples"].as_array().ok_or("E_TYPE: retained reviewed concept examples")?;
    let population=population_model(&payload["population"])?;
    let mut bank=BTreeMap::<(String,String),Class>::new();
    let mut dimensions=BTreeMap::<String,usize>::new();
    // An original contributes at most once per class and scope even if
    // several subjects were reviewed. Opposite labels on different subject
    // apertures are observations, not independent evaluation examples.
    let mut seen=BTreeMap::<(String,String,String,String),bool>::new();
    let mut grouped=BTreeMap::<(String,String,String,bool),(Vec<f64>,u64)>::new();
    let mut seen_held=0u64;let mut grouped_held=0u64;
    let mut aperture_hash=Sha256::new();
    let mut attribute_aperture_hashes=BTreeMap::<(String,String),Sha256>::new();
    let mut qualification_groups=BTreeMap::<String,String>::new();
    let mut transfer_eligible=BTreeMap::<(String,String),(String,bool)>::new();
    for row in rows{
        b.charge(1,c)?;
        let term=text(&row["term"])?;
        let sc=scope(&row["scope"])?;
        let source=sha(&row["source"])?;
        let group=qualification_group(row)?;
        if let Some(old)=qualification_groups.get(source){
            if old!=group{return Err("E_EVIDENCE: conflicting qualification groups of one exact original".into());}
        }else{
            b.reserve(256)?;qualification_groups.insert(source.to_owned(),group.to_owned());
        }
        let aperture=row["aperture"].as_str().filter(|v|!v.is_empty()).unwrap_or("sole-observation");
        let positive=row["positive"].as_bool().ok_or("E_TYPE: explicit owner observation")?;
        if sc=="subject"&&positive&&identity_metric::identity(term){
            let live=&row["identityTransferScope"];
            if live["schema"]=="nexus.e08-current-reviewed-character-scope/1"&&live["canonicalId"]==term&&
                live["ownerReviewedOnly"]==true&&live["canonicalWrite"]==false&&live["taxonomyNamespace"].as_str().is_some_and(|s|!s.is_empty()){
                let meaning=sha(&live["semanticDigest"])?;
                let linked=live["currentK01Linked"].as_bool().ok_or("E_EVIDENCE: current reviewed character association scope")?;
                let key=(term.to_owned(),source.to_owned());
                if !transfer_eligible.contains_key(&key){b.reserve(256)?;}
                if transfer_eligible.insert(key,(meaning.to_owned(),linked)).is_some_and(|v|v!=(meaning.to_owned(),linked)){
                    return Err("E_EVIDENCE: conflicting current canonical teaching scope".into());
                }
            }
        }
        let key=(sc.to_owned(),term.to_owned(),source.to_owned(),aperture.to_owned());
        if let Some(prior)=seen.get(&key){if *prior!=positive{
            return Err("E_EVIDENCE: conflicting exact-aperture concept supervision".into());
        }continue;}
        let extent=(sc.len()+term.len()+source.len()+aperture.len()+256) as u64;
        b.reserve(extent)?;seen_held=seen_held.checked_add(extent).ok_or("E_LIMIT: reviewed apertures")?;
        seen.insert(key,positive);
        let mut embedding=vector(&row["embedding"])?;
        if dimensions.get(sc).is_some_and(|d| *d!=embedding.len())||!normalize(&mut embedding){
            return Err("E_SHAPE: compatible nonzero recognition features".into());
        }
        let d=embedding.len();dimensions.insert(sc.to_owned(),d);b.charge(d as u64,c)?;
        if sc=="subject"&&positive&&identity_metric::identity(term){
            fit_cache::field(&mut aperture_hash,aperture);
            fit_cache::field(&mut aperture_hash,group);
            fit_cache::group(&mut aperture_hash,sc,term,source,true,1,&embedding);
        }else if !identity_metric::identity(term){
            let key=(sc.to_owned(),term.to_owned());
            if !attribute_aperture_hashes.contains_key(&key){b.reserve((sc.len()+term.len()+192)as u64)?;}
            let hash=attribute_aperture_hashes.entry(key).or_default();
            fit_cache::field(hash,aperture);fit_cache::field(hash,group);
            fit_cache::group(hash,sc,term,source,positive,1,&embedding);
        }
        // Several distinct apertures of one image can contain opposite
        // attributes. Keep them separately by class, and pool each exact
        // original's same-class contributions once before fitting.
        let group_key=(sc.to_owned(),term.to_owned(),source.to_owned(),positive);
        if !grouped.contains_key(&group_key){
            let extent=(d as u64).checked_mul(8).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: grouped concept features")?;
            b.reserve(extent)?;grouped_held=grouped_held.checked_add(extent).ok_or("E_LIMIT: grouped concept features")?;
        }
        let (sum,count)=grouped.entry(group_key).or_insert_with(||(vec![0.;d],0));
        for(x,y)in sum.iter_mut().zip(embedding){*x+=y;}
        *count=count.checked_add(1).ok_or("E_LIMIT: concept group samples")?;
    }
    for group in qualification_groups.values(){
        if qualification_groups.get(group).is_some_and(|parent|parent!=group){
            return Err("E_EVIDENCE: non-canonical reviewed source group mapping".into());
        }
    }
    drop(seen);b.release(seen_held);
    let mut class_hashes=BTreeMap::<(String,String),Sha256>::new();
    let mut identity_hash=Sha256::new();
    for ((sc,term,source,positive),(embedding,count)) in &mut grouped{
        b.charge(embedding.len()as u64,c)?;
        if !normalize(embedding){*count=0;continue;}
        let key=(sc.clone(),term.clone());
        if !class_hashes.contains_key(&key){b.reserve((sc.len()+term.len()+192)as u64)?;}
        let group=qualification_groups.get(source).ok_or("E_INTEGRITY: missing reviewed source group")?;
        let hash=class_hashes.entry(key).or_default();
        fit_cache::group(hash,sc,term,source,*positive,*count,embedding);
        fit_cache::field(hash,group);
        if sc=="subject"&&*positive&&identity_metric::identity(term){
            fit_cache::group(&mut identity_hash,sc,term,source,true,*count,embedding);
            fit_cache::field(&mut identity_hash,group);
        }
    }
    fit_cache::wire(&mut identity_hash,&population["subject"],b,c)?;
    fit_cache::field(&mut identity_hash,"reviewed-aperture-priority/v5-unseen-identity-transfer");
    for ((id,source),(meaning,linked)) in &transfer_eligible{
        b.charge(1,c)?;fit_cache::field(&mut identity_hash,id);fit_cache::field(&mut identity_hash,source);
        fit_cache::field(&mut identity_hash,meaning);fit_cache::field(&mut identity_hash,if *linked{"linked-k01"}else{"unassociated"});
    }
    fit_cache::field(&mut identity_hash,&fit_cache::finish(aperture_hash));
    let identity_digest=fit_cache::finish(identity_hash);
    for (key,hash) in attribute_aperture_hashes {
        fit_cache::field(class_hashes.entry(key).or_default(),&fit_cache::finish(hash));
    }
    let digests=class_hashes.into_iter().map(|(key,mut h)|{
        fit_cache::field(&mut h,"attribute-projection-and-apertures/v5-image-nonlinear");
        if key.0=="subject"&&identity_metric::identity(&key.1){fit_cache::field(&mut h,"identity-reviewed-contrast/v2-balanced");}
        (key,fit_cache::finish(h))
    }).collect::<BTreeMap<_,_>>();
    let prior=&payload["fitReuse"];
    let prior_model=&prior["model"];
    let prior_cache=&prior["cache"];
    let prior_ok=prior_model["edition"]==edition&&prior_model["schema"]=="asterion.e08-concept-retrieval/1"&&
        prior_model["canonicalWrite"]==false&&prior_cache["schema"]=="asterion.e08-fit-reuse/1";
    let mut reused=BTreeMap::<(String,String),Value>::new();
    if prior_ok{
        for row in prior_model["concepts"].as_array().into_iter().flatten(){
            let (Some(sc),Some(term))=(row["scope"].as_str(),row["term"].as_str())else{continue;};
            let key=(sc.to_owned(),term.to_owned());
            if prior["retryIdentity"]==true&&(row["attributeProjectionState"]=="resource-pending"||row["attributeApertureState"]=="resource-pending"||row["identityContrastState"]=="resource-pending"){continue;}
            let Some(digest)=digests.get(&key)else{continue;};
            let bytes=crate::native_program::value_bytes(row,b.max_bytes.saturating_sub(b.live_bytes),0);
            let Ok(bytes)=bytes else{continue;};
            if bytes>b.max_bytes.saturating_sub(b.live_bytes){continue;}
            let mut verify=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work)/4);
            let accepted=fit_cache::valid(&cache_scope,&format!("class/{sc}/{term}"),digest,row,&prior_cache["classes"][sc][term],&mut verify,c);
            b.charge(verify.work,c)?;
            if matches!(accepted,Ok(true)){
                b.reserve(bytes)?;reused.insert(key,row.clone());
            }else if let Err(e)=accepted{if !e.to_string().starts_with("E_BUDGET"){return Err(e);}}
        }
    }
    // One linked original group has one vote per polarity and class. Keep
    // all distinct visual modes, but repeated re-encodings/correlated
    // versions must not outweigh a different independent depiction.
    let mut group_counts=BTreeMap::<(&str,&str,&str,bool),u64>::new();
    for ((sc,term,source,positive),(_,count)) in &grouped{
        if *count==0{continue;}
        b.charge(1,c)?;
        let group=qualification_groups[source].as_str();
        let key=(sc.as_str(),term.as_str(),group,*positive);
        if !group_counts.contains_key(&key){b.reserve(128)?;}
        let count=group_counts.entry(key).or_default();
        *count=count.checked_add(1).ok_or("E_LIMIT: correlated concept sources")?;
    }
    for ((sc,term,source,positive),(embedding,count)) in &grouped{
        if *count==0||reused.contains_key(&(sc.clone(),term.clone())){continue;}
        let class=bank.entry((sc.clone(),term.clone())).or_default();
        let(sum,sources,modes)=if *positive{(&mut class.positive,&mut class.pos,&mut class.positive_modes)}
            else{(&mut class.negative,&mut class.neg,&mut class.negative_modes)};
        let group=qualification_groups[source].as_str();
        let weight=1.0/group_counts[&(sc.as_str(),term.as_str(),group,*positive)]as f64;
        retain_weighted_mode(modes,embedding,weight,b,c)?;
        if sum.is_empty(){b.reserve((embedding.len() as u64).checked_mul(8).ok_or("E_LIMIT: concept weights")?)?;sum.resize(embedding.len(),0.0);}
        for(s,x)in sum.iter_mut().zip(embedding.iter()){*s+=x*weight;}
        b.reserve((source.len()+256) as u64)?;sources.insert(source.clone());
    }
    let group_count_bytes=(group_counts.len()as u64).checked_mul(128).ok_or("E_LIMIT: correlated concept groups")?;
    drop(group_counts);b.release(group_count_bytes);
    // Borrow actual normalized original groups; do not duplicate every
    // embedding just to evaluate a possible specialized retrieval metric.
    // The established concept bank is already fitted. The optional
    // qualification uses the remaining real grant and cannot invalidate it
    // merely because the reviewed identity roster has grown.
    let mut metric_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let mut identity_reused=false;
    let identity_result=(||->Result<Value>{
        let old=&prior_model["identityMetric"];
        if prior_ok&&prior["retryIdentity"]!=true&&old["state"]!="identity-metric-resource-pending"&&
            old["descriptor"]["state"]!="descriptor-resource-pending"&&old["apertureMetric"]["state"]!="aperture-resource-pending"&&old["viewInterpolation"]["state"]!="interpolation-resource-pending"&&
            old["identityTransferMetric"]["state"]!="identity-transfer-resource-pending"{
            let mut verify=Budget::new(metric_budget.max_bytes.saturating_sub(metric_budget.live_bytes),metric_budget.max_work.saturating_sub(metric_budget.work)/4);
            let accepted=fit_cache::valid(&cache_scope,"identity",&identity_digest,old,&prior_cache["identity"],&mut verify,c);
            metric_budget.charge(verify.work,c)?;
            if matches!(accepted,Ok(true)){
                if let Ok(bytes)=crate::native_program::value_bytes(old,metric_budget.max_bytes.saturating_sub(metric_budget.live_bytes),0){
                    metric_budget.reserve(bytes)?;identity_reused=true;return Ok(old.clone());
                }
            }else if let Err(e)=accepted{if !e.to_string().starts_with("E_BUDGET"){return Err(e);}}
        }
        let mut samples=Vec::new();let mut transfer_samples=Vec::new();let mut linked_transfer_sources=BTreeSet::new();
        for ((sc,term,source,positive),(embedding,count)) in &grouped{
            metric_budget.charge(1,c)?;
            if sc=="subject"&&*positive&&*count>0&&identity_metric::identity(term){
                metric_budget.reserve(128)?;
                let group=qualification_groups.get(source).ok_or("E_INTEGRITY: missing reviewed source group")?;
                samples.push(identity_metric::Sample{identity:term,source:group,embedding});
                if let Some((_,linked))=transfer_eligible.get(&(term.clone(),source.clone())){
                    metric_budget.reserve(128)?;
                    transfer_samples.push(identity_metric::Sample{identity:term,source:group,embedding});
                    if *linked{linked_transfer_sources.insert(group);}
                }
            }
        }
        let mut metric=identity_metric::fit(&samples,&population["subject"],&mut metric_budget,c)?;
        let extent=crate::native_program::value_bytes(&metric,metric_budget.max_bytes.saturating_sub(metric_budget.live_bytes),0);
        let aperture=if let Ok(bytes)=extent{
            let mut independent=Budget::new(metric_budget.max_bytes.saturating_sub(metric_budget.live_bytes).saturating_sub(bytes),
                metric_budget.max_work.saturating_sub(metric_budget.work));
            let result=identity_aperture::fit(rows,&population["subject"],&mut independent,c);
            metric_budget.charge(independent.work,c)?;
            match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>
                json!({"state":"aperture-resource-pending","canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}),Err(e)=>return Err(e)}
        }else{json!({"state":"aperture-resource-pending","canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false})};
        metric["apertureMetric"]=aperture;
        let extent=crate::native_program::value_bytes(&metric,metric_budget.max_bytes.saturating_sub(metric_budget.live_bytes),0);
        let transfer=if let Ok(bytes)=extent{
            let mut independent=Budget::new(metric_budget.max_bytes.saturating_sub(metric_budget.live_bytes).saturating_sub(bytes),
                metric_budget.max_work.saturating_sub(metric_budget.work));
            let result=identity_metric::fit_identity_transfer(&transfer_samples,&mut independent,c);
            metric_budget.charge(independent.work,c)?;
            match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>
                json!({"state":"identity-transfer-resource-pending","canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}),Err(e)=>return Err(e)}
        }else{json!({"state":"identity-transfer-resource-pending","canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false})};
        let mut transfer=transfer;
        if transfer.is_object(){transfer["ownerReviewedCurrentK07Only"]=json!(true);transfer["currentK01LinkedSourceGroups"]=json!(linked_transfer_sources.len());}
        metric["identityTransferMetric"]=transfer;
        Ok(metric)
    })();
    b.charge(metric_budget.work,c)?;
    let identity_metric=match identity_result{
        Ok(value)=>value,
        Err(error) if error.to_string().starts_with("E_BUDGET")=>json!({"state":"identity-metric-resource-pending",
            "canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}),
        Err(error)=>return Err(error),
    };
    // Evaluate additional attribute directions on exact explicit source groups.
    // Keep this separate from identity probability/calibration and preserve
    // the existing bank when the independent branch cannot be qualified.
    let mut projections=BTreeMap::new();
    let mut projection_pending=BTreeSet::new();
    let mut all_remaining_pending=false;
    let mut current:Option<(&str,&str)>=None;
    let mut samples=Vec::new();
    let mut projection_held=0u64;
    let mut work_remaining=b.max_work.saturating_sub(b.work);
    for ((sc,term,source,positive),(embedding,count)) in &grouped{
        let key=(sc.as_str(),term.as_str());
        if current!=Some(key){
            if let Some((scope,term))=current.take(){
                let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),work_remaining);
                let result=attribute_projection::fit(&samples,&mut sub,c);
                b.charge(sub.work,c)?;work_remaining=work_remaining.saturating_sub(sub.work);
                match result{
                    Ok(v) if !v.is_null()=>{
                        if let Ok(extent)=crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0){
                            if b.reserve(extent).is_ok(){projections.insert((scope.to_owned(),term.to_owned()),v);}
                            else{projection_pending.insert((scope.to_owned(),term.to_owned()));}
                        }else{projection_pending.insert((scope.to_owned(),term.to_owned()));}
                    },
                    Ok(_)=>{},
                    Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>{projection_pending.insert((scope.to_owned(),term.to_owned()));},
                    Err(e)=>return Err(e),
                }
                samples.clear();b.release(projection_held);projection_held=0;
            }
        }
        let identity=identity_metric::identity(term);
        // CH-specific contrast learns only actual owner-reviewed positive
        // and negative originals. Positive-only identity retrieval retains
        // its established independent ranking and incurs no extra fitting.
        let eligible_identity=identity&&sc=="subject"&&bank.get(&(sc.clone(),term.clone()))
            .is_some_and(|class|class.pos.len()>=2&&class.neg.len()>=2);
        if *count==0||(identity&&!eligible_identity)||reused.contains_key(&(sc.clone(),term.clone())){continue;}
        current=Some(key);
        if b.reserve(128).is_err(){samples.clear();b.release(projection_held);projection_held=0;current=None;all_remaining_pending=true;break;}
        projection_held+=128;samples.push(attribute_projection::Sample{source:qualification_groups.get(source).ok_or("E_INTEGRITY: missing reviewed source group")?,positive:*positive,embedding});
    }
    if let Some((sc,term))=current{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),work_remaining);
        let result=attribute_projection::fit(&samples,&mut sub,c);b.charge(sub.work,c)?;
        match result{
            Ok(v) if !v.is_null()=>{
                if let Ok(extent)=crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0){
                    if b.reserve(extent).is_ok(){projections.insert((sc.to_owned(),term.to_owned()),v);}
                    else{projection_pending.insert((sc.to_owned(),term.to_owned()));}
                }else{projection_pending.insert((sc.to_owned(),term.to_owned()));}
            },
            Ok(_)=>{},
            Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>{projection_pending.insert((sc.to_owned(),term.to_owned()));},
            Err(e)=>return Err(e),
        }
    }
    drop(samples);b.release(projection_held);
    drop(grouped);b.release(grouped_held);
    // Keep distinct reviewed apertures beyond the averaged original bank.
    // Index only references into the existing authorized rows, never copy
    // all embeddings. A pending optional fit preserves existing retrieval.
    let mut aperture_classes=BTreeMap::<(&str,&str),Vec<&Value>>::new();
    let mut aperture_held=0u64;let mut aperture_pending=BTreeSet::new();
    let mut aperture_index_pending=false;
    for row in rows{
        let sc=scope(&row["scope"])?;
        let term=text(&row["term"])?;
        if identity_metric::identity(term)||reused.contains_key(&(sc.into(),term.into())){continue;}
        if b.reserve(128).is_err(){aperture_classes.clear();b.release(aperture_held);aperture_held=0;aperture_index_pending=true;break;}
        aperture_held+=128;aperture_classes.entry((sc,term)).or_default().push(row);
    }
    let mut apertures=BTreeMap::new();
    for ((sc,term),source_rows) in aperture_classes{
        let key=(sc.to_owned(),term.to_owned());
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=attribute_aperture::fit(&source_rows,&population[sc],projections.get(&key).unwrap_or(&Value::Null),&mut sub,c);
        b.charge(sub.work,c)?;
        match result{
            Ok(mut value) if !value.is_null()=>{
                let sources=source_rows.iter().map(|row|sha(&row["source"])).collect::<Result<BTreeSet<_>>>()?;
                value["reviewedExactSources"]=json!(sources);
                if let Ok(extent)=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0){
                    if b.reserve(extent).is_ok(){
                        bank.entry(key.clone()).or_default();
                        apertures.insert(key,value);
                    }else{aperture_pending.insert(key);}
                }else{aperture_pending.insert(key);}
            },
            Ok(_)=>{},
            Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>{aperture_pending.insert(key);},
            Err(e)=>return Err(e),
        }
    }
    b.release(aperture_held);
    for key in &aperture_pending{bank.entry(key.clone()).or_default();}
    if aperture_index_pending {
        for key in digests.keys().filter(|(sc,term)|sc=="subject"&&!identity_metric::identity(term)){
            if !reused.contains_key(key){bank.entry(key.clone()).or_default();}
        }
    }
    let reused_count=reused.len();
    let mut models=reused;
    for ((sc,term),mut class)in bank{
        // A meaningful discriminative prototype needs both observations and
        // counterexamples. Retain one-sided support, but do not infer absence.
        let positive=if normalize(&mut class.positive){json!(class.positive)}else{Value::Null};
        let negative=if normalize(&mut class.negative){json!(class.negative)}else{Value::Null};
        let mut row=json!({"scope":sc,"term":term,"positive":positive,"negative":negative,
            "positiveSources":class.pos,"negativeSources":class.neg,
            "positiveModes":mode_rows(class.positive_modes),"negativeModes":mode_rows(class.negative_modes)});
        let identity=sc=="subject"&&identity_metric::identity(&term);
        if let Some(projection)=projections.remove(&(sc.clone(),term.clone())){
            if identity{
                let groups=["positiveSources","negativeSources"].into_iter().flat_map(|key|row[key].as_array().into_iter().flatten())
                    .filter_map(|source|source.as_str().and_then(|s|qualification_groups.get(s))).collect::<BTreeSet<_>>();
                row["identityContrast"]=projection;
                row["identityContrastReviewedGroups"]=json!(groups);
            }else{row["attributeProjection"]=projection;}
        }else if all_remaining_pending||projection_pending.contains(&(sc.clone(),term.clone())){
            if !identity_metric::identity(&term){row["attributeProjectionState"]=json!("resource-pending");}
            else if identity&&row["positiveSources"].as_array().is_some_and(|v|v.len()>=2)&&row["negativeSources"].as_array().is_some_and(|v|v.len()>=2){row["identityContrastState"]=json!("resource-pending");}
        }
        if let Some(aperture)=apertures.remove(&(sc.clone(),term.clone())){row["attributeAperture"]=aperture;}
        else if !identity_metric::identity(&term)&&(aperture_index_pending||aperture_pending.contains(&(sc.clone(),term.clone()))){
            row["attributeApertureState"]=json!("resource-pending");
        }
        models.insert((sc,term),row);
    }
    // Retain only source group aliases relevant to actually qualified
    // identity contrast. A disjoint held original cannot become production
    // evidence merely because the same reviewed work has another locator.
    let contrast_groups=if models.values().any(|row|row["identityContrast"].is_object()){
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=(||->Result<Value>{
            let mut used=BTreeSet::new();
            for row in models.values(){
                for group in row["identityContrastReviewedGroups"].as_array().into_iter().flatten(){
                    sub.charge(1,c)?;let group=text(group)?;
                    if used.insert(group){sub.reserve(192)?;}
                }
            }
            let mut groups=serde_json::Map::new();
            for (source,group)in &qualification_groups{
                sub.charge(1,c)?;
                if used.contains(group.as_str()){sub.reserve(256)?;groups.insert(source.clone(),json!(group));}
            }
            Ok(Value::Object(groups))
        })();b.charge(sub.work,c)?;
        match result{
            Ok(v)=>{let extent=crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0);
                if let Ok(bytes)=extent{if b.reserve(bytes).is_ok(){Some(v)}else{None}}else{None}},
            Err(e) if e.to_string().starts_with("E_BUDGET")=>None,Err(e)=>return Err(e),
        }
    }else{Some(json!({}))};
    let contrast_groups=match contrast_groups{
        Some(value)=>value,
        None=>{
            for row in models.values_mut().filter(|row|row["identityContrast"].is_object()){
                row.as_object_mut().unwrap().remove("identityContrast");
                row.as_object_mut().unwrap().remove("identityContrastReviewedGroups");
                row["identityContrastState"]=json!("resource-pending");
            }
            json!({})
        }
    };
    // Disposable cache state is not a production model, confidence
    // estimate or signed file. The Android host strips this field before
    // invoking any actual recognition operation.
    let mut cache=json!({"schema":"asterion.e08-fit-reuse/1","classes":{},"reusedClasses":reused_count,
        "refittedClasses":models.len()-reused_count,"identityReused":identity_reused});
    let mut seal_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let sealing=(||->Result<()>{
        for ((sc,term),row) in &models{
            let digest=digests.get(&(sc.clone(),term.clone())).ok_or("E_INTEGRITY: fitted class source group")?;
            if cache["classes"].get(sc).is_none(){cache["classes"][sc]=json!({});}
            seal_budget.reserve((sc.len()+term.len()+256)as u64)?;
            cache["classes"][sc][term]=fit_cache::receipt(&cache_scope,&format!("class/{sc}/{term}"),digest,row,&mut seal_budget,c)?;
        }
        cache["identity"]=fit_cache::receipt(&cache_scope,"identity",&identity_digest,&identity_metric,&mut seal_budget,c)?;
        Ok(())
    })();
    b.charge(seal_budget.work,c)?;
    if let Err(e)=sealing{
        if e.to_string().starts_with("E_BUDGET"){cache["state"]=json!("partial-cache-resource-pending");}
        else{return Err(e);}
    }
    let mut transfer_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let transfer=attribute_identity_transfer::fit(rows,&mut transfer_budget,c);b.charge(transfer_budget.work,c)?;
    let (attribute_identity_transfer,transfer_pending)=match transfer{
        Ok(value)=>{let extent=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0);
            match extent{Ok(bytes) if b.reserve(bytes).is_ok()=>(value,false),_=>(json!({}),true)}},
        Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let mut association_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let associations=reviewed_association::fit(rows,&mut association_budget,c);b.charge(association_budget.work,c)?;
    let (associations,association_pending)=match associations{
        Ok(v)=>(v,false),Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let mut cue_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let cues=reviewed_association::fit_attributes(rows,&mut cue_budget,c);b.charge(cue_budget.work,c)?;
    let (attribute_associations,attribute_association_pending)=match cues{
        Ok(v)=>(v,false),Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let mut image_cue_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let image_cues=reviewed_association::fit_image_attributes(rows,&mut image_cue_budget,c);b.charge(image_cue_budget.work,c)?;
    let (image_associations,image_association_pending)=match image_cues{
        Ok(v)=>(v,false),Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let mut compound_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let compound=reviewed_compound::fit(rows,&mut compound_budget,c);b.charge(compound_budget.work,c)?;
    let (compound,compound_pending)=match compound{
        Ok(v)=>(v,false),Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let mut factorial_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let factorial=attribute_factor_transfer::fit(rows,&mut factorial_budget,c);b.charge(factorial_budget.work,c)?;
    let (factorial_transfer,factorial_pending)=match factorial{
        Ok(value)=>{let extent=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0);
            match extent{Ok(bytes) if b.reserve(bytes).is_ok()=>(value,false),_=>(json!({}),true)}},
        Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let mut scene_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let scene=scene_composition::fit(rows,&mut scene_budget,c);b.charge(scene_budget.work,c)?;
    let (scene_composition,scene_pending)=match scene{
        Ok(value)=>{let extent=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0);
            match extent{Ok(bytes) if b.reserve(bytes).is_ok()=>(value,false),_=>(json!({}),true)}},
        Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>(json!({}),true),
        Err(e)=>return Err(e),
    };
    let attribute_pending=models.values().any(|row|row["attributeProjectionState"]=="resource-pending"||row["attributeApertureState"]=="resource-pending"||row["identityContrastState"]=="resource-pending");
    let mut source_aliases=serde_json::Map::new();
    for (source,group) in &qualification_groups{
        b.charge(1,c)?;
        if source!=group{b.reserve(256)?;source_aliases.insert(source.clone(),json!(group));}
    }
    Ok(json!({"schema":"asterion.e08-concept-retrieval/1","edition":edition,"dimensions":dimensions,
        "reviewSourceGroupAliases":source_aliases,
        "identityContrastSourceGroups":contrast_groups,
        "qualificationGrouping":"exact-original-or-linked-reviewed-source-location/1",
        "attributeProjectionPending":attribute_pending,"associationPending":association_pending||attribute_association_pending||image_association_pending||compound_pending||transfer_pending||factorial_pending||scene_pending,"sceneComposition":scene_composition,"factorialAttributeTransfer":factorial_transfer,"identityDisjointAttributeTransfer":attribute_identity_transfer,"reviewedCompoundIdentityAssociations":compound,"reviewedImageAttributeAssociations":image_associations,"reviewedAssociations":associations,"reviewedAttributeAssociations":attribute_associations,"concepts":models.into_values().collect::<Vec<_>>(),"population":population,"representation":"adaptive-angular-modes/1","identityMetric":identity_metric,
        "calibrated":false,"canonicalWrite":false,"fitReuseCache":cache}))
}
fn similarity(a:&[f64],v:&Value,population:&Value,weights:Option<&[f64]>)->Result<Option<f64>>{
    if v.is_null(){return Ok(None);}
    let mut v=vector(v)?;
    if a.len()!=v.len(){return Err("E_SHAPE: concept prototype extent".into());}
    let valid=if let Some(w)=weights{identity_metric::weighted(&mut v,w)?}else{adapt(&mut v,population)?};
    if !valid{return Err("E_SHAPE: concept prototype extent".into());}
    Ok(Some(a.iter().zip(v).map(|(x,y)|x*y).sum::<f64>().clamp(-1.0,1.0)))
}
// Compare nearest coherent positive and negative modes, not the global
// mean of mutually dissimilar examples. Legacy models without modes retain
// exactly their previous interpretation. Scores are still uncalibrated
// proposals, not evidence for automatic exclusion or canonical decisions.
fn mode_similarity(x:&[f64],row:&Value,sign:&str,population:&Value,weights:Option<&[f64]>,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let key=if sign=="positive"{"positiveModes"}else{"negativeModes"};
    if let Some(modes)=row.get(key){
        let modes=modes.as_array().ok_or("E_TYPE: learned concept modes")?;
        let source_key=if sign=="positive"{"positiveSources"}else{"negativeSources"};
        let expected=row[source_key].as_array().ok_or("E_TYPE: reviewed concept sources")?.len()as u64;
        let mut count=0u64;let mut best=None;
        for mode in modes{
            b.charge(x.len()as u64,c)?;
            let originals=mode["distinctOriginals"].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: independent originals in concept mode")?;
            count=count.checked_add(originals).ok_or("E_LIMIT: reviewed concept originals")?;
            let score=similarity(x,&mode["direction"],population,weights)?.ok_or("E_EVIDENCE: missing concept mode direction")?;
            if best.is_none_or(|v|score>v){best=Some(score);}
        }
        // Every independent source belongs to one mode, including classes
        // whose global mean cancels to zero.
        if count!=expected{return Err("E_INTEGRITY: concept mode coverage differs from retained originals".into());}
        return Ok(best);
    }
    similarity(x,&row[sign],population,weights)
}
pub(crate) fn predict(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    predict_with_model(q,&q["model"],None,b,c)
}
/// Build a disposable exact source-aware roster once per source and scope.
/// A query region does not change which reviewed originals were already
/// learned. Every retained numerical candidate remains in its original order.
struct QueryRoster<'a>{
    eligible:Vec<&'a Value>,
    terms:BTreeSet<&'a str>,
}
fn query_roster<'a>(model:&'a Value,sc:&str,source:&str,b:&mut Budget,c:&AtomicBool)->Result<QueryRoster<'a>>{
    let mut eligible=Vec::new();let mut terms=BTreeSet::new();
    for row in model["concepts"].as_array().ok_or("E_TYPE: learned concepts")?{
        b.charge(1,c)?;
        if row["scope"]!=sc{continue;}
        // This scan is exact and includes all associated source aliases.
        for key in ["positiveSources","negativeSources"]{
            b.charge(row[key].as_array().map_or(0,|v|v.len()as u64),c)?;
        }
        b.charge(row["attributeAperture"]["reviewedExactSources"].as_array().map_or(0,|v|v.len()as u64),c)?;
        if familiar_class(model,row,source)||
            row["attributeAperture"]["reviewedExactSources"].as_array().is_some_and(|v|v.iter().any(|s|s.as_str()==Some(source))){continue;}
        let term=text(&row["term"])?;
        b.reserve(128+term.len()as u64)?;
        eligible.push(row);terms.insert(term);
    }
    Ok(QueryRoster{eligible,terms})
}
/// One immutable exact producer/model crosses the native boundary once.
/// Queries share the exact source-aware roster; no cross-region evidence
/// pooling or transfer of a regional comparison score.
pub(crate) fn predict_batch(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=q["queries"].as_array().ok_or("E_TYPE: separate reviewed region queries")?;
    let model=&q["model"];let edition=sha(&q["edition"])?;let source=sha(&q["source"])?;
    let mut rosters=BTreeMap::<&str,QueryRoster<'_>>::new();
    let mut attempted=BTreeSet::new();
    let mut result=Vec::new();
    for row in rows{
        b.charge(1,c)?;
        let sc=scope(&row["scope"])?;
        if attempted.insert(sc){
            // Optional preparation uses only real remaining workspace.
            // If unavailable, preserve the streaming exact per-query route.
            let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
            let prepared=query_roster(model,sc,source,&mut sub,c);b.charge(sub.work,c)?;
            match prepared{
                Ok(roster)=>{b.reserve(sub.live_bytes)?;rosters.insert(sc,roster);},
                Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>{},
                Err(e)=>return Err(e),
            }
        }
        let query=json!({"edition":edition,"source":source,"scope":row["scope"],"embedding":row["embedding"],"imageRegions":row["imageRegions"]});
        let proposals=predict_with_model(&query,model,rosters.get(sc),b,c)?;
        b.reserve(crate::native_program::value_bytes(&proposals,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        result.push(proposals);
    }
    Ok(json!(result))
}
/// Ordinary signed capture projects each actual region independently and
/// shares only source membership. No tensor/model clones per region.
pub(crate) fn predict_projected_regions(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let model=&input["model"];let edition=sha(&model["edition"])?;let source=sha(&input["source"])?;
    let groups=input["regionGroups"].as_array().ok_or("E_TYPE: separate actual region groups")?;
    let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
    let prepared=query_roster(model,"subject",source,&mut sub,c);b.charge(sub.work,c)?;
    let prepared=match prepared{
        Ok(v)=>{b.reserve(sub.live_bytes)?;Some(v)},
        Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>None,
        Err(e)=>return Err(e),
    };
    let mut result=Vec::new();
    for group in groups{
        let value=b.with_live_scope(|b|{
            let Some(features)=project_measured(&input["features"],group,&input["measurements"],b,c)? else{return Ok(json!([]));};
            predict_with_model(&json!({"edition":edition,"scope":"subject","source":source,"embedding":features}),model,prepared.as_ref(),b,c)
        })?;
        b.reserve(crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        result.push(value);
    }
    Ok(json!(result))
}
fn familiar_class(model:&Value,row:&Value,source:&str)->bool{
    let aliases=&model["reviewSourceGroupAliases"];
    let group=aliases[source].as_str().unwrap_or(source);
    ["positiveSources","negativeSources"].into_iter().any(|key|
        row[key].as_array().is_some_and(|sources|sources.iter().filter_map(Value::as_str).any(|prior|
            prior==source||aliases[prior].as_str().unwrap_or(prior)==group)))
}
fn predict_with_model(q:&Value,model:&Value,prepared:Option<&QueryRoster<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let edition=sha(&q["edition"])?;let sc=scope(&q["scope"])?;let source=sha(&q["source"])?;
    if model["schema"]!="asterion.e08-concept-retrieval/1"||model["edition"]!=edition||model["calibrated"]!=false||
        model["canonicalWrite"]!=false{return Err("E_STALE: exact E08 feature producer required".into());}
    let raw=vector(&q["embedding"])?;
    let scene_query=if sc=="image"&&model["sceneComposition"].as_object().is_some_and(|v|!v.is_empty()){
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=scene_composition::query(&q["imageRegions"],&mut sub,c);b.charge(sub.work,c)?;
        match result{
            Ok(v)=>{if let Some(x)=&v{b.reserve(x.len() as u64*8)?;}v},
            Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>None,Err(e)=>return Err(e)
        }
    }else{None};

    let metric=if sc=="subject"{identity_metric::activated(model,raw.len())?}else{None};
    let identity_x=if let Some(metric)=&metric{
        let mut v=raw.clone();if identity_metric::weighted(&mut v,&metric.weights)?{Some(v)}else{None}
    }else{None};
    let descriptor_priorities=if sc=="subject"{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=identity_metric::descriptor_priority(model,&raw,&mut sub,c);b.charge(sub.work,c)?;
        match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")=>Vec::new(),Err(e)=>return Err(e)}
    }else{Vec::new()};
    let interpolation_priorities=if sc=="subject"{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=identity_metric::interpolation_priority(model,&raw,&mut sub,c);b.charge(sub.work,c)?;
        match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>Vec::new(),Err(e)=>return Err(e)}
    }else{Vec::new()};
    let aperture_priorities=if sc=="subject"{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=identity_aperture::priority(model,&raw,source,&mut sub,c);b.charge(sub.work,c)?;
        match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>Vec::new(),Err(e)=>return Err(e)}
    }else{Vec::new()};
    let identity_transfer_priorities=if sc=="subject"{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let result=identity_metric::identity_transfer_priority(model,&raw,source,&mut sub,c);b.charge(sub.work,c)?;
        match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>Vec::new(),Err(e)=>return Err(e)}
    }else{Vec::new()};
    let mut x=raw.clone();
    if !adapt(&mut x,&model["population"][sc])?{return Ok(json!([]));}
    if model["dimensions"][sc]!=json!(x.len()) {return Ok(json!([]));}
    let mut proposals=Vec::new();
    let mut positive_only=BTreeMap::<String,(f64,Value)>::new();
    let mut identity_retrieval=Vec::<(f64,Value)>::new();
    let mut identity_contrasts=BTreeMap::<String,f64>::new();
    let all=model["concepts"].as_array().ok_or("E_TYPE: learned concepts")?;
    let mut rows:Box<dyn Iterator<Item=&Value> + '_>=if let Some(roster)=prepared{Box::new(roster.eligible.iter().copied())}else{Box::new(all.iter())};
    for row in &mut rows{
        b.charge(x.len() as u64,c)?;
        if prepared.is_none(){
            if row["scope"]!=sc{continue;}
            // A familiar exact original does not constitute generalization.
            if familiar_class(model,row,source)||
                row["attributeAperture"]["reviewedExactSources"].as_array().is_some_and(|v|v.iter().any(|s|s.as_str()==Some(source))){continue;}
        }
        let term=text(&row["term"])?;
        if sc=="subject"&&identity_metric::identity(term){
            let group=model["identityContrastSourceGroups"][source].as_str().unwrap_or(source);
            let familiar=row["identityContrastReviewedGroups"].as_array().is_some_and(|groups|groups.iter().any(|g|g.as_str()==Some(group)));
            if !familiar{
                if let Some(margin)=attribute_projection::score(&row["identityContrast"],&raw,b,c)?{
                    identity_contrasts.insert(term.to_owned(),margin);
                }
            }
        }
        if let (Some(metric),Some(features))=(&metric,&identity_x){
            if metric.contains(term){
                // Positive prototype rank is assessed against the exact
                // fit-only bank. Explicit counterexamples remain visible
                // as separate competing evidence, not exclusion or a
                // modification of the observed recall frontier.
                let positive=metric.positive(features,term,b,c)?;
                let negative=mode_similarity(features,row,"negative",&Value::Null,Some(&metric.weights),b,c)?;
                let support=negative.is_some_and(|n|positive>n);
                identity_retrieval.push((positive,json!({"term":term,"scope":sc,"positiveSimilarity":positive,
                    "negativeSimilarity":negative,"margin":negative.map(|v|positive-v),
                    "status":if support{"learned-concept-proposal"}else{"learned-positive-retrieval"},
                    "calibrated":false,"retrievalBasis":"held-out-reviewed-original-metric","exclusionAuthority":false,
                    "competingNegativeEvidence":negative.is_some_and(|n|n>=positive)})));
                continue;
            }
        }
        let p=mode_similarity(&x,row,"positive",&model["population"][sc],None,b,c)?;
        let n=mode_similarity(&x,row,"negative",&model["population"][sc],None,b,c)?;
        let projection=if identity_metric::identity(term){None}else{attribute_projection::score(&row["attributeProjection"],&raw,b,c)?};
        let aperture=if identity_metric::identity(term){None}else{
            let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
            let result=attribute_aperture::score(&row["attributeAperture"],&raw,&mut sub,c);b.charge(sub.work,c)?;
            match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>None,Err(e)=>return Err(e)}
        };
        let transfer=if sc=="subject"&&!identity_metric::identity(term){
            let source_group=model["reviewSourceGroupAliases"][source].as_str().unwrap_or(source);
            let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
            let result=attribute_identity_transfer::score(&model["identityDisjointAttributeTransfer"][term],&raw,source,source_group,&mut sub,c);
            b.charge(sub.work,c)?;
            match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>None,Err(e)=>return Err(e)}
        }else{None};
        let factorial=if sc=="subject"&&!identity_metric::identity(term){
            let source_group=model["reviewSourceGroupAliases"][source].as_str().unwrap_or(source);
            let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
            let result=attribute_factor_transfer::score(&model["factorialAttributeTransfer"][term],&raw,source,source_group,&mut sub,c);
            b.charge(sub.work,c)?;
            match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>None,Err(e)=>return Err(e)}
        }else{None};
        let factor_positive=factorial.as_ref().is_some_and(|v|v["margin"].as_f64().is_some_and(|m|m>0.));
        let factor_competing=factorial.as_ref().is_some_and(|v|v["margin"].as_f64().is_some_and(|m|m<=0.));
        let scene=if let Some(scene)=&scene_query{
            let group=model["reviewSourceGroupAliases"][source].as_str().unwrap_or(source);
            let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
            let result=scene_composition::score(&model["sceneComposition"][term],scene,source,group,&mut sub,c);
            b.charge(sub.work,c)?;
            match result{Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>None,Err(e)=>return Err(e)}
        }else{None};
        let raw_margin=p.zip(n).map(|(p,n)|p-n);
        if raw_margin.is_some_and(|v|v>0.)||projection.is_some_and(|v|v>0.)||aperture.is_some_and(|(p,n)|p>n)||transfer.is_some_and(|v|v>0.)||factor_positive||scene.is_some_and(|v|v>0.){
            let mut proposal=json!({"term":row["term"],"scope":sc,"positiveSimilarity":p,"negativeSimilarity":n,
                "margin":raw_margin,"status":"learned-concept-proposal","calibrated":false});
            if let Some(score)=projection{proposal["attributeProjectionMargin"]=json!(score);}
            if let Some((positive,negative))=aperture{
                proposal["attributeApertureEvidence"]=json!({"positiveSimilarity":positive,"negativeSimilarity":negative,"margin":positive-negative,
                    "support":"two-independent-reviewed-source-groups","confidenceCalibrated":false});
            }
            if let Some(margin)=transfer{
                proposal["attributeIdentityTransferEvidence"]=json!({"margin":margin,"identityDisjoint":true,
                    "confidenceCalibrated":false,"exclusionAuthority":false});
            }
            if let Some(evidence)=factorial.as_ref(){proposal["attributeFactorialTransferEvidence"]=evidence.clone();}
            if let Some(margin)=scene{proposal["sceneCompositionEvidence"]=json!({"margin":margin,"sourceDisjoint":true,
                "wholeImageLabelsOnly":true,"confidenceCalibrated":false,"exclusionAuthority":false});}
            if projection.is_some()||aperture.is_some()||transfer.is_some()||factorial.is_some()||scene.is_some(){
                proposal["retrievalBasis"]=json!(if raw_margin.is_some_and(|v|v>0.){"coherent-angular-modes"}
                    else if projection.is_some_and(|v|v>0.){"qualified-source-disjoint-attribute-projection"}
                    else if aperture.is_some_and(|(p,n)|p>n){"qualified-source-disjoint-attribute-apertures"}else if transfer.is_some_and(|v|v>0.){"qualified-identity-disjoint-attribute-transfer"}else if factor_positive{"qualified-factorial-attribute-transfer"}else{"qualified-whole-image-scene-composition"});
                proposal["competingNegativeEvidence"]=json!(raw_margin.is_some_and(|v|v<=0.)||projection.is_some_and(|v|v<=0.)||aperture.is_some_and(|(p,n)|p<=n)||transfer.is_some_and(|v|v<=0.)||factor_competing||scene.is_some_and(|m|m<=0.));
                proposal["exclusionAuthority"]=json!(false);
            }
            proposals.push(proposal);
        }else if let (Some(p),None)=(p,n){
            // Early positive-only teaching can still improve retrieval,
            // without a fabricated contrasting class. Keep the nearest
            // positive prototype per lexical canonical namespace; live K07
            // independently validates the actual term and scope. No
            // probability, negative evidence, or observation is asserted.
            let term=text(&row["term"])?;
            let namespace:String=term.chars().take_while(|c|c.is_ascii_alphabetic()).collect();
            if namespace.is_empty(){continue;}
            if positive_only.get(&namespace).is_none_or(|(score,_)|p>*score){
                positive_only.insert(namespace,(p,json!({"term":term,"scope":sc,"positiveSimilarity":p,
                    "negativeSimilarity":null,"margin":null,"status":"learned-positive-retrieval","calibrated":false})));
            }
        }
    }
    proposals.sort_by(|a,b|b["margin"].as_f64().unwrap_or(0.0).total_cmp(&a["margin"].as_f64().unwrap_or(0.0)));
    let mut retrieval=positive_only.into_values().collect::<Vec<_>>();
    retrieval.sort_by(|a,b|b.0.total_cmp(&a.0));
    proposals.extend(retrieval.into_iter().map(|(_,value)|value));
    if let Some(metric)=metric{
        identity_retrieval.sort_by(|a,b|b.0.total_cmp(&a.0));
        // Preserve the actual worst observed held-out rank as a priority
        // frontier, including score ties. K07 still traverses every other
        // candidate; none of these priorities are identity probabilities.
        let cutoff=identity_retrieval.get(metric.frontier.saturating_sub(1)).map(|(score,_)|*score).unwrap_or(f64::NEG_INFINITY);
        proposals.extend(identity_retrieval.into_iter().filter(|(score,_)|*score>=cutoff).map(|(_,value)|value));
    }
    for (term,score) in descriptor_priorities{
        // Never conflate the separately assessed nonlinear similarity
        // with the old negative prototype geometry. Keep both receipts.
        if let Some(row)=proposals.iter_mut().find(|r|r["term"]==term){
            row["descriptorPrioritySimilarity"]=json!(score);
        }else if prepared.map_or_else(||all.iter().any(|r|r["term"]==term&&r["scope"]==sc
            &&!familiar_class(model,r,source)),|roster|roster.terms.contains(term.as_str())){
            proposals.push(json!({"term":term,"scope":sc,"positiveSimilarity":score,"negativeSimilarity":null,
                "margin":null,"status":"learned-positive-retrieval","calibrated":false,
                "retrievalBasis":"held-out-reviewed-original-expanded-descriptor","descriptorPrioritySimilarity":score,"exclusionAuthority":false}));
        }
    }
    for(term,score)in interpolation_priorities{
        if let Some(row)=proposals.iter_mut().find(|r|r["term"]==term){
            row["viewInterpolationSimilarity"]=json!(score);
        }else if prepared.map_or_else(||all.iter().any(|r|r["term"]==term&&r["scope"]==sc
            &&!familiar_class(model,r,source)),|roster|roster.terms.contains(term.as_str())){
            proposals.push(json!({"term":term,"scope":sc,"positiveSimilarity":score,"negativeSimilarity":null,
                "margin":null,"status":"learned-positive-retrieval","calibrated":false,
                "retrievalBasis":"held-out-reviewed-view-interpolation","viewInterpolationSimilarity":score,"exclusionAuthority":false}));
        }
    }
    for(term,score)in aperture_priorities{
        if let Some(row)=proposals.iter_mut().find(|r|r["term"]==term){
            row["aperturePrioritySimilarity"]=json!(score);
        }else if prepared.map_or_else(||all.iter().any(|r|r["term"]==term&&r["scope"]==sc
            &&!familiar_class(model,r,source)),|roster|roster.terms.contains(term.as_str())){
            proposals.push(json!({"term":term,"scope":sc,"positiveSimilarity":score,"negativeSimilarity":null,
                "margin":null,"status":"learned-positive-retrieval","calibrated":false,
                "retrievalBasis":"held-out-reviewed-aperture-multi-original-support","aperturePrioritySimilarity":score,"exclusionAuthority":false}));
        }
    }
    for(term,score)in identity_transfer_priorities{
        if let Some(row)=proposals.iter_mut().find(|r|r["term"]==term){
            row["identityDisjointTransferSimilarity"]=json!(score);
        }else if prepared.map_or_else(||all.iter().any(|r|r["term"]==term&&r["scope"]==sc
            &&!familiar_class(model,r,source)),|roster|roster.terms.contains(term.as_str())){
            proposals.push(json!({"term":term,"scope":sc,"positiveSimilarity":score,"negativeSimilarity":null,
                "margin":null,"status":"learned-positive-retrieval","calibrated":false,
                "retrievalBasis":"held-unseen-character-one-shot-transfer","identityDisjointTransferSimilarity":score,"exclusionAuthority":false}));
        }
    }
    if sc=="subject"{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let extra=reviewed_association::priorities(model,&proposals,source,&mut sub,c);b.charge(sub.work,c)?;
        let mut compound_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let compound=reviewed_compound::priorities(model,&proposals,source,&mut compound_budget,c);b.charge(compound_budget.work,c)?;

        let mut cue_budget=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let cue_extra=reviewed_association::attribute_priorities(model,&proposals,source,&mut cue_budget,c);b.charge(cue_budget.work,c)?;
        match cue_extra{Ok(v)=>proposals.extend(v),Err(e) if e.to_string().starts_with("E_BUDGET")=>{},Err(e)=>return Err(e)}

        match compound{Ok(v)=>proposals.extend(v),Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>{},Err(e)=>return Err(e)}
        match extra{Ok(v)=>proposals.extend(v),Err(e) if e.to_string().starts_with("E_BUDGET")=>{},Err(e)=>return Err(e)}
    }
    if sc=="image"{
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let extra=reviewed_association::image_attribute_priorities(model,&proposals,source,&mut sub,c);b.charge(sub.work,c)?;
        match extra{Ok(v)=>proposals.extend(v),Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>{},Err(e)=>return Err(e)}
    }
    // Independently assessed CH contrast is scheduling evidence only.
    // It may recover a held-positive identity omitted by positive-only
    // ranking, or demote a learned false match. Never remove any canonical
    // candidate or modify a calibrated graph probability/owner threshold.
    for(term,margin)in identity_contrasts{
        let mut present=false;
        for row in proposals.iter_mut().filter(|row|row["term"]==term){
            present=true;
            row["identityContrastEvidence"]=json!({"margin":margin,"sourceDisjoint":true,
                "confidenceCalibrated":false,"exclusionAuthority":false});
            if margin<0.{row["competingNegativeEvidence"]=json!(true);}
        }
        if margin>0.&&!present{
            proposals.push(json!({"term":term,"scope":"subject","status":"learned-positive-retrieval","calibrated":false,
                "exclusionAuthority":false,"retrievalBasis":"held-reviewed-identity-contrast",
                "identityContrastEvidence":{"margin":margin,"sourceDisjoint":true,"confidenceCalibrated":false,"exclusionAuthority":false}}));
        }
    }
    Ok(json!(proposals))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn signed_region_projection_batch_preserves_exact_singleton_proposals(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let edition="1".repeat(64);let source="9".repeat(64);
        let tensor=json!({"shape":[1,2,2],"values":[1.,0.,0.,1.]});
        let measures=json!([null,null]);
        let a=project_measured(&tensor,&json!([0]),&measures,&mut b,&c).unwrap().unwrap();
        let z=project_measured(&tensor,&json!([1]),&measures,&mut b,&c).unwrap().unwrap();
        let fit_model=fit(&json!({"edition":edition,"examples":[
            {"term":"HC1","scope":"subject","source":"1".repeat(64),"positive":true,"embedding":a},
            {"term":"HC1","scope":"subject","source":"2".repeat(64),"positive":false,"embedding":z}
        ]}),&mut b,&c).unwrap();
        let input=json!({"model":fit_model,"source":source,"features":tensor,"measurements":measures,
            "regionGroups":[[0],[1]]});
        let got=predict_projected_regions(&input,&mut b,&c).unwrap();
        let expected=[a,z].iter().map(|embedding|predict(&json!({"model":fit_model,"source":source,"edition":edition,
            "scope":"subject","embedding":embedding}),&mut b,&c).unwrap()).collect::<Vec<_>>();
        assert_eq!(got,json!(expected));
    }
    #[test] fn batched_proposals_equal_independent_predictions(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let edition="1".repeat(64);let source="4".repeat(64);
        let model=fit(&json!({"edition":edition,"examples":[
            {"term":"SA9999","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[1.,0.,0.]},
            {"term":"SA9999","scope":"subject","source":"3".repeat(64),"positive":false,"embedding":[0.,1.,0.]}
        ]}),&mut b,&c).unwrap();
        let queries=json!([{"scope":"subject","embedding":[0.9,0.1,0.]},
            {"scope":"subject","embedding":[0.1,0.9,0.]},{"scope":"image","embedding":[1.,0.,0.]}]);
        let actual=predict_batch(&json!({"model":model,"edition":edition,"source":source,"queries":queries}),&mut b,&c).unwrap();
        let expected=queries.as_array().unwrap().iter().map(|q|predict(&json!({"edition":edition,"source":source,
            "model":model,"scope":q["scope"],"embedding":q["embedding"]}),&mut b,&c).unwrap()).collect::<Vec<_>>();
        assert_eq!(actual,json!(expected));
    }
    #[test]fn explicit_reviewed_false_identity_qualifies_contrast_without_probability(){
        let ids=["11","22","33","55","44","88"].map(|s|s.repeat(32));
        let vectors=[[1.,0.2,0.],[-1.,0.2,0.],[0.,-0.2,1.],[0.,-0.2,-1.],[0.,0.2,1.],[1.,-0.2,0.]];
        let rows=vectors.iter().enumerate().map(|(i,v)|json!({"term":"CH10","scope":"subject","source":ids[i],
            "aperture":"exact-region","positive":matches!(i,0|1|4),"embedding":v})).collect::<Vec<_>>();
        let edition="1".repeat(64);let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let model=fit(&json!({"edition":edition,"examples":rows}),&mut b,&c).unwrap();
        let row=&model["concepts"][0];
        assert_eq!(row["identityContrast"]["improvedOriginals"],2);
        let q=json!({"model":model,"edition":edition,"scope":"subject","source":"6".repeat(64),"embedding":[0.4,0.2,1.]});
        let found=predict(&q,&mut b,&c).unwrap();
        let candidate=found.as_array().unwrap().iter().find(|r|r["term"]=="CH10").unwrap();
        assert!(candidate["identityContrastEvidence"]["margin"].as_f64().unwrap()>0.);
        assert_eq!(candidate["identityContrastEvidence"]["confidenceCalibrated"],false);
        // A held-qualified negative is evidence against early scheduling,
        // never a canonical exclusion or an identity posterior.
        let margin=attribute_projection::score(&row["identityContrast"],&[0.4,-0.2,1.],&mut b,&c).unwrap().unwrap();
        assert!(margin<0.);
        let mut linked=rows.clone();
        linked.push(json!({"term":"SP9","scope":"subject","source":"9".repeat(64),"qualificationGroup":ids[0],
            "aperture":"linked-review","positive":true,"embedding":[0.4,0.2,1.]}));
        let model=fit(&json!({"edition":edition,"examples":linked}),&mut b,&c).unwrap();
        let found=predict(&json!({"model":model,"edition":edition,"scope":"subject","source":"9".repeat(64),"embedding":[0.4,0.2,1.]}),&mut b,&c).unwrap();
        assert!(found.as_array().unwrap().iter().all(|r|r["term"]!="CH10"||r["identityContrastEvidence"].is_null()));
    }
    #[test] fn new_concept_recognizes_unseen_embedding_and_does_not_cross_scope(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let edition="1".repeat(64);let source="2".repeat(64);
        let model=fit(&json!({"edition":edition,"examples":[
            {"term":"SA9999","scope":"subject","source":source,"positive":true,"embedding":[1.,0.,0.]},
            {"term":"SA9999","scope":"subject","source":"3".repeat(64),"positive":false,"embedding":[0.,1.,0.]}
        ]}),&mut b,&c).unwrap();
        let mut q=json!({"model":model,"edition":edition,"scope":"subject","source":"4".repeat(64),"embedding":[0.9,0.1,0.1]});
        assert_eq!(predict(&q,&mut b,&c).unwrap()[0]["term"],"SA9999");
        q["embedding"]=json!([0.1,0.9,0.]);assert_eq!(predict(&q,&mut b,&c).unwrap(),json!([]));
        q["embedding"]=json!([1.,0.,0.]);q["scope"]=json!("image");assert_eq!(predict(&q,&mut b,&c).unwrap(),json!([]));
        q["scope"]=json!("subject");q["source"]=json!(source);assert_eq!(predict(&q,&mut b,&c).unwrap(),json!([]));
    }
    #[test]fn separate_reviewed_apertures_and_population_feature_spaces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let edition="1".repeat(64);let source="2".repeat(64);
        let model=fit(&json!({"edition":edition,"examples":[
            {"term":"HC999","scope":"subject","source":source,"aperture":"A","positive":true,"embedding":[1.,0.,0.]},
            {"term":"HC999","scope":"subject","source":source,"aperture":"B","positive":false,"embedding":[0.,1.,0.]},
            {"term":"EN999","scope":"image","source":"3".repeat(64),"positive":true,"embedding":[0.,1.]},
            {"term":"EN999","scope":"image","source":"4".repeat(64),"positive":false,"embedding":[1.,0.]}
        ],"population":{"subject":{"count":3,"sum":[1.,1.,1.],"squares":[1.,1.,1.]}}}),&mut b,&c).unwrap();
        assert_eq!(model["dimensions"],json!({"subject":3,"image":2}));
        assert_eq!(model["population"]["subject"]["distinctOriginals"],3);
        let unseen=json!({"model":model,"edition":edition,"scope":"subject","source":"5".repeat(64),"embedding":[0.95,0.02,0.04]});
        assert_eq!(predict(&unseen,&mut b,&c).unwrap()[0]["term"],"HC999");
        let mut other=unseen;other["embedding"]=json!([0.02,0.95,0.04]);assert_eq!(predict(&other,&mut b,&c).unwrap(),json!([]));
    }
    #[test]fn measured_region_projection_does_not_consume_other_regions(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let f=json!({"shape":[1,2,2],"values":[2.,0.,0.,7.]});
        let m=json!([{"shape":{"area":0.2}},{"shape":{"area":0.8},"texture":{"schema":"asterion.region-gradient/1","samples":4,"orientations":[1.,0.,0.,0.,0.,0.,0.,0.]}}]);
        let before=project_measured(&f,&json!([0]),&m,&mut b,&c).unwrap();
        let other=json!([m[0],{"shape":{"area":0.1}}]);
        assert_eq!(before,project_measured(&f,&json!([0]),&other,&mut b,&c).unwrap());
        assert_eq!(before.unwrap().len(),46);
    }
    #[test]fn positive_only_new_term_is_retrieval_not_a_claim(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let edition="1".repeat(64);
        let model=fit(&json!({"edition":edition,"examples":[
            {"term":"CH888888","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[1.,0.]},
            {"term":"CH999999","scope":"subject","source":"3".repeat(64),"positive":true,"embedding":[0.,1.]}
        ]}),&mut b,&c).unwrap();
        let q=json!({"model":model,"edition":edition,"scope":"subject","source":"4".repeat(64),"embedding":[0.9,0.1]});
        let found=predict(&q,&mut b,&c).unwrap();
        assert_eq!(found.as_array().unwrap().len(),1);assert_eq!(found[0]["term"],"CH888888");
        assert_eq!(found[0]["status"],"learned-positive-retrieval");assert_eq!(found[0]["calibrated"],false);
        assert!(found[0]["margin"].is_null()&&found[0]["negativeSimilarity"].is_null());
    }
    #[test]fn independent_visual_modes_do_not_cancel_and_competing_negative_modes_remain(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let edition="1".repeat(64);
        let model=fit(&json!({"edition":edition,"examples":[
            {"term":"SA9999","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[1.,0.,0.]},
            {"term":"SA9999","scope":"subject","source":"3".repeat(64),"positive":true,"embedding":[-1.,0.,0.]},
            {"term":"SA9999","scope":"subject","source":"4".repeat(64),"positive":false,"embedding":[0.,1.,0.]},
            {"term":"SA9999","scope":"subject","source":"5".repeat(64),"positive":false,"embedding":[0.,-1.,0.]},
            {"term":"SA9999","scope":"subject","source":"6".repeat(64),"positive":true,"embedding":[1.,0.,0.]},
            {"term":"SA9999","scope":"subject","source":"7".repeat(64),"positive":true,"embedding":[-1.,0.,0.]}
        ]}),&mut b,&c).unwrap();
        let row=&model["concepts"][0];
        assert!(row["positive"].is_null()&&row["negative"].is_null());
        assert_eq!(row["positiveModes"].as_array().unwrap().len(),2);
        assert!(row["positiveModes"].as_array().unwrap().iter().all(|m|m["distinctOriginals"]==2));
        let mut q=json!({"model":model,"edition":edition,"scope":"subject","source":"8".repeat(64),"embedding":[-0.9,0.1,0.]});
        assert_eq!(predict(&q,&mut b,&c).unwrap()[0]["term"],"SA9999");
        q["embedding"]=json!([0.9,0.1,0.]);assert_eq!(predict(&q,&mut b,&c).unwrap()[0]["term"],"SA9999");
        q["embedding"]=json!([0.1,-0.9,0.]);assert_eq!(predict(&q,&mut b,&c).unwrap(),json!([]));
        q["source"]=json!("2".repeat(64));q["embedding"]=json!([1.,0.,0.]);assert_eq!(predict(&q,&mut b,&c).unwrap(),json!([]));
        q["source"]=json!("8".repeat(64));q["model"]["concepts"][0]["positiveModes"][0]["distinctOriginals"]=json!(9);
        assert!(predict(&q,&mut b,&c).is_err());
    }
    #[test]fn ordinary_reviewed_attribute_proposal_retains_competing_unqualified_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);let edition="a".repeat(64);
        let rows=json!([
            {"term":"SA01","scope":"subject","source":"1".repeat(64),"positive":true,"embedding":[1.,0.2,0.]},
            {"term":"SA01","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[-1.,0.2,0.]},
            {"term":"SA01","scope":"subject","source":"3".repeat(64),"positive":false,"embedding":[0.,-0.2,1.]},
            {"term":"SA01","scope":"subject","source":"5".repeat(64),"positive":false,"embedding":[0.,-0.2,-1.]},
            {"term":"SA01","scope":"subject","source":"4".repeat(64),"positive":true,"embedding":[0.,0.2,1.]},
            {"term":"SA01","scope":"subject","source":"8".repeat(64),"positive":false,"embedding":[1.,-0.2,0.]}
        ]);
        let model=fit(&json!({"edition":edition,"examples":rows}),&mut b,&c).unwrap();
        assert_eq!(model["concepts"][0]["attributeProjection"]["improvedOriginals"],2);
        let q=json!({"model":model,"edition":edition,"scope":"subject","source":"9".repeat(64),"embedding":[0.,0.1,-1.]});
        let found=predict(&q,&mut b,&c).unwrap();
        assert_eq!(found[0]["retrievalBasis"],"qualified-source-disjoint-attribute-projection");
        assert_eq!(found[0]["competingNegativeEvidence"],true);
        assert_eq!(found[0]["calibrated"],false);assert_eq!(found[0]["exclusionAuthority"],false);
        assert!(found[0]["margin"].as_f64().unwrap()<0.);
        let mut familiar=q;familiar["source"]=json!("1".repeat(64));
        assert_eq!(predict(&familiar,&mut b,&c).unwrap(),json!([]));
    }
    #[test]fn linked_copies_cannot_overweight_independent_visual_modes(){
        let c=AtomicBool::new(false);let edition="a".repeat(64);
        let row=|source:&str,group:&str,term:&str,v:[f64;3]|json!({"scope":"subject","term":term,
            "source":source.repeat(64),"qualificationGroup":group.repeat(64),"positive":true,"embedding":v});
        let originals=vec![row("1","1","SA01",[1.,0.,0.]),row("2","2","SA01",[0.8,0.6,0.])];
        let fit_model=|examples:&[Value]|fit(&json!({"edition":edition,"examples":examples}),
            &mut Budget::new(1<<24,1<<24),&c).unwrap();
        let base=fit_model(&originals);
        let mut linked=originals.clone();
        for source in ["3","4","5","6"]{linked.push(row(source,"1","SA01",[1.,0.,0.]));}
        // A second label is reviewed on a correlated source which has not
        // itself supplied a term SA01 observation.
        linked.push(row("7","1","SA02",[1.,0.,0.]));
        let model=fit_model(&linked);
        let a=&base["concepts"][0];let b=&model["concepts"][0];
        assert_eq!(b["positiveSources"].as_array().unwrap().len(),6);
        assert_eq!(b["positiveModes"].as_array().unwrap().len(),1);
        for key in ["positive","positiveModes"]{
            let a=if key=="positive"{&a[key]}else{&a[key][0]["direction"]};
            let b=if key=="positive"{&b[key]}else{&b[key][0]["direction"]};
            for (x,y) in vector(a).unwrap().iter().zip(vector(b).unwrap()){
                assert!((x-y).abs()<1e-12);
            }
        }
        let q=json!({"edition":edition,"scope":"subject","source":"7".repeat(64),"embedding":[0.95,0.31,0.],"model":model});
        let result=predict(&q,&mut Budget::new(1<<24,1<<24),&c).unwrap();
        assert!(!result.as_array().unwrap().iter().any(|row|row["term"]=="SA01"));
        let mut unseen=q;unseen["source"]=json!("9".repeat(64));
        assert!(predict(&unseen,&mut Budget::new(1<<24,1<<24),&c).unwrap().as_array().unwrap()
            .iter().any(|row|row["term"]=="SA01"));
    }
    #[test]fn linked_location_revisions_cannot_supply_independent_attribute_holdout(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);let edition="a".repeat(64);
        let mut rows=json!([
            {"term":"SA01","scope":"subject","source":"1".repeat(64),"positive":true,"embedding":[1.,0.2,0.]},
            {"term":"SA01","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[-1.,0.2,0.]},
            {"term":"SA01","scope":"subject","source":"3".repeat(64),"positive":false,"embedding":[0.,-0.2,1.]},
            {"term":"SA01","scope":"subject","source":"5".repeat(64),"positive":false,"embedding":[0.,-0.2,-1.]},
            {"term":"SA01","scope":"subject","source":"4".repeat(64),"positive":true,"embedding":[0.,0.2,1.]},
            {"term":"SA01","scope":"subject","source":"8".repeat(64),"positive":false,"embedding":[1.,-0.2,0.]}
        ]);
        assert_eq!(fit(&json!({"edition":edition,"examples":rows}),&mut b,&c).unwrap()["concepts"][0]["attributeProjection"]["improvedOriginals"],2);
        // Same reviewed provider object can be changed or re-encoded. The
        // new bytes no longer certify a second independent held group.
        rows[4]["qualificationGroup"]=json!("1".repeat(64));
        rows[5]["qualificationGroup"]=json!("2".repeat(64));
        let linked=fit(&json!({"edition":edition,"examples":rows}),&mut b,&c).unwrap();
        assert!(linked["concepts"][0]["attributeProjection"].is_null());
        assert_eq!(linked["concepts"][0]["positiveSources"].as_array().unwrap().len(),3);
        // Keep exact original sources for ordinary recognition suppression.
        assert_eq!(linked["concepts"][0]["negativeSources"].as_array().unwrap().len(),3);
        let mut bad=rows.clone();
        bad[0]["qualificationGroup"]=json!("0".repeat(64)); // non-canonical chained representative
        assert!(fit(&json!({"edition":edition,"examples":bad}),&mut b,&c).is_err());
    }
    #[test]fn same_location_revisions_do_not_create_independent_identity_fit_classes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);let edition="a".repeat(64);
        let rows=json!([
            {"term":"CH1","scope":"subject","source":"1".repeat(64),"positive":true,"embedding":[1.,0.25,0.]},
            {"term":"CH1","scope":"subject","source":"2".repeat(64),"qualificationGroup":"1".repeat(64),"positive":true,"embedding":[-1.,0.25,0.]},
            {"term":"CH2","scope":"subject","source":"3".repeat(64),"positive":true,"embedding":[0.,-0.25,1.]},
            {"term":"CH2","scope":"subject","source":"5".repeat(64),"qualificationGroup":"3".repeat(64),"positive":true,"embedding":[0.,-0.25,-1.]},
            {"term":"CH1","scope":"subject","source":"4".repeat(64),"positive":true,"embedding":[0.,0.25,1.]},
            {"term":"CH2","scope":"subject","source":"8".repeat(64),"positive":true,"embedding":[1.,-0.25,0.]}
        ]);
        let model=fit(&json!({"edition":edition,"examples":rows}),&mut b,&c).unwrap();
        assert_eq!(model["identityMetric"]["state"],"insufficient-multiview-fit");
        assert_eq!(model["identityMetric"]["multiViewIdentities"],0);
        assert_ne!(model["identityMetric"]["apertureMetric"]["state"],"qualified-aperture-priority");
        assert_eq!(model["concepts"][0]["positiveSources"].as_array().unwrap().len(),3);
    }
    #[test]fn reviewed_attribute_local_modes_recover_rare_held_view_with_independent_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);let edition="a".repeat(64);
        let row=|source:&str,aperture:&str,positive:bool,x:[f64;3]|json!({"term":"SA01","scope":"subject",
            "source":source.repeat(64),"aperture":aperture,"positive":positive,"embedding":x});
        let examples=json!([
            row("1","a",true,[1.,0.,0.]),row("1","b",true,[0.,1.,0.]),
            row("2","a",true,[0.99,0.03,0.01]),row("2","b",true,[0.01,0.99,0.02]),
            row("3","a",false,[0.94,0.,0.34]),row("5","a",false,[0.92,0.01,0.39]),
            row("4","a",true,[0.99,0.01,0.02]),row("8","a",false,[0.93,0.01,0.36])
        ]);
        let model=fit(&json!({"edition":edition,"examples":examples}),&mut b,&c).unwrap();
        assert_eq!(model["concepts"][0]["attributeAperture"]["improvedSourceGroups"],1);
        let found=predict(&json!({"edition":edition,"scope":"subject","source":"9".repeat(64),
            "model":model,"embedding":[0.98,0.015,0.04]}),&mut b,&c).unwrap();
        assert!(found[0]["attributeApertureEvidence"]["margin"].as_f64().unwrap()>0.);
        assert_eq!(found[0]["calibrated"],false);assert_eq!(found[0]["exclusionAuthority"],false);
        // Model sees only exact fit source groups. Held image isn't in its
        // view bank, and a known original cannot be advertised as new evidence.
        assert!(model["concepts"][0]["attributeAperture"]["fitViews"]["positive"].get("4".repeat(64)).is_none());
        let known=predict(&json!({"edition":edition,"scope":"subject","source":"4".repeat(64),
            "model":model,"embedding":[0.98,0.015,0.04]}),&mut b,&c).unwrap();
        assert_eq!(known,json!([]));
        let mut linked=examples.clone();
        linked[2]["qualificationGroup"]=json!("1".repeat(64));
        linked[3]["qualificationGroup"]=json!("1".repeat(64));
        let insufficient=fit(&json!({"edition":edition,"examples":linked}),&mut b,&c).unwrap();
        assert!(insufficient["concepts"][0]["attributeAperture"].is_null());
    }
    #[test]fn ordinary_reviewed_identity_prediction_uses_frozen_assessed_multi_candidate_frontier(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let edition="1".repeat(64);
        let model=fit(&json!({"edition":edition,"examples":[
            {"term":"CH1","scope":"subject","source":"1".repeat(64),"positive":true,"embedding":[1.,0.25,0.]},
            {"term":"CH1","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[-1.,0.25,0.]},
            {"term":"CH2","scope":"subject","source":"3".repeat(64),"positive":true,"embedding":[0.,-0.25,1.]},
            {"term":"CH2","scope":"subject","source":"5".repeat(64),"positive":true,"embedding":[0.,-0.25,-1.]},
            {"term":"CH1","scope":"subject","source":"4".repeat(64),"positive":true,"embedding":[0.,0.25,1.]},
            {"term":"CH2","scope":"subject","source":"8".repeat(64),"positive":true,"embedding":[1.,-0.25,0.]},
            {"term":"CH3","scope":"subject","source":"6".repeat(64),"positive":true,"embedding":[1.,0.25,0.]}
        ]}),&mut b,&c).unwrap();
        let metric=&model["identityMetric"];
        assert_eq!(metric["state"],"qualified-retrieval-priority");
        assert_eq!(metric["heldOutRecallFrontier"],2);
        // The held-out style never enters the assessed fit bank.
        assert_eq!(metric["fitModes"]["CH1"].as_array().unwrap().len(),2);
        let q=json!({"model":model,"edition":edition,"scope":"subject","source":"9".repeat(64),"embedding":[0.,0.25,1.]});
        let rows=predict(&q,&mut b,&c).unwrap();
        let chosen=rows.as_array().unwrap().iter().filter(|r|r["retrievalBasis"]=="held-out-reviewed-original-metric")
            .map(|r|r["term"].as_str().unwrap()).collect::<BTreeSet<_>>();
        assert_eq!(chosen,BTreeSet::from(["CH1","CH3"]));
        assert!(rows.as_array().unwrap().iter().all(|r|r["calibrated"]==false));
    }
    #[test]fn embedding_projection_has_no_cross_subject_feature(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,10000);
        let f=json!({"shape":[1,2,2],"values":[2.,0.,0.,7.]});
        assert_eq!(project(&f,&json!([1]),&mut b,&c).unwrap(),Some(vec![0.,1.]));
        assert!(project(&f,&json!([0,0]),&mut b,&c).is_err());
    }
    #[test]fn exact_per_class_append_correction_and_forged_cache_are_distinguished(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let edition="1".repeat(64);
        let first=json!({"edition":edition,"examples":[
            {"term":"SA1","scope":"subject","source":"2".repeat(64),"positive":true,"embedding":[1.,0.,0.]},
            {"term":"SA2","scope":"subject","source":"3".repeat(64),"positive":true,"embedding":[0.,1.,0.]}
        ]});
        let old=fit(&first,&mut b,&c).unwrap();
        let mut appended=first.clone();appended["examples"].as_array_mut().unwrap().push(
            json!({"term":"SA1","scope":"subject","source":"5".repeat(64),"positive":false,"embedding":[0.,0.,1.]}));
        let mut rounded=old.clone();
        // Android's numeric JSON round trip may spell an exact float
        // coordinate as an integer while preserving its actual value.
        rounded["concepts"][1]["positive"][0]=json!(0);
        appended["fitReuse"]=json!({"model":rounded,"cache":old["fitReuseCache"]});
        let cached=fit(&appended,&mut b,&c).unwrap();
        assert_eq!(cached["fitReuseCache"]["reusedClasses"],1);
        assert_eq!(cached["fitReuseCache"]["refittedClasses"],1);
        assert_eq!(cached["fitReuseCache"]["identityReused"],true);
        let mut clean=appended.clone();clean.as_object_mut().unwrap().remove("fitReuse");
        let refit=fit(&clean,&mut b,&c).unwrap();
        assert_eq!(cached["concepts"][0],refit["concepts"][0]);
        assert_eq!(cached["concepts"][1]["positive"][0].as_f64(),refit["concepts"][1]["positive"][0].as_f64());
        appended["fitReuse"]["model"]["concepts"][1]["positive"][0]=json!(0.8);
        let forged=fit(&appended,&mut b,&c).unwrap();
        assert_eq!(forged["fitReuseCache"]["reusedClasses"],0);
        assert_eq!(forged["concepts"],refit["concepts"]);
        // Remove a term: old authenticated state must not resurrect it.
        appended["examples"].as_array_mut().unwrap().retain(|v|v["term"]!="SA2");
        appended["fitReuse"]=json!({"model":cached,"cache":cached["fitReuseCache"]});
        let removed=fit(&appended,&mut b,&c).unwrap();
        assert_eq!(removed["concepts"].as_array().unwrap().len(),1);
    }

    #[test]fn opposite_apertures_of_one_original_do_not_cancel_identity_and_need_two_fit_sources(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,10_000_000);
        let edition="f".repeat(64);
        let view=|id:&str,source:char,aperture:&str,x:[f64;3]|json!({"term":id,"scope":"subject","source":source.to_string().repeat(64),
            "aperture":aperture,"positive":true,"embedding":x});
        let rows=json!([
            view("CH1",'1',"front",[1.,0.,0.2]),view("CH1",'1',"back",[-1.,0.,0.2]),
            view("CH1",'2',"front",[1.,0.,0.3]),view("CH1",'2',"back",[-1.,0.,0.3]),
            view("CH2",'3',"front",[0.,1.,0.2]),view("CH2",'3',"back",[0.,-1.,0.2]),
            view("CH2",'5',"front",[0.,1.,0.3]),view("CH2",'5',"back",[0.,-1.,0.3]),
            view("CH1",'0',"front",[1.,0.03,0.1]),view("CH1",'0',"back",[-1.,0.03,0.1]),
            view("CH2",'4',"front",[0.03,1.,0.1]),view("CH2",'4',"back",[0.03,-1.,0.1])
        ]);
        let model=fit(&json!({"edition":edition,"examples":rows}),&mut b,&c).unwrap();
        let aperture=&model["identityMetric"]["apertureMetric"];
        assert_eq!(aperture["state"],"qualified-aperture-priority","{aperture}");
        assert_eq!(aperture["heldOutRecallFrontier"],1);
        assert_eq!(aperture["heldOriginals"],2);assert_eq!(aperture["heldApertures"],4);
        let priority=identity_aperture::priority(&model,&[-1.,0.05,0.15],&"e".repeat(64),&mut b,&c).unwrap();
        assert_eq!(priority.len(),1);assert_eq!(priority[0].0,"CH1");
        assert!(identity_aperture::priority(&model,&[-1.,0.05,0.15],&"1".repeat(64),&mut b,&c).unwrap().is_empty());
        let ordinary=predict(&json!({"edition":edition,"scope":"subject","source":"e".repeat(64),"model":model,
            "embedding":[-1.,0.05,0.15]}),&mut b,&c).unwrap();
        assert!(ordinary.as_array().unwrap().iter().any(|row| row["term"]=="CH1"&&row["aperturePrioritySimilarity"].is_number()&&row["calibrated"]==false));
        let one=rows.as_array().unwrap().iter().filter(|row|row["source"]!="2".repeat(64)).cloned().collect::<Vec<_>>();
        let unsupported=identity_aperture::fit(&one,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(unsupported["state"],"insufficient-independent-aperture-fit");
    }

}
