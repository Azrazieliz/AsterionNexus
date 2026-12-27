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
// Transfer-function lookup does not quantize source values. The native
// 8-bit signed-unit decoder uses f32/127.5-1; matching is by exact f64
// representation after the original conversion. Higher-precision decoded
// codes, projections and any other values take the original libm path.
struct LinearCodes{rows:[[f64;2];256]}
impl LinearCodes{
    fn new()->Self{Self{rows:std::array::from_fn(|i|{
        let unit=(f64::from(f32::from(i as u8)/127.5-1.)+1.)*0.5;
        [unit,linear(unit)]
    })}}
    fn apply(&self,unit:f64)->f64{
        let i=(unit*255.).round() as usize;
        let row=&self.rows[i.min(255)];
        if row[0].to_bits()==unit.to_bits(){row[1]}else{linear(unit)}
    }
}
// Exact-key memoization avoids repeated libm transfer work in smoothly
// colored neighboring cells. Key mismatch always executes the same function;
// the table is a small per-call cache, not a discretized color approximation.
struct SrgbMemo{rows:Vec<(u64,f64)>}
impl SrgbMemo{
    const SLOTS:usize=1024;
    fn new()->Self{Self{rows:vec![(f64::NAN.to_bits(),0.);Self::SLOTS]}}
    fn apply(&mut self,unit:f64)->f64{
        let key=unit.to_bits();
        let i=((key^(key>>29)).wrapping_mul(0x9e3779b97f4a7c15)>>(64-10)) as usize;
        let row=&mut self.rows[i];if row.0==key{return row.1;}
        let decoded=srgb(unit);*row=(key,decoded);decoded
    }
}
#[derive(Clone,Copy)]
struct Interpolation{first:usize,second:usize,fraction:f64}
fn interpolation(position:usize,factor:usize,cells:usize)->Interpolation{
    let p=((position as f64+0.5)/factor as f64-0.5).clamp(0.,cells as f64-1.);
    let first=p as usize;Interpolation{first,second:(first+1).min(cells-1),fraction:p-first as f64}
}
struct Reduction<'a>{raw:&'a [Value],area:usize,width:usize,valid_height:usize,valid_width:usize,channels:usize,factor:usize,linear:LinearCodes}
impl Reduction<'_>{
    fn row(&self,coarse_y:usize,cells:&mut [Cell],b:&mut Budget<'_>)->Result<()>{
        // Preserve the original y-major, x-major addition order inside each
        // cell. Interpolation requests coarse rows monotonically, allowing
        // just two neighboring rows to remain resident.
        cells.fill(Cell::default());let begin=coarse_y.checked_mul(self.factor).ok_or("E_LIMIT: artwork texture coarse row")?;
        for y in begin..begin.saturating_add(self.factor).min(self.valid_height){
            b.check()?;for x in 0..self.valid_width{
                let at=y*self.width+x;let c=&mut cells[x/self.factor];
                let a=if self.channels==4{(sample(&self.raw[3*self.area+at])?+1.)*0.5}else{1.};
                c.count+=1;c.alpha+=a;
                for k in 0..3{c.rgb[k]+=self.linear.apply((sample(&self.raw[k*self.area+at])?+1.)*0.5)*a;}
            }
        }
        for c in cells{
            if c.count==0{return Err("E_INTEGRITY: empty texture reduction cell".into());}
            let n=c.count as f64;c.alpha/=n;for k in 0..3{c.rgb[k]/=n;}
        }
        Ok(())
    }
}
fn zero_json_array(count:usize)->Result<Vec<Value>>{
    let mut result=Vec::new();result.try_reserve_exact(count)?;result.resize(count,json!(0f32));Ok(result)
}
fn tensor_record(shape:&[Value],values:Vec<Value>)->Value{
    let mut record=json!({"shape":shape,"dtype":"f32le"});record["values"]=Value::Array(values);record
}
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

pub(crate) const SERVING:&str="asterion.artwork-trained-texture-input/1";
pub(crate) fn condition(tensor:&Value,valid:&Value,scale:&Value,source:&Value,b:&mut Budget<'_>)->Result<Value>{
    condition_mode(tensor,valid,scale,source,true,b)
}
/// Exactly the signed training input, without allocating original-dependent
/// residual or validity targets during production. This is not acquisition.
pub(crate) fn serving_input(tensor:&Value,valid:&Value,scale:&Value,source:&Value,b:&mut Budget<'_>)->Result<Value>{
    Ok(condition_mode(tensor,valid,scale,source,false,b)?["textureSource"].take())
}
fn condition_mode(tensor:&Value,valid:&Value,scale:&Value,source:&Value,targets:bool,b:&mut Budget<'_>)->Result<Value>{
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
    // Two actual low-resolution rows, plus one precomputed horizontal
    // coordinate map, replace the previous full coarse-image accumulator.
    // Move the three final JSON arrays into their records; retain no parallel
    // raster-sized f32 buffers or serializing copies.
    let row_bytes=(lw as u64).checked_mul(2*std::mem::size_of::<Cell>() as u64)
        .and_then(|n|n.checked_add((vw as u64).checked_mul(std::mem::size_of::<Interpolation>() as u64)?))
        .ok_or("E_LIMIT: Artwork texture scanline work")?;
    let required=(count as u64).checked_mul((if targets{3}else{1})*std::mem::size_of::<Value>()as u64)
        .and_then(|n|n.checked_add(row_bytes)).and_then(|n|n.checked_add(65536+SrgbMemo::SLOTS as u64*16+4096))
        .ok_or("E_LIMIT: Artwork texture conditioning storage")?;
    if required>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact Artwork texture observation workspace".into());}
    b.charge((count as u64).checked_mul(64).ok_or("E_LIMIT: actual texture preparation work")?,0)?;
    let reduction=Reduction{raw,area,width:w,valid_height:vh,valid_width:vw,channels,factor,linear:LinearCodes::new()};
    let mut current=vec![Cell::default();lw];let mut following=vec![Cell::default();lw];
    let mut current_id=None;let mut following_id=None;
    let horizontal=(0..vw).map(|x|interpolation(x,factor,lw)).collect::<Vec<_>>();
    let mut memo=SrgbMemo::new();
    let mut low_rgb=zero_json_array(count)?;let mut residual=if targets{zero_json_array(count)?}else{Vec::new()};let mut mask=if targets{zero_json_array(count)?}else{Vec::new()};
    for y in 0..vh{
        b.check()?;let Interpolation{first:y0,second:y1,fraction:dy}=interpolation(y,factor,lh);
        if current_id!=Some(y0){
            if following_id==Some(y0){std::mem::swap(&mut current,&mut following);following_id=None;}
            else{reduction.row(y0,&mut current,b)?;}
            current_id=Some(y0);
        }
        if y1!=y0&&following_id!=Some(y1){reduction.row(y1,&mut following,b)?;following_id=Some(y1);}
        let other=if y1==y0{&current}else{&following};
        for (x,&Interpolation{first:x0,second:x1,fraction:dx}) in horizontal.iter().enumerate(){
            // Exactly the previous four products and ordered sum. Do not
            // algebraically regroup the two-axis interpolation, because
            // reassociation would change floating-point rounding.
            let taps=[(&current[x0],(1.-dx)*(1.-dy)),(&current[x1],dx*(1.-dy)),(&other[x0],(1.-dx)*dy),(&other[x1],dx*dy)];
            let alpha=taps.iter().map(|(cell,f)|cell.alpha*f).sum::<f64>();
            let at=y*w+x;let actual_alpha=if channels==4{(sample(&raw[3*area+at])?+1.)*0.5}else{1.};
            for c in 0..channels{
                let decoded=if c==3{alpha}else if alpha>0.{memo.apply(taps.iter().map(|(cell,f)|cell.rgb[c]*f).sum::<f64>()/alpha)}else{0.};
                let index=c*area+at;let conditioning=(2.*decoded-1.) as f32;
                low_rgb[index]=json!(conditioning);
                if targets&&(c==3||actual_alpha>0.){
                    mask[index]=json!(1f32);residual[index]=json!(sample(&raw[index])? as f32-conditioning);
                }
            }
        }
    }
    let mut result=json!({"schema":"asterion.artwork-same-original-texture-conditioning/1","sourceSha256":source,"scale":factor,
        "textureLowShape":[1,channels,lh,lw],"derivedInput":true,"targetIsOriginal":true,"paddingIsObserved":false});
    result["textureSource"]=tensor_record(s,low_rgb);if targets{result["textureResidual"]=tensor_record(s,residual);result["textureValid"]=tensor_record(s,mask);}
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    // Historical full-grid implementation retained only for differential
    // qualification. It intentionally does not use either transfer memo,
    // streaming rows, or precomputed coordinates from the production path.
    fn reference(raw:&[Value],channels:usize,h:usize,w:usize,vh:usize,vw:usize,factor:usize)->Result<[Vec<f32>;3]>{
        let area=h*w;let count=area*channels;let(lh,lw)=(vh.div_ceil(factor),vw.div_ceil(factor));
        let mut cells=vec![Cell::default();lh*lw];
        for y in 0..vh{for x in 0..vw{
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
            let yy=((y as f64+0.5)/factor as f64-0.5).clamp(0.,lh as f64-1.);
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
        Ok([low_rgb,residual,mask])
    }
    #[test]
    fn bounded_scanline_texture_is_bit_identical_for_full_precision_and_odd_edges()->Result<()>{
        let cancel=AtomicBool::new(false);
        for (c,h,w,vh,vw,factor) in [(3,17,19,17,19,2),(4,21,23,19,21,3),(4,13,17,12,16,7),(4,256,256,251,253,2)]{
            let n=c*h*w;let mut values=Vec::with_capacity(n);
            for i in 0..n{
                let a=((i*137+i/17*43)%256)as u8;
                let value=if i%3==0{f32::from(a)/127.5-1.}else{((i*71%65536)as f32)/32767.5-1.};
                values.push(json!(if c==4&&i>=3*h*w&&i%5==0{-1.}else{value}));
            }
            let expected=reference(&values,c,h,w,vh,vw,factor)?;
            let input=json!({"shape":[1,c,h,w],"dtype":"f32le","values":values});
            let mut limits=crate::operative::Limits::default();limits.work=(n as u64)*64+1024;
            // The production grant need not include the old full coarse grid
            // or parallel dense f32 output copies. At realistic raster sizes
            // this grant is strictly smaller than the historical minimum.
            let new_bytes=(n as u64)*(3*std::mem::size_of::<Value>()as u64)+
                (vw.div_ceil(factor) as u64)*(2*std::mem::size_of::<Cell>() as u64)+
                (vw as u64)*std::mem::size_of::<Interpolation>() as u64+65536+SrgbMemo::SLOTS as u64*16+4096;
            let old_bytes=(n as u64)*(3*std::mem::size_of::<Value>()as u64+16)+
                ((vh.div_ceil(factor)*vw.div_ceil(factor))as u64)*96+65536;
            if w>=256{assert!(new_bytes<old_bytes);}
            limits.memory_bytes=new_bytes;
            let actual=condition(&input,&json!([c,vh,vw]),&json!(factor),&json!("c".repeat(64)),&mut Budget::new(limits,&cancel))?;
            let mut serving_limits=crate::operative::Limits::default();serving_limits.work=(n as u64)*64+1024;
            serving_limits.memory_bytes=new_bytes-2*n as u64*std::mem::size_of::<Value>()as u64;
            let serving=serving_input(&input,&json!([c,vh,vw]),&json!(factor),&json!("c".repeat(64)),&mut Budget::new(serving_limits,&cancel))?;
            assert_eq!(serving,actual["textureSource"]);
            for (record,wanted) in ["textureSource","textureResidual","textureValid"].iter().zip(expected){
                let observed=actual[*record]["values"].as_array().unwrap();assert_eq!(observed.len(),wanted.len());
                for (i,(a,b)) in observed.iter().zip(wanted).enumerate(){assert_eq!((a.as_f64().unwrap() as f32).to_bits(),b.to_bits(),"{record} {c}x{h}x{w} factor {factor} index {i}");}
            }
        }
        Ok(())
    }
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
