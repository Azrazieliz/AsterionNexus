//! Learned CH retrieval geometry, separate from canonical graph/open-set
//! calibration. Within-identity variation across reviewed original views
//! reduces the importance of unstable feature axes. Actual source-disjoint
//! ranking on held-out reviewed originals decides whether the alternative
//! geometry improves retrieval. Neither rankings nor empirical frontiers
//! are calibrated identity probabilities or exclusion authority.
use super::{Budget,Result,Value,json,normalize,adapt,retain_weighted_mode,Mode,vector};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

#[path="native_identity_descriptor.rs"]mod descriptor;
#[path="native_identity_interpolation.rs"]mod interpolation;
#[path="native_identity_transfer_metric.rs"]mod transfer;

const SCHEMA:&str="asterion.e08-identity-metric/1";

pub(super) fn identity(term:&str)->bool{
    term.strip_prefix("CH").is_some_and(|s|!s.is_empty()&&s.bytes().all(|b|b.is_ascii_digit()))
}
pub(super) struct Sample<'a>{
    pub identity:&'a str,
    pub source:&'a str,
    pub embedding:&'a [f64],
}
impl Sample<'_>{
    fn held(&self)->bool{
        // Fixed source-based partition, never picked for favorable results.
        // Every subject of the exact same original remains on one side.
        self.source.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))
    }
}
fn bits(values:&[f64])->Vec<u64>{values.iter().map(|v|if *v==0.{0}else{v.to_bits()}).collect()}
pub(super) fn weighted(x:&mut [f64],weights:&[f64])->Result<bool>{
    if x.len()!=weights.len()||weights.iter().any(|v|!v.is_finite()||*v<=0.){
        return Err("E_SHAPE: learned identity feature weighting".into());
    }
    for (x,w) in x.iter_mut().zip(weights){*x*=w;}
    Ok(normalize(x))
}
pub(super) struct Active<'a>{
    pub weights:Vec<f64>,
    pub frontier:usize,
    bank:&'a serde_json::Map<String,Value>,
}
impl Active<'_>{
    pub(super) fn contains(&self,identity:&str)->bool{self.bank.contains_key(identity)}
    pub(super) fn positive(&self,x:&[f64],identity:&str,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let rows=self.bank.get(identity).and_then(Value::as_array).filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: exact assessed identity prototype roster")?;
        let mut best=-2_f64;
        for row in rows{
            b.charge(x.len()as u64*4,c)?;
            let mut direction=vector(row)?;
            if direction.len()!=x.len()||!weighted(&mut direction,&self.weights)?{return Err("E_SHAPE: assessed identity prototype".into());}
            best=best.max(x.iter().zip(direction).map(|(x,y)|x*y).sum::<f64>().clamp(-1.,1.));
        }
        Ok(best)
    }
}
pub(super) fn activated(model:&Value,dimension:usize)->Result<Option<Active<'_>>>{
    let metric=&model["identityMetric"];
    if metric.is_null()||metric["state"]!="qualified-retrieval-priority"{return Ok(None);}
    if metric["schema"]!=SCHEMA||metric["canonicalWrite"]!=false||metric["confidenceCalibrated"]!=false||
        metric["exclusionAuthority"]!=false||metric["sourceDisjoint"]!=true{
        return Err("E_SCOPE: exact learned identity retrieval geometry".into());
    }
    let weights=vector(&metric["weights"])?;
    if weights.len()!=dimension||weights.iter().any(|v|*v<=0.){return Err("E_SHAPE: learned identity metric extent".into());}
    let bank=metric["fitModes"].as_object().filter(|v|!v.is_empty()&&v.keys().all(|id|identity(id)))
        .ok_or("E_EVIDENCE: frozen assessed identity prototype roster")?;
    let frontier=usize::try_from(metric["heldOutRecallFrontier"].as_u64().filter(|n|*n>0&&*n<=bank.len()as u64)
        .ok_or("E_EVIDENCE: measured retrieval rank frontier")?)?;
    Ok(Some(Active{weights,frontier,bank}))
}

// Distinct reviewed views remain available to retrieval; a prolific
// source group is not a larger vote in the learned identity geometry.
fn source_counts<'a>(samples:&[&Sample<'a>],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,u64>>{
    let mut counts=BTreeMap::<&str,u64>::new();
    for row in samples{
        b.charge(1,c)?;
        if !counts.contains_key(row.source){b.reserve(128)?;}
        let n=counts.entry(row.source).or_default();
        *n=n.checked_add(1).ok_or("E_LIMIT: identity source views")?;
    }
    Ok(counts)
}
fn basis(samples:&[&Sample<'_>],b:&mut Budget,c:&AtomicBool)->Result<Vec<Mode>>{
    let counts=source_counts(samples,b,c)?;
    let mut modes=Vec::new();
    for row in samples{retain_weighted_mode(&mut modes,row.embedding,1./counts[row.source]as f64,b,c)?;}
    b.release(counts.len()as u64*128);
    Ok(modes)
}
fn rank(query:&Sample<'_>,bank:&BTreeMap<&str,Vec<Mode>>,weights:Option<&[f64]>,population:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let transform=|x:&mut [f64]|if let Some(weights)=weights{weighted(x,weights)}else{adapt(x,population)};
    let mut x=query.embedding.to_vec();if !transform(&mut x)?{return Err("E_NUMERIC: held-out identity query".into());}
    let mut scores=BTreeMap::<&str,f64>::new();
    for (&identity,modes) in bank{
        let mut best=-2.;
        for mode in modes{
            b.charge(x.len()as u64*4,c)?;
            let mut v=mode.direction.clone();
            if !transform(&mut v)?{continue;}
            let score=x.iter().zip(v).map(|(x,y)|x*y).sum::<f64>();
            if !score.is_finite(){return Err("E_NUMERIC: held-out identity similarity".into());}
            best=f64::max(best,score);
        }
        scores.insert(identity,best);
    }
    let own=*scores.get(query.identity).ok_or("E_EVIDENCE: held-out identity has no fit roster")?;
    // A tied different identity can be ranked ahead; do not inflate recall
    // using a deterministic alphabetic tie break.
    Ok(1+scores.iter().filter(|(id,score)|**id!=query.identity&&**score>=own).count())
}

/// Hold one exact transformed mode bank per comparison geometry, when the
/// actual remaining grant permits. Held-out originals reuse immutable fit
/// representations rather than normalizing the same prototype repeatedly.
type FrozenRankBank<'a>=BTreeMap<&'a str,Vec<Vec<f64>>>;
fn prepare_bank<'a>(bank:&BTreeMap<&'a str,Vec<Mode>>,weights:Option<&[f64]>,population:&Value,b:&mut Budget,c:&AtomicBool)->Result<FrozenRankBank<'a>>{
    let mut prepared=BTreeMap::new();
    for (&id,modes) in bank{
        b.reserve(128+id.len()as u64)?;let mut rows=Vec::new();
        for row in modes{
            b.charge(row.direction.len()as u64*3,c)?;
            b.reserve(row.direction.len()as u64*8+32)?;
            let mut v=row.direction.clone();
            let valid=if let Some(weights)=weights{weighted(&mut v,weights)?}else{adapt(&mut v,population)?};
            if valid{rows.push(v);}
        }
        prepared.insert(id,rows);
    }
    Ok(prepared)
}
fn prepared_rank(query:&Sample<'_>,bank:&FrozenRankBank<'_>,weights:Option<&[f64]>,population:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let mut x=query.embedding.to_vec();
    let valid=if let Some(weights)=weights{weighted(&mut x,weights)?}else{adapt(&mut x,population)?};
    if !valid{return Err("E_NUMERIC: held-out identity query".into());}
    let score=|rows:&Vec<Vec<f64>>,b:&mut Budget|->Result<f64>{
        let mut best=-2_f64;for row in rows{
            b.charge(x.len()as u64,c)?;
            let dot=x.iter().zip(row).map(|(x,y)|x*y).sum::<f64>();
            if !dot.is_finite(){return Err("E_NUMERIC: held-out identity similarity".into());}
            best=best.max(dot);
        }Ok(best)
    };
    let own=score(bank.get(query.identity).ok_or("E_EVIDENCE: held-out identity has no fit roster")?,b)?;
    let mut rank=1;for (&id,rows)in bank{
        if id!=query.identity&&score(rows,b)?>=own{rank+=1;}
    }Ok(rank)
}

pub(super) fn fit(samples:&[Sample<'_>],population:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let Some(first)=samples.first()else{return Ok(Value::Null)};
        let d=first.embedding.len();
        if samples.iter().any(|row|row.embedding.len()!=d){return Err("E_SHAPE: compatible CH feature space".into());}
        let mut train=BTreeMap::<&str,Vec<&Sample<'_>>>::new();
        let mut distinct=BTreeSet::<(&str,Vec<u64>)>::new();
        let mut training_vectors=BTreeSet::<Vec<u64>>::new();
        let mut training_sources=BTreeSet::new();
        let mut held=Vec::new();
        for row in samples{
            b.charge(d as u64,c)?;
            if row.held(){held.push(row);continue;}
            let key=bits(row.embedding);
            if distinct.insert((row.identity,key.clone())){
                b.reserve((d as u64).checked_mul(16).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: independent identity fitting evidence")?)?;
                training_vectors.insert(key);training_sources.insert(row.source);
                train.entry(row.identity).or_default().push(row);
            }
        }
        let independent=|v:&Vec<&Sample<'_>>|v.iter().map(|row|row.source).collect::<BTreeSet<_>>().len()>=2;
        let multi=train.values().filter(|v|independent(v)).count();
        if multi<2{return Ok(json!({"schema":SCHEMA,"state":"insufficient-multiview-fit","fitIdentities":train.len(),
            "multiViewIdentities":multi,"confidenceCalibrated":false,"canonicalWrite":false,"exclusionAuthority":false}));}
        // Learn variance from identity-balanced actual fit classes. A
        // direction that changes extensively across same-identity views but
        // does not distinguish their population centers loses influence.
        let bytes=(d as u64).checked_mul(8*7).ok_or("E_LIMIT: identity metric moments")?;
        b.reserve(bytes)?;
        let mut means=Vec::<Vec<f64>>::new();
        let mut within=vec![0.;d];
        for group in train.values().filter(|v|independent(v)){
            b.reserve((d as u64).checked_mul(8).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: identity class means")?)?;
            let counts=source_counts(group,b,c)?;
            let n=counts.len()as f64;
            let mut mean=vec![0.;d];
            for row in group{
                b.charge(d as u64,c)?;
                let weight=1./(counts[row.source]as f64*n);
                for (m,x) in mean.iter_mut().zip(row.embedding){*m+=x*weight;}
            }
            for row in group{
                b.charge(d as u64,c)?;
                let weight=1./(counts[row.source]as f64*n*multi as f64);
                for ((w,x),m) in within.iter_mut().zip(row.embedding).zip(&mean){*w+=(x-m).powi(2)*weight;}
            }
            b.release(counts.len()as u64*128);
            means.push(mean);
        }
        let mut center=vec![0.;d];let mut between=vec![0.;d];
        for mean in &means{b.charge(d as u64,c)?;for (m,x) in center.iter_mut().zip(mean){*m+=x/multi as f64;}}
        for mean in &means{b.charge(d as u64,c)?;for ((v,x),m) in between.iter_mut().zip(mean).zip(&center){*v+=(x-m).powi(2)/multi as f64;}}
        let peak=within.iter().zip(&between).map(|(w,z)|w+z).fold(0.,f64::max);
        if !peak.is_finite()||peak==0.{return Ok(Value::Null);}
        // Positive regularization uses observed variance scale. Shrink
        // estimates toward neutral weights with scarce source information.
        // Neither the representation nor priority frontier has a size cap.
        let ridge=(peak*0.01).max(f64::MIN_POSITIVE);
        let n=training_sources.len()as f64;
        let retained=n/(n+d as f64);
        let mut weights=within.iter().zip(&between).map(|(w,z)|((1.-retained)+retained*(z+ridge)/(w+ridge)).sqrt()).collect::<Vec<_>>();
        let mean=weights.iter().sum::<f64>()/d as f64;
        for w in &mut weights{*w/=mean;}
        if weights.iter().any(|w|!w.is_finite()||*w<=0.){return Err("E_NUMERIC: learned identity metric".into());}
        let mut bank=BTreeMap::new();
        for (&identity,group) in &train{bank.insert(identity,basis(group,b,c)?);}
        let prepared_extent=bank.values().try_fold(0u64,|sum,rows|{
            let bytes=rows.iter().try_fold(128u64,|n,row|n.checked_add(row.direction.len()as u64*8+32).ok_or("E_LIMIT: frozen fit geometry"))?;
            sum.checked_add(bytes).ok_or("E_LIMIT: frozen fit geometry")
        })?.checked_mul(3).ok_or("E_LIMIT: frozen fit geometries")?;
        // Reserve headroom for actual remaining held-out and descriptor
        // work. This is a memory strategy, not an evidence count cutoff.
        let prepared=if held.len()>1&&prepared_extent<=b.max_bytes.saturating_sub(b.live_bytes)/2{
            Some([prepare_bank(&bank,None,&Value::Null,b,c)?,prepare_bank(&bank,None,population,b,c)?,
                prepare_bank(&bank,Some(&weights),&Value::Null,b,c)?])
        }else{None};
        let bank_prepared=prepared.is_some();
        let mut tested=BTreeMap::<&str,Vec<(usize,usize,usize)>>::new();
        let mut evaluated_identities=BTreeSet::new();
        let mut duplicates=0usize;let mut unseen=0usize;
        let mut held_vectors=BTreeSet::<(&str,Vec<u64>)>::new();
        let mut evaluated=Vec::new();
        let mut max_rank=0usize;let mut improved=0usize;let mut regressed=0usize;
        for row in held{
            b.charge(d as u64,c)?;
            // Exact feature duplicates cannot certify new retrieval even if
            // an image was renamed or re-encoded. Other related artworks
            // require lineage not present in the ordinary review ledger.
            let key=bits(row.embedding);
            if training_vectors.contains(&key)||!held_vectors.insert((row.identity,key)){
                duplicates+=1;continue;
            }
            b.reserve((d as u64).checked_mul(8).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: held-out identity evidence")?)?;
            if !bank.contains_key(row.identity){unseen+=1;continue;}
            let (raw,baseline,proposed)=if let Some(prepared)=&prepared{
                (prepared_rank(row,&prepared[0],None,&Value::Null,b,c)?,prepared_rank(row,&prepared[1],None,population,b,c)?,
                 prepared_rank(row,&prepared[2],Some(&weights),&Value::Null,b,c)?)
            }else{
                (rank(row,&bank,None,&Value::Null,b,c)?,rank(row,&bank,None,population,b,c)?,
                 rank(row,&bank,Some(&weights),&Value::Null,b,c)?)
            };
            max_rank=max_rank.max(proposed);
            evaluated.push((row,raw,baseline,proposed));
            tested.entry(row.source).or_default().push((raw,baseline,proposed));
            evaluated_identities.insert(row.identity);
        }
        drop(prepared);
        if bank_prepared {
            // The immutable prepared banks are no longer live; release
            // their measured shape allocation before the next specialist.
            let bytes=bank.iter().map(|(id,rows)|128+id.len()as u64+rows.iter().map(|r|r.direction.len()as u64*8+32).sum::<u64>()).sum::<u64>()*3;
            b.release(bytes);
        }
        // Every source counts once even if multiple subjects were reviewed.
        // A regression on any held-out subject of that source blocks metric
        // promotion; a favorable average cannot hide a new lost identity.
        for group in tested.values(){
            if group.iter().any(|&(raw,old,new)|new>raw||new>old){regressed+=1;}
            else if group.iter().any(|&(_,old,new)|new<old){improved+=1;}
        }
        let mut receipt=json!({"schema":SCHEMA,"state":if evaluated_identities.len()>=2&&improved>0&&regressed==0{
            "qualified-retrieval-priority"}else{"unresolved-retrieval-gain"},
            "fitIdentities":train.len(),"multiViewIdentities":multi,"fitOriginals":training_sources.len(),
            "heldOutOriginals":tested.len(),"heldOutIdentities":evaluated_identities.len(),"improvedOriginals":improved,
            "regressedOriginals":regressed,"exactFeatureDuplicatesExcluded":duplicates,"unseenFitIdentityExcluded":unseen,
            "heldOutRecallFrontier":max_rank,"sourceDisjoint":true,"partition":"reviewed-source-group-first-hex-nibble-mod4/1",
            "assessment":"local-reviewed-source-group-rank-not-independent-work-or-open-set-calibration",
            "sourceViewWeighting":"one-vote-per-reviewed-source-group-and-identity",
            "fitModePreparation":if bank_prepared{"immutable-transformed-banks"}else{"streaming-exact-transformation"},
            "confidenceCalibrated":false,"qualityAccepted":false,"canonicalWrite":false,"exclusionAuthority":false});
        // Independently fit and assess the expanded descriptor. The base
        // metric is retained even if the expanded learned space exceeds
        // the remaining resource grant, is unsupported, or fails review.
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let expanded=descriptor::fit(&train,&evaluated,&weights,&mut sub,c);
        b.charge(sub.work,c)?;
        receipt["descriptor"]=match expanded{
            Ok(v)=>v,Err(e) if e.to_string().starts_with("E_BUDGET")=>json!({"state":"descriptor-resource-pending",
                "confidenceCalibrated":false,"canonicalWrite":false,"exclusionAuthority":false}),
            Err(e)=>return Err(e)};
        let mut sub=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work));
        let alternate=interpolation::fit(&train,&evaluated,&weights,&mut sub,c);b.charge(sub.work,c)?;
        receipt["viewInterpolation"]=match alternate{Ok(v)=>v,
            Err(e) if e.to_string().starts_with("E_BUDGET")||e.to_string().starts_with("E_RESOURCE")=>json!({"state":"interpolation-resource-pending"}),
            Err(e)=>return Err(e)};
        if receipt["state"]=="qualified-retrieval-priority"{
            let mut promoted=receipt;promoted["weights"]=json!(weights);
            // The runtime uses this exact evaluated fit-only CH bank for
            // the rank frontier. Held-out views are not silently folded
            // into this particular calibrated-priority representation.
            promoted["fitModes"]=json!(bank.into_iter().map(|(id,modes)|(id,
                modes.into_iter().map(|mode|mode.direction).collect::<Vec<_>>())).collect::<BTreeMap<_,_>>());
            Ok(promoted)
        }else{Ok(receipt)}
    })
}

pub(super) fn fit_identity_transfer(samples:&[Sample<'_>],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    transfer::fit(samples,b,c)
}
pub(super) fn identity_transfer_priority(model:&Value,embedding:&[f64],source:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    let group=model["reviewSourceGroupAliases"][source].as_str().unwrap_or(source);
    transfer::priority(&model["identityMetric"]["identityTransferMetric"],embedding,group,b,c)
}

pub(super) fn interpolation_priority(model:&Value,embedding:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    interpolation::retrieve(&model["identityMetric"]["viewInterpolation"],embedding,b,c)
}
pub(super) fn descriptor_priority(model:&Value,embedding:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    descriptor::retrieve(&model["identityMetric"]["descriptor"],embedding,b,c)
}

#[cfg(test)]
mod tests{
    use super::*;
    struct Fixture{identity:String,source:String,embedding:Vec<f64>}
    fn sample(id:&str,source:&str,mut x:Vec<f64>)->Fixture{
        assert!(normalize(&mut x));Fixture{identity:id.into(),source:source.repeat(64),embedding:x}
    }
    fn references(rows:&[Fixture])->Vec<Sample<'_>>{rows.iter().map(|r|Sample{
        identity:&r.identity,source:&r.source,embedding:&r.embedding}).collect()}
    #[test]fn identity_mode_fit_preserves_views_without_correlated_repeat_bias(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let mut rows=vec![sample("CH1","1",vec![1.,0.,0.]),sample("CH1","2",vec![0.8,0.6,0.])];
        let base=references(&rows);
        let base_modes=basis(&base.iter().collect::<Vec<_>>(),&mut b,&c).unwrap();
        drop(base);
        // A related source can provide distinct views but its aggregate
        // contribution is still exactly one independent source vote.
        rows.extend((0..4).map(|_|sample("CH1","1",vec![1.,0.,0.])));
        let linked=references(&rows);
        let modes=basis(&linked.iter().collect::<Vec<_>>(),&mut b,&c).unwrap();
        assert_eq!(modes.len(),1);
        assert_eq!(modes[0].originals,6);
        for (x,y) in base_modes[0].direction.iter().zip(&modes[0].direction){assert!((x-y).abs()<1e-12);}
    }
    #[test]fn changes_in_style_axes_learn_from_same_identity_views_and_improve_held_out_retrieval(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let rows=vec![
            sample("CH1","1",vec![1.,0.25,0.]),sample("CH1","2",vec![-1.,0.25,0.]),
            sample("CH2","3",vec![0.,-0.25,1.]),sample("CH2","5",vec![0.,-0.25,-1.]),
            sample("CH1","4",vec![0.,0.25,1.]),sample("CH2","8",vec![1.,-0.25,0.]),
            // A re-encoded exact feature duplicate cannot contribute to the
            // held-out rank assessment.
            sample("CH1","c",vec![1.,0.25,0.]),
        ];
        let model=fit(&references(&rows),&Value::Null,&mut b,&c).unwrap();
        assert_eq!(model["state"],"qualified-retrieval-priority");
        assert_eq!(model["heldOutOriginals"],2);assert_eq!(model["improvedOriginals"],2);
        assert_eq!(model["exactFeatureDuplicatesExcluded"],1);assert_eq!(model["regressedOriginals"],0);
        let weights=vector(&model["weights"]).unwrap();
        assert!(weights[1]>weights[0]&&weights[1]>weights[2]);
        assert_eq!(model["heldOutRecallFrontier"],1);assert_eq!(model["confidenceCalibrated"],false);
    }
    #[test]fn same_original_or_single_view_cannot_qualify_identity_metric(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let rows=vec![sample("CH1","1",vec![1.,0.]),sample("CH2","2",vec![0.,1.]),sample("CH1","4",vec![0.9,0.1])];
        let model=fit(&references(&rows),&Value::Null,&mut b,&c).unwrap();
        assert_eq!(model["state"],"insufficient-multiview-fit");assert!(model["weights"].is_null());
    }
}
