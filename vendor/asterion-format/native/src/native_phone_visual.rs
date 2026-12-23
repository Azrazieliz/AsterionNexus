//! Matched E01/E02 production. No path, ground truth or measured target
//! is provided to a producer. Only an edit's public BEFORE raster, mask,
//! intended change and dimensions are supplied to signed production.
use super::*;
use sha2::{Digest as _,Sha256};
use std::fs::File;
use std::io::{Read,Seek,SeekFrom,Write};

#[path="native_phone_png.rs"]mod progressive_png;
#[path="native_phone_layout.rs"]mod layout;
type Size=[usize;2];
type Rect=[usize;4];
fn inside([l,t,r,d]:Rect,x:usize,y:usize)->bool{x>=l&&x<r&&y>=t&&y<d}
fn axis(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_RANGE: raster coordinate")?)?)}
fn origin(n:usize,tile:usize,i:usize)->usize{
    let intervals=n.saturating_sub(tile).div_ceil(tile*3/4);
    if intervals==0{0}else{(i as u64*(n-tile)as u64/intervals as u64)as usize}
}
fn read(file:&mut File,offset:usize,out:&mut [u8],b:&mut Budget<'_>)->Result<()>{
    b.charge(out.len()as u64*4,out.len()as u64)?;
    file.seek(SeekFrom::Start(offset as u64))?;file.read_exact(out)?;Ok(())
}
// Match NexusProgressiveCanvas.Layer.project: pixel centres, clamped
// bilinear interpolation and half-up byte rounding. Read only touched spans.
fn project(file:&mut File,[w,h]:Size,[x,y]:Size,[tw,th]:Size,[cw,ch]:Size,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let column=|i:usize|(((x+i)as f64+0.5)*w as f64/cw as f64-0.5).clamp(0.,(w-1)as f64);
    let start=column(0)as usize;let span=(column(tw-1)as usize+2).min(w)-start;
    let mut tile=vec![0u8;tw*th*4];let mut first=vec![0u8;span*4];let mut second=vec![0u8;span*4];
    for j in 0..th{
        b.charge(tw as u64*128,0)?;
        let v=(((y+j)as f64+0.5)*h as f64/ch as f64-0.5).clamp(0.,(h-1)as f64);
        let top=v as usize;let fy=v-top as f64;
        read(file,(top*w+start)*4,&mut first,b)?;
        read(file,((top+1).min(h-1)*w+start)*4,&mut second,b)?;
        for i in 0..tw{
            let u=column(i);let l=u as usize;let r=(l+1).min(w-1);let fx=u-l as f64;
            for k in 0..4{
                let line=|buf:&[u8]|buf[4*(l-start)+k]as f64*(1.-fx)+buf[4*(r-start)+k]as f64*fx;
                tile[(j*tw+i)*4+k]=(line(&first)*(1.-fy)+line(&second)*fy).round()as u8;
            }
        }
    }
    Ok(tile)
}
fn light(v:u8)->f64{
    let x=f64::from(v)/255.;
    if x<=0.04045{x/12.92}else{libm::pow((x+0.055)/1.055,2.4)}
}
fn srgb(x:f32)->u8{
    let v=f64::from(x.clamp(0.,1.));
    let f=if v<=0.0031308f32 as f64{12.92*v}else{1.055*libm::pow(v,1./2.4)-0.055};
    (f*255.).round()as u8
}
fn weights(n:usize)->Vec<f32>{
    (0..n).map(|i|{
        let v=libm::sin(std::f64::consts::PI*(i as f64+0.5)/n as f64)as f32;v*v
    }).collect()
}
fn refine(parent:&mut File,previous:Size,dest:&mut File,[w,h]:Size,tile:Size,rect:Option<Rect>,
          generate:&impl Fn(Size,Size,Option<&[u8]>,&mut Budget<'_>)->Result<Vec<u8>>,b:&mut Budget<'_>)->Result<()>{
    let [tw,th]=tile;
    let (nx,ny)=(w.saturating_sub(tw).div_ceil(tw*3/4),h.saturating_sub(th).div_ceil(th*3/4));
    let mut band=vec![[0f32;5];w*th];let wx=weights(tw);let wy=weights(th);
    let lut=std::array::from_fn::<_,256,_>(|i|light(i as u8)as f32);
    let mut out=vec![0u8;w*4];
    dest.set_len(0)?;dest.rewind()?;
    for iy in 0..=ny{
        let y=origin(h,th,iy);
        for ix in 0..=nx{
            let x=origin(w,tw,ix);
            if rect.is_some_and(|[l,t,r,d]|x+tw<=l||x>=r||y+th<=t||y>=d){continue}
            let input=project(parent,previous,[x,y],tile,[w,h],b)?;
            let raw=generate([w,h],[x,y],Some(&input),b)?;
            for j in 0..th.min(h-y){
                b.charge(tw as u64*96,0)?;
                for i in 0..tw.min(w-x){
                    let at=((y+j)%th)*w+x+i;let scale=wx[i]*wy[j];let p=(j*tw+i)*4;
                    for k in 0..3{band[at][k]+=scale*lut[raw[p+k]as usize];}
                    band[at][3]+=scale*f32::from(raw[p+3]);band[at][4]+=scale;
                }
            }
        }
        let end=if iy==ny{h}else{origin(h,th,iy+1)};
        for v in y..end{
            b.charge(w as u64*160,0)?;
            if rect.is_some(){read(parent,v*w*4,&mut out,b)?;}
            for u in 0..w{
                let [r,g,d,a,m]=std::mem::take(&mut band[(v%th)*w+u]);
                if rect.is_some_and(|area|!inside(area,u,v)){continue}
                if !m.is_finite()||m<=0.{return Err("E_COVERAGE: skipped image window".into())}
                out[4*u]=srgb(r/m);out[4*u+1]=srgb(g/m);out[4*u+2]=srgb(d/m);
                if rect.is_none(){out[4*u+3]=(a/m).round()as u8;}
            }
            dest.write_all(&out)?;
        }
    }
    if dest.metadata()?.len()!=(w*h*4)as u64{return Err("E_INTEGRITY: incomplete canvas raster".into())}
    Ok(())
}

// Score only the authorized region on edits. A large untouched background
// cannot conceal a poor correction. Verify both raw files while scanning,
// including every original cell used by the existing scoped PNG instrument.
fn measure(output:&mut File,truth:&mut File,source:&mut Option<File>,spec:&Value,target:&Value,
           [w,h]:Size,rect:Option<Rect>,composition:bool,errors:&mut Value,b:&mut Budget<'_>)->Result<String>{
    let mut layout=composition.then(||layout::Frame::new(w));
    let mut produced=Sha256::new();let mut expected=Sha256::new();let mut original=Sha256::new();
    let mut actual=vec![0u8;w*4];let mut reference=actual.clone();let mut before=actual.clone();
    let mut seen=vec![[0i64;7];256];let mut cells=vec![(0f64,0usize);256];
    let mut above=vec![0f64;w];let mut previous=vec![0i64;w];
    let mut modified=0usize;let mut desired=0usize;let mut active=0usize;let mut translucent=0usize;
    let (mut rgb,mut luma,mut chroma,mut gradient)=(0.,0.,0.,0.);
    let mut worst=0f64;let mut edges=0usize;let mut change_error=0usize;
    let lut=std::array::from_fn::<_,256,_>(|i|light(i as u8));
    for y in 0..h{
        b.charge(w as u64*(if composition{536}else{480}),0)?;
        read(output,y*w*4,&mut actual,b)?;produced.update(&actual);
        read(truth,y*w*4,&mut reference,b)?;expected.update(&reference);
        if let Some(file)=source.as_mut(){read(file,y*w*4,&mut before,b)?;original.update(&before);}
        let mut left=0f64;let mut prior=0i64;
        for x in 0..w{
            let at=x*4;let a=&actual[at..at+4];let t=&reference[at..at+4];let s=&before[at..at+4];
            let cell=(y*16/h)*16+x*16/w;
            if let Some(frame)=layout.as_mut(){frame.record(x,y,cell,a); }
            let (r,g,d)=(i64::from(t[0]),i64::from(t[1]),i64::from(t[2]));
            let level=(54*r+183*g+19*d+128)>>8;
            let sums=&mut seen[cell];sums[0]+=1;sums[1]+=level;sums[2]+=level*level;
            if x>0{sums[3]+=(level-prior).abs();}if y>0{sums[4]+=(level-previous[x]).abs();}
            sums[5]+=r-g;sums[6]+=d-g;prior=level;previous[x]=level;
            let active_pixel=rect.is_none_or(|area|inside(area,x,y));
            if t[3]!=255||source.is_some()&&s[3]!=255{return Err("E_EVIDENCE: opaque booked reference".into())}
            if a[3]!=255{translucent+=1;}
            if source.is_some(){
                if s[3]!=a[3]||!active_pixel&&(a!=s||t!=s){return Err("E_PRESERVATION: protected pixel or alpha changed".into())}
                let changed=s!=a;let intended=s!=t;
                modified+=usize::from(changed);desired+=usize::from(intended);change_error+=usize::from(changed!=intended);
            }
            let delta=std::array::from_fn::<_,3,_>(|k|lut[a[k]as usize]-lut[t[k]as usize]);
            let y_error=0.2126*delta[0]+0.7152*delta[1]+0.0722*delta[2];
            if active_pixel{
                let colour=(delta[0].abs()+delta[1].abs()+delta[2].abs())/3.;
                active+=1;cells[cell].0+=colour;cells[cell].1+=1;
                rgb+=colour;luma+=y_error.abs();worst=worst.max(colour);
                for diff in delta{chroma+=(diff-y_error).abs()/6.;}
            }
            // Include both edges crossing the editable boundary.
            if x>0&&(active_pixel||rect.is_some_and(|area|inside(area,x-1,y))){gradient+=(y_error-left).abs()/2.;edges+=1;}
            if y>0&&(active_pixel||rect.is_some_and(|area|inside(area,x,y-1))){gradient+=(y_error-above[x]).abs()/2.;edges+=1;}
            left=y_error;above[x]=y_error;
        }
    }
    if target["raw"]!=format!("{:x}",expected.finalize())||target["detail"]["cells"]!=json!(seen)||
        source.is_some()&&spec["before"]!=format!("{:x}",original.finalize()){
        return Err("E_INTEGRITY: original or witnessed regional detail changed".into())
    }
    if active==0||edges==0||source.is_some()&&(desired==0||modified==0){return Err("E_COVERAGE: no effective image correction".into())}
    if let Some(frame)=layout{frame.finish(&seen,errors,b)?;}
    let mass=active as f64;
    errors["framePixels"]=json!(w*h);errors["areaPixels"]=json!(active);
    errors["frameRgb"]=json!(rgb/mass);errors["frameLight"]=json!(luma/mass);errors["frameChroma"]=json!(chroma/mass);
    errors["frameEdge"]=json!(gradient/edges as f64);errors["frameTranslucent"]=json!(translucent);
    errors["worstSample"]=json!(worst);errors["changeMap"]=json!(change_error as f64/mass);
    errors["worstRegion"]=json!(cells.iter().filter(|(_,n)|*n>0).map(|(sum,n)|*sum/(*n as f64)).fold(0.,f64::max));
    Ok(format!("{:x}",produced.finalize()))
}

fn edit_grid(session:&NativeSession,q:&Value,input:&mut Value,source:&mut File,frame:Size,tile:Size,
             channels:usize,rect:Rect,b:&mut Budget<'_>)->Result<(Vec<u8>,Vec<u8>)>{
    let [tw,th]=tile;
    let before=project(source,frame,[0,0],tile,tile,b)?;
    let mut mask=Vec::with_capacity(tw*th);
    for j in 0..th{for i in 0..tw{
        let pixel=|u:usize,extent:usize,grid:usize|((2*u+1)as u64*extent as u64/(2*grid)as u64)as usize;
        mask.push(u8::from(inside(rect,pixel(i,frame[0],tw),pixel(j,frame[1],th))));
    }}
    if !mask.contains(&1)||!mask.contains(&0){return Err("E_SHAPE: no protected or editable signed-grid sample".into())}
    let samples=(0..channels).flat_map(|k|before.chunks_exact(4).map(move|p|f32::from(p[k])/127.5-1.)).collect::<Vec<_>>();
    input["source"]=json!({"dtype":"f32le","shape":[1,channels,th,tw],"values":samples});
    input["editable"]=json!({"dtype":"f32le","shape":[1,1,th,tw],"values":mask});
    let prefix=session.source.reader.manifest().manifest.exports.keys()
        .find_map(|k|k.strip_suffix("/flow-source").filter(|s|s.starts_with("owned/"))).ok_or("E_INCOMPLETE: signed image operation")?;
    let graph=session.canvas_program(&format!("{prefix}/native-construction"),b)?;
    let labels=&graph["inputs"]["labels"]["shape"];
    let profile=json!({"construction":{"nodes":labels[1],"label_tokens":labels[2]}});
    let encoder=session.canvas_program(&format!("{prefix}/context"),b)?;
    let construction=json!({"region":operative::field(&q["canvas"],"region")?});
    crate::native_session::initial_acquisition::visual_fields(&construction,&profile,&encoder["tokenizer"]["merges"],input,b)?;
    Ok((before,mask))
}

pub(super) fn observe(session:&NativeSession,profile:u8,q:&Value,mut target_file:File,
                      (mut source,mut prev,mut next):(Option<File>,File,File),b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
    let plan=&q["canvas"];let target=&q["target"];let revision=session.source.revision();
    let frame=[axis(&plan["width"])?,axis(&plan["height"])?];
    let layout=session.canvas(&json!({"mode":"inspect","expected":revision}),b,cancel.clone())?;
    let tile=[axis(&layout["width"])?,axis(&layout["height"])?];
    let [tw,th]=tile;let [w,h]=frame;
    if w.min(h)<16||w.checked_mul(h).is_none_or(|n|!(1048576..=i32::MAX as usize/4).contains(&n))||
        w<=tw*2||h<=th*2||target["detail"]["width"]!=w||target["detail"]["height"]!=h{
        return Err("E_SHAPE: multi-window full-resolution reference required".into())
    }
    let rect=if source.is_some(){
        let m=&plan["rect"];let r=[axis(&m[0])?,axis(&m[1])?,axis(&m[2])?,axis(&m[3])?];
        if q["editionTarget"]!="protected-edit"||r[0]>=r[2]||r[2]>w||r[1]>=r[3]||r[3]>h{
            return Err("E_SCOPE: invalid authorized edit rectangle".into())
        }
        Some(r)
    }else{
        if q["editionTarget"]!="progressive-creation"{return Err("E_SCOPE: missing BEFORE original".into())}
        None
    };
    let rules=q.get("visualKnowledge").cloned().unwrap_or_else(||json!([]));
    let held=crate::native_program::value_bytes(&rules,b.limits.memory_bytes,0)?;
    let reopen=q.get("canvasEmission").is_some();
    let composition=q.get("compositionMeasurement").is_some();
    if composition&&(!reopen||q["compositionMeasurement"]!=true||source.is_some()||profile!=1){
        return Err("E_SCOPE: complete unedited Illustration composition required".into())
    }
    if reopen&&q["canvasEmission"]!="lossless-rgba-png/1"{return Err("E_SCOPE: progressive publication profile".into())}
    // The zlib encoder/decoder and their bounded I/O buffers replace the
    // refinement band, never coexist with a full-resolution image in memory.
    let band=(w as u64*(24*th as u64+64)+(tw*th)as u64*48+1048576).max(if reopen{4<<20}else{0});
    let edit=(tw*th)as u64*1024+1048576;
    let free=b.limits.memory_bytes.checked_sub(band.max(edit).saturating_add(held.saturating_mul(4)))
        .filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: image observation band or signed grid")?;
    b.with_memory_cap(free,|b|{
        // Also exercise the direct signed PNG exports, including correction
        // against a separately admitted public source and an exact mask.
        let (mut errors,grid_digest)={
            let (_,mut input)=session.production_inputs(profile,&q["case"],&q["seed"])?;
            if q.get("visualKnowledge").is_some(){input["visualKnowledge"]=rules.clone();}
            let mut op="produce/image";
            let grid=if let (Some(src),Some(area))=(source.as_mut(),rect){
                op="produce/image-edit";
                Some(edit_grid(session,q,&mut input,src,frame,tile,axis(&layout["channels"])?,area,b)?)
            }else{None};
            let mut request=json!({"operation":op,"seed":q["seed"]});request["inputs"]=input;
            let r=session.invoke_metered(&request,b,cancel.clone())?;
            if r["namespace"]!=session.source.namespace()||r["revision"]!=revision{return Err("E_STALE: changed image producer".into())}
            session.check_output_retention(&r["dependencies"],"local",cancel)?;
            let result=&r["result"];let pixels=phone_output::grid(result,b,cancel,tw,th)?;
            let construction=array(&result["objects"],observation_capacity(b,1024)?)?.iter()
                .find(|x|x["id"]==result["construction"]).ok_or("E_INTEGRITY: completed image construction")?;
            let payload=&construction["payload"];
            if result["state"]!="unaccepted-candidate"||payload["source_revision"]!=revision||
                payload["raster"]["rgbaSha256"]!=format!("{:x}",Sha256::digest(&pixels)){
                return Err("E_INTEGRITY: corrected raster or production revision".into())
            }
            if let Some((before,mask))=grid{
                if payload["localizationAuthority"]!="proposal-only"{return Err("E_AUTHORITY: mask authority changed".into())}
                let mut changed=false;
                for (i,(a,d)) in pixels.chunks_exact(4).zip(before.chunks_exact(4)).enumerate(){
                    if a[3]!=d[3]||mask[i]==0&&a!=d{return Err("E_PRESERVATION: protected signed-grid sample changed".into())}
                    changed|=a!=d;
                }
                if !changed{return Err("E_COVERAGE: no effective signed edit".into())}
            }
            (phone_output::visual(result,target,b,cancel)?,
                operative::digest_metered("production-probe",result,&mut |n|b.charge(n,0))?)
        };
        // The protected edit uses one full-size level. Plain text creation
        // uses the signed layout then the same dyadic levels and regional
        // Knowledge as Studio. Structured composition and repair plans are
        // NOT represented by this plain-brief observer.
        let seed=format!("{:x}",Sha256::digest(b"0"));
        let regional=Value::Array(rules.as_array().ok_or("E_TYPE: visual rules")?.iter()
            .filter(|v|matches!(v["profile"].as_str(),Some("K02"|"K04"))).cloned().collect());
        let instruction=operative::field(&q["case"],"brief")?;
        if instruction.lines().any(|line|line.trim_start().starts_with('@')){return Err("E_SCOPE: structured composition needs separate review".into())}
        let generate=|[cw,ch]:Size,[x,y]:Size,input:Option<&[u8]>,b:&mut Budget<'_>|->Result<Vec<u8>>{
            let mut request=json!({"mode":if input.is_some(){"refine"}else{"layout"},"expected":revision,
                "width":cw,"height":ch,"x":x,"y":y,"seed":seed,"instruction":instruction,
                "knowledge":if input.is_some(){&regional}else{&rules},
                "progressiveFrame":{"schema":"asterion.progressive-frame/1","revision":revision,
                    "width":w,"height":h,"window":tile}});
            if let Some(bytes)=input{
                use std::fmt::Write as _;
                let mut hex=String::with_capacity(bytes.len()*2);
                for v in bytes{write!(&mut hex,"{v:02x}")?;}
                request["rgba"]=Value::String(hex);
            }
            let r=session.canvas(&request,b,cancel.clone())?;
            if r["revision"]!=revision||r["width"]!=tw||r["height"]!=th||r["qualityAccepted"]!=false{
                return Err("E_INTEGRITY: signed image window".into())
            }
            crate::native_session::canvas::bytes(operative::field(&r,"rgba")?,tw*th*4)
        };
        if let Some(src)=source.as_mut(){
            refine(src,frame,&mut prev,frame,tile,rect,&generate,b)?;
        }else{
            prev.write_all(&generate(frame,[0,0],None,b)?)?;
            let mut levels=vec![frame];let mut previous=tile;let mut size=frame;
            while size[0]>tw*2||size[1]>th*2{
                size=[size[0].div_ceil(2),size[1].div_ceil(2)];levels.push(size);
            }
            for level in levels.into_iter().rev(){
                refine(&mut prev,previous,&mut next,level,tile,None,&generate,b)?;
                std::mem::swap(&mut prev,&mut next);previous=level;
            }
        }
        let raster=measure(&mut prev,&mut target_file,&mut source,plan,target,frame,rect,composition,&mut errors,b)?;
        let export=if reopen{
            let (sha,bytes)=progressive_png::verify(&mut prev,&mut next,frame,&raster,b)?;
            errors["verifiedPng"]=json!(1);
            Some(json!({"grid":grid_digest,"frame":frame,"rgbaSha256":raster,"pngSha256":sha,"pngBytes":bytes}))
        }else{None};
        let digest=if let Some(value)=export.as_ref(){operative::digest("phone-observed-publication/1",value)?}
            else{operative::digest("phone-observed-canvas/1",&json!([grid_digest,frame,raster]))?};
        errors["verifiedExport"]=json!(1);
        let mut answer=json!({"revision":revision,"outputDigest":digest,"errors":errors,
            "scope":"signed PNG and completed progressive canvas; plain brief, opaque raster, rectangular protection",
            "canonicalWrite":false,"qualityAccepted":false});
        if let Some(value)=export{
            answer["progressiveExport"]=value;
            answer["scope"]=json!("signed grid PNG and reopened progressive RGBA8 PNG; plain brief, opaque raster, rectangular protection");
        }
        if q.get("visualKnowledge").is_some(){answer["jointProducerSha256"]=q["producerSha256"].clone();}
        b.output(&answer)?;Ok(answer)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn coverage_matches_progressive_canvas(){
        assert_eq!((0..=3).map(|i|origin(173,64,i)).collect::<Vec<_>>(),vec![0,36,72,109]);
        assert_eq!(origin(63,64,0),0);
        assert!(inside([3,5,9,10],3,5));
        assert!(!inside([3,5,9,10],9,5));
        assert!(!inside([3,5,9,10],8,10));
        for code in 0u8..=255{assert_eq!(srgb(light(code)as f32),code);}
    }
}
