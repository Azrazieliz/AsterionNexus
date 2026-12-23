//! Analytically bounded retained affine skin path; independent time-resolved
//! originals challenge the interpolation without providing any fit anchors.
use super::{array,Box3,Matrix,Point,Range,size,unresolved};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

type Coordinates=[Range;3];
#[derive(Clone,Copy)]
enum PathLaw{
    AffineTranslation,
    ArticulatedTrs,
    PrincipalAxisCayley{axis:usize,pivot:Point,travel:Point,end_tangent:f64},
}
impl PathLaw{
    fn read(record:&Value,fit_record:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        match record["pathLaw"].as_str(){
            Some("retained-affine-joint-translation")=>Ok(Self::AffineTranslation),
            Some("retained-articulated-local-trs")=>Ok(Self::ArticulatedTrs),
            Some("retained-rigid-principal-axis-cayley")=>{
                let model=&fit_record["continuousPoseModel"];
                let digest=super::super::super::body_rig::digest("K01-retained-combined-rig-rigid-motion-model/v1",model,b,c)?;
                if model["schema"]!="asterion.character-retained-rigid-cayley-motion/1"||
                    super::super::super::super::digest_pin(&record["pathModelSha256"])?!=digest{
                    return Err("E_EVIDENCE: withheld time-series must name the exact independent fit-side rigid path model".into());
                }
                let axis=super::count(&model["rotationAxis"])?;
                let end_tangent=model["endTangentHalfAngle"].as_f64().filter(|v|v.is_finite()&&*v!=0.&&v.abs()<=f64::MAX.sqrt()*0.125)
                    .ok_or("E_EVIDENCE: exact finite nonzero enrolled Cayley control for a finite directed arc")?;
                if axis>2{return Err("E_EVIDENCE: exactly registered principal rotation axis".into());}
                Ok(Self::PrincipalAxisCayley{axis,pivot:super::tuple(&model["rotationPivotMetres"])?,
                    travel:super::tuple(&model["translationMetres"])?,end_tangent})
            }
            _=>Err("E_EVIDENCE: enrolled retained combined skin trajectory law".into()),
        }
    }
    fn name(self)->&'static str{
        match self{
            Self::AffineTranslation=>"affine-native-skin-endpoint-envelopes-with-fixed-local-linear-maps",
            Self::ArticulatedTrs=>"hierarchical-local-shortest-arc-rotation-linear-translation-positive-scale-and-retained-skin",
            Self::PrincipalAxisCayley{..}=>"proper-rigid-principal-axis-cayley-with-affine-translation",
        }
    }
    // Rational half-angle representation is a proper rotation for every
    // real parameter, independently of endpoint agreement measurements.
    fn rotate(self,v:Coordinates,t:Range)->Coordinates{
        let Self::PrincipalAxisCayley{axis,end_tangent,..}=self else{return v;};
        let u=t.mul(Range::exact(end_tangent));let square=u.square();
        let denominator=Range::exact(1.).add(square);
        let sin=u.mul(Range::exact(2.)).div(denominator);
        let cos=Range::exact(1.).sub(square).div(denominator);
        let j=(axis+1)%3;let k=(axis+2)%3;
        let mut rotated=v;
        rotated[j]=cos.mul(v[j]).sub(sin.mul(v[k]));
        rotated[k]=sin.mul(v[j]).add(cos.mul(v[k]));
        rotated
    }
    fn position(self,a:Box3,z:Box3,t:Range)->Box3{
        if let Self::PrincipalAxisCayley{pivot,travel,..}=self{
            let v=self.rotate(std::array::from_fn(|k|a[k].sub(Range::exact(pivot[k]))),t);
            std::array::from_fn(|k|v[k].add(Range::exact(pivot[k])).add(t.mul(Range::exact(travel[k]))))
        }else if matches!(self,Self::ArticulatedTrs){[Range::interval(f64::NAN,f64::NAN);3]}else{at(a,z,t)}
    }
}
pub(super) struct Sweep<'a>{
    record:&'a Value,pub(super) samples:&'a [Value],requested:&'a [Value],
    start:u64,end:u64,maximum_pairs:usize,maximum_cells:usize,maximum_depth:usize,law:PathLaw,
    maximum_gap:u64,maximum_observations:usize
}

fn clock(row:&Value)->Result<u64>{
    row.as_u64().filter(|v|*v<=((1u64<<53)-1)).ok_or_else(||"E_TIME: exact captured nonnegative microsecond key".into())
}

impl<'a> Sweep<'a>{
    pub(super) fn read(record:&'a Value,asked_times:&'a Value,policy:&Value,fit_record:&Value,fit:&Value,held:&Value,
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if record["schema"]!="asterion.character-observed-combined-body-rig-segment/1"||record["partition"]!="heldout"||
            record["epistemic"]!="measured-registered-time-series"||record["clockUnit"]!="microseconds"||
            record["startPoseSha256"]!=fit["registeredPoseSha256"]||
            record["endPoseSha256"]!=held["registeredPoseSha256"]{
            return Err("E_SCOPE: independently captured original bounded time series and exact distinct endpoint poses".into());
        }
        let start=clock(&record["startMicroseconds"])?;let end=clock(&record["endMicroseconds"])?;
        let samples=array(&record["observations"])?;
        let requested=if asked_times.is_null(){&[][..]}else{array(asked_times)?};
        let maximum_observations=size(&policy["maximumObservationSamples"])?;
        let maximum_samples=size(&policy["maximumRequestedSamples"])?;
        let maximum_depth=size(&policy["maximumSubdivisionDepth"])?;
        let maximum_cells=size(&policy["maximumCells"])?;
        let maximum_pairs=size(&policy["maximumPairs"])?;
        let maximum_gap=clock(&policy["maximumSampleGapMicroseconds"])?;
        if end<=start||samples.is_empty()||samples.len()>maximum_observations||maximum_observations>256||
            requested.len()>maximum_samples||maximum_samples>64||maximum_depth>24||maximum_cells>65536||
            maximum_pairs>16_777_216||maximum_gap==0{
            return Err("E_LIMIT: actual timed observations, output samples and continuous shell cell domain".into());
        }
        validate_probes(samples,start,end,maximum_gap,maximum_observations,b,c)?;
        let mut last=None;
        for t in requested{
            b.charge(32,c)?;
            let t=clock(t)?;
            if !(start..=end).contains(&t)||last.is_some_and(|previous|previous>=t){
                return Err("E_TIME: requested native samples must be distinct ordered keys inside the admitted original segment".into());
            }
            last=Some(t);
        }
        Ok(Self{record,samples,requested,start,end,maximum_pairs,maximum_cells,maximum_depth,
            maximum_gap,maximum_observations,law:PathLaw::read(record,fit_record,b,c)?})
    }
    pub(super) fn validate_parallel_original(&self,record:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if record["clockUnit"]!="microseconds"||clock(&record["startMicroseconds"])?!=self.start||
            clock(&record["endMicroseconds"])?!=self.end||record["startPoseSha256"]!=self.record["startPoseSha256"]||
            record["endPoseSha256"]!=self.record["endPoseSha256"]||record["pathLaw"]!=self.record["pathLaw"]||
            record["pathModelSha256"]!=self.record["pathModelSha256"]{
            return Err("E_EVIDENCE: timed equipment observations must challenge the same exact body interval, clock and analytic fit law".into());
        }
        validate_probes(array(&record["observations"])?,self.start,self.end,self.maximum_gap,self.maximum_observations,b,c)
    }
    pub(super) fn parameter(&self,sample:&Value)->Result<Range>{
        let t=clock(&sample["timeMicroseconds"])?;let r=clock(&sample["maximumTimeErrorMicroseconds"])?;
        Ok(self.normalized(t-r,t+r))
    }
    fn normalized(&self,lo:u64,hi:u64)->Range{
        let d=Range::exact((self.end-self.start) as f64);
        // The admitted original clock is closed; outward arithmetic must
        // not manufacture times before its first or beyond its last key.
        // Endpoint identity is exact even with non-dyadic duration.
        if lo==hi&&lo==self.start{return Range::exact(0.);}
        if lo==hi&&hi==self.end{return Range::exact(1.);}
        let r=Range::interval((lo-self.start) as f64,(hi-self.start) as f64).div(d);
        if r.defined{Range::interval(r.low.max(0.),r.high.min(1.))}else{r}
    }
    pub(super) fn is_rigid(&self)->bool{matches!(self.law,PathLaw::PrincipalAxisCayley{..})}
    pub(super) fn is_articulated(&self)->bool{matches!(self.law,PathLaw::ArticulatedTrs)}
    pub(super) fn pose(&self,a:Box3,z:Box3,t:Range)->Box3{self.law.position(a,z,t)}
    pub(super) fn equivalent_endpoint(&self,a:Box3,z:Box3,tolerance:f64,worst:&mut f64)->bool{
        !self.is_rigid()||equivalent(self.pose(a,z,Range::exact(1.)),z,tolerance,worst)
    }
    pub(super) fn admit_native_bank(&self,a:&Value,z:&Value,start:&[Matrix],end:&[Matrix],coordinate_error:f64,
        matrix_error:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        if self.is_articulated(){return Ok(false);}
        if !self.is_rigid(){return affine(a,z,start,end,b,c);}
        if start.is_empty()||start.len()!=end.len(){return Ok(false);}
        let mut worst=0.;
        let t=Range::exact(1.);
        for (left,right) in start.iter().zip(end){
            b.charge(864,c)?;
            for col in 0..4{
                let a=std::array::from_fn(|k|Range::exact(left[k][col]));
                let z=std::array::from_fn(|k|Range::exact(right[k][col]));
                let (expected,tolerance)=if col==3{(self.pose(a,z,t),coordinate_error)}else{(self.law.rotate(a,t),matrix_error)};
                if !equivalent(expected,z,tolerance,&mut worst){return Ok(false);}
            }
        }
        Ok(true)
    }
    pub(super) fn finish(&self,a:&[Box3],z:&[Box3],faces:&[[usize;3]],parts:&[Value],worst:f64,seam_checks:usize,endpoint_error:f64,
        b:&mut Budget,c:&AtomicBool)->Result<Value>{
        self.finish_from(a,z,faces,parts,0,self.maximum_pairs,worst,seam_checks,endpoint_error,b,c)
    }
    // Verify the complete combined shell but emit only the selected tail
    // parts, so a carried-element query does not duplicate the body samples.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn finish_from(&self,a:&[Box3],z:&[Box3],faces:&[[usize;3]],parts:&[Value],output_offset:usize,maximum_pairs:usize,
        worst:f64,seam_checks:usize,endpoint_error:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if self.is_articulated(){return Err("E_INTEGRITY: articulated sweeps require actual local joint projection, not interpolation of posed vertices".into());}
        if a.is_empty()||a.len()!=z.len()||seam_checks==0{return Ok(unresolved("unresolved-empty-measured-sweep-domain"));}
        let anchor:Point=std::array::from_fn(|k|center(z[0][k])-center(a[0][k]));
        let mut frontier=vec![(0f64,1f64,0usize)];let mut cells=0usize;let mut accepted=0usize;
        b.reserve(u64::try_from(self.maximum_depth+1)?.checked_mul(64).ok_or("E_LIMIT: directed sweep subdivision frontier")?)?;
        let maximum_pairs=maximum_pairs.min(self.maximum_pairs);let mut pairs=maximum_pairs;
        if self.is_rigid(){
            // The directed start shell is enough for the mathematical path:
            // a single proper rigid transform preserves its continuous
            // nondegeneracy, intersections and topology at all real times.
            if !crate::owned_mechanics::verify_directed_shell_cell(a,faces,maximum_pairs,&mut pairs,b,c)?{
                return Ok(unresolved("unresolved-combined-rig-rigid-start-shell"));
            }
            cells=1;accepted=1;frontier.clear();
        }
        while let Some((lo,hi,depth))=frontier.pop(){
            b.charge(48,c)?;
            if cells==self.maximum_cells||pairs==0{return Ok(unresolved("unresolved-combined-rig-sweep-cell-or-pair-limit"));}
            cells+=1;
            let good=b.with_live_scope(|b|{
                b.reserve(u64::try_from(a.len())?.checked_mul(96).ok_or("E_LIMIT: actual combined swept coordinate cells")?)?;
                let mut points=Vec::new();points.try_reserve_exact(a.len())?;
                for (&left,&right) in a.iter().zip(z){
                    b.charge(128,c)?;
                    // Evaluate the entire cell in a co-moving frame: subtract the
                    // same translation from every vertex, never alter relative shape.
                    points.push(std::array::from_fn(|k|{
                        let d=right[k].sub(left[k]).sub(Range::exact(anchor[k]));
                        let first=left[k].add(d.mul(Range::exact(lo)));
                        let last=left[k].add(d.mul(Range::exact(hi)));
                        if !first.defined||!last.defined{return Range::interval(f64::NAN,f64::NAN);}
                        Range::interval(first.low.min(last.low),first.high.max(last.high))
                    }));
                }
                crate::owned_mechanics::verify_directed_shell_cell(&points,faces,maximum_pairs,&mut pairs,b,c)
            })?;
            if good{accepted+=1;continue;}
            if depth==self.maximum_depth{return Ok(unresolved("unresolved-combined-rig-sweep-interior-shell"));}
            let mid=(lo+hi)*0.5;
            frontier.push((mid,hi,depth+1));frontier.push((lo,mid,depth+1));
        }
        let mut outputs=Vec::new();outputs.try_reserve_exact(self.requested.len())?;
        for t in self.requested{
            let time=clock(t)?;let alpha=self.normalized(time,time);
            let mut offset=output_offset;let mut submeshes=Vec::new();
            for part in parts{
                let vertex_count=array(&part["vertices"])?.len();
                let end=offset.checked_add(vertex_count).filter(|v|*v<=a.len()).ok_or("E_INTEGRITY: actual timed pose part span")?;
                let mut vertices=Vec::new();vertices.try_reserve_exact(vertex_count)?;
                b.reserve(u64::try_from(vertex_count)?.checked_mul(528).and_then(|v|v.checked_add(256))
                    .ok_or("E_LIMIT: native timed combined skin output coordinates")?)?;
                for (&left,&right) in a[offset..end].iter().zip(&z[offset..end]){
                    b.charge(if self.is_rigid(){768}else{128},c)?;
                    let bounds=self.pose(left,right,alpha);
                    if bounds.iter().any(|r|!r.defined){return Err("E_NUMERIC: directed timed pose display output".into());}
                    vertices.push(bounds.map(|r|[center(r),r.low,r.high]));
                }
                offset=end;
                // The exact unchanged triangles and the frame are referenced by
                // the part order and IDs of nativePosedBody, not copied per time.
                submeshes.push(json!({"id":part["id"],"vertexCentreLowerUpperMetres":vertices}));
            }
            if offset!=a.len(){return Err("E_INTEGRITY: actual timed pose part coverage".into());}
            outputs.push(json!({"timeMicroseconds":time,"components":submeshes}));
        }
        let state=if self.is_rigid(){"native-rigid-rotation-segment-with-independent-observations-and-directed-shell"}
            else{"native-affine-skin-segment-with-independent-observations-and-directed-shell"};
        Ok(json!({"schema":"asterion.character-verified-combined-body-sweep/1","state":state,
            "startMicroseconds":self.start,"endMicroseconds":self.end,"intermediateObservedSamples":self.samples.len(),
            "observationsEvidenceRoot":self.record["evidenceRoot"],"sourceSideSeamChecks":seam_checks,"actualIntervalShellCells":cells,
            "acceptedIntervalShellCells":accepted,"actualDirectedShellPairsChecked":maximum_pairs-pairs,
            "maximumObservedCoordinateErrorMetres":worst,"samples":outputs,
            "poseLaw":self.law.name(),"actualEnrolledRigEndpointAgreementUpperMetres":endpoint_error,
            "shellProofMethod":if self.is_rigid(){"directed-start-shell-and-analytic-proper-isometry"}else{"bounded-co-moving-interval-subdivision"},
            "topologyAndFrame":"nativePosedBody","heldoutUsedForFitting":false,
            "continuousShellProof":true,"independentAccuracyOnlyAtCapturedTimes":true,
            "arbitraryFuturePosesVerified":false,"canonicalMutation":false}))
    }
    /// Verify the actual hierarchy over the entire interval, not a linear
    /// interpolation of already deformed mesh endpoints. The same projector
    /// can append independently retained mounted equipment before the
    /// complete shell check; output_offset then selects only that element.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn finish_projected(&self,vertex_count:usize,faces:&[[usize;3]],parts:&[Value],output_offset:usize,
        maximum_pairs:usize,worst:f64,seam_checks:usize,endpoint_error:f64,
        mut project:impl FnMut(Range,&mut Budget)->Result<Vec<Box3>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if !self.is_articulated()||vertex_count==0||faces.is_empty()||seam_checks==0||output_offset>vertex_count{
            return Err("E_BINDING: complete measured articulated sweep domain".into());
        }
        let maximum_pairs=maximum_pairs.min(self.maximum_pairs);
        let mut pairs=maximum_pairs;let mut cells=0usize;let mut accepted=0usize;
        b.reserve(u64::try_from(self.maximum_depth+1)?.checked_mul(64).ok_or("E_LIMIT: articulated interval frontier")?)?;
        let mut frontier=vec![(0f64,1f64,0usize)];
        while let Some((lo,hi,depth))=frontier.pop(){
            b.charge(96,c)?;
            if cells==self.maximum_cells||pairs==0{return Ok(unresolved("unresolved-combined-rig-sweep-cell-or-pair-limit"));}
            cells+=1;
            let good=b.with_live_scope(|b|{
                let points=project(Range::interval(lo,hi),b)?;
                if points.len()!=vertex_count{return Err("E_INTEGRITY: articulated shell vertex roster changed".into());}
                if points.iter().flatten().any(|r|!r.defined){return Ok(false);}
                crate::owned_mechanics::verify_directed_shell_cell(&points,faces,maximum_pairs,&mut pairs,b,c)
            })?;
            if good{accepted+=1;continue;}
            if depth==self.maximum_depth{return Ok(unresolved("unresolved-combined-rig-sweep-interior-shell"));}
            let mid=lo+(hi-lo)*0.5;
            frontier.push((mid,hi,depth+1));frontier.push((lo,mid,depth+1));
        }
        let mut outputs=Vec::new();outputs.try_reserve_exact(self.requested.len())?;
        for t in self.requested{
            let time=clock(t)?;let alpha=self.normalized(time,time);
            let output=b.with_live_scope(|b|{
                let points=project(alpha,b)?;
                if points.len()!=vertex_count{return Err("E_INTEGRITY: actual timed articulated vertex roster".into());}
                let mut offset=output_offset;let mut submeshes=Vec::new();
                for part in parts{
                    let n=array(&part["vertices"])?.len();
                    let end=offset.checked_add(n).filter(|v|*v<=points.len()).ok_or("E_INTEGRITY: actual timed articulated part span")?;
                    b.reserve(u64::try_from(n)?.checked_mul(528).and_then(|v|v.checked_add(256)).ok_or("E_LIMIT: native timed articulated coordinates")?)?;
                    let mut vertices=Vec::new();vertices.try_reserve_exact(n)?;
                    for bounds in &points[offset..end]{
                        b.charge(96,c)?;
                        if bounds.iter().any(|r|!r.defined){return Err("E_NUMERIC: directed timed articulated coordinates".into());}
                        vertices.push(bounds.map(|r|[center(r),r.low,r.high]));
                    }
                    submeshes.push(json!({"id":part["id"],"vertexCentreLowerUpperMetres":vertices}));
                    offset=end;
                }
                if offset!=vertex_count{return Err("E_INTEGRITY: actual timed articulated part coverage".into());}
                Ok(json!({"timeMicroseconds":time,"components":submeshes}))
            })?;
            b.reserve(crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            outputs.push(output);
        }
        Ok(json!({"schema":"asterion.character-verified-combined-body-sweep/1",
            "state":"native-articulated-trs-segment-with-independent-observations-and-directed-shell",
            "startMicroseconds":self.start,"endMicroseconds":self.end,"intermediateObservedSamples":self.samples.len(),
            "observationsEvidenceRoot":self.record["evidenceRoot"],"sourceSideSeamChecks":seam_checks,
            "actualIntervalShellCells":cells,"acceptedIntervalShellCells":accepted,
            "actualDirectedShellPairsChecked":maximum_pairs-pairs,"maximumObservedCoordinateErrorMetres":worst,
            "samples":outputs,"poseLaw":self.law.name(),"actualEnrolledRigEndpointAgreementUpperMetres":endpoint_error,
            "shellProofMethod":"directed-hierarchical-local-trs-and-complete-shell-subdivision",
            "topologyAndFrame":"nativePosedBody","heldoutUsedForFitting":false,"continuousShellProof":true,
            "independentAccuracyOnlyAtCapturedTimes":true,"arbitraryFuturePosesVerified":false,"canonicalMutation":false}))
    }
}
fn validate_probes(samples:&[Value],start:u64,end:u64,maximum_gap:u64,maximum_observations:usize,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    if samples.is_empty()||samples.len()>maximum_observations{return Err("E_LIMIT: bounded independent observed trajectory probes".into());}
    let mut previous_earliest=start;let mut previous_latest=start;
    for row in samples{
        b.charge(96,c)?;
        let t=clock(&row["timeMicroseconds"])?;let r=clock(&row["maximumTimeErrorMicroseconds"])?;
        let low=t.checked_sub(r).ok_or("E_TIME: captured observation precedes original segment clock")?;
        if low<=previous_latest||t+r>=end||t+r-previous_earliest>maximum_gap{
            return Err("E_EVIDENCE: strictly ordered independently timed interior probes cover the segment at enrolled spacing".into());
        }
        previous_earliest=low;previous_latest=t+r;
    }
    if end-previous_earliest>maximum_gap{return Err("E_EVIDENCE: uncovered final interval on captured rig segment clock".into());}
    Ok(())
}
fn at(left:Box3,right:Box3,alpha:Range)->Box3{
    std::array::from_fn(|k|left[k].add(right[k].sub(left[k]).mul(alpha)))
}
fn equivalent(a:Box3,z:Box3,tolerance:f64,worst:&mut f64)->bool{
    a.into_iter().zip(z).all(|(x,y)|{
        let d=x.sub(y);let e=d.low.abs().max(d.high.abs());
        if !d.defined||e>tolerance{return false;}
        *worst=worst.max(e);true
    })
}
fn center(r:Range)->f64{(r.low*0.5+r.high*0.5).clamp(r.low,r.high)}

/// In this law each local joint can translate independently. Fixed local
/// linear maps imply affine world translations all the way through the native
/// hierarchy. Changing rotation/scale would need a different analytic proof.
pub(super) fn affine(a:&Value,z:&Value,start:&[Matrix],end:&[Matrix],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let left=array(a)?;let right=array(z)?;
    if left.len()!=right.len()||left.len()!=start.len()||start.len()!=end.len(){return Ok(false);}
    for i in 0..left.len(){
        b.charge(128,c)?;
        if ["id","parent","rotation","scale"].iter().any(|&k|left[i][k]!=right[i][k])||
            (0..3).any(|axis|(0..3).any(|j|start[i][axis][j]!=end[i][axis][j])){
            return Ok(false);
        }
    }
    Ok(true)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn endpoints_do_not_admit_a_triangle_collapsing_between_observations(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let record=json!({"evidenceRoot":"source"});
        let sweep=Sweep{record:&record,samples:&[],requested:&[],start:0,end:10,
            maximum_pairs:128,maximum_cells:128,maximum_depth:6,law:PathLaw::AffineTranslation,maximum_gap:10,maximum_observations:4};
        let exact=|p:Point|p.map(Range::exact);
        let a=[exact([0.,0.,0.]),exact([1.,0.,0.]),exact([0.,1.,0.])];
        let z=[exact([0.,0.,0.]),exact([-1.,0.,0.]),exact([0.,1.,0.])];
        let faces=[[0,1,2]];
        let mut left=8;
        assert!(crate::owned_mechanics::verify_directed_shell_cell(&a,&faces,8,&mut left,&mut b,&c).unwrap());
        assert!(crate::owned_mechanics::verify_directed_shell_cell(&z,&faces,8,&mut left,&mut b,&c).unwrap());
        let result=sweep.finish(&a,&z,&faces,&[],0.,1,0.,&mut b,&c).unwrap();
        assert_eq!(result["state"],"unresolved-combined-rig-sweep-interior-shell");
        assert!(result["samples"].is_null());
    }
}
