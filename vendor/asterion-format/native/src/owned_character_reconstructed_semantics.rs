//! The ordinary registered semantic first-hit observer applied to the exact
//! already assembled Character body. Never use a fresh proxy hull for linking.
use super::*;


use crate::owned_mechanics::interval::{Range,sqrt_range};

fn cross(a:[Range;3],z:[Range;3])->[Range;3]{
    std::array::from_fn(|i|a[(i+1)%3].mul(z[(i+2)%3]).sub(a[(i+2)%3].mul(z[(i+1)%3])))
}
fn length(v:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    sqrt_range(v.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square())),b,c)
}
pub(super) fn ray_bank(matrix:&Matrix,pixel:[usize;2])->[Range;3]{
    // The complete original top-left sensor cell, not just its centre. A
    // projective camera's world ray follows the intersection of both back-
    // projecting image coordinate planes, invariant to positive scale/crop.
    let [x,y]=pixel.map(|p|Range::interval(p as f64,p as f64+1.));
    let normal=|row:usize,cell:Range|std::array::from_fn(|k|
        Range::exact(matrix[row][k]).sub(cell.mul(Range::exact(matrix[2][k]))));
    cross(normal(0,x),normal(1,y))
}
pub(super) fn different_rays(first:[Range;3],second:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    b.charge(384,c)?;
    let magnitude=length(first,b,c)?.mul(length(second,b,c)?);
    Ok(length(cross(first,second),b,c)?.div(magnitude))
}
fn original_pixel(anchor:&Value,view:&View<'_>)->Result<Option<[usize;2]>>{
    let Some(rows)=anchor[if view.heldout{"heldoutOriginals"}else{"fitOriginals"}].as_array()else{return Ok(None);};
    let mut selected=rows.iter().filter(|row|row["evidenceRoot"]==view.source);
    let Some(row)=selected.next()else{return Ok(None);};
    if selected.next().is_some(){return Err("E_INTEGRITY: duplicate K01 original landmark projection in one capture".into());}
    let fields=values(&row["ray"]["pixel"],2)?;
    let pixel=[count(&fields[0])?,count(&fields[1])?];
    if pixel[0]>=view.width||pixel[1]>=view.height||pixel.iter().any(|p|*p>=(1usize<<30)){
        return Err("E_INTEGRITY: exact K01 projected landmark inside original sensor cell domain".into());
    }
    Ok(Some(pixel))
}
fn anchored_view_pairs(anchor:&Value,views:&[View<'_>],spec:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let pairs=spec["pairs"].as_object().filter(|m|(1..=64).contains(&m.len()))
        .ok_or("E_SCOPE: bounded separately enrolled K01 editable study-view pairs")?;
    let minimum=positive(&spec["minimumViewSeparationSine"])?;
    if minimum>=1.{return Err("E_SCOPE: positive enclosing K01 source direction separation".into());}
    let mut result=Vec::new();
    for (id,pair) in pairs{
        b.charge(u64::try_from(views.len())?.checked_mul(96).and_then(|n|n.checked_add(512))
            .ok_or("E_LIMIT: exact enrolled K01 camera-pair identity search")?,c)?;
        if pair["feature"]!=anchor["feature"]{continue;}
        let fit=views.iter().find(|v|!v.heldout&&pair["fit"]["capture"]==v.source)
            .ok_or("E_SCOPE: retained fit camera in signed reconstructed K01 cohort")?;
        let heldout=views.iter().find(|v|v.heldout&&pair["heldout"]["capture"]==v.source)
            .ok_or("E_SCOPE: retained held-out camera in signed reconstructed K01 cohort")?;
        b.charge(u64::try_from(views.len())?.checked_mul(112).ok_or("E_LIMIT: exact original anchor ray selection")?,c)?;
        let (Some(fit_pixel),Some(heldout_pixel))=(original_pixel(anchor,fit)?,original_pixel(anchor,heldout)?)else{continue;};
        let separation=different_rays(ray_bank(&fit.matrix,fit_pixel),ray_bank(&heldout.matrix,heldout_pixel),b,c)?;
        if !separation.defined||separation.low<=minimum{continue;}
        b.reserve(1024)?;
        result.push(json!({"pair":id,"fitCapture":fit.source,"heldoutCapture":heldout.source,
            "fitSensorCell":fit_pixel,"heldoutSensorCell":heldout_pixel,"minimumRequiredDirectionSeparationSine":minimum,
            "certifiedRayDirectionSeparationSine":[separation.low,separation.high.min(1.)],
            "wholeOriginalPixelCellsChecked":true,"heldoutAdjustedNativeLandmark":false}));
    }
    Ok(json!(result))
}

// A camera-only pairing for new artwork construction. Unlike qualified
// existing study pairs, this has no dependency on previously authored art.
fn creator_clinical_cameras(regions:&[Value],views:&[View<'_>],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut best=None;
    let lookup_work=u64::try_from(views.len())?.checked_mul(64).and_then(|n|n.checked_add(64))
        .ok_or("E_LIMIT: exact original clinical camera lookup")?;
    for region in regions{
        b.charge(1,c)?;
        let anchor=&region["independent2DTo3DAnchor"];
        if anchor.is_null(){continue;}
        for fit in views.iter().filter(|v|!v.heldout){
            b.charge(lookup_work,c)?;
            let Some(first)=original_pixel(anchor,fit)? else{continue;};
            for heldout in views.iter().filter(|v|v.heldout){
                b.charge(lookup_work,c)?;
                let Some(second)=original_pixel(anchor,heldout)? else{continue;};
                let separated=different_rays(ray_bank(&fit.matrix,first),ray_bank(&heldout.matrix,second),b,c)?;
                if !separated.defined||separated.low<=0.||best.as_ref().is_some_and(|(score,_,_,_)|*score>=separated.low){continue;}
                best=Some((separated.low,&anchor["feature"],fit,heldout));
            }
        }
    }
    let Some((score,feature,fit,heldout))=best else{return Ok(Value::Null);};
    let camera=|v:&View<'_>|json!({"capture":v.source,"projection":v.matrix,"sensorExtent":[v.width,v.height]});
    b.reserve(4096)?;
    Ok(json!({"schema":"asterion.native-clinical-camera-pair/1",
        "feature":feature,"fit":camera(fit),"heldout":camera(heldout),
        "minimumObservedRaySeparationSine":score,"sourcePixelsIncluded":false,
        "anatomicalViewLabelsAsserted":false}))
}

fn genesis_independent_originals(ancestry:&Value,raw:&[Value],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let measured=ancestry["measuredCapturePins"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: exact measured source ancestry for genesis semantics")?;
    let hidden=ancestry["hiddenCaptures"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: exact independent hidden completion source ancestry for genesis semantics")?;
    fn string(value:&Value)->Result<&str>{
        value.as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_EVIDENCE: exact retained original ancestry identity".into())
    }
    fn capture_keys(row:&Value)->Result<impl Iterator<Item=&Value>>{
        let lineage=row["captureLineage"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: complete original semantic capture lineage")?;
        Ok(["evidence","evidenceRoot","sourceWork","sourceGroup","sourceMediaSha256"].into_iter()
            .filter_map(|k|row.get(k)).filter(|v|!v.is_null()).chain(lineage.iter())
            .chain(["nativeDepth","nativeMask","nativeColor"].into_iter().flat_map(move |key|
                ["sourceRoot","sha256"].into_iter().filter_map(move |pin|row[key].get(pin)))))
    }
    let mut previous=BTreeSet::new();
    for row in measured{
        b.charge(32,c)?;b.reserve(96)?;previous.insert(string(row)?);
    }
    for row in hidden{
        for key in capture_keys(row)?{
            b.charge(32,c)?;b.reserve(96)?;previous.insert(string(key)?);
        }
    }
    for row in raw{
        for key in capture_keys(row)?.chain(std::iter::once(&row["surfaceAppearance"]["sourceMediaSha256"])){
            let value=string(key)?;
            b.charge(u64::try_from(value.len())?.checked_add(32).ok_or("E_LIMIT: actual semantic source ancestry comparison")?,c)?;
            if previous.contains(value){
                return Err("E_EVIDENCE: proper independent reconstructed semantic originals cannot reuse measured or hidden fit ancestry".into());
            }
        }
    }
    Ok(())
}

pub(super) fn bind(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let scope=&candidate["reconstructionIdentity"];
    let frame=scope["frame"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual reconstructed native frame")?;
    let source_component=policy["editableSemanticSurface"]["captureComponent"].as_str().filter(|v|!v.is_empty())
        .ok_or("E_SCOPE: signed native semantic capture domain")?;
    let asset=&candidate["asset"];
    let p=&policy["appearance"];let layer=&request["semanticLayer"];
    let maximum_views=count(&policy["maximumViews"])?;
    let raw=request["views"].as_array().filter(|rows|(3..=maximum_views).contains(&rows.len()))
        .ok_or("E_EVIDENCE: exact registered fit and held-out Character views")?;
    if candidate["state"]!="editable-original-bound-inferred-native-body"||candidate["canonicalMutation"]!=false
        ||asset["lengthUnit"]!="m"||asset["frame"]!=scope["frame"]||asset["space"]!="world"
        ||scope["characterForm"]!=p["semanticRegions"]["characterForm"]||p["semanticRegions"]["corroborateLocalizedFeatureAnchors"]!=true{
        return Err("E_SCOPE: exact immutable inferred body and source-evidenced semantic layer are required".into());
    }
    let selected=layer.as_str().ok_or("E_SCOPE: authorized Character semantic layer")?;
    if p["semanticRegions"]["layers"].get(selected).is_none(){return Err("E_PERMISSION: Character semantic layer is not enrolled".into());}
    let maxvertices=count(&policy["maximumVertices"])?;let maxfaces=count(&policy["maximumFaces"])?;
    let out=b.with_live_scope(|b|->Result<Value>{
        let declared=policy["editableSemanticSurface"]["witnesses"].as_array().filter(|v|v.len()==raw.len())
            .ok_or("E_EVIDENCE: exact signed Character semantic original roster")?;
        let identity=&candidate["source"];
        let geom=scope["registeredPoseSha256"].as_str().ok_or("E_SCOPE: registered Character rest-pose pin")?;
        let config=scope["bareConfigurationSha256"].as_str().ok_or("E_SCOPE: registered Character bare-state pin")?;
        for (original,declared) in raw.iter().zip(declared){
            b.charge(32,c)?;
            if original["evidenceRoot"]!=declared["evidence"]||original["partition"]!=declared["partition"]
                ||original["registeredPoseSha256"]!=geom||original["configurationSha256"]!=config
                ||original["characterForm"]!=scope["characterForm"]||original["nativeDepth"].is_null()
                ||original["surfaceAppearance"]["characterForm"]!=scope["characterForm"]{
                return Err("E_EVIDENCE: each semantic original must independently observe the exact registered Character form, pose and bare configuration".into());
            }
        }
        if policy["editableSemanticSurface"]["creatorGenesis"]==true{
            genesis_independent_originals(&request["creatorOriginalAncestors"],raw,b,c)?;
        }
        let (views,_)=registered_views(raw,policy,frame,source_component,None,None,b,c)?;
        // Observe all connected pieces in one depth order so a measured but
        // occluded feature never leaks through another native body component.
        let components=asset["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: native reconstructed body parts")?;
        let lineage=candidate["inferenceAndEvidence"].as_array().filter(|v|v.len()==components.len())
            .ok_or("E_INTEGRITY: exact reconstructed ancestry for semantic projections")?;
        let original_patches=identity.get("originalGeometrySourcePatches").map(|value|value.as_array().filter(|rows|!rows.is_empty())
            .ok_or("E_INTEGRITY: exact editable-body original source roster")).transpose()?;
        let mut vertices=Vec::new();let mut triangles=Vec::new();let mut addresses=Vec::new();let mut ids=BTreeSet::new();
        for (part,evidence) in components.iter().zip(lineage){
            let id=part["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: native reconstructed component identity")?;
            if !ids.insert(id)||evidence["component"]!=id{return Err("E_INTEGRITY: one source authority per reconstructed component".into());}
            let first=vertices.len();let points=part["vertices"].as_array().ok_or("E_SCOPE: actual reconstructed component coordinates")?;
            let faces=part["triangles"].as_array().ok_or("E_SCOPE: actual reconstructed component incidence")?;
            let authority=evidence["faces"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_INTEGRITY: exact retained original face provenance")?;
            if first.checked_add(points.len()).is_none_or(|v|v>maxvertices)||triangles.len().checked_add(faces.len()).is_none_or(|v|v>maxfaces){
                return Err("E_LIMIT: admitted reconstructed semantic surface traversal".into());
            }
            b.reserve(u64::try_from(points.len())?.checked_mul(96).and_then(|v|v.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(192)?))
                .ok_or("E_LIMIT: actual reconstructed semantic topology")?)?;
            for point in points{b.charge(24,c)?;vertices.push(tuple::<3>(point)?);}
            for (face,(atom,provenance)) in faces.iter().zip(authority).enumerate(){
                b.charge(64,c)?;let row=values(atom,3)?;
                let corners=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                if corners.iter().any(|&v|v>=points.len())||provenance["face"].as_u64()!=Some(u64::try_from(face)?){
                    return Err("E_INTEGRITY: actual oriented body-face and original ancestry differ".into());
                }
                if let Some(sources)=original_patches{
                    let patch=count(&provenance["sourcePatchIndex"])?;
                    let row=sources.get(patch).ok_or("E_INTEGRITY: observed body face has no original geometry chart")?;
                    if row["sourcePatchIndex"]!=json!(patch)||row["kind"]!=provenance["anatomyAuthority"]
                        ||count(&provenance["originalFace"])?>=count(&row["faceCount"])?
                        ||provenance["originalFaceCornerCorrespondence"]["sourceVertexIndices"].as_array().is_none_or(|v|v.len()!=3)
                        ||provenance["originalFaceCornerCorrespondence"]["cornerBarycentricBounds"].as_array().is_none_or(|v|v.len()!=3)
                        ||row["sourceDigest"].as_str().is_none_or(|v|v.len()!=64||v.bytes().any(|d|!matches!(d,b'0'..=b'9'|b'a'..=b'f'))){
                        return Err("E_INTEGRITY: reconstructed semantic face cannot rebind its original oriented geometry chart".into());
                    }
                }
                triangles.push(corners.map(|i|i+first));addresses.push((id,face,provenance));
            }
        }
        let near=positive(&policy["minimumDepth"])?;
        let size=crate::native_program::value_bytes(p,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(size.checked_add(1024).ok_or("E_LIMIT: exact reconstructed semantic observer policy")?)?;
        let mut observer=p.clone();observer["requireNativeDepthForSemanticSamples"]=json!(true);
        let neighborhood=&policy["editableSemanticSurface"]["measuredNeighborhoodRecovery"];
        if !neighborhood.is_null(){
            b.reserve(crate::native_program::value_bytes(neighborhood,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            observer["semanticRegions"]["measuredNeighborhoodRecovery"]=neighborhood.clone();
        }
        let observed=appearance::infer(raw,&views,&vertices,&triangles,&observer,source_component,near,false,false,false,false,layer,b,c)?;
        let semantic=&observed["semanticRegions"];
        let domain=semantic["faceAssignments"].as_array().filter(|v|v.len()==addresses.len()).ok_or("E_INTEGRITY: actual observed semantic topology extent")?;
        let location=|global:usize|->Result<Value>{
            let (id,face,authority)=addresses.get(global).ok_or("E_INTEGRITY: exact observed semantic triangle address")?;
            Ok(json!({"component":id,"triangle":face,"originalSourcePatch":authority["sourcePatchIndex"],
                "originalSourceTriangle":authority["originalFace"],"anatomyAuthority":authority["anatomyAuthority"]}))
        };
        let mut bindings=Vec::new();let mut regions=Vec::new();
        for (i,assigned) in domain.iter().enumerate(){
            b.charge(64,c)?;b.reserve(768)?;
            let locator=location(i)?;
            let mut row=json!({"locator":locator,"feature":assigned["feature"],"qualification":assigned["sourceQualification"],
                "state":if assigned.is_null(){"unresolved"}else{"independent-original-feature-supported"}});
            if original_patches.is_some(){
                let corners=&addresses[i].2["originalFaceCornerCorrespondence"];
                let extent=crate::native_program::value_bytes(corners,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(extent.checked_add(256).ok_or("E_LIMIT: original corner bounds in rebuilt semantic readback")?)?;
                b.charge(extent.div_ceil(16)+1,c)?;
                row["originalFaceCornerCorrespondence"]=corners.clone();
            }
            if let Some(proof)=assigned.get("measuredNeighborhoodRecovery"){
                let size=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(size.checked_mul(2).ok_or("E_LIMIT: reconstructed original evidence chain locators")?)?;
                let mut retained=proof.clone();
                let chain=retained["fitMeasuredSurfaceChain"].as_array_mut().ok_or("E_INTEGRITY: measured fit support neighborhood chain")?;
                for node in chain{
                    b.charge(64,c)?;b.reserve(512)?;
                    node["nativeBodyLocator"]=location(count(&node["nativeFace"])?)?;
                }
                retained["nativeBodyLocator"]=location(i)?;
                row["state"]=json!("measured-region-candidate-confirmed-by-independent-heldout-marks");
                row["measuredNeighborhoodRecovery"]=retained;
            }
            bindings.push(row);
        }
        for region in semantic["regions"].as_array().ok_or("E_INTEGRITY: independently observed native feature regions")?{
            let seed=count(&region["regionSeedFace"])?;
            let anchor=&region["independentLocalizedAnchor"];
            let exact_anchor=if anchor.is_null(){Value::Null}else{
                let mut out=anchor.clone();out["nativeBodyLocator"]=location(count(&anchor["triangle"])?)?;
                let pairs=&policy["editableSemanticSurface"]["independentStudyViews"];
                if !pairs.is_null(){
                    out["qualifiedDifferentCameraPairs"]=anchored_view_pairs(anchor,&views,pairs,b,c)?;
                }
                out
            };
            let mut members=Vec::new();let mut measured_candidates=Vec::new();
            for face in region["faces"].as_array().ok_or("E_INTEGRITY: native semantic member face")?{
                b.charge(32,c)?;b.reserve(768)?;
                let global=count(face)?;let current=location(global)?;
                if bindings[global].get("measuredNeighborhoodRecovery").is_some(){b.reserve(512)?;measured_candidates.push(current.clone());}
                members.push(current);
            }
            let boundary=&semantic["regionBoundaryGraph"]["indexedByRegionSeedFace"][seed]["originalIndexedBoundary"];
            let mut boundaries=Vec::new();
            for item in boundary.as_array().ok_or("E_INTEGRITY: actual semantic topological boundary")?{
                b.charge(64,c)?;b.reserve(1024)?;
                let from=count(&item["fromNativeFace"])?;let atom=triangles.get(from).ok_or("E_INTEGRITY: exact native directed boundary parent face")?;let edge=values(&item["originalOrientedEdge"],2)?;
                let a=atom.iter().position(|v|edge[0].as_u64()==Some(*v as u64)).ok_or("E_INTEGRITY: actual directed semantic source edge")?;
                let z=atom.iter().position(|v|edge[1].as_u64()==Some(*v as u64)).ok_or("E_INTEGRITY: actual directed semantic end edge")?;
                boundaries.push(json!({"from":location(from)?,"orientedFaceCorners":[a,z],"to":if item["otherNativeFace"].is_null(){None}
                    else{Some(location(count(&item["otherNativeFace"])?)?)},"neighborFeature":item["otherFeature"],
                    "relation":item["relation"],"metricLengthEnclosureMetres":item["metricLengthEnclosureMetres"]}));
            }
            b.reserve(crate::native_program::value_bytes(&exact_anchor,b.max_bytes.saturating_sub(b.live_bytes),0)?+512)?;
            let mut row=json!({"feature":region["feature"],"seed":location(seed)?,"nativeFaceRoster":members,
                "directedBoundaries":boundaries,"independent2DTo3DAnchor":exact_anchor});
            if !measured_candidates.is_empty(){row["withheldVerifiedMeasuredNeighborhoodCandidateFaces"]=json!(measured_candidates);}
            regions.push(row);
        }
        let clinical_cameras=if policy["editableSemanticSurface"]["creatorGenesis"]==true{
            creator_clinical_cameras(&regions,&views,b,c)?
        }else{Value::Null};
        Ok(json!({"state":if regions.is_empty(){"unresolved-no-independently-observed-character-feature"}else{"registered-reconstructed-character-feature-correspondence"},
            "scope":{"identity":scope,"bindingGeometryDigest":candidate["bindingGeometryDigest"],
                "attachmentCorrespondenceDigest":candidate["attachmentCorrespondenceDigest"],"layer":layer,
                "representationGeometryChanged":false,"unobservedFeatureLabelsInvented":false},
            "source":identity,"regions":regions,"faceBindings":bindings,"sourceObservations":observed["views"],
            "creatorClinicalCameras":clinical_cameras,
            "receiverTrainingRequired":false,"canonicalMutation":false}))
    })?;
    b.reserve(crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(out)
}

#[cfg(test)]
mod diverse_original_camera_tests{
    use super::*;
    #[test]
    fn oblique_camera_rays_are_physically_independent_but_recrop_is_not(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let anterior=[[100.,0.,50.,0.],[0.,100.,50.,0.],[0.,0.,1.,0.]];
        let lateral=[[-50.,0.,100.,0.],[-50.,100.,0.,0.],[-1.,0.,0.,0.]];
        let recrop=[[200.,0.,110.,0.],[0.,200.,90.,0.],[0.,0.,1.,0.]];
        let anchor=ray_bank(&anterior,[49,49]);
        let oblique=different_rays(anchor,ray_bank(&lateral,[49,49]),&mut b,&c).unwrap();
        assert!(oblique.defined&&oblique.low>0.95);
        let same_view=different_rays(anchor,ray_bank(&recrop,[108,88]),&mut b,&c).unwrap();
        assert!(same_view.defined&&same_view.low<0.01);
    }
}
