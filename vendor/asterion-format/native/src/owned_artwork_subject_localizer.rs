//! Independent Artwork identity-conditioned localization. No K03 placement
//! input, E08 execution, fixed layout or background inferred from omission.
//! The head learns channel-pair discrimination on the same acquired frozen
//! codec latent used by ordinary generation. Training/held-out apertures
//! come from authenticated original review runs, never generated candidates.
//! This narrow core is not enabled by ordinary Create until its weights,
//! source partitions and independent calibration have been retained/signed.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde::{Deserialize,Serialize};
use std::collections::BTreeSet;

pub(crate) const POLICY:&str="exact-original-query-localizer/1";

/// Real reference descriptor associated with an exact selected K01 identity:
/// host must encode independent original references with this same producer
/// codec, pool only reviewed valid source cells and retain their custody.
#[derive(Clone,Debug,Serialize,Deserialize)]
pub(crate) struct Query{
    pub identity:String,
    pub original_sha256:Vec<String>,
    pub reference:Vec<f32>,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
pub(crate) struct Head{
    pub codec:String,
    pub width:usize,
    // learned channel product/distance weights and bias.
    pub weights:Vec<f64>,
    pub fitted_originals:BTreeSet<String>,
    pub fitted_reference_originals:BTreeSet<String>,
    pub steps:u64,
}
#[derive(Clone,Debug,Serialize,Deserialize)]
pub(crate) struct Calibration{
    pub codec:String,
    pub head_sha256:String,
    pub originals:BTreeSet<String>,
    pub reference_originals:BTreeSet<String>,
    pub minimum_logit:f64,
    pub minimum_margin:f64,
    pub observed:u64,
    pub known_correct:u64,
    pub reviewed_other:u64,
}
const UNKNOWN:usize=usize::MAX;
const OTHER:usize=usize::MAX-1;
fn sha(s:&str)->bool{s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))}
fn normalized(v:f64)->f64{v/(1.+v.abs())}
impl Head{
    pub(crate) fn new(codec:String,width:usize,b:&mut Budget<'_>)->Result<Self>{
        let n=width.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: subject localizer parameter extent")?;
        if !sha(&codec)||width==0||n as u64>b.limits.memory_bytes/8{return Err("E_MODEL: subject localizer codec or resource extent".into());}
        b.charge(n as u64,0)?;
        Ok(Self{codec,width,weights:vec![0.;n],fitted_originals:BTreeSet::new(),fitted_reference_originals:BTreeSet::new(),steps:0})
    }
    fn validate(&self)->Result<()>{
        if !sha(&self.codec)||self.width==0||self.width.checked_mul(2).and_then(|v|v.checked_add(1))!=Some(self.weights.len())||
            self.weights.iter().any(|v|!v.is_finite())||self.fitted_originals.iter().chain(&self.fitted_reference_originals).any(|v|!sha(v)){
            return Err("E_MODEL: invalid retained identity localizer".into());
        }Ok(())
    }
    fn digest(&self,b:&mut Budget<'_>)->Result<String>{
        crate::operative::digest_metered("artwork-identity-localizer-head/1",&serde_json::to_value(self)?,&mut |n|b.charge(n,0))
    }
    fn check<'a>(&self,codec:&str,original:&str,latent:&Tensor,queries:&'a [Query],b:&mut Budget<'_>)->Result<usize>{
        self.validate()?;
        let [1,c,h,w]=latent.shape.as_slice() else{return Err("E_SHAPE: subject localizer actual latent".into())};
        let area=h.checked_mul(*w).ok_or("E_LIMIT: subject localizer cells")?;
        if self.codec!=codec||!sha(original)||*c!=self.width||area==0||c.checked_mul(area)!=Some(latent.values.len())||
            queries.len()<2||latent.values.iter().any(|v|!v.is_finite()){
            return Err("E_BINDING: subject localizer exact acquired codec features and distinct queries".into());
        }
        let mut identities=BTreeSet::new();
        for q in queries{
            b.branch()?;
            if q.identity.trim().is_empty()||!identities.insert(&q.identity)||q.reference.len()!=*c||
                q.reference.iter().any(|v|!v.is_finite())||q.original_sha256.is_empty()||
                q.original_sha256.iter().any(|s|!sha(s)||s==original){
                return Err("E_EVIDENCE: distinct identity query must use independently observed source".into());
            }
        }
        Ok(area)
    }
    fn score(&self,latent:&Tensor,query:&Query,area:usize,cell:usize)->f64{
        let mut s=self.weights[2*self.width];
        for c in 0..self.width{
            let x=normalized(latent.values[c*area+cell]as f64);let q=normalized(query.reference[c]as f64);
            s+=self.weights[c]*x*q+self.weights[self.width+c]*(x-q).abs();
        }s
    }
    /// Target indices only originate from exclusive actual reviewed
    /// subject support (other reviewed identity = known negative).
    /// Unknown, overlapping or unreviewed cell is never a negative.
    /// Balanced positive/other logistic objective, one finite exact update.
    pub(crate) fn teach(&mut self,codec:&str,original:&str,latent:&Tensor,queries:&[Query],target:&[usize],rate:f64,b:&mut Budget<'_>)->Result<Option<f64>>{
        let area=self.check(codec,original,latent,queries,b)?;
        if target.len()!=area||target.iter().any(|&v|v!=UNKNOWN&&v!=OTHER&&v>=queries.len())||!rate.is_finite()||rate<=0.{
            return Err("E_EVIDENCE: exact reviewed subject target or learning step".into());
        }
        let observed=target.iter().filter(|&&v|v!=UNKNOWN).count();
        if observed==0||!target.iter().any(|&v|v<queries.len()){return Ok(None);}
        let work=(observed as u64).checked_mul(queries.len()as u64).and_then(|v|v.checked_mul((self.width as u64).checked_mul(16)?)).ok_or("E_LIMIT: localizer teaching work")?;
        b.charge(work,0)?;
        let mut grad=vec![0.;self.weights.len()];let mut loss=0.;
        for (i,&winner) in target.iter().enumerate(){
            if winner==UNKNOWN{continue;}b.check()?;
            for (j,q) in queries.iter().enumerate(){
                let logit=self.score(latent,q,area,i);
                let y=if winner==j{1.}else{0.};
                let weight=(if winner==OTHER{1./queries.len()as f64}else if winner==j{0.5}else{0.5/(queries.len()-1)as f64})/observed as f64;
                // Stable Bernoulli loss and derivative.
                let z=if logit>=0.{1./(1.+(-logit).exp())}else{let e=logit.exp();e/(1.+e)};
                loss+=weight*(logit.max(0.)-logit*y+(-logit.abs()).exp().ln_1p());
                let d=weight*(z-y);
                grad[2*self.width]+=d;
                for c in 0..self.width{
                    let x=normalized(latent.values[c*area+i]as f64);let r=normalized(q.reference[c]as f64);
                    grad[c]+=d*x*r;grad[self.width+c]+=d*(x-r).abs();
                }
            }
        }
        let next=self.weights.iter().zip(grad).map(|(v,g)|v-rate*g).collect::<Vec<_>>();
        if !loss.is_finite()||next.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: subject localization objective".into());}
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: subject localizer acquisition steps")?;
        self.weights=next;self.fitted_originals.insert(original.to_owned());
        for q in queries{self.fitted_reference_originals.extend(q.original_sha256.iter().cloned());}
        Ok(Some(loss))
    }
    fn candidate(&self,latent:&Tensor,queries:&[Query],area:usize,cell:usize)->(usize,f64,f64){
        let mut first=(UNKNOWN,f64::NEG_INFINITY);let mut second=f64::NEG_INFINITY;
        for (j,q) in queries.iter().enumerate(){let z=self.score(latent,q,area,cell);
            if z>first.1{second=first.1;first=(j,z);}else{second=second.max(z);}
        }(first.0,first.1,first.1-second)
    }
    /// Independent original observations only; never evaluate on any fit
    /// candidate or reference. Use an externally supplied sealed partition
    /// and retain this calibration with exact head hash. Wrong winners
    /// calibrate abstention, not canonical truth. No observed wrong winners
    /// means negative/difficult-case calibration is still unavailable.
    pub(crate) fn calibrate(&self,codec:&str,courses:&[(&str,&Tensor,&[Query],&[usize])],b:&mut Budget<'_>)->Result<Option<Calibration>>{
        if self.steps==0{return Ok(None);}
        let mut originals=BTreeSet::new();let mut references=BTreeSet::new();
        let mut seen=0u64;let mut correct=0u64;let mut other=0u64;let mut wrong=f64::NEG_INFINITY;
        let mut positives=f64::INFINITY;let mut margins=f64::INFINITY;
        for &(source,latent,queries,target) in courses{
            let area=self.check(codec,source,latent,queries,b)?;
            if self.fitted_originals.contains(source)||self.fitted_reference_originals.contains(source)||!originals.insert(source.to_owned())||
                queries.iter().flat_map(|q|&q.original_sha256).any(|s|self.fitted_originals.contains(s))||
                target.len()!=area||target.iter().any(|&v|v!=UNKNOWN&&v!=OTHER&&v>=queries.len()){
                return Err("E_EVIDENCE: disjoint independently reviewed localizer calibration originals".into());
            }
            for q in queries{references.extend(q.original_sha256.iter().cloned());}
            b.charge((area as u64).checked_mul(queries.len()as u64).and_then(|v|v.checked_mul(self.width as u64*8)).ok_or("E_LIMIT: localizer calibration work")?,0)?;
            for(i,&expected)in target.iter().enumerate(){if expected==UNKNOWN{continue;}b.check()?;
                let (got,z,m)=self.candidate(latent,queries,area,i);
                seen+=1;if expected==OTHER{other+=1;}if got==expected&&m>0.{correct+=1;positives=positives.min(z);margins=margins.min(m);}else{wrong=wrong.max(z);}
            }
        }
        // Calibration examples themselves cannot be used as reference
        // queries elsewhere in this independent course.
        if originals.iter().any(|s|references.contains(s)){return Err("E_EVIDENCE: calibration original/reference overlap".into());}
        if correct==0||other==0||!wrong.is_finite()||!positives.is_finite()||positives<=wrong||!margins.is_finite()||margins<=0.{return Ok(None);}
        let minimum_logit=wrong+(positives-wrong)*0.5;
        Ok(Some(Calibration{codec:self.codec.clone(),head_sha256:self.digest(b)?,originals,reference_originals:references,minimum_logit,minimum_margin:margins,observed:seen,known_correct:correct,reviewed_other:other}))
    }
    /// Evaluation after calibration is fixed, on a third independent
    /// original partition. Report known-other false matches separately
    /// from identity swaps and abstention. Unreviewed cells remain unknown:
    /// their predictions cannot be counted correct or false. The caller
    /// must sign and retain actual evaluation with its chosen quality policy.
    pub(crate) fn sealed_review(&self,codec:&str,calibration:&Calibration,courses:&[(&str,&Tensor,&[Query],&[usize])],b:&mut Budget<'_>)->Result<serde_json::Value>{
        let mut originals=BTreeSet::new();let mut references=BTreeSet::new();
        let(mut positive,mut correct,mut wrong,mut other,mut false_other,mut unknown)=(0u64,0u64,0u64,0u64,0u64,0u64);
        let mut per_identity=std::collections::BTreeMap::<String,[u64;4]>::new();
        for &(source,latent,queries,target) in courses{
            let area=self.check(codec,source,latent,queries,b)?;
            if self.fitted_originals.contains(source)||self.fitted_reference_originals.contains(source)||
                calibration.originals.contains(source)||calibration.reference_originals.contains(source)||!originals.insert(source.to_owned())||
                queries.iter().flat_map(|q|&q.original_sha256).any(|s|self.fitted_originals.contains(s)||calibration.originals.contains(s))||
                target.len()!=area||target.iter().any(|&v|v!=UNKNOWN&&v!=OTHER&&v>=queries.len()){
                return Err("E_EVIDENCE: disjoint sealed independently reviewed localizer originals".into());
            }
            for q in queries{references.extend(q.original_sha256.iter().cloned());}
            let predictions=self.infer(codec,source,latent,queries,calibration,b)?;
            for (&t,p) in target.iter().zip(predictions){
                if t==UNKNOWN{unknown+=1;}else if t==OTHER{other+=1;if p.is_some(){false_other+=1;}}
                else{
                    positive+=1;let count=per_identity.entry(queries[t].identity.clone()).or_default();count[0]+=1;
                    if let Some(j)=p{if t==j{correct+=1;count[1]+=1;}else{wrong+=1;count[2]+=1;}}
                    else{count[3]+=1;}
                }
            }
        }
        if originals.iter().any(|s|references.contains(s)){return Err("E_EVIDENCE: sealed original/reference overlap".into());}
        if positive==0||other==0{return Err("E_INCONCLUSIVE: sealed review needs actual positive and distinct known-other support".into());}
        Ok(serde_json::json!({"schema":"asterion.artwork-identity-localizer-sealed-review/1","headSha256":self.digest(b)?,
            "calibrationSha256":crate::operative::digest_metered("artwork-identity-localizer-calibration/1",&serde_json::to_value(calibration)?,&mut |n|b.charge(n,0))?,
            "originals":originals,"referenceOriginals":references,"reviewedSelectedCells":positive,"correctAssignments":correct,"wrongIdentityAssignments":wrong,
            "unresolvedSelectedCells":positive-correct-wrong,"reviewedOtherIdentityCells":other,"falseOtherIdentityAssignments":false_other,
            "unreviewedCells":unknown,"identityCoverage":per_identity,"backgroundAccuracyEstablished":false,"claimsCanonicalTruth":false,"accepted":false}))
    }
    /// Private candidate-scoped tentative assignment. Caller must first
    /// verify signed acquired head and calibration + independent sealed
    /// evaluation. No assignment when equal, below threshold or stale.
    pub(crate) fn infer(&self,codec:&str,candidate:&str,latent:&Tensor,queries:&[Query],calibration:&Calibration,b:&mut Budget<'_>)->Result<Vec<Option<usize>>>{
        let area=self.check(codec,candidate,latent,queries,b)?;
        if calibration.codec!=self.codec||calibration.head_sha256!=self.digest(b)?||calibration.known_correct==0||
            calibration.known_correct>=calibration.observed||calibration.reviewed_other==0||!calibration.minimum_logit.is_finite()||!calibration.minimum_margin.is_finite()||calibration.minimum_margin<=0.{
            return Err("E_EVIDENCE: calibrated current independent identity localizer".into());
        }
        b.charge((area as u64).checked_mul(queries.len()as u64).and_then(|v|v.checked_mul(self.width as u64*8)).ok_or("E_LIMIT: localizer candidate work")?,0)?;
        if area as u64>b.limits.memory_bytes/(std::mem::size_of::<Option<usize>>()as u64){return Err("E_RESOURCE_EXHAUSTED: actual tentative support".into());}
        let mut out=Vec::with_capacity(area);
        for i in 0..area{b.check()?;let(id,z,m)=self.candidate(latent,queries,area,i);
            out.push((z>=calibration.minimum_logit&&m>=calibration.minimum_margin).then_some(id));}
        Ok(out)
    }
}
/// Match the host's exact related-work graph semantics. Structured
/// Nexus sourceGroups describe provider collection/source membership and
/// are retained in the authenticated original pin, not silently treated as
/// an entire collection's related-work key. Explicit groups and provenance
/// sourceWork are the actual independent relation keys. Legacy string
/// sourceGroups preserve their historical direct cohort semantics.
pub(crate) fn source_group_keys(meta:&serde_json::Value,original:&str)->Result<BTreeSet<String>>{
    let mut keys=BTreeSet::new();keys.insert(format!("native-measurement-root:{original}"));
    for v in meta["sourceGroups"].as_array().ok_or("E_EVIDENCE: actual provider source-group roster")?{
        if let Some(v)=v.as_str().filter(|v|!v.is_empty()){keys.insert(v.to_owned());}
        else if !v.is_object()||["collectionId","kind","sourceIdentity"].iter().any(|k|v[*k].as_str().is_none_or(str::is_empty)){
            return Err("E_EVIDENCE: actual structured provider source group".into());
        }
    }
    for v in meta["groups"].as_array().into_iter().flatten(){
        keys.insert(v.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual explicit source group")?.to_owned());
    }
    for name in ["source_group","work_group","sourceWork"]{if let Some(v)=meta["provenance"][name].as_str().filter(|v|!v.is_empty()){keys.insert(v.to_owned());}}
    if keys.len()<2{return Err("E_EVIDENCE: actual independent source relation group required".into());}
    Ok(keys)
}

/// Exact codec computation identity, independent of publication metadata,
/// graph entry names and descriptor storage format. The full detached
/// encoder's node algebra, port identities and every actual master tensor
/// digest/dimension are bound. Native publication can recompute from its
/// signed source-encode program's actual descriptors.
pub(crate) fn codec_identity(program:&serde_json::Value,masters:&serde_json::Value,b:&mut Budget<'_>)->Result<String>{
    let parameters=program["parameters"].as_object().ok_or("E_MODEL: localizer codec parameter roster")?;
    let roster=masters.as_object().ok_or("E_MODEL: exact localizer master roster")?;
    if parameters.is_empty()||parameters.keys().collect::<BTreeSet<_>>()!=roster.keys().collect::<BTreeSet<_>>()||
        program["inputs"].as_object().is_none_or(|v|v.len()!=1||!v.contains_key("media"))||
        program["outputs"].as_object().is_none_or(|v|v.len()!=1||!v.contains_key("latent")){
        return Err("E_MODEL: exact detached localizer codec".into());
    }
    for (key,p) in parameters{b.branch()?;let row=&roster[key];
        if !key.starts_with("parameter/codec.encoder.")||row["dtype"]!="f32le"||
            row["sha256"].as_str().is_none_or(|v|!sha(v))||
            (!p["shape"].is_null()&&p["shape"]!=row["shape"]){return Err("E_INTEGRITY: actual localizer encoder master".into());}
    }
    crate::operative::digest_metered("artwork-localizer-frozen-codec/1",&serde_json::json!({
        "inputs":program["inputs"],"nodes":program["nodes"],"outputs":program["outputs"],"numerical_policy":program["numerical_policy"],"masters":masters
    }),&mut |n|b.charge(n,0))
}
pub(crate) fn checkpoint_codec(program:&serde_json::Value,checkpoint:&serde_json::Value,b:&mut Budget<'_>)->Result<String>{
    let mut roster=serde_json::Map::new();
    for (name,p) in program["parameters"].as_object().ok_or("E_MODEL: exact acquired localizer encoder")?{
        let row=&checkpoint["parameters"][name];let t=&row["tensor"];
        if p["acquisitionKey"]!=*name||t["shape"]!=p["shape"]||row["step"].as_u64().is_none_or(|v|v==0)||
            row["acquisition"]["updates"].as_u64().is_none_or(|v|v<row["step"].as_u64().unwrap())||
            row["acquisition"]["evidence"].as_array().is_none_or(Vec::is_empty)||row["acquisition"]["objectives"].as_array().is_none_or(Vec::is_empty)||
            t["nativeSpans"].as_array().is_none_or(Vec::is_empty){return Err("E_INTEGRITY: actual acquired localizer codec checkpoint".into());}
        roster.insert(name.clone(),serde_json::json!({"shape":t["shape"],"dtype":t["dtype"],"sha256":t["sha256"]}));
    }
    codec_identity(program,&serde_json::Value::Object(roster),b)
}
pub(crate) fn serving_codec(program:&serde_json::Value,b:&mut Budget<'_>)->Result<String>{
    let roster=program["parameters"].as_object().ok_or("E_MODEL: signed localizer codec descriptors")?.iter()
        .map(|(name,p)|(name.clone(),serde_json::json!({"shape":p["shape"],"dtype":p["dtype"],"sha256":p["sha256"]}))).collect::<serde_json::Map<_,_>>();
    codec_identity(program,&serde_json::Value::Object(roster),b)
}
/// Serialize a detached original course in compact tensor form; private
/// host custody must authenticate the entire record and its partition.
pub(super) fn course(codec:&str,original:&str,meta:&serde_json::Value,observation:&serde_json::Value,admitted:&serde_json::Value,latent:&Tensor,ids:&[String],targets:&[usize],b:&mut Budget<'_>)->Result<serde_json::Value>{
    let [1,_,h,w]=latent.shape.as_slice()else{return Err("E_SHAPE: actual reviewed localizer course latent".into())};
    if h.checked_mul(*w)!=Some(targets.len())||!sha(codec)||!sha(original)||targets.iter().any(|&v|v!=UNKNOWN&&v>=ids.len()){
        return Err("E_EVIDENCE: exact reviewed course indices".into());
    }
    let labels=targets.iter().map(|&i|ids.get(i).map(|v|v.as_str())).collect::<Vec<_>>();
    let mut row=serde_json::json!({"schema":"asterion.artwork-identity-localizer-course/1","codec":codec,"originalSha256":original,
        "metadataRevision":meta["metadataRevision"],"sourceWindow":observation["window"],"identities":ids,
        "admission":{"sampleDigest":admitted["sampleDigest"],"groups":admitted["groups"],"evidence":admitted["evidence"],"rightsReceipt":admitted["rightsReceipt"],"partition":admitted["partition"],"corpus":admitted["corpus"],"ordinal":admitted["ordinal"]},
        "reviewSourceSha256":crate::operative::digest_metered("artwork-localizer-source-metadata/1",meta,&mut |n|b.charge(n,0))?,
        "latent":crate::native_kernels::compact_f32_record(&latent.shape,latent.values.clone())?,"reviewedLabels":labels});
    row["digest"]=serde_json::json!(crate::operative::digest_metered("artwork-localizer-course/1",&row,&mut |n|b.charge(n,0))?);Ok(row)
}
struct Course{original:String,latent:Tensor,labels:Vec<Option<String>>,identities:BTreeSet<String>,digest:String,groups:BTreeSet<String>,partition:String}
fn courses(rows:&[serde_json::Value],codec:&str,b:&mut Budget<'_>)->Result<Vec<Course>>{
    let mut out=Vec::new();let mut unique=BTreeSet::new();
    for row in rows{
        b.branch()?;let digest=row["digest"].as_str().ok_or("E_INTEGRITY: actual localizer course digest")?;
        let mut unsigned=row.clone();unsigned.as_object_mut().ok_or("E_INTEGRITY: localizer course")?.remove("digest");
        if row["schema"]!="asterion.artwork-identity-localizer-course/1"||row["codec"]!=codec||
            row["reviewSourceSha256"].as_str().is_none_or(|v|!sha(v))||digest!=crate::operative::digest_metered("artwork-localizer-course/1",&unsigned,&mut |n|b.charge(n,0))?||
            !unique.insert(digest.to_owned()){return Err("E_INTEGRITY: exact admitted original localizer course".into());}
        let original=row["originalSha256"].as_str().filter(|v|sha(v)).ok_or("E_EVIDENCE: actual localizer original")?.to_owned();
        let latent=crate::native_kernels::tensor_for(&row["latent"],&serde_json::Value::Null)?;
        let [1,_,h,w]=latent.shape.as_slice()else{return Err("E_SHAPE: localizer course tensor".into())};
        let labels:Vec<Option<String>>=serde_json::from_value(row["reviewedLabels"].clone())?;
        if h.checked_mul(*w)!=Some(labels.len())||labels.iter().flatten().any(|v|!row["identities"].as_array().is_some_and(|ids|ids.iter().any(|id|id==v))){
            return Err("E_EVIDENCE: admitted actual reviewed localizer labels".into());}
        let groups: BTreeSet<String>=serde_json::from_value(row["admission"]["groups"].clone())?;
        let partition=row["admission"]["partition"].as_str().filter(|v|matches!(*v,"construction"|"development"|"sealed"|"serving-reference")).ok_or("E_EVIDENCE: actual localizer partition")?.to_owned();
        if groups.is_empty()||groups.iter().any(String::is_empty)||row["admission"]["sampleDigest"].as_str().is_none_or(|v|!sha(v))||
            !row["admission"]["evidence"].as_array().is_some_and(|v|v.iter().any(|s|s==&original)){
            return Err("E_EVIDENCE: actual localizer source group and admission".into());}
        let identities:BTreeSet<String>=serde_json::from_value(row["identities"].clone())?;
        if identities.is_empty()||identities.iter().any(String::is_empty){return Err("E_EVIDENCE: exact reviewed identity roster".into());}
        out.push(Course{original,latent,labels,identities,digest:digest.to_owned(),groups,partition});
    }Ok(out)
}
/// Build query descriptors from independently reviewed source originals of
/// the exact canonical identity. Separate reference partition means no
/// candidate supplies its own query vector. All actual covered latent cells
/// contribute, not a guessed K03 or the generated candidate.
fn reference_queries(rows:&[Course],width:usize,b:&mut Budget<'_>)->Result<Vec<Query>>{
    use std::collections::BTreeMap;
    let mut sums=BTreeMap::<String,(Vec<f64>,u64,BTreeSet<String>)>::new();
    for row in rows{let area=row.labels.len();
        if row.latent.shape[1]!=width{return Err("E_MODEL: actual localizer reference latent width".into());}
        for (i,id)in row.labels.iter().enumerate(){let Some(id)=id else{continue;};b.charge(width as u64*2+1,0)?;
            let q=sums.entry(id.clone()).or_insert_with(||(vec![0.;width],0,BTreeSet::new()));q.1+=1;q.2.insert(row.original.clone());
            for c in 0..width{q.0[c]+=row.latent.values[c*area+i]as f64;}
        }
    }
    Ok(sums.into_iter().map(|(identity,(sum,count,sources))|Query{identity,original_sha256:sources.into_iter().collect(),reference:sum.into_iter().map(|v|(v/count as f64)as f32).collect()}).collect())
}
fn targets(row:&Course,queries:&[Query])->Vec<usize>{
    row.labels.iter().map(|id|id.as_ref().map_or(UNKNOWN,|id|queries.iter().position(|q|&q.identity==id).unwrap_or(OTHER))).collect()
}
/// Optimizer receives reference + fit only. The frozen returned fit
/// package binds actual original and related work groups, independently
/// verified by its source authority before either evaluation is opened.
pub(crate) fn fit_reference(codec:&str,reference:&[serde_json::Value],fit:&[serde_json::Value],rate:f64,epochs:u64,b:&mut Budget<'_>)->Result<Option<serde_json::Value>>{
    let banks=[courses(reference,codec,b)?,courses(fit,codec,b)?];
    let mut originals=BTreeSet::new();let mut groups=BTreeSet::new();let mut partitions=Vec::new();
    for bank in &banks{
        let original=bank.iter().map(|c|c.original.clone()).collect::<BTreeSet<_>>();
        let cohorts=bank.iter().flat_map(|c|c.groups.iter().cloned()).collect::<BTreeSet<_>>();
        if original.is_empty()||cohorts.is_empty()||bank.iter().any(|r|r.partition!="construction")||
            original.iter().any(|s|!originals.insert(s.clone()))||cohorts.iter().any(|s|!groups.insert(s.clone())){
            return Err("E_EVIDENCE: independent authorized reference and fit construction groups".into());
        }
        partitions.push(serde_json::json!({"partition":"construction","originals":original,"groups":cohorts,"courseDigests":bank.iter().map(|v|&v.digest).collect::<Vec<_>>(),
            "identities":bank.iter().flat_map(|v|v.identities.iter().cloned()).collect::<BTreeSet<_>>() }));
    }
    let width=banks[0][0].latent.shape[1];let queries=reference_queries(&banks[0],width,b)?;
    if queries.len()<2||epochs==0{return Ok(None);}
    let targets=banks[1].iter().map(|c|targets(c,&queries)).collect::<Vec<_>>();
    let mut head=Head::new(codec.to_owned(),width,b)?;let mut loss=None;
    for _ in 0..epochs{for(c,t)in banks[1].iter().zip(&targets){b.check()?;if let Some(v)=head.teach(codec,&c.original,&c.latent,&queries,t,rate,b)?{loss=Some(v);}}}
    let Some(loss)=loss else{return Ok(None)};
    let mut value=serde_json::json!({"schema":"asterion.artwork-identity-localizer-frozen-fit/1","codec":codec,
        "head":head,"queries":queries,"sourcePartitions":partitions,"lastActualLoss":loss,"evaluationAccessed":false});
    value["digest"]=serde_json::json!(crate::operative::digest_metered("artwork-identity-localizer-frozen-fit/1",&value,&mut |n|b.charge(n,0))?);Ok(Some(value))
}
/// Course custody/partition is enforced by the native signed host before
/// this call. Every actual original must be confined to exactly one split.
/// The reference bank is selected by canonical K01 identity and source
/// custody, not by guessed position. A non-selected reviewed identity is a
/// true other class. No fitting or calibration state is accepted from UI.
pub(crate) fn fit_course(codec:&str,reference:&[serde_json::Value],fit:&[serde_json::Value],calibration:&[serde_json::Value],sealed:&[serde_json::Value],
    rate:f64,epochs:u64,b:&mut Budget<'_>)->Result<Option<serde_json::Value>>{
    let banks=[courses(reference,codec,b)?,courses(fit,codec,b)?,courses(calibration,codec,b)?,courses(sealed,codec,b)?];
    let mut groups=BTreeSet::new();let mut cohorts=BTreeSet::new();let mut group_roster=Vec::new();
    for (i,bank) in banks.iter().enumerate(){
        let group=bank.iter().map(|c|c.original.clone()).collect::<BTreeSet<_>>();
        if group.is_empty()||group.iter().any(|s|!groups.insert(s.clone())){return Err("E_EVIDENCE: disjoint localizer reference/fit/calibration/sealed originals".into());}
        let source_groups=bank.iter().flat_map(|c|c.groups.iter().cloned()).collect::<BTreeSet<_>>();
        let role=["construction","construction","development","sealed"][i];
        if bank.iter().any(|r|r.partition!=role)||source_groups.iter().any(|g|!cohorts.insert(g.clone())){return Err("E_EVIDENCE: exact independent source partition and related group".into());}
        group_roster.push(serde_json::json!({"originals":group,"groups":source_groups,"partition":role,"courseDigests":bank.iter().map(|v|&v.digest).collect::<Vec<_>>() }));
    }
    let width=banks[0][0].latent.shape[1];let queries=reference_queries(&banks[0],width,b)?;
    if queries.len()<2||epochs==0{return Ok(None);}
    let sets=banks[1..].iter().map(|bank|bank.iter().map(|c|targets(c,&queries)).collect::<Vec<_>>()).collect::<Vec<_>>();
    let mut head=Head::new(codec.to_owned(),width,b)?;let mut loss=None;
    for _ in 0..epochs{for(c,t)in banks[1].iter().zip(&sets[0]){b.check()?;if let Some(v)=head.teach(codec,&c.original,&c.latent,&queries,t,rate,b)?{loss=Some(v);}}}
    let Some(loss)=loss else{return Ok(None)};
    let cal=banks[2].iter().zip(&sets[1]).map(|(c,t)|(c.original.as_str(),&c.latent,queries.as_slice(),t.as_slice())).collect::<Vec<_>>();
    let Some(calibration)=head.calibrate(codec,&cal,b)?else{return Ok(None)};
    let trial=banks[3].iter().zip(&sets[2]).map(|(c,t)|(c.original.as_str(),&c.latent,queries.as_slice(),t.as_slice())).collect::<Vec<_>>();
    let review=head.sealed_review(codec,&calibration,&trial,b)?;
    let mut report=serde_json::json!({"schema":"asterion.artwork-identity-localizer-acquisition/1","codec":codec,"head":head,"calibration":calibration,
        "queries":queries,"sealedReview":review,"sourcePartitions":group_roster,"lastActualLoss":loss,"qualityAccepted":false,"claimsCanonicalTruth":false});
    report["digest"]=serde_json::json!(crate::operative::digest_metered("artwork-identity-localizer-acquisition/1",&report,&mut |n|b.charge(n,0))?);Ok(Some(report))
}

/// Evaluation has no optimizer path. The native caller has verified the
/// exact constructor-signed frozen receipt, and obtains each evaluation
/// course by authorized query-only read of the original resource. The host
/// retains the independently verified snapshot membership and source audit.
pub(crate) fn evaluate_frozen(codec:&str,frozen:&serde_json::Value,role:&str,evidence:&[serde_json::Value],previous:Option<&serde_json::Value>,b:&mut Budget<'_>)->Result<Option<serde_json::Value>>{
    let mut copy=frozen.clone();let digest=frozen["digest"].as_str().ok_or("E_INTEGRITY: frozen localizer fit digest")?;
    copy.as_object_mut().ok_or("E_INTEGRITY: frozen fit record")?.remove("digest");
    if frozen["schema"]!="asterion.artwork-identity-localizer-frozen-fit/1"||frozen["codec"]!=codec||frozen["evaluationAccessed"]!=false||
        digest!=crate::operative::digest_metered("artwork-identity-localizer-frozen-fit/1",&copy,&mut |n|b.charge(n,0))?{
        return Err("E_INTEGRITY: exact frozen localizer fit".into());
    }
    let head:Head=serde_json::from_value(frozen["head"].clone())?;let queries:Vec<Query>=serde_json::from_value(frozen["queries"].clone())?;
    let mut parts=frozen["sourcePartitions"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: frozen reference and fit partitions")?.clone();
    let read= courses(evidence,codec,b)?;
    let group=read.iter().map(|v|v.original.clone()).collect::<BTreeSet<_>>();
    let groups=read.iter().flat_map(|c|c.groups.iter().cloned()).collect::<BTreeSet<_>>();
    if group.is_empty()||groups.is_empty()||read.iter().any(|v|v.partition!=role){return Ok(None);}
    let target=read.iter().map(|c|targets(c,&queries)).collect::<Vec<_>>();
    let actual=read.iter().zip(&target).map(|(c,t)|(c.original.as_str(),&c.latent,queries.as_slice(),t.as_slice())).collect::<Vec<_>>();
    let own=serde_json::json!({"partition":role,"originals":group,"groups":groups,"courseDigests":read.iter().map(|c|&c.digest).collect::<Vec<_>>()});
    let cal=match role{
        "development" if previous.is_none()=>None,
        "sealed"=>{
            let p=previous.ok_or("E_EVIDENCE: frozen development localizer calibration")?;
            let mut unsigned=p.clone();unsigned.as_object_mut().ok_or("E_EVIDENCE: retained calibration")?.remove("digest");
            if p["schema"]!="asterion.artwork-identity-localizer-calibrated-fit/1"||p["codec"]!=codec||p["frozenDigest"]!=digest||
                p["digest"]!=crate::operative::digest_metered("artwork-localizer-calibrated-fit/1",&unsigned,&mut |n|b.charge(n,0))?||
                p["partition"]["partition"]!="development"{return Err("E_INTEGRITY: actual fixed development localizer calibration".into());}
            parts.push(p["partition"].clone());
            Some(serde_json::from_value::<Calibration>(p["calibration"].clone())?)
        }
        _=>return Err("E_SCOPE: separate frozen localizer development or sealed evaluation".into()),
    };
    parts.push(own.clone());let mut roots=BTreeSet::new();let mut cohorts=BTreeSet::new();
    for p in &parts{for (field,set) in [("originals",&mut roots),("groups",&mut cohorts)]{
        let rows=p[field].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact independent localizer source groups")?;
        for r in rows{let key=r.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: source group key")?;
            if !set.insert(key.to_owned()){return Err("E_EVIDENCE: localizer source/work crosses independent partitions".into());}}
    }}
    if let Some(calibration)=cal{
        let review=head.sealed_review(codec,&calibration,&actual,b)?;
        let mut artifact=serde_json::json!({"schema":"asterion.artwork-identity-localizer-acquisition/1","codec":codec,"head":head,
            "calibration":calibration,"queries":queries,"sourcePartitions":parts,"sealedReview":review,"lastActualLoss":frozen["lastActualLoss"],
            "qualityAccepted":false,"claimsCanonicalTruth":false});
        artifact["digest"]=serde_json::json!(crate::operative::digest_metered("artwork-identity-localizer-acquisition/1",&artifact,&mut |n|b.charge(n,0))?);
        Ok(Some(artifact))
    }else{
        let Some(calibration)=head.calibrate(codec,&actual,b)?else{return Ok(None)};
        let mut record=serde_json::json!({"schema":"asterion.artwork-identity-localizer-calibrated-fit/1","codec":codec,
            "frozenDigest":digest,"calibration":calibration,"partition":own,"qualityAccepted":false});
        record["digest"]=serde_json::json!(crate::operative::digest_metered("artwork-localizer-calibrated-fit/1",&record,&mut |n|b.charge(n,0))?);
        Ok(Some(record))
    }
}
/// Validate a device-authenticated retained artifact against the actual
/// current signed encoder. All learned queries must use the same original
/// reference partition. Scoring uses the entire calibrated roster before
/// filtering selected K01 identities, so omission cannot inflate confidence.
pub(crate) fn infer_artifact(codec:&str,artifact:&serde_json::Value,candidate:&str,latent:&Tensor,selected:&[String],b:&mut Budget<'_>)->Result<serde_json::Value>{
    let mut unsigned=artifact.clone();
    let digest=artifact["digest"].as_str().ok_or("E_INTEGRITY: signed localizer acquisition digest")?;
    unsigned.as_object_mut().ok_or("E_INTEGRITY: retained localizer artifact")?.remove("digest");
    if artifact["schema"]!="asterion.artwork-identity-localizer-acquisition/1"||artifact["codec"]!=codec||
        artifact["qualityAccepted"]!=false||artifact["claimsCanonicalTruth"]!=false||
        digest!=crate::operative::digest_metered("artwork-identity-localizer-acquisition/1",&unsigned,&mut |n|b.charge(n,0))?{
        return Err("E_INTEGRITY: exact retained subject localizer acquisition".into());
    }
    let head:Head=serde_json::from_value(artifact["head"].clone())?;let cal:Calibration=serde_json::from_value(artifact["calibration"].clone())?;
    let queries:Vec<Query>=serde_json::from_value(artifact["queries"].clone())?;
    let partitions=artifact["sourcePartitions"].as_array().filter(|r|r.len()==4).ok_or("E_EVIDENCE: exact localizer source partitions")?;
    let mut original_roster=BTreeSet::new();let mut group_roster=BTreeSet::new();let mut sources=Vec::new();
    for (i,part) in partitions.iter().enumerate(){
        let originals:BTreeSet<String>=serde_json::from_value(part["originals"].clone())?;
        let groups:BTreeSet<String>=serde_json::from_value(part["groups"].clone())?;
        if part["partition"]!=["construction","construction","development","sealed"][i]||originals.is_empty()||groups.is_empty()||
            originals.iter().any(|v|!sha(v)||!original_roster.insert(v.clone()))||groups.iter().any(|v|v.is_empty()||!group_roster.insert(v.clone())){
            return Err("E_EVIDENCE: disjoint original and related-source groups in retained localizer".into());
        }sources.push(originals);
    }
    let review=&artifact["sealedReview"];
    let cal_hash=crate::operative::digest_metered("artwork-identity-localizer-calibration/1",&serde_json::to_value(&cal)?,&mut |n|b.charge(n,0))?;
    if review["schema"]!="asterion.artwork-identity-localizer-sealed-review/1"||review["headSha256"]!=head.digest(b)?||
        review["calibrationSha256"]!=cal_hash||review["accepted"]!=false||review["backgroundAccuracyEstablished"]!=false||
        review["claimsCanonicalTruth"]!=false||head.fitted_originals.iter().any(|s|!sources[1].contains(s))||
        head.fitted_reference_originals.iter().any(|s|!sources[0].contains(s))||cal.originals!=sources[2]||
        serde_json::from_value::<BTreeSet<String>>(review["originals"].clone())?!=sources[3]||
        queries.iter().flat_map(|q|&q.original_sha256).any(|s|!sources[0].contains(s))||
        selected.len()<2||selected.iter().collect::<BTreeSet<_>>().len()!=selected.len()||
        selected.iter().any(|id|!queries.iter().any(|q|&q.identity==id)){
        return Err("E_EVIDENCE: exact actual acquired query roster and independent sealed localizer proof".into());
    }
    // The host retains separate real quality admission; the native
    // artifact never turns an evaluation report into owner acceptance.
    let predictions=head.infer(codec,candidate,latent,&queries,&cal,b)?;
    let mut cells=Vec::with_capacity(predictions.len());
    for pred in predictions{cells.push(pred.and_then(|j|selected.iter().position(|id|id==&queries[j].identity)));}
    Ok(serde_json::json!({"schema":"asterion.artwork-tentative-subject-support/1","codec":codec,"artifactDigest":digest,"candidateSha256":candidate,
        "identities":selected,"grid":[latent.shape[3],latent.shape[2]],"cells":cells,"claimsCanonicalTruth":false,"backgroundAccuracyEstablished":false,"authoredBounds":false}))
}

/// Independent reference-conditioned transfer uses the SAME fitted channel-pair
/// weights. No optimizer executes on held identities. Each held cohort has
/// separate reference and probe original/work populations. The complete fitted
/// query roster remains in scoring as confusers (never held-out positives).
pub(crate) const TRANSFER_POLICY:&str="exact-original-held-identity-localizer/1";
const TRANSFER_ARTIFACT:&str="asterion.artwork-identity-localizer-transfer/1";
const TRANSFER_CAL:&str="asterion.artwork-identity-localizer-transfer-calibration/1";

fn partition(bank:&[Course],role:&str,purpose:&str)->Result<serde_json::Value>{
    if bank.is_empty()||bank.iter().any(|r|r.partition!=role){return Err("E_EVIDENCE: exact reference-conditioned original partition".into());}
    Ok(serde_json::json!({"partition":role,"purpose":purpose,
        "originals":bank.iter().map(|r|r.original.clone()).collect::<BTreeSet<_>>(),
        "groups":bank.iter().flat_map(|r|r.groups.iter().cloned()).collect::<BTreeSet<_>>(),
        "identities":bank.iter().flat_map(|r|r.identities.iter().cloned()).collect::<BTreeSet<_>>(),
        "courseDigests":bank.iter().map(|r|&r.digest).collect::<Vec<_>>()}))
}
fn roster(v:&serde_json::Value,key:&str)->Result<BTreeSet<String>>{
    let rows=v[key].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual transfer partition roster")?;
    let result:BTreeSet<String>=serde_json::from_value(v[key].clone())?;
    if result.len()!=rows.len()||result.iter().any(String::is_empty){return Err("E_EVIDENCE: unique actual transfer partition values".into());}
    Ok(result)
}
fn independent_transfer(parts:&[serde_json::Value],n:usize)->Result<BTreeSet<String>>{
    if parts.len()!=n||!matches!(n,2|4|6){return Err("E_EVIDENCE: exact transfer source partitions".into());}
    let roles=["construction","construction","development","development","sealed","sealed"];
    let mut roots=BTreeSet::new();let mut groups=BTreeSet::new();
    let mut identities=BTreeSet::new();let mut cohort=BTreeSet::new();
    for (i,p) in parts.iter().enumerate(){
        if p["partition"]!=roles[i]||(i>=2&&p["purpose"]!=if i%2==0{"reference"}else{"probe"}){return Err("E_SCOPE: transfer reference/probe partitions".into());}
        let current=roster(p,"identities")?;
        if roster(p,"originals")?.into_iter().any(|v|!sha(&v)||!roots.insert(v))||
            roster(p,"groups")?.into_iter().any(|v|!groups.insert(v)){
            return Err("E_EVIDENCE: transfer original/work groups overlap".into());
        }
        // References and probes must share some identities WITHIN their phase,
        // but no identity (including actual associated and reviewed other
        // identities) may occur in multiple training/development/sealed phases.
        cohort.extend(current);
        if i%2==1{
            if cohort.iter().any(|id|identities.contains(id)){return Err("E_EVIDENCE: whole held identity appears in a prior transfer cohort".into());}
            identities.append(&mut cohort);
        }
    }
    Ok(identities)
}
fn transfer_digest(domain:&str,v:&serde_json::Value,b:&mut Budget<'_>)->Result<String>{
    let mut unsigned=v.clone();
    unsigned.as_object_mut().ok_or("E_INTEGRITY: exact transfer artifact")?.remove("digest");
    crate::operative::digest_metered(domain,&unsigned,&mut |n|b.charge(n,0))
}
fn transfer_bank(reference:&[Course],probe:&[Course],head:&Head,confusers:&[Query],b:&mut Budget<'_>)->Result<Option<(Vec<Query>,Vec<Vec<usize>>,BTreeSet<String>)>>{
    let novel=reference_queries(reference,head.width,b)?;
    if novel.len()<2||novel.iter().any(|q|confusers.iter().any(|c|c.identity==q.identity)){return Ok(None);}
    let novel_ids=novel.iter().map(|q|q.identity.clone()).collect::<BTreeSet<_>>();
    let mut all=confusers.to_vec();let offset=all.len();all.extend(novel);
    let mut observed=BTreeSet::new();let mut other=0usize;
    let labels=probe.iter().map(|r|{
        r.labels.iter().map(|v|match v {
            None=>UNKNOWN,
            Some(id) if novel_ids.contains(id)=>{
                observed.insert(id.clone());all.iter().enumerate().skip(offset).find(|(_,q)|&q.identity==id).unwrap().0
            }
            Some(_)=>{other+=1;OTHER}
        }).collect::<Vec<_>>()
    }).collect::<Vec<_>>();
    if other==0||observed!=novel_ids{return Ok(None);}
    Ok(Some((all,labels,novel_ids)))
}
/// Construction identities are exact actual review/context rosters retained
/// by the new fit. Historical frozen fits lacking those evidence fields can
/// still qualify closed-set guidance, but not a whole-identity transfer claim.
pub(crate) fn evaluate_transfer(codec:&str,frozen:&serde_json::Value,role:&str,refs:&[serde_json::Value],probes:&[serde_json::Value],previous:Option<&serde_json::Value>,b:&mut Budget<'_>)->Result<Option<serde_json::Value>>{
    if frozen["schema"]!="asterion.artwork-identity-localizer-frozen-fit/1"||frozen["codec"]!=codec||frozen["evaluationAccessed"]!=false||
        frozen["digest"]!=transfer_digest("artwork-identity-localizer-frozen-fit/1",frozen,b)?{return Err("E_INTEGRITY: exact transfer frozen fit".into());}
    let mut parts=frozen["sourcePartitions"].as_array().filter(|r|r.len()==2).ok_or("E_EVIDENCE: transfer construction partitions")?.clone();
    if parts.iter().any(|p|p.get("identities").is_none()){return Ok(None);}
    independent_transfer(&parts,2)?;
    let head:Head=serde_json::from_value(frozen["head"].clone())?;
    let confusers:Vec<Query>=serde_json::from_value(frozen["queries"].clone())?;
    let refs=courses(refs,codec,b)?;let probes=courses(probes,codec,b)?;
    let refpart=partition(&refs,role,"reference")?;let probepart=partition(&probes,role,"probe")?;
    let Some((queries,targets,novel))=transfer_bank(&refs,&probes,&head,&confusers,b)?else{return Ok(None)};
    let actual=probes.iter().zip(&targets).map(|(c,t)|(c.original.as_str(),&c.latent,queries.as_slice(),t.as_slice())).collect::<Vec<_>>();
    match role{
        "development" if previous.is_none()=>{
            parts.extend([refpart.clone(),probepart.clone()]);
            independent_transfer(&parts,4)?;
            let Some(cal)=head.calibrate(codec,&actual,b)?else{return Ok(None)};
            let mut r=serde_json::json!({"schema":TRANSFER_CAL,"codec":codec,"frozenDigest":frozen["digest"],"calibration":cal,
                "partitions":[refpart,probepart],"queryIdentities":novel,"queryCount":novel.len(),"qualityAccepted":false});
            r["digest"]=serde_json::json!(transfer_digest("artwork-identity-transfer-calibration/1",&r,b)?);Ok(Some(r))
        }
        "sealed"=>{
            let p=previous.ok_or("E_EVIDENCE: independent transfer development certificate")?;
            if p["schema"]!=TRANSFER_CAL||p["codec"]!=codec||p["frozenDigest"]!=frozen["digest"]||p["queryCount"]!=novel.len()||
                p["qualityAccepted"]!=false||p["digest"]!=transfer_digest("artwork-identity-transfer-calibration/1",p,b)?{
                return Err("E_INTEGRITY: exact transferable calibration and qualified query count".into());
            }
            let prior=p["partitions"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: actual transfer calibration source split")?;
            parts.extend(prior.iter().cloned());parts.extend([refpart,probepart]);
            let ids=independent_transfer(&parts,6)?;
            let cal:Calibration=serde_json::from_value(p["calibration"].clone())?;
            if cal.originals!=roster(&parts[3],"originals")?{return Err("E_EVIDENCE: transfer calibration probe originals".into());}
            let reviewed=head.sealed_review(codec,&cal,&actual,b)?;
            // Each actual held-out reference identity must be measured and
            // positively recognized; no aggregate coverage can hide a failure.
            if novel.iter().any(|id|reviewed["identityCoverage"][id].get(1).and_then(|v|v.as_u64()).unwrap_or(0)==0){return Ok(None);}
            let mut artifact=serde_json::json!({"schema":TRANSFER_ARTIFACT,"codec":codec,"head":head,"calibration":cal,
                "queries":confusers,"sourcePartitions":parts,"excludedIdentities":ids,
                "developmentQueryIdentities":p["queryIdentities"],"sealedQueryIdentities":novel,
                "queryCount":novel.len(),"sealedReview":reviewed,"frozenDigest":frozen["digest"],
                "qualityAccepted":false,"claimsCanonicalTruth":false});
            artifact["digest"]=serde_json::json!(transfer_digest("artwork-identity-localizer-transfer/1",&artifact,b)?);Ok(Some(artifact))
        }
        _=>Err("E_SCOPE: separate whole-identity transfer development or sealed evaluation".into()),
    }
}

/// Real new references are freshly encoded from authenticated reviewed original
/// windows. They may not copy fit or evaluation identities or source groups.
/// The host independently audits transitive work-group relationships and pins
/// the exact selected K01 original SHA roster before opening any such windows.
pub(crate) fn infer_transfer(codec:&str,artifact:&serde_json::Value,candidate:&str,latent:&Tensor,selected:&[String],reference_rows:&[serde_json::Value],allowed:&serde_json::Value,b:&mut Budget<'_>)->Result<serde_json::Value>{
    if artifact["schema"]!=TRANSFER_ARTIFACT||artifact["codec"]!=codec||artifact["qualityAccepted"]!=false||artifact["claimsCanonicalTruth"]!=false||
        artifact["digest"]!=transfer_digest("artwork-identity-localizer-transfer/1",artifact,b)?||artifact["queryCount"]!=selected.len()||selected.len()<2{
        return Err("E_INTEGRITY: independently qualified held-identity localizer artifact".into());
    }
    let parts=artifact["sourcePartitions"].as_array().ok_or("E_EVIDENCE: transfer qualification sources")?;
    let excluded=independent_transfer(parts,6)?;
    if excluded!=roster(artifact,"excludedIdentities")?||selected.iter().collect::<BTreeSet<_>>().len()!=selected.len()||
        selected.iter().any(|id|excluded.contains(id)){return Err("E_EVIDENCE: requested Character is not genuinely unseen to transfer qualification".into());}
    let head:Head=serde_json::from_value(artifact["head"].clone())?;let cal:Calibration=serde_json::from_value(artifact["calibration"].clone())?;
    let sealed=&artifact["sealedReview"];
    let novel=roster(artifact,"sealedQueryIdentities")?;
    let dev=roster(artifact,"developmentQueryIdentities")?;
    if novel.len()!=selected.len()||dev.len()!=selected.len()||!novel.is_disjoint(&dev)||
        !novel.is_subset(&roster(&parts[4],"identities")?)||!dev.is_subset(&roster(&parts[2],"identities")?)||
        sealed["headSha256"]!=head.digest(b)?||sealed["calibrationSha256"]!=crate::operative::digest_metered("artwork-identity-localizer-calibration/1",&serde_json::to_value(&cal)?,&mut |n|b.charge(n,0))?||
        sealed["schema"]!="asterion.artwork-identity-localizer-sealed-review/1"||sealed["accepted"]!=false||sealed["claimsCanonicalTruth"]!=false||
        sealed["backgroundAccuracyEstablished"]!=false||sealed["wrongIdentityAssignments"]!=0||sealed["falseOtherIdentityAssignments"]!=0||
        sealed["reviewedOtherIdentityCells"].as_u64().unwrap_or(0)==0||novel.iter().any(|id|sealed["identityCoverage"][id].get(1).and_then(|v|v.as_u64()).unwrap_or(0)==0)||
        roster(sealed,"originals")?!=roster(&parts[5],"originals")?||cal.originals!=roster(&parts[3],"originals")?{
        return Err("E_EVIDENCE: actual independent held identities and sealed assignment observations".into());
    }
    let mut queries:Vec<Query>=serde_json::from_value(artifact["queries"].clone())?;
    let refroots=roster(&parts[0],"originals")?;let fitroots=roster(&parts[1],"originals")?;
    let actual_reference_roots=queries.iter().flat_map(|q|q.original_sha256.iter().cloned()).collect::<BTreeSet<_>>();
    let development_refs=roster(&parts[2],"originals")?;let sealed_refs=roster(&parts[4],"originals")?;
    if queries.len()<2||!actual_reference_roots.is_subset(&refroots)||
        head.fitted_originals.iter().any(|root|!fitroots.contains(root))||
        head.fitted_reference_originals!=actual_reference_roots||
        cal.reference_originals!=actual_reference_roots.union(&development_refs).cloned().collect::<BTreeSet<_>>()||
        roster(sealed,"referenceOriginals")?!=actual_reference_roots.union(&sealed_refs).cloned().collect::<BTreeSet<_>>(){
        return Err("E_EVIDENCE: actual fitted confuser/reference bank".into());
    }
    let mut reference=courses(reference_rows,codec,b)?;
    let mut used=BTreeSet::new();
    let all_roots=parts.iter().map(|p|roster(p,"originals")).collect::<Result<Vec<_>>>()?.into_iter().flatten().collect::<BTreeSet<_>>();
    let all_groups=parts.iter().map(|p|roster(p,"groups")).collect::<Result<Vec<_>>>()?.into_iter().flatten().collect::<BTreeSet<_>>();
    let pins=allowed.as_object().ok_or("E_EVIDENCE: exact selected signed Character original roster")?;
    if pins.keys().collect::<BTreeSet<_>>()!=selected.iter().collect::<BTreeSet<_>>() {return Err("E_EVIDENCE: exactly selected Character original pins".into());}
    let mut group_owners=std::collections::BTreeMap::<String,String>::new();
    for r in &mut reference{
        if r.partition!="serving-reference"||all_roots.contains(&r.original)||r.groups.iter().any(|g|all_groups.contains(g))||
            r.identities.iter().any(|id|excluded.contains(id)){return Err("E_EVIDENCE: transfer references overlap qualified original, work or identity".into());}
        // Retain only cells of this exact selected K01's original source.
        let ids=selected.iter().filter(|id|pins[*id].as_array().is_some_and(|roots|roots.iter().any(|v|v==&r.original))).cloned().collect::<BTreeSet<_>>();
        if ids.len()!=1||!ids.is_subset(&r.identities){return Err("E_EVIDENCE: reference original is not the selected Character's reviewed source".into());}
        let identity=ids.iter().next().unwrap();
        for group in &r.groups{
            if group_owners.insert(group.clone(),identity.clone()).is_some_and(|old|old!=*identity){
                return Err("E_EVIDENCE: independent Character query original groups overlap".into());
            }
        }
        for label in &mut r.labels{if label.as_ref()!=Some(identity){*label=None;}}
        if r.labels.iter().any(Option::is_some){used.insert(r.original.clone());}
    }
    let new=reference_queries(&reference,head.width,b)?;
    if new.iter().map(|q|q.identity.clone()).collect::<BTreeSet<_>>()!=selected.iter().cloned().collect::<BTreeSet<_>>(){
        return Err("E_INCONCLUSIVE: no independently reviewed reference cells for every selected Character".into());
    }
    queries.extend(new);
    let predictions=head.infer(codec,candidate,latent,&queries,&cal,b)?;
    let cells=predictions.into_iter().map(|pred|pred.and_then(|j|selected.iter().position(|id|id==&queries[j].identity))).collect::<Vec<_>>();
    Ok(serde_json::json!({"schema":"asterion.artwork-tentative-subject-support/1","codec":codec,"artifactDigest":artifact["digest"],"candidateSha256":candidate,
        "identities":selected,"grid":[latent.shape[3],latent.shape[2]],"cells":cells,"claimsCanonicalTruth":false,"backgroundAccuracyEstablished":false,"authoredBounds":false,
        "referenceConditionedTransfer":true,"referenceOriginals":used}))
}

/// Source adapter intentionally demands an exact known query roster. Native
/// acquisition callers must bind the course's original and codec masters,
/// run both fit and independent sealed partitions, and publish only after
/// independently measured assignment/coverage and false-positive results.
/// No unlabeled source pixel becomes a target or synthetic background.
pub(crate) fn reviewed_targets(source:&serde_json::Value,original:&str,observation:&serde_json::Value,raster_shape:&[usize],visibility:&[f32],latent_shape:&[usize],queries:&[Query],b:&mut Budget<'_>)->Result<Option<Vec<usize>>>{
    let ids=queries.iter().map(|q|q.identity.clone()).collect::<Vec<_>>();
    super::reviewed_regions::localization_cells(source,original,observation,raster_shape,visibility,latent_shape,&ids,b)
}

#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn d(c:char)->String{std::iter::repeat(c).take(64).collect()}
    #[test]fn true_fit_changes_unknown_safe_identity_scores_and_query_order()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let codec=d('a');let source=d('b');let mut head=Head::new(codec.clone(),2,&mut b)?;
        let latent=Tensor::new(vec![1,2,1,4],vec![2.,-2.,0.,100.,-2.,2.,0.,100.])?;
        let q=vec![Query{identity:"first".into(),original_sha256:vec![d('c')],reference:vec![2.,-2.]},
            Query{identity:"second".into(),original_sha256:vec![d('d')],reference:vec![-2.,2.]}];
        let teacher=[0,1,OTHER,UNKNOWN];let first=head.teach(&codec,&source,&latent,&q,&teacher,0.5,&mut b)?.unwrap();
        let mut last=first;
        for _ in 0..80{last=head.teach(&codec,&source,&latent,&q,&teacher,0.5,&mut b)?.unwrap();}
        assert!(last<first);assert_eq!(head.candidate(&latent,&q,4,0).0,0);assert_eq!(head.candidate(&latent,&q,4,1).0,1);
        let reverse=vec![q[1].clone(),q[0].clone()];assert_eq!(head.candidate(&latent,&reverse,4,0).0,1);
        // Unreviewed last cell has no loss contribution, whatever its pixels.
        let changed=Tensor::new(vec![1,2,1,4],vec![2.,-2.,0.,-100.,-2.,2.,0.,-100.])?;
        let mut a=head.clone();let mut z=head.clone();
        assert_eq!(a.teach(&codec,&source,&latent,&q,&teacher,0.5,&mut b)?,z.teach(&codec,&source,&changed,&q,&teacher,0.5,&mut b)?);
        assert_eq!(a.weights,z.weights);
        // Exact fit-original cannot masquerade as independent calibration.
        assert!(head.calibrate(&codec,&[(&source,&latent,&q,&teacher)],&mut b).is_err());
        Ok(())
    }
    #[test]fn frozen_reference_transfer_measures_distinct_held_identities_without_refitting()->Result<()>{
        // Numerical contract fixture only: never a claim about a real
        // Character, learned artwork competence or device qualification.
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let codec=d('a');let hash=|n:u64|format!("{n:064x}");
        let mut head=Head::new(codec.clone(),2,&mut b)?;
        head.weights=vec![0.,0.,-1.,-1.,1.];head.steps=1;
        head.fitted_originals.insert(hash(3));head.fitted_reference_originals.extend([hash(1),hash(2)]);
        let confusers=vec![Query{identity:"fit-a".into(),original_sha256:vec![hash(1)],reference:vec![2.,2.]},
            Query{identity:"fit-b".into(),original_sha256:vec![hash(2)],reference:vec![-2.,-2.]}];
        let parts=serde_json::json!([
            {"partition":"construction","originals":[hash(1),hash(2)],"groups":["ref-a","ref-b"],"identities":["fit-a","fit-b"]},
            {"partition":"construction","originals":[hash(3)],"groups":["fit"],"identities":["fit-a","fit-b"]}]);
        let mut frozen=serde_json::json!({"schema":"asterion.artwork-identity-localizer-frozen-fit/1","codec":codec,"head":head,
            "sourcePartitions":parts,"evaluationAccessed":false,"queries":confusers});
        frozen["digest"]=serde_json::json!(transfer_digest("artwork-identity-localizer-frozen-fit/1",&frozen,&mut b)?);
        let row=|id:&str,role:&str,n:u64,v:[f32;2],b:&mut Budget<'_>|->Result<serde_json::Value>{
            let root=hash(n);let latent=Tensor::new(vec![1,2,1,1],v.to_vec())?;
            course(&codec,&root,&serde_json::json!({"metadataRevision":hash(n+100)}),&serde_json::json!({"window":{}}),
                &serde_json::json!({"sampleDigest":root,"groups":[format!("work-{n}")],"evidence":[root],"partition":role}),&latent,&[id.to_owned()],&[0],b)
        };
        let dev_refs=vec![row("dev-a","development",4,[2.,-2.],&mut b)?,row("dev-b","development",5,[-2.,2.],&mut b)?];
        let dev_probes=vec![row("dev-a","development",6,[2.,-2.],&mut b)?,row("dev-b","development",7,[-2.,2.],&mut b)?,
            row("dev-other","development",8,[0.,0.],&mut b)?];
        let calibration=evaluate_transfer(&codec,&frozen,"development",&dev_refs,&dev_probes,None,&mut b)?.expect("complete configured transfer fixture");
        let sealed_refs=vec![row("test-a","sealed",9,[2.,-2.],&mut b)?,row("test-b","sealed",10,[-2.,2.],&mut b)?];
        let sealed_probes=vec![row("test-a","sealed",11,[2.,-2.],&mut b)?,row("test-b","sealed",12,[-2.,2.],&mut b)?,
            row("test-other","sealed",13,[0.,0.],&mut b)?];
        let artifact=evaluate_transfer(&codec,&frozen,"sealed",&sealed_refs,&sealed_probes,Some(&calibration),&mut b)?.expect("separate configured held identities");
        assert_eq!(artifact["sealedReview"]["correctAssignments"],2);
        assert_eq!(artifact["sealedReview"]["falseOtherIdentityAssignments"],0);
        let serving=vec![row("new-a","serving-reference",14,[2.,-2.],&mut b)?,row("new-b","serving-reference",15,[-2.,2.],&mut b)?];
        let selected=vec!["new-a".into(),"new-b".into()];let allowed=serde_json::json!({"new-a":[hash(14)],"new-b":[hash(15)]});
        let candidate=Tensor::new(vec![1,2,1,3],vec![2.,-2.,0.,-2.,2.,0.])?;
        let result=infer_transfer(&codec,&artifact,&hash(16),&candidate,&selected,&serving,&allowed,&mut b)?;
        assert_eq!(result["cells"],serde_json::json!([0,1,null]));
        assert_eq!(artifact["head"],frozen["head"]); // no evaluation optimizer.
        assert!(infer_transfer(&codec,&artifact,&hash(16),&candidate,&["dev-a".into(),"new-b".into()],&serving,&allowed,&mut b).is_err());
        let mut overlapping=artifact["sourcePartitions"].as_array().unwrap().clone();
        overlapping[4]["identities"]=serde_json::json!(["dev-a","test-b"]);
        assert!(independent_transfer(&overlapping,6).is_err());
        Ok(())
    }

}
