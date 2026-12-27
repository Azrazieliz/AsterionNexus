//! Common planar travel when actual root support is absent. Each distinct
//! observed descendant branch validates a translation computed without it.
use super::*;
use std::collections::BTreeMap;
#[derive(Clone,Copy)]struct Sample{posed:Vec3,target:Vec3}
#[derive(Default)]struct Branch{samples:Vec<Sample>,mean:Vec3,regions:u16}
pub(super) struct Continuation{pub travel:Vec3,pub branches:usize,pub samples:usize,pub baseline:f64,pub withheld:f64,pub applied:f64}
pub(super) fn labels(parents:&[Option<usize>])->Vec<Option<usize>>{
    let mut result=vec![None;parents.len()];for(i,p)in parents.iter().enumerate(){if let Some(p)=p{result[i]=if parents[*p].is_none(){Some(i)}else{result[*p]};}}result
}
fn error(branch:&Branch,increment:Vec3,camera:Option<&registered::Projection>,b:&mut Numeric,c:&AtomicBool)->Result<f64>{
    let mut result=0.;for row in &branch.samples{b.charge(96,c)?;result+=residual(add(row.posed,increment),row.target,camera,ZERO).map_or(f64::INFINITY,|v|v.0);}Ok(result)
}
pub(super) fn infer(rig:&Rig,pose:&[Quat],branch_ids:&[Option<usize>],target:&[Option<[f64;2]>],screen:&[[f64;2]],rest:&[Vec3],span:f64,camera:Option<&registered::Projection>,previous:Vec3,b:&mut Numeric,c:&AtomicBool)->Result<Option<Continuation>>{
    if target.iter().zip(branch_ids).any(|(q,branch)|q.is_some()&&branch.is_none()){return Ok(None);}
    let mut supported=target.iter().zip(branch_ids).filter_map(|(q,branch)|q.and(*branch));let Some(first)=supported.next()else{return Ok(None)};
    if !supported.any(|branch|branch!=first){return Ok(None);}
    let estimated=(rig.locals.len()as u64).saturating_mul(144).saturating_add((rig.joints.len()as u64).saturating_mul(1024));
    if estimated>b.max_work.saturating_sub(b.work){return Ok(None);}
    b.with_live_scope(|b|{
        let scratch=(rig.locals.len()as u64).saturating_mul(128).saturating_add((rig.joints.len()as u64).saturating_mul(384));
        if scratch>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
        b.reserve(scratch)?;let world=rig.world(pose,b,c)?;let mut branches=BTreeMap::<usize,Branch>::new();
        for(i,delta)in target.iter().enumerate(){b.charge(128,c)?;let(Some(d),Some(branch))=(*delta,branch_ids[i])else{continue};
            let posed=add(origin(world[rig.joints[i]]),previous);let uv=[screen[i][0]+d[0],screen[i][1]+d[1]];
            if uv.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){continue;}
            let(goal,increment)=if let Some(camera)=camera{let Some(goal)=camera.unproject_at_rest_depth(uv,posed)else{return Ok(None)};(camera.target(uv),sub(goal,posed))}
            else{let goal=add(rest[i],[d[0]*span/0.8,-d[1]*span/0.8,0.]);(goal,[goal[0]-posed[0],goal[1]-posed[1],0.])};
            if increment.iter().any(|v|!v.is_finite()){return Ok(None);}
            let group=branches.entry(branch).or_default();group.mean=add(group.mean,increment);let region=4*((uv[1]*4.)as usize).min(3)+((uv[0]*4.)as usize).min(3);
            group.regions|=1u16<<region;group.samples.push(Sample{posed,target:goal});
        }
        if branches.len()<2{return Ok(None);}
        b.charge((branches.len()as u64).saturating_mul(64),c)?;
        let mut region_counts=[0usize;16];for branch in branches.values(){for(i,n)in region_counts.iter_mut().enumerate(){if branch.regions&(1<<i)!=0{*n+=1;}}}
        if branches.values().any(|branch|!region_counts.iter().enumerate().any(|(i,&n)|n==1&&branch.regions&(1<<i)!=0)){return Ok(None);}
        for group in branches.values_mut(){group.mean=scale(group.mean,1./group.samples.len()as f64);}
        let total=branches.values().fold(ZERO,|sum,branch|add(sum,branch.mean));let candidate=scale(total,1./branches.len()as f64);
        let(mut baseline,mut withheld,mut applied,mut samples)=(0.,0.,0.,0usize);let tolerance=span*span*1e-14;
        for group in branches.values(){let prediction=scale(sub(total,group.mean),1./(branches.len()-1)as f64);
            let before=error(group,ZERO,camera,b,c)?;let hold=error(group,prediction,camera,b,c)?;let after=error(group,candidate,camera,b,c)?;
            if !before.is_finite()||!hold.is_finite()||!after.is_finite()||hold>=before-tolerance||after>=before-tolerance{return Ok(None);}
            baseline+=before;withheld+=hold;applied+=after;samples+=group.samples.len();
        }
        Ok(Some(Continuation{travel:add(previous,candidate),branches:branches.len(),samples,baseline,withheld,applied}))
    })
}
