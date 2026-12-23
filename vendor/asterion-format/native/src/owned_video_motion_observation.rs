//! Compact K06 region readback from actual decoded presentation pixels.
//! No complete frame tensor enters the interpreted Motion program.
use super::{amount,held,required,sha256,vector,Time};
use crate::{owned_inference::Budget,Result};
use crate::owned_animation_windows::OriginalMotionTexture;
use image::RgbaImage;
use serde_json::{json,Value};
use std::ops::Range;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
enum Quantity { Position, Opacity, Color, Marker([u8;3],u32,usize), TrackedPosition }

struct Sample {
    frame: usize,
    row: usize,
    ordinal: usize,
    pixels: Vec<(u32,u32)>,
    measured: Option<([f64;3],usize,bool)>,
}
struct Region {
    quantity: Quantity,
    minimum_alpha: f64,
    count: usize,
    texture: Option<OriginalMotionTexture>,
}

pub(super) struct Observation {
    samples: Vec<Sample>,
    rows: Vec<Region>,
    next: usize,
    extent: Option<(u32,u32)>,
}

impl Observation {
    pub(super) fn admit(policy:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let maximum=required(policy,"maximumObservations")?;
        let max_pixels=required(policy,"maximumPixelsPerObservation")?;
        let rows=inputs["regions"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
            .ok_or("E_TYPE: actual bounded original Motion regions")?;
        let mut counts=0usize;
        for row in rows{
            b.charge(1,c)?;
            let n=row["samples"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual Motion samples")?.len();
            counts=counts.checked_add(n).filter(|n|*n<=maximum).ok_or("E_LIMIT: actual Motion source sample extent")?;
        }
        let mut samples=vector::<Sample>(counts,b)?;
        let mut regions=vector::<Region>(rows.len(),b)?;
        for (row_index,row) in rows.iter().enumerate(){
            let quantity=match row["quantity"].as_str(){
                Some("position")=>Quantity::Position,Some("opacity")=>Quantity::Opacity,Some("color")=>Quantity::Color,
                Some("tracked-position")=>Quantity::TrackedPosition,
                Some("calibrated-marker")=>{
                    let rgb=row["originalMarkerRgb"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual original marker calibration RGB")?;
                    let mut center=[0;3];for (out,in_) in center.iter_mut().zip(rgb){
                        *out=u8::try_from(in_.as_u64().ok_or("E_TYPE: exact original marker color")?)?;
                    }
                    let e=u32::try_from(row["maximumSquaredRgbDistance"].as_u64().ok_or("E_TYPE: calibrated original marker color distance")?)?;
                    let minimum=usize::try_from(row["minimumConnectedMarkerPixels"].as_u64().filter(|v|*v>0)
                        .ok_or("E_TYPE: actual minimum original marker support")?)?;
                    if e>=3*255*255||minimum>max_pixels{return Err("E_LIMIT: distinguishable bounded native marker observer".into());}
                    Quantity::Marker(center,e,minimum)
                },
                _=>return Err("E_TYPE: actual requested Motion observed quantity".into()),
            };
            let minimum_alpha=row["minimumObservedAlphaMass"].as_f64().filter(|n|n.is_finite()&&*n>=0.)
                .ok_or("E_TYPE: nonnegative observed Motion alpha threshold")?;
            let rows=row["samples"].as_array().ok_or("E_TYPE: actual Motion sample records")?;
            let texture=if matches!(quantity,Quantity::TrackedPosition){
                Some(OriginalMotionTexture::admit(&row["textureTracking"],max_pixels,b,c)?)
            }else{None};
            let mut last=None::<usize>;
            for (ordinal,sample) in rows.iter().enumerate(){
                b.charge(1,c)?;
                let frame=usize::try_from(sample["frame"].as_u64().ok_or("E_TYPE: actual displayed frame ordinal")?)?;
                if texture.is_some(){
                    if sample.as_object().is_none_or(|fields|fields.len()!=1)||
                        last.is_some_and(|p|p.checked_add(1)!=Some(frame)){
                        return Err("E_EVIDENCE: original texture tracking takes only a contiguous actual frame range, not positions".into());
                    }
                    last=Some(frame);
                    samples.push(Sample{frame,row:row_index,ordinal,pixels:Vec::new(),measured:None});
                    continue;
                }
                let points=sample["pixels"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_pixels)
                    .ok_or("E_LIMIT: actual Motion sample coordinates")?;
                let mut pixels=vector(points.len(),b)?;
                for point in points{
                    b.charge(1,c)?;
                    let (x,y)=point.as_array().filter(|v|v.len()==2).and_then(|v|Some((v[0].as_u64()?,v[1].as_u64()?)))
                        .ok_or("E_TYPE: actual source pixel coordinate pair")?;
                    pixels.push((u32::try_from(x)?,u32::try_from(y)?));
                }
                b.charge(u64::try_from(pixels.len())?.saturating_mul(64),c)?;
                pixels.sort_unstable();
                if pixels.windows(2).any(|p|p[0]==p[1]){return Err("E_TYPE: duplicate Motion sample coordinate".into());}
                samples.push(Sample{frame,row:row_index,ordinal,pixels,measured:None});
            }
            regions.push(Region{quantity,minimum_alpha,count:rows.len(),texture});
        }
        b.charge(u64::try_from(samples.len())?.saturating_mul(64),c)?;
        samples.sort_unstable_by_key(|sample|(sample.frame,sample.row,sample.ordinal));
        Ok(Self{samples,rows:regions,next:0,extent:None})
    }

    pub(super) fn range(&self)->Result<Range<usize>>{
        let first=self.samples.first().ok_or("E_TYPE: empty Motion raster observation")?;
        let last=self.samples.last().ok_or("E_TYPE: empty Motion raster observation")?;
        Ok(first.frame..last.frame.checked_add(1).ok_or("E_LIMIT: actual requested frame window")?)
    }
    pub(super) fn selected_frames(&self,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
        let mut frames=vector(self.samples.len(),b)?;
        for row in &self.samples{
            b.charge(1,c)?;
            if frames.last()!=Some(&row.frame){frames.push(row.frame);}
        }
        Ok(frames)
    }
    pub(super) fn wants(&self,frame:usize)->bool{
        self.samples.get(self.next).is_some_and(|sample|sample.frame==frame)
    }
    pub(super) fn visit(&mut self,frame:usize,canvas:&RgbaImage,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.samples.get(self.next).is_some_and(|sample|sample.frame<frame){
            return Err("E_CLOCK: a requested actual Motion source frame was not displayed".into());
        }
        while self.wants(frame){
            let sample=&mut self.samples[self.next];
            let extent=canvas.dimensions();
            if self.extent.is_some_and(|prior|prior!=extent){return Err("E_CAPABILITY: changing Motion raster coordinate domain".into());}
            self.extent=Some(extent);
            let region=&mut self.rows[sample.row];
            if let Some(texture)=region.texture.as_mut(){
                let found=texture.observe(canvas,b,c)?;
                let [x,y]=found.unwrap_or([0.;2]);
                sample.measured=Some(([x,y,0.],2,found.is_some()));
                if sample.ordinal+1==region.count{
                    region.texture.take().ok_or("E_INTEGRITY: active original texture tracker")?.release(b);
                }
                self.next+=1;
                continue;
            }
            let mut weight=0f64;let mut values=[0f64;3];
            if let Quantity::Marker(center,distance,minimum)=region.quantity{
                // A centroid across multiple same-color objects is not an
                // original observation. The signed window only proposes
                // pixels; exactly one connected measured support decides.
                let count=sample.pixels.len();
                let scratch=amount(count,64)?;
                b.reserve(u64::try_from(scratch)?)?;
                let mut support=Vec::new();support.try_reserve_exact(count)?;
                for &(x,y) in &sample.pixels{
                    b.charge(48,c)?;
                    if x>=extent.0||y>=extent.1{return Err("E_RANGE: actual calibration marker window outside original raster".into());}
                    let pixel=canvas.get_pixel(x,y).0;
                    let delta=pixel[..3].iter().zip(center).map(|(&a,b)|{let d=i32::from(a)-i32::from(b);(d*d)as u32}).sum::<u32>();
                    if pixel[3]>0&&delta<=distance{
                        support.push((x,y));
                        let alpha=f64::from(pixel[3]);
                        weight+=alpha;values[0]+=alpha*(f64::from(x)+0.5);values[1]+=alpha*(f64::from(y)+0.5);
                    }
                }
                let mut visible=support.len()>=minimum&&weight>region.minimum_alpha*255.;
                if visible{
                    let mut known=vec![false;support.len()];
                    let mut pending=Vec::new();pending.try_reserve_exact(support.len())?;
                    known[0]=true;pending.push(0usize);
                    let mut n=0usize;
                    while let Some(i)=pending.pop(){
                        b.charge(32+4*u64::from(usize::BITS-support.len().leading_zeros()),c)?;
                        n+=1;let (x,y)=support[i];
                        for p in [x.checked_sub(1).map(|x|(x,y)),x.checked_add(1).map(|x|(x,y)),
                            y.checked_sub(1).map(|y|(x,y)),y.checked_add(1).map(|y|(x,y))].into_iter().flatten(){
                            if let Ok(j)=support.binary_search(&p){if !known[j]{known[j]=true;pending.push(j);}}
                        }
                    }
                    visible=n==support.len();
                }
                drop(support);b.release(u64::try_from(scratch)?);
                if visible{values[0]/=weight;values[1]/=weight;}else{values=[0.;3];}
                let reservation=held(&sample.pixels)?;
                sample.pixels=Vec::new();b.release(reservation);
                sample.measured=Some((values,2,visible));self.next+=1;
                continue;
            }
            for &(x,y) in &sample.pixels{
                b.charge(12,c)?;
                if x>=extent.0||y>=extent.1{return Err("E_RANGE: actual Motion sample outside original presentation raster".into());}
                let pixel=canvas.get_pixel(x,y).0;
                let alpha=f64::from(pixel[3]);
                weight+=alpha;
                match region.quantity{
                    Quantity::Position=>{values[0]+=alpha*f64::from(x);values[1]+=alpha*f64::from(y);}
                    Quantity::Color=>{for i in 0..3{values[i]+=alpha*f64::from(pixel[i]);}}
                    Quantity::Opacity=>{},Quantity::Marker(..)|Quantity::TrackedPosition=>unreachable!("compact feature handled separately"),
                }
            }
            let visible=weight>region.minimum_alpha*255.;
            let dimensions=match region.quantity{
                Quantity::Position=>{if visible{values[0]/=weight;values[1]/=weight;}else{values=[0.;3];}2}
                Quantity::Opacity=>{values[0]=weight/(sample.pixels.len()as f64*255.);1}
                Quantity::Color=>{if visible{for value in &mut values{*value/=weight*255.;}}else{values=[0.;3];}3},
                Quantity::Marker(..)|Quantity::TrackedPosition=>unreachable!("compact feature handled separately"),
            };
            let reservation=held(&sample.pixels)?;
            sample.pixels=Vec::new();b.release(reservation);
            sample.measured=Some((values,dimensions,visible));self.next+=1;
        }
        Ok(())
    }

    pub(super) fn finish(self,clocks:Vec<(Time,Option<Time>)>,metadata:Value,bytes:&[u8],
        b:&mut Budget,c:&AtomicBool)->Result<Value>{
        self.finish_hash(clocks,metadata,&sha256(bytes,b,c)?,b,c)
    }

    pub(super) fn finish_hash(self,clocks:Vec<(Time,Option<Time>)>,metadata:Value,source_sha:&str,
        b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if self.next!=self.samples.len(){return Err("E_CLOCK: incomplete original Motion sample frame coverage".into());}
        let (width,height)=self.extent.ok_or("E_CLOCK: no actual original Motion pixels were selected")?;
        let zero=matches!(metadata["container"].as_str(),Some("apng"|"ugoira"|"gif"));
        // Certify the full displayed clock without allocating or returning a full
        // per-frame record tree. Exact selected times survive, not a guessed FPS.
        for (index,(start,declared)) in clocks.iter().copied().enumerate(){
            b.charge(1,c)?;
            let duration=clocks.get(index+1).map(|p|p.0.sub(start)).transpose()?.or(declared)
                .ok_or("E_CLOCK: missing actual final Motion duration")?;
            if duration.n<0||duration.n==0&&!zero{return Err("E_CLOCK: nonordered actual Motion display clock".into());}
        }
        let extent=amount(self.samples.len(),2048)?.checked_add(amount(self.rows.len(),512)?)
            .and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: retained compact Motion observation")?;
        b.reserve(u64::try_from(extent)?)?;
        let mut rows:Vec<Vec<Value>>=self.rows.iter().map(|row|vec![Value::Null;row.count]).collect();
        for sample in self.samples{
            b.charge(8,c)?;
            let (values,n,visible)=sample.measured.ok_or("E_INTEGRITY: missing actual region readback")?;
            let time=clocks.get(sample.frame).ok_or("E_CLOCK: selected original frame ordinal")?.0.value()?;
            let texture=matches!(self.rows[sample.row].quantity,Quantity::TrackedPosition);
            rows[sample.row][sample.ordinal]=json!({"time":time,"value":&values[..n],"visible":vec![visible;n],
                "sourceFrame":sample.frame,"semanticSelection":if texture{"unique-original-texture-correspondence"}
                    else{"owned-region-membership;actual-original-pixel-measurement"}});
            if texture{
                let row=&mut rows[sample.row][sample.ordinal];
                row["hiddenTrajectoryObserved"]=json!(false);
                row["placeholderNotAValueOrObservation"]=json!(!visible);
            }
        }
        Ok(json!({"rows":rows,"width":width,"height":height,"sourceSha256":source_sha,
            "originalFrameCount":clocks.len(),"completeOriginalClockObserved":true,"originalSourcePreserved":true}))
    }
}

#[cfg(test)]
mod future_observation_fixtures{
    use super::*;
    use crate::owned_video::decode;

    #[test]
    fn actual_original_color_marker_is_measured_not_the_window_and_ambiguity_is_not_guessed(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<26);
        let policy=json!({"maximumObservations":12,"maximumPixelsPerObservation":32});
        let pixels=(0..6).flat_map(|x| (0..2).map(move |y|[x,y])).collect::<Vec<_>>();
        let request=json!({"regions":[{"quantity":"calibrated-marker","originalMarkerRgb":[214,30,67],
            "minimumObservedAlphaMass":1.0,"maximumSquaredRgbDistance":32,"minimumConnectedMarkerPixels":2,
            "samples":[{"frame":0,"pixels":pixels},{"frame":1,"pixels":pixels}]}]});
        let mut mark=Observation::admit(&policy,&request,&mut b,&c).unwrap();
        let mut actual=image::RgbaImage::from_pixel(6,2,image::Rgba([20,20,20,255]));
        actual.put_pixel(1,0,image::Rgba([216,30,67,255]));
        actual.put_pixel(2,0,image::Rgba([214,30,67,255]));
        mark.visit(0,&actual,&mut b,&c).unwrap();
        assert_eq!(mark.samples[0].measured,Some(([2.,0.5,0.],2,true)));
        actual.put_pixel(5,1,image::Rgba([214,30,67,255]));
        mark.visit(1,&actual,&mut b,&c).unwrap();
        assert_eq!(mark.samples[1].measured,Some(([0.,0.,0.],2,false)));
    }

    #[test]
    fn actual_unmarked_original_video_tracks_texture_and_leaves_an_explicit_occlusion_gap()->Result<()>{
        let cancel=AtomicBool::new(false);
        let width=18usize;
        let height=9usize;
        let patch=[[[33,183,27],[116,145,194],[73,49,185]],
            [[81,128,226],[178,198,63],[221,62,147]],
            [[73,17,115],[240,133,66],[66,194,71]]];
        let motion=vec![vec![4usize],vec![6],vec![7,10],vec![],vec![11]];
        let frames=motion.iter().map(|centres|{
            let mut out=vec![0_u8;width*height*4];
            for px in out.chunks_exact_mut(4){px.copy_from_slice(&[42,46,39,255]);}
            for &x in centres{for (dy,row) in patch.iter().enumerate(){for (dx,pixel) in row.iter().enumerate(){
                let k=((3+dy)*width+x-1+dx)*4;
                out[k..k+3].copy_from_slice(pixel);
            }}}
            out
        }).collect::<Vec<_>>();
        let mut writer=Budget::new(1<<24,1<<27);
        let duration=json!({"numerator":1,"denominator":5});
        let original=crate::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"mov",
            "layout":"RGBA8","input":"media","plays":1}),&json!({"media":{"width":width,"height":height,
            "frames":frames},"durations":vec![duration;5]}),&mut writer,&cancel)?;
        let bytes=original["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|u8::try_from(n.as_u64().unwrap()))
            .collect::<std::result::Result<Vec<_>,_>>()?;
        let program=json!({"maximumFrames":5,"maximumPixels":width*height*5,"maximumFramePixels":width*height,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":65536,
            "motionObservation":{"maximumObservations":5,"maximumPixelsPerObservation":9}});
        let selection=json!({"regions":[{"quantity":"tracked-position","minimumObservedAlphaMass":0.,
            "samples":(0..5).map(|i|json!({"frame":i})).collect::<Vec<_>>(),
            "textureTracking":{"role":"natural-texture","feature":"observed-fabric",
                "firstFramePixel":[4,4],"patchRadius":1,"maximumStepPixels":4,"maximumSecondDifferencePixels":8,
                "maximumReappearanceFrames":2,"pixelSubdivisions":1,"minimumMeanSquaredContrast":0.001,
                "maximumMeanSquaredPatchError":1e-8,"minimumDistinctMatchSeparation":1e-5,"minimumAlpha":1.0,
                "independentCalibration":{"partition":"protected-independent","revision":"source-tracking-policy",
                    "mediaSha256":"a".repeat(64),"evidenceRoot":"separate-signed-calibration"}}}]});
        let observed=decode(&program,&selection,&bytes,&mut Budget::new(1<<24,1<<28),&cancel)?;
        assert_eq!(observed["sourceSha256"],original["sha256"]);
        assert_eq!(observed["completeOriginalClockObserved"],true);
        assert!(observed.get("frames").is_none());
        let points=&observed["rows"][0];
        assert_eq!(points[0]["value"],json!([4.5,4.5]));
        assert_eq!(points[1]["value"],json!([6.5,4.5]));
        assert_eq!(points[2]["placeholderNotAValueOrObservation"],true);
        assert_eq!(points[3]["visible"],json!([false,false]));
        assert_eq!(points[4]["value"],json!([11.5,4.5]));
        assert_eq!(points[4]["time"],json!({"numerator":4,"denominator":5}));
        assert_eq!(points[4]["hiddenTrajectoryObserved"],false);
        let mut automatic=selection.clone();
        let texture=&mut automatic["regions"][0]["textureTracking"];
        texture["firstFramePixel"]=Value::Null;
        texture["seedRegion"]=json!([2,2,7,7]);
        texture["automaticSeed"]=json!({"maximumCenters":9,"maximumAlternatives":4});
        let from_region=decode(&program,&automatic,&bytes,&mut Budget::new(1<<24,1<<28),&cancel)?;
        let points=&from_region["rows"][0];
        let first=points[0]["value"][0].as_f64().unwrap();
        assert_eq!(points[0]["visible"],json!([true,true]));
        assert_eq!(points[1]["visible"],json!([true,true]));
        assert_eq!(points[1]["value"][0].as_f64().unwrap()-first,2.);
        assert_eq!(points[3]["visible"],json!([false,false]));
        automatic["regions"][0]["textureTracking"]["automaticSeed"]["maximumCenters"]=json!(4);
        assert!(decode(&program,&automatic,&bytes,&mut Budget::new(1<<24,1<<28),&cancel).is_err());
        let mut supplied=selection;
        supplied["regions"][0]["samples"][1]["pixels"]=json!([[9,4]]);
        assert!(decode(&program,&supplied,&bytes,&mut Budget::new(1<<24,1<<28),&cancel).is_err());
        Ok(())
    }

    #[test]
    fn actual_gif_presentation_is_measured_in_two_regions_without_retaining_raster_tensor(){
        let cancel=AtomicBool::new(false);
        // Actual 1×1 two-frame GIF with different source palette indices
        // and delays. Matching fixture stores no renderer output or claim.
        let mut bytes=b"GIF89a".to_vec();
        bytes.extend([1,0,1,0,0x80,0,0,255,0,0,0,255,0]);
        for (delay,data) in [(7u8,0x44u8),(11,0x4c)]{
            bytes.extend([0x21,0xf9,4,0,delay,0,0,0,
                          0x2c,0,0,0,0,1,0,1,0,0,2,2,data,1,0]);
        }
        bytes.push(0x3b);
        let mut limits=Budget::new(1<<20,1<<22);
        let program=json!({"maximumFrames":4,"maximumPixels":4,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":64,
            "motionObservation":{"maximumObservations":4,"maximumPixelsPerObservation":2}});
        let selection=json!({"regions":[
            {"quantity":"color","minimumObservedAlphaMass":0.0,"samples":[{"frame":1,"pixels":[[0,0]]}]},
            {"quantity":"opacity","minimumObservedAlphaMass":0.0,"samples":[{"frame":0,"pixels":[[0,0]]}]}
        ]});
        let actual=decode(&program,&selection,&bytes,&mut limits,&cancel).unwrap();
        assert_eq!(actual["rows"][0][0]["time"],json!({"numerator":7,"denominator":100}));
        assert_eq!(actual["rows"][0][0]["value"],json!([0.0,1.0,0.0]));
        assert_eq!(actual["rows"][1][0]["value"],json!([1.0]));
        assert_eq!(actual["originalFrameCount"],2);
        assert!(actual.get("frames").is_none());
        let mut wrong=selection;
        wrong["regions"][1]["samples"][0]["frame"]=json!(2);
        let mut other=Budget::new(1<<20,1<<22);
        assert!(decode(&program,&wrong,&bytes,&mut other,&cancel).is_err());
    }
}
