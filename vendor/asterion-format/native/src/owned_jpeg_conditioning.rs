//! Range-backed sequential JPEG conditioning. Only three component MCU
//! strips, the shared destination projection and bounded entropy metadata
//! are retained. The immutable compressed original is never replaced.
//! Arithmetic and lossless coding processes are not advertised as supported.
use super::{amount,image_color::ColorTransform,png_conditioning::{ImageByteSource,SliceSource,ScanlineProjection,ProjectionGrid,exif_presentation_details,ExactPngTile,RasterExtent}};
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

const SCRATCH:u64=512<<10;
const ZIG:[usize;64]=[
    0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,
    12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,
    35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,
    58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63];
fn add(a:usize,z:usize)->Result<usize>{a.checked_add(z).ok_or_else(||"E_LIMIT: JPEG extent".into())}
fn filled<T:Clone>(n:usize,value:T)->Result<Vec<T>>{
    let mut v=Vec::new();v.try_reserve_exact(n)?;v.resize(n,value);Ok(v)
}
struct Reader<'a,S:ImageByteSource>{
    source:&'a mut S,at:usize,start:usize,len:usize,buffer:[u8;8192],
}
impl<'a,S:ImageByteSource> Reader<'a,S>{
    fn new(source:&'a mut S)->Self{Self{source,at:0,start:0,len:0,buffer:[0;8192]}}
    fn byte(&mut self,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        if self.at>=self.source.len(){return Err("E_TRUNCATED: JPEG stream".into());}
        if self.at<self.start||self.at-self.start>=self.len{
            self.start=self.at;self.len=self.buffer.len().min(self.source.len()-self.at);
            b.charge(self.len as u64,c)?;self.source.read_at(self.start,&mut self.buffer[..self.len])?;
        }
        let v=self.buffer[self.at-self.start];self.at+=1;Ok(v)
    }
    fn marker(&mut self,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        if self.byte(b,c)?!=0xff{return Err("E_TYPE: actual JPEG marker boundary".into());}
        loop{let v=self.byte(b,c)?;if v!=0xff{
            if v==0{return Err("E_TYPE: stuffed JPEG byte outside entropy data".into());}
            return Ok(v)
        }}
    }
    fn segment(&mut self,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
        let size=usize::from(u16::from_be_bytes([self.byte(b,c)?,self.byte(b,c)?]));
        if size<2||add(self.at,size-2)?>self.source.len(){return Err("E_TRUNCATED: JPEG segment".into());}
        let mut v=Vec::new();v.try_reserve_exact(size-2)?;
        for _ in 2..size{v.push(self.byte(b,c)?);}
        Ok(v)
    }
}
#[derive(Clone)]
struct Huff{counts:[u8;16],symbols:Vec<u8>}
impl Huff{
    fn new(counts:[u8;16],symbols:&[u8])->Result<Self>{
        let mut free=1usize;
        for count in counts{free=free.checked_mul(2).and_then(|n|n.checked_sub(usize::from(count))).ok_or("E_TYPE: oversubscribed JPEG Huffman table")?;}
        let total:usize=counts.iter().map(|n|usize::from(*n)).sum();
        // JPEG reserves the all-ones code for marker padding.
        if total==0||total>256||symbols.len()!=total||free==0{return Err("E_TYPE: actual JPEG Huffman extent".into());}
        Ok(Self{counts,symbols:symbols.to_vec()})
    }
    fn symbol<S:ImageByteSource>(&self,bits:&mut Bits<'_, '_,S>,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        let(mut first,mut code,mut at)=(0u32,0u32,0usize);
        for count in self.counts{
            code=(code<<1)|u32::from(bits.bit(b,c)?);let n=u32::from(count);
            if code>=first&&code-first<n{return Ok(self.symbols[at+(code-first)as usize]);}
            at+=usize::from(count);first=(first+n)<<1;
        }
        Err("E_INTEGRITY: JPEG Huffman symbol".into())
    }
}
struct Bits<'a,'z,S:ImageByteSource>{reader:&'a mut Reader<'z,S>,value:u8,left:u8}
impl<'a,'z,S:ImageByteSource> Bits<'a,'z,S>{
    fn bit(&mut self,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        if self.left==0{
            let v=self.reader.byte(b,c)?;
            if v==0xff&&self.reader.byte(b,c)?!=0{return Err("E_TRUNCATED: JPEG entropy block before marker".into());}
            self.value=v;self.left=8;
        }
        self.left-=1;Ok((self.value>>self.left)&1)
    }
    fn unsigned(&mut self,n:u8,b:&mut Budget,c:&AtomicBool)->Result<u32>{
        if n>16{return Err("E_TYPE: JPEG entropy magnitude".into());}
        let mut v=0u32;for _ in 0..n{v=(v<<1)|u32::from(self.bit(b,c)?);}Ok(v)
    }
    fn receive(&mut self,n:u8,b:&mut Budget,c:&AtomicBool)->Result<i32>{
        if n>11{return Err("E_TYPE: JPEG sequential coefficient magnitude".into());}
        if n==0{return Ok(0);}
        let mut v=0i32;for _ in 0..n{v=(v<<1)|i32::from(self.bit(b,c)?);}
        if v<(1i32<<(n-1)){v-=(1i32<<n)-1;}
        Ok(v)
    }
    fn boundary(&mut self,b:&mut Budget,c:&AtomicBool)->Result<u8>{
        if self.left>0{
            let mask=(1u16<<self.left)-1;
            if u16::from(self.value)&mask!=mask{return Err("E_INTEGRITY: JPEG entropy marker padding".into());}
        }
        self.left=0;self.reader.marker(b,c)
    }
}
#[derive(Clone,Copy)]
struct Component{id:u8,h:usize,v:usize,q:usize}
#[derive(Clone,Copy)]
struct Scan{component:usize,dc:usize,ac:usize}
struct Frame{
    width:usize,height:usize,orientation:u16,components:Vec<Component>,
    quant:[Option<[u16;64]>;4],dc:[Option<Huff>;4],ac:[Option<Huff>;4],
    scan:Vec<Scan>,restart:usize,rgb:bool,progressive:bool,spectral:[u8;4],srgb_intent:Option<u8>,icc_present:bool,other_color_metadata:bool,
}
fn parse_huffman(data:&[u8],dc:&mut[Option<Huff>;4],ac:&mut[Option<Huff>;4])->Result<()>{
    let mut at=0;
    while at<data.len(){
        let tag=*data.get(at).ok_or("E_TRUNCATED: JPEG Huffman selector")?;at+=1;
        let kind=tag>>4;let id=usize::from(tag&15);
        if kind>1||id>=4{return Err("E_TYPE: actual JPEG Huffman table selector".into());}
        let counts:[u8;16]=data.get(at..add(at,16)?).ok_or("E_TRUNCATED: JPEG Huffman counts")?.try_into()?;at+=16;
        let n:usize=counts.iter().map(|v|usize::from(*v)).sum();
        let symbols=data.get(at..add(at,n)?).ok_or("E_TRUNCATED: JPEG Huffman symbols")?;at+=n;
        let table=Huff::new(counts,symbols)?;
        if kind==0{dc[id]=Some(table);}else{ac[id]=Some(table);}
    }
    Ok(())
}
fn parse_quantization(data:&[u8],quant:&mut[Option<[u16;64]>;4])->Result<()>{
    let mut at=0;
    while at<data.len(){
        let tag=data[at];at+=1;let precision=tag>>4;let id=usize::from(tag&15);
        if precision>1||id>=4{return Err("E_TYPE: actual JPEG quantization selector".into());}
        let bytes=64*(usize::from(precision)+1);
        let values=data.get(at..add(at,bytes)?).ok_or("E_TRUNCATED: JPEG quantization table")?;at+=bytes;
        let mut table=[0u16;64];for k in 0..64{
            let value=if precision==0{u16::from(values[k])}else{u16::from_be_bytes(values[k*2..k*2+2].try_into()?)};
            if value==0{return Err("E_TYPE: positive JPEG quantization coefficient".into());}
            table[ZIG[k]]=value;
        }
        quant[id]=Some(table);
    }
    Ok(())
}
fn scan_header(data:&[u8],components:&[Component],progressive:bool,
    quant:&[Option<[u16;64]>;4],dc:&[Option<Huff>;4],ac:&[Option<Huff>;4])->Result<(Vec<Scan>,[u8;4])>{
    let count=usize::from(*data.first().ok_or("E_TRUNCATED: JPEG scan")?);
    if count==0||count>components.len()||data.len()!=1+2*count+3{return Err("E_TYPE: actual JPEG scan component count".into());}
    let ss=data[1+2*count];let se=data[2+2*count];let ah=data[3+2*count]>>4;let al=data[3+2*count]&15;
    if progressive{
        if ss>se||se>63||ah>13||al>13||(ah!=0&&ah!=al+1)||(ss==0&&se!=0)||(ss>0&&count!=1){
            return Err("E_TYPE: actual progressive JPEG spectral selection".into());}
    }else if [ss,se,ah,al]!=[0,63,0,0]{return Err("E_TYPE: actual sequential JPEG spectral selection".into());}
    let mut scan=Vec::new();
    for entry in data[1..1+2*count].chunks_exact(2){
        let component=components.iter().position(|v|v.id==entry[0]).ok_or("E_TYPE: actual JPEG scan component")?;
        let d=usize::from(entry[1]>>4);let a=usize::from(entry[1]&15);
        if d>=4||a>=4||((!progressive||(ss==0&&ah==0))&&dc[d].is_none())||
            ((!progressive||ss>0)&&ac[a].is_none())||quant[components[component].q].is_none()||
            scan.iter().any(|v:&Scan|v.component==component){return Err("E_TYPE: actual JPEG scan table binding".into());}
        scan.push(Scan{component,dc:d,ac:a});
    }
    Ok((scan,[ss,se,ah,al]))
}
fn parse<S:ImageByteSource>(reader:&mut Reader<'_,S>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Frame>{
    if reader.marker(b,c)?!=0xd8{return Err("E_TYPE: actual JPEG SOI".into());}
    let mut dimensions=None;let mut components=Vec::new();
    let mut quant:[Option<[u16;64]>;4]=[None;4];
    let mut dc:[Option<Huff>;4]=std::array::from_fn(|_|None);
    let mut ac:[Option<Huff>;4]=std::array::from_fn(|_|None);
    let mut exif=None;let mut adobe=None;let mut jfif=false;let mut restart=0usize;let mut progressive=false;let mut srgb_intent=None;let mut other_color_metadata=false;let mut exif_uncalibrated=false;let mut icc_present=false;
    loop{
        b.charge(1,c)?;let marker=reader.marker(b,c)?;
        if marker==1{continue;}
        if matches!(marker,0xd0..=0xd9){return Err("E_TYPE: JPEG marker before scan".into());}
        let data=reader.segment(b,c)?;
        match marker{
            0xc0|0xc1|0xc2=>{
                progressive=marker==0xc2;
                if dimensions.is_some()||data.len()<6||data[0]!=8{return Err("E_CAPABILITY: unique eight-bit DCT JPEG frame".into());}
                let h=usize::from(u16::from_be_bytes(data[1..3].try_into()?));
                let w=usize::from(u16::from_be_bytes(data[3..5].try_into()?));let n=usize::from(data[5]);
                if w==0||h==0||amount(w,h)?>maximum{return Err("E_BUDGET: actual original JPEG pixels".into());}
                if !matches!(n,1|3)||data.len()!=6+3*n{return Err("E_CAPABILITY: JPEG gray or three-component frame".into());}
                for entry in data[6..].chunks_exact(3){
                    let id=entry[0];let hh=usize::from(entry[1]>>4);let vv=usize::from(entry[1]&15);let q=usize::from(entry[2]);
                    if !(1..=4).contains(&hh)||!(1..=4).contains(&vv)||q>=4||components.iter().any(|x:&Component|x.id==id){
                        return Err("E_TYPE: actual JPEG component incidence".into());}
                    components.push(Component{id,h:hh,v:vv,q});
                }
                // A one-component scan's MCU is always one 8x8 block;
                // sampling factors have no relative meaning in this case.
                if n==1{components[0].h=1;components[0].v=1;}
                if components.iter().map(|x|x.h*x.v).sum::<usize>()>10{
                    return Err("E_CAPABILITY: bounded JPEG interleaved MCU sampling".into());}
                dimensions=Some((w,h));
            }
            0xc4=>parse_huffman(&data,&mut dc,&mut ac)?,
            0xdb=>parse_quantization(&data,&mut quant)?,
            0xdd=>{
                if data.len()!=2{return Err("E_TYPE: actual JPEG restart interval".into());}
                restart=usize::from(u16::from_be_bytes(data[..].try_into()?));
            }
            0xe0 if data.starts_with(b"JFIF\0")=>{jfif=true;}
            0xe1 if data.starts_with(b"Exif\0\0")=>{
                if exif.is_some(){return Err("E_CONFLICT: actual JPEG orientation sources".into());}
                let(orientation,intent,unsupported,uncalibrated)=exif_presentation_details(&mut SliceSource(&data),0,data.len(),b,c)?;
                exif=Some(orientation);srgb_intent=intent;other_color_metadata|=unsupported;exif_uncalibrated=uncalibrated;
            }
            0xe2 if data.starts_with(b"ICC_PROFILE\0")=>{icc_present=true;}
            0xee if data.starts_with(b"Adobe")=>{
                if data.len()<12||adobe.is_some(){return Err("E_TYPE: unique JPEG Adobe transform".into());}
                adobe=Some(data[11]);
            }
            0xda=>{
                let(width,height)=dimensions.ok_or("E_TYPE: JPEG frame before scan")?;
                let(scan,spectral)=scan_header(&data,&components,progressive,&quant,&dc,&ac)?;
                let count=components.len();
                let rgb_ids=components.iter().map(|v|v.id).eq([b'R',b'G',b'B']);
                let ycc_ids=components.iter().map(|v|v.id).eq([1u8,2,3]);
                let rgb=if count==1{false}else{match adobe{
                    Some(0) if !jfif=>true,Some(1) if !rgb_ids=>false,Some(_)=>return Err("E_CAPABILITY: JPEG color transform conflict or unsupported transform".into()),
                    None if rgb_ids&&!jfif=>true,None if jfif||ycc_ids=>false,
                    None=>return Err("E_CAPABILITY: ambiguous JPEG component color interpretation".into())
                }};
                if icc_present&&components.len()!=3{return Err("E_CAPABILITY: RGB ICC requires an actual three-component JPEG source".into());}
                other_color_metadata|=exif_uncalibrated&&!icc_present;
                return Ok(Frame{width,height,orientation:exif.unwrap_or(1),components,quant,dc,ac,scan,restart,rgb,progressive,spectral,srgb_intent,icc_present,other_color_metadata})
            }
            0xc0..=0xcf|0xdc|0xde|0xdf=>return Err("E_CAPABILITY: unsupported bounded JPEG coding process".into()),
            _=>{}
        }
    }
}
fn basis()->[[f64;8];8]{
    std::array::from_fn(|x|std::array::from_fn(|k|{
        let scale=if k==0{std::f64::consts::FRAC_1_SQRT_2}else{1.};
        scale*((2*x+1)as f64*k as f64*std::f64::consts::PI/16.).cos()/2.
    }))
}
fn sequential_coefficients<S:ImageByteSource>(frame:&Frame,scan:Scan,predictor:&mut i32,bits:&mut Bits<'_, '_,S>,b:&mut Budget,c:&AtomicBool)->Result<[i32;64]>{
    b.charge(2048,c)?;
    let dc=frame.dc[scan.dc].as_ref().ok_or("E_INVARIANT: JPEG DC table")?;
    let ac=frame.ac[scan.ac].as_ref().ok_or("E_INVARIANT: JPEG AC table")?;
    let n=dc.symbol(bits,b,c)?;
    *predictor=predictor.checked_add(bits.receive(n,b,c)?).ok_or("E_LIMIT: JPEG DC predictor")?;
    if !(-32768..=32767).contains(&*predictor){return Err("E_INTEGRITY: JPEG sequential DC coefficient range".into());}
    let mut coef=[0i32;64];coef[0]=*predictor;
    let mut k=1usize;
    while k<64{
        let symbol=ac.symbol(bits,b,c)?;let run=usize::from(symbol>>4);let n=symbol&15;
        if n==0{
            if run==0{break;}
            if run!=15||k+16>64{return Err("E_INTEGRITY: JPEG zero run".into());}
            k+=16;continue;
        }
        k+=run;if k>=64||n>10{return Err("E_INTEGRITY: JPEG AC coefficient run/magnitude".into());}
        let index=ZIG[k];coef[index]=bits.receive(n,b,c)?;k+=1;
    }
    Ok(coef)
}
fn inverse(coef:&[i32;64],q:&[u16;64],basis:&[[f64;8];8],b:&mut Budget,c:&AtomicBool)->Result<[u8;64]>{
    b.charge(2048,c)?;
    let dequantized:[f64;64]=std::array::from_fn(|i|f64::from(coef[i])*f64::from(q[i]));
    let mut tmp=[0f64;64];
    for y in 0..8{for x in 0..8{tmp[y*8+x]=(0..8).map(|k|basis[x][k]*dequantized[y*8+k]).sum();}}
    let mut out=[0u8;64];
    for y in 0..8{for x in 0..8{
        let value=128.+(0..8).map(|k|basis[y][k]*tmp[k*8+x]).sum::<f64>();
        out[y*8+x]=value.round().clamp(0.,255.)as u8;
    }}
    Ok(out)
}
fn block<S:ImageByteSource>(frame:&Frame,scan:Scan,predictor:&mut i32,bits:&mut Bits<'_, '_,S>,
    basis:&[[f64;8];8],b:&mut Budget,c:&AtomicBool)->Result<[u8;64]>{
    let coef=sequential_coefficients(frame,scan,predictor,bits,b,c)?;
    let q=frame.quant[frame.components[scan.component].q].as_ref().ok_or("E_INVARIANT: JPEG quantization")?;
    inverse(&coef,q,basis,b,c)
}
type Strip=Vec<Vec<u8>>;
fn make_strip(frame:&Frame,columns:usize)->Result<Strip>{
    frame.components.iter().map(|comp|filled(amount(amount(columns,comp.h*8)?,comp.v*8)?,0u8)).collect()
}
fn decode_strip<S:ImageByteSource>(frame:&Frame,columns:usize,row:usize,
    strip:&mut Strip,predictors:&mut[i32],bits:&mut Bits<'_, '_,S>,basis:&[[f64;8];8],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    for column in 0..columns{
        let index=add(amount(row,columns)?,column)?;
        if frame.restart>0&&index>0&&index%frame.restart==0{
            let expected=0xd0+(((index/frame.restart)-1)%8)as u8;
            if bits.boundary(b,c)?!=expected{return Err("E_INTEGRITY: actual JPEG restart marker sequence".into());}
            predictors.fill(0);
        }
        for &scan in &frame.scan{
            let component=frame.components[scan.component];let stride=columns*component.h*8;
            for by in 0..component.v{for bx in 0..component.h{
                let decoded=block(frame,scan,&mut predictors[scan.component],bits,basis,b,c)?;
                for y in 0..8{
                    let start=(by*8+y)*stride+(column*component.h+bx)*8;
                    strip[scan.component][start..start+8].copy_from_slice(&decoded[y*8..y*8+8]);
                }
            }}
        }
    }
    Ok(())
}
/// Centered component sampling, with bilinear interpolation across MCU
/// strip boundaries. Coded padding is never treated as image content.
fn sample(frame:&Frame,component:usize,columns:usize,mh:usize,mv:usize,row:usize,
    previous:&Strip,current:&Strip,next:&Strip,x:usize,y:usize)->f64{
    let comp=frame.components[component];let stride=columns*comp.h*8;
    let valid_w=(frame.width*comp.h).div_ceil(mh);let valid_h=(frame.height*comp.v).div_ceil(mv);
    let xx=((x as f64+0.5)*comp.h as f64/mh as f64-0.5).clamp(0.,(valid_w-1)as f64);
    let yy=((y as f64+0.5)*comp.v as f64/mv as f64-0.5).clamp(0.,(valid_h-1)as f64);
    let(x0,y0)=(xx.floor()as usize,yy.floor()as usize);
    let(x1,y1)=((x0+1).min(valid_w-1),(y0+1).min(valid_h-1));
    let(dx,dy)=(xx-x0 as f64,yy-y0 as f64);
    let get=|x:usize,y:usize|{
        let strip_row=y/(comp.v*8);let local=y%(comp.v*8);
        let source=if strip_row<row{previous}else if strip_row==row{current}else{next};
        f64::from(source[component][local*stride+x])
    };
    (1.-dy)*((1.-dx)*get(x0,y0)+dx*get(x1,y0))+dy*((1.-dx)*get(x0,y1)+dx*get(x1,y1))
}
fn raster_code(frame:&Frame,columns:usize,mh:usize,mv:usize,row:usize,
    previous:&Strip,current:&Strip,next:&Strip,x:usize,y:usize)->[u8;4]{
    let s=|component|sample(frame,component,columns,mh,mv,row,previous,current,next,x,y);
    let q=|v:f64|v.round().clamp(0.,255.)as u8;
    let a=s(0);
    if frame.components.len()==1{let v=q(a);return [v,v,v,255];}
    let u=s(1);let v=s(2);
    if frame.rgb{return [q(a),q(u),q(v),255];}
    [q(a+1.402*(v-128.)),q(a-0.344136*(u-128.)-0.714136*(v-128.)),q(a+1.772*(u-128.)),255]
}
fn project_strip(frame:&Frame,columns:usize,mh:usize,mv:usize,row:usize,
    previous:&Strip,current:&Strip,next:&Strip,projection:&mut ScanlineProjection<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let start=row*mv*8;let end=(start+mv*8).min(frame.height);
    for y in start..end{
        b.charge((frame.width as u64).checked_mul(96).ok_or("E_LIMIT: JPEG component resampling work")?,c)?;
        projection.row(y,0,1,frame.width,|x|Ok(raster_code(frame,columns,mh,mv,row,previous,current,next,x,y)),b,c)?;
    }
    Ok(())
}
fn visit_sequential_strips<S:ImageByteSource>(frame:&Frame,reader:&mut Reader<'_,S>,columns:usize,rows:usize,
    b:&mut Budget,c:&AtomicBool,mut visit:impl FnMut(usize,&Strip,&Strip,&Strip,&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    let(mut previous,mut current,mut next)=(make_strip(frame,columns)?,make_strip(frame,columns)?,make_strip(frame,columns)?);
    let mut predictors=vec![0;frame.components.len()];
    let mut bits=Bits{reader,value:0,left:0};let basis=basis();
    decode_strip(frame,columns,0,&mut current,&mut predictors,&mut bits,&basis,b,c)?;
    for row in 0..rows{
        if row+1<rows{decode_strip(frame,columns,row+1,&mut next,&mut predictors,&mut bits,&basis,b,c)?;}
        visit(row,&previous,&current,&next,b,c)?;
        std::mem::swap(&mut previous,&mut current);std::mem::swap(&mut current,&mut next);
    }
    if bits.boundary(b,c)?!=0xd9||bits.reader.at!=bits.reader.source.len(){
        return Err("E_CAPABILITY: JPEG bounded route requires a complete single scan and terminal EOI".into());
    }
    Ok(())
}
fn digest(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut hash=Sha256::new();let mut buf=[0u8;65536];let mut at=0usize;
    while at<source.len(){
        let n=buf.len().min(source.len()-at);b.charge((n as u64).checked_mul(2).ok_or("E_LIMIT: JPEG digest work")?,c)?;
        source.read_at(at,&mut buf[..n])?;hash.update(&buf[..n]);at+=n;
    }
    Ok(format!("{:x}",hash.finalize()))
}
pub(crate) fn probe_jpeg_extent(source:&mut impl ImageByteSource,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<RasterExtent>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let mut terminal=[0u8;2];
        let last=source.len().checked_sub(terminal.len()).ok_or("E_TRUNCATED: original JPEG terminal marker")?;
        b.charge(1,c)?;source.read_at(last,&mut terminal)?;
        if terminal!=[0xff,0xd9]{return Err("E_TYPE: actual complete JPEG terminal marker".into());}
        let hash=digest(source,b,c)?;
        let mut reader=Reader::new(source);let frame=parse(&mut reader,maximum,b,c)?;
        let(width,height)=if frame.orientation>=5{(frame.height,frame.width)}else{(frame.width,frame.height)};
        Ok(RasterExtent{extent:[u32::try_from(width)?,u32::try_from(height)?],depth:8,
            digest:hash,srgb_intent:frame.srgb_intent,icc_present:frame.icc_present,
            png_color:None,other_color_metadata:frame.other_color_metadata})
    })
}

#[path="owned_jpeg_replay.rs"]
mod replay;
use replay::{replay_conditioning,visit_replayed_strips};
pub(crate) fn decode_jpeg_conditioning_source(source:&mut impl ImageByteSource,maximum:usize,
    window:Option<[u32;4]>,output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_jpeg_projection(source,maximum,window,output,None,b,c)
}
pub(crate) fn decode_jpeg_projection(source:&mut impl ImageByteSource,maximum:usize,
    window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    decode_jpeg_managed_projection(source,maximum,window,output,grid,None,false,b,c)
}
pub(crate) fn decode_jpeg_managed_projection(source:&mut impl ImageByteSource,maximum:usize,
    window:Option<[u32;4]>,output:[u32;2],grid:Option<ProjectionGrid>,color:Option<&ColorTransform>,require_color_authority:bool,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4],String)>{
    b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let hash=digest(source,b,c)?;
        let mut reader=Reader::new(source);let frame=parse(&mut reader,maximum,b,c)?;
        if color.is_some()&&(!frame.icc_present||frame.other_color_metadata||frame.srgb_intent.is_some()||frame.components.len()!=3){return Err("E_CONFLICT: actual JPEG RGB ICC color management authority".into());}
        if require_color_authority&&(frame.other_color_metadata||color.is_none()&&frame.icc_present){
            return Err("E_CAPABILITY: production JPEG conditioning requires admitted original color authority".into());
        }
        let(dw,dh)=if frame.orientation>=5{(frame.height,frame.width)}else{(frame.width,frame.height)};
        let selected=window.unwrap_or([0,0,u32::try_from(dw)?,u32::try_from(dh)?]);
        let out=output.map(|v|v as usize);let pixels=amount(out[0],out[1])?;
        if pixels==0||pixels>maximum{return Err("E_BUDGET: actual JPEG conditioning output extent".into());}
        let mh=frame.components.iter().map(|v|v.h).max().ok_or("E_INVARIANT: JPEG component sampling")?;
        let mv=frame.components.iter().map(|v|v.v).max().ok_or("E_INVARIANT: JPEG component sampling")?;
        let columns=frame.width.div_ceil(mh*8);let rows=frame.height.div_ceil(mv*8);
        let strip_bytes=frame.components.iter().try_fold(0usize,|acc,comp|add(acc,amount(amount(columns,comp.h*8)?,comp.v*8)?))?;
        if frame.progressive||frame.scan.len()!=frame.components.len(){
            drop(reader);
            let image=replay_conditioning(source,&frame,columns,rows,mh,mv,strip_bytes,selected,out,grid,color,b,c)?;
            return Ok((image,(u32::try_from(dw)?,u32::try_from(dh)?),selected,hash));
        }
        let reservation=u64::try_from(add(amount(strip_bytes,3)?,ScanlineProjection::allocation(out)?)?)?;
        let retained=u64::try_from(amount(pixels,4)?)?;
        b.reserve(reservation)?;
        let decoded=(||->Result<RgbaImage>{
            let mut projection=ScanlineProjection::new([frame.width,frame.height],frame.orientation,selected.map(|v|v as usize),out,grid,color,b,c)?;
            visit_sequential_strips(&frame,&mut reader,columns,rows,b,c,|row,previous,current,next,b,c|
                project_strip(&frame,columns,mh,mv,row,previous,current,next,&mut projection,b,c))?;
            projection.finish(b,c)
        })();
        b.release(if decoded.is_ok(){reservation-retained}else{reservation});
        Ok((decoded?,(u32::try_from(dw)?,u32::try_from(dh)?),selected,hash))
    })();
    b.release(SCRATCH);result
}
/// Observe exact native code values from complete single-scan or replayed
/// JPEG strips. Progressive and noninterleaved sources share one ordered
/// traversal rather than starting an independent full replay for every ROI.
pub(crate) fn visit_ordered_jpeg_codes(source:&mut impl ImageByteSource,maximum:usize,extent:[u64;2],sha:&str,
    b:&mut Budget,c:&AtomicBool,
    mut visit:impl FnMut(usize,usize,[u16;4],&mut Budget,&AtomicBool)->Result<()>)->Result<bool>{
    b.with_live_scope(|b|{
        b.reserve(SCRATCH)?;
        let (frame,scan_position)={
            let mut probe=Reader::new(source);
            let frame=parse(&mut probe,maximum,b,c)?;
            (frame,probe.at)
        };
        if !matches!(frame.orientation,1|2){return Ok(false);}
        if extent!=[frame.width as u64,frame.height as u64]||digest(source,b,c)?!=sha{
            return Err("E_INTEGRITY: ordered JPEG observation requires the same authenticated original".into());
        }
        let mh=frame.components.iter().map(|v|v.h).max().ok_or("E_INVARIANT: JPEG component sampling")?;
        let mv=frame.components.iter().map(|v|v.v).max().ok_or("E_INVARIANT: JPEG component sampling")?;
        let columns=frame.width.div_ceil(mh*8);let rows=frame.height.div_ceil(mv*8);
        let strip=frame.components.iter().try_fold(0usize,|acc,comp|add(acc,amount(amount(columns,comp.h*8)?,comp.v*8)?))?;
        let collect=|row:usize,previous:&Strip,current:&Strip,next:&Strip,b:&mut Budget,c:&AtomicBool|->Result<()>{
            let start=row*mv*8;let end=(start+mv*8).min(frame.height);
            for y in start..end{
                for x in 0..frame.width{
                    if x%2048==0{
                        b.charge(u64::try_from((frame.width-x).min(2048))?.checked_mul(96).ok_or("E_LIMIT: ordered JPEG component sampling work")?,c)?;
                    }
                    let raw_x=if frame.orientation==2{frame.width-1-x}else{x};
                    let codes=raster_code(&frame,columns,mh,mv,row,previous,current,next,raw_x,y).map(|v|u16::from(v)*257);
                    visit(x,y,codes,b,c)?;
                }
            }
            Ok(())
        };
        if frame.progressive||frame.scan.len()!=frame.components.len(){
            visit_replayed_strips(source,&frame,columns,rows,mh,mv,strip,b,c,collect)?;
        }else{
            // The first scan starts at an exact original header position.
            let mut reader=Reader::new(source);reader.at=scan_position;
            b.reserve(u64::try_from(amount(strip,3)?)?)?;
            visit_sequential_strips(&frame,&mut reader,columns,rows,b,c,collect)?;
        }
        Ok(true)
    })
}
/// Exact codes of the admitted native JPEG decode (not the original DCT
/// coefficients and not a promise of byte equality across IDCT implementations).
/// Unit-scale conditioning is an exact oriented projection. Edge padding is
/// replicated only outside the published source extent.
pub(crate) fn decode_jpeg_exact_tile(source:&mut impl ImageByteSource,maximum:usize,
    origin:[u32;2],output:[u32;2],b:&mut Budget,c:&AtomicBool)->Result<ExactPngTile>{
    let before=b.live_bytes;
    b.reserve(SCRATCH)?;
    let result=(||->Result<_>{
        let frame={
            let mut reader=Reader::new(source);
            parse(&mut reader,maximum,b,c)?
        };
        let(dw,dh)=if frame.orientation>=5{(frame.height,frame.width)}else{(frame.width,frame.height)};
        let[x,y]=origin.map(|n|n as usize);let[w,h]=output.map(|n|n as usize);
        let count=amount(w,h)?;
        if count==0||count>maximum||x>=dw||y>=dh{return Err("E_SCOPE: exact oriented JPEG tile extent".into());}
        let valid_w=w.min(dw-x);let valid_h=h.min(dh-y);
        let clipped=[u32::try_from(valid_w)?,u32::try_from(valid_h)?];
        let window=[origin[0],origin[1],clipped[0],clipped[1]];
        let(image,extent,selected,hash)=decode_jpeg_conditioning_source(source,maximum,Some(window),clipped,b,c)?;
        if extent!=(u32::try_from(dw)?,u32::try_from(dh)?)||selected!=window{return Err("E_INTEGRITY: JPEG exact tile extent".into());}
        b.reserve(u64::try_from(amount(count,8)?)?)?;
        let mut tile=Vec::new();tile.try_reserve_exact(count)?;
        b.charge(u64::try_from(count)?.checked_mul(12).ok_or("E_LIMIT: JPEG exact tile conversion")?,c)?;
        for ty in 0..h{for tx in 0..w{
            let rgba=image.get_pixel(tx.min(valid_w-1)as u32,ty.min(valid_h-1)as u32).0;
            tile.push(rgba.map(|v|u16::from(v)*257));
        }}
        Ok(ExactPngTile{pixels:tile,extent:[extent.0,extent.1],depth:8,
            digest:hash,srgb_intent:frame.srgb_intent,icc_present:frame.icc_present,png_color:None,other_color_metadata:frame.other_color_metadata})
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: JPEG exact tile bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: JPEG exact tile accounting")?);
    result
}
pub(crate) fn decode_jpeg_conditioning(raw:&[u8],maximum:usize,window:Option<[u32;4]>,output:[u32;2],
    b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,(u32,u32),[u32;4])>{
    let(image,extent,selected,_)=decode_jpeg_conditioning_source(&mut SliceSource(raw),maximum,window,output,b,c)?;
    Ok((image,extent,selected))
}

#[cfg(test)]
mod future_tests{
    use super::*;
    fn segment(raw:&mut Vec<u8>,marker:u8,data:&[u8]){
        raw.extend_from_slice(&[0xff,marker]);raw.extend_from_slice(&((data.len()+2)as u16).to_be_bytes());raw.extend_from_slice(data);
    }
    fn progressive_fixture()->Vec<u8>{
        let mut raw=vec![0xff,0xd8];
        let mut quant=vec![0];quant.extend_from_slice(&[16;64]);segment(&mut raw,0xdb,&quant);
        segment(&mut raw,0xc2,&[8,0,8,0,16,1,1,0x11,0]);
        let mut huff=vec![0,1];huff.extend_from_slice(&[0;15]);huff.push(0);
        huff.extend_from_slice(&[0x10,1,1]);huff.extend_from_slice(&[0;14]);huff.extend_from_slice(&[1,0]);
        segment(&mut raw,0xc4,&huff);
        // Two zero DC blocks, then distinct first and successive AC scans.
        segment(&mut raw,0xda,&[1,1,0,0,0,0]);raw.push(0x3f);
        segment(&mut raw,0xda,&[1,1,0,1,1,1]);raw.push(0x6f);
        segment(&mut raw,0xda,&[1,1,0,1,1,0x10]);raw.push(0xa7);
        segment(&mut raw,0xda,&[1,1,0,2,63,0]);raw.push(0xaf);
        raw.extend_from_slice(&[0xff,0xd9]);raw
    }
    #[test]
    fn progressive_ac_successive_approximation_matches_independent_decoder()->Result<()>{
        let raw=progressive_fixture();
        let independent=image::load_from_memory_with_format(&raw,image::ImageFormat::Jpeg)?.into_rgba8();
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<30);
        let(actual,extent,selected)=decode_jpeg_conditioning(&raw,128,None,[16,8],&mut b,&cancel)?;
        assert_eq!(extent,(16,8));assert_eq!(selected,[0,0,16,8]);
        assert_ne!(actual.get_pixel(0,0),actual.get_pixel(7,0));
        assert_ne!(actual.get_pixel(8,0),actual.get_pixel(15,0));
        for (a,z) in actual.pixels().zip(independent.pixels()){
            for channel in 0..4{assert!(i16::from(a[channel]).abs_diff(i16::from(z[channel]))<=2);}
        }
        let mut truncated=raw;truncated.pop();
        assert!(decode_jpeg_conditioning(&truncated,128,None,[4,4],&mut Budget::new(1<<20,1<<30),&cancel).is_err());
        Ok(())
    }
    #[test]
    fn ordered_jpeg_stream_matches_exact_tile_and_rejects_digest_changes()->Result<()>{
        use image::ImageEncoder;
        let (w,h)=(37u32,41u32);
        let data=(0..w*h).flat_map(|i|[((i%w)*7)as u8,((i/w)*5)as u8,(i%251)as u8]).collect::<Vec<_>>();
        let mut raw=Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut raw,90)
            .write_image(&data,w,h,image::ExtendedColorType::Rgb8)?;
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<30);
        let extent=[u64::from(w),u64::from(h)];let maximum=usize::try_from(w*h)?;
        let sha=format!("{:x}",Sha256::digest(&raw));
        let reference=decode_jpeg_exact_tile(&mut SliceSource(&raw),maximum,[0,0],[w,h],&mut b,&c)?;
        let mut visited=0usize;
        assert!(visit_ordered_jpeg_codes(&mut SliceSource(&raw),maximum,extent,&sha,&mut b,&c,
            |x,y,pixel,_,_|{
                assert_eq!(y*w as usize+x,visited);
                assert_eq!(pixel,reference.pixels[visited]);
                visited+=1;Ok(())
            })?);
        assert_eq!(visited,maximum);
        assert!(visit_ordered_jpeg_codes(&mut SliceSource(&raw),maximum,extent,&"0".repeat(64),&mut b,&c,
            |_,_,_,_,_|panic!("wrong original must not emit pixels")).is_err());
        let progressive=progressive_fixture();
        let progressive_sha=format!("{:x}",Sha256::digest(&progressive));
        let progressive_reference=decode_jpeg_exact_tile(&mut SliceSource(&progressive),128,[0,0],[16,8],&mut b,&c)?;
        let mut samples=0;let live=b.live_bytes;
        assert!(visit_ordered_jpeg_codes(&mut SliceSource(&progressive),128,[16,8],&progressive_sha,&mut b,&c,
            |x,y,pixel,_,_|{
                assert_eq!(samples,y*16+x);assert_eq!(pixel,progressive_reference.pixels[samples]);
                samples+=1;Ok(())
            })?);
        assert_eq!(samples,128);assert_eq!(b.live_bytes,live);
        assert!(visit_ordered_jpeg_codes(&mut SliceSource(&progressive),128,[16,8],&sha,&mut b,&c,
            |_,_,_,_,_|panic!("wrong progressive original must not emit pixels")).is_err());
        assert_eq!(b.live_bytes,live);
        Ok(())
    }

    #[test]
    fn bounded_sequential_jpeg_matches_independent_gray_decode()->Result<()>{
        use image::ImageEncoder;
        let(w,h)=(257u32,193u32);let data:Vec<u8>=(0..w*h).map(|i|((i%w)*7+(i/w)*3)as u8).collect();
        let mut raw=Vec::new();image::codecs::jpeg::JpegEncoder::new_with_quality(&mut raw,90)
            .write_image(&data,w,h,image::ExtendedColorType::L8)?;
        let conventional=image::load_from_memory_with_format(&raw,image::ImageFormat::Jpeg)?.into_rgba8();
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<32);
        let window=[83,61,17,19];let(image,extent,selection)=decode_jpeg_conditioning(&raw,(w*h)as usize,Some(window),[17,19],&mut b,&cancel)?;
        assert_eq!(extent,(w,h));assert_eq!(selection,window);
        for y in 0..19{for x in 0..17{
            let expected=conventional.get_pixel(x+83,y+61);let actual=image.get_pixel(x,y);
            for channel in 0..4{assert!(i16::from(actual[channel]).abs_diff(i16::from(expected[channel]))<=2);}
        }}
        let mut truncated=raw;truncated.pop();
        assert!(decode_jpeg_conditioning(&truncated,(w*h)as usize,None,[7,9],&mut Budget::new(1<<20,1<<32),&cancel).is_err());
        Ok(())
    }
}
