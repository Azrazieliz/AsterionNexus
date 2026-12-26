//! Comparative structure in actual acquired encoder features from an authored
//! physical scene and an independently rendered candidate. No artistic score,
//! named material/identity recognition or required photorealistic pixel match.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(super) const SCHEMA:&str="asterion.artwork-physical-appearance-observation/1";
fn sha(raw:&[u8])->String{format!("{:x}",Sha256::digest(raw))}
fn finite(raw:&Value)->Result<f64>{raw.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: actual acquired physical appearance code".into())}
pub(super) struct Paired{pub source:Vec<u8>,pub candidate:Vec<u8>,pub support_sha:String,pub cells:u64}
/// Exact common visible support in the authored camera frame. Exclude every
/// projection cell intersecting a selected Character's explicit bounds (not
/// inferred segmentation). This measures physical environment/style evidence,
/// not whether its separately generated Character looks like static geometry.
pub(super) fn mask(source:&[u8],candidate:&[u8],w:usize,h:usize,fit:[usize;4],subjects:&[[f64;4]],b:&mut Budget<'_>)->Result<Paired>{
    let n=w.checked_mul(h).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual physical appearance projection")?;
    if [w,h,fit[2],fit[3]].contains(&0)||source.len()!=n||candidate.len()!=n||fit[0].checked_add(fit[2]).is_none_or(|v|v>w)||fit[1].checked_add(fit[3]).is_none_or(|v|v>h){return Err("E_SHAPE: actual physical/candidate appearance frame".into());}
    if subjects.iter().any(|a|a.iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(v))||a[0]>=a[2]||a[1]>=a[3]){return Err("E_SCOPE: authored physical appearance subject bounds".into());}
    let mut left=vec![0u8;n];let mut right=vec![0u8;n];let mut hash=Sha256::new();let mut cells=0u64;
    for y in 0..h{b.check()?;b.charge((w as u64).checked_mul(subjects.len()as u64*8+8).ok_or("E_LIMIT: actual physical appearance support")?,0)?;
        for x in 0..w{let at=(y*w+x)*4;
            let in_frame=x>=fit[0]&&y>=fit[1]&&x<fit[0]+fit[2]&&y<fit[1]+fit[3];
            let visible=if in_frame{
                let a=[(x-fit[0])as f64/fit[2]as f64,(y-fit[1])as f64/fit[3]as f64,(x-fit[0]+1)as f64/fit[2]as f64,(y-fit[1]+1)as f64/fit[3]as f64];
                !subjects.iter().any(|z|a[0]<z[2]&&a[2]>z[0]&&a[1]<z[3]&&a[3]>z[1])
            }else{false};
            let a=if visible{source[at+3].min(candidate[at+3])}else{0};
            hash.update([a]);if a==0{continue;}
            left[at..at+3].copy_from_slice(&source[at..at+3]);right[at..at+3].copy_from_slice(&candidate[at..at+3]);
            left[at+3]=a;right[at+3]=a;cells+=1;
        }
    }
    Ok(Paired{source:left,candidate:right,support_sha:format!("{:x}",hash.finalize()),cells})
}
/// Pool actual image support onto the acquired latent grid. Use the same
/// support for both acquired representations and retain all positive cells.
fn latent_support(alpha:&[f32],w:usize,h:usize,lw:usize,lh:usize,b:&mut Budget<'_>)->Result<Vec<f64>>{
    if [w,h,lw,lh].contains(&0)||w.checked_mul(h)!=Some(alpha.len()){return Err("E_SHAPE: actual physical appearance latent support".into());}
    let mut out=vec![0.;lw.checked_mul(lh).ok_or("E_LIMIT: physical appearance grid")?];
    for y in 0..lh{b.check()?;for x in 0..lw{let l=x*w/lw;let r=((x+1)*w).div_ceil(lw).min(w);let t=y*h/lh;let bot=((y+1)*h).div_ceil(lh).min(h);let mut sum=0.;
        for yy in t..bot{for xx in l..r{let a=alpha[yy*w+xx];if !a.is_finite()||!(0.0..=1.0).contains(&a){return Err("E_NUMERIC: actual appearance alpha support".into());}sum+=a as f64;}}
        b.charge(((r-l)*(bot-t))as u64+1,0)?;out[y*lw+x]=sum/((r-l)*(bot-t))as f64;
    }}Ok(out)
}
fn normalized(values:&[Value],support:&[f64])->Result<Option<Vec<f64>>>{
    let total=support.iter().sum::<f64>();if !(total>0.){return Ok(None);}
    let mut mean=0.;let mut data=Vec::with_capacity(values.len());
    for (v,w) in values.iter().zip(support){let v=finite(v)?;data.push(v);mean+=v*w;}
    mean/=total;let variance=data.iter().zip(support).map(|(v,w)|(v-mean)*(v-mean)*w).sum::<f64>()/total;
    if !variance.is_finite(){return Err("E_NUMERIC: actual acquired spatial feature variance".into());}
    if variance==0.{return Ok(None)}
    let scale=libm::sqrt(variance);for value in &mut data{*value=(*value-mean)/scale;}
    Ok(Some(data))
}
#[derive(Default)]struct Row{block:f64,relation:f64,channels:u64,blocks:u64,links:u64,relation_channels:u64}
/// All dyadic scales of the actual acquired grid are compared. Center and
/// normalize each independently observed channel so a positive affine tonal
/// change is not automatically an artistic regression. Flat physical channels
/// cannot supply structure; a flat candidate cannot masquerade as agreement.
/// Compare pooled regional feature structure and signed neighboring effects.
pub(super) fn compare(source:&Value,candidate:&Value,alpha:&[f32],w:usize,h:usize,b:&mut Budget<'_>)->Result<Value>{
    let [1,c,lh,lw]:[usize;4]=serde_json::from_value(source["shape"].clone())? else{return Err("E_SHAPE: actual physical appearance encoder grid".into());};
    if source["shape"]!=candidate["shape"]||[c,lh,lw].contains(&0){return Err("E_SHAPE: same acquired physical/candidate feature grid".into());}
    let n=lh.checked_mul(lw).ok_or("E_LIMIT: physical feature area")?;
    let a=source["values"].as_array().filter(|v|c.checked_mul(n)==Some(v.len())).ok_or("E_SHAPE: actual physical source features")?;
    let z=candidate["values"].as_array().filter(|v|c.checked_mul(n)==Some(v.len())).ok_or("E_SHAPE: actual candidate features")?;
    let weight=latent_support(alpha,w,h,lw,lh,b)?;let mut scales=Vec::new();let mut scale=1usize;
    while lw.div_ceil(scale)>1||lh.div_ceil(scale)>1{scales.push(scale);scale=scale.checked_mul(2).ok_or("E_LIMIT: actual acquired feature pyramid")?;}
    let mut rows:Vec<Row>=scales.iter().map(|_|Row::default()).collect();
    for k in 0..c{b.check()?;b.charge(n as u64*16+1,0)?;
        let Some(a)=normalized(&a[k*n..(k+1)*n],&weight)?else{continue};
        let z=normalized(&z[k*n..(k+1)*n],&weight)?.unwrap_or_else(||vec![0.;n]);
        for (i,&step) in scales.iter().enumerate(){b.check()?;b.charge(n as u64*12+1,0)?;
            let (bw,bh)=(lw.div_ceil(step),lh.div_ceil(step));let len=bw.checked_mul(bh).ok_or("E_LIMIT: actual acquired feature pyramid")?;
            let mut cells=vec![[0.;3];len];for y in 0..lh{for x in 0..lw{let at=y*lw+x;let m=weight[at];if m==0.{continue;}let z0=&mut cells[(y/step)*bw+x/step];z0[0]+=m*a[at];z0[1]+=m*z[at];z0[2]+=m;}}
            let mut mass=0.;let mut error=0.;let mut blocks=0;let mut links=0;let(mut edges,mut edge_mass)=(0.,0.);
            for row in &mut cells{if row[2]>0.{row[0]/=row[2];row[1]/=row[2];}}
            for y in 0..bh{for x in 0..bw{let at=y*bw+x;let [aa,zz,m]=cells[at];if m==0.{continue;}blocks+=1;mass+=m;error+=m*(aa-zz)*(aa-zz);
                for j in [if x+1<bw{Some(at+1)}else{None},if y+1<bh{Some(at+bw)}else{None}].into_iter().flatten(){let [p,q,t]=cells[j];let m=m.min(t);if m>0.{let e=(p-aa)-(q-zz);edges+=m*e*e;edge_mass+=m;links+=1;}}
            }}
            if blocks<2||mass<=0.{continue;}let r=&mut rows[i];r.block+=error/mass;r.channels+=1;r.blocks+=blocks;r.links+=links;
            if edge_mass>0.{r.relation+=edges/edge_mass;r.relation_channels+=1;}
        }
    }
    let evidence=scales.iter().zip(rows).filter_map(|(scale,r)|if r.channels>0{Some(json!({"scale":scale,"channels":r.channels,"observedBlocks":r.blocks,"observedLinks":r.links,
        "cellResidual":r.block/r.channels as f64,"relationResidual":if r.relation_channels>0{Some(r.relation/r.relation_channels as f64)}else{None}}))}else{None}).collect::<Vec<_>>();
    if evidence.iter().any(|row|!["cellResidual","relationResidual"].iter().all(|k|row[*k].is_null()||row[*k].as_f64().is_some_and(|v|v.is_finite()&&v>=0.))){return Err("E_NUMERIC: actual physical feature comparison".into());}
    Ok(json!({"grid":[lw,lh],"levels":evidence,"observedMaterialIdentity":false,"artisticAcceptance":"unreviewed"}))
}
#[cfg(test)]mod tests{
use super::*;use std::sync::atomic::AtomicBool;
#[test]fn exact_source_aperture_excludes_mixed_character_cells_and_changed_alpha_support()->Result<()>{
    let c=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&c);
    let source=[255u8,100,0,255].repeat(8);let mut candidate=[0u8,100,255,255].repeat(8);
    // Entire first authored column excluded; candidate visibility in another
    // cell must not be mistaken for an equivalent physical observation.
    let fit=[0,0,4,2];let subjects=[[0.,0.,0.26,1.]];
    let a=mask(&source,&candidate,4,2,fit,&subjects,&mut b)?;
    assert_eq!(a.cells,4);assert_eq!(&a.source[0..8],&[0;8]);assert_eq!(&a.candidate[0..8],&[0;8]);
    candidate[11]=0;let z=mask(&source,&candidate,4,2,fit,&subjects,&mut b)?;
    assert_eq!(z.cells,3);assert_ne!(a.support_sha,z.support_sha);assert_eq!(&z.source[8..12],&[0;4]);Ok(())
}
#[test]fn actual_acquired_spatial_relationships_distinguish_shift_and_flattening_from_tone_change()->Result<()>{
    let c=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&c);
    let values=vec![0.,1.,2.,3.,1.,2.,3.,4.,2.,3.,4.,5.,3.,4.,5.,6.];
    let source=json!({"shape":[1,1,4,4],"values":values});let tone=json!({"shape":[1,1,4,4],"values":values.iter().map(|v|3.*v+7.).collect::<Vec<_>>()});
    let shifted=json!({"shape":[1,1,4,4],"values":values.iter().rev().collect::<Vec<_>>()});
    let flat=json!({"shape":[1,1,4,4],"values":vec![2.;16]});let alpha=[1.;16];
    let same=compare(&source,&tone,&alpha,4,4,&mut b)?;let bad=compare(&source,&shifted,&alpha,4,4,&mut b)?;let collapsed=compare(&source,&flat,&alpha,4,4,&mut b)?;
    let rows=same["levels"].as_array().unwrap();assert_eq!(rows.len(),2);
    for i in 0..rows.len(){assert!(rows[i]["cellResidual"].as_f64().unwrap()<1e-20);assert!(rows[i]["relationResidual"].as_f64().unwrap()<1e-20);
        assert!(bad["levels"][i]["cellResidual"].as_f64().unwrap()>0.);assert!(collapsed["levels"][i]["cellResidual"].as_f64().unwrap()>0.);}
    assert_eq!(same["artisticAcceptance"],"unreviewed");Ok(())
}
}
