//! Label-free phrase-return hypotheses, measured on the decoded music timeline.
use super::{amount,number,size,AtomicBool,Budget,Frame,Result,Value,json};

struct Return {
    similarity:f64, shift:usize, original:usize, replay:usize, a:usize, z:usize,
}

pub(super) fn observe(frames:&[Frame],attacks:&[(usize,f64)],plan:&Value,
    budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let policy=&plan["phraseRecurrence"];
    if policy.is_null(){return Ok(json!({"state":"not-enrolled","hypotheses":[]}));}
    let bins=size(&policy["timeCells"])?;
    let maximum_anchors=size(&policy["maximumAnchors"])?;
    let maximum_hypotheses=size(&policy["maximumHypotheses"])?;
    let minimum_change=size(&policy["minimumPitchTransitions"])?;
    let similarity=number(&policy["minimumSimilarity"])?;
    let flux_floor=number(&policy["minimumRelativeFluxVariation"])?;
    let lengths=policy["phraseFrames"].as_array().filter(|v|!v.is_empty()&&v.len()<=16)
        .ok_or("E_TYPE: admitted musical phrase spans")?;
    let scales=policy["tempoRatios"].as_array().filter(|v|!v.is_empty()&&v.len()<=8)
        .ok_or("E_TYPE: admitted relative phrase rates")?;
    if bins<4||bins>32||maximum_anchors<2||maximum_hypotheses==0||
        minimum_change<2||minimum_change>=bins||!(0.7..=1.).contains(&similarity)||!(0. ..=1.).contains(&flux_floor){
        return Err("E_TYPE: bounded evidence-bearing phrase comparison policy".into());
    }
    let storage=amount(maximum_anchors,64)?.checked_add(amount(maximum_hypotheses,192)?)
        .and_then(|n|n.checked_add(amount(bins,320).ok()?)).ok_or("E_LIMIT: phrase recurrence working set")?;
    budget.reserve(storage)?;
    let result=(||->Result<Value>{
        let mut anchors=Vec::with_capacity(maximum_anchors);
        let mut limited=false;
        // Retain stronger measured attacks within a bounded frontier. Output
        // explicitly records any discarded alternatives.
        for &(at,power) in attacks{
            budget.charge(anchors.len()as u64*4+1,cancel)?;
            let place=anchors.partition_point(|(_,old)|*old>=power);
            if anchors.len()==maximum_anchors{limited=true;}
            if place<maximum_anchors{
                if anchors.len()==maximum_anchors{anchors.pop();}
                anchors.insert(place,(at,power));
            }
        }
        budget.charge((anchors.len()as u64).checked_mul(64).ok_or("E_LIMIT: phrase anchor ordering")?,cancel)?;
        anchors.sort_unstable_by_key(|(at,_)|*at);
        let mut returns=Vec::<Return>::with_capacity(maximum_hypotheses);
        let descriptor=|begin:usize,span:usize,budget:&mut Budget|->Result<Option<(Vec<[f64;12]>,Vec<f64>)>>{
            let mut contour=vec![[0.;12];bins];
            let mut energy=vec![0.;bins];
            let mut prior=None;let mut moves=0;
            for step in 0..bins{
                let first=begin+(step as u128*span as u128/bins as u128)as usize;
                let limit=begin+((step+1)as u128*span as u128/bins as u128)as usize;
                budget.charge((limit-first)as u64*20+68,cancel)?;
                for frame in &frames[first..limit]{
                    energy[step]+=frame.flux;
                    for (dst,mass) in contour[step].iter_mut().zip(frame.chroma){
                        *dst+=mass*frame.chroma_energy;
                    }
                }
                let mass=contour[step].iter().sum::<f64>();
                if mass<=1e-12{return Ok(None);}
                let current=(0..12).max_by(|a,b|contour[step][*a].total_cmp(&contour[step][*b])).unwrap_or(0);
                if prior.is_some_and(|prev|prev!=current){moves+=1;}
                prior=Some(current);
                for value in &mut contour[step]{*value/=mass;}
            }
            let activity=energy.iter().sum::<f64>();
            if moves<minimum_change||activity<=1e-12{return Ok(None);}
            for value in &mut energy{*value/=activity;}
            let variation=0.5*energy.iter().map(|value|(*value-1./bins as f64).abs()).sum::<f64>();
            if variation<flux_floor{return Ok(None);}
            Ok(Some((contour,energy)))
        };
        for size_value in lengths{
            let original=size(size_value)?;
            if original<bins{return Err("E_RANGE: enough original frames for each phrase cell".into());}
            for (ix,(a,_)) in anchors.iter().enumerate(){
                if original>frames.len().saturating_sub(*a){continue;}
                let Some((before,rhythm))=descriptor(*a,original,budget)?else{continue;};
                for ratio in scales{
                    let numerator=size(&ratio["numerator"])?;let denominator=size(&ratio["denominator"])?;
                    if !(1..=16).contains(&numerator)||!(1..=16).contains(&denominator)||
                        numerator>2*denominator||denominator>2*numerator{
                        return Err("E_RANGE: bounded musical phrase ratio".into());
                    }
                    let replay=usize::try_from((original as u128*numerator as u128+denominator as u128/2)/denominator as u128)?;
                    if replay<bins{continue;}
                    for (z,_) in &anchors[ix+1..]{
                        budget.charge(6,cancel)?;
                        if *z<*a+original||replay>frames.len().saturating_sub(*z){continue;}
                        let Some((after,rhythm_after))=descriptor(*z,replay,budget)?else{continue;};
                        let rhythm_similarity=rhythm.iter().zip(&rhythm_after).map(|(x,y)|(x*y).sqrt()).sum::<f64>();
                        if rhythm_similarity<similarity{continue;}
                        let mut best=(0.,0);
                        for shift in 0..12{
                            budget.charge(bins as u64*116,cancel)?;
                            let harmonic=before.iter().zip(&after).map(|(u,v)|u.iter().enumerate()
                                .map(|(pitch,x)|(x*v[(pitch+shift)%12]).sqrt()).sum::<f64>()).sum::<f64>()/bins as f64;
                            if harmonic>best.0{best=(harmonic,shift);}
                        }
                        if best.0<similarity{continue;}
                        let score=best.0.min(rhythm_similarity).min(1.0);
                        budget.charge(returns.len()as u64*6+1,cancel)?;
                        if let Some(known)=returns.iter().position(|r|r.a==*a&&r.z==*z&&r.shift==best.1&&r.original==original&&r.replay==replay){
                            if returns[known].similarity>=score{continue;}
                            returns.remove(known);
                        }
                        let index=returns.partition_point(|candidate|candidate.similarity>=score);
                        if returns.len()==maximum_hypotheses{limited=true;}
                        if index<maximum_hypotheses{
                            if returns.len()==maximum_hypotheses{returns.pop();}
                            returns.insert(index,Return{similarity:score,shift:best.1,original,replay,a:*a,z:*z});
                        }
                    }
                }
            }
        }
        budget.reserve(amount(returns.len(),1024)?)?;
        let hypotheses=returns.iter().map(|candidate|json!({
            "first":{"startSample":frames[candidate.a].sample,
                "lastObservedCenterSample":frames[candidate.a+candidate.original-1].sample,"analysisFrames":candidate.original},
            "return":{"startSample":frames[candidate.z].sample,
                "lastObservedCenterSample":frames[candidate.z+candidate.replay-1].sample,"analysisFrames":candidate.replay},
            "pitchClassRotation":candidate.shift,"similarity":candidate.similarity,"basis":"actual-changed-chroma-and-relative-attack-pattern"}))
            .collect::<Vec<_>>();
        Ok(json!({"state":if hypotheses.is_empty(){"unresolved"}else{"hypotheses-only"},"hypotheses":hypotheses,
            "anchorOrHypothesisFrontierTruncated":limited,"assertsPhraseFunction":false,"assertsSourceWork":false}))
    })();
    budget.release(storage);
    result
}

#[cfg(test)]
mod deferred{
    use super::*;
    #[test]
    fn changing_held_out_pitch_layout_returns_without_assigning_form_labels()->Result<()>{
        let c=AtomicBool::new(false);
        let pitch=[0,5,4,0,7,9];let flux=[1.,0.2,2.,1.,0.4,3.];
        let mut frames=Vec::new();
        for shift in [0,3] {
            for i in 0..pitch.len(){
                let mut chroma=[0.;12];chroma[(pitch[i]+shift)%12]=1.;
                frames.push(Frame{sample:frames.len()*128,energy:0.4,flux:flux[i],chroma,chroma_energy:1.});
            }
        }
        let policy=json!({"phraseRecurrence":{"timeCells":6,"maximumAnchors":8,"maximumHypotheses":4,
            "minimumPitchTransitions":3,"minimumSimilarity":0.95,"minimumRelativeFluxVariation":0.05,
            "phraseFrames":[6],"tempoRatios":[{"numerator":1,"denominator":1}]}});
        let result=observe(&frames,&[(0,1.0),(6,2.0)],&policy,&mut Budget::new(1<<20,100_000),&c)?;
        assert_eq!(result["hypotheses"][0]["pitchClassRotation"],3);
        assert_eq!(result["hypotheses"][0]["return"]["startSample"],768);
        assert_eq!(result["assertsPhraseFunction"],false);
        Ok(())
    }
}
