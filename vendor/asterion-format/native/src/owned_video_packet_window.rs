//! Range-backed presentation windows for the admitted PNG movie and VP8
//! packet containers. Metadata and one encoded/decoded picture are bounded
//! independently. Original bytes are authenticated by the calling resource
//! reader, not supplied by an observation or an inferred frame schedule.
use super::*;

pub(super) fn exact<const N:usize>(source:&mut impl ImageByteSource,at:usize,b:&mut Budget,c:&AtomicBool)->Result<[u8;N]>{
    if at.checked_add(N).is_none_or(|end|end>source.len()){return Err("E_TRUNCATED: original video header range".into());}
    b.charge((N as u64).div_ceil(16)+1,c)?;
    let mut out=[0u8;N];source.read_at(at,&mut out)?;Ok(out)
}
fn source_atoms(source:&mut impl ImageByteSource,b:&mut Budget,c:&AtomicBool)->Result<Vec<Atom>>{
    let end=source.len();let mut at=0usize;let mut result=Vec::new();
    while at<end{
        let raw=exact::<8>(source,at,b,c)?;
        let size=u32::from_be_bytes(raw[..4].try_into()?);let kind=raw[4..].try_into()?;
        let(header,length)=if size==1{(16,usize::try_from(u64::from_be_bytes(exact::<8>(source,at+8,b,c)?))?)}
            else if size==0{(8,end-at)}else{(8,size as usize)};
        if length<header||at.checked_add(length).is_none_or(|z|z>end){return Err("E_TRUNCATED: original movie atom extent".into());}
        reserve_items(&mut result,1,b)?;result.push(Atom{kind,start:at+header,end:at+length});at+=length;
    }Ok(result)
}
fn movie(source:&mut impl ImageByteSource,inputs:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    b.reserve(8192)?;
    let top=source_atoms(source,b,c)?;
    let mut moov=top.iter().filter(|a|&a.kind==b"moov");
    let metadata=*moov.next().ok_or("E_TYPE: actual original movie metadata")?;
    if moov.next().is_some()||top.iter().any(|a|&a.kind==b"moof"){return Err("E_CAPABILITY: unique nonfragmented original movie metadata".into());}
    let length=metadata.end-metadata.start;b.reserve(length as u64)?;
    let mut bytes=vec![0u8;length];source.read_at(metadata.start,&mut bytes)?;
    let result=movie_packet_table(&bytes,Atom{kind:*b"moov",start:0,end:length},&top,source.len(),inputs,maximum,b,c);
    drop(bytes);b.release(length as u64);result
}
fn ivf(source:&mut impl ImageByteSource,inputs:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    b.reserve(4096)?;
    if inputs.get("track").is_some_and(|v|!v.is_null()&&v.as_u64()!=Some(0)){return Err("E_NOT_FOUND: IVF has one actual video track".into());}
    let raw=exact::<32>(source,0,b,c)?;
    if &raw[..4]!=b"DKIF"||&raw[8..12]!=b"VP80"||le16(&raw,4)?!=0{return Err("E_CAPABILITY: actual IVF VP8 header/version".into());}
    let header=usize::from(le16(&raw,6)?);
    let rate=le32(&raw,16)?;let scale=le32(&raw,20)?;let declared=le32(&raw,24)? as usize;
    if header<32||header>source.len()||rate==0||scale==0||declared==0||declared>maximum{return Err("E_CLOCK: IVF source header/clock/frame extent".into());}
    let mut at=header;let mut packets=vector(declared,b)?;
    while at<source.len(){
        let raw=exact::<12>(source,at,b,c)?;let size=le32(&raw,0)? as usize;let tick=le64(&raw,4)?;
        at=at.checked_add(12).ok_or("E_LIMIT: IVF packet start")?;
        if size==0||at.checked_add(size).is_none_or(|end|end>source.len())||packets.len()>=declared{return Err("E_TRUNCATED: IVF original packet coverage".into());}
        packets.push(Packet{start:at,size,time:Time::new(i128::from(tick)*i128::from(scale),u128::from(rate))?,duration:Some(Time::new(i128::from(scale),u128::from(rate))?)});
        at+=size;
    }
    if packets.len()!=declared{return Err("E_TRUNCATED: IVF declared source frame count differs".into());}
    Ok((packets,json!({"container":"ivf","codec":"vp8","track":0,"rate":rate,"scale":scale,"sampleExtent":[le16(&raw,12)?,le16(&raw,14)?],"pixelSpace":"coded-square-pixel-raster"})))
}
fn range_vint(source:&mut impl ImageByteSource,start:usize,end:usize,id:bool,b:&mut Budget,c:&AtomicBool)->Result<(u64,usize,bool)>{
    if start>=end||end>source.len(){return Err("E_TRUNCATED: bounded original EBML integer".into());}
    let first=exact::<1>(source,start,b,c)?[0];let length=first.leading_zeros()as usize+1;
    if length>8||id&&length>4||start.checked_add(length).is_none_or(|z|z>end){return Err("E_TYPE: original EBML integer width".into());}
    let mut raw=[0u8;8];source.read_at(start,&mut raw[..length])?;b.charge(length as u64,c)?;
    vint(&raw[..length],0,id)
}
fn range_element(source:&mut impl ImageByteSource,at:usize,end:usize,b:&mut Budget,c:&AtomicBool)->Result<Element>{
    let(id,il,_)=range_vint(source,at,end,true,b,c)?;
    let(size,sl,unknown)=range_vint(source,at.checked_add(il).ok_or("E_LIMIT: EBML header")?,end,false,b,c)?;
    let start=at.checked_add(il).and_then(|v|v.checked_add(sl)).filter(|n|*n<=end).ok_or("E_TRUNCATED: original EBML header")?;
    let stop=if unknown{end}else{start.checked_add(usize::try_from(size)?).filter(|n|*n<=end).ok_or("E_TRUNCATED: original EBML extent")?};
    Ok(Element{id,start,end:stop,unknown})
}
fn range_children(source:&mut impl ImageByteSource,parent:Element,b:&mut Budget,c:&AtomicBool)->Result<Vec<Element>>{
    if parent.start>parent.end||parent.end>source.len(){return Err("E_TRUNCATED: original EBML parent".into());}
    let mut at=parent.start;let mut result=Vec::new();
    while at<parent.end{b.charge(1,c)?;let item=range_element(source,at,parent.end,b,c)?;
        if item.unknown{return Err("E_CAPABILITY: unknown-sized nested EBML element".into());}
        reserve_items(&mut result,1,b)?;result.push(item);at=item.end;
    }Ok(result)
}
fn range_small(source:&mut impl ImageByteSource,item:Element,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let n=item.end.checked_sub(item.start).filter(|n|*n>0&&*n<=8).ok_or("E_TYPE: bounded original EBML scalar")?;
    // Only numeric scalars, document type, and VP8 codec identity use this
    // helper. Their individual allocation is at most eight bytes.
    b.charge(n as u64,c)?;let mut data=vec![0u8;n];source.read_at(item.start,&mut data)?;Ok(data)
}
fn range_uint(source:&mut impl ImageByteSource,item:Element,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    Ok(range_small(source,item,b,c)?.iter().fold(0u64,|value,byte|(value<<8)|u64::from(*byte)))
}

fn range_block(source:&mut impl ImageByteSource,item:Element,cluster:u64,scale:u64,track:u64,duration:Option<Time>,duration_is_block:bool,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Packet>>{
    let(raw_track,length,unknown)=range_vint(source,item.start,item.end,false,b,c)?;if unknown||raw_track==0{return Err("E_TYPE: actual WebM block track".into());}if raw_track!=track{return Ok(Vec::new());}
    if maximum==0{return Err("E_BUDGET: actual selected WebM packet frontier".into());}
    let header_start=item.start.checked_add(length).ok_or("E_LIMIT: WebM block header")?;
    if header_start.checked_add(3).is_none_or(|value|value>item.end){return Err("E_TRUNCATED: WebM block header within element".into());}
    let header=exact::<3>(source,header_start,b,c)?;let relative=i16::from_be_bytes(header[..2].try_into()?);let clock=i128::from(cluster)+i128::from(relative);
    let time=Time::new(clock.checked_mul(i128::from(scale)).ok_or("E_LIMIT: WebM clock")?,1_000_000_000)?;
    let lace=(header[2]>>1)&3;let mut at=header_start+3;
    let mut sizes=Vec::new();
    if lace==0{reserve_items(&mut sizes,1,b)?;sizes.push(item.end-at);}else{let count=usize::from(if at<item.end{exact::<1>(source,at,b,c)?[0]}else{return Err("E_TRUNCATED: WebM lacing".into());})+1;at+=1;if count>maximum{return Err("E_BUDGET: WebM lace extent".into());}reserve_items(&mut sizes,count,b)?;
        match lace{
            1=>{for _ in 0..count-1{let mut size=0usize;loop{b.charge(1,c)?;let byte=if at<item.end{exact::<1>(source,at,b,c)?[0]}else{return Err("E_TRUNCATED: Xiph lace".into());};at+=1;size=size.checked_add(byte as usize).ok_or("E_LIMIT: lace extent")?;if byte!=255{break;}}sizes.push(size);}},
            2=>{let remaining=item.end-at;if remaining%count!=0{return Err("E_TYPE: fixed WebM lace extent".into());}sizes.resize(count,remaining/count);},
            3=>{if count>1{let(first,length,unknown)=range_vint(source,at,item.end,false,b,c)?;if unknown{return Err("E_TYPE: WebM lace size".into());}at+=length;sizes.push(usize::try_from(first)?);}
                for _ in 1..count-1{b.charge(1,c)?;let(value,length,unknown)=range_vint(source,at,item.end,false,b,c)?;if unknown{return Err("E_TYPE: WebM signed lace".into());}at+=length;let bias=(1i128<<(7*length-1))-1;let size=i128::try_from(*sizes.last().ok_or("E_TYPE: WebM lace predecessor")?)?+i128::from(value)-bias;sizes.push(usize::try_from(size)?);}},_=>unreachable!(),}
        if lace!=2{let used=sizes.iter().try_fold(0usize,|sum,value|sum.checked_add(*value).ok_or("E_LIMIT: lace sum"))?;sizes.push((item.end-at).checked_sub(used).ok_or("E_TRUNCATED: final lace size")?);}
    }
    let count=sizes.len();let duration=if count>1{let duration=duration.ok_or("E_CLOCK: laced video needs its actual block/default duration")?;
        Some(if duration_is_block{Time::new(duration.n,duration.d.checked_mul(count as u128).ok_or("E_LIMIT: lace clock")?)?}else{duration})}else{duration};
    let mut packets=vector(count,b)?;let mut position=time;
    for size in sizes{b.charge(1,c)?;if size==0||at.checked_add(size).is_none_or(|value|value>item.end){return Err("E_TRUNCATED: VP8 video packet exceeds actual block".into());}packets.push(Packet{start:at,size,time:position,duration});at+=size;if let Some(delta)=duration{position=position.add(delta)?;}}
    if at!=item.end{return Err("E_TYPE: complete WebM lace coverage".into());}Ok(packets)
}

fn webm(source:&mut impl ImageByteSource,inputs:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    b.reserve(8192)?;
    let length=source.len();let first=range_element(source,0,length,b,c)?;if first.id!=0x1a45dfa3||first.unknown{return Err("E_TYPE: actual WebM EBML header".into());}
    let header=range_children(source,first,b,c)?;let document_type=header.iter().find(|value|value.id==0x4282).copied().ok_or("E_TYPE: actual EBML document type")?;
    let document_type=range_small(source,document_type,b,c)?;if document_type.as_slice()!=b"webm"&&document_type.as_slice()!=b"matroska"{return Err("E_TYPE: actual Matroska/WebM document type".into());}
    let segment=range_element(source,first.end,length,b,c)?;if segment.id!=0x18538067{return Err("E_TYPE: actual WebM segment".into());}
    let mut top=Vec::new();let mut at=segment.start;
    while at<segment.end{b.charge(1,c)?;let mut item=range_element(source,at,segment.end,b,c)?;
        if item.unknown{if item.id!=0x1f43b675{return Err("E_CAPABILITY: unknown-sized non-cluster WebM element".into());}let mut child=item.start;
            while child<segment.end{b.charge(1,c)?;let selected=range_element(source,child,segment.end,b,c)?;if matches!(selected.id,0x1f43b675|0x1549a966|0x1654ae6b|0x1c53bb6b|0x114d9b74|0x1254c367|0x1941a469|0x1043a770){break;}if selected.unknown{return Err("E_TYPE: unknown-sized WebM cluster child".into());}child=selected.end;}item.end=child;}
        reserve_items(&mut top,1,b)?;top.push(item);at=item.end;}
    let info=top.iter().find(|value|value.id==0x1549a966).copied().ok_or("E_CLOCK: actual WebM segment information")?;
    let info=range_children(source,info,b,c)?;let scale=info.iter().find(|value|value.id==0x2ad7b1).map(|value|range_uint(source,*value,b,c)).transpose()?.unwrap_or(1_000_000);
    if scale==0{return Err("E_CLOCK: zero WebM time scale".into());}
    let declared_end=info.iter().find(|value|value.id==0x4489).map(|value|->Result<Time>{let raw=range_small(source,*value,b,c)?;let duration=match raw.len(){4=>f32::from_be_bytes(raw.as_slice().try_into()?)as f64,8=>f64::from_be_bytes(raw.as_slice().try_into()?),_=>return Err("E_TYPE: actual WebM duration float".into())};
        let exact=float_time(duration)?;Time::new(exact.n.checked_mul(i128::from(scale)).ok_or("E_LIMIT: exact WebM duration")?,exact.d.checked_mul(1_000_000_000).ok_or("E_LIMIT: exact WebM duration")?)}).transpose()?;
    let tracks=top.iter().find(|value|value.id==0x1654ae6b).copied().ok_or("E_TYPE: actual WebM tracks")?;let mut video=Vec::new();
    for track in range_children(source,tracks,b,c)?.into_iter().filter(|value|value.id==0xae){let fields=range_children(source,track,b,c)?;
        let kind=fields.iter().find(|value|value.id==0x83).map(|value|range_uint(source,*value,b,c)).transpose()?.ok_or("E_TYPE: WebM track type")?;if kind!=1{continue;}
        let number=fields.iter().find(|value|value.id==0xd7).map(|value|range_uint(source,*value,b,c)).transpose()?.ok_or("E_TYPE: WebM track number")?;
        if let Some(selected)=inputs.get("track").filter(|value|!value.is_null()){if number!=selected.as_u64().ok_or("E_TYPE: actual WebM selected track")?{continue;}}
        let codec=fields.iter().find(|value|value.id==0x86).ok_or("E_TYPE: WebM codec identity")?;let codec=range_small(source,*codec,b,c)?;
        let default=fields.iter().find(|value|value.id==0x23e383).map(|value|range_uint(source,*value,b,c)).transpose()?;
        if fields.iter().any(|value|matches!(value.id,0x6d80|0x23314f)){return Err("E_CAPABILITY: compressed/encrypted or scaled track needs its actual WebM transform".into());}
        let picture=fields.iter().find(|value|value.id==0xe0).copied().ok_or("E_TYPE: actual WebM video metadata")?;
        let picture_fields=range_children(source,picture,b,c)?;
        let pixel_width=picture_fields.iter().find(|field|field.id==0xb0).map(|field|range_uint(source,*field,b,c)).transpose()?.filter(|value|*value>0).ok_or("E_TYPE: actual WebM coded width")?;
        let pixel_height=picture_fields.iter().find(|field|field.id==0xba).map(|field|range_uint(source,*field,b,c)).transpose()?.filter(|value|*value>0).ok_or("E_TYPE: actual WebM coded height")?;
        let mut presentation=serde_json::Map::new();b.reserve(4096)?;
        for field in picture_fields{
            if matches!(field.id,0x7670|0x2eb524|0x2fb523){return Err("E_CAPABILITY: declared WebM projection or color-space transform needs its actual decoder".into());}
            if matches!(field.id,0x54aa|0x54bb|0x54cc|0x54dd|0x54b2|0x53b8|0x53b9)&&range_uint(source,field,b,c)?!=0{return Err("E_CAPABILITY: WebM crop, display units or stereoscopic presentation needs its exact transform".into());}
            if field.id==0x54b0&&range_uint(source,field,b,c)?!=pixel_width||field.id==0x54ba&&range_uint(source,field,b,c)?!=pixel_height{return Err("E_CAPABILITY: authored WebM display scaling needs its exact transform".into());}
            if field.id==0x9a&&!matches!(range_uint(source,field,b,c)?,0|2)||field.id==0x9d&&range_uint(source,field,b,c)?!=0{return Err("E_CAPABILITY: interlaced WebM fields require actual deinterlacing".into());}
            if field.id==0x53c0&&range_uint(source,field,b,c)?!=0{return Err("E_CAPABILITY: WebM alpha plane needs its actual alpha decoder".into());}
            if field.id==0x55b0{for color in range_children(source,field,b,c)?{let value=range_uint(source,color,b,c)?;
                if color.id==0x55b1&&!matches!(value,2|5|6)||color.id==0x55b9&&!matches!(value,0|1)||color.id==0x55b2&&value!=8||matches!(color.id,0x55ba|0x55bb)&&value!=2{
                    return Err("E_CAPABILITY: declared WebM matrix, range, precision, primaries or transfer needs its exact color conversion".into());}
                b.reserve(192)?;presentation.insert(format!("colour:{:x}",color.id),json!(value));
            }}else if matches!(field.id,0xb0|0xba|0x54aa|0x54bb|0x54cc|0x54dd|0x54b0|0x54ba|0x54b2|0x54b3|0x9a|0x9d|0x53b8|0x53b9|0x53c0){b.reserve(192)?;presentation.insert(format!("video:{:x}",field.id),json!(range_uint(source,field,b,c)?));}
        }
        reserve_items(&mut video,1,b)?;b.reserve(u64::try_from(codec.len())?)?;video.push((number,codec.to_vec(),default,pixel_width,pixel_height,Value::Object(presentation)));}
    let(number,codec,default,pixel_width,pixel_height,presentation)=if let Some(id)=inputs.get("track").filter(|value|!value.is_null()){let id=id.as_u64().ok_or("E_TYPE: WebM selected track")?;video.into_iter().find(|value|value.0==id).ok_or("E_NOT_FOUND: actual WebM selected track")?}
        else{if video.len()!=1{return Err("E_AMBIGUOUS: select actual WebM video track".into());}video.remove(0)};
    if codec.as_slice()!=b"V_VP8"{return Err("E_CAPABILITY: actual WebM codec is not the admitted VP8 decoder".into());}
    let mut packets=Vec::new();
    for cluster in top.into_iter().filter(|value|value.id==0x1f43b675){let children=range_children(source,cluster,b,c)?;let clock=children.iter().find(|value|value.id==0xe7).map(|value|range_uint(source,*value,b,c)).transpose()?.ok_or("E_CLOCK: WebM cluster timestamp")?;
        for item in children{let selected=if item.id==0xa3{Some((item,None))}else if item.id==0xa0{let group=range_children(source,item,b,c)?;let selected=group.iter().find(|value|value.id==0xa1).copied().ok_or("E_TYPE: WebM BlockGroup data")?;
            let duration=group.iter().find(|value|value.id==0x9b).map(|value|range_uint(source,*value,b,c)).transpose()?.map(|ticks|->Result<Time>{Time::new(i128::from(ticks).checked_mul(i128::from(scale)).ok_or("E_LIMIT: WebM block duration")?,1_000_000_000)}).transpose()?;Some((selected,duration))}else{None};
            if let Some((selected,duration))=selected{let default=default.map(|value|Time::new(i128::from(value),1_000_000_000)).transpose()?;
                let new=range_block(source,selected,clock,scale,number,duration.or(default),duration.is_some(),maximum.saturating_sub(packets.len()),b,c)?;
                if packets.len().checked_add(new.len()).is_none_or(|n|n>maximum){return Err("E_BUDGET: complete WebM frame extent".into());}reserve_items(&mut packets,new.len(),b)?;let allocation=held(&new)?;packets.extend(new);b.release(allocation);}}
    }
    if packets.is_empty(){return Err("E_TYPE: WebM has no actual selected video packets".into());}
    if let Some(last)=packets.last_mut(){if last.duration.is_none(){if let Some(end)=declared_end{last.duration=Some(end.sub(last.time)?);}}}
    Ok((packets,json!({"container":std::str::from_utf8(&document_type)?,"codec":"vp8","track":number,"timestampScaleNanoseconds":scale,"defaultDurationNanoseconds":default,
        "declaredEnd":declared_end.map(|value|value.value()).transpose()?,"sampleExtent":[pixel_width,pixel_height],"presentation":presentation,
        "presentationTransforms":"validated-identity","pixelSpace":"source-coded-square-pixel-raster-with-explicit-BT601-limited-conditioning"})))
}


fn index(source:&mut impl ImageByteSource,program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Packet>,Value)>{
    let maximum=required(program,"maximumFrames")?;
    let cap=(required(program,"maximumMetadataBytes")?as u64).min(b.max_bytes.saturating_sub(b.live_bytes));
    let before=b.live_bytes;let mut local=Budget::new(cap,b.max_work.saturating_sub(b.work));
    let magic=exact::<4>(source,0,&mut local,c)?;
    let parsed=if &magic==b"DKIF"{ivf(source,inputs,maximum,&mut local,c)}
        else if magic==[0x1a,0x45,0xdf,0xa3]{webm(source,inputs,maximum,&mut local,c)}
        else{movie(source,inputs,maximum,&mut local,c)};
    b.peak_bytes=b.peak_bytes.max(before.checked_add(local.peak_bytes).ok_or("E_LIMIT: original video indexing peak")?);
    b.charge(local.work,c)?;
    let(packets,metadata)=parsed?;
    let retained=held(&packets)?.checked_add(crate::native_program::value_bytes(&metadata,cap,0)?).ok_or("E_LIMIT: original video packet index")?;
    if retained>cap{return Err("E_BUDGET: original video retained metadata".into());}
    b.reserve(retained)?;Ok((packets,metadata))
}
pub(super) fn range_vp8_packet_tag(source:&mut impl ImageByteSource,packet:&Packet,extent:(u32,u32),
    b:&mut Budget,c:&AtomicBool)->Result<(bool,bool)>{
    if packet.size<3||packet.start.checked_add(packet.size).is_none_or(|end|end>source.len()){
        return Err("E_TRUNCATED: original VP8 frame span".into());
    }
    let raw=exact::<3>(source,packet.start,b,c)?;
    if raw[0]&1!=0{return vp8_tag_with_size(&raw,packet.size,extent);}
    if packet.size<10{return Err("E_TRUNCATED: original VP8 keyframe span".into());}
    vp8_tag_with_size(&exact::<10>(source,packet.start,b,c)?,packet.size,extent)
}
pub(super) fn range_vp8_dependencies(source:&mut impl ImageByteSource,packets:&[Packet],selection:&std::ops::Range<usize>,
    extent:(u32,u32),maximum_encoded:usize,b:&mut Budget,c:&AtomicBool)->Result<std::ops::Range<usize>>{
    let mut displayed=0usize;let mut keyframe=None;let mut first=None;let mut last=None;
    for (index,packet) in packets.iter().enumerate(){
        b.charge(128,c)?;
        if packet.size>maximum_encoded{return Err("E_BUDGET: actual original VP8 packet extent".into());}
        let (key,shown)=range_vp8_packet_tag(source,packet,extent,b,c)?;
        if key{keyframe=Some(index);}
        if keyframe.is_none(){return Err("E_MEDIA: original VP8 dependency history needs an initial keyframe".into());}
        if shown{
            if displayed==selection.start{first=keyframe;}
            displayed=displayed.checked_add(1).ok_or("E_LIMIT: actual displayed VP8 packet count")?;
            if displayed==selection.end{last=Some(index+1);}
        }
    }
    match (first,last){(Some(a),Some(z))=>Ok(a..z),_=>Err("E_CLOCK: original VP8 dependency chain does not contain selected displayed interval".into())}
}
fn coordinate(v:&Value)->Result<[usize;4]>{
    let row=v.as_array().filter(|r|r.len()==4).ok_or("E_TYPE: video channel/frame/row/column coordinate")?;
    let mut result=[0usize;4];for(i,x)in row.iter().enumerate(){result[i]=usize::try_from(x.as_u64().ok_or("E_TYPE: integer video coordinate")?)?;}Ok(result)
}
// Use the original K06 semantic observer, with codec frames passed to
// exactly the same region/marker/texture visitor as the portable-byte route.
fn observe_motion_original(q:&Value,source:&mut impl ImageByteSource,sha:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if q["expectedSourceSha256"].as_str()!=Some(sha)||
        q["expectedSourceBytes"].as_u64()!=Some(u64::try_from(source.len())?){
        return Err("E_BINDING: exact admitted K06 original digest and byte extent".into());
    }
    let mut observer=motion_observation::Observation::admit(&q["motionObservation"],q,b,c)?;
    let selection=observer.range()?;
    let frames=observer.selected_frames(b,c)?;
    let mut decoded_members=0usize;
    let mut visit=|image:RgbaImage,frame:usize,scope:&mut Budget,c:&AtomicBool|->Result<()>{
        decoded_members=decoded_members.checked_add(1).ok_or("E_LIMIT: actual K06 decoded frame count")?;
        if observer.wants(frame){observer.visit(frame,&image,scope,c)?;}
        let size=u64::from(image.width()).checked_mul(u64::from(image.height()))
            .and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual K06 raster release")?;
        drop(image);scope.release(size);Ok(())
    };
    let signature=exact::<4>(source,0,b,c)?;
    let archive=signature==[b'P',b'K',3,4];
    let animation=&signature==b"GIF8"||signature==[0x89,b'P',b'N',b'G']||archive;
    if animation&&q.get("track").is_some_and(|track|!track.is_null()&&track.as_u64()!=Some(0)){
        return Err("E_NOT_FOUND: original K06 animation has only one actual track".into());
    }
    let (clocks,metadata,_,_)=if &signature==b"GIF8"{
        super::animation_window::gif(source,q,super::animation_window::GifView::Full,b,c,&mut visit)?
    }else if signature==[0x89,b'P',b'N',b'G']{
        super::animation_window::apng(source,q,super::animation_window::ApngView::Full,b,c,&mut visit)?
    }else if archive{
        super::animation_window::ugoira_view(source,q,q,super::animation_window::ArchiveView::Sparse(&frames),b,c,&mut visit)?
    }else{
        let (packets,mut metadata)=index(source,q,q,b,c)?;
        let (clocks,total,extent)=visit_packet_frames(q,source,packets,&mut metadata,Some(&selection),Some(&frames),b,c,&mut visit)?;
        (clocks,metadata,total,extent)
    };
    drop(visit);
    if archive&&decoded_members!=frames.len(){return Err("E_INTEGRITY: exact K06 archive observation roster".into());}
    let spent=held(&frames)?;drop(frames);b.release(spent);
    let codec=metadata["container"].clone();
    let mut observed=observer.finish_hash(clocks,metadata,sha,b,c)?;
    // The common authenticated resource route also checks the actual decoder
    // container against the original's descriptor MIME before returning.
    observed["native"]=json!({"source":{"container":codec}});
    if archive{
        let complete=observed["originalFrameCount"].as_u64()==Some(u64::try_from(decoded_members)?);
        observed["native"]["archiveRasterObservation"]=json!({"decodedFrameCount":decoded_members,
            "decodedWholeSource":complete,"completeArchiveMemberHeadersVerified":true});
    }
    Ok(observed)
}

/// Visit only the protected prefix and actual decode dependencies while
/// independently verifying the complete packet clock of the signed source.
pub(crate) fn visit_range_packet_raster_prefix(
    program:&Value,inputs:&Value,source:&mut impl ImageByteSource,sha:&str,prefix:usize,
    expected_frames:usize,delay:[u64;2],visit:&mut FrameVisitor<'_>,b:&mut Budget,c:&AtomicBool
)->Result<Value>{
    if prefix<2||prefix>expected_frames||delay[0]==0{return Err("E_CLOCK: bounded actual original streaming raster prefix".into());}
    let delay=Time::new(i128::from(delay[0]),u128::from(delay[1]))?;
    let (packets,mut metadata)=index(source,program,inputs,b,c)?;
    let selection=0..prefix;
    let (clocks,_,(width,height))=visit_packet_frames(program,source,packets,&mut metadata,Some(&selection),None,b,c,
        |image,frame,scope,_|{
            visit(frame,&image,scope)?;
            let bytes=amount(amount(image.width() as usize,image.height() as usize)?,4)?;
            drop(image);scope.release(u64::try_from(bytes)?);Ok(())
        })?;
    if clocks.len()!=expected_frames||clocks.first().is_none_or(|timed|timed.0.n!=0){
        return Err("E_CLOCK: complete independent original clock does not match the signed retained-motion domain".into());
    }
    for (i,&(time,declared)) in clocks.iter().enumerate(){
        b.charge(64,c)?;
        let actual=if let Some(next)=clocks.get(i+1){next.0.sub(time)?}
            else{declared.ok_or("E_CLOCK: actual final source raster has no signed-clock duration")?};
        if actual.n!=delay.n||actual.d!=delay.d{
            return Err("E_CLOCK: actual independent original presentation interval differs from the signed clock".into());
        }
    }
    b.reserve(32768)?;
    Ok(json!({"sourceSha256":sha,"source":{"container":metadata["container"],"track":metadata["track"],
        "codec":metadata["codec"],"dependencyPacketWindow":metadata["phaseDependencyPacketWindow"]},
        "width":width,"height":height,"frameCount":clocks.len(),"frameDelay":delay.value()?,
        "streamedPrefixFrames":prefix,"completePacketClockVerified":true,
        "pixelRepresentation":"straight-alpha-rgba8-derived-from-actual-codec"}))
}

/// The generic projection decodes every packet. Phase capture instead
/// authenticates the complete source and validates its timing/span headers,
/// decoding only the selected real rasters and necessary codec dependencies.
fn fit_canvas(w:usize,h:usize,ow:usize,oh:usize)->Result<(usize,usize)>{
    if w==0||h==0||ow==0||oh==0{return Err("E_SHAPE: whole-canvas video projection".into());}
    if w.checked_mul(oh).ok_or("E_LIMIT: canvas fit")?>=h.checked_mul(ow).ok_or("E_LIMIT: canvas fit")?{
        Ok((ow,(h.checked_mul(ow).ok_or("E_LIMIT: canvas fit")?/w).max(1)))
    }else{Ok(((w.checked_mul(oh).ok_or("E_LIMIT: canvas fit")?/h).max(1),oh))}
}
pub(crate) fn decode_packet_window(program:&Value,source:&mut impl ImageByteSource,sha:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if program["mode"]=="motion-regions"{return observe_motion_original(program,source,sha,b,c);}
    let phase=program["mode"]=="phase-window";
    let loop_capture=program["mode"]=="loop-window";
    let size_policy=if loop_capture{&program["loopWitness"]}else{&program["phaseAcquisition"]};
    let selection=if phase{Some(phase_pixel_window(program,program)?
        .ok_or("E_TYPE: owned phase acquisition window declaration")?)}else if loop_capture{
        let first=usize::try_from(size_policy["firstFrame"].as_u64().ok_or("E_CLOCK: signed first loop raster")?)?;
        let terminal=usize::try_from(size_policy["terminalFrame"].as_u64().ok_or("E_CLOCK: signed terminal loop raster")?)?;
        if first.checked_add(5).is_none_or(|minimum|minimum>terminal){
            return Err("E_CLOCK: disjoint loop endpoint stencils".into());
        }
        Some(first..terminal.checked_add(1).ok_or("E_LIMIT: exact loop interval")?)
    }else{None};
    let window=match program["mode"].as_str(){
        Some("describe")=>None,
        Some("phase-window"|"loop-window")=>{
            let span=selection.as_ref().ok_or("E_TYPE: signed timed capture selection")?;
            let channels=if loop_capture{4}else{required(size_policy,"channels")?};
            let width=required(size_policy,"width")?;let height=required(size_policy,"height")?;
            if !matches!(channels,3|4)||span.end>required(program,"maximumFrames")?||
                amount(width,height)?>required(program,"maximumFramePixels")?||
                amount(amount(width,height)?,span.len())?>required(program,"maximumPixels")?{
                return Err("E_BUDGET: complete exact phase window canvas and frames".into());
            }
            Some(([0,span.start,0,0],[channels,span.len(),height,width]))
        },
        Some("window")=>{
            let origin=coordinate(&program["origin"])?;let extent=coordinate(&program["conditioningExtent"])?;
            if extent.contains(&0)||extent[0]>4||origin[0]>=4||extent[1]>required(program,"maximumFrames")?{return Err("E_SCOPE: original video window extent".into());}
            for i in 0..4{origin[i].checked_add(extent[i]).ok_or("E_LIMIT: video window end")?;}
            Some((origin,extent))
        },_=>return Err("E_TYPE: original video projection mode".into())
    };
    let compact_clock=match program.get("clockWindowOnly"){
        None|Some(Value::Bool(false))=>false,
        Some(Value::Bool(true)) if program["mode"]=="window"=>true,
        _=>return Err("E_TYPE: selected original clock requires an ordinary video window".into()),
    };
    // The enrolled ordinary producer has already observed this exact full
    // source. Authenticate its digest again and check the whole packet clock,
    // but do not claim that unselected rasters were decoded in this query.
    let pinned_clock=if let Some(pin)=program.get("observedWindowSource"){
        let fields=pin.as_object().filter(|fields|fields.len()==3).ok_or("E_TYPE: exact observed video window source pin")?;
        if !compact_clock||fields.get("sourceSha256").and_then(Value::as_str)!=Some(sha){
            return Err("E_BINDING: selective video window must name its exact observed original".into());
        }
        let count=usize::try_from(fields.get("frameCount").and_then(Value::as_u64).filter(|n|*n>0)
            .ok_or("E_CLOCK: exact observed original frame count")?)?;
        let clock=fields.get("frameClockDigest").and_then(Value::as_str)
            .filter(|value|value.len()==64&&value.bytes().all(|v|v.is_ascii_hexdigit()))
            .ok_or("E_CLOCK: exact observed original frame clock digest")?;
        if count>required(program,"maximumFrames")?{return Err("E_BUDGET: exact complete observed original frame count".into());}
        Some((count,clock))
    }else{None};
    let mut values=Vec::<f32>::new();
    if let Some((_,extent))=window{
        let count=extent.iter().try_fold(1usize,|n,v|amount(n,*v))?;
        // Simultaneous compact projection and resulting native JSON values.
        b.reserve(u64::try_from(amount(count,96)?)?)?;
        values.try_reserve_exact(count)?;values.resize(count,0.0);
    }
    let signature=exact::<4>(source,0,b,c)?;
    let archive=signature==[b'P',b'K',3,4];
    let gif=&signature==b"GIF8";
    let apng=signature==[0x89,b'P',b'N',b'G'];
    let animation=gif||apng||archive;
    if selection.is_some()&&animation{return Err("E_TYPE: signed capture requires actual packet-timed source".into());}
    if animation&&program.get("track").is_some_and(|v|!v.is_null()&&v.as_u64()!=Some(0)){
        return Err("E_NOT_FOUND: original animation has one actual display track".into());
    }
    let overview=program["spatialProjection"]=="whole-canvas";
    if overview&&window.is_none_or(|(o,_)|o[0]!=0||o[2]!=0||o[3]!=0){return Err("E_SCOPE: whole-canvas source projection".into());}
    let gif_view=window.map_or(super::animation_window::GifView::Describe,|(origin,extent)|if overview{
        super::animation_window::GifView::Overview(origin,extent)
    }else{super::animation_window::GifView::Window(origin,extent)});
    let apng_view=window.map_or(super::animation_window::ApngView::Describe,|(origin,extent)|if overview{
        super::animation_window::ApngView::Overview(origin,extent)
    }else{super::animation_window::ApngView::Window(origin,extent)});
    let mut observe=|image:RgbaImage,frame:usize,b:&mut Budget,c:&AtomicBool|->Result<()>{
            let(w,h)=(image.width()as usize,image.height()as usize);
            if let Some((origin,extent))=window{
                if frame>=origin[1]&&frame-origin[1]<extent[1]{
                    let channels=extent[0].min(4-origin[0]);
                    // GIF/APNG windows are composed directly in their
                    // viewport. Other codecs still emit full-frame rasters.
                    let (spatial_y,spatial_x)=if gif||apng||overview{(0,0)}else{(origin[2],origin[3])};
                    let (columns,rows)=if overview{fit_canvas(w,h,extent[3],extent[2])?}else{(extent[3].min(w.saturating_sub(spatial_x)),extent[2].min(h.saturating_sub(spatial_y)))};
                    // Actual aspect-preserving canvas projection using the
                    // same explicit centered sample coordinates on all codecs.
                    // It does not claim that padding or enlarged detail was observed.
                    for ch in 0..channels{for y in 0..rows{
                        b.charge(columns as u64+1,c)?;
                        for x in 0..columns{
                            let idx=((ch*extent[1]+frame-origin[1])*extent[2]+y)*extent[3]+x;
                            let sx=if overview{((2*x+1)*w/(2*columns)).min(w-1)}else{spatial_x+x};
                            let sy=if overview{((2*y+1)*h/(2*rows)).min(h-1)}else{spatial_y+y};
                            let sample=image.get_pixel(sx as u32,sy as u32)[origin[0]+ch];
                            values[idx]=f32::from(sample)/127.5-1.0;
                        }
                    }}
                }
            }
            let bytes=amount(amount(w,h)?,4)?;drop(image);b.release(bytes as u64);Ok(())
        };
    // Composite GIF/APNG needs its full visitor. Packet video and the
    // explicit archive schedule have independently addressable rasters.
    let packet_window=if let Some((count,_))=pinned_clock.filter(|_|!animation||archive){
        let (origin,extent)=window.as_ref().ok_or("E_INVARIANT: pinned ordinary original window shape")?;
        if origin[1]>=count{return Err("E_SCOPE: video window outside observed original clock".into());}
        Some(origin[1]..origin[1]+extent[1].min(count-origin[1]))
    }else{None};
    let (clocks,mut metadata,total,(width,height))=if gif{
        super::animation_window::gif(source,program,gif_view,b,c,&mut observe)?
    }else if apng{
        super::animation_window::apng(source,program,apng_view,b,c,&mut observe)?
    }else if archive{
        super::animation_window::ugoira(source,program,program,packet_window.as_ref(),b,c,&mut observe)?
    }else{
        let(packets,mut metadata)=index(source,program,program,b,c)?;
        if let Some((count,_))=pinned_clock.filter(|_|packet_window.is_some()){
            let size=metadata["sampleExtent"].as_array().filter(|value|value.len()==2).ok_or("E_TYPE: exact original packet canvas")?;
            let width=usize::try_from(size[0].as_u64().ok_or("E_TYPE: exact original packet width")?)?;
            let height=usize::try_from(size[1].as_u64().ok_or("E_TYPE: exact original packet height")?)?;
            if amount(amount(width,height)?,count)?>required(program,"maximumPixels")?{
                return Err("E_BUDGET: full observed source canvas and frame extent".into());
            }
        }
        let(clocks,total,dimensions)=visit_packet_frames(program,source,packets,&mut metadata,
            selection.as_ref().or(packet_window.as_ref()),None,b,c,&mut observe)?;
        (clocks,metadata,total,dimensions)
    };
    drop(observe);
    let packet_dependencies=if packet_window.is_some(){metadata.as_object_mut().and_then(|object|object.remove("phaseDependencyPacketWindow"))}
        else{None};
    let zero_allowed=matches!(metadata["container"].as_str(),Some("gif"|"apng"|"ugoira"));
    let frame_count=clocks.len();let shape=[4,frame_count,height as usize,width as usize];
    if pinned_clock.is_some_and(|(count,_)|count!=frame_count){return Err("E_CLOCK: actual source frame count differs from the observed original".into());}
    let retained_count=selection.as_ref().or(packet_window.as_ref()).map_or(frame_count,|span|span.len());
    if let Some(span)=&selection{
        if span.end>frame_count||width as u64!=size_policy["width"].as_u64().unwrap_or(0)||
            height as u64!=size_policy["height"].as_u64().unwrap_or(0){
            return Err("E_CLOCK: selected actual phase interval or exact raster canvas differs".into());
        }
    }
    if loop_capture&&amount(amount(width as usize,height as usize)?,frame_count)?>required(program,"maximumPixels")?{
        return Err("E_BUDGET: complete original loop displayed frame extent".into());
    }
    if total!=amount(amount(width as usize,height as usize)?,retained_count)?{return Err("E_INTEGRITY: original displayed video extent".into());}
    // The full displayed clock is still authenticated. Conditioning only
    // publishes the exact unpadded slice, avoiding a second source-sized JSON
    // clock for every crop. Signed phase/loop and legacy queries keep all times.
    let clock_span=if compact_clock{
        let (origin,extent)=window.as_ref().ok_or("E_INVARIANT: compact original clock window")?;
        if origin[1]>=frame_count{return Err("E_SCOPE: video window outside actual source clock".into());}
        origin[1]..origin[1]+extent[1].min(frame_count-origin[1])
    }else{0..frame_count};
    b.reserve(u64::try_from(amount(clock_span.len(),8192)?)?.checked_add(32768).ok_or("E_LIMIT: original video clocks")?)?;
    let mut positions=Vec::with_capacity(clock_span.len());let mut durations=Vec::with_capacity(clock_span.len());let mut declared=Vec::with_capacity(clock_span.len());
    let mut clock=Sha256::new();clock.update(b"asterion.original-video-clock/1\0");
    for(i,(time,duration))in clocks.iter().copied().enumerate(){
        b.charge(1,c)?;
        let actual=if i+1<frame_count{clocks[i+1].0.sub(time)?}else{duration.ok_or("E_CLOCK: final source frame has no duration")?};
        if actual.n<0||actual.n==0&&!zero_allowed{return Err("E_CLOCK: actual source display duration".into());}
        for v in [time,actual]{
            i64::try_from(v.n)?;u64::try_from(v.d)?;
            clock.update(v.n.to_le_bytes());clock.update(v.d.to_le_bytes());
        }
        if let Some(v)=duration{
            i64::try_from(v.n)?;u64::try_from(v.d)?;
            clock.update([1]);clock.update(v.n.to_le_bytes());clock.update(v.d.to_le_bytes());
        }else{clock.update([0]);}
        if clock_span.contains(&i){
            positions.push(time.value()?);durations.push(actual.value()?);
            declared.push(duration.map(|v|v.value()).transpose()?.unwrap_or(Value::Null));
        }
    }
    let clock_digest=format!("{:x}",clock.finalize());
    if pinned_clock.is_some_and(|(_,observed)|observed!=clock_digest.as_str()){
        return Err("E_CLOCK: actual complete source clock differs from the observed original".into());
    }
    let source_shape=json!([1,4,frame_count,height,width]);
    let mut native=json!({"source":metadata,"width":width,"height":height,"frameCount":frame_count,"declaredDurations":declared,
        "pixelRepresentation":"straight-alpha-rgba8-derived-from-actual-codec",
        "conversion":if metadata["codec"]=="vp8"{"codec-yuv420-bt601-limited-to-rgba8"}else{"source-codec-raster-with-explicit-orientation"},
        "originalResourcePreserved":true,"canonicalRepresentationReplaced":false,"sourceShape":source_shape,
        "frameClockDigest":clock_digest,"implementation":"authenticated-range-video-frame-visiting"});
    if compact_clock{native["clockWindow"]=json!({"firstFrame":clock_span.start,"frameCount":clock_span.len(),
        "clockDigest":clock_digest,"digestCoversFullSource":true});}
    if let Some(span)=selection{native["retainedPixelWindow"]=json!({"start":span.start,"count":span.len()});}
    if let Some(span)=packet_window{
        native["packetRasterObservation"]=json!({"firstFrame":span.start,"frameCount":span.len(),
            "completeClockVerified":true,"decodedWholeSource":span.len()==frame_count,"decodeDependencies":packet_dependencies});
        if archive{native["packetRasterObservation"]["completeArchiveMemberHeadersVerified"]=Value::Bool(true);}
    }
    let frames=if let Some((origin,extent))=window{
        if (0..4).any(|i|origin[i]>=shape[i]){return Err("E_SCOPE: video window outside actual source".into());}
        let mut valid=[0usize;4];for i in 0..4{valid[i]=extent[i].min(shape[i]-origin[i]);}
        if overview{let(w,h)=fit_canvas(width as usize,height as usize,extent[3],extent[2])?;valid[2]=h;valid[3]=w;}
        native["conditioning"]=json!({"origin":origin,"validExtent":valid,"viewExtent":extent,"paddingIsObserved":false,
            "coordinateSystem":if overview{"original-full-canvas-fit"}else{"original-presented-frame-rgba-index"}});
        json!({"shape":[1,extent[0],extent[1],extent[2],extent[3]],"dtype":"f32","values":values})
    }else{json!({"shape":source_shape,"dtype":"f32"})};
    Ok(json!({"frames":frames,"positions":positions,"durations":durations,"sourceSha256":sha,"native":native}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn native_range_motion_observation_preserves_exact_raster_and_clock()->Result<()>{
        let raw=b"GIF89a\x01\x00\x01\x00\x80\x00\x00\xff\x00\x00\x00\x00\xff\x21\xf9\x04\x00\x07\x00\x00\x00\x2c\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02\x44\x01\x00\x3b";
        let c=AtomicBool::new(false);
        let sha=format!("{:x}",Sha256::digest(raw));
        let mut program=json!({"mode":"motion-regions","expectedSourceSha256":sha,"expectedSourceBytes":raw.len(),
            "maximumFrames":4,"maximumPixels":4,"maximumFramePixels":1,"maximumEncodedFrameBytes":1024,
            "maximumMetadataBytes":65536,"motionObservation":{"maximumObservations":2,"maximumPixelsPerObservation":1},
            "regions":[{"quantity":"color","minimumObservedAlphaMass":1.0,"samples":[{"frame":0,"pixels":[[0,0]]}]}]});
        let mut budget=Budget::new(1<<24,1<<24);
        let actual=decode_packet_window(&program,&mut SliceSource(raw),&sha,&mut budget,&c)?;
        let mut budget=Budget::new(1<<24,1<<24);
        let direct=decode(&program,&program,raw,&mut budget,&c)?;
        for key in ["rows","sourceSha256","originalFrameCount","completeOriginalClockObserved","originalSourcePreserved"]{
            assert_eq!(actual[key],direct[key]);
        }
        assert_eq!(actual["rows"][0][0]["sourceFrame"],0);
        assert_eq!(actual["rows"][0][0]["time"],json!({"numerator":0,"denominator":1}));
        assert_eq!(actual["native"]["source"]["container"],"gif");
        program["expectedSourceBytes"]=json!(raw.len()+1);
        assert!(decode_packet_window(&program,&mut SliceSource(raw),&sha,&mut budget,&c).is_err());
        Ok(())
    }

    #[test]
    fn gif_clock_and_cropped_restore_agree_without_materializing_large_logical_canvas()->Result<()>{
        let mut raw=b"GIF89a\x70\x17\x70\x17\x80\x00\x00\xff\x00\x00\x00\x00\xff".to_vec();
        raw.extend([0x2c,0,0,0,0,2,0,1,0,0,2,2,4,10,0]);
        raw.extend([0x21,0xf9,4,12,1,0,0,0,0x2c,1,0,0,0,1,0,1,0,0,2,2,0x4c,1,1,0,0]);
        raw.extend([0x2c,0,0,0,0,1,0,1,0,0,2,2,0x4c,1,0,0x3b]);
        let sha=format!("{:x}",Sha256::digest(&raw));
        let c=AtomicBool::new(false);
        let mut base=json!({"mode":"describe","track":0,"maximumFrames":3,"maximumPixels":108_000_000,
            "maximumFramePixels":36_000_000,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":3});
        let mut budget=Budget::new(1<<20,1<<20);
        let desc=decode_packet_window(&base,&mut SliceSource(&raw),&sha,&mut budget,&c)?;
        assert_eq!(desc["frames"]["shape"],json!([1,4,3,6000,6000]));
        assert!(desc["frames"].get("values").is_none());
        base["mode"]=json!("window");base["origin"]=json!([0,1,0,1]);
        base["conditioningExtent"]=json!([4,2,1,1]);base["clockWindowOnly"]=json!(true);
        base["observedWindowSource"]=json!({"sourceSha256":sha,"frameCount":3,
            "frameClockDigest":desc["native"]["frameClockDigest"]});
        let mut budget=Budget::new(1<<20,1<<20);
        let actual=decode_packet_window(&base,&mut SliceSource(&raw),&sha,&mut budget,&c)?;
        assert_eq!(actual["frames"]["values"],json!([-1.0,1.0,-1.0,-1.0,1.0,-1.0,1.0,1.0]));
        assert_eq!(actual["native"]["sourceShape"],desc["frames"]["shape"]);
        assert_eq!(actual["native"]["frameClockDigest"],desc["native"]["frameClockDigest"]);
        assert_eq!(actual["positions"],json!([desc["positions"][1],desc["positions"][2]]));
        assert_eq!(actual["native"]["conditioning"]["validExtent"],json!([4,2,1,1]));
        Ok(())
    }

    #[test]
    fn oriented_apng_viewport_preserves_over_restore_and_validates_off_window_entropy()->Result<()>{
        use crate::owned_codec::png;
        fn chunk(out:&mut Vec<u8>,kind:&[u8;4],body:&[u8])->Result<()>{
            out.extend_from_slice(&u32::try_from(body.len())?.to_be_bytes());
            out.extend_from_slice(kind);out.extend_from_slice(body);
            let mut crc=!0u32;
            for &byte in kind.iter().chain(body){
                crc^=u32::from(byte);for _ in 0..8{crc=(crc>>1)^(0xedb8_8320&0u32.wrapping_sub(crc&1));}
            }
            out.extend_from_slice(&(!crc).to_be_bytes());Ok(())
        }
        fn idat(still:&[u8])->Result<&[u8]>{
            let at=still.windows(4).position(|raw|raw==b"IDAT").ok_or("fixture IDAT")?;
            let n=usize::try_from(u32::from_be_bytes(still[at-4..at].try_into()?))?;
            Ok(&still[at+4..at+4+n])
        }
        let(w,h)=(1024usize,128usize);
        let fallback=png(&vec![0;w*h*4],w,h)?;
        let fixture=|bad:bool|->Result<Vec<u8>>{
            let mut out=fallback[..33].to_vec();
            chunk(&mut out,b"eXIf",b"II\x2a\0\x08\0\0\0\x01\0\x12\x01\x03\0\x01\0\0\0\x06\0\0\0\0\0\0\0")?;
            chunk(&mut out,b"acTL",&[0,0,0,3,0,0,0,0])?;
            chunk(&mut out,b"IDAT",idat(&fallback)?)?; // excluded fallback image
            for (i,(x,y,dispose,blend,color)) in [
                (4u32,1u32,0u8,0u8,[255,0,0,255]),(4,1,2,1,[0,0,255,128]),(0,0,0,0,[0,255,0,255]),
            ].into_iter().enumerate(){
                let sequence=u32::try_from(i*2)?;
                let mut control=Vec::new();
                for n in [sequence,1,1,x,y]{control.extend_from_slice(&n.to_be_bytes());}
                control.extend_from_slice(&[0,1,0,10,dispose,blend]);chunk(&mut out,b"fcTL",&control)?;
                let still=png(&color,1,1)?;
                let mut data=(sequence+1).to_be_bytes().to_vec();data.extend_from_slice(idat(&still)?);
                if bad&&i==2{data[4..6].copy_from_slice(&[0,0]);}
                chunk(&mut out,b"fdAT",&data)?;
            }
            chunk(&mut out,b"IEND",&[])?;Ok(out)
        };
        let raw=fixture(false)?;let sha=format!("{:x}",Sha256::digest(&raw));
        let c=AtomicBool::new(false);
        let mut q=json!({"mode":"describe","track":0,"maximumFrames":3,"maximumPixels":w*h*3,
            "maximumFramePixels":w*h,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":4096});
        let mut b=Budget::new(1<<20,1<<25);
        let desc=decode_packet_window(&q,&mut SliceSource(&raw),&sha,&mut b,&c)?;
        // EXIF orientation 6 rotates the actual display canvas: height is the raw width.
        assert_eq!(desc["frames"]["shape"],json!([1,4,3,w,h]));
        assert_eq!(desc["native"]["source"]["defaultImageExcludedFromTimeline"],true);
        assert!(desc["frames"].get("values").is_none());
        q["mode"]=json!("window");q["origin"]=json!([0,1,4,126]);
        q["conditioningExtent"]=json!([4,2,1,1]);q["clockWindowOnly"]=json!(true);
        q["observedWindowSource"]=json!({"sourceSha256":sha,"frameCount":3,
            "frameClockDigest":desc["native"]["frameClockDigest"]});
        let mut b=Budget::new(1<<20,1<<25);
        let actual=decode_packet_window(&q,&mut SliceSource(&raw),&sha,&mut b,&c)?;
        assert_eq!(actual["frames"]["values"],json!([127.0f32/127.5-1.0,1.0,-1.0,-1.0,
            128.0f32/127.5-1.0,-1.0,1.0,1.0]));
        assert_eq!(actual["native"]["sourceShape"],desc["frames"]["shape"]);
        assert_eq!(actual["native"]["frameClockDigest"],desc["native"]["frameClockDigest"]);
        let bad=fixture(true)?;let bad_sha=format!("{:x}",Sha256::digest(&bad));
        q["observedWindowSource"]["sourceSha256"]=json!(bad_sha);
        let mut b=Budget::new(1<<20,1<<25);
        assert!(decode_packet_window(&q,&mut SliceSource(&bad),&bad_sha,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn protected_range_prefix_visits_only_actual_prefix_but_checks_full_clock()->Result<()>{
        use crate::owned_codec::{movie_clock,movie_header,movie_table,png};
        let cancel=AtomicBool::new(false);
        let mut bytes=movie_header()?;
        let rasters=[[32u8,0,0,255],[50,0,0,255],[71,0,0,255]];
        let pictures=rasters.into_iter().map(|pixels|png(&pixels,1,1)).collect::<Result<Vec<_>>>()?;
        let payload=pictures.iter().map(Vec::len).sum::<usize>();
        bytes.extend(u32::try_from(payload+8)?.to_be_bytes());bytes.extend(b"mdat");
        let (mut offsets,mut sizes)=(Vec::new(),Vec::new());
        for picture in pictures{
            offsets.push(u64::try_from(bytes.len())?);sizes.push(u32::try_from(picture.len())?);
            bytes.extend(picture);
        }
        let delay=json!({"numerator":1,"denominator":5});
        let (scale,ticks,total)=movie_clock(3,&json!([delay,delay,delay]))?;
        bytes.extend(movie_table(1,1,scale,&ticks,total,&offsets,&sizes)?);
        let sha=format!("{:x}",Sha256::digest(&bytes));
        let policy=json!({"maximumFrames":3,"maximumPixels":3,"maximumFramePixels":1,
            "maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let request=json!({"track":1});
        let mut received=Vec::new();
        let mut scope=Budget::new(1<<24,1<<24);
        let actual=visit_range_packet_raster_prefix(&policy,&request,&mut SliceSource(&bytes),&sha,2,3,[1,5],
            &mut |index,image,_|{received.push((index,image.get_pixel(0,0)[0]));Ok(())},&mut scope,&cancel)?;
        assert_eq!(received,vec![(0,32),(1,50)]);
        assert_eq!(actual["frameCount"],3);
        assert_eq!(actual["streamedPrefixFrames"],2);
        assert_eq!(actual["completePacketClockVerified"],true);
        let mut scope=Budget::new(1<<24,1<<24);
        assert!(visit_range_packet_raster_prefix(&policy,&request,&mut SliceSource(&bytes),&sha,2,3,[1,4],
            &mut |_,_,_|Ok(()),&mut scope,&cancel).is_err());
        Ok(())
    }

    struct CountedMovie<'a>{bytes:&'a[u8],packets:&'a[(usize,usize)],observed:Vec<usize>}
    impl ImageByteSource for CountedMovie<'_>{
        fn len(&self)->usize{self.bytes.len()}
        fn read_at(&mut self,at:usize,out:&mut[u8])->Result<()>{
            out.copy_from_slice(span(self.bytes,at,out.len())?);
            let stop=at.checked_add(out.len()).ok_or("E_LIMIT: test original range")?;
            for ((first,length),observed) in self.packets.iter().zip(&mut self.observed){
                let end=first.checked_add(*length).ok_or("E_LIMIT: test packet span")?;
                *observed+=stop.min(end).saturating_sub(at.max(*first));
            }
            Ok(())
        }
    }

    #[test]
    fn exact_observed_movie_window_does_not_decode_unselected_intra_packets()->Result<()>{
        use crate::owned_codec::{movie_clock,movie_header,movie_table,png};
        let cancel=AtomicBool::new(false);
        let mut bytes=movie_header()?;
        let pictures=[[32u8,0,0,255],[50,0,0,255],[71,0,0,255]]
            .into_iter().map(|pixels|png(&pixels,1,1)).collect::<Result<Vec<_>>>()?;
        let payload=pictures.iter().map(Vec::len).sum::<usize>();
        bytes.extend(u32::try_from(payload+8)?.to_be_bytes());bytes.extend(b"mdat");
        let mut packets=Vec::new();let(mut offsets,mut sizes)=(Vec::new(),Vec::new());
        for picture in pictures{
            packets.push((bytes.len(),picture.len()));
            offsets.push(u64::try_from(bytes.len())?);sizes.push(u32::try_from(picture.len())?);
            bytes.extend(picture);
        }
        let delay=json!({"numerator":1,"denominator":5});
        let (scale,ticks,total)=movie_clock(3,&json!([delay,delay,delay]))?;
        bytes.extend(movie_table(1,1,scale,&ticks,total,&offsets,&sizes)?);
        let sha=format!("{:x}",Sha256::digest(&bytes));
        let mut program=json!({"mode":"describe","track":1,"maximumFrames":3,"maximumPixels":3,
            "maximumFramePixels":1,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let decode=|program:&Value,source:&mut SliceSource<'_>|decode_packet_window(program,source,&sha,&mut Budget::new(1<<24,1<<24),&cancel);
        let original=decode(&program,&mut SliceSource(&bytes))?;
        program["mode"]=json!("window");program["origin"]=json!([0,2,0,0]);
        program["conditioningExtent"]=json!([4,2,1,1]);program["clockWindowOnly"]=json!(true);
        let legacy=decode(&program,&mut SliceSource(&bytes))?;
        program["observedWindowSource"]=json!({"sourceSha256":sha,"frameCount":3,
            "frameClockDigest":original["native"]["frameClockDigest"]});
        let mut counted=CountedMovie{bytes:&bytes,packets:&packets,observed:vec![0;3]};
        let selected=decode_packet_window(&program,&mut counted,&sha,&mut Budget::new(1<<24,1<<24),&cancel)?;
        // Complete bounded container checks read each original span; only the chosen raster decodes.
        assert_eq!(counted.observed,vec![packets[0].1,packets[1].1,packets[2].1]);
        for key in ["frames","positions","durations","sourceSha256"]{assert_eq!(selected[key],legacy[key]);}
        for key in ["source","sourceShape","frameClockDigest","conditioning","clockWindow"]{
            assert_eq!(selected["native"][key],legacy["native"][key]);
        }
        assert_eq!(selected["native"]["packetRasterObservation"],json!({"firstFrame":2,"frameCount":1,
            "completeClockVerified":true,"decodedWholeSource":false,"decodeDependencies":null}));
        let mut wrong=program.clone();wrong["observedWindowSource"]["frameClockDigest"]=json!("0".repeat(64));
        assert!(decode(&wrong,&mut SliceSource(&bytes)).is_err());
        let mut wrong=program.clone();wrong["observedWindowSource"]["frameCount"]=json!(2);
        assert!(decode(&wrong,&mut SliceSource(&bytes)).is_err());
        let mut wrong=program.clone();wrong["maximumPixels"]=json!(1);
        assert!(decode(&wrong,&mut SliceSource(&bytes)).is_err());

        let mut forged=bytes.clone();
        let skipped=packets[0].0;
        forged[skipped+16..skipped+20].copy_from_slice(&2u32.to_be_bytes());
        let crc=checksum(b"IHDR",&forged[skipped+16..skipped+29],&mut Budget::new(1<<24,1<<24),&cancel)?;
        forged[skipped+29..skipped+33].copy_from_slice(&crc.to_be_bytes());
        let forged_sha=format!("{:x}",Sha256::digest(&forged));
        let mut wrong=program;
        wrong["observedWindowSource"]["sourceSha256"]=json!(forged_sha);
        let error=decode_packet_window(&wrong,&mut SliceSource(&forged),&forged_sha,
            &mut Budget::new(1<<24,1<<24),&cancel).unwrap_err();
        assert!(error.to_string().contains("coded picture differs"));

        forged[skipped+29]^=1;
        let forged_sha=format!("{:x}",Sha256::digest(&forged));
        wrong["observedWindowSource"]["sourceSha256"]=json!(forged_sha);
        let error=decode_packet_window(&wrong,&mut SliceSource(&forged),&forged_sha,
            &mut Budget::new(1<<24,1<<24),&cancel).unwrap_err();
        assert!(error.to_string().contains("actual PNG source checksum"));
        Ok(())
    }

    #[test]
    fn exact_observed_archive_window_rasterizes_only_requested_member_but_checks_every_canvas()->Result<()>{
        use crate::owned_codec::png;
        use std::io::Write;
        fn archive(middle_width:u32,last_width:u32)->Result<Vec<u8>>{
            let mut writer=zip::ZipWriter::new(Cursor::new(Vec::new()));
            let options=zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
            let mut schedule=Vec::new();
            for(i,width)in [8u32,middle_width,last_width].into_iter().enumerate(){
                let name=format!("{i}.png");
                let pixels=[(i*75)as u8,0,0,255].repeat(usize::try_from(width*4)?);
                writer.start_file(&name,options)?;
                writer.write_all(&png(&pixels,width as usize,4)?)?;
                schedule.push(json!({"file":name,"delay":50+i}));
            }
            writer.start_file("animation.json",options)?;
            writer.write_all(&serde_json::to_vec(&json!({"frames":schedule}))?)?;
            Ok(writer.finish()?.into_inner())
        }
        let c=AtomicBool::new(false);let raw=archive(8,8)?;
        let sha=format!("{:x}",Sha256::digest(&raw));
        let base=json!({"mode":"describe","track":0,"maximumFrames":3,"maximumPixels":96,
            "maximumFramePixels":64,"maximumMetadataBytes":65536,"maximumEncodedFrameBytes":1024});
        let mut b=Budget::new(1<<24,1<<24);
        let description=decode_packet_window(&base,&mut SliceSource(&raw),&sha,&mut b,&c)?;
        let mut window=base;
        window["mode"]=json!("window");window["origin"]=json!([0,1,1,1]);
        window["conditioningExtent"]=json!([4,1,2,2]);window["clockWindowOnly"]=json!(true);
        let mut full_budget=Budget::new(1<<24,1<<24);
        let full=decode_packet_window(&window,&mut SliceSource(&raw),&sha,&mut full_budget,&c)?;
        window["observedWindowSource"]=json!({"sourceSha256":sha,"frameCount":3,
            "frameClockDigest":description["native"]["frameClockDigest"]});
        let mut cut_budget=Budget::new(1<<24,1<<24);
        let cut=decode_packet_window(&window,&mut SliceSource(&raw),&sha,&mut cut_budget,&c)?;
        for key in ["frames","positions","durations","sourceSha256"]{assert_eq!(cut[key],full[key]);}
        for key in ["source","sourceShape","frameClockDigest","conditioning","clockWindow"]{
            assert_eq!(cut["native"][key],full["native"][key]);
        }
        assert!(cut_budget.work<full_budget.work);
        assert_eq!(cut["native"]["packetRasterObservation"]["decodedWholeSource"],false);
        assert_eq!(cut["native"]["packetRasterObservation"]["completeArchiveMemberHeadersVerified"],true);
        let wrong=archive(8,7)?;let wrong_sha=format!("{:x}",Sha256::digest(&wrong));
        window["observedWindowSource"]["sourceSha256"]=json!(wrong_sha);
        let mut budget=Budget::new(1<<24,1<<24);
        assert!(decode_packet_window(&window,&mut SliceSource(&wrong),&wrong_sha,&mut budget,&c)
            .unwrap_err().to_string().contains("changing Ugoira display extent"));

        let mut motion=json!({"mode":"motion-regions","expectedSourceSha256":sha,"expectedSourceBytes":raw.len(),
            "track":0,"maximumFrames":3,"maximumPixels":96,"maximumFramePixels":64,"maximumEncodedFrameBytes":1024,
            "maximumMetadataBytes":65536,"motionObservation":{"maximumObservations":2,"maximumPixelsPerObservation":1},
            "regions":[{"quantity":"color","minimumObservedAlphaMass":1.0,
                "samples":[{"frame":0,"pixels":[[0,0]]},{"frame":2,"pixels":[[0,0]]}]}]});
        let retained=decode_packet_window(&motion,&mut SliceSource(&raw),&sha,&mut Budget::new(1<<24,1<<24),&c)?;
        let fully_decoded=decode(&motion,&motion,&raw,&mut Budget::new(1<<24,1<<24),&c)?;
        for key in ["rows","sourceSha256","originalFrameCount","completeOriginalClockObserved","originalSourcePreserved"]{
            assert_eq!(retained[key],fully_decoded[key]);
        }
        assert_eq!(retained["rows"][0][1]["time"],json!({"numerator":101,"denominator":1000}));
        assert_eq!(retained["native"]["archiveRasterObservation"],json!({"decodedFrameCount":2,
            "decodedWholeSource":false,"completeArchiveMemberHeadersVerified":true}));
        let wrong=archive(7,8)?;let wrong_sha=format!("{:x}",Sha256::digest(&wrong));
        motion["expectedSourceSha256"]=json!(wrong_sha);motion["expectedSourceBytes"]=json!(wrong.len());
        assert!(decode_packet_window(&motion,&mut SliceSource(&wrong),&wrong_sha,&mut Budget::new(1<<24,1<<24),&c)
            .unwrap_err().to_string().contains("changing Ugoira display extent"));
        Ok(())
    }

    struct HeadersOnly{size:usize,headers:Vec<(usize,Vec<u8>)>}
    impl ImageByteSource for HeadersOnly{
        fn len(&self)->usize{self.size}
        fn read_at(&mut self,offset:usize,out:&mut[u8])->Result<()>{
            for(start,bytes)in &self.headers{
                if let Some(local)=offset.checked_sub(*start){if local.checked_add(out.len()).is_some_and(|end|end<=bytes.len()){
                    out.copy_from_slice(&bytes[local..local+out.len()]);return Ok(());
                }}
            }Err("E_TEST: packet index must not read encoded payload".into())
        }
    }
    #[test]
    fn bounded_vp8_stream_fails_before_encoded_body_when_admission_fails()->Result<()>{
        let cancel=AtomicBool::new(false);
        let program=json!({"maximumPixels":1024,"maximumFramePixels":1024,"maximumEncodedFrameBytes":400_000});
        let make_packet=||->Result<Packet>{Ok(Packet{start:0,size:400_000,time:Time::new(0,1)?,duration:Some(Time::new(1,1)?)})};
        let metadata=json!({"codec":"vp8","sampleExtent":[1,1024]});
        for (memory,work,error) in [(500_000,20_000_000,"owned inference memory"),
                (2_000_000,1_000_000,"owned inference work")]{
            // Exact admitted coded tag; no encoded-body reads are permitted.
            let mut source=HeadersOnly{size:400_000,headers:vec![(0,vec![0x10,0,0,0x9d,1,0x2a,1,0,0,4])]};
            let mut budget=Budget::new(memory,work);let mut meta=metadata.clone();
            let result=visit_packet_frames(&program,&mut source,vec![make_packet()?],&mut meta,None,None,
                &mut budget,&cancel,|_,_,_,_|panic!("unadmitted packet reached the observer"));
            assert!(result.unwrap_err().to_string().contains(error));
        }
        let mut source=HeadersOnly{size:400_000,headers:vec![(0,vec![0x11,0,0])]};
        let mut budget=Budget::new(2_000_000,20_000_000);let mut meta=metadata;
        let result=visit_packet_frames(&program,&mut source,vec![make_packet()?],&mut meta,None,None,
            &mut budget,&cancel,|_,_,_,_|panic!("missing reference reached the observer"));
        assert!(result.unwrap_err().to_string().contains("no actual initial keyframe"));
        Ok(())
    }

    #[test]
    fn large_ivf_index_reads_only_original_packet_headers(){
        let mut header=vec![0u8;32];header[..4].copy_from_slice(b"DKIF");header[6..8].copy_from_slice(&32u16.to_le_bytes());header[8..12].copy_from_slice(b"VP80");
        header[12..14].copy_from_slice(&2u16.to_le_bytes());header[14..16].copy_from_slice(&2u16.to_le_bytes());
        header[16..20].copy_from_slice(&30u32.to_le_bytes());header[20..24].copy_from_slice(&1u32.to_le_bytes());header[24..28].copy_from_slice(&2u32.to_le_bytes());
        let size=8_000_000u32;let mut first=size.to_le_bytes().to_vec();first.extend(0u64.to_le_bytes());let mut second=size.to_le_bytes().to_vec();second.extend(3u64.to_le_bytes());
        let mut source=HeadersOnly{size:56+2*size as usize,headers:vec![(0,header),(32,first),(44+size as usize,second)]};
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(65536,65536);
        let(packets,meta)=ivf(&mut source,&json!({}),2,&mut budget,&cancel).unwrap();
        assert_eq!(packets.len(),2);assert_eq!(packets[1].start,56+size as usize);assert_eq!(packets[1].time.value().unwrap(),json!({"numerator":1,"denominator":10}));
        assert_eq!(meta["sampleExtent"],json!([2,2]));
        source.size-=1;assert!(ivf(&mut source,&json!({}),2,&mut budget,&cancel).is_err());
    }
}
