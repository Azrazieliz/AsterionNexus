//! Transfer actual independently repeated, registered pigment variation into
//! editable charts on the verified hidden interior of the *completed* patch.
//! The target foreground is geometry evidence only, never a texture donor.
use super::{camera_sign,count,coverage_cell,digest_pin,positive,project,texture,texture_sample,trace_with_uncertainty,tuple,values,
    Interval,Matrix,Pixel,Point,Projected};
use super::super::{depth,mask,texture_preview};
use crate::{owned_inference::Budget,Result};
use image::{DynamicImage,ImageFormat,ImageReader};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn key(value:&Value)->Result<&str>{
    value.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_EVIDENCE: exact signed alternate texture capture identity".into())
}
fn size(value:&Value)->Result<usize>{
    let n=count(value)?;
    if n==0{return Err("E_LIMIT: actual positive alternate texture bound".into());}
    Ok(n)
}
fn source_lineage<'a>(v:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let rows=v["captureLineage"].as_array().filter(|r|(1..=64).contains(&r.len())).ok_or("E_EVIDENCE: bounded exact alternate texture source lineage")?;
    for row in rows{b.charge(32,c)?;reserve_keys(b,[key(row)?],pins)?;}
    Ok(())
}
fn reserve_keys<'a>(b:&mut Budget,keys:impl IntoIterator<Item=&'a str>,pins:&mut BTreeSet<&'a str>)->Result<()>{
    for item in keys{if !pins.contains(item){b.reserve(128)?;pins.insert(item);}}
    Ok(())
}
fn occupied_sources<'a>(request:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<&'a str>>{
    let target=&request["occlusionCapture"];
    let mut pins=BTreeSet::new();
    reserve_keys(b,[key(&target["evidenceRoot"])?,key(&target["sourceWork"])?,digest_pin(&target["sourceMediaSha256"])?,
        key(&target["nativeDepth"]["sourceRoot"])?,digest_pin(&target["nativeDepth"]["sha256"])?],&mut pins)?;
    source_lineage(target,&mut pins,b,c)?;
    let vertices=request["vertices"].as_array().ok_or("E_INTEGRITY: measured Character patch vertices present")?;
    for row in vertices.iter().filter(|v|v["visibility"]!="occluded"){
        b.charge(32,c)?;
        reserve_keys(b,[key(&row["evidence"])?,key(&row["sourceWork"])?,digest_pin(&row["sourceMediaSha256"])?],&mut pins)?;
        source_lineage(row,&mut pins,b,c)?;
    }
    Ok(pins)
}
pub(super) struct View<'a>{
    pub(super) root:&'a str,work:&'a str,capture:&'a Value,width:usize,height:usize,matrix:Matrix,
    pub(super) heldout:bool,pub(super) uncertainty:f64,radius:f64,
}
impl<'a> View<'a>{
    pub(super) fn admit(v:&'a Value,request:&Value,policy:&Value,scope:&Value,occupied:&mut BTreeSet<&'a str>,
        aggregate:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let root=key(&v["evidenceRoot"])?;let work=key(&v["sourceWork"])?;
        let pins=&policy["capturePins"][root];
        let heldout=match v["partition"].as_str(){Some("fit")=>false,Some("heldout")=>true,
            _=>return Err("E_SCOPE: exact separately signed texture observation role".into())};
        let native_color=&v["nativeColor"];let native_depth=&v["nativeDepth"];
        let schema=policy["captureSchema"].as_str().unwrap_or("asterion.character-hidden-patch-texture-capture/1");
        if v["schema"]!=schema||v["partition"]!=pins["partition"]
            ||v["component"]!=request["component"]||v["component"]!=scope["component"]
            ||v["frame"]!=request["frame"]||v["characterForm"]!=scope["characterForm"]
            ||v["registeredStateSha256"]!=scope["registeredStateSha256"]
            ||v["pixelConvention"]!="top-left-pixel-cell"||v["units"]!="m"
            ||native_color["schema"]!="asterion.character-calibrated-original-diffuse-rgb16/1"
            ||native_color["encoding"]!="u16-linear-srgb-diffuse-reflectance"||native_color["mime"]!="image/png"
            ||native_color["calibrationSha256"]!=policy["calibrationSha256"]
            ||native_color["captureRoot"]!=v["evidenceRoot"]||native_color["frame"]!=v["frame"]||native_color["component"]!=v["component"]
            ||native_color["extent"]!=v["extent"]||native_color["pixelConvention"]!=v["pixelConvention"]{
            return Err("E_SCOPE: exact same-form, component, registered state, calibrated reflectance raster and partition required".into());
        }
        let mut own=BTreeSet::new();
        reserve_keys(b,[root,work],&mut own)?;
        for (name,row) in [("color",native_color),("depth",native_depth)]{
            for field in ["sourceRoot","encodedBytes","sha256"]{
                b.charge(16,c)?;
                if row[field]!=pins[name][field]{return Err("E_EVIDENCE: separately pinned alternate color and depth originals".into());}
            }
            for item in [key(&row["sourceRoot"])?,digest_pin(&row["sha256"])?]{
                b.reserve(128)?;
                if !own.insert(item){return Err("E_EVIDENCE: alternate texture capture reuses a byte/source identity".into());}
            }
        }
        source_lineage(v,&mut own,b,c)?;
        if own.iter().any(|key|occupied.contains(key)){
            return Err("E_EVIDENCE: alternate fit, heldout, target foreground and metric sources must be independent by work, capture and original".into());
        }
        occupied.extend(own);
        let extent=values(&v["extent"],2)?;let width=size(&extent[0])?;let height=size(&extent[1])?;
        let pixels=width.checked_mul(height).ok_or("E_LIMIT: actual registered texture raster extent")?;
        if pixels>size(&policy["maximumPixelsPerView"])?||width>1usize<<30||height>1usize<<30{
            return Err("E_LIMIT: actual admitted alternate registered color/depth pixel extent".into());
        }
        *aggregate=aggregate.checked_sub(pixels).ok_or("E_LIMIT: aggregate alternate registered color/depth pixel extent")?;
        let rows=values(&v["camera"],3)?;
        let matrix=[tuple(&rows[0])?,tuple(&rows[1])?,tuple(&rows[2])?];
        if camera_sign(&matrix)==0||((0..3).map(|k|matrix[2][k].powi(2)).sum::<f64>()-1.).abs()>1e-8{
            return Err("E_EVIDENCE: alternate RGB-D camera requires finite projective rank and unit metric axial denominator".into());
        }
        let uncertainty=positive(&native_color["maximumChannelError"])?;
        let radius=positive(&v["pixelLocalizationError"])?;
        if uncertainty<0.5/f64::from(u16::MAX)||uncertainty>positive(&policy["maximumCalibratedChannelUncertainty"])?
            ||radius>0.499||radius>positive(&policy["maximumPixelLocalizationError"])?{
            return Err("E_EVIDENCE: actual RGB-D calibration uncertainty must cover code quantization and spatial registration".into());
        }
        Ok(Self{root,work,capture:v,width,height,matrix,heldout,uncertainty,radius})
    }
}
fn verify_linear_code_domain(raw:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    // Reject metadata with competing color semantics. This is a fixed raw
    // linear 16-bit operational reflectance encoding, not display PNG input.
    mask::admitted_png(raw,16,&[2],b,c)?;
    let mut at=8;
    while at<raw.len(){
        b.charge(16,c)?;
        let n=usize::try_from(u32::from_be_bytes(raw[at..at+4].try_into()?))?;
        let id=&raw[at+4..at+8];
        if [b"sRGB",b"gAMA",b"iCCP",b"cHRM",b"cICP",b"mDCV",b"cLLI",b"tRNS"].iter().any(|tag|id==&tag[..]){
            return Err("E_SCOPE: competing display RGB, transfer curve, or alpha metadata is not admitted for raw linear diffuse originals".into());
        }
        at=at.checked_add(12).and_then(|v|v.checked_add(n)).ok_or("E_LIMIT: actual RGB16 PNG chunk extent")?;
    }
    Ok(())
}
fn decode_color(view:&View<'_>,aggregate:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<image::ImageBuffer<image::Rgb<u16>,Vec<u16>>>{
    let original=&view.capture["nativeColor"];let input=&view.capture["nativeColorInput"];
    let rows=input.get("nativeBytes").unwrap_or(input).as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: exact immutable original RGB16 bytes")?;
    if rows.len()!=size(&original["encodedBytes"])?||rows.len()>64<<20{
        return Err("E_LIMIT: actual admitted RGB16 encoded extent".into());
    }
    *aggregate=aggregate.checked_sub(rows.len()).ok_or("E_LIMIT: actual aggregate color and depth original encoded extent")?;
    let pixels=u64::try_from(view.width.checked_mul(view.height).ok_or("E_LIMIT: RGB16 pixel extent")?)?;
    let encoded=u64::try_from(rows.len())?;
    let workspace=pixels.checked_mul(96).and_then(|v|v.checked_add(encoded.checked_mul(4)?))
        .and_then(|v|v.checked_add(196608)).ok_or("E_LIMIT: RGB16 decoder workspace")?;
    let baseline=b.live_bytes;
    b.reserve(workspace)?;
    let mut raw=Vec::new();raw.try_reserve_exact(rows.len())?;let mut digest=Sha256::new();
    for chunk in rows.chunks(4096){
        b.charge(u64::try_from(chunk.len())?.checked_mul(8).ok_or("E_LIMIT: exact RGB16 original authentication")?,c)?;
        let start=raw.len();for byte in chunk{raw.push(u8::try_from(count(byte)?)?);}
        digest.update(&raw[start..]);
    }
    if format!("{:x}",digest.finalize())!=digest_pin(&original["sha256"])?{
        return Err("E_EVIDENCE: actual RGB16 byte digest differs from its signed original".into());
    }
    verify_linear_code_domain(&raw,b,c)?;
    let w=u32::try_from(view.width)?;let h=u32::try_from(view.height)?;
    if (u32::from_be_bytes(raw[16..20].try_into()?),u32::from_be_bytes(raw[20..24].try_into()?))!=(w,h){
        return Err("E_INTEGRITY: calibrated color/depth extent does not match the RGB16 IHDR".into());
    }
    b.charge(pixels.checked_mul(512).and_then(|v|v.checked_add(encoded.checked_mul(16)?)).ok_or("E_LIMIT: RGB16 codec work")?,c)?;
    let mut reader=ImageReader::with_format(depth::CancelReader::new(&raw,c),ImageFormat::Png);
    let mut limits=image::Limits::default();limits.max_image_width=Some(w);limits.max_image_height=Some(h);limits.max_alloc=Some(workspace);
    reader.limits(limits);
    let decoded=reader.decode()?;b.charge(0,c)?;
    let DynamicImage::ImageRgb16(decoded)=decoded else{return Err("E_INTEGRITY: actual PNG decode must preserve unsigned 16-bit RGB".into());};
    if decoded.dimensions()!=(w,h){return Err("E_INTEGRITY: actual RGB16 decoded extent".into());}
    drop(raw);
    b.live_bytes=baseline;
    b.reserve(u64::try_from(decoded.as_raw().capacity())?.checked_mul(2).and_then(|v|v.checked_add(512))
        .ok_or("E_LIMIT: retained decoded original RGB16 bytes")?)?;
    Ok(decoded)
}

struct FaceCoverage{
    cells:Vec<usize>,reached:usize,
}
fn projected_patch_box(projected:&[Projected],triangles:&[[usize;3]],eligible:&[bool],view:&View<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<[usize;4]>>{
    let mut lo=[f64::INFINITY;2];let mut hi=[f64::NEG_INFINITY;2];
    let radius=Interval::exact(view.radius);
    for (face,tri) in triangles.iter().enumerate(){
        b.charge(32,c)?;
        if !eligible[face]{continue;}
        for &index in tri{for k in 0..2{
            lo[k]=lo[k].min(projected[index].uv[k].sub(radius).lo);
            hi[k]=hi[k].max(projected[index].uv[k].add(radius).hi);
        }}
    }
    let extent=[view.width,view.height].map(|v|v as f64);
    if (0..2).any(|k|!lo[k].is_finite()||!hi[k].is_finite()||hi[k]<0.||lo[k]>=extent[k]){
        return Ok(None);
    }
    let lower=lo.map(|v|v.floor().max(0.)as usize);
    let upper=std::array::from_fn::<_,2,_>(|k|(hi[k].floor()+1.).min(extent[k])as usize);
    if lower[0]>=upper[0]||lower[1]>=upper[1]{return Ok(None);}
    Ok(Some([lower[0],lower[1],upper[0],upper[1]]))
}
/// Independent measured first-hit RGB-D samples on the actual emitted
/// surface. Callers own fit or observation and may not alter visible rays.
pub(super) fn visit_registered(view:&View<'_>,policy:&Value,vertices:&[Point],triangles:&[[usize;3]],eligible:&[bool],
    near:f64,encoded_remaining:&mut usize,b:&mut Budget,c:&AtomicBool,
    mut visit:impl FnMut(usize,[usize;2],texture::Sample,&mut Budget,&AtomicBool)->Result<()>)->Result<Value>{
    // Every return after source decoding releases view-local residency.
    // Callback-owned accumulators live outside that reservation.
    let base=b.live_bytes;
    let mut observation_residency=0;
    let result=(||->Result<Value>{
    let color=decode_color(view,encoded_remaining,b,c)?;
    let depth_bytes=size(&view.capture["nativeDepth"]["encodedBytes"])?;
    if depth_bytes>64<<20{return Err("E_LIMIT: actual encoded registered appearance depth exceeds admission".into());}
    let depth=depth::acquire(view.capture,&json!({"maximumEncodedBytesPerDepth":depth_bytes}),view.width,view.height,encoded_remaining,b,c)?;
    let registration=Interval::exact(positive(&policy["maximumRegistrationErrorMetres"])?);
    let width_limit=positive(&policy["maximumDepthIntervalMetres"])?;
    b.reserve(u64::try_from(vertices.len())?.checked_mul(96).ok_or("E_LIMIT: actual alternate registered RGB-D projected vertices")?)?;
    let mut projected=Vec::new();projected.try_reserve_exact(vertices.len())?;
    for &p in vertices{
        b.charge(128,c)?;
        let Some(point)=project(&view.matrix,p,near)else{
            return Ok(json!({"root":view.root,"state":"unresolved-camera-or-near-plane"}));
        };
        projected.push(point);
    }
    observation_residency=b.live_bytes.checked_sub(base).ok_or("E_INTEGRITY: calibrated view residency")?;
    let Some([x0,y0,x1,y1])=projected_patch_box(&projected,triangles,eligible,view,b,c)?else{
        return Ok(json!({"root":view.root,"state":"unresolved-target-certified-faces-outside-alternate-camera"}));
    };
    let pixel_bytes=u64::try_from(std::mem::size_of::<Pixel<'_>>())?;
    let mut accepted=0usize;
    for start in (y0..y1).step_by(64){
        let end=(start+64).min(y1);
        let raster_cells=(x1-x0).checked_mul(end-start).ok_or("E_LIMIT: simultaneous registered texture ray band")?;
        let temporary=pixel_bytes.checked_mul(2).and_then(|v|v.checked_add(64))
            .and_then(|v|v.checked_mul(u64::try_from(raster_cells).ok()?))
            .and_then(|v|v.checked_add(u64::try_from(end-start).ok()?.checked_mul(256)?))
            .ok_or("E_LIMIT: actual registered RGB-D bounded ray band")?;
        b.reserve(temporary)?;
        let band=(||->Result<()>{
        let mut rows=BTreeMap::new();
        for y in start..end{
            b.charge(u64::try_from(x1-x0)?.checked_mul(32+depth.raster.interval_work()).ok_or("E_LIMIT: actual alternate RGB-D texel enumeration")?,c)?;
            let mut selected=Vec::new();selected.try_reserve_exact(x1-x0)?;
            for x in x0..x1{
                let Some(axial)=depth.raster.interval(y*view.width+x) else{continue;};
                if Interval::exact(axial[1]).sub(Interval::exact(axial[0])).hi>width_limit{continue;}
                let color=color.get_pixel(u32::try_from(x)?,u32::try_from(y)?).0.map(|v|f64::from(v)/f64::from(u16::MAX));
                selected.push(Pixel{x,depth:axial,rgb:Some(color),semantic:None,nearest:None,other_lower:f64::INFINITY});
            }
            if !selected.is_empty(){rows.insert(y,selected);}
        }
        trace_with_uncertainty(&projected,triangles,camera_sign(&view.matrix),&mut rows,view.width,view.height,view.radius,b,c)?;
        for (&y,row) in &rows{for pixel in row{
            b.charge(96,c)?;
            let Some(hit)=pixel.nearest else{continue;};
            if !eligible[hit.face]||!hit.outward||hit.axial.hi>=pixel.other_lower
                ||hit.axial.lo<Interval::exact(pixel.depth[0]).sub(registration).hi
                ||hit.axial.hi>Interval::exact(pixel.depth[1]).add(registration).lo{
                continue;
            }
            let Some(rgb)=pixel.rgb else{continue;};
            let Some(sample)=texture_sample(hit,rgb) else{continue;};
            visit(hit.face,[pixel.x,y],sample,b,c)?;
            accepted+=1;
        }}
        Ok(())
        })();
        b.release(temporary);
        band?;
    }
    b.reserve(4096)?;
    Ok(json!({"root":view.root,"work":view.work,"partition":view.capture["partition"],
        "state":if accepted>0{"actual-registered-rgb-depth-first-hits"}else{"unresolved-no-qualified-actual-first-hits"},
        "numberOfFirstHits":accepted,"signedCapturePin":view.capture["signedCapturePin"],"captureLineage":view.capture["captureLineage"],
        "actualOriginalColorSourceRoot":view.capture["nativeColor"]["sourceRoot"],
        "actualOriginalColorSha256":view.capture["nativeColor"]["sha256"],"actualOriginalDepth":depth.receipt,
        "actualCandidateFootprintCrop":[x0,y0,x1,y1],"pixelLocalizationError":view.radius,
        "colorChannelUncertainty":view.uncertainty}))
    })();
    // Before the visitor is reached, errors/early exits own only scratch.
    // After that point, release exactly the view’s admitted bytes, not
    // callbacks’ live allocations or the newly produced receipt.
    if observation_residency==0{b.live_bytes=base;}else{b.release(observation_residency);}
    result
}
pub(super) fn collect<'a>(view:&View<'a>,policy:&Value,vertices:&[Point],triangles:&[[usize;3]],eligible:&[bool],
    near:f64,encoded_remaining:&mut usize,collector:&mut texture::Collector<'a>,b:&mut Budget,c:&AtomicBool)->Result<(u64,Value)>{
    let scope=b.with_live_scope(|b|->Result<(u64,Value)>{
        let n=size(&policy["coverageSubdivisions"])?;
        let needed=size(&policy["minimumSamplesPerCell"])?;
        if !(2..=12).contains(&n)||needed>16{return Err("E_LIMIT: actual triangular coverage grant".into());}
        let cells=n*n;
        let mut coverage=BTreeMap::<usize,FaceCoverage>::new();
        let mut texels=BTreeMap::<usize,Vec<texture::Sample>>::new();
        let mut pending=0usize;
        let mut result=visit_registered(view,policy,vertices,triangles,eligible,near,encoded_remaining,b,c,|id,_,sample,b,c|{
            if let Some(cell)=coverage_cell(sample.weights,sample.localization_error,n){
                if !coverage.contains_key(&id){
                    b.reserve(u64::try_from(cells)?.checked_mul(64).and_then(|v|v.checked_add(512))
                        .ok_or("E_LIMIT: actual per-face texture coverage accumulation")?)?;
                }
                let face=coverage.entry(id).or_insert_with(||FaceCoverage{cells:vec![0;2*cells],reached:0});
                if face.cells[cell]<needed{face.cells[cell]+=1;if face.cells[cell]==needed{face.reached+=1;}}
            }
            collector.add_sample(&mut texels,id,sample,&mut pending,b,c)
        })?;
        let mut accepted=0usize;let mut coverage_rows=Vec::new();
        for (&face,samples) in &texels{
            b.charge(64,c)?;b.reserve(512)?;
            let reached=coverage.get(&face).map_or(0,|v|v.reached);
            accepted+=usize::from(reached==cells);
            coverage_rows.push(json!({"face":face,"localizedCells":reached,"requiredCells":cells,"exactCandidateHits":samples.len()}));
        }
        let fully_covered=coverage.into_iter().filter_map(|(face,count)|(count.reached==cells).then_some(face)).collect::<BTreeSet<_>>();
        let durable=collector.retain_with_coverage(view.root,view.work,view.capture["captureLineage"].as_array()
            .ok_or("E_INVARIANT: admitted alternate color original lineage")?,digest_pin(&view.capture["nativeColor"]["sha256"])?,
            view.heldout,view.uncertainty,texels,&fully_covered,b,c)?;
        if result.get("numberOfFirstHits").is_some(){
            result["state"]=json!(if accepted>0{"actual-native-face-coverage"}else{"unresolved-incomplete-spatial-coverage"});
        }
        result["faces"]=Value::Array(coverage_rows);
        Ok((durable,result))
    })?;
    let retained=crate::native_program::value_bytes(&scope.1,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(scope.0.checked_add(retained).ok_or("E_LIMIT: retained native color capture and texture sample extent")?)?;
    Ok(scope)
}

pub(super) fn check_chart_edges(field:&Value,triangles:&[[usize;3]],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let charts=values(&field["charts"],triangles.len())?;
    let degree=size(&field["degree"])?;
    if !(1..=12).contains(&degree){return Err("E_LIMIT: actual editable chart degree for shared edges".into());}
    let tolerance=positive(&policy["maximumSharedEdgeChannelDifference"])?;
    if tolerance>1.{return Err("E_TYPE: actual normalized shared chart edge error".into());}
    let control_count=(degree+1)*(degree+2)/2;
    b.reserve(u64::try_from(triangles.len())?.checked_mul(768)
        .ok_or("E_LIMIT: actual chart boundary incidence")?)?;
    let mut edges=BTreeMap::<[usize;2],(usize,Option<usize>)>::new();
    for (face,&tri) in triangles.iter().enumerate(){for k in 0..3{
        b.charge(32,c)?;
        let mut edge=[tri[k],tri[(k+1)%3]];edge.sort_unstable();
        if let Some((_,mate))=edges.get_mut(&edge){
            if mate.replace(face).is_some(){return Err("E_INTEGRITY: nonmanifold editable hidden chart topology".into());}
        }else{edges.insert(edge,(face,None));}
    }}
    let mut out=Vec::new();
    for (edge,(first,second)) in edges{
        b.charge(32,c)?;
        let Some(second)=second else{continue;};
        let chart_a=&charts[first]["controls"];let chart_b=&charts[second]["controls"];
        if chart_a.is_null()&&chart_b.is_null(){continue;}
        b.reserve(1024)?;
        if chart_a.is_null()||chart_b.is_null(){
            out.push(json!({"edge":edge,"faces":[first,second],"state":"unresolved-adjacent-chart-unobserved"}));
            continue;
        }
        let chart_a=values(chart_a,control_count)?;let chart_b=values(chart_b,control_count)?;
        let mut maximum=0f64;
        for i in 0..=degree{
            b.charge(128,c)?;
            let receipt=|face:usize,controls:&[Value]|->Result<Point>{
                let mut exponents=[0;3];
                for (vertex,exponent) in [(edge[0],i),(edge[1],degree-i)]{
                    let which=triangles[face].iter().position(|v|*v==vertex).ok_or("E_INTEGRITY: exact shared edge incidence")?;
                    exponents[which]=exponent;
                }
                let a=exponents[0];let z=exponents[1];
                tuple(&controls[a*(degree+1)-a*a.saturating_sub(1)/2+z])
            };
            let a=receipt(first,chart_a)?;let z=receipt(second,chart_b)?;
            for k in 0..3{
                let difference=Interval::exact(a[k]).sub(Interval::exact(z[k]));
                if !difference.finite(){return Err("E_INTEGRITY: actual finite shared-edge chart control difference".into());}
                maximum=maximum.max(difference.lo.abs().max(difference.hi.abs()));
            }
        }
        // A reparameterized chart's displayed coefficient is itself
        // accompanied by a directed source-transport error. Carry both
        // allowances, never accept continuity by hiding heritable error.
        for face in [first,second]{
            if let Some(value)=charts[face].get("maximumSubtriangleCoefficientError"){
                let error=value.as_f64().filter(|v|v.is_finite()&&*v>=0.)
                    .ok_or("E_INTEGRITY: actual directed reparameterized chart uncertainty")?;
                let combined=Interval::exact(maximum).add(Interval::exact(error));
                if !combined.finite(){return Err("E_NUMERIC: effective continuous native seam error".into());}
                maximum=combined.hi;
            }
        }
        // Bernstein weights are nonnegative and sum to one on the exact
        // shared edge. A coefficient (control) bound is safe over the whole
        // rendered edge. A failed bound does not prove a physical seam.
        out.push(json!({"edge":edge,"faces":[first,second],"maximumLinearChannelDifferenceUpperBound":maximum,
            "state":if maximum<=tolerance{"bounded-continuous-chart-edge"}else{"unresolved-edge-continuity-keep-distinct-charts"}}));
    }
    Ok(json!({"edges":out,"maximumAllowedChannelDifference":tolerance,"synthesizedSeamColors":false}))
}

fn sample_field(request:&Value,policy:&Value,field:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let offered=&request["hiddenTextureSamples"];
    if offered.is_null(){return Ok(json!([]));}
    let queries=offered.as_array().ok_or("E_TYPE: hidden texture face sample array")?;
    if queries.len()>size(&policy["maximumChartQueries"])?{return Err("E_LIMIT: hidden texture evaluation sites".into());}
    let charts=field["charts"].as_array().ok_or("E_INTEGRITY: exact native hidden texture charts")?;
    let degree=size(&field["degree"])?;
    if !(2..=6).contains(&degree){return Err("E_INTEGRITY: admitted editable hidden-chart degree".into());}
    let n=(degree+1)*(degree+2)/2;
    b.reserve(u64::try_from(queries.len())?.checked_mul(512).and_then(|v|v.checked_add(u64::try_from(n).ok()?.checked_mul(128)?))
        .ok_or("E_LIMIT: retained hidden texture samples and chart evaluation workspace")?)?;
    let mut samples=Vec::new();samples.try_reserve_exact(queries.len())?;
    let mut active=vec![[0.;3];n];let mut scratch=vec![[0.;3];n];let mut controls=vec![[0.;3];n];
    for query in queries{
        b.charge(32,c)?;
        let face=count(&query["face"])?;
        let chart=charts.get(face).filter(|r|r["face"]==json!(face)).ok_or("E_SCOPE: exact emitted hidden patch texture face")?;
        let weights=tuple::<3>(&query["barycentric"])?;
        let sum=weights.iter().sum::<f64>();
        if (sum-1.).abs()>1e-12||weights.iter().any(|w|!(0. ..=1.).contains(w)){
            return Err("E_SCOPE: actual finite barycentric query within the emitted face".into());
        }
        let rgb=if chart["controls"].is_null(){None}else{
            let rows=values(&chart["controls"],n)?;
            for (out,row) in controls.iter_mut().zip(rows){
                b.charge(24,c)?;*out=tuple(row)?;
            }
            Some(texture_preview::evaluate(&controls,degree,weights.map(|v|v/sum),&mut active,&mut scratch,b,c)?)
        };
        samples.push(json!({"face":face,"barycentric":weights,"state":chart["state"],"linearRgb":rgb}));
    }
    Ok(Value::Array(samples))
}

pub(super) fn transfer<'a>(request:&'a Value,policy:&Value,occlusion:&Value,scope:&Value,
    vertices:&[Point],triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if policy["schema"]!="asterion.character-hidden-patch-texture-policy/1"||policy["characterForm"]!=scope["characterForm"]
        ||policy["registeredStateSha256"]!=scope["registeredStateSha256"]
        ||occlusion["state"]!="independently-observed-target-foreground-over-supported-patch-interior"
        ||occlusion["registeredStateSha256"]!=scope["registeredStateSha256"]{
        return Err("E_SCOPE: source-owned color transfer follows verified target occlusion of this exact metric patch".into());
    }
    let captures=request["textureCaptures"].as_array().filter(|v|(3..=24).contains(&v.len()))
        .ok_or("E_EVIDENCE: separately enrolled actual alternate fit and check texture captures")?;
    if policy["capturePins"].as_object().is_none_or(|v|v.len()!=captures.len()){
        return Err("E_EVIDENCE: no substituted or omitted enrolled alternate source".into());
    }
    let calibration=digest_pin(&policy["calibrationSha256"])?;
    let near=positive(&scope["minimumAxialDepthMetres"])?;
    let result=b.with_live_scope(|b|->Result<Value>{
        b.reserve(u64::try_from(triangles.len())?.checked_mul(32).and_then(|v|v.checked_add(4096))
            .ok_or("E_LIMIT: exact independently hidden face scope")?)?;
        let mut eligible=vec![false;triangles.len()];
        for item in occlusion["checkedCompletelyInteriorFaces"].as_array()
            .ok_or("E_INTEGRITY: actual verified fully interior occlusion face domain")?{
            b.charge(16,c)?;
            let face=eligible.get_mut(count(&item["face"])?).ok_or("E_INTEGRITY: independent occlusion checked a foreign face")?;
            if *face{return Err("E_INTEGRITY: repeated independently checked hidden face".into());}
            *face=true;
        }
        let mut occupied=occupied_sources(request,b,c)?;
        let mut pixel_budget=size(&policy["maximumAggregatePixels"])?;
        let mut encoded_budget=size(&policy["maximumAggregateEncodedBytes"])?;
        let mut views=Vec::new();
        for capture in captures{
            b.charge(32,c)?;b.reserve(512)?;
            views.push(View::admit(capture,request,policy,scope,&mut occupied,&mut pixel_budget,b,c)?);
        }
        let heldout_count=views.iter().filter(|v|v.heldout).count();
        if !(2..=6).contains(&size(&policy["texture"]["degree"])?)||size(&policy["texture"]["maximumControlPoints"])?>28{
            return Err("E_LIMIT: admitted editable hidden-chart degree and control domain".into());
        }
        let settings=texture::Settings::read(&policy["texture"])?;
        if heldout_count<size(&policy["texture"]["minimumHeldoutViews"])?
            ||views.len()-heldout_count<size(&policy["texture"]["minimumFitViews"])?{
            return Err("E_EVIDENCE: actual distinct independently admitted fit and heldout capture counts".into());
        }
        let mut collector=texture::Collector::new(settings,triangles.len(),b)?;
        let mut receipts=Vec::new();
        for view in &views{
            let (_,receipt)=collect(view,policy,vertices,triangles,&eligible,near,&mut encoded_budget,&mut collector,b,c)?;
            b.reserve(256)?;receipts.push(receipt);
        }
        let mut field=collector.finish(false,&Value::Null,vertices,triangles,b,c)?;
        let supported=count(&field["independentlyFittedFaces"])?;
        let evaluated=sample_field(request,policy,&field,b,c)?;
        let edges=check_chart_edges(&field,triangles,policy,b,c)?;
        let preview=if request["hiddenTexturePreviewSubdivisions"].is_null(){Value::Null}else{
            let preview=&policy["preview"];
            if preview.is_null(){return Err("E_SCOPE: actual optional native hidden-patch texture preview is not enrolled".into());}
            texture_preview::build(&field,vertices,triangles,key(&request["component"])?,size(&request["hiddenTexturePreviewSubdivisions"])?,
                preview,b,c)?
        };
        b.reserve(4096)?;
        field["scope"]=json!("Same-state, actual independently supported RGB-D transfer onto exact target-certified interior faces; other faces and optical properties remain unknown.");
        field["frame"]=request["frame"].clone();field["component"]=request["component"].clone();
        field["characterForm"]=scope["characterForm"].clone();field["registeredStateSha256"]=scope["registeredStateSha256"].clone();
        field["calibrationSha256"]=json!(calibration);
        field["sharedEdgeVerification"]=edges;
        field["targetOcclusionEvidence"]=occlusion["actualCaptureEvidence"].clone();
        let mut result=json!({"state":if supported>0{"independently-supported-partial-editable-hidden-surface-texture"}else{"unresolved-no-independently-covered-hidden-region"},
            "supportedFaces":supported,"coverageSubdivisions":policy["coverageSubdivisions"],"minimumSamplesPerCell":policy["minimumSamplesPerCell"],
            "observedUnknownSubTexelAppearance":false,"canonicalMutation":false});
        result["field"]=field;result["preview"]=preview;result["fieldSamples"]=evaluated;
        result["actualAlternateCaptures"]=Value::Array(receipts);
        Ok(result)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use image::ImageEncoder;

    fn png(samples:impl IntoIterator<Item=u16>,extent:u32,kind:image::ExtendedColorType)->Vec<u8>{
        let bytes=samples.into_iter().flat_map(u16::to_ne_bytes).collect::<Vec<_>>();
        let mut encoded=Vec::new();
        image::codecs::png::PngEncoder::new(&mut encoded).write_image(&bytes,extent,extent,kind).unwrap();
        encoded
    }
    fn observe_rgb(point:[f64;2],conflict:bool)->[f64;3]{
        let [x,y]=point.map(|v|v/4.);
        [0.1+0.08*x,0.25+0.12*x*x+0.1*y+if conflict{0.12}else{0.},0.36]
    }
    fn witness(rgb:&[u8],kind:&str,root:&str,extent:u32)->Value{
        let sha=format!("{:x}",Sha256::digest(rgb));let source=format!("{root}-{kind}-original");
        if kind=="rgb"{
            json!({"schema":"asterion.character-calibrated-original-diffuse-rgb16/1","captureRoot":root,
                "frame":"part","component":"cloak","extent":[extent,extent],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                "encoding":"u16-linear-srgb-diffuse-reflectance","calibrationSha256":"f".repeat(64),"maximumChannelError":0.00002,
                "sourceRoot":source,"sha256":sha,"encodedBytes":rgb.len()})
        }else{
            json!({"schema":"asterion.character-calibrated-original-depth/1","captureRoot":root,
                "frame":"part","component":"cloak","extent":[extent,extent],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                "kind":"first-visible-axial-depth-rounded","units":"m","sourceRoot":source,"sha256":sha,
                "encodedBytes":rgb.len(),"metresPerCode":0.0001,"offsetMetres":0.0,"maximumAbsoluteErrorMetres":0.0001,"invalidCodes":[0]})
        }
    }
    fn alternate(view:usize,conflict:bool,sparse:bool)->Value{
        let width=112u32;
        let root=format!("alternate-exact-{view}");
        let partition=if view==2{"heldout"}else{"fit"};
        let shift=(4+2*view) as f64;
        let distance=(1+view)as f64;
        let axial_offset=1.+distance;
        let focal=24.*distance;
        // A separate orthogonal camera orientation observes the opposite
        // side to the target camera. This source is not target foreground.
        let camera=[[focal,0.,-shift,shift*axial_offset],[0.,focal,-shift,shift*axial_offset],[0.,0.,-1.,axial_offset]];
        let points=(0..width).flat_map(|y|(0..width).map(move|x|[(f64::from(x)+0.5-shift)/24.,(f64::from(y)+0.5-shift)/24.]));
        let colors=points.clone().flat_map(move|p|observe_rgb(p,conflict).map(|v|(v.clamp(0.,1.)*65535.).round()as u16));
        let ranges=points.map(|[x,_]|if sparse&&x>1.3{0}else{(distance*10000.).round()as u16});
        let rgb=png(colors,width,image::ExtendedColorType::Rgb16);let depth=png(ranges,width,image::ExtendedColorType::L16);
        let rw=witness(&rgb,"rgb",&root,width);let dw=witness(&depth,"depth",&root,width);
        json!({"schema":"asterion.character-hidden-patch-texture-capture/1","evidenceRoot":root,
            "partition":partition,"characterForm":"canonical-cloak-form","registeredStateSha256":"e".repeat(64),"frame":"part",
            "component":"cloak","units":"m","pixelConvention":"top-left-pixel-cell","sourceWork":format!("alternate-work-{view}"),
            "captureLineage":[format!("alternate-capture-{view}")],"camera":camera,"extent":[width,width],"pixelLocalizationError":0.001,
            "nativeColor":rw,"nativeDepth":dw,"nativeColorInput":{"nativeBytes":rgb},"nativeDepthInput":{"nativeBytes":depth}})
    }
    fn request_and_policy(conflict:bool,sparse:bool)->(Value,Value){
        let size=48u32;
        let target=png(std::iter::repeat_n(6000u16,(size*size)as usize),size,image::ExtendedColorType::L16);
        let target_root="actual-target-camera";
        let target_pin=witness(&target,"depth",target_root,size);
        let witness=|id:&str,chart:[f64;2],position:[f64;3],role:&str,root:&str,hash:char|json!({
            "id":id,"chart":chart,"position":position,"visibility":role,"evidence":root,"sourceMediaSha256":hash.to_string().repeat(64),
            "sourceWork":format!("work-{root}"),"captureLineage":[format!("capture-{root}")],"observationRevision":"signed-independent-fixture",
            "observationCharacterForm":"canonical-cloak-form","observationComponent":"cloak","observationFrame":"part",
            "observationState":"measured-metric","observationRegisteredState":"e".repeat(64),
            "measurementRole":if role=="revealed"{"revealed-counterpart"}else if role=="check"{"independent-check"}else{"boundary"}});
        let root=10f64.sqrt();
        let denominator=2./root+1./2f64.sqrt()+1.;
        let expected=[(4./root+2.)/denominator,(4./root+4./2f64.sqrt()+2.)/denominator,1.];
        let captures=[alternate(0,false,false),alternate(1,false,false),alternate(2,conflict,sparse)];
        let pins=captures.iter().map(|view|{
            let pin=|key:&str|json!({"sourceRoot":view[key]["sourceRoot"],"sha256":view[key]["sha256"],"encodedBytes":view[key]["encodedBytes"]});
            (view["evidenceRoot"].as_str().unwrap().to_owned(),json!({"partition":view["partition"],"color":pin("nativeColor"),"depth":pin("nativeDepth")}))
        }).collect::<serde_json::Map<String,Value>>();
        (json!({"schema":"asterion.character-hidden-surface/1","frame":"part","component":"cloak","units":"m",
            "transferTexture":true,"hiddenTexturePreviewSubdivisions":12,
            "hiddenTextureSamples":[{"face":8,"barycentric":[1.,0.,0.]},{"face":8,"barycentric":[0.,0.,1.]},
                {"face":0,"barycentric":[0.2,0.2,0.6]}],"textureCaptures":captures,
            "vertices":[
                witness("a",[0.,0.],[0.,0.,1.],"boundary","metric-edge",'a'),
                witness("b",[4.,0.],[4.,0.,1.],"boundary","metric-edge",'a'),
                witness("c",[4.,4.],[4.,4.,1.],"boundary","metric-edge",'a'),
                witness("d",[0.,4.],[0.,4.,1.],"boundary","metric-edge",'a'),
                witness("e",[1.,1.],[1.,1.,1.],"revealed","metric-alternate",'b'),
                witness("f",[3.,1.],[3.,1.,1.],"revealed","metric-alternate",'b'),
                witness("g",[3.,3.],[3.,3.,1.],"revealed","metric-alternate",'b'),
                witness("h",[1.,3.],expected,"check","metric-independent",'c')
            ],"faces":[[0,1,5],[0,5,4],[1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,7],[0,4,7],[4,5,6],[4,6,7]],
            "occlusionCapture":{"schema":"asterion.character-hidden-patch-target-occluder/1","evidenceRoot":target_root,
                "characterForm":"canonical-cloak-form","registeredStateSha256":"e".repeat(64),"frame":"part","component":"cloak","units":"m","pixelConvention":"top-left-pixel-cell",
                "observedOccluder":"opaque-nearer-surface-observed","sourceWork":"target-foreground-work",
                "captureLineage":["target-foreground-capture"],"sourceMediaSha256":"d".repeat(64),
                "camera":[[8,0,8,0],[0,8,8,0],[0,0,1,0]],"extent":[size,size],"nativeDepth":target_pin,
                "nativeDepthInput":{"nativeBytes":target}}}),
        json!({"evidence":["metric-edge","metric-alternate","metric-independent"],"maximumIterations":64,"maximumVertices":16,
            "maximumFaces":24,"maximumEquationErrorMetres":1e-8,"maximumHeldoutErrorMetres":1e-5,
            "minimumChartEdge":0.001,"minimumBoundaryAnchors":3,"maximumValidationPairs":128,
            "occludedViewVerification":{"schema":"asterion.character-depth-patch-occlusion-policy/1","evidenceRoot":target_root,
                "originalDepthRoot":target_pin["sourceRoot"],"sha256":target_pin["sha256"],"component":"cloak","characterForm":"canonical-cloak-form",
                "registeredStateSha256":"e".repeat(64),"encodedBytes":target_pin["encodedBytes"],"maximumPixels":2304,"maximumRasterComparisons":16384,
                "minimumRevealedVertices":2,"minimumOccludedInteriorFaces":1,"minimumAxialDepthMetres":0.01,
                "minimumForegroundSeparationMetres":0.05,"maximumPositionExpansionMetres":0.001,"projectionMarginPixels":0.01},
            "hiddenTexture":{"schema":"asterion.character-hidden-patch-texture-policy/1","characterForm":"canonical-cloak-form",
                "registeredStateSha256":"e".repeat(64),"calibrationSha256":"f".repeat(64),"capturePins":pins,
                "maximumPixelsPerView":12544,"maximumAggregatePixels":37632,"maximumAggregateEncodedBytes":2097152,
                "maximumChartQueries":3,"maximumSharedEdgeChannelDifference":0.001,"coverageSubdivisions":3,"minimumSamplesPerCell":2,"maximumRegistrationErrorMetres":0.001,
                "maximumDepthIntervalMetres":0.001,"maximumPixelLocalizationError":0.01,"maximumCalibratedChannelUncertainty":0.0001,
                "texture":{"degree":2,"maximumControlPoints":6,"maximumSamples":20000,"minimumFitViews":2,"minimumHeldoutViews":1,
                    "minimumPixelsPerFacePerView":40,"minimumRelativePivot":0.000001,"maximumFitChannelError":0.004,"maximumHeldoutChannelError":0.004},
                "preview":{"maximumSubdivisions":16,"maximumTriangles":1024,"maximumVertices":1024,
                    "maximumLinearColorError":0.04,"maximumCoordinateErrorMetres":0.00001}}}))
    }
    fn run_future_fixture(input:&Value,policy:&Value)->Result<Value>{
        crate::owned_character_completion::complete(input,policy,&mut Budget::new(1<<28,1<<29),&AtomicBool::new(false))
    }
    #[test]
    fn exact_hidden_patch_reuses_actual_alternate_texture_and_reopens_independent_preview_samples(){
        let (input,policy)=request_and_policy(false,false);
        let output=run_future_fixture(&input,&policy).unwrap();
        assert_eq!(output["state"],"inferred-supported-candidate");
        let chart=&output["representation"]["hiddenTexture"];
        assert_eq!(chart["registeredStateSha256"],"e".repeat(64));
        assert_eq!(chart["charts"][8]["state"],"independently-supported-nonuniform-diffuse-chart");
        assert!(chart["charts"][0]["controls"].is_null());
        let seams=chart["sharedEdgeVerification"]["edges"].as_array().unwrap();
        assert!(seams.iter().any(|r|r["edge"]==json!([4,6])&&r["state"]=="bounded-continuous-chart-edge"));
        assert!(seams.iter().any(|r|r["state"]=="unresolved-adjacent-chart-unobserved"));
        let samples=&output["hiddenTextureVerification"]["fieldSamples"];
        for (i,p) in [[1.,1.],[3.,3.]].into_iter().enumerate(){
            let expected=observe_rgb(p,false);
            for (k,v) in expected.into_iter().enumerate(){
                assert!((samples[i]["linearRgb"][k].as_f64().unwrap()-v).abs()<0.0001);
            }
        }
        assert!(samples[2]["linearRgb"].is_null());
        let preview=&output["representation"]["hiddenTexturePreview"];
        assert!(preview["sourceFaceRanges"].as_array().unwrap().iter().any(|r|r["sourceFace"]==8));
        assert!(preview["nativeMesh"]["components"][0]["colors"]["0"].is_array());
        assert_eq!(output["canonicalMutation"],false);
    }
    #[test]
    fn heldout_disagreement_or_insufficient_cell_coverage_leaves_appearance_unknown_but_keeps_geometry(){
        for (conflict,sparse,expected) in [
            (true,false,"unresolved-independent-texture-disagreement"),
            (false,true,"insufficient-independent-visible-texture-coverage")]{
            let (input,policy)=request_and_policy(conflict,sparse);
            let output=run_future_fixture(&input,&policy).unwrap();
            assert_eq!(output["state"],"inferred-supported-candidate");
            assert_eq!(output["representation"]["hiddenTexture"]["charts"][8]["state"],expected);
            assert!(output["representation"]["hiddenTexture"]["charts"][8]["controls"].is_null());
            assert!(output["hiddenTextureVerification"]["fieldSamples"][0]["linearRgb"].is_null());
        }
    }
    #[test]
    fn repeated_lineage_or_tampered_calibrated_original_cannot_be_used_as_independent_evidence(){
        let (mut input,policy)=request_and_policy(false,false);
        input["textureCaptures"][2]["captureLineage"]=json!(["target-foreground-capture"]);
        assert!(run_future_fixture(&input,&policy).unwrap_err().to_string().contains("must be independent"));
        input["textureCaptures"][2]["captureLineage"]=json!(["alternate-capture-2"]);
        input["textureCaptures"][2]["nativeColorInput"]["nativeBytes"][0]=json!(0);
        let error=run_future_fixture(&input,&policy).unwrap_err().to_string();
        assert!(error.contains("digest differs"));
    }
}
