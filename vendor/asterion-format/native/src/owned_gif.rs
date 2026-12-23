//! Bounded conventional GIF89a encoding of actual RGBA frames.
//!
//! The file declares every permitted palette, alpha and clock approximation.
//! The encoder retains actual input/encoded schedules and measured changes;
//! encoding is never a source-pixel or temporal-quality acceptance receipt.
//! Format: https://www.w3.org/Graphics/GIF/spec-gif89a.txt, sections 18--23, F.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::{collections::BTreeMap, sync::atomic::AtomicBool};

const BINS: usize = 32768;
const TABLE_BYTES: u64 = 4096 * 64;

fn gcd(mut a:u128,mut b:u128)->u128{while b!=0{let r=a%b;a=b;b=r;}a}
fn ratio(value:&Value,positive:bool)->Result<(u128,u128)>{
    let n=u128::from(value["numerator"].as_u64().ok_or("E_TYPE: GIF rational numerator")?);
    let d=u128::from(value["denominator"].as_u64().filter(|d|*d>0).ok_or("E_TYPE: GIF rational denominator")?);
    if positive&&n==0{return Err("E_RANGE: positive GIF frame duration".into());}
    let g=gcd(n,d);Ok((n/g,d/g))
}
fn add(left:(u128,u128),right:(u128,u128))->Result<(u128,u128)>{
    let g=gcd(left.1,right.1);let l=right.1/g;let r=left.1/g;
    let n=left.0.checked_mul(l).and_then(|a|right.0.checked_mul(r).and_then(|b|a.checked_add(b))).ok_or("E_RANGE: exact GIF cumulative clock")?;
    let d=left.1.checked_mul(l).ok_or("E_RANGE: exact GIF cumulative clock denominator")?;let g=gcd(n,d);Ok((n/g,d/g))
}
fn round_even(n:u128,d:u128)->Result<u128>{
    let q=n/d;let r=n%d;let up=r>d-r||(r==d-r&&q&1==1);
    q.checked_add(u128::from(up)).ok_or_else(||"E_RANGE: GIF rounded clock".into())
}
fn schedule(durations:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u16>,Value)>{
    let input=durations.as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: complete GIF frame clock")?;
    let mode=policy["mode"].as_str().ok_or("E_TYPE: explicit GIF timing mode")?;
    if !matches!(mode,"exact"|"cumulative-round"){return Err("E_TYPE: actual GIF timing policy".into());}
    let allowance=if mode=="exact"{(0,1)}else{ratio(&policy["maximumBoundaryError"],false)?};
    let mut time=(0u128,1u128);let mut previous=0u128;let mut ticks=Vec::with_capacity(input.len());
    let mut boundaries=Vec::with_capacity(input.len());let mut changed=false;
    b.reserve(u64::try_from(input.len().checked_mul(4096).ok_or("E_LIMIT: GIF schedule metadata")?)?)?;
    for duration in input{
        b.charge(256,c)?;time=add(time,ratio(duration,true)?)?;
        let scaled=time.0.checked_mul(100).ok_or("E_RANGE: GIF centisecond clock")?;
        let current=if mode=="exact"{
            if scaled%time.1!=0{return Err("E_RANGE: GIF cannot exactly represent the requested frame schedule".into());}scaled/time.1
        }else{round_even(scaled,time.1)?};
        let encoded=current.checked_mul(time.1).ok_or("E_RANGE: GIF timing error")?;
        let difference=encoded.abs_diff(scaled);
        let left=difference.checked_mul(allowance.1).ok_or("E_RANGE: GIF timing error comparison")?;
        let right=allowance.0.checked_mul(time.1).and_then(|v|v.checked_mul(100)).ok_or("E_RANGE: GIF admitted clock error")?;
        if left>right{return Err("E_PREDICATE: GIF clock exceeds the file-owned boundary error".into());}
        let delay=current.checked_sub(previous).filter(|n|*n>0&&*n<=u128::from(u16::MAX)).ok_or("E_RANGE: positive representable GIF frame delay")?;
        ticks.push(delay as u16);changed|=difference!=0;previous=current;
        boundaries.push(json!({"encodedCentiseconds":u64::try_from(current)?,"exact":difference==0,
            "absoluteErrorSeconds":(difference as f64)/(time.1 as f64)/100.0}));
    }
    Ok((ticks,json!({"inputDurations":durations,"encodedBoundaries":boundaries,"units":"centiseconds",
        "policy":policy,"changed":changed,"frameCountPreserved":true,"endpointDuplicated":false})))
}

#[derive(Clone,Copy)]
enum Alpha { Binary, Threshold(u8), Matte([u8;3]) }
impl Alpha {
    fn parse(value:&Value)->Result<Self>{match value["mode"].as_str(){
        Some("binary")=>Ok(Self::Binary),
        Some("threshold")=>Ok(Self::Threshold(u8::try_from(value["threshold"].as_u64().filter(|n|*n>0&&*n<=255).ok_or("E_TYPE: actual GIF alpha threshold")?)?)),
        Some("matte")=>{let colors=value["color"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: GIF RGB matte")?;
            Ok(Self::Matte([u8::try_from(colors[0].as_u64().ok_or("E_TYPE: GIF matte octet")?)?,
                u8::try_from(colors[1].as_u64().ok_or("E_TYPE: GIF matte octet")?)?,u8::try_from(colors[2].as_u64().ok_or("E_TYPE: GIF matte octet")?)?]))},
        _=>Err("E_TYPE: explicitly owned GIF alpha policy".into())}}
    fn apply(self,p:&[u8])->Result<Option<[u8;3]>>{match self{
        Self::Binary=>{if p[3]!=0&&p[3]!=255{return Err("E_RANGE: GIF binary alpha cannot preserve a partial-alpha pixel".into());}
            Ok(if p[3]==0{None}else{Some([p[0],p[1],p[2]])})},
        Self::Threshold(threshold)=>Ok(if p[3]<threshold{None}else{Some([p[0],p[1],p[2]])}),
        Self::Matte(matte)=>{let mut result=[0u8;3];for axis in 0..3{
            result[axis]=u8::try_from(round_even(u128::from(p[axis])*u128::from(p[3])+u128::from(matte[axis])*u128::from(255-p[3]),255)?)?;
        }Ok(Some(result))}
    }}
}

#[derive(Clone,Default)]
struct Bin { count:u64, sums:[u64;3] }
fn bin(color:[u8;3])->usize{(usize::from(color[0]>>3)<<10)|(usize::from(color[1]>>3)<<5)|usize::from(color[2]>>3)}
fn mean(value:&Bin)->[u8;3]{value.sums.map(|sum|((u128::from(sum)+u128::from(value.count/2))/u128::from(value.count))as u8)}
fn extent(indices:&[usize],histogram:&[Bin])->(u8,usize){
    let mut low=[255u8;3];let mut high=[0u8;3];
    for &index in indices{let color=mean(&histogram[index]);for axis in 0..3{low[axis]=low[axis].min(color[axis]);high[axis]=high[axis].max(color[axis]);}}
    (0..3).map(|axis|(high[axis]-low[axis],axis)).max_by_key(|(spread,axis)|(*spread,3usize-*axis)).unwrap_or((0,0))
}
fn palette(frames:&[Vec<u8>],alpha:Alpha,maximum:usize,mode:&str,b:&mut Budget,c:&AtomicBool)->Result<(Vec<[u8;3]>,bool,bool)>{
    if !(2..=256).contains(&maximum)||!matches!(mode,"exact"|"median-cut"){return Err("E_TYPE: actual GIF palette policy".into());}
    let scratch=(BINS as u64)*64+256*256;b.reserve(scratch)?;
    b.charge((BINS as u64)*4,c)?;
    let mut histogram=vec![Bin::default();BINS];let mut exact=BTreeMap::<[u8;3],u64>::new();let mut overflow=false;let mut transparent=false;
    for frame in frames{for chunk in frame.chunks(4*4096){b.charge((chunk.len()/4)as u64*64,c)?;for p in chunk.chunks_exact(4){
        if let Some(color)=alpha.apply(p)?{
            let entry=&mut histogram[bin(color)];entry.count=entry.count.checked_add(1).ok_or("E_LIMIT: GIF histogram count")?;
            for axis in 0..3{entry.sums[axis]=entry.sums[axis].checked_add(u64::from(color[axis])).ok_or("E_LIMIT: GIF histogram sum")?;}
            if !overflow{*exact.entry(color).or_default()+=1;if exact.len()>maximum{overflow=true;exact.clear();}}
        }else{transparent=true;}
    }}}
    let capacity=maximum-usize::from(transparent);
    let mut result=if transparent{vec![[0,0,0]]}else{Vec::new()};
    let approximate=overflow||exact.len()>capacity;
    if approximate{
        if mode=="exact"{return Err("E_RANGE: GIF palette cannot preserve every supplied color".into());}
        let active=histogram.iter().enumerate().filter(|(_,bin)|bin.count>0).map(|(index,_)|index).collect::<Vec<_>>();
        let mut groups=vec![active];
        while groups.len()<capacity{
            b.charge((BINS*16+groups.len()*8)as u64,c)?;
            let candidate=groups.iter().enumerate().filter(|(_,g)|g.len()>1).map(|(index,g)|{
                let(spread,axis)=extent(g,&histogram);let population=g.iter().map(|&i|u128::from(histogram[i].count)).sum::<u128>();
                (population*u128::from(spread),index,axis)
            }).max_by(|a,b|a.0.cmp(&b.0).then_with(||b.1.cmp(&a.1)));
            let Some((_,index,axis))=candidate else{break;};
            let mut group=groups.remove(index);
            let sorting=(group.len()as u64).checked_mul(u64::from(usize::BITS-group.len().leading_zeros())+1).ok_or("E_LIMIT: GIF palette sorting work")?;
            b.charge(sorting.checked_mul(32).ok_or("E_LIMIT: GIF palette comparison work")?,c)?;group.sort_unstable_by_key(|&i|(mean(&histogram[i])[axis],i));
            let population=group.iter().map(|&i|u128::from(histogram[i].count)).sum::<u128>();
            let mut sum=0u128;let mut cut=1usize;for(position,&i)in group.iter().enumerate().take(group.len()-1){
                sum+=u128::from(histogram[i].count);cut=position+1;if sum*2>=population{break;}
            }
            let right=group.split_off(cut);groups.insert(index,group);groups.insert(index+1,right);
        }
        for group in groups{let mut count=0u128;let mut sums=[0u128;3];for i in group{count+=u128::from(histogram[i].count);for axis in 0..3{sums[axis]+=u128::from(histogram[i].sums[axis]);}}
            if count>0{result.push(sums.map(|sum|((sum+count/2)/count)as u8));}
        }
    }else{result.extend(exact.keys().copied());}
    if result.is_empty(){result.push([0,0,0]);}
    b.release(scratch);Ok((result,transparent,approximate))
}

struct Bits { bytes:Vec<u8>, pending:u32, width:u8, maximum:usize }
impl Bits {
    fn code(&mut self,code:u16,width:u8)->Result<()>{
        self.pending|=u32::from(code)<<self.width;self.width+=width;
        while self.width>=8{if self.bytes.len()>=self.maximum{return Err("E_LIMIT: bounded GIF LZW output".into());}
            self.bytes.push(self.pending as u8);self.pending>>=8;self.width-=8;}
        Ok(())
    }
    fn finish(mut self)->Result<Vec<u8>>{if self.width>0{if self.bytes.len()>=self.maximum{return Err("E_LIMIT: bounded GIF final code".into());}self.bytes.push(self.pending as u8);}Ok(self.bytes)}
}
fn lzw(indices:&[u8],minimum:u8,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let maximum=indices.len().checked_mul(2).and_then(|n|n.checked_add(32)).ok_or("E_LIMIT: GIF LZW capacity")?;
    b.reserve(TABLE_BYTES+maximum as u64)?;
    let clear=1u16<<minimum;let stop=clear+1;let mut next=stop+1;let mut width=minimum+1;
    let mut table=BTreeMap::<(u16,u8),u16>::new();let mut bits=Bits{bytes:Vec::with_capacity(maximum),pending:0,width:0,maximum};
    bits.code(clear,width)?;let mut prefix=u16::from(*indices.first().ok_or("E_TYPE: nonempty GIF raster")?);
    for (index,&byte) in indices[1..].iter().enumerate(){if index%4096==0{b.charge((indices.len()-1-index).min(4096)as u64*64,c)?;}
        if let Some(&code)=table.get(&(prefix,byte)){prefix=code;continue;}
        bits.code(prefix,width)?;
        if next<4096{table.insert((prefix,byte),next);next+=1;
            // Encoder insertion is one phrase ahead of decoder insertion.
            if next>(1u16<<width)&&width<12{width+=1;}
        }else{bits.code(clear,width)?;table.clear();next=stop+1;width=minimum+1;}
        prefix=u16::from(byte);
    }
    bits.code(prefix,width)?;
    // The decoder inserts its final phrase before reading the end code.
    if next==(1u16<<width)&&width<12{width+=1;}
    bits.code(stop,width)?;let bytes=bits.finish()?;b.release(TABLE_BYTES+maximum as u64-bytes.len()as u64);Ok(bytes)
}

pub(crate) fn encode(frames:&[Vec<u8>],width:usize,height:usize,durations:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let pixels=width.checked_mul(height).filter(|n|*n>0).ok_or("E_TYPE: positive GIF canvas")?;
    let(w,h)=(u16::try_from(width).map_err(|_|"E_RANGE: GIF canvas width")?,u16::try_from(height).map_err(|_|"E_RANGE: GIF canvas height")?);
    let byte_count=pixels.checked_mul(4).ok_or("E_LIMIT: GIF pixel extent")?;
    if frames.is_empty()||frames.iter().any(|frame|frame.len()!=byte_count){return Err("E_TYPE: actual GIF frame extents".into());}
    let policy=&program["gifPolicy"];if policy["schema"]!="asterion.gif-export/1"{return Err("E_TYPE: explicit owned GIF export policy".into());}
    let maximum=usize::try_from(policy["maximumColors"].as_u64().ok_or("E_TYPE: GIF palette bound")?)?;
    let color_limit=policy["maximumSquaredColorError"].as_u64().filter(|n|*n<=3*255*255).ok_or("E_TYPE: owned GIF color-error limit")?;
    let alpha=Alpha::parse(&policy["alpha"])?;
    let(ticks,timing)=schedule(durations,&policy["timing"],b,c)?;
    if ticks.len()!=frames.len(){return Err("E_TYPE: GIF timing/frame correspondence".into());}
    let(colors,transparent,approximate)=palette(frames,alpha,maximum,policy["palette"].as_str().ok_or("E_TYPE: GIF palette mode")?,b,c)?;
    let table_size=colors.len().max(2).next_power_of_two();let color_bits=(usize::BITS-table_size.leading_zeros()-1)as u8;let minimum=color_bits.max(2);
    let bound=pixels.checked_mul(2).and_then(|n|n.checked_add(96)).and_then(|n|n.checked_mul(frames.len())).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: GIF output extent")?;
    // Includes output byte-array materialization in the generic native tree.
    b.reserve((bound as u64).checked_mul(64).and_then(|n|n.checked_add(pixels as u64)).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained GIF output tree")?)?;
    let mut output=Vec::with_capacity(bound);output.extend_from_slice(b"GIF89a");output.extend_from_slice(&w.to_le_bytes());output.extend_from_slice(&h.to_le_bytes());
    output.extend_from_slice(&[0x80|0x70|(color_bits-1),0,0]);
    for index in 0..table_size{output.extend_from_slice(colors.get(index).unwrap_or(&[0,0,0]));}
    let plays=program["plays"].as_u64().unwrap_or(0);
    let repeats=if plays==0{Some(0u16)}else if plays==1{None}else{Some(u16::try_from(plays-1).map_err(|_|"E_RANGE: GIF playback count")?)};
    if let Some(repeats)=repeats{output.extend_from_slice(b"\x21\xff\x0bNETSCAPE2.0\x03\x01");output.extend_from_slice(&repeats.to_le_bytes());output.push(0);}
    let mut errors=Vec::with_capacity(frames.len());let first=usize::from(transparent);
    let exact_lookup=colors.iter().enumerate().skip(first).map(|(i,&color)|(color,i as u8)).collect::<BTreeMap<_,_>>();
    for(frame_index,frame)in frames.iter().enumerate(){
        let mut indices=Vec::with_capacity(pixels);let mut maximum_error=0u64;let mut total_error=0u128;let mut changed=0u64;let mut alpha_changed=0u64;let mut opaque=0u64;
        for chunk in frame.chunks(4*1024){b.charge((chunk.len()/4)as u64*(colors.len()as u64*16+64),c)?;for pixel in chunk.chunks_exact(4){
            let color=alpha.apply(pixel)?;let new_alpha=if color.is_some(){255}else{0};if pixel[3]!=new_alpha{alpha_changed+=1;}
            let Some(color)=color else{indices.push(0);continue;};opaque+=1;
            let(index,error)=if let Some(&index)=exact_lookup.get(&color){(index,0)}else{
                colors.iter().enumerate().skip(first).map(|(i,c)|{
                    let error=(0..3).map(|axis|{let delta=i32::from(color[axis])-i32::from(c[axis]);(delta*delta)as u64}).sum::<u64>();(i as u8,error)
                }).min_by_key(|&(i,error)|(error,i)).ok_or("E_INTEGRITY: GIF has no opaque palette entry")?
            };
            if error>color_limit{return Err("E_PREDICATE: GIF palette exceeds the owned color-error limit".into());}
            maximum_error=maximum_error.max(error);total_error+=u128::from(error);changed+=u64::from(error!=0);indices.push(index);
        }}
        let compressed=lzw(&indices,minimum,b,c)?;
        let frame_bytes=compressed.len().checked_add(compressed.len().div_ceil(255)).and_then(|n|n.checked_add(20)).ok_or("E_LIMIT: GIF frame block extent")?;
        if output.len().checked_add(frame_bytes).is_none_or(|n|n>=bound){return Err("E_LIMIT: GIF frame exceeds its precharged output capacity".into());}
        output.extend_from_slice(&[0x21,0xf9,4,if transparent{9}else{4}]);output.extend_from_slice(&ticks[frame_index].to_le_bytes());output.extend_from_slice(&[0,0]);
        output.extend_from_slice(&[0x2c,0,0,0,0]);output.extend_from_slice(&w.to_le_bytes());output.extend_from_slice(&h.to_le_bytes());output.extend_from_slice(&[0,minimum]);
        for block in compressed.chunks(255){output.push(block.len()as u8);output.extend_from_slice(block);}output.push(0);
        b.release(compressed.len()as u64);
        if output.len()>bound{return Err("E_LIMIT: actual GIF output exceeds its precharged capacity".into());}
        errors.push(json!({"frame":frame_index,"colorChangedPixels":changed,"alphaChangedPixels":alpha_changed,
            "maximumSquaredColorError":maximum_error,"meanSquaredColorError":if opaque==0{0.0}else{(total_error as f64)/(opaque as f64)},
            "colorErrorScope":"after-the-explicit-alpha-policy; encoded-RGB-code-values"}));
    }
    output.push(0x3b);
    let metadata=json!({"schema":"asterion.gif-encoding/1","width":width,"height":height,"frameCount":frames.len(),
        "palette":colors,"globalPalette":true,"paletteApproximation":approximate,"alphaPolicy":policy["alpha"],
        "frameChanges":errors,"timing":timing,"encodedDurations":ticks.iter().map(|v|json!({"numerator":v,"denominator":100})).collect::<Vec<_>>(),
        "plays":plays,"extensionRepeatCount":repeats,"disposal":if transparent{"restore-transparent-background"}else{"full-frame-replacement"},
        "originalNativeStateUnchanged":true,"independentAppearanceAndClockAcceptance":"required"});
    Ok((output,metadata))
}
