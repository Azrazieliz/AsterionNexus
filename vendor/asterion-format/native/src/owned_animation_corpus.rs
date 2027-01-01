//! Native supervision from authenticated original presentation windows.
//! Pixels establish observed change, not physical 3D geometry or semantic truth.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,
    owned_artwork_flow::{Acquired,encoder,coordinates},owned_inference::{self,Budget as Numeric,Tensor},
    owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::Arc};
#[path="owned_animation_appearance_memory.rs"]pub(crate) mod appearance_memory;
const ROLES:[&str;7]=["temporal-codec","temporal-flow","native-conditioning","spatial-motion","spatial-construction","artwork-correspondence","edit-localization"];
pub(crate) fn enabled(a:&Value)->bool{a["profile"]=="E04"&&a["source"]["purpose"]=="owned-animation-corpus-acquisition"}
fn rec(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
fn axes(t:&Tensor)->Result<(usize,usize,usize)>{
    match t.shape.as_slice(){[1,4,f,h,w] if *f>1&&*h>1&&*w>1=>Ok((*f,*h,*w)),_=>Err("E_SHAPE: actual animation NCTHW RGBA".into())}
}
fn actual_source(row:&Value)->Result<&Value>{
    let mut receipts=row["preparation"].as_array().ok_or("E_EVIDENCE: original animation preparation")?.iter().filter(|r|r["fields"]["media"]=="/media"&&r["fields"]["valid"]=="/valid");
    let r=receipts.next().ok_or("E_EVIDENCE: actual original video preparation")?;
    let o=&r["sourceObservation"];let h=operative::field(o,"sha256")?;
    if receipts.next().is_some()||h.len()!=64||o["decodedSourceSha256"]!=h||o["modality"]!="video"||
       (o["interpretation"]!="actual-decoded-source"&&!(o["interpretation"]=="source-derived-authored-spatial-render"&&o["mime"]=="model/gltf-binary"&&
           o["nativeMetadata"]["nativeSpatialMotion"]==crate::owned_spatial_rotation::MARKER))||o["claimsCanonicalTruth"]!=false||
       o["clock"]["digestCoversFullSource"]!=true||o["window"]["paddingIsObserved"]!=false||
       o["clock"]["frameClockDigest"].as_str().is_none_or(|v|v.len()!=64)||
       row["evidence"].as_array().is_none_or(|v|!v.iter().any(|e|e==h)){
        return Err("E_EVIDENCE: exact original video and presentation clock required".into());
    } Ok(o)
}
fn mask(media:&Tensor,valid:&Tensor)->Result<()>{
    let(f,h,w)=axes(media)?;let plane=f*h*w;
    if valid.shape!=media.shape||media.values.iter().any(|v|!v.is_finite()||!(-1.0..=1.0).contains(v))||
        valid.values.iter().any(|v|*v!=0.&&*v!=1.)||
        (1..4).any(|c|valid.values[c*plane..(c+1)*plane]!=valid.values[..plane])||
        !valid.values[..plane].contains(&1.){
        return Err("E_EVIDENCE: actual same-grid animation validity".into());
    }Ok(())
}
fn adjacent(media:&Tensor,valid:&Tensor,axis:usize,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let mut shape=media.shape.clone();shape[axis]-=1;
    let stride:usize=shape[axis+1..].iter().product();let slab=stride*shape[axis];
    let count=owned_inference::extent(&shape)?;
    b.charge(count as u64*8+1,0)?;
    let mut delta=Vec::with_capacity(count);let mut support=Vec::with_capacity(count);
    for i in 0..count{if i%4096==0{b.check()?;}let a=i+i/slab*stride;let z=a+stride;
        delta.push(media.values[z]-media.values[a]);support.push(valid.values[a].min(valid.values[z]));}
    Ok((rec(&shape,delta),rec(&shape,support)))
}
fn known_opening(media:&Tensor,valid:&Tensor,paired:bool)->Result<(Value,usize)>{
    let(f,h,w)=axes(media)?;let plane=h*w;
    if media.shape!=valid.shape{return Err("E_SHAPE: known animation prefix validity".into());}
    let next=usize::from(paired && valid.values[plane..2*plane].contains(&1.));
    let mut pixels=Vec::with_capacity(4*plane);
    for c in 0..4{let start=(c*f+next)*plane;pixels.extend_from_slice(&media.values[start..start+plane]);}
    Ok((rec(&[1,4,h,w],pixels),next+1))
}
fn latent_mask(v:&Tensor,shape:&[usize],b:&mut Budget<'_>)->Result<Value>{
    let(f,h,w)=axes(v)?;let [1,c,lf,lh,lw]=shape else{return Err("E_SHAPE: actual animation latent".into())};
    let n=owned_inference::extent(shape)?;b.charge((n+f*h*w)as u64*8+1,0)?;
    let mut p=Vec::new();
    for t in 0..*lf{for y in 0..*lh{b.check()?;for x in 0..*lw{
        let (a,z)=(t*f/lf,((t+1)*f).div_ceil(*lf).min(f));
        let (j,k)=(y*h/lh,((y+1)*h).div_ceil(*lh).min(h));
        let (l,r)=(x*w/lw,((x+1)*w).div_ceil(*lw).min(w));
        let mut sum=0.;for t in a..z{for y in j..k{for x in l..r{sum+=v.values[(t*h+y)*w+x];}}}
        p.push(sum/((z-a)*(k-j)*(r-l)) as f32);
    }}}
    let mut out=Vec::with_capacity(n);for _ in 0..*c{out.extend_from_slice(&p);}Ok(rec(shape,out))
}
/// Sample a regular temporal training grid using only the actual declared
/// presentation holds. No optical interpolation, invented missing samples or
/// reference-frame leakage. Keep the source rational clock separately.
fn held_presentation(media:&Tensor,valid:&Tensor,clock:&Value,b:&mut Budget<'_>)->Result<(Tensor,Tensor,Vec<f64>,Value)>{
    use num_bigint::BigInt;
    use crate::operative::contracts::Rational;
    let (f,h,w)=axes(media)?;let plane=h*w;
    let positions:Vec<Rational>=serde_json::from_value(clock["positions"].clone())?;
    let durations:Vec<Rational>=serde_json::from_value(clock["durations"].clone())?;
    if positions.len()!=durations.len()||positions.len()<2||positions.len()>f{return Err("E_CLOCK: native temporal hold window".into());}
    for i in 0..positions.len(){positions[i].validate()?;durations[i].validate()?;
        if positions[i].numerator<0||durations[i].numerator<0||i>0&&positions[i-1].compare(&positions[i])?.is_gt(){return Err("E_CLOCK: native presentation order".into());}}
    let pair=|r:Rational|(BigInt::from(r.numerator),BigInt::from(r.denominator));
    let add=|a:Rational,d:Rational|{let(an,ad)=pair(a);let(dn,dd)=pair(d);(&an*&dd+&dn*&ad,ad*dd)};
    let (start_n,start_d)=pair(positions[0]);let(last_n,last_d)=add(*positions.last().unwrap(),*durations.last().unwrap());
    if &last_n*&start_d<=&start_n*&last_d{return Err("E_CLOCK: no actual positive presentation extent".into());}
    let bytes=media.values.len()as u64*8;
    if bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact temporal presentation projection".into());}
    let mut samples=vec![0f32;media.values.len()];let mut support=vec![0f32;valid.values.len()];let mut times=Vec::with_capacity(f);let mut map=Vec::with_capacity(f);let mut targets=Vec::with_capacity(f);
    let first=positions[0].numerator as f64/positions[0].denominator as f64;
    let final_position=*positions.last().unwrap();let final_duration=*durations.last().unwrap();
    let end=final_position.numerator as f64/final_position.denominator as f64+final_duration.numerator as f64/final_duration.denominator as f64;
    let denom=&start_d*&last_d*BigInt::from(f);
    for t in 0..f{b.check()?;b.charge(plane as u64*16+128,0)?;
        let num=&start_n*&last_d*BigInt::from(f-t)+&last_n*&start_d*BigInt::from(t);
        let mut selected=None;
        for i in 0..positions.len(){let (pn,pd)=pair(positions[i]);let (en,ed)=add(positions[i],durations[i]);
            // The latest actual frame owns its declared hold; gaps remain
            // unknown rather than being reconstructed from adjacent pixels.
            if &pn*&denom<=&num*&pd&&&num*&ed<&en*&denom{selected=Some(i);}
        }
        if let Some(i)=selected{for c in 0..4{let src=(c*f+i)*plane;let dst=(c*f+t)*plane;
            samples[dst..dst+plane].copy_from_slice(&media.values[src..src+plane]);support[dst..dst+plane].copy_from_slice(&valid.values[src..src+plane]);}}
        times.push(first+(end-first)*t as f64/f as f64);map.push(selected);targets.push(json!({"numerator":num.to_string(),"denominator":denom.to_string()}));
    }
    let observed=json!({"schema":"asterion.e04-exact-presentation-holds/1","sourceFrameClockDigest":clock["frameClockDigest"],"sourceFrame":map,"firstFrame":clock["firstFrame"],
        "uniformTimes":targets,"interpolatedPixels":false,"unobservedGapsAreUnknown":true});
    let sample=Tensor::new(media.shape.clone(),samples)?;let mask=Tensor::new(valid.shape.clone(),support)?;
    Ok((sample,mask,times,observed))
}
// Actual frame-zero conditioning and observed changes. Unknown/padded future
// samples never count as a stationary pixel, edit label or movement target.
fn evidence(media:&Tensor,v:&Tensor,times:&[f64],b:&mut Budget<'_>)->Result<(Value,Value,Value,Value)>{
    let(f,h,w)=axes(media)?;let p=h*w;if times.len()<2||times.len()>f||times.windows(2).any(|x|!x[0].is_finite()||!x[1].is_finite()||x[1]<x[0]){return Err("E_EVIDENCE: actual distinct video presentation instants".into());}let mut image=Vec::with_capacity(4*p);
    for c in 0..4{image.extend_from_slice(&media.values[c*f*p..c*f*p+p]);}
    let mut activity=vec![0f32;p];let mut support=vec![0f32;p];let mut weight=0f64;let mut cx=0f64;let mut cy=0f64;
    let mut observations=0u64;let mut delta_sum=0f64;let mut timed_delta=0f64;let mut time_sum=0f64;
    b.charge((f*p*40) as u64+1,0)?;
    for y in 0..h{b.check()?;for x in 0..w{let i=y*w+x;
        if v.values[i]==0.{continue;}
        for t in 1..times.len(){let a=(t-1)*p+i;let z=t*p+i;if v.values[a]==0.||v.values[z]==0.{continue;}
            support[i]=1.;let d=(0..4).map(|c|(media.values[c*f*p+z]-media.values[c*f*p+a]).abs()).sum::<f32>()/8.;
            activity[i]=activity[i].max(d);delta_sum+=d as f64;if times[t]>times[t-1]{timed_delta+=d as f64;time_sum+=times[t]-times[t-1];}observations+=1;
        }
        let d=activity[i]as f64;weight+=d;cx+=d*(x as f64+0.5)/w as f64;cy+=d*(y as f64+0.5)/h as f64;
    }}
    let mean=if observations>0{delta_sum/observations as f64}else{0.};
    let observation=json!({"kind":"observed-pixel-change","mean":mean,"changePerSecond":(time_sum>0.).then(||timed_delta/time_sum),"support":observations,
        "changeCenterX":(weight>0.).then(||cx/weight),"changeCenterY":(weight>0.).then(||cy/weight)});
    Ok((rec(&[1,4,h,w],image),rec(&[1,1,h,w],activity),rec(&[1,1,h,w],support),observation))
}
// Examine the actual prepared canvas, not an unrelated 32x32 thumbnail.
// A coarse search proposes displacement only; the final match and reverse
// match both use consecutive pixels. The compact 4x4 regional *language*
// remains unchanged so existing acquired token graphs remain compatible.
enum MotionPixels<'a>{Training{media:&'a Tensor,valid:&'a Tensor},Generated(&'a [u8]),
    Reader(&'a dyn Fn(usize,usize)->Option<[f32;4]>)}
// Local shape and colour are the reusable correspondence representation.
// A single achromatic affine illumination law may explain exposure/contrast
// changes, but independent per-channel fitting would erase material identity.
#[derive(Clone,Copy)]
struct MotionSignature{mean:f64,sigma:f64}
impl MotionSignature{
    fn luminance(p:[f32;4])->f64{0.2126*p[0]as f64+0.7152*p[1]as f64+0.0722*p[2]as f64}
    fn new(patch:&[[f32;4];25])->Self{
        let mean=patch.iter().map(|p|Self::luminance(*p)).sum::<f64>()/25.;
        let sigma=libm::sqrt(patch.iter().map(|p|(Self::luminance(*p)-mean).powi(2)).sum::<f64>()/25.);
        Self{mean,sigma}
    }
    fn cost(self,source:&[[f32;4];25],observed:&[[f32;4];25])->f64{
        let raw=source.iter().zip(observed).map(|(a,z)|(0..4).map(|c|(a[c]-z[c]).abs()as f64).sum::<f64>()).sum::<f64>();
        let target=Self::new(observed);
        if self.sigma<0.035||target.sigma<0.035{return raw;}
        let gain=target.sigma/self.sigma;let scale=libm::sqrt(gain);
        let offset=target.mean-gain*self.mean;
        // Symmetric residual in common contrast coordinates. The same
        // scalar law applies to all pigments; alpha is never relit.
        // Penalize very different appearance rather than declare colour
        // arbitrary, and keep the raw match when no correction is needed.
        let penalty=2.*libm::log(gain).abs()+2.*(offset/scale).abs();
        let normalized=source.iter().zip(observed).map(|(a,z)|{
            (0..3).map(|c|(gain*a[c]as f64+offset-z[c]as f64).abs()/scale).sum::<f64>()+(a[3]-z[3]).abs()as f64
        }).sum::<f64>()+penalty;
        raw.min(normalized)
    }
}
struct MotionRaster<'a>{pixels:MotionPixels<'a>,frames:usize,h:usize,w:usize}
impl MotionRaster<'_>{
    fn pixel(&self,t:usize,pixel:usize)->Option<[f32;4]>{
        let plane=self.h*self.w;
        let at=t*plane+pixel;
        match &self.pixels{
            MotionPixels::Training{media,valid}=>{
                if valid.values[at]!=1.||media.values[3*self.frames*plane+at]<0.{return None;}
                Some(std::array::from_fn(|c|media.values[c*self.frames*plane+at]))
            }
            MotionPixels::Reader(read)=>read(t,pixel),
            MotionPixels::Generated(rgba)=>{
                let pixel=&rgba[at*4..at*4+4];
                if pixel[3]<128{return None;}
                Some(std::array::from_fn(|c|pixel[c]as f32/127.5-1.))
            }
        }
    }
    fn patch(&self,t:usize,xy:[i64;2],stride:i64)->Option<[[f32;4];25]>{
        let [x,y]=xy;
        if x<2*stride||y<2*stride||x+2*stride>=self.w as i64||y+2*stride>=self.h as i64{return None;}
        let mut sample=[[0.;4];25];
        let mut n=0;
        for dy in -2..=2{for dx in -2..=2{
            let at=(y+dy*stride)as usize*self.w+(x+dx*stride)as usize;
            sample[n]=self.pixel(t,at)?;
            n+=1;
        }}
        let spread=sample.iter().map(|p|(0..3).map(|c|(p[c]-sample[12][c]).abs()).sum::<f32>()).sum::<f32>();
        (spread>=0.8).then_some(sample)
    }
    fn best(&self,from:usize,to:usize,point:[i64;2],b:&mut Budget<'_>)->Result<Option<([i64;2],f64)>>{
        // Search the actual supported raster at a coarse spacing, not a
        // fixed quarter-image displacement envelope. Retain multiple
        // distinct hypotheses when coarse texture aliases; a finer sample
        // must independently establish the eventual identity.
        let mut stride=((self.w.max(self.h).div_ceil(32)).next_power_of_two())as i64;
        let mut seeds=vec![[0i64;2]];let mut first=true;
        loop{
            let pixel_step=(stride/2).max(1);
            let mut candidates=Vec::new();
            if let Some(source)=self.patch(from,point,pixel_step){
                let descriptor=MotionSignature::new(&source);
                let mut visited=std::collections::BTreeSet::new();
                // All candidate centres must leave real patch support.
                let lo=[(2*pixel_step-point[0]).div_euclid(stride),
                        (2*pixel_step-point[1]).div_euclid(stride)];
                let hi=[(self.w as i64-1-2*pixel_step-point[0]).div_euclid(stride),
                        (self.h as i64-1-2*pixel_step-point[1]).div_euclid(stride)];
                for seed in &seeds{
                    let center=seed.map(|n|n.div_euclid(stride));
                    let (xmin,xmax,ymin,ymax)=if first{(lo[0],hi[0],lo[1],hi[1])}else{
                        ((center[0]-4).max(lo[0]),(center[0]+4).min(hi[0]),(center[1]-4).max(lo[1]),(center[1]+4).min(hi[1]))
                    };
                    for y in ymin..=ymax{b.check()?;for x in xmin..=xmax{
                        let d=[x*stride,y*stride];
                        if !visited.insert(d){continue;}
                        b.charge(768,0)?;
                        let Some(observed)=self.patch(to,[point[0]+d[0],point[1]+d[1]],pixel_step)else{continue;};
                        candidates.push((descriptor.cost(&source,&observed),d));
                    }}
                }
            }
            candidates.sort_unstable_by(|a,z|a.0.total_cmp(&z.0).then_with(||a.1.cmp(&z.1)));
            if stride==1{return Ok(candidates.first().and_then(|&(cost,d)|{
                let runner=candidates.get(1)?.0;
                let margin=runner-cost;
                (cost<18.8&&margin>=0.58).then_some((d,margin*127.5/100.))
            }));}
            let mut next=Vec::<[i64;2]>::new();
            for (_,d) in candidates{
                if next.iter().any(|q|(q[0]-d[0]).abs().max((q[1]-d[1]).abs())<=stride){continue;}
                next.push(d);if next.len()==3{break;}
            }
            if !next.is_empty(){seeds=next;}
            first=false;stride/=2;
        }
    }
    fn reciprocal(&self,from:usize,to:usize,point:[i64;2],b:&mut Budget<'_>)->Result<Option<([f64;2],f64)>>{
        let Some((f,margin))=self.best(from,to,point,b)?else{return Ok(None);};
        let Some((r,back_margin))=self.best(to,from,[point[0]+f[0],point[1]+f[1]],b)?else{return Ok(None);};
        if (f[0]+r[0]).abs()+(f[1]+r[1]).abs()>1{return Ok(None);}
        let extent=[self.w as f64,self.h as f64];
        Ok(Some((std::array::from_fn(|axis|(f[axis]-r[axis])as f64*0.5/extent[axis]),margin.min(back_margin))))
    }
    fn region(&self,from:usize,to:usize,k:usize,b:&mut Budget<'_>)->Result<Option<([f64;2],f64,[i64;2])>>{
        let centre=[((2*(k%4)+1)*self.w/8)as i64,((2*(k/4)+1)*self.h/8)as i64];
        if let Some((v,m))=self.reciprocal(from,to,centre,b)?{return Ok(Some((v,m,centre)));}
        // An illustration's eyes, edges or fabric may not coincide with a
        // fixed regional centre. Rank nearby actual textured anchors, and
        // retry at the strongest one rather than inventing a zero vector.
        let dx=(self.w/16).max(1)as i64;let dy=(self.h/16).max(1)as i64;
        let mut best=None::<(f32,[i64;2])>;
        for y in -1..=1{for x in -1..=1{
            if x==0&&y==0{continue;}
            b.charge(250,0)?;
            let anchor=[centre[0]+x*dx,centre[1]+y*dy];
            let Some(patch)=self.patch(from,anchor,1)else{continue;};
            let spread=patch.iter().map(|p|(0..3).map(|c|(p[c]-patch[12][c]).abs()).sum::<f32>()).sum::<f32>();
            if best.is_none_or(|(old,_)|spread>old){best=Some((spread,anchor));}
        }}
        let Some((_,anchor))=best else{return Ok(None);};
        Ok(self.reciprocal(from,to,anchor,b)?.map(|(v,m)|(v,m,anchor)))
    }
    fn visible_region(&self,t:usize,k:usize,b:&mut Budget<'_>)->Result<bool>{
        for y in (k/4)*self.h/4..(k/4+1)*self.h/4{
            b.charge(self.w.div_ceil(4)as u64*4+1,0)?;
            for x in (k%4)*self.w/4..(k%4+1)*self.w/4{
                if self.pixel(t,y*self.w+x).is_some(){return Ok(true);}
            }
        }Ok(false)
    }

}
fn correspondence(media:&Tensor,v:&Tensor,times:&[f64],b:&mut Budget<'_>)->Result<(Value,Value,Value)>{
    let(f,h,w)=axes(media)?;let p=h*w;
    let raster=MotionRaster{pixels:MotionPixels::Training{media,valid:v},frames:f,h,w};
    let mut sums=[[0f64;2];16];let mut counts=[0usize;16];let mut rows=Vec::new();
    for t in 1..times.len(){b.check()?;let mut regions=Vec::new();
        for k in 0..16{
            let observation=raster.region(t-1,t,k,b)?.map(|(vector,margin,anchor)|{
                counts[k]+=1;sums[k][0]+=vector[0];sums[k][1]+=vector[1];
                json!({"displacement":vector,"distinctMatchMargin":margin,"sourceAnchorPixels":anchor})
            });
            regions.push(observation);
        }
        rows.push(json!({"from":times[t-1],"to":times[t],"regions":regions}));
    }
    let direction=counts.iter().enumerate().map(|(i,n)|
        if *n==0{Value::Null}else{json!([((sums[i][0]/ *n as f64)*1000.).round() as i32,((sums[i][1]/ *n as f64)*1000.).round() as i32,*n])}).collect::<Vec<_>>();
    let mut appearance=Vec::new();
    b.charge((p as u64).checked_mul(16).ok_or("E_LIMIT: opening raster aggregation")?,0)?;
    for k in 0..16{let mut rgba=[0u64;3];let mut n=0u64;
        for y in (k/4)*h/4..(k/4+1)*h/4{b.check()?;for x in (k%4)*w/4..(k%4+1)*w/4{
            let at=y*w+x;
            if v.values[at]==1.&&media.values[3*f*p+at]>=0.{
                n+=1;
                for c in 0..3{rgba[c]+=((media.values[c*f*p+at]+1.)*127.5).round().clamp(0.,255.)as u64;}
            }
        }}
        // Preserve the established compact graph's support scale (0..64):
        // its meaning is observed coverage, rather than a fixed raster.
        let region=( (k/4+1)*h/4-(k/4)*h/4 )*((k%4+1)*w/4-(k%4)*w/4);
        appearance.push(if n==0{Value::Null}else{json!([rgba[0]/n,rgba[1]/n,rgba[2]/n,(n as f64*64./region as f64).round().max(1.)as u64])});
    }
    Ok((json!({"kind":"reversible-screen-correspondence","grid":[4,4],"intervals":rows,"cameraMotionKnown":false,
        "measuredCanvas":[w,h],"finalSample":"consecutive-prepared-canvas-pixels","correspondenceRepresentation":"photometric-shared-luminance-reciprocal-branches/1","previewUsedAsEvidence":false}),
        json!({"kind":"motion","displacementMilliAndSupport":direction}),json!({"kind":"opening-spatial-raster","rgbAndSupport":appearance})))
}
/// A prepared media window, not a provider handle or a stage label, is
/// the unit of reusable motion observation. Include every actual projected
/// float and validity bit: changed sampling, alpha or rational clock support
/// must never incorrectly reuse a prior observation.
fn correspondence_identity(source:&Value,media:&Tensor,valid:&Tensor,times:&[f64],b:&mut Budget<'_>)->Result<Value>{
    use sha2::{Digest,Sha256};
    let mut hash=Sha256::new();hash.update(b"asterion.e04-exact-correspondence-raster/1");
    for tensor in [media,valid]{
        hash.update((tensor.shape.len()as u64).to_le_bytes());
        for extent in &tensor.shape{hash.update((*extent as u64).to_le_bytes());}
        hash.update((tensor.values.len()as u64).to_le_bytes());
        for block in tensor.values.chunks(4096){b.charge(block.len()as u64,0)?;b.check()?;for value in block{hash.update(value.to_le_bytes());}}
    }
    hash.update((times.len()as u64).to_le_bytes());
    for t in times{b.charge(1,0)?;hash.update(t.to_le_bytes());}
    Ok(json!({"schema":"asterion.e04-original-motion-observation-cache/1","original":source["sha256"],"clock":source["clock"],
        "window":source["window"],"selection":source["selection"],"projectedRasterAndMaskSha256":format!("{:x}",hash.finalize())}))
}
/// A private cache may only supply the exact native-produced compact facts.
/// The cache never reads or replaces a source grant, learns anything, or
/// changes the observation body submitted to the actual teacher.
pub(crate) type CorrespondenceMemo<'a>=dyn FnMut(&Value,Option<Value>,&mut Budget<'_>)->Result<Option<Value>>+'a;
fn observed_correspondence(source:&Value,media:&Tensor,valid:&Tensor,times:&[f64],remember:bool,
    memo:&mut CorrespondenceMemo<'_>,b:&mut Budget<'_>)->Result<(Value,Value,Value)>{
    if !remember{return correspondence(media,valid,times,b);}
    let identity=correspondence_identity(source,media,valid,times,b)?;
    let mut record=if let Some(value)=memo(&identity,None,b)?{value}else{
        let (tracks,motion,scene)=correspondence(media,valid,times,b)?;
        let value=json!({"tracks":tracks,"motion":motion,"scene":scene});
        memo(&identity,Some(value),b)?.ok_or("E_INVARIANT: native Animation observation cache did not return its input")?
    };
    if record.as_object().is_none_or(|rows|rows.len()!=3)||record["tracks"]["kind"]!="reversible-screen-correspondence"||
        record["tracks"]["correspondenceRepresentation"]!="photometric-shared-luminance-reciprocal-branches/1"||
        record["tracks"]["intervals"].as_array().is_none_or(|rows|rows.len()!=times.len()-1)||
        record["motion"]["kind"]!="motion"||record["scene"]["kind"]!="opening-spatial-raster"{
        return Err("E_INTEGRITY: exact native retained Animation correspondence facts".into());
    }
    Ok((record["tracks"].take(),record["motion"].take(),record["scene"].take()))
}
/// Coarse normalized correspondence for the actual decoded adjacent
/// source pictures used by temporal retiming. Borrow the existing raster
/// reader instead of decoding/reformatting entire animation windows.
pub(crate) fn borrowed_motion_regions(w:usize,h:usize,read:&dyn Fn(usize,usize)->Option<[f32;4]>,
    b:&mut Budget<'_>)->Result<[Option<([f64;2],f64)>;16]>{
    let raster=MotionRaster{pixels:MotionPixels::Reader(read),frames:2,h,w};
    let mut result=[None;16];
    for (k,slot) in result.iter_mut().enumerate(){*slot=raster.region(0,1,k,b)?.map(|(v,m,_)|(v,m));}
    Ok(result)
}

/// Reciprocal support at one actual recipient location, rather than a
/// request to treat the donor's local displacement as recipient truth.
pub(crate) fn borrowed_motion_point(w:usize,h:usize,read:&dyn Fn(usize,usize)->Option<[f32;4]>,point:[i64;2],
    b:&mut Budget<'_>)->Result<Option<([f64;2],f64)>>{
    if w<5||h<5||w>i32::MAX as usize||h>i32::MAX as usize{return Ok(None);}
    if point[0]<0||point[1]<0||point[0]>=w as i64||point[1]>=h as i64{return Ok(None);}
    MotionRaster{pixels:MotionPixels::Reader(read),frames:2,h,w}.reciprocal(0,1,point,b)
}
pub(crate) fn borrowed_motion_anchors(w:usize,h:usize,read:&dyn Fn(usize,usize)->Option<[f32;4]>,b:&mut Budget<'_>)->Result<Value>{
    let raster=MotionRaster{pixels:MotionPixels::Reader(read),frames:2,h,w};
    let mut rows=Vec::new();
    for k in 0..16{
        rows.push(raster.region(0,1,k,b)?.map_or(Value::Null,|(vector,margin,anchor)|
            json!({"displacement":vector,"distinctMatchMargin":margin,"sourceAnchorPixels":anchor})));
    }
    Ok(json!(rows))
}
/// The actual learned E04 rig guide is interpreted with the same pixel
/// evidence as E04 corpus training. Borrow the generated RGBA directly;
/// no resizing, second full tensor or invented independent capture.
pub(crate) fn generated_motion_guide(raw:&[u8],w:usize,h:usize,f:usize,fps:u32,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let stride=w.checked_mul(h).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: generated motion raster")?;
    if w<2||h<2||f<2||!(1..=240).contains(&fps)||stride.checked_mul(f)!=Some(raw.len()){
        return Err("E_SHAPE: generated motion guide observations".into());
    }
    let raster=MotionRaster{pixels:MotionPixels::Generated(raw),frames:f,h,w};
    let mut tracks=Vec::new();let mut intervals=Vec::new();let mut phase=vec![0.];let mut total=0.;
    for t in 1..f{
        b.charge(stride as u64,0)?;
        let identical=raw[(t-1)*stride..t*stride]==raw[t*stride..(t+1)*stride];
        let mut vectors=Vec::new();let mut margins=Vec::new();let mut anchors=Vec::new();let mut energy=0.;let mut support=0usize;
        for k in 0..16{
            let measured=if identical{None}else{raster.region(t-1,t,k,b)?};
            let displacement=if identical{
                if raster.visible_region(t-1,k,b)?{Some([0.,0.])}else{None}
            }else{measured.map(|(step,_,_)|step)};
            if let Some([dx,dy])=displacement{energy+=dx*dx+dy*dy;support+=1;}
            margins.push(measured.map(|(_,margin,_)|margin));anchors.push(measured.map(|(_,_,anchor)|anchor));vectors.push(displacement);
        }
        if support>0{total+=libm::sqrt(energy/support as f64);}
        phase.push(total);intervals.push(json!({"knownRegions":support,"unknownRegions":16-support,"exactRasterHold":identical,
            "reciprocalMargins":margins,"sourceAnchorPixels":anchors}));tracks.push(vectors);
    }
    let end=phase.len()-1;for(i,v)in phase.iter_mut().enumerate(){*v=if total>0.{*v/total}else{i as f64/end as f64};}
    Ok((json!({"kind":"Motion","fps":fps,"tracks":tracks,"phase":phase,"cycle":false}),
        json!({"schema":"asterion.generated-screen-motion-observation/2","intervals":intervals,"measuredCanvas":[w,h],
            "finalSample":"consecutive-generated-canvas-pixels","correspondenceRepresentation":"photometric-shared-luminance-reciprocal-branches/1","previewUsedAsEvidence":false,"independentMotionCapture":false,"metricMotionEstablished":false})))
}

// Signed metadata enriches the actual moving-image direction without
// replacing a video with text or inventing an action from its filename.
fn animation_direction(row:&Value,original:&str,b:&mut Budget<'_>)->Result<(Vec<String>,Value)>{
    let Some(actual)=row["fields"].get("animation_metadata")else{return Ok((vec![],Value::Null));};
    let receipt=row["preparation"].as_array().into_iter().flatten().filter(|r|r["operation"]=="acquire/prepare/native-record"&&r["fields"]["animation_metadata"]=="/native").count();
    let source=&actual["payload"]["source"];
    if receipt!=1||actual["type"]!="acquisition:source-metadata"||actual["payload"]["schema"]!="asterion.nexus-source-metadata/1"||
        actual["payload"]["epistemic"]!="observed"||actual["payload"]["claimsCanonicalTruth"]!=false||source["contract"]!="asterion.nexus-corpus/1"||source["originalSha256"]!=original{
        return Err("E_EVIDENCE: Animation labels must come from the actual same-original Nexus metadata record".into());
    }
    let terms=crate::owned_artwork_corpus::observed_terms(source,b)?;
    Ok((terms,json!({"schema":"asterion.observed-animation-direction/1","originalSha256":original,"metadataRevision":source["metadataRevision"],"claimsCanonicalTruth":false})))
}
// Pixel trajectories supervise a literal screen-space motion instruction
// for the flow heads. They are NOT semantic action names, camera estimates,
// physical anatomy or inference-time access to the target clip.
fn observed_motion_terms(motion:&Value)->Vec<String>{
    let Some(regions)=motion["displacementMilliAndSupport"].as_array().filter(|r|r.len()==16)else{return vec![];};
    let mut ranked=Vec::new();
    for (i,r) in regions.iter().enumerate(){
        let (Some(dx),Some(dy),Some(n))=(r[0].as_i64(),r[1].as_i64(),r[2].as_i64())else{continue;};
        if n>0&&(dx.abs()+dy.abs())>0{ranked.push((i,dx,dy,n));}
    }
    ranked.sort_by_key(|(_,dx,dy,n)|std::cmp::Reverse((dx.abs()+dy.abs())*n));
    ranked.into_iter().take(3).map(|(i,dx,dy,_)|{
        let x=if dx>0{"right"}else if dx<0{"left"}else{""};let y=if dy>0{"down"}else if dy<0{"up"}else{""};
        let column=["far left","mid-left","mid-right","far right"][i%4];let row=["top","upper middle","lower middle","bottom"][i/4];
        format!("Move {row} {column} image region {}",[x,y].into_iter().filter(|s|!s.is_empty()).collect::<Vec<_>>().join(" and "))
    }).collect()
}
pub(crate) fn tokens(raw:&str,cap:usize,lex:&Value,b:&mut Budget<'_>)->Result<Vec<i64>>{
    let c=b.cancellation();let mut n=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let ids=crate::owned_decode::literal_observed_tokens(raw.as_bytes(),lex,&mut n,c);b.record_observed(n.work,0,false)?;
    let ids=ids?;if ids.len()>cap{return Err("E_MODEL: complete animation observation token capacity".into());}
    Ok(ids.into_iter().map(|n|n as i64).collect())
}
fn put(fields:&mut serde_json::Map<String,Value>,k:&str,v:Value)->Result<()>{
    if fields.insert(k.into(),v).is_some(){return Err("E_EVIDENCE: animation supervision cannot be caller supplied".into());}Ok(())
}
pub(crate) fn admit(a:&Value,recipe:&Value,graphs:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{
    if !enabled(a){return Ok(());}
    let s=recipe["stages"].as_array().filter(|s|s.len()==ROLES.len()).ok_or("E_MODEL: actual animation curriculum stages")?;
    let mut total=0;for(i,role)in ROLES.iter().enumerate(){b.branch()?;let stage=&s[i];
        if stage["graph"]!=*role||!graphs.contains_key(*role){return Err("E_MODEL: exact temporal acquisition role ordering".into());}
        total+=stage["weight"].as_u64().ok_or("E_MODEL: animation stage weight")?;
    }
    if recipe["steps"].as_u64().is_none_or(|v|v<total){return Err("E_MODEL: all animation roles require actual optimization".into());}
    let codec=&graphs["temporal-codec"];
    for(role,output)in [(0,"reconstruction"),(0,"frame_delta"),(0,"row_delta"),(0,"column_delta"),(1,"velocity"),(2,"velocity")]{
        let target=match output{"reconstruction"=>"media","velocity"=>"latent",s=>s};
        let validity=format!("/{target}_valid");
        if s[role]["objectives"].as_array().is_none_or(|o|!o.iter().any(|o|o["output"]==output&&o["validity"]==validity)){
            return Err("E_MODEL: E04 padded windows cannot supervise observed animation objectives".into());
        }
    }
    let _=encoder(codec,&graphs["temporal-flow"]["inputs"]["state"]["shape"])?;
    Ok(())
}
pub(crate) fn slice_ceiling(a:&Value,r:&Value,cp:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Option<u64>>{
    if !enabled(a){return Ok(None);}
    let stages=r["stages"].as_array().ok_or("E_MODEL: animation stage roster")?;
    let total=stages.iter().try_fold(0u64,|sum,s|sum.checked_add(s["weight"].as_u64().unwrap_or(0)).ok_or("E_LIMIT: animation schedule"))?;
    if total==0{return Err("E_MODEL: empty animation schedule".into());}
    let mut pos=cp["step"].as_u64().unwrap_or(0)%total;
    for s in stages{b.branch()?;let w=s["weight"].as_u64().unwrap_or(0);if pos<w{
        return Ok(Some((w-pos).min(*counts.get(operative::field(s,"name")?).filter(|n|**n>0).ok_or("E_EVIDENCE: animation corpus population")?).min(if s["graph"]=="native-conditioning"{1}else{u64::MAX})));
    }pos-=w;}
    Err("E_INVARIANT: temporal curriculum stage".into())
}
pub(crate) fn derive(a:&Value,checked:&Checked,cp:&Value,store:&dyn CheckpointStorage,rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,memo:&mut CorrespondenceMemo<'_>,b:&mut Budget<'_>)->Result<u64>{
    if !enabled(a){return Ok(0);}
    let mut held=0u64;
    for ((name,ordinal),shared) in rows.iter_mut(){
        b.check()?;let stage=checked.recipe["stages"].as_array().and_then(|s|s.iter().find(|s|s["name"]==*name)).ok_or("E_MODEL: animation stage")?;
        let role=operative::field(stage,"graph")?;let graph=&checked.graphs[role];let codec=&checked.graphs["temporal-codec"];
        let row=Arc::get_mut(shared).ok_or("E_INVARIANT: aliased animation study")?;
        let remember=row.as_object_mut().and_then(|row|row.remove("animationObservationReuseAuthorized")).is_some_and(|value|value==true);
        let source=actual_source(row)?.clone();
        let native=&source["nativeMetadata"];
        let rotation=native["authoredRotation"]["schema"]==crate::owned_spatial_rotation::MARKER;
        let translation=a["source"]["animationProfile"]["nativeSpatialTranslation"]==crate::owned_spatial_translation::MARKER&&
            native["authoredTranslation"]["schema"]==crate::owned_spatial_translation::MARKER;
        let teach_travel=translation&&(!rotation||native["preferAuthoredTranslation"]==true);
        if role=="spatial-motion"&&a["source"]["animationProfile"]["nativeSpatialMotion"]==crate::owned_spatial_rotation::MARKER&&(rotation||translation){
            let lesson=if teach_travel{&native["authoredTranslation"]}else{&native["authoredRotation"]};let joint=&lesson["joint"];
            let subject=if lesson["directionSource"]=="measured-local-curve-structure/1"{
                if !lesson["authoredAction"].is_null()||lesson["unobservedSemanticActionName"]!=true{
                    return Err("E_EVIDENCE: unlabeled original cannot assert an authored action".into());
                }
                // Recompute the exact descriptive direction from the actual
                // observed local curve, rather than accepting arbitrary text.
                let actual=if teach_travel{crate::owned_spatial_curve_sampling::translation_direction(&lesson["target"])?}
                    else{crate::owned_spatial_curve_sampling::rotation_direction(&lesson["target"])?};
                if lesson["directionLiteral"].as_str()!=Some(actual.as_str()){
                    return Err("E_INTEGRITY: measured local motion direction changed".into());
                }
                operative::field(lesson,"directionLiteral")?
            }else{operative::field(lesson,"authoredAction")?};
            let name=operative::field(joint,"joint")?;
            let lex=crate::native_session::artwork_corpus_tokenizer(a,b)?;
            let prompt=if teach_travel{crate::owned_spatial_translation::prompt(subject,name)}else{crate::owned_spatial_rotation::prompt(subject,name)};
            let cap=usize::try_from(graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual spatial direction context")?)?;
            let limit=usize::try_from(graph["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual spatial target extent")?)?;
            if let Ok(mut brief)=tokens(&prompt,cap,&lex,b){
                let seq=tokens(&serde_json::to_string(&lesson["target"])?,limit+1,&lex,b)?;
                if teach_travel{crate::owned_spatial_translation::read_keys(&lesson["target"])?;}else{crate::owned_spatial_rotation::read_keys(&lesson["target"])?;}
                brief.resize(cap,0);let mut x=seq[..seq.len()-1].to_vec();let mut y=seq[1..].to_vec();x.resize(limit,0);y.resize(limit,-100);
                let mut profile=a["source"]["animationProfile"]["construction"].clone();profile["maximum_depth"]=json!(8);
                let typed=crate::native_session::typed_geometry(joint,&profile,&lex["merges"],b)?;
                let mut fields=typed.as_object().ok_or("E_MODEL: exact original rig joint fields")?.clone();
                for (key,shape,values) in [("brief_tokens",cap,brief),("tokens",limit,x),("targets",limit,y)]{
                    put(&mut fields,key,json!({"shape":[1,shape],"dtype":"int32","values":values}))?;
                }
                row["fields"]=Value::Object(fields);row["animationDirection"]=json!({"schema":"asterion.observed-animation-direction/1","originalSha256":source["sha256"],
                    "literal":prompt,"claimsCanonicalTruth":false});
                row["animationDirection"][if teach_travel{"authoredLocalTranslationTeacher"}else{"authoredLocalRotationTeacher"}]=lesson.clone();
                let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
                if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual direct spatial motion sample extent".into());}
                held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: animation derived population")?;
                continue;
            }
        }
        let (metadata_terms,mut direction)=animation_direction(row,operative::field(&source,"sha256")?,b)?;
        let mut media=tensor_for(&row["fields"]["media"],&codec["inputs"]["media"])?;
        let mut valid=tensor_for(&row["fields"]["valid"],&Value::Null)?;mask(&media,&valid)?;
        let scratch=(media.values.len()as u64).checked_mul(if role=="temporal-codec"{320}else{64}).ok_or("E_LIMIT: animation sample memory")?;
        if scratch>b.limits.memory_bytes.saturating_sub(held){return Err("E_RESOURCE_EXHAUSTED: animation sample workspace".into());}
        let mut projected_times=None;
        // Alternate the time-grid overview with the original ordinal detail
        // visits. The latter retain brief source events even if a regular
        // presentation grid falls entirely between their actual timestamps.
        if a["source"]["animationProfile"].get("temporal_downsample_levels").is_some() &&
            source["window"]["coordinateSystem"]=="original-full-canvas-fit"{
            let (sample,support,times,evidence)=held_presentation(&media,&valid,&source["clock"],b)?;
            if support.values[..support.values.len()/4].contains(&1.) && support.values[..axes(&sample)?.1*axes(&sample)?.2].contains(&1.){
                media=sample;valid=support;mask(&media,&valid)?;projected_times=Some(times);row["animationPresentationProjection"]=evidence;
            }
        }
        let fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual video fields")?;
        fields.remove("valid");fields.remove("animation_metadata");if projected_times.is_some(){fields.insert("media".into(),rec(&media.shape,media.values.clone()));}
        if role=="temporal-codec"{
            put(fields,"media_valid",rec(&media.shape,valid.values.clone()))?;
            for(axis,key)in[(2,"frame_delta"),(3,"row_delta"),(4,"column_delta")]{
                let(d,v)=adjacent(&media,&valid,axis,b)?;put(fields,key,d)?;put(fields,&format!("{key}_valid"),v)?;
            }
        }else{
            let times=if let Some(times)=projected_times{times}else{source["clock"]["positions"].as_array().ok_or("E_EVIDENCE: actual video presentation positions")?.iter().map(|q|{
                let n=q["numerator"].as_f64().ok_or("E_TYPE: presentation numerator")?;
                let d=q["denominator"].as_f64().filter(|v|*v>0.).ok_or("E_TYPE: presentation denominator")?;
                Ok(n/d)
            }).collect::<Result<Vec<f64>>>()?};
            let (image,activity,support,observation)=evidence(&media,&valid,&times,b)?;
            let (tracks,motion,scene)=if role=="edit-localization"{(Value::Null,Value::Null,Value::Null)}else{observed_correspondence(&source,&media,&valid,&times,remember,memo,b)?};
            let tokenizer=crate::native_session::artwork_corpus_tokenizer(a,b)?;
            let elapsed=times.last().copied().unwrap()-times[0];
            let brief=format!("Animate {} observed frames over {:.6} seconds; preserve spatial appearance.",times.len(),elapsed);
            let cap=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: animation context capacity")?as usize;
            let mut terms=if matches!(role,"temporal-flow"|"native-conditioning"){observed_motion_terms(&motion)}else{Vec::new()};
            terms.extend(metadata_terms);terms.push(brief);
            let (literal,ids)=crate::owned_artwork_corpus::fit_literal(&terms,&tokenizer,cap,b)?.ok_or("E_MODEL: actual animation brief token capacity")?;
            if direction.is_null(){direction=json!({"schema":"asterion.observed-animation-direction/1","originalSha256":source["sha256"],"claimsCanonicalTruth":false});}
            direction["literalDigest"]=json!(operative::digest_metered("animation-observed-literal-direction",&json!({"original":source["sha256"],"clock":source["clock"]["frameClockDigest"],"literal":literal,"projection":source["window"]}),&mut |n|b.charge(n,0))?);
            direction["motionTermsAreMeasuredScreenSpace"]=json!(matches!(role,"temporal-flow"|"native-conditioning"));
            put(fields,"brief_tokens",json!({"shape":[1,cap],"dtype":"int32","values":ids}))?;
            if role!="artwork-correspondence"{fields.remove("media");}
            if matches!(role,"temporal-flow"|"native-conditioning"){
                if cp["cursors"]["stage-0"].as_u64().unwrap_or(0)==0{return Err("E_INCOMPLETE: actual acquired animation codec checkpoint required".into());}
                let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
                let program=encoder(codec,&graph["inputs"]["state"]["shape"])?;
                let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(scratch+held),b.limits.work.saturating_sub(b.work));let c=b.cancellation();
                let acquired=Acquired{saved:cp,store};
                let outcome=(||{
                    let latent=crate::owned_artwork_flow::cached_encoder(&program,&media,&acquired,cp,store,&mut numeric,c)?;
                    if latent.shape!=shape{return Err("E_MODEL: actual E04 latent extent".into());}
                    coordinates(latent,&json!({"original":source["sha256"],"clock":source["clock"]["frameClockDigest"],"window":source["window"],"stage":name,"ordinal":ordinal,"step":cp["step"],"seed":checked.recipe["seed"]}),&mut numeric,c)
                })();b.record_observed(numeric.work,0,false)?;let(state,time,velocity)=outcome?;
                put(fields,"state",rec(&shape,state.values))?;put(fields,"time",rec(&[1],vec![time]))?;
                put(fields,"target_velocity",rec(&shape,velocity.values))?;put(fields,"latent_valid",latent_mask(&valid,&shape,b)?)?;
            }
            if matches!(role,"native-conditioning"|"spatial-motion"){
                // Typed scene evidence uses only the known opening raster.
                // Measured screen-space direction, above, is a supervised
                // instruction; the remaining target frames are never inputs.
                let(f,h,w)=axes(&media)?;
                let profile=&a["source"]["animationProfile"];
                let visit=source["selection"]["animationVisit"].as_u64().unwrap_or(0);
                // Keep one ordinary typed-structure view in the curriculum
                // rotation; the new role is additional acquisition, not an
                // erasure of the signed general scene-field mechanism.
                let appearance_enabled=profile["appearanceMemory"]==appearance_memory::MARKER;
                let (appearance_lesson,pair_lesson)=if appearance_enabled{appearance_memory::lesson(operative::field(&source,"sha256")?,visit)?}else{(false,visit%2==1)};
                let observed_memory=appearance_enabled&&appearance_lesson;
                if profile["appearanceMemory"]==appearance_memory::MARKER{direction["causalAppearanceTeacher"]=json!(observed_memory);}
                let typed=if observed_memory{
                    let nodes=usize::try_from(profile["construction"]["nodes"].as_u64().ok_or("E_MODEL: E04 typed appearance nodes")?)?;
                    let labels=usize::try_from(profile["construction"]["label_tokens"].as_u64().ok_or("E_MODEL: E04 typed appearance labels")?)?;
                    let paired=role=="native-conditioning"&&graph["inputs"].get("next_image").is_some()&&pair_lesson;
                    let plane=h*w;let known=1+usize::from(paired&&valid.values[plane..2*plane].contains(&1.));
                    let motion_graph=known==2&&a["source"]["objective"]["goals"]["animationCausalMotionGraph"]==appearance_memory::MOTION_MARKER;
                    let known_links=if motion_graph{tracks["intervals"].as_array().and_then(|rows|rows.first()).map(|r|&r["regions"])}else{None};
                    let (typed,linked)=appearance_memory::graph_with_motion(w,h,known,nodes,labels,&|t,i|{
                        if valid.values[t*plane+i]!=1.{return None;}
                        Some(std::array::from_fn(|ch|((media.values[(ch*f+t)*plane+i]+1.)*127.5).round().clamp(0.,255.)as u8))
                    },known_links,b)?;
                    if linked>0{direction["causalMotionTeacher"]=json!({"schema":appearance_memory::MOTION_MARKER,"crossCellRelations":linked,
                        "knownPrefixOnly":true,"futureFramesUsedAsContext":false});}
                    typed
                }else{
                    let construction=json!({"kind":"observed-raster","width":w,"height":h});
                    let mut profile=profile["construction"].clone();profile["maximum_depth"]=json!(8);
                    crate::native_session::typed_geometry(&construction,&profile,&tokenizer["merges"],b)?
                };
                for(k,v)in typed.as_object().ok_or("E_MODEL: actual animation typed fields")?{put(fields,k,v.clone())?;}
            }
            if matches!(role,"native-conditioning"|"edit-localization"){put(fields,"image",image.clone())?;}
            if role=="native-conditioning"&&graph["inputs"].get("next_image").is_some(){
                // Alternate a still-to-motion visit with a known two-frame
                // opening. No frame after those two is ever conditioning.
                let visit=source["selection"]["animationVisit"].as_u64().unwrap_or(0);
                let paired=if a["source"]["animationProfile"]["appearanceMemory"]==appearance_memory::MARKER{
                    appearance_memory::lesson(operative::field(&source,"sha256")?,visit)?.1
                }else{visit%2==1};
                let(next,known)=known_opening(&media,&valid,paired)?;
                put(fields,"next_image",next)?;direction["knownOpeningFrames"]=json!(known);
            }
            if role=="artwork-correspondence"{fields.insert("media".into(),image);}
            if role=="edit-localization"{put(fields,"editable",activity)?;put(fields,"editable_valid",support)?;}
            if matches!(role,"spatial-motion"|"spatial-construction"|"artwork-correspondence"){
                let cap=graph["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: animation observation sequence")?as usize;
                let target=match role{"spatial-motion"=>motion.clone(),"spatial-construction"=>scene.clone(),
                    _=>json!({"kind":"artwork-correspondence","regions":motion["displacementMilliAndSupport"]})};
                let seq=tokens(&serde_json::to_string(&target)?,cap+1,&tokenizer,b)?;
                if seq.len()<2{return Err("E_EVIDENCE: complete temporal observation".into());}
                let mut x=seq[..seq.len()-1].to_vec();let mut y=seq[1..].to_vec();x.resize(cap,0);y.resize(cap,-100);
                put(fields,"tokens",json!({"shape":[1,cap],"dtype":"int32","values":x}))?;
                put(fields,"targets",json!({"shape":[1,cap],"dtype":"int32","values":y}))?;
            }
            row["animationDirection"]=direction;row["animationObservation"]=observation;row["animationCorrespondence"]=tracks;
            row["animationOpeningStructure"]=scene;
        }
        let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
        if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual animation sample extent".into());}
        held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: animation derived population")?;
    }Ok(held)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn same_exact_prepared_window_reuses_observed_correspondence_and_changed_mask_clock_miss()->Result<()>{
        use std::{cell::{Cell,RefCell},collections::BTreeMap};
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let (w,h)=(64usize,48usize);let p=w*h;let mut values=vec![0.;8*p];let support=vec![1.;8*p];
        for c in 0..4{for y in 0..h{for x in 0..w{
            let i=y*w+x;let v=if c==3{1.}else{(((x*13+y*7+c*17+x*y)%137)as f32/68.)-1.};
            values[c*2*p+i]=v;if x+2<w&&y+2<h{values[c*2*p+p+(y+2)*w+x+2]=v;}
        }}}
        let shape=vec![1,4,2,h,w];let media=Tensor::new(shape.clone(),values)?;let mut valid=Tensor::new(shape,support)?;
        let source=json!({"sha256":"native-fixture-original","clock":{"frameClockDigest":"whole-clock"},"window":{"coordinateSystem":"native-canvas"},"selection":{"visit":0}});
        let bank=RefCell::new(BTreeMap::<String,Value>::new());let saves=Cell::new(0u64);let loads=Cell::new(0u64);
        let mut memo=|identity:&Value,produced:Option<Value>,_b:&mut Budget<'_>|->Result<Option<Value>>{
            let key=serde_json::to_string(identity)?;
            if let Some(value)=produced{saves.set(saves.get()+1);bank.borrow_mut().insert(key,value.clone());Ok(Some(value))}
            else{loads.set(loads.get()+1);Ok(bank.borrow().get(&key).cloned())}
        };
        let start=b.work;let first=observed_correspondence(&source,&media,&valid,&[0.,0.04],true,&mut memo,&mut b)?;let cold=b.work-start;
        let start=b.work;let same=observed_correspondence(&source,&media,&valid,&[0.,0.04],true,&mut memo,&mut b)?;let hit=b.work-start;
        assert_eq!(first,same);assert_eq!(saves.get(),1);assert_eq!(loads.get(),2);assert!(hit<cold, "cache hit {hit}, cold {cold}");
        for c in 0..4{valid.values[c*2*p+p+2*w+2]=0.;}
        observed_correspondence(&source,&media,&valid,&[0.,0.04],true,&mut memo,&mut b)?;assert_eq!(saves.get(),2);
        observed_correspondence(&source,&media,&valid,&[0.,0.05],true,&mut memo,&mut b)?;assert_eq!(saves.get(),3);
        observed_correspondence(&source,&media,&valid,&[0.,0.05],false,&mut memo,&mut b)?;assert_eq!(saves.get(),3);assert_eq!(loads.get(),4);
        println!("exact compact observation cold_work={cold} hit_work={hit}");Ok(())
    }
    #[test]
    fn generated_guide_reuses_native_pixel_motion_and_distinguishes_transparent_holds()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let(w,h,f)=(96usize,80usize,4usize);let mut raw=Vec::new();
        for shift in [0usize,4,4,8]{for y in 0..h{for x in 0..w{
            let sx=x.wrapping_sub(shift);let sy=y.wrapping_sub(shift);
            let visible=x>=shift&&y>=shift&&sx>=w/4;
            let value=|c:usize|((sx.wrapping_mul(13).wrapping_add(sy.wrapping_mul(7)).wrapping_add(c*17).wrapping_add(sx.wrapping_mul(sy)))%137*255/136)as u8;
            raw.extend([value(0),value(1),value(2),if visible{255}else{0}]);
        }}}
        let (law,proof)=generated_motion_guide(&raw,w,h,f,24,&mut b)?;
        let v=&law["tracks"][0][6];
        assert!((v[0].as_f64().unwrap()-4./w as f64).abs()<1e-12);
        assert!((v[1].as_f64().unwrap()-4./h as f64).abs()<1e-12);
        assert_eq!(law["tracks"][1][0],Value::Null);
        assert_eq!(law["tracks"][1][6],json!([0.,0.]));
        assert_eq!(proof["measuredCanvas"],json!([96,80]));
        assert_eq!(proof["independentMotionCapture"],false);
        // Actual heldout decoder-tail independence: the two consumed
        // frames suffice, and their reciprocal anchor/vector is identical
        // to the first interval of the otherwise longer raster.
        let (short,observed)=generated_motion_guide(&raw[..2*w*h*4],w,h,2,24,&mut b)?;
        assert_eq!(short["tracks"][0],law["tracks"][0]);
        assert_eq!(observed["intervals"][0],proof["intervals"][0]);
        assert_eq!(short["tracks"].as_array().unwrap().len(),1);
        Ok(())
    }
    #[test]
    fn distant_motion_under_illumination_change_preserves_identity_without_opaque_ghosts()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let(w,h)=(144usize,96usize);let offset=[48usize,8usize];let mut bytes=vec![0u8;2*w*h*4];
        let pixel=|x:usize,y:usize,c:usize|{
            let v=(x as u64).wrapping_mul(0x9e3779b97f4a7c15)^(y as u64).wrapping_mul(0xbf58476d1ce4e5b9)^(c as u64).wrapping_mul(0x94d049bb133111eb);
            40+((v^(v>>23)^(v>>37))%121)as u8
        };
        for y in 0..h{for x in 0..w{
            let i=(y*w+x)*4;
            for c in 0..3{bytes[i+c]=pixel(x,y,c);}bytes[i+3]=255;
            if x+offset[0]<w&&y+offset[1]<h{
                let j=(w*h+(y+offset[1])*w+x+offset[0])*4;
                for c in 0..3{bytes[j+c]=((pixel(x,y,c)as f64*1.12)+47.).round()as u8;}bytes[j+3]=255;
            }
        }}
        let raster=MotionRaster{pixels:MotionPixels::Generated(&bytes),frames:2,h,w};
        let (motion,_)=raster.reciprocal(0,1,[48,40],&mut b)?.expect("visible identity under changed illumination");
        assert_eq!(motion,[offset[0]as f64/w as f64,offset[1]as f64/h as f64]);
        bytes[((w*h+(40+offset[1])*w+48+offset[0])*4)+3]=0;
        let raster=MotionRaster{pixels:MotionPixels::Generated(&bytes),frames:2,h,w};
        assert!(raster.reciprocal(0,1,[48,40],&mut b)?.is_none());
        Ok(())
    }
    #[test]
    fn actual_canvas_motion_uses_reciprocal_pixels_and_respects_unknown_support()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let(w,h,f)=(96usize,80usize,2usize);let p=w*h;
        let mut values=vec![0.;4*f*p];let mut support=vec![1.;4*f*p];
        for c in 0..4{for y in 0..h{for x in 0..w{
            let i=y*w+x;let value=if c==3{1.}else{(((x*13+y*7+c*17+x*y)%137)as f32/68.)-1.};
            values[c*f*p+i]=value;
            if x+4<w&&y+4<h{values[c*f*p+p+(y+4)*w+x+4]=value;}
        }}}
        let shape=vec![1,4,f,h,w];
        let media=Tensor::new(shape.clone(),values)?;
        let valid=Tensor::new(shape.clone(),support.clone())?;
        let raster=MotionRaster{pixels:MotionPixels::Training{media:&media,valid:&valid},frames:f,h,w};
        let(motion,_)=raster.reciprocal(0,1,[48,40],&mut b)?.expect("visible reciprocal witness");
        assert_eq!(motion,[4./w as f64,4./h as f64]);
        for c in 0..4{support[c*f*p+p+44*w+52]=0.;}
        let valid=Tensor::new(shape,support)?;
        let raster=MotionRaster{pixels:MotionPixels::Training{media:&media,valid:&valid},frames:f,h,w};
        assert!(raster.reciprocal(0,1,[48,40],&mut b)?.is_none());
        Ok(())
    }
    #[test]
    fn two_frame_conditioning_never_exposes_unobserved_or_later_rasters()->Result<()>{
        let shape=vec![1,4,4,2,2];let mut values=vec![0.;64];let mut support=vec![1.;64];
        for c in 0..4{for t in 0..4{values[(c*4+t)*4..(c*4+t+1)*4].fill((c*4+t)as f32/16.);}}
        let media=Tensor::new(shape.clone(),values)?;let valid=Tensor::new(shape.clone(),support.clone())?;
        let (second,n)=known_opening(&media,&valid,true)?;assert_eq!(n,2);
        assert_eq!(second["values"],json!((0..4).flat_map(|c|[(c*4+1)as f32/16.;4]).collect::<Vec<_>>()));
        let (still,n)=known_opening(&media,&valid,false)?;assert_eq!(n,1);
        for c in 0..4{support[(c*4+1)*4..(c*4+2)*4].fill(0.);}
        let (fallback,n)=known_opening(&media,&Tensor::new(shape,support)?,true)?;assert_eq!(n,1);assert_eq!(still,fallback);
        Ok(())
    }
    #[test]
    fn actual_animation_direction_rejects_another_original_and_uses_measured_motion()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let sha="a".repeat(64);
        let mut row=json!({"fields":{"animation_metadata":{"type":"acquisition:source-metadata","payload":{"schema":"asterion.nexus-source-metadata/1","epistemic":"observed","claimsCanonicalTruth":false,"source":{"contract":"asterion.nexus-corpus/1","originalSha256":sha,"metadataRevision":"recorded","canonicalAssociations":[{"scope":"image","sourceTable":"fusion_image_characters","record":{"character_id":"real-id"}}]}}}},"preparation":[{"operation":"acquire/prepare/native-record","fields":{"animation_metadata":"/native"}}]});
        let(terms,proof)=animation_direction(&row,&sha,&mut b)?;assert_eq!(terms,vec!["character real-id"]);assert_eq!(proof["originalSha256"],sha);
        row["fields"]["animation_metadata"]["payload"]["source"]["originalSha256"]=json!("b".repeat(64));
        assert!(animation_direction(&row,&sha,&mut b).is_err());
        let mut regions=vec![Value::Null;16];regions[0]=json!([50,-20,3]);regions[15]=json!([0,0,9]);
        assert_eq!(observed_motion_terms(&json!({"displacementMilliAndSupport":regions})),vec!["Move top far left image region right and up"]);
        Ok(())
    }
    #[test]
    fn held_presentation_retains_exact_pixels_and_unknown_gaps()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let shape=vec![1,4,4,2,2];let mut values=vec![0.;64];let mut support=vec![0.;64];
        for c in 0..4{for i in 0..3{values[c*16+i*4..c*16+i*4+4].fill((i+1)as f32/4.);support[c*16+i*4..c*16+i*4+4].fill(1.);}}
        let media=Tensor::new(shape.clone(),values)?;let valid=Tensor::new(shape,support)?;
        let r=|n,d|json!({"numerator":n,"denominator":d});
        let clock=json!({"positions":[r(0,1),r(1,8),r(3,4)],"durations":[r(1,8),r(3,8),r(1,4)],"firstFrame":9,"frameClockDigest":"a".repeat(64)});
        let (held,mask,times,proof)=held_presentation(&media,&valid,&clock,&mut b)?;
        assert_eq!(times,vec![0.,0.25,0.5,0.75]);assert_eq!(proof["sourceFrame"],json!([0,1,null,2]));
        for c in 0..4{assert_eq!(&held.values[c*16..c*16+16],&[0.25;4].into_iter().chain([0.5;4]).chain([0.;4]).chain([0.75;4]).collect::<Vec<_>>());assert_eq!(mask.values[c*16+8],0.);}
        Ok(())
    }
    #[test]
    fn actual_temporal_differences_respect_channels_and_padding()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let shape=vec![1,4,3,2,2];
        let mut samples=vec![0.;48];let mut support=vec![1.;48];
        for c in 0..4{samples[c*12+4]=0.5;support[c*12+8..c*12+12].fill(0.);}
        let media=Tensor{shape:shape.clone(),values:samples};
        let valid=Tensor{shape,values:support};mask(&media,&valid)?;
        let(d,v)=adjacent(&media,&valid,2,&mut b)?;
        assert_eq!(d["shape"],json!([1,4,2,2,2]));
        assert_eq!(d["values"][0],0.5);assert_eq!(v["values"][0],1.0);assert_eq!(v["values"][4],0.0);
        let(_,_,validity,observed)=evidence(&media,&valid,&[0.,0.04],&mut b)?;
        assert_eq!(validity["values"][0],1.0);assert_eq!(observed["support"],4);
        assert!(observed["mean"].as_f64().unwrap()>0.);
        Ok(())
    }
}
