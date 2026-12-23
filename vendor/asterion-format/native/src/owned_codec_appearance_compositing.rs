//! Independent production appearance readback on two known opaque
//! backdrops. The difference observes accumulated light transmission
//! through actual resolved foreground blending, including overlapping
//! layers; nearest fragment opacity alone cannot establish that result.
use super::{AtomicBool,Budget,Limits,Result,SceneRaster,Value,json,number,pair_frames};
use crate::scene_asset::NativeRendered;
use sha2::{Digest,Sha256};

pub(super) const BLACK:[u8;4]=[0,0,0,255];
pub(super) const WHITE:[u8;4]=[255,255,255,255];

#[derive(Clone,Copy)]
struct Pixel{face:u32,depth:f32,front_opacity:u8,rgb:[u8;3]}
impl Pixel{
    fn read(face:u32,depth:f32,front_opacity:u8,rgba:&[u8])->Result<Self>{
        if rgba.len()!=4||rgba[3]!=255||face==u32::MAX&&(depth!=f32::INFINITY||front_opacity!=0)||
            face!=u32::MAX&&(!depth.is_finite()||front_opacity==0){
            return Err("E_INTEGRITY: actual opaque-backdrop coverage, depth and front-opacity buffers".into());
        }
        Ok(Self{face,depth,front_opacity,rgb:[rgba[0],rgba[1],rgba[2]]})
    }
    fn same_pose(self,z:Self)->bool{self.face==z.face&&self.depth.to_bits()==z.depth.to_bits()&&self.front_opacity==z.front_opacity}
    fn foreground(self)->bool{self.face!=u32::MAX}
    fn opacity(self)->bool{self.front_opacity<255}
    fn response(self,white:Self,linear:&[f64;256])->[f64;3]{
        std::array::from_fn(|k|linear[usize::from(white.rgb[k])]-linear[usize::from(self.rgb[k])])
    }
    fn hash(self,h:&mut Sha256){
        h.update(self.face.to_le_bytes());h.update(self.depth.to_bits().to_le_bytes());
        h.update([self.front_opacity]);h.update(self.rgb);
    }
}
enum Raster<'a>{Original(&'a SceneRaster),Reopened(&'a NativeRendered)}
impl Raster<'_>{
    fn sample(&self,i:usize)->Result<Pixel>{
        match self{
            Self::Original(a)=>Pixel::read(a.face_ids[i],a.depth[i],a.front_fragment_opacity[i],&a.rgba[i*4..i*4+4]),
            Self::Reopened(a)=>Pixel::read(a.face_ids()[i],a.depth()[i],a.front_fragment_opacity()[i],&a.rgba()[i*4..i*4+4]),
        }
    }
    fn has_extent(&self,pixels:usize)->bool{
        match self{
            Self::Original(a)=>a.rgba.len()==pixels*4&&a.face_ids.len()==pixels&&a.depth.len()==pixels&&a.front_fragment_opacity.len()==pixels,
            Self::Reopened(a)=>a.rgba().len()==pixels*4&&a.face_ids().len()==pixels&&a.depth().len()==pixels&&a.front_fragment_opacity().len()==pixels,
        }
    }
}
pub(super) struct Observation{minimum_pixels:usize,maximum_transmission_error:f64,minimum_transmission:f64}
impl Observation{
    pub(super) fn read(raw:&Value,profile:&Limits)->Result<Self>{
        if raw["schema"]!="asterion.native-conventional-compositing-observation/1"||raw.as_object().is_none_or(|v|v.len()!=4)||
            !profile.require_all||!profile.require_component||profile.maximum_front_opacity.is_none(){
            return Err("E_TYPE: signed compositing observation needs ordinary component and visible front-opacity parity".into());
        }
        let minimum_pixels=usize::try_from(raw["minimumJointTransmittingForegroundPixels"].as_u64()
            .ok_or("E_TYPE: joint foreground transmission evidence floor")?)?;
        let maximum_transmission_error=number(&raw["maximumBackdropTransmissionError"])?;
        let minimum_transmission=number(&raw["minimumBackdropTransmission"])?;
        let area=usize::try_from(u64::from(profile.width)*u64::from(profile.height))?;
        if !(1..=area).contains(&minimum_pixels)||!(0. ..=0.1).contains(&maximum_transmission_error)||
            !(0.02..1.).contains(&minimum_transmission)||minimum_transmission<=maximum_transmission_error{
            return Err("E_SCOPE: independently bounded measurable foreground backdrop transmission".into());
        }
        Ok(Self{minimum_pixels,maximum_transmission_error,minimum_transmission})
    }
    pub(super) fn scratch(profile:&Limits)->Result<u64>{
        u64::from(profile.width).checked_mul(u64::from(profile.height))
            .and_then(|pixels|pixels.checked_mul(std::mem::size_of::<[Pixel;2]>()as u64))
            .and_then(|bytes|bytes.checked_add(128*1024))
            .ok_or_else(||"E_LIMIT: retained paired black-backdrop samples and witness workspace".into())
    }
    pub(super) fn observe(&self,profile:&Limits,mut render:impl FnMut([u8;4],&mut Budget)->Result<(SceneRaster,NativeRendered)>,
        b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let pixels=usize::try_from(u64::from(profile.width)*u64::from(profile.height))?;
        let (source_black,wire_black)=render(BLACK,b)?;
        let dark_views=views(&source_black,&wire_black,BLACK,b,c)?;
        let source=Raster::Original(&source_black);let wire=Raster::Reopened(&wire_black);
        if !source.has_extent(pixels)||!wire.has_extent(pixels){return Err("E_INTEGRITY: complete opaque black probe extent".into());}
        let dark_pair=pair_frames(&source_black,&wire_black,profile,b,c)?;
        let mut dark=Vec::new();dark.try_reserve_exact(pixels)?;
        for i in 0..pixels{b.charge(24,c)?;dark.push([source.sample(i)?,wire.sample(i)?]);}
        drop(source_black);drop(wire_black);
        let(source_white,wire_white)=render(WHITE,b)?;
        let light_views=views(&source_white,&wire_white,WHITE,b,c)?;
        if dark_views!=light_views{
            return Err("E_BINDING: an opaque backdrop intervention may not change either effective rendered pose, light or projection".into());
        }
        let source=Raster::Original(&source_white);let wire=Raster::Reopened(&wire_white);
        if !source.has_extent(pixels)||!wire.has_extent(pixels){return Err("E_INTEGRITY: complete opaque white probe extent".into());}
        let light_pair=pair_frames(&source_white,&wire_white,profile,b,c)?;
        let start=|lane:&[u8]|{
            let mut h=Sha256::new();h.update(b"ASTERION/E03-E04/twin-backdrop-rgba-observation/1\0");
            h.update(lane);h.update(profile.width.to_le_bytes());h.update(profile.height.to_le_bytes());h
        };
        let mut original=start(b"owned-original");let mut reopened=start(b"conventional-reopen");
        b.charge(16384,c)?;
        let linear=std::array::from_fn(|byte|{
            let x=(byte as f64)/255.;
            if x<=0.04045{x/12.92}else{((x+0.055)/1.055).powf(2.4)}
        });
        let(mut transmitting,mut background,mut worst)=(0usize,0usize,0f64);
        for (i,[a0,z0]) in dark.into_iter().enumerate(){
            b.charge(320,c)?;
            let a1=source.sample(i)?;let z1=wire.sample(i)?;
            if !a0.same_pose(a1)||!z0.same_pose(z1){
                return Err("E_EVIDENCE: opaque backdrop altered an actual draw, clipping, coverage or visible fragment opacity".into());
            }
            if !a0.foreground()&&(a0.rgb!=[0;3]||a1.rgb!=[255;3])||!z0.foreground()&&(z0.rgb!=[0;3]||z1.rgb!=[255;3]){
                return Err("E_EVIDENCE: an uncovered pixel did not independently return both calibrated backgrounds".into());
            }
            a0.hash(&mut original);a1.hash(&mut original);z0.hash(&mut reopened);z1.hash(&mut reopened);
            if !a0.foreground()&&!z0.foreground(){background+=1;}
            if a0.foreground()&&z0.foreground(){
                let a=a0.response(a1,&linear);let z=z0.response(z1,&linear);
                for k in 0..3{worst=worst.max((a[k]-z[k]).abs());}
                if a0.opacity()&&z0.opacity()&&a.into_iter().all(|v|v>=self.minimum_transmission)&&
                    z.into_iter().all(|v|v>=self.minimum_transmission){
                    transmitting+=1;
                }
            }
        }
        Ok(json!({"matched":dark_pair["matched"]==true&&light_pair["matched"]==true&&transmitting>=self.minimum_pixels&&worst<=self.maximum_transmission_error,
            "jointTransmittingForegroundPixels":transmitting,"jointUncoveredCalibrationPixels":background,
            "maximumObservedBackdropTransmissionMismatch":worst,
            "originalTwinBackdropSha256":format!("{:x}",original.finalize()),
            "reopenedTwinBackdropSha256":format!("{:x}",reopened.finalize()),
            "blackBackdropParity":dark_pair,"whiteBackdropParity":light_pair,
            "scope":"observed, quantized linear-light backdrop response through actual resolved foreground; not per-layer transmittance or cross-viewer qualification"}))
    }
}
fn views(source:&SceneRaster,wire:&NativeRendered,background:[u8;4],b:&mut Budget,c:&AtomicBool)->Result<[Value;2]>{
    let mut source=source.metadata["view"].clone();let mut decoded=wire.view();
    if source["background"]!=json!(background)||decoded["background"]!=json!(background){
        return Err("E_BINDING: both independently posed rasters must actually use the selected opaque calibration background".into());
    }
    for view in [&mut source,&mut decoded]{
        let value=view.as_object_mut().ok_or("E_BINDING: actual compositor observation view receipt")?;
        value.remove("background");
        let bytes=crate::native_program::value_bytes(view,32*1024,0)?;
        b.charge(bytes.div_ceil(8)+1,c)?;
    }
    Ok([source,decoded])
}
