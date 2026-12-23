//! Derivative-free nomination of candidates for exact hybrid replay.
//! No approximate phase candidate receives a periodic or contact certificate.
use super::{bytes,exact_float,real,size,Budget,Result,Schedule,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

pub(super) struct Policy{rounds:usize,probes:usize,initial:f64,extent:f64,pub stage_probes:Option<usize>}
impl Policy{
    pub(super) fn read(settings:&Value)->Result<Option<Self>>{
        let Some(value)=super::super::optional(settings,"hybridPattern")else{return Ok(None)};
        if value["schema"]!="asterion.native-hybrid-pattern-shooting/1"{
            return Err("E_SCOPE: separately signed hybrid pattern search".into());
        }
        let policy=Self{rounds:size(&value["maximumRounds"])?,probes:size(&value["maximumProbes"])?,
            initial:real(&value["initialScaledStep"])?,extent:real(&value["maximumScaledDisplacement"])?,
            stage_probes:super::super::optional(value,"maximumProbesPerStage").map(size).transpose()?};
        if policy.rounds==0||policy.probes==0||policy.stage_probes==Some(0)||policy.initial<=0.||policy.extent<policy.initial{
            return Err("E_SCOPE: actual bounded hybrid pattern and phase extent".into());
        }
        Ok(Some(policy))
    }
    pub(super) fn admitted(&self,schedule:&Schedule<'_>,origin:&[f64],index:usize,value:f64)->bool{
        value.is_finite()&&match schedule.fixed.binary_search_by_key(&index,|row|row.0){
            Ok(row)=>value==schedule.fixed[row].1,
            Err(_)=>((value-origin[index])/schedule.scale[index]).abs()<=self.extent,
        }
    }
}

#[derive(Clone,Copy)]
struct Score{closure:f64,ends_without_jump:bool}
impl Score{
    fn exact(self)->bool{self.closure==0.&&self.ends_without_jump}
    fn better(self,other:Self)->bool{
        self.closure<other.closure||self.closure==other.closure&&self.ends_without_jump&&!other.ends_without_jump
    }
}

fn observe(schedule:&Schedule<'_>,state:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<Score>>{
    let result=b.with_live_scope(|b|->Result<Option<Score>>{
        b.reserve(bytes(state.len(),8)?)?;
        let mut current=state.to_vec();
        let mut time=schedule.start_time;let mut ends_without_jump=true;
        for i in 0..schedule.steps.len(){
            let value=b.with_live_scope(|b|->Result<Option<(f64,bool)>>{
                // Real signed flight and independently observed impulses
                // even for candidates that will not be retained.
                let (actual,next)=schedule.single(i,&current,time,true,b,c)?;
                if actual["converged"]!=true||actual["continuousVerification"]["state"]!="proved"{
                    return Ok(None);
                }
                let n=schedule.n;
                let q=actual["state"]["coordinates"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual hybrid pattern position extent")?;
                let v=actual["state"]["velocity"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual hybrid pattern velocity extent")?;
                for (k,value) in q.iter().chain(v).enumerate(){b.charge(4,c)?;current[k]=real(value)?;}
                Ok(Some((next,actual["integration"]["terminalContactImpact"].is_null())))
            })?;
            let Some((next,no_jump))=value else{return Ok(None);};
            time=next;ends_without_jump=no_jump;
        }
        let mut closure=0f64;
        for ((a,z),scale) in state.iter().zip(&current).zip(schedule.scale){
            b.charge(16,c)?;
            let mut residual=((z-a)/scale).abs();
            if !residual.is_finite(){return Ok(None);}
            // The final exact seam compares full native bit identity,
            // including signed zero. Do not report a rounded exact hit.
            if residual==0.&&a.to_bits()!=z.to_bits(){residual=f64::MIN_POSITIVE;}
            closure=closure.max(residual);
        }
        Ok(Some(Score{closure,ends_without_jump}))
    });
    match result{
        Err(error)=>{
            let message=error.to_string();
            if ["E_EVIDENCE:","E_UNIDENTIFIED:","E_NUMERIC:"].into_iter().any(|prefix|message.starts_with(prefix)){
                Ok(None)
            }else{Err(error)}
        },
        other=>other,
    }
}

pub(super) enum Progress{Candidate(Vec<f64>),Yielded(Value)}
struct Search{candidate:Vec<f64>,best:Option<Score>,round:usize,index:usize,sign:usize,halvings:usize,used:usize,progress:bool}
impl Search{
    fn restore(seed:&[f64],policy:&Policy,schedule:&Schedule<'_>,frontier:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut state=Self{candidate:seed.to_vec(),best:None,round:0,index:0,sign:0,halvings:0,used:0,progress:false};
        if frontier.is_null(){return Ok(state);}
        if frontier["schema"]!="asterion.native-hybrid-pattern-frontier/1"{
            return Err("E_BINDING: exact native hybrid phase search checkpoint".into());
        }
        state.round=size(&frontier["round"])?;state.index=size(&frontier["index"])?;state.sign=size(&frontier["sign"])?;
        state.halvings=size(&frontier["halvings"])?;state.used=size(&frontier["used"])?;
        state.progress=frontier["progress"].as_bool().ok_or("E_BINDING: exact hybrid search round progress")?;
        if state.round>=policy.rounds||state.index>=seed.len()||state.sign>1||state.halvings>state.round
            ||state.used==0||state.used>=policy.probes{
            return Err("E_BINDING: hybrid checkpoint moved outside its signed round and probe grants".into());
        }
        if !frontier["best"].is_null(){
            let closure=exact_float(&frontier["best"]["closureBits"])?;
            let ends_without_jump=frontier["best"]["noJump"].as_bool().ok_or("E_BINDING: exact hybrid candidate observation")?;
            if closure<0.{return Err("E_BINDING: never restore a negative phase residual".into());}
            state.best=Some(Score{closure,ends_without_jump});
        }
        let actual=frontier["candidateBits"].as_array().filter(|v|v.len()==seed.len())
            .ok_or("E_SHAPE: full restored hybrid pattern state")?;
        for (i,value) in actual.iter().enumerate(){
            b.charge(u64::from(usize::BITS),c)?;
            let decoded=exact_float(value)?;
            if !policy.admitted(schedule,seed,i,decoded){
                return Err("E_BINDING: restored exact hybrid trial exceeds actual signed phase bounds".into());
            }
            state.candidate[i]=decoded;
        }
        if state.best.is_none()&&state.candidate.iter().zip(seed).any(|(a,z)|a.to_bits()!=z.to_bits()){
            return Err("E_BINDING: a changed restored hybrid candidate needs an observed phase residual".into());
        }
        Ok(state)
    }
    fn save(self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.charge(bytes(self.candidate.len(),16)?,c)?;
        b.reserve(bytes(self.candidate.len(),96)?.checked_add(8192).ok_or("E_LIMIT: native hybrid phase search checkpoint")?)?;
        Ok(json!({"schema":"asterion.native-hybrid-pattern-frontier/1","round":self.round,"index":self.index,"sign":self.sign,
            "halvings":self.halvings,"used":self.used,"progress":self.progress,
            "candidateBits":self.candidate.iter().map(|v|format!("{:016x}",v.to_bits())).collect::<Vec<_>>(),
            "best":self.best.map(|score|json!({"closureBits":format!("{:016x}",score.closure.to_bits()),"noJump":score.ends_without_jump}))}))
    }
}

pub(super) fn select(policy:&Policy,schedule:&Schedule<'_>,seed:&[f64],frontier:&Value,stage_limit:Option<usize>,
    b:&mut Budget,c:&AtomicBool)->Result<Progress>{
    let winner=b.with_live_scope(|b|->Result<_>{
        if schedule.fixed.iter().any(|&(i,value)|seed[i]!=value){
            return Err("E_BINDING: hybrid search cannot change an actual signed fixed phase gauge".into());
        }
        b.reserve(bytes(seed.len(),24)?)?;
        let mut state=Search::restore(seed,policy,schedule,frontier,b,c)?;
        let baseline_used=state.used;
        let mut alternative=seed.to_vec();
        if state.used==0{
            state.best=observe(schedule,seed,b,c)?;
            state.used=1;
        }
        while state.round<policy.rounds&&state.used<policy.probes&&!state.best.is_some_and(Score::exact){
            b.charge(u64::from(usize::BITS),c)?;
            if state.index==seed.len(){
                state.round+=1;state.index=0;state.sign=0;
                if !state.progress{state.halvings+=1;}
                state.progress=false;continue;
            }
            let index=state.index;
            let radius=libm::ldexp(policy.initial,-i32::try_from(state.halvings.min(2200))?);
            if radius==0.{break;}
            if schedule.fixed.binary_search_by_key(&index,|row|row.0).is_ok(){
                state.index+=1;state.sign=0;continue;
            }
            let next=state.candidate[index]+[-1.,1.][state.sign]*radius*schedule.scale[index];
            let eligible=next!=state.candidate[index]&&policy.admitted(schedule,seed,index,next);
            if eligible&&stage_limit.is_some_and(|limit|state.used-baseline_used>=limit){
                return Ok(Progress::Yielded(state.save(b,c)?));
            }
            if state.sign==0{state.sign=1;}else{state.sign=0;state.index+=1;}
            if !eligible{continue;}
            b.charge(u64::try_from(seed.len())?,c)?;
            alternative.copy_from_slice(&state.candidate);alternative[index]=next;state.used+=1;
            if let Some(score)=observe(schedule,&alternative,b,c)?{
                if state.best.is_none_or(|old|score.better(old)){
                    std::mem::swap(&mut state.candidate,&mut alternative);
                    state.best=Some(score);state.progress=true;
                }
            }
        }
        if state.best.is_none(){return Err("E_UNIDENTIFIED: hybrid pattern did not find an independently admissible exact-event trajectory".into());}
        Ok(Progress::Candidate(state.candidate))
    })?;
    let retained=match &winner{
        Progress::Candidate(state)=>bytes(state.capacity(),8)?,
        Progress::Yielded(frontier)=>super::held(frontier,b,c)?,
    };
    b.reserve(retained)?;
    Ok(winner)
}
