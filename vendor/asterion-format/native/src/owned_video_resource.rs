//! Exact video projections use the same immutable resource descriptor,
//! read authority, cancellation and memory/work partition as image/audio.
use crate::{operative::Budget,owned_inference,owned_video::{ImageByteSource,decode_packet_window},Result};
use super::image_resource::CachedResource;
use serde_json::Value;
use sha2::{Digest,Sha256};
fn positive(v:&Value,key:&str)->Result<u64>{v[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_TYPE: explicit bounded video {key}").into())}
pub(crate) fn condition<'b>(q:&Value,info:&Value,b:&mut Budget<'b>,read:impl FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>)->Result<Value>{
    b.check()?;let size=positive(info,"size")?;
    if size>positive(q,"maximumSourceBytes")?{return Err("E_RESOURCE_EXHAUSTED: exact original video byte extent".into());}
    let expected=info["sha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_INTEGRITY: immutable original video SHA-256 required")?;
    let phase=q["mode"]=="phase-window";let loop_capture=q["mode"]=="loop-window";
    let temporal=q["mode"]=="temporal-flow";
    if (phase||loop_capture||temporal)&&q["expectedSourceSha256"].as_str()!=Some(expected){
        return Err("E_BINDING: signed original capture digest and resource descriptor differ".into());
    }
    let mime=info["mime"].as_str().ok_or("E_TYPE: original video MIME")?;
    for name in ["maximumFrames","maximumPixels","maximumFramePixels","maximumMetadataBytes","maximumEncodedFrameBytes"]{
        positive(q,name)?;
        if temporal&&q["captureProgram"][name]!=q[name]{
            return Err("E_BINDING: original temporal projection must use the exact admitted codec limits".into());
        }
    }
    if temporal&&q["captureProgram"]["layout"]!="animation-original-temporal-flow"{
        return Err("E_TYPE: actual original temporal observation program".into());
    }
    let available=b.limits.memory_bytes;let read_cap=available/3;let numeric_cap=available-read_cap;
    let block=usize::try_from((1u64<<20).min(read_cap/8).min(b.limits.output_bytes))?;
    if block==0||read_cap<131072{return Err("E_BUDGET: bounded original video range cache".into());}
    let limit=b.limits.work;let remaining=limit.checked_sub(b.work).ok_or("E_LIMIT: original video work")?;
    let read_work=remaining/2;let numeric_work=remaining-read_work;let cancel=b.cancellation();
    let scope_limits=b.limits.clone();
    let mut numeric=owned_inference::Budget::new(numeric_cap,numeric_work);
    b.limits.work=b.work.checked_add(read_work).ok_or("E_LIMIT: original video read work")?;
    let outcome=(||->Result<Value>{
        let mut source=CachedResource::new(usize::try_from(size)?,block,read_cap-(block as u64)*3,b,read);
        let mut raw=Vec::new();raw.try_reserve_exact(block)?;raw.resize(block,0);
        let mut hash=Sha256::new();let mut at=0usize;
        while at<source.len(){let n=block.min(source.len()-at);source.read_at(at,&mut raw[..n])?;
            source.charge_work((n as u64).div_ceil(16)+1)?;hash.update(&raw[..n]);at+=n;}
        drop(raw);let sha=format!("{:x}",hash.finalize());
        if !sha.eq_ignore_ascii_case(expected){return Err("E_INTEGRITY: authenticated original video SHA-256 mismatch".into());}
        if temporal{
            let proof=crate::owned_animation_windows::observe_temporal_capture(
                &q["captureProgram"],&serde_json::json!({"witnessId":q["witnessId"],"track":q["track"],"mime":mime}),
                Some((&mut source,sha.as_str())),&scope_limits,&mut numeric,cancel)?;
            return Ok(serde_json::json!({"observation":proof}));
        }
        let mut result=decode_packet_window(q,&mut source,&sha,&mut numeric,cancel)?;
        let container=result["native"]["source"]["container"].as_str().ok_or("E_INTEGRITY: actual original video container")?;
        let admitted=match container{
            "gif"=>matches!(mime,"image/gif"|"video/gif"),
            "apng"=>matches!(mime,"image/png"|"image/apng"|"video/apng"),
            "ugoira"=>matches!(mime,"application/zip"|"application/x-zip-compressed"|"application/x-ugoira"|"application/ugoira"|"video/ugoira"),
            "ivf"=>matches!(mime,"video/ivf"|"video/x-ivf"|"video/vp8"),
            "webm"=>matches!(mime,"video/webm"|"audio/webm"|"video/x-matroska"),
            "matroska"=>matches!(mime,"video/x-matroska"|"video/matroska"|"video/webm"),
            "quicktime"=>matches!(mime,"video/quicktime"|"video/mp4"|"application/mp4"|"video/x-quicktime"),
            _=>false
        };
        if !admitted&&mime!="application/octet-stream"{return Err("E_INTEGRITY: original video MIME/container disagreement".into());}
        if (phase||loop_capture)&&!matches!((container,mime),("quicktime","video/quicktime"|"video/mp4")|("webm","video/webm")|("ivf","video/x-ivf")){
            return Err("E_TYPE: authenticated packet-timed video MIME required for signed capture".into());
        }
        if loop_capture{
            let proof=crate::owned_animation_windows::observe_original_loop(&result,q,&q["loopObservation"],&mut numeric,cancel)?;
            return Ok(serde_json::json!({"observation":proof}));
        }
        if phase{
            if q["alignment"]["mime"]!=mime{
                return Err("E_BINDING: signed original phase input and authenticated MIME differ".into());
            }
            return crate::owned_animation_phase_acquisition::project_window(&mut result,&q["alignment"],&q["phaseAcquisition"],&mut numeric,cancel);
        }
        Ok(result)
    })();
    b.limits.work=limit;b.record_observed(numeric.work,0,true)?;
    let result=outcome?;b.check()?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    #[test]
    fn exact_phase_window_reads_original_picture_bytes_and_preserves_full_clock()->Result<()>{
        use crate::owned_codec::{movie_clock,movie_header,movie_table,png};
        let red=[255u8,0,0,255];let green=[0u8,255,0,255];let blue=[0u8,0,255,255];
        let yellow=[255u8,255,0,255];
        let pictures=[png(&red,1,1)?,png(&green,1,1)?,png(&blue,1,1)?,png(&yellow,1,1)?];
        let mut raw=movie_header()?;
        let mut offsets=Vec::new();let mut sizes=Vec::new();
        // These are actual sample bytes with container-declared rational
        // durations, never caller-asserted or synthesized phase samples.
        let payload=pictures.iter().map(Vec::len).sum::<usize>();
        raw.extend(u32::try_from(payload+8)?.to_be_bytes());raw.extend(b"mdat");
        for pic in pictures{
            offsets.push(u64::try_from(raw.len())?);sizes.push(u32::try_from(pic.len())?);raw.extend(pic);
        }
        let d=serde_json::json!({"numerator":1,"denominator":5});
        let (scale,ticks,duration)=movie_clock(4,&serde_json::json!([d,d,d,d]))?;
        raw.extend(movie_table(1,1,scale,&ticks,duration,&offsets,&sizes)?);
        let sha=format!("{:x}",Sha256::digest(&raw));
        let info=serde_json::json!({"size":raw.len(),"sha256":sha,"mime":"video/quicktime"});
        let mut q=serde_json::json!({"mode":"phase-window","expectedSourceSha256":sha,
            "maximumSourceBytes":65536,"maximumFrames":4,"maximumPixels":2,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024,"track":1,
            "phaseAcquisition":{"width":1,"height":1,"channels":3,"windowFrames":2,"codecFactor":1},
            "alignment":{"mime":"video/quicktime","startFrame":1,"phaseZeroFrame":1,"terminalFrame":3,
                "phaseZeroTime":d,"terminalTime":{"numerator":3,"denominator":5},"periodFrames":2,"cadence":d}});
        let c=std::sync::atomic::AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:16<<20,..Default::default()},&c);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
        let observed=condition(&q,&info,&mut budget(),read)?;
        assert_eq!(observed["media"]["shape"],serde_json::json!([1,3,2,1,1]));
        assert_eq!(observed["media"]["values"],serde_json::json!([-1.,-1.,1.,-1.,-1.,1.]));
        assert_eq!(observed["observation"]["sourceSha256"],sha);
        assert_eq!(observed["observation"]["materializedSourcePixelFrames"],2);
        assert_eq!(observed["observation"]["terminalFrame"],3);
        assert_eq!(observed["observation"]["startTime"],d);
        assert_eq!(observed["observation"]["endTime"],serde_json::json!({"numerator":2,"denominator":5}));
        q["alignment"]["terminalTime"]=serde_json::json!({"numerator":4,"denominator":5});
        assert!(condition(&q,&info,&mut budget(),read).is_err());
        q["alignment"]["terminalTime"]=serde_json::json!({"numerator":3,"denominator":5});
        q["expectedSourceSha256"]=serde_json::json!("0".repeat(64));
        assert!(condition(&q,&info,&mut budget(),read).is_err());

        // The acquired evidence path gets an unpadded local clock without
        // weakening the complete original commitment or legacy API.
        let mut compact=serde_json::json!({"mode":"describe","track":1,
            "maximumSourceBytes":65536,"maximumFrames":4,"maximumPixels":4,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let full=condition(&compact,&info,&mut budget(),read)?;
        assert_eq!(full["positions"].as_array().unwrap().len(),4);
        compact["mode"]=serde_json::json!("window");
        compact["origin"]=serde_json::json!([0,3,0,0]);compact["conditioningExtent"]=serde_json::json!([4,2,1,1]);
        compact["clockWindowOnly"]=Value::Bool(true);
        let clipped=condition(&compact,&info,&mut budget(),read)?;
        assert_eq!(clipped["positions"],serde_json::json!([full["positions"][3]]));
        assert_eq!(clipped["durations"],serde_json::json!([full["durations"][3]]));
        assert_eq!(clipped["native"]["declaredDurations"],serde_json::json!([full["native"]["declaredDurations"][3]]));
        assert_eq!(clipped["native"]["frameClockDigest"],full["native"]["frameClockDigest"]);
        assert_eq!(clipped["native"]["clockWindow"],serde_json::json!({"firstFrame":3,"frameCount":1,
            "clockDigest":full["native"]["frameClockDigest"],"digestCoversFullSource":true}));
        assert_eq!(clipped["native"]["conditioning"]["validExtent"],serde_json::json!([4,1,1,1]));
        compact["clockWindowOnly"]=Value::Bool(false);
        let legacy=condition(&compact,&info,&mut budget(),read)?;
        assert_eq!(legacy["positions"],full["positions"]);
        assert!(legacy["native"].get("clockWindow").is_none());
        Ok(())
    }

    #[test]
    fn exact_loop_window_uses_independent_terminal_and_every_actual_interior_raster()->Result<()>{
        use crate::owned_codec::{movie_clock,movie_header,movie_table,png};
        let rgba=|value|[value,0u8,0,255];
        let pictures=[0u8,50,100,150,255,150,100,50,0]
            .into_iter().map(|value|png(&rgba(value),1,1)).collect::<Result<Vec<_>>>()?;
        let mut raw=movie_header()?;
        let payload=pictures.iter().map(Vec::len).sum::<usize>();
        raw.extend(u32::try_from(payload+8)?.to_be_bytes());raw.extend(b"mdat");
        let (mut offsets,mut sizes)=(Vec::new(),Vec::new());
        for pic in pictures{
            offsets.push(u64::try_from(raw.len())?);sizes.push(u32::try_from(pic.len())?);raw.extend(pic);
        }
        let d=serde_json::json!({"numerator":1,"denominator":1});
        let (scale,ticks,duration)=movie_clock(9,&serde_json::json!(vec![d;9]))?;
        raw.extend(movie_table(1,1,scale,&ticks,duration,&offsets,&sizes)?);
        let sha=format!("{:x}",Sha256::digest(&raw));
        let info=serde_json::json!({"size":raw.len(),"sha256":sha,"mime":"video/quicktime"});
        let mut q=serde_json::json!({"mode":"loop-window","expectedSourceSha256":sha,
            "maximumSourceBytes":65536,"maximumFrames":9,"maximumPixels":9,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024,"track":1,
            "loopWitness":{"schema":"asterion.planar-loop-boundary-observation/1",
                "terminalRole":"independently-observed-terminal","width":1,"height":1,"firstFrame":1,"terminalFrame":7,
                "firstTime":{"numerator":1,"denominator":1},"terminalTime":{"numerator":7,"denominator":1}},
            "loopObservation":{"minimumProbeSeconds":0.5,"maximumProbeSeconds":2.,"maximumStencilCondition":2.}});
        let c=std::sync::atomic::AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:16<<20,..Default::default()},&c);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
        let range=condition(&q,&info,&mut budget(),read)?;
        let mut numeric=owned_inference::Budget::new(16<<20,10_000_000);
        let complete=crate::owned_video::decode(&q,&q,&raw,&mut numeric,&c)?;
        let expected=crate::owned_animation_windows::observe_original_loop(&complete,&q,&q["loopObservation"],&mut numeric,&c)?;
        // Compare numeric metrics/actual timestamps, not changed receipt
        // wording for the actual source codec/raster representation.
        for key in ["sourceSha256","clock","positionDifference","velocityDifference","startStencilDifference",
                    "terminalStencilDifference","startVelocityDigest","terminalVelocityDigest","maximumObservedInteriorSampleChange"]{
            assert_eq!(range["observation"][key],expected[key]);
        }
        assert_eq!(range["observation"]["clock"]["sourceFrameIndices"],serde_json::json!([1,2,3,5,6,7]));
        assert!(range["observation"]["maximumObservedInteriorSampleChange"].as_f64().unwrap()>1.5);
        q["loopWitness"]["terminalTime"]=serde_json::json!({"numerator":8,"denominator":1});
        assert!(condition(&q,&info,&mut budget(),read).is_err());
        Ok(())
    }

    #[test]
    fn exact_original_gif_window_retains_only_selected_frame_samples_and_clock()->Result<()>{
        let raw=b"GIF89a\x01\x00\x01\x00\x80\x00\x00\xff\x00\x00\x00\x00\xff\x21\xf9\x04\x00\x07\x00\x00\x00\x2c\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02\x44\x01\x00\x3b";
        let info=serde_json::json!({"size":raw.len(),"sha256":format!("{:x}",Sha256::digest(raw)),"mime":"image/gif"});
        let mut q=serde_json::json!({"mode":"describe","maximumSourceBytes":65536,"maximumFrames":4,"maximumPixels":16,
            "maximumFramePixels":4,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:16<<20,..Default::default()},&c);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
        let desc=condition(&q,&info,&mut b,read)?;
        assert_eq!(desc["frames"]["shape"],serde_json::json!([1,4,1,1,1]));
        assert!(desc["frames"].get("values").is_none());
        assert_eq!(desc["durations"],serde_json::json!([{"numerator":7,"denominator":100}]));
        q["mode"]=serde_json::json!("window");q["origin"]=serde_json::json!([0,0,0,0]);q["conditioningExtent"]=serde_json::json!([4,2,1,1]);
        let tile=condition(&q,&info,&mut b,read)?;
        assert_eq!(tile["native"]["conditioning"]["validExtent"],serde_json::json!([4,1,1,1]));
        assert_eq!(tile["frames"]["values"],serde_json::json!([1.,0.,-1.,0.,-1.,0.,1.,0.]));
        assert_eq!(tile["native"]["frameClockDigest"],desc["native"]["frameClockDigest"]);
        q["track"]=serde_json::json!(1);
        assert!(condition(&q,&info,&mut b,read).is_err());
        q["track"]=serde_json::json!(0);
        let mut wrong=info.clone();wrong["sha256"]=serde_json::json!("0".repeat(64));
        assert!(condition(&q,&wrong,&mut b,read).is_err());Ok(())
    }
    #[test]
    fn actual_gif_temporal_windows_preserve_unequal_presentation_and_disposal()->Result<()>{
        // Actual GIF89a with offset patches, a transparent index, and restore
        // to previous between unequal 40, 120 and 80 ms frame durations.
        let raw=b"\x47\x49\x46\x38\x39\x61\x03\x00\x02\x00\x81\x00\x00\xff\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x21\xff\x0b\x4e\x45\x54\x53\x43\x41\x50\x45\x32\x2e\x30\x03\x01\x00\x00\x00\x21\xf9\x04\x04\x04\x00\x00\x00\x2c\x00\x00\x00\x00\x03\x00\x02\x00\x00\x08\x06\x00\x01\x08\x1c\x18\x10\x00\x21\xf9\x04\x0d\x0c\x00\x02\x00\x2c\x01\x00\x00\x00\x01\x00\x01\x00\x81\xff\x00\x00\x00\xff\x00\x00\x00\x00\x00\x00\x00\x08\x04\x00\x03\x04\x04\x00\x21\xf9\x04\x05\x08\x00\x02\x00\x2c\x01\x00\x00\x00\x02\x00\x02\x00\x81\xff\x00\x00\x00\x00\xff\x00\x00\x00\x00\x00\x00\x08\x07\x00\x01\x08\x10\x10\x20\x20\x00\x3b";
        let info=serde_json::json!({"size":raw.len(),"sha256":format!("{:x}",Sha256::digest(raw)),"mime":"image/gif"});
        let mut q=serde_json::json!({"mode":"describe","maximumSourceBytes":65536,"maximumFrames":4,"maximumPixels":64,
            "maximumFramePixels":16,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let c=std::sync::atomic::AtomicBool::new(false);
        let budget=||Budget::new(Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:16<<20,..Default::default()},&c);
        let read=|a:u64,z:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,z-a)?;Ok(raw[a as usize..z as usize].to_vec())};
        let desc=condition(&q,&info,&mut budget(),read)?;
        let seconds=|r:&Value|r["numerator"].as_f64().unwrap()/r["denominator"].as_f64().unwrap();
        assert_eq!(desc["positions"].as_array().unwrap().iter().map(seconds).collect::<Vec<_>>(),vec![0.,0.04,0.16]);
        assert_eq!(desc["durations"].as_array().unwrap().iter().map(seconds).collect::<Vec<_>>(),vec![0.04,0.12,0.08]);
        q["mode"]=serde_json::json!("window");q["origin"]=serde_json::json!([0,1,0,0]);q["conditioningExtent"]=serde_json::json!([4,2,2,3]);q["clockWindowOnly"]=serde_json::json!(true);
        let window=condition(&q,&info,&mut budget(),read)?;
        assert_eq!(window["positions"],serde_json::json!([desc["positions"][1],desc["positions"][2]]));
        assert_eq!(window["native"]["frameClockDigest"],desc["native"]["frameClockDigest"]);
        let pixels=window["frames"]["values"].as_array().unwrap();
        // Frame 1 has one green pixel. Frame 2 restores its old red pixel
        // before the final blue patch. The stored data are signed-unit RGBA.
        assert_eq!(pixels[1],-1.0);assert_eq!(pixels[12+1],1.0);
        assert_eq!(pixels[6+1],1.0);assert_eq!(pixels[12+6+1],-1.0);
        assert_eq!(pixels[24+6+5],1.0);
        assert_eq!(window,condition(&q,&info,&mut budget(),read)?);
        Ok(())
    }

}
