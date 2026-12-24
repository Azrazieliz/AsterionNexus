//! Optional E01 learned analytic construction as a genuine foundation
//! alternative. Only a signed ordinary drawing production interface may
//! supply the proposal, solver, raster and exact source evidence.
use super::*;
use image::ImageDecoder;
use sha2::{Digest as _,Sha256};

impl NativeSession{
    fn artwork_drawing_defaults(&self,operation:&str,b:&mut Budget<'_>)->Result<Value>{
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_UNAVAILABLE: acquired drawing profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_UNAVAILABLE: acquired drawing production profile")?;
        let mut defaults=None;
        for id in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.branch()?;
            let id=id.as_str().ok_or("E_INTEGRITY: signed production interface reference")?;
            let row=self.source.record("objects",id,b)?.ok_or("E_INTEGRITY: signed production interface")?;
            let data=&row["payload"];
            if row["type"]!="owned:production-interface"||data["actions"]["produce"]["operation"]!=operation{continue;}
            if data["actions"]["produce"]["mode"]!="creative"||!data["inputDefaults"].is_object()||defaults.is_some(){
                return Err("E_INTEGRITY: ambiguous acquired drawing production defaults".into());
            }
            defaults=Some(data["inputDefaults"].clone());
        }
        defaults.ok_or_else(||"E_UNAVAILABLE: no signed ordinary drawing foundation interface".into())
    }
    pub(super) fn artwork_analytic_foundation(&self,q:&Value,label:&str,w:usize,h:usize,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let operation=format!("produce/drawing/{label}");
        if !self.source.reader.manifest().manifest.exports.contains_key(&operation){
            return Err("E_UNAVAILABLE: selected Artwork head has no independently acquired analytic construction".into());
        }
        let mut inputs=self.artwork_drawing_defaults(&operation,b)?;
        inputs["instruction"]=q["instruction"].clone();
        inputs["seed"]=q["seed"].clone();inputs["revision"]=json!(self.source.revision());
        // Ordinary signed production defaults remain intact. This is the
        // actual previously resolved native Character/Theme/Style context,
        // never a fabricated drawing, a different model or a manual override.
        if inputs.get("nativeConstruction").is_some(){
            inputs["nativeConstruction"]=q.get("artworkConstruction").cloned().unwrap_or(Value::Null);
        }
        let mut invocation=self.invoke_metered(&json!({"operation":operation,"inputs":inputs}),b,cancel.clone())?;
        if invocation["namespace"]!=self.source.namespace()||invocation["revision"]!=self.source.revision(){
            return Err("E_STALE: acquired drawing producer changed".into());
        }
        self.check_output_retention(&invocation["dependencies"],"export",cancel)?;
        let result=invocation["result"].take();
        let artifacts=result["artifacts"].as_array().ok_or("E_UNAVAILABLE: acquired drawing has no actual raster")?;
        if result["state"]!="unaccepted-candidate"||artifacts.len()!=1||artifacts[0]["mime"]!="image/png"{
            return Err("E_UNAVAILABLE: no realized acquired analytic drawing candidate".into());
        }
        let artifact=&artifacts[0];
        let bytes=artifact["bytes"]["nativeBytes"].as_array().ok_or("E_INTEGRITY: acquired drawing PNG bytes")?;
        let area=w.checked_mul(h).ok_or("E_LIMIT: drawing foundation extent")?;
        let required=(area as u64).checked_mul(40).and_then(|n|n.checked_add(bytes.len()as u64)).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: drawing foundation workspace")?;
        if required>b.limits.memory_bytes||required>self.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: exact acquired drawing PNG decode".into());}
        let _held=self.reserve_external(required)?;
        b.charge(bytes.len()as u64*8+area as u64*64,0)?;
        let png=bytes.iter().map(|v|->Result<u8>{Ok(u8::try_from(v.as_u64().ok_or("E_TYPE: drawing PNG octet")?)?)}).collect::<Result<Vec<_>>>()?;
        let png_sha=format!("{:x}",Sha256::digest(&png));
        if artifact["sha256"]!=png_sha{return Err("E_INTEGRITY: acquired analytic raster digest changed".into());}
        let decoder=image::codecs::png::PngDecoder::new(std::io::Cursor::new(&png))?;
        let (dw,dh)=decoder.dimensions();
        if (dw as usize,dh as usize)!=(w,h)||decoder.total_bytes()>area as u64*8{
            return Err("E_UNAVAILABLE: acquired analytic foundation has a different native raster extent".into());
        }
        let rgba=image::DynamicImage::from_decoder(decoder)?.into_rgba8().into_raw();
        if rgba.len()!=area*4{return Err("E_INTEGRITY: acquired drawing decoded raster extent".into());}
        let rgba_sha=format!("{:x}",Sha256::digest(&rgba));
        let id=operative::field(&result,"construction")?;
        if artifact["construction"]!=id{return Err("E_INTEGRITY: acquired PNG not attached to its realized construction".into());}
        let construction=result["objects"].as_array().and_then(|rows|rows.iter().find(|row|row["id"]==id&&row["type"]=="owned:E01-construction"))
            .ok_or("E_INTEGRITY: acquired analytic native construction")?;
        let native=&construction["payload"]["native"];
        if !native.is_object(){return Err("E_INTEGRITY: missing acquired drawing construction state".into());}
        let state=native.pointer("/nativeConstruction/state").or_else(||native.get("nativeConstruction")).unwrap_or(native);
        let count=|key:&str|state[key].as_array().map_or(0,Vec::len);
        let construction_sha=operative::digest_metered("artwork-analytic-foundation",native,&mut |n|b.charge(n,0))?;
        let mut evidence=json!({"schema":"asterion.artwork-acquired-analytic-foundation/1","operation":operation,"producerRevision":self.source.revision(),
            "constructionId":id,"constructionSha256":construction_sha,"pngSha256":png_sha,"rgbaSha256":rgba_sha,
            "curves":count("curves"),"patches":count("patches"),"joints":count("joints"),"artisticAcceptance":"unreviewed"});
        // Retain actual structured state whenever the real transport can
        // carry it. Never fake an editable drawing if it cannot.
        let state_bytes=crate::native_program::value_bytes(native,b.limits.memory_bytes,0)?;
        let wire_limit=q["maximumWireBytes"].as_u64().unwrap_or(b.limits.output_bytes).min(b.limits.output_bytes);
        if state_bytes<=wire_limit.saturating_sub((area as u64)*8+65536)/2{
            evidence["nativeConstruction"]=native.clone();
        }
        let mut wire=String::with_capacity(rgba.len()*2);let hex=b"0123456789abcdef";
        for (i,pixel) in rgba.into_iter().enumerate(){if i%16384==0{b.check()?;}wire.push(hex[(pixel>>4)as usize]as char);wire.push(hex[(pixel&15)as usize]as char);}
        let answer=json!({"revision":self.source.revision(),"artworkHead":label,"width":w,"height":h,"rgba":wire,
            "artworkPhase":"foundation","artworkSteps":0,"artworkCompositor":"coverage-native/2","artworkAnalyticFoundation":evidence,"qualityAccepted":false});
        b.output(&answer)?;Ok(answer)
    }
}
