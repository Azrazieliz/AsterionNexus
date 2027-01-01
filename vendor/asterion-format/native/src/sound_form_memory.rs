//! Compact within-work learning over original acoustic directions, never
//! source scores or audio. A learned conditional transition complements the
//! admitted form decoder, including when its lexical suffix is short.
use crate::Result;
use serde_json::{json,Value};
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
    marginal:[u64;N], first:[[u64;N];N], second:Vec<[u64;N]>, last:Option<usize>, penultimate:Option<usize>, observations:u64,
}
impl Memory {
    pub(super) fn open(q:&Value,previous:&[String],seeded:bool)->Result<Option<Self>>{
        let Some(row)=q.get("goalFormMemory") else{return Ok(None)};
        if !seeded||row.as_object().is_none_or(|o|o.len()!=2)||row["policy"]!=POLICY||row["section"]!=previous.len(){
            return Err("E_INTEGRITY: original direction history identity".into())
        }
        let mut observed=Self{marginal:[0;N],first:[[0;N];N],second:vec![[0;N];N*N],last:None,penultimate:None,observations:0};
        for p in previous { observed.add(state(p)); }
        Ok(Some(observed))
    }
    fn add(&mut self,now:Option<usize>){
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
            "predictsOwnDirectionOnly":true,"independentMusicalQualityAccepted":false})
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
        let (m,p,support,detail)=self.distribution()?;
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
        Some((adjusted,json!({"axis":axis,"firstOrderSupport":support,"secondOrderSupport":detail,"boundedLogitAdjustments":changes})))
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
    #[test]fn no_prior_no_bias_and_unknown_breaks_context()->Result<()>{
        let q=json!({"goalFormMemory":{"policy":POLICY,"section":2}});
        let rows=vec![goal(0),"unsupported imported material".into()];
        let m=Memory::open(&q,&rows,true)?.unwrap();
        assert!(m.adjust("Sound, ",LEVELS,&[(0,0.),(1,0.),(2,0.),(3,0.)]).is_none());
        assert!(Memory::open(&q,&rows,false).is_err());Ok(())
    }
}
