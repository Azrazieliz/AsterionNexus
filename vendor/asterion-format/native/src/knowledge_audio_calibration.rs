//! Relative spectral calibration for K05. Crossover bands overlap: a gain
//! in one component alters the subsequently measured neighbouring bands.
//! Accumulate only the quadratic response of the *new* mixture. Optimise
//! its intended relative log-energy change, never an attributed spectrum.
use super::{Bands,Result,Value,split};
pub(super) const POLICY:&str="asterion.artist-relative-spectral-response/1";
pub(super) const WORK_PER_FRAME:u64=384;
pub(super) const SOLVE_WORK:u64=40_000;
pub(super) fn enabled(model:&Value)->Result<bool>{
    match model.get("spectralPolicy"){
        None=>Ok(false),
        Some(v) if v==POLICY=>Ok(true),
        _=>Err("E_SCOPE: exact relative spectral policy".into())
    }
}
pub(super) struct Observer<F>{
    split:F,measures:[F;4],response:[[[f64;4];4];4],
}
impl Observer<fn(f64)->Bands>{
    pub(super) fn new(rate:u32)->Observer<impl FnMut(f64)->Bands>{
        Observer{split:split(rate),measures:std::array::from_fn(|_|split(rate)),response:[[[0.;4];4];4]}
    }
}
impl<F:FnMut(f64)->Bands> Observer<F>{
    pub(super) fn push(&mut self,x:f64){
        let components=(self.split)(x);
        let columns=std::array::from_fn::<_,4,_>(|j|(self.measures[j])(components[j]));
        for k in 0..4{for i in 0..4{for j in i..4{
            self.response[k][i][j]+=columns[i][k]*columns[j][k];
        }}}
    }
    pub(super) fn finish(self)->Response{Response(self.response)}
}
#[derive(Clone)]
pub(super) struct Response([[[f64;4];4];4]);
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
