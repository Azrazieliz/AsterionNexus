//! Optional supervised attribute geometry. Unlike identity retrieval, this
//! learns an attribute-specific signed direction from explicitly confirmed
//! presence AND absence, not from canonical attributes of a presumed CH.
use super::{Budget,Result,Value,json,normalize,retain_weighted_mode,Mode,vector};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

pub(super) struct Sample<'a>{
    pub source:&'a str,
    pub positive:bool,
    pub embedding:&'a [f64],
}
fn held(source:&str)->bool{
    source.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))
}
fn bits(xs:&[f64])->Vec<u64>{xs.iter().map(|x|if *x==0.{0}else{x.to_bits()}).collect()}
fn dot(a:&[f64],b:&[f64])->f64{a.iter().zip(b).map(|(x,y)|x*y).sum()}
fn best(x:&[f64],modes:&[Mode],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut best=-2f64;
    for m in modes{b.charge(x.len()as u64,c)?;best=best.max(dot(x,&m.direction));}
    Ok(best)
}
pub(super) fn fit(samples:&[Sample<'_>],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=(||->Result<Value>{
        let Some(first)=samples.first()else{return Ok(Value::Null)};
        let d=first.embedding.len();
        let extent=(d as u64).checked_mul(64).ok_or("E_LIMIT: attribute projection workspace")?;
        b.reserve(extent)?;
        let mut sums=[vec![0.;d],vec![0.;d]];
        let mut squares=[vec![0.;d],vec![0.;d]];
        let mut counts=[0usize;2];
        let mut modes=[Vec::new(),Vec::new()];
        let mut train_vectors=BTreeSet::new();
        let mut fit_sources=BTreeSet::new();
        let mut fit_sign_groups=[BTreeSet::new(),BTreeSet::new()];
        let mut fitting=Vec::<&Sample<'_>>::new();
        let mut group_counts=BTreeMap::<(&str,usize),u64>::new();
        for r in samples.iter().filter(|r|!held(r.source)){
            let k=usize::from(r.positive);
            b.charge((d as u64).saturating_mul(4),c)?;
            b.reserve((d as u64).checked_mul(8).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: attribute duplicate witness")?)?;
            let key=bits(r.embedding);
            // Exact repeated numerical observations across originals add no
            // independent supervision. Contradictory vectors cannot teach.
            if train_vectors.contains(&(1-k,key.clone())){return Ok(Value::Null);}
            if !train_vectors.insert((k,key)){continue;}
            counts[k]+=1;fit_sources.insert(r.source);fit_sign_groups[k].insert(r.source);
            b.reserve(16)?;
            fitting.push(r);
            let key=(r.source,k);
            if !group_counts.contains_key(&key){b.reserve(128)?;}
            let n=group_counts.entry(key).or_default();
            *n=n.checked_add(1).ok_or("E_LIMIT: reviewed attribute source views")?;
        }
        if fit_sign_groups.iter().any(|groups|groups.len()<2)||fit_sources.len()<4{return Ok(Value::Null);}
        // A related depiction can express a different legitimate view;
        // retain that direction without letting prolific sources dominate
        // the independently held source-group qualification.
        for r in fitting{
            let k=usize::from(r.positive);
            let weight=1./group_counts[&(r.source,k)]as f64;
            b.charge(d as u64,c)?;
            for j in 0..d{sums[k][j]+=r.embedding[j]*weight;squares[k][j]+=r.embedding[j].powi(2)*weight;}
            retain_weighted_mode(&mut modes[k],r.embedding,weight,b,c)?;
        }
        for k in 0..2{let n=fit_sign_groups[k].len()as f64;
            for j in 0..d{sums[k][j]/=n;squares[k][j]=(squares[k][j]/n-sums[k][j].powi(2)).max(0.);}}
        let peak=(0..d).map(|j|(squares[0][j]+squares[1][j])*0.5).fold(0.,f64::max);
        let separation=(0..d).map(|j|(sums[1][j]-sums[0][j]).powi(2)).fold(0.,f64::max);
        if separation==0.{return Ok(Value::Null);}
        let regularization=peak.max(separation)*0.05;
        // Equal treatment of the two sign classes, even when review counts
        // are imbalanced; suppress nuisance dimensions with within-class spread.
        let mut direction=(0..d).map(|j|(sums[1][j]-sums[0][j])/
            ((squares[0][j]+squares[1][j])*0.5+regularization)).collect::<Vec<_>>();
        if !normalize(&mut direction){return Ok(Value::Null);}
        let intercept=(dot(&direction,&sums[0])+dot(&direction,&sums[1]))*0.5;
        let mut tested_vectors=BTreeMap::new();
        let mut outcomes=BTreeMap::<&str,(bool,bool,bool)>::new();
        let mut held_counts=[0usize;2];
        for r in samples.iter().filter(|r|held(r.source)){
            let k=usize::from(r.positive);
            b.reserve((d as u64).checked_mul(8).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: attribute held witness")?)?;
            let key=bits(r.embedding);
            if train_vectors.contains(&(1-k,key.clone())){return Ok(Value::Null);}
            if train_vectors.contains(&(k,key.clone())){continue;}
            if let Some(prior)=tested_vectors.get(&key){if *prior!=k{return Ok(Value::Null);}continue;}
            tested_vectors.insert(key,k);
            b.charge(d as u64,c)?;
            let baseline=best(r.embedding,&modes[1],b,c)?-best(r.embedding,&modes[0],b,c)?;
            let projected=dot(r.embedding,&direction)-intercept;
            let correct=if r.positive{projected>0.}else{projected<0.};
            let before=if r.positive{baseline>0.}else{baseline<0.};
            held_counts[k]+=1;
            let result=outcomes.entry(r.source).or_insert((true,true,false));
            result.0 &= before;
            result.1 &= correct;
            result.2 |= !before&&correct;
            // No regression on either sign/aperture from any held original.
            if before&&!correct{return Ok(Value::Null);}
        }
        let gains=outcomes.values().filter(|(before,after,gain)|!*before&&*after&&*gain).count();
        if held_counts.contains(&0)||outcomes.len()<2||gains==0{return Ok(Value::Null);}
        Ok(json!({"schema":"asterion.e08-reviewed-attribute-projection/1","direction":direction,"intercept":intercept,
            "fitOriginals":fit_sources.len(),"fitPositive":counts[1],"fitNegative":counts[0],
            "fitPositiveSourceGroups":fit_sign_groups[1].len(),"fitNegativeSourceGroups":fit_sign_groups[0].len(),
            "sourceViewWeighting":"one-vote-per-reviewed-source-group-and-polarity",
            "heldOriginals":outcomes.len(),"heldPositive":held_counts[1],"heldNegative":held_counts[0],
            "improvedOriginals":gains,"baseline":"fit-only-raw-angular-modes","sourceDisjoint":true,
            "canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}))
    })();
    result
}
pub(super) fn score(model:&Value,raw:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if model.is_null(){return Ok(None);}
    if model["schema"]!="asterion.e08-reviewed-attribute-projection/1"||model["sourceDisjoint"]!=true||
        model["canonicalWrite"]!=false||model["confidenceCalibrated"]!=false||model["exclusionAuthority"]!=false||
        model["improvedOriginals"].as_u64().unwrap_or(0)==0{return Err("E_EVIDENCE: reviewed attribute projection".into());}
    let direction=vector(&model["direction"])?;
    if direction.len()!=raw.len()||(dot(&direction,&direction)-1.).abs()>1e-8{return Err("E_SHAPE: attribute projection direction".into());}
    let intercept=model["intercept"].as_f64().filter(|x|x.is_finite()&&x.abs()<=1.).ok_or("E_NUMERIC: attribute projection intercept")?;
    b.charge(raw.len()as u64*2,c)?;
    let mut embedding=raw.to_vec();if !normalize(&mut embedding){return Ok(None);}
    Ok(Some(dot(&embedding,&direction)-intercept))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn nuisance_style_changes_do_not_hide_an_independently_reviewed_attribute(){
        let ids=["11","22","33","55","44","88"].map(|s|s.repeat(32));
        let mut vectors=[[1.,0.2,0.],[-1.,0.2,0.],[0.,-0.2,1.],[0.,-0.2,-1.],[0.,0.2,1.],[1.,-0.2,0.]];
        for v in &mut vectors{assert!(normalize(v));}
        let samples=vectors.iter().enumerate().map(|(i,v)|Sample{source:&ids[i],positive:matches!(i,0|1|4),embedding:v}).collect::<Vec<_>>();
        let mut b=Budget::new(1<<20,1<<20);let c=AtomicBool::new(false);
        let model=fit(&samples,&mut b,&c).unwrap();
        assert_eq!(model["improvedOriginals"],2);
        assert!(score(&model,&[0.4,0.2,1.],&mut b,&c).unwrap().unwrap()>0.);
        assert!(score(&model,&[0.4,-0.2,1.],&mut b,&c).unwrap().unwrap()<0.);
        assert!(fit(&samples[..5],&mut Budget::new(1<<20,1<<20),&c).unwrap().is_null());
        let duplicate=Sample{source:&ids[5],positive:false,embedding:&vectors[0]};
        let mut conflict=samples;conflict.push(duplicate);
        assert!(fit(&conflict,&mut Budget::new(1<<20,1<<20),&c).unwrap().is_null());
    }
}
