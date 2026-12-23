//! Sparse bounded tempo trajectories along actual original-audio attacks.
//! Pulse interpolation and metre are hypotheses, never new source facts.
use super::{amount,number,size,AtomicBool,Budget,Result,Value,json};

#[derive(Clone,Copy)]
struct State{prior:Option<(usize,usize)>,period:f64,score:f64,support:usize,missing:usize,cumulative_missing:usize}

pub(super) fn track(onsets:&[(usize,f64)],first:usize,rate:usize,hop:usize,plan:&Value,
    budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let policy=&plan["adaptivePulse"];
    if policy.is_null(){return Ok(json!({"state":"not-enrolled","hypotheses":[]}));}
    let capacity=size(&policy["maximumStatesPerAttack"])?;
    let missing=size(&policy["maximumMissingPerLink"])?;
    let maximum_take=size(&policy["maximumPaths"])?;
    let minimum=size(&plan["minimumPulseCycles"])?;
    let slew=number(&policy["maximumLogTempoChange"])?;
    let drift=number(&policy["tempoChangePenalty"])?;
    let gap_penalty=number(&policy["missingPulsePenalty"])?;
    let min_bpm=number(&plan["minimumTempoBpm"])?;let max_bpm=number(&plan["maximumTempoBpm"])?;
    if capacity==0||maximum_take==0||minimum<2||missing>16||!(slew>0.&&drift>0.&&gap_penalty>0.&&min_bpm>0.&&max_bpm>min_bpm){
        return Err("E_TYPE: admitted adaptive musical pulse policy".into());
    }
    if onsets.len()<minimum{return Ok(json!({"state":"unresolved","reason":"insufficient-original-attacks","hypotheses":[]}));}
    let min_period=60.*rate as f64/(hop as f64*max_bpm);
    let max_period=60.*rate as f64/(hop as f64*min_bpm);
    let far=(max_period*(1+missing)as f64).ceil()as usize;
    let states=onsets.len().checked_mul(capacity).ok_or("E_LIMIT: sparse adaptive clock state")?;
    let scratch=amount(states,std::mem::size_of::<State>())?.checked_add(amount(onsets.len(),64)?)
        .and_then(|n|n.checked_add(amount(maximum_take,128).ok()?)).ok_or("E_LIMIT: adaptive pulse frontier bytes")?;
    budget.reserve(scratch)?;
    let result=(||->Result<Value>{
        let mut table=Vec::<Vec<State>>::with_capacity(onsets.len());
        let mut ends=Vec::<(usize,usize,State)>::with_capacity(maximum_take);
        let mut truncated=false;
        // A missing location is penalized. Every real attack contributes the
        // same base score, so one loud transient cannot replace continuity.
        let witness=1.;
        let mut peak_strength=0f64;
        for &(_,strength) in onsets{budget.charge(1,cancel)?;peak_strength=peak_strength.max(strength);}
        let score=|strength:f64|witness+0.125*strength/peak_strength.max(f64::MIN_POSITIVE);
        for (i,&(attack,strength)) in onsets.iter().enumerate(){
            let mut here=Vec::<State>::with_capacity(capacity);
            for j in (0..i).rev(){
                budget.charge(2,cancel)?;
                let delta=attack.checked_sub(onsets[j].0).filter(|n|*n>0).ok_or("E_TYPE: ordered actual attacks")?;
                if delta>far{break;}
                for skipped in 0..=missing {
                    budget.charge(4,cancel)?;
                    let period=delta as f64/(skipped+1)as f64;
                    if period<min_period||period>max_period{continue;}
                    let weight=score(strength)-gap_penalty*skipped as f64;
                    let mut best=State{prior:None,period,score:score(onsets[j].1)+weight,support:2,missing:skipped,cumulative_missing:skipped};
                    // Track the actual predecessor attack, even for the first
                    // two attacks of a path. usize::MAX denotes its singleton.
                    best.prior=Some((j,usize::MAX));
                    for (k,old) in table[j].iter().enumerate(){
                        budget.charge(22,cancel)?;
                        let change=libm::log(period/old.period).abs();
                        if change>slew{continue;}
                        let candidate=old.score+weight-drift*change;
                        if candidate>best.score{
                            best=State{prior:Some((j,k)),period,score:candidate,support:old.support+1,missing:skipped,
                                cumulative_missing:old.cumulative_missing.checked_add(skipped).ok_or("E_LIMIT: skipped pulse count")?};
                        }
                    }
                    budget.charge(here.len()as u64*4+1,cancel)?;
                    if let Some(known)=here.iter().position(|old|old.period==best.period){
                        if here[known].score>=best.score{continue;}
                        here.remove(known);
                    }
                    let place=here.partition_point(|old|old.score>=best.score);
                    if here.len()==capacity{truncated=true;}
                    if place<capacity{if here.len()==capacity{here.pop();}here.insert(place,best);}
                }
            }
            for (k,&state) in here.iter().enumerate().filter(|(_,s)|s.support>=minimum) {
                budget.charge(ends.len()as u64*4+1,cancel)?;
                // Avoid filling the whole alternatives provision with the
                // same prior chain cut at earlier and earlier end points.
                if let Some(old)=ends.iter().position(|(z,l,_)|state.prior==Some((*z,*l))){
                    if ends[old].2.score>=state.score{continue;}
                    ends.remove(old);
                }
                let position=ends.partition_point(|(_,_,old)|old.score>=state.score);
                if position<maximum_take{if ends.len()==maximum_take{ends.pop();truncated=true;}ends.insert(position,(i,k,state));}
                else{truncated=true;}
            }
            table.push(here);
        }
        let location=|i:usize|onsets[i].0.checked_mul(hop).and_then(|v|v.checked_add(first)).ok_or("E_LIMIT: actual musical anchor clock");
        let mut paths=Vec::with_capacity(ends.len());
        for (end,mut state_index,state) in ends{
            budget.reserve(amount(state.support,384)?)?;
            let mut i=end;let mut points=Vec::with_capacity(state.support);
            while state_index!=usize::MAX{
                budget.charge(24,cancel)?;
                let item=table[i][state_index];
                let (j,k)=item.prior.ok_or("E_INTEGRITY: adaptive original pulse predecessor")?;
                let step=onsets[i].0-onsets[j].0;
                let sample=location(i)?;
                points.push(json!({"observedSample":sample,"elapsedSamples":step.checked_mul(hop).ok_or("E_LIMIT: elapsed original sample clock")?,
                    "hypothesizedPulsesSincePrior":item.missing+1,"periodSamples":item.period*hop as f64,
                    "localTempoBpm":60.*rate as f64/(item.period*hop as f64)}));
                i=j;state_index=k;
            }
            points.push(json!({"observedSample":location(i)?}));points.reverse();
            paths.push(json!({"observedAttacks":state.support,"unobservedPulses":state.cumulative_missing,
                "score":state.score,"anchors":points,"assertsNotatedBeat":false}));
        }
        Ok(json!({"state":if paths.is_empty(){"unresolved"}else{"hypotheses-only"},"hypotheses":paths,
            "frontierTruncated":truncated,"timeSignatureKnown":false,
            "basis":"bounded sparse least-change pulse paths over actual localized spectral-flux attacks"}))
    })();
    budget.release(scratch);result
}

#[cfg(test)]
mod deferred{
    use super::*;
    #[test]
    fn adaptive_trajectory_preserves_measured_attack_anchors_across_tempo_change()->Result<()>{
        let c=AtomicBool::new(false);
        let onsets=[(2,0.2),(12,0.5),(22,0.4),(31,0.7),(39,0.5),(46,0.2)];
        let policy=json!({"adaptivePulse":{"maximumStatesPerAttack":12,"maximumMissingPerLink":1,"maximumPaths":3,
            "maximumLogTempoChange":0.22,"tempoChangePenalty":1.0,"missingPulsePenalty":1.5},
            "minimumPulseCycles":4,"minimumTempoBpm":60.,"maximumTempoBpm":200.});
        let result=track(&onsets,3,2000,100,&policy,&mut Budget::new(1<<20,100_000),&c)?;
        assert_eq!(result["state"],"hypotheses-only");
        let best=&result["hypotheses"][0];
        assert_eq!(best["observedAttacks"],6);assert_eq!(best["assertsNotatedBeat"],false);
        assert_eq!(best["anchors"][0]["observedSample"],203);
        assert_eq!(best["anchors"][5]["observedSample"],4603);
        assert!(best["anchors"][5]["localTempoBpm"].as_f64().unwrap()>best["anchors"][1]["localTempoBpm"].as_f64().unwrap());
        Ok(())
    }
}
