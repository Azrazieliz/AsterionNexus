//! E06 causal acoustic continuity: slow voice coloration and fast expressive
//! level, acquired only from previously observed waveform samples. This is
//! not a speaker embedding, pronunciation label, or canonical identity.
use crate::Result;
#[derive(Clone,Debug)]
pub(crate) struct VoiceMoments {
    pub rate:u32,
    pub frames:u64,
    pub sum:f64,
    pub power:f64,
    pub peak:f64,
    pub low_state:f64,
    pub middle_state:f64,
    pub low_power:f64,
    pub middle_power:f64,
    pub high_power:f64,
    pub fast_power:f64,
    pub slow_power:f64,
    coefficients:[f64;4],
}
impl VoiceMoments {
    pub(crate) fn new(rate:u32)->Result<Self>{
        if rate==0{return Err("E_CLOCK: causal Voice rate".into());}
        let hz=rate as f64;
        // Exact per-sample coefficients are clock-derived. Separate slow
        // timbral moments from short expressive level and its trend.
        let cutoff=|f:f64|1.-libm::exp(-std::f64::consts::TAU*f.min(hz/4.)/hz);
        let time=|seconds:f64|1.-libm::exp(-1./(seconds*hz));
        Ok(Self{rate,frames:0,sum:0.,power:0.,peak:0.,low_state:0.,middle_state:0.,
            low_power:0.,middle_power:0.,high_power:0.,fast_power:0.,slow_power:0.,
            coefficients:[cutoff(350.),cutoff(2200.),time(0.06),time(0.35)]})
    }
    pub(crate) fn append(&mut self,sample:f64,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
        if !sample.is_finite()||sample.abs()>1.{return Err("E_EVIDENCE: actual causal Voice sample".into());}
        charge(38)?;
        let p=sample*sample;
        self.frames=self.frames.checked_add(1).ok_or("E_LIMIT: causal Voice sample clock")?;
        self.sum+=sample;self.power+=p;self.peak=self.peak.max(sample.abs());
        self.low_state+=self.coefficients[0]*(sample-self.low_state);
        self.middle_state+=self.coefficients[1]*(sample-self.middle_state);
        self.low_power+=self.low_state*self.low_state;
        let mid=self.middle_state-self.low_state;self.middle_power+=mid*mid;
        let high=sample-self.middle_state;self.high_power+=high*high;
        if self.frames==1{self.fast_power=p;self.slow_power=p;}
        else{self.fast_power+=self.coefficients[2]*(p-self.fast_power);
            self.slow_power+=self.coefficients[3]*(p-self.slow_power);}
        Ok(())
    }
    /// Advance the same observed filters through guaranteed delivered zero
    /// PCM. Closed-form geometric sums avoid traversing long silent rests.
    /// Retained real phrase statistics remain separate at the state boundary.
    pub(crate) fn silence(&mut self,n:u64,tail:Option<&mut VoiceTail>)->Result<()>{
        if n==0{return Ok(())}
        if self.frames==0{return Err("E_CLOCK: no prior Voice acoustic interval".into())}
        let frames=self.frames.checked_add(n).ok_or("E_LIMIT: Voice pause clock")?;
        let a=1.-self.coefficients[0];let z=1.-self.coefficients[1];
        let power=|r:f64|libm::pow(r,n as f64);
        let series=|r:f64|if r==1.{n as f64}else{r*(-libm::expm1(n as f64*libm::log(r)))/(1.-r)};
        let l=self.low_state;let m=self.middle_state;
        let ll=l*l*series(a*a);let mm=m*m*series(z*z);let lm=l*m*series(a*z);
        self.low_power+=ll;self.middle_power+=(ll+mm-2.*lm).max(0.);self.high_power+=mm;
        self.low_state*=power(a);self.middle_state*=power(z);
        self.fast_power*=power(1.-self.coefficients[2]);self.slow_power*=power(1.-self.coefficients[3]);
        if let Some(tail)=tail{
            if tail.frames!=self.frames{return Err("E_CLOCK: retained Voice pause tail".into())}
            let b=1.-tail.alpha;
            // sum b^(n-i)*x^i, stable when the two decay laws approach
            // one another, with exact limiting form for equal coefficients.
            let blend=|x:f64|if x==b{n as f64*power(x)}else{
                let hi=x.max(b);let lo=x.min(b);
                x*power(hi)*(-libm::expm1(n as f64*libm::log(lo/hi)))/(hi-lo)
            };
            let bl=l*l*blend(a*a);let bm=m*m*blend(z*z);let cross=l*m*blend(a*z);
            let previous=tail.values[7];
            for(i,v)in tail.values.iter_mut().enumerate().take(7){
                *v*=power(b);
                *v+=match i{3=>tail.alpha*bl,4=>tail.alpha*(bl+bm-2.*cross).max(0.),
                    5=>tail.alpha*bm,6=>tail.alpha*previous*previous*libm::pow(b,(n-1)as f64),_=>0.};
            }
            tail.values[7]=0.;tail.frames=frames;
        }
        self.frames=frames;Ok(())
    }
    pub(crate) fn features(&self)->Option<[f64;8]>{
        if self.frames==0{return None;}
        let sum=self.low_power+self.middle_power+self.high_power;
        let bands=if sum>1e-20{[self.low_power/sum,self.middle_power/sum,self.high_power/sum]}else{[0.;3]};
        let balance=if self.fast_power+self.slow_power>1e-20{(self.fast_power-self.slow_power)/(self.fast_power+self.slow_power)}else{0.};
        Some([(self.power/self.frames as f64).max(0.).sqrt().clamp(0.,1.),
            self.peak.clamp(0.,1.),(self.sum/self.frames as f64).clamp(-1.,1.),
            bands[0],bands[1],bands[2],self.fast_power.max(0.).sqrt().clamp(0.,1.),balance.clamp(-1.,1.)])
    }
    pub(crate) fn values(&self)->[f64;10]{
        [self.sum,self.power,self.peak,self.low_state,self.middle_state,self.low_power,self.middle_power,self.high_power,self.fast_power,self.slow_power]
    }
    pub(crate) fn restore(rate:u32,frames:u64,values:[f64;10])->Result<Self>{
        if values.iter().any(|v|!v.is_finite())||values[0].abs()>frames as f64+1e-6||values[1]<0.||values[1]>frames as f64+1e-6||
            !(0.0..=1.0).contains(&values[2])||values[3].abs()>1.+1e-6||values[4].abs()>1.+1e-6||
            values[5..8].iter().any(|v|*v<0.||*v>4.*frames as f64+1e-6)||values[8..].iter().any(|v|*v<0.||*v>1.+1e-6){
            return Err("E_EVIDENCE: causal Voice moment binding".into());
        }
        let mut s=Self::new(rate)?;
        if frames==0&&values.iter().any(|v|*v!=0.){return Err("E_CLOCK: empty Voice continuity state".into());}
        s.frames=frames;s.sum=values[0];s.power=values[1];s.peak=values[2];s.low_state=values[3];s.middle_state=values[4];
        s.low_power=values[5];s.middle_power=values[6];s.high_power=values[7];s.fast_power=values[8];s.slow_power=values[9];
        Ok(s)
    }
}
/// A short-tail acoustic state complements the existing pooled prefix. Reuse
/// the exact prior moment filter states for broad spectral colour; no raw PCM
/// history or second spectral transform is needed. A late phone transition
/// need not be diluted by the preceding phrase's many earlier phonemes.
pub(crate) const TAIL_POLICY:&str="asterion.voice-acoustic-short-tail/1";
#[derive(Clone,Debug)]pub(crate) struct VoiceTail{
    pub frames:u64,values:[f64;8],alpha:f64,
}
impl VoiceTail{
    pub(crate) fn new(rate:u32)->Result<Self>{
        if rate==0{return Err("E_CLOCK: causal Voice tail rate".into())}
        Ok(Self{frames:0,values:[0.;8],alpha:1.-libm::exp(-1./(0.045*rate as f64))})
    }
    pub(crate) fn append(&mut self,sample:f64,prior:&VoiceMoments,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
        if !sample.is_finite()||sample.abs()>1.||prior.frames!=self.frames.checked_add(1).ok_or("E_LIMIT: causal tail clock")?{
            return Err("E_EVIDENCE: exact causal Voice tail sample".into())}
        charge(30)?;let mid=prior.middle_state-prior.low_state;let high=sample-prior.middle_state;
        let current=[sample,sample*sample,sample.abs(),prior.low_state.powi(2),mid*mid,high*high,
            if self.frames==0{0.}else{(sample-self.values[7]).powi(2)},sample];
        if self.frames==0{self.values=current;}else{
            for i in [0,1,3,4,5,6]{self.values[i]+=self.alpha*(current[i]-self.values[i]);}
            self.values[2]=current[2].max(self.values[2]*(1.-self.alpha));self.values[7]=sample;
        }
        self.frames=prior.frames;Ok(())
    }
    pub(crate) fn features(&self,prior:&VoiceMoments)->Option<[f64;8]>{
        if self.frames==0||self.frames!=prior.frames{return None}
        let v=self.values;let mass=v[3]+v[4]+v[5];let bands=if mass>1e-20{[v[3]/mass,v[4]/mass,v[5]/mass]}else{[0.;3]};
        let trend=if v[1]+prior.slow_power>1e-20{(v[1]-prior.slow_power)/(v[1]+prior.slow_power)}else{0.};
        Some([v[1].sqrt().clamp(0.,1.),v[2].clamp(0.,1.),v[0].clamp(-1.,1.),bands[0],bands[1],bands[2],
            (v[6].sqrt()*0.5).clamp(0.,1.),trend.clamp(-1.,1.)])
    }
    pub(crate) fn combined(prior:&VoiceMoments,tail:Option<&Self>)->Option<Vec<f64>>{
        let mut result=prior.features()?.to_vec();if let Some(tail)=tail{result.extend(tail.features(prior)?);}Some(result)
    }
    pub(crate) fn values(&self)->[f64;8]{self.values}
    pub(crate) fn restore(rate:u32,frames:u64,values:[f64;8])->Result<Self>{
        if frames==0||values.iter().any(|v|!v.is_finite())||values[0].abs()>1.||values[7].abs()>1.||
            values[1..3].iter().any(|v|*v<0.||*v>1.)||values[3..7].iter().any(|v|*v<0.||*v>4.){
            return Err("E_EVIDENCE: exact causal Voice tail state".into())}
        let mut tail=Self::new(rate)?;tail.frames=frames;tail.values=values;Ok(tail)
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_zero_pause_advances_acquired_spectral_and_dynamic_state_without_replaying_pcm()->Result<()>{
        let rate=16000;let mut prior=VoiceMoments::new(rate)?;let mut tail=VoiceTail::new(rate)?;
        let charge=|_|Ok(());
        for i in 0..3200{let x=0.3*libm::sin(i as f64*0.14);prior.append(x,&charge)?;tail.append(x,&prior,&charge)?;}
        let original=VoiceTail::combined(&prior,Some(&tail)).unwrap();
        for n in [1,17,1234,16000]{
            let(mut actual,mut expected)=(prior.clone(),prior.clone());let(mut a,mut z)=(tail.clone(),tail.clone());
            actual.silence(n,Some(&mut a))?;
            for _ in 0..n{expected.append(0.,&charge)?;z.append(0.,&expected,&charge)?;}
            for(x,y)in actual.values().iter().zip(expected.values()){assert!((x-y).abs()<=1e-9*(1.+y.abs()));}
            for(x,y)in a.values().iter().zip(z.values()){assert!((x-y).abs()<1e-10);}
            assert_eq!(actual.frames,expected.frames);
        }
        prior.silence(16000,Some(&mut tail))?;
        let rested=VoiceTail::combined(&prior,Some(&tail)).unwrap();assert!(rested[6]<original[6]*0.01);assert!(rested[8]<original[8]*0.01);
        Ok(())
    }
    #[test]fn short_tail_preserves_recent_acoustic_change_and_exact_resume()->Result<()>{
        let rate=48000;let charge=|_|Ok(());
        let(mut a,mut z)=(VoiceMoments::new(rate)?,VoiceMoments::new(rate)?);let(mut tail_a,mut tail_z)=(VoiceTail::new(rate)?,VoiceTail::new(rate)?);
        let mut resumed=VoiceTail::new(rate)?;
        for i in 0..19200{
            let low=0.4*libm::sin(std::f64::consts::TAU*200.*i as f64/rate as f64);
            let high=0.4*libm::sin(std::f64::consts::TAU*4200.*i as f64/rate as f64);
            let(x,y)=if i<9600{(low,high)}else{(high,low)};
            a.append(x,&charge)?;z.append(y,&charge)?;tail_a.append(x,&a,&charge)?;tail_z.append(y,&z,&charge)?;
            resumed.append(x,&a,&charge)?;if i%173==0{resumed=VoiceTail::restore(rate,resumed.frames,resumed.values())?;}
        }
        assert_eq!(tail_a.values().map(f64::to_bits),resumed.values().map(f64::to_bits));
        let a=VoiceTail::combined(&a,Some(&tail_a)).unwrap();let z=VoiceTail::combined(&z,Some(&tail_z)).unwrap();
        assert_eq!(a.len(),16);assert!(a[13]>z[13]);assert!(z[11]>a[11]);Ok(())
    }
    #[test]fn voice_moments_resume_exactly_and_distinguish_color_and_expression()->Result<()>{
        let charge=|_|Ok(());
        let mut low=VoiceMoments::new(48000)?;let mut high=VoiceMoments::new(48000)?;
        let mut renewed=VoiceMoments::new(48000)?;
        for i in 0..9600{
            // Generic acoustic oscillators, not speech, singer, or score.
            let level=if i<4800{0.2}else{0.7};
            let a=level*(std::f64::consts::TAU*180.*i as f64/48000.).sin();
            let z=level*(std::f64::consts::TAU*4200.*i as f64/48000.).sin();
            low.append(a,&charge)?;high.append(z,&charge)?;renewed.append(a,&charge)?;
            if i%137==0{renewed=VoiceMoments::restore(renewed.rate,renewed.frames,renewed.values())?;}
        }
        assert_eq!(low.values().map(f64::to_bits),renewed.values().map(f64::to_bits));
        let lf=low.features().unwrap();let hf=high.features().unwrap();
        assert!(lf[3]>hf[3]);assert!(hf[5]>lf[5]);assert!(lf[7]>0.);
        Ok(())
    }
}
