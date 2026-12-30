//! Region measurements in original raster coordinates. A window owns only
//! its core. The decoder supplies neighboring samples for derivatives so
//! changing the partition cannot introduce an edge at a window boundary.
use super::*;
use sha2::{Digest as _,Sha256};

fn index(q:&Value,key:&str,max:usize)->Result<usize>{
    q[key].as_u64().filter(|v|*v<=max as u64).map(|v|v as usize)
        .ok_or_else(||format!("E_RANGE: raster {key}").into())
}
impl NativeSession{
    pub(super) fn raster_survey(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||q["expected"]!=self.source.revision()||
            !matches!(self.source.reader.manifest().manifest.profile,Some(Profile::Executable(8|9)|Profile::Knowledge(1..=4))){
            return Err("E_PERMISSION: current signed visual Knowledge or analysis/creation receiver required".into())
        }
        let root=operative::field(q,"sha256")?;
        let _:Digest=root.parse()?;
        let width=index(q,"width",1<<20)?;let height=index(q,"height",1<<20)?;
        let step=index(q,"step",4096)?;
        if width==0||height==0||!step.is_power_of_two(){return Err("E_SHAPE: raster pyramid".into())}
        let (w,h)=(width.div_ceil(step),height.div_ceil(step));
        let x=index(q,"x",w)?;let y=index(q,"y",h)?;
        let cw=index(q,"cw",320)?;let ch=index(q,"ch",320)?;
        if cw==0||ch==0||x+cw>w||y+ch>h{return Err("E_SHAPE: raster core".into())}
        let left=x.saturating_sub(4);let top=y.saturating_sub(4);
        let nx=(x+cw+4).min(w)-left;let ny=(y+ch+4).min(h)-top;
        let s=operative::field(q,"rgba")?;
        if s.len()!=nx*ny*8||!s.is_ascii(){return Err("E_INTEGRITY: raster halo extent".into())}
        let chromatic=q["chromaLift"]==true&&step==1;
        let _held=self.reserve_external((nx*ny*(48+if chromatic{16}else{0})+262144)as u64)?;
        b.charge((nx*ny*520)as u64,0)?;
        let mut pixels=Vec::with_capacity(nx*ny);
        for p in s.as_bytes().chunks_exact(8){
            let read=|i:usize|->Result<f64>{Ok(u8::from_str_radix(std::str::from_utf8(&p[i..i+2])?,16)? as f64/255.)};
            let r=read(0)?;let g=read(2)?;let blue=read(4)?;
            pixels.push([r,g,blue,0.2126*r+0.7152*g+0.0722*blue,read(6)?]);
        }
        // Separable binomial low pass. A second 3x3 neighbourhood
        // samples the filtered field. Both stencils fit in the halo.
        let mut smooth=vec![0f64;nx*ny];
        let mut lift:crate::visual_lift::Moments=[[0.;28];4];
        let mut chroma_lift=[[[0.;28];4];2];
        let mut smooth_chroma=if chromatic{vec![[0.;2];nx*ny]}else{Vec::new()};
        if step==1{
            b.charge((nx*ny*(300+if chromatic{600}else{0}))as u64,0)?;
            for j in 0..ny{
                b.check()?;
                for i in 0..nx{
                    let mut sum=0.;let mut weight=0.;let mut opponent=[0.;2];
                    for dy in -1isize..=1{for dx in -1isize..=1{
                        let p=pixels[(j as isize+dy).clamp(0,ny as isize-1)as usize*nx+
                            (i as isize+dx).clamp(0,nx as isize-1)as usize];
                        let k=p[4]*(if dy==0{2.}else{1.})*(if dx==0{2.}else{1.});
                        sum+=k*p[3];weight+=k;
                        if chromatic{let v=crate::visual_lift::opponent([p[0],p[1],p[2]]);for c in 0..2{opponent[c]+=k*v[c];}}
                    }}
                    smooth[j*nx+i]=sum/weight.max(1e-12);
                    if chromatic{smooth_chroma[j*nx+i]=opponent.map(|v|v/weight.max(1e-12));}
                }
            }
        }
        let mut stats=[[0f64;14];16];
        let mut activity=0.;let mut detail=0.;
        let mut focus=[0f64;16];
        let mut colour_counts=[[0u64;256];3];let mut visible=0u64;
        for j in y..y+ch{
            b.check()?;
            for i in x..x+cw{
                let p=pixels[(j-top)*nx+i-left];
                if p[4]==0.{continue}
                if chromatic{
                    visible+=1;
                    for c in 0..3{colour_counts[c][(p[c]*255.).round()as usize]+=1;}
                }
                let at=|dx:isize,dy:isize|{
                    let a=(i as isize+dx).clamp(0,w as isize-1)as usize;
                    let z=(j as isize+dy).clamp(0,h as isize-1)as usize;
                    let t=pixels[(z-top)*nx+a-left];if t[4]==0.{p}else{t}
                };
                let (l,r,u,d)=(at(-1,0),at(1,0),at(0,-1),at(0,1));
                let (gx,gy)=(r[3]-l[3],d[3]-u[3]);
                let grad=gx*gx+gy*gy;
                let axis=if gx.abs()>2.*gy.abs(){0}else if gy.abs()>2.*gx.abs(){1}else if gx*gy<0.{2}else{3};
                let fine=p[3]-0.25*(l[3]+r[3]+u[3]+d[3]);
                let broad=p[3]-0.25*(at(-4,0)[3]+at(4,0)[3]+at(0,-4)[3]+at(0,4)[3]);
                let chroma=((r[0]-l[0]-gx).powi(2)+(d[2]-u[2]-gy).powi(2))*0.5;
                if step==1&&i>=2&&j>=2&&i+2<w&&j+2<h{
                    crate::visual_lift::observe(&mut lift,|dx,dy|
                        smooth[((j-top)as isize+dy)as usize*nx+((i-left)as isize+dx)as usize],p[3],p[4]);
                    if chromatic{
                        let target=crate::visual_lift::opponent([p[0],p[1],p[2]]);
                        for c in 0..2{crate::visual_lift::observe(&mut chroma_lift[c],|dx,dy|
                            smooth_chroma[((j-top)as isize+dy)as usize*nx+((i-left)as isize+dx)as usize][c],target[c],p[4]);}
                    }
                }
                let cell=(4*j/h)*4+4*i/w;
                let row=&mut stats[cell];
                for (k,v) in [1.,p[0],p[1],p[2],fine*fine,broad*broad,fine*broad,chroma,
                    gx*gy,p[3]*p[3]].into_iter().enumerate(){row[k]+=p[4]*v;}
                row[10+axis]+=grad*p[4];
                activity+=grad;detail+=fine.abs();
                focus[4*(j-y)/ch*4+4*(i-x)/cw]+=fine.abs()+chroma+grad;
            }
        }
        let best=(0..16).max_by(|&a,&z|focus[a].total_cmp(&focus[z])).unwrap_or(0);
        let landmarks=if step==1&&q["landmarks"]==true{
            crate::visual_landmarks::detect(&pixels,nx,[left,top],[x,y,cw,ch],[w,h],b)?
        }else{json!([])};
        let mut result=json!({"landmarks":landmarks,"sha256":root,"x":x,"y":y,"cw":cw,"ch":ch,"step":step,"schema":1,
            "lift":lift,"pixelDigest":format!("{:x}",Sha256::digest(s.as_bytes())),"cells":stats,
            "energy":activity/(cw*ch)as f64,"detail":detail/(cw*ch)as f64,
            "focus":[(x+cw*(2*(best%4)+1)/8)*step,(y+ch*(2*(best/4)+1)/8)*step]});
        if chromatic{
            result["chromaLift"]=json!(chroma_lift);
            // Exact visible source colours, each native core pixel once.
            // Halo samples contribute only to derivatives, never this CDF.
            result["nativeColourHistogram"]=json!({"schema":"asterion.native-rgb-histogram/1",
                "corePixels":cw*ch,"visible":visible,"counts":colour_counts.iter().map(|r|r.as_slice()).collect::<Vec<_>>()});
        }
        if step==1&&q["landmarks"]==true{
            // Reserve the actual incumbent survey output before optional
            // chromatic acquisition, including its signed representation.
            let base=crate::native_program::canonical_extent(&result,b.limits.memory_bytes,0)?.1;
            let remaining=b.limits.output_bytes.saturating_sub(b.output_bytes);
            let output_reserve=base.div_ceil(64).saturating_add(128);
            let limit=b.limits.work;
            if base.saturating_add(16*1024)<=remaining&&output_reserve<limit.saturating_sub(b.work){
                b.limits.work=limit-output_reserve;
                let extra=crate::visual_landmarks::detect_chromatic(&pixels,nx,[left,top],[x,y,cw,ch],[w,h],b);
                b.limits.work=limit;
                let extra=extra?;
                if crate::native_program::canonical_extent(&extra,b.limits.memory_bytes,0).is_ok_and(|(_,n)|base.saturating_add(n).saturating_add(128)<=remaining){
                    result["chromaticLandmarks"]=extra;
                }
            }
        }
        if chromatic{
            let existing=crate::native_program::canonical_extent(&result,b.limits.memory_bytes,0)?.1;
            let reserve=existing.div_ceil(64).saturating_add(256);let limit=b.limits.work;
            if existing.saturating_add(16_384)<=b.limits.output_bytes.saturating_sub(b.output_bytes)&&reserve<limit.saturating_sub(b.work){
                b.limits.work=limit-reserve;
                let measured=crate::visual_structure::contour::original_window(&pixels,nx,[left,top],[x,y,cw,ch],[w,h],b);
                b.limits.work=limit;
                if let Some(measured)=measured?{
                    if crate::native_program::canonical_extent(&measured,b.limits.memory_bytes,0).is_ok_and(|(_,n)|existing.saturating_add(n).saturating_add(128)<=b.limits.output_bytes.saturating_sub(b.output_bytes)){
                        result["nativeContourHistogram"]=measured;
                    }
                }
            }
        }
        b.output(&result)?;Ok(result)
    }
}
