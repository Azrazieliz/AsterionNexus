//! Direct light/ambient metering on the actual E04 clip clock. No candidate
//! derived from an authored view is accepted as an independent original.
use super::{json,light_timeline as timing,Result,Value};
use crate::{owned_inference::Budget,scene_camera_dolly::{camera_basis,normalized}};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};

fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: measured light array".into())}
fn sha(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||(b'a'..=b'f').contains(&x)))
    .ok_or_else(||"E_EVIDENCE: signed light calibration digest".into())}
fn array(q:[f32;4])->Result<[f32;3]>{Ok(camera_basis(normalized(q)?)[2].map(|v|v as f32))}
struct Meter{id:String,look:[f32;4],direction:[f32;3],radiance:[f32;3]}
struct Original{pin:Value,calibration:String,fit:bool,time:Value,key:[u64;2],
    ambient:[f32;3],meters:Vec<Meter>,spectral:f64,angular:f64}
fn read(raw:&Value,frame:&Value,b:&mut Budget,c:&AtomicBool)->Result<Original>{
    let out=b.with_live_scope(|b|{
        if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: exact original light-meter bytes".into());}
        let (v,digest)=super::volume_acquisition::parse_original(raw,b,c)?;
        b.reserve(crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let pin=&raw["resourcePin"];
        if raw["sha256"]!=digest.as_str()||pin["sha256"]!=digest.as_str()||
            ["namespace","revision","object"].iter().any(|role|pin.get(*role).and_then(Value::as_str).is_none_or(str::is_empty))||
            v["schema"]!="asterion.e04-metered-spatial-light-original/1"||v["frame"]!=*frame||
            v["model"]!="absolute-linear-ambient-and-distant-directional-unclipped"{
            return Err("E_EVIDENCE: verified actual linear light-meter original in the same world frame".into());
        }
        let fit=match v["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,_=>return Err("E_EVIDENCE: signed light-meter partition".into())};
        let key=timing::exact_time(&v["time"])?;
        let led=rows(&v["directional"])?;
        if led.len()>32{return Err("E_LIMIT: bounded calibrated distant emitter bank".into());}
        let mut meters=Vec::new();let mut ids=BTreeSet::new();
        for light in led{
            b.charge(256,c)?;
            let id=light["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: calibrated emitter identity")?;
            if !ids.insert(id){return Err("E_EVIDENCE: repeated emitter in measured view".into());}
            let look=timing::orientation(&light["orientation"])?;
            meters.push(Meter{id:id.to_owned(),look,direction:array(look)?,radiance:timing::tuple(&light["radiance"])?});
        }
        let uncertainty=|key:&str,max:f64|v[key].as_f64().filter(|n|*n>0.&&*n<=max)
            .ok_or("E_EVIDENCE: finite signed light-meter calibration uncertainty");
        Ok(Original{pin:pin.clone(),calibration:sha(&v["calibrationSha256"])?.to_owned(),fit,time:v["time"].clone(),
            key,ambient:timing::tuple(&v["ambientLinearRgb"])?,meters,
            spectral:uncertainty("maximumLinearRgbError",0.05)?,angular:uncertainty("maximumDirectionalChordError",0.05)?})
    })?;
    b.reserve(4096u64.checked_add((out.meters.len() as u64).checked_mul(768).ok_or("E_LIMIT: measured emitters")?)
        .ok_or("E_LIMIT: calibrated original retention")?)?;
    Ok(out)
}
pub(crate) fn prepare(view:&Value,frame:&Value,duration:&Value,originals:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        if !view.is_object()||frame.as_str().is_none_or(str::is_empty){
            return Err("E_BINDING: calibrated E04 lighting needs an explicit real scene view and named world frame".into());
        }
        let end=timing::exact_time(duration)?;
        let raws=rows(originals)?;
        if !(3..=64).contains(&raws.len()){return Err("E_LIMIT: bounded fit and independent light-meter acquisitions".into());}
        let mut sources=Vec::new();let mut digests=BTreeSet::new();let mut calibrations=BTreeSet::new();let mut clocks=BTreeSet::new();
        for raw in raws{
            let source=read(raw,frame,b,c)?;
            if timing::compare(source.key,end)==Ordering::Greater||!digests.insert(source.pin["sha256"].as_str().ok_or("E_EVIDENCE: light meter pin")?.to_owned())||
                !calibrations.insert(source.calibration.clone())||!clocks.insert(source.key){
                return Err("E_EVIDENCE: distinct signed light-meter evidence within actual sampled clip".into());
            }
            sources.push(source);
        }
        sources.sort_by(|a,z|timing::compare(a.key,z.key));
        let fit=sources.iter().filter(|s|s.fit).collect::<Vec<_>>();
        if fit.len()<2||sources.len()==fit.len()||fit[0].key!=[0,1]||fit[fit.len()-1].key!=end{
            return Err("E_EVIDENCE: measured fit covers both exact clip endpoints and separate intermediate holdout".into());
        }
        let first=fit[0];
        let fit_lanes=(first.meters.len() as u64).checked_mul(fit.len() as u64).ok_or("E_LIMIT: fitted calibrated light lanes")?;
        b.reserve(fit_lanes.checked_mul(3072).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained fitted calibrated light lanes")?)?;
        b.charge(fit_lanes.checked_mul(128).ok_or("E_LIMIT: actual source light lanes")?,c)?;
        if sources.iter().any(|s|!s.meters.iter().map(|m|&m.id).eq(first.meters.iter().map(|m|&m.id))){
            return Err("E_BINDING: exact emitter catalog and slot identity across all measured conditions".into());
        }
        let times=fit.iter().map(|v|&v.time).collect::<Vec<_>>();
        let mut lights=Vec::new();
        for (slot,meter) in first.meters.iter().enumerate(){
            let mut row=json!({"direction":meter.direction,"radiance":meter.radiance});
            if fit.iter().any(|v|v.meters[slot].radiance!=meter.radiance){
                row["radianceTrack"]=json!({"schema":"asterion.native-directional-radiance-track/1","times":times,
                    "interpolation":"linear","radiances":fit.iter().map(|v|v.meters[slot].radiance).collect::<Vec<_>>()});
            }
            if fit.iter().any(|v|v.meters[slot].direction!=meter.direction){
                row["orientationTrack"]=json!({"schema":"asterion.native-directional-orientation-track/1","times":times,
                    "interpolation":"linear","orientations":fit.iter().map(|v|v.meters[slot].look).collect::<Vec<_>>()});
            }
            lights.push(row);
        }
        let ambient_present=fit.iter().any(|v|v.ambient!=[0.;3]);
        let mut light=json!({"ambient":first.ambient,"directional":lights,"exposure":1,"toneMap":"linear"});
        if fit.iter().any(|v|v.ambient!=first.ambient){
            light["ambientTrack"]=json!({"schema":"asterion.native-ambient-radiance-track/1","times":times,
                "interpolation":"linear","radiances":fit.iter().map(|v|v.ambient).collect::<Vec<_>>()});
        }
        if let Some(shadow)=view.pointer("/lighting/directionalShadow"){
            light["directionalShadow"]=shadow.clone();
        }
        let clip=json!({"times":[fit[0].time,fit[fit.len()-1].time]});
        let mut observed=Vec::new();
        let mut altered=0u64;
        for original in sources.iter().filter(|s|!s.fit){
            let meters=fit_lanes.checked_mul(256).ok_or("E_LIMIT: independently observed light replay")?;
            b.charge(meters.checked_add(512).ok_or("E_LIMIT: measured replay optics")?,c)?;
            let mut direct=first.meters.iter().map(|m|(m.direction,m.radiance)).collect::<Vec<_>>();
            let mut ambient=first.ambient;
            let time=original.key[0] as f64/original.key[1] as f64;
            timing::sample(&light,&clip,&original.time,time,&mut direct,&mut ambient,c)?;
            let spectral=|v:[f32;3],w:[f32;3]|v.into_iter().zip(w).map(|(v,w)|(f64::from(v)-f64::from(w)).abs()).fold(0.,f64::max);
            let mut difference=spectral(ambient,original.ambient);let mut angle=0f64;
            for ((direction,radiance),meter) in direct.iter().zip(&original.meters){
                difference=difference.max(spectral(*radiance,meter.radiance));
                angle=angle.max(direction.into_iter().zip(meter.direction)
                    .map(|(&a,z)|(f64::from(a)-f64::from(z)).powi(2)).sum::<f64>().sqrt());
            }
            if difference>original.spectral||angle>original.angular{
                return Err("E_UNACCEPTED: actual clip light curves disagree with an independently metered intermediate original".into());
            }
            if spectral(ambient,first.ambient)>original.spectral||direct.iter().zip(&first.meters).any(|((d,r),m)|
                spectral(*r,m.radiance)>original.spectral||spectral(*d,m.direction)>original.angular){altered+=1;}
            observed.push(json!({"original":original.pin,"calibrationSha256":original.calibration,
                "sourceTime":original.time,"maximumSpectralResidual":difference,"maximumDirectionalChordResidual":angle}));
        }
        if altered==0{return Err("E_UNIDENTIFIED: held-out originals do not establish changing lighting".into());}
        light["measuredLightObservation"]=json!({"schema":"asterion.e04-measured-clip-light/1",
            "fit":fit.iter().map(|o|json!({"original":o.pin,"calibrationSha256":o.calibration,"sourceTime":o.time})).collect::<Vec<_>>(),
            "heldout":observed,"heldoutUsedForFitting":false,"ambientNotRepresentedByStandardPunctualLights":ambient_present,
            "continuousLaw":"piecewise-linear linear-light RGB and shortest-path directional quaternion",
            "materialAuthorityUnchanged":true});
        let bytes=crate::native_program::value_bytes(view,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes)?;
        let mut out=view.clone();out["lighting"]=light;Ok(out)
    })?;
    b.reserve(crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(out)
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn independently_measured_changes_drive_native_exact_clock_and_withhold_unportable_ambient()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(64<<20,10_000_000);
        let source=|key:i32,fit:bool,ambient:f64,direct:f64|->Result<Value>{
            let time=if key==1{json!({"numerator":0,"denominator":1})}
                else if key==2{json!({"numerator":1,"denominator":1})}else{json!({"numerator":1,"denominator":2})};
            let bytes=serde_json::to_vec(&json!({"schema":"asterion.e04-metered-spatial-light-original/1","frame":"studio",
                "model":"absolute-linear-ambient-and-distant-directional-unclipped","partition":if fit{"fit"}else{"heldout"},
                "calibrationSha256":format!("{key:064x}"),"time":time,"ambientLinearRgb":[ambient,0,0],
                "directional":[{"id":"key","orientation":[0,0,0,1],"radiance":[direct,0,0]}],
                "maximumLinearRgbError":0.001,"maximumDirectionalChordError":0.001}))?;
            let hash=super::super::hash(&bytes);
            Ok(json!({"bytes":{"nativeBytes":bytes},"sha256":hash,"resourcePin":{
                "sha256":hash,"namespace":"meter","revision":"authorized","object":format!("sample-{key}")}}))
        };
        let a=source(1,true,0.1,0.25)?;let z=source(2,true,0.5,0.75)?;let mid=source(3,false,0.3,0.5)?;
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let view=prepare(&json!({"background":[4,5,6,255]}),&json!("studio"),&end,&json!([a,z,mid]),&mut b,&c)?;
        let light=&view["lighting"];
        assert_eq!(light["measuredLightObservation"]["heldoutUsedForFitting"],false);
        assert_eq!(light["measuredLightObservation"]["ambientNotRepresentedByStandardPunctualLights"],true);
        let mut ambient=[0.1,0.,0.];let mut directional=[([0.,0.,1.],[0.25,0.,0.])];
        timing::sample(light,&json!({"times":[start,end]}),&json!({"numerator":1,"denominator":2}),0.5,&mut directional,&mut ambient,&c)?;
        assert!((ambient[0]-0.3).abs()<1e-6);assert_eq!(directional[0].1,[0.5,0.,0.]);
        let portable=crate::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"scene","optionalMechanicalExport":true}),
            &json!({"scene":{"timeline":{"coordinatePath":{}},"explicitNativeViewLighting":light}}),&mut b,&c)?;
        assert_eq!(portable["state"],"unavailable");
        assert!(portable["status"]["reason"].as_str().is_some_and(|v|v.contains("measured ambient")));
        let mut b=Budget::new(64<<20,10_000_000);
        assert!(prepare(&json!({}),&json!("studio"),&end,&json!([a,z,source(3,false,0.7,0.5)?]),&mut b,&c).is_err());
        Ok(())
    }
}
