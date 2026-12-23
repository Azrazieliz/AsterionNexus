//! Fit a proper rigid or calibrated positive-similarity motion on original Character anchors.
//! Held-out originals never contribute to the rotation normal matrix.
use super::{count,norm,positive,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeMap,sync::atomic::AtomicBool};
type Point=[f64;3];

#[derive(Clone,Copy)]
struct Transform{rotation:[Point;3],translation:Point,scale:f64,angle:f64,eigen_gap:f64}
impl Transform{
    fn apply(self,p:Point)->Point{
        std::array::from_fn(|i|self.scale*(0..3).map(|j|self.rotation[i][j]*p[j]).sum::<f64>()+self.translation[i])
    }
}

fn fit(source:&[Point],target:&[Point],anchors:&[usize],maximum:usize,epsilon:f64,separation:f64,similarity:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Transform>>{
    if anchors.len()<3{return Ok(None);}
    let mut origin=[0.;3];let mut destination=[0.;3];
    let n=anchors.len()as f64;
    for &i in anchors{
        b.charge(24,c)?;
        for k in 0..3{origin[k]+=source[i][k]/n;destination[k]+=target[i][k]/n;}
    }
    let mut cov=[[0f64;3];3];
    for &i in anchors{
        b.charge(96,c)?;
        for a in 0..3{for z in 0..3{cov[a][z]+=(source[i][a]-origin[a])*(target[i][z]-destination[z])/n;}}
    }
    let scale=cov.iter().flatten().map(|v|v.abs()).fold(0.,f64::max);
    if !scale.is_finite()||scale==0.{return Ok(None);}
    for row in &mut cov{for value in row{*value/=scale;}}
    let [[xx,xy,xz],[yx,yy,yz],[zx,zy,zz]]=cov;
    let mut matrix=[
        [xx+yy+zz,yz-zy,zx-xz,xy-yx],
        [yz-zy,xx-yy-zz,xy+yx,zx+xz],
        [zx-xz,xy+yx,-xx+yy-zz,yz+zy],
        [xy-yx,zx+xz,yz+zy,-xx-yy+zz],
    ];
    let mut vectors=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
    let mut closed=false;
    for iteration in 0..=maximum{
        b.charge(192,c)?;
        let(mut p,mut q)=(0,1);
        for i in 0..4{for j in i+1..4{
            if matrix[i][j].abs()>matrix[p][q].abs(){(p,q)=(i,j);}
        }}
        let off=matrix[p][q];
        if off.abs()<=epsilon{closed=true;break;}
        if iteration==maximum{break;}
        let difference=(matrix[q][q]-matrix[p][p])*0.5;
        let t=if difference==0.{off.signum()}else{off/(difference+difference.signum()*difference.hypot(off))};
        let cosine=1./(1.+t*t).sqrt();let sine=t*cosine;
        let a=matrix[p][p];let z=matrix[q][q];
        matrix[p][p]=a-t*off;matrix[q][q]=z+t*off;matrix[p][q]=0.;matrix[q][p]=0.;
        for i in 0..4{
            if i!=p&&i!=q{
                let (u,v)=(matrix[i][p],matrix[i][q]);
                let lp=cosine*u-sine*v;let lq=sine*u+cosine*v;
                matrix[i][p]=lp;matrix[p][i]=lp;matrix[i][q]=lq;matrix[q][i]=lq;
            }
            let (u,v)=(vectors[i][p],vectors[i][q]);
            vectors[i][p]=cosine*u-sine*v;vectors[i][q]=sine*u+cosine*v;
        }
    }
    if !closed{return Ok(None);}
    let mut order=[0,1,2,3];
    order.sort_by(|&i,&j|matrix[j][j].total_cmp(&matrix[i][i]));
    let gap=matrix[order[0]][order[0]]-matrix[order[1]][order[1]];
    // An ambiguous optimal orientation cannot silently rotate the patch.
    if !gap.is_finite()||gap<=separation+8.*epsilon{return Ok(None);}
    let eigen=vectors.map(|row|row[order[0]]);
    let length=eigen.into_iter().fold(0f64,|length,value|length.hypot(value));
    if !length.is_finite()||length<=0.{return Ok(None);}
    let [w,x,y,z]=eigen.map(|value|value/length);
    let rotation=[
        [1.-2.*(y*y+z*z),2.*(x*y-z*w),2.*(x*z+y*w)],
        [2.*(x*y+z*w),1.-2.*(x*x+z*z),2.*(y*z-x*w)],
        [2.*(x*z-y*w),2.*(y*z+x*w),1.-2.*(x*x+y*y)],
    ];
    let scale=if similarity{
        // Rotate first, then take the covariance/variance ratio on the
        // original fit anchors only. Per-bank normalization keeps the
        // sums well conditioned without deriving scale from the checks.
        let mut source_scale=0f64;let mut target_scale=0f64;
        for &i in anchors{
            b.charge(32,c)?;
            for k in 0..3{
                source_scale=source_scale.max((source[i][k]-origin[k]).abs());
                target_scale=target_scale.max((target[i][k]-destination[k]).abs());
            }
        }
        if !source_scale.is_finite()||!target_scale.is_finite()||source_scale==0.||target_scale==0.{return Ok(None);}
        let mut dot=0.;let mut variance=0.;
        for &i in anchors{
            b.charge(96,c)?;
            let a:[f64;3]=std::array::from_fn(|k|(source[i][k]-origin[k])/source_scale);
            let z:[f64;3]=std::array::from_fn(|k|(target[i][k]-destination[k])/target_scale);
            for k in 0..3{
                variance+=a[k]*a[k]/n;
                dot+=z[k]*(0..3).map(|j|rotation[k][j]*a[j]).sum::<f64>()/n;
            }
        }
        (dot/variance)*(target_scale/source_scale)
    }else{1.};
    if !scale.is_finite()||scale<=0.{return Ok(None);}
    let translation=std::array::from_fn(|i|destination[i]-scale*(0..3).map(|j|rotation[i][j]*origin[j]).sum::<f64>());
    let angle=2.*libm::atan2(x.hypot(y).hypot(z),w.abs());
    if translation.iter().any(|v|!v.is_finite())||!angle.is_finite(){return Ok(None);}
    Ok(Some(Transform{rotation,translation,scale,angle,eigen_gap:gap}))
}

// A fit-only proposal used to find untouched camera-check correspondences.
// This does not confer registration authority; align() must earn that later.
pub(crate) fn fit_seed(source:&[Point],target:&[Point],policy:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<([Point;3],Point)>>{
    if source.len()!=target.len()||!(3..=32).contains(&source.len()){return Ok(None);}
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(source.len())?.checked_mul(16).ok_or("E_LIMIT: fit-only native camera proposal")?)?;
        let ids=(0..source.len()).collect::<Vec<_>>();
        let output=fit(source,target,&ids,count(policy,"maximumJacobiRotations")?,
            positive(policy,"normalizedEigenTolerance")?,positive(policy,"minimumNormalizedEigenGap")?,false,b,c)?;
        let angle=positive(policy,"maximumRotationRadians")?;
        let translation=positive(policy,"maximumTranslationMetres")?;
        Ok(output.filter(|model|model.angle<=angle&&norm(model.translation)<=translation)
            .map(|model|(model.rotation,model.translation)))
    })
}

type Interval=crate::owned_mechanics::interval::Range;
fn directed_position(model:Transform,source:Point,b:&mut Budget,c:&AtomicBool)->Result<[Interval;3]>{
    let r=Interval::exact;
    let mut mapped=[r(0.);3];
    for i in 0..3{
        b.charge(64,c)?;
        let rotated=source.iter().enumerate().fold(r(0.),|sum,(j,&value)|sum.add(r(model.rotation[i][j]).mul(r(value))));
        mapped[i]=r(model.translation[i]).add(r(model.scale).mul(rotated));
    }
    Ok(mapped)
}
fn directed_distance(a:[Interval;3],z:[Interval;3],b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;2]>>{
    let sum=a.into_iter().zip(z).fold(Interval::exact(0.),|sum,(a,z)|sum.add(a.sub(z).square()));
    let range=crate::owned_mechanics::interval::sqrt_range(sum,b,c)?;
    Ok(range.defined.then_some([range.low,range.high]))
}
fn residual(model:Transform,source:Point,target:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;2]>>{
    directed_distance(directed_position(model,source,b,c)?,target.map(Interval::exact),b,c)
}

struct Consensus{
    minimum_inliers:usize,maximum_outliers:usize,margin:usize,hypotheses:usize,
    tolerance:f64,ambiguity:f64,
}
impl Consensus{
    fn read(value:&Value,fit_limit:f64)->Result<Self>{
        if value["schema"]!="asterion.measured-proper-rigid-registration-consensus/1"||
            value.as_object().map_or(0,|row|row.len())!=7{
            return Err("E_SCOPE: exact signed measured proper-rigid consensus policy".into());
        }
        let out=Self{minimum_inliers:count(value,"minimumInliers")?,maximum_outliers:count(value,"maximumRejectedFitAnchors")?,
            margin:count(value,"minimumConsensusMargin")?,hypotheses:count(value,"maximumHypotheses")?,
            tolerance:positive(value,"maximumConsensusResidualMetres")?,ambiguity:positive(value,"maximumEquivalentActionMetres")?};
        if !(4..=64).contains(&out.minimum_inliers)||!(1..=32).contains(&out.maximum_outliers)||
            !(1..=32).contains(&out.margin)||!(1..=41_664).contains(&out.hypotheses)||
            out.tolerance>fit_limit||out.ambiguity>out.tolerance{
            return Err("E_SCOPE: bounded exhaustive landmark consensus, residual and action-equivalence uncertainty".into());
        }
        Ok(out)
    }
}

fn classify(model:Transform,source:&[Point],target:&[Point],anchors:&[usize],tolerance:f64,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Vec<usize>>>{
    b.reserve(u64::try_from(anchors.len())?.checked_mul(16).ok_or("E_LIMIT: actual calibration consensus cohort")?)?;
    let mut inside=Vec::new();
    for &i in anchors{
        let Some([low,high])=residual(model,source[i],target[i],b,c)?else{return Ok(None);};
        if high<=tolerance{inside.push(i);}
        else if low<=tolerance{return Ok(None);}
    }
    Ok(Some(inside))
}

fn noncollinear_checks(checks:&BTreeMap<usize,(Point,&str)>,check_error:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Check geometry before offering a correction: a held-out set confined
    // to the rotation axis does not independently observe rigid orientation.
    let mut points=checks.values().map(|(point,_)|*point);
    let Some(origin)=points.next()else{return Ok(false);};
    let mut baseline=[0.;3];let mut scale=0f64;
    let delta=|point:Point|std::array::from_fn(|i|point[i]-origin[i]);
    for point in points{
        b.charge(32,c)?;
        let d=delta(point);let length=norm(d);
        if length>scale{baseline=d;scale=length;}
    }
    if !scale.is_finite()||scale==0.{return Ok(false);}
    let u=baseline.map(|x|x/scale);
    let minimum=(4.*check_error/scale).max(64.*f64::EPSILON);
    for &(point,_) in checks.values(){
        b.charge(64,c)?;
        let v=delta(point).map(|x|x/scale);
        let cross=std::array::from_fn(|i|u[(i+1)%3]*v[(i+2)%3]-u[(i+2)%3]*v[(i+1)%3]);
        if norm(cross)>minimum{return Ok(true);}
    }
    Ok(false)
}

fn consensus(source:&[Point],target:&[Point],anchors:&[usize],grant:&Consensus,maximum:usize,epsilon:f64,
    separation:f64,angle:f64,translation:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(Transform,Vec<usize>,Value)>>{
    let n=anchors.len();
    if n<grant.minimum_inliers||n>64{return Ok(None);}
    let total=n.checked_mul(n-1).and_then(|v|v.checked_mul(n-2)).ok_or("E_LIMIT: complete original rigid hypothesis combinations")?/6;
    if total>grant.hypotheses{
        return Err("E_LIMIT: signed calibration work excludes some original rigid hypotheses; cannot declare consensus unique".into());
    }
    let measured=b.with_live_scope(|b|{
        let admissible=|candidate:Transform|candidate.angle<=angle&&norm(candidate.translation)<=translation;
        let mut support=BTreeMap::<Vec<usize>,Option<Transform>>::new();
        let mut count=0usize;
        for i in 0..n-2{for j in i+1..n-1{for k in j+1..n{
            count+=1;b.charge(48,c)?;
            let result=b.with_live_scope(|b|{
                let seed=[anchors[i],anchors[j],anchors[k]];
                let Some(proposal)=fit(source,target,&seed,maximum,epsilon,separation,false,b,c)?else{return Ok(None);};
                if !admissible(proposal){return Ok(None);}
                classify(proposal,source,target,anchors,grant.tolerance,b,c)
            })?;
            let Some(cohort)=result else{continue;};
            b.reserve(u64::try_from(cohort.len())?.checked_mul(16).ok_or("E_LIMIT: candidate landmark cohort extent")?)?;
            let allowed=cohort.len()>=grant.minimum_inliers&&n-cohort.len()<=grant.maximum_outliers;
            if allowed&&!support.contains_key(&cohort){
                b.reserve(384)?;
                let verified=b.with_live_scope(|b|{
                    let Some(refit)=fit(source,target,&cohort,maximum,epsilon,separation,false,b,c)?else{return Ok(None);};
                    if !admissible(refit){return Ok(None);}
                    Ok(classify(refit,source,target,anchors,grant.tolerance,b,c)?.filter(|v|*v==cohort).map(|_|refit))
                })?;
                support.insert(cohort,verified);
            }else{
                let bytes=u64::try_from(cohort.len())?.checked_mul(16).ok_or("E_LIMIT: release candidate landmark cohort extent")?;
                drop(cohort);b.release(bytes);
            }
        }}}
        let mut chosen=None::<(&Vec<usize>,Transform)>;
        for (cohort,model) in &support{
            b.charge(32,c)?;
            if let Some(model)=*model{
                if chosen.as_ref().is_none_or(|(best,_)|cohort.len()>best.len()){chosen=Some((cohort,model));}
            }
        }
        let Some((best,model))=chosen else{return Ok(None);};
        let mut equivalent=0;
        let mut compared=0;
        for (cohort,other) in &support{
            b.charge(32,c)?;
            let Some(other)=*other else{continue;};
            if cohort==best||cohort.len().saturating_add(grant.margin)<=best.len(){continue;}
            compared+=1;
            for &i in anchors{
                let a=directed_position(model,source[i],b,c)?;
                let z=directed_position(other,source[i],b,c)?;
                if directed_distance(a,z,b,c)?.is_none_or(|e|e[1]>grant.ambiguity){return Ok(None);}
            }
            equivalent+=1;
        }
        let rejected=anchors.iter().copied().filter(|i|best.binary_search(i).is_err()).collect::<Vec<_>>();
        let proof=json!({"schema":"asterion.measured-proper-rigid-registration-consensus-result/1",
            "testedOriginalAnchorTriples":count,"declaredFitAnchorCount":n,"admittedInlierFitAnchorIndices":best,
            "definiteOutlierFitAnchorIndices":rejected,"physicallyEquivalentCompetingCohorts":equivalent,
            "nearConsensusCohortsCompared":compared,"distinctRefitCohorts":support.values().filter(|row|row.is_some()).count(),
            "ambiguityScope":"stable measured-triple/refit hypotheses and their action at all enrolled fitting landmarks",
            "intervalResidualDecisions":true,"heldoutUsedForConsensusOrRefitting":false});
        Ok(Some((model,best.clone(),proof)))
    })?;
    if let Some((_,anchors,proof))=&measured{
        b.reserve(crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?
            .checked_add(u64::try_from(anchors.len())?.checked_mul(16).ok_or("E_LIMIT: retained original consensus anchors")?)
            .ok_or("E_LIMIT: original alignment consensus proof")?)?;
    }
    Ok(measured)
}

pub(crate) fn independent_sources<'a>(records:impl ExactSizeIterator<Item=&'a Value>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let count=records.len();
        b.reserve(u64::try_from(count)?.checked_mul(32).ok_or("E_LIMIT: original rigid registration capture groups")?)?;
        let mut parent=(0..count).collect::<Vec<_>>();
        let mut seen=BTreeMap::<&str,usize>::new();
        let mut independent=count;
        fn root(parent:&mut [usize],mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
            while parent[i]!=i{
                b.charge(8,c)?;
                parent[i]=parent[parent[i]];
                i=parent[i];
            }
            Ok(i)
        }
        for (i,record) in records.enumerate(){
            let lineage=record["captureLineage"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual original rigid registration capture lineage")?;
            let sources=[&record["evidence"],&record["sourceWork"],&record["sourceMediaSha256"]];
            for value in sources.into_iter().chain(lineage){
                b.charge(32,c)?;
                let key=value.as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual independently counted original capture identity")?;
                if let Some(&j)=seen.get(key){
                    let a=root(&mut parent,i,b,c)?;let z=root(&mut parent,j,b,c)?;
                    if a!=z{parent[a.max(z)]=a.min(z);independent-=1;}
                }else{
                    b.reserve(112)?;seen.insert(key,i);
                }
            }
        }
        Ok(independent)
    })
}

pub(crate) fn align(policy:&Value,reference:&mut [Point],target:&[Point],outer:&[bool],checks:&BTreeMap<usize,(Point,&str)>,independent_captures:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let similarity=match policy["schema"].as_str(){
        Some("asterion.character-proper-rigid-differential-registration/1")=>false,
        Some("asterion.character-positive-similarity-differential-registration/1")=>true,
        _=>return Err("E_SCOPE: separately signed proper metric differential registration".into()),
    };
    let scale_band=if similarity{
        let a=positive(policy,"minimumIsotropicScale")?;let z=positive(policy,"maximumIsotropicScale")?;
        if a>z{return Err("E_SCOPE: ordered calibrated metric scale band".into());}
        a..=z
    }else{1.0..=1.0};
    let maximum=count(policy,"maximumJacobiRotations")?;
    let epsilon=positive(policy,"normalizedEigenTolerance")?;
    let separation=positive(policy,"minimumNormalizedEigenGap")?;
    let maximum_angle=positive(policy,"maximumRotationRadians")?;
    let maximum_translation=positive(policy,"maximumTranslationMetres")?;
    let fit_limit=positive(policy,"maximumFitErrorMetres")?;
    let check_limit=positive(policy,"maximumHeldoutErrorMetres")?;
    if maximum_angle>std::f64::consts::PI||epsilon>=1.||reference.len()!=target.len()||target.len()!=outer.len(){
        return Err("E_SCOPE: bounded original metric Character registration".into());
    }
    let capture_floor=if policy.get("minimumIndependentAlignmentCaptures").is_some(){
        count(policy,"minimumIndependentAlignmentCaptures")?
    }else{1};
    if checks.len()<count(policy,"minimumIndependentAlignmentChecks")?||independent_captures<capture_floor{return Ok(None);}
    b.reserve(u64::try_from(reference.len())?.checked_mul(8).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: original metric registration")?)?;
    if checks.keys().any(|&i|i>=reference.len()||outer[i]){
        return Err("E_EVIDENCE: an original registration check cannot also serve as a fitting landmark".into());
    }
    let anchors=outer.iter().enumerate().filter_map(|(i,&is_outer)|is_outer.then_some(i)).collect::<Vec<_>>();
    let (model,anchors,consensus_proof)=if let Some(spec)=policy.get("robustOriginalConsensus"){
        if similarity{return Err("E_SCOPE: reject outlier calibration only for original proper-rigid registration".into());}
        if checks.len()<3||!noncollinear_checks(checks,check_limit,b,c)?{return Ok(None);}
        let grant=Consensus::read(spec,fit_limit)?;
        let Some((model,anchors,proof))=consensus(reference,target,&anchors,&grant,maximum,epsilon,separation,maximum_angle,maximum_translation,b,c)?
            else{return Ok(None);};
        (model,anchors,Some(proof))
    }else{
        let Some(model)=fit(reference,target,&anchors,maximum,epsilon,separation,similarity,b,c)?else{return Ok(None);};
        (model,anchors,None)
    };
    if !scale_band.contains(&model.scale)||model.angle>maximum_angle||norm(model.translation)>maximum_translation{return Ok(None);}
    use crate::owned_mechanics::interval::Range;
    b.charge(256,c)?;
    let [x,y,z]=model.rotation.map(|row|row.map(Range::exact));
    let determinant=x[0].mul(y[1].mul(z[2]).sub(y[2].mul(z[1])))
        .sub(x[1].mul(y[0].mul(z[2]).sub(y[2].mul(z[0]))))
        .add(x[2].mul(y[0].mul(z[1]).sub(y[1].mul(z[0]))));
    if !determinant.defined||determinant.low<=0.{return Ok(None);}
    let mut fit_error=0f64;let mut heldout_error=0f64;
    for &i in &anchors{
        let Some([_,e])=residual(model,reference[i],target[i],b,c)?else{return Ok(None);};
        if e>fit_limit{return Ok(None);}
        fit_error=fit_error.max(e);
    }
    for (&i,(observed,_)) in checks{
        let Some([_,e])=residual(model,reference[i],*observed,b,c)?else{return Ok(None);};
        if e>check_limit{return Ok(None);}
        heldout_error=heldout_error.max(e);
    }
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(reference.len())?.checked_mul(std::mem::size_of::<Point>()as u64)
            .ok_or("E_LIMIT: independently verified patch registration staging")?)?;
        let mut staged=Vec::new();staged.try_reserve_exact(reference.len())?;
        for point in reference.iter(){
            b.charge(64,c)?;
            let transformed=model.apply(*point);
            if transformed.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: proper metric reference transport".into());}
            staged.push(transformed);
        }
        b.charge(u64::try_from(reference.len())?,c)?;
        reference.copy_from_slice(&staged);
        Ok(())
    })?;
    let mut report=json!({"rotation":model.rotation,"translationMetres":model.translation,"rotationRadians":model.angle,
        "model":if similarity{"positive-isotropic-metric-similarity"}else{"proper-rigid"},
        "isotropicScale":model.scale,"rotationDeterminantLowerBound":determinant.low,
        "orientationPreservedByIndependentDeterminantAndPositiveScale":true,
        "normalizedFitEigenGap":model.eigen_gap,"fitMaximumErrorMetres":fit_error,"heldoutMaximumErrorMetres":heldout_error,
        "fitBoundaryAnchors":anchors.len(),"independentAlignmentChecks":checks.len(),
        "distinctHeldoutCaptureGroups":independent_captures,"heldoutUsedForFitting":false});
    if let Some(proof)=consensus_proof{
        report["robustOriginalConsensus"]=proof;
        report["independentCheckGeometryNoncollinearAboveMeasurementError"]=json!(true);
    }
    Ok(Some(report))
}

#[cfg(test)]
mod future_fixtures{
    use super::*;
    #[test]
    fn related_originals_do_not_inflate_independent_character_alignment_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let records=[
            json!({"evidence":"fit-1","sourceWork":"work-a","sourceMediaSha256":"hash-x","captureLineage":["session-a"]}),
            json!({"evidence":"fit-2","sourceWork":"work-b","sourceMediaSha256":"hash-y","captureLineage":["session-b"]}),
            json!({"evidence":"fit-3","sourceWork":"work-c","sourceMediaSha256":"hash-x","captureLineage":["session-b"]}),
            json!({"evidence":"fit-4","sourceWork":"work-d","sourceMediaSha256":"hash-z","captureLineage":["session-d"]}),
        ];
        assert_eq!(independent_sources(records.iter(),&mut b,&c).unwrap(),2);
        assert_eq!(b.live_bytes,0);
    }
    #[test]
    fn original_metric_rotation_transports_reference_without_fitting_the_independent_check(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<26);
        let mut input=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[0.25,0.25,0.25]];
        let original=input;
        let expected=input.map(|[x,y,z]|[2.-y,1.+x,3.+z]);
        let policy=json!({"schema":"asterion.character-proper-rigid-differential-registration/1",
            "maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,"minimumNormalizedEigenGap":0.001,
            "maximumRotationRadians":2.,"maximumTranslationMetres":4.,"maximumFitErrorMetres":1e-8,
            "maximumHeldoutErrorMetres":1e-8,"minimumIndependentAlignmentChecks":1});
        let observed=align(&policy,&mut input,&expected,&[true,true,true,true,false],
            &BTreeMap::from([(4,(expected[4],"independent-capture"))]),1,&mut b,&c).unwrap().unwrap();
        assert_eq!(observed["heldoutUsedForFitting"],false);
        assert!(norm(std::array::from_fn(|i|input[4][i]-expected[4][i]))<1e-8);
        input=original;
        let gap=[expected[4][0]+0.1,expected[4][1],expected[4][2]];
        assert!(align(&policy,&mut input,&expected,&[true,true,true,true,false],
            &BTreeMap::from([(4,(gap,"independent-capture"))]),1,&mut b,&c).unwrap().is_none());
        assert_eq!(input,original);
    }
    #[test]
    fn competing_fit_cohorts_cannot_be_chosen_by_a_heldout_calibration()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<27,1<<30);
        let source=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],
            [4.,4.,4.],[5.,4.,4.],[4.,5.,4.],[4.,4.,5.],
            [0.1,0.2,0.3],[0.2,0.4,0.7],[0.1,0.9,0.3]];
        let mut observations=source;
        for row in &mut observations[4..8]{row[0]+=0.18;}
        let checks=BTreeMap::from([(8,(source[8],"heldout")),(9,(source[9],"heldout")),(10,(source[10],"heldout"))]);
        let policy=json!({"schema":"asterion.character-proper-rigid-differential-registration/1",
            "maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,"minimumNormalizedEigenGap":0.001,
            "maximumRotationRadians":2.,"maximumTranslationMetres":4.,"maximumFitErrorMetres":0.001,
            "maximumHeldoutErrorMetres":0.001,"minimumIndependentAlignmentChecks":3,
            "robustOriginalConsensus":{"schema":"asterion.measured-proper-rigid-registration-consensus/1",
                "minimumInliers":4,"maximumRejectedFitAnchors":4,"minimumConsensusMargin":1,"maximumHypotheses":56,
                "maximumConsensusResidualMetres":0.0001,"maximumEquivalentActionMetres":0.00001}});
        let mut staged=source;
        let actual=align(&policy,&mut staged,&observations,&[true,true,true,true,true,true,true,true,false,false,false],
            &checks,1,&mut budget,&cancel)?;
        assert!(actual.is_none());assert_eq!(staged,source);
        Ok(())
    }

}
