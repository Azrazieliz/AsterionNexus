//! Compare actual newly committed local raster displacements to a separately
//! admitted original capture. Generic smoothness alone is not this evidence.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

fn exact(v:&Value)->Result<i64>{v.as_i64().filter(|n|n.unsigned_abs()<1<<53)
    .ok_or_else(||"E_EVIDENCE: exact signed temporal witness lattice".into())}
fn pair(v:&Value)->Result<[i64;2]>{
    let a=v.as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: actual original feature coordinates")?;
    Ok([exact(&a[0])?,exact(&a[1])?])
}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_EVIDENCE: exact original temporal witness frame")?)?)}
fn from_frame(row:&Value,to:usize)->Result<usize>{
    if let Some(first)=row.get("fromFrame"){index(first)}else{to.checked_sub(1).ok_or_else(||"E_EVIDENCE: adjacent original flow requires an actual prior frame".into())}
}
pub(super) fn selected<'a>(policy:Option<&'a Value>,tracks:Option<&Value>,input:&Value,previous:&Value,total:usize,offset:usize,
    b:&mut Budget<'_>)->Result<Option<&'a Value>>{
    let raw=&input["temporalFlowWitness"];
    let id=if raw.is_null(){None}else{Some(raw.as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: exact optional original motion comparison identity")?)};
    let Some(id)=id else{
        if !previous["heldOutTemporalFlow"].is_null(){return Err("E_BINDING: interrupted temporal comparison cannot be skipped on resume".into());}
        return Ok(None);
    };
    let roster=policy.and_then(Value::as_array).ok_or("E_EVIDENCE: no signed independent original temporal roster")?;
    let mut matches=roster.iter().filter(|row|row["id"]==id);
    b.charge(roster.len()as u64,0)?;
    let row=matches.next().ok_or("E_EVIDENCE: temporal flow witness was not enrolled")?;
    if matches.next().is_some()||row["schema"]!="asterion.native-heldout-temporal-flow/1"||
        row["original"]["partition"]!="protected-independent"||row["conditioningSha256"].is_null()||
        row["original"]["mediaSha256"]==row["conditioningSha256"]||row["conditioningSha256"]!=input["conditioningSha256"]||
        index(&row["frameCount"])?!=total||row["frameDelay"]!=input["frameDelay"]{
        return Err("E_BINDING: original temporal comparison needs the exact conditioning raster, independent capture and playback clock".into());
    }
    if offset!=0&&previous["heldOutTemporalFlow"]!=row["id"]||
        offset==0&&!previous["heldOutTemporalFlow"].is_null(){
        return Err("E_BINDING: resumed original temporal comparison identity changed".into());
    }
    let witnesses=row["witnesses"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: signed nonempty motion witness set")?;
    if offset==0{
        let tracks=tracks.and_then(Value::as_array).ok_or("E_EVIDENCE: actual committed raster feature enrollment")?;
        let mut previous=None;
        for witness in witnesses{
            b.charge(tracks.len()as u64+2,0)?;
            let role=witness["role"].as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: original flow semantic role")?;
            let frame=index(&witness["toFrame"])?;
            let first=from_frame(witness,frame)?;
            let track=tracks.iter().find(|track|track["role"]==role).ok_or("E_EVIDENCE: original motion witness has no enrolled raster feature role")?;
            let max_gap=track["visibilityRecovery"]["maximumUnobservedFrames"].as_u64().unwrap_or(0);
            if frame>=total||first>=frame||previous.is_some_and(|key|key>=(role,frame))||
                u64::try_from(frame-first-1)? > max_gap{
                return Err("E_EVIDENCE: sorted original motion endpoints need an actual calibrated visibility interval".into());
            }
            previous=Some((role,frame));
        }
    }
    Ok(Some(row))
}

#[derive(Default)]
pub(super) struct Trace<'a>{
    pending:&'a [Value],len:usize,checked:usize,maximum_error:i64,nonstationary:usize,reacquired:usize,original_capture:bool,
    observed_intervals:Vec<[usize;2]>
}
impl<'a> Trace<'a>{
    pub(super) fn start(scope:Option<&'a Value>,role:&str,offset:usize,append:usize,original_capture:bool,b:&mut Budget<'_>)->Result<Self>{
        let Some(scope)=scope else{return Ok(Self::default());};
        let rows=scope["witnesses"].as_array().ok_or("E_EVIDENCE: actual original flow rows")?;
        let until=offset.checked_add(append).ok_or("E_LIMIT: original temporal comparison window")?;
        b.charge(rows.len().max(1).ilog2()as u64*4+2,0)?;
        let start=rows.partition_point(|row|row["role"].as_str().unwrap_or("")<role);
        let stop=rows.partition_point(|row|row["role"].as_str().unwrap_or("")<=role);
        let own=&rows[start..stop];
        // Roster registration already proves each role's order exactly.
        let limit=own.len().max(1).ilog2()as u64*4+2;
        b.charge(limit,0)?;
        let first=own.partition_point(|row|row["toFrame"].as_u64().unwrap_or(0)<offset as u64);
        let last=own.partition_point(|row|row["toFrame"].as_u64().unwrap_or(0)<until as u64);
        let pending=&own[first..last];
        let mut observed_intervals=Vec::new();
        if !original_capture{observed_intervals.try_reserve_exact(pending.len())?;}
        Ok(Self{pending,len:pending.len(),original_capture,observed_intervals,..Self::default()})
    }
    pub(super) fn expected(&self)->usize{self.len}
    pub(super) fn has_expected(&self)->bool{self.len!=0}
    pub(super) fn advance(&mut self,prior_frame:usize,frame:usize,prior:[usize;2],current:[usize;2],b:&mut Budget<'_>)->Result<()>{
        let Some(row)=self.pending.first()else{return Ok(());};
        b.charge(1,0)?;
        let measured=index(&row["toFrame"])?;
        if frame<measured{return Ok(());}
        if frame>measured{return Err("E_EVIDENCE: enrolled original temporal witness lost its actual committed sample".into());}
        let first=from_frame(row,measured)?;
        if first!=prior_frame{return Err("E_UNACCEPTED: actual visible/reacquired original motion interval differs from signed endpoint times".into());}
        let start=pair(&row["priorLattice"])?;let end=pair(&row["nextLattice"])?;
        if self.original_capture && (prior.map(|x|i64::try_from(x).ok())!=start.map(Some)
            ||current.map(|x|i64::try_from(x).ok())!=end.map(Some)){
            return Err("E_UNACCEPTED: independently reopened original pixels do not place the feature on both signed endpoint coordinates".into());
        }
        let tolerance=exact(&row["maximumDisplacementErrorTicks"])?;
        if tolerance<=0{return Err("E_EVIDENCE: actual signed positive displacement uncertainty".into());}
        let ref_flow=[end[0]-start[0],end[1]-start[1]];
        let delta=|axis:usize|->Result<i128>{Ok(i128::from(i64::try_from(current[axis])?)-i128::from(i64::try_from(prior[axis])?))};
        let live=[delta(0)?,delta(1)?];
        let dx=live[0]-i128::from(ref_flow[0]);let dy=live[1]-i128::from(ref_flow[1]);
        let dot=live[0]*i128::from(ref_flow[0])+live[1]*i128::from(ref_flow[1]);
        let tolerance_square=i128::from(tolerance)*i128::from(tolerance);
        let reference_square=ref_flow.iter().map(|tick|i128::from(*tick)*i128::from(*tick)).sum::<i128>();
        let moving=reference_square>tolerance_square;
        if dx.abs()>i128::from(tolerance)||dy.abs()>i128::from(tolerance)
            ||dx*dx+dy*dy>tolerance_square||moving&&dot<=0{
            return Err("E_UNACCEPTED: actual committed raster motion disagrees with independent original temporal direction or displacement".into());
        }
        self.checked+=1;self.nonstationary+=usize::from(moving);self.reacquired+=usize::from(frame-first>1);
        if !self.original_capture{self.observed_intervals.push([prior_frame,frame]);}
        self.maximum_error=self.maximum_error.max(i64::try_from(dx.abs().max(dy.abs()))?);
        self.pending=&self.pending[1..];
        Ok(())
    }
    pub(super) fn finish(&self)->Result<Value>{
        if self.checked!=self.len{return Err("E_EVIDENCE: native output did not observe all applicable original temporal witness ticks".into());}
        Ok(json!({"checkedTransitions":self.checked,"nonstationaryTransitions":self.nonstationary,
            "checkedReacquisitionIntervals":self.reacquired,"maximumLatticeErrorComponent":self.maximum_error,
            "actualObservedFrameIntervals":self.observed_intervals,
            "hiddenTrajectoryProved":false,
            "originalScope":"signed sparse local visible-endpoint displacement; not whole-image similarity or production qualification"}))
    }
}
