//! Learn relative regional vector coordination from reciprocal ORIGINAL
//! consecutive interval measurements. A complex linear map captures
//! magnitude and orientation jointly, not a replay of source timing.
//! The fit is checked on disjoint temporal support of the same capture.
//! This is predictive screen coordination, not a causal/rig identity claim.
use super::*;
#[derive(Clone,Debug,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Relation{pub driver:usize,pub follower:usize,pub real:f64,pub imag:f64,
    pub fit_samples:usize,pub held_samples:usize,pub fit_error:f64,pub held_error:f64,pub held_independent_error:f64}
fn norm(p:[f64;2])->f64{p[0]*p[0]+p[1]*p[1]}
fn apply(r:f64,i:f64,v:[f64;2])->[f64;2]{[r*v[0]-i*v[1],i*v[0]+r*v[1]]}
fn diff(a:[f64;2],z:[f64;2])->f64{norm([a[0]-z[0],a[1]-z[1]])}
pub(super) fn valid(rows:&[Relation])->bool{
    let mut followers=std::collections::BTreeSet::new();
    rows.iter().all(|r|r.driver<16&&r.follower<16&&r.driver!=r.follower&&followers.insert(r.follower)&&
        r.fit_samples>=3&&r.held_samples>=3&&[r.real,r.imag,r.fit_error,r.held_error,r.held_independent_error].iter().all(|v|v.is_finite())&&
        r.fit_error>=0.&&r.held_error>=0.&&r.held_error<r.held_independent_error)
}
pub(super) fn fit(tracks:&[Vec<Option<[f64;2]>>],b:&mut Budget<'_>)->Result<Option<Vec<Relation>>>{
    let split=tracks.len()/2;
    // Algebra needs separate sets of at least three informative vector
    // pairs, not three prescribed rendered frames.
    if split<3||tracks.len()-split<3{return Ok(None)}
    let cost=(tracks.len()as u64).checked_mul(16*15*52).ok_or("E_LIMIT: observed coordination work")?;
    // Optional learning never exhausts the original construction work.
    if cost>b.limits.work.saturating_sub(b.work)/3{return Ok(None)}
    b.charge(cost,0)?;
    let mut out=Vec::new();
    for follower in 0..16{b.check()?;let mut best=None::<Relation>;
        for driver in 0..16{
            if driver==follower{continue}
            let mut fit_count=0usize;let mut held_count=0usize;
            let(mut xx,mut dot,mut cross,mut mass,mut sum)=(0.,0.,0.,0.,[0.;2]);
            for row in &tracks[..split]{let(Some(a),Some(z))=(row[driver],row[follower])else{continue};
                if norm(a)==0.&&norm(z)==0.{continue}fit_count+=1;xx+=norm(a);mass+=norm(z);dot+=a[0]*z[0]+a[1]*z[1];cross+=a[0]*z[1]-a[1]*z[0];sum[0]+=z[0];sum[1]+=z[1];
            }
            if fit_count<3||xx==0.||mass==0.{continue}
            let(r,i)=(dot/xx,cross/xx);let mean=sum.map(|v|v/fit_count as f64);
            let(mut fe,mut fi)=(0.,0.);
            for row in &tracks[..split]{let(Some(a),Some(z))=(row[driver],row[follower])else{continue};
                if norm(a)==0.&&norm(z)==0.{continue}fe+=diff(apply(r,i,a),z);fi+=diff(mean,z);
            }
            fe/=mass;fi=(fi/mass).min(1.);
            if ![r,i,fe,fi].iter().all(|v|v.is_finite())||fe>=fi{continue}
            // Pick the driver using fit intervals only. Held intervals
            // are never used to search for a more convenient driver.
            if best.as_ref().is_some_and(|old|old.fit_error<=fe){continue}
            let(mut he,mut hi,mut hm)=(0.,0.,0.);
            for row in &tracks[split..]{let(Some(a),Some(z))=(row[driver],row[follower])else{continue};
                if norm(a)==0.&&norm(z)==0.{continue}held_count+=1;hm+=norm(z);he+=diff(apply(r,i,a),z);hi+=diff(mean,z);
            }
            he/=hm;hi=(hi/hm).min(1.);
            let row=Relation{driver,follower,real:r,imag:i,fit_samples:fit_count,held_samples:held_count,fit_error:fe,held_error:he,held_independent_error:hi};
            best=Some(row);
        }
        if let Some(row)=best{if valid(std::slice::from_ref(&row)){out.push(row);}}
    }
    Ok((!out.is_empty()).then_some(out))
}
pub(super) fn loss(r:&Relation,a:[f64;2],z:[f64;2])->Option<f64>{
    let prediction=apply(r.real,r.imag,a);let scale=norm(prediction)+norm(z);
    if scale<=0.||!scale.is_finite(){return None}
    let loss=diff(prediction,z)/scale;
    loss.is_finite().then_some(loss)
}
#[cfg(test)]mod tests{
    use super::*;use crate::operative::Limits;use std::sync::atomic::AtomicBool;
    #[test]fn rotation_and_relative_amplitude_generalize_to_changed_pacing(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut tracks=Vec::new();
        for a in [[0.01,0.02],[-0.02,0.01],[0.03,-0.01],[0.015,-0.03],[-0.02,-0.025],[0.04,0.02]]{
            let mut row=vec![None;16];row[0]=Some(a);row[1]=Some([-2.*a[1],2.*a[0]]);tracks.push(row);
        }
        let rows=fit(&tracks,&mut b).unwrap().unwrap();let r=rows.iter().find(|r|r.follower==1).unwrap();
        assert!(r.held_error<1e-20);assert!(loss(r,[0.021,0.007],[-0.014,0.042]).unwrap()<1e-20);
        assert!(loss(r,[0.021,0.007],[0.014,-0.042]).unwrap()>1.);
    }
}
