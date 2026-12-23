//! Range-backed TIFF/BigTIFF original still decoding. Only one storage row per active sample plane
//! and the requested output are resident; all original bytes are hashed.
//! Explicitly refuse page/photometric/codec semantics that are not admitted.
//! Selected-block decodes check the entire original hash and storage ranges;
//! compressed syntax is observed only for blocks intersecting the footprint.
use super::{ImageByteSource,ProjectionGrid,png_conditioning::{ExactPngTile,RasterExtent,ScanlineProjection,oriented_xy},image_color::{ColorTransform,MAX_PROFILE}};
use crate::{owned_inference::Budget,Result};
use flate2::{Decompress,FlushDecompress,Status};
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};
const SCRATCH:u64=512<<10;
const ROW_QUANTUM:usize=8192;
fn add(a:usize,z:usize)->Result<usize>{a.checked_add(z).ok_or_else(||"E_LIMIT: TIFF offset".into())}
fn mul(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: TIFF extent".into())}
fn read(s:&mut impl ImageByteSource,at:usize,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if add(at,out.len())?>s.len(){return Err("E_TRUNCATED: TIFF source range".into());}
    b.charge(u64::try_from(out.len())?.checked_add(8).ok_or("E_LIMIT: TIFF range work")?,c)?;s.read_at(at,out)
}
#[derive(Clone,Copy)]struct Endian(bool);
impl Endian{
    fn number(self,raw:&[u8])->Result<u64>{if raw.len()>8{return Err("E_TYPE: TIFF integer".into());}
        let mut v=0u64;for i in 0..raw.len(){let j=if self.0{raw.len()-1-i}else{i};v=(v<<8)|u64::from(raw[j]);}Ok(v)}
    fn u16(self,x:&[u8])->Result<u16>{Ok(u16::try_from(self.number(x)?)?)}
}
#[derive(Clone,Copy)]struct Entry{kind:u16,count:usize,at:usize}
struct Directory{e:Endian,tags:BTreeMap<u16,Entry>}
impl Directory{
    fn parse(s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut h=[0;8];read(s,0,&mut h,b,c)?;
        let e=match &h[..2]{b"II"=>Endian(true),b"MM"=>Endian(false),_=>return Err("E_TYPE: TIFF byte order".into())};
        let version=e.u16(&h[2..4])?;
        let(big,at)=match version{42=>(false,usize::try_from(e.number(&h[4..8])?)?),43=>{
            if e.u16(&h[4..6])?!=8||e.u16(&h[6..8])?!=0{return Err("E_TYPE: BigTIFF offset declaration".into());}
            let mut a=[0;8];read(s,8,&mut a,b,c)?;(true,usize::try_from(e.number(&a)?)?)},_=>return Err("E_TYPE: TIFF version".into())};
        let(nw,ew,vw,inline)=if big{(8,20,8,12)}else{(2,12,4,8)};
        if at<(if big{16}else{8}){return Err("E_TYPE: TIFF directory offset".into());}
        let mut count=[0;8];read(s,at,&mut count[..nw],b,c)?;let n=usize::try_from(e.number(&count[..nw])?)?;
        let first=add(at,nw)?;let next=add(first,mul(n,ew)?)?;
        if add(next,vw)?>s.len(){return Err("E_TRUNCATED: TIFF directory".into());}
        let mut tags=BTreeMap::new();let mut entry=[0;20];
        let relevant=[254,256,257,258,259,262,266,273,274,277,278,279,284,301,317,318,319,320,322,323,324,325,338,339,34675,530,531,532];
        for i in 0..n{let offset=add(first,mul(i,ew)?)?;read(s,offset,&mut entry[..ew],b,c)?;
            let tag=e.u16(&entry[..2])?;if !relevant.contains(&tag){continue;}
            let kind=e.u16(&entry[2..4])?;let count=usize::try_from(e.number(&entry[4..inline])?)?;
            let unit=match kind{1|2|6|7=>1,3|8=>2,4|9|11|13=>4,5|10|12|16|17|18=>8,_=>return Err("E_TYPE: TIFF field type".into())};
            let bytes=mul(count,unit)?;if count==0{return Err("E_TYPE: empty TIFF field".into());}
            let start=if bytes<=vw{add(offset,inline)?}else{usize::try_from(e.number(&entry[inline..ew])?)?};
            if add(start,bytes)?>s.len(){return Err("E_TRUNCATED: TIFF field".into());}
            if tags.insert(tag,Entry{kind,count,at:start}).is_some(){return Err("E_CONFLICT: duplicate TIFF field".into());}
        }
        let mut last=[0;8];read(s,next,&mut last[..vw],b,c)?;
        if e.number(&last[..vw])?!=0{return Err("E_UNSUPPORTED: multiple TIFF image directories need explicit page selection".into());}
        Ok(Self{e,tags})
    }
    fn item(&self,s:&mut impl ImageByteSource,tag:u16,index:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        let f=self.tags.get(&tag).ok_or("E_TYPE: missing TIFF field")?;
        if index>=f.count{return Err("E_SCOPE: TIFF field index".into());}
        let width=match f.kind{1=>1,3=>2,4|13=>4,16|18=>8,_=>return Err("E_TYPE: TIFF unsigned field required".into())};
        let mut v=[0;8];read(s,add(f.at,mul(index,width)?)?,&mut v[..width],b,c)?;
        Ok(usize::try_from(self.e.number(&v[..width])?)?)
    }
    fn scalar(&self,s:&mut impl ImageByteSource,tag:u16,default:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if let Some(f)=self.tags.get(&tag){if f.count!=1{return Err("E_TYPE: TIFF scalar cardinality".into());}self.item(s,tag,0,b,c)}else{Ok(default)}
    }
    fn size(&self,s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<([usize;2],u16)>{
        let w=self.scalar(s,256,0,b,c)?;let h=self.scalar(s,257,0,b,c)?;let o=u16::try_from(self.scalar(s,274,1,b,c)?)?;
        if w==0||h==0||!(1..=8).contains(&o){return Err("E_TYPE: TIFF dimensions/orientation".into());}Ok(([w,h],o))
    }
}
pub(crate) fn dimensions(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<[u32;2]>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{let d=Directory::parse(source,b,c)?;let([w,h],o)=d.size(source,b,c)?;
        Ok(if o>=5{[u32::try_from(h)?,u32::try_from(w)?]}else{[u32::try_from(w)?,u32::try_from(h)?]})})();
    b.release(b.live_bytes.checked_sub(before).ok_or("E_INVARIANT: TIFF dimensions accounting")?);result
}
pub(crate) fn read_profile(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    b.reserve(SCRATCH)?;
    // The calling profile reader reconciles retained bytes on every exit.
    let d=Directory::parse(source,b,c)?;let Some(f)=d.tags.get(&34675)else{return Ok(None)};
    if !matches!(f.kind,1|7)||f.count==0||f.count>MAX_PROFILE{return Err("E_LIMIT: TIFF ICC extent".into());}
    b.reserve(u64::try_from(f.count)?)?;let mut data=Vec::new();data.try_reserve_exact(f.count)?;data.resize(f.count,0);
    for (i,chunk) in data.chunks_mut(8192).enumerate(){read(source,add(f.at,mul(i,8192)?)?,chunk,b,c)?;}Ok(Some(data))
}
struct Header{
    d:Directory,w:usize,h:usize,o:u16,bits:usize,samples:usize,photo:usize,alpha:usize,
    compression:usize,predictor:usize,reverse:bool,planes:usize,tw:usize,th:usize,tiles:bool,across:usize,down:usize,
    offsets:u16,counts:u16,palette:Vec<u16>,icc:bool,other_color:bool
}
impl Header{
    fn parse(s:&mut impl ImageByteSource,max:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let d=Directory::parse(s,b,c)?;let([w,h],o)=d.size(s,b,c)?;
        if mul(w,h)?>max{return Err("E_BUDGET: TIFF source pixels".into());}
        if d.scalar(s,254,0,b,c)?!=0{return Err("E_UNSUPPORTED: TIFF subfile requires explicit selection".into());}
        let photo=d.scalar(s,262,usize::MAX,b,c)?;let samples=d.scalar(s,277,1,b,c)?;
        let base=match photo{0|1|3=>1,2=>3,_=>return Err("E_UNSUPPORTED: TIFF photometric representation".into())};
        let alpha=if samples==base{if d.tags.contains_key(&338){return Err("E_TYPE: unexpected TIFF extra sample".into());}0}
        else if samples==base+1{let v=d.scalar(s,338,0,b,c)?;if !matches!(v,1|2)||photo==0||photo==3{return Err("E_UNSUPPORTED: TIFF extra sample semantics".into());}v}
        else{return Err("E_UNSUPPORTED: TIFF sample organization".into());};
        let bits=if d.tags.contains_key(&258){let f=d.tags[&258];if f.count!=samples{return Err("E_TYPE: TIFF bits cardinality".into());}
            let n=d.item(s,258,0,b,c)?;for i in 1..samples{if d.item(s,258,i,b,c)?!=n{return Err("E_UNSUPPORTED: mixed TIFF sample depth".into());}}n}else{1};
        if !matches!(bits,1|2|4|8|16)||(samples>1&&bits<8)||(photo==3&&bits>8){return Err("E_UNSUPPORTED: TIFF sample depth".into());}
        if let Some(f)=d.tags.get(&339){if f.count!=samples{return Err("E_TYPE: TIFF sample format count".into());}
            for i in 0..samples{if d.item(s,339,i,b,c)?!=1{return Err("E_UNSUPPORTED: nonunsigned TIFF sample format".into());}}}
        let planes=match d.scalar(s,284,1,b,c)?{1=>1,2=>samples,_=>return Err("E_TYPE: TIFF planar configuration".into())};
        let compression=d.scalar(s,259,1,b,c)?;if !matches!(compression,1|5|8|32946|32773){return Err("E_UNSUPPORTED: TIFF compression method".into());}
        let predictor=d.scalar(s,317,1,b,c)?;if !matches!(predictor,1|2)||(predictor==2&&bits<8){return Err("E_UNSUPPORTED: TIFF predictor".into());}
        let fill=d.scalar(s,266,1,b,c)?;if !matches!(fill,1|2)||(fill==2&&bits>=8){return Err("E_UNSUPPORTED: TIFF fill order".into());}
        let tiles=d.tags.contains_key(&324)||d.tags.contains_key(&325);
        let(tw,th,offsets,counts)=if tiles{
            if d.tags.contains_key(&273)||d.tags.contains_key(&279){return Err("E_CONFLICT: TIFF strips and tiles".into());}
            (d.scalar(s,322,0,b,c)?,d.scalar(s,323,0,b,c)?,324,325)
        }else{(w,d.scalar(s,278,h,b,c)?.min(h),273,279)};
        if tw==0||th==0{return Err("E_TYPE: TIFF storage block extent".into());}
        let across=add(w,tw-1)?/tw;let down=add(h,th-1)?/th;let blocks=mul(mul(across,down)?,planes)?;
        if d.tags.get(&offsets).map(|f|f.count)!=Some(blocks)||d.tags.get(&counts).map(|f|f.count)!=Some(blocks){return Err("E_INTEGRITY: TIFF complete block table".into());}
        let mut palette=Vec::new();if photo==3{let n=mul(3,1usize<<bits)?;
            if d.tags.get(&320).map(|f|f.count)!=Some(n){return Err("E_TYPE: TIFF complete palette".into());}
            palette.try_reserve_exact(n)?;for i in 0..n{palette.push(u16::try_from(d.item(s,320,i,b,c)?)?);}}
        let icc=d.tags.contains_key(&34675);let other_color=[301,318,319,530,531,532].iter().any(|k|d.tags.contains_key(k));
        if icc&&photo!=2{return Err("E_UNSUPPORTED: TIFF non-RGB ICC transform".into());}
        Ok(Self{d,w,h,o,bits,samples,photo,alpha,compression,predictor,reverse:fill==2,planes,tw,th,tiles,across,down,offsets,counts,palette,icc,other_color})
    }
    fn display(&self)->[usize;2]{if self.o>=5{[self.h,self.w]}else{[self.w,self.h]}}
    fn sample(&self,row:&[u8],i:usize)->Result<u16>{Ok(match self.bits{
        16=>self.d.e.u16(row.get(mul(i,2)?..add(mul(i,2)?,2)?).ok_or("E_TRUNCATED: TIFF 16-bit sample")?)?,
        8=>u16::from(*row.get(i).ok_or("E_TRUNCATED: TIFF sample")?),
        bits=>{let bit=mul(i,bits)?;let mut byte=*row.get(bit/8).ok_or("E_TRUNCATED: TIFF packed sample")?;
            if self.reverse{byte=byte.reverse_bits();}u16::from((byte>>(8-bits-bit%8))&((1u8<<bits)-1))}
    })}
    fn rgba(&self,rows:&[Vec<u8>],x:usize)->Result<[u16;4]>{
        let at=mul(x,self.samples)?;let max=(1u32<<self.bits)-1;
        let sample=|channel:usize|->Result<u16>{
            if self.planes==1{self.sample(rows.first().ok_or("E_INTEGRITY: TIFF row")?,add(at,channel)?)}
            else{self.sample(rows.get(channel).ok_or("E_INTEGRITY: TIFF plane row")?,x)}
        };
        let expand=|v:u16|->u16{((u32::from(v)*65535+max/2)/max)as u16};
        let mut p=match self.photo{
            0|1=>{let v=expand(sample(0)?);let gray=if self.photo==0{65535-v}else{v};[gray,gray,gray,65535]},
            2=>[expand(sample(0)?),expand(sample(1)?),expand(sample(2)?),65535],
            3=>{let i=usize::from(sample(0)?);let n=1usize<<self.bits;[self.palette[i],self.palette[n+i],self.palette[2*n+i],65535]},
            _=>return Err("E_TYPE: TIFF photometric".into())};
        if self.alpha!=0{p[3]=expand(sample(self.samples-1)?);if self.alpha==1{for i in 0..3{
            if p[i]>p[3]{return Err("E_INTEGRITY: TIFF associated alpha".into());}
            p[i]=if p[3]==0{0}else{((u32::from(p[i])*65535+u32::from(p[3])/2)/u32::from(p[3]))as u16};}}}
        Ok(p)
    }
    fn predict(&self,row:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.predictor!=2{return Ok(());}
        let sample_bytes=if self.bits==8{1}else{2};
        let stride=mul(self.samples/self.planes,sample_bytes)?;
        if row.len()%sample_bytes!=0{return Err("E_INTEGRITY: TIFF predictor sample alignment".into());}
        // Continue across each boundary using the already decoded preceding
        // samples. The numerical reservation also checks cancellation before
        // another bounded part of a wide row is transformed.
        for start in (stride..row.len()).step_by(ROW_QUANTUM){
            let end=start.saturating_add(ROW_QUANTUM).min(row.len());
            b.charge(u64::try_from(end-start)?.checked_mul(2).ok_or("E_LIMIT: TIFF predictor work")?,c)?;
            if sample_bytes==1{
                for i in start..end{row[i]=row[i].wrapping_add(row[i-stride]);}
            }else{
                for i in (start..end).step_by(2){
                    let v=self.d.e.u16(&row[i..i+2])?.wrapping_add(self.d.e.u16(&row[i-stride..i-stride+2])?);
                    let bytes=if self.d.e.0{v.to_le_bytes()}else{v.to_be_bytes()};row[i..i+2].copy_from_slice(&bytes);
                }
            }
        }
        Ok(())
    }
}
struct Block{at:usize,end:usize,buf:[u8;8192],pos:usize,used:usize}
impl Block{
    fn checked_end(at:usize,len:usize,total:usize)->Result<usize>{let end=add(at,len)?;
        if len==0||end>total{return Err("E_TRUNCATED: TIFF storage block".into());}
        Ok(end)
    }
    fn new(at:usize,end:usize)->Self{Self{at,end,buf:[0;8192],pos:0,used:0}}
    fn available(&mut self,s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<&[u8]>{
        if self.pos==self.used{self.pos=0;self.used=(self.end-self.at).min(self.buf.len());
            if self.used>0{read(s,self.at,&mut self.buf[..self.used],b,c)?;self.at+=self.used;}}
        Ok(&self.buf[self.pos..self.used])
    }
    fn byte(&mut self,s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        let v=*self.available(s,b,c)?.first().ok_or("E_TRUNCATED: TIFF compressed stream")?;self.pos+=1;Ok(v)}
    fn remaining(&self)->usize{self.end-self.at+self.used-self.pos}
}
struct Lzw{prefix:[u16;4096],suffix:[u8;4096],stack:[u8;4097],left:usize,next:usize,width:u8,prior:Option<u16>,bits:u32,nb:u8,started:bool,ended:bool}
impl Lzw{
    fn new()->Self{Self{prefix:[0;4096],suffix:[0;4096],stack:[0;4097],left:0,next:258,width:9,prior:None,bits:0,nb:0,started:false,ended:false}}
    fn code(&mut self,r:&mut Block,s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<u16>{
        while self.nb<self.width{self.bits=(self.bits<<8)|u32::from(r.byte(s,b,c)?);self.nb+=8;}
        self.nb-=self.width;let v=((self.bits>>self.nb)&((1u32<<self.width)-1))as u16;self.bits&=(1u32<<self.nb)-1;Ok(v)}
    fn byte(&mut self,r:&mut Block,s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<u8>>{
        loop{
            if self.left>0{self.left-=1;return Ok(Some(self.stack[self.left]));}if self.ended{return Ok(None);}
            b.charge(1,c)?;let code=self.code(r,s,b,c)?;
            if code==256{self.started=true;self.next=258;self.width=9;self.prior=None;continue;}
            if !self.started{return Err("E_INTEGRITY: TIFF LZW missing clear".into());}
            if code==257{self.ended=true;return Ok(None);}
            let index=usize::from(code);let special=index==self.next;
            if index>self.next||index>=4096||special&&self.prior.is_none(){return Err("E_INTEGRITY: TIFF LZW code".into());}
            let mut cursor=if special{usize::from(self.prior.ok_or("E_INTEGRITY: TIFF LZW prior")?)}else{index};let mut n=usize::from(special);
            while cursor>=258{if cursor>=self.next||n>=4096{return Err("E_INTEGRITY: TIFF LZW dictionary cycle".into());}
                self.stack[n]=self.suffix[cursor];n+=1;let p=usize::from(self.prefix[cursor]);if p>=cursor{return Err("E_INTEGRITY: TIFF LZW prefix".into());}cursor=p;}
            if cursor>=256{return Err("E_INTEGRITY: TIFF LZW phrase".into());}
            let first=cursor as u8;self.stack[n]=first;n+=1;if special{self.stack[0]=first;}
            b.charge(u64::try_from(n)?,c)?;self.left=n;
            if let Some(prior)=self.prior{if self.next<4096{self.prefix[self.next]=prior;self.suffix[self.next]=first;self.next+=1;
                // TIFF 6.0 uses early-change, MSB-first LZW.
                if self.width<12&&self.next==(1usize<<self.width)-1{self.width+=1;}}}self.prior=Some(code);
        }
    }
}
fn inflate_step(z:&mut Decompress,r:&mut Block,s:&mut impl ImageByteSource,out:&mut[u8],
    b:&mut Budget,c:&AtomicBool)->Result<(Status,usize,usize)>{
    if out.is_empty()||out.len()>ROW_QUANTUM{return Err("E_INVARIANT: bounded TIFF Deflate output span".into());}
    b.charge(0,c)?;
    let input=r.available(s,b,c)?;
    let admitted=u64::try_from(input.len())?.checked_mul(8).and_then(|n|n.checked_add((out.len() as u64)*4+1))
        .ok_or("E_LIMIT: bounded TIFF Deflate work")?;
    b.charge(admitted,c)?;
    let before=(z.total_in(),z.total_out());
    // On codec failure keep the submitted upper bound; successful calls
    // reconcile exact observed consumption even if cancellation arrives.
    let status=z.decompress(input,out,FlushDecompress::None)?;
    let consumed=usize::try_from(z.total_in()-before.0)?;let made=usize::try_from(z.total_out()-before.1)?;
    if consumed>input.len()||made>out.len(){return Err("E_INTEGRITY: TIFF Deflate exceeded admitted span".into());}
    b.settle_admitted_work(admitted,u64::try_from(consumed)?*8+u64::try_from(made)?*4+1)?;
    r.pos=add(r.pos,consumed)?;
    b.charge(0,c)?;
    Ok((status,consumed,made))
}
enum Decoder{Raw,Pack{left:usize,value:Option<u8>},Lzw(Box<Lzw>),Deflate{z:Decompress,ended:bool}}
impl Decoder{
    fn new(kind:usize)->Self{match kind{1=>Self::Raw,32773=>Self::Pack{left:0,value:None},5=>Self::Lzw(Box::new(Lzw::new())),_=>Self::Deflate{z:Decompress::new(true),ended:false}}}
    fn row(&mut self,r:&mut Block,s:&mut impl ImageByteSource,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if !matches!(&*self,Self::Deflate{..}){
            b.charge(u64::try_from(out.len())?.checked_mul(4).ok_or("E_LIMIT: TIFF row decode")?,c)?;
        }
        match self{
            Self::Raw=>{let mut at=0;while at<out.len(){let data=r.available(s,b,c)?;if data.is_empty(){return Err("E_TRUNCATED: TIFF raw row".into());}
                let n=data.len().min(out.len()-at);out[at..at+n].copy_from_slice(&data[..n]);r.pos+=n;at+=n;}},
            Self::Pack{left,value}=>{for v in out{while *left==0{b.charge(1,c)?;let control=r.byte(s,b,c)? as i8;
                match control{-128=>continue,0..=127=>{*left=control as usize+1;*value=None;},_=>{*left=(1i16-i16::from(control))as usize;*value=Some(r.byte(s,b,c)?);}}}
                *v=if let Some(x)=*value{x}else{r.byte(s,b,c)?};*left-=1;}
                if *left!=0{return Err("E_INTEGRITY: TIFF PackBits packet crosses row".into());}},
            Self::Lzw(z)=>{for v in out{*v=z.byte(r,s,b,c)?.ok_or("E_TRUNCATED: TIFF LZW row")?;}},
            Self::Deflate{z,ended}=>{let mut at=0;while at<out.len(){if *ended{return Err("E_TRUNCATED: TIFF Deflate row".into());}
                let end=at.saturating_add(ROW_QUANTUM).min(out.len());
                let (status,consumed,made)=inflate_step(z,r,s,&mut out[at..end],b,c)?;
                at=add(at,made)?;*ended=status==Status::StreamEnd;
                if consumed==0&&made==0{return Err("E_TRUNCATED: TIFF Deflate progress".into());}
            }}
        }Ok(())
    }
    fn finish(&mut self,r:&mut Block,s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<()>{
        match self{
            Self::Raw=>{},
            Self::Pack{left,..}=>{if *left!=0{return Err("E_INTEGRITY: TIFF PackBits excess raster".into());}
                while r.remaining()>0{b.charge(1,c)?;if r.byte(s,b,c)?!=128{return Err("E_INTEGRITY: TIFF PackBits trailing raster".into());}}},
            Self::Lzw(z)=>{if z.byte(r,s,b,c)?.is_some(){return Err("E_INTEGRITY: TIFF LZW excess raster".into());}},
            Self::Deflate{z,ended}=>{let mut extra=[0;1];while !*ended{
                let (status,consumed,made)=inflate_step(z,r,s,&mut extra,b,c)?;
                if made!=0{return Err("E_INTEGRITY: TIFF Deflate excess raster".into());}
                *ended=status==Status::StreamEnd;if !*ended&&consumed==0{return Err("E_TRUNCATED: TIFF Deflate terminator".into());}
            }}
        }
        if r.remaining()!=0{return Err("E_INTEGRITY: TIFF trailing storage block bytes".into());}Ok(())
    }
}
fn storage_range(s:&mut impl ImageByteSource,h:&Header,index:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize)>{
    let start=h.d.item(s,h.offsets,index,b,c)?;
    let bytes=h.d.item(s,h.counts,index,b,c)?;
    Ok((start,Block::checked_end(start,bytes,s.len())?))
}
fn rows(s:&mut impl ImageByteSource,h:&Header,footprint:[std::ops::Range<usize>;2],b:&mut Budget,c:&AtomicBool,
    mut sink:impl FnMut(usize,usize,usize,&[Vec<u8>],&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    let samples_per_plane=h.samples/h.planes;
    let row_len=add(mul(mul(h.tw,samples_per_plane)?,h.bits)?,7)?/8;
    let scratch=u64::try_from(mul(row_len,h.planes)?)?.checked_add(
        SCRATCH.checked_mul(u64::try_from(h.planes-1)?).ok_or("E_LIMIT: TIFF plane decoder scratch")?).ok_or("E_LIMIT: TIFF plane row extent")?;
    b.reserve(scratch)?;
    let result=(||->Result<()>{
        let mut rows=Vec::new();rows.try_reserve_exact(h.planes)?;
        for _ in 0..h.planes{let mut row=Vec::new();row.try_reserve_exact(row_len)?;row.resize(row_len,0);rows.push(row);}
        let plane_stride=mul(h.across,h.down)?;
        for by in 0..h.down{for bx in 0..h.across{
            b.charge(32,c)?;
            let i=add(mul(by,h.across)?,bx)?;let x=mul(bx,h.tw)?;let y=mul(by,h.th)?;
            let valid_width=h.tw.min(h.w-x);let valid_height=h.th.min(h.h-y);
            // Each EXIF orientation permutes/reflects the two axes. The
            // two opposite raw corners therefore bound all visible samples.
            let (ax,ay)=oriented_xy(h.w,h.h,h.o,x,y);
            let (zx,zy)=oriented_xy(h.w,h.h,h.o,x+valid_width-1,y+valid_height-1);
            let intersects=(ax.min(zx)<footprint[0].end&&ax.max(zx)>=footprint[0].start)
                &&(ay.min(zy)<footprint[1].end&&ay.max(zy)>=footprint[1].start);
            let mut active=Vec::new();
            if intersects{active.try_reserve_exact(h.planes)?;}
            for plane in 0..h.planes{
                // TIFF separate planes store every strip/tile of one sample
                // before the next sample. Decode corresponding blocks together.
                let index=add(mul(plane,plane_stride)?,i)?;
                let(offset,end)=storage_range(s,h,index,b,c)?;
                if intersects{active.push((Block::new(offset,end),Decoder::new(h.compression)));}
            }
            // Out-of-footprint strips/tiles still have checked original
            // byte ranges; their encoded bytes are included in digest().
            if !intersects{continue;}
            let height=if h.tiles{h.th}else{valid_height};
            for j in 0..height{
                for ((block,decoder),row) in active.iter_mut().zip(rows.iter_mut()){
                    decoder.row(block,s,row,b,c)?;h.predict(row,b,c)?;
                }
                if j<valid_height{sink(y+j,x,valid_width,&rows,b,c)?;}
            }
            for (block,decoder) in &mut active{decoder.finish(block,s,b,c)?;}
        }}Ok(())
    })();b.release(scratch);result
}
fn digest(s:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<String>{let mut sha=Sha256::new();let mut buf=[0;8192];let mut at=0;
    while at<s.len(){let n=(s.len()-at).min(buf.len());read(s,at,&mut buf[..n],b,c)?;sha.update(&buf[..n]);at+=n;}Ok(format!("{:x}",sha.finalize()))}
/// Source presentation and storage authority only. This verifies the
/// complete immutable original and every strip/tile range without treating
/// unselected compressed bytes as observed pixels.
pub(crate) fn probe_tiff_extent(s:&mut impl ImageByteSource,max:usize,b:&mut Budget,c:&AtomicBool)->Result<RasterExtent>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let h=Header::parse(s,max,b,c)?;
        let blocks=mul(mul(h.across,h.down)?,h.planes)?;
        for index in 0..blocks{let _=storage_range(s,&h,index,b,c)?;}
        let [w,height]=h.display();
        Ok(RasterExtent{extent:[u32::try_from(w)?,u32::try_from(height)?],
            depth:if h.photo==3||h.alpha==1{16}else{u8::try_from(h.bits)?},
            digest:digest(s,b,c)?,srgb_intent:None,icc_present:h.icc,png_color:None,other_color_metadata:h.other_color})
    })
}

/// Visit complete presentation rows directly for source strips or one tile
/// across. Other layouts keep the authenticated exact tile path rather
/// than retaining a complete tile band solely to sort presentation rows.
pub(crate) fn visit_ordered_tiff_codes(s:&mut impl ImageByteSource,max:usize,
    extent:[u64;2],sha:&str,b:&mut Budget,c:&AtomicBool,
    mut visit:impl FnMut(usize,usize,[u16;4],&mut Budget,&AtomicBool)->Result<()>)->Result<bool>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let h=Header::parse(s,max,b,c)?;
        if !matches!(h.o,1|2)||h.across!=1{return Ok(false);}
        if extent!=[u64::try_from(h.w)?,u64::try_from(h.h)?]||digest(s,b,c)?!=sha{
            return Err("E_INTEGRITY: ordered TIFF observation requires the same authenticated original".into());
        }
        let mut next=0;
        rows(s,&h,[0..h.w,0..h.h],b,c,|y,x,width,row,b,c|{
            if y!=next||x!=0||width!=h.w{return Err("E_INTEGRITY: ordered TIFF row coverage".into());}
            for x in 0..width{
                if x%2048==0{
                    b.charge(u64::try_from((width-x).min(2048))?.checked_mul(8).ok_or("E_LIMIT: TIFF exact code work")?,c)?;
                }
                let raw_x=if h.o==2{width-1-x}else{x};
                visit(x,y,h.rgba(row,raw_x)?,b,c)?;
            }
            next+=1;Ok(())
        })?;
        if next!=h.h{return Err("E_INTEGRITY: complete ordered TIFF row coverage".into());}
        Ok(true)
    })
}
pub(crate) fn decode_tiff_projection(s:&mut impl ImageByteSource,max:usize,window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,
    color:Option<&ColorTransform>,strict_color:bool,b:&mut Budget,c:&AtomicBool)->Result<(image::RgbaImage,(u32,u32),[u32;4],String)>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{let h=Header::parse(s,max,b,c)?;let[dw,dh]=h.display();let extent=(u32::try_from(dw)?,u32::try_from(dh)?);
        if h.icc!=color.is_some()||strict_color&&h.other_color{return Err("E_UNSUPPORTED: TIFF color authority".into());}
        let selected=window.unwrap_or([0,0,extent.0,extent.1]);let out=output.map(|v|v as usize);let n=mul(out[0],out[1])?;
        if n==0||n>max{return Err("E_BUDGET: TIFF output pixels".into());}
        b.reserve(u64::try_from(ScanlineProjection::allocation(out)?)?)?;
        let mut p=ScanlineProjection::new([h.w,h.h],h.o,selected.map(|v|v as usize),out,grid,color,b,c)?;
        rows(s,&h,p.source_footprint(),b,c,|y,x,w,row,b,c|p.row_codes(y,x,1,w,|i|h.rgba(row,i),b,c))?;
        let hash=digest(s,b,c)?;Ok((p.finish(b,c)?,extent,selected,hash))
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: TIFF output")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: TIFF projection accounting")?);result
}
pub(crate) fn decode_tiff_exact_tile(s:&mut impl ImageByteSource,max:usize,origin:[u32;2],output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<ExactPngTile>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{let h=Header::parse(s,max,b,c)?;let[dw,dh]=h.display();let[x,y]=origin.map(|v|v as usize);let[w,z]=output.map(|v|v as usize);
        let n=mul(w,z)?;if n==0||n>max||x>=dw||y>=dh{return Err("E_SCOPE: TIFF exact tile extent".into());}
        b.reserve(u64::try_from(mul(n,8)?)?)?;let mut tile=Vec::new();tile.try_reserve_exact(n)?;tile.resize(n,[0;4]);
        let vw=w.min(dw-x);let vh=z.min(dh-y);let mut covered=0;
        rows(s,&h,[x..x+vw,y..y+vh],b,c,|ry,sx,width,row,b,c|{b.charge(u64::try_from(width)?.checked_mul(8).ok_or("E_LIMIT: TIFF sample work")?,c)?;
            for i in 0..width{let(tx,ty)=oriented_xy(h.w,h.h,h.o,sx+i,ry);
                if tx>=x&&tx-x<vw&&ty>=y&&ty-y<vh{tile[(ty-y)*w+tx-x]=h.rgba(row,i)?;covered+=1;}}Ok(())})?;
        if covered!=mul(vw,vh)?{return Err("E_INTEGRITY: TIFF exact tile coverage".into());}
        b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: TIFF edge padding")?,c)?;
        for ty in 0..z{for tx in 0..w{if tx>=vw||ty>=vh{tile[ty*w+tx]=tile[ty.min(vh-1)*w+tx.min(vw-1)];}}}
        let hash=digest(s,b,c)?;Ok(ExactPngTile{pixels:tile,extent:[u32::try_from(dw)?,u32::try_from(dh)?],
            depth:if h.photo==3||h.alpha==1{16}else{u8::try_from(h.bits)?},digest:hash,srgb_intent:None,icc_present:h.icc,png_color:None,other_color_metadata:h.other_color})
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: TIFF tile")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: TIFF tile accounting")?);result
}
#[cfg(test)]mod future_tests{
    use super::*;use super::super::SliceSource;
    fn fixture(compression:u16,body:&[u8],orientation:u16)->Vec<u8>{
        let entries=[(256,4,2u32),(257,4,2),(258,3,8),(259,3,u32::from(compression)),(262,3,1),
            (273,4,134),(274,3,u32::from(orientation)),(277,3,1),(278,4,2),(279,4,body.len()as u32)];
        let mut raw=b"II\x2a\x00\x08\x00\x00\x00".to_vec();raw.extend((entries.len()as u16).to_le_bytes());
        for(tag,kind,value)in entries{raw.extend((tag as u16).to_le_bytes());raw.extend((kind as u16).to_le_bytes());raw.extend(1u32.to_le_bytes());raw.extend(value.to_le_bytes());}
        raw.extend(0u32.to_le_bytes());assert_eq!(raw.len(),134);raw.extend(body);raw
    }
    #[test]fn ordered_tiff_rows_preserve_mirrored_codes_and_settle_workspace()->Result<()>{
        let cancel=AtomicBool::new(false);
        let raw=fixture(32773,&[1,10,20,1,30,40],2);
        let hash=format!("{:x}",Sha256::digest(&raw));
        let mut b=Budget::new(1<<20,1<<20);
        b.reserve(128)?;
        let mut codes=Vec::new();
        assert!(visit_ordered_tiff_codes(&mut SliceSource(&raw),4,[2,2],&hash,&mut b,&cancel,
            |x,y,p,_,_|{codes.push((x,y,p));Ok(())})?);
        assert_eq!(codes,vec![(0,0,[5140,5140,5140,65535]),(1,0,[2570,2570,2570,65535]),
            (0,1,[10280,10280,10280,65535]),(1,1,[7710,7710,7710,65535])]);
        assert_eq!(b.live_bytes,128);
        let rotated=fixture(1,&[10,20,30,40],6);
        assert!(!visit_ordered_tiff_codes(&mut SliceSource(&rotated),4,[2,2],&hash,&mut b,&cancel,
            |_,_,_,_,_|panic!("nonordered orientation may not emit samples"))?);
        assert!(visit_ordered_tiff_codes(&mut SliceSource(&raw),4,[2,2],"wrong",&mut b,&cancel,
            |_,_,_,_,_|panic!("incorrect original may not emit samples")).is_err());
        assert_eq!(b.live_bytes,128);
        Ok(())
    }
    #[test]fn rotated_exact_and_global_tile_admit_only_intersecting_compressed_strips()->Result<()>{
        let cancel=AtomicBool::new(false);
        let table=134u32;let count_table=table+8;let body=count_table+8;
        let tags=[(256u16,4u16,1u32,2u32),(257,4,1,2),(258,3,1,8),
            (259,3,1,32773),(262,3,1,1),(273,4,2,table),(274,3,1,6),
            (277,3,1,1),(278,4,1,1),(279,4,2,count_table)];
        let mut raw=b"II\x2a\x00\x08\x00\x00\x00".to_vec();
        raw.extend((tags.len()as u16).to_le_bytes());
        for(tag,kind,count,value)in tags{raw.extend(tag.to_le_bytes());raw.extend(kind.to_le_bytes());raw.extend(count.to_le_bytes());raw.extend(value.to_le_bytes());}
        raw.extend(0u32.to_le_bytes());assert_eq!(raw.len(),table as usize);
        for value in [body,body+3,3,2]{raw.extend(value.to_le_bytes());}
        // Clockwise EXIF rotation maps the first raw strip to the right
        // column. The separate left column's PackBits literal lacks a byte.
        raw.extend([1,10,20,1,30]);
        let hash=format!("{:x}",Sha256::digest(&raw));
        let mut b=Budget::new(4<<20,1_000_000);
        let extent=probe_tiff_extent(&mut SliceSource(&raw),4,&mut b,&cancel)?;
        assert_eq!(extent.extent,[2,2]);assert_eq!(extent.digest,hash);
        assert_eq!(b.live_bytes,0);
        let tile=decode_tiff_exact_tile(&mut SliceSource(&raw),4,[1,0],[2,2],&mut b,&cancel)?;
        assert_eq!(tile.pixels,vec![[2570,2570,2570,65535],[2570,2570,2570,65535],
            [5140,5140,5140,65535],[5140,5140,5140,65535]]);
        assert_eq!(tile.digest,hash);b.release(32);
        let grid=ProjectionGrid{canvas:[2,2],origin:[1,0]};
        let (image,extent,_,observed)=decode_tiff_projection(&mut SliceSource(&raw),4,None,[1,2],Some(grid),None,true,&mut b,&cancel)?;
        assert_eq!(extent,(2,2));assert_eq!(image.as_raw().as_slice(),&[10,10,10,255,20,20,20,255]);
        assert_eq!(observed,hash);b.release(8);
        assert!(decode_tiff_exact_tile(&mut SliceSource(&raw),4,[0,0],[1,2],&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,0);
        // Even an unseen strip cannot point beyond the original's EOF.
        raw[(count_table+4)as usize..(count_table+8)as usize].copy_from_slice(&3u32.to_le_bytes());
        assert!(probe_tiff_extent(&mut SliceSource(&raw),4,&mut b,&cancel).is_err());
        assert!(decode_tiff_exact_tile(&mut SliceSource(&raw),4,[1,0],[1,2],&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,0);
        Ok(())
    }
    #[test]fn separate_rgb_planes_rejoin_actual_strip_rows_and_predictor()->Result<()>{
        let cancel=AtomicBool::new(false);
        // Two strips per plane, one row per strip. The independently supplied
        // samples exercise plane-major indexing and predictor stride one.
        let entries=12u16;let table=8+2+usize::from(entries)*12+4;
        let offsets=table+6;let counts=offsets+24;let data=counts+24;
        let tags=[(256u16,4u16,1u32,2u32),(257,4,1,2),(258,3,3,table as u32),
            (259,3,1,1),(262,3,1,2),(273,4,6,offsets as u32),(274,3,1,1),
            (277,3,1,3),(278,4,1,1),(279,4,6,counts as u32),(284,3,1,2),(317,3,1,2)];
        let mut raw=b"II\x2a\x00\x08\x00\x00\x00".to_vec();
        raw.extend(entries.to_le_bytes());
        for(tag,kind,count,value)in tags{raw.extend(tag.to_le_bytes());raw.extend(kind.to_le_bytes());raw.extend(count.to_le_bytes());raw.extend(value.to_le_bytes());}
        raw.extend(0u32.to_le_bytes());assert_eq!(raw.len(),table);
        for _ in 0..3{raw.extend(8u16.to_le_bytes());}
        for i in 0..6{raw.extend(((data+i*2)as u32).to_le_bytes());}
        for _ in 0..6{raw.extend(2u32.to_le_bytes());}
        raw.extend([10,10,30,10,50,10,70,10,90,10,110,10]);
        let mut b=Budget::new(4<<20,1_000_000);
        let tile=decode_tiff_exact_tile(&mut SliceSource(&raw),4,[0,0],[2,2],&mut b,&cancel)?;
        assert_eq!(tile.pixels,vec![[2570,12850,23130,65535],[5140,15420,25700,65535],
            [7710,17990,28270,65535],[10280,20560,30840,65535]]);
        assert_eq!(tile.digest,format!("{:x}",Sha256::digest(&raw)));
        assert_eq!(b.live_bytes,32);b.release(32);
        assert!(decode_tiff_exact_tile(&mut SliceSource(&raw[..raw.len()-1]),4,[0,0],[2,2],&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,0);Ok(())
    }
    #[test]fn deflate_reconciles_real_work_across_wide_row_chunks_and_cancellation()->Result<()>{
        use std::io::Write;
        let cancel=AtomicBool::new(false);
        let raw=vec![42u8;ROW_QUANTUM*3+17];
        let mut writer=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::default());
        writer.write_all(&raw)?;let encoded=writer.finish()?;
        let mut source=SliceSource(&encoded);let mut block=Block::new(0,encoded.len());
        let mut b=Budget::new(1<<20,1_000_000);
        let mut decoder=Decoder::new(8);let mut decoded=vec![0;raw.len()];
        decoder.row(&mut block,&mut source,&mut decoded,&mut b,&cancel)?;
        decoder.finish(&mut block,&mut source,&mut b,&cancel)?;
        assert_eq!(decoded,raw);assert!(b.work>=raw.len() as u64*4+encoded.len() as u64*8);
        let mut block=Block::new(0,encoded.len());let mut decoder=Decoder::new(8);
        let prior=b.work;decoded.fill(0);
        let cancellation=AtomicBool::new(true);
        assert!(decoder.row(&mut block,&mut source,&mut decoded,&mut b,&cancellation).is_err());
        assert_eq!(b.work,prior);assert!(decoded.iter().all(|&sample|sample==0));
        Ok(())
    }
    #[test]fn wide_predictor_checks_work_before_mutating_next_part()->Result<()>{
        let cancel=AtomicBool::new(false);
        let raw=fixture(1,&[1,2,3,4],1);
        let mut b=Budget::new(1<<20,1_000_000);
        let mut header=Header::parse(&mut SliceSource(&raw),4,&mut b,&cancel)?;
        header.predictor=2;
        let mut row=vec![1u8;ROW_QUANTUM+2];
        let mut b=Budget::new(1<<20,ROW_QUANTUM as u64*2);
        assert!(header.predict(&mut row,&mut b,&cancel).is_err());
        assert_eq!(row[ROW_QUANTUM-1],0); // Last nontrivial transformed code in first chunk.
        assert_eq!(row[ROW_QUANTUM+1],1); // Next chunk was not admitted.
        assert_eq!(b.work,ROW_QUANTUM as u64*2);
        let cancel=AtomicBool::new(true);row.fill(1);
        assert!(header.predict(&mut row,&mut b,&cancel).is_err());
        assert!(row.iter().all(|&pixel|pixel==1));
        Ok(())
    }
    #[test]fn raw_packbits_and_lzw_real_codes_and_orientation()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut lzw=Vec::new();let(mut bits,mut n)=(0u32,0u32);
        for code in [256u32,10,20,30,40,257]{bits=(bits<<9)|code;n+=9;while n>=8{n-=8;lzw.push((bits>>n)as u8);bits&=(1<<n)-1;}}
        if n>0{lzw.push((bits<<(8-n))as u8);}
        for(kind,body)in [(1,vec![10,20,30,40]),(32773,vec![1,10,20,1,30,40]),(5,lzw)]{
            let raw=fixture(kind,&body,6);let mut b=Budget::new(1<<20,1_000_000);
            let tile=decode_tiff_exact_tile(&mut SliceSource(&raw),4,[0,0],[2,2],&mut b,&cancel)?;
            assert_eq!(tile.extent,[2,2]);assert_eq!(tile.pixels,vec![[7710,7710,7710,65535],[2570,2570,2570,65535],[10280,10280,10280,65535],[5140,5140,5140,65535]]);
            assert_eq!(tile.digest,format!("{:x}",Sha256::digest(&raw)));assert_eq!(b.live_bytes,32);b.release(32);
            assert!(decode_tiff_exact_tile(&mut SliceSource(&raw[..raw.len()-1]),4,[0,0],[2,2],&mut b,&cancel).is_err());assert_eq!(b.live_bytes,0);
        }Ok(())
    }
}
