//! E04 review owns one unlinked, evaluator-only publication. Camera, cuts
//! and explicitly disclosed drawing intervals stream the very same ordered
//! RGBA packets that are scored. Reopen through the independent media reader
//! and compare every presented frame, its exact clock and the complete file.
//! No target, filename, receipt, or prior score enters the producer.
use super::{count,verify_handle,Budget,Clock,Result,Sealed,Sha256,Value,visit_ordered_apng};
use crate::owned_codec::apng;
use serde_json::json;
use sha2::Digest;
use std::{fs::File,io::Write};

fn frame_bound(clock:&Clock<'_>)->Result<u64>{
    let raw=u64::try_from(clock.stride()?)?.checked_add(clock.height as u64).ok_or("E_LIMIT: APNG scanlines")?;
    let bound=raw.checked_add(raw/8).and_then(|n|n.checked_add(128))
        .filter(|n|*n<(i32::MAX-4) as u64).ok_or("E_LIMIT: Studio frame extent")?;
    Ok(bound)
}

pub(super) fn limit(row:&Value,clock:&Clock<'_>)->Result<Option<u64>>{
    if row.get("animationEmission").is_none()&&row.get("animationBytes").is_none(){return Ok(None)}
    let maximum=(frame_bound(clock)?+64).checked_mul(clock.total as u64).and_then(|n|n.checked_add(128))
        .ok_or("E_LIMIT: animation publication envelope")?;
    if row["animationEmission"]!="lossless-apng/1"||clock.total>i32::MAX as usize{
        return Err("E_SCOPE: unknown animation publication".into())
    }
    let bytes=row["animationBytes"].as_u64().filter(|n|*n>=65+50*clock.total as u64&&*n<=maximum)
        .ok_or("E_RESOURCE_EXHAUSTED: directed presentation storage grant")?;
    Ok(Some(bytes))
}

pub(super) fn proof(clock:&Clock<'_>,pixels:&str,encoded:String,count:u64)->Value{
    json!({"grid":clock.grid(),"fps":clock.fps,"rgbaSha256":pixels,"apngSha256":encoded,"apngBytes":count})
}

pub(super) struct Stage{
    file:File, written:u64, limit:u64, next:usize, sha:Sha256,
}
impl Stage{
    pub(super) fn start(file:File,clock:&Clock<'_>,limit:u64,b:&mut Budget<'_>)->Result<Self>{
        if file.metadata()?.len()!=0||clock.shots.is_empty(){return Err("E_STALE: require a fresh directed publication".into())}
        let mut stage=Self{file,written:0,limit,next:0,sha:Sha256::new()};
        stage.append(&apng::begin(clock.width,clock.height,clock.total,1,false)?,b)?;
        Ok(stage)
    }
    fn append(&mut self,packet:&[u8],b:&mut Budget<'_>)->Result<()>{
        self.written=self.written.checked_add(packet.len()as u64).filter(|n|*n<=self.limit)
            .ok_or("E_RESOURCE_EXHAUSTED: private APNG exceeds its sealed grant")?;
        for block in packet.chunks(65536){
            b.charge(block.len()as u64*48,0)?;
            self.sha.update(block);self.file.write_all(block)?;
        }
        Ok(())
    }
    pub(super) fn push(&mut self,clock:&Clock<'_>,index:usize,rgba:&[u8],b:&mut Budget<'_>)->Result<()>{
        if self.next!=index||index>=clock.total||rgba.len()!=clock.stride()?{
            return Err("E_ORDER: partial or out-of-sequence Director frame".into())
        }
        b.charge(rgba.len()as u64*192,0)?;
        let mut data=Vec::new();
        apng::frame(&mut data,index,rgba,clock.width,clock.height,[1,clock.fps])?;
        // Each Studio picture has 38 fcTL bytes, 12 chunk bytes, and
        // four sequence bytes on every frame after the first.
        let overhead=if index==0{50}else{54};
        if data.len()as u64>frame_bound(clock)?+overhead{
            return Err("E_LIMIT: compressed Director frame".into())
        }
        self.append(&data,b)?;
        self.next+=1;
        Ok(())
    }
    pub(super) fn finish(mut self,clock:&Clock<'_>,pixels:&str,b:&mut Budget<'_>)->Result<Value>{
        if self.next!=clock.total{return Err("E_INCOMPLETE: missing Director frames".into())}
        let mut end=Vec::new();apng::end(&mut end)?;self.append(&end,b)?;
        self.file.sync_data()?;
        if self.file.metadata()?.len()!=self.written{return Err("E_INTEGRITY: directed APNG extent".into())}
        let encoded=format!("{:x}",self.sha.finalize());
        let mut source=Sealed{file:self.file,length:usize::try_from(self.written)?,
            reads:0,limit:b.limits.read_bytes.saturating_sub(b.read_bytes)};
        let mut actual=Sha256::new();
        let work=(clock.stride()? as u64).checked_mul(clock.total as u64).and_then(|n|n.checked_mul(8))
            .ok_or("E_LIMIT: APNG pixel proof")?;
        b.charge(work,0)?;
        let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
        let cancel=b.cancellation();
        let observed=visit_ordered_apng(&mut source,clock.grid(),clock.fps,&mut numeric,cancel,|_,rgba|{
            actual.update(rgba);Ok(())
        });
        b.record_observed(numeric.work,source.reads,false)?;
        observed?;
        verify_handle(&mut source,&json!({"apng":encoded}),b)?;
        if format!("{:x}",actual.finalize())!=pixels{return Err("E_INTEGRITY: animation differs from the observed output".into())}
        Ok(proof(clock,pixels,encoded,self.written))
    }
}

/// Validate the signed receipt independently at adjudication and on replay.
/// Recompute lengths and dimensions from the frozen direction, never from
/// the producer. Do not grant the new export claim to historic observations.
pub(super) fn validate(row:&Value,observation:&Value)->Result<()>{
    let clock=Clock::parse(&row["case"],&row["direction"])?;
    let limit=limit(row,&clock)?.ok_or("E_PERMISSION: missing animation publication grant")?;
    let export=&observation["animationExport"];
    let details=&observation["details"];
    let errors=&observation["errors"];
    for field in ["rgbaSha256","apngSha256"]{
        let text=export[field].as_str().ok_or("E_TYPE: animation export digest")?;
        if text.len()!=64||!text.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)){
            return Err("E_TYPE: animation export SHA-256".into())
        }
    }
    if export["grid"]!=json!(clock.grid())||export["fps"]!=clock.fps||row["target"]!=clock.kind||
        export["apngBytes"].as_u64().is_none_or(|n|n<65+50*clock.total as u64||n>limit)||
        export["rgbaSha256"]!=details["orderedRgbaSha256"]||count(details,"frames")?!=clock.total||
        details["fps"]!=clock.fps||details["shots"]!=clock.cuts.len()||
        errors["displayFrames"]!=clock.total||errors["verifiedApng"]!=1||errors["verifiedExport"]!=1||
        observation["outputDigest"]!=crate::operative::digest("phone-observed-animation-export/1",export)?{
        return Err("E_INTEGRITY: missing complete animation publication".into())
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn row()->Value{
        json!({"target":"camera","case":{"brief":"look up","argument":24},
            "direction":{"width":8,"height":8,"window":4,
                "shots":[{"id":"00000000-0000-4000-8000-000000000000","frames":6,
                    "instruction":"look up","ease":true,"from":[0,0,1,0,0,0,85],"to":[0,0,1,0,0,0,65]}]},
            "animationEmission":"lossless-apng/1","animationBytes":2500})
    }

    #[test]fn presentation_requires_the_complete_director_file()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<32,read_bytes:1<<24,memory_bytes:1<<26,..Default::default()},&cancel);
        let spec=row();
        let clock=Clock::parse(&spec["case"],&spec["direction"])?;
        let grant=limit(&spec,&clock)?.unwrap();
        let mut file=Stage::start(tempfile::tempfile()?,&clock,grant,&mut b)?;
        let mut expected=Sha256::new();
        for index in 0..clock.total{
            let picture=[index as u8,49,183,255].repeat(64);
            expected.update(&picture);
            file.push(&clock,index,&picture,&mut b)?;
        }
        let pixels=format!("{:x}",expected.finalize());
        let export=file.finish(&clock,&pixels,&mut b)?;
        let mut observation=json!({"outputDigest":crate::operative::digest("phone-observed-animation-export/1",&export)?,
            "animationExport":export,"details":{"shots":1,"orderedRgbaSha256":pixels,"frames":6,"fps":24},
            "errors":{"displayFrames":6,"verifiedApng":1,"verifiedExport":1}});
        validate(&spec,&observation)?;
        let mut changed=spec.clone();
        changed["case"]["argument"]=json!(30);
        assert!(validate(&changed,&observation).is_err());
        let mut prior=spec.clone();
        prior.as_object_mut().unwrap().remove("animationEmission");
        prior.as_object_mut().unwrap().remove("animationBytes");
        assert!(limit(&prior,&clock)?.is_none());
        assert!(validate(&prior,&observation).is_err());
        observation["animationExport"]["apngSha256"]=json!("0".repeat(64));
        assert!(validate(&spec,&observation).is_err());
        Ok(())
    }

    #[test]fn skip_truncation_and_wrong_render_do_not_receive_receipts()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<32,read_bytes:1<<24,memory_bytes:1<<26,..Default::default()},&cancel);
        let spec=row();
        let clock=Clock::parse(&spec["case"],&spec["direction"])?;
        let mut incomplete=Stage::start(tempfile::tempfile()?,&clock,2500,&mut b)?;
        let frame=[8,16,24,255].repeat(64);
        assert!(incomplete.push(&clock,1,&frame,&mut b).is_err());
        assert!(incomplete.finish(&clock,"",&mut b).is_err());
        let mut complete=Stage::start(tempfile::tempfile()?,&clock,2500,&mut b)?;
        for i in 0..clock.total{complete.push(&clock,i,&frame,&mut b)?;}
        assert!(complete.finish(&clock,&"0".repeat(64),&mut b).is_err());
        Ok(())
    }
}
