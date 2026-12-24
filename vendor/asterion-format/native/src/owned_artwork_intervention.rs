//! Genuine same-original self-supervision for E01. Interventions explicitly
//! modify the conditioning input only. The desired raster is the observed
//! original; no human edit, semantic annotation or missing part is invented.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(crate) struct Rect{pub x:usize,pub y:usize,pub w:usize,pub h:usize}
fn dimensions(media:&Tensor,valid:&Tensor)->Result<(usize,usize,usize)>{
    match media.shape.as_slice(){
        [1,c,h,w] if matches!(c,3|4)&&*h>0&&*w>0&&valid.shape==media.shape&&
            media.values.iter().all(|v|v.is_finite()&&(-1.0..=1.0).contains(v))&&valid.values.iter().all(|v|*v==0.||*v==1.)=>Ok((*c,*h,*w)),
        _=>Err("E_EVIDENCE: exact original Artwork intervention grid and observed support".into())
    }
}
fn extent(valid:&Tensor,w:usize,h:usize,b:&mut Budget<'_>)->Result<Rect>{
    let(mut left,mut top,mut right,mut bottom)=(w,h,0,0);
    for y in 0..h{b.check()?;for x in 0..w{if valid.values[y*w+x]>0.{left=left.min(x);right=right.max(x+1);top=top.min(y);bottom=bottom.max(y+1);}}}
    if left>=right||top>=bottom{return Err("E_EVIDENCE: actual source has no observed image support".into());}
    Ok(Rect{x:left,y:top,w:right-left,h:bottom-top})
}
fn seed(value:&Value)->Result<[u8;32]>{Ok(Sha256::digest(serde_json::to_vec(value)?).into())}
pub(crate) struct Region{
    pub source:Tensor,pub protected:Tensor,pub editable:Tensor,pub editable_valid:Tensor,
    pub observation:Value,
}
pub(crate) fn region(media:&Tensor,valid:&Tensor,seed_value:&Value,b:&mut Budget<'_>)->Result<Region>{
    let(c,h,w)=dimensions(media,valid)?;let area=h*w;
    let actual=extent(valid,w,h,b)?;
    if actual.w*actual.h<2{return Err("E_EVIDENCE: actual observed source must contain both intervention and retained support".into());}
    let digest=seed(seed_value)?;
    let scale_x=25+digest[0]as usize%36;let scale_y=25+digest[1]as usize%36;
    let mut rw=(actual.w*scale_x/100).max(1);let mut rh=(actual.h*scale_y/100).max(1);
    if rw==actual.w&&rh==actual.h{if rw>1{rw-=1;}else{rh-=1;}}
    let delta_x=u32::from_le_bytes(digest[2..6].try_into()?)as usize%(actual.w-rw+1);
    let delta_y=u32::from_le_bytes(digest[6..10].try_into()?)as usize%(actual.h-rh+1);
    let rect=Rect{x:actual.x+delta_x,y:actual.y+delta_y,w:rw,h:rh};
    let needed=media.values.len()as u64*12+area as u64*8+65536;
    if needed>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact same-original intervention workspace".into());}
    b.charge(media.values.len()as u64*8+1,0)?;
    let mut source=media.clone();
    let mut protected=vec![0.;media.values.len()];
    let mut editable=vec![0.;area];let mut spatial_valid=vec![0.;area];
    let(mut erased,mut retained)=(0u64,0u64);
    for y in 0..h{b.check()?;for x in 0..w{
        let at=y*w+x;let observed=valid.values[at]>0.;
        let intervene=observed&&x>=rect.x&&x<rect.x+rect.w&&y>=rect.y&&y<rect.y+rect.h;
        if observed{spatial_valid[at]=1.;if intervene{editable[at]=1.;erased+=1;}else{retained+=1;}}
        for channel in 0..c{
            let i=channel*area+at;
            if intervene{
                // Deliberately erase only the training input. The original
                // target and all outside pixels remain exact. For RGBA use
                // the same absent-coverage code as native source encoding.
                source.values[i]=if c==4{-1.}else{0.};
            }else if observed&&valid.values[i]>0.&&(channel==3||c==3||media.values[3*area+at]>-1.){
                protected[i]=1.;
            }
        }
    }}
    if erased==0||retained==0||!protected.iter().any(|v|*v>0.){
        return Err("E_EVIDENCE: same-original Artwork intervention has no actual retained or selected samples".into());
    }
    let observation=json!({"schema":"asterion.e01-same-original-region-intervention/1",
        "rect":[rect.x,rect.y,rect.w,rect.h],"observedExtent":[actual.x,actual.y,actual.w,actual.h],
        "selectedPixels":erased,"retainedPixels":retained,"normalizedCenter":[(rect.x as f64+rect.w as f64/2.)/w as f64,(rect.y as f64+rect.h as f64/2.)/h as f64],
        "normalizedExtent":[rect.w as f64/w as f64,rect.h as f64/h as f64],"targetIsOriginal":true,"claimsObservedEdit":false});
    Ok(Region{source,protected:Tensor::new(media.shape.clone(),protected)?,editable:Tensor::new(vec![1,1,h,w],editable)?,
        editable_valid:Tensor::new(vec![1,1,h,w],spatial_valid)?,observation})
}
fn signal(media:&Tensor,c:usize,area:usize,at:usize)->f32{
    let alpha=if c==4{(media.values[3*area+at]+1.)*0.5}else{1.};
    let rgb=(0.2126*media.values[at]+0.7152*media.values[area+at]+0.0722*media.values[2*area+at]+1.)*0.5;
    // Coverage and actual visible luminance, not hidden transparent RGB.
    alpha*(0.25+0.75*rgb)
}
pub(crate) struct Contour{pub command:Value,pub observation:Value}
pub(crate) fn contour(media:&Tensor,valid:&Tensor,seed_value:&Value,b:&mut Budget<'_>)->Result<Contour>{
    let(c,h,w)=dimensions(media,valid)?;let area=h*w;let actual=extent(valid,w,h,b)?;
    let digest=seed(seed_value)?;let mut best=None::<(f32,u64,usize,usize,f32,f32)>;
    b.charge(area as u64*16+1,0)?;
    if w>=3&&h>=3{for y in 1..h-1{b.check()?;for x in 1..w-1{
        let at=y*w+x;if [at,at-1,at+1,at-w,at+w].iter().any(|&i|valid.values[i]==0.){continue;}
        let gx=signal(media,c,area,at+1)-signal(media,c,area,at-1);
        let gy=signal(media,c,area,at+w)-signal(media,c,area,at-w);
        let magnitude=gx*gx+gy*gy;
        // Tie-breaking is deterministic and specific to the actual source
        // occurrence; there is no generated or claimed semantic edge.
        let tie=(at as u64).wrapping_mul(0x9e3779b97f4a7c15)^u64::from_le_bytes(digest[..8].try_into()?);
        if magnitude>0.000001&&best.is_none_or(|(m,t,_,_,_,_)|magnitude>m||magnitude==m&&tie>t){best=Some((magnitude,tie,x,y,gx,gy));}
    }}}
    let point=|x:usize,y:usize|json!([{"constant":((x as f64+0.5)/w as f64)},{"constant":((y as f64+0.5)/h as f64)}]);
    if let Some((strength,_,x,y,gx,gy))=best{
        let mut current=(x,y);let mut points=vec![current];
        let length=libm::sqrt((gx*gx+gy*gy)as f64);let (tx,ty)=(-gy as f64/length,gx as f64/length);
        // Follow observed adjacent edge samples in the measured tangent
        // direction; every proposed endpoint must have actual local support.
        for _ in 0..(actual.w.max(actual.h).min(16)){
            b.check()?;let mut next=None::<(f64,usize,usize)>;
            for dy in -1isize..=1{for dx in -1isize..=1{
                if dx==0&&dy==0{continue;}
                let (u,v)=(current.0.checked_add_signed(dx),current.1.checked_add_signed(dy));
                let (Some(u),Some(v))=(u,v)else{continue;};
                if u==0||v==0||u+1>=w||v+1>=h||points.contains(&(u,v)){continue;}
                let at=v*w+u;if [at,at-1,at+1,at-w,at+w].iter().any(|&i|valid.values[i]==0.){continue;}
                let ex=signal(media,c,area,at+1)-signal(media,c,area,at-1);
                let ey=signal(media,c,area,at+w)-signal(media,c,area,at-w);
                let edge=(ex*ex+ey*ey)as f64;let alignment=dx as f64*tx+dy as f64*ty;
                if edge<strength as f64*0.0625||alignment<=0.25{continue;}
                let score=edge*alignment;
                if next.is_none_or(|(old,_,_)|score>old){next=Some((score,u,v));}
            }}
            let Some((_,u,v))=next else{break;};current=(u,v);points.push(current);
        }
        let end=*points.last().unwrap();
        let command=if points.len()>1{json!({"op":"line","point":point(end.0,end.1)})}else{json!({"op":"move","point":point(x,y)})};
        return Ok(Contour{command,observation:json!({"schema":"asterion.e01-observed-planar-contour/1",
            "kind":if points.len()>1{"supported-line-segment"}else{"observed-edge-anchor"},"start":point(x,y),
            "supportPixels":points,"edgeStrength":libm::sqrt(strength as f64),"claimsSemanticAnatomy":false,"targetFromOriginal":true})});
    }
    let x=actual.x+actual.w/2;let y=actual.y+actual.h/2;
    Ok(Contour{command:json!({"op":"move","point":point(x,y)}),observation:json!({
        "schema":"asterion.e01-observed-planar-contour/1","kind":"observed-canvas-anchor-no-contour",
        "start":point(x,y),"supportPixels":[[x,y]],"claimsSemanticAnatomy":false,"targetFromOriginal":true})})
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn intervention_target_and_outside_samples_are_exact()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let image=Tensor::new(vec![1,4,8,8],vec![0.25;256])?;
        let valid=Tensor::new(vec![1,4,8,8],vec![1.;256])?;
        let out=region(&image,&valid,&json!("source-identity"),&mut b)?;
        let same=region(&image,&valid,&json!("source-identity"),&mut b)?;
        assert_eq!(out.observation,same.observation);
        assert!(out.editable.values.iter().any(|v|*v==1.));
        for (i,p) in out.protected.values.iter().enumerate(){if *p>0.{assert_eq!(out.source.values[i],image.values[i]);}}
        assert_eq!(out.observation["claimsObservedEdit"],false);
        Ok(())
    }
    #[test]fn contours_come_from_observed_edges_or_disclosed_canvas_anchor()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let mut values=vec![0.;3*8*8];
        for c in 0..3{for y in 0..8{for x in 0..8{values[c*64+y*8+x]=if x<4{-1.}else{1.};}}}
        let image=Tensor::new(vec![1,3,8,8],values)?;let valid=Tensor::new(vec![1,3,8,8],vec![1.;192])?;
        let observed=contour(&image,&valid,&json!("actual"),&mut b)?;
        assert_eq!(observed.observation["kind"],"supported-line-segment");
        assert!(observed.observation["supportPixels"].as_array().unwrap().len()>1);
        let flat=contour(&Tensor::new(vec![1,3,8,8],vec![0.;192])?,&valid,&json!("actual"),&mut b)?;
        assert_eq!(flat.observation["kind"],"observed-canvas-anchor-no-contour");assert_eq!(flat.command["op"],"move");
        Ok(())
    }
}
