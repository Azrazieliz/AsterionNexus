//! Independent raster-evidence observation for native Character artwork plates.
//! A planar guide defines where to look, not where the edge is. Only a single
//! supported alpha crossing is a fit sample; opaque, occluded or ambiguous
//! probes cannot be promoted to visible contour evidence.
use crate::{owned_inference::Budget, Result};
use image::RgbaImage;
use serde_json::{json, Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

#[path="owned_plate_regions.rs"]
mod region_discovery;
#[path="owned_character_plate_tracing.rs"]mod plate_tracing;
#[path="owned_character_plate_preservation.rs"]mod plate_preservation;
#[path="owned_character_plate_match.rs"]mod plate_match;

fn count(value:&Value,key:&str)->Result<usize>{
    Ok(usize::try_from(value[key].as_u64().filter(|n|*n>0).ok_or_else(||format!("E_TYPE: bounded plate {key}"))?)?)
}
fn finite(value:&Value)->Result<f64>{value.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite plate coordinate".into())}
fn point(value:&Value)->Result<[f64;2]>{
    let rows=value.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual planar point")?;
    Ok([finite(&rows[0])?,finite(&rows[1])?])
}
fn lerp(a:[f64;2],b:[f64;2],t:f64)->[f64;2]{[a[0]+(b[0]-a[0])*t,a[1]+(b[1]-a[1])*t]}
fn texels(image:&RgbaImage,p:[f64;2])->[([u8;4],f64);4]{
    let x=p[0].floor()as u32;let y=p[1].floor()as u32;
    let dx=p[0]-f64::from(x);let dy=p[1]-f64::from(y);
    let next_x=x.saturating_add(1).min(image.width()-1);let next_y=y.saturating_add(1).min(image.height()-1);
    [(image.get_pixel(x,y).0,(1.-dx)*(1.-dy)),(image.get_pixel(next_x,y).0,dx*(1.-dy)),
        (image.get_pixel(x,next_y).0,(1.-dx)*dy),(image.get_pixel(next_x,next_y).0,dx*dy)]
}
fn alpha(image:&RgbaImage,p:[f64;2])->f64{
    texels(image,p).iter().map(|(rgba,w)|f64::from(rgba[3])*w).sum()
}
fn linear_rgb(rgba:[u8;4])->[f64;3]{
    std::array::from_fn(|i|{let v=f64::from(rgba[i])/255.;if v<=0.04045{v/12.92}else{((v+0.055)/1.055).powf(2.4)}})
}
fn ramp_rgb(image:&RgbaImage,p:[f64;2])->[f64;3]{
    let mut result=[0.;3];
    for (rgba,weight) in texels(image,p){
        let rgb=linear_rgb(rgba);
        for k in 0..3{result[k]+=weight*rgb[k];}
    }
    result
}
fn probe_mode(probe:&Value)->Result<&'static str>{
    match probe.get("kind").and_then(Value::as_str){
        None if probe.get("kind").is_none()=>Ok("single-evidenced-alpha-crossing"),
        Some("alpha")=>Ok("single-evidenced-alpha-crossing"),
        Some("opaque-chromatic")=>Ok("single-evidenced-linear-srgb-mixture-crossing"),
        _=>Err("E_TYPE: actual plate probe signal".into())
    }
}

fn observe(image:&RgbaImage,probe:&Value,policy:&Value,known_srgb:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;2],f64)>>{
    let from=point(&probe["from"])?;let to=point(&probe["to"])?;
    let inside=|[x,y]:[f64;2]|x>=0.&&y>=0.&&x<=f64::from(image.width()-1)&&y<=f64::from(image.height()-1);
    if !inside(from)||!inside(to){return Err("E_RANGE: contour probe exceeds the registered source raster".into());}
    let length=(to[0]-from[0]).hypot(to[1]-from[1]);
    let chromatic=probe_mode(probe)?=="single-evidenced-linear-srgb-mixture-crossing";
    if chromatic&&!known_srgb{return Ok(None);}
    // Use ordered pixel-grid intersections, not a coarse sampling density
    // supplied by the requester. Bilinear alpha is quadratic along each ray
    // segment; add every interior stationary point to expose double roots.
    if length==0.{return Err("E_RANGE: contour probe needs a nonzero span".into());}
    let crossings=((to[0]-from[0]).abs().ceil() as usize)
        .checked_add((to[1]-from[1]).abs().ceil() as usize).and_then(|n|n.checked_add(4)).ok_or("E_LIMIT: plate ray vertices")?;
    if crossings>count(policy,"maximumProbeCells")?{return Err("E_LIMIT: contour probe crosses too many cells".into());}
    let bytes=u64::try_from(crossings.checked_mul(16).ok_or("E_LIMIT: plate ray vertices")?)?;
    b.reserve(bytes)?;
    let result=(||->Result<Option<([f64;2],f64)>>{
        b.charge(u64::try_from(crossings)?.checked_mul(if chromatic{384}else{64}).ok_or("E_LIMIT: plate ray work")?,c)?;
        let (threshold,contrast)=if chromatic{(0.5,0.5)}else{(finite(&policy["alphaThreshold"])?,finite(&policy["minimumAlphaContrast"])?)};
        let tolerance=finite(&policy["minimumSigmaPixels"])?;
        if !(0.<threshold&&threshold<255.&&0.<contrast&&contrast<=255.&&tolerance>0.){
            return Err("E_RANGE: calibrated contour observation policy".into());
        }
        let mut mixture=None;
        if chromatic{
            let floor=finite(&policy["minimumChromaticContrast"])?;
            let residual=finite(&policy["maximumChromaticMixtureResidual"])?;
            if !(0.<floor&&floor<=3_f64.sqrt()&&0.<residual&&residual<floor*0.5){
                return Err("E_RANGE: calibrated opaque chromatic mixture bounds".into());
            }
            let a=ramp_rgb(image,from);let z=ramp_rgb(image,to);
            let dir:[f64;3]=std::array::from_fn(|i|z[i]-a[i]);
            let norm=dir.iter().map(|v|v*v).sum::<f64>();
            if norm<floor*floor{return Ok(None);}
            mixture=Some((a,dir,norm,residual));
        }
        let fraction=|rgb:[f64;3],a:[f64;3],dir:[f64;3],norm:f64|(0..3).map(|i|(rgb[i]-a[i])*dir[i]).sum::<f64>()/norm;
        let mut keys=Vec::new();keys.try_reserve_exact(crossings)?;keys.extend([0.,1.]);
        for axis in 0..2{
            let delta=to[axis]-from[axis];if delta==0.{continue;}
            let low=from[axis].min(to[axis]).floor()as u32;
            let high=from[axis].max(to[axis]).ceil()as u32;
            for k in low..=high{
                b.charge(1,c)?;let t=(f64::from(k)-from[axis])/delta;
                if 0.<t&&t<1.{keys.push(t);}
            }
        }
        keys.sort_unstable_by(f64::total_cmp);keys.dedup();
        let value=|t|{
            let p=lerp(from,to,t);
            (match mixture{Some((a,dir,norm,_))=>fraction(ramp_rgb(image,p),a,dir,norm),None=>alpha(image,p)})-threshold
        };
        let endpoints=[value(0.),value(1.)];
        if endpoints[0]*endpoints[1]>=0.||(endpoints[0]-endpoints[1]).abs()<contrast{return Ok(None);}
        let mut bracket=None;
        for pair in keys.windows(2){
            b.charge(64,c)?;
            let l=pair[0];let r=pair[1];let mid=(l+r)*0.5;
            if let Some((a,dir,norm,residual))=mixture{
                // Every corner of the traversed cell must support the same
                // opaque two-endmember mixture. A third pigment or alpha
                // change is ambiguous, not an observed internal boundary.
                for (rgba,_) in texels(image,lerp(from,to,mid)){
                    let rgb=linear_rgb(rgba);let f=fraction(rgb,a,dir,norm);
                    let d=(0..3).map(|i|(rgb[i]-a[i]-f.clamp(0.,1.)*dir[i]).powi(2)).sum::<f64>();
                    if rgba[3]!=255||d>residual*residual{return Ok(None);}
                }
            }
            let al=value(l);let am=value(mid);let ar=value(r);
            let quadratic=2.*(al+ar-2.*am);let linear=ar-al-quadratic;
            let vertex=if quadratic.abs()>1.0e-12{(-linear/(2.*quadratic)).clamp(0.,1.)}else{0.};
            let points=[l,l+(r-l)*vertex,r];
            for interval in points.windows(2){
                let a=interval[0];let z=interval[1];if a==z{continue;}
                let fa=value(a);let fz=value(z);
                // Tangency, a plateau or an exact internal grid-vertex hit
                // carries unresolved topology; do not turn it into a count.
                if fa.abs()<1.0e-10||fz.abs()<1.0e-10{return Ok(None);}
                if fa*fz<0.{
                    if bracket.is_some(){return Ok(None);}
                    bracket=Some((a,z,fa));
                }
            }
        }
        let Some((mut left,mut right,sign))=bracket else{return Ok(None)};
        let support=(right-left)*length;
        for _ in 0..32{
            b.charge(if chromatic{96}else{8},c)?;
            let t=(left+right)*0.5;let v=value(t);
            if v==0.{left=t;right=t;break;}
            if v.signum()==sign.signum(){left=t;}else{right=t;}
        }
        let center=(left+right)*0.5;
        if chromatic{
            let width=finite(&policy["maximumChromaticTransitionPixels"])?;
            if width<=0.{return Err("E_RANGE: calibrated chromatic transition width".into());}
            let radius=0.5*width/length;
            b.charge(192,c)?;
            // Reject a smooth ramp wider than the acquired observation bound.
            if value((center-radius).max(0.))> -0.4||value((center+radius).min(1.))<0.4{return Ok(None);}
        }
        Ok(Some((lerp(from,to,center),(support/12_f64.sqrt()).max(tolerance))))
    })();
    b.release(bytes);
    result
}

fn patch(image:&RgbaImage,probe:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<[u8;4]>>{
    let p=probe["pixel"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: registered integer paint observation pixel")?;
    let x=u32::try_from(p[0].as_u64().ok_or("E_TYPE: paint observation x")?)?;
    let y=u32::try_from(p[1].as_u64().ok_or("E_TYPE: paint observation y")?)?;
    let radius=u32::try_from(probe["radius"].as_u64().ok_or("E_TYPE: actual paint patch radius")?)?;
    let minimum=u8::try_from(count(policy,"minimumPaintAlpha")?)?;
    let variation=u8::try_from(policy["maximumPaintVariation"].as_u64().ok_or("E_TYPE: owned paint variation")?)?;
    if radius as usize>count(policy,"maximumPaintProbeRadius")?{return Err("E_LIMIT: paint patch radius exceeds owned policy".into());}
    let Some(left)=x.checked_sub(radius) else{return Ok(None)};
    let Some(top)=y.checked_sub(radius) else{return Ok(None)};
    let Some(right)=x.checked_add(radius).filter(|v|*v<image.width()) else{return Ok(None)};
    let Some(bottom)=y.checked_add(radius).filter(|v|*v<image.height()) else{return Ok(None)};
    let scratch=8192u64;
    b.reserve(scratch)?;
    let result=(||->Result<Option<[u8;4]>>{
        let mut histogram=[[0u64;256];4];let mut low=[255u8;4];let mut high=[0u8;4];
        let count=(u64::from(right-left)+1).checked_mul(u64::from(bottom-top)+1).ok_or("E_LIMIT: paint patch area")?;
        for row in top..=bottom{
            b.charge((u64::from(right-left)+1)*8,c)?;
            for col in left..=right{
                let value=image.get_pixel(col,row).0;
                if value[3]<minimum{return Ok(None);}
                for k in 0..4{let v=value[k];histogram[k][usize::from(v)]+=1;low[k]=low[k].min(v);high[k]=high[k].max(v);}
            }
        }
        let mut median=[0u8;4];
        for k in 0..4{
            if high[k]-low[k]>variation{return Ok(None);}
            b.charge(256,c)?;
            let mut n=0u64;
            for (bucket,value) in histogram[k].iter().enumerate(){n+=value;if n>(count-1)/2{median[k]=bucket as u8;break;}}
        }
        Ok(Some(median))
    })();
    b.release(scratch);
    result
}

fn learn_fill(region:&mut Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let Some(rows)=region.get("appearanceProbes").and_then(Value::as_array) else{return Ok(())};
    let variation=u8::try_from(policy["maximumPaintError"].as_u64().ok_or("E_TYPE: owned heldout paint error")?)?;
    let mut fitted=Vec::<([u8;4],&str)>::new();let mut independent=Vec::<([u8;4],&str)>::new();
    b.charge(u64::try_from(rows.len())?.checked_mul(64).ok_or("E_LIMIT: appearance validation work")?,c)?;
    for row in rows{
        let root=row["evidence"].as_str().ok_or("E_TYPE: exact paint observation root")?;
        let partition=row["partition"].as_str().ok_or("E_TYPE: independent paint observation split")?;
        let target=match partition{"fit"=>&mut fitted,"check"=>&mut independent,
            _=>return Err("E_TYPE: paint evidence split".into())};
        if let Some(values)=row["measuredRgba"].as_array(){
            if values.len()!=4{return Err("E_INTEGRITY: checked paint RGBA extent".into());}
            let mut rgba=[0u8;4];for k in 0..4{rgba[k]=u8::try_from(values[k].as_u64().ok_or("E_TYPE: paint code value")?)?;}
            target.push((rgba,root));
        }
    }
    let mut receipt=json!({"state":"unresolved","fitCount":fitted.len(),"checkCount":independent.len()});
    let levels=u64::from(usize::BITS-fitted.len().max(1).leading_zeros());
    b.charge(u64::try_from(rows.len())?.checked_mul(levels).and_then(|n|n.checked_mul(128)).ok_or("E_LIMIT: paint-source split work")?,c)?;
    let used=fitted.iter().map(|(_,root)|*root).collect::<std::collections::BTreeSet<_>>();
    let distinct_sources=independent.iter().all(|(_,root)|!used.contains(root));
    let mut fill=None;
    if fitted.len()>=2&&!independent.is_empty()&&distinct_sources&&fitted.len()+independent.len()==rows.len(){
        let mut rgba=[0u8;4];
        for k in 0..4{
            let mut hist=[0usize;256];
            b.charge(u64::try_from(fitted.len())?.checked_add(256).ok_or("E_LIMIT: paint fit work")?,c)?;
            for (value,_) in &fitted{hist[usize::from(value[k])]+=1;}
            let mut count=0;
            for (index,n)in hist.into_iter().enumerate(){count+=n;if count>(fitted.len()-1)/2{rgba[k]=index as u8;break;}}
        }
        let worst=fitted.iter().chain(&independent).flat_map(|(known,_)|(0..4).map(move |k|known[k].abs_diff(rgba[k]))).max().unwrap_or(0);
        if worst<=variation{
            fill=Some(format!("#{:02x}{:02x}{:02x}{:02x}",rgba[0],rgba[1],rgba[2],rgba[3]));
            receipt=json!({"state":"heldout-flat-pigment-fit","rgba":rgba,"maximumChannelDeviation":worst,
                "fitSources":fitted.iter().map(|(_,root)|*root).collect::<Vec<_>>(),
                "checkSources":independent.iter().map(|(_,root)|*root).collect::<Vec<_>>(),
                "witnesses":rows.iter().map(|row|json!({"pixel":row["pixel"],"radius":row["radius"],"evidence":row["evidence"]})).collect::<Vec<_>>(),
                "encoding":"source-sRGB-code-values; not material reflectance"});
        }else{receipt["state"]=json!("heldout-pigment-disagreement");receipt["maximumChannelDeviation"]=json!(worst);}
    }
    drop(used);drop(fitted);drop(independent);
    if let Some(fill)=fill{region["fill"]=json!(fill);}
    region["appearanceFit"]=receipt;
    Ok(())
}

pub fn acquire(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    b.reserve(4096)?;
    let mut fitted_fields=serde_json::Map::new();
    for field in ["frame","units","width","height","regions","palette","legend"]{
        let value=request.get(field).ok_or("E_TYPE: exact registered plate drawing fields")?;
        b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        fitted_fields.insert(field.into(),value.clone());
    }
    let mut output=Value::Object(fitted_fields);
    let Some(sources)=request.get("rasterEvidence") else{return Ok(output)};
    if request["units"]!="px"{return Err("E_TYPE: raster contour observation requires registered pixel coordinates".into());}
    let max_sources=count(policy,"maximumRasterSources")?;
    let max_bytes=count(policy,"maximumRasterBytes")?;
    let max_pixels=count(policy,"maximumRasterPixels")?;
    let source_rows=sources.as_object().filter(|rows|!rows.is_empty()&&rows.len()<=max_sources).ok_or("E_LIMIT: actual plate raster evidence count")?;
    let allowed=policy["evidence"].as_array().ok_or("E_TYPE: authorized plate raster roots")?;
    let region_seeds=match request.get("regionSeeds"){
        None=>&[][..],
        Some(rows)=>rows.as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual nonempty Character region seeds")?.as_slice(),
    };
    let mut seeds_by_source=std::collections::BTreeMap::<&str,Vec<&Value>>::new();
    let seed_scratch=u64::try_from(region_seeds.len())?.checked_mul(96).ok_or("E_LIMIT: Character plate seed index scratch")?;
    if !region_seeds.is_empty(){
        if region_seeds.len()>count(&policy["regionDiscovery"],"maximumSeeds")?{return Err("E_LIMIT: Character plate region seed count".into());}
        b.reserve(seed_scratch)?;
        for seed in region_seeds{
            b.charge(96,c)?;
            let root=seed["evidence"].as_str().ok_or("E_EVIDENCE: exact region seed raster pin")?;
            if !source_rows.contains_key(root){return Err("E_EVIDENCE: region seed raster is missing".into());}
            seeds_by_source.entry(root).or_default().push(seed);
        }
    }
    let mut discovery=std::collections::BTreeSet::<&str>::new();
    if let Some(sources)=request.get("unseededRegionSources"){
        let sources=sources.as_array().filter(|v|!v.is_empty()&&v.len()<=max_sources).ok_or("E_LIMIT: actual unseeded raster source extent")?;
        if policy["regionDiscovery"]["unseeded"].is_null(){return Err("E_CAPABILITY: unseeded visible region profile not enrolled".into());}
        for source in sources{
            b.charge(96,c)?;
            let root=source.as_str().ok_or("E_EVIDENCE: exact unseeded discovery raster pin")?;
            if !source_rows.contains_key(root)||!discovery.insert(root){return Err("E_EVIDENCE: missing or repeated unseeded discovery raster".into());}
            b.reserve(128)?;
        }
    }
    let mut region_observations=Vec::new();
    let trace_regions=request["traceObservedRegions"]==true;
    let trace_policy=&policy["regionDiscovery"]["vectorContours"];
    if trace_regions&&(trace_policy.is_null()||seeds_by_source.is_empty()&&discovery.is_empty()){
        return Err("E_CAPABILITY: vector tracing requires enrolled independent raster region sources".into());
    }
    let mut trace_totals=plate_tracing::Totals::default();
    let expected=(u32::try_from(count(request,"width")?)?,u32::try_from(count(request,"height")?)?);
    let max_regions=count(policy,"maximumRegions")?;
    let regions=output["regions"].as_array_mut().filter(|rows|rows.len()<=max_regions).ok_or("E_LIMIT: plate regions")?;
    let max_segments=count(policy,"maximumSegments")?;
    let max_samples=count(policy,"maximumSamples")?;
    // Precharge ledger details before expanding any supported probe.
    let mut scan_count=0u64;
    for region in regions.iter_mut(){
        if let Some(probes)=region.get_mut("appearanceProbes"){
            let probes=probes.as_array_mut().filter(|v|!v.is_empty()&&v.len()<=max_samples).ok_or("E_LIMIT: bounded regional paint observations")?;
            for sample in probes{
                let sample=sample.as_object_mut().ok_or("E_TYPE: regional paint probe")?;
                sample.remove("measuredRgba");sample.remove("observationMethod");
                let root=sample.get("evidence").and_then(Value::as_str).ok_or("E_TYPE: exact paint probe source pin")?;
                if !source_rows.contains_key(root){return Err("E_EVIDENCE: paint probe raster is missing".into());}
                scan_count=scan_count.checked_add(1).ok_or("E_LIMIT: plate scan count")?;
            }
            if region["closed"]!=true||!region["fill"].is_null(){return Err("E_AUTHORITY: new pigment acquisition requires a blank closed region".into());}
        }
        let segments=region["segments"].as_array_mut().filter(|rows|rows.len()<=max_segments).ok_or("E_LIMIT: plate segments")?;
        for segment in segments{
            let record=segment.as_object_mut().ok_or("E_TYPE: actual plate segment record")?;
            record.remove("startObservation");record.remove("endObservation");
            for (probe,pin) in [("startProbe","startEvidence"),("endProbe","endEvidence")]{
                if segment.get(probe).is_some(){
                    let root=segment[pin].as_str().ok_or("E_TYPE: actual endpoint contour evidence pin")?;
                    if !source_rows.contains_key(root){return Err("E_EVIDENCE: endpoint contour probe raster is missing".into());}
                    scan_count=scan_count.checked_add(1).ok_or("E_LIMIT: plate endpoint probe count")?;
                }
            }
            let samples=segment["samples"].as_array_mut().filter(|rows|rows.len()<=max_samples).ok_or("E_LIMIT: plate samples")?;
            b.charge(u64::try_from(samples.len())?,c)?;
            for s in samples{
                let sample=s.as_object_mut().ok_or("E_TYPE: actual plate observation record")?;
                sample.remove("observationMethod");
                if s.get("probe").is_some(){
                    let root=s["evidence"].as_str().ok_or("E_TYPE: contour probe source pin")?;
                    if !source_rows.contains_key(root){return Err("E_EVIDENCE: contour probe raster is missing".into());}
                    scan_count=scan_count.checked_add(1).ok_or("E_LIMIT: plate scan count")?;
                }
            }
        }
    }
    if scan_count==0&&seeds_by_source.is_empty()&&discovery.is_empty(){return Err("E_EVIDENCE: provided plate raster has no actual stated contour or region probes".into());}
    b.reserve(scan_count.checked_mul(2048).ok_or("E_LIMIT: observed contour points")?)?;
    let mut cumulative=0usize;
    for (root,source) in source_rows{
        b.charge(u64::try_from(allowed.len())?.checked_mul(64).ok_or("E_LIMIT: plate authorization work")?,c)?;
        if root.len()!=64||!allowed.iter().any(|e|e.as_str()==Some(root.as_str())){
            return Err("E_EVIDENCE: plate raster root is not authorized".into());
        }
        let source=source["nativeBytes"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: bounded original plate raster")?;
        cumulative=cumulative.checked_add(source.len()).filter(|n|*n<=max_bytes).ok_or("E_LIMIT: cumulative plate raster bytes")?;
        b.reserve(u64::try_from(source.len())?)?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(source.len())?;
        let mut hash=Sha256::new();
        for row in source.chunks(4096){
            b.charge(u64::try_from(row.len())?.checked_mul(8).ok_or("E_LIMIT: prepare plate raster bytes")?,c)?;
            let start=bytes.len();
            for octet in row{bytes.push(u8::try_from(octet.as_u64().ok_or("E_TYPE: plate source octet")?)?);}
            hash.update(&bytes[start..]);
        }
        if format!("{:x}",hash.finalize()).as_str()!=root.as_str(){return Err("E_HASH: actual plate raster evidence differs from its grant".into());}
        // Transparent, registered PNG plates are an explicitly supported input;
        // opaque internal edges require explicitly calibrated chromatic probes.
        if !bytes.starts_with(b"\x89PNG\r\n\x1a\n"){return Err("E_CAPABILITY: registered contour acquisition requires original PNG evidence".into());}
        let mut at=8usize;
        let mut srgb=false;let mut custom_profile=false;
        while at<bytes.len(){
            b.charge(1,c)?;
            let header=bytes.get(at..at.checked_add(8).ok_or("E_LIMIT: plate PNG header")?).ok_or("E_TRUNCATED: plate PNG header")?;
            if &header[4..8]==b"sRGB"{srgb=true;}
            if &header[4..8]==b"iCCP"||&header[4..8]==b"cICP"{custom_profile=true;}
            if &header[4..8]==b"acTL"{return Err("E_CAPABILITY: plate contour input must be an unambiguous still raster".into());}
            let extent=usize::try_from(u32::from_be_bytes(header[..4].try_into()?))?;
            at=at.checked_add(extent).and_then(|n|n.checked_add(12)).filter(|n|*n<=bytes.len()).ok_or("E_TRUNCATED: plate PNG chunk")?;
        }
        let image=crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,max_pixels,max_pixels,Some(expected),b,c)?;
        if image.dimensions()!=expected{return Err("E_TYPE: a plate raster must be registered in the same post-orientation frame".into());}
        let mut matched=false;
        if let Some(seeds)=seeds_by_source.get(root.as_str()){
            matched=true;
            let mut evidence=if srgb&&!custom_profile{
                region_discovery::observe(&image,seeds,root,&policy["regionDiscovery"],b,c)?
            }else{
                b.reserve(1024)?;
                json!({"schema":"asterion.character-visible-regions/1","source":root,
                    "state":"unresolved-source-color-calibration","regions":[],"canonicalMutation":false})
            };
            if trace_regions{
                let vector=plate_tracing::acquire(&evidence,trace_policy,&mut trace_totals,b,c)?;
                evidence["editableVectorObservation"]=vector;
            }
            region_observations.push(evidence);
        }
        if discovery.contains(root.as_str()){
            matched=true;
            let mut evidence=if srgb&&!custom_profile{
                region_discovery::discover(&image,root,&policy["regionDiscovery"]["unseeded"],b,c)?
            }else{
                b.reserve(1024)?;
                json!({"schema":"asterion.character-visible-regions/1","source":root,
                    "state":"unresolved-source-color-calibration","mode":"unseeded","regions":[],"canonicalMutation":false})
            };
            if trace_regions{
                let vector=plate_tracing::acquire(&evidence,trace_policy,&mut trace_totals,b,c)?;
                evidence["editableVectorObservation"]=vector;
            }
            if let Some(catalog)=request["featureMatchCatalog"].get(root.as_str()){
                if catalog["frame"]!=request["frame"]{return Err("E_BINDING: exact registered Character prototype frame".into());}
                let matched=plate_match::observe_with_image(&evidence,catalog,expected,Some(&image),b,c)?;
                evidence["featureCorrespondence"]=matched;
            }
            region_observations.push(evidence);
        }
        for region in regions.iter_mut(){
            b.charge(1,c)?;
            if let Some(probes)=region.get_mut("appearanceProbes").and_then(Value::as_array_mut){
                b.charge(u64::try_from(probes.len())?,c)?;
                for sample in probes{
                    if sample["evidence"].as_str()!=Some(root.as_str()){continue;}
                    matched=true;
                    let measurement=if srgb&&!custom_profile{patch(&image,sample,policy,b,c)?}else{None};
                    sample["measuredRgba"]=json!(measurement);
                    sample["observationMethod"]=json!("actual-registered-sRGB-interior-patch");
                }
            }
            for segment in region["segments"].as_array_mut().ok_or("E_TYPE: actual plate segments")?{
                for (probe,pin,coordinate,receipt) in [("startProbe","startEvidence","start","startObservation"),
                    ("endProbe","endEvidence","end","endObservation")]{
                    if segment[pin].as_str()!=Some(root.as_str()){continue;}
                    let Some(probe)=segment.get(probe) else{continue};
                    matched=true;
                    let method=probe_mode(probe)?;
                    let measurement=observe(&image,probe,policy,srgb&&!custom_profile,b,c)?;
                    if let Some((point,sigma))=measurement{
                        segment[coordinate]=json!(point);
                        segment[receipt]=json!({"state":"observed","source":root,"sigmaPixels":sigma,
                            "frame":request["frame"],"method":method});
                    }else{
                        segment[receipt]=json!({"state":"unresolved","source":root,"frame":request["frame"],
                            "method":method});
                    }
                }
                let samples=segment["samples"].as_array_mut().ok_or("E_TYPE: actual plate samples")?;
                b.charge(u64::try_from(samples.len())?,c)?;
                for sample in samples{
                    if sample["evidence"].as_str()!=Some(root.as_str()){continue;}
                    let Some(probe)=sample.get("probe") else{continue};
                    matched=true;
                    let method=probe_mode(probe)?;
                    let measurement=observe(&image,probe,policy,srgb&&!custom_profile,b,c)?;
                    if let Some((position,sigma))=measurement{
                        sample["visibility"]=json!("visible");sample["point"]=json!(position);sample["sigma"]=json!(sigma);
                    }else{
                        sample["visibility"]=json!("unresolved");
                        sample["point"]=Value::Null;sample["sigma"]=Value::Null;
                    }
                    sample["observationMethod"]=json!(method);
                    sample["frame"]=request["frame"].clone();
                }
            }
        }
        if !matched{return Err("E_EVIDENCE: unused plate raster source".into());}
        let pixels=u64::from(expected.0).checked_mul(u64::from(expected.1)).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: plate raster bytes")?;
        let temporary=u64::try_from(bytes.len())?.checked_add(pixels).ok_or("E_LIMIT: plate decode release")?;
        drop(image);drop(bytes);b.release(temporary);
    }
    for region in regions.iter_mut(){learn_fill(region,policy,b,c)?;}
    drop(seeds_by_source);b.release(seed_scratch);
    let discovery_scratch=u64::try_from(discovery.len())?.checked_mul(128).ok_or("E_LIMIT: unseeded region-source index scratch")?;
    drop(discovery);b.release(discovery_scratch);
    output["regionObservations"]=Value::Array(region_observations);
    Ok(output)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn only_a_single_supported_visible_alpha_edge_yields_a_planar_point(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        let policy=json!({"maximumProbeCells":12,"alphaThreshold":128.,"minimumAlphaContrast":25.,"minimumSigmaPixels":0.1});
        let scan=json!({"from":[0.,0.],"to":[3.,0.]});
        let image=|values:[u8;4]|RgbaImage::from_fn(4,1,|x,_|image::Rgba([1,2,3,values[x as usize]]));
        let (p,sigma)=observe(&image([0,0,255,255]),&scan,&policy,true,&mut budget,&cancel).unwrap().unwrap();
        assert!((p[0]-(1.+128./255.)).abs()<1.0e-8);
        assert!(sigma>=0.1);
        assert!(observe(&image([0,255,0,255]),&scan,&policy,true,&mut budget,&cancel).unwrap().is_none());
        assert!(observe(&image([255,255,255,255]),&scan,&policy,true,&mut budget,&cancel).unwrap().is_none());
        assert!(observe(&image([0,128,255,255]),&scan,&policy,true,&mut budget,&cancel).unwrap().is_none());
    }

    #[test]
    fn opaque_region_boundary_requires_calibrated_abrupt_two_endmember_evidence(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        let policy=json!({"maximumProbeCells":12,"minimumSigmaPixels":0.1,
            "minimumChromaticContrast":0.25,"maximumChromaticMixtureResidual":0.01,
            "maximumChromaticTransitionPixels":1.});
        let scan=json!({"kind":"opaque-chromatic","from":[0.,0.],"to":[3.,0.]});
        let image=|colors:[[u8;4];4]|RgbaImage::from_fn(4,1,|x,_|image::Rgba(colors[x as usize]));
        let red=[255,0,0,255];let blue=[0,0,255,255];let green=[0,255,0,255];let clear=[255,0,0,1];
        let source=image([red,red,blue,blue]);
        let (p,_)=observe(&source,&scan,&policy,true,&mut budget,&cancel).unwrap().unwrap();
        assert!((p[0]-1.5).abs()<1.0e-8);
        assert!(observe(&source,&scan,&policy,false,&mut budget,&cancel).unwrap().is_none());
        assert!(observe(&image([red,green,blue,blue]),&scan,&policy,true,&mut budget,&cancel).unwrap().is_none());
        assert!(observe(&image([red,clear,blue,blue]),&scan,&policy,true,&mut budget,&cancel).unwrap().is_none());
        let ramp=image([[0,0,0,255],[156,156,156,255],[213,213,213,255],[255,255,255,255]]);
        assert!(observe(&ramp,&scan,&policy,true,&mut budget,&cancel).unwrap().is_none());
    }

}

/// Check pigment observations against the actual editable cubic contour,
/// not just against the alpha of some nearby region in the source raster.
#[path="owned_character_curve_refit.rs"]mod observed_curve_refit;
fn verify_occluded_landmark(request:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use crate::owned_mechanics::interval::Range;
    let study=&request["study"];
    if study["width"].as_u64()!=Some(u64::from(width))||study["height"].as_u64()!=Some(u64::from(height))
        ||!study["resource"].is_null()||!study["transform"].is_null()
        ||study["visible"]==false||study["included"]==false
        ||!study["opacity"].is_null()&&study["opacity"]!=1.
        ||!study["blend"].is_null()&&study["blend"]!="normal"{
        return Err("E_BINDING: actual unchanged independent normal-composited study canvas".into());
    }
    let paths=study["paths"].as_array().ok_or("E_BINDING: actual ordered independent garment paths")?;
    let source=|selector:&Value|->Result<(usize,&Value)>{
        let at=usize::try_from(selector["index"].as_u64().ok_or("E_BINDING: actual study path index")?)?;
        let path=paths.get(at).ok_or("E_BINDING: occlusion path outside actual study ordering")?;
        if path["id"].as_str().filter(|v|!v.is_empty()).is_none()||path["id"]!=selector["id"]{
            return Err("E_BINDING: actual enrolled ordered occlusion path identity".into());
        }
        Ok((at,path))
    };
    let (front,occluder)=source(&request["foreground"])?;
    let (behind,underlay)=source(&request["underlying"])?;
    if front<=behind||occluder["id"]==underlay["id"]||occluder["visible"]==false||occluder["included"]==false
        ||underlay["visible"]==false||underlay["included"]==false{
        return Err("E_BINDING: no actual foreground garment over the enrolled underlying study path".into());
    }
    let u=finite(&request["sourceCoordinate"])?;
    let sigma=finite(&request["sourceUncertainty"])?;
    let margin=finite(&request["minimumPixelMargin"])?;
    let scale=point(&request["scale"])?;let offset=point(&request["offset"])?;
    if sigma<0.||margin<1.||margin>f64::from(width.min(height)){
        return Err("E_RANGE: actual canonical uncertainty and bounded independent pixel margin".into());
    }
    let s=Range::exact;
    let canonical=s(u).add(Range::interval(-sigma,sigma));
    let coordinates=std::array::from_fn::<_,2,_>(|i|offset[i]+scale[i]*u);
    let extent=std::array::from_fn::<_,2,_>(|i|canonical.mul(s(scale[i])).add(s(offset[i])).add(Range::interval(-margin,margin)));
    let mut patch=[[0u32;2];2];
    for i in 0..2{
        let range=extent[i];let limit=[width,height][i];
        let first=libm::floor(range.low);let last=libm::ceil(range.high);
        if !range.defined||!coordinates[i].is_finite()||first<0.||last>=f64::from(limit){
            b.reserve(1024)?;
            return Ok(json!({"complete":false,"state":"projected-uncertainty-outside-actual-study","visibleMarkInferred":false}));
        }
        patch[i]=[first as u32,last as u32];
    }
    let size=crate::native_program::value_bytes(occluder,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size.checked_mul(3).and_then(|x|x.checked_add(4096)).ok_or("E_LIMIT: actual opaque foreground path storage")?)?;
    b.charge(size.div_ceil(16)+1,c)?;
    // Keep the actual fill, stroke and opacity. Unlike a contour-membership
    // test, forcing an opaque color would silently overlook transparent
    // clothing. Only the actual foreground is rasterized; nothing is edited.
    let illustration=json!({"width":width,"height":height,"paths":[occluder]});
    let never_read=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: isolated native occlusion must not read unrelated resources".into())};
    let mut work=0;
    let result=crate::neutral_view::rasterize_illustration_observed(&illustration,Some([width,height]),&never_read,c,
        b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work),&mut work);
    b.charge(work,c)?;
    let (mask,peak)=result?;
    b.reserve(peak)?;
    let mut covered=true;
    for y in patch[1][0]..=patch[1][1]{
        b.charge(u64::from(patch[0][1]-patch[0][0])+1,c)?;
        if (patch[0][0]..=patch[0][1]).any(|x|mask.get_pixel(x,y).0[3]!=255){covered=false;break;}
    }
    b.reserve(4096)?;
    Ok(json!({"complete":covered,"state":if covered{"occluded-under-actual-opaque-study-paint"}else{"unproved-opaque-occlusion"},
        "projectedNativePoint":coordinates,"outwardNativeFootprint":extent.map(|r|[r.low,r.high]),"coveredNativePixelPatch":patch,
        "foreground":request["foreground"],"underlying":request["underlying"],"visibleMarkInferred":false,"studyPixelsEdited":false}))
}

fn fully_opaque_role_fill(fill:&Value)->bool{
    if let Some(hex)=fill.as_str(){
        let hex=hex.trim_start_matches('#');
        return hex.as_bytes().iter().all(u8::is_ascii_hexdigit)&&(hex.len()==6 || hex.len()==8&&hex[6..].eq_ignore_ascii_case("ff"));
    }
    let Some(values)=fill.as_array().filter(|v|matches!(v.len(),3|4))else{return false;};
    let mut scale=1.;
    for value in values{
        let Some(value)=value.as_f64().filter(|v|v.is_finite()&&(0. ..=255.).contains(v))else{return false;};
        if value>1.{scale=255.;}
    }
    values.len()==3||values[3].as_f64()==Some(scale)
}

fn verify_visible_study_role(request:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let original=&request["study"];
    let pointer=request["path"].as_str().filter(|s|s.len()<=4096&&s.starts_with('/'))
        .ok_or("E_SCOPE: exact authored editable study path pointer")?;
    let id=request["pathId"].as_str().filter(|s|!s.is_empty())
        .ok_or("E_SCOPE: exact authored editable study path identity")?;
    let path=original.pointer(pointer).ok_or("E_SCOPE: the independent editable study path does not exist")?;
    if path["id"]!=id{
        return Err("E_SCOPE: the signed editable study role changed identity".into());
    }
    let key=if path.get("fill").is_none()&&path.get("color").is_some(){"color"}else{"fill"};
    let closed=path["closed"]==true||path["commands"].as_array().and_then(|v|v.last())
        .is_some_and(|v|matches!(v["op"].as_str(),Some("close"|"Z")));
    if !closed||!fully_opaque_role_fill(&path[key]){
        return Ok(json!({"complete":false,"reason":"unresolved-no-actual-opaque-closed-role"}));
    }
    let samples=request["witnesses"].as_array().filter(|v|(1..=64).contains(&v.len()))
        .ok_or("E_EVIDENCE: actual bounded original calibrated footprint list")?;
    b.reserve(u64::try_from(samples.len())?.checked_mul(128).ok_or("E_LIMIT: retained independent study footprints")?)?;
    let mut rects=Vec::with_capacity(samples.len());
    for sample in samples{
        b.charge(64,c)?;
        let xy=sample["pixel"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual registered study footprint")?;
        let uint=|v:&Value|->Result<u32>{Ok(u32::try_from(v.as_u64().ok_or("E_TYPE: exact native footprint coordinates")?)?)};
        let (x,y,r)=(uint(&xy[0])?,uint(&xy[1])?,uint(&sample["radius"])?);
        let (Some(l),Some(t),Some(z),Some(d))=(x.checked_sub(r),y.checked_sub(r),
            x.checked_add(r).filter(|n|*n<width),y.checked_add(r).filter(|n|*n<height)) else{
            return Ok(json!({"complete":false,"reason":"original-uncertainty-crosses-the-study-canvas"}));
        };
        rects.push([l,t,z,d]);
    }
    let extent=crate::native_program::value_bytes(original,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(extent.checked_mul(2).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: actual editable study role render clone")?)?;
    b.charge(extent,c)?;let mut controlled=original.clone();
    let deny=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: editable study proof cannot load unbound raster backing".into())};
    for (fill,expected) in [("#000000ff",0),("#ffffffff",255)]{
        // Counterfactual pigment change in the already signed geometry. A
        // concealed path, insufficient alpha, outline or overpaint on any
        // certified sample cannot yield both full opposing responses.
        let selected=controlled.pointer_mut(pointer).ok_or("E_INTEGRITY: exact editable study path clone")?;
        selected[key]=json!(fill);
        let mut work=0u64;
        let output=crate::neutral_view::rasterize_illustration_observed(&controlled,Some([width,height]),&deny,c,
            b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work),&mut work);
        b.charge(work,c)?;
        let (rgba,peak)=output?;
        b.reserve(peak)?;
        for &[l,t,z,d] in &rects{
            for row in t..=d{
                b.charge(u64::from(z-l)+1,c)?;
                if (l..=z).any(|x|rgba.get_pixel(x,row).0!=[expected,expected,expected,255]){
                    return Ok(json!({"complete":false,"reason":"unresolved-role-not-visible-through-actual-study-composition"}));
                }
            }
        }
        drop(rgba);b.release(peak);
    }
    Ok(json!({"complete":true,"checkedPatches":rects.len(),
        "method":"independently-observed-opaque-role-contribution-in-exact-study-composition","sourceStudyModified":false}))
}

pub fn verify_coverage(request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let width=u32::try_from(count(request,"width")?)?;let height=u32::try_from(count(request,"height")?)?;
    if let Some(probe)=request.get("editableStudyLandmark").filter(|row|!row.is_null()){
        if ["witnesses","occludedLandmark","exteriorProtection","observedBoundaryRefit"].iter().any(|k|request.get(*k).is_some()){
            return Err("E_TYPE: separate original-bound composed study landmark observation".into());
        }
        let result=b.with_live_scope(|b|verify_visible_study_role(probe,width,height,b,c))?;
        b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        return Ok(result);
    }
    if let Some(probe)=request.get("occludedLandmark").filter(|row|!row.is_null()){
        if request.get("witnesses").is_some()||request.get("exteriorProtection").is_some()||request.get("observedBoundaryRefit").is_some(){
            return Err("E_TYPE: separate independently observed occluded-landmark request".into());
        }
        let result=b.with_live_scope(|b|verify_occluded_landmark(probe,width,height,b,c))?;
        let observed=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(observed)?;
        return Ok(result);
    }
    if let Some(exterior)=request.get("exteriorProtection").filter(|v|!v.is_null()){
        if request.get("witnesses").is_some(){return Err("E_TYPE: separate sparse membership and whole native study exterior proofs".into());}
        return plate_preservation::observe(exterior,width,height,b,c);
    }
    if let Some(refit)=request.get("observedBoundaryRefit").filter(|v|!v.is_null()){
        if request.get("witnesses").is_some(){return Err("E_TYPE: separate observed-curve and pigment membership proofs".into());}
        return observed_curve_refit::verify(refit,width,height,b,c);
    }
    let witnesses=request["witnesses"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual pigment membership witnesses")?;
    let tree=crate::native_program::value_bytes(&request["path"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(tree.checked_mul(2).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: independent pigment canvas metadata")?)?;
    b.charge(tree, c)?;
    let mut path=request["path"].clone();
    path["fill"]=json!("#ffffffff");
    let illustration=json!({"width":width,"height":height,"paths":[path]});
    let mut work=0;
    let never_read=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: isolated pigment membership check needs no external resources".into())};
    let result=crate::neutral_view::rasterize_illustration_observed(&illustration,Some([width,height]),&never_read,c,
        b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work),&mut work);
    b.charge(work,c)?;
    let (mask,peak)=result?;
    b.reserve(peak)?;
    for witness in witnesses{
        let coordinates=witness["pixel"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: registered actual pigment position")?;
        let x=u32::try_from(coordinates[0].as_u64().ok_or("E_TYPE: actual pigment x position")?)?;
        let y=u32::try_from(coordinates[1].as_u64().ok_or("E_TYPE: actual pigment y position")?)?;
        let radius=u32::try_from(witness["radius"].as_u64().ok_or("E_TYPE: actual pigment radius")?)?;
        let expected=match witness.get("membership").and_then(Value::as_str){
            None if witness.get("membership").is_none()=>255,
            Some("inside")=>255,Some("outside")=>0,
            _=>return Err("E_TYPE: exact enrolled inside or outside native path membership".into()),
        };
        let Some(left)=x.checked_sub(radius) else{return Ok(json!({"complete":false}))};
        let Some(top)=y.checked_sub(radius) else{return Ok(json!({"complete":false}))};
        let Some(right)=x.checked_add(radius).filter(|v|*v<width) else{return Ok(json!({"complete":false}))};
        let Some(bottom)=y.checked_add(radius).filter(|v|*v<height) else{return Ok(json!({"complete":false}))};
        for row in top..=bottom{
            b.charge(u64::from(right-left)+1,c)?;
            if (left..=right).any(|column|mask.get_pixel(column,row).0[3]!=expected){return Ok(json!({"complete":false}));}
        }
    }
    Ok(json!({"complete":true,"checkedPatches":witnesses.len(),"method":"isolate-and-rasterize-actual-closed-cubic-region"}))
}

#[cfg(test)]
mod pigment_tests{
    use super::*;
    #[test]
    fn actual_layered_clothing_has_to_stay_opaque_over_the_entire_projected_uncertainty(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut request=json!({"width":160,"height":60,"occludedLandmark":{
            "study":{"width":160,"height":60,"paths":[
                {"id":"body","points":[[90,7],[147,7],[147,52],[90,52]],"closed":true,"fill":"#8899aaff"},
                {"id":"cloth","points":[[105,10],[130,10],[130,44],[105,44]],"closed":true,"fill":"#304050ff"}]},
            "foreground":{"index":1,"id":"cloth"},"underlying":{"index":0,"id":"body"},
            "sourceCoordinate":0.32,"sourceUncertainty":0.03,"scale":[60.,0.],"offset":[100.,22.],"minimumPixelMargin":1.}});
        let accepted=verify_coverage(&request,&mut b,&c).unwrap();
        assert_eq!(accepted["state"],"occluded-under-actual-opaque-study-paint");
        assert_eq!(accepted["visibleMarkInferred"],false);
        request["occludedLandmark"]["sourceUncertainty"]=json!(0.21);
        let uncertain=verify_coverage(&request,&mut b,&c).unwrap();
        assert_eq!(uncertain["complete"],false);
        request["occludedLandmark"]["sourceUncertainty"]=json!(0.03);
        request["occludedLandmark"]["study"]["paths"][1]["opacity"]=json!(0.7);
        let pigment=verify_coverage(&request,&mut b,&c).unwrap();
        assert_eq!(pigment["complete"],false);
        request["occludedLandmark"]["foreground"]=json!({"index":0,"id":"body"});
        request["occludedLandmark"]["underlying"]=json!({"index":1,"id":"cloth"});
        assert!(verify_coverage(&request,&mut b,&c).is_err());
    }

    #[test]
    fn scoped_study_landmark_observes_actual_affine_layers_and_rejects_visible_overpaint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let mut row=json!({"width":48,"height":40,"editableStudyLandmark":{
            "study":{"width":48,"height":40,"layers":[{"transform":[1,0,0,1,15,0],
                "paths":[{"id":"morphology","closed":true,"fill":"#af5096","points":[[1,5],[16,5],[16,26],[1,26]]}]}]},
            "path":"/layers/0/paths/0","pathId":"morphology","witnesses":[{"pixel":[23,15],"radius":2}]}});
        let accepted=verify_coverage(&row,&mut b,&c).unwrap();
        assert_eq!(accepted["complete"],true);
        assert_eq!(accepted["sourceStudyModified"],false);
        assert_eq!(row["editableStudyLandmark"]["study"]["layers"][0]["paths"][0]["fill"],"#af5096");
        row["editableStudyLandmark"]["study"]["layers"].as_array_mut().unwrap().push(json!({"paths":[
            {"id":"other-role","closed":true,"fill":"#3099cc","points":[[19,8],[29,8],[29,25],[19,25]]}]}));
        assert_eq!(verify_coverage(&row,&mut b,&c).unwrap()["complete"],false);
        row["editableStudyLandmark"]["study"]["layers"][1]["included"]=json!(false);
        row["editableStudyLandmark"]["study"]["layers"][0]["opacity"]=json!(0.5);
        assert_eq!(verify_coverage(&row,&mut b,&c).unwrap()["complete"],false);
    }

    #[test]
    fn paint_fit_excludes_partial_alpha_and_probes_outside_the_actual_path(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(16<<20,1<<25);
        let opaque=RgbaImage::from_pixel(5,5,image::Rgba([90,40,130,255]));
        let transparent=RgbaImage::from_pixel(5,5,image::Rgba([90,40,130,100]));
        let policy=json!({"maximumPaintProbeRadius":2,"minimumPaintAlpha":230,"maximumPaintVariation":0});
        let anchor=json!({"pixel":[2,2],"radius":1});
        assert_eq!(patch(&opaque,&anchor,&policy,&mut budget,&cancel).unwrap(),Some([90,40,130,255]));
        assert!(patch(&transparent,&anchor,&policy,&mut budget,&cancel).unwrap().is_none());
        let path=json!({"points":[[1.,1.],[4.,1.],[4.,4.],[1.,4.]],"closed":true});
        let sample=|pixel|json!({"width":6,"height":6,"path":path,"witnesses":[{"pixel":pixel,"radius":0}]});
        assert_eq!(verify_coverage(&sample([2,2]),&mut budget,&cancel).unwrap()["complete"],true);
        assert_eq!(verify_coverage(&sample([4,4]),&mut budget,&cancel).unwrap()["complete"],false);
    }
}
