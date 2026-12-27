//! Resolve the boundary of two independently produced Sound windows without
//! overdriving PCM. The bridge uses only the last two *delivered* samples of
//! each channel and the new decoded waveform, not a reference or copied span.
use crate::Result;
use serde_json::{json,Value};
pub(super) const POLICY:&str="asterion.sound-headroom-bridge/1";
const MAX_PCM:f64=8388607./8388608.;
fn valid(x:f64)->bool{x.is_finite()&&(-1.0..=1.0).contains(&x)}
pub(super) fn apply(prior:&[Vec<f64>],next:&mut[Vec<f64>],start:usize,taper:usize,rate:usize,
    mut charge:impl FnMut(u64)->Result<()>)->Result<Value>{
    if prior.is_empty()||prior.len()!=next.len()||rate==0||start==0||taper<2||
        prior.iter().any(|v|v.len()<2||v[v.len()-2..].iter().any(|x|!valid(*x)))||
        next.iter().any(|v|start.checked_add(taper).is_none_or(|end|end>v.len())||v[start..start+taper].iter().any(|x|!valid(*x))){
        return Err("E_SHAPE: exact native Sound bridge extent".into())
    }
    let mut error_before=0.;let mut error_after=0.;let mut correction_power=0.;
    let mut extrema=0usize;
    // A short damped endpoint tangent does not pretend to extrapolate a
    // whole period or transcribe the delivered music. Its derivative returns
    // smoothly into the independent waveform. Use identical taper weights
    // for every channel; do not rescale one channel by the other.
    let tau=(rate as f64/4000.).max(1.);
    for(ch,row)in next.iter_mut().enumerate(){
        let end=prior[ch].len();let a=prior[ch][end-1];let slope=a-prior[ch][end-2];
        let first=(a+slope).clamp(-1.,MAX_PCM);
        error_before+=(row[start]-first).powi(2);
        for i in 0..taper{
            charge(48)?;
            let time=i as f64/(taper-1)as f64;
            let fade=time*time*(3.-2.*time);
            let offset=slope*(i+1)as f64*libm::exp(-(i as f64)/tau);
            // Convex interpolation of signed-unit samples and a bounded
            // endpoint jet. No additive correction can demand unavailable
            // signal headroom. Last frame is identically the raw decoder.
            let endpoint=(a+offset).clamp(-1.,MAX_PCM);
            let current=row[start+i];
            let actual=if i+1==taper{current}else if i==0{first}else{((1.-fade)*endpoint+fade*current).clamp(-1.,MAX_PCM)};
            if actual.abs()>=MAX_PCM&&current.abs()<MAX_PCM{extrema+=1;}
            correction_power+=(actual-current).powi(2);row[start+i]=actual;
        }
        error_after+=(row[start]-first).powi(2);
    }
    Ok(json!({"policy":POLICY,"frames":taper,"channels":next.len(),"firstStepErrorBefore":error_before,
        "firstStepErrorAfter":error_after,"correctionPower":correction_power,"newEndpointExtrema":extrema,
        "usesPriorEndpointOnly":true,"sourceAudioReplayed":false,"changesClock":false,"qualityAccepted":false}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn bounded_bridge_improves_endpoint_without_saturation_or_clock_change()->Result<()>{
        // Generic numeric boundary, deliberately large mismatch that made the
        // old additive correction exceed signed unit. No musical fixture.
        let prior:Vec<Vec<f64>>=vec![vec![0.97,0.98],vec![-0.7,-0.72]];
        let mut decoded=vec![vec![0.2;128],vec![-0.2;128]];
        for i in 4..60{decoded[0][i]=if i<20{0.1}else{0.92};decoded[1][i]=if i<20{-0.1}else{-0.94};}
        let raw=decoded.clone();
        let correction=prior[0][1]-raw[0][3];
        let delta=(prior[0][1]-prior[0][0]-(raw[0][4]-raw[0][3])).clamp(-0.02f64,0.02);
        let i=20usize;let t=(i+1)as f64/48.;
        let legacy=raw[0][4+i]+(1.-t).powi(2)*((1.+2.*t)*correction+48.*t*delta);
        assert!(legacy>1.2,"legacy additive bridge would clip: {legacy}");
        let receipt=apply(&prior,&mut decoded,4,48,16000,|_|Ok(()))?;
        assert!(receipt["firstStepErrorBefore"].as_f64().unwrap()>1.);
        assert_eq!(receipt["firstStepErrorAfter"],0.);assert_eq!(receipt["newEndpointExtrema"],0);
        for(ch,row)in decoded.iter().enumerate(){
            assert_eq!(row.len(),raw[ch].len());
            assert_eq!(&row[..4],&raw[ch][..4]);assert_eq!(&row[51..],&raw[ch][51..]);
            assert!(row.iter().all(|x|x.abs()<=MAX_PCM));
        }
        assert!((decoded[0][4]-0.99).abs()<1e-12);
        assert!((decoded[1][4]+0.74).abs()<1e-12);Ok(())
    }
    #[test]fn positive_and_negative_headroom_at_saturated_prior_remain_bounded()->Result<()>{
        let prior=vec![vec![0.8,MAX_PCM],vec![-0.8,-1.]];
        let mut next=vec![vec![1.;16],vec![-1.;16]];
        let v=apply(&prior,&mut next,2,8,16000,|_|Ok(()))?;
        assert_eq!(next[0][2],MAX_PCM);assert_eq!(next[1][2],-1.);assert_eq!(v["firstStepErrorAfter"],0.);
        assert!(next[0][2..9].iter().all(|x|*x<=MAX_PCM));Ok(())
    }
}
