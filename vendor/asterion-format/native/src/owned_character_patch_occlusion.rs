//! An independently observed target-camera nearer surface checks the actual
//! hidden patch. The foreground is never used to fit hidden geometry and
//! no-return/cropped/ambiguous pixels never count as a proof of occlusion.
use super::{count,depth,positive,projection_enclosure,tuple,values,Matrix,Point};
use crate::{native_geometry::orientation_3d,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};

fn key(value:&Value)->Result<&str>{
    value.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_EVIDENCE: exact signed hidden-patch capture identity".into())
}
fn sha(value:&Value)->Result<&str>{
    let s=key(value)?;
    if s.len()!=64||!s.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f')){return Err("E_EVIDENCE: exact measured source byte digest".into());}
    Ok(s)
}
fn independent_target(request:&Value,capture:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let work=key(&capture["sourceWork"])?;
    let target=key(&capture["evidenceRoot"])?;
    let raw=sha(&capture["sourceMediaSha256"])?;
    let depth_media=sha(&capture["nativeDepth"]["sha256"])?;
    let depth_root=key(&capture["nativeDepth"]["sourceRoot"])?;
    let mut pins=BTreeSet::<&str>::from([work,target,raw,depth_media,depth_root]);
    let lineage=capture["captureLineage"].as_array().filter(|v|(1..=64).contains(&v.len())).ok_or("E_EVIDENCE: bounded exact target camera capture lineage")?;
    for entry in lineage{b.charge(32,c)?;pins.insert(key(entry)?);}
    let rows=request["vertices"].as_array().ok_or("E_EVIDENCE: actual separately sourced retained patch vertices")?;
    for row in rows{
        if row["visibility"]=="occluded"{continue;}
        b.charge(96,c)?;
        let evidence=key(&row["evidence"])?;let source_work=key(&row["sourceWork"])?;let source_raw=sha(&row["sourceMediaSha256"])?;
        if pins.contains(evidence)||pins.contains(source_work)||pins.contains(source_raw){
            return Err("E_EVIDENCE: target foreground view reuses an actual patch-fit, revealed or heldout source".into());
        }
        let source_lineage=row["captureLineage"].as_array().filter(|v|(1..=64).contains(&v.len()))
            .ok_or("E_EVIDENCE: bounded actual metric source capture lineage")?;
        for entry in source_lineage{
            b.charge(32,c)?;
            if pins.contains(key(entry)?){return Err("E_EVIDENCE: target occluder and patch geometry share a capture lineage".into());}
        }
    }
    Ok(())
}
struct Geometry{camera:Matrix,width:usize,height:usize,near:f64,margin:f64,expansion:f64,minimum_gap:f64}
#[derive(Clone,Copy)]
struct Footprint{bounds:[usize;4],near:f64,far:f64}
fn outward(value:f64,up:bool)->f64{
    if !value.is_finite(){return value;}
    if value==0.{return if up{f64::from_bits(1)}else{-f64::from_bits(1)};}
    f64::from_bits(if (value>0.)==up{value.to_bits()+1}else{value.to_bits()-1})
}
fn footprint(points:&[Point],view:&Geometry,b:&mut Budget,c:&AtomicBool)->Result<Option<Footprint>>{
    let mut lo=[f64::INFINITY;2];let mut hi=[f64::NEG_INFINITY;2];
    let mut near=f64::INFINITY;let mut far=f64::NEG_INFINITY;
    for &p in points{
        for ordinal in 0..8{
            b.charge(128,c)?;
            let corner=std::array::from_fn(|k|{
                let upper=ordinal&(1<<k)!=0;
                outward(p[k]+if upper{view.expansion}else{-view.expansion},upper)
            });
            let Some(h)=projection_enclosure(&view.camera,corner)else{return Ok(None);};
            if h[2][0]<=view.near{return Ok(None);}
            near=near.min(h[2][0]);far=far.max(h[2][1]);
            for k in 0..2{
                for n in h[k]{for z in h[2]{
                    let u=n/z;if !u.is_finite(){return Ok(None);}
                    let epsilon=(1.+u.abs())*32.*f64::EPSILON;
                    lo[k]=lo[k].min(u-epsilon);hi[k]=hi[k].max(u+epsilon);
                }}
            }
        }
    }
    // With strictly positive axial denominators, the projected coordinate
    // extrema of each convex expanded simplex occur at its hull vertices.
    let x0=outward(lo[0]-view.margin,false).floor();let y0=outward(lo[1]-view.margin,false).floor();
    let x1=outward(hi[0]+view.margin,true).floor()+1.;let y1=outward(hi[1]+view.margin,true).floor()+1.;
    if [x0,y0,x1,y1].iter().any(|v|!v.is_finite())||x0<0.||y0<0.||x1>view.width as f64||y1>view.height as f64
        ||x0>=x1||y0>=y1{return Ok(None);}
    Ok(Some(Footprint{bounds:[x0 as usize,y0 as usize,x1 as usize,y1 as usize],near,far}))
}
struct Comparison{pixels:usize,nearest_gap:f64,max_foreground:f64}
fn prove(coverage:Footprint,view:&Geometry,depth:&depth::DepthRaster,budget:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Comparison>>{
    let [x0,y0,x1,y1]=coverage.bounds;
    let count=(x1-x0).checked_mul(y1-y0).ok_or("E_LIMIT: actual target-view occlusion footprint")?;
    *budget=budget.checked_sub(count).ok_or("E_LIMIT: actual independently compared target-view pixels")?;
    let mut gap=f64::INFINITY;let mut foreground=f64::NEG_INFINITY;
    for y in y0..y1{
        b.charge(u64::try_from(x1-x0)?.checked_mul(16+depth.interval_work()).ok_or("E_LIMIT: actual target-depth comparisons")?,c)?;
        for x in x0..x1{
            let Some([_,high])=depth.interval(y*view.width+x)else{return Ok(None);};
            let arithmetic=(coverage.near.abs()+high.abs()+view.minimum_gap+1.)*32.*f64::EPSILON;
            let separation=coverage.near-high-arithmetic;
            if !separation.is_finite()||separation<=view.minimum_gap{return Ok(None);}
            gap=gap.min(separation);foreground=foreground.max(high);
        }
    }
    Ok(Some(Comparison{pixels:count,nearest_gap:gap,max_foreground:foreground}))
}
fn view_record(record:&Value,request:&Value,policy:&Value)->Result<Geometry>{
    if policy["schema"]!="asterion.character-depth-patch-occlusion-policy/1"||record["schema"]!="asterion.character-hidden-patch-target-occluder/1"
        ||record["evidenceRoot"]!=policy["evidenceRoot"]||record["characterForm"]!=policy["characterForm"]
        ||sha(&record["registeredStateSha256"])?!=sha(&policy["registeredStateSha256"])?
        ||record["frame"]!=request["frame"]||record["component"]!=policy["component"]||record["component"]!=request["component"]
        ||record["pixelConvention"]!="top-left-pixel-cell"||record["units"]!="m"
        ||record["observedOccluder"]!="opaque-nearer-surface-observed"
        ||record["nativeDepth"]["sourceRoot"]!=policy["originalDepthRoot"]||record["nativeDepth"]["sha256"]!=policy["sha256"]
        ||record["nativeDepth"]["encodedBytes"]!=policy["encodedBytes"]{
        return Err("E_EVIDENCE: exact separately signed target foreground depth, component, Character form and camera are required".into());
    }
    let extent=values(&record["extent"],2)?;let width=count(&extent[0])?;let height=count(&extent[1])?;
    let pixel_limit=count(&policy["maximumPixels"])?;
    if width==0||height==0||width.checked_mul(height).is_none_or(|n|n>pixel_limit){
        return Err("E_LIMIT: actual target occluder image extent".into());
    }
    let rows=values(&record["camera"],3)?;
    let camera:Matrix=[tuple(&rows[0])?,tuple(&rows[1])?,tuple(&rows[2])?];
    if ((0..3).map(|k|camera[2][k].powi(2)).sum::<f64>()-1.).abs()>1e-8{
        return Err("E_EVIDENCE: target original depth and projective denominator need metric axial calibration".into());
    }
    let view=Geometry{camera,width,height,near:positive(&policy["minimumAxialDepthMetres"])?,
        minimum_gap:positive(&policy["minimumForegroundSeparationMetres"])?,
        expansion:positive(&policy["maximumPositionExpansionMetres"])?,margin:positive(&policy["projectionMarginPixels"])?};
    if view.expansion>1.||view.margin>8.{return Err("E_TYPE: actual occluded patch geometric uncertainty policy".into());}
    Ok(view)
}
pub(super) fn verify(request:&Value,policy:&Value,vertices:&[Point],faces:&[[usize;3]],boundary:&[bool],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    if vertices.len()!=boundary.len(){return Err("E_INTEGRITY: actual target patch boundary and geometry disagree".into());}
    let capture=&request["occlusionCapture"];
    let view=view_record(capture,request,policy)?;
    let u=view.camera.map(|row|[row[0],row[1],row[2]]);
    if orientation_3d([[0.;3],u[0],u[1],u[2]],b,c)?==Ordering::Equal{
        return Err("E_EVIDENCE: target occlusion projection is not an actual finite-rank camera".into());
    }
    independent_target(request,capture,b,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        let mut encoded=count(&policy["encodedBytes"])?;
        let decoded=depth::acquire(capture,&json!({"maximumEncodedBytesPerDepth":encoded}),view.width,view.height,&mut encoded,b,c)?;
        let mut budget=count(&policy["maximumRasterComparisons"])?;
        let original_budget=budget;
        let mut checked_vertices=Vec::new();let mut checked_faces=Vec::new();
        let mut known_foreground_margin=f64::INFINITY;let mut boundary_faces=0usize;
        for (i,p) in vertices.iter().enumerate(){
            if boundary[i]{continue;}
            let enclosure=footprint(std::slice::from_ref(p),&view,b,c)?;
            let supported=if let Some(source)=enclosure{prove(source,&view,&decoded.raster,&mut budget,b,c)?}else{None};
            let Some(proof)=supported else{return Ok(json!({"state":"unresolved-target-view-nearer-depth","vertex":i,
                "projectedPixelFootprint":enclosure.map(|v|v.bounds),"registeredDepth":decoded.receipt,"occluded":null,"canonicalMutation":false}));};
            known_foreground_margin=known_foreground_margin.min(proof.nearest_gap);
            b.reserve(1024)?;
            checked_vertices.push(json!({"vertex":i,"footprint":enclosure.map(|v|v.bounds),"allPixelsCompared":proof.pixels,
                "maximumForegroundAxialDepthMetres":proof.max_foreground,"minimumSeparationMetres":proof.nearest_gap}));
        }
        for (i,face) in faces.iter().enumerate(){
            b.charge(16,c)?;
            if face.iter().any(|v|boundary.get(*v).copied()!=Some(false)){boundary_faces+=1;continue;}
            let triangle=face.map(|u|vertices[u]);
            let enclosure=footprint(&triangle,&view,b,c)?;
            let supported=if let Some(source)=enclosure{prove(source,&view,&decoded.raster,&mut budget,b,c)?}else{None};
            let Some(proof)=supported else{return Ok(json!({"state":"unresolved-target-view-nearer-depth","face":i,
                "projectedPixelFootprint":enclosure.map(|v|v.bounds),"registeredDepth":decoded.receipt,"occluded":null,"canonicalMutation":false}));};
            known_foreground_margin=known_foreground_margin.min(proof.nearest_gap);
            b.reserve(1024)?;
            checked_faces.push(json!({"face":i,"footprint":enclosure.map(|v|v.bounds),
                "candidateAxialDepthEnvelopeMetres":enclosure.map(|v|[v.near,v.far]),"allPixelsCompared":proof.pixels,
                "maximumForegroundAxialDepthMetres":proof.max_foreground,"minimumSeparationMetres":proof.nearest_gap}));
        }
        if checked_faces.len()<count(&policy["minimumOccludedInteriorFaces"])?||checked_vertices.is_empty(){
            return Ok(json!({"state":"unresolved-insufficient-actual-fully-interior-occlusion","interiorFacesChecked":checked_faces.len(),
                "requiredInteriorFaces":policy["minimumOccludedInteriorFaces"],"registeredDepth":decoded.receipt,"occluded":null,"canonicalMutation":false}));
        }
        Ok(json!({"state":"independently-observed-target-foreground-over-supported-patch-interior","checkedInteriorVertices":checked_vertices,
            "checkedCompletelyInteriorFaces":checked_faces,"mixedBoundaryFacesNotCertifiedAsOccluded":boundary_faces,
            "minimumForegroundSeparationMetres":known_foreground_margin,"originalTargetOccluder":decoded.receipt,
            "actualCaptureEvidence":capture["evidenceRoot"],"actualTargetCaptureOriginalSha256":capture["sourceMediaSha256"],
            "registeredStateSha256":capture["registeredStateSha256"],
            "registeredCameraScope":"actual native convex simplex footprints are wholly behind separately observed first-hit depths; uncovered rays or nonempty unknown depth never support a candidate",
            "checkedRasterPixels":original_budget-budget,"expandedPositionEnvelopeMetres":view.expansion,
            "unobservedShapeProvedAsAnatomy":false,"canonicalMutation":false}))
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}
