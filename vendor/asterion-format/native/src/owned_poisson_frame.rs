//! Register a measured local depth record in a target metric frame using
//! exact enrolled landmarks or native matching of independent original
//! depth rasters, not its reconstructed surface or held-out
//! first-hit acceptance. Original pixels and projective denominator stay
//! unchanged; the source calibration and derived camera are both retained.
use super::*;
use crate::owned_character_completion::{independent_metric_captures,register_original_metric_frame};
#[path="owned_poisson_frame_features.rs"]mod original_features;

pub(super) struct Registered{
    pub rows:[[f64;4];3],
    pub frame:String,
    pub excluded:BTreeSet<usize>,
    pub receipt:Value,
    pub retained_bytes:u64,
}
// Independent consumers reopen the exact local aperture used to derive a
// camera. Fit and camera-check stencils are not fresh geometry or radiometry.
pub(super) fn camera_aperture(landmarks:&[Value],raster:Option<[usize;2]>,b:&mut Budget,c:&AtomicBool)
    ->Result<(BTreeSet<usize>,u64)>{
    let pixels=b.with_live_scope(|b|{
        let extent=raster.map(|[w,h]|w.checked_mul(h).filter(|n|*n>0).ok_or("E_LIMIT: actual calibration image extent")).transpose()?;
        let mut centres=BTreeSet::new();let mut pixels=BTreeSet::new();
        for row in landmarks{
            b.charge(32,c)?;
            let pixel=count(&row["pixel"])?;
            if extent.is_some_and(|extent|pixel>=extent)||centres.contains(&pixel){
                return Err("E_EVIDENCE: duplicate or out-of-image original calibration centre".into());
            }
            b.reserve(96)?;centres.insert(pixel);
            if !pixels.contains(&pixel){b.reserve(96)?;pixels.insert(pixel);}
            if let Some(raw)=row.get("localCalibrationStencilPixels"){
                let stencil=array(raw)?;
                if stencil.len()!=9{return Err("E_EVIDENCE: a derived depth camera must retain the complete original 3x3 aperture".into());}
                let mut actual=[0usize;9];
                for (i,p) in stencil.iter().enumerate(){b.charge(16,c)?;actual[i]=count(p)?;}
                actual.sort_unstable();
                if actual.windows(2).any(|p|p[0]==p[1])||actual.binary_search(&pixel).is_err(){
                    return Err("E_EVIDENCE: incomplete or repeated original automatic calibration stencil".into());
                }
                if let Some([w,h])=raster{
                    let (x,y)=(pixel%w,pixel/w);
                    if x==0||x+1>=w||y==0||y+1>=h||
                        actual!=[pixel-w-1,pixel-w,pixel-w+1,pixel-1,pixel,pixel+1,pixel+w-1,pixel+w,pixel+w+1]{
                        return Err("E_EVIDENCE: calibration stencil is not the exact original neighboring image pixels".into());
                    }
                }
                for p in actual{
                    if !pixels.contains(&p){b.reserve(96)?;pixels.insert(p);}
                }
            }
        }
        Ok(pixels)
    })?;
    let retained=u64::try_from(pixels.len())?.checked_mul(96).ok_or("E_LIMIT: actual calibration aperture")?;
    b.reserve(retained)?;
    Ok((pixels,retained))
}

pub(super) fn measure(source:&Value,original:[[f64;4];3],other_originals:&BTreeSet<&str>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Registered>>{
    let Some(registration)=source.get("frameRegistration").filter(|v|!v.is_null())else{return Ok(None);};
    let prepared=b.with_live_scope(|b|->Result<Registered>{
    let automatic=registration["schema"]=="asterion.depth-rigid-original-feature-registration/1";
    let fitted_pairs=if automatic{
        let proposal=b.with_live_scope(|b|original_features::derive(source,registration,p,b,c))?;
        let bytes=crate::native_program::value_bytes(&proposal,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes)?;Some(proposal)
    }else{None};
    let registration=fitted_pairs.as_ref().unwrap_or(registration);
    let v=&source["value"];
    let original_sha=digest(&source["sha256"])?;
    let role=digest(&source["resourcePin"]["sha256"])?;
    if original_sha!=role||source["resourcePin"]["revision"].as_str().is_none_or(|x|x.is_empty()||x=="self")
        ||registration["schema"]!="asterion.depth-rigid-original-frame-registration/1"
        ||registration["depthOriginalSha256"]!=original_sha||registration["localFrame"]!=v["frame"]
        ||v["measurementState"]!="source-asserted-measured"||v["independentPartition"]["schema"]!="asterion.depth-independent-partition/1"{
        return Err("E_EVIDENCE: rigid depth registration needs a signed exactly reopened original, local frame and independent capture partition".into());
    }
    let frame=label(&registration["targetFrame"],p)?;
    if frame==label(&v["frame"],p)?{
        return Err("E_FRAME: inferred camera registration cannot relabel an already registered original as the same frame".into());
    }
    let alignment=&registration["alignmentPolicy"];
    if alignment["schema"]!="asterion.character-proper-rigid-differential-registration/1"{
        return Err("E_SCOPE: actual depth-frame registration preserves metric depth without scale or reflection".into());
    }
    let bound=count(&registration["maximumCalibrationLandmarks"])?;
    let sigma_limit=positive(&registration["maximumLandmarkAxialSigmaMetres"])?;
    let pixel_limit=positive(&registration["maximumHeldoutReprojectionPixels"])?;
    let depth_limit=positive(&registration["maximumHeldoutDepthResidualMetres"])?;
    let marks=array(&registration["landmarks"])?;
    if marks.len()<4||marks.len()>bound||marks.len()>p.pixels{
        return Err("E_LIMIT: independently verified landmark roster in the signed original depth aperture".into());
    }
    let width=count(&v["width"])?;let height=count(&v["height"])?;
    let extent=width.checked_mul(height).filter(|n|*n>0&&*n<=p.pixels).ok_or("E_LIMIT: actual local depth registration raster")?;
    let pixels=array(&v["depth"])?;let valid=array(&v["valid"])?;let sigma=array(&v["sigma"])?;let confidence=array(&v["confidence"])?;
    if [pixels.len(),valid.len(),sigma.len(),confidence.len()].into_iter().any(|n|n!=extent){
        return Err("E_BINDING: original registration must consume the entire known depth raster layout".into());
    }
    let loaded=b.with_live_scope(|b|->Result<_>{
        b.reserve(u64::try_from(marks.len())?.checked_mul(1280).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: independently verified depth calibration worksets")?)?;
        let camera=inverse(original.map(|r|[r[0],r[1],r[2]]),p)?;
        let center=scale(mul(camera,original.map(|r|r[3])),-1.);
        let depth_partition=&v["independentPartition"];
        let mut related=BTreeSet::new();
        related.insert(original_sha);related.insert(original_depth_label(&depth_partition["sourceWork"],p)?);
        related.insert(original_depth_label(&v["sourceGroup"],p)?);
        for id in array(&depth_partition["captureLineage"])?{
            b.charge(16,c)?;b.reserve(96)?;related.insert(original_depth_label(id,p)?);
        }
        let mut seen=BTreeSet::new();let mut provenance=BTreeMap::<&str,bool>::new();
        let mut src=Vec::new();let mut dst=Vec::new();let mut fit=Vec::new();let mut checks=BTreeMap::new();let mut check_sources=Vec::new();let mut check_pixels=Vec::new();
        let mut digest_rows=Vec::new();let mut stencil=BTreeSet::new();
        for mark in marks{
            b.charge(128,c)?;
            let heldout=match mark["role"].as_str(){Some("fit")=>false,Some("heldout")=>true,
                _=>return Err("E_EVIDENCE: each depth calibration landmark needs a signed original fit or heldout role".into())};
            let image=array(&mark["pixel"])?;
            if image.len()!=2{return Err("E_BINDING: original landmark pixel coordinates".into());}
            let x=count(&image[0])?;let y=count(&image[1])?;
            if x>=width||y>=height{return Err("E_BINDING: a depth calibration landmark is outside the actual original raster".into());}
            let index=y*width+x;
            let probability=real(&confidence[index])?;
            if !seen.insert(index)||valid[index]!=true||positive(&sigma[index])?>sigma_limit||
                !(p.min_confidence..=1.).contains(&probability){
                return Err("E_EVIDENCE: a duplicated, missing or insufficiently resolved original depth calibration pixel".into());
            }
            let depth=positive(&pixels[index])?;
            if depth<=p.min_depth{return Err("E_EVIDENCE: actual calibrated metric depth is not in front of the camera".into());}
            let raw=add(center,scale(mul(camera,[x as f64,y as f64,1.]),depth));
            if raw.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite local metric calibration observation".into());}
            let witness_revision=original_depth_label(&mark["witnessRevision"],p)?;
            let witness_object=original_depth_label(&mark["witnessObject"],p)?;
            let landmark=original_depth_label(&mark["landmark"],p)?;
            if witness_revision=="self"{return Err("E_EVIDENCE: independently measured world landmark witness is not immutable".into());}
            let world=vector(&mark["worldPointMetres"])?;
            let lineage=array(&mark["captureLineage"])?;
            if lineage.is_empty(){return Err("E_EVIDENCE: original world-anchor capture lineage is absent".into());}
            let original=digest(&mark["sourceMediaSha256"])?;
            if related.contains(original)||other_originals.contains(original)||provenance.insert(original,heldout).is_some_and(|prior|prior!=heldout){
                return Err("E_EVIDENCE: a world calibration original is not disjoint from depth and independent roles".into());
            }
            b.charge(32,c)?;
            for label in [&mark["evidence"],&mark["sourceWork"]].into_iter().chain(mark.get("sourceGroup").filter(|v|!v.is_null())).chain(lineage){
                b.charge(32,c)?;
                let id=original_depth_label(label,p)?;
                if related.contains(id)||other_originals.contains(id)||provenance.insert(id,heldout).is_some_and(|prior|prior!=heldout){
                    return Err("E_EVIDENCE: depth calibration support reuses the compared original or crosses its independent fit/check split".into());
                }
            }
            let k=src.len();
            src.push(raw);dst.push(world);fit.push(!heldout);
            if heldout{checks.insert(k,(world,original));check_sources.push(mark);check_pixels.push((k,x,y,depth));}
            b.reserve(crate::native_program::value_bytes(&mark["evidence"],b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            b.reserve(u64::try_from(witness_revision.len()+witness_object.len()+landmark.len())?)?;
            let mut evidence_row=json!({"pixel":index,"role":mark["role"],"evidenceRoot":mark["evidence"],"worldOriginalSha256":original,
                "worldSourceWork":mark["sourceWork"],"worldSourceGroup":mark["sourceGroup"],"worldCaptureLineage":lineage,
                "witnessRevision":witness_revision,"witnessObject":witness_object,"landmark":landmark});
            if automatic{
                if x==0||x+1>=width||y==0||y+1>=height||mark["matchingObservation"].is_null(){
                    return Err("E_EVIDENCE: automatically measured calibration point must have an actual complete original stencil".into());
                }
                let neighborhood=[index-width-1,index-width,index-width+1,index-1,index,index+1,
                    index+width-1,index+width,index+width+1];
                for &pixel in &neighborhood{
                    b.charge(16,c)?;if stencil.insert(pixel){b.reserve(96)?;}
                }
                b.reserve(1024)?;
                evidence_row["localCalibrationStencilPixels"]=json!(neighborhood);
                evidence_row["matchingObservation"]=mark["matchingObservation"].clone();
            }
            digest_rows.push(evidence_row);
        }
        seen.extend(stencil);
        let check_count=independent_metric_captures(check_sources.into_iter(),b,c)?;
        let Some(pose)=register_original_metric_frame(alignment,&mut src,&dst,&fit,&checks,check_count,b,c)?else{
            return Err("E_EVIDENCE: original depth rig is not supported by independent registered world landmarks".into());
        };
        let rotation=array(&pose["rotation"])?;
        if rotation.len()!=3{return Err("E_INVARIANT: actual verified proper depth-frame rotation".into());}
        let r=[vector::<3>(&rotation[0])?,vector::<3>(&rotation[1])?,vector::<3>(&rotation[2])?];
        let translation=vector::<3>(&pose["translationMetres"])?;
        let mut rows=original;
        // world = R * local + t. Compose all *original* camera rows
        // with inverse rigid motion, not a new estimated intrinsic model.
        for (row,previous) in rows.iter_mut().zip(original){
            b.charge(96,c)?;
            let previous=[previous[0],previous[1],previous[2]];
            let cov=r.map(|axis|dot(previous,axis));
            for i in 0..3{row[i]=finite(cov[i])?;}
            row[3]=finite(row[3]-dot(cov,translation))?;
        }
        // Independently reopen the derived projective camera on the
        // reserved world checks, not on the fitted rotation residual.
        use crate::owned_mechanics::interval::Range;
        let exact=Range::exact;
        let mut maximum_pixel=0f64;let mut maximum_depth=0f64;
        for (k,x,y,original_depth) in check_pixels{
            b.charge(192,c)?;
            let world=dst[k];
            let image=rows.map(|row|(0..3).fold(exact(row[3]),|sum,i|sum.add(exact(row[i]).mul(exact(world[i])))));
            if !image[2].defined||image[2].low<=0.{return Err("E_EVIDENCE: actual registered camera moved a heldout landmark behind its sensor".into());}
            for (numerator,pixel) in [(image[0],x),(image[1],y)]{
                let residual=numerator.div(image[2]).sub(exact(pixel as f64));
                if !residual.defined||residual.low< -pixel_limit||residual.high>pixel_limit{
                    return Err("E_EVIDENCE: derived camera does not reproject an independent original heldout pixel".into());
                }
                maximum_pixel=maximum_pixel.max(residual.low.abs().max(residual.high.abs()));
            }
            let residual=image[2].sub(exact(original_depth));
            if !residual.defined||residual.low< -depth_limit||residual.high>depth_limit{
                return Err("E_EVIDENCE: derived camera changes actual original heldout projective depth".into());
            }
            maximum_depth=maximum_depth.max(residual.low.abs().max(residual.high.abs()));
        }
        let robust=&pose["robustOriginalConsensus"];
        if !robust.is_null(){
            let outliers=array(&robust["definiteOutlierFitAnchorIndices"])?;
            for outlier in outliers{
                b.charge(32,c)?;
                let k=count(outlier)?;
                let row=digest_rows.get_mut(k).filter(|row|row["role"]=="fit")
                    .ok_or("E_INTEGRITY: rejected registration landmark is not an admitted fitting pixel")?;
                row["calibrationUse"]=json!("inconsistent-with-certified-fit-consensus");
            }
            for row in &mut digest_rows{
                b.charge(24,c)?;
                if row["calibrationUse"].is_null(){
                    row["calibrationUse"]=json!(if row["role"]=="fit"{"fit-consensus-inlier"}else{"separate-camera-validation"});
                }
            }
        }
        let mut receipt=json!({"schema":"asterion.verified-depth-frame-registration/1","exactOriginalSha256":original_sha,
            "sourceFrame":v["frame"],"targetFrame":frame,"originalProjection":v["projection"],
            "registeredProjection":rows,"actualCalibrationWorldLandmarks":digest_rows,"alignment":pose,
            "maximumHeldoutReprojectionErrorPixels":maximum_pixel,"maximumHeldoutProjectiveDepthErrorMetres":maximum_depth,
            "heldoutWorldLandmarksUsedForFitting":false,"calibrationPixelsExcludedFromSurfaceAndFreeSpaceEvidence":true,
            "originalDepthAndIntrinsicsUnchanged":true,"canonicalMutation":false});
        if automatic{
            receipt["automaticMatching"]=registration["automaticMatching"].clone();
            receipt["automaticMatching"]["localFeatureStencilExcludedFromGeometryAndFreeSpace"]=json!(true);
        }
        Ok(Registered{rows,frame,excluded:seen,receipt,retained_bytes:0})
    })?;
    Ok(loaded)
    })?;
    let mut loaded=prepared;
    let retained=crate::native_program::value_bytes(&loaded.receipt,b.max_bytes.saturating_sub(b.live_bytes),0)?
        .checked_add(u64::try_from(loaded.excluded.len())?.checked_mul(96).ok_or("E_LIMIT: exact excluded calibration pixel set")?)
        .ok_or("E_LIMIT: retained depth-frame calibration proof")?;
    b.reserve(retained)?;loaded.retained_bytes=retained;
    Ok(Some(loaded))
}
