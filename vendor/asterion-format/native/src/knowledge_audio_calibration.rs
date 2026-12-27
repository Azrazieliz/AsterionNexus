//! Relative spectral calibration for K05. Crossover bands overlap: a gain
//! in one component alters the subsequently measured neighbouring bands.
//! Accumulate only the quadratic response of the *new* mixture. Optimise
//! its intended relative log-energy change, never an attributed spectrum.
use super::{Bands,Result,Value,split};
pub(super) const POLICY:&str="asterion.artist-relative-spectral-response/1";
pub(super) const ENERGY_POLICY:&str="asterion.artist-relative-spectral-energy/2";
pub(super) const WORK_PER_FRAME:u64=448;
pub(super) const EXTRA_STEREO_WORK:u64=64;
pub(super) const SOLVE_WORK:u64=40_000;
pub(super) fn enabled(model:&Value)->Result<bool>{
    match model.get("spectralPolicy"){
        None=>Ok(false),
        Some(v) if v==POLICY||v==ENERGY_POLICY=>Ok(true),
        _=>Err("E_SCOPE: exact relative spectral policy".into())
    }
}
/// Exact quadratic wave energy from the same disjoint reconstruction
/// components, including their cross terms. No window timing or source
/// waveform is retained. Multiple channels contribute their own products.
#[derive(Clone,Default)]
pub(super) struct WavePower([[f64;4];4]);
impl WavePower{
    pub(super) fn add(&mut self,components:Bands){
        for i in 0..4{for j in i..4{self.0[i][j]+=components[i]*components[j];}}
    }
    fn energy(&self,gains:Bands)->f64{
        let mut power=0.;
        for i in 0..4{for j in i..4{power+=self.0[i][j]*gains[i]*gains[j]*if i==j{1.}else{2.};}}power.max(0.)
    }
    fn preserve(&self,gains:Bands,strength:f64)->Bands{
        let dry=self.energy([1.;4]);let wet=self.energy(gains);
        if !dry.is_finite()||!wet.is_finite()||dry<=1e-12||wet<=1e-12{return gains}
        let cap=0.69*strength;
        let lo=gains.iter().copied().fold(f64::INFINITY,f64::min);
        let hi=gains.iter().copied().fold(0.,f64::max);
        let min=libm::exp(-cap)/lo;let max=libm::exp(cap)/hi;
        // A common gain leaves every normalized spectral ratio invariant.
        // Preserve actual reconstructed waveform RMS as far as existing
        // calibrated per-band gain support allows; never exceed that support.
        if min>max{return gains}
        let scale=libm::sqrt(dry/wet).clamp(min,max);
        gains.map(|v|v*scale)
    }
}
pub(super) struct Observer<F>{
    split:F,measures:[F;4],response:[[[f64;4];4];4],power:WavePower,
}
impl Observer<fn(f64)->Bands>{
    pub(super) fn new(rate:u32)->Observer<impl FnMut(f64)->Bands>{
        Observer{split:split(rate),measures:std::array::from_fn(|_|split(rate)),response:[[[0.;4];4];4],power:WavePower::default()}
    }
}
impl<F:FnMut(f64)->Bands> Observer<F>{
    pub(super) fn push(&mut self,x:f64){
        let components=(self.split)(x);self.power.add(components);
        let columns=std::array::from_fn::<_,4,_>(|j|(self.measures[j])(components[j]));
        for k in 0..4{for i in 0..4{for j in i..4{
            self.response[k][i][j]+=columns[i][k]*columns[j][k];
        }}}
    }
    pub(super) fn finish(self)->Response{Response(self.response,self.power)}
}
#[derive(Clone)]
pub(super) struct Response([[[f64;4];4];4],WavePower);
impl Response{
    fn measure(&self,gains:Bands)->Option<Bands>{
        let mut values=[0.;4];
        for k in 0..4{for i in 0..4{for j in i..4{
            values[k]+=self.0[k][i][j]*gains[i]*gains[j]*if i==j{1.}else{2.};
        }}}
        let total=values.iter().sum::<f64>();
        if !total.is_finite()||total<1e-10{return None}
        Some(values.map(|x|0.5*libm::log((x.max(0.)/total).max(1e-8))))
    }
    pub(super) fn choose_owned(&self,params:&[Value],strength:f64,model:&Value,stereo:Option<&WavePower>)->Result<Bands>{
        let gains=self.choose(params,strength)?;
        // Existing signed editions keep their exact common-gain choice.
        if model["spectralPolicy"]!=ENERGY_POLICY{return Ok(gains)}
        Ok(stereo.unwrap_or(&self.1).preserve(gains,strength))
    }
    pub(super) fn choose(&self,params:&[Value],strength:f64)->Result<Bands>{
        if params.len()!=4{return Err("E_SHAPE: four relative spectral coefficients".into())}
        let mut direct=[0.;4];
        for i in 0..4{direct[i]=params[i].as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: relative spectral coefficient")?.clamp(-0.69,0.69)*strength;}
        let linear=direct.map(libm::exp);
        if direct.iter().all(|x|*x==direct[0]){return Ok([1.;4])}
        let Some(dry)=self.measure([1.;4])else{return Ok(linear)};
        // Normalize desired relative energy ratios because the measured
        // bands always sum to unit energy. Uniform offsets are neutral.
        let goal=std::array::from_fn::<_,4,_>(|i|dry[i]+direct[i]);
        let norm=0.5*libm::log(goal.iter().map(|x|libm::exp(2.*x)).sum::<f64>());
        let target=goal.map(|x|x-norm);
        let loss=|v:Bands|->f64{
            self.measure(v.map(libm::exp)).map(|measured|(0..4).map(|i|(measured[i]-target[i]).powi(2)).sum()).unwrap_or(f64::INFINITY)
        };
        let mut chosen=direct;let mut best=loss(chosen);
        let cap=0.69*strength;
        // Also admit the neutral intervention. Avoid unsupported large
        // changes in near-silent or effectively single-band evidence.
        let neutral=loss([0.;4]);
        if neutral<best{chosen=[0.;4];best=neutral;}
        for step in [0.2,0.1,0.05,0.025,0.0125]{
            for _ in 0..3{
                let mut improved=false;
                for i in 0..4{for sign in [-1.,1.]{
                    let mut trial=chosen;trial[i]=(trial[i]+sign*step*strength).clamp(-cap,cap);
                    let error=loss(trial);
                    if error+1e-12<best{best=error;chosen=trial;improved=true;}
                }}
                if !improved{break}
            }
        }
        // All bands sharing one gain leave measured ratios unchanged.
        // Choose the minimum-mean-squared log-gain equivalent so the
        // calibrated color does not arbitrarily add a global level shift.
        let mean=chosen.iter().sum::<f64>()/4.;
        let lo=chosen.iter().copied().fold(f64::INFINITY,f64::min);
        let hi=chosen.iter().copied().fold(f64::NEG_INFINITY,f64::max);
        let shift=(-mean).clamp(-cap-lo,cap-hi);
        Ok(chosen.map(|v|libm::exp(v+shift)))
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn new_spectral_policy_preserves_actual_wave_energy_without_changing_relative_color()->Result<()>{
        let mut observer=Observer::new(16000);let mut physical=WavePower::default();let(mut l,mut r)=(split(16000),split(16000));let mut stereo=Vec::new();
        for i in 0..8192{
            let t=i as f64/16000.;let x=0.48*libm::sin(t*std::f64::consts::TAU*420.)+0.05*libm::sin(t*std::f64::consts::TAU*2400.);
            let y=0.31*libm::sin(t*std::f64::consts::TAU*3800.)-0.2*libm::sin(t*std::f64::consts::TAU*420.);
            observer.push((x+y)*0.5);physical.add(l(x));physical.add(r(y));stereo.push((x,y));
        }
        let response=observer.finish();let params=[-0.13,0.08,-0.07,0.12].map(|x|serde_json::json!(x));
        let legacy=response.choose_owned(&params,1.,&serde_json::json!({"spectralPolicy":POLICY}),Some(&physical))?;
        let corrected=response.choose_owned(&params,1.,&serde_json::json!({"spectralPolicy":ENERGY_POLICY}),Some(&physical))?;
        let rendered=|g:Bands|{
            let(mut l,mut r)=(split(16000),split(16000));let mut power=0.;
            for &(x,y) in &stereo{
                let a=l(x).iter().zip(g).map(|(v,k)|v*k).sum::<f64>();
                let z=r(y).iter().zip(g).map(|(v,k)|v*k).sum::<f64>();
                power+=a*a+z*z;
            }power
        };
        let dry=rendered([1.;4]);let old=rendered(legacy);let new=rendered(corrected);
        for (actual,predicted) in [(dry,physical.energy([1.;4])),(old,physical.energy(legacy)),(new,physical.energy(corrected))]{
            assert!((actual-predicted).abs()<1e-8);
        }
        eprintln!("novel stereo actual relative power error: {} -> {}",(old-dry).abs()/dry,(new-dry).abs()/dry);
        assert!((old-dry).abs()>dry*1e-4);
        assert!((new-dry).abs()<(old-dry).abs()*0.01,"{old} {new} {dry}");
        for(a,z)in response.measure(legacy).unwrap().iter().zip(response.measure(corrected).unwrap()){
            assert!((a-z).abs()<1e-12);
        }
        assert!(corrected.iter().all(|g|*g>=libm::exp(-0.69)-1e-12&&*g<=libm::exp(0.69)+1e-12));
        assert_eq!(response.choose_owned(&params,1.,&serde_json::json!({"spectralPolicy":POLICY}),None)?,legacy);
        Ok(())
    }
    #[test]fn overlapping_crossovers_realized_closer_on_unseen_acoustics()->Result<()>{
        let rate=16_000;
        let original=(0..4096).map(|i|{
            let t=i as f64/rate as f64;
            0.17*(t*std::f64::consts::TAU*341.).sin()+0.12*(t*std::f64::consts::TAU*1193.).sin()
                +0.07*(t*std::f64::consts::TAU*4801.).sin()
        }).collect::<Vec<_>>();
        let mut observation=Observer::new(rate);
        for &v in &original{observation.push(v);}
        let response=observation.finish();
        let actual=|g:Bands|->Bands{
            let mut synth=split(rate);let mut judge=split(rate);let mut powers=[0.;4];
            for &v in &original{
                let wave=synth(v).iter().zip(g).map(|(a,z)|a*z).sum::<f64>();
                for (a,z) in powers.iter_mut().zip(judge(wave)){*a+=z*z;}
            }
            let total=powers.iter().sum::<f64>();
            powers.map(|v|0.5*libm::log((v/total).max(1e-8)))
        };
        let dry=actual([1.;4]);
        let intended=actual([-0.45f64,0.38,-0.30,0.33].map(libm::exp));
        let desired=std::array::from_fn::<_,4,_>(|i|intended[i]-dry[i]);
        let inputs=desired.map(|v|serde_json::json!(v));
        let target=std::array::from_fn::<_,4,_>(|i|dry[i]+desired[i]);
        let norm=0.5*libm::log(target.iter().map(|x|libm::exp(2.*x)).sum::<f64>());
        let error=|g:Bands|actual(g).iter().zip(target).map(|(a,z)|(a-z+norm).powi(2)).sum::<f64>();
        let naive=desired.map(libm::exp);
        let calibrated=response.choose(&inputs,1.)?;
        assert!(error(calibrated)<error(naive)*0.7,"{} vs {}",error(calibrated),error(naive));
        eprintln!("measured relative log-energy error {} → {}",error(naive),error(calibrated));
        assert_eq!(response.choose(&std::array::from_fn::<_,4,_>(|_|serde_json::json!(0.)),1.)?,[1.;4]);
        assert_eq!(response.choose(&inputs,0.)?,[1.;4]);
        for (a,z) in response.measure(calibrated).unwrap().iter().zip(actual(calibrated)){assert!((a-z).abs()<1e-12);}
        Ok(())
    }
}
