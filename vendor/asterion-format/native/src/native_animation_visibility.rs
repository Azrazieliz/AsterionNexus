//! Exact source-plane alpha occupancy from the actual consumed guide frames.
//! One packed bit per original pixel, streamed and authenticated before any derivative output.
//! This is raster support, not foreground identity, joint visibility or depth.
use super::*;
use std::io::{Read,Seek,SeekFrom};
pub(super) struct Visibility{
    source:std::fs::File,width:usize,height:usize,frames:usize,stride:usize,position:usize,
    first:Vec<u8>,next:Vec<u8>,digest:Sha256,expected:String,size:usize,
}
impl Visibility{
    pub(super) fn open(mut source:std::fs::File,meta:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        if meta["schema"]!="e04.actual-source-visibility/1"||meta["alphaThreshold"]!=128{return Err("E_TYPE: actual guide visibility bank".into());}
        let width=index(&meta["width"])?;let height=index(&meta["height"])?;let frames=index(&meta["frames"])?;
        let pixels=width.checked_mul(height).filter(|v|*v>0).ok_or("E_LIMIT: actual guide visibility raster")?;
        if frames<2{return Err("E_CLOCK: actual source visibility clock".into());}
        let stride=pixels.div_ceil(8);let size=frames.checked_mul(stride).and_then(|v|v.checked_add(16)).ok_or("E_LIMIT: actual source visibility bytes")?;
        if meta["bytes"].as_u64()!=Some(size as u64)||source.metadata()?.len()!=size as u64{return Err("E_INTEGRITY: exact complete guide visibility file extent".into());}
        let expected=meta["sha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|q|q.is_ascii_hexdigit())).ok_or("E_INTEGRITY: actual guide visibility digest")?;
        b.reserve((stride as u64).checked_mul(2).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: two source visibility masks")?)?;
        let mut h=Sha256::new();let mut header=[0u8;16];source.seek(SeekFrom::Start(0))?;source.read_exact(&mut header)?;
        if &header[..4]!=b"A4V1"||u32::from_le_bytes(header[4..8].try_into()?)as usize!=width||
            u32::from_le_bytes(header[8..12].try_into()?)as usize!=height||u32::from_le_bytes(header[12..16].try_into()?)as usize!=frames{
            return Err("E_INTEGRITY: actual visibility header source clock".into());
        }
        h.update(header);let mut first=vec![0;stride];let mut next=vec![0;stride];
        b.charge((stride as u64).checked_mul(16).ok_or("E_LIMIT: actual source visibility reads")?,c)?;
        source.read_exact(&mut first)?;source.read_exact(&mut next)?;h.update(&first);h.update(&next);
        let result=Self{source,width,height,frames,stride,position:0,first,next,digest:h,expected:expected.to_owned(),size};result.check_padding()?;
        Ok(result)
    }
    fn check_padding(&self)->Result<()>{
        let remainder=(self.width*self.height)%8;
        if remainder!=0{let invalid=u8::MAX<<remainder;if self.first[self.stride-1]&invalid!=0||self.next[self.stride-1]&invalid!=0{
            return Err("E_INTEGRITY: nonzero guide visibility padding bits".into());
        }}Ok(())
    }
    pub(super) fn check_clock(&self,frames:usize,canvas:Option<[usize;2]>)->Result<()>{
        if frames!=self.frames||canvas.is_some_and(|s|s!=[self.width,self.height]){return Err("E_CLOCK: exact acquired motion and visibility sample roster".into());}Ok(())
    }
    pub(super) fn advance(&mut self,frame:usize,b:&mut Numeric,c:&AtomicBool)->Result<()>{
        if frame==self.position{return Ok(());}
        if frame!=self.position+1||frame+1>=self.frames{return Err("E_CLOCK: sequential actual visibility frames".into());}
        b.charge(self.stride as u64*8,c)?;std::mem::swap(&mut self.first,&mut self.next);self.source.read_exact(&mut self.next)?;self.digest.update(&self.next);self.position=frame;self.check_padding()
    }
    /// The exact bytes used for every path are authenticated before any
    /// derivative output can be emitted. No repeated pre-scan or random
    /// per-joint reads are necessary.
    pub(super) fn evidence(&self)->Value{json!({"bankSha256":self.expected,"canvas":[self.width,self.height],"frames":self.frames,"bytes":self.size})}
    pub(super) fn finish(self)->Result<()>{
        if self.position+2!=self.frames||self.source.metadata()?.len()!=self.size as u64||
           format!("{:x}",self.digest.finalize())!=self.expected{return Err("E_INTEGRITY: actual consumed visibility bytes changed".into());}Ok(())
    }
    fn visible(&self,p:[f64;2],mask:&[u8])->bool{
        if p.iter().any(|v|!v.is_finite()||*v<0.||*v>=1.){return false;}
        let x=(p[0]*self.width as f64).floor()as usize;let y=(p[1]*self.height as f64).floor()as usize;
        if x>=self.width||y>=self.height{return false;}let at=y*self.width+x;mask[at/8]&(1u8<<(at%8))!=0
    }
    pub(super) fn source(&self,p:[f64;2])->bool{self.visible(p,&self.first)}
    pub(super) fn destination(&self,p:[f64;2])->bool{self.visible(p,&self.next)}
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_source_and_destination_support_differ_and_digest_changes_are_rejected()->Result<()>{
        use std::{fs::OpenOptions,io::Write};
        let cancel=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<25);
        let path=std::env::temp_dir().join(format!("e04-vis-{}-{:?}",std::process::id(),std::thread::current().id()));
        let mut source=OpenOptions::new().read(true).write(true).create_new(true).open(&path)?;
        let result=(||->Result<()>{
            let mut raw=b"A4V1".to_vec();for x in [4u32,2,3]{raw.extend(x.to_le_bytes());}
            raw.extend([0b00000001,0b00000010,0b00000100]);source.write_all(&raw)?;source.sync_all()?;
            let metadata=json!({"schema":"e04.actual-source-visibility/1","width":4,"height":2,"frames":3,"alphaThreshold":128,"bytes":raw.len(),"sha256":format!("{:x}",Sha256::digest(&raw))});
            let mut actual=Visibility::open(source.try_clone()?,&metadata,&mut b,&cancel)?;
            actual.check_clock(3,Some([4,2]))?;assert!(actual.source([0.125,0.25]));assert!(!actual.destination([0.125,0.25]));
            assert!(actual.destination([0.375,0.25]));actual.advance(1,&mut b,&cancel)?;
            assert!(actual.source([0.375,0.25]));assert!(actual.destination([0.625,0.25]));assert!(!actual.destination([1.,0.25]));actual.finish()?;
            source.seek(SeekFrom::End(-1))?;source.write_all(&[0])?;source.sync_all()?;
            let mut bad=Visibility::open(source.try_clone()?,&metadata,&mut b,&cancel)?;bad.advance(1,&mut b,&cancel)?;
            assert!(bad.finish().is_err());Ok(())
        })();let _=std::fs::remove_file(path);result
    }
}
