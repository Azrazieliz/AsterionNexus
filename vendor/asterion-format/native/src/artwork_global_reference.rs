//! Whole-scene original projection shared by all windows of an optional
//! Artwork candidate. Exact aspect-preserving placement and producer-bound
//! projection identity; no guessed object positions or caller latent values.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(super) const SCHEMA:&str="asterion.artwork-parent-overview/3";
fn hex(v:&[u8])->String{v.iter().map(|x|format!("{x:02x}")).collect()}
pub(super) fn sha(v:&[u8])->String{hex(&Sha256::digest(v))}
pub(super) fn fit(cw:usize,ch:usize,u:usize,v:usize)->Result<[usize;4]>{
    if [cw,ch,u,v].contains(&0){return Err("E_SHAPE: whole Artwork source frame".into());}
    let wide=(u as u128)*(ch as u128);let tall=(v as u128)*(cw as u128);
    let fw=if wide>tall{((v as u128*cw as u128/ch as u128).max(1))as usize}else{u};
    let fh=if wide<tall{((u as u128*ch as u128/cw as u128).max(1))as usize}else{v};
    Ok([(u-fw)/2,(v-fh)/2,fw,fh])
}
pub(super) struct Observation{pub key:String,pub parent:String,pub projection:String,pub fitted:[usize;4],pub u:usize,pub v:usize}
impl Observation{
    pub fn parse(q:&Value,raw:&[u8],cw:usize,ch:usize,u:usize,v:usize,revision:&str,head:&str)->Result<Self>{
        if !matches!(q["schema"].as_str(),Some(SCHEMA|"asterion.artwork-physical-reference/1"))||q["frame"]!=json!([0,0,cw,ch])||q["width"]!=u||q["height"]!=v||
            raw.len()!=u.checked_mul(v).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual whole Artwork projection")?{
            return Err("E_SHAPE: exact whole Artwork source projection".into());}
        let fitted=fit(cw,ch,u,v)?;
        if q["fitted"]!=json!(fitted){return Err("E_INTEGRITY: whole Artwork projection aspect placement".into());}
        let digest=sha(raw);if q["projectionSha256"]!=digest{return Err("E_INTEGRITY: actual whole Artwork projection bytes changed".into());}
        let parent=q["parentRasterSha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))).ok_or("E_INTEGRITY: actual whole Artwork parent identity")?.to_owned();
        let [left,top,fw,fh]=fitted;
        for (i,p)in raw.chunks_exact(4).enumerate(){let x=i%u;let y=i/u;if (x<left||x>=left+fw||y<top||y>=top+fh)&&p!=[0,0,0,0]{return Err("E_EVIDENCE: whole Artwork letterbox must not introduce exterior pixels".into());}}
        let mut h=Sha256::new();h.update(b"asterion.artwork-whole-parent-encoder/1");for s in [revision,head,parent.as_str(),digest.as_str()]{h.update((s.len()as u64).to_le_bytes());h.update(s.as_bytes());}
        if q["schema"]=="asterion.artwork-physical-reference/1"{for s in [q["schema"].as_str().unwrap_or(""),q["physicalSourceSha256"].as_str().unwrap_or(""),q["physicalReceiptSha256"].as_str().unwrap_or("")]{h.update((s.len()as u64).to_le_bytes());h.update(s.as_bytes());}}
        for n in [cw,ch,u,v,left,top,fw,fh]{h.update((n as u64).to_le_bytes());}
        Ok(Self{key:hex(&h.finalize()),parent,projection:digest,fitted,u,v})
    }
    pub fn frame(&self,x:usize,y:usize,w:usize,h:usize,cw:usize,ch:usize,lw:usize,lh:usize,seed:&str)->Result<Value>{
        if x>=cw||y>=ch||[w,h,cw,ch,lw,lh].contains(&0){return Err("E_SHAPE: actual whole Artwork local aperture".into());}
        let [a,z,u,v]=self.fitted;
        let (left,top,fw,fh)=(a as f64/self.u as f64,z as f64/self.v as f64,u as f64/self.u as f64,v as f64/self.v as f64);
        Ok(json!({"schema":"asterion.artwork-field-frame/1",
            "local":[left+fw*x as f64/cw as f64,top+fh*y as f64/ch as f64,fw*w as f64/cw as f64,fh*h as f64/ch as f64],
            "visible":[w.min(cw-x)as f64/w as f64,h.min(ch-y)as f64/h as f64],
            "noiseFrame":[0,0,cw as f64*lw as f64/(w as f64*fw),ch as f64*lh as f64/(h as f64*fh)],"seed":seed}))
    }
    pub fn receipt(&self,reused:bool,latent_sha:&str)->Value{
        json!({"schema":"asterion.artwork-whole-parent-field/1","parentRasterSha256":self.parent,"projectionSha256":self.projection,
            "projectionResolution":[self.u,self.v],"fitted":self.fitted,"encoderKey":self.key,"latentSha256":latent_sha,"latentWireEncoding":"f32le-hex","reusedEncoder":reused,
            "exteriorState":"deterministic-parent-conditioned-bridge"})
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn aspect_preserving_frame_is_shared_and_rejects_rebinding()->Result<()>{
        let mut raw=vec![0u8;8*8*4];let fitted=fit(400,200,8,8)?;assert_eq!(fitted,[0,2,8,4]);
        for y in 2..6{for x in 0..8{raw[(y*8+x)*4+3]=255;}}
        let q=json!({"schema":SCHEMA,"frame":[0,0,400,200],"width":8,"height":8,"fitted":fitted,"projectionSha256":sha(&raw),"parentRasterSha256":"a".repeat(64)});
        let one=Observation::parse(&q,&raw,400,200,8,8,"revision","E01")?;
        let a=one.frame(0,0,100,100,400,200,16,16,&"00".repeat(32))?;
        let z=one.frame(200,100,100,100,400,200,16,16,&"00".repeat(32))?;
        assert_eq!(a["local"],json!([0.0,0.25,0.25,0.25]));assert_eq!(z["local"],json!([0.5,0.5,0.25,0.25]));
        assert_eq!(a["noiseFrame"],z["noiseFrame"]);
        let edge=one.frame(350,150,100,100,400,200,16,16,&"00".repeat(32))?;
        assert_eq!(edge["visible"],json!([0.5,0.5]));assert_eq!(edge["local"],json!([0.875,0.625,0.25,0.25]));
        assert_ne!(one.key,Observation::parse(&q,&raw,400,200,8,8,"successor","E01")?.key);
        let mut bad=raw.clone();bad[0]=255;let mut q2=q.clone();q2["projectionSha256"]=json!(sha(&bad));
        assert!(Observation::parse(&q2,&bad,400,200,8,8,"revision","E01").is_err());
        assert!(Observation::parse(&q,&bad,400,200,8,8,"revision","E01").is_err());Ok(())
    }
}
