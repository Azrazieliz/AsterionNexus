//! Learn an independent interior skin law from authorized registered pose
//! returns. Fit no existing seam or joint state. Held-outs are never a
//! numerical input and must still pass the independent decoded cap gate.
use super::{count,finite,rows,vector,CapSkin,Point};
use crate::{native_geometry::{exact_affine_enclosure,exact_barycentric_point,exact_triangle_weights},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

pub(super) struct Pin{
    pub id:String,pub point:Point,pub joints:BTreeMap<u64,f64>,pub corrective:Vec<Point>,pub fit_observation:Value,
}
fn sha(value:&Value)->Result<&str>{
    value.as_str().filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)))
        .ok_or_else(||"E_EVIDENCE: exact registered fit original digest".into())
}
type Datapoint=([[f64;3];4],Point,f64,f64);

fn verify_weights(rows:&[Datapoint],w:[f64;4],dimension:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    use crate::owned_mechanics::interval::{Range,sqrt_range};
    if w.iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(v)){
        return Ok(None);
    }
    let sum=exact_affine_enclosure(&[1.;4],&w,-1.,b,c)?;
    if sum[0]< -8.*f64::EPSILON||sum[1]>8.*f64::EPSILON{return Ok(None);}
    let mut maximum=0f64;
    for (columns,y,radius,limit) in rows{
        let mut squared=Range::exact(0.);
        for k in 0..3{
            let column=columns.map(|v|v[k]);
            let [low,high]=exact_affine_enclosure(&w[..dimension],&column[..dimension],-y[k],b,c)?;
            squared=squared.add(Range::interval(low,high).square());
        }
        if !squared.defined{return Ok(None);}
        let residual=sqrt_range(Range::interval(squared.low.max(0.),squared.high),b,c)?.add(Range::exact(*radius));
        if !residual.defined||residual.high>*limit{return Ok(None);}
        maximum=maximum.max(residual.high);
    }
    Ok(Some(maximum))
}
fn project_simplex(candidate:[f64;4],dimension:usize)->Option<[f64;4]>{
    if candidate.iter().any(|x|!x.is_finite()){return None;}
    let mut order=candidate;
    order[..dimension].sort_by(|a,z|z.total_cmp(a));
    let mut total=0.;let mut shift=None;
    for (i,&entry) in order[..dimension].iter().enumerate(){
        total+=entry;let candidate=(total-1.)/(i+1)as f64;
        if entry>candidate{shift=Some(candidate);}
    }
    let shift=shift?;
    let mut result=[0.;4];
    for (w,&a) in result[..dimension].iter_mut().zip(&candidate[..dimension]){*w=(a-shift).max(0.);}
    let sum=result.iter().sum::<f64>();
    if sum<=0.||!sum.is_finite(){return None;}
    for w in &mut result[..dimension]{*w/=sum;}
    Some(result)
}
fn bounded_feasible(rows:&[Datapoint],dimension:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;4],f64)>>{
    // Each registered bound is its own convex preimage of a ball. Opting
    // for an overall RMS minimizer can miss a tight but jointly feasible
    // measurement. Move toward violated balls with supporting halfspaces
    // in the partition-of-unity plane, and independently recheck every
    // actual registration ball. Failure to find a point is not a proof of
    // infeasibility. No hold-out observations participate.
    let mut w=std::array::from_fn(|i|if i<dimension{1./dimension as f64}else{0.});
    for _ in 0..256{
        let mut moved=false;
        for (columns,y,radius,limit) in rows{
            b.charge(192,c)?;
            let p:Point=std::array::from_fn(|k|(0..dimension).map(|j|columns[j][k]*w[j]).sum::<f64>());
            let residual:Point=std::array::from_fn(|k|p[k]-y[k]);
            let distance=residual[0].hypot(residual[1]).hypot(residual[2]);
            let guard=256.*f64::EPSILON*(1.+p.iter().chain(y).map(|v|v.abs()).fold(0.,f64::max));
            let target=limit-radius-guard;
            if !distance.is_finite()||target<=0.{return Ok(None);}
            if distance<=target{continue;}
            let leverage:[f64;4]=std::array::from_fn(|i|if i<dimension{
                (0..3).map(|k|(columns[i][k]-columns[0][k])*(residual[k]/distance)).sum::<f64>()
            }else{0.});
            let mean=leverage.iter().sum::<f64>()/(dimension as f64);
            let centered:[f64;4]=std::array::from_fn(|i|if i<dimension{leverage[i]-mean}else{0.});
            let scale=centered.iter().map(|v|v*v).sum::<f64>();
            if scale<=0.||!scale.is_finite(){return Ok(None);}
            let step=(distance-target)/scale;
            let Some(updated)=project_simplex(std::array::from_fn(|i|w[i]-step*centered[i]),dimension)else{return Ok(None);};
            moved|=updated!=w;w=updated;
        }
        if let Some(error)=verify_weights(rows,w,dimension,b,c)?{return Ok(Some((w,error)));}
        if !moved{break;}
    }
    Ok(None)
}

fn solve(rows:&[Datapoint],dimension:usize,b:&mut Budget,c:&AtomicBool)->Result<([f64;4],f64)>{
    // Enumerate the finite simplex faces. In each face eliminate one
    // influence by the partition constraint and solve its least squares.
    // The full-domain factorization must first establish identifiability.
    let mut best=None::<([f64;4],f64)>;
    for mask in (1u8..(1u8<<dimension)).rev(){
        let ids=(0..dimension).filter(|i|mask&(1u8<<*i)!=0).collect::<Vec<_>>();
        let reference=ids[0];let n=ids.len()-1;
        let mut a=[[0.;4];3];
        for (columns,y,_,_) in rows{
            b.charge(96,c)?;
            for k in 0..3{
                let target=y[k]-columns[reference][k];
                let column:[f64;3]=std::array::from_fn(|i|if i<n{columns[ids[i+1]][k]-columns[reference][k]}else{0.});
                for i in 0..n{
                    for j in 0..n{a[i][j]+=column[i]*column[j];}
                    a[i][3]+=column[i]*target;
                }
            }
        }
        let max=a.iter().take(n).flat_map(|row|row.iter().take(n)).map(|v|v.abs()).fold(0.,f64::max);
        if a.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite measured cap fit normal equations".into());}
        let mut rank=true;
        for i in 0..n{
            b.charge(96,c)?;
            let pivot=(i..n).max_by(|j,k|a[*j][i].abs().total_cmp(&a[*k][i].abs())).unwrap_or(i);
            if max==0.||a[pivot][i].abs()<=max*1e-10{rank=false;break;}
            a.swap(i,pivot);let divisor=a[i][i];
            for v in &mut a[i]{*v/=divisor;}
            let normalized=a[i];
            for j in 0..n{
                if j==i{continue;}
                let multiplier=a[j][i];for k in 0..4{a[j][k]-=multiplier*normalized[k];}
            }
        }
        if !rank{
            if mask==(1u8<<dimension)-1{return Err("E_UNIDENTIFIED: independent fit poses do not resolve the authorized interior influence domain".into());}
            continue;
        }
        let mut w=[0.;4];
        for i in 0..n{w[ids[i+1]]=a[i][3];}
        w[reference]=1.-w.iter().sum::<f64>();
        if w.iter().any(|v|!v.is_finite()||*v<0.||*v>1.){continue;}
        let mut residual=0.;
        let mut accepted=true;
        for (columns,y,radius,limit) in rows{
            b.charge(64,c)?;
            let p:Point=std::array::from_fn(|k|(0..dimension).map(|j|columns[j][k]*w[j]).sum::<f64>());
            let error=(p[0]-y[0]).hypot(p[1]-y[1]).hypot(p[2]-y[2]);
            let guard=128.*f64::EPSILON*(1.+p.iter().chain(y).map(|v|v.abs()).fold(0.,f64::max));
            residual+=error*error;
            if !error.is_finite()||error+radius+guard>*limit{accepted=false;break;}
        }
        if accepted&&residual.is_finite()&&best.as_ref().is_none_or(|(_,old)|residual<*old){
            best=Some((w,residual));
        }
    }
    if let Some((w,_))=best{
        if let Some(maximum)=verify_weights(rows,w,dimension,b,c)?{return Ok((w,maximum));}
    }
    bounded_feasible(rows,dimension,b,c)?.ok_or_else(||
        "E_UNIDENTIFIED: bounded correction did not find a common verified cap interior skin law".into())
}
#[path="owned_surface_cap_fit_many.rs"]mod many;
pub(super) fn fit(config:&Value,cap:&Value,component:&str,source:&Value,rig:&Value,rig_policy:&Value,attachment:&CapSkin<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Pin>>{
    let (pins,bytes)=b.with_live_scope(|b|fit_scoped(config,cap,component,source,rig,rig_policy,attachment,b,c))?;
    b.reserve(bytes)?;
    Ok(pins)
}

fn index_observations<'a>(rows:&'a [Value],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,&'a Value>>{
    let mut index=BTreeMap::new();
    for row in rows{
        b.charge(u64::from(rows.len().ilog2()+1)*128,c)?;b.reserve(128)?;
        let id=row["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: exact registered fit-original anchor identity")?;
        if index.insert(id,row).is_some(){return Err("E_EVIDENCE: ambiguous registered material point in fit original".into());}
    }
    Ok(index)
}

fn fit_scoped(config:&Value,cap:&Value,component:&str,source:&Value,rig:&Value,rig_policy:&Value,attachment:&CapSkin<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<(Vec<Pin>,u64)>{
    let nonlinear=config["schema"]==crate::owned_skin::cap_corrective::FIT_SCHEMA;
    if (!nonlinear&&config["schema"]!="asterion.native-trim-cap-interior-deformation-fit/1")||cap["requireHeldOutInteriorMeasurements"]!=true
        ||!matches!(attachment,CapSkin::Weighted{..}){
        return Err("E_EVIDENCE: fitted cap needs signed articulated palette and a mandatory independent interior hold-out gate".into());
    }
    let specs=rows(config,"anchors")?;
    let nonlinear_basis=if nonlinear{
        if rig_policy["continuousCapPoseChecks"]["schema"]!="asterion.native-decoded-cap-directed-trs-path-proof/1"{
            return Err("E_EVIDENCE: nonlinear cap correction needs independent directed continuous decoded pose verification".into());
        }
        Some(crate::owned_skin::cap_corrective::drivers(config,rows(source,"joints")?,b,c)?)
    }else{None};
    let fit_poses=rows(rig,"capInteriorFitPoses")?;
    if specs.is_empty()||specs.len()>count(&rig_policy["maximumVertices"])?
        ||fit_poses.len()<2||fit_poses.len()>count(&rig_policy["maximumPoses"])?{
        return Err("E_LIMIT: bounded native fitted interior anchor and fit pose count".into());
    }
    let mut used=BTreeSet::new();let mut fit_ids=BTreeSet::new();
    let mut heldout=BTreeSet::new();let mut heldout_ids=BTreeSet::new();
    for pose in rows(rig,"poses")?{
        b.charge(32,c)?;
        let id=pose["id"].as_str().ok_or("E_EVIDENCE: actual retained held-out pose identity")?;
        b.reserve(64)?;heldout_ids.insert(id);
        for item in rows(pose,"evidence")?{
            b.charge(16,c)?;
            if let Some(value)=item.get("sourceSha256").or_else(||item.get("sha256")){
                b.reserve(96)?;heldout.insert(sha(value)?);
            }else if let Some(digest)=item.as_str().filter(|x|x.len()==64&&x.bytes().all(|n|n.is_ascii_hexdigit())){
                b.reserve(96)?;heldout.insert(digest);
            }
        }
    }
    let index_bytes=u64::try_from(fit_poses.len())?.checked_mul(64).ok_or("E_LIMIT: fitted pose lookup index")?;
    b.reserve(index_bytes)?;
    let mut observation_index=Vec::new();
    observation_index.try_reserve_exact(fit_poses.len())?;
    for pose in fit_poses{
        b.charge(64,c)?;b.reserve(512)?;
        let id=pose["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_BINDING: exact independent fit capture identity")?;
        let original=sha(&pose["sourceSha256"])?;
        if pose["partition"]!="fit"||pose["independent"]!=true||pose["registration"]!="independent-metric-observation"
            ||pose["coordinateFrame"]!="component-local-metric"||pose["component"]!=component
            ||heldout.contains(original)||heldout_ids.contains(id)||!used.insert(original)||!fit_ids.insert(id)
            ||rows(pose,"observations")?.len()!=specs.len(){
            return Err("E_EVIDENCE: exact fit-original partition, scope and coverage must be distinct from held-outs".into());
        }
        observation_index.push(index_observations(rows(pose,"observations")?,b,c)?);
    }
    let mut rig_size=1024u64;
    for key in ["joints","inverse_bind_matrices"]{
        rig_size=rig_size.checked_add(crate::native_program::value_bytes(&source[key],b.max_bytes.saturating_sub(b.live_bytes),0)?)
            .ok_or("E_LIMIT: actual source fitted cap rig catalog")?;
    }
    b.reserve(rig_size.checked_mul(2).ok_or("E_LIMIT: actual source fitted cap rig catalog")?)?;
    let rig_record=json!({"joints":source["joints"],"inverse_bind_matrices":source["inverse_bind_matrices"],"matrixConvention":"row-major"});
    let matrices=crate::owned_skin::retained_skin_transform_bank(&rig_record,fit_poses,rig_policy,b,c)?;
    let policy_shares=count(&rig_policy["maximumInfluences"])?;
    let mut names=BTreeSet::new();let mut points=BTreeSet::new();let mut pins=Vec::new();
    let mut retained_bytes=u64::try_from(specs.len())?.checked_mul(u64::try_from(std::mem::size_of::<Pin>())?)
        .ok_or("E_LIMIT: retained measured cap pin array")?;
    b.reserve(retained_bytes)?;pins.try_reserve_exact(specs.len())?;
    for spec in specs{
        b.charge(128,c)?;b.reserve(256)?;
        let (pin,bytes)=b.with_live_scope(|b|->Result<(Pin,u64)>{
            b.reserve(u64::try_from(fit_poses.len())?.checked_mul(256).and_then(|v|v.checked_add(4096))
                .ok_or("E_LIMIT: actual current measured cap landmark scratch")?)?;
            let id=spec["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256&&names.insert(*s)).ok_or("E_SCOPE: unique native interior deformation anchor")?;
            let point=vector::<3>(&spec["bindPointMeters"])?;
            if point.iter().any(|v|f64::from(*v as f32)!=*v)||!points.insert(point.map(|v|if v==0.{0}else{v.to_bits()})){
                return Err("E_UNIDENTIFIED: unique exact conventionally representable interior fit anchor".into());
            }
            let allowed=rows(spec,"jointIndices")?;
            if allowed.len()<(if nonlinear{1}else{2})||allowed.len()>policy_shares{return Err("E_SCOPE: bounded fit joint influence incidence".into());}
            let mut indices=Vec::new();
            b.reserve(u64::try_from(allowed.len())?.checked_mul(224).ok_or("E_LIMIT: actual authorized fit palette")?)?;
            indices.try_reserve_exact(allowed.len())?;
            for row in allowed{
                b.charge(16,c)?;
                let at=count(row)?;
                if indices.last().is_some_and(|i|*i>=at){return Err("E_SCOPE: sorted unique interior fit joint incidence".into());}
                indices.push(at);
            }
            let scope=indices.iter().map(|j|(*j as u64,1.)).collect::<BTreeMap<_,_>>();
            if !attachment.admit(&scope){return Err("E_SCOPE: fit cannot introduce an unauthorized cap joint".into());}
            if let Some(basis)=&nonlinear_basis{
                b.reserve(u64::try_from(observation_index.len())?*32)?;
                let mut originals=Vec::new();
                for index in &observation_index{
                    b.charge(u64::from(specs.len().ilog2()+1)*128,c)?;
                    originals.push(*index.get(id).ok_or("E_EVIDENCE: actual corrective fit landmark absent")?);
                }
                let (weights,corrective,error)=crate::owned_skin::cap_corrective::fit(
                    spec,basis,&indices,point,fit_poses,&matrices,&originals,b,c)?;
                let joints:BTreeMap<u64,f64>=indices.iter().zip(weights).filter(|(_,w)|*w>0.).map(|(i,w)|(*i as u64,w)).collect();
                let bytes=u64::try_from(used.len())?.checked_mul(256)
                    .and_then(|v|v.checked_add(u64::try_from(joints.len()).ok()?.checked_mul(128)?))
                    .and_then(|v|v.checked_add(u64::try_from(corrective.len()).ok()?.checked_mul(128)?))
                    .and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: retained corrective pin and source authority")?;
                b.charge(bytes,c)?;b.reserve(bytes)?;
                let count=corrective.len();
                return Ok((Pin{id:id.to_owned(),point,joints,corrective,fit_observation:json!({"id":id,
                    "actualOriginalFitCaptures":used,"maximumFittedCaptureResidualIncludingRegistrationMeters":error,
                    "heldOutUsedForFitting":false,"actualCorrectiveBasisCount":count,
                    "rotationDependentBasis":basis.iter().any(crate::owned_skin::cap_corrective::Term::rotational),
                    "directedFullCorrectiveRankObserved":true,"baselineSkinChanged":false,
                    "scope":"original measured polynomial bind-space field; conventional directed pose verification required"})},bytes));
            }
            let mut data=Vec::new();
            let mut measured=Vec::new();
            let expanded=indices.len()>4;
            if expanded{
                b.reserve(u64::try_from(indices.len())?.checked_mul(u64::try_from(fit_poses.len())?)
                    .and_then(|v|v.checked_mul(144)).ok_or("E_LIMIT: actual multi-influence cap observation bank")?)?;
                measured.try_reserve_exact(fit_poses.len())?;
            }else{data.try_reserve_exact(fit_poses.len())?;}
            for (index,bank) in observation_index.iter().zip(&matrices){
                b.charge(u64::from(specs.len().ilog2()+1)*128,c)?;
                let observed=*index.get(id).ok_or("E_EVIDENCE: missing measured fit-original interior anchor")?;
                if vector::<3>(&observed["bindPointMeters"])?!=point{
                    return Err("E_EVIDENCE: ambiguous registered material point in fit original".into());
                }
                let target=vector::<3>(&observed["measuredPointMeters"])?;
                let radius=finite(&observed["registrationRadiusMeters"])?;
                let limit=finite(&spec["maximumTotalFitErrorMeters"])?;
                if radius<0.||radius>=limit{return Err("E_EVIDENCE: interior registration exceeds admitted fit residual".into());}
                if expanded{
                    let mut columns=Vec::new();columns.try_reserve_exact(indices.len())?;
                    for &at in &indices{
                        b.charge(128,c)?;
                        let m=bank.get(at).ok_or("E_BINDING: exact fit pose joint matrix")?;
                        columns.push(many::direction(m,point));
                    }
                    measured.push(many::Measurement{columns,target,radius,limit});
                }else{
                    let mut columns=[[0.;3];4];
                    for (local,&at) in indices.iter().enumerate(){
                        b.charge(64,c)?;
                        let m=bank.get(at).ok_or("E_BINDING: exact fit pose joint matrix")?;
                        columns[local]=std::array::from_fn(|k|m[k][3]+(0..3).map(|j|m[k][j]*point[j]).sum::<f64>());
                    }
                    data.push((columns,target,radius,limit));
                }
            }
            let (weights,error)=if expanded{
                many::solve(&measured,indices.len(),count(&rig_policy["maximumIterations"])?,b,c)?
            }else{
                let (w,error)=solve(&data,indices.len(),b,c)?;
                (w[..indices.len()].to_vec(),error)
            };
            let admitted=indices.len();
            let joints:BTreeMap<u64,f64>=indices.into_iter().zip(weights).filter(|(_,w)|*w>0.).map(|(i,w)|(i as u64,w)).collect();
            let influence_count=joints.len();
            let bytes=u64::try_from(used.len())?.checked_mul(256)
                .and_then(|v|v.checked_add(u64::try_from(influence_count).ok()?.checked_mul(128)?))
                .and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: actual retained cap pin and provenance")?;
            b.charge(bytes,c)?;b.reserve(bytes)?;
            Ok((Pin{id:id.to_owned(),point,joints,corrective:Vec::new(),fit_observation:json!({"id":id,
                "actualOriginalFitCaptures":used,"maximumFittedCaptureResidualIncludingRegistrationMeters":error,
                "heldOutUsedForFitting":false,"actualInfluenceCount":influence_count,
                "enrolledInfluenceCount":admitted,"directedFullInfluenceRankObserved":expanded})},bytes))
        })?;
        b.reserve(bytes)?;
        retained_bytes=retained_bytes.checked_add(bytes).ok_or("E_LIMIT: retained measured cap pin population")?;
        pins.push(pin);
    }
    Ok((pins,retained_bytes))
}
pub(super) fn coordinates(pin:&Pin,parent:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;3]>>{
    let Some(interval)=exact_triangle_weights(pin.point,parent,b,c)?else{return Ok(None);};
    let weights=interval.map(|v|v[0]);
    if (0..3).any(|i|weights[i]<=0.||weights[i]!=interval[i][1])
        ||!exact_barycentric_point(pin.point,parent,weights,b,c)?{
        return Err("E_UNIDENTIFIED: fit anchor must be strictly inside one cap triangle with exact retained ancestry".into());
    }
    Ok(Some(weights))
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn fit_original_index_binds_actual_identity_and_rejects_repeated_observations(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let mut rows=[json!({"id":"b","measuredPointMeters":[1,2,3]}),json!({"id":"a","measuredPointMeters":[4,5,6]})];
        {
            let actual=index_observations(&rows,&mut b,&c).unwrap();
            assert_eq!(actual["a"]["measuredPointMeters"],json!([4,5,6]));
            assert_eq!(actual["b"]["measuredPointMeters"],json!([1,2,3]));
        }
        rows[1]["id"]=json!("b");
        assert!(index_observations(&rows,&mut b,&c).is_err());
    }
    #[test]
    fn actual_fit_can_learn_independent_interior_translation_and_abstain_on_rank_loss(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<20);
        let sample=|s:f64|([[0.;3],[0.,0.,s],[0.;3],[0.;3]],[0.,0.,s*0.25],0.001,0.01);
        let (weights,_) = solve(&[sample(1.),sample(-2.)],2,&mut b,&c).unwrap();
        assert!((weights[0]-0.75).abs()<1e-10&&(weights[1]-0.25).abs()<1e-10);
        assert!(solve(&[sample(0.),sample(0.)],2,&mut b,&c).is_err());
    }
}


#[cfg(test)]
mod bounded_fit_source_fixtures{
    use super::*;
    #[test]
    fn tight_fit_observation_is_not_lost_to_the_unconstrained_rms_optimum(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<25);
        let samples=[[0.,0.,0.],[1.,0.,0.],[0.,0.,0.],[0.,0.,0.]];
        let data=[(samples,[0.2,0.,0.],0.001,0.03),(samples,[0.5,0.,0.],0.001,0.4),
            (samples,[0.5,0.,0.],0.001,0.4)];
        let (weights,_)=solve(&data,2,&mut b,&c).unwrap();
        assert!(weights[1]<0.229&&weights[1]>0.171);
        assert!(verify_weights(&data,weights,2,&mut b,&c).unwrap().is_some());
        let impossible=[data[0],(samples,[0.8,0.,0.],0.001,0.03)];
        assert!(solve(&impossible,2,&mut b,&c).is_err());
    }
}
