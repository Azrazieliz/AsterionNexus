//! Range-backed VP8/VP8L still-image conditioning. Generic conventional codec,
//! based on the WebP lossless bitstream specification:
//! https://developers.google.com/speed/webp/docs/webp_lossless_bitstream_specification
//! VP8L uses bounded entropy history and transform maps; VP8 uses rolling
//! macroblock rows, bounded arithmetic partitions and synchronized alpha.
use super::{amount,image_color::ColorTransform,png_conditioning::{ImageByteSource,SliceSource,ScanlineProjection,ProjectionGrid,RasterExtent,exif_presentation_details}};
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

#[path="owned_vp8/mod.rs"]
mod vp8;

const SCRATCH:u64=512<<10;
const MAX_HISTORY:usize=1<<20;
const DISTANCE_MAP:[(i16,i16);120]=[
    (0,1),(1,0),(1,1),(-1,1),(0,2),(2,0),(1,2),(-1,2),(2,1),(-2,1),(2,2),(-2,2),
    (0,3),(3,0),(1,3),(-1,3),(3,1),(-3,1),(2,3),(-2,3),(3,2),(-3,2),(0,4),(4,0),
    (1,4),(-1,4),(4,1),(-4,1),(3,3),(-3,3),(2,4),(-2,4),(4,2),(-4,2),(0,5),(3,4),
    (-3,4),(4,3),(-4,3),(5,0),(1,5),(-1,5),(5,1),(-5,1),(2,5),(-2,5),(5,2),(-5,2),
    (4,4),(-4,4),(3,5),(-3,5),(5,3),(-5,3),(0,6),(6,0),(1,6),(-1,6),(6,1),(-6,1),
    (2,6),(-2,6),(6,2),(-6,2),(4,5),(-4,5),(5,4),(-5,4),(3,6),(-3,6),(6,3),(-6,3),
    (0,7),(7,0),(1,7),(-1,7),(5,5),(-5,5),(7,1),(-7,1),(4,6),(-4,6),(6,4),(-6,4),
    (2,7),(-2,7),(7,2),(-7,2),(3,7),(-3,7),(7,3),(-7,3),(5,6),(-5,6),(6,5),(-6,5),
    (8,0),(4,7),(-4,7),(7,4),(-7,4),(8,1),(8,2),(6,6),(-6,6),(8,3),(5,7),(-5,7),
    (7,5),(-7,5),(8,4),(6,7),(-6,7),(7,6),(-7,6),(8,5),(7,7),(-7,7),(8,6),(8,7)];
fn add(a:usize,z:usize)->Result<usize>{a.checked_add(z).ok_or_else(||"E_LIMIT: WebP range".into())}
fn filled<T:Clone>(n:usize,v:T)->Result<Vec<T>>{
    let mut a=Vec::new();a.try_reserve_exact(n)?;a.resize(n,v);Ok(a)
}
fn read(source:&mut impl ImageByteSource,at:usize,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if add(at,out.len())?>source.len(){return Err("E_TRUNCATED: bounded WebP range".into());}
    b.charge((out.len()as u64).div_ceil(16)+1,c)?;source.read_at(at,out)
}
fn le24(v:&[u8])->usize{usize::from(v[0])|(usize::from(v[1])<<8)|(usize::from(v[2])<<16)}
struct Layout{width:usize,height:usize,orientation:u16,body:usize,end:usize,lossless:bool,alpha:Option<(usize,usize)>,srgb_intent:Option<u8>,icc_present:bool,other_color_metadata:bool}
fn layout(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Layout>{
    let mut riff=[0u8;12];read(source,0,&mut riff,b,c)?;
    if &riff[..4]!=b"RIFF"||&riff[8..]!=b"WEBP"||add(u32::from_le_bytes(riff[4..8].try_into()?)as usize,8)?!=source.len(){
        return Err("E_TYPE: complete WebP RIFF extent".into());}
    let mut at=12usize;let mut image=None;let mut extended=None;let mut exif=None;let mut srgb_intent=None;let mut other_color_metadata=false;let mut exif_uncalibrated=false;let mut icc_present=false;
    let mut alpha=None;
    while at<source.len(){
        let mut chunk=[0u8;8];read(source,at,&mut chunk,b,c)?;
        let size=u32::from_le_bytes(chunk[4..].try_into()?)as usize;let start=add(at,8)?;let end=add(start,size)?;
        let next=add(end,size&1)?;
        if next>source.len(){return Err("E_TRUNCATED: WebP chunk extent/padding".into());}
        if size&1!=0{
            let mut pad=[0u8;1];read(source,end,&mut pad,b,c)?;
            if pad[0]!=0{return Err("E_TYPE: WebP RIFF padding byte".into());}
        }
        match &chunk[..4]{
            b"VP8X"=>{
                let mut data=[0u8;10];
                if at!=12||extended.is_some()||size!=10{return Err("E_TYPE: unique first WebP extended header".into());}
                read(source,start,&mut data,b,c)?;
                if data[0]&0xc1!=0||data[1..4]!=[0,0,0]||data[0]&2!=0{return Err("E_CAPABILITY: still WebP extended feature flags".into());}
                extended=Some((1+le24(&data[4..7]),1+le24(&data[7..10])));
                icc_present=data[0]&0x20!=0;
            }
            b"VP8L"=>{
                if image.is_some()||size<5||alpha.is_some(){return Err("E_TYPE: independent WebP lossless picture".into());}
                let mut data=[0u8;5];read(source,start,&mut data,b,c)?;
                let word=u32::from_le_bytes(data[1..5].try_into()?);
                if data[0]!=0x2f||word>>29!=0{return Err("E_TYPE: WebP lossless signature/version".into());}
                image=Some((1+(word&0x3fff)as usize,1+((word>>14)&0x3fff)as usize,start+5,end,true));
            }
            b"VP8 "=>{
                if image.is_some()||size<10{return Err("E_TYPE: independent WebP lossy picture".into());}
                let mut data=[0u8;10];read(source,start,&mut data,b,c)?;
                let w=u16::from_le_bytes(data[6..8].try_into()?);let h=u16::from_le_bytes(data[8..10].try_into()?);
                if data[0]&1!=0||data[3..6]!=[0x9d,1,0x2a]||w>>14!=0||h>>14!=0{return Err("E_TYPE: actual WebP VP8 keyframe".into());}
                image=Some((usize::from(w),usize::from(h),start,end,false));
            }
            b"ALPH"=>{if alpha.is_some()||image.is_some()||size==0{return Err("E_TYPE: unique WebP alpha before lossy image".into());}alpha=Some((start,end));}
            b"EXIF"=>{
                if exif.is_some(){return Err("E_CONFLICT: WebP orientation sources".into());}
                let(orientation,intent,unsupported,uncalibrated)=exif_presentation_details(source,start,size,b,c)?;
                exif=Some(orientation);srgb_intent=intent;other_color_metadata|=unsupported;exif_uncalibrated=uncalibrated;
            }
            b"ICCP"=>{if !icc_present{return Err("E_CONFLICT: actual WebP ICC feature flag".into());}}
            b"ANIM"|b"ANMF"=>return Err("E_CAPABILITY: independent still WebP cannot conceal animation".into()),
            _=>{}
        }
        at=next;
    }
    let(width,height,body,end,lossless)=image.ok_or("E_TYPE: actual WebP picture chunk")?;
    if width==0||height==0||amount(width,height)?>maximum{return Err("E_BUDGET: actual original WebP extent".into());}
    if extended.is_some_and(|v|v!=(width,height)){return Err("E_CONFLICT: WebP canvas/coded extent".into());}
    other_color_metadata|=exif_uncalibrated&&!icc_present;
    Ok(Layout{width,height,orientation:exif.unwrap_or(1),body,end,lossless,alpha,srgb_intent,icc_present,other_color_metadata})
}
struct Bits<'a,S:ImageByteSource>{source:&'a mut S,at:usize,end:usize,start:usize,len:usize,buffer:[u8;8192],value:u64,count:u8}
impl<'a,S:ImageByteSource> Bits<'a,S>{
    fn new(source:&'a mut S,at:usize,end:usize)->Self{Self{source,at,end,start:at,len:0,buffer:[0;8192],value:0,count:0}}
    fn bits(&mut self,n:u8,b:&mut Budget,c:&AtomicBool)->Result<u32>{
        if n>24{return Err("E_LIMIT: WebP bit field".into());}
        while self.count<n{
            if self.at>=self.end{return Err("E_TRUNCATED: VP8L entropy data".into());}
            if self.at<self.start||self.at-self.start>=self.len{
                self.start=self.at;self.len=self.buffer.len().min(self.end-self.at);
                read(self.source,self.start,&mut self.buffer[..self.len],b,c)?;
            }
            self.value|=u64::from(self.buffer[self.at-self.start])<<self.count;self.count+=8;self.at+=1;
        }
        let v=(self.value&((1u64<<n)-1))as u32;self.value>>=n;self.count-=n;Ok(v)
    }
}
struct Huff{single:Option<u16>,counts:[u16;15],symbols:Vec<u16>}
impl Huff{
    fn new(lengths:&[u8])->Result<Self>{
        let mut counts=[0u16;15];let mut symbols=Vec::new();symbols.try_reserve_exact(lengths.len())?;
        for (i,&n) in lengths.iter().enumerate(){
            if n>15{return Err("E_TYPE: VP8L prefix length".into());}
            if n>0{counts[usize::from(n)-1]+=1;symbols.push(u16::try_from(i)?);}
        }
        if symbols.len()==1{
            if counts[0]!=1{return Err("E_TYPE: VP8L single prefix leaf".into());}
            return Ok(Self{single:Some(symbols[0]),counts,symbols:Vec::new()});
        }
        let mut free=1usize;
        for n in counts{free=free.checked_mul(2).and_then(|v|v.checked_sub(usize::from(n))).ok_or("E_TYPE: VP8L oversubscribed prefix code")?;}
        if free!=0||symbols.is_empty(){return Err("E_TYPE: VP8L incomplete prefix tree".into());}
        // Canonical order is increasing length, then increasing symbol.
        symbols.sort_unstable_by_key(|s|(lengths[usize::from(*s)],*s));
        Ok(Self{single:None,counts,symbols})
    }
    fn symbol<S:ImageByteSource>(&self,bits:&mut Bits<'_,S>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if let Some(value)=self.single{return Ok(usize::from(value));}
        let(mut first,mut code,mut at)=(0u32,0u32,0usize);
        for n in self.counts{
            code=(code<<1)|bits.bits(1,b,c)?;let n=u32::from(n);
            if code>=first&&code-first<n{return Ok(usize::from(self.symbols[at+(code-first)as usize]));}
            at+=n as usize;first=(first+n)<<1;
        }
        Err("E_INTEGRITY: VP8L canonical prefix symbol".into())
    }
    fn read<S:ImageByteSource>(alphabet:usize,bits:&mut Bits<'_,S>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.charge((alphabet as u64).checked_mul(32).ok_or("E_LIMIT: WebP prefix work")?,c)?;
        let mut lengths=filled(alphabet,0u8)?;
        if bits.bits(1,b,c)?!=0{
            let count=1+bits.bits(1,b,c)?;let long=bits.bits(1,b,c)?;
            let s=bits.bits(if long==0{1}else{8},b,c)? as usize;
            *lengths.get_mut(s).ok_or("E_TYPE: VP8L simple prefix symbol outside alphabet")?=1;
            if count==2{
                let s=bits.bits(8,b,c)? as usize;
                *lengths.get_mut(s).ok_or("E_TYPE: VP8L second simple prefix symbol")?=1;
            }
        }else{
            const ORDER:[usize;19]=[17,18,0,1,2,3,4,5,16,6,7,8,9,10,11,12,13,14,15];
            let count=4+bits.bits(4,b,c)? as usize;let mut code=[0u8;19];
            for &i in &ORDER[..count]{code[i]=bits.bits(3,b,c)? as u8;}
            let decoder=Self::new(&code)?;
            let limit=if bits.bits(1,b,c)?!=0{
                let n=2+2*bits.bits(3,b,c)? as u8;
                2+bits.bits(n,b,c)? as usize
            }else{alphabet};
            if limit>alphabet{return Err("E_TYPE: VP8L code-length symbol limit".into());}
            let(mut at,mut previous)=(0usize,8u8);
            for _ in 0..limit{
                if at==alphabet{break;}
                let symbol=decoder.symbol(bits,b,c)?;
                if symbol<16{
                    lengths[at]=symbol as u8;at+=1;if symbol!=0{previous=symbol as u8;}
                }else{
                    let(n,value)=match symbol{
                        16=>(3+bits.bits(2,b,c)? as usize,previous),
                        17=>(3+bits.bits(3,b,c)? as usize,0),
                        18=>(11+bits.bits(7,b,c)? as usize,0),
                        _=>return Err("E_TYPE: VP8L code-length repeat".into())
                    };
                    let end=add(at,n)?;if end>alphabet{return Err("E_INTEGRITY: VP8L code-length run".into());}
                    lengths[at..end].fill(value);at=end;
                }
            }
        }
        Self::new(&lengths)
    }
}
struct Group{green:Huff,red:Huff,blue:Huff,alpha:Huff,distance:Huff}
fn prefix<S:ImageByteSource>(code:usize,bits:&mut Bits<'_,S>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    if code>=40{return Err("E_TYPE: VP8L LZ77 prefix".into());}
    if code<4{return Ok(code+1);}
    let extra=(code-2)>>1;
    Ok(((2+(code&1))<<extra)+bits.bits(extra as u8,b,c)? as usize+1)
}
fn distance(code:usize,width:usize)->Result<usize>{
    if code>120{return Ok(code-120);}
    let &(x,y)=DISTANCE_MAP.get(code.checked_sub(1).ok_or("E_TYPE: VP8L distance code")?).ok_or("E_TYPE: VP8L distance map")?;
    Ok((i64::from(x)+i64::from(y)*i64::try_from(width)?).max(1)as usize)
}
fn channel(v:u32,k:usize)->u8{(v>>(k*8))as u8}
fn rgba(v:u32)->[u8;4]{[channel(v,2),channel(v,1),channel(v,0),channel(v,3)]}
fn pack(a:u8,r:u8,g:u8,z:u8)->u32{u32::from_be_bytes([a,r,g,z])}
fn map2(a:u32,z:u32,f:impl Fn(u8,u8)->u8)->u32{
    u32::from_le_bytes(std::array::from_fn(|i|f(channel(a,i),channel(z,i))))
}
fn avg(a:u32,z:u32)->u32{map2(a,z,|a,z|((u16::from(a)+u16::from(z))/2)as u8)}
fn sum(a:u32,z:u32)->u32{map2(a,z,u8::wrapping_add)}
fn predict(mode:u8,left:u32,top:u32,tl:u32,tr:u32)->Result<u32>{
    let value=match mode{
        0=>0xff000000,1=>left,2=>top,3=>tr,4=>tl,5=>avg(avg(left,tr),top),
        6=>avg(left,tl),7=>avg(left,top),8=>avg(tl,top),9=>avg(top,tr),
        10=>avg(avg(left,tl),avg(top,tr)),
        11=>{
            let mut dl=0i32;let mut dt=0i32;
            for k in 0..4{
                dl+=(i32::from(channel(top,k))-i32::from(channel(tl,k))).abs();
                dt+=(i32::from(channel(left,k))-i32::from(channel(tl,k))).abs();
            }
            if dl<dt{left}else{top}
        }
        12=>u32::from_le_bytes(std::array::from_fn(|k|(i32::from(channel(left,k))+i32::from(channel(top,k))-i32::from(channel(tl,k))).clamp(0,255)as u8)),
        13=>map2(avg(left,top),tl,|a,z|{let a=i32::from(a);(a+(a-i32::from(z))/2).clamp(0,255)as u8}),
        _=>return Err("E_TYPE: actual VP8L predictor mode".into())
    };Ok(value)
}
fn subimage<S:ImageByteSource>(bits:&mut Bits<'_,S>,width:usize,height:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u32>>{
    let count=amount(width,height)?;let bytes=u64::try_from(amount(count,4)?)?;b.reserve(bytes)?;
    let result=(||->Result<Vec<u32>>{
        let mut out=Vec::new();out.try_reserve_exact(count)?;
        entropy(bits,width,height,false,|_,value,_,_|{out.push(value);Ok(())},b,c)?;
        Ok(out)
    })();
    if result.is_err(){b.release(bytes);}result
}
/// Pull-based entropy state also allows compressed ALPH to advance in
/// lockstep with the separately coded color plane. A backward reference may
/// cross rows; only its remaining run and bounded history are retained.
struct Entropy{
    width:usize,total:usize,at:usize,cache_bits:usize,cache:Vec<u32>,history:Vec<u32>,
    meta:Option<Vec<u32>>,meta_bits:usize,meta_width:usize,tables:Vec<Group>,
    copy_left:usize,copy_distance:usize,
}
impl Entropy{
    fn new<S:ImageByteSource>(bits:&mut Bits<'_,S>,width:usize,height:usize,main:bool,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let total=amount(width,height)?;if total==0{return Err("E_TYPE: VP8L coded extent".into());}
        let cache_bits=if bits.bits(1,b,c)?!=0{
            let n=bits.bits(4,b,c)? as usize;if !(1..=11).contains(&n){return Err("E_TYPE: VP8L color cache bits".into());}n
        }else{0};
        let cache_size=if cache_bits==0{0}else{1<<cache_bits};
        let (meta,meta_bits,meta_width,groups)=if main&&bits.bits(1,b,c)?!=0{
            let n=bits.bits(3,b,c)? as usize+2;let w=width.div_ceil(1<<n);let h=height.div_ceil(1<<n);
            let image=subimage(bits,w,h,b,c)?;
            let groups=image.iter().map(|&v|((v>>8)&0xffff)as usize).max().ok_or("E_INTEGRITY: VP8L entropy image")?+1;
            (Some(image),n,w,groups)
        }else{(None,0,0,1)};
        let group_bytes=add(std::mem::size_of::<Group>(),amount(280+cache_size+3*256+40,2)?)?;
        b.reserve(u64::try_from(amount(groups,group_bytes)?)?)?;
        let mut tables=Vec::new();tables.try_reserve_exact(groups)?;
        for _ in 0..groups{
            tables.push(Group{green:Huff::read(280+cache_size,bits,b,c)?,red:Huff::read(256,bits,b,c)?,
                blue:Huff::read(256,bits,b,c)?,alpha:Huff::read(256,bits,b,c)?,distance:Huff::read(40,bits,b,c)?});
        }
        let history_size=total.min(MAX_HISTORY);
        b.reserve(u64::try_from(amount(add(history_size,cache_size)?,4)?)?)?;
        Ok(Self{width,total,at:0,cache_bits,history:filled(history_size,0u32)?,cache:filled(cache_size,0u32)?,
            meta,meta_bits,meta_width,tables,copy_left:0,copy_distance:0})
    }
    fn next<S:ImageByteSource>(&mut self,bits:&mut Bits<'_,S>,b:&mut Budget,c:&AtomicBool)->Result<u32>{
        if self.at>=self.total{return Err("E_INTEGRITY: VP8L entropy extent".into());}
        let history_size=self.history.len();
        let value=if self.copy_left>0{
            self.copy_left-=1;self.history[(self.at-self.copy_distance)%history_size]
        }else{
            b.charge(96,c)?;
            let group=if let Some(meta)=&self.meta{
                let index=((self.at/self.width)>>self.meta_bits)*self.meta_width+((self.at%self.width)>>self.meta_bits);
                ((meta[index]>>8)&0xffff)as usize
            }else{0};
            let t=self.tables.get(group).ok_or("E_INTEGRITY: VP8L entropy group")?;
            let symbol=t.green.symbol(bits,b,c)?;
            if symbol<256{
                let r=t.red.symbol(bits,b,c)?;let z=t.blue.symbol(bits,b,c)?;let a=t.alpha.symbol(bits,b,c)?;
                pack(u8::try_from(a)?,u8::try_from(r)?,symbol as u8,u8::try_from(z)?)
            }else if symbol<280{
                let count=prefix(symbol-256,bits,b,c)?;let code=t.distance.symbol(bits,b,c)?;
                let dist=distance(prefix(code,bits,b,c)?,self.width)?;
                if dist==0||dist>self.at||dist>history_size||add(self.at,count)?>self.total{return Err("E_INTEGRITY: VP8L bounded LZ77 reference".into());}
                self.copy_left=count-1;self.copy_distance=dist;
                self.history[(self.at-dist)%history_size]
            }else{
                *self.cache.get(symbol-280).ok_or("E_INTEGRITY: VP8L color cache selector")?
            }
        };
        b.charge(32,c)?;
        self.history[self.at%history_size]=value;
        if self.cache_bits!=0{self.cache[(value.wrapping_mul(0x1e35a7bd)>>(32-self.cache_bits))as usize]=value;}
        self.at+=1;Ok(value)
    }
}
fn entropy<S:ImageByteSource>(bits:&mut Bits<'_,S>,width:usize,height:usize,main:bool,
    mut emit:impl FnMut(usize,u32,&mut Budget,&AtomicBool)->Result<()>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let before=b.live_bytes;
    let result=(||->Result<()>{
        let mut state=Entropy::new(bits,width,height,main,b,c)?;
        while state.at<state.total{
            let at=state.at;let value=state.next(bits,b,c)?;emit(at,value,b,c)?;
        }
        Ok(())
    })();
    b.release(b.live_bytes.checked_sub(before).ok_or("E_INVARIANT: WebP entropy memory")?);result
}
enum Transform{
    Predictor{width:usize,bits:usize,map_width:usize,map:Vec<u32>,previous:Vec<u32>},
    Color{width:usize,bits:usize,map_width:usize,map:Vec<u32>},
    Green,
    Index{width:usize,packing:usize,colors:Vec<u32>},
}
fn transforms<S:ImageByteSource>(bits:&mut Bits<'_,S>,width:usize,height:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Transform>,usize)>{
    let mut seen=0u8;let mut current=width;let mut out=Vec::new();
    while bits.bits(1,b,c)?!=0{
        let kind=bits.bits(2,b,c)? as u8;let flag=1u8<<kind;
        if seen&flag!=0{return Err("E_TYPE: unique VP8L transform".into());}seen|=flag;
        let transform=match kind{
            0|1=>{
                let n=bits.bits(3,b,c)? as usize+2;let w=current.div_ceil(1<<n);let h=height.div_ceil(1<<n);
                let map=subimage(bits,w,h,b,c)?;
                if kind==0{
                    if map.iter().any(|&v|channel(v,1)>13){return Err("E_TYPE: VP8L predictor map mode".into());}
                    b.reserve(u64::try_from(amount(current,4)?)?)?;
                    Transform::Predictor{width:current,bits:n,map_width:w,map,previous:filled(current,0u32)?}
                }else{Transform::Color{width:current,bits:n,map_width:w,map}}
            }
            2=>Transform::Green,
            3=>{
                let count=bits.bits(8,b,c)? as usize+1;
                let mut colors=subimage(bits,count,1,b,c)?;
                for i in 1..colors.len(){colors[i]=sum(colors[i],colors[i-1]);}
                let packing=if count<=2{8}else if count<=4{4}else if count<=16{2}else{1};
                let old=current;current=current.div_ceil(packing);
                Transform::Index{width:old,packing,colors}
            }
            _=>unreachable!()
        };
        out.push(transform);
    }
    Ok((out,current))
}
fn inverse_row(transforms:&mut[Transform],row:&mut Vec<u32>,scratch:&mut Vec<u32>,y:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for transform in transforms.iter_mut().rev(){
        b.charge((row.len()as u64).checked_mul(64).ok_or("E_LIMIT: VP8L inverse transform work")?,c)?;
        match transform{
            Transform::Green=>{
                for value in row.iter_mut(){
                    let g=channel(*value,1);*value=pack(channel(*value,3),channel(*value,2).wrapping_add(g),g,channel(*value,0).wrapping_add(g));
                }
            }
            Transform::Color{width,bits,map_width,map}=>{
                if row.len()!=*width{return Err("E_INTEGRITY: VP8L color transform width".into());}
                let delta=|t:u8,v:u8|((i16::from(t as i8)*i16::from(v as i8))>>5)as u8;
                for (x,value) in row.iter_mut().enumerate(){
                    let m=map[(y>>*bits)* *map_width+(x>>*bits)];
                    let g=channel(*value,1);let r=channel(*value,2).wrapping_add(delta(channel(m,0),g));
                    let z=channel(*value,0).wrapping_add(delta(channel(m,1),g)).wrapping_add(delta(channel(m,2),r));
                    *value=pack(channel(*value,3),r,g,z);
                }
            }
            Transform::Predictor{width,bits,map_width,map,previous}=>{
                if row.len()!=*width{return Err("E_INTEGRITY: VP8L predictor transform width".into());}
                for x in 0..*width{
                    let predicted=if y==0{if x==0{0xff000000}else{row[x-1]}}
                    else if x==0{previous[0]}else{
                        let m=channel(map[(y>>*bits)* *map_width+(x>>*bits)],1);
                        let tr=if x+1<*width{previous[x+1]}else{row[0]};
                        predict(m,row[x-1],previous[x],previous[x-1],tr)?
                    };
                    row[x]=sum(row[x],predicted);
                }
                previous.copy_from_slice(row);
            }
            Transform::Index{width,packing,colors}=>{
                if row.len()!=width.div_ceil(*packing){return Err("E_INTEGRITY: VP8L color-index packed width".into());}
                let n=8/ *packing;let mask=(1u16<<n)-1;
                scratch.clear();
                b.charge(u64::try_from(*width)?.checked_mul(4).ok_or("E_LIMIT: VP8L color-index expansion")?,c)?;
                for x in 0..*width{
                    let packed=u16::from(channel(row[x/ *packing],1));
                    let index=((packed>>((x% *packing)*n))&mask)as usize;
                    scratch.push(colors.get(index).copied().unwrap_or(0));
                }
                std::mem::swap(row,scratch);
            }
        }
    }
    Ok(())
}
fn digest(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut hash=Sha256::new();let mut buf=[0u8;65536];let mut at=0usize;
    while at<source.len(){
        let n=buf.len().min(source.len()-at);read(source,at,&mut buf[..n],b,c)?;b.charge(n as u64,c)?;
        hash.update(&buf[..n]);at+=n;
    }
    Ok(format!("{:x}",hash.finalize()))
}
/// Use the same still-image RIFF/VP8/VP8L and EXIF layout admission as
/// raster decoding, then hash the original without decoding its entropy.
pub(crate) fn probe_webp_extent(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<RasterExtent>{
    b.with_live_scope(|b|{
        b.reserve(72<<10)?;
        let layout=layout(source,maximum,b,c)?;
        let digest=digest(source,b,c)?;
        let(w,h)=if layout.orientation>=5{(layout.height,layout.width)}else{(layout.width,layout.height)};
        Ok(RasterExtent{extent:[u32::try_from(w)?,u32::try_from(h)?],depth:8,digest,
            srgb_intent:layout.srgb_intent,icc_present:layout.icc_present,png_color:None,
            other_color_metadata:layout.other_color_metadata})
    })
}

/// None identifies an admitted lossy VP8 picture. Its caller may explicitly
/// use the pre-existing nonstreamed compatibility path; it must not claim
/// the lossless bounded mechanism decoded it.
/// Decode each actual VP8L row once, after all inverse transforms. The sink
/// may construct a resampled conditioning projection or an exact source tile.
fn lossless_rows<S:ImageByteSource>(
    source:&mut S,layout:&Layout,b:&mut Budget,c:&AtomicBool,
    mut emit:impl FnMut(usize,&[u32],&mut Budget,&AtomicBool)->Result<()>,
)->Result<()>{
    b.reserve(u64::try_from(amount(layout.width,8)?)?)?;
    let mut bits=Bits::new(source,layout.body,layout.end);
    let(mut transforms,coded)=transforms(&mut bits,layout.width,layout.height,b,c)?;
    let(mut row,mut scratch)=(Vec::new(),Vec::new());row.try_reserve_exact(layout.width)?;scratch.try_reserve_exact(layout.width)?;
    entropy(&mut bits,coded,layout.height,true,|at,value,b,c|{
        row.push(value);
        if (at+1)%coded==0{
            let y=at/coded;inverse_row(&mut transforms,&mut row,&mut scratch,y,b,c)?;
            if row.len()!=layout.width{return Err("E_INTEGRITY: VP8L reconstructed scanline width".into());}
            emit(y,&row,b,c)?;
            row.clear();
        }
        Ok(())
    },b,c)?;
    if !row.is_empty(){return Err("E_INTEGRITY: complete VP8L scanline coverage".into());}
    Ok(())
}
/// Separate ALPH filtering is applied to the actual green channel of the
/// compressed VP8L alpha picture, or to the actual uncompressed bytes.
/// Its row cursor is independent of the VP8 arithmetic partition cursors.
enum AlphaInput<'a,S:ImageByteSource>{
    Raw{source:&'a mut S,start:usize},
    Compressed{bits:Bits<'a,S>,state:Entropy,transforms:Vec<Transform>,coded:usize,row:Vec<u32>,scratch:Vec<u32>},
}
struct Alpha<'a,S:ImageByteSource>{
    input:AlphaInput<'a,S>,width:usize,height:usize,next_row:usize,filter:u8,previous:Vec<u8>,current:Vec<u8>,
}
impl<'a,S:ImageByteSource> Alpha<'a,S>{
    fn new(source:&'a mut S,start:usize,end:usize,width:usize,height:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut info=[0u8;1];read(source,start,&mut info,b,c)?;
        let header=info[0];let compression=header&3;let filter=(header>>2)&3;let preprocessing=(header>>4)&3;
        if header&0xc0!=0||compression>1||preprocessing>1{return Err("E_TYPE: actual WebP alpha flags".into());}
        let start=add(start,1)?;
        if start>end{return Err("E_TRUNCATED: WebP alpha payload".into());}
        b.reserve(u64::try_from(amount(width,2)?)?)?;
        let input=if compression==0{
            if end-start!=amount(width,height)?{return Err("E_INTEGRITY: exact uncompressed WebP alpha extent".into());}
            AlphaInput::Raw{source,start}
        }else{
            b.reserve(u64::try_from(amount(width,8)?)?)?;
            let mut bits=Bits::new(source,start,end);
            let(transforms,coded)=transforms(&mut bits,width,height,b,c)?;
            let state=Entropy::new(&mut bits,coded,height,true,b,c)?;
            let(mut row,mut scratch)=(Vec::new(),Vec::new());row.try_reserve_exact(width)?;scratch.try_reserve_exact(width)?;
            AlphaInput::Compressed{bits,state,transforms,coded,row,scratch}
        };
        Ok(Self{input,width,height,next_row:0,filter,previous:filled(width,0u8)?,current:filled(width,0u8)?})
    }
    fn row(&mut self,y:usize,b:&mut Budget,c:&AtomicBool)->Result<&[u8]>{
        if y!=self.next_row||y>=self.height{return Err("E_INVARIANT: synchronized WebP alpha row".into());}
        match &mut self.input{
            AlphaInput::Raw{source,start}=>read(*source,add(*start,amount(y,self.width)?)?,&mut self.current,b,c)?,
            AlphaInput::Compressed{bits,state,transforms,coded,row,scratch}=>{
                row.clear();for _ in 0..*coded{row.push(state.next(bits,b,c)?);}
                inverse_row(transforms,row,scratch,y,b,c)?;
                if row.len()!=self.width{return Err("E_INTEGRITY: actual VP8L alpha scanline width".into());}
                for(out,&pixel)in self.current.iter_mut().zip(row.iter()){*out=channel(pixel,1);}
                if y+1==self.height&&(state.at!=state.total||state.copy_left!=0){return Err("E_INTEGRITY: complete compressed WebP alpha coverage".into());}
            }
        }
        b.charge(u64::try_from(self.width)?.checked_mul(12).ok_or("E_LIMIT: WebP alpha filter work")?,c)?;
        for x in 0..self.width{
            let left=if x==0{if y==0{0}else{self.previous[0]}}else{self.current[x-1]};
            let top=if y==0{left}else{self.previous[x]};
            let top_left=if x==0||y==0{if x==0{top}else{left}}else{self.previous[x-1]};
            let predictor=match self.filter{0=>0,1=>left,2=>top,3=>(i16::from(left)+i16::from(top)-i16::from(top_left)).clamp(0,255)as u8,_=>unreachable!()};
            self.current[x]=self.current[x].wrapping_add(predictor);
        }
        self.previous.copy_from_slice(&self.current);self.next_row+=1;Ok(&self.current)
    }
}
fn picture_rows(source:&mut impl ImageByteSource,layout:&Layout,b:&mut Budget,c:&AtomicBool,
    mut emit:impl FnMut(usize,&[[u8;4]],&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    b.reserve(u64::try_from(amount(layout.width,4)?)?)?;
    let mut row=filled(layout.width,[0u8;4])?;
    if layout.lossless{
        return lossless_rows(source,layout,b,c,|y,values,b,c|{
            for(out,&value)in row.iter_mut().zip(values){*out=rgba(value);}
            emit(y,&row,b,c)
        });
    }
    // Both independent syntax cursors share the existing immutable resource
    // grant. Their reads are serial, never a duplicated decoded alpha canvas.
    let shared=vp8::SharedSource::new(source);
    let mut alpha_source=shared.clone();
    let mut alpha=match layout.alpha{
        Some((start,end))=>Some(Alpha::new(&mut alpha_source,start,end,layout.width,layout.height,b,c)?),
        None=>None,
    };
    vp8::rows(shared,layout.body,layout.end,[layout.width,layout.height],b,c,|y,color,b,c|{
        if let Some(alpha)=&mut alpha{
            let values=alpha.row(y,b,c)?;
            for((out,&rgb),&a)in row.iter_mut().zip(color).zip(values){*out=[rgb[0],rgb[1],rgb[2],a];}
            emit(y,&row,b,c)
        }else{emit(y,color,b,c)}
    })
}
/// Visit the actual presentation codes once when the source row order permits
/// contiguous support runs. This uses the same VP8/VP8L and alpha decoders
/// as exact tiles; it does not allocate or retain a decoded canvas.
pub(crate) fn visit_ordered_webp_codes(source:&mut impl ImageByteSource,maximum:usize,
    extent:[u64;2],sha:&str,b:&mut Budget,c:&AtomicBool,
    mut visit:impl FnMut(usize,usize,[u16;4],&mut Budget,&AtomicBool)->Result<()>)->Result<bool>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let layout=layout(source,maximum,b,c)?;
        if !matches!(layout.orientation,1|2){return Ok(false);}
        if extent!=[u64::try_from(layout.width)?,u64::try_from(layout.height)?]||digest(source,b,c)?!=sha{
            return Err("E_INTEGRITY: ordered WebP observation requires the same authenticated original".into());
        }
        let mut next=0;
        picture_rows(source,&layout,b,c,|y,row,b,c|{
            if y!=next||row.len()!=layout.width{return Err("E_INTEGRITY: ordered WebP row coverage".into());}
            for x in 0..layout.width{
                if x%2048==0{
                    b.charge(u64::try_from((layout.width-x).min(2048))?.checked_mul(4).ok_or("E_LIMIT: WebP exact code work")?,c)?;
                }
                let raw_x=if layout.orientation==2{layout.width-1-x}else{x};
                visit(x,y,row[raw_x].map(|v|u16::from(v)*257),b,c)?;
            }
            next+=1;Ok(())
        })?;
        if next!=layout.height{return Err("E_INTEGRITY: complete ordered WebP row coverage".into());}
        Ok(true)
    })
}
pub(crate) fn decode_webp_conditioning_source(source:&mut impl ImageByteSource,maximum:usize,
    window:Option<[u32;4]>,output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_webp_projection(source,maximum,window,output,None,b,c)
}
pub(crate) fn decode_webp_projection(source:&mut impl ImageByteSource,maximum:usize,
    window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_webp_managed_projection(source,maximum,window,output,grid,None,false,b,c)
}
pub(crate) fn decode_webp_managed_projection(source:&mut impl ImageByteSource,maximum:usize,
    window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,color:Option<&ColorTransform>,require_color_authority:bool,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let layout=layout(source,maximum,b,c)?;
        if color.is_some()&&(!layout.icc_present||layout.other_color_metadata||layout.srgb_intent.is_some()){return Err("E_CONFLICT: actual WebP RGB ICC color management authority".into());}
        if require_color_authority&&(layout.other_color_metadata||color.is_none()&&layout.icc_present){
            return Err("E_CAPABILITY: production WebP conditioning requires admitted original color authority".into());
        }
        let hash=digest(source,b,c)?;
        let(dw,dh)=if layout.orientation>=5{(layout.height,layout.width)}else{(layout.width,layout.height)};
        let selected=window.unwrap_or([0,0,u32::try_from(dw)?,u32::try_from(dh)?]);
        let out=output.map(|v|v as usize);let pixels=amount(out[0],out[1])?;
        if pixels==0||pixels>maximum{return Err("E_BUDGET: VP8L destination extent".into());}
        b.reserve(u64::try_from(ScanlineProjection::allocation(out)?)?)?;
        let mut projection=ScanlineProjection::new([layout.width,layout.height],layout.orientation,selected.map(|v|v as usize),out,grid,color,b,c)?;
        picture_rows(source,&layout,b,c,|y,row,b,c|projection.row(y,0,1,layout.width,|x|Ok(row[x]),b,c))?;
        Ok((projection.finish(b,c)?,(u32::try_from(dw)?,u32::try_from(dh)?),selected,hash))
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: VP8L output bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: VP8L memory accounting")?);
    result
}
/// Expanded source code values of the specified native conventional decode,
/// not the normalized conditioning image. VP8L is bit-exact; VP8 uses the
/// same fixed-point RGB reconstruction as the independently sourced decoder.
pub(crate) fn decode_webp_exact_tile(source:&mut impl ImageByteSource,maximum:usize,
    origin:[u32;2],output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<super::png_conditioning::ExactPngTile>{
    let before=b.live_bytes;b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let layout=layout(source,maximum,b,c)?;
        let hash=digest(source,b,c)?;
        let(dw,dh)=if layout.orientation>=5{(layout.height,layout.width)}else{(layout.width,layout.height)};
        let[x,y]=origin.map(|n|n as usize);let[w,h]=output.map(|n|n as usize);
        let count=amount(w,h)?;
        if count==0||count>maximum||x>=dw||y>=dh{return Err("E_SCOPE: exact oriented WebP tile extent".into());}
        b.reserve(u64::try_from(amount(count,8)?)?)?;
        let mut tile=filled(count,[0u16;4])?;
        let valid_w=w.min(dw-x);let valid_h=h.min(dh-y);let mut covered=0usize;
        picture_rows(source,&layout,b,c,|raw_y,row,b,c|{
            b.charge(u64::try_from(row.len())?.checked_mul(12).ok_or("E_LIMIT: exact WebP tile work")?,c)?;
            for(raw_x,&value)in row.iter().enumerate(){
                let(tx,ty)=super::png_conditioning::oriented_xy(layout.width,layout.height,layout.orientation,raw_x,raw_y);
                if tx>=x&&tx-x<valid_w&&ty>=y&&ty-y<valid_h{
                    tile[(ty-y)*w+tx-x]=value.map(|v|u16::from(v)*257);covered+=1;
                }
            }
            Ok(())
        })?;
        if covered!=amount(valid_w,valid_h)?{return Err("E_INTEGRITY: exact WebP tile source coverage".into());}
        b.charge(u64::try_from(count)?.checked_mul(4).ok_or("E_LIMIT: WebP tile padding work")?,c)?;
        for ty in 0..h{for tx in 0..w{if tx>=valid_w||ty>=valid_h{
            tile[ty*w+tx]=tile[ty.min(valid_h-1)*w+tx.min(valid_w-1)];
        }}}
        Ok(super::png_conditioning::ExactPngTile{pixels:tile,extent:[u32::try_from(dw)?,u32::try_from(dh)?],depth:8,
            digest:hash,srgb_intent:layout.srgb_intent,icc_present:layout.icc_present,png_color:None,other_color_metadata:layout.other_color_metadata})
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: exact WebP output bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: exact WebP tile accounting")?);
    result
}
pub(crate) fn decode_webp_conditioning(raw:&[u8],maximum:usize,window:Option<[u32;4]>,output:[u32;2],
    b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4])>{
    let(image,extent,selected,_)=decode_webp_conditioning_source(&mut SliceSource(raw),maximum,window,output,b,c)?;Ok((image,extent,selected))
}

#[cfg(test)]
mod future_tests{
    use super::*;
    #[test]
    fn exact_lossless_conditioning_against_independent_decode()->Result<()>{
        use image::ImageEncoder;
        let(w,h)=(257u32,193u32);
        let mut rgba=Vec::new();
        for y in 0..h{for x in 0..w{rgba.extend_from_slice(&[(x*17+y*3)as u8,(y*11+x*3)as u8,(x^y)as u8,if (x+y)%7==0{0}else{255}]);}}
        let mut bytes=Vec::new();image::codecs::webp::WebPEncoder::new_lossless(&mut bytes).write_image(&rgba,w,h,image::ExtendedColorType::Rgba8)?;
        let independent=image::load_from_memory_with_format(&bytes,image::ImageFormat::WebP)?.into_rgba8();
        let cancel=AtomicBool::new(false);let mut b=Budget::new(8<<20,1<<32);
        let window=[83,61,17,19];let(actual,extent,selected)=decode_webp_conditioning(&bytes,(w*h)as usize,Some(window),[17,19],&mut b,&cancel)?;
        assert_eq!(extent,(w,h));assert_eq!(selected,window);
        for y in 0..19{for x in 0..17{assert_eq!(actual.get_pixel(x,y),independent.get_pixel(x+83,y+61));}}
        let hash=format!("{:x}",Sha256::digest(&bytes));
        let mut index=0usize;let live=b.live_bytes;
        assert!(visit_ordered_webp_codes(&mut SliceSource(&bytes),(w*h)as usize,[u64::from(w),u64::from(h)],&hash,
            &mut b,&cancel,|x,y,codes,_,_|{
                assert_eq!(y*w as usize+x,index);index+=1;
                assert_eq!(codes,independent.get_pixel(x as u32,y as u32).0.map(|v|u16::from(v)*257));
                Ok(())
            })?);
        assert_eq!(index,(w*h)as usize);assert_eq!(b.live_bytes,live);
        let mut bad=bytes;bad.pop();assert!(decode_webp_conditioning(&bad,(w*h)as usize,None,[5,7],&mut Budget::new(8<<20,1<<32),&cancel).is_err());
        Ok(())
    }
}
