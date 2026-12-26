//! One actual whole-raster CDF shared by the acquired K04 Tone law. Host
//! observed the exact preceding winner's bytes; native verifies the extent,
//! counts, receipt and selected signed style identity, not hidden RGB.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
const SCHEMA:&str="asterion.artwork-style-rank-frame/1";
fn sha(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))).ok_or_else(||"E_INTEGRITY: Artwork style rank digest".into())}
#[derive(Clone)]pub(crate) struct GlobalToneRanks{pub(crate) ranks:[[f64;256];3],receipt:Value}
impl GlobalToneRanks{
    pub(crate) fn parse(raw:&Value,rules:&Value,b:&mut Budget<'_>)->Result<Self>{
        if raw["schema"]!=SCHEMA{return Err("E_TYPE: actual Artwork style rank frame".into());}
        let style=rules.as_array().ok_or("E_TYPE: actual selected Artwork rules")?.iter().filter(|r|r["profile"]=="K04"&&r["model"]["kind"]=="Tone"&&r["strength"].as_f64().is_some_and(|v|v>0.)).collect::<Vec<_>>();
        if style.len()!=1||raw["style"].as_object().is_none_or(|v|v.len()!=4){return Err("E_SCOPE: one actual selected K04 Tone law for global Artwork rank".into());}
        for key in ["namespace","revision","sha256","manifestChunk"]{if raw["style"][key].as_str().is_none_or(str::is_empty)||raw["style"][key]!=style[0][key]{return Err("E_INTEGRITY: global Artwork style selection differs from actual acquired rule".into());}}
        for key in ["revision","sha256","manifestChunk"]{let _=sha(&raw["style"][key])?;}
        let w=raw["width"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Artwork style parent width")?;
        let h=raw["height"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Artwork style parent height")?;
        let area=w.checked_mul(h).ok_or("E_LIMIT: Artwork style parent area")?;
        let visible=raw["visible"].as_u64().filter(|v|*v>0&&*v<=area).ok_or("E_SHAPE: Artwork style visible count")?;
        let parent=sha(&raw["parentRasterSha256"])?;let expected=sha(&raw["histogramSha256"])?;
        let counts=raw["counts"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: global Artwork colour channels")?;
        let mut hash=Sha256::new();hash.update(SCHEMA);hash.update([0]);for v in [w,h,visible]{hash.update(v.to_le_bytes());}hash.update(parent);
        let mut ranks=[[0.;256];3];
        for (c,row)in counts.iter().enumerate(){
            let row=row.as_array().filter(|v|v.len()==256).ok_or("E_SHAPE: global Artwork colour bins")?;
            let mut prefix=0u64;for(i,raw)in row.iter().enumerate(){b.charge(1,0)?;
                let n=raw.as_u64().ok_or("E_TYPE: Artwork style colour count")?;
                hash.update(n.to_le_bytes());let total=prefix.checked_add(n).filter(|v|*v<=visible).ok_or("E_INTEGRITY: Artwork style count exceeds source coverage")?;
                ranks[c][i]=(prefix as f64+n as f64*0.5)/visible as f64;prefix=total;
            }
            if prefix!=visible{return Err("E_INTEGRITY: incomplete global Artwork colour count".into());}
        }
        if format!("{:x}",hash.finalize())!=expected{return Err("E_INTEGRITY: global Artwork style histogram changed".into());}
        Ok(Self{ranks,receipt:json!({"schema":SCHEMA,"parentRasterSha256":parent,"histogramSha256":expected,"style":raw["style"],
            "sourceRankFrame":"whole-previous-winner","hostObservedParent":true,"globalToneApplied":true,"width":w,"height":h,"visible":visible,"qualityAccepted":false})})
    }
    pub(crate) fn receipt(&self)->Value{self.receipt.clone()}
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn fixture()->(Value,Value){
        let style=json!({"namespace":"asterion:K04/example","revision":"aa".repeat(32),"sha256":"bb".repeat(32),"manifestChunk":"cc".repeat(32)});
        let mut rule=style.clone();rule["profile"]=json!("K04");rule["strength"]=json!(1.);rule["model"]=json!({"kind":"Tone","quantiles":[[0.,0.,0.],[0.2,0.2,0.2],[0.5,0.5,0.5],[0.8,0.8,0.8],[1.,1.,1.]]});
        let mut counts=[[0u64;256];3];for c in 0..3{for v in [[0,128,255],[64,128,255],[128,128,255]][c]{counts[c][v]+=1;}}
        let counts=counts.iter().map(|r|r.to_vec()).collect::<Vec<_>>();
        (json!({"schema":SCHEMA,"width":2,"height":2,"parentRasterSha256":"7ef1b81b3425e75650385cbbb7d2d21f2eda160c8a64b7028b42e60cf4168830","visible":3,
            "histogramSha256":"1deba4861195098017545a02ff0a15cf3c5518efc67045896546ca861efd9a9f","counts":counts,"style":style}),json!([rule]))
    }
    #[test]fn same_learned_sample_gets_same_style_across_actual_context_tiles()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let(frame,rules)=fixture();let ranks=GlobalToneRanks::parse(&frame,&rules,&mut b)?;
        let make=|neighbors:f64|json!({"shape":[1,4,1,3],"values":[0.,neighbors,1.,0.,neighbors,1.,0.,neighbors,1.,1.,1.,-1.]});
        let a=make(-1.);let z=make(1.);
        let old_a=super::super::apply_in_frame(a.clone(),&rules,false,&mut b)?;let old_z=super::super::apply_in_frame(z.clone(),&rules,false,&mut b)?;
        assert_ne!(old_a["values"][0],old_z["values"][0]);
        let a=super::super::apply_in_artwork_frame(a,&rules,false,Some(&ranks),&mut b)?;
        let z=super::super::apply_in_artwork_frame(z,&rules,false,Some(&ranks),&mut b)?;
        for c in 0..3{assert_eq!(a["values"][c*3],z["values"][c*3]);assert_eq!(a["values"][c*3+2],1.);}
        assert_eq!(a["values"][11],-1.);assert_eq!(ranks.receipt()["globalToneApplied"],true);
        let mut tampered=frame.clone();tampered["counts"][0][0]=json!(2);assert!(GlobalToneRanks::parse(&tampered,&rules,&mut b).is_err());
        let mut other=rules.clone();other[0]["revision"]=json!("dd".repeat(32));assert!(GlobalToneRanks::parse(&frame,&other,&mut b).is_err());
        Ok(())
    }
}
