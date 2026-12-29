//! Original concurrent arrangement: actual preceding independently generated
//! stems supply coarse occupied energy, not notes, audio or source material.
//! A soft role-space cost adjusts acquired logits; no branch is prohibited.
use crate::Result;
use serde_json::{json,Value};
pub(super) const POLICY:&str="asterion.sound-original-ensemble-context/1";
#[derive(Debug)]pub(super) struct Companion<'a>{row:&'a Value,energy:f64,direction:f64,bands:Option<[f64;3]>}
impl<'a> Companion<'a>{
 pub(super) fn open(q:&'a Value,section:usize)->Result<Option<Self>>{
    let Some(row)=q.get("ensembleCompanion")else{return Ok(None)};
    Self::from_row(row,section).map(Some)
 }
 pub(super) fn from_row(row:&'a Value,section:usize)->Result<Self>{
    let sha=|s:&Value|s.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)));
    let energy=row["occupiedEnergy"].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_NUMERIC: ensemble energy")?;
    let direction=row["relativeDynamics"].as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).ok_or("E_NUMERIC: ensemble dynamics")?;
    if row.as_object().is_none_or(|r|r.len()!=if row.get("bandOccupancy").is_some(){7}else{6})||row["policy"]!=POLICY||row["section"]!=section||!sha(&row["evidenceDigest"])||row["precedingStems"].as_u64().is_none_or(|v|v==0){return Err("E_INTEGRITY: original ensemble companion".into())}
    let bands=if let Some(values)=row.get("bandOccupancy"){
        let a=values.as_array().filter(|a|a.len()==3).ok_or("E_SHAPE: actual ensemble band occupancy")?;
        let mut bands=[0.;3];for(i,v)in a.iter().enumerate(){bands[i]=v.as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v)).ok_or("E_NUMERIC: actual occupied Sound band")?;}
        if (bands.iter().sum::<f64>()-1.).abs()>1e-8{return Err("E_NUMERIC: normalized ensemble band occupancy".into())}Some(bands)
    }else{None};
    Ok(Self{row,energy,direction,bands})
 }
 pub(super) fn has_bands(&self)->bool{self.bands.is_some()}
 pub(super) fn adjust(&self,options:&[&str],candidates:&[(usize,f64)])->Result<(Vec<(usize,f64)>,Option<Value>)>{
    if options.len()!=candidates.len(){return Err("E_SHAPE: ensemble goal branches".into())}
    let levels=["very quiet","quiet","moderate level","high level"];
    let dynamic=["rising dynamics","falling dynamics","steady dynamics"];
    let costs=if options==levels{
        // Energy estimates describe broad enrolled level classes; a soft cost
        // discourages multiple already loud parts without flattening the
        // acquired distribution or normalizing individual stems.
        [0.025_f64,0.12,0.35,0.7].iter().map(|r|2.*self.energy.sqrt().min(1.)*r).collect::<Vec<_>>()
    }else if options==dynamic{
        // A very strong existing rise/fall makes opposing or steady motion
        // more useful for an independently audible accompaniment.
        vec![self.direction.max(0.)*0.8,(-self.direction).max(0.)*0.8,0.]
    }else if options==crate::owned_sound_corpus::timbre_language::BANDS&&self.bands.is_some(){
        let occupancy=self.bands.unwrap();vec![occupancy[0],occupancy[1],occupancy[2],1./3.].into_iter().map(|v|1.5*v*self.energy.sqrt().min(1.)).collect()
    }else{return Ok((candidates.to_vec(),None))};
    let adjusted=candidates.iter().zip(&costs).map(|((i,v),cost)|(*i,*v-cost)).collect();
    Ok((adjusted,Some(json!({"policy":POLICY,"costs":costs,"companion":self.row,"claimsInstrumentIdentity":false}))))
 }
 pub(super) fn receipt(&self)->Value{self.row.clone()}
}
/// Same-position, already completed original ensemble stems provide only
/// coarse aggregate activity. A rising role receives a soft incentive against
/// piling on another rise; an active dense role favours complementary activity.
/// No musical events, pitch, rhythm sequence or audio are transferred.
pub(super) const MACRO_POLICY:&str="asterion.sound-original-ensemble-macro/1";
pub(super) fn macro_offset(row:&Value,origin:u64,span:u64)->Result<[f64;9]>{
    let sha=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)));
    if row.as_object().is_none_or(|o|o.len()!=8)||row["policy"]!=MACRO_POLICY||row["origin"]!=origin||row["span"]!=span||
        row["precedingStems"].as_u64().is_none_or(|v|v==0)||!sha(&row["evidenceDigest"]){
        return Err("E_INTEGRITY: exact original ensemble macro witness".into())}
    let energy=row["energy"].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_NUMERIC: original ensemble activity")?;
    let level=row["levelChange"].as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).ok_or("E_NUMERIC: original ensemble level change")?;
    let accent=row["accentChange"].as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).ok_or("E_NUMERIC: original ensemble accent change")?;
    // Relative contrast controls the direction; absolute audibility keeps a
    // nearly silent fluctuation from dominating the independent learned logits.
    // The enrolled quiet-to-moderate RMS boundary supplies the scale.
    let weight=(energy.sqrt()/0.2).clamp(0.,1.);
    Ok(std::array::from_fn(|i|{
        let level_axis=(i/3)as f64-1.;let accent_axis=(i%3)as f64-1.;
        -std::f64::consts::LN_2*weight*(level*level_axis+accent*accent_axis)
    }))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn actual_companion_changes_only_soft_concurrent_level_and_direction()->Result<()>{
    let q=json!({"ensembleCompanion":{"policy":POLICY,"section":2,"occupiedEnergy":0.64,"relativeDynamics":0.8,"evidenceDigest":"a".repeat(64),"precedingStems":2}});
    let companion=Companion::open(&q,2)?.unwrap();let logits=vec![(0,0.),(1,0.),(2,0.),(3,0.)];
    let (adjusted,proof)=companion.adjust(&["very quiet","quiet","moderate level","high level"],&logits)?;
    assert!(adjusted[3].1<adjusted[0].1&&adjusted.iter().all(|p|p.1.is_finite()));assert!(proof.is_some());
    let (direction,_)=companion.adjust(&["rising dynamics","falling dynamics","steady dynamics"],&logits[..3])?;assert!(direction[0].1<direction[1].1);
    assert!(Companion::open(&q,3).is_err());let (other,proof)=companion.adjust(&["a","b","c","d"],&logits)?;assert_eq!(other,logits);assert!(proof.is_none());Ok(())
 }
 #[test]fn macro_interdependence_is_relative_and_abstains_for_silence()->Result<()>{
    let mut row=json!({"policy":MACRO_POLICY,"origin":2400,"span":1200,"precedingStems":2,
        "energy":0.04,"levelChange":0.8,"accentChange":0.6,"evidenceDigest":"a".repeat(64)});
    let costs=macro_offset(&row,2400,1200)?;
    assert!(costs[0]>costs[4]&&costs[4]>costs[8]);
    assert!(macro_offset(&row,2401,1200).is_err());
    row["energy"]=json!(0.);assert_eq!(macro_offset(&row,2400,1200)?,[0.;9]);
    row["energy"]=json!(0.04);row["levelChange"]=json!(-0.8);
    assert!(macro_offset(&row,2400,1200)?[6]>macro_offset(&row,2400,1200)?[0]);
    Ok(())
 }

}
