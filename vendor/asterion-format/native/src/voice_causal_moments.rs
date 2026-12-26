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
#[cfg(test)]mod tests{
    use super::*;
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
