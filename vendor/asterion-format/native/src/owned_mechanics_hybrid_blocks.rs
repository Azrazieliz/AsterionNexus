//! Nonsmooth independent-block periodic search. Every trial walks actual
//! certified step/impact laws. A failed trial is never replaced by an
//! extrapolated flight, and the block endpoints are never blended into
//! accepted motion. The only output is a seed for whole-cycle replay.
//! Staging may stop between individual physical step evaluations, including
//! inside a block. All floating point phase values are retained as exact bits.
use super::{bytes,checkpoint_scope,json,real,size,Budget,Policy,Progress,Result,Schedule,Value};
use std::sync::atomic::AtomicBool;

fn bits(v:&[f64])->Value{json!(v.iter().map(|x|format!("{:016x}",x.to_bits())).collect::<Vec<_>>())}
fn decode(v:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let rows=v.as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: hybrid block journal phase extent")?;
    let mut out=Vec::new();out.try_reserve_exact(n)?;
    for item in rows{b.charge(16,c)?;out.push(super::super::exact_float(item)?);}Ok(out)
}
fn scalar(v:&Value)->Result<f64>{super::super::exact_float(v)}
fn invalid(error:&str)->bool{["E_EVIDENCE:","E_UNIDENTIFIED:","E_NUMERIC:"].iter().any(|x|error.starts_with(*x))}
#[derive(Clone)]
struct End{state:Vec<f64>,jump:bool}
type Ends=Vec<Option<End>>;
fn end_value(e:&Option<End>)->Value{e.as_ref().map_or(Value::Null,|e|json!({"stateBits":bits(&e.state),"terminalJump":e.jump}))}
fn read_ends(v:&Value,n:usize,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Ends>{
    let rows=v.as_array().filter(|r|r.len()==count).ok_or("E_BINDING: hybrid block endpoint roster")?;
    rows.iter().map(|r|if r.is_null(){Ok(None)}else{Ok(Some(End{state:decode(&r["stateBits"],n,b,c)?,
        jump:r["terminalJump"].as_bool().ok_or("E_BINDING: actual terminal impact state")?}))}).collect()
}
#[derive(Clone,Copy)]
struct Score{invalid:usize,max:f64,total:f64,jump:bool}
impl Score{
    fn better(self,z:Self)->bool{
        self.invalid.cmp(&z.invalid).then_with(||self.max.total_cmp(&z.max)).then_with(||self.total.total_cmp(&z.total))
            .then_with(||self.jump.cmp(&z.jump)).is_lt()
    }
    fn exact(self)->bool{self.invalid==0&&self.max==0.&&!self.jump}
}
fn score(knots:&[f64],ends:&Ends,scale:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Score>{
    let n=scale.len();let mut result=Score{invalid:0,max:0.,total:0.,jump:false};
    for (i,e) in ends.iter().enumerate(){
        let Some(e)=e else{result.invalid+=1;continue};
        if i+1==ends.len(){result.jump=e.jump;}
        let next=((i+1)%ends.len())*n;
        for (j,(&a,&z)) in e.state.iter().zip(&knots[next..next+n]).enumerate(){
            b.charge(8,c)?;
            let mut d=((a-z)/scale[j]).abs();
            if !d.is_finite(){return Err("E_NUMERIC: hybrid block continuity residual".into());}
            if d==0.&&a.to_bits()!=z.to_bits(){d=f64::MIN_POSITIVE;}
            result.max=result.max.max(d);result.total=(result.total+d/(knots.len() as f64)).min(f64::MAX);
        }
    }
    Ok(result)
}
// Each evaluation is an independent block replay from the actual nominated
// knot. Its cursor can be persisted without claiming any physical acceptance.
struct Evaluation{ends:Ends,step:usize,current:Vec<f64>,last_jump:bool}
impl Evaluation{
    fn new(knots:&[f64],indices:&[usize],n:usize)->Self{
        Self{ends:Vec::new(),step:indices[0],current:knots[..n].to_vec(),last_jump:false}
    }
    fn restore(v:&Value,indices:&[usize],n:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let count=v["ends"].as_array().ok_or("E_BINDING: retained hybrid block observations")?.len();
        if count>=indices.len()-1{return Err("E_BINDING: completed hybrid block probe cannot be resumed as incomplete".into());}
        let step=size(&v["step"])?;
        if step<indices[count]||step>=indices[count+1]{return Err("E_BINDING: hybrid probe cursor outside actual block interval".into());}
        Ok(Self{ends:read_ends(&v["ends"],n,count,b,c)?,step,current:decode(&v["currentBits"],n,b,c)?,
            last_jump:v["lastJump"].as_bool().ok_or("E_BINDING: hybrid probe terminal state")?})
    }
    fn save(&self)->Value{json!({"ends":self.ends.iter().map(end_value).collect::<Vec<_>>(),
        "step":self.step,"currentBits":bits(&self.current),"lastJump":self.last_jump})}
    fn advance(&mut self,schedule:&Schedule<'_>,knots:&[f64],indices:&[usize],remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        let stride=schedule.scale.len();let count=indices.len()-1;
        let clocks=schedule.clocks.as_ref().ok_or("E_CLOCK: hybrid block replay requires exact source clocks")?;
        while self.ends.len()<count{
            if *remaining==0{return Ok(false);}
            let k=self.ends.len();let step=self.step;
            *remaining-=1;b.charge(1,c)?;
            let trial=b.with_live_scope(|b|->Result<Option<(Vec<f64>,bool)>>{
                let (frame,_)=match schedule.single(step,&self.current,clocks[step].0,true,b,c){
                    Ok(v)=>v,Err(e)=>{if invalid(&e.to_string()){return Ok(None);}return Err(e);}
                };
                if frame["converged"]!=true||frame["forceVerification"]["state"]!="converged"||frame["continuousVerification"]["state"]!="proved"{return Ok(None);}
                let q=frame["state"]["coordinates"].as_array().filter(|v|v.len()==schedule.n).ok_or("E_BINDING: actual hybrid block position")?;
                let v=frame["state"]["velocity"].as_array().filter(|v|v.len()==schedule.n).ok_or("E_BINDING: actual hybrid block velocity")?;
                b.reserve(bytes(stride,8)?)?;
                let mut next=Vec::new();next.try_reserve_exact(stride)?;
                for item in q.iter().chain(v){b.charge(4,c)?;next.push(real(item)?);}
                Ok(Some((next,!frame["integration"]["terminalContactImpact"].is_null())))
            })?;
            match trial{
                Some((next,jump))=>{
                    self.current=next;self.last_jump=jump;self.step+=1;
                    if self.step==indices[k+1]{self.ends.push(Some(End{state:self.current.clone(),jump}));}
                },
                None=>{self.ends.push(None);},
            }
            if self.ends.len()!=k&&self.ends.len()<count{
                let k=self.ends.len();self.current.copy_from_slice(&knots[k*stride..(k+1)*stride]);
                self.step=indices[k];self.last_jump=false;
            }
        }
        Ok(true)
    }
}
struct Search{knots:Vec<f64>,baseline:Option<Ends>,evaluation:Option<Evaluation>,iteration:usize,probe:usize,radius:f64}
fn pin(schedule:&Schedule<'_>,candidate:&mut[f64]){for &(i,v) in &schedule.fixed{candidate[i]=v;}}
fn fixed(schedule:&Schedule<'_>,candidate:&[f64])->bool{schedule.fixed.iter().all(|&(i,v)|candidate[i].to_bits()==v.to_bits())}
fn probe_count(policy:&Policy,total:usize)->Result<usize>{policy.search.checked_add(total.checked_mul(2).ok_or("E_LIMIT: hybrid coordinate poll")?).ok_or_else(||"E_LIMIT: hybrid poll count".into())}
fn proposal(state:&Search,policy:&Policy,schedule:&Schedule<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let Some(ends)=&state.baseline else{return Ok(Some(state.knots.clone()));};
    let n=schedule.scale.len();let mut next=state.knots.clone();
    if state.probe<policy.search{
        // Simultaneous Jacobi correction of all observed block links.
        // This is a candidate direction only; actual nonsmooth replay
        // decides whether it improves, including any changed impact set.
        let fraction=libm::ldexp(1.,-i32::try_from(state.probe.min(2200))?);
        for (i,e) in ends.iter().enumerate(){
            if let Some(e)=e{
                let offset=((i+1)%ends.len())*n;
                for j in 0..n{b.charge(8,c)?;next[offset+j]+=fraction*(e.state[j]-state.knots[offset+j]);}
            }
        }
    }else{
        let p=state.probe-policy.search;let i=p/2;
        if i>=next.len(){return Ok(None);}
        b.charge(8,c)?;
        next[i]+=if p%2==0{-state.radius*schedule.scale[i%n]}else{state.radius*schedule.scale[i%n]};
    }
    pin(schedule,&mut next);
    if next.iter().any(|v|!v.is_finite())||next.iter().zip(&state.knots).all(|(a,z)|a.to_bits()==z.to_bits()){return Ok(None);}
    Ok(Some(next))
}
fn restore(start:&[f64],schedule:&Schedule<'_>,indices:&[usize],policy:&Policy,scope:&Option<String>,resume:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<Search>{
    let total=start.len().checked_mul(indices.len()-1).ok_or("E_LIMIT: hybrid knot extent")?;
    let Some(r)=resume else{
        let mut knots=start.repeat(indices.len()-1);pin(schedule,&mut knots);
        return Ok(Search{knots,baseline:None,evaluation:None,iteration:0,probe:0,radius:1.});
    };
    if r["schema"]!="asterion.native-hybrid-block-frontier/1"||r["sourceScope"].as_str()!=scope.as_deref()||r["blockStepBoundaries"]!=json!(indices){
        return Err("E_BINDING: hybrid independent-block source schedule changed".into());
    }
    let knots=decode(&r["knotsBits"],total,b,c)?;let iteration=size(&r["iteration"])?;let probe=size(&r["probe"])?;
    let radius=scalar(&r["radiusBits"])?;
    if iteration>=policy.iterations||probe>=probe_count(policy,total)?||radius<=0.||radius>1.||!fixed(schedule,&knots){
        return Err("E_BINDING: hybrid block frontier outside signed work or gauge authority".into());
    }
    let baseline=if r["baseline"].is_null(){None}else{Some(read_ends(&r["baseline"],start.len(),indices.len()-1,b,c)?)};
    if baseline.is_none()&&probe!=0{return Err("E_BINDING: hybrid block poll without actual prior nomination".into());}
    let evaluation=if r["evaluation"].is_null(){None}else{Some(Evaluation::restore(&r["evaluation"],indices,start.len(),b,c)?)};
    Ok(Search{knots,baseline,evaluation,iteration,probe,radius})
}
fn save(s:&Search,indices:&[usize],scope:&Option<String>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(bytes(s.knots.len(),64)?,c)?;
    b.reserve(bytes(s.knots.len(),384)?.checked_add(8192).ok_or("E_LIMIT: retained hybrid block journal")?)?;
    Ok(json!({"schema":"asterion.native-hybrid-block-frontier/1","sourceScope":scope,"blockStepBoundaries":indices,
        "knotsBits":bits(&s.knots),"iteration":s.iteration,"probe":s.probe,"radiusBits":format!("{:016x}",s.radius.to_bits()),
        "baseline":s.baseline.as_ref().map(|v|v.iter().map(end_value).collect::<Vec<_>>()),
        "evaluation":s.evaluation.as_ref().map(Evaluation::save)}))
}
pub(super) fn run(schedule:&Schedule<'_>,settings:&Value,start:&[f64],resume:Option<&Value>,staged:bool,policy:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Progress>{
    let count=(policy.variables/start.len()).min(policy.blocks).min(schedule.steps.len());
    if count<2{return if resume.is_some(){Err("E_BINDING: hybrid block partition admission changed".into())}else{Ok(Progress::Unresolved)};}
    let scope=if staged{Some(checkpoint_scope(schedule,settings,start,b,c)?)}else{None};
    let grant=if staged{super::super::super::optional(settings,"maximumTrialStepsPerStage").map(size).transpose()?.unwrap_or(schedule.steps.len())}else{usize::MAX};
    if grant==0{return Err("E_TYPE: positive staged hybrid physical probe grant".into());}
    let result=b.with_live_scope(|b|->Result<Progress>{
        let total=count.checked_mul(start.len()).ok_or("E_LIMIT: hybrid block state")?;
        b.reserve(bytes(total,256)?.checked_add(bytes(count+1,128)?).ok_or("E_LIMIT: actual hybrid block search workspace")?)?;
        let indices=(0..=count).map(|i|i.checked_mul(schedule.steps.len()).map(|v|v/count).ok_or("E_LIMIT: hybrid block partition")).collect::<std::result::Result<Vec<_>,_>>()?;
        let mut state=restore(start,schedule,&indices,policy,&scope,resume,b,c)?;
        let mut remaining=grant;
        while state.iteration<policy.iterations{
            b.charge(1,c)?;
            if let Some(ends)=&state.baseline{
                if score(&state.knots,ends,schedule.scale,b,c)?.exact(){
                    // A zero block link is an exact bitwise phase
                    // coincidence. The caller still performs a single
                    // whole-cycle physical replay before any acceptance.
                    let seed=state.knots[..start.len()].to_vec();
                    let receipt=json!({"state":"independent-hybrid-periodic-boundary-seed-found","actualBlockStepBoundaries":indices,
                        "seedBits":bits(&seed),"maximumScaledBlockLinkResidual":0.,"iterations":state.iteration,
                        "independentActualEventReplay":true,"smoothDerivativeAcrossEvents":false,"endpointBlending":false,
                        "requiresIndependentContinuousReplay":true});
                    return Ok(Progress::Seed(seed,receipt));
                }
            }
            if state.probe==probe_count(policy,total)?{
                state.iteration+=1;state.probe=0;state.radius*=0.5;
                if state.radius==0.{break;}continue;
            }
            let candidate=proposal(&state,policy,schedule,b,c)?;
            let Some(candidate)=candidate else{
                if state.evaluation.is_some(){return Err("E_BINDING: resumed hybrid probe no longer has its original candidate".into());}
                state.probe+=1;continue;
            };
            if state.evaluation.is_none(){state.evaluation=Some(Evaluation::new(&candidate,&indices,start.len()));}
            let e=state.evaluation.as_mut().ok_or("E_INVARIANT: hybrid probe evaluation missing")?;
            if !e.advance(schedule,&candidate,&indices,&mut remaining,b,c)?{
                return Ok(Progress::Yielded(save(&state,&indices,&scope,b,c)?));
            }
            let ends=state.evaluation.take().ok_or("E_INVARIANT: actual hybrid probe completion")?.ends;
            let measured=score(&candidate,&ends,schedule.scale,b,c)?;
            let improved=match &state.baseline{None=>true,Some(old)=>measured.better(score(&state.knots,old,schedule.scale,b,c)?)};
            if improved{
                if state.baseline.is_some(){state.iteration+=1;}
                state.knots=candidate;state.baseline=Some(ends);state.probe=0;
            }else{state.probe+=1;}
            // Retain a completed successful probe even when it consumes
            // the final granted step. Only a later independent replay
            // may turn it into accepted motion.
            if measured.exact()&&improved{continue;}
        }
        // An improvement at the final iteration may itself be exact.
        if let Some(ends)=&state.baseline{
            if score(&state.knots,ends,schedule.scale,b,c)?.exact(){
                let seed=state.knots[..start.len()].to_vec();
                return Ok(Progress::Seed(seed.clone(),json!({"state":"independent-hybrid-periodic-boundary-seed-found",
                    "actualBlockStepBoundaries":indices,"seedBits":bits(&seed),"maximumScaledBlockLinkResidual":0.,
                    "iterations":state.iteration,"independentActualEventReplay":true,"smoothDerivativeAcrossEvents":false,
                    "endpointBlending":false,"requiresIndependentContinuousReplay":true})));
            }
        }
        Ok(Progress::Unresolved)
    })?;
    match &result{
        Progress::Seed(seed,receipt)=>{let n=super::super::held(receipt,b,c)?;b.reserve(bytes(seed.capacity(),8)?.checked_add(n).ok_or("E_LIMIT: hybrid seed receipt")?)?;},
        Progress::Yielded(v)=>{let n=super::super::held(v,b,c)?;b.reserve(n)?;},
        Progress::Unresolved=>{},
    }
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_block_link_requires_native_bit_identity_and_no_terminal_jump()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let knots=[0.,1.,2.,3.];
        let mut e=vec![Some(End{state:vec![2.,3.],jump:true}),Some(End{state:vec![0.,1.],jump:false})];
        assert!(score(&knots,&e,&[1.,1.],&mut b,&c)?.exact());
        e[1].as_mut().unwrap().state[0]=-0.;
        assert!(!score(&knots,&e,&[1.,1.],&mut b,&c)?.exact());
        e[1].as_mut().unwrap().state[0]=0.;e[1].as_mut().unwrap().jump=true;
        assert!(!score(&knots,&e,&[1.,1.],&mut b,&c)?.exact());
        e[1]=None;assert_eq!(score(&knots,&e,&[1.,1.],&mut b,&c)?.invalid,1);
        Ok(())
    }
}
