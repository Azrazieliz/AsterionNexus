//! Conventional, bounded original ICC extraction and RGB color management.
//! The existing immutable source digest authenticates these bytes along with
//! the actual image; no separate profile authority or host file is acquired.
use crate::{owned_inference::Budget,Result};
use super::png_conditioning::ImageByteSource;
use moxcms::{ColorProfile,DataColorSpace,Layout,ParsingOptions,RenderingIntent,TransformF64BitExecutor,TransformOptions};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,io::Write,sync::atomic::AtomicBool};

pub(crate) const MAX_PROFILE:usize=512<<10;
// A conservative shared workspace ceiling for admitted profile parsing,
// bounded CLUT/TRC data and the two conventional floating point transforms.
pub(crate) const PROFILE_WORKSPACE:u64=32<<20;
const MAX_TAGS:usize=128;
const PARSE_SCRATCH:u64=(MAX_PROFILE*3+65536)as u64;
fn add(a:usize,z:usize)->Result<usize>{a.checked_add(z).ok_or_else(||"E_LIMIT: source color metadata extent".into())}
fn read(source:&mut impl ImageByteSource,at:usize,out:&mut[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if add(at,out.len())?>source.len(){return Err("E_TRUNCATED: original color metadata range".into());}
    b.charge(u64::try_from(out.len())?.checked_add(8).ok_or("E_LIMIT: source color metadata work")?,c)?;
    source.read_at(at,out)
}
fn bytes(source:&mut impl ImageByteSource,at:usize,n:usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if n==0||n>maximum{return Err("E_LIMIT: actual original ICC segment extent".into());}
    let mut result=Vec::new();result.try_reserve_exact(n)?;result.resize(n,0);read(source,at,&mut result,b,c)?;Ok(result)
}
fn png_profile(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    let mut signature=[0u8;8];read(source,0,&mut signature,b,c)?;
    if &signature!=b"\x89PNG\r\n\x1a\n"{return Err("E_TYPE: actual PNG signature".into());}
    let mut at=8usize;let mut found=None;let mut idat=false;let mut srgb=false;
    while at<source.len(){
        let mut h=[0u8;8];read(source,at,&mut h,b,c)?;
        let n=usize::try_from(u32::from_be_bytes(h[..4].try_into()?))?;
        let start=add(at,8)?;let end=add(start,n)?;let next=add(end,4)?;
        if next>source.len(){return Err("E_TRUNCATED: actual PNG metadata chunk".into());}
        match &h[4..]{
            b"IDAT"=>idat=true,
            b"sRGB"=>{srgb=true;}
            b"iCCP"=>{
                if idat||found.is_some()||srgb{return Err("E_CONFLICT: actual PNG ICC profile authority/order".into());}
                // The exact native decoder also verifies every source chunk
                // CRC, complete compressed extent and whole-source SHA-256.
                b.reserve(PARSE_SCRATCH)?;
                let raw=bytes(source,start,n,MAX_PROFILE+4096,b,c)?;
                let nul=raw.iter().position(|v|*v==0).filter(|i|(1..=79).contains(i)).ok_or("E_TYPE: PNG ICC profile name")?;
                if raw.get(nul+1)!=Some(&0)||nul+2>=raw.len(){return Err("E_TYPE: PNG ICC compression method".into());}
                let compressed=&raw[nul+2..];
                let mut out=Vec::new();out.try_reserve_exact(MAX_PROFILE+1)?;
                let mut inflate=flate2::Decompress::new(true);
                b.charge(u64::try_from(compressed.len())?.checked_mul(24).ok_or("E_LIMIT: ICC inflate work")?,c)?;
                let status=inflate.decompress_vec(compressed,&mut out,flate2::FlushDecompress::Finish)?;
                b.charge(u64::try_from(out.len())?.checked_mul(16).ok_or("E_LIMIT: ICC expansion work")?,c)?;
                if status!=flate2::Status::StreamEnd||inflate.total_in()!=compressed.len()as u64||out.len()>MAX_PROFILE{
                    return Err("E_LIMIT: complete bounded PNG ICC expansion".into());}
                found=Some(out);
            }
            b"IEND"=>break,
            _=>{}
        }
        at=next;
    }
    if srgb&&found.is_some(){return Err("E_CONFLICT: simultaneous PNG ICC and sRGB authority".into());}
    Ok(found)
}
fn jpeg_profile(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    let mut h=[0u8;2];read(source,0,&mut h,b,c)?;if h!=[0xff,0xd8]{return Err("E_TYPE: actual JPEG SOI".into());}
    let mut at=2usize;let mut expected=None;let mut parts=BTreeMap::<u8,Vec<u8>>::new();let mut total=0usize;
    while at<source.len(){
        read(source,at,&mut h,b,c)?;
        if h[0]!=0xff{return Err("E_TYPE: JPEG color marker incidence".into());}
        at=add(at,2)?;let mut marker=h[1];
        while marker==0xff{let mut next=[0u8;1];read(source,at,&mut next,b,c)?;at=add(at,1)?;marker=next[0];}
        if marker==0xda||marker==0xd9{break;}
        if marker==1{continue;}
        if marker==0||marker==0xd8||(0xd0..=0xd7).contains(&marker){return Err("E_TYPE: JPEG pre-scan marker".into());}
        read(source,at,&mut h,b,c)?;
        let size=usize::from(u16::from_be_bytes(h));
        if size<2||add(at,size)?>source.len(){return Err("E_TRUNCATED: actual JPEG color segment".into());}
        let start=add(at,2)?;let n=size-2;
        if marker==0xe2&&n>=14{
            let mut prefix=[0u8;14];read(source,start,&mut prefix,b,c)?;
            if &prefix[..12]==b"ICC_PROFILE\0"{
                let seq=prefix[12];let count=prefix[13];
                if count==0||seq==0||seq>count||expected.is_some_and(|v|v!=count)||parts.contains_key(&seq){
                    return Err("E_CONFLICT: JPEG ICC segment sequence".into());}
                if expected.is_none(){b.reserve(PARSE_SCRATCH)?;}
                expected=Some(count);total=add(total,n-14)?;
                if total>MAX_PROFILE{return Err("E_LIMIT: actual JPEG ICC profile bytes".into());}
                parts.insert(seq,bytes(source,start+14,n-14,MAX_PROFILE,b,c)?);
            }
        }
        at=add(at,size)?;
    }
    if let Some(count)=expected{
        if parts.len()!=usize::from(count){return Err("E_INTEGRITY: missing JPEG ICC profile segment".into());}
        let mut out=Vec::new();out.try_reserve_exact(total)?;
        for seq in 1..=count{out.extend_from_slice(parts.get(&seq).ok_or("E_INTEGRITY: JPEG ICC segment order")?);}
        Ok(Some(out))
    }else{Ok(None)}
}
fn webp_profile(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    let mut h=[0u8;12];read(source,0,&mut h,b,c)?;
    if &h[..4]!=b"RIFF"||&h[8..]!=b"WEBP"||add(u32::from_le_bytes(h[4..8].try_into()?)as usize,8)?!=source.len(){
        return Err("E_TYPE: complete WebP color metadata container".into());}
    let mut at=12usize;let mut profile=None;let mut flag=false;let mut picture=false;
    while at<source.len(){
        let mut h=[0u8;8];read(source,at,&mut h,b,c)?;
        let n=u32::from_le_bytes(h[4..].try_into()?)as usize;let start=add(at,8)?;let end=add(start,n)?;
        let next=add(end,n&1)?;
        if next>source.len(){return Err("E_TRUNCATED: actual WebP ICC chunk".into());}
        match &h[..4]{
            b"VP8X"=>{let mut f=[0u8;1];if n!=10||at!=12{return Err("E_TYPE: WebP extended color header".into());}read(source,start,&mut f,b,c)?;flag=f[0]&0x20!=0;}
            b"VP8 "|b"VP8L"|b"ANMF"=>picture=true,
            b"ICCP"=>{
                if !flag||picture||profile.is_some(){return Err("E_CONFLICT: actual WebP ICC profile authority/order".into());}
                b.reserve(PARSE_SCRATCH)?;
                profile=Some(bytes(source,start,n,MAX_PROFILE,b,c)?);
            }
            _=>{}
        }
        at=next;
    }
    if flag!=profile.is_some(){return Err("E_INTEGRITY: WebP ICC feature flag/profile presence".into());}
    Ok(profile)
}
pub(crate) fn read_profile(source:&mut impl ImageByteSource,codec:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<u8>>>{
    let before=b.live_bytes;
    let result=match codec{"png"=>png_profile(source,b,c),"jpeg"=>jpeg_profile(source,b,c),"webp"=>webp_profile(source,b,c),
        // GIF checks its actual application extensions during the complete
        // authenticated scan; embedded ICC is not silently discarded.
        "gif"=>Ok(None),
        "bmp"=>super::bmp_conditioning::profile(source,b,c),
        "tiff"=>super::tiff_conditioning::read_profile(source,b,c),
        _=>Err("E_TYPE: actual original ICC codec".into())};
    let retained=result.as_ref().ok().and_then(|v|v.as_ref()).map_or(0,|v|v.capacity())as u64;
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: original profile scratch")?);
    result
}
fn validate(raw:&[u8])->Result<()>{
    if !(132..=MAX_PROFILE).contains(&raw.len())||u32::from_be_bytes(raw[..4].try_into()?)as usize!=raw.len()||
        &raw[36..40]!=b"acsp"||&raw[16..20]!=b"RGB "{
        return Err("E_CAPABILITY: admitted complete RGB ICC profile required".into());}
    let count=u32::from_be_bytes(raw[128..132].try_into()?)as usize;
    let end=add(132,count.checked_mul(12).ok_or("E_LIMIT: ICC tag table")?)?;
    if count==0||count>MAX_TAGS||end>raw.len(){return Err("E_LIMIT: bounded ICC tag table".into());}
    let mut tags=BTreeMap::new();let mut ranges=Vec::<(usize,usize)>::new();
    for row in raw[132..end].chunks_exact(12){
        let key:[u8;4]=row[..4].try_into()?;
        let at=u32::from_be_bytes(row[4..8].try_into()?)as usize;let size=u32::from_be_bytes(row[8..].try_into()?)as usize;
        let z=add(at,size)?;
        if tags.insert(key,()).is_some()||at<end||at%4!=0||size<8||z>raw.len(){return Err("E_INTEGRITY: actual ICC tag extent or duplicate".into());}
        if ranges.iter().any(|&(a,b)|(a,b)!=(at,z)&&a<z&&at<b){return Err("E_INTEGRITY: partially overlapping ICC tag payloads".into());}
        ranges.push((at,z));
    }
    Ok(())
}
/// Explicit, complete conventional PNG colorimetry, retained in its original
/// integer chunk domain (gamma and white/red/green/blue xy, scaled by 100000).
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(crate) struct PngColor{pub gamma:u32,pub chromaticities:[u32;8]}
impl PngColor{
    pub(crate) fn chunks(&self)->([u8;4],[u8;32]){
        let mut chrm=[0u8;32];
        for(i,v)in self.chromaticities.iter().enumerate(){chrm[i*4..i*4+4].copy_from_slice(&v.to_be_bytes());}
        (self.gamma.to_be_bytes(),chrm)
    }
    pub(crate) fn digest(&self)->String{
        let(g,c)=self.chunks();let mut hash=Sha256::new();hash.update(g);hash.update(c);format!("{:x}",hash.finalize())
    }
    pub(crate) fn descriptor(&self)->Value{
        json!({"schema":"asterion.original-png-color/1","gamma":self.gamma,"chromaticities":self.chromaticities,"sha256":self.digest()})
    }
    pub(crate) fn from_descriptor(v:&Value)->Result<Self>{
        if v["schema"]!="asterion.original-png-color/1"{return Err("E_TYPE: actual original PNG color descriptor".into());}
        let gamma=u32::try_from(v["gamma"].as_u64().ok_or("E_TYPE: original PNG gamma")?)?;
        let rows=v["chromaticities"].as_array().filter(|v|v.len()==8).ok_or("E_TYPE: original PNG chromaticity coordinates")?;
        let mut chromaticities=[0;8];for(i,v)in rows.iter().enumerate(){chromaticities[i]=u32::try_from(v.as_u64().ok_or("E_TYPE: original PNG chromaticity")?)?;}
        let result=Self{gamma,chromaticities};
        if v["sha256"]!=result.digest(){return Err("E_INTEGRITY: original PNG color descriptor digest".into());}
        Ok(result)
    }
}
/// Only a complete gAMA+cHRM pair with no overriding ICC/sRGB authority
/// establishes this color domain. The full native decode verifies the
/// actual CRC, chunk order, terminal extent and immutable original digest.
pub(crate) fn read_png_color(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Option<PngColor>>{
    let mut sig=[0u8;8];read(source,0,&mut sig,b,c)?;
    if &sig!=b"\x89PNG\r\n\x1a\n"{return Err("E_TYPE: actual PNG signature".into());}
    let mut at=8;let mut gamma=None;let mut chromaticities=None;
    while at<source.len(){
        let mut header=[0u8;8];read(source,at,&mut header,b,c)?;
        let n=usize::try_from(u32::from_be_bytes(header[..4].try_into()?))?;
        let start=add(at,8)?;let next=add(add(start,n)?,4)?;
        if next>source.len(){return Err("E_TRUNCATED: original PNG color chunk".into());}
        match &header[4..]{
            b"iCCP"|b"sRGB"=>return Ok(None),
            b"IEND"=>break,
            b"eXIf"=>{
                let(_,intent,_,_)=super::png_conditioning::exif_presentation_details(source,start,n,b,c)?;
                if intent.is_some(){return Ok(None);}
            },
            b"gAMA"=>{if n!=4||gamma.is_some(){return Err("E_TYPE: unique original gamma".into());}
                let mut raw=[0;4];read(source,start,&mut raw,b,c)?;gamma=Some(u32::from_be_bytes(raw));},
            b"cHRM"=>{if n!=32||chromaticities.is_some(){return Err("E_TYPE: unique original chromaticities".into());}
                let mut raw=[0;32];read(source,start,&mut raw,b,c)?;let mut v=[0;8];
                for(i,w)in raw.chunks_exact(4).enumerate(){v[i]=u32::from_be_bytes(w.try_into()?);}chromaticities=Some(v);},
            _=>{}
        }
        at=next;
    }
    Ok(gamma.zip(chromaticities).map(|(gamma,chromaticities)|PngColor{gamma,chromaticities}))
}
type Mat=[[f64;3];3];
fn apply(m:Mat,v:[f64;3])->[f64;3]{m.map(|r|r[0]*v[0]+r[1]*v[1]+r[2]*v[2])}
fn multiply(a:Mat,b:Mat)->Mat{std::array::from_fn(|i|std::array::from_fn(|j|(0..3).map(|k|a[i][k]*b[k][j]).sum()))}
fn diagonal(v:[f64;3])->Mat{std::array::from_fn(|i|std::array::from_fn(|j|if i==j{v[i]}else{0.}))}
fn inverse(m:Mat)->Result<Mat>{
    let [[a,b,c],[d,e,f],[g,h,i]]=m;
    let adj=[[e*i-f*h,c*h-b*i,b*f-c*e],[f*g-d*i,a*i-c*g,c*d-a*f],[d*h-e*g,b*g-a*h,a*e-b*d]];
    let det=a*adj[0][0]+b*adj[1][0]+c*adj[2][0];
    if !det.is_finite()||det.abs()<1e-12{return Err("E_NUMERIC: nonsingular original PNG color primaries required".into());}
    let result=adj.map(|r|r.map(|v|v/det));
    let norm=|a:Mat|a.iter().map(|r|r.iter().map(|v|v.abs()).sum::<f64>()).fold(0.,f64::max);
    if norm(m)*norm(result)>1e8||result.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: ill-conditioned original PNG color primaries".into());}
    Ok(result)
}
const SRGB_CHRM:[u32;8]=[31270,32900,64000,33000,30000,60000,15000,6000];
fn color_matrix(c:[u32;8])->Result<(Mat,[f64;3])>{
    let xyz=|x:u32,y:u32|->Result<[f64;3]>{
        if y==0||x.checked_add(y).is_none_or(|v|v>100000){return Err("E_RANGE: original PNG chromaticity simplex".into());}
        Ok([f64::from(x)/f64::from(y),1.,f64::from(100000-x-y)/f64::from(y)])
    };
    let w=xyz(c[0],c[1])?;let r=xyz(c[2],c[3])?;let g=xyz(c[4],c[5])?;let b=xyz(c[6],c[7])?;
    let primaries=std::array::from_fn(|i|[r[i],g[i],b[i]]);let scale=apply(inverse(primaries)?,w);
    if scale.iter().any(|v|!v.is_finite()||*v<=0.){return Err("E_RANGE: original white outside admitted RGB primaries".into());}
    Ok((multiply(primaries,diagonal(scale)),w))
}
pub(crate) enum ColorTransform{
    Icc{to_linear:Box<TransformF64BitExecutor>,from_linear:Box<TransformF64BitExecutor>},
    Png{to_linear:Mat,from_linear:Mat,gamma:f64},
}
impl ColorTransform{
    pub(crate) fn new(raw:&[u8])->Result<Self>{
        validate(raw)?;
        let source=ColorProfile::new_from_slice_with_options(raw,ParsingOptions{
            max_profile_size:MAX_PROFILE+1,max_allowed_clut_size:MAX_PROFILE/2,max_allowed_trc_size:16384
        }).map_err(|e|format!("E_TYPE: actual ICC source profile: {e}"))?;
        if source.color_space!=DataColorSpace::Rgb{return Err("E_CAPABILITY: actual RGB ICC profile".into());}
        let mut linear=ColorProfile::new_srgb();
        linear.red_trc=Some(moxcms::curve_from_gamma(1.));
        linear.green_trc=linear.red_trc.clone();linear.blue_trc=linear.red_trc.clone();
        linear.cicp=None;
        let options=TransformOptions{rendering_intent:RenderingIntent::RelativeColorimetric,
            allow_use_cicp_transfer:false,prefer_fixed_point:false,allow_extended_range_rgb_xyz:true,..Default::default()};
        let to_linear=source.create_transform_f64(Layout::Rgb,&linear,Layout::Rgb,options)
            .map_err(|e|format!("E_CAPABILITY: actual ICC source-to-linear transform: {e}"))?;
        let from_linear=linear.create_transform_f64(Layout::Rgb,&source,Layout::Rgb,options)
            .map_err(|e|format!("E_CAPABILITY: actual ICC linear-to-source transform: {e}"))?;
        Ok(Self::Icc{to_linear,from_linear})
    }
    fn transform(executor:&TransformF64BitExecutor,input:[f64;3])->Result<[f64;3]>{
        if input.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite actual color input".into());}
        let mut result=[0.;3];executor.transform(&input,&mut result).map_err(|e|format!("E_NUMERIC: actual ICC transform: {e}"))?;
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite actual ICC transform output".into());}Ok(result)
    }
    pub(crate) fn new_png(color:PngColor)->Result<Self>{
        let gamma=f64::from(color.gamma)/100000.;
        if !(0.01..=10.).contains(&gamma){return Err("E_RANGE: admitted original PNG transfer exponent".into());}
        let(src,white)=color_matrix(color.chromaticities)?;let(dst,d65)=color_matrix(SRGB_CHRM)?;
        // Relative-colorimetric Bradford adaptation between the actual
        // encoded white and the working linear-sRGB white.
        let bradford=[[0.8951,0.2664,-0.1614],[-0.7502,1.7135,0.0367],[0.0389,-0.0685,1.0296]];
        let from=apply(bradford,white);let to=apply(bradford,d65);
        if from.iter().chain(to.iter()).any(|v|!v.is_finite()||*v<=1e-8){return Err("E_NUMERIC: valid source chromatic adaptation".into());}
        let ratios=std::array::from_fn(|i|to[i]/from[i]);
        let adapt=multiply(multiply(inverse(bradford)?,diagonal(ratios)),bradford);
        let to_linear=multiply(multiply(inverse(dst)?,adapt),src);let from_linear=inverse(to_linear)?;
        Ok(Self::Png{to_linear,from_linear,gamma})
    }
    pub(crate) fn is_png(&self)->bool{matches!(self,Self::Png{..})}
    pub(crate) fn linear(&self,input:[f64;3])->Result<[f64;3]>{
        if input.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite original color input".into());}
        let result=match self{Self::Icc{to_linear,..}=>return Self::transform(&**to_linear,input),
            Self::Png{to_linear,gamma,..}=>apply(*to_linear,input.map(|v|libm::pow(v.clamp(0.,1.),1. / *gamma)))};
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original PNG color transform".into());}Ok(result)
    }
    pub(crate) fn source(&self,input:[f64;3])->Result<[f64;3]>{
        if input.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite original color input".into());}
        let result=match self{Self::Icc{from_linear,..}=>return Self::transform(&**from_linear,input),
            Self::Png{from_linear,gamma,..}=>apply(*from_linear,input).map(|v|libm::pow(v.clamp(0.,1.),*gamma))};
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original PNG inverse color transform".into());}Ok(result)
    }
}
pub(crate) fn srgb(value:f64)->f64{
    let value=value.clamp(0.,1.);if value<=0.0031308{12.92*value}else{1.055*libm::pow(value,1./2.4)-0.055}
}
pub(crate) fn linear_srgb(value:f64)->f64{
    if value<=0.04045{value/12.92}else{libm::pow((value+0.055)/1.055,2.4)}
}
pub(crate) fn descriptor(raw:&[u8])->Value{
    json!({"schema":"asterion.original-rgb-icc/1","sha256":format!("{:x}",Sha256::digest(raw)),
        "bytes":raw,"renderingIntent":"relative-colorimetric","conditioningSpace":"sRGB",
        "blendSpace":"extended-linear-sRGB"})
}
pub(crate) fn descriptor_bytes(value:&Value)->Result<Vec<u8>>{
    if value["schema"]!="asterion.original-rgb-icc/1"||value["renderingIntent"]!="relative-colorimetric"||
        value["conditioningSpace"]!="sRGB"||value["blendSpace"]!="extended-linear-sRGB"{
        return Err("E_TYPE: actual original ICC descriptor".into());}
    let bytes=value["bytes"].as_array().filter(|v|v.len()<=MAX_PROFILE).ok_or("E_LIMIT: bounded original ICC bytes")?;
    let mut raw=Vec::new();raw.try_reserve_exact(bytes.len())?;
    for v in bytes{raw.push(u8::try_from(v.as_u64().ok_or("E_TYPE: actual ICC profile byte")?)?);}
    validate(&raw)?;
    if value["sha256"]!=format!("{:x}",Sha256::digest(&raw)){return Err("E_INTEGRITY: original ICC descriptor digest".into());}Ok(raw)
}
pub(crate) fn png_chunk_data(raw:&[u8])->Result<Vec<u8>>{
    validate(raw)?;
    let mut out=b"Asterion source ICC\0\0".to_vec();
    let mut compressed=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::fast());
    compressed.write_all(raw)?;out.extend_from_slice(&compressed.finish()?);Ok(out)
}


/// Ordinary acquisition uses the exact same conventional source-profile
/// projection as resource-backed production. Profile and transform workspace
/// are released before returning the requested bounded output.
pub(crate) fn condition_slice(raw:&[u8],codec:&str,maximum:usize,window:Option<[u32;4]>,output:[u32;2],
    b:&mut Budget,c:&AtomicBool)->Result<(image::RgbaImage,(u32,u32),[u32;4],String,Option<String>,Option<String>)>{
    let before=b.live_bytes;
    let result=(||->Result<_>{
        let mut source=super::SliceSource(raw);
        let profile=read_profile(&mut source,codec,b,c)?;
        let png_color=if codec=="png"&&profile.is_none(){read_png_color(&mut source,b,c)?}else{None};
        let transform=if let Some(raw)=&profile{
            b.reserve(PROFILE_WORKSPACE)?;
            b.charge(u64::try_from(raw.len())?.checked_mul(64).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: actual ICC initialization")?,c)?;
            Some(ColorTransform::new(raw)?)
        }else if let Some(color)=png_color{b.charge(4096,c)?;Some(ColorTransform::new_png(color)?)}else{None};
        let profile_digest=profile.as_ref().map(|raw|format!("{:x}",Sha256::digest(raw)));
        let(image,extent,selected,digest)=match codec{
            "png"=>super::decode_png_managed_projection(&mut source,maximum,window,output,None,transform.as_ref(),true,b,c)?,
            "jpeg"=>super::decode_jpeg_managed_projection(&mut source,maximum,window,output,None,transform.as_ref(),true,b,c)?,
            "webp"=>super::decode_webp_managed_projection(&mut source,maximum,window,output,None,transform.as_ref(),true,b,c)?,
            "gif"=>super::decode_gif_projection(&mut source,maximum,window,output,None,b,c)?,
            "bmp"=>super::decode_bmp_managed_projection(&mut source,maximum,window,output,None,transform.as_ref(),true,b,c)?,
            "tiff"=>super::decode_tiff_projection(&mut source,maximum,window,output,None,transform.as_ref(),true,b,c)?,
            _=>return Err("E_TYPE: actual original still-image codec".into())
        };
        Ok((image,extent,selected,digest,profile_digest,png_color.map(|v|v.digest())))
    })();
    let retained=if result.is_ok(){u64::from(output[0]).checked_mul(u64::from(output[1])).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: managed image output bytes")?}else{0};
    b.release(b.live_bytes.checked_sub(before).and_then(|v|v.checked_sub(retained)).ok_or("E_INVARIANT: managed source projection memory")?);
    result
}

#[cfg(test)]
mod future_png_color_tests{
    use super::*;
    #[test]
    fn actual_png_gamma_primaries_round_trip_and_reject_degenerate_profiles()->Result<()>{
        let color=PngColor{gamma:50000,chromaticities:[31270,32900,68000,32000,26500,69000,15000,6000]};
        assert_eq!(PngColor::from_descriptor(&color.descriptor())?,color);
        let transform=ColorTransform::new_png(color)?;
        for source in [[0.,0.,0.],[1.,1.,1.],[0.2,0.5,0.8],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]{
            let returned=transform.source(transform.linear(source)?)?;
            for k in 0..3{assert!((returned[k]-source[k]).abs()<1e-6);}
        }
        let srgb_primaries=ColorTransform::new_png(PngColor{gamma:50000,chromaticities:SRGB_CHRM})?;
        let linear=srgb_primaries.linear([0.25,0.5,0.75])?;
        assert!((linear[1]-0.25).abs()<1e-12);
        let mut bad=color;bad.chromaticities[4]=bad.chromaticities[2];bad.chromaticities[5]=bad.chromaticities[3];
        assert!(ColorTransform::new_png(bad).is_err());
        let mut forged=color.descriptor();forged["gamma"]=json!(90000);
        assert!(PngColor::from_descriptor(&forged).is_err());
        Ok(())
    }
}
