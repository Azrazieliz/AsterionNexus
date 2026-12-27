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
        if observed==0||target.iter().copied().filter(|&v|v!=UNKNOWN).collect::<BTreeSet<_>>().len()<2{return Ok(None);}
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
                else{positive+=1;if let Some(j)=p{if t==j{correct+=1;}else{wrong+=1;}}}
            }
        }
        if originals.iter().any(|s|references.contains(s)){return Err("E_EVIDENCE: sealed original/reference overlap".into());}
        if positive==0||other==0{return Err("E_INCONCLUSIVE: sealed review needs actual positive and distinct known-other support".into());}
        Ok(serde_json::json!({"schema":"asterion.artwork-identity-localizer-sealed-review/1","headSha256":self.digest(b)?,
            "calibrationSha256":crate::operative::digest_metered("artwork-identity-localizer-calibration/1",&serde_json::to_value(calibration)?,&mut |n|b.charge(n,0))?,
            "originals":originals,"referenceOriginals":references,"reviewedSelectedCells":positive,"correctAssignments":correct,"wrongIdentityAssignments":wrong,
            "unresolvedSelectedCells":positive-correct-wrong,"reviewedOtherIdentityCells":other,"falseOtherIdentityAssignments":false_other,
            "unreviewedCells":unknown,"backgroundAccuracyEstablished":false,"claimsCanonicalTruth":false,"accepted":false}))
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
}
