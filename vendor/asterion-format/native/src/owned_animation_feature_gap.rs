//! Reachability-based feature continuation across missing or ambiguous
//! raster observations. Retain every reachable history, do not manufacture
//! a hidden trajectory, and require an independent unique actual raster
//! observation over the full retained hypothesis set before reacquisition.
use super::{count,pixel,affine,contains,select,discrepancy,transform_close,Track,Raster,Pose,Pixel,Budget,Range,Value,Result};
use serde_json::json;
use std::collections::{BTreeMap,BTreeSet};

pub(super) struct Limits{gap:usize,hypotheses:usize}
impl Limits{
    pub(super) fn read(row:&Value)->Result<Option<Self>>{
        let Some(v)=row.get("visibilityRecovery")else{return Ok(None);};
        if v.as_object().is_none_or(|v|v.len()!=2){return Err("E_TYPE: calibrated native feature visibility recovery grant".into());}
        let gap=count(&v["maximumUnobservedFrames"])?;let hypotheses=count(&v["maximumReachableHypotheses"])?;
        if gap==0||hypotheses==0{return Err("E_TYPE: positive recovery duration and hypothesis resource admission".into());}
        Ok(Some(Self{gap,hypotheses}))
    }
}
pub(super) fn workspace(row:&Value,append:usize)->Result<u64>{
    let Some(limits)=Limits::read(row)?else{return Ok(0);};
    // Both old and new exact histories, candidate appearance map, serialized
    // frontier (including its receipt copy) and per-frame observations.
    let bytes=u64::try_from(limits.hypotheses)?.checked_mul(4096).and_then(|v|v.checked_add(u64::try_from(append).ok()?.checked_mul(1024)?))
        .and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: bounded native visibility recovery workspace")?;
    Ok(bytes)
}
#[derive(Clone,Copy,PartialEq,Eq,PartialOrd,Ord)]
struct History{older:Option<Pose>,last:Pose}
fn wire_pose(p:Pose)->Value{json!({"center":p.center,"matrix":p.transform})}
fn read_pose(v:&Value,t:&Track<'_>)->Result<Pose>{
    let p=Pose{center:pixel(&v["center"])?,transform:affine(&v["matrix"])?};
    if !t.affine.contains(&p.transform)||!contains(p,t){return Err("E_BINDING: recovered feature state outside original calibrated support".into());}Ok(p)
}
fn step_ok(a:Pose,z:Pose,t:&Track<'_>)->bool{
    a.center.into_iter().zip(z.center).all(|(a,z)|a.abs_diff(z)<=t.step)&&
        t.affine_step.is_none_or(|max|transform_close(a.transform,z.transform,max))
}
// Necessary displacement bound from the actual last visible anchor. This
// is not a hidden-trajectory certificate; the retained exact set is still
// the authenticated frontier from the prior committed window.
fn within_elapsed(a:Pose,z:Pose,t:&Track<'_>,elapsed:usize)->bool{
    a.center.into_iter().zip(z.center).all(|(a,z)|a.abs_diff(z)<=t.step.saturating_mul(elapsed))
        &&t.affine_step.is_none_or(|bound|transform_close(a.transform,z.transform,
            bound.saturating_mul(u64::try_from(elapsed).unwrap_or(u64::MAX))))
}
fn occupancy(occupied:&mut BTreeSet<(usize,Pixel)>,frame:usize,p:Pose)->Result<()>{
    if !occupied.insert((frame,p.center)){return Err("E_UNACCEPTED: independently observed features share one actual raster correspondence".into());}Ok(())
}
struct State{
    histories:BTreeSet<History>,current:Option<Pose>,previous:Option<Pose>,last_observed:Pose,last_observed_frame:usize,gap:usize,
}
impl State{
    fn initial(seed:Pose,absolute:usize)->Self{
        Self{histories:BTreeSet::from([History{older:None,last:seed}]),current:Some(seed),previous:None,last_observed:seed,last_observed_frame:absolute,gap:0}
    }
    fn restore(v:&Value,t:&Track<'_>,offset:usize,limits:&Limits,b:&mut Budget<'_>)->Result<Self>{
        if v["role"]!=t.label||v["feature"]!=*t.feature||v["independentCalibration"]!=*t.pin||count(&v["pixelSubdivisions"])?!=t.subdivisions{
            return Err("E_BINDING: visibility recovery changed original independent calibration".into());
        }
        let raw=&v["visibilityRecovery"];
        let gap=count(&raw["unobservedFrames"])?;let last_observed_frame=count(&raw["lastObservedFrame"])?;
        // Legacy unresolved frontiers may have discarded hidden histories on
        // an ambiguous raster. Resume them only by replaying the authentic
        // earlier committed windows, not by accepting a truncated set.
        if raw["schema"]!="asterion.native-feature-reachability/2"
            &&!(raw["schema"]=="asterion.native-feature-reachability/1"&&gap==0){
            return Err("E_BINDING: unresolved legacy feature frontier requires authenticated replay; full reachability state required".into());
        }
        if gap>limits.gap||last_observed_frame.checked_add(gap).and_then(|x|x.checked_add(1))!=Some(offset){
            return Err("E_BINDING: resumed visibility recovery changed its actual observation clock".into());
        }
        let last_observed=read_pose(&raw["lastObserved"],t)?;
        let read_optional=|x:&Value|if x.is_null(){Ok(None)}else{read_pose(x,t).map(Some)};
        let current=read_optional(&raw["currentObserved"])?;let previous=read_optional(&raw["previousObserved"])?;
        if current.is_some()!=(gap==0)||current.is_some_and(|p|p!=last_observed)||
            current.map(|p|json!(p.center)).unwrap_or(Value::Null)!=v["lastLattice"]||
            previous.map(|p|json!(p.center)).unwrap_or(Value::Null)!=v["olderLattice"]||
            (gap==1&&previous!=Some(last_observed))||(gap>1&&previous.is_some())||
            (t.affine_step.is_some()&&(current.map(|p|json!(p.transform)).unwrap_or(Value::Null)!=v["lastAffine"]||
                previous.map(|p|json!(p.transform)).unwrap_or(Value::Null)!=v["olderAffine"])){
            return Err("E_BINDING: retained feature visibility cannot substitute a hidden position".into());
        }
        let rows=raw["histories"].as_array().filter(|v|!v.is_empty()&&v.len()<=limits.hypotheses).ok_or("E_BINDING: retained full reachable feature histories")?;
        let mut histories=BTreeSet::new();
        for row in rows{
            b.charge(96,0)?;
            let h=History{older:read_optional(&row["older"])?,last:read_pose(&row["last"],t)?};
            if h.older.is_some_and(|p|!step_ok(p,h.last,t))||current.is_some_and(|p|h.last!=p)||
                previous.is_some_and(|p|h.older!=Some(p))||
                (gap>0&&(!within_elapsed(last_observed,h.last,t,gap)||
                    h.older.is_none_or(|p|!within_elapsed(last_observed,p,t,gap-1))))||
                !histories.insert(h){
                return Err("E_BINDING: incomplete or conflicting retained feature reachability history".into());
            }
        }
        Ok(Self{histories,current,previous,last_observed,last_observed_frame,gap})
    }
    fn frontier(&self,t:&Track<'_>)->Value{
        let mut v=json!({"role":t.label,"feature":t.feature,"independentCalibration":t.pin,"pixelSubdivisions":t.subdivisions,
            "olderLattice":self.previous.map(|p|p.center),"lastLattice":self.current.map(|p|p.center),
            "visibilityRecovery":{"schema":"asterion.native-feature-reachability/2","unobservedFrames":self.gap,
                "lastObservedFrame":self.last_observed_frame,"lastObserved":wire_pose(self.last_observed),
                "currentObserved":self.current.map(wire_pose),"previousObserved":self.previous.map(wire_pose),
                "histories":self.histories.iter().map(|h|json!({"older":h.older.map(wire_pose),"last":wire_pose(h.last)})).collect::<Vec<_>>()}});
        if t.affine_step.is_some(){v["olderAffine"]=json!(self.previous.map(|p|p.transform));v["lastAffine"]=json!(self.current.map(|p|p.transform));}v
    }
}
fn transition(r:&Raster<'_>,frame:usize,state:&State,t:&Track<'_>,anchor:&[f64],limits:&Limits,b:&mut Budget<'_>)->Result<(BTreeSet<History>,Option<(Pose,Range,Option<f64>)>,&'static str)>{
    let mut reachable=BTreeSet::new();
    let mut appearance=BTreeMap::<Pose,Option<Range>>::new();
    for h in &state.histories{
        let floor=h.last.center.map(|n|n.saturating_sub(t.step).max(t.minimum));
        let ceiling:[usize;2]=std::array::from_fn(|i|h.last.center[i].saturating_add(t.step).min(t.maximum[i]));
        for y in floor[1]..=ceiling[1]{for x in floor[0]..=ceiling[0]{
            b.charge(32,0)?;let center=[x,y];
            if h.older.is_some_and(|old|(0..2).any(|axis|{
                (center[axis] as i128-2*h.last.center[axis] as i128+old.center[axis] as i128).unsigned_abs()>t.turn as u128
            })){continue;}
            for &transform in &t.affine{
                b.charge(48,0)?;
                let p=Pose{center,transform};
                if !step_ok(h.last,p,t)||!contains(p,t){continue;}
                let history=History{older:Some(h.last),last:p};
                if !reachable.contains(&history){
                    if reachable.len()>=limits.hypotheses{return Err("E_RESOURCE_EXHAUSTED: exact reachable feature histories exceed their independently enrolled grant".into());}
                    reachable.insert(history);
                }
                if !appearance.contains_key(&p){appearance.insert(p,discrepancy(r,frame,p,t,anchor,b)?);}
            }
        }}
    }
    if reachable.is_empty(){return Err("E_UNACCEPTED: actual feature has no reachable calibrated raster support".into());}
    let mut best:Option<(Pose,Range)>=None;let mut other_lower=f64::INFINITY;
    for (&p,error) in &appearance{
        b.charge(16,0)?;
        let Some(error)=*error else{continue};
        if best.is_none_or(|(_,old)|error.high<old.high){
            if let Some((_,old))=best{other_lower=other_lower.min(old.low);}
            best=Some((p,error));
        }else{other_lower=other_lower.min(error.low);}
    }
    if let Some((p,error))=best{
        let gap=if other_lower.is_infinite(){None}else{Some(Range::exact(other_lower).sub(Range::exact(error.high)).low)};
        if error.high<=t.limit&&gap.is_none_or(|g|g>=t.margin){
            reachable.retain(|h|h.last==p);
            return Ok((reachable,Some((p,error,gap)),"unique-visible"));
        }
    }
    // A definite lack of any acceptable appearance is not proof of
    // occluder geometry. Preserve the full reachable set and distinguish it
    // from ambiguous visible evidence. No positions are published as seen.
    if appearance.values().any(|e|e.is_some_and(|v|v.low<=t.limit)){
        // Ambiguous visible patches can be distractors while the original
        // is occluded. A bad or absent match at another reachable position
        // is not independent evidence that the hidden original is absent.
        // Preserve the full motion-admitted set, including nonmatching and
        // alpha-invisible positions; never prune on an unassigned raster.
        Ok((reachable,None,"ambiguous-visible"))
    }else{Ok((reachable,None,"no-admissible-visible-match"))}
}
pub(super) fn observe(r:&Raster<'_>,t:&Track<'_>,anchor:&[f64],prior:Option<&Value>,clock:[usize;3],limits:&Limits,
    occupied:&mut BTreeSet<(usize,Pixel)>,original_flow:&mut super::super::temporal_flow::Trace<'_>,
    b:&mut Budget<'_>)->Result<(Value,Value)>{
    let [offset,skip,append]=clock;
    let (mut state,from)=if let Some(old)=prior{(State::restore(old,t,offset,limits,b)?,skip)}else{
        let seed=Pose{center:t.seed,transform:t.affine[0]};
        let(best,_,_)=select(r,skip,t,anchor,None,seed,b)?;
        if best!=seed{return Err("E_UNACCEPTED: actual initial feature needs unique original correspondence".into());}
        occupancy(occupied,skip,seed)?;
        (State::initial(seed,offset),skip+1)
    };
    let entering=state.current;
    let mut first=if offset==0{state.current}else{None};
    let mut second=None;
    let mut observations=Vec::new();let mut reacquired=Vec::new();let mut worst=0f64;let mut smallest=f64::INFINITY;
    for frame in from..skip+append{
        let absolute=offset.checked_add(frame-skip).ok_or("E_LIMIT: feature observation clock")?;
        let (histories,seen,kind)=transition(r,frame,&state,t,anchor,limits,b)?;
        state.previous=state.current;state.current=seen.map(|v|v.0);state.histories=histories;
        if let Some((p,error,margin))=seen{
            occupancy(occupied,frame,p)?;
            // Only the last genuinely observed sample and the current uniquely
            // visible sample are compared. Hidden histories never provide a
            // witness; even a known endpoint cannot be selected from a tie.
            original_flow.advance(state.last_observed_frame,absolute,state.last_observed.center,p.center,b)?;
            if state.gap>0{
                reacquired.push(json!({"priorObservedFrame":state.last_observed_frame,"reacquiredFrame":absolute,
                    "unobservedFrames":state.gap,"priorObservedLattice":state.last_observed.center,"reacquiredLattice":p.center,
                    "priorObservedAffine":state.last_observed.transform,"reacquiredAffine":p.transform,
                    "remainingReachableHistories":state.histories.len(),"hiddenTrajectoryProved":false,
                    "canonicalIdentityProved":false,"minimumDistinctCandidateSeparationLower":margin,
                    "maximumMeanSquaredErrorUpper":error.high}));
            }
            state.last_observed=p;state.last_observed_frame=absolute;state.gap=0;
            worst=worst.max(error.high);if let Some(v)=margin{smallest=smallest.min(v);}
        }else{
            state.gap=state.gap.checked_add(1).ok_or("E_LIMIT: unresolved feature frame count")?;
            if state.gap>limits.gap{return Err("E_UNACCEPTED: feature has exceeded its actual enrolled unobserved-frame authority without unique recovery".into());}
        }
        if frame==skip{first=state.current;}
        if frame==skip+1{second=state.current;}
        observations.push(json!({"frame":absolute,"state":kind,"observedLattice":state.current.map(|p|p.center),
            "reachableHistories":state.histories.len(),"unobservedFrames":state.gap}));
    }
    let next=state.frontier(t);
    let mut receipt=json!({"role":t.label,"feature":t.feature,"independentCalibration":t.pin,"pixelSubdivisions":t.subdivisions,
        "enteringLattice":entering.map(|p|p.center),"lastLattice":state.current.map(|p|p.center),
        "penultimateLattice":state.previous.map(|p|p.center),"firstCommittedLattice":first.map(|p|p.center),"secondCommittedLattice":second.map(|p|p.center),
        "enteringPixel":entering.map(|p|p.center.map(|n|n as f64/t.subdivisions as f64)),
        "lastPixel":state.current.map(|p|p.center.map(|n|n as f64/t.subdivisions as f64)),
        "maximumMeanSquaredErrorUpper":worst,"minimumDistinctCandidateSeparationLower":smallest.is_finite().then_some(smallest),
        "visibilityObservations":observations,"observedReacquisitions":reacquired,"retainedGapFrontier":next,
        "hiddenTrajectoryProved":false,"physicalOccluderProved":false});
    if t.affine_step.is_some(){
        receipt["enteringAffine"]=json!(entering.map(|p|p.transform));receipt["lastAffine"]=json!(state.current.map(|p|p.transform));
        receipt["penultimateAffine"]=json!(state.previous.map(|p|p.transform));receipt["firstCommittedAffine"]=json!(first.map(|p|p.transform));
        receipt["secondCommittedAffine"]=json!(second.map(|p|p.transform));
    }
    if original_flow.has_expected(){receipt["originalTemporalFlow"]=original_flow.finish()?;}
    Ok((next,receipt))
}
