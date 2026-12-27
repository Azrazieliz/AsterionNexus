//! A lossless decoded-sample witness. It identifies the exact observed
//! code raster, not a perceptual duplicate, canonical identity or file
//! deletion authority. The existing ordered original visit supplies all
//! samples; neither another decoder pass nor a full image is retained.
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(super) struct RasterWitness{
    sha:Sha256,width:u64,height:u64,next:u64,valid:bool,
}
impl RasterWitness{
    pub(super) fn new(width:u64,height:u64)->Self{
        let mut sha=Sha256::new();sha.update(b"asterion.decoded-rgba16-raster/1\0");
        sha.update(width.to_be_bytes());sha.update(height.to_be_bytes());
        Self{sha,width,height,next:0,valid:true}
    }
    pub(super) fn observe(&mut self,x:u64,y:u64,pixel:[u16;4]){
        if !self.valid{return;}
        if x>=self.width||y>=self.height||y.checked_mul(self.width).and_then(|v|v.checked_add(x))!=Some(self.next){
            self.valid=false;return;
        }
        let mut bytes=[0;8];for(i,value)in pixel.iter().enumerate(){bytes[i*2..i*2+2].copy_from_slice(&value.to_be_bytes());}
        self.sha.update(bytes);self.next+=1;
    }
    pub(super) fn work(&self)->u64{self.next.saturating_mul(12).saturating_add(128)}
    pub(super) fn finish(self,source:&Value)->Option<Value>{
        if !self.valid||self.width.checked_mul(self.height)!=Some(self.next){return None;}
        Some(json!({"schema":"asterion.decoded-rgba16-raster/1","sourceSha256":source,
            "digest":format!("{:x}",self.sha.finalize()),"sourceExtent":[self.height,self.width],"samples":self.next,
            "sampleFormat":"uint16-expanded-rgba-be","completeOriginalCoverage":true,"identityClaim":false,"deletionAuthority":false}))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn same_pixels_different_source_bytes_one_qualification_raster_not_authority(){
        let witness=|w,h,source,changed|{
            let mut d=RasterWitness::new(w,h);
            for y in 0..h{for x in 0..w{d.observe(x,y,[100,200,300,if changed&&x==0&&y==0{65534}else{65535}]);}}
            d.finish(&json!(source)).unwrap()
        };
        let a=witness(2,3,"a",false);let b=witness(2,3,"b",false);
        assert_eq!(a["digest"],b["digest"]);assert_ne!(a["sourceSha256"],b["sourceSha256"]);
        assert_ne!(a["digest"],witness(3,2,"c",false)["digest"]);assert_ne!(a["digest"],witness(2,3,"d",true)["digest"]);
        assert_eq!(a["deletionAuthority"],false);
        let mut incomplete=RasterWitness::new(2,2);incomplete.observe(1,0,[0;4]);assert!(incomplete.finish(&json!("x")).is_none());
    }
}
