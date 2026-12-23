//! Controlled differential body/element membership on an already qualified
//! equipped Character shell. Original paired first hits, not a taxonomy or a
//! guessed mesh partition, decide which existing facets can be isolated.
use super::{barycentric_localization,camera_sign,count,coverage_cell,digest_pin,positive,project,trace_with_uncertainty,
    tuple,values,Interval,Matrix,Pixel,Point};
use super::super::depth;
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_character_bare_counterpart.rs"]mod bare_counterpart;
#[path="owned_character_independent_body.rs"]mod independent_body;
pub(super) fn export_editable_reconstruction(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{independent_body::export_editable_reconstruction(request,policy,b,c)}
pub(super) fn edit_hidden_completion(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{independent_body::edit_hidden_completion(request,policy,b,c)}
#[path="owned_character_independent_equipment.rs"]mod independent_equipment;
#[path="owned_character_detached_equipment.rs"]mod detached_equipment;
#[path="owned_character_body_rig.rs"]mod body_rig;
#[path="owned_character_independent_body_appearance.rs"]mod independent_body_appearance;
#[path="owned_character_membership_subfacets.rs"]mod subfacets;
#[path="owned_character_membership_attach.rs"]mod attachment;
#[path="owned_character_matched_body.rs"]mod matched_body;
#[path="owned_character_chart_links.rs"]mod chart_links;


pub(super) fn attach_hidden_completion(completed:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    independent_body::attach_hidden_completion(completed,request,policy,b,c)
}

pub(super) fn fit_creator_metric_appearance(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    independent_body_appearance::fit_creator_metric_appearance(candidate,request,policy,b,c)
}
pub(super) fn combine_metric_body(rig:&Value,appearance:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if rig["schema"]=="asterion.character-frozen-metric-material-binding-input/1"{
        matched_body::bind_frozen_metric(&rig["candidate"],appearance,b,c)
    }else{
        matched_body::bind_metric(rig,appearance,b,c)
    }
}

pub(super) fn acquire_element_skin(element:&Value,body:&Value,records:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    body_rig::acquire_element_skin(element,body,records,policy,b,c)
}

fn array(value:&Value)->Result<&[Value]>{
    value.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: exact original measured metric array".into())
}
/// Geometry calibration can consume a different original without making
/// that original a construction surface or held-out ray. Later appearance,
/// pose and isolated-element evidence may not reuse that hidden dependency.
fn metric_original_pins<'a>(candidate:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for label in ["constructiveEvidence","validationEvidence"]{
        let rows=candidate[label].as_array().filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: complete original metric geometry fitting and validation provenance")?;
        for row in rows{
            let capture=&row["capture"];
            for id in [&row["sourceGroup"],&row["sha256"],&capture["sourceWork"]].into_iter()
                .chain(capture["captureLineage"].as_array().filter(|v|!v.is_empty())
                    .ok_or("E_EVIDENCE: actual metric capture lineage")?){
                b.charge(32,c)?;add(pins,key(id)?,b)?;
            }
            if let Some(calibration)=row.get("calibrationSources"){
                for original in array(calibration)?{
                    b.charge(64,c)?;
                    add(pins,key(&original["evidenceRoot"])?,b)?;
                    add(pins,digest_pin(&original["sourceMediaSha256"])?,b)?;
                    if let Some(work)=original.get("sourceWork").filter(|v|!v.is_null()){
                        add(pins,key(work)?,b)?;
                    }
                    if let Some(lines)=original.get("captureLineage"){
                        for id in array(lines)?{b.charge(32,c)?;add(pins,key(id)?,b)?;}
                    }
                }
            }
        }
    }
    Ok(())
}

pub(super) fn bind_metric_body(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let scope=&candidate["scope"];
    let representation=&candidate["representation"];
    let open=candidate["state"]=="retained-independently-observed-open-metric-surface";
    let topology=&representation["topology"];
    let topology_admitted=if open{
        topology["closedVertexLinkTopology"]==false&&topology["boundaryLoops"].as_u64().is_some_and(|n|n>0)&&
            representation["reconstructionEvidence"]["schema"]=="asterion.open-depth-sheet-kept-observations/1"
    }else{candidate["state"]=="retained-supported-metric-surface"&&topology["boundaryLoops"]==0};
    if !topology_admitted||candidate["canonicalMutation"]!=false
        ||representation["units"]!="m"||representation["frame"]!=scope["frame"]
        ||scope["canonicalForm"]!=policy["characterForm"]||scope["registeredPose"]!=policy["restPoseSha256"]
        ||scope["registeredConfigurationSha256"]!=policy["bareConfigurationSha256"]
        ||request["frame"]!=scope["frame"]||candidate["rigBindingGeometryDigest"]!=policy["bindingGeometryDigest"]{
        return Err("E_SCOPE: measured articulated rig must bind the same retained metric Character, rest pose and bare configuration".into());
    }
    let component=key(&scope["component"])?;
    let _=digest_pin(&scope["registeredConfigurationSha256"])?;
    let _=digest_pin(&candidate["source"]["candidateDigest"])?;
    let fitted=b.with_live_scope(|b|->Result<Value>{
        let mut occupied=BTreeSet::new();
        metric_original_pins(candidate,&mut occupied,b,c)?;
        let bytes=crate::native_program::value_bytes(representation,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(2048).ok_or("E_LIMIT: actual retained metric rest geometry")?)?;
        b.charge(bytes.div_ceil(16)+1,c)?;
        let body=json!({"frame":scope["frame"],"units":"m","components":[{"id":component,
            "vertices":representation["vertices"],"triangles":representation["triangles"]}]});
        let membership=json!({"registeredPoseSha256":scope["registeredPose"],"characterForm":scope["canonicalForm"],
            "bareConfigurationSha256":scope["registeredConfigurationSha256"]});
        let open_witness=&candidate["originalOpenDepthEvidence"];
        let sweep=if open{
            b.with_live_scope(|b|{
                let rows=array(&open_witness["components"])?;
                if open_witness["schema"]!="asterion.open-depth-export-evidence/1"||rows.len()!=1||rows[0]["component"]!=component{
                    return Err("E_EVIDENCE: an observed open rig cannot replace the exact independent original depth witness".into());
                }
                let captures=array(&rows[0]["pinnedCaptures"])?;
                let mut unmatched=BTreeSet::new();
                for (label,role) in [("constructiveEvidence","fit"),("validationEvidence","heldout")]{
                    for admitted in array(&candidate[label])?{
                        b.charge(36,c)?;b.reserve(128)?;
                        if !unmatched.insert((role,digest_pin(&admitted["sha256"])?)){
                            return Err("E_EVIDENCE: exact original geometry capture reused by measured rig replay".into());
                        }
                    }
                }
                for capture in captures{
                    b.charge(36,c)?;
                    if !unmatched.remove(&(key(&capture["partition"])?,digest_pin(&capture["resourcePin"]["sha256"])?)){
                        return Err("E_EVIDENCE: original rig rest replay does not belong to the authorized observed geometry cohort".into());
                    }
                }
                if !unmatched.is_empty(){return Err("E_EVIDENCE: original open rig rest replay omitted an admitted original".into());}
                let positions=array(&representation["vertices"])?;let source_faces=array(&representation["triangles"])?;
                let normals=array(&representation["normals"])?;
                if normals.len()!=positions.len(){return Err("E_BINDING: open rig needs every exact observed rest normal".into());}
                b.reserve(u64::try_from(positions.len())?.checked_add(u64::try_from(source_faces.len())?)
                    .and_then(|n|n.checked_mul(64)).ok_or("E_LIMIT: observed Character rig rest topology replay")?)?;
                let points=positions.iter().map(|v|{b.charge(24,c)?;tuple::<3>(v)}).collect::<Result<Vec<_>>>()?;
                for v in normals{b.charge(24,c)?;let n=tuple::<3>(v)?;if n.iter().all(|x|*x==0.){
                    return Err("E_BINDING: actual open rig rest normal".into());
                }}
                let faces=source_faces.iter().map(|v|->Result<[usize;3]>{
                    b.charge(32,c)?;
                    let row=array(v)?;
                    if row.len()!=3{return Err("E_BINDING: actual observed rig rest face".into());}
                    let f=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                    if f.iter().any(|&i|i>=points.len()){return Err("E_BINDING: actual observed rig rest vertex".into());}
                    Ok(f)
                }).collect::<Result<Vec<_>>>()?;
                let exact=crate::owned_surface::inspect_measured_open_topology(&points,&faces,b,c)?;
                if ["connectedComponents","boundaryLoops","genusSum"].iter().zip(exact).any(|(key,extent)|topology[*key]!=json!(extent)){
                    return Err("E_EVIDENCE: independently observed open rig rest topology diverged".into());
                }
                crate::owned_poisson::observe_reopened_open_depth(&rows[0],&points,&faces,b,c)
            })?
        }else{Value::Null};
        b.reserve(crate::native_program::value_bytes(&sweep,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let mut output=body_rig::bind(&body,request,policy,&membership,&occupied,b,c)?;
        b.reserve(2048)?;
        output["geometrySource"]=candidate["source"].clone();
        output["scope"]=scope.clone();
        output["bodySurface"]=json!(if open{"retained-independently-verified-open-metric-surface"}
            else{"retained-independently-verified-metric-surface"});
        output["geometryMutated"]=json!(false);
        if open{
            b.reserve(u64::try_from(occupied.len())?.checked_mul(384).ok_or("E_LIMIT: portable original Character coverage disjointness")?)?;
            output["originalOpenGeometryCapturePins"]=json!(occupied);
        }
        if open&&output["state"]=="exact-body-rig-bound-to-independently-measured-alternate-poses"{
            let target=positive(&candidate["targetEdgeLengthMetres"])?;
            let positions=array(&representation["vertices"])?.len();
            let faces=array(&representation["triangles"])?.len();
            let cap=b.max_bytes.saturating_sub(b.live_bytes);
            b.reserve(crate::native_program::value_bytes(open_witness,cap,0)?
                .checked_add(crate::native_program::value_bytes(&sweep,cap,0)?)
                .and_then(|n|n.checked_add(u64::try_from(positions).ok()?.checked_mul(360)?))
                .and_then(|n|n.checked_add(u64::try_from(faces).ok()?.checked_mul(176)?))
                .ok_or("E_LIMIT: observed rig source depth, normal and topology lanes")?)?;
            let native=&mut output["nativeRiggedBody"];
            native["components"][0]["normals"]=representation["normals"].clone();
            native["components"][0]["uv"]=json!(vec![[0.;2];positions]);
            native["components"][0]["topologyVertices"]=json!((0..positions).collect::<Vec<_>>());
            native["components"][0]["faceLabels"]=json!(vec!["independently-observed-rigged-surface";faces]);
            native["components"][0]["faceMaterials"]=json!(vec![0;faces]);
            native["components"][0]["material"]=json!(0);
            native["materials"]=json!([{"id":"k01-unobserved-appearance-diagnostic-only","baseColor":[0.5,0.5,0.5,1.],
                "roughness":1.,"metallic":0.}]);
            native["surfaceConstruction"]=json!({"components":[{"component":component,"connectedComponents":topology["connectedComponents"],
                "boundaryLoops":topology["boundaryLoops"],"genusSum":topology["genusSum"],"targetEdgeLength":target,
                "faceLabels":native["components"][0]["faceLabels"],"protectedVertices":[],"featureEdges":[],"uvMode":"recover"}]});
            native["originalOpenDepthEvidence"]=open_witness.clone();
            native["retainedGeometryCoverage"]=json!({"observedOpenPatchOnly":true,"wholeCharacterCoverageCertified":false,
                "omittedGeometryState":"not-constructed"});
            output["actualIndependentRestDepthReplay"]=sweep;
        }
        Ok(output)
    })?;
    let retained=crate::native_program::value_bytes(&fitted,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;
    Ok(fitted)
}


fn key(value:&Value)->Result<&str>{
    value.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_EVIDENCE: exact paired-state Character evidence identity".into())
}
fn size(value:&Value)->Result<usize>{let n=count(value)?;if n==0{Err("E_LIMIT: actual positive paired-state bound".into())}else{Ok(n)}}
fn add<'a>(pins:&mut BTreeSet<&'a str>,value:&'a str,b:&mut Budget)->Result<()>{
    if !pins.contains(value){b.reserve(128)?;pins.insert(value);}Ok(())
}
fn lineage<'a>(row:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for capture in row["captureLineage"].as_array().filter(|v|(1..=64).contains(&v.len()))
        .ok_or("E_EVIDENCE: actual bounded independent acquisition lineage")?{
        b.charge(32,c)?;add(pins,key(capture)?,b)?;
    }
    Ok(())
}
fn source_pins<'a>(row:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    add(pins,key(&row["evidenceRoot"])?,b)?;lineage(row,pins,b,c)?;
    if !row["sourceWork"].is_null(){add(pins,key(&row["sourceWork"])?,b)?;}
    if !row["sourceGroup"].is_null(){add(pins,key(&row["sourceGroup"])?,b)?;}
    if !row["sourceMediaSha256"].is_null(){add(pins,digest_pin(&row["sourceMediaSha256"])?,b)?;}
    if let Some(calibration)=row.get("cameraCalibrationSources"){
        for original in array(calibration)?{
            b.charge(64,c)?;
            add(pins,key(&original["evidenceRoot"])?,b)?;
            add(pins,digest_pin(&original["worldOriginalSha256"])?,b)?;
            if let Some(work)=original.get("worldSourceWork").filter(|row|!row.is_null()){
                add(pins,key(work)?,b)?;
            }
            if let Some(lines)=original.get("worldCaptureLineage"){
                for id in array(lines)?{b.charge(32,c)?;add(pins,key(id)?,b)?;}
            }
        }
    }
    for member in ["nativeMask","nativeDepth"]{
        if !row[member].is_null(){
            add(pins,key(&row[member]["sourceRoot"])?,b)?;add(pins,digest_pin(&row[member]["sha256"])?,b)?;
        }
    }
    Ok(())
}
fn pair_limit(policy:&Value)->Result<usize>{
    let Some(limit)=policy.get("maximumPairCaptures")else{return Ok(16);};
    let limit=size(limit)?;
    if limit<2||limit>size(&policy["maximumAggregateEncodedBytes"])?/2||u32::try_from(limit).is_err(){
        return Err("E_LIMIT: signed paired original roster exceeds its actual two-stream aggregate admission".into());
    }
    Ok(limit)
}
struct Settings{
    floor:usize,min_fit:usize,min_check:usize,cells:usize,band:usize,
    shell_error:f64,interval_width:f64,same:f64,differ:f64,max_pixel_error:f64,complementary_pairs:bool,partial_subfacets:Option<usize>,
}
impl Settings{
    fn read(policy:&Value)->Result<Self>{
        let s=Self{floor:size(&policy["minimumSamplesPerCell"])?,min_fit:size(&policy["minimumFitPairs"])?,
            min_check:size(&policy["minimumHeldoutPairs"])?,cells:size(&policy["coverageSubdivisions"])?,
            band:size(&policy["maximumRowsPerTraceBand"])?,shell_error:positive(&policy["maximumShellDepthMismatchMetres"])?,interval_width:positive(&policy["maximumFirstHitDepthIntervalMetres"])?,
            same:positive(&policy["maximumSameSurfaceSeparationMetres"])?,differ:positive(&policy["minimumEquipmentDepthDifferenceMetres"])?,
            max_pixel_error:positive(&policy["maximumPixelLocalizationError"])?,
            complementary_pairs:match policy.get("allowComplementaryIndependentPairCoverage"){
                None=>false,Some(v)=>v.as_bool().ok_or("E_TYPE: signed complementary body and equipment coverage")?
            },partial_subfacets:policy.get("maximumMixedFacetSubcells").map(size).transpose()?};
        let limit=pair_limit(policy)?;
        let independent=s.min_fit.checked_add(s.min_check).ok_or("E_LIMIT: independently required original pair count")?;
        if !(2..=10).contains(&s.cells)||s.floor>16||independent>limit
            ||policy.get("maximumPairCaptures").is_none()&&(s.min_fit>8||s.min_check>8)||s.band>256||s.shell_error>0.05||s.interval_width>0.05
            ||s.same>0.05||s.differ>1.||s.differ<=s.same||s.max_pixel_error>0.499||
            s.partial_subfacets.is_some_and(|v|v>65_536||!s.cells.is_power_of_two()){
            return Err("E_TYPE: separate bounded calibrated body matching, equipment difference and sampling uncertainty".into());
        }
        Ok(s)
    }
}
struct Pair<'a>{
    record:&'a Value,root:&'a str,width:usize,height:usize,matrix:Matrix,radius:f64,heldout:bool,
}
impl<'a> Pair<'a>{
    fn admit(row:&'a Value,request:&Value,policy:&Value,s:&Settings,occupied:&mut BTreeSet<&'a str>,
        pixels:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let root=key(&row["evidenceRoot"])?;let pin=&policy["pairPins"][root];
        let heldout=match row["partition"].as_str(){Some("fit")=>false,Some("heldout")=>true,
            _=>return Err("E_SCOPE: signed independent fit/heldout pair role".into())};
        if row["schema"]!="asterion.character-controlled-depth-pair/1"||row["partition"]!=pin["partition"]
            ||row["frame"]!=request["frame"]||row["component"]!=request["component"]||row["component"]!=policy["component"]
            ||row["characterForm"]!=policy["characterForm"]||row["registeredPoseSha256"]!=policy["registeredPoseSha256"]
            ||row["bareConfigurationSha256"]!=policy["bareConfigurationSha256"]||row["equippedConfigurationSha256"]!=policy["equippedConfigurationSha256"]
            ||row["elementIdentity"]!=policy["existingEquipment"]["elementIdentity"]
            ||row["controlledChange"]!="single-removable-element-other-surface-state-held"
            ||row["bareScene"]!="body-only-reference"
            ||row["depthSupport"]!="outward-first-hit-over-registered-pixel-localization"
            ||row["pixelConvention"]!="top-left-pixel-cell"||row["units"]!="m"{
            return Err("E_SCOPE: exact signed Character in body-only and one-element configurations, same registered pose, paired camera and bounded depth support".into());
        }
        let calibration=digest_pin(&row["cameraCalibrationSha256"])?;
        let mut pair_pins=BTreeSet::new();
        add(&mut pair_pins,key(&row["sourceWork"])?,b)?;
        source_pins(row,&mut pair_pins,b,c)?;
        let mut member_identities=BTreeSet::new();
        let mut member_pins=BTreeSet::new();
        for (role,configuration) in [("bare","bareConfigurationSha256"),("equipped","equippedConfigurationSha256")]{
            let view=&row[role];let depth=&view["nativeDepth"];
            if view["schema"]!="asterion.character-controlled-depth-member/1"||view["configurationSha256"]!=policy[configuration]
                ||view["frame"]!=row["frame"]||view["component"]!=row["component"]||view["extent"]!=row["extent"]
                ||view["camera"]!=row["camera"]||view["cameraCalibrationSha256"]!=calibration
                ||view["registeredPoseSha256"]!=row["registeredPoseSha256"]||view["characterForm"]!=row["characterForm"]
                ||view["evidenceRoot"]!=pin[role]["captureRoot"]||depth["captureRoot"]!=pin[role]["captureRoot"]{
                return Err("E_SCOPE: unchanged world pose and same exact calibrated camera in each original controlled pair".into());
            }
            for field in ["sourceRoot","encodedBytes","sha256"]{
                b.charge(32,c)?;
                if depth[field]!=pin[role][field]{return Err("E_EVIDENCE: exact distinct original member depth source pins".into());}
            }
            for identifier in [key(&view["evidenceRoot"])?,key(&depth["sourceRoot"])?,digest_pin(&depth["sha256"])?]{
                b.reserve(128)?;
                if identifier==root||!member_identities.insert(identifier){
                    return Err("E_EVIDENCE: distinct actually observed bare and equipped capture/original identities".into());
                }
            }
            // Members can share this controlled study's session lineage.
            // Their union is excluded from all other fit/check/hull studies.
            source_pins(view,&mut member_pins,b,c)?;
        }
        pair_pins.extend(member_pins);
        if pair_pins.iter().any(|key|occupied.contains(key)){
            return Err("E_EVIDENCE: hull construction and independent paired fit/check must not reuse acquisition lineages or original bytes".into());
        }
        occupied.extend(pair_pins);
        let dims=values(&row["extent"],2)?;let width=size(&dims[0])?;let height=size(&dims[1])?;
        let area=width.checked_mul(height).ok_or("E_LIMIT: paired depth raster extent")?;
        if area>size(&policy["maximumPixelsPerPair"])?||width>1usize<<30||height>1usize<<30{
            return Err("E_LIMIT: actual paired depth raster extent exceeds grant".into());
        }
        *pixels=pixels.checked_sub(area).ok_or("E_LIMIT: total actual paired raster pixels")?;
        let rows=values(&row["camera"],3)?;
        let matrix=[tuple(&rows[0])?,tuple(&rows[1])?,tuple(&rows[2])?];
        let radius=positive(&row["pixelLocalizationError"])?;
        if camera_sign(&matrix)==0||((0..3).map(|k|matrix[2][k].powi(2)).sum::<f64>()-1.).abs()>1e-8||radius>s.max_pixel_error{
            return Err("E_EVIDENCE: paired views need a nonsingular calibrated metric axial camera and bounded registration footprint".into());
        }
        Ok(Self{record:row,root,width,height,matrix,radius,heldout})
    }
}
const BODY:usize=0;
const EQUIPMENT:usize=1;
const UNKNOWN:usize=2;
const CONFLICT:usize=3;

fn observation(equipped:PointInterval,bare:Option<PointInterval>,axial:Interval,s:&Settings)->usize{
    let narrow=|r:PointInterval|Interval::exact(r[1]).sub(Interval::exact(r[0])).hi<=s.interval_width;
    if !narrow(equipped){return UNKNOWN;}
    let shell_error=Interval::exact(s.shell_error);
    let lo=Interval::exact(equipped[0]).sub(shell_error);
    let hi=Interval::exact(equipped[1]).add(shell_error);
    if axial.hi<lo.lo||axial.lo>hi.hi{return CONFLICT;}
    if axial.lo<lo.hi||axial.hi>hi.lo{return UNKNOWN;}
    let Some(bare)=bare.filter(|r|narrow(*r))else{return UNKNOWN;};
    let actual_bare=Interval::enclosing(bare[0],bare[1]);
    let delta=actual_bare.sub(Interval::enclosing(equipped[0],equipped[1]));
    let actual_shell_delta=actual_bare.sub(axial);
    if !delta.finite()||!actual_shell_delta.finite(){return UNKNOWN;}
    // Appearance of new shallower first hits is not inferred from missing
    // returns. Body is per-ray shared first-hit support under two actual
    // observations, not the complement of the nearer equipment hypothesis.
    if delta.lo>s.differ&&actual_shell_delta.lo>s.differ{EQUIPMENT}
    else if delta.lo>=-s.same&&delta.hi<=s.same&&actual_shell_delta.lo>=-s.same&&actual_shell_delta.hi<=s.same{BODY}
    else if delta.hi< -s.differ||actual_shell_delta.hi< -s.differ{CONFLICT}
    else{UNKNOWN}
}
type PointInterval=[f64;2];
struct RayWitness{
    pixel:[usize;2],barycentric:Point,localization:f64,shell:PointInterval,equipped:PointInterval,bare:PointInterval,
}
impl RayWitness{
    fn json(&self)->Value{json!({"pixel":self.pixel,"barycentric":self.barycentric,"barycentricLocalizationL1":self.localization,
        "equippedHullAxialMetres":self.shell,"pairedEquippedAxialMetres":self.equipped,"pairedBareAxialMetres":self.bare})}
}
struct Votes{
    counts:[usize;4],seen_cells:[usize;2],cells:Vec<[usize;2]>,example:[Option<RayWitness>;2],
    possible_cells:Option<Vec<[bool;2]>>,unlocalized:[bool;2],
    // A definite negative paired ray vetoes only the independently enclosed
    // source cells it can meet. If its location cannot be bounded, retain
    // a parent-wide contradiction rather than assume the other cells safe.
    conflict_cells:Option<Vec<bool>>,unlocalized_conflict:bool,
}
impl Votes{
    fn unobserved()->Self{Self{counts:[0;4],seen_cells:[0;2],cells:Vec::new(),example:[None,None],
        possible_cells:None,unlocalized:[false;2],conflict_cells:None,unlocalized_conflict:false}}
    #[cfg(test)]
    fn new(total:usize,track_partial:bool)->Self{
        let mut vote=Self::unobserved();
        vote.cells=vec![[0;2];2*total];
        vote.possible_cells=track_partial.then(||vec![[false;2];2*total]);
        vote.conflict_cells=track_partial.then(||vec![false;2*total]);vote
    }
    fn count(&self,cell:usize,role:usize)->usize{self.cells.get(cell).map_or(0,|v|v[role])}
    fn admit_cells(&mut self,total:usize,track_partial:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if !self.cells.is_empty(){return Ok(());}
        let extent=total.checked_mul(2).ok_or("E_LIMIT: localized paired evidence chart")?;
        let width=std::mem::size_of::<[usize;2]>()+if track_partial{
            std::mem::size_of::<[bool;2]>()+std::mem::size_of::<bool>()
        }else{0};
        b.reserve(u64::try_from(extent.checked_mul(width).ok_or("E_LIMIT: localized paired evidence chart")?)?)?;
        b.charge(u64::try_from(extent)?,c)?;
        self.cells.try_reserve_exact(extent)?;
        self.cells.resize(extent,[0;2]);
        if track_partial{
            let mut possible=Vec::new();possible.try_reserve_exact(extent)?;possible.resize(extent,[false;2]);
            self.possible_cells=Some(possible);
            let mut negative=Vec::new();negative.try_reserve_exact(extent)?;negative.resize(extent,false);
            self.conflict_cells=Some(negative);
        }
        Ok(())
    }
}
#[derive(Clone,Copy)]
struct BareRay{source_face:usize,source_subcell:Option<usize>,bare:PointInterval}
type BareRays=BTreeMap<usize,BareRay>;
struct Comparison{receipt:Value,bare_rays:BareRays}
#[derive(Default)]
struct FaceDecision{
    observed:[bool;2],contradicted:bool,unlocalized_conflict:bool,fit:[usize;2],heldout:[usize;2],
    // One count per actual triangular subdivision and source partition.
    // The class need not be duplicated here: any pair observing both
    // classes anywhere on a facet prevents publication of that facet.
    every_cell:Option<Vec<[u32;2]>>,
    partial:Option<Vec<subfacets::CellWitness>>,
    // Keep legacy small captures compact; exact larger source ordinals
    // are metered sparsely only for subfacets actually qualified by them.
    partial_extra:BTreeMap<(usize,usize,usize),BTreeSet<usize>>,
}
fn all_subcells(n:usize)->impl Iterator<Item=usize>{
    (0..n).flat_map(move |i|(0..(n-i)).flat_map(move |j|{
        let k=2*(i*n+j);
        [Some(k),(i+j+1<n).then_some(k+1)].into_iter().flatten()
    }))
}
impl FaceDecision{
    fn row_bytes(&self)->Result<u64>{
        let partition=self.every_cell.as_ref().map_or(0,Vec::capacity);
        let partial=self.partial.as_ref().map_or(0,Vec::capacity);
        u64::try_from(partition.checked_mul(std::mem::size_of::<[u32;2]>())
            .and_then(|v|v.checked_add(partial.checked_mul(std::mem::size_of::<subfacets::CellWitness>())?))
            .ok_or("E_LIMIT: actual retained Character evidence rows")?).map_err(Into::into)
    }
    fn admit_observed_rows(&mut self,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        let extent=s.cells*s.cells*2;
        let before=self.row_bytes()?;
        if s.complementary_pairs&&self.every_cell.is_none(){
            b.charge(u64::try_from(extent)?,c)?;
            b.reserve(u64::try_from(extent*std::mem::size_of::<[u32;2]>())?)?;
            self.every_cell=Some(vec![[0;2];extent]);
        }
        if s.partial_subfacets.is_some()&&self.partial.is_none(){
            b.charge(u64::try_from(extent)?,c)?;
            b.reserve(u64::try_from(extent*std::mem::size_of::<subfacets::CellWitness>())?)?;
            self.partial=Some(vec![subfacets::CellWitness::default();extent]);
        }
        self.row_bytes()?.checked_sub(before).ok_or_else(||"E_INVARIANT: Character evidence row admission shrank".into())
    }
    fn accumulate(&mut self,vote:&Votes,s:&Settings,heldout:bool,source_index:usize,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        let mut new_sources=0u64;
        self.contradicted|=vote.counts[CONFLICT]>0;
        if vote.counts[CONFLICT]>0{
            // The whole parent stays contradicted regardless of localization.
            // A negative observation without a covered-cell witness can
            // never authorize a partial region.
            self.unlocalized_conflict|=vote.unlocalized_conflict||
                vote.conflict_cells.as_ref().is_none_or(|cells|!cells.iter().any(|&v|v));
        }
        if vote.counts[BODY]==0&&vote.counts[EQUIPMENT]==0&&vote.counts[CONFLICT]==0{return Ok(0);}
        for k in [BODY,EQUIPMENT]{
            self.observed[k]|=vote.counts[k]>0;
            if vote.seen_cells[k]==s.cells*s.cells{
                if heldout{self.heldout[k]+=1;}else{self.fit[k]+=1;}
            }
        }
        if let Some(ledger)=&mut self.every_cell{
            for cell in all_subcells(s.cells){
                b.charge(12,c)?;
                if vote.count(cell,BODY)>=s.floor||vote.count(cell,EQUIPMENT)>=s.floor{
                    let count=&mut ledger[cell][usize::from(heldout)];
                    *count=count.checked_add(1).ok_or("E_LIMIT: exact controlled pair counts per native cell")?;
                }
            }
        }
        if let Some(ledger)=&mut self.partial{
            let inline=u32::try_from(source_index).ok().and_then(|i|1u16.checked_shl(i));
            for cell in all_subcells(s.cells){
                b.charge(32,c)?;
                ledger[cell].contradicted|=vote.conflict_cells.as_ref().is_some_and(|p|p[cell]);
                for role in [BODY,EQUIPMENT]{
                    let seen=vote.count(cell,role);
                    if seen!=0||vote.unlocalized[role]||vote.possible_cells.as_ref().is_some_and(|p|p[cell][role]){
                        ledger[cell].observed[role]=true;
                    }
                    if seen>=s.floor{
                        let partition=usize::from(heldout);
                        if let Some(source)=inline{ledger[cell].qualified[role][partition]|=source;}
                        else{
                            let key=(cell,role,partition);
                            b.charge(48,c)?;
                            if !self.partial_extra.contains_key(&key){
                                b.reserve(160)?;new_sources=new_sources.checked_add(160).ok_or("E_LIMIT: extra signed child provenance keys")?;
                            }
                            let linked=self.partial_extra.entry(key).or_default();
                            if !linked.contains(&source_index){
                                b.reserve(64)?;new_sources=new_sources.checked_add(64).ok_or("E_LIMIT: extra signed child provenance rows")?;
                                linked.insert(source_index);
                            }
                        }
                    }
                }
            }
        }
        Ok(new_sources)
    }
    fn restricted_counts(&self,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<[u32;2]>>{
        let Some(ledger)=&self.every_cell else{return Ok(s.complementary_pairs.then_some([0;2]));};
        let mut floor=[u32::MAX;2];
        for cell in all_subcells(s.cells){
            b.charge(8,c)?;
            for k in 0..2{floor[k]=floor[k].min(ledger[cell][k]);}
        }
        Ok(Some(floor))
    }
}
fn compare(pair:&Pair<'_>,vertices:&[Point],triangles:&[[usize;3]],near:f64,s:&Settings,decision:&mut [FaceDecision],
    bytes:&mut usize,retain_bare:Option<usize>,source_index:usize,b:&mut Budget,c:&AtomicBool)->Result<Comparison>{
    let mut retained_rows=0u64;
    let result=b.with_live_scope(|b|->Result<Comparison>{
        b.reserve(u64::try_from(vertices.len())?.checked_mul(96).ok_or("E_LIMIT: actual equipped native-shell projection")?)?;
        let mut points=Vec::new();points.try_reserve_exact(vertices.len())?;
        for &vertex in vertices{
            b.charge(96,c)?;
            let Some(point)=project(&pair.matrix,vertex,near)else{
                return Ok(Comparison{receipt:json!({"root":pair.root,"state":"unresolved-shell-outside-paired-metric-camera"}),
                    bare_rays:BTreeMap::new()});
            };
            points.push(point);
        }
        let bare=depth::acquire(&pair.record["bare"],&json!({"maximumEncodedBytesPerDepth":64<<20}),pair.width,pair.height,bytes,b,c)?;
        let equipped=depth::acquire(&pair.record["equipped"],&json!({"maximumEncodedBytesPerDepth":64<<20}),pair.width,pair.height,bytes,b,c)?;
        let mut votes=BTreeMap::<usize,Votes>::new();
        let mut bare_rays=BTreeMap::new();
        let cells=s.cells*s.cells;
        let sample_bytes=u64::try_from(std::mem::size_of::<Pixel<'_>>())?;
        // Rasterize the same whole native shell in bounded row bands. Both
        // decoded exact depth fields remain resident, but ray candidates and
        // competing intersections cannot retain an image-sized work buffer.
        for start in (0..pair.height).step_by(s.band){
            let end=(start+s.band).min(pair.height);
            let band_cells=pair.width.checked_mul(end-start).ok_or("E_LIMIT: actual paired ray band cells")?;
            let band_workspace=u64::try_from(band_cells)?.checked_mul(sample_bytes)
                .and_then(|v|v.checked_add(u64::try_from(end-start).ok()?.checked_mul(384)?))
                .ok_or("E_LIMIT: actual bounded paired depth ray-band workspace")?;
            b.reserve(band_workspace)?;
            let mut rows=BTreeMap::new();
            for y in start..end{
                b.charge(u64::try_from(pair.width)?.checked_mul(12+equipped.raster.interval_work()).ok_or("E_LIMIT: actual equipment-depth comparison row")?,c)?;
                let mut selected=Vec::new();selected.try_reserve_exact(pair.width)?;
                for x in 0..pair.width{
                    if let Some(depth)=equipped.raster.interval(y*pair.width+x){
                        selected.push(Pixel{x,depth,rgb:None,semantic:None,nearest:None,other_lower:f64::INFINITY});
                    }
                }
                if !selected.is_empty(){rows.insert(y,selected);}
            }
            trace_with_uncertainty(&points,triangles,camera_sign(&pair.matrix),&mut rows,pair.width,pair.height,pair.radius,b,c)?;
            for (&y,row) in &rows{for ray in row{
                b.charge(48,c)?;
                let Some(hit)=ray.nearest else{continue;};
                if !hit.outward||hit.axial.hi>=ray.other_lower{continue;}
                b.charge(bare.raster.interval_work(),c)?;
                let bare_interval=bare.raster.interval(y*pair.width+ray.x);
                let hypothesis=observation(ray.depth,bare_interval,hit.axial,s);
                // Keep the original material-cell locator with each positive
                // paired ray. Only a strictly localized cell can later
                // authorize bare reconstruction behind a partial element.
                let localized=if hypothesis==BODY||hypothesis==EQUIPMENT||
                    hypothesis==CONFLICT&&s.partial_subfacets.is_some(){barycentric_localization(hit)}else{None};
                let source_subcell=localized.and_then(|(weights,uncertainty)|coverage_cell(weights,uncertainty,s.cells));
                if let Some(maximum)=retain_bare.filter(|_|hypothesis==EQUIPMENT){
                    if bare_rays.len()>=maximum{return Err("E_LIMIT: actual retained bare-body original witness rays".into());}
                    b.reserve(144)?;
                    bare_rays.insert(y*pair.width+ray.x,BareRay{source_face:hit.face,source_subcell,bare:bare_interval
                        .ok_or("E_INVARIANT: distinct measured bare counterpart first hit")?});
                }
                if !votes.contains_key(&hit.face){b.reserve(512)?;}
                let vote=votes.entry(hit.face).or_insert_with(Votes::unobserved);
                vote.counts[hypothesis]+=1;
                if hypothesis==CONFLICT&&s.partial_subfacets.is_some(){
                    // A localized definite contradiction is not evidence for
                    // the opposite class. Preserve the observed negative
                    // footprint independently of all positive memberships.
                    vote.admit_cells(cells,true,b,c)?;
                    if let Some((weights,localization))=localized{
                        let negative=vote.conflict_cells.as_mut().ok_or("E_INVARIANT: measured negative subcell ledger")?;
                        if let Some(cell)=source_subcell{negative[cell]=true;}
                        else if !subfacets::guard_possible_conflict_cells(weights,localization,s.cells,negative,b,c)?{
                            vote.unlocalized_conflict=true;
                        }
                    }else{vote.unlocalized_conflict=true;}
                    continue;
                }
                if hypothesis==BODY||hypothesis==EQUIPMENT{
                    let Some((weights,localization))=localized else{vote.unlocalized[hypothesis]=true;continue;};
                    vote.admit_cells(cells,s.partial_subfacets.is_some(),b,c)?;
                    if let Some(cell)=source_subcell{
                        if vote.cells[cell][hypothesis]<s.floor{
                            vote.cells[cell][hypothesis]+=1;
                            if vote.cells[cell][hypothesis]==s.floor{vote.seen_cells[hypothesis]+=1;}
                        }
                    }else if let Some(possible)=&mut vote.possible_cells{
                        if !subfacets::guard_possible_opposite_cells(weights,localization,s.cells,hypothesis,possible,b,c)?{
                            vote.unlocalized[hypothesis]=true;
                        }
                    }
                    if vote.example[hypothesis].is_none(){
                        vote.example[hypothesis]=Some(RayWitness{pixel:[ray.x,y],barycentric:weights,localization,
                            shell:[hit.axial.lo,hit.axial.hi],equipped:ray.depth,bare:bare_interval
                                .ok_or("E_INVARIANT: the body/equipment witness always includes an observed bare first hit")?});
                    }
                }
            }}
            drop(rows);b.release(band_workspace);
        }
        let mut receipts=Vec::new();
        for (face,vote) in votes{
            b.charge(48,c)?;b.reserve(4096)?;
            let out=decision.get_mut(face).ok_or("E_INTEGRITY: actual paired-state face incidence")?;
            if vote.counts[BODY]!=0||vote.counts[EQUIPMENT]!=0||
                (vote.counts[CONFLICT]!=0&&s.partial_subfacets.is_some()){
                // Absent rays never authorize either hypothesis. Negative
                // footprints must survive even a capture with no positive
                // rays, so a later fit or heldout cannot erase them.
                retained_rows=retained_rows.checked_add(out.admit_observed_rows(s,b,c)?)
                    .ok_or("E_LIMIT: actual persistent membership rows")?;
            }
            retained_rows=retained_rows.checked_add(out.accumulate(&vote,s,pair.heldout,source_index,b,c)?)
                .ok_or("E_LIMIT: actual signed mixed-facet source retention")?;
            let covered_cells=if s.complementary_pairs&&vote.cells.is_empty(){
                Some([Vec::<usize>::new(),Vec::new()])
            }else if s.complementary_pairs{
                b.charge(u64::try_from(cells)?.checked_mul(16).ok_or("E_LIMIT: effective per-pair coverage work")?,c)?;
                b.reserve(u64::try_from(cells)?.checked_mul(128).ok_or("E_LIMIT: retained exact per-pair covered cells")?)?;
                Some([BODY,EQUIPMENT].map(|k|all_subcells(s.cells).filter(|&cell|vote.count(cell,k)>=s.floor).collect::<Vec<_>>()))
            }else{None};
            let negative_cells=if let Some(negative)=&vote.conflict_cells{
                b.charge(u64::try_from(cells)?.checked_mul(8).ok_or("E_LIMIT: contradictory subcell source receipt work")?,c)?;
                b.reserve(u64::try_from(cells)?.checked_mul(64).ok_or("E_LIMIT: retained contradictory subcell source receipt")?)?;
                Some(all_subcells(s.cells).filter(|&cell|negative[cell]).collect::<Vec<_>>())
            }else{None};
            receipts.push(json!({"sourceFace":face,"sharedBodyRays":vote.counts[BODY],"equippedNearerThanBareRays":vote.counts[EQUIPMENT],
                "unknownRays":vote.counts[UNKNOWN],"contradictoryRays":vote.counts[CONFLICT],
                "bodyFullyCoveredCells":vote.seen_cells[BODY],"equipmentFullyCoveredCells":vote.seen_cells[EQUIPMENT],
                "sourceVerifiedBodyAndEquipmentSubcellIndices":covered_cells,
                "sourceContradictorySubcellIndices":negative_cells,
                "unlocalizedContradictoryRay":vote.counts[CONFLICT]>0&&
                    (vote.unlocalized_conflict||vote.conflict_cells.as_ref().is_none_or(|rows|!rows.iter().any(|&v|v))),
                "firstBodyWitness":vote.example[BODY].as_ref().map(RayWitness::json),
                "firstSeparableEquipmentWitness":vote.example[EQUIPMENT].as_ref().map(RayWitness::json)}));
        }
        let mut result=json!({"root":pair.root,"state":"actual-first-hit-pairs-compared","partition":pair.record["partition"],
            "pixelLocalizationError":pair.radius,"exactSignedPairPin":pair.record["signedPairPin"],
            "sameCameraCalibrationSha256":pair.record["cameraCalibrationSha256"],
            "bareOriginal":bare.receipt,"equippedOriginal":equipped.receipt});
        result["faces"]=Value::Array(receipts);Ok(Comparison{receipt:result,bare_rays})
    })?;
    let retained=crate::native_program::value_bytes(&result.receipt,b.max_bytes.saturating_sub(b.live_bytes),0)?
        .checked_add(u64::try_from(result.bare_rays.len())?.checked_mul(144).ok_or("E_LIMIT: retained measured bare ray workspace")?)
        .ok_or("E_LIMIT: retained paired source receipt and measured bare rays")?;
    b.reserve(retained.checked_add(retained_rows).ok_or("E_LIMIT: retained original comparison and membership votes")?)?;
    Ok(result)
}

fn classification(vote:&FaceDecision,s:&Settings,complementary:Option<[u32;2]>)->(Option<usize>,&'static str){
    if vote.contradicted{return (None,"unresolved-contradicts-equipped-shell-or-configuration");}
    if vote.observed[BODY]&&vote.observed[EQUIPMENT]{return (None,"unresolved-mixed-body-equipment-facet");}
    for k in [BODY,EQUIPMENT]{
        if vote.fit[k]>=s.min_fit&&vote.heldout[k]>=s.min_check{
            return (Some(k),if k==BODY{"heldout-supported-shared-body-surface"}else{"heldout-supported-separable-equipped-surface"});
        }
    }
    if complementary.is_some_and(|cell|cell[0]as usize>=s.min_fit&&cell[1]as usize>=s.min_check){
        if vote.observed[BODY]{return (Some(BODY),"heldout-supported-complementary-body-subcells");}
        if vote.observed[EQUIPMENT]{return (Some(EQUIPMENT),"heldout-supported-complementary-equipment-subcells");}
    }
    (None,"unresolved-insufficient-independent-paired-spatial-coverage")
}
fn extract_regions(labels:&[Option<usize>],vertices:&[Point],triangles:&[[usize;3]],policy:&Value,frame:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(u64::try_from(triangles.len())?.checked_mul(1280).ok_or("E_LIMIT: independent equipment/body native topology")?)?;
    let mut edges=BTreeMap::<[usize;2],(usize,Option<usize>)>::new();
    let mut neighbors=vec![[None;3];triangles.len()];
    for (face,&tri) in triangles.iter().enumerate(){
        for e in 0..3{
            b.charge(64,c)?;
            let mut edge=[tri[e],tri[(e+1)%3]];edge.sort_unstable();
            if let Some((peer,second))=edges.get_mut(&edge){
                if second.replace(face).is_some(){return Err("E_INTEGRITY: nonmanifold source shell partition".into());}
                let incidence=triangles[*peer];
                let k=(0..3).find(|i|{let mut segment=[incidence[*i],incidence[(*i+1)%3]];segment.sort_unstable();segment==edge})
                    .ok_or("E_INTEGRITY: source shell shared edge membership")?;
                neighbors[face][e]=Some(*peer);neighbors[*peer][k]=Some(face);
            }else{edges.insert(edge,(face,None));}
        }
    }
    let mut seen=vec![false;triangles.len()];
    let mut regions=Vec::new();let max=size(&policy["maximumRegions"])?;
    for (seed,&label) in labels.iter().enumerate(){
        b.charge(16,c)?;
        let Some(label)=label else{continue;};
        if seen[seed]{continue;}
        if regions.len()>=max{return Err("E_LIMIT: actual independently separable Character region count".into());}
        let mut active=vec![seed];let mut domain=Vec::new();seen[seed]=true;
        while let Some(face)=active.pop(){
            b.charge(32,c)?;domain.push(face);
            for &mate in neighbors[face].iter().flatten(){
                if !seen[mate]&&labels[mate]==Some(label){seen[mate]=true;active.push(mate);}
            }
        }
        let len=u64::try_from(domain.len())?;
        b.charge(len.checked_mul(u64::from(u64::BITS-len.leading_zeros())+1).ok_or("E_LIMIT: native region ordering")?,c)?;
        domain.sort_unstable();
        let mut positions=Vec::new();let mut faces=Vec::new();let mut source_vertices=Vec::new();let mut local=BTreeMap::new();
        let mut boundary_uses=Vec::new();
        for &face in &domain{
            let mut translated=[0;3];
            for (k,&vertex) in triangles[face].iter().enumerate(){
                b.charge(48,c)?;
                let id=*local.entry(vertex).or_insert_with(||{
                    let ordinal=positions.len();positions.push(vertices[vertex]);source_vertices.push(vertex);ordinal
                });
                translated[k]=id;
            }
            for (e,mate) in neighbors[face].iter().enumerate(){
                if mate.is_none_or(|m|labels[m]!=Some(label)){
                    boundary_uses.push(json!({"localEdge":[translated[e],translated[(e+1)%3]],
                        "sourceFace":face,"adjacentSourceFace":mate}));
                }
            }
            faces.push(translated);
        }
        let equipment=if label==EQUIPMENT{policy["existingEquipment"].get("elementIdentity").cloned().unwrap_or(Value::Null)}else{Value::Null};
        let mut native=json!({"frame":frame,"units":"m","vertices":positions,"triangles":faces,"sourceFaces":domain});
        let operative_isolation=if let Some(owner)=equipment.as_str(){
            // The evidence classifier, not the caller, created this exact
            // candidate incidence. Reopen it through the ordinary native
            // isolated-element contract without adopting it as canonical.
            b.reserve(u64::try_from(faces.len())?.checked_mul(u64::try_from(owner.len())?.checked_add(192)
                .ok_or("E_LIMIT: qualified candidate face ownership")?).ok_or("E_LIMIT: qualified candidate face ownership")?)?;
            native["faceOwnership"]=json!(vec![vec![owner];faces.len()]);
            let reopened=crate::owned_element::isolate(&native,&equipment,b,c)?;
            if reopened["vertices"]!=native["vertices"]||reopened["triangles"]!=native["triangles"]
                ||reopened["sourceFaces"]!=native["sourceFaces"]||reopened["faceOwnership"]!=native["faceOwnership"]{
                return Err("E_INTEGRITY: independent element re-opening changed the actual observed candidate domain".into());
            }
            native=reopened;true
        }else{false};
        native["schema"]=json!("asterion.character-paired-region-native-surface/1");
        let mut region=json!({"regionSeedSourceFace":seed,"hypothesis":if label==BODY{"body"}else{"separable-equipment"},
            "existingEquipmentIdentity":equipment,"sourceVertexIndices":source_vertices,"sourceFaceIndices":domain,
            "exactNativeElementIsolationReopened":operative_isolation,
            "surfaceBoundary":boundary_uses,"newBoundaryCaps":false,"actualRigOrMaterialsAcquired":false,"canonicalMutation":false});
        region["native"]=native;regions.push(region);
    }
    Ok(Value::Array(regions))
}

/// The body or equipped state can be a scoped measured patch rather than
/// a guessed solid. In that case independently trace its separate measured
/// depth/free-space against the actual native vertices, before any pairing.
fn metric_element_surface(candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let scope=&candidate["scope"];let mesh=&candidate["representation"];
    if mesh["frame"]!=scope["frame"]||mesh["units"]!="m"{
        return Err("E_SCOPE: metric element capture requires actual registered world geometry".into());
    }
    let topology=&mesh["topology"];
    let proof=&candidate["diagnostics"]["surface"];
    if candidate["state"]=="supported-inferred-metric-surface"{
        if topology["boundaryLoops"]!=0||proof["closedVertexLinkTopology"]!=true||
            proof["independentOriginalFirstHitDepth"]["verifiedHits"].as_u64().unwrap_or(0)==0{
            return Err("E_EVIDENCE: exact independently observed metric solid reference".into());
        }
        return Ok(false);
    }
    let witness=&candidate["diagnostics"]["openDepthEvidence"];
    if candidate["state"]!="independently-observed-open-metric-surface"||topology["closedVertexLinkTopology"]!=false||
        proof["eachTriangleIndependentlyObserved"]!=true||candidate["diagnostics"]["wholeCharacterCoverageCertified"]!=false||
        candidate["diagnostics"]["unobservedGeometryState"]!="not-constructed"||
        mesh["reconstructionEvidence"]["schema"]!="asterion.open-depth-sheet-kept-observations/1"||
        witness["schema"]!="asterion.open-depth-export-evidence/1"||array(&witness["components"])?.len()!=1||
        witness["components"][0]["component"]!=scope["component"]{
        return Err("E_EVIDENCE: measured partial element input must be actual qualified open geometry and not claim unknown anatomy".into());
    }
    b.with_live_scope(|b|{
        let capture=&witness["components"][0];
        let mut original=BTreeSet::new();
        for row in array(&candidate["diagnostics"]["sources"])?{
            b.charge(32,c)?;b.reserve(128)?;
            if row["state"]!="source-asserted-measured"||!original.insert((key(&row["partition"])?,digest_pin(&row["sha256"])?)){
                return Err("E_EVIDENCE: exact non-reused measured open element-scope capture".into());
            }
        }
        for row in array(&capture["pinnedCaptures"])?{
            b.charge(32,c)?;
            if !original.remove(&(key(&row["partition"])?,digest_pin(&row["resourcePin"]["sha256"])?)){
                return Err("E_EVIDENCE: open element surface replay does not belong to its own independently registered capture set".into());
            }
        }
        if !original.is_empty(){return Err("E_EVIDENCE: open element surface replay omitted an enrolled capture".into());}
        let vertices=array(&mesh["vertices"])?;let source=array(&mesh["triangles"])?;
        b.reserve(u64::try_from(vertices.len())?.checked_add(u64::try_from(source.len())?)
            .and_then(|n|n.checked_mul(96)).ok_or("E_LIMIT: actual open input proof geometry")?)?;
        let points=vertices.iter().map(|row|{
            b.charge(32,c)?;tuple::<3>(row)
        }).collect::<Result<Vec<_>>>()?;
        let faces=source.iter().map(|row|{
            b.charge(24,c)?;
            let side=values(row,3)?;
            let f=[count(&side[0])?,count(&side[1])?,count(&side[2])?];
            if f.iter().any(|&v|v>=points.len()){return Err("E_BINDING: exact measured native face incidence".into());}
            Ok(f)
        }).collect::<Result<Vec<_>>>()?;
        let actual=crate::owned_surface::inspect_measured_open_topology(&points,&faces,b,c)?;
        if ["connectedComponents","boundaryLoops","genusSum"].iter().zip(actual).any(|(k,n)|topology[*k]!=json!(n)){
            return Err("E_EVIDENCE: open element surface topology changed on independent reopening".into());
        }
        let receipt=crate::owned_poisson::observe_reopened_open_depth(capture,&points,&faces,b,c)?;
        if receipt["state"]!="verified-reopened-open-depth-surface"{
            return Err("E_EVIDENCE: actual independently certified open element source is unavailable".into());
        }
        Ok(true)
    })
}

/// K01 or E09 uses a separately reconstructed equipped surface and
/// independently measured controlled pairs. The bare fit binds identity,
/// frame and ancestry; geometry is classified on the actual equipped
/// surface and optional bare counterpart is acquired from the original pairs.
pub(super) fn extract_creator_equipment(bare:&Value,equipped:&Value,request:&Value,policy:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let bare_scope=&bare["scope"];let worn_scope=&equipped["scope"];
    let surface=&equipped["representation"];
    let body_mode=request["composeIndependentBody"]==true;
    let equipment_mode=request["composeIndependentEquipment"]==true;
    if bare["schema"]!="asterion.character-measured-metric-surface/1"||equipped["schema"]!=bare["schema"]
        ||bare["canonicalMutation"]!=false||equipped["canonicalMutation"]!=false
        ||bare_scope["canonicalIdentity"]!=worn_scope["canonicalIdentity"]||bare_scope["canonicalForm"]!=policy["characterForm"]
        ||worn_scope["canonicalForm"]!=bare_scope["canonicalForm"]||worn_scope["registeredPose"]!=bare_scope["registeredPose"]
        ||worn_scope["registeredPose"]!=policy["registeredPoseSha256"]||bare_scope["registeredConfigurationSha256"]!=policy["bareConfigurationSha256"]
        ||worn_scope["registeredConfigurationSha256"]!=policy["equippedConfigurationSha256"]||bare_scope["frame"]!=worn_scope["frame"]
        ||actual_metric_scope_incompatible(bare_scope,worn_scope,request,policy,body_mode)
        ||body_mode==equipment_mode{
        return Err("E_SCOPE: same registered Character, native bare/equipped metric geometry and one measured composition mode required".into());
    }
    let output=b.with_live_scope(|b|->Result<Value>{
        let bare_patch=metric_element_surface(bare,b,c)?;
        let worn_patch=metric_element_surface(equipped,b,c)?;
        if body_mode&&!(bare_patch&&worn_patch){
            return Err("E_EVIDENCE: first-stage measured body requires independently reopened original open geometry on both sides".into());
        }
        let bare_pin=digest_pin(&bare["candidateDigest"])?;let worn_pin=digest_pin(&equipped["candidateDigest"])?;
        let verts=surface["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual equipped native metric vertices")?;
        let fs=surface["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual equipped native metric faces")?;
        b.reserve(u64::try_from(verts.len())?.checked_mul(64).and_then(|n|n.checked_add(u64::try_from(fs.len()).ok()?.checked_mul(64)?))
            .ok_or("E_LIMIT: exact equipped geometry working set")?)?;
        let mut positions=Vec::new();positions.try_reserve_exact(verts.len())?;
        for vertex in verts{b.charge(32,c)?;positions.push(tuple::<3>(vertex)?);}
        let mut triangles=Vec::new();triangles.try_reserve_exact(fs.len())?;
        for face in fs{b.charge(16,c)?;let v=values(face,3)?;
            let f=[count(&v[0])?,count(&v[1])?,count(&v[2])?];
            if f.iter().any(|&i|i>=positions.len())||f[0]==f[1]||f[1]==f[2]||f[2]==f[0]{return Err("E_GEOMETRY: actual equipped face incidence".into());}
            triangles.push(f);
        }
        let mut bare_originals=Vec::new();let mut worn_originals=Vec::new();let mut seen=BTreeSet::new();let mut included=BTreeSet::new();
        for (candidate,report_configuration) in [(bare,&policy["bareConfigurationSha256"]),(equipped,&policy["equippedConfigurationSha256"])]{
            let mut roles=[0usize;2];
            let report=candidate["diagnostics"]["sources"].as_array().filter(|v|v.len()>=2)
                .ok_or("E_EVIDENCE: exact Character metric geometry original reports")?;
            for row in report.iter().chain(candidate["diagnostics"]["hiddenCompletion"]["selectionCaptures"].as_array().into_iter().flatten()){
                b.charge(32,c)?;
                let sha=digest_pin(&row["sha256"])?;
                let root=row.get("evidenceRoot").map(key).transpose()?.unwrap_or(sha);
                let capture=&row["independentCaptureScope"];
                let role=match row["partition"].as_str(){Some("fit")=>0,Some("heldout")=>1,_=>return Err("E_EVIDENCE: exact original equipped/undressed partition".into())};
                // Hidden-selection can repeat an already-listed validation
                // capture, but it may not cross bare/equipped geometry roles.
                if !included.insert((sha,report_configuration.as_str())){continue;}
                if !seen.insert(sha){return Err("E_EVIDENCE: body and equipped reconstruction cannot reuse one calibrated original".into());}
                roles[role]+=1;
                let calibrations=row["calibrationRegistration"]["actualCalibrationWorldLandmarks"].as_array();
                if let Some(calibrations)=calibrations{
                    b.reserve(u64::try_from(calibrations.len())?.checked_mul(1024)
                        .ok_or("E_LIMIT: retained measured element source calibration authority")?)?;
                }
                let camera_calibration=calibrations.into_iter().flatten().map(|anchor|json!({
                    "evidenceRoot":anchor["evidenceRoot"],"worldOriginalSha256":anchor["worldOriginalSha256"],
                    "worldSourceWork":anchor["worldSourceWork"],
                    "worldCaptureLineage":anchor.get("worldCaptureLineage").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[])})).collect::<Vec<_>>();
                let projected=json!({"evidenceRoot":root,"sourceMediaSha256":sha,"sourceWork":capture["sourceWork"],
                    "captureLineage":capture["captureLineage"],"sourceGroup":row["sourceGroup"],"cameraCalibrationSources":camera_calibration,
                    "partition":row["partition"],"characterForm":policy["characterForm"],"registeredPoseSha256":policy["registeredPoseSha256"],
                    "configurationSha256":report_configuration});
                b.reserve(crate::native_program::value_bytes(&projected,b.max_bytes.saturating_sub(b.live_bytes),0)?+512)?;
                if report_configuration==&policy["bareConfigurationSha256"]{bare_originals.push(projected);}else{worn_originals.push(projected);}
            }
            if roles.contains(&0){return Err("E_EVIDENCE: independently verified original body and equipped surfaces require both roles".into());}
        }
        let near=positive(&policy["creatorMetricMinimumDepth"])?;
        let mut membership=separate_with_preexisting_originals(request,policy,&worn_originals,&bare_originals,&positions,&triangles,&Value::Null,near,b,c)?;
        if body_mode{
            let rows=array(&membership["faceAssignments"])?;
            if rows.len()!=triangles.len(){
                return Err("E_EVIDENCE: measured body assignment omitted part of the actual equipped source face range".into());
            }
            for (index,row) in rows.iter().enumerate(){
                b.charge(32,c)?;
                if row["sourceFace"]!=json!(index){
                    return Err("E_EVIDENCE: measured body assignment does not address the exact equipped source faces".into());
                }
            }
            let body=membership["independentBodyRepresentation"].take();
            let incomplete=body["state"]=="unresolved-incomplete-cross-domain-body-conflict-enumeration";
            if (!incomplete&&body["schema"]!="asterion.character-independent-observed-body-composition/1")||body["canonicalMutation"]!=false||
                body["originalCapturePins"].as_array().is_none_or(Vec::is_empty){
                return Err("E_INTEGRITY: native body candidate lacks its measured composition and exact original capture ancestry".into());
            }
            let available=body["state"]=="native-independent-partial-body-available"&&body["nativeBody"]["components"].as_array().is_some_and(|v|!v.is_empty());
            let composition_digest=if available{
                Some(body_rig::digest("K01-retained-measured-body-composition/v1",&body,b,c)?)
            }else{None};
            return Ok(json!({"schema":"asterion.creator-character-controlled-measured-body/1",
                "state":if available{"independently-observed-partial-body"}else{"unresolved-measured-body"},
                "characterForm":policy["characterForm"],"frame":request["frame"],"component":request["component"],
                "registeredPoseSha256":policy["registeredPoseSha256"],"bareConfigurationSha256":policy["bareConfigurationSha256"],
                "equippedConfigurationSha256":policy["equippedConfigurationSha256"],
                "bareCandidateDigest":bare_pin,"equippedCandidateDigest":worn_pin,
                "equippedSourceFaces":{"start":0,"endExclusive":triangles.len()},
                "body":body,"bodyCompositionDigest":composition_digest,
                "bareGeometryOriginals":bare_originals,"equippedGeometryOriginals":worn_originals,
                "independentPairedObservations":membership["actualPairedCaptures"].take(),
                "wholeCharacterCoverageCertified":false,"existingCharacterRequired":false,
                "hiddenAnatomyInferred":false,"canonicalMutation":false,"empiricalAcceptance":false}));
        }
        let native=&membership["independentEquipmentRepresentation"];
        let detached=&native["detachedOriginalCandidate"];
        let chosen=if request["reuseDetachedEquipment"]==true{
            if detached["state"]!="independent-original-with-registered-worn-correspondence"{
                return Err("E_EVIDENCE: detached element original did not independently verify against the extracted worn equipment".into());
            }detached
        }else{native};
        if native["state"]!="independently-verified-observed-element-geometry"||chosen["nativeEquipment"].is_null(){
            return Err("E_EVIDENCE: no independently supported contiguous native equipment was extracted".into());
        }
        Ok(json!({"schema":"asterion.character-controlled-metric-element-acquisition/1",
            "state":"independently-measured-character-element","canonicalMutation":false,
            "elementIdentity":policy["existingEquipment"]["elementIdentity"],"elementRole":policy["existingEquipment"]["kind"],
            "bareSurfaceScope":if bare_patch{"independently-observed-open-patch"}else{"bounded-original-verified-metric-solid"},
            "equippedSurfaceScope":if worn_patch{"independently-observed-open-patch"}else{"bounded-original-verified-metric-solid"},
            "wholeBodyCoverageCertified":false,"wholeElementCoverageCertified":false,"unobservedCapsAdded":false,
            "exactNativeElementIsolationReopened":native["exactNativeElementIsolationReopened"],
            "native":chosen["nativeEquipment"],"characterForm":policy["characterForm"],"registeredPoseSha256":policy["registeredPoseSha256"],
            "bareCandidateDigest":bare_pin,"equippedCandidateDigest":worn_pin,
            "bareGeometryOriginals":bare_originals,"equippedGeometryOriginals":worn_originals,
            "independentObservations":membership["actualPairedCaptures"],"qualifiedSubregions":native["qualifiedOriginalChildren"],
            "qualifiedWholeFaces":native["qualifiedOriginalWholeFaces"],"unresolvedEquippedFaces":membership["unresolvedFaces"],
            "sourceFaceAuthority":native["sourceFaceAuthority"],"remainingOpenBoundary":chosen["remainingOpenBoundary"],
            "detachedOriginal":if request["reuseDetachedEquipment"]==true{Some(json!({"sourceWork":detached["sourceWork"],
                "evidenceRoot":detached["evidenceRoot"],"sourceMediaSha256":detached["sourceMediaSha256"],
                "nativeElementSha256":detached["nativeElementSha256"],"wornToDetached":detached["wornToDetached"],
                "detachedToWorn":detached["detachedToWorn"]}))}else{None},"empiricalAcceptance":false}))
    })?;
    b.reserve(crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(output)
}

fn actual_metric_scope_incompatible(bare:&Value,equipped:&Value,request:&Value,policy:&Value,body_mode:bool)->bool{
    bare["component"]!=equipped["component"]||equipped["component"]!=policy["component"]
        ||equipped["frame"]!=request["frame"]||equipped["component"]!=request["component"]
        ||if body_mode{
            let body=&policy["independentBody"];
            !policy["existingEquipment"].is_null()||!policy["independentEquipment"].is_null()
                ||body["schema"]!="asterion.character-independent-body-composition-policy/1"
                ||["rigBinding","retainedAppearance","glb","localAttachmentGlb"].iter().any(|key|!body[*key].is_null())
                ||["reuseDetachedEquipment","includeIndependentBodyGlb","includeExactSeamJoinedBodyGlb","includeLocalMeasuredAttachmentGlb","bindIndependentBodyRig",
                    "transferIndependentBodyAppearance","fitIndependentBodyAppearance","combineIndependentBodyRigAndAppearance"]
                    .iter().any(|key|request[*key]==true)
                ||(request["reconstructBareBodyCounterpart"]==true)!=(!policy["bareCounterpart"].is_null())
        }else{
            policy["existingEquipment"]["elementIdentity"].as_str().is_none_or(str::is_empty)
                ||policy["independentEquipment"].is_null()||!policy["independentBody"].is_null()||!policy["bareCounterpart"].is_null()
                ||request["reconstructBareBodyCounterpart"]==true
        }
}

pub(super) fn separate<'a>(request:&'a Value,policy:&Value,shell_sources:&'a [Value],vertices:&[Point],triangles:&[[usize;3]],
    texture:&Value,near:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    separate_with_preexisting_originals(request,policy,shell_sources,&[],vertices,triangles,texture,near,b,c)
}

fn separate_with_preexisting_originals<'a>(request:&'a Value,policy:&Value,shell_sources:&'a [Value],other_originals:&'a [Value],
    vertices:&[Point],triangles:&[[usize;3]],texture:&Value,near:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if policy["schema"]!="asterion.character-controlled-body-equipment-policy/1"||request["component"]!=policy["component"]
        ||digest_pin(&policy["bareConfigurationSha256"])?==digest_pin(&policy["equippedConfigurationSha256"])?{
        return Err("E_SCOPE: independently enrolled body-only and one-element configurations".into());
    }
    digest_pin(&policy["registeredPoseSha256"])?;
    let pair_limit=pair_limit(policy)?;
    let captures=request["membershipPairs"].as_array().filter(|v|(2..=pair_limit).contains(&v.len()))
        .ok_or("E_EVIDENCE: actual independent paired-state captured originals")?;
    if policy["pairPins"].as_object().is_none_or(|v|v.len()!=captures.len()){
        return Err("E_EVIDENCE: require every independently enrolled pair exactly once".into());
    }
    let result=b.with_live_scope(|b|->Result<Value>{
        let s=Settings::read(policy)?;
        let mut seen=BTreeSet::new();
        for row in shell_sources{
            b.charge(32,c)?;
            if row["characterForm"]!=policy["characterForm"]||row["registeredPoseSha256"]!=policy["registeredPoseSha256"]
                ||row["configurationSha256"]!=policy["equippedConfigurationSha256"]{
                return Err("E_SCOPE: actual hull sources must independently establish this exact pose and one-element configuration".into());
            }
            source_pins(row,&mut seen,b,c)?;
        }
        let mut prior=BTreeSet::new();
        for row in other_originals{source_pins(row,&mut prior,b,c)?;}
        if !prior.is_disjoint(&seen){return Err("E_EVIDENCE: bare and equipped metric observations must use independent original ancestry".into());}
        seen.extend(prior);
        let mut pixels=size(&policy["maximumAggregatePairPixels"])?;
        let mut bytes=size(&policy["maximumAggregateEncodedBytes"])?;
        let mut aggregate=bytes;
        let mut pairs=Vec::new();
        for row in captures{
            b.reserve(512)?;
            let pair=Pair::admit(row,request,policy,&s,&mut seen,&mut pixels,b,c)?;
            for state in ["bare","equipped"]{
                b.charge(32,c)?;
                let source=&row[state];let input=&source["nativeDepthInput"];
                let actual=input.get("nativeBytes").unwrap_or(input).as_array().ok_or("E_EVIDENCE: exact paired original depth bytes")?.len();
                if actual!=size(&source["nativeDepth"]["encodedBytes"])?||actual>64<<20{
                    return Err("E_LIMIT: actual exact encoded pair member byte extent".into());
                }
                aggregate=aggregate.checked_sub(actual).ok_or("E_LIMIT: all captured paired originals must fit the actual encoded-byte admission")?;
            }
            pairs.push(pair);
        }
        let heldout=pairs.iter().filter(|v|v.heldout).count();
        if heldout<s.min_check||pairs.len()-heldout<s.min_fit{return Err("E_EVIDENCE: independent controlled fit and heldout partitions unavailable".into());}
        b.reserve(u64::try_from(triangles.len())?.checked_mul(1280)
            .ok_or("E_LIMIT: actual body/equipment assignments and editable incidence")?)?;
        let mut votes=(0..triangles.len()).map(|_|FaceDecision::default()).collect::<Vec<_>>();
        let counterpart=if request["reconstructBareBodyCounterpart"]==true{
            Some(bare_counterpart::Settings::read(&policy["bareCounterpart"],&pairs)?)
        }else{None};
        let mut diagnostics=Vec::new();
        let mut bare_clouds=Vec::new();
        for (source_index,pair) in pairs.iter().enumerate(){
            let retain=counterpart.as_ref().and_then(|v|v.retention_for(pair));
            let result=compare(pair,vertices,triangles,near,&s,&mut votes,&mut bytes,retain,source_index,b,c)?;
            b.reserve(256)?;diagnostics.push(result.receipt);bare_clouds.push(result.bare_rays);
        }
        let mut partial=subfacets::construct(&votes,&s,&pairs,vertices,triangles,policy,&request["frame"],b,c)?;
        let mut labels=Vec::new();let mut assignments=Vec::new();let mut resolved=[0usize;2];
        for (face,vote) in votes.into_iter().enumerate(){
            b.charge(32,c)?;
            let subcell_floor=vote.restricted_counts(&s,b,c)?;
            let (label,state)=classification(&vote,&s,subcell_floor);
            if let Some(label)=label{resolved[label]+=1;}
            labels.push(label);
            assignments.push(json!({"sourceFace":face,"class":label.map(|v|if v==BODY{"body"}else{"separable-equipment"}),
                "state":state,"parentHasContradictorySourceRays":vote.contradicted,
                "parentHasUnlocalizedContradiction":vote.unlocalized_conflict,
                "minimumIndependentFitAndHeldoutPairsAtAnyNativeSubcell":subcell_floor,"body":{"fitPairs":vote.fit[BODY],"heldoutPairs":vote.heldout[BODY],"witnessed":vote.observed[BODY]},
                "equipment":{"fitPairs":vote.fit[EQUIPMENT],"heldoutPairs":vote.heldout[EQUIPMENT],"witnessed":vote.observed[EQUIPMENT]}}));
            let retired=vote.row_bytes()?;
            drop(vote);b.release(retired);
        }
        let regions=extract_regions(&labels,vertices,triangles,policy,&request["frame"],b,c)?;
        subfacets::bind_whole_region_edges(&mut partial,&regions,s.cells,b,c)?;

        let mut equipment=if request["composeIndependentEquipment"]==true{
            independent_equipment::compose(&regions,&partial,vertices,triangles,s.cells,request,policy,&policy["independentEquipment"],b,c)?
        }else{Value::Null};
        if request["reuseDetachedEquipment"]==true{
            let original=&request["detachedEquipmentOriginal"];
            let mut independent=BTreeSet::new();
            source_pins(original,&mut independent,b,c)?;
            if independent.iter().any(|pin|seen.contains(pin)){
                return Err("E_EVIDENCE: detached element original must be independent of hull, fit and heldout observations".into());
            }
            let candidate=detached_equipment::reuse(&equipment,request,policy,b,c)?;
            equipment["detachedOriginalCandidate"]=candidate;
        }
        let bare=if let Some(spec)=counterpart{
            bare_counterpart::construct(&spec,&pairs,&bare_clouds,&regions,&partial,triangles.len(),s.cells,near,s.band,&request["frame"],&policy["bareCounterpart"]["surfaceNeighborhoodFusion"],b,c)?
        }else{Value::Null};
        let body=if request["composeIndependentBody"]==true{
            let composition=&policy["independentBody"];
            let mut assembled=independent_body::compose_with_subregions(&regions,&bare,&partial,s.cells,request,policy,composition,b,c)?;
            if !partial.is_null(){
                let limit=size(&composition["maximumCrossIntersectionPairs"])?
                    .saturating_sub(assembled.get("actualIndependentBodyGeometryPairsConsumed").map(count).transpose()?.unwrap_or(0));
                let mut attached=attachment::materialize(&partial,&regions,s.cells,limit,b,c)?;
                b.reserve(1536)?;
                for field in ["characterForm","registeredPoseSha256","bareConfigurationSha256","equippedConfigurationSha256"]{
                    attached[field]=policy[field].clone();
                }
                attached["canonicalMutation"]=json!(false);
                assembled["actualLocallyAttachedMeasuredSurfaces"]=attached;
            }
            if request["includeLocalMeasuredAttachmentGlb"]==true{
                let output=independent_body::export_local_attachment(&assembled,policy,composition,b,c)?;
                assembled["selectedLocalMeasuredAttachmentGlb"]=output;
            }
            // The immutable retained body candidate must carry the actual
            // original capture identities used by its measured construction.
            // Subsequent independent material and pose acquisition may not
            // unknowingly recycle a source under a different capture role.
            let mut extent=0u64;
            for pin in &seen{
                b.charge(u64::try_from(pin.len())?+8,c)?;
                extent=extent.checked_add(u64::try_from(pin.len())?+96).ok_or("E_LIMIT: retained measured body source pins")?;
            }
            b.reserve(extent.checked_mul(2).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: retained original body capture authority")?)?;
            let pins=json!(seen);
            assembled["originalCapturePins"]=pins.clone();
            if !assembled["exactSeamJoinedBody"]["nativeBody"].is_null(){
                assembled["exactSeamJoinedBody"]["originalCapturePins"]=pins;
            }
            assembled
        }else{Value::Null};
        let appearance=independent_body_appearance::apply_composed(&body,request,&policy["independentBody"],policy,&seen,
            vertices,triangles,texture,near,b,c)?;
        let body_binding=if request["bindIndependentBodyRig"]==true{
            body_rig::bind_composed(&body,request,&policy["independentBody"]["rigBinding"],policy,&seen,b,c)?
        }else{Value::Null};
        let combined=if request["combineIndependentBodyRigAndAppearance"]==true{
            let rig_scope=&policy["independentBody"]["rigBinding"];
            let material_scope=&policy["independentBody"]["retainedAppearance"];
            if rig_scope["measuredAttachmentRegion"].is_null()||
                rig_scope["measuredAttachmentRegion"]!=material_scope["measuredAttachmentRegion"]||
                rig_scope["bindingGeometryDigest"]!=material_scope["measuredAttachmentGeometrySha256"]{
                return Err("E_SCOPE: actual native rig and appearance must separately enroll the same original measured attachment".into());
            }
            matched_body::bind(&body_binding,&appearance,b,c)?
        }else{Value::Null};
        let any_subregions=partial["nativeConnectedSubregions"].as_array().is_some_and(|rows|!rows.is_empty());
        let mut result=json!({"schema":"asterion.character-controlled-body-equipment-membership/1",
            "state":if resolved[0]+resolved[1]>0{"independent-partial-native-body-equipment-representations"}
                else if any_subregions{"independent-partial-native-measured-subfacet-representations"}
                else{"unresolved-controlled-membership"},
            "actualBodyFaces":resolved[BODY],"actualSeparableEquipmentFaces":resolved[EQUIPMENT],
            "unresolvedFaces":triangles.len()-resolved[0]-resolved[1],"characterForm":policy["characterForm"],
            "frame":request["frame"],"component":request["component"],"registeredPoseSha256":policy["registeredPoseSha256"],
            "bareConfigurationSha256":policy["bareConfigurationSha256"],"equippedConfigurationSha256":policy["equippedConfigurationSha256"],
             "actualTraceBandRowsMaximum":s.band,"coverageSubdivisions":s.cells,"minimumSamplesPerCell":s.floor,"complementaryIndependentPairCoverage":s.complementary_pairs,"existingEquipment":policy["existingEquipment"],
            "scope":"Actual equipped shell facets observed from separately fit and held-out controlled body/equipment depth pairs. Mixed, missing and contradictory evidence remains unresolved. Hidden bare body was not fabricated.",
            "canonicalMutation":false});
        result["faceAssignments"]=Value::Array(assignments);result["regions"]=regions;
        if !equipment.is_null(){result["independentEquipmentRepresentation"]=equipment;}
        if !partial.is_null(){result["independentlyMeasuredMixedFacetSubregions"]=partial;}
        result["actualPairedCaptures"]=Value::Array(diagnostics);result["observedBareBodyCounterpart"]=bare;result["independentBodyRepresentation"]=body;result["independentBodyRigBinding"]=body_binding;result["independentBodyAppearance"]=appearance;
        if !combined.is_null(){result["independentMatchedRigAndAppearanceBody"]=combined;}
        Ok(result)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use image::ImageEncoder;
    use sha2::{Digest,Sha256};

    #[test]
    fn metric_element_can_use_real_observed_open_geometry_without_a_hidden_body()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut asset=json!({"schema":"asterion.character-measured-metric-surface/1",
            "state":"independently-observed-open-metric-surface","scope":{"frame":"world","component":"worn-body"},
            "representation":{"frame":"world","units":"m","vertices":[[0.,0.,0.5],[1.,0.,0.5],[0.,1.,0.5]],
                "triangles":[[0,2,1]],"topology":{"connectedComponents":1,"boundaryLoops":1,"genusSum":0,"closedVertexLinkTopology":false},
                "reconstructionEvidence":{"schema":"asterion.open-depth-sheet-kept-observations/1"}},
            "diagnostics":{"wholeCharacterCoverageCertified":false,"unobservedGeometryState":"not-constructed",
                "surface":{"eachTriangleIndependentlyObserved":true},
                "sources":[{"state":"source-asserted-measured","partition":"fit","sha256":"a".repeat(64)},
                           {"state":"source-asserted-measured","partition":"heldout","sha256":"b".repeat(64)}],
                "openDepthEvidence":{"schema":"asterion.open-depth-export-evidence/1","components":[{
                    "component":"worn-body","maximumHeldoutRayErrorSigma":2.,"minimumFacingCosine":0.8,
                    "free":[],"heldout":[{"origin":[0.,0.,0.],"direction":[0.19,0.27,0.5],"sigmaParameter":0.001,
                        "normal":[0.,0.,-1.],"originalPixel":7,"originalSource":1}],
                    "pinnedCaptures":[{"source":0,"partition":"fit","measurementState":"source-asserted-measured",
                        "resourcePin":{"namespace":"depth","revision":"exact","object":"depth:fit","sha256":"a".repeat(64)}},
                        {"source":1,"partition":"heldout","measurementState":"source-asserted-measured",
                        "resourcePin":{"namespace":"depth","revision":"exact","object":"depth:heldout","sha256":"b".repeat(64)}}]}]}}});
        assert!(metric_element_surface(&asset,&mut b,&cancel)?);
        asset["representation"]["vertices"][0][2]=json!(0.7);
        assert!(metric_element_surface(&asset,&mut b,&cancel).is_err());
        asset["representation"]["vertices"][0][2]=json!(0.5);
        asset["diagnostics"]["wholeCharacterCoverageCertified"]=json!(true);
        assert!(metric_element_surface(&asset,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn partial_independent_pairs_can_cover_each_subcell_but_missing_and_mixed_support_still_fail(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<22);
        let p=json!({"minimumSamplesPerCell":2,"minimumFitPairs":1,"minimumHeldoutPairs":1,
            "coverageSubdivisions":2,"maximumRowsPerTraceBand":8,"maximumShellDepthMismatchMetres":0.01,
            "maximumFirstHitDepthIntervalMetres":0.005,"maximumSameSurfaceSeparationMetres":0.01,
            "minimumEquipmentDepthDifferenceMetres":0.02,"maximumPixelLocalizationError":0.002,
            "allowComplementaryIndependentPairCoverage":true,"maximumMixedFacetSubcells":4});
        let s=Settings::read(&p).unwrap();
        let mut actual=FaceDecision::default();
        assert_eq!(actual.restricted_counts(&s,&mut b,&c).unwrap(),Some([0,0]));
        assert_eq!(actual.row_bytes().unwrap(),0);
        let retained=actual.admit_observed_rows(&s,&mut b,&c).unwrap();
        assert_eq!(retained,actual.row_bytes().unwrap());
        assert_eq!(retained,8*(std::mem::size_of::<[u32;2]>() as u64+std::mem::size_of::<subfacets::CellWitness>() as u64));
        assert_eq!(actual.admit_observed_rows(&s,&mut b,&c).unwrap(),0);
        assert_eq!(b.live_bytes,retained);
        let cells=all_subcells(s.cells).collect::<Vec<_>>();
        assert_eq!(cells.len(),4);
        for heldout in [false,true]{for batch in 0..2{
            let mut vote=Votes::new(4,false);vote.counts[EQUIPMENT]=4;
            for cell in cells.iter().skip(batch*2).take(2){vote.cells[*cell][EQUIPMENT]=s.floor;}
            vote.seen_cells[EQUIPMENT]=2;
            actual.accumulate(&vote,&s,heldout,0,&mut b,&c).unwrap();
            let counts=actual.restricted_counts(&s,&mut b,&c).unwrap();
            if !heldout||batch==0{assert!(classification(&actual,&s,counts).0.is_none());}
        }}
        let counts=actual.restricted_counts(&s,&mut b,&c).unwrap();
        assert_eq!(counts,Some([1,1]));
        assert_eq!(classification(&actual,&s,counts),(Some(EQUIPMENT),"heldout-supported-complementary-equipment-subcells"));
        assert!(classification(&actual,&s,None).0.is_none());
        actual.observed[BODY]=true;
        assert_eq!(classification(&actual,&s,counts),(None,"unresolved-mixed-body-equipment-facet"));
    }

    #[test]
    fn high_pair_ordinals_preserve_distinct_measured_child_sources_and_sparse_memory(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<22);
        let p=json!({"minimumSamplesPerCell":2,"minimumFitPairs":2,"minimumHeldoutPairs":1,
            "coverageSubdivisions":2,"maximumRowsPerTraceBand":8,"maximumShellDepthMismatchMetres":0.01,
            "maximumFirstHitDepthIntervalMetres":0.005,"maximumSameSurfaceSeparationMetres":0.01,
            "minimumEquipmentDepthDifferenceMetres":0.02,"maximumPixelLocalizationError":0.002,
            "maximumMixedFacetSubcells":4,"maximumPairCaptures":32,"maximumAggregateEncodedBytes":1048576});
        let s=Settings::read(&p).unwrap();assert_eq!(pair_limit(&p).unwrap(),32);
        let mut actual=FaceDecision::default();
        let mut vote=Votes::new(4,false);vote.counts[BODY]=1;vote.cells[0][BODY]=2;
        actual.admit_observed_rows(&s,&mut b,&c).unwrap();
        assert_eq!(actual.accumulate(&vote,&s,false,3,&mut b,&c).unwrap(),0);
        let before=b.live_bytes;
        let increment=actual.accumulate(&vote,&s,false,17,&mut b,&c).unwrap();
        assert!(increment>0);assert_eq!(b.live_bytes,before+increment);
        assert_eq!(actual.accumulate(&vote,&s,false,17,&mut b,&c).unwrap(),0);
        assert!(actual.accumulate(&vote,&s,true,23,&mut b,&c).unwrap()>0);
        assert_eq!(actual.partial.as_ref().unwrap()[0].qualified[BODY][0],1<<3);
        assert_eq!(actual.partial_extra[&(0,BODY,0)],BTreeSet::from([17]));
        assert_eq!(actual.partial_extra[&(0,BODY,1)],BTreeSet::from([23]));
        let mut ungranted=p;
        ungranted["maximumAggregateEncodedBytes"]=json!(16);
        assert!(Settings::read(&ungranted).is_err());
    }

    fn encoded_depth(codes:impl IntoIterator<Item=u16>,w:u32,h:u32)->Vec<u8>{
        let bytes=codes.into_iter().flat_map(u16::to_ne_bytes).collect::<Vec<_>>();
        let mut png=Vec::new();
        image::codecs::png::PngEncoder::new(&mut png).write_image(&bytes,w,h,image::ExtendedColorType::L16).unwrap();
        png
    }
    fn pair(view:usize,mixed:bool,bare_displacement:f64)->Value{
        pair_with_partial_body(view,mixed,bare_displacement,None)
    }
    fn pair_with_partial_body(view:usize,mixed:bool,bare_displacement:f64,partial:Option<(f64,bool)>)->Value{
        pair_with_camera_axial_offset(view,mixed,bare_displacement,partial,view as f64)
    }
    fn pair_with_camera_axial_offset(view:usize,mixed:bool,bare_displacement:f64,partial:Option<(f64,bool)>,axial_offset:f64)->Value{
        let root=format!("paired-study-{view}");let session=format!("paired-study-session-{view}");
        let partition=if view==0{"fit"}else{"heldout"};
        let extent=[96u32,40u32];let [w,h]=extent;
        let origin=(4+2*view) as f64;
        let range=1.+axial_offset;
        let focal=24.*range;
        let camera=[[focal,0.,origin,origin*axial_offset],[0.,focal,origin,origin*axial_offset],[0.,0.,1.,axial_offset]];
        let gray=|d:f64|(d*10000.).round()as u16;
        let raster=|bare:bool|encoded_depth((0..h).flat_map(|_|(0..w).map(move|x|{
            let x=(f64::from(x)+0.5-origin)/24.;
            if !bare{gray(range)}
            else if let Some((boundary,contradiction))=partial{
                if x<boundary{gray(range)}else if contradiction{gray(range-0.2)}else{0}
            }
            else if x<1.1{gray(range)}
            else if x<2.3{if mixed&&x<1.55{gray(range)}else{gray(range+0.5+bare_displacement)}}
            else{0}
        })),w,h);
        let member=|name:&str,original:Vec<u8>,configuration:char|{
            let capture=format!("{root}-{name}");let sha=format!("{:x}",Sha256::digest(&original));
            json!({"schema":"asterion.character-controlled-depth-member/1","evidenceRoot":capture,"captureLineage":[session],
                "configurationSha256":configuration.to_string().repeat(64),"frame":"part","component":"whole-character","extent":extent,
                "camera":camera,"cameraCalibrationSha256":"7".repeat(64),"registeredPoseSha256":"3".repeat(64),"characterForm":"local-form",
                "nativeDepth":{"schema":"asterion.character-calibrated-original-depth/1","captureRoot":capture,
                    "frame":"part","component":"whole-character","extent":extent,"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                    "kind":"first-visible-axial-depth-rounded","units":"m","sourceRoot":format!("{capture}-depth-original"),
                    "sha256":sha,"encodedBytes":original.len(),"metresPerCode":0.0001,"offsetMetres":0.,"maximumAbsoluteErrorMetres":0.0001,"invalidCodes":[0]},
                "nativeDepthInput":{"nativeBytes":original}})
        };
        json!({"schema":"asterion.character-controlled-depth-pair/1","evidenceRoot":root,"partition":partition,
            "sourceWork":format!("pair-work-{view}"),"captureLineage":[session],"frame":"part","component":"whole-character","characterForm":"local-form",
            "registeredPoseSha256":"3".repeat(64),"bareConfigurationSha256":"4".repeat(64),"equippedConfigurationSha256":"5".repeat(64),
            "elementIdentity":"independent-cloak","controlledChange":"single-removable-element-other-surface-state-held","bareScene":"body-only-reference",
            "depthSupport":"outward-first-hit-over-registered-pixel-localization","pixelConvention":"top-left-pixel-cell",
            "units":"m","extent":extent,"camera":camera,"pixelLocalizationError":0.001,"cameraCalibrationSha256":"7".repeat(64),
            "bare":member("bare",raster(true),'4'),"equipped":member("equipped",raster(false),'5')})
    }
    fn operation(mixed:bool)->(Value,Value,[Value;1]){operation_with_bare_offset(mixed,0.)}
    fn operation_with_bare_offset(mixed:bool,bare_displacement:f64)->(Value,Value,[Value;1]){
        operation_with_captures([pair(0,false,0.),pair(1,mixed,bare_displacement)])
    }
    fn operation_with_captures(captures:[Value;2])->(Value,Value,[Value;1]){
        let pins=captures.iter().map(|view| {
            let resource=|role:&str|json!({"sourceRoot":view[role]["nativeDepth"]["sourceRoot"],"captureRoot":view[role]["evidenceRoot"],
                "sha256":view[role]["nativeDepth"]["sha256"],"encodedBytes":view[role]["nativeDepth"]["encodedBytes"]});
            (view["evidenceRoot"].as_str().unwrap().to_owned(),json!({"partition":view["partition"],"bare":resource("bare"),"equipped":resource("equipped")}))
        }).collect::<serde_json::Map<String,Value>>();
        (json!({"component":"whole-character","frame":"part","membershipPairs":captures}),
        json!({"schema":"asterion.character-controlled-body-equipment-policy/1","component":"whole-character","characterForm":"local-form",
            "registeredPoseSha256":"3".repeat(64),"bareConfigurationSha256":"4".repeat(64),"equippedConfigurationSha256":"5".repeat(64),
            "existingEquipment":{"kind":"clothing","name":"cloak","elementIdentity":"independent-cloak"},
            "pairPins":pins,"maximumPixelsPerPair":3840,"maximumAggregatePairPixels":7680,"maximumAggregateEncodedBytes":1048576,
            "coverageSubdivisions":3,"minimumSamplesPerCell":2,"minimumFitPairs":1,"minimumHeldoutPairs":1,
            "maximumPixelLocalizationError":0.01,"maximumShellDepthMismatchMetres":0.001,"maximumFirstHitDepthIntervalMetres":0.001,
             "maximumSameSurfaceSeparationMetres":0.001,"minimumEquipmentDepthDifferenceMetres":0.05,"maximumRegions":12,"maximumRowsPerTraceBand":11}),
        [json!({"characterForm":"local-form","registeredPoseSha256":"3".repeat(64),"configurationSha256":"5".repeat(64),
            "evidenceRoot":"source-equipped-shell","sourceWork":"shell-acquisition-work","captureLineage":["shell-source-capture-id"]})])
    }
    fn classify_fixture(request:&Value,policy:&Value,shell:&[Value])->Result<Value>{
        let vertices=[[0.,0.,1.],[0.,1.,1.],[1.,0.,1.],[1.2,0.,1.],[1.2,1.,1.],[2.2,0.,1.],
            [2.4,0.,1.],[2.4,1.,1.],[3.4,0.,1.]];
        separate(request,policy,shell,&vertices,&[[0,1,2],[3,4,5],[6,7,8]],&Value::Null,0.001,&mut Budget::new(1<<27,1<<28),&AtomicBool::new(false))
    }
    #[test]
    fn actual_independent_controlled_originals_separate_body_and_equipment_open_facets_and_keep_no_returns_unknown(){
        let (request,policy,shell)=operation(false);
        let output=classify_fixture(&request,&policy,&shell).unwrap();
        assert_eq!(output["actualBodyFaces"],1);
        assert_eq!(output["actualSeparableEquipmentFaces"],1);
        assert_eq!(output["unresolvedFaces"],1);
        assert_eq!(output["faceAssignments"][0]["class"],"body");
        assert_eq!(output["faceAssignments"][1]["class"],"separable-equipment");
        assert!(output["faceAssignments"][2]["class"].is_null());
        let separable=&output["regions"][1];
        assert_eq!(separable["existingEquipmentIdentity"],"independent-cloak");
        assert_eq!(separable["native"]["triangles"],json!([[0,1,2]]));
        assert_eq!(separable["native"]["isolation"]["owner"],"independent-cloak");
        assert_eq!(separable["exactNativeElementIsolationReopened"],true);
        assert_eq!(separable["sourceVertexIndices"],json!([3,4,5]));
        assert_eq!(separable["surfaceBoundary"].as_array().unwrap().len(),3);
        assert_eq!(separable["newBoundaryCaps"],false);
        assert_eq!(output["canonicalMutation"],false);
    }
    #[test]
    fn independent_heldout_disagreement_preserves_a_mixed_hypothesis_instead_of_guessing_component_identity(){
        let (mut request,policy,shell)=operation(true);
        let output=classify_fixture(&request,&policy,&shell).unwrap();
        assert_eq!(output["faceAssignments"][1]["state"],"unresolved-mixed-body-equipment-facet");
        assert!(output["faceAssignments"][1]["class"].is_null());
        request["membershipPairs"][1]["bare"]["captureLineage"]=json!(["paired-study-session-0"]);
        assert!(classify_fixture(&request,&policy,&shell).unwrap_err().to_string().contains("must not reuse"));
    }
    #[test]
    fn actual_mixed_facet_yields_separately_witnessed_subfacets_without_completing_the_parent(){
        let (request,mut policy,shell)=operation_with_captures([pair(0,true,0.),pair(1,true,0.)]);
        policy["coverageSubdivisions"]=json!(4);
        policy["maximumMixedFacetSubcells"]=json!(16);
        let vertices=[[1.25,0.,1.],[1.25,1.,1.],[2.25,0.,1.]];
        let output=separate(&request,&policy,&shell,&vertices,&[[0,1,2]],&Value::Null,0.001,
            &mut Budget::new(1<<27,1<<28),&AtomicBool::new(false)).unwrap();
        assert!(output["faceAssignments"][0]["class"].is_null());
        let patch=&output["independentlyMeasuredMixedFacetSubregions"];
        let cells=patch["independentlyWitnessedSubcells"].as_array().unwrap();
        assert!(cells.iter().any(|v|v["role"]=="body"));
        assert!(cells.iter().any(|v|v["role"]=="separable-equipment"&&
            v["nativeIndependentSurfacePatch"]["isolation"]["owner"]=="independent-cloak"));
        assert!(cells.iter().all(|v|v["fit"][0]["root"]=="paired-study-0"&&v["heldout"][0]["root"]=="paired-study-1"));
        assert!(patch["unresolvedSubcells"].as_u64().unwrap()>0);
        assert_eq!(patch["parentFacetRemainsUnresolved"],true);
        assert_eq!(patch["canonicalMutation"],false);
    }
    #[test]
    fn incomplete_single_role_originals_retain_only_independently_witnessed_native_children(){
        for contradiction in [false,true]{
            let captures=[0,1].map(|view|pair_with_partial_body(view,false,0.,Some((1.,contradiction))));
            let (request,mut policy,shell)=operation_with_captures(captures);
            policy["coverageSubdivisions"]=json!(4);policy["maximumMixedFacetSubcells"]=json!(16);
            let vertices=[[0.,0.,1.],[0.,1.,1.],[2.,0.,1.]];
            let out=separate(&request,&policy,&shell,&vertices,&[[0,1,2]],&Value::Null,0.001,
                &mut Budget::new(1<<27,1<<28),&AtomicBool::new(false)).unwrap();
            assert!(out["faceAssignments"][0]["class"].is_null());
            assert_eq!(out["faceAssignments"][0]["parentHasContradictorySourceRays"],contradiction);
            let partial=&out["independentlyMeasuredMixedFacetSubregions"];
            assert_eq!(partial["mixedSourceFaces"],0);
            assert_eq!(partial["partiallyObservedSingleRoleSourceFaces"],1);
            let cells=partial["independentlyWitnessedSubcells"].as_array().unwrap();
            assert!(!cells.is_empty()&&cells.len()<16);
            assert!(cells.iter().all(|row|row["role"]=="body"&&row["fit"][0]["root"]=="paired-study-0"&&
                row["heldout"][0]["root"]=="paired-study-1"));
            assert!(partial["unresolvedSubcells"].as_u64().unwrap()>0);
            if contradiction{
                assert_eq!(partial["localizedContradictorySourceFaces"],1);
                assert!(partial["contradictedSubcellsWithheld"].as_u64().unwrap()>0);
                for capture in out["actualPairedCaptures"].as_array().unwrap(){
                    let negative=capture["faces"][0]["sourceContradictorySubcellIndices"].as_array().unwrap();
                    assert!(cells.iter().all(|cell|!negative.contains(&cell["subcellIndex"])));
                }
            }
            assert_eq!(partial["parentFacetRemainsUnresolved"],true);
            assert_eq!(partial["canonicalMutation"],false);
        }
    }

    fn enable_bare_counterpart(request:&mut Value,policy:&mut Value){
        request["reconstructBareBodyCounterpart"]=json!(true);
        policy["bareCounterpart"]=json!({"schema":"asterion.character-measured-bare-counterpart-policy/1","primaryFitPair":"paired-study-0",
            "sampleStridePixels":4,"maximumWitnessRaysPerView":4000,"maximumCandidateVertices":4000,"maximumCandidateFaces":4000,
            "maximumIntersectionPairs":65536,"minimumFitPixelsPerFace":1,"minimumHeldoutPixelsPerFace":1,"minimumHeldoutPairs":1,
            "maximumCellAxialSpanMetres":0.01,"maximumEdgeMetres":0.5,"maximumVertexUncertaintyMetres":0.002,
            "maximumFirstHitDisagreementMetres":0.004});
    }
    #[test]
    fn actual_bare_counterpart_reconstructs_only_measured_open_components_and_retraces_separate_originals(){
        let (mut request,mut policy,shell)=operation(false);
        enable_bare_counterpart(&mut request,&mut policy);
        let output=classify_fixture(&request,&policy,&shell).unwrap();
        let bare=&output["observedBareBodyCounterpart"];
        assert_eq!(bare["state"],"independently-supported-editable-open-bare-body-counterpart");
        assert_eq!(bare["sourceFitPair"],"paired-study-0");
        assert_eq!(bare["filledUnknownRegions"],false);
        for patch in bare["patches"].as_array().unwrap(){
            assert_eq!(patch["priorEquippedRegionSeedFace"],1);
            assert_eq!(patch["geometry"]["closed"],false);
            assert!(!patch["orientedBoundaryLoops"].as_array().unwrap().is_empty());
            assert!(patch["geometry"]["vertices"].as_array().unwrap().iter().all(|v|(v[2].as_f64().unwrap()-1.5).abs()<0.0002));
            assert!(patch["actualFaceEvidence"].as_array().unwrap().iter().all(|v|v["independentHeldoutPairs"]==1));
        }
    }
    #[test]
    fn measured_bare_body_can_be_reconstructed_behind_a_qualified_partial_element_without_claiming_the_parent(){
        for displaced in [false,true]{
            // The bare plane is 0.5 m behind the narrow equipment wedge.
            // A 0.1 m independent axial camera offset gives interior heldout
            // rays that still pass through the same qualified equipment cells.
            // The 0.08 m adverse bare displacement still exceeds the unchanged
            // 0.004 m independent depth-agreement bound.
            let captures=[pair(0,true,0.),pair_with_camera_axial_offset(1,true,
                if displaced{0.08}else{0.},None,0.1)];
            let (mut request,mut policy,shell)=operation_with_captures(captures);
            policy["coverageSubdivisions"]=json!(4);policy["maximumMixedFacetSubcells"]=json!(16);
            enable_bare_counterpart(&mut request,&mut policy);
            policy["bareCounterpart"]["sampleStridePixels"]=json!(2);
            let vertices=[[1.25,0.,1.],[1.25,1.,1.],[2.25,0.,1.]];
            let out=separate(&request,&policy,&shell,&vertices,&[[0,1,2]],&Value::Null,0.001,
                &mut Budget::new(1<<28,1<<29),&AtomicBool::new(false)).unwrap();
            assert!(out["faceAssignments"][0]["class"].is_null());
            assert!(out["regions"].as_array().unwrap().is_empty());
            let bare=&out["observedBareBodyCounterpart"];
            assert!(bare["actualQualifiedPartialEquipmentCells"].as_u64().unwrap()>0);
            let patches=bare["patches"].as_array().unwrap();
            if displaced{assert!(patches.is_empty());continue;}
            assert!(!patches.is_empty());
            for patch in patches{
                assert_eq!(patch["priorEquippedRegionSeedFace"],0);
                assert!(patch["priorEquippedRegionKey"].as_u64().unwrap()>0);
                let group=patch["priorEquippedMeasuredSubregion"]["nativeConnectedSubregionIndex"].as_u64().unwrap()as usize;
                let source=&out["independentlyMeasuredMixedFacetSubregions"]["nativeConnectedSubregions"][group];
                assert_eq!(source["role"],"separable-equipment");
                for ray in patch["actualSourceVertexRays"].as_array().unwrap(){
                    assert_eq!(ray["equippedSourceFace"],0);
                    assert!(source["nativeIndependentSurface"]["sourceSubcells"].as_array().unwrap().contains(&ray["equippedSourceSubcell"]));
                }
                assert_eq!(patch["inventedBoundaryCaps"],false);
                assert!(patch["actualFaceEvidence"].as_array().unwrap().iter().all(|face|
                    face["independentHeldoutPairs"]==1&&face["completeFitFootprintRayComparisons"].as_u64().unwrap()>0));
            }
        }
    }

    #[test]
    fn actual_second_fit_original_builds_its_own_chart_without_using_first_fit_or_heldout_for_construction(){
        let (mut request,mut policy,shell)=operation(false);
        enable_bare_counterpart(&mut request,&mut policy);
        let mut alternate=pair(2,false,0.);
        alternate["partition"]=json!("fit");
        let resource=|role:&str|json!({"sourceRoot":alternate[role]["nativeDepth"]["sourceRoot"],
            "captureRoot":alternate[role]["evidenceRoot"],"sha256":alternate[role]["nativeDepth"]["sha256"],
            "encodedBytes":alternate[role]["nativeDepth"]["encodedBytes"]});
        policy["pairPins"]["paired-study-2"]=json!({"partition":"fit","bare":resource("bare"),"equipped":resource("equipped")});
        policy["maximumAggregatePairPixels"]=json!(11520);
        policy["bareCounterpart"]["alternateFitPairs"]=json!(["paired-study-2"]);
        policy["bareCounterpart"]["maximumSupplementalPatchComparisons"]=json!(65536);
        policy["bareCounterpart"]["minimumSupplementalSeparationMetres"]=json!(0.001);
        let alternate_pin=alternate["bare"]["nativeDepth"]["sha256"].clone();
        request["membershipPairs"].as_array_mut().unwrap().push(alternate);
        let output=classify_fixture(&request,&policy,&shell).unwrap();
        let body=&output["observedBareBodyCounterpart"];
        assert_eq!(body["sourceFitPair"],"paired-study-0");
        let chart=&body["alternateFitCharts"][0];
        assert_eq!(chart["sourceFitPair"],"paired-study-2");
        assert_eq!(chart["sourceFitBareSha256"],alternate_pin);
        let checked=chart["observations"].as_array().unwrap();
        assert_eq!(checked.len(),2);
        assert!(checked.iter().any(|row|row["root"]=="paired-study-1"&&row["partition"]=="heldout"));
        assert!(!checked.iter().any(|row|row["root"]=="paired-study-0"));
        assert_eq!(body["multiViewSupplement"]["overlappingGeometryMerged"],false);
    }
    #[test]
    fn displaced_heldout_bare_body_vetoes_reconstruction_but_does_not_change_equipment_membership(){
        let (mut request,mut policy,shell)=operation_with_bare_offset(false,0.08);
        enable_bare_counterpart(&mut request,&mut policy);
        let output=classify_fixture(&request,&policy,&shell).unwrap();
        assert_eq!(output["actualSeparableEquipmentFaces"],1);
        assert!(output["observedBareBodyCounterpart"]["patches"].as_array().unwrap().is_empty());
        assert_eq!(output["observedBareBodyCounterpart"]["state"],"unresolved-insufficient-independent-bare-first-hits-or-open-topology");
    }

    #[test]
    fn actual_paired_body_and_bare_counterpart_are_independently_reusable_without_equipment_or_caps(){
        let (mut request,mut policy,shell)=operation(false);
        enable_bare_counterpart(&mut request,&mut policy);
        request["composeIndependentBody"]=json!(true);
        request["includeIndependentBodyGlb"]=json!(true);
        policy["independentBody"]=json!({"schema":"asterion.character-independent-body-composition-policy/1",
            "maximumSourceParts":32,"maximumSourceVertices":2000,"maximumSourceFaces":4000,"maximumOutputParts":32,
            "maximumCrossIntersectionPairs":65536,"maximumConflictPairs":128,
            "glb":{"maximumCoordinateShiftMetres":0.00005,"maximumReopenedIntersectionPairs":65536,"maximumEncodedBytes":1048576}});
        let output=classify_fixture(&request,&policy,&shell).unwrap();
        let body=&output["independentBodyRepresentation"];
        assert_eq!(body["state"],"native-independent-partial-body-available");
        let receipt=body["partSourceEvidence"].as_array().unwrap();
        assert!(receipt.iter().any(|p|p["sourceKind"]=="visible-shared-body"));
        assert!(receipt.iter().any(|p|p["sourceKind"]=="measured-bare-counterpart"));
        assert_eq!(body["newSeamsWelded"],false);
        assert_eq!(body["isIndependentOfEquipmentGeometry"],true);
        assert_eq!(body["glbVerification"]["state"],"geometry-only-body-glb-independently-reopened");
        assert_eq!(body["glb"]["mime"],"model/gltf-binary");
    }

}
