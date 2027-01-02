//! Learns additional high-reliability acoustic decisions only where two
//! independently fitted distance geometries agree. No phone/classes are
//! named here. Calibration controls all additions, held evidence can reject
//! the complete proposed extension, and the previous acceptance law remains.
use crate::Result;
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
pub(super) const POLICY:&str="asterion.voice-acoustic-calibrated-agreement-coverage/1";
#[derive(Clone,Copy)]pub(super) struct Observation{pub phone:u64,pub margin:f64,pub agrees:bool,pub correct:bool}
#[derive(Clone)]pub(super) struct Coverage{rules:BTreeMap<u64,f64>}
fn lower(correct:usize,accepted:usize)->f64{
    if accepted==0{return 0.}let n=accepted as f64;let p=correct as f64/n;let z=1.6448536269514722;let zz=z*z;
    ((p+zz/(2.*n)-z*libm::sqrt((p*(1.-p)+zz/(4.*n))/n))/(1.+zz/n)).clamp(0.,1.)
}
impl Coverage{
    pub(super) fn fit(groups:&[Vec<Observation>],base:f64,precision:f64,charge:&mut dyn FnMut(u64)->Result<()>)->Result<Option<Self>>{
        if groups.len()<2||!base.is_finite()||base<=0.||!(0.5..=1.).contains(&precision){return Ok(None);}
        let labels:BTreeSet<_>=groups.iter().flatten().map(|r|r.phone).collect();let mut proposals=Vec::new();
        for phone in labels{
            let mut rows=Vec::new();for(i,group)in groups.iter().enumerate(){for row in group{charge(12)?;if row.phone==phone&&row.agrees&&row.margin<base&&row.margin>0.{rows.push((row.margin,row.correct,i));}}}
            rows.sort_by(|a,z|z.0.total_cmp(&a.0));let mut count=vec![0usize;groups.len()];let mut correct=count.clone();let mut at=0;let mut best=None;
            while at<rows.len(){let t=rows[at].0;while at<rows.len()&&rows[at].0==t{let(_,ok,i)=rows[at];count[i]+=1;correct[i]+=usize::from(ok);at+=1;charge(8)?;}
                charge(groups.len()as u64*24)?;let n=count.iter().sum::<usize>();let c=correct.iter().sum::<usize>();
                // Every independent calibration cohort contributes actual
                // observations; the aggregate uses the requested Wilson bound.
                if lower(c,n)>=precision&&count.iter().zip(&correct).all(|(&n,&c)|n>0&&c as f64/n as f64>=precision){best=Some((t,c));}
            }
            if let Some((threshold,correct))=best{proposals.push((phone,threshold,correct));}
        }
        proposals.sort_by(|a,z|z.2.cmp(&a.2).then(a.0.cmp(&z.0)));
        let mut rules=BTreeMap::new();for(phone,threshold,_)in proposals{
            rules.insert(phone,threshold);let mut valid=true;
            for group in groups{let(mut n,mut c)=(0,0);for row in group{charge(16)?;
                if row.margin>=base||(row.agrees&&rules.get(&row.phone).is_some_and(|t|row.margin>=*t)){n+=1;c+=usize::from(row.correct);}}
                valid&=lower(c,n)>=precision;}
            if !valid{rules.remove(&phone);}
        }
        Ok((!rules.is_empty()).then_some(Self{rules}))
    }
    pub(super) fn accepts(&self,phone:u64,margin:f64,agrees:bool)->bool{agrees&&self.rules.get(&phone).is_some_and(|t|margin>=*t)}
    pub(super) fn needs_agreement(&self,phone:u64,margin:f64)->bool{self.rules.get(&phone).is_some_and(|t|margin>=*t)}
    pub(super) fn value(&self)->Value{json!({"policy":POLICY,"rules":self.rules.iter().map(|(phone,margin)|json!({"phone":phone,"minimumMargin":margin})).collect::<Vec<_>>(),"requiresBlindGeometryAgreement":true,"preservesPreviouslyAcceptedRegions":true})}
    pub(super) fn read(v:&Value,base:f64)->Result<Self>{
        if v["policy"]!=POLICY||v["requiresBlindGeometryAgreement"]!=true||v["preservesPreviouslyAcceptedRegions"]!=true{return Err("E_EVIDENCE: exact calibrated acoustic coverage agreement policy".into());}
        let mut rules=BTreeMap::new();for row in v["rules"].as_array().ok_or("E_TYPE: calibrated acoustic coverage rules")?{
            let id=row["phone"].as_u64().filter(|x|*x>0).ok_or("E_MODEL: observed acoustic class")?;
            let margin=row["minimumMargin"].as_f64().filter(|x|x.is_finite()&&*x>0.&&*x<base).ok_or("E_MODEL: calibrated acoustic class margin")?;
            if rules.insert(id,margin).is_some(){return Err("E_EVIDENCE: duplicate calibrated acoustic class".into())}
        }
        if rules.is_empty(){return Err("E_EVIDENCE: no learned acoustic coverage rule".into())}Ok(Self{rules})
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn calibration_requires_agreement_and_rejects_bad_cohort_without_losing_old_acceptances(){
        let group=|bad:bool|{let mut rows=vec![Observation{phone:1,margin:0.9,agrees:true,correct:true};40];rows.extend(vec![Observation{phone:9,margin:0.3,agrees:true,correct:true};24]);
            rows.extend(vec![Observation{phone:8,margin:0.3,agrees:!bad,correct:!bad};24]);rows};
        let value=Coverage::fit(&[group(false),group(true)],0.8,0.9,&mut |_|Ok(())).unwrap().unwrap();
        assert!(value.accepts(9,0.3,true));assert!(!value.accepts(9,0.4,false));assert!(!value.accepts(8,0.4,true));
        let reopened=Coverage::read(&value.value(),0.8).unwrap();assert_eq!(reopened.value(),value.value());
    }
}
