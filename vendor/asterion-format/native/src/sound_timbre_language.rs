//! Noninvertible spectral role semantics for original E05 Sound. Accumulate
//! coarse frequency-band occupancy and spectral concentration from observed
//! power spectra, not notes, performer identity, waveform or source score.
use crate::Result;
pub(crate) const POLICY:&str="asterion.sound-observed-timbre-language/1";
pub(crate) const GOAL_POLICY:&str="asterion.sound-acquired-timbre-goal/1";
pub(crate) const BANDS:&[&str]=&["low-band energy","mid-band energy","high-band energy","balanced-band energy"];
pub(crate) const DENSITY:&[&str]=&["concentrated partial energy","diffuse spectral energy"];
#[derive(Default)]
pub(crate) struct Accumulator{bands:[f64;3],crest:f64,observed:usize}
impl Accumulator{
 pub(crate) fn push(&mut self,power:&[f64],rate:usize,size:usize,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
    if rate==0||size==0||power.len()!=size/2+1{return Err("E_SHAPE: actual timbre spectral clock".into())}
    let(mut bands,mut peak)=([0.;3],0f64);
    for(k,p)in power.iter().copied().enumerate().skip(1){
        charge(12)?;
        if !p.is_finite()||p<0.{return Err("E_NUMERIC: actual timbre power".into())}
        let hz=k as f64*rate as f64/size as f64;
        if hz<35.{continue}let index=if hz<250.{0}else if hz<2500.{1}else{2};
        bands[index]+=p;peak=peak.max(p);
    }
    let total=bands.iter().sum::<f64>();if total<=1e-20{return Ok(())}
    for(i,p)in bands.iter().enumerate(){self.bands[i]+=p/total;}
    self.crest+=peak/total;self.observed+=1;Ok(())
 }
 pub(crate) fn clauses(&self)->Vec<&'static str>{
    if self.observed==0{return vec![]}
    let n=self.observed as f64;let band=self.bands.iter().enumerate().max_by(|a,z|a.1.total_cmp(z.1)).unwrap();
    let mut result=vec![if *band.1/n>0.64{BANDS[band.0]}else{BANDS[3]}];
    let crest=self.crest/n;
    if crest>0.16{result.push(DENSITY[0]);}else if crest<0.033{result.push(DENSITY[1]);}result
 }
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn low_high_and_diffuse_spectral_roles_not_instrument_identity()->Result<()>{
    let mut low=vec![0.;65];low[2]=10.;let mut high=vec![0.;65];high[50]=10.;
    let mut a=Accumulator::default();a.push(&low,8192,128,&|_|Ok(()))?;
    let mut b=Accumulator::default();b.push(&high,8192,128,&|_|Ok(()))?;
    assert_eq!(a.clauses(),vec![BANDS[0],DENSITY[0]]);assert_eq!(b.clauses(),vec![BANDS[2],DENSITY[0]]);
    let mut c=Accumulator::default();c.push(&vec![1.;65],8192,128,&|_|Ok(()))?;
    assert!(c.clauses().contains(&DENSITY[1]));assert!(Accumulator::default().clauses().is_empty());Ok(())
 }
}
