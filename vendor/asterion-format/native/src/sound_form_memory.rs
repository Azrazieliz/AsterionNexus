//! Compact within-work learning over original acoustic directions, never
//! source scores or audio. A learned conditional transition complements the
//! admitted form decoder, including when its lexical suffix is short.
use crate::Result;
use serde_json::{json,Value};
#[path="sound_form_adaptive.rs"]mod adaptive;
pub(super) const ADAPTIVE_MEMORY:u64=adaptive::Adaptive::MEMORY;
pub(super) const ADAPTIVE_WORK_PER_OBSERVATION:u64=adaptive::Adaptive::WORK_PER_OBSERVATION;
pub(super) const POLICY:&str="asterion.sound-original-direction-memory/1";
const LEVELS:&[&str]=&["very quiet","quiet","moderate level","high level"];
const DYNAMICS:&[&str]=&["rising dynamics","falling dynamics","steady dynamics"];
const N:usize=12;
fn state(goal:&str)->Option<usize>{
    let mut parts=goal.split(", ");if parts.next()?!="Sound"{return None}
    let level=parts.next()?;let dynamic=parts.next()?;
    let l=LEVELS.iter().position(|v|*v==level)?;
    let d=DYNAMICS.iter().position(|v|*v==dynamic)?;
    Some(l*3+d)
}
pub(super) struct Memory {
    marginal:[u64;N], first:[[u64;N];N], second:Vec<[u64;N]>, last:Option<usize>, penultimate:Option<usize>, observations:u64, adaptive:Option<adaptive::Adaptive>,
}
impl Memory {
    #[cfg(test)]pub(super) fn open(q:&Value,previous:&[String],seeded:bool)->Result<Option<Self>>{Self::open_with_adaptive(q,previous,seeded,true,&||Ok(()))}
    pub(super) fn open_with_adaptive(q:&Value,previous:&[String],seeded:bool,admit_adaptation:bool,check:&dyn Fn()->Result<()>)->Result<Option<Self>>{
        let Some(row)=q.get("goalFormMemory") else{return Ok(None)};
        if !seeded||row.as_object().is_none_or(|o|o.len()!=2)||row["policy"]!=POLICY||row["section"]!=previous.len(){
            return Err("E_INTEGRITY: original direction history identity".into())
        }
        let mut observed=Self{marginal:[0;N],first:[[0;N];N],second:vec![[0;N];N*N],last:None,penultimate:None,observations:0,adaptive:admit_adaptation.then(adaptive::Adaptive::new)};
        for p in previous { check()?;observed.add(state(p)); }
        Ok(Some(observed))
    }
    fn add(&mut self,now:Option<usize>){
        let base=self.adaptive.as_ref().and_then(|_|self.distribution().map(|(_,p,_,_)|p));
        if let Some(model)=&mut self.adaptive{model.add(now,self.last,self.penultimate,base);}
        if let Some(n)=now{
            self.marginal[n]+=1;
            if let Some(a)=self.last{
                self.first[a][n]+=1;self.observations+=1;
                if let Some(b)=self.penultimate{self.second[b*N+a][n]+=1;}
            }
        }
        self.penultimate=self.last;self.last=now;
    }
    pub(super) fn receipt(&self)->Value{
        json!({"policy":POLICY,"observedTransitions":self.observations,"usesSourceMusic":false,
            "predictsOwnDirectionOnly":true,"independentMusicalQualityAccepted":false,
            "adaptiveDirectionEvidence":self.adaptive.as_ref().map(|m|json!({"policy":"causal-prequential-clock-mixture/1","compared":m.compared(),
                "precedingLogLikelihoodGain":m.benefit(),"expertWeights":m.weights(),"usesOnlyEarlierDirections":true,"fallbackPreserved":true}))})
    }
    fn distribution(&self)->Option<([f64;N],[f64;N],u64,u64)>{
        let last=self.last?;
        let total=self.marginal.iter().sum::<u64>();
        let m=self.marginal.map(|n|(n as f64+1.)/(total as f64+N as f64));
        let one=self.first[last];let support=one.iter().sum::<u64>();
        if support==0{return None}
        // Hierarchical shrinkage to the observed marginal and then the
        // first-order transition. Rare or novel directions retain support.
        let prior:[f64;N]=std::array::from_fn(|i|(one[i]as f64+4.*m[i])/(support as f64+4.));
        let two=self.penultimate.map(|a|self.second[a*N+last]).unwrap_or([0;N]);
        let detail=two.iter().sum::<u64>();
        let prediction=std::array::from_fn(|i|(two[i]as f64+4.*prior[i])/(detail as f64+4.));
        Some((m,prediction,support,detail))
    }
    pub(super) fn adjust(&self,prefix:&str,options:&[&str],scores:&[(usize,f64)])->Option<(Vec<(usize,f64)>,Value)>{
        let (m,base,support,detail)=self.distribution()?;
        let improved=self.adaptive.as_ref().and_then(|a|a.prediction(base,self.last?,self.penultimate));
        let p=improved.unwrap_or(base);
        let (width,group,axis)=if options==LEVELS{(4,None,"level")}else if options==DYNAMICS{
            let current=prefix.rsplit('\n').next()?.strip_prefix("Sound, ")?.strip_suffix(", ")?;
            let l=LEVELS.iter().position(|v|*v==current)?;
            (3,Some(l),"dynamics")
        }else{return None};
        if scores.len()!=width||scores.iter().enumerate().any(|(i,(j,v))|i!=*j||!v.is_finite()){return None}
        let weight=(support as f64/(support as f64+4.))*0.45;
        let mut changes=Vec::new();
        let adjusted=scores.iter().map(|(i,score)|{
            let sum=|row:&[f64;N]|if let Some(l)=group{row[3*l+*i]/row[3*l..3*l+3].iter().sum::<f64>()}
                else{row[3* *i..3* *i+3].iter().sum::<f64>()};
            let delta=(weight*(sum(&p)/sum(&m)).ln()).clamp(-0.45,0.45);
            changes.push(delta);(*i,*score+delta)
        }).collect();
        Some((adjusted,json!({"axis":axis,"firstOrderSupport":support,"secondOrderSupport":detail,"adaptiveDirectionAccepted":improved.is_some(),"boundedLogitAdjustments":changes})))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    fn goal(s:usize)->String{format!("Sound, {}, {}",LEVELS[s/3],DYNAMICS[s%3])}
    #[test]fn learns_order_beyond_equal_frequency_and_retains_novel_branches()->Result<()>{
        // Twelve abstract direction states are not pitches, rhythmic events
        // or a score. A different held-out suffix and longer form exercise
        // conditional state inference with no source audio.
        let mut hits=0;let mut gap=0.;
        for seed in 0..24{
            let mut rest=vec![0,1,2,3];let mut k=seed;let mut permutation=Vec::new();
            while !rest.is_empty(){let i=k%rest.len();k/=rest.len();permutation.push(rest.remove(i));}
            let a=permutation[0]*3+seed%3;let b=permutation[1]*3+(seed/3)%3;
            let c=permutation[2]*3+(seed/7)%3;let d=permutation[3]*3+(seed/5)%3;
            let mut rows=Vec::new();for i in 0..8{let pair=if i%2==0{[a,b,c]}else{[d,b,d]};rows.extend(pair.into_iter().map(goal));}
            rows.extend([a,b].into_iter().map(goal));
            let q=json!({"goalFormMemory":{"policy":POLICY,"section":rows.len()}});
            let memory=Memory::open(&q,&rows,true)?.unwrap();
            let (scores,receipt)=memory.adjust("Sound, ",LEVELS,&[(0,0.),(1,0.),(2,0.),(3,0.)]).unwrap();
            let diff=scores[c/3].1-scores[d/3].1;
            assert!(diff>0.);assert!(scores.iter().all(|(_,v)|v.abs()<=0.45));assert!(receipt["secondOrderSupport"].as_u64().unwrap()>0);
            hits+=1;gap+=diff;
        }
        println!("held-out direction ordering: {hits}/24, mean logit gap {}",gap/24.);
        Ok(())
    }
    /// Optional real-audio study: exact authorized originals are decoded by
    /// a host-side observer; only abstract level/direction IDs are supplied.
    /// No retained track, note sequence or owner data enters the model.
    #[test]#[ignore="requires exact local open recording observations"]fn actual_open_recording_acoustic_prequential_study()->Result<()>{
        let file=std::env::var("NEXUS_SOUND_FORM_REAL_STUDY")?;let data:Value=serde_json::from_slice(&std::fs::read(file)?)?;
        let mut totals=[0.;3];let mut independent=[0.;3];let mut evaluated=0;let mut admitted=0;let mut roles=std::collections::BTreeMap::new();let mut independent_trials=0;let mut retained_trials=0;
        for row in data.as_array().ok_or("E_SCOPE: recorded acoustic direction study")?{
            let role=row["partition"].as_str().filter(|v|matches!(*v,"development"|"independent")).ok_or("E_SCOPE: independent source partition")?;
            let root=row["sourceSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_hexdigit())).ok_or("E_INTEGRITY: exact original audio root")?;
            if roles.insert(root,role).is_some_and(|prior|prior!=role){return Err("E_EVIDENCE: leaked acoustic source family".into());}
            let q=json!({"goalFormMemory":{"policy":POLICY,"section":0}});let mut m=Memory::open(&q,&[],true)?.unwrap();
            let mut n=0;let mut sums=[0.;3];let mut switched=0;
            for v in row["states"].as_array().ok_or("E_SCOPE: actual direction states")?{
                let y=v.as_u64().filter(|x|*x<N as u64).ok_or("E_RANGE: acoustic direction")?as usize;
                if let (Some((_,base,_,_)),Some(last),Some(model))=(m.distribution(),m.last,m.adaptive.as_ref()){
                    let candidate=model.exploratory(base,last,m.penultimate);let decision=model.prediction(base,last,m.penultimate);
                    switched+=usize::from(decision.is_some());let selected=decision.unwrap_or(base);
                    for (i,p) in [base,candidate,selected].iter().enumerate(){sums[i]-=p[y].ln();}n+=1;
                }
                m.add(Some(y));
            }
            for i in 0..3{totals[i]+=sums[i];}evaluated+=n;admitted+=switched;
            if role=="independent"{independent_trials+=1;retained_trials+=usize::from(sums[2]<=sums[0]+1e-10);for i in 0..3{independent[i]+=sums[i];}}
            println!("{} clock={} n={n}, baseline/adaptive/gated={:?}, admitted={switched}",row["id"],row["clock"],sums.map(|x|x/n as f64));
        }
        println!("actual open acoustic observations {evaluated}; non-invertible gated {admitted}; log loss totals={totals:?}");
        println!("independent log losses={independent:?}; retained {retained_trials}/{independent_trials} work/clock trials");
        assert_eq!(roles.values().filter(|v|**v=="development").count(),2);assert_eq!(roles.values().filter(|v|**v=="independent").count(),2);
        assert_eq!(independent_trials,8);assert_eq!(retained_trials,independent_trials);assert!(evaluated>0&&admitted>0&&totals[2]<totals[0]&&independent[2]<independent[0]);Ok(())
    }
    #[test]fn adaptive_evidence_is_causal_optional_and_retains_previous_prediction()->Result<()>{
        let rows=(0..60).flat_map(|i|if i<30{[0,3,6]}else{[0,3,9]}).map(goal).collect::<Vec<_>>();
        let q=json!({"goalFormMemory":{"policy":POLICY,"section":rows.len()}});
        let old=Memory::open_with_adaptive(&q,&rows,true,false,&||Ok(()))?.unwrap();let next=Memory::open(&q,&rows,true)?.unwrap();
        assert!(old.adaptive.is_none());assert_eq!(old.distribution(),next.distribution());
        let proof=next.receipt()["adaptiveDirectionEvidence"].clone();assert!(proof["usesOnlyEarlierDirections"]==true&&proof["fallbackPreserved"]==true);
        assert!(proof["compared"].as_u64().unwrap()<=next.observations);assert!(Memory::open_with_adaptive(&q,&rows,true,true,&||Err("E_CANCELLED".into())).is_err());
        Ok(())
    }
    #[test]fn no_prior_no_bias_and_unknown_breaks_context()->Result<()>{
        let q=json!({"goalFormMemory":{"policy":POLICY,"section":2}});
        let rows=vec![goal(0),"unsupported imported material".into()];
        let m=Memory::open(&q,&rows,true)?.unwrap();
        assert!(m.adjust("Sound, ",LEVELS,&[(0,0.),(1,0.),(2,0.),(3,0.)]).is_none());
        assert!(Memory::open(&q,&rows,false).is_err());Ok(())
    }
}
