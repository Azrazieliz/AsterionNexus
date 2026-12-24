//! Same-original supervised texture reconstruction. The target is the actual
//! authorized decoded source window; the low conditioning is a disclosed
//! area reduction and re-expansion of those exact visible samples. No
//! synthesized missing artwork, label, external model or quality verdict.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

#[derive(Clone,Copy,Default)]
struct Cell{rgb:[f64;3],alpha:f64,count:u64}
fn linear(v:f64)->f64{
    if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}
}
fn srgb(v:f64)->f64{
    let v=v.clamp(0.,1.);if v<=0.0031308{12.92*v}else{1.055*libm::pow(v,1./2.4)-0.055}
}
fn axis(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual Artwork texture extent")?)?)}
fn sample(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&(-1.0..=1.0).contains(v)).ok_or_else(||"E_EVIDENCE: actual signed-unit texture sample".into())}
/// Produce the exact observed extent of a fixed NCHW image. This is purely
/// representational; no pixels, labels or protected regions are inferred.
/// A large Artwork grid should not execute a symbolic map for every channel
/// sample merely to bind already authenticated source dimensions.
pub(crate) fn extent_mask(view:&Value,valid:&Value,b:&mut Budget<'_>)->Result<Value>{
    let view=view.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual Artwork view extent")?;
    let valid=valid.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual Artwork valid extent")?;
    let (c,h,w)=(axis(&view[0])?,axis(&view[1])?,axis(&view[2])?);
    let(vh,vw)=(axis(&valid[1])?,axis(&valid[2])?);
    if !matches!(c,3|4)||valid[0]!=view[0]||vh>h||vw>w{return Err("E_SHAPE: actual observed Artwork extent must fit its signed grid".into());}
    let count=c.checked_mul(h).and_then(|n|n.checked_mul(w)).ok_or("E_LIMIT: Artwork validity size")?;
    let needed=(count as u64).checked_mul(std::mem::size_of::<Value>()as u64).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: exact Artwork validity storage")?;
    if needed>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact Artwork validity storage".into());}
    b.charge(count as u64+1,0)?;
    let mut values=Vec::new();values.try_reserve_exact(count)?;
    for _ in 0..c{for y in 0..h{b.check()?;
        let observed=if y<vh{vw}else{0};
        values.extend(std::iter::repeat_n(json!(1.0),observed));values.extend(std::iter::repeat_n(json!(0.0),w-observed));
    }}
    let mut result=json!({"shape":[1,c,h,w],"dtype":"f32le"});result["values"]=Value::Array(values);Ok(result)
}

pub(crate) fn condition(tensor:&Value,valid:&Value,scale:&Value,source:&Value,b:&mut Budget<'_>)->Result<Value>{
    let s=tensor["shape"].as_array().filter(|v|v.len()==4&&v[0]==1).ok_or("E_SHAPE: actual NCHW texture original")?;
    let (channels,h,w)=(axis(&s[1])?,axis(&s[2])?,axis(&s[3])?);
    let extent=valid.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: original texture validity")?;
    let (vh,vw)=(axis(&extent[1])?,axis(&extent[2])?);
    let factor=axis(scale)?;
    if !matches!(channels,3|4)||extent[0]!=json!(channels)||vh>h||vw>w||factor<2||factor>h.min(w)||
        !source.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))){
        return Err("E_EVIDENCE: texture requires one actual source window and an explicit spatial reduction".into());
    }
    let area=h.checked_mul(w).ok_or("E_LIMIT: Artwork texture area")?;
    let count=area.checked_mul(channels).ok_or("E_LIMIT: Artwork texture tensor")?;
    let raw=tensor["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: actual original texture pixels")?;
    let (lh,lw)=(vh.div_ceil(factor),vw.div_ceil(factor));
    let low=lh.checked_mul(lw).ok_or("E_LIMIT: texture conditioning grid")?;
    let required=(count as u64).checked_mul(3*std::mem::size_of::<Value>()as u64+16)
        .and_then(|n|n.checked_add((low as u64).checked_mul(96)?)).and_then(|n|n.checked_add(65536))
        .ok_or("E_LIMIT: Artwork texture conditioning storage")?;
    if required>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact Artwork texture observation workspace".into());}
    b.charge((count as u64).checked_mul(64).ok_or("E_LIMIT: actual texture preparation work")?,0)?;
    let mut cells=vec![Cell::default();low];
    for y in 0..vh{b.check()?;for x in 0..vw{
        let at=y*w+x;let c=&mut cells[(y/factor)*lw+x/factor];
        let a=if channels==4{(sample(&raw[3*area+at])?+1.)*0.5}else{1.};
        c.count+=1;c.alpha+=a;
        for k in 0..3{c.rgb[k]+=linear((sample(&raw[k*area+at])?+1.)*0.5)*a;}
    }}
    for c in &mut cells{
        if c.count==0{return Err("E_INTEGRITY: empty texture reduction cell".into());}
        let n=c.count as f64;c.alpha/=n;for k in 0..3{c.rgb[k]/=n;}
    }
    let mut low_rgb=vec![0f32;count];let mut residual=vec![0f32;count];let mut mask=vec![0f32;count];
    for y in 0..vh{
        b.check()?;let yy=((y as f64+0.5)/factor as f64-0.5).clamp(0.,lh as f64-1.);
        let y0=yy as usize;let y1=(y0+1).min(lh-1);let dy=yy-y0 as f64;
        for x in 0..vw{
            let xx=((x as f64+0.5)/factor as f64-0.5).clamp(0.,lw as f64-1.);
            let x0=xx as usize;let x1=(x0+1).min(lw-1);let dx=xx-x0 as f64;
            let taps=[(y0*lw+x0,(1.-dx)*(1.-dy)),(y0*lw+x1,dx*(1.-dy)),(y1*lw+x0,(1.-dx)*dy),(y1*lw+x1,dx*dy)];
            let alpha=taps.iter().map(|(i,f)|cells[*i].alpha*f).sum::<f64>();
            let at=y*w+x;let actual_alpha=if channels==4{(sample(&raw[3*area+at])?+1.)*0.5}else{1.};
            for c in 0..channels{
                let decoded=if c==3{alpha}else if alpha>0.{srgb(taps.iter().map(|(i,f)|cells[*i].rgb[c]*f).sum::<f64>()/alpha)}else{0.};
                let index=c*area+at;let conditioning=(2.*decoded-1.) as f32;
                low_rgb[index]=conditioning;
                if c==3||actual_alpha>0.{
                    mask[index]=1.;residual[index]=sample(&raw[index])? as f32-conditioning;
                }
            }
        }
    }
    Ok(json!({"schema":"asterion.artwork-same-original-texture-conditioning/1","sourceSha256":source,"scale":factor,
        "textureSource":{"shape":s,"dtype":"f32le","values":low_rgb},
        "textureResidual":{"shape":s,"dtype":"f32le","values":residual},
        "textureValid":{"shape":s,"dtype":"f32le","values":mask},
        "textureLowShape":[1,channels,lh,lw],"derivedInput":true,"targetIsOriginal":true,"paddingIsObserved":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn original_extent_mask_excludes_all_padding_at_actual_raster_capacity()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let out=extent_mask(&json!([4,128,128]),&json!([4,72,128]),&mut b)?;
        let values=out["values"].as_array().unwrap();assert_eq!(values.len(),4*128*128);
        assert_eq!(values.iter().filter(|v|v.as_f64()==Some(1.)).count(),4*72*128);
        assert_eq!(values[72*128].as_f64(),Some(0.));assert_eq!(values[128*128].as_f64(),Some(1.));
        assert!(extent_mask(&json!([4,128,128]),&json!([4,129,128]),&mut b).is_err());Ok(())
    }
    #[test]
    fn actual_visible_pixels_supervise_texture_without_hidden_color_or_padding()->Result<()>{
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let mut pixels=vec![-1.;4*3*3];
        // Red opaque observed pixel, green hidden by alpha, two opaque
        // black observations; the remainder is outside the actual source.
        pixels[0]=1.;pixels[9+1]=1.;
        for i in [0,3,4]{pixels[27+i]=1.;}
        let input=json!({"shape":[1,4,3,3],"values":pixels,"dtype":"f32le"});
        let out=condition(&input,&json!([4,2,2]),&json!(2),&json!("a".repeat(64)),&mut b)?;
        let low=&out["textureSource"]["values"];let mask=&out["textureValid"]["values"];let residual=&out["textureResidual"]["values"];
        assert_eq!(out["textureLowShape"],json!([1,4,1,1]));
        assert_eq!(low[9],json!(-1.)); // green behind transparency cannot leak
        assert_eq!(mask[1].as_f64(),Some(0.));assert_eq!(mask[28].as_f64(),Some(1.));assert_eq!(mask[2].as_f64(),Some(0.));assert_eq!(mask[29].as_f64(),Some(0.));
        let expected=2.*srgb(1./3.)-1.;
        assert!((low[0].as_f64().unwrap()-expected).abs()<1e-6);
        for i in [0,3,4,9,12,13,18,21,22,27,28,30,31]{
            assert!((low[i].as_f64().unwrap()+residual[i].as_f64().unwrap()-input["values"][i].as_f64().unwrap()).abs()<1e-6);
        }
        Ok(())
    }
}
