//! Observe an actual signed production result. The preview branch shares the
//! producer invocation and output digest with sealed review, but has no truth,
//! evaluator key, quality authority, canonical write or third-party dependency.
use super::*;

pub(super) fn structure(session:&NativeSession,profile:u8,b:&mut Budget<'_>)->Result<String>{
    let exports=&session.source.reader.manifest().manifest.exports;
    let op=match profile{
        1|2=>"produce/image",3=>"produce/geometry",4=>"produce/animation",
        5=>"produce/sound",6=>"produce/voice",7=>"produce/document",9=>"produce/knowledge-proposal",
        8=>{
            let mut rows=exports.keys().filter(|k|k.starts_with("owned/")&&k.ends_with("/perception"));
            let op=rows.next().ok_or("E_INCOMPLETE: signed perception operation")?;
            if rows.next().is_some(){return Err("E_AMBIGUOUS: perception operation".into())}
            op.as_str()
        },
        _=>return Err("E_TYPE: scoped observation operation".into())
    };
    if !exports.contains_key(op){return Err("E_INCOMPLETE: missing signed scoped production operation".into())}
    let mut parts=BTreeMap::new();
    for (name,export) in exports{
        if name!=op&&!name.starts_with("owned/")&&name!="asterion.request.decode"&&
            !(profile==7&&name.starts_with("writing/")){continue}
        let id=export.object.to_string();
        let m=session.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: signed operation definition")?;
        let source=session.source.record("objects",operative::field(&m["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: scoped graph")?;
        let graph=&source["payload"];
        let mut cuts=Vec::new();
        for pointer in ["","/forward","/encoder","/field"]{
            let Some(g)=graph.pointer(pointer)else{continue};
            let mut parameters=BTreeMap::new();
            if let Some(map)=g["parameters"].as_object(){
                for (key,value) in map{b.charge(96,0)?;parameters.insert(key,json!([value["shape"],value["dtype"],value["owned_name"]]));}
            }
            let signature=json!([pointer,g["version"],g["inputs"],g["outputs"],g["nodes"],g["tokenizer"],g["body"],
                g["integration"],g["owned_architecture"],parameters]);
            cuts.push(operative::digest_metered("phone-production-cut/1",&signature,&mut |n|b.charge(n,0))?);
        }
        let entry=json!([m["payload"]["contract"],m["payload"]["bodySha256"],cuts]);
        parts.insert(name,operative::digest_metered("phone-production-structure/1",&entry,&mut |n|b.charge(n,0))?);
    }
    operative::digest_metered("phone-production-architecture/1",&json!([profile,op,parts]),&mut |n|b.charge(n,0))
}

// Use the existing checked scanline decoder rather than allocating an entire
// RGBA bitmap at the producer's resolution. Verify the actual compressed bytes,
// not producer-supplied measurements, a thumbnail, or a proposed digest alone.
fn raster(r:&Value,b:&mut Budget<'_>,cancel:&AtomicBool,detail:Option<&Value>,size:[u32;2])->Result<(Vec<u8>,(u32,u32),Value)>{
    use sha2::{Digest as HashDigest,Sha256};
    let artifact=&array(&r["artifacts"],1)?[0];
    if artifact["mime"]!="image/png"{return Err("E_TYPE: completed PNG required".into())}
    // Current native PNG export is a typed byte string. Some retained
    // editions used the flat spelling. Validate the same exact octets.
    let encoded=&artifact["bytes"];
    let data=array(encoded.get("nativeBytes").unwrap_or(encoded),observation_capacity(b,8)?)?;
    let mut bytes=Vec::new();bytes.try_reserve_exact(data.len())?;
    for chunk in data.chunks(8192){
        b.charge(chunk.len()as u64*8,0)?;
        for v in chunk{bytes.push(u8::try_from(v.as_u64().ok_or("E_TYPE: PNG octet")?)?);}
    }
    if artifact["sha256"]!=format!("{:x}",Sha256::digest(&bytes)){return Err("E_INTEGRITY: rendered PNG".into())}
    let remaining=b.limits.memory_bytes.checked_sub(bytes.len()as u64).ok_or("E_LIMIT: PNG workspace")?;
    let work=b.limits.work.saturating_sub(b.work);
    let maximum=usize::try_from(work/4)?;
    let mut numeric=crate::owned_inference::Budget::new(remaining,work);
    let result=crate::owned_video::decode_png_conditioning(&bytes,maximum,None,size,&mut numeric,cancel);
    let result=result.and_then(|(image,extent,_)|{
        let local=match detail{
            Some(reference)=>detail_errors(&bytes,extent,operative::field(artifact,"sha256")?,reference,maximum,&mut numeric,cancel)?,
            None=>Value::Null,
        };
        Ok((image,extent,local))
    });
    b.record_observed(numeric.work,0,false)?;
    let (image,extent,local)=result?;
    if extent.0<2||extent.1<2||image.dimensions()!=(size[0],size[1]){return Err("E_SHAPE: completed image raster".into())}
    Ok((image.into_raw(),extent,local))
}
fn illustration(r:&Value,b:&mut Budget<'_>,cancel:&AtomicBool,detail:Option<&Value>)->Result<(Vec<u8>,(u32,u32),Value)>{
    raster(r,b,cancel,detail,[32,32])
}
pub(super) fn grid(r:&Value,b:&mut Budget<'_>,cancel:&AtomicBool,w:usize,h:usize)->Result<Vec<u8>>{
    let size=[u32::try_from(w)?,u32::try_from(h)?];
    let (bytes,extent,_)=raster(r,b,cancel,None,size)?;
    if extent!=(size[0],size[1]){return Err("E_SHAPE: image correction grid changed".into())}
    Ok(bytes)
}
pub(super) fn visual(r:&Value,target:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
    let (pixels,(width,height),detail)=illustration(r,b,cancel,target.get("detail"))?;
    let rgba=operative::field(target,"rgba")?;
    if rgba.len()!=8192||!rgba.is_ascii(){return Err("E_SHAPE: independent RGBA grid".into())}
    let mut truth=[0u8;4096];
    for (i,v) in truth.iter_mut().enumerate(){*v=u8::from_str_radix(&rgba[2*i..2*i+2],16)?;}
    let mut channels=[0.;3];let mut edge=0.;let mut worst=0f64;
    let mut translucent=0usize;let mut light=0.;let mut chroma=0.;
    let linear=|x:u8|{let v=f64::from(x)/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}};
    for i in 0..1024{
        b.charge(256,0)?;
        if truth[i*4+3]!=255{return Err("E_EVIDENCE: opaque independent reference".into())}
        if pixels[i*4+3]!=255{translucent+=1;}
        let delta=std::array::from_fn::<_,3,_>(|k|linear(pixels[i*4+k])-linear(truth[i*4+k]));
        let y=0.2126*delta[0]+0.7152*delta[1]+0.0722*delta[2];
        light+=y.abs();
        for k in 0..3{
            let at=i*4+k;
            let difference=|z:usize|(f64::from(pixels[z])-f64::from(truth[z]))/255.;
            let d=difference(at);
            channels[k]+=d.abs();worst=worst.max(d.abs());
            chroma+=(delta[k]-y).abs()/2.;
            if i%32>0{edge+=(d-difference(at-4)).abs();}
            if i>=32{edge+=(d-difference(at-128)).abs();}
        }
    }
    let mut measured=json!({"red":channels[0]/1024.,"green":channels[1]/1024.,"blue":channels[2]/1024.,
        "rgbError":channels.iter().sum::<f64>()/3072.,"edgeError":edge/(2.*3.*2.*31.*32.),
        "luminanceError":light/1024.,"chromaError":chroma/3072.,"worstPixel":worst,
        "translucent":translucent,"width":width,"height":height});
    if let Value::Object(local)=detail{for (key,value) in local{measured[key]=value;}}
    Ok(measured)
}
fn rgb(r:u8,g:u8,b:u8)->u32{u32::from_be_bytes([255,r,g,b])}
fn signed(v:f64)->u8{((v+1.)*127.5).clamp(0.,255.).round() as u8}
pub(super) fn preview(profile:u8,r:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
    let p=&r["objects"][1]["payload"];
    let result=match profile{
        1|2=>{
            let (bytes,(w,h),_)=illustration(r,b,cancel,None)?;
            let pixels=bytes.chunks_exact(4).map(|v|u32::from_be_bytes([v[3],v[0],v[1],v[2]])).collect::<Vec<_>>();
            json!({"summary":format!("{} × {} · 32 × 32 reference preview",w,h),"pixels":pixels,"width":32,"height":32})
        },
        3=>{
            let vertices=array(&p["asset"]["vertices"],observation_capacity(b,512)?)?;
            let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
            for v in vertices{b.charge(32,0)?;for axis in 0..3{let n=number(&v[axis])?;lo[axis]=lo[axis].min(n);hi[axis]=hi[axis].max(n);}}
            let extent=std::array::from_fn::<_,3,_>(|k|hi[k]-lo[k]);
            let scale=extent.iter().copied().fold(0.,f64::max);
            if scale<=1e-12{return Err("E_GEOMETRY: collapsed preview".into())}
            let faces=array(&p["asset"]["faces"],observation_capacity(b,512)?)?;
            let mut pixels=vec![rgb(17,21,30);128*128];
            let point=|v:&Value|->Result<[i32;2]>{
                let index=usize::try_from(v.as_u64().ok_or("E_TYPE: surface vertex index")?)?;
                let row=vertices.get(index).ok_or("E_SHAPE: surface vertex index")?;
                let axis=|k:usize|->Result<f64>{Ok((number(&row[k])?-lo[k])/scale)};
                Ok([(6.+94.*axis(0)?+20.*axis(2)?)as i32,(120.-94.*axis(1)?-20.*axis(2)?)as i32])
            };
            for f in faces{
                for k in 0..3{
                    let a=point(&f[k])?;let z=point(&f[(k+1)%3])?;
                    let n=(a[0]-z[0]).abs().max((a[1]-z[1]).abs()).max(1);
                    b.charge(n as u64*32,0)?;
                    for step in 0..=n{
                        let at=|axis:usize|(a[axis]+step*(z[axis]-a[axis])/n).clamp(0,127)as usize;
                        pixels[at(1)*128+at(0)]=rgb(104,224,205);
                    }
                }
            }
            json!({"summary":format!("{} vertices · {} faces · proportions {:.3} : {:.3} : {:.3}",
                vertices.len(),faces.len(),extent[0]/scale,extent[1]/scale,extent[2]/scale),"pixels":pixels,"width":128,"height":128})
        },
        4=>{
            let (shape,frames)=tensor(&p["rawFrames"],5,observation_capacity(b,112)?)?;
            let (n,h,w)=(shape[2],shape[3],shape[4]);
            if shape[1]<3||n<3{return Err("E_SHAPE: motion frames".into())}
            let mut pixels=Vec::new();pixels.try_reserve_exact(3*48*48)?;
            for y in 0..48{b.charge(48*3*32,0)?;for t in [0,n/2,n-1]{for x in 0..48{
                let offset=(t*h+y*h/48)*w+x*w/48;
                let channel=|k:usize|signed(frames[offset+k*n*h*w]);
                pixels.push(rgb(channel(0),channel(1),channel(2)));
            }}}
            json!({"summary":format!("First, middle and last of {n} frames · {w} × {h}"),"pixels":pixels,"width":144,"height":48})
        },
        5|6=>{
            let (shape,out)=tensor(&p["audio"],3,observation_capacity(b,160)?)?;
            let n=if profile==6{usize::try_from(p["timeline"]["end"].as_u64().ok_or("E_SHAPE: vocal crop")?)?}else{shape[2]};
            let rate=r["objects"][0]["payload"]["sampleRate"].as_u64().filter(|n|(4000..=192000).contains(n)).ok_or("E_TYPE: produced clock")?;
            if n==0||n>shape[2]||shape[1]!=2{return Err("E_SHAPE: stereo preview".into())}
            // A bounded audition only. Neither crop nor down-conversion enters
            // the independent observer, which sees native precision and extent.
            let count=n.min(usize::try_from(rate)?).min(observation_capacity(b,512)?);
            let mut pcm=Vec::new();pcm.try_reserve_exact(2*count)?;
            for i in 0..count{b.charge(16,0)?;for channel in 0..2{
                pcm.push((out[channel*shape[2]+i].clamp(-1.,1.)*32767.).round()as i16);
            }}
            json!({"summary":format!("Stereo · {rate} Hz · {n} frames. Audition: {count} frames."),"sampleRate":rate,"pcm":pcm})
        },
        8=>{
            let (shape,masks)=tensor(&r["outputs"]["mask_logits"],4,observation_capacity(b,96)?)?;
            let (h,w)=(shape[2],shape[3]);let mut pixels=Vec::new();
            let (width,height)=(w.min(128),h.min(128));
            pixels.try_reserve_exact(width*height)?;
            for y in 0..height{b.charge((width*shape[1])as u64*32,0)?;for x in 0..width{
                let at=(y*h/height)*w+x*w/width;
                let peak=(0..shape[1]).map(|k|masks[k*h*w+at]).fold(f64::NEG_INFINITY,f64::max);
                let support=1./(1.+libm::exp(-peak.clamp(-60.,60.)));
                pixels.push(rgb((255.*support)as u8,(227.*support)as u8,(120.-80.*support)as u8));
            }}
            json!({"summary":format!("Foreground support · {w} × {h} · bright = stronger. No identity decision."),"width":width,"height":height,"pixels":pixels})
        },
        9=>{
            let nodes=array(&p["typedTree"]["nodes"],observation_capacity(b,768)?)?;
            let mut facts=Vec::new();
            for node in nodes{b.charge(96,0)?;
                if let Some(value)=node.get("value").filter(|v|v.is_string()||v.is_number()||v.is_boolean()){
                    let label=value.as_str().map(|s|s.chars().take(128).collect::<String>()).unwrap_or_else(||value.to_string());
                    facts.push(label);if facts.len()==32{break}
                }
            }
            json!({"summary":format!("{} proposal nodes · preview only, not saved Knowledge\n{}",nodes.len(),facts.join(" · "))})
        },
        _=>return Err("E_SCOPE: unavailable operation preview".into())
    };
    Ok(result)
}

// Match the independent strip reader at every original sample. Spatial cells
// are normalized separately, so a busy region cannot dominate a quiet one.
// These are code-value statistics, not an assertion of physical illumination.
fn detail_errors(bytes:&[u8],extent:(u32,u32),sha:&str,target:&Value,maximum:usize,
                 budget:&mut crate::owned_inference::Budget,cancel:&AtomicBool)->Result<Value>{
    use crate::owned_video::{visit_ordered_png_codes,SliceSource};
    let (w,h)=(extent.0 as usize,extent.1 as usize);
    let dimensions=|key:&str|->Result<u64>{target[key].as_u64().filter(|x|(16..=1048576).contains(x)).ok_or_else(||"E_SHAPE: original detail extent".into())};
    let (rw,rh)=(dimensions("width")?,dimensions("height")?);
    let truth=target["cells"].as_array().filter(|a|a.len()==256).ok_or("E_SHAPE: original detail cells")?;
    if w<16||h<16{return Err("E_INCOMPLETE: original detail requires at least 16 by 16 output".into())}
    budget.reserve((w as u64).checked_mul(8).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: detail row")?)?;
    let mut above=vec![0i64;w];let mut left=0i64;
    let mut cells=vec![[0i64;7];256];let mut alpha=0u64;
    let ordered=visit_ordered_png_codes(&mut SliceSource(bytes),maximum,[w as u64,h as u64],sha,budget,cancel,
        |x,y,p,b,c|{
            if x==0{b.charge(w as u64*96,c)?;}
            let [r,g,blue,_]=p.map(|v|(i64::from(v)+128)/257);
            if p[3]!=65535{alpha+=1;}
            let l=(54*r+183*g+19*blue+128)>>8;
            let cell=&mut cells[(16*y/h)*16+16*x/w];
            cell[0]+=1;cell[1]+=l;cell[2]+=l*l;
            if x!=0{cell[3]+=(l-left).abs();}
            if y!=0{cell[4]+=(l-above[x]).abs();}
            cell[5]+=r-g;cell[6]+=blue-g;above[x]=l;left=l;
            Ok(())
        })?;
    if !ordered{return Err("E_INCOMPLETE: unsupported PNG scanline order".into())}
    let mut delta=[0f64;6];let mut worst=0f64;
    let signature=|v:[i64;7]|{
        let n=v[0]as f64;let mean=v[1]as f64/n;
        [mean,libm::sqrt((v[2]as f64/n-mean*mean).max(0.)),v[3]as f64/n,v[4]as f64/n,v[5]as f64/n,v[6]as f64/n]
    };
    for (i,(row,produced)) in truth.iter().zip(cells).enumerate(){
        budget.charge(1024,cancel)?;
        let mut original=[0i64;7];
        for (k,v) in original.iter_mut().enumerate(){*v=row[k].as_i64().ok_or("E_TYPE: signed detail cell")?;}
        let span=|n:u64,index:usize|((index as u64+1)*n).div_ceil(16)-(index as u64*n).div_ceil(16);
        let count=(span(rw,i%16)*span(rh,i/16))as i64;
        if original[0]!=count||original.iter().enumerate().skip(1).any(|(k,&v)|v<(if k>=5{-count*255}else{0})||v>count*(if k==2{65025}else{255})){
            return Err("E_SHAPE: invalid native detail reference".into())
        }
        let a=signature(original);let z=signature(produced);
        for k in 0..6{let diff=(a[k]-z[k]).abs()/if k>=4{510.}else{255.};
            delta[k]+=diff/256.;worst=worst.max(diff);}
    }
    let ratio=|n:u64,m:u64|n.abs_diff(m)as f64/n.max(m)as f64;
    Ok(json!({"localLight":delta[0],"localContrast":delta[1],"localHorizontal":delta[2],"localVertical":delta[3],
        "localChroma":(delta[4]+delta[5])/2.,"worstLocal":worst,"originalTransparency":alpha,
        "aspectError":ratio(rw*h as u64,rh*w as u64),"detailPixels":w as u64*h as u64}))
}
