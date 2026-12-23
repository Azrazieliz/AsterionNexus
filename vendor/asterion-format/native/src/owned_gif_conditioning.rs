//! Authenticated, bounded GIF still-image conditioning. LZW emits one raster
//! row at a time; even interlaced/offset images never retain a logical canvas.
//! A multi-frame GIF has a distinct temporal meaning and is never silently
//! reduced to its first frame by a still-image request.
use super::{png_conditioning::{ImageByteSource,ProjectionGrid,ScanlineProjection,ExactPngTile,RasterExtent},Budget};
use crate::Result;
use image::RgbaImage;
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

const SCRATCH:u64=48<<10;
type Pixel=[u8;4];
type Projection=(RgbaImage,(u32,u32),[u32;4],String);

struct Reader<'a,S>{source:&'a mut S,at:usize,hash:Sha256}
impl<'a,S:ImageByteSource> Reader<'a,S>{
    fn new(source:&'a mut S)->Self{Self{source,at:0,hash:Sha256::new()}}
    fn read(&mut self,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let end=self.at.checked_add(out.len()).ok_or("E_LIMIT: GIF source extent")?;
        if end>self.source.len(){return Err("E_TRUNCATED: GIF authenticated range".into());}
        b.charge(u64::try_from(out.len())?.checked_mul(2).ok_or("E_LIMIT: GIF read work")?,c)?;
        self.source.read_at(self.at,out)?;
        self.hash.update(&*out);self.at=end;Ok(())
    }
    fn array<const N:usize>(&mut self,b:&mut Budget,c:&AtomicBool)->Result<[u8;N]>{
        let mut out=[0;N];self.read(&mut out,b,c)?;Ok(out)
    }
    fn byte(&mut self,b:&mut Budget,c:&AtomicBool)->Result<u8>{Ok(self.array::<1>(b,c)?[0])}
    fn skip_blocks(&mut self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut scratch=[0;255];
        loop{let n=usize::from(self.byte(b,c)?);if n==0{return Ok(());}
            self.read(&mut scratch[..n],b,c)?;}
    }
    fn finish(self)->Result<String>{
        if self.at!=self.source.len(){return Err("E_INTEGRITY: GIF bytes after trailer".into());}
        Ok(format!("{:x}",self.hash.finalize()))
    }
}
fn u16_at(v:&[u8],i:usize)->usize{usize::from(u16::from_le_bytes([v[i],v[i+1]]))}
fn count(w:usize,h:usize)->Result<usize>{w.checked_mul(h).ok_or_else(||"E_LIMIT: GIF raster extent".into())}
struct Palette{raw:[u8;768],n:usize}
impl Palette{
    fn read<S:ImageByteSource>(r:&mut Reader<'_,S>,packed:u8,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if packed&0x80==0{return Ok(None);}
        let n=1usize<<(usize::from(packed&7)+1);
        let mut raw=[0;768];r.read(&mut raw[..n*3],b,c)?;Ok(Some(Self{raw,n}))
    }
    fn pixel(&self,index:u8)->Result<Pixel>{
        let i=usize::from(index);if i>=self.n{return Err("E_MEDIA: GIF index outside actual color table".into());}
        let at=i*3;Ok([self.raw[at],self.raw[at+1],self.raw[at+2],255])
    }
}
struct Header{width:usize,height:usize,global:Option<Palette>,background:u8}
impl Header{
    fn read<S:ImageByteSource>(r:&mut Reader<'_,S>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let sig=r.array::<6>(b,c)?;
        if &sig!=b"GIF87a"&&&sig!=b"GIF89a"{return Err("E_MEDIA: GIF signature".into());}
        let d=r.array::<7>(b,c)?;let(width,height)=(u16_at(&d,0),u16_at(&d,2));
        if width==0||height==0||count(width,height)?>maximum{return Err("E_BUDGET: GIF logical canvas".into());}
        // Non-square presentation requires a separately enrolled aspect law.
        // Never silently treat that presentation as calibrated square pixels.
        if !matches!(d[6],0|49){return Err("E_CAPABILITY: GIF non-square pixel aspect".into());}
        let global=Palette::read(r,d[4],b,c)?;
        if let Some(p)=&global{p.pixel(d[5])?;}
        Ok(Self{width,height,global,background:d[5]})
    }
}
/// Sub-block reader retains at most one 255-byte block. All consumed
/// original bytes (including metadata and terminal padding) enter the digest.
struct Bits<'a,'s,S>{r:&'a mut Reader<'s,S>,block:[u8;255],at:usize,len:usize,
    word:u32,used:u8,terminal:bool,encoded:usize,maximum:usize}
impl<'a,'s,S:ImageByteSource> Bits<'a,'s,S>{
    fn new(r:&'a mut Reader<'s,S>,maximum:usize)->Self{
        Self{r,block:[0;255],at:0,len:0,word:0,used:0,terminal:false,encoded:0,maximum}
    }
    fn refill(&mut self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.terminal{return Ok(());}
        let n=usize::from(self.r.byte(b,c)?);
        if n==0{self.terminal=true;return Ok(());}
        self.encoded=self.encoded.checked_add(n).filter(|n|*n<=self.maximum).ok_or("E_BUDGET: GIF sub-block extent")?;
        self.r.read(&mut self.block[..n],b,c)?;self.at=0;self.len=n;Ok(())
    }
    fn octet(&mut self,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        if self.at==self.len{self.refill(b,c)?;}
        if self.terminal{return Err("E_TRUNCATED: GIF LZW end code".into());}
        let v=self.block[self.at];self.at+=1;Ok(v)
    }
    fn code(&mut self,n:u8,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        b.charge(1,c)?;
        while self.used<n{self.word|=u32::from(self.octet(b,c)?)<<self.used;self.used+=8;}
        let code=self.word&((1u32<<n)-1);self.word>>=n;self.used-=n;Ok(code as usize)
    }
    fn finish(mut self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        // End code stops raster production, not encoded extent accounting.
        // Consume and bear the same bound on all trailing sub-block bytes.
        while !self.terminal{self.refill(b,c)?;}Ok(())
    }
}
fn lzw<S:ImageByteSource>(r:&mut Reader<'_,S>,minimum:u8,pixels:usize,maximum:usize,b:&mut Budget,c:&AtomicBool,
    mut emit:impl FnMut(u8,&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    if !(2..=8).contains(&minimum){return Err("E_MEDIA: GIF LZW minimum code size".into());}
    let mut bits=Bits::new(r,maximum);let clear=1usize<<minimum;let stop=clear+1;let mut next=stop+1;
    let mut width=minimum+1;let mut previous=None::<usize>;let mut initialized=false;let mut written=0usize;
    let mut prefix=[0u16;4096];let mut suffix=[0u8;4096];let mut stack=[0u8;4096];
    loop{
        let code=bits.code(width,b,c)?;
        if code==clear{next=stop+1;width=minimum+1;previous=None;initialized=true;continue;}
        if !initialized{return Err("E_MEDIA: GIF LZW initial clear is missing".into());}
        if code==stop{break;}
        let special=code==next;
        if code>next||code>=4096||special&&previous.is_none(){return Err("E_MEDIA: GIF LZW dictionary reference".into());}
        let mut current=if special{previous.ok_or("E_MEDIA: GIF previous code")?}else{code};let mut length=0usize;
        while current>=clear{
            b.charge(1,c)?;
            if current<=stop||current>=next||length>=stack.len()-1{return Err("E_MEDIA: GIF LZW chain".into());}
            stack[length]=suffix[current];length+=1;
            let parent=usize::from(prefix[current]);if parent>=current{return Err("E_MEDIA: cyclic GIF dictionary".into());}
            current=parent;
        }
        let first=u8::try_from(current)?;stack[length]=first;length+=1;
        let emitted=length+usize::from(special);
        written=written.checked_add(emitted).filter(|n|*n<=pixels).ok_or("E_INTEGRITY: GIF raster exceeds descriptor")?;
        b.charge(u64::try_from(emitted)?,c)?;
        for &v in stack[..length].iter().rev(){emit(v,b,c)?;}
        if special{emit(first,b,c)?;}
        if let Some(old)=previous{
            if next<4096{prefix[next]=u16::try_from(old)?;suffix[next]=first;next+=1;
                if next==(1usize<<width)&&width<12{width+=1;}}
        }
        previous=Some(code);
    }
    if written!=pixels{return Err("E_TRUNCATED: GIF raster pixel count".into());}
    bits.finish(b,c)
}
/// Decode one authenticated temporal GIF raster from the cursor immediately
/// after its minimum code size. No encoded or decoded raster is retained.
pub(super) fn visit_range_gif_indices(source:&mut impl ImageByteSource,at:&mut usize,
    minimum:u8,pixels:usize,maximum:usize,b:&mut Budget,c:&AtomicBool,
    emit:impl FnMut(u8,&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let mut reader=Reader::new(source);reader.at=*at;
        lzw(&mut reader,minimum,pixels,maximum,b,c,emit)?;
        *at=reader.at;Ok(())
    })
}
pub(super) fn interlace_y(mut row:usize,h:usize,interlaced:bool)->Result<usize>{
    if !interlaced{return if row<h{Ok(row)}else{Err("E_INTEGRITY: GIF row incidence".into())};}
    for (start,step) in [(0usize,8usize),(4,8),(2,4),(1,2)]{
        let n=if start<h{(h-1-start)/step+1}else{0};
        if row<n{return Ok(start+row*step);}row-=n;
    }
    Err("E_INTEGRITY: GIF interlace incidence".into())
}
fn visit_still<S:ImageByteSource>(r:&mut Reader<'_,S>,head:&Header,raster:bool,b:&mut Budget,c:&AtomicBool,
    mut sink:impl FnMut(usize,&[Pixel],&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    let mut pending=None::<Option<u8>>;let mut seen=false;
    loop{
        match r.byte(b,c)?{
            0x3b=>{
                if !seen||pending.is_some(){return Err("E_TRUNCATED: complete GIF still graphic".into());}
                return Ok(());
            },
            0x21=>match r.byte(b,c)?{
                0xf9=>{
                    if pending.is_some()||r.byte(b,c)?!=4{return Err("E_MEDIA: GIF graphic control repetition/extent".into());}
                    let control=r.array::<4>(b,c)?;
                    if control[0]&0xe2!=0||((control[0]>>2)&7)>3||r.byte(b,c)?!=0{
                        return Err("E_CAPABILITY: GIF interactive or undefined graphic control".into());
                    }
                    pending=Some(if control[0]&1!=0{Some(control[3])}else{None});
                },
                0xff=>{
                    if r.byte(b,c)?!=11{return Err("E_MEDIA: GIF application identifier extent".into());}
                    let app=r.array::<11>(b,c)?;
                    // Color profiles are not ignored or presented as sRGB.
                    if &app==b"ICCRGBG1012"{return Err("E_CAPABILITY: GIF embedded ICC color authority".into());}
                    if !matches!(&app,b"NETSCAPE2.0"|b"ANIMEXTS1.0"){
                        return Err("E_CAPABILITY: GIF application rendering semantics not enrolled".into());
                    }
                    r.skip_blocks(b,c)?;
                },
                0xfe=>r.skip_blocks(b,c)?,
                _=>return Err("E_CAPABILITY: GIF unsupported rendering extension".into()),
            },
            0x2c=>{
                if seen{return Err("E_CAPABILITY: temporal GIF requires an explicit temporal acquisition".into());}
                let d=r.array::<9>(b,c)?;let(x,y,w,h)=(u16_at(&d,0),u16_at(&d,2),u16_at(&d,4),u16_at(&d,6));
                if w==0||h==0||x.checked_add(w).is_none_or(|v|v>head.width)||
                    y.checked_add(h).is_none_or(|v|v>head.height)||d[8]&0x18!=0{
                    return Err("E_MEDIA: GIF actual raster rectangle or reserved bits".into());
                }
                let local=Palette::read(r,d[8],b,c)?;
                let palette=local.as_ref().or(head.global.as_ref()).ok_or("E_MEDIA: GIF raster lacks actual palette")?;
                let transparent=pending.take().flatten();
                if let Some(i)=transparent{palette.pixel(i)?;}
                let minimum=r.byte(b,c)?;
                if !raster{
                    if !(2..=8).contains(&minimum){return Err("E_MEDIA: GIF LZW minimum code size".into());}
                    r.skip_blocks(b,c)?;seen=true;continue;
                }
                let fill=if transparent.is_some(){[0;4]}else{
                    head.global.as_ref().map(|p|p.pixel(head.background)).transpose()?.unwrap_or([0;4])
                };
                let bytes=u64::try_from(count(head.width,4)?)?;b.reserve(bytes)?;
                let mut row=Vec::new();row.try_reserve_exact(head.width)?;row.resize(head.width,fill);
                for ry in 0..head.height{
                    if ry<y||ry>=y+h{b.charge(u64::try_from(head.width)?,c)?;sink(ry,&row,b,c)?;}
                }
                let mut at=0usize;
                lzw(r,minimum,count(w,h)?,usize::MAX,b,c,|index,b,c|{
                    let pixel=palette.pixel(index)?;let col=at%w;
                    row[x+col]=if transparent==Some(index){fill}else{pixel};at+=1;
                    if col==w-1{
                        b.charge(u64::try_from(head.width)?,c)?;
                        let ry=interlace_y(at/w-1,h,d[8]&0x40!=0)?;
                        sink(y+ry,&row,b,c)?;
                        row[x..x+w].fill(fill);
                    }
                    Ok(())
                })?;
                if at!=count(w,h)?{return Err("E_INTEGRITY: GIF row coverage".into());}
                drop(row);b.release(bytes);seen=true;
            },
            _=>return Err("E_MEDIA: invalid GIF block introducer".into()),
        }
    }
}
/// Authenticate exactly the admitted single still's framing, palette scope,
/// canvas and original bytes. Compressed LZW code validity is not a geometry
/// observation and is required when the selected pixels are requested.
pub(crate) fn probe_gif_extent(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<RasterExtent>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let mut r=Reader::new(source);let h=Header::read(&mut r,maximum,b,c)?;
        visit_still(&mut r,&h,false,b,c,|_,_,_,_|Ok(()))?;
        let digest=r.finish()?;
        Ok(RasterExtent{extent:[u32::try_from(h.width)?,u32::try_from(h.height)?],depth:8,
            digest,srgb_intent:None,icc_present:false,png_color:None,other_color_metadata:false})
    })
}

pub(crate) fn decode_gif_projection(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,
    output:[u32;2],grid:Option<ProjectionGrid>,b:&mut Budget,c:&AtomicBool)->Result<Projection>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let mut r=Reader::new(source);let h=Header::read(&mut r,maximum,b,c)?;
        let extent=(u32::try_from(h.width)?,u32::try_from(h.height)?);
        let selected=window.unwrap_or([0,0,extent.0,extent.1]);
        let out=output.map(|v|v as usize);let pixels=count(out[0],out[1])?;
        if pixels==0||pixels>maximum{return Err("E_BUDGET: GIF projection extent".into());}
        b.reserve(u64::try_from(ScanlineProjection::allocation(out)?)?)?;
        let mut projection=ScanlineProjection::new([h.width,h.height],1,selected.map(|v|v as usize),out,grid,None,b,c)?;
        visit_still(&mut r,&h,true,b,c,|y,row,b,c|projection.row(y,0,1,h.width,|x|Ok(row[x]),b,c))?;
        let hash=r.finish()?;Ok((projection.finish(b,c)?,extent,selected,hash))
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: GIF output bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: GIF projection accounting")?);
    result
}
pub(crate) fn decode_gif_exact_tile(source:&mut impl ImageByteSource,maximum:usize,origin:[u32;2],
    output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<ExactPngTile>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let mut r=Reader::new(source);let head=Header::read(&mut r,maximum,b,c)?;
        let[x,y]=origin.map(|v|v as usize);let[w,h]=output.map(|v|v as usize);
        let n=count(w,h)?;
        if n==0||n>maximum||x>=head.width||y>=head.height{return Err("E_SCOPE: exact GIF tile extent".into());}
        b.reserve(u64::try_from(count(n,8)?)?)?;
        let mut tile=Vec::new();tile.try_reserve_exact(n)?;tile.resize(n,[0u16;4]);
        let vw=w.min(head.width-x);let vh=h.min(head.height-y);let mut covered=0usize;
        visit_still(&mut r,&head,true,b,c,|ry,row,b,c|{
            if ry>=y&&ry-y<vh{
                b.charge(u64::try_from(vw)?.checked_mul(4).ok_or("E_LIMIT: GIF tile work")?,c)?;
                for tx in 0..vw{tile[(ry-y)*w+tx]=row[x+tx].map(|v|u16::from(v)*257);covered+=1;}
            }
            Ok(())
        })?;
        let hash=r.finish()?;
        if covered!=count(vw,vh)?{return Err("E_INTEGRITY: GIF exact tile coverage".into());}
        b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: GIF tile padding")?,c)?;
        for ty in 0..h{for tx in 0..w{if tx>=vw||ty>=vh{tile[ty*w+tx]=tile[ty.min(vh-1)*w+tx.min(vw-1)];}}}
        Ok(ExactPngTile{pixels:tile,extent:[u32::try_from(head.width)?,u32::try_from(head.height)?],depth:8,
            digest:hash,srgb_intent:None,icc_present:false,png_color:None,other_color_metadata:false})
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: GIF tile bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: GIF exact tile accounting")?);
    result
}

#[cfg(test)]
mod future_tests{
    use super::*;
    use super::super::SliceSource;
    fn fixture(w:u16,h:u16,interlace:bool)->Vec<u8>{
        let mut out=b"GIF89a".to_vec();out.extend(w.to_le_bytes());out.extend(h.to_le_bytes());
        out.extend([0x81,0,0,0,0,0,255,0,0,0,255,0,0,0,255]);
        out.extend([0x21,0xf9,4,1,0,0,0,0]);
        out.extend([0x2c,0,0,0,0]);out.extend(w.to_le_bytes());out.extend(h.to_le_bytes());out.push(if interlace{0x40}else{0});out.push(2);
        // Emit independent explicit clear and literal codes, then EOI.
        let mut bytes=Vec::new();let(mut bits,mut n)=(0u32,0u32);
        let mut code=|v:u8|{bits|=u32::from(v)<<n;n+=3;if n>=8{bytes.push(bits as u8);bits>>=8;n-=8;}};
        for ry in 0..usize::from(h){
            let y=interlace_y(ry,h as usize,interlace).unwrap();
            for x in 0..usize::from(w){code(4);code(((x+y)%4)as u8);}
        }
        code(5);drop(code);if n>0{bytes.push(bits as u8);}
        for block in bytes.chunks(255){out.push(block.len()as u8);out.extend(block);}
        out.extend([0,0x3b]);out
    }
    #[test]
    fn exact_interlaced_codes_transparency_and_edge_padding()->Result<()>{
        let raw=fixture(4,5,true);let cancel=AtomicBool::new(false);
        let mut b=Budget::new(256<<10,10_000_000);
        let tile=decode_gif_exact_tile(&mut SliceSource(&raw),100,[2,3],[3,3],&mut b,&cancel)?;
        assert_eq!(tile.extent,[4,5]);assert_eq!(tile.digest,format!("{:x}",Sha256::digest(&raw)));
        let expected=[[0u16;4],[65535,0,0,65535],[0,65535,0,65535],[0,0,65535,65535]];
        for ty in 0..3{for tx in 0..3{assert_eq!(tile.pixels[ty*3+tx],expected[(2+tx.min(1)+3+ty.min(1))%4]);}}
        assert_eq!(b.live_bytes,3*3*8);Ok(())
    }
    #[test]
    fn large_original_can_project_without_original_canvas_and_reject_truncation()->Result<()>{
        let raw=fixture(512,512,true);let cancel=AtomicBool::new(false);
        let mut b=Budget::new(192<<10,100_000_000);
        let (im,extent,_,hash)=decode_gif_projection(&mut SliceSource(&raw),512*512,None,[16,16],None,&mut b,&cancel)?;
        assert_eq!(im.dimensions(),(16,16));assert_eq!(extent,(512,512));
        assert_eq!(hash,format!("{:x}",Sha256::digest(&raw)));assert!(b.peak_bytes<512*512*4);
        b.release(16*16*4);let before=b.live_bytes;
        assert!(decode_gif_projection(&mut SliceSource(&raw[..raw.len()-1]),512*512,None,[16,16],None,&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,before);Ok(())
    }
    // Independent code sequence crosses the three-to-four-bit boundary and
    // exercises the special next-dictionary-code case, unlike clear/literal fixtures.
    #[test]
    fn lzw_dictionary_growth_and_forward_phrase_decode_actual_codes()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(256<<10,1_000_000);
        // clear, literal 1, next=6 (11), next=7 (111), literal 0, EOI.
        // Decoded indices: [1,1,1,1,1,1,0]. Width becomes four after code 7.
        let mut bits=0u32;let mut shift=0u32;
        for (code,width) in [(4u32,3u32),(1,3),(6,3),(7,3),(0,4),(5,4)]{
            bits|=code<<shift;shift+=width;
        }
        let raw=[3,bits as u8,(bits>>8)as u8,(bits>>16)as u8,0];
        let mut source=SliceSource(&raw);let mut reader=Reader::new(&mut source);
        let mut actual=Vec::new();
        lzw(&mut reader,2,7,usize::MAX,&mut b,&cancel,|v,_,_|{actual.push(v);Ok(())})?;
        assert_eq!(actual,[1,1,1,1,1,1,0]);
        assert_eq!(reader.finish()?,format!("{:x}",Sha256::digest(raw)));
        Ok(())
    }
    #[test]
    fn multi_frame_and_unsupported_color_authority_are_not_silently_discarded()->Result<()>{
        let raw=fixture(2,2,false);let cancel=AtomicBool::new(false);let mut b=Budget::new(256<<10,1_000_000);
        let mut animated=raw[..raw.len()-1].to_vec();
        // Header is 13 bytes and the global four-entry table is 12 bytes.
        animated.extend_from_slice(&raw[25..]);
        assert!(decode_gif_exact_tile(&mut SliceSource(&animated),16,[0,0],[2,2],&mut b,&cancel).is_err());
        let mut icc=raw[..25].to_vec();icc.extend([0x21,0xff,11]);icc.extend(b"ICCRGBG1012");icc.push(0);icc.extend_from_slice(&raw[25..]);
        assert!(decode_gif_projection(&mut SliceSource(&icc),16,None,[2,2],None,&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,0);Ok(())
    }
}
