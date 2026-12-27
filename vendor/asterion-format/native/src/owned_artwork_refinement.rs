//! Teach the acquired source-conditioned field the same coarse-parent refinement
//! it actually performs at production time. Only original, observed source
//! pixels are supervision. No invented improved artwork or semantic labels.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use sha2::{Digest,Sha256};

pub(crate) const POLICY:&str="exact-same-original-coarse-parent/1";
pub(crate) const VALIDITY:&str="refinement_original_valid";
const WEIGHT:f64=1.;
#[derive(Clone,Copy,Default)]struct Cell{premultiplied:[f64;3],alpha:f64,count:usize}
fn linear(v:f64)->f64{if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}}
fn srgb(v:f64)->f64{let v=v.clamp(0.,1.);if v<=0.0031308{12.92*v}else{1.055*libm::pow(v,1./2.4)-0.055}}
fn center(p:usize,f:usize,n:usize)->(usize,usize,f64){let a=((p as f64+0.5)/f as f64-0.5).clamp(0.,n as f64-1.);let i=a.floor()as usize;(i,(i+1).min(n-1),a-i as f64)}

pub(crate) struct Coarse{pub source:Tensor,pub protected:Tensor,pub observation:Value}
/// Every ordinary visit selects a source-grounded variant. Keep the existing
/// region-reconstruction task, rather than replacing it with one new task.
pub(crate) fn select(seed:&Value)->Result<Option<usize>>{
    let digest=Sha256::digest(serde_json::to_vec(seed)?);
    Ok(match digest[0]%3{0=>None,1=>Some(2),_=>Some(4)})
}
/// Actual coarse input only; the true source endpoint remains independent.
/// Premultiplied-linear RGB averages and alpha coverage correspond to the
/// progressive raster projection. Padding never contributes to its neighbors.
pub(crate) fn coarse(media:&Tensor,valid:&Tensor,mask:&[f32],factor:usize,hash:&str,seed:&Value,b:&mut Budget<'_>)->Result<Coarse>{
    let [1,c,h,w]=media.shape.as_slice()else{return Err("E_SHAPE: coarse Artwork original".into())};let(c,h,w)=(*c,*h,*w);
    if !matches!(c,3|4)||valid.shape!=media.shape||media.values.len()!=mask.len()||factor<2||!(hash.len()==64&&hash.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))){return Err("E_EVIDENCE: exact coarse Artwork original and support".into());}
    let area=h.checked_mul(w).ok_or("E_LIMIT: coarse Artwork area")?;
    if valid.values.len()!=media.values.len()||media.values.len()!=c.checked_mul(area).ok_or("E_LIMIT: coarse Artwork extent")?||
        media.values.iter().any(|v|!v.is_finite()||!(-1.0..=1.0).contains(v))||valid.values.iter().any(|v|*v!=0.&&*v!=1.)||
        mask.iter().zip(&valid.values).any(|(m,v)|!m.is_finite()||*m<0.||m>v){return Err("E_SHAPE: coarse Artwork original extent".into());}
    let mut right=0;let mut bottom=0;let(mut left,mut top)=(w,h);
    let mut observed=0usize;
    for y in 0..h{b.check()?;for x in 0..w{let p=y*w+x;
        if valid.values[p]>0.{left=left.min(x);top=top.min(y);right=right.max(x+1);bottom=bottom.max(y+1);observed+=1;}
    }}
    if observed==0{return Err("E_EVIDENCE: no coarse Artwork source observation".into());}
    let (vh,vw)=(bottom-top,right-left);let(lh,lw)=(vh.div_ceil(factor),vw.div_ceil(factor));
    let cells=lh.checked_mul(lw).ok_or("E_LIMIT: coarse Artwork cells")?;
    let needed=(media.values.len()as u64).checked_mul(8).and_then(|v|v.checked_add((cells as u64).checked_mul(std::mem::size_of::<Cell>()as u64)?)).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: coarse Artwork workspace")?;
    if needed>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact coarse Artwork source workspace".into());}
    b.charge((media.values.len()as u64).checked_mul(80).ok_or("E_LIMIT: coarse Artwork projection work")?,0)?;
    let mut low=vec![Cell::default();cells];
    for y in top..bottom{b.check()?;for x in left..right{
        let at=y*w+x;if valid.values[at]==0.{continue;}
        let cell=&mut low[((y-top)/factor)*lw+(x-left)/factor];
        let alpha=if c==4{(f64::from(media.values[3*area+at])+1.)*0.5}else{1.};
        cell.count+=1;cell.alpha+=alpha;
        // Hidden RGB is not a colour observation. Premultiplication excludes
        // it, without changing actual original endpoint values or validity.
        if alpha>0.{for k in 0..3{cell.premultiplied[k]+=linear((f64::from(media.values[k*area+at])+1.)*0.5)*alpha;}}
    }}
    for cell in &mut low{if cell.count>0{let n=cell.count as f64;cell.alpha/=n;for v in &mut cell.premultiplied{*v/=n;}}}
    let mut source=media.clone();let mut protected=vec![0f32;media.values.len()];let mut changed=0usize;let mut exact=0usize;
    for y in top..bottom{b.check()?;let(y0,y1,dy)=center(y-top,factor,lh);for x in left..right{
        let at=y*w+x;if valid.values[at]==0.{continue;}let(x0,x1,dx)=center(x-left,factor,lw);
        let taps=[(&low[y0*lw+x0],(1.-dx)*(1.-dy)),(&low[y0*lw+x1],dx*(1.-dy)),(&low[y1*lw+x0],(1.-dx)*dy),(&low[y1*lw+x1],dx*dy)];
        let mass=taps.iter().filter(|(cell,_)|cell.count>0).map(|(_,weight)|weight).sum::<f64>();
        if mass<=0.{return Err("E_INTEGRITY: observed coarse Artwork pixel intersects no original support".into());}
        let alpha=taps.iter().filter(|(cell,_)|cell.count>0).map(|(cell,weight)|cell.alpha*weight).sum::<f64>()/mass;
        let mut differs=false;
        for k in 0..c{let i=k*area+at;
            let unit=if k==3{alpha}else if alpha>0.{srgb(taps.iter().filter(|(cell,_)|cell.count>0).map(|(cell,weight)|cell.premultiplied[k]*weight).sum::<f64>()/(mass*alpha))}else{0.};
            // Exactly the stored f32 source grid; retain protected validity
            // only when this conditioning code actually equals the original.
            let value=(unit.clamp(0.,1.)*2.-1.)as f32;source.values[i]=value;
            if mask[i]>0.{if source.values[i]==media.values[i]{protected[i]=mask[i];exact+=1;}else{differs=true;}}
        }
        if differs{changed+=1;}
    }}
    // Existing positive-support protected endpoint remains an actual exact
    // original loss, even on continuous RGB where every coarse code changes.
    // Retain a disclosed single observed source pixel only in that case.
    let mut anchor=None;
    if exact==0{
        let d=Sha256::digest(serde_json::to_vec(seed)?);let offset=u64::from_le_bytes(d[..8].try_into()?)as usize%area;
        let at=(0..area).map(|i|(offset+i)%area).find(|&at|(0..c).any(|k|mask[k*area+at]>0.)).ok_or("E_EVIDENCE: coarse Artwork endpoint has no observed code")?;
        for k in 0..c{let i=k*area+at;source.values[i]=media.values[i];if mask[i]>0.{protected[i]=mask[i];exact+=1;}}
        anchor=Some([at%w,at/w]);changed=changed.saturating_sub(1);
    }
    let observation=json!({"schema":"asterion.artwork-same-original-coarse-parent/1","originalSha256":hash,"factor":factor,
        "coarseExtent":[lw,lh],"observedExtent":[left,top,vw,vh],"observedPixels":observed,"changedVisiblePixels":changed,
        "protectedCodes":exact,"exactAnchor":anchor,"normalizedCenter":[(left as f64+vw as f64/2.)/w as f64,(top as f64+vh as f64/2.)/h as f64],
        "normalizedExtent":[vw as f64/w as f64,vh as f64/h as f64],"targetIsOriginal":true,"claimsObservedEdit":false,"paddingIsObserved":false});
    Ok(Coarse{source,protected:Tensor::new(media.shape.clone(),protected)?,observation})
}
fn objective()->Value{json!({"kind":"l1","output":"protected_endpoint","target":"media","validity":VALIDITY,"weight":WEIGHT})}
pub(crate) fn verify_objective(stage:&Value,detail:bool)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: actual Artwork refinement objectives")?;
    let mut expected=objective();expected["target"]=json!("/media");expected["validity"]=json!(format!("/{VALIDITY}"));
    if rows.iter().filter(|r|r["validity"]==expected["validity"]&&!(detail&&super::flow_detail::is_port(&r["output"]))).count()!=1||!rows.contains(&expected){return Err("E_MODEL: actual full original Artwork refinement endpoint objective".into());}Ok(())
}
/// Exact source-only teacher extension. All parameter slots and every graph
/// body remain unchanged; ordinary signed producer/optimizer identity stays.
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let arch=&old["architecture"];
    if !matches!(arch["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let policy=&arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"];
    if policy["regions"]!=true||policy.get("refinementSource").is_some(){return Ok(None);}
    let stage=old["acquisition"]["stages"].as_array().and_then(|rows|rows.iter().find(|r|r["entry"]=="native-conditioning")).ok_or("E_MODEL: actual native Artwork conditioning stage")?;
    let graph=&arch["programs"]["native-conditioning"];
    if graph["outputs"]["protected_endpoint"].as_str().is_none()||stage["objectives"].as_array().is_none_or(|rows|!rows.iter().any(|r|r["kind"]=="l1"&&r["output"]=="protected_endpoint"&&r["target"]=="media"&&r["validity"]=="protected")||rows.iter().any(|r|r["validity"]==VALIDITY)){
        return Err("E_MODEL: retained protected actual Artwork endpoint supervision".into());
    }
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact Artwork refinement curriculum metadata".into());}
    let mut next=old.clone();next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["refinementSource"]=json!(POLICY);
    let stage=next["acquisition"]["stages"].as_array_mut().unwrap().iter_mut().find(|r|r["entry"]=="native-conditioning").unwrap();
    stage["objectives"].as_array_mut().unwrap().push(objective());Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct(old,b)?.ok_or("E_INCOMPATIBLE: no new actual Artwork refinement source curriculum")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: Artwork refinement teacher changed unrelated topology, prior objective or optimizer".into());}Ok(BTreeSet::new())
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    #[test]fn actual_image_source_extension_does_not_change_serving_or_optimizer()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        for profile in ["E01","E02"]{
            let mut original=super::super::growth::seed_fixture(profile)?;
            original["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",profile.to_lowercase()),"regions":true,"contours":profile=="E01"});
            let next=construct(&original,&mut b)?.ok_or("E_FIXTURE: actual refinement source")?;
            assert!(exact_successor(&original,&next,&mut b)?.is_empty());
            assert_eq!(original["architecture"]["parameters"],next["architecture"]["parameters"]);
            assert_eq!(original["architecture"]["programs"],next["architecture"]["programs"]);
            assert_eq!(original["architecture"]["boundaries"],next["architecture"]["boundaries"]);
            assert!(construct(&next,&mut b)?.is_none());
            let mut tampered=next.clone();tampered["acquisition"]["learning_rate"]=json!(0.9);assert!(exact_successor(&original,&tampered,&mut b).is_err());
        }Ok(())
    }
    #[test]fn coarse_parent_targets_preserve_original_and_exclude_hidden_color()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let shape=vec![1,4,3,5];let n=15;let mut image=vec![-1f32;n*4];let mut extent=vec![0f32;n*4];let mut valid=extent.clone();
        // Observe an odd grid with one transparent colour and one thin line.
        for y in 0..3{for x in 0..4{let at=y*5+x;for k in 0..4{extent[k*n+at]=1.;valid[k*n+at]=1.;}image[3*n+at]=1.;image[at]=if x==1{1.}else{-1.};}}
        image[3*n]=-1.;image[0]=1.;image[n]=1.;image[n*2]=1.;for k in 0..3{valid[k*n]=0.;}
        let original=Tensor::new(shape.clone(),image)?;let mask=Tensor::new(shape.clone(),extent)?;
        let hash="ab".repeat(32);let a=coarse(&original,&mask,&valid,2,&hash,&json!("actual"),&mut b)?;
        let mut hidden=original.clone();hidden.values[0]=-1.;hidden.values[n]=-1.;hidden.values[2*n]=-1.;
        let z=coarse(&hidden,&mask,&valid,2,&hash,&json!("actual"),&mut b)?;
        assert_eq!(a.source.values,z.source.values);assert_eq!(a.observation["originalSha256"],hash);assert_eq!(a.observation["targetIsOriginal"],true);
        assert!(a.observation["changedVisiblePixels"].as_u64().unwrap()>0);
        assert!(a.protected.values.iter().any(|v|*v>0.));for i in 0..valid.len(){if a.protected.values[i]>0.{assert_eq!(a.source.values[i],original.values[i]);assert!(valid[i]>0.);}if mask.values[i]==0.{assert_eq!(a.source.values[i],original.values[i]);}}
        assert!(a.source.values.iter().zip(&original.values).zip(&valid).any(|((a,z),m)|*m>0.&&a!=z));
        assert_eq!(a.protected.values[0],0.);assert_eq!(valid[0],0.);
        Ok(())
    }
    #[test]fn exact_source_anchor_only_when_no_coarse_code_matches()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let shape=vec![1,3,2,2];let original=Tensor::new(shape.clone(),vec![-0.8,-0.4,0.2,0.9,-0.7,-0.3,0.3,0.8,-0.9,-0.2,0.1,0.7])?;
        let mask=Tensor::new(shape,vec![1.;12])?;let a=coarse(&original,&mask,&mask.values,2,&"01".repeat(32),&json!("actual"),&mut b)?;
        assert!(a.observation["exactAnchor"].is_array());assert_eq!(a.observation["protectedCodes"],3);assert_eq!(a.observation["changedVisiblePixels"],3);
        for i in 0..12{if a.protected.values[i]>0.{assert_eq!(a.source.values[i].to_bits(),original.values[i].to_bits());}}
        Ok(())
    }
}
