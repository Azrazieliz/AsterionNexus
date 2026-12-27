//! Direction-sensitive temporal alignment against *actual reciprocal raster
//! correspondences*. Equal activity in opposite directions is not the same
//! authored action. Preserve monotone source order and the anchored endpoints;
//! accept only when distinct withheld screen regions also improve.
use super::*;
pub(super) type Observed=[Option<([f64;2],f64)>;16];
pub(super) type Desired=[Option<[f64;2]>;16];
fn length(v:[f64;2])->f64{v[0].hypot(v[1])}
fn loss(a:[f64;2],z:[f64;2])->Option<f64>{
    let (x,y)=(length(a),length(z));if !x.is_finite()||!y.is_finite()||x==0.||y==0.{return None;}
    let angle=1.-(a[0]/x*z[0]/y+a[1]/x*z[1]/y).clamp(-1.,1.);
    Some(angle+(x-y).abs()/(x+y))
}
fn partition(k:usize)->usize{(k%4+k/4)&1}
/// An unchanged direction stream does not need an additional expensive
/// motion correspondence pass merely to distinguish equal activity.
pub(super) fn informative(rows:&[Desired])->bool{
    (0..16).any(|k|{let mut first=None;for row in rows{if let Some(v)=row[k].filter(|v|length(*v)>0.){
        if let Some(a)=first{if loss(a,v).is_some_and(|_|a[0]*v[0]+a[1]*v[1]<=0.){return true;}}else{first=Some(v);}
    }}false})
}
fn instantaneous(target:&Desired,source:&Observed,relations:&[coupled::Relation])->f64{
    let(mut score,mut weight)=(0.,0.);
    for k in 0..16{if partition(k)!=0{continue;}let(Some(a),Some((z,w)))=(target[k],source[k])else{continue};
        if let Some(v)=loss(a,z){if w.is_finite()&&w>0.{score+=v*w.min(1.);weight+=w.min(1.);}}
    }
    if weight==0.{return 3.}
    // Transfer the acquired local coordination to the current candidate
    // interval; its actual measured vectors may differ in timing and size.
    let(mut coupling,mut edges)=(0.,0.);
    for r in relations{
        if partition(r.driver)!=0||partition(r.follower)!=0{continue}
        if target[r.driver].is_none()||target[r.follower].is_none(){continue}
        let(Some((a,wa)),Some((z,wz)))=(source[r.driver],source[r.follower])else{continue};
        if let Some(v)=coupled::loss(r,a,z){let w=wa.min(wz).min(1.);if w>0.{coupling+=v*w;edges+=w;}}
    }
    score/weight+if edges>0.{coupling/edges}else{0.}
}
/// Integrate actual observed relative vectors over the chosen monotone
/// source interval. A held frame or a partially unsupported path is not
/// treated as a valid nonzero directional observation.
fn integrated(source:&[Observed],from:f64,to:f64,k:usize)->Option<([f64;2],f64)>{
    if !from.is_finite()||!to.is_finite()||from<0.||to<=from||to>source.len()as f64{return None;}
    let mut at=from;let mut delta=[0.;2];let mut confidence=1f64;
    while at<to{let i=at.floor()as usize;let end=to.min((i+1)as f64);let (d,w)=source.get(i)?[k]?;
        if !w.is_finite()||w<=0.{return None;}for axis in 0..2{delta[axis]+=(end-at)*d[axis];}confidence=confidence.min(w);at=end;
    }Some((delta,confidence))
}
pub(super) fn choose(target:&[Desired],source:&[Observed],baseline:&[f64],gain:f64,b:&mut Budget<'_>)->Result<Option<(Vec<f64>,Value)>>{
    choose_coupled(target,source,baseline,gain,&[],b)
}
pub(super) fn choose_coupled(target:&[Desired],source:&[Observed],baseline:&[f64],gain:f64,relations:&[coupled::Relation],b:&mut Budget<'_>)->Result<Option<(Vec<f64>,Value)>>{
    let n=target.len();if n<2||n!=source.len()||baseline.len()!=n+1||gain<=0.{return Ok(None);}
    // The half-frame candidate lattice is a proposal search, not an
    // output clock restriction; final interpolation remains continuous.
    // An actual interval bank reuses the same integrated observed vectors
    // for every target row rather than rereading its raster.
    let slots=n.checked_mul(2).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: actual directional source lattice")?;
    let cells=slots.checked_mul(slots).ok_or("E_LIMIT: actual directional intervals")?;
    let bytes=(cells as u64).checked_mul(std::mem::size_of::<Observed>()as u64).and_then(|v|v.checked_add((n as u64).checked_mul(slots as u64)?.checked_mul(8)?)).and_then(|v|v.checked_add((n as u64).checked_mul(4096)?)).ok_or("E_LIMIT: actual signed motion alignment paths")?;
    let work=(cells as u64).checked_mul(n as u64).and_then(|v|v.checked_mul(1024)).ok_or("E_LIMIT: actual signed motion alignment work")?;
    if bytes>b.limits.memory_bytes||work>b.limits.work.saturating_sub(b.work){return Ok(None);}
    b.charge(work,0)?;
    let mut intervals=vec![[None;16];cells];
    for p in 0..slots{b.check()?;for j in p+1..slots{intervals[p*slots+j]=std::array::from_fn(|k|integrated(source,p as f64/2.,j as f64/2.,k));}}
    let mut parent=vec![0usize;n*slots];let mut costs=vec![f64::INFINITY;slots];costs[0]=0.;
    let mut next=vec![f64::INFINITY;slots];
    for i in 0..n{b.check()?;next.fill(f64::INFINITY);
        for j in i+1..=slots-1-(n-1-i){
            if i==n-1&&j!=slots-1{continue;}
            for p in i..j{if !costs[p].is_finite(){continue;}
                let candidate=costs[p]+instantaneous(&target[i],&intervals[p*slots+j],relations)+0.01*((j as f64/2.-baseline[i+1])/n as f64).powi(2);
                if candidate<next[j]{next[j]=candidate;parent[i*slots+j]=p;}
            }
        }std::mem::swap(&mut costs,&mut next);
    }
    let mut j=slots-1;if !costs[j].is_finite(){return Ok(None);}
    let mut proposed=baseline.to_vec();
    for i in (0..n).rev(){if i+1<n{proposed[i+1]=(1.-gain)*baseline[i+1]+gain*j as f64/2.;}j=parent[i*slots+j];}
    if proposed==baseline||proposed.windows(2).any(|w|w[1]<w[0]){return Ok(None);}
    let mut before=[0.;2];let mut after=[0.;2];let mut regions=[0u16;2];let mut samples=[0usize;2];
    for i in 0..n{for k in 0..16{let Some(a)=target[i][k].filter(|v|length(*v)>0.)else{continue};
        let Some((old,w))=integrated(source,baseline[i],baseline[i+1],k)else{continue};
        let Some(prior)=loss(a,old)else{continue};
        let Some((new,z))=integrated(source,proposed[i],proposed[i+1],k)else{return Ok(None)};
        let Some(candidate)=loss(a,new)else{return Ok(None)};
        let p=partition(k);let weight=w.min(z).min(1.);
        before[p]+=prior*weight;after[p]+=candidate*weight;regions[p]|=1<<k;samples[p]+=1;
    }}
    if regions.iter().any(|r|r.count_ones()<2)||before.iter().chain(&after).any(|v|!v.is_finite())||
        !(after[0]<before[0]&&after[1]<before[1]){return Ok(None);}
        // Independent recipient-region evidence must improve as well. Match
    // the same actual interval support before and after; no missing
    // follower movement is synthesized. The held relationship did not
    // contribute to selection above.
    let mut relational_before=[0.;2];let mut relational_after=[0.;2];let mut relational_count=[0usize;2];
    for i in 0..n{for r in relations{
        if target[i][r.driver].is_none()||target[i][r.follower].is_none(){continue}
        let(Some((a,w)),Some((z,v)))=(integrated(source,baseline[i],baseline[i+1],r.driver),integrated(source,baseline[i],baseline[i+1],r.follower))else{continue};
        let Some(old)=coupled::loss(r,a,z)else{continue};
        let(Some((a2,w2)),Some((z2,v2)))=(integrated(source,proposed[i],proposed[i+1],r.driver),integrated(source,proposed[i],proposed[i+1],r.follower))else{return Ok(None)};
        let Some(new)=coupled::loss(r,a2,z2)else{return Ok(None)};
        let side=usize::from(partition(r.driver)!=0||partition(r.follower)!=0);
        let weight=w.min(v).min(w2).min(v2).min(1.);
        relational_before[side]+=old*weight;relational_after[side]+=new*weight;relational_count[side]+=1;
    }}
    // Coupled proposal is optional; preserve original marginal route if
    // the relationship does not actually improve observed recipient motion.
    if !relations.is_empty()&&(relational_count.contains(&0)||!(relational_after[0]<relational_before[0]&&relational_after[1]<relational_before[1])){
        return Ok(None)
    }
    let mut receipt=json!({"schema":"asterion.e04-signed-trajectory-alignment/1",
        "fitRegionalDirectionalLossBefore":before[0],"fitRegionalDirectionalLossAfter":after[0],"heldoutRegionalDirectionalLossBefore":before[1],
        "heldoutRegionalDirectionalLossAfter":after[1],"fitMatchedSamples":samples[0],"heldoutMatchedSamples":samples[1],
        "fitDistinctRegions":regions[0].count_ones(),"heldoutDistinctRegions":regions[1].count_ones(),
        "adaptiveCoordination":if relations.is_empty(){Value::Null}else{json!({
            "schema":"asterion.e04-k06-adaptive-coordination/1","fitLossBefore":relational_before[0],"fitLossAfter":relational_after[0],
            "heldRecipientLossBefore":relational_before[1],"heldRecipientLossAfter":relational_after[1],"supportedPairs":relational_count,
            "actualRecipientVectors":true,"causalIdentityEstablished":false})},
        "actualReciprocalRasterMotion":true,"unobservedDirectionInvented":false,"authoredEndpointsRetained":true,
        "heldoutSameRasterNotIndependentCapture":true,"semanticIdentityEstablished":false});
    if relations.is_empty(){receipt.as_object_mut().unwrap().remove("adaptiveCoordination");}
    Ok(Some((proposed,receipt)))
}

#[cfg(test)]mod tests{
    use super::*;use crate::operative::Limits;use std::sync::atomic::AtomicBool;
    #[test]fn learned_coordination_changes_recipient_clock_with_held_region_improvement(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut original=Vec::new();
        for a in [0.04,-0.02,0.03,-0.05,0.02,0.06]{
            let mut row=vec![None;16];
            for k in 0..4{row[k]=Some([a,0.]);}
            original.push(row);
        }
        let acquired=coupled::fit(&original,&mut b).unwrap().unwrap();
        // Use the actual admitted learned laws with a driver/follower pair
        // from both disjoint recipient spatial partitions.
        let mut laws=Vec::new();
        for r in acquired{if (r.driver,r.follower)==(0,2)||(r.driver,r.follower)==(0,1){laws.push(r);}}
        assert_eq!(laws.len(),2);
        let mut source=[[Some(([1.,0.],1.));16];4];
        for (f,a) in [1.,1.,1.,-1.].into_iter().enumerate(){source[f].fill(Some(([a,0.],1.)));}
        for k in [1,2]{source[1][k]=Some(([0.5,0.],1.));source[2][k]=Some(([1.5,0.],1.));}
        let target=[[Some([1.,0.]);16],[Some([1.,0.]);16],[Some([-1.,0.]);16],[Some([-1.,0.]);16]];
        let(t,receipt)=choose_coupled(&target,&source,&[0.,1.,2.,3.,4.],1.,&laws,&mut b).unwrap().unwrap();
        assert_eq!(t.first(),Some(&0.));assert_eq!(t.last(),Some(&4.));
        assert!(receipt["adaptiveCoordination"]["heldRecipientLossAfter"].as_f64().unwrap()<receipt["adaptiveCoordination"]["heldRecipientLossBefore"].as_f64().unwrap());
    }
    #[test]fn opposite_equal_activity_phase_can_be_corrected_with_actual_withheld_regions(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let vectors=[ [1.,0.], [1.,0.], [1.,0.], [-1.,0.] ];
        let source=vectors.map(|v|[Some((v,1.));16]);
        let target=[[Some([1.,0.]);16],[Some([1.,0.]);16],[Some([-1.,0.]);16],[Some([-1.,0.]);16]];
        assert!(informative(&target));
        let baseline=[0.,1.,2.,3.,4.];
        let (new,proof)=choose(&target,&source,&baseline,1.,&mut b).unwrap().expect("direction-specific retiming improvement");
        assert_eq!(new[0],0.);assert_eq!(*new.last().unwrap(),4.);
        assert!(proof["heldoutRegionalDirectionalLossAfter"].as_f64().unwrap()<proof["heldoutRegionalDirectionalLossBefore"].as_f64().unwrap());
        println!("actual signed trajectory mapping {:?}, heldout loss {} -> {}",new,proof["heldoutRegionalDirectionalLossBefore"],proof["heldoutRegionalDirectionalLossAfter"]);
        let absent=source.map(|mut r|{for k in 0..16{if partition(k)==1{r[k]=None;}}r});
        assert!(choose(&target,&absent,&baseline,0.5,&mut b).unwrap().is_none());
    }
}
