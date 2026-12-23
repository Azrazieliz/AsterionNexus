use super::*;
impl NativeSession{
    pub(super) fn stereo_window(&self,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        let supported=match manifest.profile{
                Some(Profile::Executable(2))=>q.get("fraction").is_some()&&manifest.exports.contains_key("produce/image"),
                Some(Profile::Executable(3))=>q.get("fraction").is_none()&&manifest.exports.contains_key("produce/geometry"),
                _=>false,
        };
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
            !supported{
            return Err("E_PERMISSION: current signed E02 projection or E03 geometry workspace".into())
        }
        let dim=|key:&str|->Result<u32>{Ok(u32::try_from(q[key].as_u64().filter(|n|*n>0&&*n<=2048).ok_or("E_RANGE: stereo subchart")?)?)};
        let (w,h)=(dim("width")?,dim("height")?);
        let pixels=w as usize*h as usize;
        if pixels>196608{return Err("E_LIMIT: stereo working pixels".into())}
        let memory=(pixels*16+6*1024*1024)as u64;
        if memory>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: stereo region".into())}
        let _held=self.reserve_external(memory)?;
        b.charge((pixels*24)as u64,0)?;
        let raster=|key:&str|->Result<image::RgbaImage>{
            let raw=super::canvas::bytes(operative::field(q,key)?,pixels*4)?;
            image::RgbaImage::from_raw(w,h,raw).ok_or_else(||"E_SHAPE: stereo pixels".into())
        };
        let mut budget=crate::owned_inference::Budget::new(memory,b.limits.work.saturating_sub(b.work));
        let result=crate::owned_codec::rectified_window(q,raster("left")?,raster("right")?,&mut budget,cancel);
        b.charge(budget.work,0)?;
        let mut answer=result?;
        answer["revision"]=json!(self.source.revision());
        b.output(&answer)?;
        Ok(answer)
    }
}
