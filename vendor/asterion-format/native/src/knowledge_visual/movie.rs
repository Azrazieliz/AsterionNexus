//! E04. Evaluate real scene poses against the presentation clock, or
//! preserve an explicitly authored sequence of independent drawings.
//! Stage one independently playable PNG/PCM QuickTime movie. The adjacent
//! binary index lets Android transcode it without a device PNG-in-MOV codec.
use super::*;
use crate::{owned_codec,scene_asset::NativeView};
use image::ImageEncoder;
use sha2::{Digest,Sha256};
use std::io::{BufWriter, Seek, SeekFrom};

const SCALE:u64=1_000_000;
const INDEX:&[u8;8]=b"AXMOV001";

struct Timeline {
    ticks:Vec<u32>,
    total:u64,
}

fn duration(row:&Value) -> Result<Option<f64>> {
    let Some(value)=row.get("durationMs").or_else(||row.get("durationSeconds")).or_else(||row.get("duration")) else {
        return Ok(None);
    };
    let magnitude=if value.is_object() {
        let (n,d)=owned_codec::rational(value)?;
        n as f64/d as f64
    } else {
        value.as_f64().ok_or("E_CLOCK: numeric duration")?
    };
    // The field declares the unit; a fraction changes its representation,
    // not its unit. Both the video and soundtrack derive their clock here.
    let seconds=if row.get("durationMs").is_some(){magnitude/1000.}else{magnitude};
    if !seconds.is_finite()||seconds<=0. {return Err("E_CLOCK: positive frame duration".into());}
    Ok(Some(seconds))
}

impl Timeline {
    // When K06 is the timing authority, give every authored drawing one
    // presentation interval. Invert travel phase to dwell where the
    // measured motion held still. Explicit per-frame timings take priority.
    fn apply_phase(&mut self, keys:&[[f64;3]]) -> Result<()> {
        let n=self.ticks.len();
        let mut previous=0u64;
        for i in 1..n {
            let phase=i as f64/n as f64;
            let right=keys.partition_point(|key|key[0]<phase).clamp(1,keys.len()-1);
            let d=keys[right][0]-keys[right-1][0];
            let u=if d>0. {(phase-keys[right-1][0])/d} else {1.};
            let t=(right as f64-1.+u)/(keys.len()-1) as f64;
            let end=(t*self.total as f64).round() as u64;
            let end=end.clamp(previous+1,self.total-(n-i) as u64);
            self.ticks[i-1]=u32::try_from(end-previous)?;
            previous=end;
        }
        self.ticks[n-1]=u32::try_from(self.total-previous)?;
        Ok(())
    }

    fn new(src:&Sources<'_>,rows:&[Value],natural:Option<f64>,rate:f64) -> Result<Self> {
        if !rate.is_finite()||rate<=0.||rate>SCALE as f64 {return Err("E_CLOCK: invalid frame rate".into());}
        let declared=duration(src.k)?;
        let drawn=!rows.is_empty();
        let fallback=if drawn {rows.len() as f64/rate} else {natural.unwrap_or_else(||src.learned("duration",3.))};
        let seconds=declared.unwrap_or(fallback);
        let count=if drawn {rows.len()} else {(seconds*rate).round() as usize};
        if count<2||count>u32::MAX as usize||count>src.budget.decoded_bytes/64 {
            return Err("E_CLOCK: animation needs two or more frames and room for the timing table".into());
        }
        let custom=drawn&&rows.iter().any(|r|r.get("durationMs").is_some()||r.get("duration").is_some()||r.get("durationSeconds").is_some());
        let mut total=0u64;
        let mut ticks=Vec::new();
        ticks.try_reserve_exact(count)?;
        let mut elapsed=0.;
        for i in 0..count {
            let at=if custom {
                elapsed+=duration(&rows[i])?.unwrap_or(1./rate);
                elapsed
            } else {
                // Round absolute boundaries, never each period independently.
                seconds*((i+1) as f64/count as f64)
            };
            let end=(at*SCALE as f64).round() as u64;
            let tick=u32::try_from(end.checked_sub(total).filter(|n|*n>0).ok_or("E_CLOCK: animation sample collision")?)?;
            ticks.push(tick);
            total=end;
        }
        if let Some(time)=declared {
            if (time*SCALE as f64).round() as u64!=total {
                return Err("E_CONFLICT: explicit frame lengths and clip duration disagree".into());
            }
        }
        Ok(Self{ticks,total})
    }
}

fn drawing(src:&Sources<'_>,row:&Value) -> Result<RgbaImage> {
    if let Some(art)=row.get("illustration") {return picture::artwork(src,art);}
    if row.get("layers").is_some() || row.get("paths").is_some() || row.get("regions").is_some() {
        return picture::artwork(src,row);
    }
    src.raster(row.get("image").unwrap_or(row))
}

fn motion(src:&Sources<'_>) -> Result<Option<(u32,Vec<[f64;3]>)>> {
    let selected=src.k["conditions"].as_array().into_iter().flatten()
        .filter(|op|op["model"]["kind"]=="Motion").collect::<Vec<_>>();
    if selected.is_empty() {return Ok(None);}
    let cancel=AtomicBool::new(false);
    let mut budget=crate::operative::Budget::new(crate::operative::Limits::signed_construction(),&cancel);
    Ok(Some(crate::knowledge_media::scene_motion(&selected,&mut budget)?))
}

fn pose(keys:Option<&[[f64;3]]>,position:f64) -> [f64;3] {
    let Some(keys)=keys else {return [position,0.,0.];};
    let x=position.clamp(0.,1.)*(keys.len()-1) as f64;
    let i=(x as usize).min(keys.len()-2);
    let t=x-i as f64;
    std::array::from_fn(|c|keys[i][c]+(keys[i+1][c]-keys[i][c])*t)
}

pub(super) fn create(src:&Sources<'_>,out:&Path) -> Result<String> {
    let k=src.k;
    let movement=motion(src)?;
    let mut asset=picture::scene(src)?;
    let mut originals=Vec::new();
    if asset.is_none() && k.get("frames").is_none() {
        if k.get("image").is_some() && (movement.is_some() || k.get("orbit").is_some()) {
            // A depth field supplies actual parallax and self-occlusion.
            asset=Some(src.asset(&geometry::create(src)?)?);
        } else {
            let audio=k["audio"].get("index").unwrap_or(&k["audio"]).as_u64();
            originals.extend((0..src.originals.len()).filter(|&i|Some(i as u64)!=audio).map(|i|json!(i)));
        }
    }
    let rows=if let Some(frames)=k.get("frames") {
        frames.as_array().ok_or("E_TYPE: ordered drawing frames required")?.as_slice()
    } else {originals.as_slice()};
    if (asset.is_some() && !rows.is_empty()) || (asset.is_none() && rows.len()<2) {
        return Err("E_INPUT: choose an animated scene or a sequence of two or more drawings".into());
    }
    let mut view=NativeView::from_value(&k["view"])?;
    let mut start=view.time;
    let mut length=None;
    if let Some(scene)=&asset {
        let clips=scene.describe()["animation"]["clips"].as_array();
        let explicit=k.get("clip").map(|v|v.as_u64().ok_or("E_INPUT: clip ordinal")).transpose()?;
        let clip=explicit.map(usize::try_from).transpose()?.or(view.animation);
        if clip.is_some() || clips.is_some_and(|v|!v.is_empty()) {
            let slot=clip.unwrap_or(0);
            let record=clips.and_then(|rows|rows.get(slot)).ok_or("E_INPUT: animation clip not present")?;
            start+=record["start"].as_f64().ok_or("E_CLOCK: scene clip start")?;
            let end=record["end"].as_f64().ok_or("E_CLOCK: scene clip end")?;
            if end<=start{return Err("E_CLOCK: no playable clip after trim".into());}
            view.animation=Some(slot);
            length=Some(end-start);
        }
    }
    let measured=movement.as_ref().map(|(rate,keys)|(keys.len()-1) as f64 / *rate as f64);
    let rate=if let Some(rate)=k.get("fps") {
        if rate.is_object() {let (n,d)=owned_codec::rational(rate)?;n as f64/d as f64}
        else {rate.as_f64().ok_or("E_CLOCK: animation frame rate")?}
    } else {movement.as_ref().map_or_else(||src.learned("fps",24.),|(rate,_)|*rate as f64)};
    let mut clock=Timeline::new(src,rows,length.or(measured),rate)?;
    if !rows.is_empty() && rows.iter().all(|r|r.get("duration").is_none()&&r.get("durationMs").is_none()&&r.get("durationSeconds").is_none()) {
        if let Some((_,keys))=&movement {clock.apply_phase(keys)?;}
    }
    let mut first=rows.first().map(|r|drawing(src,r)).transpose()?;
    let aspect=src.learned("aspect",16./9.).clamp(0.1,10.);
    let natural=first.as_ref().map(|frame|[frame.width(),frame.height()]).unwrap_or(
        [2*(360.*aspect).round() as u32,720]);
    let size=picture::extent(src,natural)?;
    let [width,height]=size;
    if width>u16::MAX as u32||height>u16::MAX as u32 {return Err("E_SHAPE: QuickTime video extent".into());}

    let mut file=File::create_new(out.join("animation.mov"))?;
    file.write_all(&owned_codec::movie_header()?)?;
    let mdat=file.stream_position()?;
    file.write_all(&1u32.to_be_bytes())?;
    file.write_all(b"mdat")?;
    file.write_all(&0u64.to_be_bytes())?;
    let mut offsets=Vec::with_capacity(clock.ticks.len());
    let mut sizes=Vec::with_capacity(clock.ticks.len());
    let base_yaw=view.yaw as f64;
    let base_pitch=view.pitch as f64;
    let direction=if src.learned("panX",0.005)<0. {-1.} else {1.};
    let orbit=number(k,"orbit",if view.animation.is_some()||movement.is_some(){0.}else{
        direction*(src.learned("motion",0.05)*12.).clamp(0.08,6.28)
    },-1e5,1e5)?;
    let mut pts=0u64;
    let mut first_digest=None;
    let mut changing=false;
    let motion_keys=movement.as_ref().map(|(_,keys)|keys.as_slice());
    for (i,&tick) in clock.ticks.iter().enumerate() {
        let mut frame=if let Some(scene)=&asset {
            let position=pts as f64/clock.total as f64;
            let [phase,x,y]=pose(motion_keys,position);
            view.time=start+phase*length.unwrap_or(clock.total as f64/SCALE as f64);
            // Preserve explicit authored camera motion. Free orbit and K06
            // displacement are evaluated in actual 3D only for free views.
            if view.camera.is_none() && k["view"].get("authoredCameraNode").is_none() {
                view.yaw=(base_yaw+orbit*phase+x*std::f64::consts::PI) as f32;
                view.pitch=(base_pitch+y*std::f64::consts::PI).clamp(-1.55,1.55) as f32;
            }
            picture::render(scene,src,&view,size)?
        } else {
            let actual=if let Some(first)=first.take(){first}else{drawing(src,&rows[i])?};
            if actual.dimensions()==(width,height) {actual}
            else if k.get("width").is_some() && k.get("height").is_some() {
                image::imageops::resize(&actual,width,height,image::imageops::FilterType::Lanczos3)
            } else {return Err("E_SHAPE: mixed frame dimensions need a declared canvas".into());}
        };
        picture::condition(src,&mut frame)?;
        if !changing {
            let digest=Sha256::digest(frame.as_raw());
            if let Some(initial)=&first_digest {changing=*initial!=digest;} else {first_digest=Some(digest);}
        }
        let offset=file.stream_position()?;
        offsets.push(offset);
        image::codecs::png::PngEncoder::new(&mut file).write_image(
            frame.as_raw(),width,height,image::ExtendedColorType::Rgba8)?;
        sizes.push(u32::try_from(file.stream_position()?-offset)?);
        pts+=u64::from(tick);
    }
    if !changing{return Err("E_INCOMPLETE: the supplied animation produced identical frames".into());}
    let audio_start=file.stream_position()?;
    let mix=soundtrack::write(src,&mut file,audio_start,clock.total)?;
    let (samples,sample_rate)=mix.as_ref().map_or((0,0),|m|(m.frames,m.rate));
    let end=file.stream_position()?;
    file.seek(SeekFrom::Start(mdat+8))?;
    file.write_all(&(end-mdat).to_be_bytes())?;
    file.seek(SeekFrom::Start(end))?;
    let footer=owned_codec::movie_table_with_mix(width as usize,height as usize,SCALE,&clock.ticks,clock.total,&offsets,&sizes,mix)?;
    file.write_all(&footer)?;
    file.sync_all()?;

    let mut index=BufWriter::new(File::create_new(out.join("animation.index"))?);
    index.write_all(INDEX)?;
    for v in [width,height,u32::try_from(clock.ticks.len())?] {index.write_all(&v.to_be_bytes())?;}
    index.write_all(&clock.total.to_be_bytes())?;
    index.write_all(&audio_start.to_be_bytes())?;
    index.write_all(&samples.to_be_bytes())?;
    index.write_all(&sample_rate.to_be_bytes())?;
    for ((offset,size),tick) in offsets.iter().zip(&sizes).zip(&clock.ticks) {
        index.write_all(&offset.to_be_bytes())?;
        index.write_all(&size.to_be_bytes())?;
        index.write_all(&tick.to_be_bytes())?;
    }
    index.flush()?;
    index.get_ref().sync_all()?;
    Ok("animation.mov".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn authored_rational_milliseconds_share_the_movie_and_audio_clock() {
        let originals=tempfile::tempdir().unwrap();
        let out=tempfile::tempdir().unwrap();
        let a=originals.path().join("first.png");
        let b=originals.path().join("second.png");
        let audio=originals.path().join("source.wav");
        RgbaImage::from_pixel(8,8,image::Rgba([255,0,0,255])).save(&a).unwrap();
        RgbaImage::from_pixel(8,8,image::Rgba([0,0,255,255])).save(&b).unwrap();
        let mut wav=hound::WavWriter::create(&audio,hound::WavSpec {
            channels:1,sample_rate:48_000,bits_per_sample:16,
            sample_format:hound::SampleFormat::Int,
        }).unwrap();
        for i in 0..6000 {wav.write_sample((i%100) as i16).unwrap();}
        wav.finalize().unwrap();
        let knowledge=json!({
            "durationSeconds":{"numerator":1,"denominator":8},
            "frames":[
                {"image":0,"durationMs":{"numerator":125,"denominator":2}},
                {"image":1,"durationMs":62.5}
            ],
            "audio":{"index":2}
        });
        let name=crate::knowledge_visual::run("E04",&knowledge,&[a,b,audio],out.path(),&json!({})).unwrap();
        let movie=std::fs::read(out.path().join(name)).unwrap();
        let index=std::fs::read(out.path().join("animation.index")).unwrap();
        let u32_at=|i:usize|u32::from_be_bytes(index[i..i+4].try_into().unwrap());
        let u64_at=|i:usize|u64::from_be_bytes(index[i..i+8].try_into().unwrap());
        assert_eq!(&index[..8],INDEX);
        assert_eq!(u32_at(16),2);
        assert_eq!(u64_at(20),125_000);
        assert_eq!((u32_at(36),u32_at(40)),(6000,48_000));
        assert_eq!((u32_at(56),u32_at(72)),(62_500,62_500));
        let audio_at=usize::try_from(u64_at(28)).unwrap();
        assert!(audio_at+6000*4<=movie.len());
        for frame_at in [44,60] {
            let pos=usize::try_from(u64_at(frame_at)).unwrap();
            assert_eq!(&movie[pos..pos+8],b"\x89PNG\r\n\x1a\n");
        }
    }
}
