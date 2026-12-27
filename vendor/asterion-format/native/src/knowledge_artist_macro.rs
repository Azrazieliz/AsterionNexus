//! K05 conditional macro-arrangement accent relation, independent of exact
//! performance timing or melody. Every source is authenticated by the existing
//! roster; only nine transition counts and a withheld-pair-verified log prior
//! persist. The current E05 learned forecast still supplies actual logits.
use super::{Result,Value,json};
pub(crate) const POLICY:&str="asterion.artist-macro-accent-relation/1";
pub(crate) type Counts=[u64;9];
pub(super) struct Survey{
    span:usize,cell:usize,at:usize,used:usize,power:f64,total:f64,last:Option<f64>,
    rises:usize,pairs:usize,previous:Option<(f64,f64)>,counts:Counts,
}
impl Survey{
    pub(super) fn new(rate:u32)->Self{
        Self{span:rate as usize*3/5,cell:(rate as usize/50).max(1),at:0,used:0,power:0.,total:0.,last:None,rises:0,pairs:0,previous:None,counts:[0;9]}
    }
    pub(super) fn add(&mut self,power:f64){
        self.power+=power;self.total+=power;self.at+=1;self.used+=1;
        if self.used==self.cell||self.at==self.span{
            let rms=(self.power/self.used as f64).sqrt();
            if let Some(last)=self.last{
                if rms+last>1e-8&&(rms-last)/(rms+last)>0.20{self.rises+=1;}
                self.pairs+=1;
            }
            self.last=Some(rms);self.used=0;self.power=0.;
        }
        if self.at==self.span{
            let current=((self.total/self.span as f64).sqrt(),self.rises as f64/self.pairs.max(1)as f64);
            if let Some(prior)=self.previous{
                let category=crate::owned_sound_corpus::future_plan::macro_category(prior,current);
                self.counts[(category as u8-b'a')as usize]+=1;
            }
            self.previous=Some(current);self.at=0;self.used=0;self.total=0.;self.power=0.;self.last=None;self.rises=0;self.pairs=0;
        }
    }
    pub(super) fn counts(&self)->Counts{self.counts}
}
fn row(counts:Counts,i:usize)->Option<f64>{
    let start=i/3*3;let total=counts[start..start+3].iter().sum::<u64>();
    // Six independent macro transitions supply only a coarse relationship.
    if total<6{return None}
    Some(libm::log((counts[i]as f64+0.5)/(total as f64+1.5)))
}
fn previous(model:&Value)->Result<Option<[f64;9]>>{
    if model.get("macroAccentPolicy").is_none(){return Ok(None)}
    if model["macroAccentPolicy"]!=POLICY{return Err("E_TYPE: K05 macro accent relation".into())}
    let values=model["macroAccentLogPrior"].as_array().filter(|v|v.len()==9).ok_or("E_SHAPE: nine K05 transition categories")?;
    let mut result=[0.;9];for i in 0..9{result[i]=values[i].as_f64().filter(|v|v.is_finite()&&v.abs()<=std::f64::consts::LN_2+1e-9).ok_or("E_RANGE: macro accent prior")?;}
    Ok(Some(result))
}
pub(crate) fn fit(rows:&[Counts],prior:&Value,model:&mut Value,report:&mut Value)->Result<()>{
    let inherited=previous(prior)?;let mut selected=inherited.unwrap_or([0.;9]);
    if rows.len()>=6&&rows.len()%2==0{
        let pairs=rows.chunks_exact(2).collect::<Vec<_>>();let mut accepted=Vec::new();
        for k in 0..9{
            let Some(mut shifts)=pairs.iter().map(|p|row(p[1],k).zip(row(p[0],k)).map(|(a,z)|a-z)).collect::<Option<Vec<_>>>()else{continue};
            let held=shifts.pop().unwrap();
            let lo=shifts.iter().copied().fold(f64::INFINITY,f64::min);let hi=shifts.iter().copied().fold(f64::NEG_INFINITY,f64::max);
            if !(lo>0.05&&held>0.05||hi< -0.05&&held< -0.05)||hi-lo>std::f64::consts::LN_2{continue}
            shifts.sort_by(f64::total_cmp);
            let candidate=(0.5*(shifts[shifts.len()/2]+shifts[(shifts.len()-1)/2])).clamp(-std::f64::consts::LN_2,std::f64::consts::LN_2);
            let old=(held-selected[k]).abs();let new=(held-candidate).abs();
            if new+1e-6<old{
                selected[k]=candidate;accepted.push(json!({"category":(b'a'+k as u8)as char,"withheldLogDifference":held,"oldError":old,"newError":new}));
            }
        }
        if !accepted.is_empty(){report["macroAccentRelation"]=json!({"policy":POLICY,"actualOriginalTransitionCounts":rows,"independentTeachingPairs":pairs.len()-1,"improvedCoordinates":accepted,"musicalQualityAccepted":false});}
    }
    if selected.iter().any(|x|*x!=0.){
        model["macroAccentPolicy"]=json!(POLICY);model["macroAccentLogPrior"]=json!(selected);
    }
    Ok(())
}
pub(crate) fn prior(knowledge:&Value)->Result<Option<([f64;9],f64)>>{
    let Some(row)=knowledge.as_array().and_then(|a|a.first())else{return Ok(None)};
    let Some(shift)=previous(&row["model"])?else{return Ok(None)};
    let strength=row["strength"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_RANGE: K05 macro accent strength")?;
    Ok((strength!=0.).then_some((shift,strength)))
}
pub(crate) fn choose(rows:&[(char,f64)],reference:Option<char>,knowledge:&Value)->Result<Option<(char,f64,f64)>>{
    let Some((shift,strength))=prior(knowledge)?else{return Ok(None)};
    let (best,_)=crate::owned_sound_corpus::future_plan::choose(rows)?;
    let top=rows[(best as u8-b'a')as usize].1;
    let total=rows.iter().map(|(_,v)|libm::exp(v-top)).sum::<f64>();
    let adjusted=rows.iter().enumerate().map(|(i,(c,v))|(*c,*v+strength*shift[i])).collect::<Vec<_>>();
    let (selected,_)=if let Some(reference)=reference{crate::owned_sound_corpus::macro_reprise::choose(&adjusted,reference)?}
        else{crate::owned_sound_corpus::future_plan::choose(&adjusted)?};
    let i=(selected as u8-b'a')as usize;
    let support=libm::exp(rows[i].1-top)/total;
    if support<=0.||!support.is_finite(){return Ok(None)}
    Ok(Some((selected,support,strength*shift[i])))
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn streamed_actual_transitions_equal_existing_macro_teacher()->Result<()>{
        let rate=8000;let span=rate*3/5;let frames=span*6;
        // Original generic nonmusical rising/falling amplitude fixture.
        let data=(0..frames).map(|i|{
            let section=i/span;
            let amplitude=if section%2==0{0.1}else{0.5};
            (amplitude*if (i/(rate/50))%(section+2)==0{1.0}else{0.2})as f32
        }).collect::<Vec<_>>();
        let mut survey=Survey::new(rate as u32);
        for &x in &data{survey.add((x as f64).powi(2));}
        let valid=vec![1.;frames];let mut counts=[0u64;9];
        for origin in (span..frames).step_by(span){
            let label=crate::owned_sound_corpus::future_plan::macro_observed(&data,&valid,1,frames,origin,rate as u64,&|_|Ok(()))?.unwrap();
            counts[(label as u8-b'a')as usize]+=1;
        }
        assert_eq!(counts,survey.counts());Ok(())
    }
    #[test]fn only_independently_supported_accent_prior_can_change_actual_selection()->Result<()>{
        let base=[12,12,12,0,0,0,0,0,0];
        let shifted=[24,6,6,0,0,0,0,0,0];
        let mut model=json!({});let mut report=json!({});
        fit(&[base,shifted,base,shifted,base,shifted],&json!({}),&mut model,&mut report)?;
        assert!(model["macroAccentLogPrior"][0].as_f64().unwrap()>0.);
        let knowledge=json!([{"model":model,"strength":1.}]);
        let rows=(b'a'..=b'i').map(|c|(c as char,if c==b'b'{0.1}else if c==b'a'{0.}else{-3.})).collect::<Vec<_>>();
        let chosen=choose(&rows,None,&knowledge)?.unwrap();
        assert_eq!(chosen.0,'a');
        assert!(chosen.1<crate::owned_sound_corpus::future_plan::choose(&rows)?.1);
        Ok(())
    }
}
