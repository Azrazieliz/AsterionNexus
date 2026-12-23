//! E01 draws cel tones and ink over an authored composition. E02 composes
//! and grades the same source types in a continuous photographic space.
//! Existing Files layers, scene lights, optics, rigs and signed K02–K04
//! color operators stay authoritative at the requested canvas resolution.
use super::*;
use crate::{scene_asset::NativeView, visual_transfer::Transfer};
use image::Rgba;

fn byte(x:f64) -> u8 { (255.*x.clamp(0.,1.)).round() as u8 }
fn rgb(p:&Rgba<u8>) -> [f64;3] {std::array::from_fn(|c| f64::from(p[c])/255.)}
fn luma(p:[f64;3]) -> f64 {0.2126*p[0]+0.7152*p[1]+0.0722*p[2]}

pub(super) fn artwork(src:&Sources<'_>, row:&Value) -> Result<RgbaImage> {
    let resolve = |id:&str, maximum:usize, _: &AtomicBool| -> Result<Vec<u8>> {
        let n:usize=id.strip_prefix("original:").unwrap_or(id).parse()?;
        let path=src.original(&json!(n))?;
        if path.metadata()?.len()>maximum as u64 {return Err("E_RESOURCE_EXHAUSTED: raster layer".into());}
        Ok(std::fs::read(path)?)
    };
    let (image,_,_)=crate::neutral_view::rasterize_illustration_bounded(row,None,&resolve,
        &AtomicBool::new(false),src.budget.decoded_bytes as u64,src.budget.fragment_work*64)?;
    Ok(image)
}

pub(super) fn extent(src:&Sources<'_>, default:[u32;2]) -> Result<[u32;2]> {
    let dim=|key:&str,fallback:u32| -> Result<u32> {
        Ok(match src.k.get(key) {
            Some(n)=>u32::try_from(n.as_u64().ok_or("E_SHAPE: integral pixel dimensions")?)?,
            None=>fallback,
        })
    };
    let (w,h)=(dim("width",default[0])?,dim("height",default[1])?);
    src.pixels(w,h)?;
    Ok([w,h])
}

pub(super) fn scene(src:&Sources<'_>) -> Result<Option<NativeAsset>> {
    let mesh=src.k.get("mesh");
    if mesh.is_none() && src.k.get("geometry").is_none() {return Ok(None);}
    let bytes=match mesh {
        Some(id) if (id.is_number() || id.get("index").is_some()) && src.k.get("edits").is_none() => src.bytes(id)?,
        _=>geometry::create(src)?,
    };
    Ok(Some(src.asset(&bytes)?))
}

pub(super) fn render(asset:&NativeAsset,src:&Sources<'_>,view:&NativeView,[w,h]:[u32;2]) -> Result<RgbaImage> {
    let rendered=asset.render(w,h,view,&src.budget,&AtomicBool::new(false))?;
    RgbaImage::from_raw(w,h,rendered.rgba().to_vec()).ok_or_else(|| "E_SHAPE: incomplete rendered surface".into())
}

fn compose(src:&Sources<'_>) -> Result<(RgbaImage,Option<RgbaImage>)> {
    let k=src.k;
    let art=k.get("illustration").or_else(||["paths","regions","layers"].iter()
        .any(|key|k[*key].as_array().is_some_and(|v|!v.is_empty())).then_some(k));
    let model=scene(src)?;
    let default=json!(0);
    let id=k.get("image").or_else(||(art.is_none() && model.is_none() && src.originals.len()==1 && k.get("mask").is_none()).then_some(&default));
    let source=id.map(|n|src.raster(n)).transpose()?;
    let vector=art.map(|a|artwork(src,a)).transpose()?;
    let natural=source.as_ref().or(vector.as_ref()).map(|img|[img.width(),img.height()]).unwrap_or([1536,1024]);
    let size=extent(src,natural)?;
    if id.is_none() && model.is_none() && vector.is_none() {
        return Err("E_INPUT: visual Knowledge needs an original, an illustration or a 3D scene".into());
    }
    let [w,h]=size;
    let base=source.map(|img|if img.dimensions()==(w,h) {img}
        else {image::imageops::resize(&img,w,h,image::imageops::FilterType::Lanczos3)});
    let original=if k.get("mask").is_some(){Some(base.clone().ok_or("E_INPUT: a mask requires an original image")?)}else{None};
    let mut result=base.unwrap_or_else(||RgbaImage::new(w,h));
    if let Some(asset)=model {
        let view=NativeView::from_value(&k["view"])?;
        let rendered=render(&asset,src,&view,size)?;
        image::imageops::overlay(&mut result,&rendered,0,0);
    }
    if let Some(art)=vector {
        if art.dimensions()!=(w,h){return Err("E_SHAPE: illustration and output dimensions differ".into());}
        image::imageops::overlay(&mut result,&art,0,0);
    }
    if !result.pixels().any(|p|p[3]!=0) {return Err("E_INCOMPLETE: composition contains no visible pixels".into());}
    Ok((result,original))
}

// Signed appearance models store observed colors, uncertainty and positions,
// not full pictures. Use stable regions to constrain the local palette and
// leave unobserved background alone.
struct Region { center:[f64;2], variance:[f64;2], color:[f64;3], spread:f64 }
fn character(image:&mut RgbaImage,model:&Value,mix:f64) -> Result<()> {
    let rows=model["graph"]["regions"].as_array().ok_or("E_TYPE: Character regions")?;
    if rows.len()>8 {return Err("E_TYPE: Character region graph exceeds the supported model".into());}
    let mut regions=Vec::new();
    for (i,r) in rows.iter().enumerate() {
        if model["stable"][i]!=true {continue;}
        regions.push(Region {
            center:serde_json::from_value(r["centroid"].clone())?,
            variance:serde_json::from_value(r["variance"].clone())?,
            color:serde_json::from_value(r["color"].clone())?,
            spread:model["spread"][i].as_f64().filter(|n|*n>=0.).ok_or("E_TYPE: Character spread")?,
        });
    }
    if regions.is_empty(){return Err("E_INCONCLUSIVE: no stable appearance measurements".into());}
    let (w,h)=image.dimensions();
    for (x,y,p) in image.enumerate_pixels_mut() {
        if p[3]==0{continue;}
        let xy=[(x as f64+0.5)/w as f64,(y as f64+0.5)/h as f64];
        let current=rgb(p);
        let mut closest=6.;
        let mut matched=None;
        for r in &regions {
            let d=(0..2).map(|k|(xy[k]-r.center[k]).powi(2)/r.variance[k].max(1e-4)).sum::<f64>()+
                5.*(0..3).map(|k|(current[k]-r.color[k]).powi(2)).sum::<f64>();
            if d<closest {matched=Some(r);closest=d;}
        }
        if let Some(r)=matched {
            let weight=mix*(1.-closest/6.);
            for k in 0..3 {
                let delta=r.color[k]-current[k];
                p[k]=byte(current[k]+weight*delta.signum()*(delta.abs()-r.spread).max(0.));
            }
        }
    }
    Ok(())
}

pub(super) fn condition(src:&Sources<'_>,image:&mut RgbaImage) -> Result<()> {
    let (w,h)=image.dimensions();
    let Some(rows)=src.k.get("conditions") else{return Ok(());};
    let rows=rows.as_array().ok_or("E_TYPE: Knowledge conditions")?;
    for op in rows {
        let model=&op["model"];
        let strength=number(op,"strength",1.,0.,1.)?;
        match model["kind"].as_str() {
            Some("Motion"|"ArtistContrast"|"CharacterRegions")=>continue,
            Some("Layout"|"Tone"|"Affine")=>{},
            _=>return Err("E_TYPE: unsupported visual Knowledge operation".into()),
        }
        let transform:Transfer=serde_json::from_value(model.clone())?;
        transform.validate()?;
        let mut ranks=[[0.;256];3];
        if matches!(transform,Transfer::Tone{..}) {
            let mut n=0u64;
            for p in image.pixels().filter(|p|p[3]!=0) {
                for c in 0..3 {ranks[c][p[c] as usize]+=1.;}
                n+=1;
            }
            if n==0 {return Err("E_INPUT: transparent image cannot supply a tone distribution".into());}
            for channel in &mut ranks {
                let mut start=0.;
                for r in channel {let count=*r;*r=(start+count*0.5)/n as f64;start+=count;}
            }
        }
        for (x,y,p) in image.enumerate_pixels_mut() {
            if p[3]==0 {continue;}
            let origin=rgb(p);
            let mapped=transform.predict(origin,(x as f64+0.5)/w as f64,(y as f64+0.5)/h as f64,
                std::array::from_fn(|c|ranks[c][p[c] as usize]));
            for c in 0..3 {p[c]=byte(origin[c]+strength*(mapped[c]-origin[c]));}
        }
    }
    for op in rows.iter().filter(|op|op["model"]["kind"]=="CharacterRegions") {
        character(image,&op["model"],number(op,"strength",1.,0.,1.)?)?;
    }
    Ok(())
}

struct Grade {
    tint:[f64;3], exposure:f64, contrast:f64, saturation:f64, edge:f64, weight:f64,
}
impl Grade {
    fn new(src:&Sources<'_>,anime:bool) -> Result<Self> {
        let (colors,mid,contrast,saturation,edge)=if anime {([0.55,0.52,0.51],0.53,0.24,0.38,0.08)}
            else {([0.5,0.48,0.46],0.48,0.20,0.26,0.04)};
        let learned:[f64;3]=std::array::from_fn(|i|src.learned(["red","green","blue"][i],colors[i])-colors[i]);
        let avg=luma(learned);
        let tint=learned.map(|d|((d-avg)*0.45).clamp(-0.2,0.2));
        let exposure=2f64.powf(number(src.k,"exposure",0.,-12.,12.)?);
        Ok(Self {
            tint,
            exposure:exposure*(1.+(src.learned("luma",mid)-mid)*0.7),
            contrast:number(src.k,"contrast",1.+(src.learned("contrast",contrast)-contrast)*1.25,0.,5.)?,
            saturation:number(src.k,"saturation",(if anime {1.18}else{1.})+
                (src.learned("saturation",saturation)-saturation)*0.75,0.,4.)?,
            edge:src.learned("edge",edge).clamp(0.,1.),
            weight:number(src.k,"strength",1.,0.,1.)?,
        })
    }
    fn finish(&self,p:&mut Rgba<u8>,l:f64,material:[f64;3],ink:f64) {
        for c in 0..3 {
            let v=l+(material[c]-l)*self.saturation;
            let graded=(((v-0.5)*self.contrast+0.5)*self.exposure+self.tint[c])*(1.-ink);
            p[c]=byte(f64::from(p[c])/255.*(1.-self.weight)+graded*self.weight);
        }
    }
}

fn develop(src:&Sources<'_>,image:&mut RgbaImage,anime:bool) -> Result<()> {
    let grade=Grade::new(src,anime)?;
    let levels=number(src.k,"tones",7.,2.,256.)?.round()-1.;
    let ink=number(src.k,"ink",(0.52+grade.edge*2.).min(1.),0.,1.)?;
    let sharpness=number(src.k,"sharpness",0.22+grade.edge*2.,0.,3.)?;
    let (w,h)=image.dimensions();
    // Keep an unmodified three-row window; masks apply once after every
    // operator, so pixels outside an approved area are bit identical.
    let mut rows=[Vec::new(),Vec::new(),Vec::new()];
    let read=|img:&RgbaImage,y:u32| -> Vec<[f64;3]> {
        (0..w).map(|x|rgb(img.get_pixel(x,y))).collect()
    };
    rows[1]=read(image,0);
    rows[0]=rows[1].clone();
    for y in 0..h {
        rows[2]=read(image,(y+1).min(h-1));
        for x in 0..w {
            let p=image.get_pixel_mut(x,y);
            if p[3]==0 {continue;}
            let i=x as usize;
            let center=rows[1][i];
            let l=luma(center);
            let neighborhood=[rows[0][i],rows[2][i],rows[1][i.saturating_sub(1)],rows[1][(x+1).min(w-1) as usize]];
            if anime {
                let mut smooth=center;
                let mut sum=1.;
                let mut edge=0f64;
                for sample in neighborhood {
                    let delta=l-luma(sample);
                    let weight=1./(1.+delta*delta*220.);
                    edge=edge.max(delta.abs());
                    for c in 0..3 {smooth[c]+=weight*sample[c];}
                    sum+=weight;
                }
                let base=smooth.map(|v|v/sum);
                let tone=luma(base);
                let cel=(tone*levels).round()/levels;
                let outline=((edge-0.055)*4.8).clamp(0.,1.)*ink;
                grade.finish(p,cel,base.map(|v|cel+v-tone),outline);
            } else {
                // Local contrast with a bounded highlight shoulder keeps
                // camera or PBR shading continuous across a lit surface.
                let local=neighborhood.into_iter().map(luma).sum::<f64>()*0.25;
                let detail=sharpness*(l-local).clamp(-0.12,0.12);
                let adjust=detail+0.025*(l-0.5)*(1.-(2.*l-1.).powi(2));
                grade.finish(p,l+adjust,center.map(|v|v+adjust),0.);
            }
        }
        rows.rotate_left(1);
    }
    Ok(())
}

pub(super) fn create(src:&Sources<'_>,anime:bool,output:&Path) -> Result<String> {
    let (mut image,original)=compose(src)?;
    condition(src,&mut image)?;
    develop(src,&mut image,anime)?;
    if let Some(original)=original {
        let mask=src.raster(&src.k["mask"])?;
        if mask.dimensions()!=image.dimensions(){return Err("E_SHAPE: mask must match the edit canvas".into());}
        let alpha=mask.pixels().any(|p|p[3]!=255);
        for ((target,before),m) in image.pixels_mut().zip(original.pixels()).zip(mask.pixels()) {
            let mix=if alpha {m[3] as u32} else {(luma(rgb(m))*255.).round() as u32};
            for c in 0..4 {
                target[c]=((mix*target[c] as u32+(255-mix)*before[c] as u32+127)/255) as u8;
            }
        }
    }
    let name=if anime {"drawing.png"} else {"image.png"};
    let mut file=File::create_new(output.join(name))?;
    use image::ImageEncoder;
    image::codecs::png::PngEncoder::new(&mut file).write_image(
        image.as_raw(),image.width(),image.height(),image::ExtendedColorType::Rgba8)?;
    file.sync_all()?;
    Ok(name.into())
}
