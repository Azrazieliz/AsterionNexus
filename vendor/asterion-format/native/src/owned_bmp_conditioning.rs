//! Bounded authenticated BMP raster and RLE4/RLE8 decoding. Native original
//! code samples and actual bottom-up/top-down row incidence are preserved.
//! The whole compressed source and the whole decoded canvas are never retained.
use super::{png_conditioning::{ImageByteSource,ProjectionGrid,ScanlineProjection,ExactPngTile,RasterExtent},image_color::{ColorTransform,MAX_PROFILE},Budget};
use crate::Result;
use image::RgbaImage;
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

const SCRATCH:u64=32<<10;
type Pixel=[u16;4];
type Projection=(RgbaImage,(u32,u32),[u32;4],String);
fn add(a:usize,z:usize)->Result<usize>{a.checked_add(z).ok_or_else(||"E_LIMIT: BMP byte extent".into())}
fn mul(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: BMP raster extent".into())}
fn le16(a:&[u8],at:usize)->Result<u16>{Ok(u16::from_le_bytes(a.get(at..add(at,2)?).ok_or("E_TRUNCATED: BMP short")?.try_into()?))}
fn le32(a:&[u8],at:usize)->Result<u32>{Ok(u32::from_le_bytes(a.get(at..add(at,4)?).ok_or("E_TRUNCATED: BMP long")?.try_into()?))}
fn signed32(a:&[u8],at:usize)->Result<i32>{Ok(i32::from_le_bytes(a.get(at..add(at,4)?).ok_or("E_TRUNCATED: BMP signed long")?.try_into()?))}
struct Reader<'a,S>{source:&'a mut S,at:usize,hash:Sha256}
impl<'a,S:ImageByteSource> Reader<'a,S>{
    fn new(source:&'a mut S)->Self{Self{source,at:0,hash:Sha256::new()}}
    fn read(&mut self,out:&mut[u8],end:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let next=add(self.at,out.len())?;
        if next>end||next>self.source.len(){return Err("E_TRUNCATED: BMP authenticated range".into());}
        b.charge(u64::try_from(out.len())?.checked_mul(2).ok_or("E_LIMIT: BMP read work")?,c)?;
        self.source.read_at(self.at,out)?;self.hash.update(&*out);self.at=next;Ok(())
    }
    fn array<const N:usize>(&mut self,end:usize,b:&mut Budget,c:&AtomicBool)->Result<[u8;N]>{
        let mut a=[0;N];self.read(&mut a,end,b,c)?;Ok(a)
    }
    fn skip_to(&mut self,end:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if end<self.at||end>self.source.len(){return Err("E_SCOPE: BMP forward authenticated range".into());}
        let mut buf=[0u8;8192];while self.at<end{let n=(end-self.at).min(buf.len());self.read(&mut buf[..n],end,b,c)?;}Ok(())
    }
    fn finish(mut self,b:&mut Budget,c:&AtomicBool)->Result<String>{self.skip_to(self.source.len(),b,c)?;Ok(format!("{:x}",self.hash.finalize()))}
}
#[derive(Clone,Copy)]
struct Mask{mask:u32,shift:u32,bits:u32}
impl Mask{
    fn new(mask:u32,depth:u16,optional:bool)->Result<Self>{
        if mask==0{if optional{return Ok(Self{mask:0,shift:0,bits:0});}return Err("E_MEDIA: missing BMP color bit mask".into());}
        let shift=mask.trailing_zeros();let bits=mask.count_ones();
        if bits>16||shift+bits>u32::from(depth)||mask>>shift!=(1u32<<bits)-1{
            return Err("E_CAPABILITY: BMP non-contiguous or greater-than-16-bit component".into());}
        Ok(Self{mask,shift,bits})
    }
    fn expand(self,word:u32)->u16{
        if self.mask==0{return 65535;}
        let max=(1u64<<self.bits)-1;
        (((u64::from((word&self.mask)>>self.shift))*65535+max/2)/max)as u16
    }
}
struct Header{
    width:usize,height:usize,top_down:bool,bits:u16,compression:u32,stride:usize,
    pixel_start:usize,pixel_end:usize,palette:[Pixel;256],palette_len:usize,masks:Option<[Mask;4]>,
    depth:u8,profile:Option<(usize,usize)>,other_color:bool,srgb_intent:Option<u8>,
}
impl Header{
    fn read<S:ImageByteSource>(r:&mut Reader<'_,S>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let length=r.source.len();let file=r.array::<14>(length,b,c)?;
        if &file[..2]!=b"BM"{return Err("E_TYPE: actual BMP signature".into());}
        let declared=usize::try_from(le32(&file,2)?)?;
        if declared!=0&&declared!=length{return Err("E_INTEGRITY: BMP file extent".into());}
        let pixel_start=usize::try_from(le32(&file,10)?)?;
        let dib_size=usize::try_from(le32(&r.array::<4>(length,b,c)?,0)?)?;
        if !matches!(dib_size,12|40|52|56|108|124){return Err("E_CAPABILITY: BMP DIB header variant".into());}
        let mut dib=[0u8;124];dib[..4].copy_from_slice(&(dib_size as u32).to_le_bytes());
        r.read(&mut dib[4..dib_size],length,b,c)?;
        let core=dib_size==12;
        let (width,height,top_down,planes,bits,compression,size_image,colors)=if core{
            (usize::from(le16(&dib,4)?),usize::from(le16(&dib,6)?),false,le16(&dib,8)?,le16(&dib,10)?,0,0usize,0usize)
        }else{
            let w=signed32(&dib,4)?;let h=signed32(&dib,8)?;
            if w<=0||h==0||h==i32::MIN{return Err("E_MEDIA: BMP signed raster extent".into());}
            (usize::try_from(w)?,usize::try_from(h.unsigned_abs())?,h<0,le16(&dib,12)?,le16(&dib,14)?,
                le32(&dib,16)?,usize::try_from(le32(&dib,20)?)?,usize::try_from(le32(&dib,32)?)?)
        };
        if width==0||height==0||mul(width,height)?>maximum||planes!=1{return Err("E_RESOURCE: actual BMP raster grant/planes".into());}
        if !(matches!(compression,0)&&matches!(bits,1|4|8|16|24|32)||
            compression==1&&bits==8&&!top_down||compression==2&&bits==4&&!top_down||
            matches!(compression,3|6)&&matches!(bits,16|32)){
            return Err("E_CAPABILITY: BMP compression/precision/orientation combination".into());
        }
        let stride=mul(add(mul(width,usize::from(bits))?,31)?/32,4)?;
        let masks=if matches!(bits,16|32){
            let mut raw=if bits==16{[0x7c00,0x03e0,0x001f,0]}else{[0x00ff0000,0x0000ff00,0x000000ff,0]};
            if matches!(compression,3|6){
                if dib_size>=52{for(k,v)in raw[..3].iter_mut().enumerate(){*v=le32(&dib,40+k*4)?;}raw[3]=if dib_size>=56{le32(&dib,52)?}else{0};}
                else{for v in &mut raw[..3]{*v=le32(&r.array::<4>(length,b,c)?,0)?;}if compression==6{raw[3]=le32(&r.array::<4>(length,b,c)?,0)?;}}
                if compression==6&&raw[3]==0{return Err("E_MEDIA: BMP explicit alpha mask absent".into());}
            }else if dib_size>=56&&le32(&dib,52)?!=0{
                // A declared alpha mask is meaningful only with actual
                // bitfield authority, not the unused BI_RGB high byte.
                return Err("E_CAPABILITY: ambiguous BMP BI_RGB alpha declaration".into());
            }
            let mut used=0;let mut result=[Mask{mask:0,shift:0,bits:0};4];
            for k in 0..4{if used&raw[k]!=0{return Err("E_MEDIA: overlapping BMP masks".into());}used|=raw[k];result[k]=Mask::new(raw[k],bits,k==3)?;}
            Some(result)
        }else{None};
        let depth=if masks.is_some_and(|m|m.iter().any(|v|v.bits!=0&&v.bits!=8)){16}else{8};
        let mut palette=[[0,0,0,65535];256];
        let palette_len=if bits<=8{
            let max=1usize<<bits;let n=if colors==0{max}else{colors};
            if n==0||n>max{return Err("E_MEDIA: BMP palette extent".into());}
            for p in &mut palette[..n]{
                let [blue,green,red]=r.array::<3>(pixel_start,b,c)?;
                if !core{let _=r.array::<1>(pixel_start,b,c)?;}
                *p=[u16::from(red)*257,u16::from(green)*257,u16::from(blue)*257,65535];
            }n
        }else{
            // A nonindexed color table is an optional optimization hint, not
            // an alternative interpretation of the native direct-color pixels.
            if colors>0{let end=add(r.at,mul(colors,if core{3}else{4})?)?;if end>pixel_start{return Err("E_SCOPE: BMP auxiliary color table".into());}r.skip_to(end,b,c)?;}0
        };
        let mut profile=None;let mut other_color=false;let mut srgb_intent=None;
        if dib_size>=108{
            match le32(&dib,56)?{
                0x73524742|0x57696e20=>{
                    if dib_size==124{srgb_intent=match le32(&dib,108)?{0=>None,1=>Some(2),2=>Some(1),4=>Some(0),8=>Some(3),_=>return Err("E_MEDIA: BMP rendering intent".into())};}
                },
                0x4d424544=>{
                    if dib_size!=124{return Err("E_MEDIA: embedded BMP profile requires V5 header".into());}
                    let start=add(14,usize::try_from(le32(&dib,112)?)?)?;let n=usize::try_from(le32(&dib,116)?)?;
                    if n==0||n>MAX_PROFILE||start<r.at||add(start,n)?>length{return Err("E_SCOPE: actual BMP embedded ICC profile extent".into());}
                    profile=Some((start,n));
                },
                // A calibrated RGB endpoint/gamma matrix or linked external
                // profile cannot be silently replaced by sRGB.
                _=>other_color=true,
            }
            if dib_size==124&&profile.is_none()&&(le32(&dib,112)?!=0||le32(&dib,116)?!=0){other_color=true;}
        }
        if pixel_start<r.at||pixel_start>=length{return Err("E_SCOPE: BMP pixel array offset".into());}
        let physical_end=if let Some((start,n))=profile{
            if start<pixel_start{if add(start,n)?>pixel_start{return Err("E_CONFLICT: BMP profile overlaps raster".into());}length}else{start}
        }else{length};
        let pixel_end=if matches!(compression,1|2){
            if size_image==0{physical_end}else{add(pixel_start,size_image)?}
        }else{
            let extent=mul(stride,height)?;
            if size_image!=0&&size_image!=extent{return Err("E_INTEGRITY: BMP direct raster size".into());}
            add(pixel_start,extent)?
        };
        if pixel_end>physical_end||pixel_end<=pixel_start{return Err("E_TRUNCATED: BMP actual pixel data extent".into());}
        Ok(Self{width,height,top_down,bits,compression,stride,pixel_start,pixel_end,palette,palette_len,masks,depth,profile,other_color,srgb_intent})
    }
    fn color(&self,index:usize)->Result<Pixel>{if index>=self.palette_len{return Err("E_MEDIA: BMP palette index outside declared table".into());}Ok(self.palette[index])}
    fn y(&self,raw:usize)->usize{if self.top_down{raw}else{self.height-1-raw}}
    fn direct(&self,row:&[u8],x:usize)->Result<Pixel>{
        Ok(match self.bits{
            1=>self.color(usize::from((row[x/8]>>(7-x%8))&1))?,
            4=>self.color(usize::from(if x%2==0{row[x/2]>>4}else{row[x/2]&15}))?,
            8=>self.color(usize::from(row[x]))?,
            16|32=>{
                let word=if self.bits==16{u32::from(le16(row,x*2)?)}else{le32(row,x*4)?};
                self.masks.ok_or("E_INVARIANT: BMP component masks")?.map(|m|m.expand(word))
            },
            24=>{let at=x*3;[u16::from(row[at+2])*257,u16::from(row[at+1])*257,u16::from(row[at])*257,65535]},
            _=>return Err("E_INVARIANT: BMP decoded precision".into()),
        })
    }
}
/// Authenticate the original, geometry and declared BMP pixel range
/// without interpreting indexed samples or expanding RLE rows. A subsequent
/// selected raster window still performs all of its own code validation.
pub(crate) fn probe_bmp_extent(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<RasterExtent>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let mut r=Reader::new(source);let h=Header::read(&mut r,maximum,b,c)?;
        let digest=r.finish(b,c)?;
        Ok(RasterExtent{extent:[u32::try_from(h.width)?,u32::try_from(h.height)?],depth:h.depth,
            digest,srgb_intent:h.srgb_intent,icc_present:h.profile.is_some(),png_color:None,other_color_metadata:h.other_color})
    })
}

pub(super) fn profile(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    b.reserve(SCRATCH)?;
    let mut r=Reader::new(source);let h=Header::read(&mut r,usize::MAX,b,c)?;
    if let Some((start,n))=h.profile{
        b.reserve(u64::try_from(n)?)?;let mut raw=Vec::new();raw.try_reserve_exact(n)?;raw.resize(n,0);
        b.charge(u64::try_from(n)?,c)?;r.source.read_at(start,&mut raw)?;Ok(Some(raw))
    }else{Ok(None)}
}
fn rows<S:ImageByteSource>(r:&mut Reader<'_,S>,h:&Header,b:&mut Budget,c:&AtomicBool,
    mut sink:impl FnMut(usize,&[Pixel],&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    r.skip_to(h.pixel_start,b,c)?;
    let row_bytes=u64::try_from(mul(h.width,8)?)?;
    b.reserve(row_bytes)?;
    let mut row=Vec::new();row.try_reserve_exact(h.width)?;row.resize(h.width,[0;4]);
    if matches!(h.compression,1|2){
        let background=h.color(0)?;row.fill(background);let(mut x,mut y)=(0usize,0usize);
        let mut emit=|y:usize,row:&mut Vec<Pixel>,b:&mut Budget,c:&AtomicBool|->Result<()>{
            if y>=h.height{return Err("E_SCOPE: BMP RLE row beyond raster".into());}
            b.charge(u64::try_from(h.width)?,c)?;sink(h.y(y),row,b,c)?;row.fill(background);Ok(())
        };
        loop{
            let [n,op]=r.array::<2>(h.pixel_end,b,c)?;
            if n!=0{
                let n=usize::from(n);if y>=h.height||add(x,n)?>h.width{return Err("E_SCOPE: BMP encoded run extent".into());}
                b.charge(u64::try_from(n)?,c)?;
                for i in 0..n{let index=if h.compression==1{op}else if i%2==0{op>>4}else{op&15};row[x+i]=h.color(usize::from(index))?;}x+=n;
            }else{match op{
                0=>{emit(y,&mut row,b,c)?;y+=1;x=0;},
                1=>{while y<h.height{emit(y,&mut row,b,c)?;y+=1;}break;},
                2=>{
                    let[dx,dy]=r.array::<2>(h.pixel_end,b,c)?;
                    let nx=add(x,usize::from(dx))?;let ny=add(y,usize::from(dy))?;
                    if nx>h.width||ny>=h.height{return Err("E_SCOPE: BMP RLE delta beyond raster".into());}
                    while y<ny{emit(y,&mut row,b,c)?;y+=1;}x=nx;
                },
                n=>{
                    let n=usize::from(n);if y>=h.height||add(x,n)?>h.width{return Err("E_SCOPE: BMP absolute run extent".into());}
                    let bytes=if h.compression==1{n}else{n.div_ceil(2)};
                    let mut data=[0u8;256];r.read(&mut data[..bytes],h.pixel_end,b,c)?;
                    if bytes&1!=0{let _=r.array::<1>(h.pixel_end,b,c)?;}
                    b.charge(u64::try_from(n)?,c)?;
                    for i in 0..n{let index=if h.compression==1{data[i]}else if i%2==0{data[i/2]>>4}else{data[i/2]&15};row[x+i]=h.color(usize::from(index))?;}x+=n;
                }
            }}
        }
        // Some encoders pad the RLE segment after the explicit EOB. Those
        // bytes remain authenticated source evidence, never extra pixels.
        r.skip_to(h.pixel_end,b,c)?;
    }else{
        let bytes=u64::try_from(h.stride)?;b.reserve(bytes)?;
        let mut raw=Vec::new();raw.try_reserve_exact(h.stride)?;raw.resize(h.stride,0);
        for y in 0..h.height{
            r.read(&mut raw,h.pixel_end,b,c)?;b.charge(u64::try_from(h.width)?,c)?;
            for(x,p)in row.iter_mut().enumerate(){*p=h.direct(&raw,x)?;}
            sink(h.y(y),&row,b,c)?;
        }
        if r.at!=h.pixel_end{return Err("E_INTEGRITY: complete BMP row incidence".into());}
        drop(raw);b.release(bytes);
    }
    drop(row);b.release(row_bytes);Ok(())
}
pub(crate) fn decode_bmp_managed_projection(source:&mut impl ImageByteSource,maximum:usize,window:Option<[u32;4]>,
    output:[u32;2],grid:Option<ProjectionGrid>,color:Option<&ColorTransform>,require_color:bool,b:&mut Budget,c:&AtomicBool)->Result<Projection>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let mut r=Reader::new(source);let h=Header::read(&mut r,maximum,b,c)?;
        if color.is_some()!=(h.profile.is_some())||require_color&&h.other_color{return Err("E_CAPABILITY: BMP actual color authority not admitted".into());}
        let extent=(u32::try_from(h.width)?,u32::try_from(h.height)?);let selected=window.unwrap_or([0,0,extent.0,extent.1]);
        let out=output.map(|v|v as usize);let n=mul(out[0],out[1])?;
        if n==0||n>maximum{return Err("E_BUDGET: BMP projection extent".into());}
        b.reserve(u64::try_from(ScanlineProjection::allocation(out)?)?)?;
        let mut projection=ScanlineProjection::new([h.width,h.height],1,selected.map(|v|v as usize),out,grid,color,b,c)?;
        rows(&mut r,&h,b,c,|y,row,b,c|projection.row_codes(y,0,1,h.width,|x|Ok(row[x]),b,c))?;
        let hash=r.finish(b,c)?;Ok((projection.finish(b,c)?,extent,selected,hash))
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: BMP output bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: BMP projection accounting")?);result
}
// Direct-color BMP carries fixed-width, fully defined samples after the
// validated masks/header. A narrow observation need not reconstruct pixels
// outside its source rectangle. Reader remains forward-only and includes
// every unselected row/byte in the exact original digest.
fn direct_exact_codes<S:ImageByteSource>(r:&mut Reader<'_,S>,h:&Header,origin:[usize;2],valid:[usize;2],
    output_width:usize,tile:&mut [Pixel],b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let [x,y]=origin;let [width,height]=valid;
    let bytes_per_pixel=usize::from(h.bits/8);
    let extent=mul(width,bytes_per_pixel)?;
    let raw_first=if h.top_down{y}else{h.height-add(y,height)?};
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(extent)?)?;
        let mut packed=Vec::new();packed.try_reserve_exact(extent)?;packed.resize(extent,0);
        for raw_y in raw_first..add(raw_first,height)?{
            let row_at=add(h.pixel_start,mul(raw_y,h.stride)?)?;
            let start=add(row_at,mul(x,bytes_per_pixel)?)?;
            r.skip_to(start,b,c)?;
            r.read(&mut packed,h.pixel_end,b,c)?;
            b.charge(u64::try_from(width)?.checked_mul(4).ok_or("E_LIMIT: BMP tile work")?,c)?;
            let target=mul(h.y(raw_y)-y,output_width)?;
            let pixels=tile.get_mut(target..add(target,width)?).ok_or("E_INVARIANT: BMP direct tile extents")?;
            for (column,pixel) in pixels.iter_mut().enumerate(){*pixel=h.direct(&packed,column)?;}
        }
        mul(width,height)
    })
}
pub(crate) fn decode_bmp_exact_tile(source:&mut impl ImageByteSource,maximum:usize,origin:[u32;2],
    output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<ExactPngTile>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let mut r=Reader::new(source);let h=Header::read(&mut r,maximum,b,c)?;
        let[x,y]=origin.map(|v|v as usize);let[w,z]=output.map(|v|v as usize);let n=mul(w,z)?;
        if n==0||n>maximum||x>=h.width||y>=h.height{return Err("E_SCOPE: BMP exact tile extent".into());}
        b.reserve(u64::try_from(mul(n,8)?)?)?;
        let mut tile=Vec::new();tile.try_reserve_exact(n)?;tile.resize(n,[0;4]);
        let vw=w.min(h.width-x);let vh=z.min(h.height-y);
        let covered=if matches!(h.bits,16|24|32){
            // Header admission guarantees direct BI_RGB/bitfields for
            // these depths, so every omitted word is a valid sample.
            direct_exact_codes(&mut r,&h,[x,y],[vw,vh],w,&mut tile,b,c)?
        }else{
            // Indexed data and RLE can be invalid outside the selected
            // region. Keep the existing complete code/run validation.
            let mut covered=0usize;
            rows(&mut r,&h,b,c,|ry,row,b,c|{
                if ry>=y&&ry-y<vh{
                    b.charge(u64::try_from(vw)?.checked_mul(4).ok_or("E_LIMIT: BMP tile work")?,c)?;
                    tile[(ry-y)*w..(ry-y)*w+vw].copy_from_slice(&row[x..x+vw]);covered+=vw;
                }Ok(())
            })?;
            covered
        };
        let digest=r.finish(b,c)?;
        if covered!=mul(vw,vh)?{return Err("E_INTEGRITY: BMP exact tile coverage".into());}
        b.charge(u64::try_from(n)?.checked_mul(4).ok_or("E_LIMIT: BMP tile padding")?,c)?;
        for ty in 0..z{for tx in 0..w{if tx>=vw||ty>=vh{tile[ty*w+tx]=tile[ty.min(vh-1)*w+tx.min(vw-1)];}}}
        Ok(ExactPngTile{pixels:tile,extent:[u32::try_from(h.width)?,u32::try_from(h.height)?],depth:h.depth,
            digest,srgb_intent:h.srgb_intent,icc_present:h.profile.is_some(),png_color:None,other_color_metadata:h.other_color})
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: BMP exact tile bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: BMP exact tile accounting")?);result
}
pub(crate) fn slice_dimensions(raw:&[u8])->Result<[u32;2]>{
    if raw.get(..2)!=Some(b"BM"){return Err("E_TYPE: BMP signature".into());}
    let size=le32(raw,14)?;
    if size==12{return Ok([u32::from(le16(raw,18)?),u32::from(le16(raw,20)?)]);}
    let w=signed32(raw,18)?;let h=signed32(raw,22)?;
    if w<=0||h==0||h==i32::MIN{return Err("E_MEDIA: BMP raster dimensions".into());}
    Ok([u32::try_from(w)?,h.unsigned_abs()])
}

#[cfg(test)]
mod tests{
    use super::*;use super::super::SliceSource;
    fn bmp(width:i32,height:i32,bits:u16,compression:u32,palette:&[[u8;4]],pixels:&[u8])->Vec<u8>{
        let offset=54+palette.len()*4;let size=offset+pixels.len();let mut raw=vec![0u8;54];
        raw[..2].copy_from_slice(b"BM");raw[2..6].copy_from_slice(&(size as u32).to_le_bytes());raw[10..14].copy_from_slice(&(offset as u32).to_le_bytes());
        raw[14..18].copy_from_slice(&40u32.to_le_bytes());raw[18..22].copy_from_slice(&width.to_le_bytes());raw[22..26].copy_from_slice(&height.to_le_bytes());
        raw[26..28].copy_from_slice(&1u16.to_le_bytes());raw[28..30].copy_from_slice(&bits.to_le_bytes());raw[30..34].copy_from_slice(&compression.to_le_bytes());
        raw[34..38].copy_from_slice(&(pixels.len()as u32).to_le_bytes());raw[46..50].copy_from_slice(&(palette.len()as u32).to_le_bytes());
        for p in palette{raw.extend(p);}raw.extend(pixels);raw
    }
    #[test]fn bottom_up_rle8_absolute_delta_and_complete_hash()->Result<()>{
        // Bottom [red,red,green,green], middle [black,blue,black,black],
        // top [green,blue,red,black]. Delta leaves actual palette-zero cells.
        let colors=[[0,0,0,0],[0,0,255,0],[0,255,0,0],[255,0,0,0]];
        let raw=bmp(4,3,8,1,&colors,&[2,1,2,2,0,0,0,2,1,0,1,3,0,0,0,4,2,3,1,0,0,1]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1_000_000);
        let t=decode_bmp_exact_tile(&mut SliceSource(&raw),12,[0,0],[4,3],&mut b,&c)?;
        let p=[[0,0,0,65535],[65535,0,0,65535],[0,65535,0,65535],[0,0,65535,65535]];
        assert_eq!(t.pixels,[p[2],p[3],p[1],p[0],p[0],p[3],p[0],p[0],p[1],p[1],p[2],p[2]]);
        assert_eq!(t.digest,format!("{:x}",Sha256::digest(&raw)));assert_eq!(b.live_bytes,96);Ok(())
    }
    #[test]fn rle4_alternating_and_odd_absolute_run_padding()->Result<()>{
        let colors=[[0,0,0,0],[0,0,255,0],[0,255,0,0],[255,0,0,0]];
        let raw=bmp(8,1,4,2,&colors,&[3,0x12,0,5,0x30,0x21,0x20,0,0,1]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1_000_000);
        let t=decode_bmp_exact_tile(&mut SliceSource(&raw),8,[0,0],[8,1],&mut b,&c)?;
        let p=[[0,0,0,65535],[65535,0,0,65535],[0,65535,0,65535],[0,0,65535,65535]];
        assert_eq!(t.pixels,[p[1],p[2],p[1],p[3],p[0],p[2],p[1],p[2]]);Ok(())
    }
    #[test]fn narrow_bottom_up_direct_tile_hashes_omitted_pixels_without_allocating_full_rows()->Result<()>{
        let width=32768usize;let stride=width*3;
        let mut pixels=vec![0u8;2*stride];
        pixels[stride-3..stride].copy_from_slice(&[0,0,255]); // displayed bottom, red
        pixels[2*stride-3..2*stride].copy_from_slice(&[0,255,0]); // displayed top, green
        let mut raw=bmp(i32::try_from(width)?,2,24,0,&[],&pixels);
        let c=AtomicBool::new(false);
        let origin=[u32::try_from(width-1)?,0];
        let mut budget=Budget::new(64<<10,1_000_000);
        let tile=decode_bmp_exact_tile(&mut SliceSource(&raw),width*2,origin,[2,3],&mut budget,&c)?;
        let red=[65535,0,0,65535];let green=[0,65535,0,65535];
        assert_eq!(tile.pixels,[green,green,red,red,red,red]);
        assert_eq!(tile.digest,format!("{:x}",Sha256::digest(&raw)));
        assert!(budget.peak_bytes<(stride as u64));assert_eq!(budget.live_bytes,48);
        raw[54]=255; // a direct-color sample outside the selected rectangle
        let mut budget=Budget::new(64<<10,1_000_000);
        let changed=decode_bmp_exact_tile(&mut SliceSource(&raw),width*2,origin,[2,3],&mut budget,&c)?;
        assert_eq!(changed.pixels,tile.pixels);assert_ne!(changed.digest,tile.digest);
        assert_eq!(changed.digest,format!("{:x}",Sha256::digest(&raw)));
        Ok(())
    }
    #[test]fn top_down_bgr_and_budgeted_projection()->Result<()>{
        let raw=bmp(2,-2,24,0,&[],&[0,0,255,0,255,0,0,0,255,0,0,255,255,255,0,0]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1_000_000);
        let t=decode_bmp_exact_tile(&mut SliceSource(&raw),4,[0,0],[2,2],&mut b,&c)?;
        assert_eq!(t.pixels,[[65535,0,0,65535],[0,65535,0,65535],[0,0,65535,65535],[65535,65535,65535,65535]]);
        let mut bad=raw.clone();bad.pop();assert!(decode_bmp_exact_tile(&mut SliceSource(&bad),4,[0,0],[2,2],&mut b,&c).is_err());
        let w=256usize;let h=256usize;let full=bmp(w as i32,-(h as i32),24,0,&[],&vec![0;w*h*3]);
        let mut small=Budget::new(128<<10,20_000_000);
        let(im,extent,_,_)=decode_bmp_managed_projection(&mut SliceSource(&full),w*h,None,[8,8],None,None,true,&mut small,&c)?;
        assert_eq!(im.dimensions(),(8,8));assert_eq!(extent,(256,256));assert!(small.peak_bytes<(w*h*4)as u64);Ok(())
    }
}
