//! The same cue-level calculation as staged artwork, applied in bind
//! space. The absolute shot origin never resets between triangle pages,
//! pose windows or GLB sampler pages. No phonetic inference is implied.
use super::*;
use sha2::Digest as _;
use super::super::super::{pulse,joints};

pub(in super::super) struct Window{
    first:usize,opening:f64,gains:Vec<f64>,
}
impl Window{
    pub(in super::super) fn read(
        q:&Value,skin:&Value,start:usize,n:usize,duration:usize,b:&mut Budget<'_>,
    )->Result<Option<Self>>{
        let Some(drive)=skin["morph"].get("response")else{
            need(q.get("shapeWindow").is_none())?;
            return Ok(None)
        };
        let window=&q["shapeWindow"];
        need((skin["schema"]=="e04.pivot-poses/3"||skin["schema"]=="e04.pivot-poses/4")&&drive["schema"]=="e04.cue-energy/1"&&
            drive["channel"]=="shape"&&drive.as_object().is_some_and(|v|v.len()==5)&&
            window["schema"]=="e04.shape-window/1"&&window["cue"]==drive["cue"]&&window["offset"]==start&&
            n>0&&n<=duration&&start<=duration-n)?;
        joints::identifier(operative::field(drive,"cue")?)?;
        let source=operative::field(window,"source")?;
        need(source.len()==64&&source.bytes().all(|ch|ch.is_ascii_hexdigit()&&!ch.is_ascii_uppercase()))?;
        let fps=pulse::integer(window,"fps",1,65535)?;
        let rate=pulse::integer(window,"rate",8000,65535)?;
        let first=pulse::integer(window,"first",0,i32::MAX as u64)?;
        need(first+duration as u64<=i32::MAX as u64)?;
        if q["mode"]=="pivot-page"{need(q["fps"]==fps)?;}
        let reference=pulse::integer(drive,"reference",1,1000)?;
        let depth=pulse::integer(drive,"amount",1,100)?as f64/100.;
        let values=window["power"].as_array().filter(|a|a.len()==n).ok_or("E_CLOCK: match each shape energy sample")?;
        let opening=pulse::integer(window,"openingPower",0,u64::MAX)?;
        let gain=|at,p|->Result<f64>{
            let energy=pulse::level(at,rate,fps,p,reference)?;
            Ok(1.-depth*(1.-energy))
        };
        let mut gains=Vec::new();gains.try_reserve_exact(n)?;
        for (i,value) in values.iter().enumerate(){
            b.charge(512,0)?;b.check()?;
            let p=value.as_u64().ok_or("E_TYPE: stereo shape energy")?;
            if start+i==0{need(p==opening)?;}
            gains.push(gain(first+(start+i)as u64,p)?);
        }
        Ok(Some(Self{first:start,opening:gain(first,opening)?,gains}))
    }
    pub(super) fn apply(&self,frame:usize,weight:f32)->Result<f32>{
        let gain=if frame==0{self.opening}else{
            *frame.checked_sub(self.first).and_then(|i|self.gains.get(i)).ok_or("E_CLOCK: outside E04 shape sample")?
        };
        let v=(f64::from(weight)*gain)as f32;
        need((0.0..=1.0).contains(&v))?;
        Ok(v)
    }
}

/// Commit to every actual f32 weight in order, independently of how the
/// decoder split its windows. The GLB host checks the same recurrence
/// against final bytes without disclosing the stem or retaining a tensor.
pub(in super::super) struct Chain([u8;32]);
impl Chain{
    pub(in super::super) fn new(row:&Value)->Result<Self>{
        let raw=super::super::super::super::super::canvas::bytes(operative::field(row,"prior")?,32)?;
        Ok(Self(raw.try_into().map_err(|_|"E_INTEGRITY: shape predecessor")?))
    }
    pub(in super::super) fn append(&mut self,frame:usize,pose:&Pose,b:&mut Budget<'_>)->Result<()>{
        self.append_weight(frame,pose.morph.as_ref().ok_or("E_BINDING: E04 shape missing")?.weight,b)
    }
    pub(in super::super) fn append_weight(&mut self,frame:usize,weight:f32,b:&mut Budget<'_>)->Result<()>{
        b.charge(1024,0)?;
        let mut h=Sha256::new();
        h.update(self.0);h.update(u32::try_from(frame)?.to_le_bytes());h.update(weight.to_le_bytes());
        self.0=h.finalize().into();
        Ok(())
    }
    pub(in super::super) fn finish(self)->String{encode(&self.0)}
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn cut_anchor_and_sampler_use_the_same_filtered_cue(){
        let cue="a13a946e-8157-4fa5-a759-7bc909d4429c";
        let skin=json!({"schema":"e04.pivot-poses/3","morph":{"response":{
            "schema":"e04.cue-energy/1","channel":"shape","cue":cue,"amount":80,"reference":1000}}});
        // 8000 Hz, 4 frames/sec. Exact half-scale opening, then silence, then full scale.
        let power=2000_u64*2*32768*32768;
        let mut q=json!({"shapeWindow":{"schema":"e04.shape-window/1","cue":cue,"source":"a".repeat(64),
            "fps":4,"rate":8000,"first":11,"offset":2,"openingPower":power/4,"power":[0,power]}});
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let clock=Window::read(&q,&skin,2,2,4,&mut b).unwrap().unwrap();
        assert_eq!(clock.apply(0,0.5).unwrap(),0.3);
        assert_eq!(clock.apply(2,0.5).unwrap(),0.1);
        assert_eq!(clock.apply(3,0.5).unwrap(),0.5);
        assert!(clock.apply(1,0.5).is_err());
        q["shapeWindow"]["power"][1]=json!(power+1);
        assert!(Window::read(&q,&skin,2,2,4,&mut b).is_err());
    }
}
