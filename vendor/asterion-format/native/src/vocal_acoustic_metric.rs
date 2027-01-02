//! Fit-only regularized within-class acoustic covariance. Correlated time
//! and cepstral features are not independent votes. No evaluation labels or
//! target text enter the learned metric.
use crate::Result;
use serde_json::{json,Value};
use std::collections::BTreeMap;

pub(super) const D:usize=36;
pub(super) type Feature=[f64;D];
pub(super) const POLICY:&str="asterion.voice-within-class-acoustic-covariance/1";
#[derive(Clone)]pub(super) struct Metric{shrinkage:f64,lower:Vec<f64>}
fn index(row:usize,col:usize)->usize{row*(row+1)/2+col}
impl Metric{
    pub(super) fn fit(rows:&[(u64,Feature)],scale:&Feature,shrinkage:f64,charge:&mut dyn FnMut(u64)->Result<()>)->Result<Self>{
        if rows.is_empty()||!(0.0..=1.0).contains(&shrinkage)||shrinkage==0.||scale.iter().any(|v|!v.is_finite()||*v<=0.){return Err("E_MODEL: positive regularized acoustic covariance".into());}
        let mut means=BTreeMap::<u64,(usize,Feature)>::new();
        for (id,x) in rows{charge(D as u64*4)?;let (n,mean)=means.entry(*id).or_insert((0,[0.;D]));*n+=1;
            for i in 0..D{mean[i]+=(x[i]/scale[i]-mean[i])/ *n as f64;}}
        let classes=means.len();if classes<2{return Err("E_EVIDENCE: independently observed acoustic classes".into());}
        let mut covariance=vec![0.;D*(D+1)/2];
        for (id,x) in rows{let(n,mean)=&means[id];let weight=1./(*n as f64*classes as f64);
            let z:Feature=std::array::from_fn(|i|x[i]/scale[i]-mean[i]);charge(D as u64*(D as u64+1)*3)?;
            for i in 0..D{for j in 0..=i{covariance[index(i,j)]+=z[i]*z[j]*weight;}}}
        let mut lower=vec![0.;covariance.len()];
        for i in 0..D{for j in 0..=i{
            charge((j as u64+1)*8)?;
            let mut v=(1.-shrinkage)*covariance[index(i,j)]+if i==j{shrinkage}else{0.};
            for k in 0..j{v-=lower[index(i,k)]*lower[index(j,k)];}
            if i==j{if !v.is_finite()||v<=0.{return Err("E_NUMERIC: positive-definite acoustic covariance".into());}lower[index(i,j)]=libm::sqrt(v);}
            else{lower[index(i,j)]=v/lower[index(j,j)];}
        }}
        Ok(Self{shrinkage,lower})
    }
    pub(super) fn apply(&self,x:&Feature,scale:&Feature,charge:&mut dyn FnMut(u64)->Result<()>)->Result<Feature>{
        let mut result=[0.;D];for i in 0..D{charge((i as u64+1)*6)?;let mut v=x[i]/scale[i];
            for j in 0..i{v-=self.lower[index(i,j)]*result[j];}v/=self.lower[index(i,i)];if !v.is_finite(){return Err("E_NUMERIC: finite decorrelated acoustic features".into());}result[i]=v;}
        Ok(result)
    }
    pub(super) fn value(&self)->Value{json!({"policy":POLICY,"shrinkage":self.shrinkage,"featureWidth":D,"lower":self.lower})}
    pub(super) fn read(value:&Value)->Result<Self>{
        if value["policy"]!=POLICY||value["featureWidth"]!=D{return Err("E_MODEL: acquired acoustic metric policy".into());}
        let shrinkage=value["shrinkage"].as_f64().filter(|v|*v>0.&&*v<=1.).ok_or("E_MODEL: covariance regularization")?;
        let lower=value["lower"].as_array().filter(|a|a.len()==D*(D+1)/2).ok_or("E_SHAPE: acoustic covariance lower factor")?.iter()
            .map(|v|v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: finite metric factor".into())).collect::<Result<Vec<_>>>()?;
        if (0..D).any(|i|lower[index(i,i)]<=0.){return Err("E_NUMERIC: positive acoustic metric diagonal".into());}
        Ok(Self{shrinkage,lower})
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn learned_covariance_downweights_repeated_within_class_variation_and_reopens(){
        let rows=(0..60).map(|i|{let class=1+(i%3)as u64;let nuisance=(i/3)as f64*0.1;let mut x=[0.;D];x[0]=nuisance;x[1]=nuisance;x[2]=class as f64*0.5;(class,x)}).collect::<Vec<_>>();
        let scale=[1.;D];let m=Metric::fit(&rows,&scale,0.25,&mut |_|Ok(())).unwrap();let restored=Metric::read(&m.value()).unwrap();
        let mut x=[0.;D];x[0]=1.;x[1]=1.;let a=m.apply(&x,&scale,&mut |_|Ok(())).unwrap();let mut z=[0.;D];z[2]=1.;let b=m.apply(&z,&scale,&mut |_|Ok(())).unwrap();
        assert!(a.iter().map(|x|x*x).sum::<f64>()<2.*b.iter().map(|x|x*x).sum::<f64>());
        assert_eq!(a,restored.apply(&x,&scale,&mut |_|Ok(())).unwrap());assert!(Metric::fit(&rows,&scale,0.,&mut |_|Ok(())).is_err());
    }
}
