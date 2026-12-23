//! Assemble actual independent body observations into reusable native parts.
//! Source domains never share indices and no unsupported seam is welded,
//! covered, or preferred over contrary original observations.
use super::{count,positive,size};
use super::chart_links::ChartLinks;
use super::super::{tuple,Interval,Point};
use crate::{native_geometry::{orientation_2d,Bvh,RationalPlane,RationalVertex},owned_codec,owned_inference::Budget,
    owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_character_exact_body_seam.rs"]mod exact_seam;
#[path="owned_character_attached_pose.rs"]mod attached_pose;
#[path="owned_character_registration_collar.rs"]mod registration_collar;
#[path="owned_character_attached_rig.rs"]mod attached_rig;
#[path="owned_character_editable_completion.rs"]mod editable_completion;
#[path="owned_character_reconstructed_rig.rs"]mod reconstructed_rig;

fn prior_completion_captures(request:&Value)->impl Iterator<Item=&Value>{
    request["retainedBodyAttachment"]["priorHiddenCompletions"].as_array().into_iter().flatten()
        .flat_map(|record|record["retainedCompletionScope"]["sourceCaptureAuthority"].as_array().into_iter().flatten())
}


struct Settings{parts:usize,vertices:usize,faces:usize,outputs:usize,pairs:usize,conflicts:usize}
impl Settings {
    fn read(value:&Value)->Result<Self>{
        Self::read_kind(value,"asterion.character-independent-body-composition-policy/1")
    }
    fn read_kind(value:&Value,schema:&str)->Result<Self>{
        if value["schema"]!=schema{
            return Err("E_SCOPE: body composition needs actually enrolled independent K01 geometry".into());
        }
        let s=Self{parts:size(&value["maximumSourceParts"])?,vertices:size(&value["maximumSourceVertices"])?,faces:size(&value["maximumSourceFaces"])?,
            outputs:size(&value["maximumOutputParts"])?,pairs:size(&value["maximumCrossIntersectionPairs"])?,conflicts:size(&value["maximumConflictPairs"])?};
        if s.parts>16384||s.outputs>16384||s.vertices>524288||s.faces>1048576||s.pairs>16_777_216||s.conflicts>65536{
            return Err("E_LIMIT: actual independent body source geometry and pair grants".into());
        }
        Ok(s)
    }
}
struct RationalChart{vertices:Vec<RationalVertex>,bounds:Vec<[Range;3]>,maximum_error:f64}
struct Piece{
    family:&'static str,region:usize,source_object_index:usize,
    vertices:Vec<Point>,faces:Vec<[usize;3]>,vertex_source:Vec<usize>,face_source:Vec<usize>,
    bare_patch_incidence:Option<Value>,partial_face_incidence:Option<Vec<Value>>,measured_vertex_authority:Option<(usize,Vec<Value>)>,rational_refinement:Option<RationalChart>,
    closed_measured_topology:Option<[usize;3]>,
}
impl Piece{
    fn read(family:&'static str,ordinal:usize,region:usize,native:&Value,vertex_map:Option<&Value>,face_source:Vec<usize>,frame:&Value,
        remaining_vertices:&mut usize,remaining_faces:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if native["frame"]!=*frame||native["units"]!="m"{
            return Err("E_SCOPE: exactly the same Character world frame and metric units for all independent body regions".into());
        }
        let vertices=native["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: actual independently acquired body positions")?;
        let faces=native.get("triangles").or_else(||native.get("faces")).and_then(Value::as_array).filter(|v|!v.is_empty())
            .ok_or("E_INTEGRITY: actual independent body surface incidence")?;
        if face_source.len()!=faces.len()||native.get("faces").is_some_and(|alias|native.get("triangles").is_some_and(|v|v!=alias)){
            return Err("E_INTEGRITY: unambiguous exact source face provenance for independent body".into());
        }
        *remaining_vertices=remaining_vertices.checked_sub(vertices.len()).ok_or("E_LIMIT: total actual body source vertex admission")?;
        *remaining_faces=remaining_faces.checked_sub(faces.len()).ok_or("E_LIMIT: total actual body source triangle admission")?;
        b.reserve(u64::try_from(vertices.len())?.checked_mul(96).and_then(|v|v.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(96)?))
            .ok_or("E_LIMIT: actual independent body source reads")?)?;
        let mut positions=Vec::new();positions.try_reserve_exact(vertices.len())?;
        for point in vertices{b.charge(32,c)?;positions.push(tuple::<3>(point)?);}
        let mut incidence=Vec::new();incidence.try_reserve_exact(faces.len())?;
        for row in faces{
            b.charge(32,c)?;
            let indices=row.as_array().filter(|r|r.len()==3).ok_or("E_INTEGRITY: actual qualified body triangle")?;
            let ids=[count(&indices[0])?,count(&indices[1])?,count(&indices[2])?];
            if ids.iter().any(|&v|v>=positions.len())||ids[0]==ids[1]||ids[0]==ids[2]||ids[1]==ids[2]{
                return Err("E_INTEGRITY: actual qualified body vertex incidence".into());
            }
            incidence.push(ids);
        }
        let vertex_source=if let Some(source)=vertex_map{
            let rows=source.as_array().filter(|v|v.len()==positions.len()).ok_or("E_INTEGRITY: body source vertex provenance")?;
            rows.iter().map(|value|{b.charge(16,c)?;count(value)}).collect::<Result<Vec<_>>>()?
        }else{(0..positions.len()).collect()};
        Ok(Self{family,region,source_object_index:ordinal,vertices:positions,faces:incidence,vertex_source,face_source,bare_patch_incidence:None,partial_face_incidence:None,measured_vertex_authority:None,rational_refinement:None,closed_measured_topology:None})
    }
}
fn verify_closed_measured_piece(piece:&Piece,evidence:&Value,pair_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<[usize;3]>>{
    if evidence["geometry"]["closed"]!=true{
        if evidence["closedByComplementaryOriginalsWithoutSynthesis"]==true||evidence["boundaryEdges"]==0{
            return Err("E_BINDING: measured closure status and exact boundary evidence disagree".into());
        }
        return Ok(None);
    }
    if evidence["closedByComplementaryOriginalsWithoutSynthesis"]!=true||evidence["boundaryEdges"]!=0||evidence["inventedFaces"]!=0||
        evidence["averagedCount"]!=0||!evidence["commonRefinement"].is_null()||!evidence["reciprocalPartialMatch"].is_null(){
        return Err("E_BINDING: closed measured geometry must preserve the exact original charts and add no synthetic boundary caps".into());
    }
    b.with_live_scope(|b|{
        let topology=crate::owned_surface_edit::inspect_closed_topology(&piece.faces,b,c)?;
        if topology[0]!=1||topology[1]!=0{return Err("E_EVIDENCE: reopened measured closed region has invalid connected topology".into());}
        b.reserve(u64::try_from(piece.faces.len())?.checked_mul(96).ok_or("E_LIMIT: actual reopened measured closed triangles")?)?;
        let triangles=piece.faces.iter().map(|face|face.map(|v|piece.vertices[v])).collect::<Vec<_>>();
        if crate::native_geometry::shell_orientation(&triangles,b,c)?!=std::cmp::Ordering::Greater{
            return Err("E_EVIDENCE: actual reopened measured closure must preserve outward winding".into());
        }
        let tree=Bvh::build(triangles.len(),8,|i|Ok(triangles[i]),b,c)?;
        let (_,issues)=tree.surface_intersections(&piece.faces,pair_limit,1,b,c)?;
        if !issues.is_empty(){return Err("E_EVIDENCE: reopened closed measured source intersects itself".into());}
        Ok(Some(topology))
    })
}
#[derive(Clone,Copy)]
struct Ref{domain:usize,face:usize}
fn source_receipt(pieces:&[Piece],face:Ref)->Value{
    let source=&pieces[face.domain];
    json!({"sourceKind":source.family,"sourcePatchIndex":source.source_object_index,"originalRegionSeed":source.region,
        "sourceFace":source.face_source[face.face],"barePatchIncidence":source.bare_patch_incidence,
        "actualPartialChartOriginalFaces":source.partial_face_incidence.as_ref().and_then(|v|v.get(face.face))})
}
fn source_face_indices(rows:&Value,field:Option<&str>,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let rows=rows.as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: exact independent body surface provenance")?;
    b.reserve(u64::try_from(rows.len())?.checked_mul(24).ok_or("E_LIMIT: actual body face provenance")?)?;
    rows.iter().map(|v|{b.charge(16,c)?;count(field.map_or(v,|key|&v[key]))}).collect()
}
fn reread_rational_refinement(evidence:&Value,maximum:f64,pair_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<RationalChart>>{
    let authority=&evidence["rationalRefinement"];
    if authority.is_null(){return Ok(None);}
    if authority["schema"]!="asterion.character-exact-rational-chart-refinement/1"||maximum<=0.||maximum>1e-6
        ||authority["completeDirectedShellProof"]!=true{
        return Err("E_BINDING: signed exact rational body source and bounded portable presentation are required".into());
    }
    let mesh=&evidence["geometry"];
    let displayed=mesh["vertices"].as_array().ok_or("E_BINDING: actual portable rational body vertices")?;
    let exact=authority["exactVertices"].as_array().filter(|rows|rows.len()==displayed.len())
        .ok_or("E_BINDING: actual retained rational body source vertex incidence")?;
    b.reserve(u64::try_from(exact.len())?.checked_mul(256).ok_or("E_LIMIT: rational body source geometry reopening")?)?;
    let mut vertices=Vec::new();let mut bounds=Vec::new();let mut maximum_error=0.0f64;let mut seen=BTreeSet::new();
    vertices.try_reserve_exact(exact.len())?;bounds.try_reserve_exact(exact.len())?;
    for (raw,shown) in exact.iter().zip(displayed){
        b.charge(128,c)?;
        let exact=RationalVertex::read(raw,b,c)?;
        let (point,extent)=exact.presentation(b,c)?;
        if point!=tuple::<3>(shown)?||!seen.insert(point.map(|v|if v==0.{0}else{v.to_bits()})){
            return Err("E_BINDING: actual rational body presentation is shifted or ambiguously aliased".into());
        }
        let mut error=Range::exact(0.);
        for k in 0..3{
            if extent[k]==[point[k];2]{continue;}
            let delta=Range::interval(extent[k][0],extent[k][1]).sub(Range::exact(point[k]));
            if !delta.defined{return Err("E_NUMERIC: actual rational body coordinate error".into());}
            error=error.add(Range::exact(delta.low.abs().max(delta.high.abs())));
        }
        if !error.defined||error.high>maximum{return Err("E_EVIDENCE: actual rational body projection exceeds original grant".into());}
        maximum_error=maximum_error.max(error.high);
        vertices.push(exact);bounds.push(extent.map(|[lo,hi]|Range::interval(lo,hi)));
    }
    if authority["maximumPortableProjectionErrorMetres"].as_f64()!=Some(maximum_error){
        return Err("E_BINDING: actual reopened rational projection bound differs from its signed receipt".into());
    }
    let faces=mesh["triangles"].as_array().ok_or("E_BINDING: actual rational overlay surface triangle incidence")?;
    b.reserve(u64::try_from(faces.len())?.checked_mul(64).ok_or("E_LIMIT: actual rational overlay faces")?)?;
    let faces=faces.iter().map(|row|{
        let values=row.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual rational overlay triangle extent")?;
        Ok([count(&values[0])?,count(&values[1])?,count(&values[2])?])
    }).collect::<Result<Vec<_>>>()?;
    let mut remaining=pair_limit;
    if !crate::owned_mechanics::verify_directed_shell_cell(&bounds,&faces,pair_limit,&mut remaining,b,c)?{
        return Err("E_EVIDENCE: independently reopened rational shell does not exclude new intersections or degeneracy".into());
    }
    Ok(Some(RationalChart{vertices,bounds,maximum_error}))
}

fn rebind_partial(receipt:&Value,stages:&[&Value],maximum_rational_error:f64,pair_limit:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<usize>,Vec<Value>,Option<RationalChart>)>{
    let evidence=&receipt["evidence"];
    let rows=|value:&Value,key:&str|value.get(key).and_then(Value::as_array).map(Vec::len)
        .ok_or("E_INTEGRITY: exact measured partial body incidence");
    if stages.len()<2{return Err("E_BINDING: bounded independent joined Character chart sources".into());}
    let maps=evidence["actualIndependentFaceSources"].as_array().ok_or("E_BINDING: exact partial chart source map")?;
    let mesh=&evidence["geometry"];
    let triangles=mesh["triangles"].as_array().ok_or("E_BINDING: exact partial chart triangles")?;
    if evidence["state"]!="exact-partially-overlapping-measured-surface"||maps.len()!=triangles.len()||triangles.is_empty()
        ||stages.iter().any(|p|evidence["originalRegionSeed"]!=p["priorEquippedRegionSeedFace"]||
            evidence.get("originalRegionKey").unwrap_or(&evidence["originalRegionSeed"])!=
                p.get("priorEquippedRegionKey").unwrap_or(&p["priorEquippedRegionSeedFace"])||mesh["frame"]!=p["geometry"]["frame"]){
        return Err("E_BINDING: exact registered merged Character chart identity".into());
    }
    let position=|geometry:&Value,index:&Value|->Result<Point>{
        let id=count(index)?;
        let value=geometry["vertices"].as_array().and_then(|points|points.get(id)).ok_or("E_BINDING: actual chart triangle position")?;
        tuple::<3>(value)
    };
    let triangle=|geometry:&Value,indices:&Value|->Result<[Point;3]>{
        let r=indices.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual original chart oriented triangle")?;
        Ok([position(geometry,&r[0])?,position(geometry,&r[1])?,position(geometry,&r[2])?])
    };
    b.reserve(u64::try_from(maps.len())?.checked_mul(384).ok_or("E_LIMIT: actual source location rebind worksets")?)?;
    let mut ids=Vec::new();let mut result=Vec::new();let mut seen=BTreeSet::new();
    let mut complete_partitions=BTreeMap::<(usize,usize),Vec<[Point;3]>>::new();
    let mut rational_partitions=BTreeMap::<(usize,usize),Vec<[usize;3]>>::new();
    let mut links=ChartLinks::new(stages.len(),b,c)?;
    let verify_seams=evidence.get("exactJoinedBoundaryEdges").map(count).transpose()?.unwrap_or(0);
    let boundary_refinements=evidence.get("originalBoundaryFacesRetessellated").map(count).transpose()?.unwrap_or(0);
    if boundary_refinements>0&&(verify_seams==0||stages.len()!=2){
        return Err("E_BINDING: original-only seam subdivision requires two registered paired original charts".into());
    }
    let mut original_positions=[BTreeSet::new(),BTreeSet::new()];let mut actual_refinements=BTreeSet::new();
    if boundary_refinements>0{
        for (i,stage) in stages.iter().enumerate(){
            let points=stage["geometry"]["vertices"].as_array().ok_or("E_BINDING: original measured source vertices")?;
            b.reserve(u64::try_from(points.len())?.checked_mul(112).ok_or("E_LIMIT: actual independently reopened vertices")?)?;
            for raw in points{
                b.charge(32,c)?;
                let position=tuple::<3>(raw)?;
                original_positions[i].insert(position.map(|v|if v==0.{0}else{v.to_bits()}));
            }
        }
    }
    let mut seam_faces=Vec::new();let mut seam_sources=Vec::new();
    if verify_seams>0{
        if !evidence["commonRefinement"].is_null()||!evidence["reciprocalPartialMatch"].is_null(){
            return Err("E_BINDING: exact independent original seam cannot substitute projected or near-rebound geometry".into());
        }
        let storage=u64::try_from(triangles.len())?.checked_mul(112).ok_or("E_LIMIT: reopened cross-original seam incidence")?;
        b.reserve(storage)?;seam_faces.try_reserve_exact(triangles.len())?;seam_sources.try_reserve_exact(triangles.len())?;
    }
    let reciprocal=&evidence["reciprocalPartialMatch"];
    let mut observed_near=BTreeMap::new();
    let mut admitted=0.;
    if !reciprocal.is_null(){
        if stages.len()!=2||reciprocal["everyMatchedFaceVerifiedInBothOriginals"]!=true||
            reciprocal["reciprocalOriginalViews"].as_array().is_none_or(|v|v.len()!=2||
                v[0]["root"]!=stages[1]["sourceFitPair"]||v[1]["root"]!=stages[0]["sourceFitPair"]||
                v[0]["sourceBareSha256"]!=stages[1]["sourceFitBareSha256"]||v[1]["sourceBareSha256"]!=stages[0]["sourceFitBareSha256"]||
                v.iter().any(|r|r["requiredFourFaceSubcells"]!=true)){
            return Err("E_BINDING: exact reciprocal original views for near surface support".into());
        }
        admitted=reciprocal["maximumAdmittedVertexDifferenceMetres"].as_f64().filter(|v|0.<*v&&*v<=0.01)
            .ok_or("E_BINDING: physical bound on reciprocal source differences")?;
        let pairs=reciprocal["pairs"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact reciprocal face mapping")?;
        for pair in pairs{
            b.charge(32,c)?;b.reserve(128)?;
            if observed_near.insert(count(&pair["alternateFace"])?,
                [count(&pair["primaryFace"])?,count(&pair["primaryCornerRotation"])?]).is_some(){
                return Err("E_BINDING: repeated near original face pairing".into());
            }
        }
    }
    let exact_rational=evidence["commonRefinement"]=="exact-rational-planar-common-refinement";
    let exact_common_refinement=exact_rational||evidence["commonRefinement"]=="exact-dyadic-planar-common-refinement";
    let rational=reread_rational_refinement(evidence,maximum_rational_error,pair_limit,b,c)?;
    if exact_rational!=rational.is_some()||exact_common_refinement&&(stages.len()!=2||!reciprocal.is_null()||
        evidence["addsExactlySupportedPlanarIncidence"]!=true){
        return Err("E_BINDING: independently exact planar refinement cannot replace a near or ambiguous seam".into());
    }
    let mut alternate_retained=BTreeSet::new();let mut alternate_changed=BTreeSet::new();
    let key=|p:Point|p.map(|v|if v==0.{0}else{v.to_bits()});
    let rebinding=&reciprocal["seamRebinding"];
    let mut seam_moves=BTreeMap::new();let mut changed_faces=BTreeSet::new();let mut used_moves=BTreeSet::new();
    if !rebinding.is_null(){
        let observed=rebinding["newlyObservedOriginalViews"].as_array().ok_or("E_BINDING: actual changed seam original views")?;
        let mut fit=false;let mut heldout=BTreeSet::new();
        for report in observed{
            b.charge(32,c)?;
            let pin=report["sourceBareSha256"].as_str().filter(|v|v.len()==64).ok_or("E_BINDING: actual registered seam original")?;
            if report["requiredFourFaceSubcells"]!=true{return Err("E_BINDING: distributed changed-face coverage absent".into());}
            if report["partition"]=="fit"&&report["root"]==stages[1]["sourceFitPair"]&&report["sourceBareSha256"]==stages[1]["sourceFitBareSha256"]{
                if fit{return Err("E_BINDING: duplicate changed donor original fit".into());}
                fit=true;
            }else if report["partition"]=="heldout"&&stages.iter().all(|row|row["sourceFitBareSha256"]!=pin){
                if !heldout.insert(pin){return Err("E_BINDING: duplicate changed seam heldout original".into());}
            }else{return Err("E_BINDING: unchanged source independence for rebound seam coverage".into());}
        }
        if !fit||heldout.is_empty(){return Err("E_BINDING: actual rebound seam needs separately observed donor and heldout originals".into());}
        let moves=rebinding["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual rebound seam source positions")?;
        for vertex in moves{
            b.charge(64,c)?;b.reserve(128)?;
            let source=count(&vertex["alternateVertex"])?;let target=count(&vertex["primaryVertex"])?;
            let before=position(&stages[1]["geometry"],&vertex["alternateVertex"])?;
            let after=position(&stages[0]["geometry"],&vertex["primaryVertex"])?;
            if reciprocal["sourceAlternateVertexToPrimaryVertex"].get(source).and_then(Value::as_u64)!=Some(target as u64)||
                tuple::<3>(&vertex["originalAlternatePointMeters"])?!=before||tuple::<3>(&vertex["actualRetainedPrimaryPointMeters"])?!=after||
                before==after||seam_moves.insert(key(before),after).is_some(){
                return Err("E_BINDING: rebound seam must select an actual uniquely matched original coordinate".into());
            }
        }
        if rebinding["bothIncidentOriginalsReobserved"]==true{
            let report=&rebinding["newlyObservedPrimaryOriginalView"];
            if report["partition"]!="fit"||report["sourceBareSha256"]!=stages[0]["sourceFitBareSha256"]||
                report["root"]!=stages[0]["sourceFitPair"]||report["requiredFourFaceSubcells"]!=true{
                return Err("E_BINDING: reobserved primary seam must be its own actual original fit".into());
            }
            let mut changed_vertices=BTreeSet::new();
            for row in moves{
                b.charge(16,c)?;b.reserve(72)?;changed_vertices.insert(count(&row["primaryVertex"])?);
            }
            let mut expected=BTreeSet::new();
            let faces=stages[0]["geometry"]["triangles"].as_array().ok_or("E_BINDING: exact original primary seam face universe")?;
            for (index,face) in faces.iter().enumerate(){
                b.charge(24,c)?;
                let row=face.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact retained primary face extent")?;
                let indices=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                if indices.iter().any(|i|changed_vertices.contains(i)){b.reserve(72)?;expected.insert(index);}
            }
            let mut observed=BTreeSet::new();
            for row in rebinding["affectedPrimaryFaces"].as_array().filter(|v|!v.is_empty())
                .ok_or("E_BINDING: every connected actual primary incident face needs renewed original support")?{
                b.charge(32,c)?;b.reserve(72)?;
                if row["actualOriginalFitComparisons"].as_u64().unwrap_or(0)==0||
                    row["independentHeldoutPairs"].as_u64().is_none_or(|n|n==0||n>heldout.len()as u64)||
                    !observed.insert(count(&row["primaryFace"])?){
                    return Err("E_BINDING: actual primary seam face fit and independent heldout evidence".into());
                }
            }
            if observed!=expected{return Err("E_BINDING: primary incident source seam observation omits or substitutes an actual face".into());}
        }
        for row in rebinding["affectedOriginalFaces"].as_array().ok_or("E_BINDING: actual reobserved rebound faces")?{
            b.charge(32,c)?;b.reserve(96)?;
            if row["actualOriginalFitComparisons"].as_u64().unwrap_or(0)==0||
                row["independentHeldoutPairs"].as_u64().is_none_or(|n|n==0||n>heldout.len()as u64)||
                !changed_faces.insert(count(&row["alternateFace"])?){
                return Err("E_BINDING: actual original donor changed-face evidence".into());
            }
        }
    }
    for (refs,merged) in maps.iter().zip(triangles){
        b.charge(96,c)?;
        let refs=refs.as_array().filter(|r|(1..=stages.len()).contains(&r.len())).ok_or("E_BINDING: actual independent source chart overlap scope")?;
        let actual=triangle(mesh,merged)?;
        let actual_rational_ids=if rational.is_some(){
            let row=merged.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact rational overlay facet indices")?;
            Some([count(&row[0])?,count(&row[1])?,count(&row[2])?])
        }else{None};
        if !refs.iter().any(|r|r["relation"]=="exact-original-triangle")&&
            !(refs.len()==1&&!rebinding.is_null()&&refs[0]["relation"]=="reciprocal-registered-seam-rebound-triangle")
            &&!(exact_common_refinement&&refs.iter().all(|row|row["relation"]=="exact-oriented-partition-of-original"))
            &&!(boundary_refinements>0&&refs.len()==1&&refs[0]["relation"]=="exact-oriented-partition-of-original"){
            return Err("E_BINDING: each refined material face must have at least one original registered direct witness".into());
        }
        let mut sides=BTreeSet::new();
        for row in refs{
            b.charge(128,c)?;
            let side=count(&row["inputChart"])?;
            if !sides.insert(side){return Err("E_BINDING: repeated original chart source for one actual output face".into());}
            let origin=stages.get(side).ok_or("E_BINDING: exact independently retained source side")?;
            let old=count(&row["actualPatchFace"])?;
            let face=origin["geometry"]["triangles"].as_array().and_then(|r|r.get(old)).ok_or("E_BINDING: actual original retained face index")?;
            let expected=triangle(&origin["geometry"],face)?;
            if row["sourceFitPair"]!=origin["sourceFitPair"]||row["sourceFitBareSha256"]!=origin["sourceFitBareSha256"]
                ||origin["actualFaceEvidence"].as_array().and_then(|r|r.get(old))!=Some(&row["actualFaceEvidence"]){
                return Err("E_BINDING: original independently registered partial chart witness changed".into());
            }
            match row["relation"].as_str(){
                Some("exact-original-triangle")=>{
                    if side==1&&!reciprocal.is_null(){for point in expected{b.reserve(96)?;alternate_retained.insert(key(point));}}
                    if let (Some(authority),Some(indices))=(&rational,actual_rational_ids){
                        let original=[RationalVertex::from_binary64(expected[0],b,c)?,RationalVertex::from_binary64(expected[1],b,c)?,
                            RationalVertex::from_binary64(expected[2],b,c)?];
                        if !(0..3).any(|shift|(0..3).all(|k|authority.vertices[indices[k]]==original[(shift+k)%3])){
                            return Err("E_BINDING: an unchanged rational source facet differs beneath the displayed projection".into());
                        }
                    }
                    if complete_partitions.contains_key(&(side,old))||rational_partitions.contains_key(&(side,old))||!seen.insert((side,old))
                        ||!(0..3).any(|i|actual==[expected[i],expected[(i+1)%3],expected[(i+2)%3]]){
                        return Err("E_BINDING: partial body chart face did not carry its exact original oriented verified observations".into());
                    }
                },
                Some("reciprocal-registered-original-triangle") if side==1&&!reciprocal.is_null()=>{
                    let [primary_face,rotation]=observed_near.remove(&old)
                        .ok_or("E_BINDING: reciprocal match does not own this original alternate face")?;
                    let original=refs.iter().find(|r|r["inputChart"]==0&&r["relation"]=="exact-original-triangle")
                        .ok_or("E_BINDING: reciprocal support needs unchanged actual representative geometry")?;
                    if rotation>=3||count(&row["actualPrimaryCornerRotation"])?!=rotation||
                        count(&original["actualPatchFace"])?!=primary_face||!seen.insert((side,old)){
                        return Err("E_BINDING: reciprocal face orientation or incidence changed".into());
                    }
                    let row=stages[0]["geometry"]["triangles"].as_array().and_then(|v|v.get(primary_face))
                        .ok_or("E_BINDING: direct source representative face")?;
                    let p=triangle(&stages[0]["geometry"],row)?;
                    let aligned=std::array::from_fn::<_,3,_>(|i|p[(i+rotation)%3]);
                    if !(0..3).any(|i|actual==[aligned[i],aligned[(i+1)%3],aligned[(i+2)%3]]){
                        return Err("E_BINDING: near evidence does not own the retained oriented geometry".into());
                    }
                    use crate::owned_mechanics::interval::Range;
                    for (a,z) in aligned.into_iter().zip(expected){
                        let mut distance=Range::exact(0.);
                        for k in 0..3{
                            let diff=Range::exact(a[k]).sub(Range::exact(z[k]));
                            distance=distance.add(Range::exact(diff.low.abs().max(diff.high.abs())));
                        }
                        if !distance.defined||distance.high>admitted{return Err("E_BINDING: near source vertex exceeds its signed localization".into());}
                        if a!=z{b.reserve(96)?;alternate_changed.insert(key(z));}
                    }
                    let mut aligned_normals=false;
                    for axis in 0..3{
                        let project=|p:Point|[p[(axis+1)%3],p[(axis+2)%3]];
                        let a=crate::native_geometry::orientation_2d(aligned.map(project),b,c)?;
                        let z=crate::native_geometry::orientation_2d(expected.map(project),b,c)?;
                        if a!=std::cmp::Ordering::Equal&&z!=std::cmp::Ordering::Equal{
                            if a!=z{return Err("E_BINDING: reciprocal surface orientation reversed".into());}
                            aligned_normals=true;
                        }
                    }
                    if !aligned_normals{return Err("E_BINDING: unresolved oriented near source geometry".into());}
                },
                Some("reciprocal-registered-seam-rebound-triangle") if side==1&&!rebinding.is_null()=>{
                    let corrected=expected.map(|p|{
                        let tag=key(p);
                        if let Some(&moved)=seam_moves.get(&tag){used_moves.insert(tag);moved}else{p}
                    });
                    if !changed_faces.remove(&old)||corrected==expected||!seen.insert((side,old))||
                        !(0..3).any(|i|actual==[corrected[i],corrected[(i+1)%3],corrected[(i+2)%3]]){
                        return Err("E_BINDING: actual retained rebound triangle moved beyond its verified source seam".into());
                    }
                    let mut supported=false;
                    for axis in 0..3{
                        let project=|p:Point|[p[(axis+1)%3],p[(axis+2)%3]];
                        let a=crate::native_geometry::orientation_2d(expected.map(project),b,c)?;
                        let z=crate::native_geometry::orientation_2d(corrected.map(project),b,c)?;
                        if a!=std::cmp::Ordering::Equal&&z!=std::cmp::Ordering::Equal{
                            if a!=z{return Err("E_BINDING: observed rebound seam reverses original donor face".into());}
                            supported=true;
                        }
                    }
                    if !supported{return Err("E_BINDING: observed rebound donor orientation is unresolved".into());}
                },
                Some("exact-oriented-partition-of-original")=>{
                    if boundary_refinements>0{
                        b.charge(144,c)?;b.reserve(96)?;actual_refinements.insert((side,old));
                        for p in actual{
                            if expected.contains(&p){continue;}
                            let k=p.map(|v|if v==0.{0}else{v.to_bits()});
                            if !original_positions[1-side].contains(&k)||
                                !crate::native_geometry::exact_triangle_weights(p,expected,b,c)?
                                    .is_some_and(|weights|weights.contains(&[0.,0.])){
                                return Err("E_BINDING: retessellated seam must use an existing independent original vertex on the exact edge".into());
                            }
                        }
                    }
                    if seen.contains(&(side,old)){return Err("E_BINDING: an original chart cannot carry both a complete face and its subdivided copies".into());}
                    b.reserve(192)?;
                    if let Some(indices)=actual_rational_ids{
                        rational_partitions.entry((side,old)).or_default().push(indices);
                    }else{complete_partitions.entry((side,old)).or_default().push(actual);}
                },
                _=>return Err("E_BINDING: unsupported claimed partial chart geometry relation".into()),
            }
        }
        let first=*sides.iter().next().ok_or("E_BINDING: actual original chart incidence is nonempty")?;
        for &side in &sides{if side!=first{links.link(first,side,b,c)?;}}
        if verify_seams>0{
            let row=merged.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: reopened literal seam triangle")?;
            seam_faces.push([count(&row[0])?,count(&row[1])?,count(&row[2])?]);
            b.reserve(u64::try_from(sides.len())?.checked_mul(16).ok_or("E_LIMIT: reopened original seam owners")?)?;
            seam_sources.push(sides.into_iter().collect::<Vec<_>>());
        }
        let mut bytes=128u64;
        for row in refs{
            bytes=bytes.checked_add(crate::native_program::value_bytes(row,b.max_bytes.saturating_sub(b.live_bytes),0)?)
                 .ok_or("E_LIMIT: retained original chart evidence")?;
        }
        b.reserve(bytes)?;
        ids.push(count(&refs[0]["actualFaceEvidence"]["sourceCandidateFace"])?);
        result.push(Value::Array(refs.clone()));
    }
    for ((side,old),subdivision) in complete_partitions{
        b.charge(96,c)?;
        let original=&stages[side]["geometry"];
        let face=original["triangles"].as_array().and_then(|r|r.get(old)).ok_or("E_BINDING: exact source surface partition index")?;
        if !crate::native_geometry::exact_planar_partition(triangle(original,face)?,&subdivision,b,c)?||!seen.insert((side,old)){
            return Err("E_BINDING: original body triangle is not completely and exactly covered by its measured refined children".into());
        }
    }
    for ((side,old),subdivision) in rational_partitions{
        b.charge(96,c)?;
        let authority=rational.as_ref().ok_or("E_INVARIANT: retained exact rational original partition authority")?;
        let orig=&stages[side]["geometry"];
        let face=orig["triangles"].as_array().and_then(|v|v.get(old)).ok_or("E_BINDING: exact original rational partition source facet")?;
        let source=triangle(orig,face)?;
        let parent=[RationalVertex::from_binary64(source[0],b,c)?,RationalVertex::from_binary64(source[1],b,c)?,
            RationalVertex::from_binary64(source[2],b,c)?];
        let plane=RationalPlane::from_triangle(source,b,c)?;
        let partition=subdivision.iter().map(|f|f.map(|i|&authority.vertices[i])).collect::<Vec<_>>();
        b.reserve(u64::try_from(partition.len())?.checked_mul(96).ok_or("E_LIMIT: rational facet independent partition workspace")?)?;
        if !RationalVertex::exact_partition(parent.each_ref(),&partition,&plane,b,c)?||!seen.insert((side,old)){
            return Err("E_EVIDENCE: actual rational chart no longer exactly partitions its independently registered original facet".into());
        }
    }
    let total=stages.iter().try_fold(0usize,|sum,input|->Result<usize>{
        Ok(sum.checked_add(rows(&input["geometry"],"triangles")?).ok_or("E_LIMIT: actual joined original chart incidence")?)
    })?;
    if !observed_near.is_empty()||!changed_faces.is_empty()||used_moves.len()!=seam_moves.len()||
        used_moves.iter().any(|key|!alternate_changed.contains(key))||alternate_retained.iter().any(|key|alternate_changed.contains(key)){
        return Err("E_BINDING: reciprocal partial joining changed an exact extension seam or dropped a near witness".into());
    }
    if actual_refinements.len()!=boundary_refinements{
        return Err("E_BINDING: actual original-only seam partition count changed".into());
    }
    if verify_seams>0{
        let observed=links.link_exact_boundaries(&seam_faces,&seam_sources,b,c)?;
        if observed!=Some(verify_seams){
            return Err("E_BINDING: retained exact seam count does not match the reopened original face catalog".into());
        }
        let vertices=mesh["vertices"].as_array().ok_or("E_BINDING: actual reopened seam coordinates")?;
        b.reserve(u64::try_from(vertices.len())?.checked_mul(24).ok_or("E_LIMIT: independently reopened seam coordinates")?)?;
        let points=vertices.iter().map(tuple::<3>).collect::<Result<Vec<_>>>()?;
        let boundary=verify_attachment_topology(&seam_faces,&points,b,c)?
            .ok_or("E_EVIDENCE: reopened measured seam is not an oriented manifold")?;
        if boundary.len()!=count(&evidence["boundaryEdges"])?{
            return Err("E_BINDING: independently reopened measured seam boundary changed".into());
        }
        let tree=Bvh::build(seam_faces.len(),8,|i|Ok(seam_faces[i].map(|v|points[v])),b,c)?;
        if !tree.surface_intersections(&seam_faces,pair_limit,1,b,c)?.1.is_empty(){
            return Err("E_EVIDENCE: independently reopened exact seam intersects itself".into());
        }
    }
    if seen.len()!=total||!links.connected(){
        return Err("E_BINDING: joined chart lost original faces or lacks a connected independent overlap proof".into());
    }
    Ok((ids,result,rational))
}
fn pieces(visible:&Value,bare:&Value,assemblies:&Value,frame:&Value,s:&Settings,maximum_rational_error:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<Piece>>{
    let mut out=Vec::new();let mut vertices=s.vertices;let mut faces=s.faces;
    let regions=visible.as_array().ok_or("E_INTEGRITY: actual classified visible body regions")?;
    let mut replaced=BTreeSet::new();
    if let Some(patches)=assemblies["patches"].as_array(){
        for entry in patches{
            b.charge(32,c)?;
            let patch=&entry["attachment"];
            if patch["state"]!="independently-verified-measured-source-region"||patch["role"]!="body"{continue;}
            if out.len()>=s.parts{return Err("E_LIMIT: actual independent measured source region count".into());}
            let mut expected=BTreeSet::new();
            for id in patch["wholeSourceRegionsReplaced"].as_array().ok_or("E_BINDING: actual complete body-region replacements")?{
                b.charge(32,c)?;b.reserve(128)?;
                let index=count(id)?;
                let region=regions.get(index).ok_or("E_BINDING: original classified body-region replacement")?;
                if region["hypothesis"]!="body"||!replaced.insert(index){return Err("E_BINDING: an actual original body region cannot be replaced twice or by equipment".into());}
                for face in region["sourceFaceIndices"].as_array().ok_or("E_BINDING: replaced original body faces")?{
                    b.charge(16,c)?;b.reserve(96)?;expected.insert(count(face)?);
                }
            }
            let authority=patch["sourceFaceAuthority"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact source face partition of measured body region")?;
            let mut actual=BTreeSet::new();
            for row in authority{
                b.charge(32,c)?;
                match row["kind"].as_str(){
                    Some("exact-whole-face-refinement")=>{b.reserve(96)?;actual.insert(count(&row["face"])?);},
                    Some("measured-child")=>{if expected.contains(&count(&row["face"])?){return Err("E_BINDING: measured body child duplicates a retained whole parent".into());}},
                    _=>return Err("E_BINDING: exact source face authority of measured body region".into()),
                }
            }
            if expected!=actual{return Err("E_BINDING: entire source region must survive its independently refined replacement".into());}
            let indices=source_face_indices(&patch["sourceFaceAuthority"],Some("face"),b,c)?;
            let seed=*indices.iter().min().ok_or("E_BINDING: measured source region original face")?;
            b.reserve(512)?;
            let mut piece=Piece::read("visible-measured-region-body",count(&entry["mixedRegionIndex"])?,seed,&patch["native"],None,
                indices,frame,&mut vertices,&mut faces,b,c)?;
            let weighted=patch["sourceVertexAuthority"].as_array().filter(|v|v.len()==piece.vertices.len())
                .ok_or("E_BINDING: actual exact measured source weighted vertex correspondence")?;
            let n=count(&patch["sourceVertexAuthorityDenominator"])?;
            if n==0{return Err("E_BINDING: actual measured source dyadic weight denominator".into());}
            let resident=crate::native_program::value_bytes(&patch["sourceVertexAuthority"],b.max_bytes.saturating_sub(b.live_bytes),0)?
                .checked_add(crate::native_program::value_bytes(&patch["sourceFaceAuthority"],b.max_bytes.saturating_sub(b.live_bytes),0)?)
                .ok_or("E_LIMIT: retained original body-region authority")?;
            b.reserve(resident)?;b.charge(resident.div_ceil(16)+1,c)?;
            piece.measured_vertex_authority=Some((n,weighted.clone()));
            piece.partial_face_incidence=Some(authority.clone());
            out.push(piece);
        }
    }
    for (i,region) in regions.iter().enumerate(){
        b.charge(16,c)?;
        if region["hypothesis"]!="body"||replaced.contains(&i){continue;}
        if out.len()>=s.parts{return Err("E_LIMIT: actual independent body source regions".into());}
        b.reserve(512)?;
        let indices=source_face_indices(&region["sourceFaceIndices"],None,b,c)?;
        out.push(Piece::read("visible-shared-body",i,count(&region["regionSeedSourceFace"])?,&region["native"],
            Some(&region["sourceVertexIndices"]),indices,frame,&mut vertices,&mut faces,b,c)?);
    }
    if bare["state"]=="independently-supported-editable-open-bare-body-counterpart"{
        let primary=bare["patches"].as_array().ok_or("E_INTEGRITY: actual measured bare body patches")?;
        let mut patches=Vec::new();
        b.reserve(u64::try_from(primary.len())?.checked_mul(24).ok_or("E_LIMIT: actual measured native bare body primary references")?)?;
        patches.extend(primary.iter().enumerate().map(|(i,patch)|(patch,Some(i),None)));
        let mut partial_merges=BTreeMap::new();
        if let Some(merges)=bare["multiViewSupplement"]["partialExactSupportMerges"].as_array(){
            for merged in merges{
                b.charge(32,c)?;b.reserve(128)?;
                let a=count(&merged["primary"]["primaryPatch"])?;
                if a>=primary.len()||partial_merges.insert(a,merged).is_some(){
                    return Err("E_BINDING: independently joined chart must have one exact primary input".into());
                }
            }
        }
        let mut reconciliation_ids=BTreeMap::new();
        if let Some(reconciliations)=bare["multiViewSupplement"]["exactSupportReconciliations"].as_array(){
            for (i,record) in reconciliations.iter().enumerate(){
                b.charge(32,c)?;b.reserve(128)?;
                let rep=&record["representative"];
                let key=if !rep["primaryPatch"].is_null(){(Some(count(&rep["primaryPatch"])?),None)}
                    else{(None,Some((count(&rep["chart"])?,count(&rep["patch"])?)))};
                if reconciliation_ids.insert(key,i).is_some(){
                    return Err("E_INTEGRITY: exactly one measured regional support group per geometry representative".into());
                }
            }
        }
        let mut cross_verified_ids=BTreeMap::new();
        if let Some(groups)=bare["multiViewSupplement"]["crossVerifiedNearSupportReconciliations"].as_array(){
            for (i,record) in groups.iter().enumerate(){
                b.charge(32,c)?;b.reserve(128)?;
                let rep=&record["representative"];
                let key=if !rep["primaryPatch"].is_null(){(Some(count(&rep["primaryPatch"])?),None)}
                    else{(None,Some((count(&rep["chart"])?,count(&rep["patch"])?)))};
                if cross_verified_ids.insert(key,i).is_some(){
                    return Err("E_INTEGRITY: exactly one reciprocal regional support proof per body surface representative".into());
                }
            }
        }
        if matches!(bare["multiViewSupplement"]["state"].as_str(),
            Some("independent-disjoint-supplemental-bare-body-available"|"independently-checked-nonmatching-surface-fusion"))&&
            bare["multiViewSupplement"]["patches"].as_array().is_some_and(|v|!v.is_empty()){
            let alternates=bare["alternateFitCharts"].as_array().ok_or("E_INTEGRITY: exact measured alternate fit charts")?;
            let locators=bare["multiViewSupplement"]["patches"].as_array().ok_or("E_INTEGRITY: actual independently separated alternate native patches")?;
            b.reserve(u64::try_from(locators.len())?.checked_mul(96).ok_or("E_LIMIT: actual measured supplemental native geometry references")?)?;
            let mut seen=BTreeSet::new();
            for entry in locators{
                b.charge(32,c)?;
                let chart=count(&entry["chart"])?;let patch=count(&entry["patch"])?;
                let record=alternates.get(chart).and_then(|v|v["patches"].as_array()).and_then(|v|v.get(patch))
                    .ok_or("E_INTEGRITY: exact separately measured supplemental source geometry")?;
                if !seen.insert((chart,patch))||entry["sourceFitPair"]!=record["sourceFitPair"]||entry["sourceFitBareSha256"]!=record["sourceFitBareSha256"]
                    ||entry["sourceFitPair"].is_null()||entry["sourceFitBareSha256"].is_null(){
                    return Err("E_INTEGRITY: preserve exact distinct supplemental first-hit fit provenance".into());
                }
                patches.push((record,None,Some((chart,patch))));
            }
        }
        for (i,(patch,primary,alternate)) in patches.into_iter().enumerate(){
            if out.len()>=s.parts{return Err("E_LIMIT: actual independent body source regions".into());}
            b.reserve(512)?;
            let mut source=if let Some(receipt)=primary.and_then(|at|partial_merges.remove(&at)){
                let refs=if let Some(refs)=receipt.get("extensions"){
                    refs.as_array().filter(|v|!v.is_empty()&&v.len()<s.parts&&
                        bare["alternateFitCharts"].as_array().is_some_and(|s|v.len()<=s.len())&&v.first()==receipt.get("extension"))
                        .ok_or("E_BINDING: actual complete alternate chart locator group")?.as_slice()
                }else{std::slice::from_ref(&receipt["extension"])};
                if receipt["primary"]["sourceFitPair"]!=patch["sourceFitPair"]||receipt["primary"]["sourceFitBareSha256"]!=patch["sourceFitBareSha256"]{
                    return Err("E_BINDING: exact original registered primary body chart locator".into());
                }
                let mut stages=vec![patch];
                let mut fits=BTreeSet::new();let mut media=BTreeSet::new();
                fits.insert(patch["sourceFitPair"].as_str());media.insert(patch["sourceFitBareSha256"].as_str());
                for locator in refs{
                    b.charge(64,c)?;
                    let chart=count(&locator["chart"])?;let ordinal=count(&locator["patch"])?;
                    let extension=bare["alternateFitCharts"].as_array().and_then(|v|v.get(chart))
                        .and_then(|v|v["patches"].as_array()).and_then(|v|v.get(ordinal))
                        .ok_or("E_BINDING: actual measured partial extension input")?;
                    let fit=extension["sourceFitPair"].as_str().ok_or("E_BINDING: original extension fit identity")?;
                    let original=extension["sourceFitBareSha256"].as_str().ok_or("E_BINDING: original extension media identity")?;
                    if locator["sourceFitPair"]!=fit||locator["sourceFitBareSha256"]!=original||
                        !fits.insert(Some(fit))||!media.insert(Some(original)){
                        return Err("E_BINDING: exact distinct registered partial body chart locators".into());
                    }
                    stages.push(extension);
                }
                let (indices,observations,rational)=rebind_partial(receipt,&stages,maximum_rational_error,s.pairs,b,c)?;
                let mut piece=Piece::read("measured-bare-counterpart",i,count(&patch["priorEquippedRegionSeedFace"])?,
                    &receipt["evidence"]["geometry"],None,indices,frame,&mut vertices,&mut faces,b,c)?;
                piece.closed_measured_topology=verify_closed_measured_piece(&piece,&receipt["evidence"],s.pairs,b,c)?;
                piece.partial_face_incidence=Some(observations);piece.rational_refinement=rational;piece
            }else{
                let indices=source_face_indices(&patch["actualFaceEvidence"],Some("sourceCandidateFace"),b,c)?;
                let family=if patch["checkedSurfaceFusion"]["schema"]=="asterion.character-checked-metric-surface-fusion/1"{
                    "observed-fused-bare-surface"
                }else{"measured-bare-counterpart"};
                Piece::read(family,i,count(&patch["priorEquippedRegionSeedFace"])?,&patch["geometry"],None,
                    indices,frame,&mut vertices,&mut faces,b,c)?
            };
            if let Some(fusion)=patch.get("checkedSurfaceFusion"){
                let fits=fusion["originalFits"].as_array().filter(|v|(2..=8).contains(&v.len()))
                    .ok_or("E_BINDING: bounded complete fused original fit bank")?;
                let originals=bare["unmodifiedPrimaryPatches"].as_array()
                    .ok_or("E_BINDING: original primary measured charts retained beneath multi-sheet fusion")?;
                let alternates=bare["alternateFitCharts"].as_array()
                    .ok_or("E_BINDING: every enrolled competing measured chart remains retained")?;
                let locators=fusion["originalFitLocators"].as_array().filter(|v|v.len()==fits.len())
                    .ok_or("E_BINDING: exact local original chart locators for fused body piece")?;
                let mut used=BTreeSet::new();let mut resolved_originals=Vec::new();
                for (i,(fit,locator)) in fits.iter().zip(locators).enumerate(){
                    b.charge(64,c)?;b.reserve(96)?;
                    let original=if i==0{
                        let part=count(&locator["primaryPatch"])?;
                        if Some(part)!=primary||locator.as_object().is_none_or(|v|v.len()!=1){
                            return Err("E_BINDING: exact published primary piece of a local nonmatching fusion".into());
                        }
                        originals.get(part).ok_or("E_BINDING: actual original primary patch in multi-sheet fusion")?
                    }else{
                        let chart=count(&locator["alternateChart"])?;
                        let part=count(&locator["alternatePatch"])?;
                        if !used.insert(chart)||locator.as_object().is_none_or(|v|v.len()!=2){
                            return Err("E_BINDING: distinct controlled source per local nonmatching fusion chart".into());
                        }
                        alternates.get(chart).and_then(|v|v["patches"].as_array()).and_then(|v|v.get(part))
                            .ok_or("E_BINDING: actual original patch in fused view")?
                    };
                    if i==0&&fusion["schema"]=="asterion.character-checked-nonprojective-surface-agreement/1"&&
                        (patch["geometry"]!=original["geometry"]||patch["actualFaceEvidence"]!=original["actualFaceEvidence"]||
                         patch["actualSourceVertexRays"]!=original["actualSourceVertexRays"]){
                        return Err("E_BINDING: a nonprojective folded original agreement cannot change its measured representative".into());
                    }
                    if fit["pair"]!=original["sourceFitPair"]||fit["originalSha256"]!=original["sourceFitBareSha256"]
                        ||original.get("priorEquippedRegionKey").unwrap_or(&original["priorEquippedRegionSeedFace"])
                            !=patch.get("priorEquippedRegionKey").unwrap_or(&patch["priorEquippedRegionSeedFace"]){
                        return Err("E_BINDING: reopened fusion proof does not identify the exact original regional charts in order".into());
                    }
                    resolved_originals.push(original);
                }
                if bare["multiViewSupplement"]["state"]!="independently-checked-nonmatching-surface-fusion"
                    ||fusion["coobservedFitBankConnected"]!=true||fusion["unobservedFilled"]!=false||fusion["heldoutUsedForProposals"]!=false{
                    return Err("E_BINDING: local vetted body surface needs a connected original fit bank and no unknown fills".into());
                }
                match fusion["schema"].as_str(){
                    Some("asterion.character-checked-metric-surface-fusion/1")=>{
                        if fusion["coobservedFitAdjacencyMasks"].as_array().is_none_or(|r|r.len()!=fits.len())||
                            fusion["completeProjectedOriginalFootprints"]!=true||count(&fusion["overlapFaces"])?==0||
                            fusion["actualOriginalTrianglePointAuthority"].as_array().is_none_or(|v|v.len()!=source.vertices.len()){
                            return Err("E_BINDING: fused measured local body surface must retain exact independent original support".into());
                        }
                    }
                    Some("asterion.character-checked-nonprojective-surface-agreement/1")=>{
                        if fusion["originalRepresentativeGeometryUnchanged"]!=true||fusion["completeOrientedBothDirections"]!=true||
                            fusion["actualReciprocalContinuousAndOriginalDepthWitnesses"].as_array()
                                .is_none_or(|r|r.len()!=fits.len()*(fits.len()-1)){
                            return Err("E_BINDING: actual original fold selection needs separate complete orientation and reciprocal evidence".into());
                        }
                    }
                    Some("asterion.character-checked-partial-folded-composition/1")=>{
                        super::bare_counterpart::reopen_partial_fold(patch,&resolved_originals,s.pairs,b,c)?;
                    }
                    _=>return Err("E_BINDING: recognized independently checked source surface reconciliation".into()),
                }
            }
            if !patch["sourceFitPair"].is_null(){
                let fusion=patch.get("checkedSurfaceFusion");
                if let Some(fusion)=fusion{
                    b.reserve(crate::native_program::value_bytes(fusion,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                }
                b.reserve(1024)?;
                source.bare_patch_incidence=Some(json!({"primaryPatch":primary,"alternateChartAndPatch":alternate,
                    "sourceFitPair":patch["sourceFitPair"],"sourceFitBareSha256":patch["sourceFitBareSha256"],
                    "priorEquippedRegionKey":patch.get("priorEquippedRegionKey").unwrap_or(&patch["priorEquippedRegionSeedFace"]),
                    "priorEquippedMeasuredSubregion":patch["priorEquippedMeasuredSubregion"],
                    "exactSupportReconciliationInMeasuredBareCounterpart":reconciliation_ids.get(&(primary,alternate)),
                    "crossVerifiedNearSupportInMeasuredBareCounterpart":cross_verified_ids.get(&(primary,alternate)),
                    "nonmatchingSourceSurfaceFusion":fusion}));
            }
            out.push(source);
        }
    }
    Ok(out)
}

type DirectedTriangle=[[Range;3];3];
fn rational_face_points(piece:&Piece,face:usize)->DirectedTriangle{
    piece.faces[face].map(|index|piece.rational_refinement.as_ref().map_or_else(
        ||piece.vertices[index].map(Range::exact),|authority|authority.bounds[index]))
}

#[derive(Clone,Copy)]
struct DirectedFaceBox{lo:Point,hi:Point}
impl DirectedFaceBox{
    fn read(p:DirectedTriangle)->Result<Self>{
        if p.iter().flatten().any(|r|!r.defined||!r.low.is_finite()||!r.high.is_finite()){
            return Err("E_EVIDENCE: finite independently enclosed Character face bounds".into());
        }
        Ok(Self{lo:std::array::from_fn(|k|p.iter().map(|v|v[k].low).fold(f64::INFINITY,f64::min)),
            hi:std::array::from_fn(|k|p.iter().map(|v|v[k].high).fold(f64::NEG_INFINITY,f64::max))})
    }
    fn overlaps(self,z:Self)->bool{(0..3).all(|k|self.hi[k]>=z.lo[k]&&z.hi[k]>=self.lo[k])}
}

// Rounded BVH bounds cannot rule out exact chart overlaps. This second
// pass uses directed original projection boxes to remove only candidates
// with strict separation; touching/tied bounds still reach the verifier.
fn sweep_directed_face_boxes(bounds:&[DirectedFaceBox],b:&mut Budget,c:&AtomicBool,
    mut candidate:impl FnMut(usize,usize,&mut Budget)->Result<bool>)->Result<()>{
    b.with_live_scope(|b|{
        if bounds.len()<2{return Ok(());}
        let n=u64::try_from(bounds.len())?;
        b.reserve(n.checked_mul(u64::try_from(std::mem::size_of::<usize>())?).ok_or("E_LIMIT: Character directed sweep order")?)?;
        let mut extent=DirectedFaceBox{lo:[f64::INFINITY;3],hi:[f64::NEG_INFINITY;3]};
        for f in bounds{
            b.charge(32,c)?;
            for k in 0..3{extent.lo[k]=extent.lo[k].min(f.lo[k]);extent.hi[k]=extent.hi[k].max(f.hi[k]);}
        }
        let axis=(0..3).max_by(|&a,&z|(extent.hi[a]*0.5-extent.lo[a]*0.5)
            .total_cmp(&(extent.hi[z]*0.5-extent.lo[z]*0.5))).ok_or("E_INVARIANT: Character source face sweep axes")?;
        b.charge(n.checked_mul(u64::from(n.ilog2()+1)*48).ok_or("E_LIMIT: actual directed Character face ordering")?,c)?;
        let mut order=Vec::new();order.try_reserve_exact(bounds.len())?;order.extend(0..bounds.len());
        order.sort_unstable_by(|&a,&z|bounds[a].lo[axis].total_cmp(&bounds[z].lo[axis]).then(a.cmp(&z)));
        for (i,&first) in order.iter().enumerate(){for &second in &order[i+1..]{
            b.charge(32,c)?;
            if bounds[second].lo[axis]>bounds[first].hi[axis]{break;}
            if bounds[first].overlaps(bounds[second])&&!candidate(first.min(second),first.max(second),b)?{return Ok(());}
        }}
        Ok(())
    })
}

fn retain_disputed_originals(pieces:&[Piece],invalid:&BTreeSet<(usize,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut originals=Vec::new();
    for &(domain,face) in invalid{
        b.charge(192,c)?;b.reserve(3072)?;
        let piece=&pieces[domain];
        let coordinates=rational_face_points(piece,face);
        let outer=DirectedFaceBox::read(coordinates)?;
        originals.push(json!({"comparisonPiece":domain,"comparisonTriangle":face,
            "source":source_receipt(pieces,Ref{domain,face}),
            "actualOriginalTriangleCoordinateEnclosuresMetres":coordinates.map(|corner|corner.map(|r|[r.low,r.high])),
            "outerBoxMetres":{"minimum":outer.lo,"maximum":outer.hi}}));
    }
    Ok(json!({"schema":"asterion.character-excluded-original-body-dispute-neighborhoods/1",
        "originals":originals,"enumerationComplete":true,"originalAlternativesRemainUnresolved":true,"canonicalMutation":false}))
}

fn verify_isolated_completion(candidate:&Value,pieces:&[Piece],grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let policy=&grant["disjointDisputeIsolation"];
    let maximum=size(&policy["maximumDirectedFaceBoxes"])?;
    let separation=positive(&policy["minimumOriginalDisputeSeparationMetres"])?;
    if policy["schema"]!="asterion.character-disjoint-measured-dispute-isolation/1"||maximum>131072||separation>1.{
        return Err("E_SCOPE: signed disjoint measured-original dispute isolation".into());
    }
    let report=&candidate["unresolvedMeasuredFaceNeighborhoods"];
    let Some(footprints)=report["originals"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=maximum)
        else{return Ok(None);};
    if report["schema"]!="asterion.character-excluded-original-body-dispute-neighborhoods/1"||
        report["enumerationComplete"]!=true||report["originalAlternativesRemainUnresolved"]!=true||
        report["canonicalMutation"]!=false||count(&candidate["facesExcludedForExactCrossDomainFindings"])?!=footprints.len(){
        return Ok(None);
    }
    let edit=grant["editableBody"].get("maximumEditDisplacementMetres").map(positive).transpose()?.unwrap_or(0.);
    let margin=Range::exact(separation).add(Range::exact(edit));
    if !margin.defined{return Err("E_LIMIT: actual calibrated original dispute and editable displacement clearance".into());}
    b.reserve(u64::try_from(footprints.len())?.checked_mul(192).ok_or("E_LIMIT: exact retained original disagreement regions")?)?;
    let pairs=candidate["conflicts"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or("E_INTEGRITY: actual original dispute pair bank")?;
    b.reserve(u64::try_from(pairs.len())?.checked_mul(384).ok_or("E_LIMIT: retained original dispute endpoint index")?)?;
    let mut endpoint=BTreeMap::new();
    for pair in pairs{
        if pair["state"]!="unresolved-exact-cross-domain-body-surface-contact-or-overlap"||pair["sourceAlternativesRetained"]!=true{
            return Ok(None);
        }
        for side in ["first","second"]{
            b.charge(64,c)?;
            let origin=&pair[side];
            let key=(count(&origin["comparisonPiece"])?,count(&origin["comparisonTriangle"])?);
            let source=&origin["originalSource"];
            if !source.is_object()||endpoint.insert(key,source).is_some_and(|old|old!=source){
                return Err("E_INTEGRITY: exact original dispute endpoint address is ambiguous".into());
            }
        }
    }
    if endpoint.len()!=footprints.len(){return Ok(None);}
    let mut occupied=BTreeSet::new();let mut boxes=Vec::new();
    for original in footprints{
        b.charge(256,c)?;
        let key=(count(&original["comparisonPiece"])?,count(&original["comparisonTriangle"])?);
        if !occupied.insert(key)||endpoint.get(&key).copied()!=Some(&original["source"]){
            return Err("E_INTEGRITY: original disputed triangle locator is absent, mismatched or duplicated".into());
        }
        let vertices=original["actualOriginalTriangleCoordinateEnclosuresMetres"].as_array().filter(|x|x.len()==3)
            .ok_or("E_INTEGRITY: actual original disputed triangle enclosure")?;
        let mut triangle=[[Range::exact(0.);3];3];
        for (i,row) in vertices.iter().enumerate(){
            let axes=row.as_array().filter(|a|a.len()==3).ok_or("E_INTEGRITY: actual disputed coordinate domain")?;
            for (k,axis) in axes.iter().enumerate(){let [lo,hi]=tuple::<2>(axis)?;triangle[i][k]=Range::interval(lo,hi);}
        }
        let old=DirectedFaceBox::read(triangle)?;
        let widest=&original["outerBoxMetres"];
        if tuple::<3>(&widest["minimum"])?!=old.lo||tuple::<3>(&widest["maximum"])?!=old.hi{
            return Err("E_INTEGRITY: retained dispute box differs from directed original triangle coordinates".into());
        }
        let padded=DirectedFaceBox{lo:std::array::from_fn(|i|Range::exact(old.lo[i]).sub(margin).low),
            hi:std::array::from_fn(|i|Range::exact(old.hi[i]).add(margin).high)};
        if padded.lo.iter().chain(&padded.hi).any(|x|!x.is_finite()){return Ok(None);}
        boxes.push(padded);
    }
    let start=boxes.len();
    for part in pieces.iter().filter(|p|p.family=="inferred-hidden-patch"||p.family==registration_collar::FAMILY){
        let n=part.faces.len();
        if boxes.len().checked_add(n).is_none_or(|n|n>maximum){return Ok(None);}
        b.reserve(u64::try_from(n)?.checked_mul(80).ok_or("E_LIMIT: bounded attachment versus original dispute surface")?)?;
        for face in 0..n{
            b.charge(96,c)?;
            boxes.push(DirectedFaceBox::read(rational_face_points(part,face))?);
        }
    }
    if boxes.len()==start{return Ok(None);}
    let mut unknown_overlap=false;
    sweep_directed_face_boxes(&boxes,b,c,|a,z,_|{
        // A global interval sweep proves separation against every original
        // conflicting alternative; no nominal vertex or sampled proximity
        // can exclude a continuous face from being near the new attachment.
        if a<start&&z>=start{unknown_overlap=true;Ok(false)}else{Ok(true)}
    })?;
    if unknown_overlap{return Ok(None);}
    let bytes=crate::native_program::value_bytes(report,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes.checked_add(4096).ok_or("E_LIMIT: retain isolated original geometry uncertainty")?)?;
    Ok(Some(json!({"schema":"asterion.character-partial-body-dispute-isolation/1",
        "state":"new-inferred-and-collar-faces-separate-from-every-unresolved-original-dispute",
        "originalDisputeNeighborhoods":report,"candidateDigest":grant["candidateDigest"],
        "excludedOriginalFaces":start,"newAttachmentAndCollarFaces":boxes.len()-start,
        "minimumOriginalDisputeSeparationMetres":separation,"additionalImmutableSourceEditAllowanceMetres":edit,
        "allDirectedBoxesComparedForOverlap":true,"originalAlternativesRetainedButUnresolved":true,
        "wholeBodyCoverageCertified":false,"canonicalMutation":false})))
}

struct Conflict{tested:usize,pairs:Vec<[usize;2]>,refs:Vec<Ref>}
fn conflicts(pieces:&[Piece],s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Conflict>{
    let total=pieces.iter().try_fold(0usize,|sum,p|sum.checked_add(p.faces.len())).ok_or("E_LIMIT: combined actual body triangle domain")?;
    b.reserve(u64::try_from(total)?.checked_mul(96).ok_or("E_LIMIT: independent body cross-surface incidence")?)?;
    let mut refs=Vec::new();let mut vertices=Vec::new();let mut domains=Vec::new();
    let mut offset=0usize;
    for (domain,piece) in pieces.iter().enumerate(){
        for (face,&tri) in piece.faces.iter().enumerate(){
            b.charge(16,c)?;refs.push(Ref{domain,face});vertices.push(tri.map(|v|offset+v));domains.push(domain);
        }
        offset=offset.checked_add(piece.vertices.len()).ok_or("E_LIMIT: exact disjoint native body vertex indexing")?;
    }
    if pieces.len()<2{return Ok(Conflict{tested:0,pairs:Vec::new(),refs});}
    let tree=Bvh::build(total,4,|id|{
        let r=refs[id];let p=&pieces[r.domain];
        Ok(p.faces[r.face].map(|i|p.vertices[i]))
    },b,c)?;
    let (mut tested,mut pairs)=tree.cross_surface_intersections(&vertices,&domains,s.pairs,s.conflicts+1,b,c)?;
    let resident=tree.resident_bytes();drop(tree);b.release(resident);
    b.reserve(u64::try_from(pairs.capacity())?.checked_mul(u64::try_from(std::mem::size_of::<[usize;2]>())?)
        .ok_or("E_LIMIT: retained unresolved body region pair evidence")?)?;
    // The exact BVH returns oriented traversal order, not original ordinal order.
    // Normalize before merging; a reversed pair is not a second conflict.
    for pair in &mut pairs{b.charge(4,c)?;pair.sort_unstable();}
    if pairs.len()<=s.conflicts&&pieces.iter().any(|p|p.rational_refinement.is_some()){
        b.with_live_scope(|b|{
            b.reserve(u64::try_from(pairs.len())?.checked_mul(128).ok_or("E_LIMIT: retained rational cross-domain hit index")?)?;
            let known=pairs.iter().copied().collect::<BTreeSet<_>>();
            b.reserve(u64::try_from(refs.len())?.checked_mul(64).ok_or("E_LIMIT: actual directed body face projections")?)?;
            let mut directed=Vec::new();directed.try_reserve_exact(refs.len())?;
            for r in &refs{
                b.charge(96,c)?;
                directed.push(DirectedFaceBox::read(rational_face_points(&pieces[r.domain],r.face))?);
            }
            sweep_directed_face_boxes(&directed,b,c,|i,j,b|{
                let a=refs[i];let z=refs[j];let first=&pieces[a.domain];let second=&pieces[z.domain];
                if a.domain==z.domain||first.rational_refinement.is_none()&&second.rational_refinement.is_none()||known.contains(&[i,j]){
                    return Ok(true);
                }
                tested=tested.checked_add(1).filter(|n|*n<=s.pairs).ok_or("E_LIMIT: actual rational body cross-domain pair grant")?;
                let [x,y,q]=rational_face_points(first,a.face);let [s0,t,u]=rational_face_points(second,z.face);
                let mut remaining=1;
                if !crate::owned_mechanics::verify_directed_shell_cell(&[x,y,q,s0,t,u],&[[0,1,2],[3,4,5]],1,&mut remaining,b,c)?{
                    pairs.push([i,j]);
                }
                Ok(pairs.len()<=s.conflicts)
            })
        })?;
    }
    Ok(Conflict{tested,pairs,refs})
}

struct Part{piece:usize,name:String,vertices:Vec<usize>,faces:Vec<[usize;3]>,source_local_faces:Vec<usize>,boundary:Vec<[usize;2]>}
fn extract(pieces:&[Piece],invalid:&BTreeSet<(usize,usize)>,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Vec<Part>>{
    let mut out=Vec::new();
    for (piece_id,piece) in pieces.iter().enumerate(){
        b.reserve(u64::try_from(piece.faces.len())?.checked_mul(1408).ok_or("E_LIMIT: exact partial body component extraction")?)?;
        let mut adjacency=vec![[None;3];piece.faces.len()];
        let mut edges=BTreeMap::<[usize;2],(usize,Option<usize>)>::new();
        for (face,ids) in piece.faces.iter().enumerate(){
            if invalid.contains(&(piece_id,face)){continue;}
            for k in 0..3{
                b.charge(48,c)?;
                let mut edge=[ids[k],ids[(k+1)%3]];edge.sort_unstable();
                if let Some((peer,mate))=edges.get_mut(&edge){
                    if mate.replace(face).is_some(){return Err("E_GEOMETRY: admitted source body part has nonmanifold edge incidence".into());}
                    let opposite=piece.faces[*peer];
                    let j=(0..3).find(|j|opposite[*j]==ids[(k+1)%3]&&opposite[(*j+1)%3]==ids[k])
                        .ok_or("E_GEOMETRY: actual body source shared-edge direction")?;
                    adjacency[face][k]=Some(*peer);adjacency[*peer][j]=Some(face);
                }else{edges.insert(edge,(face,None));}
            }
        }
        let mut visited=vec![false;piece.faces.len()];
        for seed in 0..piece.faces.len(){
            b.charge(24,c)?;
            if visited[seed]||invalid.contains(&(piece_id,seed)){continue;}
            if out.len()>=s.outputs{return Err("E_LIMIT: actual usable body component admission".into());}
            let mut queue=vec![seed];let mut domain=Vec::new();visited[seed]=true;
            while let Some(face)=queue.pop(){
                b.charge(32,c)?;domain.push(face);
                for &adjacent in adjacency[face].iter().flatten(){
                    if !visited[adjacent]{visited[adjacent]=true;queue.push(adjacent);}
                }
            }
            let len=u64::try_from(domain.len())?;
            b.charge(len.checked_mul(u64::from(u64::BITS-len.leading_zeros())+1).ok_or("E_LIMIT: native body face ordering")?,c)?;
            domain.sort_unstable();
            let mut map=BTreeMap::new();let mut vertices=Vec::new();let mut faces=Vec::new();let mut boundary=Vec::new();
            for &face in &domain{
                let mut local=[0;3];
                for (i,&vertex) in piece.faces[face].iter().enumerate(){
                    b.charge(48,c)?;
                    local[i]=*map.entry(vertex).or_insert_with(||{let i=vertices.len();vertices.push(vertex);i});
                }
                for k in 0..3{
                    if adjacency[face][k].is_none(){boundary.push([local[k],local[(k+1)%3]]);}
                }
                faces.push(local);
            }
            out.push(Part{piece:piece_id,name:format!("body-{}-{}-{seed}",piece.family,piece.source_object_index),
                vertices,faces,source_local_faces:domain,boundary});
        }
    }
    Ok(out)
}

fn coordinate_shift(original:Point,converted:Point)->f64{
    (0..3).fold(Interval::exact(0.),|value,k|{
        let diff=Interval::exact(original[k]).sub(Interval::exact(converted[k]));
        value.add(Interval::exact(diff.lo.abs().max(diff.hi.abs())))
    }).hi
}

fn retains_orientation(before:[Point;3],after:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for k in 0..3{
        let project=|p:Point|[p[(k+1)%3],p[(k+2)%3]];
        let original=orientation_2d(before.map(project),b,c)?;
        if original!=Ordering::Equal{return Ok(orientation_2d(after.map(project),b,c)?==original);}
    }
    Err("E_INTEGRITY: already admitted body source orientation is degenerate".into())
}

fn active_body_roots(decoded:&Value,count_expected:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let doc=&decoded["document"];
    let selector=count(&doc["scene"])?;
    let active=doc["scenes"].as_array().and_then(|v|v.get(selector)).ok_or("E_EXPORT: actual active independent body scene")?;
    let roots=active["nodes"].as_array().filter(|v|v.len()==count_expected)
        .ok_or("E_EXPORT: active scene does not place every independent body component")?;
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(count_expected)?.checked_add(64).ok_or("E_LIMIT: reopened body root incidence")?)?;
        let mut seen=vec![false;count_expected];
        for root in roots{
            b.charge(24,c)?;
            let prior=seen.get_mut(count(root)?).ok_or("E_EXPORT: foreign root in independent body scene")?;
            if std::mem::replace(prior,true){return Err("E_EXPORT: repeated independent body scene root".into());}
        }
        if seen.contains(&false){return Err("E_EXPORT: independent body node is not an active scene root".into());}
        Ok(())
    })
}

fn export(mesh:&Value,parts:&[Part],sources:&[Piece],scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let threshold=positive(&scope["maximumCoordinateShiftMetres"])?;
    let maximum_pairs=size(&scope["maximumReopenedIntersectionPairs"])?;
    let max_encoded=size(&scope["maximumEncodedBytes"])?;
    if threshold>0.01||maximum_pairs>16_777_216||max_encoded>64<<20{return Err("E_LIMIT: actual independent body GLB conversion scope".into());}
    let result=b.with_live_scope(|b|->Result<(Value,Value)>{
        let projection=rational_glb_projection(mesh,scope,b,c)?;
        if !projection.is_null(){
            b.reserve(1024)?;
            if projection["state"]!="directed-exact-rational-to-binary32-body-surface-projection"{
                return Ok((Value::Null,json!({"state":projection["state"],"exactRationalProjection":projection})));
            }
        }
        let mut predicted_shift=0f64;
        for part in parts{
            for id in &part.vertices{
                b.charge(32,c)?;
                let vertex=sources[part.piece].vertices[*id];
                let projected=vertex.map(|v|f64::from(v as f32));
                if projected.iter().any(|v|!v.is_finite()){
                    return Ok((Value::Null,json!({"state":"unavailable-body-glb-outside-finite-binary32-domain","component":part.name})));
                }
                let delta=coordinate_shift(vertex,projected);
                predicted_shift=predicted_shift.max(delta);
                if delta>threshold{
                    return Ok((Value::Null,json!({"state":"unavailable-body-glb-coordinate-shift","component":part.name,
                        "maximumAllowedShiftMetres":threshold,"actualShiftUpperMetres":delta})));
                }
            }
            for (face,&ids) in part.faces.iter().enumerate(){
                b.charge(32,c)?;
                let original=ids.map(|i|sources[part.piece].vertices[part.vertices[i]]);
                let projected=original.map(|p|p.map(|v|f64::from(v as f32)));
                if !retains_orientation(original,projected,b,c)?{
                    return Ok((Value::Null,json!({"state":"unavailable-body-glb-orientation-loss","component":part.name,"face":face})));
                }
            }
        }
        let raw=crate::native_program::value_bytes(mesh,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let codec_input=raw.checked_mul(4).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: admitted conventional body encoder simultaneous input buffers")?;
        b.reserve(codec_input)?;
        let mut input=serde_json::Map::new();input.insert("mesh".into(),mesh.clone());
        let artifact=owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"mesh"}),&Value::Object(input),b,c)?;
        b.release(codec_input);
        let n=artifact.pointer("/bytes/nativeBytes").and_then(Value::as_array).ok_or("E_INTEGRITY: actual independent body GLB bytes")?.len();
        if n>max_encoded{
            return Ok((Value::Null,json!({"state":"unavailable-body-glb-exceeds-admitted-encoded-bytes","actualBytes":n})));
        }
        let before_decode=b.live_bytes;
        let decoded=owned_codec::decode(&json!({"schema":"asterion.codec/1","format":"glb"}),&artifact,b,c)?;
        let retained_decode=b.live_bytes.checked_sub(before_decode).ok_or("E_INVARIANT: independent body codec residency")?;
        if decoded["sourceSha256"]!=artifact["sha256"]||decoded["skins"].as_array().is_none_or(|v|!v.is_empty())
            ||decoded["images"].as_array().is_none_or(|v|!v.is_empty())||decoded["animations"].as_array().is_none_or(|v|!v.is_empty()){
            return Err("E_INTEGRITY: reopened body export must be identical-byte geometry-only content".into());
        }
        let geometry=decoded["parts"].as_array().filter(|rows|rows.len()==parts.len()).ok_or("E_INTEGRITY: exact reopened body primitive population")?;
        let nodes=decoded["nodes"].as_array().filter(|rows|rows.len()==parts.len()).ok_or("E_INTEGRITY: exact reopened body node population")?;
        active_body_roots(&decoded,parts.len(),b,c)?;
        let mut all_positions=Vec::<[Point;3]>::new();let mut topology=Vec::<[usize;3]>::new();
        let mut source_topology=BTreeMap::new();let mut worst=0f64;
        let total_faces=parts.iter().try_fold(0usize,|n,part|n.checked_add(part.faces.len()).ok_or("E_LIMIT: reopened body faces"))?;
        b.reserve(u64::try_from(total_faces)?.checked_mul(256)
            .ok_or("E_LIMIT: full reopened body triangle geometry and original topology")?)?;
        all_positions.try_reserve_exact(total_faces)?;topology.try_reserve_exact(total_faces)?;
        for (ordinal,part) in parts.iter().enumerate(){
            b.charge(64,c)?;
            let source=&sources[part.piece];let actual=&geometry[ordinal];let node=&nodes[ordinal];
            if count(&actual["mesh"])?!=ordinal||count(&actual["primitive"])?!=0||actual["mode"]!="Triangles"
                ||count(&node["index"])?!=ordinal||count(&node["mesh"])?!=ordinal||node["name"]!=part.name
                ||!node["skin"].is_null()||node["children"].as_array().is_none_or(|v|!v.is_empty())
                ||node["matrix"]!=json!([[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]])
                ||tuple::<3>(&node["translation"])?!=[0.;3]||tuple::<3>(&node["scale"])?!=[1.;3]
                ||tuple::<4>(&node["rotation"])?!=[0.,0.,0.,1.]{
                return Err("E_INTEGRITY: reopened independent body geometry topology and world transform exactly prescribed".into());
            }
            let points=actual["vertices"].as_array().filter(|v|v.len()==part.vertices.len()).ok_or("E_INTEGRITY: complete reopened body vertex set")?;
            let indices=actual["indices"].as_array().filter(|v|v.len()==part.faces.len().saturating_mul(3))
                .ok_or("E_INTEGRITY: complete reopened oriented body incidence")?;
            let point_work=u64::try_from(points.len())?.checked_mul(96).ok_or("E_LIMIT: actual reopened body part vertex workspace")?;
            b.reserve(point_work)?;
            let mut reopened=Vec::new();reopened.try_reserve_exact(points.len())?;
            for (p,&old) in points.iter().zip(&part.vertices){
                b.charge(48,c)?;
                let measured=tuple::<3>(p)?;let original=source.vertices[old];
                let expected=original.map(|v|f64::from(v as f32));
                if measured!=expected{return Err("E_INTEGRITY: actual conventional body coordinate differs from declared binary32 projection".into());}
                let delta=coordinate_shift(original,measured);
                if !delta.is_finite()||delta>threshold{
                    return Ok((Value::Null,json!({"state":"unavailable-body-glb-coordinate-shift","component":part.name,
                        "maximumAllowedShiftMetres":threshold,"actualShiftUpperMetres":delta})));
                }
                worst=worst.max(delta);reopened.push(measured);
            }
            for (face,&ids) in part.faces.iter().enumerate(){
                b.charge(96,c)?;
                for k in 0..3{if count(&indices[3*face+k])?!=ids[k]{return Err("E_INTEGRITY: actual conventional body face reordered or changed".into());}}
                let body_before=ids.map(|k|source.vertices[part.vertices[k]]);
                let body_after=ids.map(|k|reopened[k]);
                if !retains_orientation(body_before,body_after,b,c)?{
                    return Ok((Value::Null,json!({"state":"unavailable-body-glb-orientation-loss","component":part.name,"face":face})));
                }
                let mut top=[0;3];
                for k in 0..3{
                    let key=(part.piece,part.vertices[ids[k]]);let next=source_topology.len();
                    top[k]=*source_topology.entry(key).or_insert(next);
                }
                all_positions.push(body_after);topology.push(top);
            }
            drop(reopened);b.release(point_work);
        }
        drop(decoded);b.release(retained_decode);
        if worst>predicted_shift{return Err("E_INTEGRITY: checked conventional displacement exceeded its preflight world-coordinate bound".into());}
        let tree=Bvh::build(all_positions.len(),4,|i|Ok(all_positions[i]),b,c)?;
        let (tested,found)=tree.surface_intersections(&topology,maximum_pairs,1,b,c)?;
        if !found.is_empty(){
            return Ok((Value::Null,json!({"state":"unavailable-body-glb-reopened-surface-conflict","actualTrianglePair":found[0]})));
        }
        let mut verification=json!({"state":"geometry-only-body-glb-independently-reopened","actualComponents":parts.len(),
            "actualReopenedTrianglePairsChecked":tested,"maximumWorldCoordinateShiftUpperMetres":worst,
            "preservesActualTriangleOrderAndMetricWorldPositions":true,"verifiedActiveWorldRoots":parts.len(),
            "certifiesAppearanceOrPhysicalClearance":false});
        if !projection.is_null(){verification["exactRationalProjection"]=projection;}
        Ok((artifact,verification))
    })?;
    let ext=crate::native_program::value_bytes(&result.0,b.max_bytes.saturating_sub(b.live_bytes),0)?
        .checked_add(crate::native_program::value_bytes(&result.1,b.max_bytes.saturating_sub(b.live_bytes),0)?)
        .ok_or("E_LIMIT: retained independently reopened body GLB artifact and receipt")?;
    b.reserve(ext)?;Ok(result)
}

// Independently enclose the original rational surface and the actual f32
// endpoint of the conventional conversion. A valid endpoint-only triangle
// check is not enough to preserve the exact source across rounding.
fn rational_glb_projection(mesh:&Value,scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let components=mesh["components"].as_array().ok_or("E_INTEGRITY: exact body components for conventional conversion")?;
    b.charge(u64::try_from(components.len())?.checked_mul(24).ok_or("E_LIMIT: reopened body rational component discovery")?,c)?;
    if !components.iter().any(|part|part.pointer("/sourceAuthority/rationalRefinement").is_some_and(|v|!v.is_null())){
        return Ok(Value::Null);
    }
    let threshold=positive(&scope["maximumCoordinateShiftMetres"])?;
    let pair_limit=size(&scope["maximumReopenedIntersectionPairs"])?;
    if threshold>0.01||pair_limit>16_777_216{return Err("E_LIMIT: independent rational body conversion bounds".into());}
    b.with_live_scope(|b|{
        let (total_points,total_faces)=components.iter().try_fold((0usize,0usize),|(vr,fr),part|->Result<_>{
            b.charge(32,c)?;
            let points=part["vertices"].as_array().ok_or("E_BINDING: actual stitched points")?;
            let faces=part["triangles"].as_array().ok_or("E_BINDING: actual stitched triangles")?;
            Ok((vr.checked_add(points.len()).ok_or("E_LIMIT: stitched point extent")?,
                fr.checked_add(faces.len()).ok_or("E_LIMIT: stitched face extent")?))
        })?;
        b.reserve(u64::try_from(total_points)?.checked_mul(96)
            .and_then(|v|v.checked_add(u64::try_from(total_faces).ok()?.checked_mul(48)?))
            .ok_or("E_LIMIT: actual directed original and binary32 body worksets")?)?;
        let mut points=Vec::<[Range;3]>::new();let mut faces=Vec::<[usize;3]>::new();let mut maximum_error=0f64;
        points.try_reserve_exact(total_points)?;faces.try_reserve_exact(total_faces)?;
        for part in components{
            b.charge(96,c)?;
            let displayed=part["vertices"].as_array().ok_or("E_BINDING: displayed stitched body coordinate population")?;
            let triangles=part["triangles"].as_array().ok_or("E_BINDING: stitched exact topology")?;
            let authority=&part["sourceAuthority"]["rationalRefinement"];
            let rational=if authority.is_null(){None}else{
                if authority["schema"]!="asterion.character-exact-rational-chart-refinement/1"||authority["completeDirectedShellProof"]!=true{
                    return Err("E_BINDING: actual retained exact rational body geometry authority".into());
                }
                Some(authority["exactVertices"].as_array().filter(|v|v.len()==displayed.len())
                    .ok_or("E_BINDING: every actual rational body vertex must survive conventional conversion preflight")?)
            };
            let base=points.len();
            for (i,shown) in displayed.iter().enumerate(){
                b.charge(128,c)?;
                let shown=tuple::<3>(shown)?;
                let bounds=if let Some(exact)=rational{
                    b.with_live_scope(|b|{
                        let original=RationalVertex::read(&exact[i],b,c)?;
                        let (presentation,directed)=original.presentation(b,c)?;
                        if presentation!=shown{return Err("E_BINDING: actual independently reopened rational presentation changed".into());}
                        Ok(directed)
                    })?
                }else{shown.map(|v|[v;2])};
                let projected=shown.map(|v|f64::from(v as f32));
                if projected.iter().any(|v|!v.is_finite()){
                    return Ok(json!({"state":"unavailable-body-glb-rational-projection-outside-finite-binary32"}));
                }
                let mut shift=Range::exact(0.);
                let mut hull=[Range::exact(0.);3];
                for k in 0..3{
                    let [a,z]=bounds[k];let next=projected[k];
                    hull[k]=Range::interval(a.min(next),z.max(next));
                    if a==next&&z==next{continue;}
                    let delta=Range::interval(a,z).sub(Range::exact(next));
                    if !delta.defined{return Err("E_NUMERIC: rational-to-binary32 actual body distance enclosure".into());}
                    shift=shift.add(Range::exact(delta.low.abs().max(delta.high.abs())));
                }
                if !shift.defined||shift.high>threshold{
                    return Ok(json!({"state":"unavailable-body-glb-exact-rational-coordinate-shift","maximumAllowedShiftMetres":threshold,
                        "actualShiftUpperMetres":shift.high}));
                }
                maximum_error=maximum_error.max(shift.high);
                points.push(hull);
            }
            for triangle in triangles{
                b.charge(48,c)?;
                let row=triangle.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual stitched original triangular incidence")?;
                let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                if ids.iter().any(|i|*i>=displayed.len()){return Err("E_BINDING: actual stitched original vertex domain".into());}
                faces.push(ids.map(|v|base+v));
            }
        }
        let mut remaining=pair_limit;
        if !crate::owned_mechanics::verify_directed_shell_cell(&points,&faces,pair_limit,&mut remaining,b,c)?{
            return Ok(json!({"state":"unavailable-body-glb-unresolved-exact-rational-to-binary32-surface-proof"}));
        }
        Ok(json!({"state":"directed-exact-rational-to-binary32-body-surface-projection",
            "maximumExactWorldCoordinateShiftUpperMetres":maximum_error,
            "actualDirectedProjectionPairChecks":pair_limit-remaining,"actualRetainedTriangleCount":faces.len()}))
    })
}

fn export_stitched(mesh:&Value,s:&Settings,scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    // Adapt the exact already checked native stitched component domain to
    // the same encoder + independent reopened-byte geometry proof. Its
    // source-lineage maps stay with the native result, never with the GLB.
    let result=b.with_live_scope(|b|->Result<(Value,Value)>{
        let components=mesh["components"].as_array().filter(|v|!v.is_empty()&&v.len()<=s.outputs)
            .ok_or("E_INTEGRITY: exact native stitched components for conventional export")?;
        let mut sources=Vec::new();let mut parts=Vec::new();let mut remaining_vertices=s.vertices;let mut remaining_faces=s.faces;
        for (ordinal,part) in components.iter().enumerate(){
            b.charge(32,c)?;
            let name=part["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_INTEGRITY: exact native stitched component identity")?;
            let n=part["triangles"].as_array().map(Vec::len).ok_or("E_INTEGRITY: actual oriented stitched triangles")?;
            b.reserve(u64::try_from(n)?.checked_mul(96).and_then(|v|v.checked_add(1024))
                .ok_or("E_LIMIT: admitted conventional stitched primitive incidence")?)?;
            let bytes=crate::native_program::value_bytes(part,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_add(512).ok_or("E_LIMIT: exact stitched conventional adapter input")?)?;
            let source=Piece::read("checked-stitched-body",ordinal,ordinal,
                &json!({"frame":mesh["frame"],"units":mesh["units"],"vertices":part["vertices"],"triangles":part["triangles"]}),
                None,(0..n).collect(),&mesh["frame"],&mut remaining_vertices,&mut remaining_faces,b,c)?;
            b.release(bytes+512);
            parts.push(Part{piece:ordinal,name:name.to_string(),vertices:(0..source.vertices.len()).collect(),
                faces:source.faces.clone(),source_local_faces:Vec::new(),boundary:Vec::new()});
            sources.push(source);
        }
        let (artifact,mut verification)=export(mesh,&parts,&sources,scope,b,c)?;
        verification["sourceSurface"]=json!("exact-measured-seam");Ok((artifact,verification))
    })?;
    let retained=crate::native_program::value_bytes(&result.0,b.max_bytes.saturating_sub(b.live_bytes),0)?
        .checked_add(crate::native_program::value_bytes(&result.1,b.max_bytes.saturating_sub(b.live_bytes),0)?)
        .ok_or("E_LIMIT: retained conventional stitched bytes and independent reopen proof")?;
    b.reserve(retained)?;Ok(result)
}

/// The same independent codec and reopened-world-geometry proof is shared
/// with observed equipment. The native source remains an element, not body.
pub(super) fn export_equipment_geometry(mesh:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let s=Settings::read_kind(policy,"asterion.character-independent-equipment-composition-policy/1")?;
    let (artifact,mut proof)=export_stitched(mesh,&s,&policy["glb"],b,c)?;
    if let Some(state)=proof["state"].as_str(){
        let state=if state=="geometry-only-body-glb-independently-reopened"{"geometry-only-equipment-glb-independently-reopened".to_string()}
            else{state.replace("unavailable-body-glb","unavailable-equipment-glb")};
        proof["state"]=json!(state);
    }
    proof["sourceSurface"]=json!("independently-measured-equipment");
    proof["wholeElementCoverageCertified"]=json!(false);
    Ok((artifact,proof))
}

pub(super) fn export_local_attachment(composition:&Value,membership:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let s=Settings::read(policy)?;
    if policy["localAttachmentGlb"].is_null()||policy["glb"].is_null(){
        return Err("E_SCOPE: independently enroll exact local Character attachment conventional conversion".into());
    }
    let result=b.with_live_scope(|b|->Result<Value>{
        let selected=super::attachment::selected_body(composition,&policy["localAttachmentGlb"],membership,b,c)?;
        if selected.is_null(){
            return Ok(json!({"glb":null,"glbVerification":{"state":"unavailable-no-exact-selected-local-character-attachment",
                "sourceSurface":"local-measured-attachment"}}));
        }
        let (glb,mut checked)=export_stitched(&selected,&s,&policy["glb"],b,c)?;
        b.reserve(768)?;
        checked["sourceSurface"]=json!("local-measured-attachment");
        checked["selectedAttachmentGeometrySha256"]=policy["localAttachmentGlb"]["measuredAttachmentGeometrySha256"].clone();
        checked["wholeCharacterCoverageCertified"]=json!(false);
        Ok(json!({"glb":glb,"glbVerification":checked}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(result)
}

pub(super) fn verify_attachment_topology(triangles:&[[usize;3]],vertices:&[Point],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Vec<[usize;2]>>>{
    exact_seam::verify_topology(triangles,vertices,b,c)
}

fn weighted_source<const N:usize>(weights:[Range;3],corners:[[Range;N];3])->Result<[[f64;2];N]>{
    let mut out=[[0.;2];N];
    for axis in 0..N{
        let value=(0..3).fold(Range::exact(0.),|a,k|a.add(weights[k].mul(corners[k][axis])));
        if !value.defined{return Err("E_NUMERIC: attached source interpolation escaped its directed enclosure".into());}
        out[axis]=[value.low,value.high];
    }
    Ok(out)
}

fn attached_body_samples(assembled:&Value,pieces:&[Piece],patches:&BTreeMap<usize,&Value>,samples:&Value,maximum:usize,
    pose:Option<&attached_pose::Observation<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=samples.as_array().filter(|r|r.len()<=maximum)
        .ok_or("E_LIMIT: admitted attached Character source locator count")?;
    if rows.is_empty(){return Ok(json!([]));}
    let components=assembled["nativeBody"]["components"].as_array().ok_or("E_INTEGRITY: actual attached component catalog")?;
    let maps=assembled["sourceMaps"].as_array().filter(|m|m.len()==components.len())
        .ok_or("E_INTEGRITY: attached source maps parallel the actual emitted components")?;
    let mut index=BTreeMap::new();
    for (i,(part,map)) in components.iter().zip(maps).enumerate(){
        b.charge(32,c)?;b.reserve(128)?;
        let name=part["id"].as_str().ok_or("E_INTEGRITY: actual emitted attachment component identity")?;
        if map["component"]!=name||index.insert(name,i).is_some(){
            return Err("E_INTEGRITY: distinct native components with exact parallel source maps".into());
        }
    }
    b.reserve(u64::try_from(rows.len())?.checked_mul(64).ok_or("E_LIMIT: attached locator row storage")?)?;
    let mut result=Vec::new();
    result.try_reserve_exact(rows.len())?;
    for row in rows{
        b.charge(448,c)?;b.reserve(4096)?;
        let name=row["component"].as_str().ok_or("E_TYPE: actual attached body component locator")?;
        let i=*index.get(name).ok_or("E_BINDING: attached locator does not identify a retained native component")?;
        let face=count(&row["face"])?;
        let (part,map)=(&components[i],&maps[i]);
        let actual=part["triangles"].as_array().and_then(|v|v.get(face))
            .ok_or("E_BINDING: attached locator must identify an actual retained face")?;
        let receipt=map["faceSources"].as_array().and_then(|v|v.get(face))
            .ok_or("E_INTEGRITY: attached locator cannot omit its actual source face")?;
        let src=count(&receipt["sourcePatchIndex"])?;
        let piece=pieces.get(src).ok_or("E_INTEGRITY: actual attached source chart index")?;
        let orig=count(&receipt["sourceFace"])?;
        let source_indices=*piece.faces.get(orig).ok_or("E_INTEGRITY: actual attached oriented source face index")?;
        if receipt["sourceKind"]!=piece.family||piece.face_source[orig]!=orig||
            receipt["originalFaceCornerCorrespondence"]["sourceVertexIndices"]!=json!(source_indices){
            return Err("E_INTEGRITY: attached locator original oriented face authority changed".into());
        }
        let coordinate=tuple::<3>(&row["barycentric"])?;
        if coordinate.iter().any(|v|!(0. ..=1.).contains(v)){
            return Err("E_TYPE: nonnegative attached locator barycentric coordinates".into());
        }
        let child=coordinate.map(Range::exact);
        let sum=child[0].add(child[1]).add(child[2]);
        if !sum.defined||sum.low<=0.||sum.low>1.+1e-12||sum.high<1.-1e-12{
            return Err("E_BINDING: attached locator barycentric partition of unity".into());
        }
        let child=child.map(|v|v.div(sum));
        let positions=part["vertices"].as_array().ok_or("E_INTEGRITY: actual attached output positions")?;
        let triangle=actual.as_array().filter(|v|v.len()==3).ok_or("E_INTEGRITY: exact attached triangular incidence")?;
        let source=source_indices.map(|k|piece.vertices[k]);
        let mut corners=[[[0.,0.];3];3];
        let mut displayed=[[Range::exact(0.);3];3];
        for (k,v) in triangle.iter().enumerate(){
            let point=tuple::<3>(positions.get(count(v)?).ok_or("E_INTEGRITY: actual attached corner index")?)?;
            corners[k]=exact_seam::source_corner_weights(point,source,b,c)?
                .ok_or("E_INTEGRITY: attached locator does not reopen onto its actual original chart")?;
            displayed[k]=point.map(Range::exact);
        }
        if receipt["originalFaceCornerCorrespondence"]["cornerBarycentricBounds"]!=json!(corners){
            return Err("E_INTEGRITY: attached source transition disagrees with independently reopened corner geometry".into());
        }
        let mut source_weights=[Range::exact(0.);3];
        for j in 0..3{for k in 0..3{
            let [low,high]=corners[k][j];
            source_weights[j]=source_weights[j].add(child[k].mul(Range::interval(low,high)));
        }}
        let actual_position=weighted_source(child,displayed)?;
        let original_positions=source_indices.map(|k|piece.rational_refinement.as_ref()
            .map_or_else(||piece.vertices[k].map(Range::exact),|authority|authority.bounds[k]));
        let original_position=weighted_source(source_weights,original_positions)?;
        if piece.rational_refinement.is_none()&&actual_position.iter().zip(original_position)
            .any(|(actual,original)|actual[0]>original[1]||original[0]>actual[1]){
            return Err("E_INTEGRITY: independently evaluated attached and original positions disagree".into());
        }
        let is_inferred=piece.family=="inferred-hidden-patch";
        let mut sample=json!({"component":name,"face":face,"sourceKind":piece.family,"sourcePatchIndex":src,
            "originalFace":orig,"originalFaceBarycentricBounds":source_weights.map(|v|[v.low,v.high]),
            "nativeWorldPositionBoundsMetres":actual_position,"originalWorldPositionBoundsMetres":original_position,
            "epistemic":if is_inferred{"inferred-supported-candidate"}else if piece.family==registration_collar::FAMILY{
                "independently-checked-original-measured-collar"}else{"retained-measured-original"},
            "uvBounds":null,"linearDiffuseBounds":null,"canonicalMutation":false});
        if is_inferred{
            let patch=patches.get(&src).ok_or("E_INTEGRITY: inferred locator missing its own retained completion chart")?;
            if let Some(chart)=patch.get("uv").filter(|v|!v.is_null()){
                let coordinates=chart.as_array().filter(|v|v.len()==piece.vertices.len())
                    .ok_or("E_INTEGRITY: actual independent inferred chart coordinate extent")?;
                let [a,z,q]=source_indices;
                let uv=[tuple::<2>(&coordinates[a])?,tuple::<2>(&coordinates[z])?,tuple::<2>(&coordinates[q])?];
                sample["uvBounds"]=json!(weighted_source(source_weights,uv.map(|v|v.map(Range::exact)))?);
            }
            if let Some(appearance)=patch.get("appearance").filter(|v|!v.is_null()){
                if appearance["schema"]!="asterion.character-surface-appearance/1"||appearance["kind"]!="vertex-diffuse-albedo"||
                    appearance["colorSpace"]!="linear-srgb"||appearance["interpolation"]!="barycentric"||
                    appearance["inferredVerticesNeverObserved"]!=true{
                    return Err("E_INTEGRITY: attached appearance must retain its admitted independent inference semantics".into());
                }
                let colors=appearance["valuePerVertex"].as_array().filter(|v|v.len()==piece.vertices.len())
                    .ok_or("E_INTEGRITY: actual independent inferred albedo extent")?;
                let [a,z,q]=source_indices;
                let rgb=[tuple::<3>(&colors[a])?,tuple::<3>(&colors[z])?,tuple::<3>(&colors[q])?];
                sample["linearDiffuseBounds"]=json!(weighted_source(source_weights,rgb.map(|v|v.map(Range::exact)))?);
            }
        }
        if let Some(pose)=pose{
            let ids=[count(&triangle[0])?,count(&triangle[1])?,count(&triangle[2])?];
            sample["alternatePose"]=pose.sample(i,face,ids,coordinate,child,is_inferred,b,c)?;
        }
        result.push(sample);
    }
    Ok(Value::Array(result))
}

pub(super) fn alternate_pose_originals(value:&Value)->impl Iterator<Item=&Value>{
    attached_pose::originals(value)
}

pub(super) fn editable_attachment_digest(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    attached_rig::original_attachment_digest(source,b,c)
}

pub(super) fn export_editable_reconstruction(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    editable_completion::export_portable(request,policy,b,c)
}

pub(super) fn edit_hidden_completion(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    editable_completion::edit(request,policy,b,c)
}

/// Compose only the actual completed, independently checked native patch
/// and a previously retained measured-body candidate. Reuse the exact
/// common-refinement assembler, but never its measured output authority.
// In the first E09 acquisition there is no prior BODY file. The signed
// owner scope names one actual composition root, and the original source
// identities emitted by both native producers must remain disjoint.
fn verify_genesis_attachment_originals(candidate:&Value,completed:&Value,request:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let measured=candidate["originalCapturePins"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: first-generation body has no native original capture roster")?;
    let capture=completed["retainedCompletionScope"]["sourceCaptureAuthority"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: first-generation hidden completion has no native original capture roster")?;
    b.with_live_scope(|b|{
        let mut old=BTreeSet::new();
        for row in measured{
            b.charge(32,c)?;b.reserve(96)?;
            let id=row.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact measured source identity")?;
            if !old.insert(id){return Err("E_INTEGRITY: duplicate measured source roster identity".into());}
        }
        let root=grant["evidenceRoot"].as_str().ok_or("E_EVIDENCE: exact measured body fit-pair root")?;
        if !old.contains(root){return Err("E_EVIDENCE: selected measured body root did not take part in this exact body composition".into());}
        for row in capture{
            let lineage=row["captureLineage"].as_array().filter(|v|!v.is_empty())
                .ok_or("E_EVIDENCE: exact hidden boundary, check and occluder capture work lineage")?;
            for identity in ["evidence","evidenceRoot","sourceWork","sourceMediaSha256","sourceGroup"]
                .into_iter().filter_map(|k|row.get(k)).chain(lineage.iter())
                .chain(["nativeDepth","nativeColor"].into_iter().flat_map(|key|
                    ["sourceRoot","sha256"].into_iter().filter_map(move |pin|row[key].get(pin)))){
                let id=identity.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact hidden geometry capture identity")?;
                b.charge(u64::try_from(id.len())?.checked_add(32).ok_or("E_LIMIT: original ancestry comparison")?,c)?;
                if old.contains(id){
                    return Err("E_EVIDENCE: separately enrolled hidden observations or target occluder reuse the measured body originals".into());
                }
            }
        }
        for row in request["vertices"].as_array().into_iter().flatten().chain(std::iter::once(&request["occlusionCapture"])){
            if let Some(group)=row.get("sourceGroup").filter(|v|!v.is_null()){
                let id=group.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact original hidden observation group")?;
                b.charge(u64::try_from(id.len())?.checked_add(32).ok_or("E_LIMIT: original ancestry comparison")?,c)?;
                if old.contains(id){return Err("E_EVIDENCE: hidden observation group reuses measured body acquisition".into());}
            }
        }
        Ok(())
    })
}

pub(super) fn attach_hidden_completion(completed:&Value,request:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        if grant["schema"]!="asterion.character-hidden-body-attachment-policy/1"||completed["state"]!="inferred-supported-candidate"||
            completed["canonicalMutation"]!=false||
            completed["targetOcclusionVerification"]["state"]!="independently-observed-target-foreground-over-supported-patch-interior"{
            return Err("E_SCOPE: actual independently supported inferred patch and enrolled body attachment".into());
        }
        let retained=&request["retainedBodyAttachment"];let candidate=&retained["candidate"];
        let mesh=&candidate["nativeBody"];let patch=&completed["representation"];
        let stitched=grant["bodySurface"]=="exact-measured-seam";
        let expected_schema=if stitched{"asterion.character-measured-exact-body-seam-assembly/1"}else{"asterion.character-independent-observed-body-composition/1"};
        let expected_state=if stitched{"independently-checked-exact-from-measured-body-seams"}else{"native-independent-partial-body-available"};
        if !matches!(grant["bodySurface"].as_str(),Some("exact-measured-seam"|"unstitched-independently-observed"))||
            candidate["schema"]!=expected_schema||candidate["state"]!=expected_state||candidate["canonicalMutation"]!=false||
            mesh["schema"]!="asterion.character-independent-observed-body-mesh/1"||mesh["space"]!="world"||mesh["deformation"]!="final"||
            mesh["units"]!="m"||patch["units"]!="m"||mesh["frame"]!=request["frame"]||patch["frame"]!=request["frame"]||
            retained["component"]!=grant["component"]||request["component"]!=grant["component"]||retained["evidenceRoot"]!=grant["evidenceRoot"]||
            mesh["characterForm"]!=grant["characterForm"]||mesh["registeredPoseSha256"]!=grant["registeredPoseSha256"]||
            mesh["bareConfigurationSha256"]!=grant["bareConfigurationSha256"]||
            super::body_rig::digest("K01-retained-measured-body-composition/v1",candidate,b,c)?!=grant["candidateDigest"].as_str().ok_or("E_SCOPE: signed retained body composition digest")?{
            return Err("E_BINDING: original independently retained measured body identity, pose, frame and exact content".into());
        }
        if grant["creatorGenesis"]==true{
            verify_genesis_attachment_originals(candidate,completed,request,grant,b,c)?;
        }
        if stitched&&(candidate["sourceObservationsRetained"]!=true||candidate["sourceGeometryMoved"]!=false||
            candidate["newBoundaryCaps"]!=false||candidate["unobservedAnatomyInferred"]!=false)||
            !stitched&&(candidate["isIndependentOfEquipmentGeometry"]!=true||candidate["rigOrMaterialsInferred"]!=false||
                candidate["newBoundaryCaps"]!=false){
            return Err("E_BINDING: only original measured body geometry may authorize inferred attachment".into());
        }
        let with_disputes=!stitched&&(candidate["facesExcludedForExactCrossDomainFindings"]!=0||
            candidate["conflicts"].as_array().is_none_or(|v|!v.is_empty()));
        let unresolved_disputes=||json!({"state":"unresolved-retained-measured-body-conflicts","nativeBody":null,
            "originalCandidateRetained":true,"canonicalMutation":false});
        if with_disputes&&grant["disjointDisputeIsolation"].is_null(){return Ok(unresolved_disputes());}
        let limits=&grant["geometry"];
        let max_parts=size(&limits["maximumSourceParts"])?;let mut remaining_vertices=size(&limits["maximumSourceVertices"])?;
        let mut remaining_faces=size(&limits["maximumSourceFaces"])?;let max_outputs=size(&limits["maximumOutputParts"])?;
        let verification_pairs=size(&limits["maximumVerificationPairs"])?;
        if max_parts>16384||remaining_vertices>524288||remaining_faces>1048576||max_outputs>16384||verification_pairs>16777216{
            return Err("E_LIMIT: bounded measured/inferred body assembly grant".into());
        }
        let rational_error=limits.get("maximumRationalProjectionErrorMetres").map(positive).transpose()?.unwrap_or(0.);
        let components=mesh["components"].as_array().filter(|v|!v.is_empty()&&v.len()<max_parts)
            .ok_or("E_LIMIT: actual retained measured body parts and inferred patch")?;
        let source_maps=if stitched{&candidate["sourceMaps"]}else{&candidate["partSourceEvidence"]};
        let maps=source_maps.as_array().filter(|v|v.len()==components.len()).ok_or("E_BINDING: complete retained measured body source maps")?;
        let mut pieces=Vec::new();let mut original_ids=BTreeSet::new();
        for (i,(part,authority)) in components.iter().zip(maps).enumerate(){
            b.charge(64,c)?;
            let id=part["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: stable retained measured body component")?;
            if !original_ids.insert(id)||authority["component"]!=part["id"]{
                return Err("E_BINDING: distinct retained measured source component and face provenance".into());
            }
            let n=part["triangles"].as_array().ok_or("E_BINDING: retained measured body incidence")?.len();
            let source=if stitched{&authority["faceSources"]}else{&authority["sourceFaceIndices"]};
            let vertex_source=if stitched{&authority["vertexSources"]}else{&authority["sourceVertexIndices"]};
            let vertex_count=part["vertices"].as_array().ok_or("E_BINDING: actual retained measured body positions")?.len();
            if source.as_array().is_none_or(|v|v.len()!=n)||vertex_source.as_array().is_none_or(|v|v.len()!=vertex_count){
                return Err("E_BINDING: complete retained measured body face and vertex authority extent".into());
            }
            let native=json!({"frame":mesh["frame"],"units":"m","vertices":part["vertices"],"triangles":part["triangles"]});
            let mut piece=Piece::read("retained-measured-body",i,i,&native,None,(0..n).collect(),&request["frame"],
                &mut remaining_vertices,&mut remaining_faces,b,c)?;
            if !part["sourceAuthority"]["rationalRefinement"].is_null(){
                let evidence=json!({"geometry":native,"rationalRefinement":part["sourceAuthority"]["rationalRefinement"]});
                piece.rational_refinement=reread_rational_refinement(&evidence,rational_error,verification_pairs,b,c)?;
            }
            pieces.push(piece);
        }
        let collar=if request["useRegisteredAttachmentCollar"]==true{
            if pieces.len().checked_add(2).is_none_or(|n|n>max_parts){
                return Err("E_LIMIT: admitted retained measured regions, collar and inferred patch parts".into());
            }
            let Some((source,evidence))=registration_collar::read(grant,request,pieces.len(),
                &mut remaining_vertices,&mut remaining_faces,b,c)?else{
                return Ok(json!({"state":"unresolved-independent-registered-collar-observation",
                    "nativeBody":null,"originalCandidateRetained":true,"canonicalMutation":false}));
            };
            pieces.push(source);Some(evidence)
        }else{None};
        let sampled=request.get("attachedBodySamples");
        let hidden_index=pieces.len();
        let mut patches=BTreeMap::<usize,&Value>::new();
        let mut completion_sources=Vec::new();
        let mut chart_digests=BTreeSet::new();
        let prior=&retained["priorHiddenCompletions"];let prior_grant=&grant["priorHiddenCompletions"];
        let prior_rows=if prior.is_null(){&[][..]}else{
            let rows=prior.as_array().ok_or("E_SCOPE: actual retained independent completion roster")?;
            let enrolled=prior_grant.as_array().ok_or("E_SCOPE: separately enrolled completion roster")?;
            if rows.is_empty()||rows.len()!=enrolled.len(){return Err("E_BINDING: complete immutable enrolled inference roster".into());}
            for (record,pin) in rows.iter().zip(enrolled){
                b.charge(128,c)?;
                let scope=&record["retainedCompletionScope"];
                let expected=pin["completionDigest"].as_str().ok_or("E_SCOPE: exact retained completion digest")?;
                if record["state"]!="inferred-supported-candidate"||record["canonicalMutation"]!=false||
                    record["targetOcclusionVerification"]["state"]!="independently-observed-target-foreground-over-supported-patch-interior"||
                    scope["schema"]!="asterion.character-retained-hidden-completion-scope/1"||scope["epistemic"]!="inferred-supported-candidate"||
                    scope["characterForm"]!=grant["characterForm"]||scope["component"]!=grant["component"]||
                    scope["registeredTargetStateSha256"]!=grant["registeredTargetStateSha256"]||scope["frame"]!=request["frame"]||
                    scope["units"]!="m"||scope["heldoutUsedForFitting"]!=false||scope["canonicalMutation"]!=false||
                    scope["sourceCaptureAuthority"].as_array().is_none_or(Vec::is_empty)||
                    super::body_rig::digest("K01-retained-independent-hidden-completion/v1",record,b,c)?!=expected{
                    return Err("E_BINDING: original independently retained same-target inference and its immutable source authority".into());
                }
            }
            rows.as_slice()
        };
        if pieces.len().checked_add(1).and_then(|n|n.checked_add(prior_rows.len())).is_none_or(|n|n>max_parts){
            return Err("E_LIMIT: aggregate measured, collar and independently inferred source parts".into());
        }
        for (ordinal,record) in std::iter::once(completed).chain(prior_rows.iter()).enumerate(){
            let patch=&record["representation"];let i=pieces.len();
            let n=patch["faces"].as_array().ok_or("E_BINDING: actual inferred patch incidence")?.len();
            let hidden=Piece::read("inferred-hidden-patch",i,i,patch,None,(0..n).collect(),
                &request["frame"],&mut remaining_vertices,&mut remaining_faces,b,c)?;
            let observed=patch["observedBoundary"].as_array().filter(|v|v.len()==hidden.vertices.len()).ok_or("E_BINDING: inferred original observed boundary")?;
            let anchored=patch["directlyMeasuredOrAnchored"].as_array().filter(|v|v.len()==hidden.vertices.len()).ok_or("E_BINDING: actual inferred patch vertex authority")?;
            let edges=b.with_live_scope(|b|exact_seam::verify_topology(&hidden.faces,&hidden.vertices,b,c))?;
            let Some(edges)=edges else{return Ok(json!({"state":"unresolved-inferred-patch-topology","nativeBody":null,"canonicalMutation":false}));};
            if edges.is_empty()||edges.iter().flatten().any(|i|observed[*i]!=true||anchored[*i]!=true){
                return Ok(json!({"state":"unresolved-inferred-patch-boundary-without-measured-anchors","nativeBody":null,"canonicalMutation":false}));
            }
            let chart_digest=super::body_rig::digest("K01-retained-inferred-source-chart/v1",patch,b,c)?;
            b.reserve(2048)?;
            if !chart_digests.insert(chart_digest.clone()){
                return Err("E_BINDING: the same inferred native chart cannot occur twice in one body".into());
            }
            patches.insert(i,patch);
            completion_sources.push(json!({"sourcePatchIndex":i,"representation":"independent-completion-result",
                "faceIndicesAddressOriginalPatch":true,"heldoutUsedForFitting":false,"patchMaterialAndUvRemainOnOriginalChart":true,
                "sourceChartDigest":chart_digest,"epistemic":"inferred-supported-candidate",
                "registeredTargetStateSha256":grant["registeredTargetStateSha256"],
                "retainedOriginal":if ordinal==0{Value::Null}else{prior_grant[ordinal-1].clone()}}));
            pieces.push(hidden);
        }
        let isolated=if with_disputes{
            let proof=b.with_live_scope(|b|verify_isolated_completion(candidate,&pieces,grant,b,c))?;
            let Some(proof)=proof else{return Ok(unresolved_disputes());};
            b.reserve(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            Some(proof)
        }else{None};
        let mut assembled=exact_seam::assemble(&pieces,&request["frame"],mesh,limits,max_outputs,b,c)?;
        if assembled["nativeBody"].is_null(){
            return Ok(json!({"state":"unresolved-exact-measured-inferred-body-attachment","nativeBody":null,
                "geometryDiagnostics":assembled,"originalCandidateRetained":true,"canonicalMutation":false}));
        }
        // Original face/vertex source maps are retained by exact digest
        // and local indices; patch chart/appearance/uncertainty stay on the
        // separate actual completion representation, not a fabricated merged rig.
        let mut pins=Vec::new();
        for (i,part) in components.iter().enumerate(){b.charge(16,c)?;b.reserve(384)?;pins.push(json!({"sourcePatchIndex":i,"component":part["id"]}));}
        assembled["retainedMeasuredBodySource"]=json!({"evidenceRoot":grant["evidenceRoot"],"candidateDigest":grant["candidateDigest"],
            "bodySurface":grant["bodySurface"],"sourceComponents":pins,"sourceFaceAndVertexIndicesAddressOriginalCandidate":true});
        if let Some(collar)=collar{assembled["registeredMeasuredCollar"]=collar;}
        if let Some(proof)=isolated{
            assembled["unresolvedOriginalGeometry"]=proof;
        }
        // Preserve the single-chart legacy receipt and its original digest
        // domain; multiple originals add a separately bound complete roster.
        let mut first=completion_sources.first().ok_or("E_INVARIANT: primary inferred source")?.clone();
        if first["sourcePatchIndex"]!=json!(hidden_index){return Err("E_INVARIANT: primary inferred chart index".into());}
        if let Some(row)=first.as_object_mut(){row.remove("retainedOriginal");}
        assembled["inferredPatchSource"]=first;
        if completion_sources.len()>1{
            assembled["inferredPatchSources"]=Value::Array(completion_sources);
        }
        assembled["sourceCorrespondence"]=json!({"schema":"asterion.character-attached-body-source-correspondence/1",
            "locator":"actual output component and oriented face, nonnegative barycentric coordinates",
            "availableInferredChartAndDiffuseUseOriginalChart":true,"measuredFacesDoNotAcquireInferredAppearance":true,
            "canonicalMutation":false});
        if let Some(requested)=sampled{
            let maximum=size(&limits["maximumSourceFaces"])?;
            let (found,coverage)=b.with_live_scope(|b|->Result<(Value,Value)>{
                let pose=if request["sampleAttachedBodyPose"]==true{
                    Some(attached_pose::Observation::read(&retained["poseObservation"],grant,request,mesh,&pieces,&assembled,b,c)?)
                }else{None};
                let found=attached_body_samples(&assembled,&pieces,&patches,requested,maximum,pose.as_ref(),b,c)?;
                let coverage=pose.as_ref().map(|p|p.coverage(&assembled,b,c)).transpose()?.unwrap_or(Value::Null);
                Ok((found,coverage))
            })?;
            b.reserve(crate::native_program::value_bytes(&found,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            assembled["attachedBodySamples"]=found;
            if !coverage.is_null(){
                b.reserve(crate::native_program::value_bytes(&coverage,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                assembled["attachedBodyPoseCoverage"]=coverage;
            }
        }
        if request["inspectAttachedBodyRigBinding"]==true{
            let correspondence=attached_rig::original_attachment_digest(&assembled,b,c)?;
            let geometry=super::body_rig::body_geometry_digest(&assembled["nativeBody"],b,c)?;
            b.reserve(1024)?;
            assembled["combinedRigBindingInputs"]=json!({"schema":"asterion.character-combined-body-rig-binding-inputs/1",
                "attachedRestGeometryDigest":geometry,"attachedSourceCorrespondenceDigest":correspondence,
                "originalMeasuredOrInferredAuthorityUnchanged":true,"poseVerificationClaimed":false,"canonicalMutation":false});
        }
        if request["verifyAttachedBodyRig"]==true{
            let verified=if !grant["rigPoseReadback"]["measuredRigExtension"].is_null(){
                match reconstructed_rig::extend(&assembled,mesh,&pieces,request,grant,b,c)?{
                    Some((rig,proof))=>{
                        let available=b.max_bytes.saturating_sub(b.live_bytes);
                        let resident=crate::native_program::value_bytes(&rig,available,0)?
                            .checked_add(crate::native_program::value_bytes(&proof,available,0)?)
                            .ok_or("E_LIMIT: measured original and proposed inferred rig coexistence")?;
                        b.reserve(resident)?;
                        let checked=attached_rig::verify_with_extension(&assembled,request,grant,Some((&rig,&proof)),b,c);
                        drop((rig,proof));b.release(resident);
                        checked?
                    },
                    None=>json!({"state":"unresolved-inferred-rig-without-complete-independent-measured-support",
                        "nativePosedBody":null,"nativeRiggedBody":null,"canonicalMutation":false,"heldoutUsedForFitting":false})
                }
            }else{attached_rig::verify(&assembled,request,grant,b,c)?};
            b.reserve(crate::native_program::value_bytes(&verified,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            assembled["combinedRigPoseVerification"]=verified;
        }
        assembled["combinedMaterialAndRigVerified"]=json!(false);
        if request["verifyAttachedBodyMaterial"]==true{
            let correspondence=attached_rig::original_attachment_digest(&assembled,b,c)?;
            let material=super::independent_body_appearance::verify_attached(&assembled,request,grant,&correspondence,b,c)?;
            assembled["combinedMaterialAndRigVerified"]=material["combinedMaterialAndRigVerified"].clone();
            assembled["combinedMaterialAndRig"]=material;
        }
        if request["prepareEditableAttachedBody"]==true{
            if request["verifyAttachedBodyMaterial"]!=true&&!grant["editableBody"]["restAppearance"].is_null(){
                let observed=super::independent_body_appearance::fit_editable_rest(&assembled,request,grant,b,c)?;
                b.reserve(crate::native_program::value_bytes(&observed,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                assembled["editableRestMaterial"]=observed;
            }
            let editable=b.with_live_scope(|b|{
                editable_completion::build(&assembled,&pieces,&patches,&grant["editableBody"],b,c)
            })?;
            b.reserve(crate::native_program::value_bytes(&editable,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            assembled["editableBody"]=editable;
        }
        if request["verifyAttachedBodyRig"]==true{
            let native=reconstructed_rig::ready_scene(&assembled,b,c)?;
            b.reserve(crate::native_program::value_bytes(&native,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            assembled["reconstructedRiggedScene"]=native;
        }
        assembled["measuredIdentityAuthorityUnchanged"]=json!(true);
        Ok(assembled)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
pub(super) fn compose(regions:&Value,bare:&Value,request:&Value,membership:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    compose_with_subregions(regions,bare,&Value::Null,2,request,membership,policy,b,c)
}

pub(super) fn compose_with_subregions(regions:&Value,bare:&Value,partial:&Value,n:usize,request:&Value,membership:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        let mut s=Settings::read(policy)?;
        let frame=&request["frame"];
        let assemblies=super::attachment::materialize_source_regions(partial,regions,n,s.pairs,&membership["existingEquipment"]["elementIdentity"],b,c)?;
        let assembly_pairs=assemblies.get("actualIndependentIntersectionPairs").map(count).transpose()?.unwrap_or(0);
        s.pairs=s.pairs.checked_sub(assembly_pairs).ok_or("E_LIMIT: actual measured source assembly consumed the body geometry pair grant")?;
        let maximum_rational_error=membership["bareCounterpart"].get("maximumExactPlanarProjectionErrorMetres").map(positive).transpose()?.unwrap_or(0.);
        let pieces=pieces(regions,bare,&assemblies,frame,&s,maximum_rational_error,b,c)?;
        let has_rational=pieces.iter().any(|piece|piece.rational_refinement.is_some());
        let mut stitched=if policy["exactSeamJoining"].is_null(){Value::Null}else{
            exact_seam::assemble(&pieces,frame,membership,&policy["exactSeamJoining"],s.outputs,b,c)?
        };
        if !stitched["nativeBody"].is_null(){
            let fingerprint=super::body_rig::body_geometry_digest(&stitched["nativeBody"],b,c)?;
            b.reserve(256)?;
            stitched["bindingGeometryDigest"]=json!(fingerprint);
        }
        if request["includeExactSeamJoinedBodyGlb"]==true{
            if policy["glb"].is_null()||policy["exactSeamJoining"].is_null(){
                return Err("E_SCOPE: separately request and enroll exact stitched Character geometry conventional export".into());
            }
            let (artifact,proof)=if stitched["nativeBody"].is_null(){
                (Value::Null,json!({"state":"unavailable-no-exact-measured-seam-surface","sourceSurface":"exact-measured-seam"}))
            }else{export_stitched(&stitched["nativeBody"],&s,&policy["glb"],b,c)?};
            stitched["glb"]=artifact;stitched["glbVerification"]=proof;
        }
        let dispute=conflicts(&pieces,&s,b,c)?;
        let mut invalid=BTreeSet::new();let mut pairs=Vec::new();
        for indices in dispute.pairs.iter().take(s.conflicts){
            b.charge(32,c)?;b.reserve(2048)?;
            let a=dispute.refs[indices[0]];let z=dispute.refs[indices[1]];
            invalid.insert((a.domain,a.face));invalid.insert((z.domain,z.face));
            let side=|r:Ref|{
                let source=source_receipt(&pieces,r);let mut all=source.clone();
                all["comparisonPiece"]=json!(r.domain);all["comparisonTriangle"]=json!(r.face);
                all["originalSource"]=source;all
            };
            pairs.push(json!({"first":side(a),"second":side(z),
                "state":"unresolved-exact-cross-domain-body-surface-contact-or-overlap","sourceAlternativesRetained":true}));
        }
        if dispute.pairs.len()>s.conflicts{
            return Ok(json!({"state":"unresolved-incomplete-cross-domain-body-conflict-enumeration","nativeBody":null,"glb":null,
                "knownConflicts":pairs,"exactSeamJoinedBody":stitched,"rawIndependentInputsRetained":true,"canonicalMutation":false,
                "actualMeasuredSourceRegionAssemblies":assemblies,"actualMeasuredRegionAssemblyPairsChecked":assembly_pairs,
                "actualIndependentBodyGeometryPairsConsumed":assembly_pairs+dispute.tested}));
        }
        let parts=extract(&pieces,&invalid,&s,b,c)?;
        let mut components=Vec::new();let mut receipts=Vec::new();
        for part in &parts{
            let source=&pieces[part.piece];
            b.charge(u64::try_from(part.vertices.len())?.checked_add(u64::try_from(part.faces.len())?).ok_or("E_LIMIT: native body representation product")?,c)?;
            let rational=source.rational_refinement.as_ref().map(|authority|->Result<Value>{
                let vertices=part.vertices.iter().map(|&v|authority.vertices[v].wire(b,c)).collect::<Result<Vec<_>>>()?;
                Ok(json!({"schema":"asterion.character-exact-rational-chart-refinement/1","exactVertices":vertices,
                    "maximumPortableProjectionErrorMetres":authority.maximum_error,"completeDirectedShellProof":true}))
            }).transpose()?;
            let mut component=json!({"id":part.name,"vertices":part.vertices.iter().map(|v|source.vertices[*v]).collect::<Vec<_>>(),
                "triangles":part.faces,"sourceAuthority":{"kind":source.family,"patch":source.source_object_index,
                    "regionSeed":source.region}});
            if let Some(authority)=rational{component["sourceAuthority"]["rationalRefinement"]=authority;}
            if let Some(topology)=source.closed_measured_topology.filter(|_|part.boundary.is_empty()&&part.source_local_faces.len()==source.faces.len()){
                component["closed"]=json!(true);
                component["sourceAuthority"]["reopenedMeasuredClosure"]=json!({"connectedShells":topology[0],
                    "boundaryLoops":topology[1],"totalGenus":topology[2],"syntheticCaps":false,
                    "outwardExactVolumeSign":true,"independentSurfaceIntersectionCheck":true});
            }
            components.push(component);
            let mut receipt=json!({"component":part.name,"sourceKind":source.family,"sourcePatchIndex":source.source_object_index,
                "sourceRegionSeed":source.region,"barePatchIncidence":source.bare_patch_incidence,
                "sourceVertexIndices":part.vertices.iter().map(|&v|source.vertex_source[v]).collect::<Vec<_>>(),
                "sourceFaceIndices":part.source_local_faces.iter().map(|&f|source.face_source[f]).collect::<Vec<_>>(),
                "actualPartialChartOriginalFaces":source.partial_face_incidence.as_ref().map(|map|
                    part.source_local_faces.iter().map(|f|&map[*f]).collect::<Vec<_>>()),
                "actualNativeBoundaryEdges":part.boundary});
            if let Some((denominator,weighted))=&source.measured_vertex_authority{
                receipt["sourceVertexAuthorityDenominator"]=json!(denominator);
                receipt["sourceVertexAuthority"]=json!(part.vertices.iter().map(|&v|&weighted[v]).collect::<Vec<_>>());
                receipt["sourceVertexIndicesAreLocalAssemblyIndices"]=json!(true);
            }
            receipts.push(receipt);
        }
        let mut native=if parts.is_empty(){Value::Null}else{json!({"schema":"asterion.character-independent-observed-body-mesh/1",
            "characterForm":membership["characterForm"],"frame":frame,"units":"m","space":"world","deformation":"final",
            "registeredPoseSha256":membership["registeredPoseSha256"],"bareConfigurationSha256":membership["bareConfigurationSha256"],
            "materials":[],"components":components})};
        let (glb,glb_status)=if request["includeIndependentBodyGlb"]==true{
            if native.is_null(){(Value::Null,json!({"state":"unavailable-no-independent-nonconflicting-body-geometry"}))}
            else{export(&native,&parts,&pieces,&policy["glb"],b,c)?}
        }else{(Value::Null,json!({"state":"not-requested"}))};
        let mut output=json!({"schema":"asterion.character-independent-observed-body-composition/1",
            "state":if native.is_null(){"unresolved-no-nonconflicting-supported-body-faces"}else{"native-independent-partial-body-available"},
            "characterForm":membership["characterForm"],"frame":frame,"registeredPoseSha256":membership["registeredPoseSha256"],
            "bareConfigurationSha256":membership["bareConfigurationSha256"],
            "isIndependentOfEquipmentGeometry":true,"sourceAlternativesRetained":true,"newSeamsWelded":false,"newBoundaryCaps":false,
            "rigOrMaterialsInferred":false,"wholeBodyCoverageCertified":false,"canonicalMutation":false,
            "actualCrossDomainTrianglePairsChecked":dispute.tested,"actualMeasuredRegionAssemblyPairsChecked":assembly_pairs,
            "actualIndependentBodyGeometryPairsConsumed":assembly_pairs+dispute.tested,
            "actualMeasuredSourceRegionAssemblies":assemblies,"facesExcludedForExactCrossDomainFindings":invalid.len(),
            "partSourceEvidence":receipts,"conflicts":pairs,"glbVerification":glb_status,"exactSeamJoinedBody":stitched});
        if !invalid.is_empty(){
            output["unresolvedMeasuredFaceNeighborhoods"]=retain_disputed_originals(&pieces,&invalid,b,c)?;
        }
        if has_rational&&!native.is_null(){
            let digest=super::body_rig::body_geometry_digest(&native,b,c)?;
            b.reserve(512)?;
            output["bindingGeometryDigest"]=json!(digest);
            output["bodyContainsIndependentlyRetainedRationalSource"]=json!(true);
        }
        output["nativeBody"]=native.take();output["glb"]=glb;Ok(output)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn inferred_body_attachment_preserves_original_faces_and_authority_through_exact_boundary_refinement(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let form="same-form";let pose="a".repeat(64);let bare="b".repeat(64);let target="c".repeat(64);
        let native=json!({"schema":"asterion.character-independent-observed-body-mesh/1","characterForm":form,
            "frame":"world","units":"m","space":"world","deformation":"final","registeredPoseSha256":pose,
            "bareConfigurationSha256":bare,"materials":[],"components":[{"id":"observed",
                "vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],
                "triangles":[[0,2,1],[0,1,3],[0,3,2]]}]});
        let measured=json!({"schema":"asterion.character-independent-observed-body-composition/1","state":"native-independent-partial-body-available",
            "canonicalMutation":false,"isIndependentOfEquipmentGeometry":true,"rigOrMaterialsInferred":false,"newBoundaryCaps":false,
            "nativeBody":native,"conflicts":[],"facesExcludedForExactCrossDomainFindings":0,
            "partSourceEvidence":[{"component":"observed","sourceFaceIndices":[3,4,5],"sourceVertexIndices":[0,1,2,3]}]});
        let digest=super::super::body_rig::digest("K01-retained-measured-body-composition/v1",&measured,&mut b,&c).unwrap();
        let grant=json!({"schema":"asterion.character-hidden-body-attachment-policy/1","bodySurface":"unstitched-independently-observed",
            "component":"body","characterForm":form,"registeredPoseSha256":pose,"bareConfigurationSha256":bare,
            "registeredTargetStateSha256":target,"candidateDigest":digest,"evidenceRoot":"original-body",
            "geometry":{"maximumSourceParts":8,"maximumSourceVertices":128,"maximumSourceFaces":128,"maximumOutputParts":8,
                "maximumSeamEdges":64,"maximumVerificationPairs":4096,"maximumBoundaryRefinementPairs":4096}});
        let request=json!({"frame":"world","component":"body","retainedBodyAttachment":{
            "component":"body","evidenceRoot":"original-body","candidate":measured}});
        let mut completed=json!({"state":"inferred-supported-candidate","canonicalMutation":false,
            "targetOcclusionVerification":{"state":"independently-observed-target-foreground-over-supported-patch-interior"},
            "representation":{"frame":"world","units":"m","vertices":[[1.,0.,0.],[0.5,0.5,0.],[0.,1.,0.],[0.,0.,1.]],
                "faces":[[0,1,3],[1,2,3]],"observedBoundary":[true,true,true,true],"directlyMeasuredOrAnchored":[true,true,true,true],
                "uv":[[0.,0.],[0.5,0.],[1.,0.],[0.,1.]],
                "appearance":{"schema":"asterion.character-surface-appearance/1","kind":"vertex-diffuse-albedo",
                    "colorSpace":"linear-srgb","interpolation":"barycentric","inferredVerticesNeverObserved":true,
                    "valuePerVertex":[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[0.5,0.5,1.]]}}});
        let mut inspect=request.clone();inspect["inspectAttachedBodyRigBinding"]=json!(true);
        let binding=attach_hidden_completion(&completed,&inspect,&grant,&mut b,&c).unwrap();
        assert_eq!(binding["combinedRigBindingInputs"]["poseVerificationClaimed"],false);
        assert!(super::super::super::digest_pin(&binding["combinedRigBindingInputs"]["attachedRestGeometryDigest"]).is_ok());
        assert!(super::super::super::digest_pin(&binding["combinedRigBindingInputs"]["attachedSourceCorrespondenceDigest"]).is_ok());
        let actual=attach_hidden_completion(&completed,&request,&grant,&mut b,&c).unwrap();
        assert_eq!(actual["state"],"independently-checked-inferred-patch-attached-to-retained-body");
        assert_eq!(actual["nativeBody"]["schema"],"asterion.character-inferred-composite-body-mesh/1");
        assert_eq!(actual["allInferredPatchBoundaryEdgesAttached"],true);
        assert_eq!(actual["allComponentsTopologicallyClosed"],true);
        assert_eq!(actual["wholeBodyCoverageCertified"],false);
        assert_eq!(actual["combinedMaterialAndRigVerified"],false);
        let sources=actual["sourceMaps"][0]["faceSources"].as_array().unwrap();
        assert_eq!(sources.iter().filter(|v|v["sourceKind"]=="inferred-hidden-patch").count(),2);
        assert_eq!(sources.iter().filter(|v|v["sourceKind"]=="retained-measured-body").count(),4);
        let measured_child=sources.iter().position(|v|v["sourceKind"]=="retained-measured-body"&&
            v["originalFaceExactlySubdivided"]==true).unwrap();
        assert!(sources[measured_child]["originalFaceCornerCorrespondence"]["cornerBarycentricBounds"]
            .as_array().unwrap().iter().any(|v|v==&json!([[0.,0.],[0.5,0.5],[0.5,0.5]])));
        let inferred=sources.iter().position(|v|v["sourceKind"]=="inferred-hidden-patch"&&v["sourceFace"]==0).unwrap();
        let name=actual["nativeBody"]["components"][0]["id"].as_str().unwrap();
        let mut sample_request=request.clone();
        sample_request["attachedBodySamples"]=json!([{"component":name,"face":inferred,"barycentric":[0.25,0.25,0.5]},
            {"component":name,"face":measured_child,"barycentric":[0.25,0.25,0.5]}]);
        let sampled=attach_hidden_completion(&completed,&sample_request,&grant,&mut b,&c).unwrap();
        let found=&sampled["attachedBodySamples"][0];
        let covers=|value:&Value,target:f64|value[0].as_f64().unwrap()<=target&&target<=value[1].as_f64().unwrap();
        assert!(covers(&found["uvBounds"][0],0.125)&&covers(&found["uvBounds"][1],0.5));
        assert!(found["linearDiffuseBounds"].as_array().unwrap().iter().all(|v|covers(v,0.5)));
        assert_eq!(found["epistemic"],"inferred-supported-candidate");
        assert_eq!(sampled["attachedBodySamples"][1]["epistemic"],"retained-measured-original");
        assert!(sampled["attachedBodySamples"][1]["linearDiffuseBounds"].is_null());

        let mut editable_request=request.clone();editable_request["prepareEditableAttachedBody"]=json!(true);
        let mut editable_grant=grant.clone();
        editable_grant["editableBody"]=json!({"schema":"asterion.character-editable-inferred-body-policy/1",
            "maximumChartProjectionChannelError":0.0001,"targetEdgeLengthMetres":0.1,
            "maximumEditDisplacementMetres":0.2,"maximumEditPairChecks":4096});
        let bound=attach_hidden_completion(&completed,&editable_request,&editable_grant,&mut b,&c).unwrap();
        let body=&bound["editableBody"];let drawable=&body["asset"];
        assert_eq!(body["state"],"editable-original-bound-inferred-native-body");
        assert_eq!(body["receiverTrainingRequired"],false);
        assert_eq!(body["canonicalMutation"],false);
        assert_eq!(drawable["components"][0]["vertices"],actual["nativeBody"]["components"][0]["vertices"]);
        assert_eq!(drawable["components"][0]["triangles"],actual["nativeBody"]["components"][0]["triangles"]);
        assert_eq!(body["appearanceCoverage"]["inferredDiffuseFaces"],2);
        assert_eq!(body["appearanceCoverage"]["unresolvedFaces"],4);
        assert_eq!(body["inferredEditRegions"],json!([])); // this particular full collar leaves no unknown movable vertex
        assert_eq!(drawable["components"][0]["faceMaterials"][measured_child],0);
        let indexed=count(&drawable["components"][0]["faceMaterials"][inferred]).unwrap();
        let paint=&drawable["materials"][indexed]["nativeDiffuseReflectance"];
        assert_eq!(paint["degree"],1);
        assert_eq!(paint["controlsLinearRGB"],json!([[0.5,0.5,1.],[0.,1.,0.],[1.,0.,0.]]));
        assert_eq!(body["faceEvidence"][0]["faces"][measured_child]["diffuseAuthority"],"unresolved");
        assert_eq!(body["faceEvidence"][0]["faces"][inferred]["anatomyAuthority"],"inferred-supported-anatomy");
        for (face,kind) in [(measured_child,"retained-original-measured-anatomy"),(inferred,"inferred-supported-anatomy")]{
            let lineage=&body["faceEvidence"][0]["faces"][face];
            let source=&body["originalGeometrySourcePatches"][count(&lineage["sourcePatchIndex"]).unwrap()];
            assert_eq!(source["kind"],kind);
            assert_eq!(lineage["originalFace"],bound["sourceMaps"][0]["faceSources"][face]["sourceFace"]);
            assert_eq!(lineage["originalFaceCornerCorrespondence"],
                bound["sourceMaps"][0]["faceSources"][face]["originalFaceCornerCorrespondence"]);
        }

        let mut interior=completed.clone();
        let patch=&mut interior["representation"];
        patch["vertices"]=json!([[1.,0.,0.],[0.5,0.5,0.],[0.,1.,0.],[0.,0.,1.],[0.3,0.3,0.46]]);
        patch["faces"]=json!([[0,1,4],[1,2,4],[2,3,4],[3,0,4]]);
        patch["observedBoundary"]=json!([true,true,true,true,false]);
        patch["directlyMeasuredOrAnchored"]=json!([true,true,true,true,false]);
        patch["uv"]=json!([[0.,0.],[0.5,0.],[1.,0.],[0.,1.],[0.4,0.4]]);
        patch["appearance"]["valuePerVertex"]=json!([[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[0.5,0.5,1.],[0.2,0.3,0.4]]);
        let editable=attach_hidden_completion(&interior,&editable_request,&editable_grant,&mut b,&c).unwrap();
        let body=&editable["editableBody"];
        let component=body["inferredEditRegions"][0]["component"].as_str().unwrap();
        let region=body["inferredEditRegions"][0]["faceLabels"][0].as_str().unwrap();
        let pin=super::super::body_rig::digest("K01-retained-editable-reconstructed-body/v1",body,&mut b,&c).unwrap();
        let policy=json!({"candidateDigest":pin});
        let mut edit=json!({"schema":"asterion.character-edit-inferred-reconstruction/1","candidate":body,
            "component":component,"region":region,"displacementMetres":[0.,0.,0.025],"fadeDistanceMetres":0.1});
        let adjusted=edit_hidden_completion(&edit,&policy,&mut b,&c).unwrap();
        assert_eq!(adjusted["changedNativeVertices"],1);
        assert_eq!(adjusted["canonicalMutation"],false);
        assert_eq!(adjusted["asset"]["materials"],body["asset"]["materials"]);
        assert_eq!(adjusted["asset"]["components"][0]["triangles"],body["asset"]["components"][0]["triangles"]);
        let receipt=&body["asset"]["surfaceConstruction"]["components"][0];
        for id in receipt["protectedVertices"].as_array().unwrap(){
            let i=count(id).unwrap();
            assert_eq!(body["asset"]["components"][0]["vertices"][i],adjusted["asset"]["components"][0]["vertices"][i]);
        }
        edit["region"]=json!("measured-protected");
        assert!(edit_hidden_completion(&edit,&policy,&mut b,&c).is_err());
        edit["region"]=json!(region);
        edit["displacementMetres"]=json!([0.,0.,0.25]);
        assert!(edit_hidden_completion(&edit,&policy,&mut b,&c).is_err());
        edit["candidate"]["asset"]["components"][0]["vertices"][0]=json!([0.1,0.,0.]);
        assert!(edit_hidden_completion(&edit,&policy,&mut b,&c).is_err());

        // A measured source rig stays tied to the measured body, not the
        // new inferred atlas. The combined pose sources contain original
        // metric observations of every final point and both sides of seams,
        // never the weight field that this operation must derive.
        let digest=|domain:&str,v:&Value,b:&mut Budget|super::super::body_rig::digest(domain,v,b,&c).unwrap();
        let geometry=&editable["nativeBody"];
        let geometry_digest=super::super::body_rig::body_geometry_digest(geometry,&mut b,&c).unwrap();
        let correspondence=attached_rig::original_attachment_digest(&editable,&mut b,&c).unwrap();
        let joint=|z:f64|json!({"id":"root","parent":null,"translation":[0.,0.,z],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let matrix=json!([[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]]);
        let catalog=digest("K01-measured-body-rig-catalog/v1",&json!({"joints":[joint(0.)],
            "inverse_bind_matrices":matrix,"matrixConvention":"row-major"}),&mut b);
        let mut measured_rig=native.clone();
        measured_rig["space"]=json!("rig-bind-world");
        measured_rig["matrixConvention"]=json!("row-major");
        measured_rig["restPoseSha256"]=json!(pose);
        measured_rig["joints"]=json!([joint(0.)]);
        measured_rig["inverse_bind_matrices"]=matrix;
        measured_rig["components"][0]["weights"]=json!([[1.],[1.],[1.],[1.]]);
        measured_rig["components"][0]["joint_indices"]=json!([[0],[0],[0],[0]]);
        let measured_geom=super::super::body_rig::body_geometry_digest(&native,&mut b,&c).unwrap();
        let recorded=json!({"state":"exact-body-rig-bound-to-independently-measured-alternate-poses",
            "canonicalMutation":false,"heldoutUsedForFitting":false,"rigAltered":false,"frame":"world",
            "characterForm":form,"restPoseSha256":pose,"bareConfigurationSha256":bare,"bindingGeometryDigest":measured_geom,
            "actualRigCatalogDigest":catalog,"nativeRiggedBody":measured_rig,"sourceRigCapturePins":["rest-fit-original","rest-heldout-original"]});
        let rig_pin=digest("K01-measured-rig-extension-source/v1",&recorded,&mut b);
        let observed_pose=|z:f64,b:&mut Budget|{
            let joints=json!([joint(z)]);
            let pose_pin=digest("K01-measured-body-alternate-local-pose/v1",&joints,b);
            let mut proof=Vec::new();
            for (part,map) in geometry["components"].as_array().unwrap().iter().zip(editable["sourceMaps"].as_array().unwrap()){
                let positions=part["vertices"].as_array().unwrap().iter().map(|p|{
                    let [x,y,a]=tuple::<3>(p).unwrap();
                    json!({"state":"observed-registered-metric","position":[x,y,a+z],"maximumPositionErrorMetres":1e-5})
                }).collect::<Vec<_>>();
                let mut ownership=vec![BTreeMap::<usize,usize>::new();positions.len()];
                for (face,row) in part["triangles"].as_array().unwrap().iter().zip(map["faceSources"].as_array().unwrap()){
                    let patch=count(&row["sourcePatchIndex"]).unwrap();let f=count(&row["sourceFace"]).unwrap();
                    for point in face.as_array().unwrap(){ownership[count(point).unwrap()].entry(patch).or_insert(f);}
                }
                let mut seams=serde_json::Map::new();
                for (i,sides) in ownership.into_iter().enumerate().filter(|(_,r)|r.len()>1){
                    let rows=sides.into_iter().map(|(patch,face)|{
                        let mut row=positions[i].clone();row["sourcePatchIndex"]=json!(patch);row["sourceFace"]=json!(face);row
                    }).collect::<Vec<_>>();
                    seams.insert(i.to_string(),json!(rows));
                }
                proof.push(json!({"component":part["id"],"triangles":part["triangles"],"vertices":positions,"seamVertices":seams}));
            }
            json!({"registeredPoseSha256":pose_pin,"joints":joints,"components":proof})
        };
        let signed=|label:&str,work:&str,media:&str|json!({"evidenceRoot":label,"sourceWork":work,"sourceMediaSha256":media,
            "captureLineage":[work],"registeredRestPoseSha256":pose,"registeredTargetStateSha256":target,
            "characterForm":form,"component":"body","frame":"world","units":"m","bareConfigurationSha256":bare,
            "attachedRestGeometryDigest":geometry_digest,"attachedSourceCorrespondenceDigest":correspondence});
        let mut fit=signed("new-rig-fit","new-rig-fit-work",&"e".repeat(64));
        fit["schema"]=json!("asterion.character-retained-combined-body-rig-fit/1");
        fit["partition"]=json!("fit");fit["heldoutUsedForFitting"]=json!(false);
        fit["observedFitPose"]=observed_pose(0.25,&mut b);
        let mut withheld=signed("new-rig-heldout","new-rig-heldout-work",&"f".repeat(64));
        withheld["schema"]=json!("asterion.character-observed-combined-body-pose/1");
        withheld["partition"]=json!("heldout");withheld["epistemic"]=json!("measured-metric-native-correspondence");
        withheld["observedHeldoutPose"]=observed_pose(0.5,&mut b);
        let mut normal_request=editable_request.clone();normal_request["verifyAttachedBodyRig"]=json!(true);
        normal_request["retainedBodyAttachment"]["rigPoseReadback"]=json!({"fit":fit,"heldout":withheld,"measuredRigExtension":recorded});
        let mut normal_grant=editable_grant.clone();
        normal_grant["rigPoseReadback"]=json!({"schema":"asterion.character-separately-enrolled-combined-rig-pose-policy/1",
            "maximumCoordinateErrorMetres":0.001,"maximumPosePairs":4096,
            "skinPolicy":{"maximumVertices":128,"maximumFaces":128,"maximumJoints":2,"maximumInfluences":2,
                "maximumComponents":4,"maximumPoses":3,"maximumIterations":64,"maximumPairChecks":4096,"maximumPolarIterations":32,
                "minimumEdgeLength":0.0001,"minimumDoubleArea":0.0001,"minimumScale":0.1,"maximumScale":2.,
                "weightTolerance":1e-8,"quaternionTolerance":1e-8,"matrixTolerance":1e-8,"inverseTolerance":1e-12,
                "polarTolerance":1e-10,"solverTolerance":1e-10,"minimumEdgeRatio":0.8,"maximumEdgeRatio":1.2,
                "minimumAreaRatio":0.8,"maximumAreaRatio":1.2,"maximumDualLinearDifference":0.0001},
            "fit":{"evidenceRoot":fit["evidenceRoot"],"sourceMediaSha256":fit["sourceMediaSha256"],
                "recordDigest":digest("K01-retained-combined-rig-fit/v1",&fit,&mut b)},
            "heldout":{"evidenceRoot":withheld["evidenceRoot"],"sourceMediaSha256":withheld["sourceMediaSha256"],
                "recordDigest":digest("K01-independent-combined-posed-original/v1",&withheld,&mut b)},
            "measuredRigExtension":{"schema":"asterion.character-retained-measured-rig-extension/1","evidenceRoot":"prior-measured-rig",
                "resultDigest":rig_pin,"rigCatalogDigest":catalog,"maximumIterations":64,"maximumSharedMeasuredWeightDifference":1e-8,
                "maximumExtensionResidual":1e-9}});
        let bound=attach_hidden_completion(&interior,&normal_request,&normal_grant,&mut b,&c).unwrap();
        let scene=&bound["reconstructedRiggedScene"];
        assert_eq!(scene["state"],"native-reconstructed-body-rig-independently-replayed");
        assert_eq!(scene["bindingGeometryDigest"],geometry_digest);
        assert_eq!(scene["measuredRigExtension"]["inferredVertexWeights"],1);
        assert_eq!(scene["heldoutUsedForFitting"],false);
        assert_eq!(scene["materialAuthority"],"original-bound-rest-diffuse-not-future-pose-observation");
        assert_eq!(scene["nativeRiggedAppearanceBody"]["joints"],json!([joint(0.)]));
        assert!(bound["combinedRigPoseVerification"]["actualOriginalSourceSideSeamChecks"].as_u64().unwrap()>0);
        let bad=&mut normal_request["retainedBodyAttachment"]["rigPoseReadback"]["heldout"];
        bad["observedHeldoutPose"]["components"][0]["vertices"][0]["position"][2]=json!(100.);
        normal_grant["rigPoseReadback"]["heldout"]["recordDigest"]=json!(digest("K01-independent-combined-posed-original/v1",bad,&mut b));
        let blocked=attach_hidden_completion(&interior,&normal_request,&normal_grant,&mut b,&c).unwrap();
        assert!(blocked["reconstructedRiggedScene"].is_null());
        assert_eq!(blocked["nativeBody"],geometry.clone());

        let alternate="d".repeat(64);let alternate_source="e".repeat(64);
        let pose_points=[[10.,1.,0.],[11.,1.,0.],[10.,2.,0.],[10.,1.,1.]].map(|position|
            json!({"state":"observed-registered-metric","position":position,"maximumPositionErrorMetres":0.00001}));
        let mut pose_record=json!({"schema":"asterion.character-attached-body-measured-pose/1",
            "partition":"heldout","epistemic":"measured-metric-native-correspondence","evidenceRoot":"pose-original",
            "sourceWork":"independent-pose-work","captureLineage":"alternate-camera-group","sourceMediaSha256":alternate_source,
            "registeredPoseSha256":alternate,"registeredRestPoseSha256":pose,"restCandidateDigest":grant["candidateDigest"],
            "bareConfigurationSha256":bare,"characterForm":form,"component":"body","frame":"world","units":"m",
            "components":[{"component":"observed","triangles":[[0,2,1],[0,1,3],[0,3,2]],
                "vertices":pose_points}]});
        let pose_pin=|record:&Value,b:&mut Budget|super::super::body_rig::digest(
            "K01-attached-body-heldout-pose/v1",record,b,&c).unwrap();
        let mut pose_grant=grant.clone();
        pose_grant["poseObservation"]=json!({"schema":"asterion.character-attached-body-pose-policy/1",
            "evidenceRoot":"pose-original","sourceMediaSha256":alternate_source,"registeredPoseSha256":alternate,
            "maximumPositionErrorMetres":0.0001,"observationDigest":pose_pin(&pose_record,&mut b)});
        sample_request["sampleAttachedBodyPose"]=json!(true);
        sample_request["retainedBodyAttachment"]["poseObservation"]=pose_record.clone();
        sample_request["attachedBodySamples"].as_array_mut().unwrap().push(
            json!({"component":name,"face":inferred,"barycentric":[0.5,0.5,0.]}));
        sample_request["vertices"]=json!([{"evidence":"different-derived-observation","sourceWork":"different-derived-work",
            "sourceMediaSha256":"f".repeat(64),"captureLineage":["earlier-disjoint","alternate-camera-group"]}]);
        let shared=attach_hidden_completion(&completed,&sample_request,&pose_grant,&mut b,&c).unwrap_err();
        assert!(shared.to_string().contains("reuses a hidden patch capture ancestor"));
        sample_request["vertices"][0]["captureLineage"][1]=json!("actual-independent-capture-group");
        let posed=attach_hidden_completion(&completed,&sample_request,&pose_grant,&mut b,&c).unwrap();
        let posed_rows=posed["attachedBodySamples"].as_array().unwrap();
        assert_eq!(posed_rows[0]["alternatePose"]["state"],"unresolved-inferred-interior-or-unmeasured-seam-pose");
        assert_eq!(posed_rows[1]["alternatePose"]["state"],"correspondence-on-independently-measured-posed-original-face");
        assert_eq!(posed_rows[2]["alternatePose"]["state"],"inferred-locator-on-independently-measured-posed-seam");
        assert!(covers(&posed_rows[2]["alternatePose"]["posedWorldPositionBoundsMetres"][0],10.75));
        assert!(covers(&posed_rows[2]["alternatePose"]["posedWorldPositionBoundsMetres"][1],1.25));
        assert_eq!(posed_rows[2]["alternatePose"]["unifiedRigBound"],false);
        // The original charts are complementary: neither can observe the
        // intentionally refined original face, but their common registered
        // pose does. A conflicting point on another region must not replace
        // the unchanged refined source or invented hidden interior.
        let mut first=pose_record.clone();
        first["components"][0]["vertices"][2]=Value::Null;
        let mut second=pose_record.clone();
        second["evidenceRoot"]=json!("other-pose-original");
        second["sourceWork"]=json!("other-pose-work");
        second["captureLineage"]=json!(["independent-camera-array-2"]);
        second["sourceMediaSha256"]=json!("9".repeat(64));
        second["components"][0]["vertices"][1]=Value::Null;
        let separate=|record:&Value,b:&mut Budget|json!({"schema":"asterion.character-attached-body-pose-policy/1",
            "evidenceRoot":record["evidenceRoot"],"sourceMediaSha256":record["sourceMediaSha256"],"registeredPoseSha256":alternate,
            "maximumPositionErrorMetres":0.0001,"observationDigest":pose_pin(record,b)});
        let mut multi_grant=grant.clone();
        multi_grant["poseObservationBank"]=json!({"schema":"asterion.character-attached-body-pose-bank-policy/1",
            "minimumIndependentSourcesPerVertex":1,"originals":[separate(&first,&mut b),separate(&second,&mut b)]});
        let mut multi=sample_request.clone();
        multi["retainedBodyAttachment"]["poseObservation"]=json!([first,second]);
        let resolved=attach_hidden_completion(&completed,&multi,&multi_grant,&mut b,&c).unwrap();
        let support=&resolved["attachedBodySamples"][1]["alternatePose"];
        assert_eq!(support["state"],"correspondence-on-independently-measured-posed-original-face");
        assert_eq!(support["independentOriginalsUsedOrDisputed"].as_array().unwrap().len(),2);
        assert_eq!(resolved["attachedBodyPoseCoverage"]["components"][0]["conflictedPoseFaces"],json!([]));
        assert_eq!(resolved["attachedBodySamples"][0]["alternatePose"]["state"],"unresolved-inferred-interior-or-unmeasured-seam-pose");
        multi["retainedBodyAttachment"]["poseObservation"][1]["components"][0]["vertices"][3]["position"][2]=json!(80.);
        multi_grant["poseObservationBank"]["originals"][1]=separate(&multi["retainedBodyAttachment"]["poseObservation"][1],&mut b);
        let disputed=attach_hidden_completion(&completed,&multi,&multi_grant,&mut b,&c).unwrap();
        assert_eq!(disputed["nativeBody"],resolved["nativeBody"]);
        assert_eq!(disputed["attachedBodySamples"][1]["alternatePose"]["state"],"correspondence-on-independently-measured-posed-original-face");
        assert!(!disputed["attachedBodyPoseCoverage"]["components"][0]["conflictedPoseFaces"].as_array().unwrap().is_empty());
        multi["retainedBodyAttachment"]["poseObservation"][1]["captureLineage"]=json!(["alternate-camera-group"]);
        multi_grant["poseObservationBank"]["originals"][1]=separate(&multi["retainedBodyAttachment"]["poseObservation"][1],&mut b);
        assert!(attach_hidden_completion(&completed,&multi,&multi_grant,&mut b,&c).unwrap_err().to_string()
            .contains("repeats an original work"));
        pose_record["components"][0]["triangles"][0]=json!([0,1,2]);
        pose_grant["poseObservation"]["observationDigest"]=json!(pose_pin(&pose_record,&mut b));
        sample_request["retainedBodyAttachment"]["poseObservation"]=pose_record;
        assert!(attach_hidden_completion(&completed,&sample_request,&pose_grant,&mut b,&c).is_err());
        sample_request["sampleAttachedBodyPose"]=json!(false);
        sample_request["attachedBodySamples"][0]["face"]=json!(4096);
        assert!(attach_hidden_completion(&completed,&sample_request,&grant,&mut b,&c).is_err());
        completed["representation"]["vertices"][1]=json!([0.5,0.5,0.01]);
        let unresolved=attach_hidden_completion(&completed,&request,&grant,&mut b,&c).unwrap();
        assert!(unresolved["nativeBody"].is_null());
        let mut tampered=request.clone();
        tampered["retainedBodyAttachment"]["candidate"]["nativeBody"]["components"][0]["vertices"][0]=json!([0.,0.,0.001]);
        assert!(attach_hidden_completion(&completed,&tampered,&grant,&mut b,&c).is_err());
    }
    #[test]
    fn separately_retained_inference_records_keep_independent_chart_authority_in_one_body(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let pose="a".repeat(64);let cfg="b".repeat(64);let target="c".repeat(64);
        let measured_part=|id:&str,offset:f64|json!({"id":id,
            "vertices":[[offset,0.,0.],[offset+1.,0.,0.],[offset,1.,0.],[offset,0.,1.]],
            "triangles":[[0,2,1],[0,1,3],[0,3,2]]});
        let native=json!({"schema":"asterion.character-independent-observed-body-mesh/1","characterForm":"form",
            "frame":"world","units":"m","space":"world","deformation":"final","registeredPoseSha256":pose,
            "bareConfigurationSha256":cfg,"materials":[],"components":[measured_part("a",0.),measured_part("b",3.)]});
        let measured=json!({"schema":"asterion.character-independent-observed-body-composition/1","state":"native-independent-partial-body-available",
            "canonicalMutation":false,"isIndependentOfEquipmentGeometry":true,"rigOrMaterialsInferred":false,"newBoundaryCaps":false,
            "nativeBody":native,"conflicts":[],"facesExcludedForExactCrossDomainFindings":0,
            "partSourceEvidence":[{"component":"a","sourceFaceIndices":[3,4,5],"sourceVertexIndices":[0,1,2,3]},
                {"component":"b","sourceFaceIndices":[6,7,8],"sourceVertexIndices":[4,5,6,7]}]});
        let digest=super::super::body_rig::digest("K01-retained-measured-body-composition/v1",&measured,&mut b,&c).unwrap();
        let completion=|offset:f64,rgb:Point|json!({"state":"inferred-supported-candidate","canonicalMutation":false,
            "targetOcclusionVerification":{"state":"independently-observed-target-foreground-over-supported-patch-interior"},
            "representation":{"frame":"world","units":"m","vertices":[[offset+1.,0.,0.],[offset,1.,0.],[offset,0.,1.]],
                "faces":[[0,1,2]],"observedBoundary":[true,true,true],"directlyMeasuredOrAnchored":[true,true,true],
                "uv":[[0.,0.],[1.,0.],[0.,1.]],"appearance":{"schema":"asterion.character-surface-appearance/1",
                    "kind":"vertex-diffuse-albedo","colorSpace":"linear-srgb","interpolation":"barycentric",
                    "inferredVerticesNeverObserved":true,"valuePerVertex":[rgb,rgb,rgb]}}});
        let primary=completion(0.,[1.,0.,0.]);let mut prior=completion(3.,[0.,0.,1.]);
        prior["retainedCompletionScope"]=json!({"schema":"asterion.character-retained-hidden-completion-scope/1",
            "epistemic":"inferred-supported-candidate","characterForm":"form","component":"body","frame":"world","units":"m",
            "registeredTargetStateSha256":target,"heldoutUsedForFitting":false,"canonicalMutation":false,
            "sourceCaptureAuthority":[{"evidenceRoot":"other-chart-original","sourceWork":"other-capture",
                "sourceMediaSha256":"d".repeat(64),"captureLineage":["other-original-ancestor"]}]});
        let prior_digest=super::super::body_rig::digest("K01-retained-independent-hidden-completion/v1",&prior,&mut b,&c).unwrap();
        let grant=json!({"schema":"asterion.character-hidden-body-attachment-policy/1","bodySurface":"unstitched-independently-observed",
            "component":"body","characterForm":"form","registeredPoseSha256":pose,"bareConfigurationSha256":cfg,
            "registeredTargetStateSha256":target,"candidateDigest":digest,"evidenceRoot":"original-rest-body",
            "priorHiddenCompletions":[{"evidenceRoot":"prior-chart","completionDigest":prior_digest}],
            "geometry":{"maximumSourceParts":8,"maximumSourceVertices":128,"maximumSourceFaces":128,"maximumOutputParts":8,
                "maximumSeamEdges":64,"maximumVerificationPairs":4096}});
        let mut req=json!({"frame":"world","component":"body","includePriorHiddenCompletions":true,
            "inspectAttachedBodyRigBinding":true,"retainedBodyAttachment":{"component":"body","evidenceRoot":"original-rest-body",
                "candidate":measured,"priorHiddenCompletions":[prior]}});
        let actual=attach_hidden_completion(&primary,&req,&grant,&mut b,&c).unwrap();
        assert_eq!(actual["allComponentsTopologicallyClosed"],true);
        assert_eq!(actual["inferredPatchSources"].as_array().unwrap().len(),2);
        assert_eq!(actual["wholeBodyCoverageCertified"],false);
        assert_eq!(actual["inferredPatchSources"][1]["retainedOriginal"]["completionDigest"],prior_digest);
        let mut samples=Vec::new();
        for map in actual["sourceMaps"].as_array().unwrap(){
            for (face,row) in map["faceSources"].as_array().unwrap().iter().enumerate(){
                if row["sourceKind"]=="inferred-hidden-patch"{
                    samples.push(json!({"component":map["component"],"face":face,"barycentric":[0.25,0.25,0.5]}));
                }
            }
        }
        assert_eq!(samples.len(),2);
        req["attachedBodySamples"]=json!(samples);
        let sampled=attach_hidden_completion(&primary,&req,&grant,&mut b,&c).unwrap();
        for row in sampled["attachedBodySamples"].as_array().unwrap(){
            let expected=if row["sourcePatchIndex"]==2{[1.,0.,0.]}else{[0.,0.,1.]};
            for (v,w) in row["linearDiffuseBounds"].as_array().unwrap().iter().zip(expected){
                assert!(v[0].as_f64().unwrap()<=w&&w<=v[1].as_f64().unwrap());
            }
        }
        let aliased=json!({"sourceWork":"other-capture","captureLineage":["fresh"],"sourceMediaSha256":"e".repeat(64)});
        assert!(super::attached_rig::overlaps_capture(&aliased,prior_completion_captures(&req).next().unwrap(),&mut b,&c).unwrap());
        req["retainedBodyAttachment"]["priorHiddenCompletions"][0]["representation"]["vertices"][0]=json!([4.1,0.,0.]);
        assert!(attach_hidden_completion(&primary,&req,&grant,&mut b,&c).is_err());
    }
    #[test]
    fn registered_noncoincident_seam_needs_actual_collar_and_independent_interior_checks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let pose="a".repeat(64);let configuration="b".repeat(64);let target="c".repeat(64);
        let native=json!({"schema":"asterion.character-independent-observed-body-mesh/1","characterForm":"form",
            "frame":"world","units":"m","space":"world","deformation":"final","registeredPoseSha256":pose,
            "bareConfigurationSha256":configuration,"components":[{"id":"base",
                "vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,2,1]]}]});
        let measured=json!({"schema":"asterion.character-independent-observed-body-composition/1","state":"native-independent-partial-body-available",
            "canonicalMutation":false,"isIndependentOfEquipmentGeometry":true,"rigOrMaterialsInferred":false,"newBoundaryCaps":false,
            "nativeBody":native,"conflicts":[],"facesExcludedForExactCrossDomainFindings":0,
            "partSourceEvidence":[{"component":"base","sourceFaceIndices":[9],"sourceVertexIndices":[1,2,3]}]});
        let digest=super::super::body_rig::digest("K01-retained-measured-body-composition/v1",&measured,&mut b,&c).unwrap();
        let mut grant=json!({"schema":"asterion.character-hidden-body-attachment-policy/1","bodySurface":"unstitched-independently-observed",
            "component":"body","characterForm":"form","registeredPoseSha256":pose,"bareConfigurationSha256":configuration,
            "registeredTargetStateSha256":target,"candidateDigest":digest,"evidenceRoot":"original-rest-body",
            "geometry":{"maximumSourceParts":8,"maximumSourceVertices":128,"maximumSourceFaces":128,"maximumOutputParts":8,
                "maximumSeamEdges":64,"maximumVerificationPairs":4096}});
        let mut request=json!({"frame":"world","component":"body","retainedBodyAttachment":{
            "component":"body","evidenceRoot":"original-rest-body","candidate":measured}});
        let completed=json!({"state":"inferred-supported-candidate","canonicalMutation":false,
            "targetOcclusionVerification":{"state":"independently-observed-target-foreground-over-supported-patch-interior"},
            "representation":{"frame":"world","units":"m","vertices":[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]],
                "faces":[[0,1,2]],"observedBoundary":[true,true,true],"directlyMeasuredOrAnchored":[true,true,true]}});
        assert!(attach_hidden_completion(&completed,&request,&grant,&mut b,&c).unwrap()["nativeBody"].is_null());
        let triangles=[[0,1,4],[0,4,3],[1,2,5],[1,5,4],[2,0,3],[2,3,5]];
        let fit_media="d".repeat(64);let held_media="e".repeat(64);
        let fit=json!({"schema":"asterion.character-measured-registration-collar/1","partition":"fit",
            "epistemic":"measured-metric-native-correspondence","restCandidateDigest":digest,"registeredTargetStateSha256":target,
            "characterForm":"form","component":"body","frame":"world","units":"m","evidenceRoot":"collar-fit",
            "sourceMediaSha256":fit_media,"sourceWork":"fit-survey","captureLineage":"fit-camera",
            "geometry":{"frame":"world","units":"m","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]],
                "triangles":triangles}});
        let locations=[[0.75,0.,0.5],[0.25,0.,0.75],[0.25,0.75,0.5],[0.75,0.25,0.75],[0.,0.25,0.5],[0.,0.75,0.75]];
        let checks=triangles.iter().zip(locations).enumerate().map(|(i,(indices,position))|
            json!({"state":"observed-registered-metric","face":i,"sourceVertexIndices":indices,
                "barycentric":[0.25,0.25,0.5],"position":position,"maximumPositionErrorMetres":0.00001})).collect::<Vec<_>>();
        let mut heldout=json!({"schema":"asterion.character-measured-registration-collar-holdout/1","partition":"heldout",
            "epistemic":"measured-metric-native-correspondence","restCandidateDigest":digest,"registeredTargetStateSha256":target,
            "characterForm":"form","component":"body","frame":"world","units":"m","evidenceRoot":"collar-heldout",
            "sourceMediaSha256":held_media,"sourceWork":"heldout-survey","captureLineage":"separate-camera","samples":checks});
        let pin=|domain:&str,record:&Value,b:&mut Budget|super::super::body_rig::digest(domain,record,b,&c).unwrap();
        grant["registrationCollar"]=json!({"schema":"asterion.character-measured-registration-collar-policy/1",
            "minimumInteriorChecksPerFace":1,"maximumCheckSamples":12,"maximumHeldoutCoordinateErrorMetres":0.001,
            "fit":{"evidenceRoot":"collar-fit","sourceMediaSha256":fit_media,"recordDigest":pin("K01-measured-registration-collar/v1",&fit,&mut b)},
            "heldout":{"evidenceRoot":"collar-heldout","sourceMediaSha256":held_media,
                "recordDigest":pin("K01-measured-registration-collar-holdout/v1",&heldout,&mut b)}});
        request["useRegisteredAttachmentCollar"]=json!(true);
        request["retainedBodyAttachment"]["registrationCollar"]=json!({"fit":fit,"heldout":heldout});
        let stitched=attach_hidden_completion(&completed,&request,&grant,&mut b,&c).unwrap();
        assert_eq!(stitched["allComponentsTopologicallyClosed"],true);
        assert_eq!(stitched["sourceGeometryMoved"],false);
        assert_eq!(stitched["registeredMeasuredCollar"]["actualDistinctHeldoutInteriorChecks"],6);
        assert_eq!(stitched["registeredMeasuredCollar"]["bridgingGeometrySynthesized"],false);
        assert_eq!(stitched["registeredMeasuredCollarInterfacePairs"].as_array().unwrap().len(),6);
        assert_eq!(stitched["inferredPatchSource"]["sourcePatchIndex"],2);
        let mut related=request.clone();
        let same=json!({"captureLineage":["unrelated-camera","separate-camera"]});
        related["vertices"]=json!([same]);
        assert!(attach_hidden_completion(&completed,&related,&grant,&mut b,&c).is_err());
        related["vertices"]=Value::Null;
        related["shapeReference"]=same;
        assert!(attach_hidden_completion(&completed,&related,&grant,&mut b,&c).is_err());
        heldout["samples"][0]["position"][2]=json!(0.6);
        grant["registrationCollar"]["heldout"]["recordDigest"]=json!(pin("K01-measured-registration-collar-holdout/v1",&heldout,&mut b));
        request["retainedBodyAttachment"]["registrationCollar"]["heldout"]=heldout;
        let disputed=attach_hidden_completion(&completed,&request,&grant,&mut b,&c).unwrap();
        assert_eq!(disputed["state"],"unresolved-independent-registered-collar-observation");
        assert!(disputed["nativeBody"].is_null());
    }
    fn visible(seed:usize,triangle:[[f64;3];3])->Value{
        json!({"hypothesis":"body","regionSeedSourceFace":seed,"native":{"frame":"world","units":"m","vertices":triangle,"triangles":[[0,1,2]]},
            "sourceVertexIndices":[seed*3,seed*3+1,seed*3+2],"sourceFaceIndices":[seed]})
    }
    fn bare(seed:usize,triangle:[[f64;3];3])->Value{
        json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":[
            {"priorEquippedRegionSeedFace":seed,"geometry":{"frame":"world","units":"m","vertices":triangle,"triangles":[[0,1,2]]},
                "actualFaceEvidence":[{"sourceCandidateFace":seed}]}]})
    }
    fn policy()->Value{
        json!({"schema":"asterion.character-independent-body-composition-policy/1",
            "maximumSourceParts":16,"maximumSourceVertices":128,"maximumSourceFaces":64,"maximumOutputParts":16,
            "maximumCrossIntersectionPairs":64,"maximumConflictPairs":5,
            "glb":{"maximumCoordinateShiftMetres":0.001,"maximumReopenedIntersectionPairs":64,"maximumEncodedBytes":32768}})
    }
    fn apply(visible:&Value,bare:&Value,request:&Value)->Result<Value>{
        compose(visible,bare,request,&json!({"characterForm":"fixture","registeredPoseSha256":"a".repeat(64),"bareConfigurationSha256":"b".repeat(64)}),
            &policy(),&mut Budget::new(1<<28,1<<28),&AtomicBool::new(false))
    }
    #[test]
    fn a_far_original_dispute_retains_both_alternatives_without_blocking_an_independent_editable_body_patch(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let stable=json!({"hypothesis":"body","regionSeedSourceFace":12,"native":{"frame":"world","units":"m",
            "vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],"triangles":[[0,2,1],[0,1,3],[0,3,2]]},
            "sourceVertexIndices":[30,31,32,33],"sourceFaceIndices":[12,13,14]});
        let patch=json!({"state":"inferred-supported-candidate","canonicalMutation":false,
            "targetOcclusionVerification":{"state":"independently-observed-target-foreground-over-supported-patch-interior"},
            "representation":{"frame":"world","units":"m","vertices":[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],
                "faces":[[0,1,2]],"observedBoundary":[true,true,true],"directlyMeasuredOrAnchored":[true,true,true]}});
        let observe=|tri:[[f64;3];3]|apply(&json!([stable,visible(25,tri)]),&bare(26,tri),&json!({"frame":"world"})).unwrap();
        let execute=|candidate:&Value,allow:bool,b:&mut Budget|{
            let pose="a".repeat(64);let config="b".repeat(64);
            let digest=super::super::body_rig::digest("K01-retained-measured-body-composition/v1",candidate,b,&c).unwrap();
            let mut grant=json!({"schema":"asterion.character-hidden-body-attachment-policy/1","bodySurface":"unstitched-independently-observed",
                "component":"body","characterForm":"fixture","registeredPoseSha256":pose,"bareConfigurationSha256":config,
                "registeredTargetStateSha256":"c".repeat(64),"candidateDigest":digest,"evidenceRoot":"verified-original-rest",
                "geometry":{"maximumSourceParts":8,"maximumSourceVertices":64,"maximumSourceFaces":64,"maximumOutputParts":8,
                    "maximumSeamEdges":128,"maximumVerificationPairs":4096,"maximumBoundaryRefinementPairs":4096},
                "editableBody":{"schema":"asterion.character-editable-inferred-body-policy/1",
                    "maximumChartProjectionChannelError":0.00001,"targetEdgeLengthMetres":0.05,
                    "maximumEditDisplacementMetres":0.1,"maximumEditPairChecks":4096}});
            if allow{
                grant["disjointDisputeIsolation"]=json!({"schema":"asterion.character-disjoint-measured-dispute-isolation/1",
                    "minimumOriginalDisputeSeparationMetres":0.01,"maximumDirectedFaceBoxes":16});
            }
            let req=json!({"frame":"world","component":"body","prepareEditableAttachedBody":true,
                "retainedBodyAttachment":{"component":"body","evidenceRoot":"verified-original-rest","candidate":candidate}});
            attach_hidden_completion(&patch,&req,&grant,b,&c)
        };
        let far=observe([[3.,0.,0.],[4.,0.,0.],[3.,1.,0.]]);
        assert_eq!(far["facesExcludedForExactCrossDomainFindings"],2);
        assert_eq!(far["unresolvedMeasuredFaceNeighborhoods"]["originals"].as_array().unwrap().len(),2);
        assert!(execute(&far,false,&mut b).unwrap()["nativeBody"].is_null());
        let allowed=execute(&far,true,&mut b).unwrap();
        assert_eq!(allowed["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),4);
        assert_eq!(allowed["wholeBodyCoverageCertified"],false);
        let isolated=&allowed["unresolvedOriginalGeometry"];
        assert_eq!(isolated["originalDisputeNeighborhoods"],far["unresolvedMeasuredFaceNeighborhoods"]);
        assert_eq!(allowed["editableBody"]["asset"]["unresolvedOriginalGeometry"],*isolated);
        assert_eq!(isolated["additionalImmutableSourceEditAllowanceMetres"],0.1);
        let near=observe([[0.2,0.3,0.5],[0.3,0.2,0.5],[0.3,0.3,0.4]]);
        assert!(execute(&near,true,&mut b).unwrap()["nativeBody"].is_null());
        let mut tampered=far;
        tampered["unresolvedMeasuredFaceNeighborhoods"]["originals"][0]["outerBoxMetres"]["minimum"][0]=json!(1.);
        assert!(execute(&tampered,true,&mut b).is_err());
    }

    #[test]
    fn conventional_stitched_rational_body_publishes_only_with_a_directed_binary32_surface_proof(){
        let c=AtomicBool::new(false);let mut budget=Budget::new(1<<28,1<<28);
        let mut mesh=json!({"frame":"world","units":"m","components":[{"id":"stitched-fixture",
            "vertices":[[1./3.,0.,1.],[1.,0.,1.],[0.,1.,1.],[1.,-1.,1.25]],"triangles":[[0,1,2],[1,0,3]],
            "sourceAuthority":{"rationalRefinement":{"schema":"asterion.character-exact-rational-chart-refinement/1",
                "completeDirectedShellProof":true,"exactVertices":[
                    {"numerators":["1","0","3"],"denominator":"3"},{"numerators":["1","0","1"],"denominator":"1"},
                    {"numerators":["0","1","1"],"denominator":"1"},{"numerators":["4","-4","5"],"denominator":"4"}]}}}]});
        let mut grant=policy()["glb"].clone();
        let s=Settings::read(&policy()).unwrap();
        let (glb,receipt)=export_stitched(&mesh,&s,&grant,&mut budget,&c).unwrap();
        assert!(glb["bytes"]["nativeBytes"].as_array().is_some_and(|v|!v.is_empty()));
        assert_eq!(receipt["verifiedActiveWorldRoots"],1);
        assert_eq!(receipt["exactRationalProjection"]["state"],"directed-exact-rational-to-binary32-body-surface-projection");
        assert!(receipt["exactRationalProjection"]["maximumExactWorldCoordinateShiftUpperMetres"].as_f64().unwrap()>0.);
        grant["maximumCoordinateShiftMetres"]=json!(1e-10);
        let (rejected,receipt)=export_stitched(&mesh,&s,&grant,&mut budget,&c).unwrap();
        assert!(rejected.is_null());
        assert_eq!(receipt["state"],"unavailable-body-glb-exact-rational-coordinate-shift");
        mesh["components"][0]["vertices"][0][0]=json!(0.33333);
        assert!(rational_glb_projection(&mesh,&grant,&mut budget,&c).unwrap_err().to_string().contains("presentation changed"));
    }

    #[test]
    fn unstitched_rational_body_cannot_bypass_the_same_conventional_precision_gate(){
        let c=AtomicBool::new(false);let mut budget=Budget::new(1<<24,1<<24);
        let part=json!({"id":"one","frame":"world","units":"m","vertices":[[1./3.,0.,1.],[1.,0.,1.],[0.,1.,1.]],
            "triangles":[[0,1,2]],"sourceAuthority":{"rationalRefinement":{"schema":"asterion.character-exact-rational-chart-refinement/1",
                 "completeDirectedShellProof":true,"exactVertices":[{"numerators":["1","0","3"],"denominator":"3"},
                    {"numerators":["1","0","1"],"denominator":"1"},{"numerators":["0","1","1"],"denominator":"1"}]}}});
        let mut vertices=3;let mut faces=1;
        let source=Piece::read("measured-bare-counterpart",0,0,&part,None,vec![0],&json!("world"),
            &mut vertices,&mut faces,&mut budget,&c).unwrap();
        let output=Part{piece:0,name:"one".into(),vertices:vec![0,1,2],faces:vec![[0,1,2]],source_local_faces:vec![0],boundary:vec![]};
        let mut grant=policy()["glb"].clone();grant["maximumCoordinateShiftMetres"]=json!(1e-10);
        let (artifact,observed)=export(&json!({"components":[part]}),&[output],&[source],&grant,&mut budget,&c).unwrap();
        assert!(artifact.is_null());
        assert_eq!(observed["state"],"unavailable-body-glb-exact-rational-coordinate-shift");
    }

    #[test]
    fn body_geometry_catalog_does_not_make_omitted_or_repeated_active_scene_instances_valid(){
        let c=AtomicBool::new(false);let mut budget=Budget::new(1<<16,1<<16);
        let mut decoded=json!({"document":{"scene":1,"scenes":[{"nodes":[0,1]},{"nodes":[1,0]}]},
            "nodes":[{"index":0,"mesh":0},{"index":1,"mesh":1}]});
        active_body_roots(&decoded,2,&mut budget,&c).unwrap();
        assert_eq!(budget.live_bytes,0);
        for invalid in [json!([0]),json!([0,0]),json!([0,2])]{
            decoded["document"]["scenes"][1]["nodes"]=invalid;
            assert!(active_body_roots(&decoded,2,&mut budget,&c).is_err());
            assert_eq!(budget.live_bytes,0);
        }
    }

    #[test]
    fn coincident_cross_domain_pairs_veto_both_source_triangles_while_preserving_original_alternatives(){
        let coincident=[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]];
        let separate=[[2.,0.,1.],[3.,0.,1.],[2.,1.,1.]];
        let old=visible(3,coincident);let other=visible(4,separate);let counterpart=bare(6,coincident);
        let source=Value::Array(vec![old.clone(),other]);
        let result=apply(&source,&counterpart,&json!({"frame":"world","includeIndependentBodyGlb":true})).unwrap();
        assert_eq!(result["facesExcludedForExactCrossDomainFindings"],2);
        assert_eq!(result["conflicts"][0]["sourceAlternativesRetained"],true);
        assert_eq!(result["nativeBody"]["components"].as_array().unwrap().len(),1);
        assert_eq!(result["nativeBody"]["components"][0]["vertices"],json!(separate));
        assert_eq!(source[0],old);
        assert_eq!(counterpart["patches"][0]["geometry"]["vertices"],json!(coincident));
        assert_eq!(result["glbVerification"]["state"],"geometry-only-body-glb-independently-reopened");
    }
    #[test]
    fn partial_body_regions_reach_composition_and_conflicting_originals_veto_both_domains(){
        let c=AtomicBool::new(false);
        let child=json!({"nativeConnectedSubregions":[{"role":"body","nativeIndependentSurface":{
            "frame":"world","units":"m","vertices":[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]],"triangles":[[0,1,2]],
            "sourceFaces":[5],"sourceSubcells":[0],"weightedOriginalVertexKeys":[[[15,2]],[[15,1],[16,1]],[[15,1],[17,1]]]},
            "boundary":[],"exactSameRoleWholeBoundaryLinks":[]}]});
        let membership=json!({"characterForm":"fixture","registeredPoseSha256":"a".repeat(64),"bareConfigurationSha256":"b".repeat(64)});
        let mut budget=Budget::new(1<<28,1<<28);
        let result=compose_with_subregions(&json!([]),&Value::Null,&child,2,&json!({"frame":"world","includeIndependentBodyGlb":true}),
            &membership,&policy(),&mut budget,&c).unwrap();
        assert_eq!(result["nativeBody"]["components"].as_array().unwrap().len(),1);
        let receipt=&result["partSourceEvidence"][0];
        assert_eq!(receipt["sourceKind"],"visible-measured-region-body");
        assert_eq!(receipt["sourceFaceIndices"],json!([5]));
        assert_eq!(receipt["actualPartialChartOriginalFaces"][0]["subcell"],0);
        assert_eq!(receipt["sourceVertexAuthorityDenominator"],2);
        assert_eq!(receipt["sourceVertexAuthority"],child["nativeConnectedSubregions"][0]["nativeIndependentSurface"]["weightedOriginalVertexKeys"]);
        assert_eq!(result["glbVerification"]["state"],"geometry-only-body-glb-independently-reopened");
        let other=bare(6,[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]]);
        let disputed=compose_with_subregions(&json!([]),&other,&child,2,&json!({"frame":"world"}),&membership,&policy(),
            &mut Budget::new(1<<28,1<<28),&c).unwrap();
        assert_eq!(disputed["facesExcludedForExactCrossDomainFindings"],2);
        assert!(disputed["nativeBody"].is_null());
        assert_eq!(disputed["actualMeasuredSourceRegionAssemblies"]["patches"][0]["attachment"]["state"],"independently-verified-measured-source-region");
        assert_eq!(disputed["conflicts"][0]["sourceAlternativesRetained"],true);
    }

    #[test]
    fn enrolled_exact_seam_is_a_reusable_native_alternative_without_mutating_the_original_body_paths(){
        let a=[0.,0.,1.];let z=[1.,0.,1.];
        let visible=json!([visible(3,[a,z,[0.,1.,1.]])]);
        let bare=bare(6,[z,a,[1.,-1.,1.25]]);
        let mut enrolled=policy();
        enrolled["exactSeamJoining"]=json!({"maximumSeamEdges":16,"maximumVerificationPairs":64});
        let result=compose(&visible,&bare,&json!({"frame":"world","includeExactSeamJoinedBodyGlb":true}),
            &json!({"characterForm":"fixture","registeredPoseSha256":"a".repeat(64),"bareConfigurationSha256":"b".repeat(64)}),
            &enrolled,&mut Budget::new(1<<28,1<<28),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["facesExcludedForExactCrossDomainFindings"],2);
        assert!(result["nativeBody"].is_null());
        let joined=&result["exactSeamJoinedBody"];
        assert_eq!(joined["nativeBody"]["schema"],"asterion.character-independent-observed-body-mesh/1");
        assert_eq!(joined["nativeBody"]["components"][0]["triangles"],json!([[0,1,2],[1,0,3]]));
        assert_eq!(joined["nativeBody"]["characterForm"],"fixture");
        assert_eq!(joined["bindingGeometryDigest"].as_str().unwrap().len(),64);
        assert_eq!(joined["glbVerification"]["state"],"geometry-only-body-glb-independently-reopened");
        assert_eq!(joined["glbVerification"]["sourceSurface"],"exact-measured-seam");
        assert!(joined["glb"]["bytes"]["nativeBytes"].as_array().is_some_and(|v|!v.is_empty()));
        assert!(result["glb"].is_null());

        assert_eq!(visible[0]["sourceFaceIndices"],json!([3]));
        assert_eq!(bare["patches"][0]["actualFaceEvidence"][0]["sourceCandidateFace"],6);
    }
    #[test]
    fn stitched_glb_does_not_replace_exact_native_shape_if_f32_cannot_hold_the_seam(){
        let a=[10000000.,0.,1.];let z=[10000000.125,0.,1.];
        let visible=json!([visible(3,[a,z,[10000000.,1.,1.]])]);
        let bare=bare(6,[z,a,[10000000.,-1.,1.25]]);
        let mut enrolled=policy();
        enrolled["exactSeamJoining"]=json!({"maximumSeamEdges":16,"maximumVerificationPairs":64});
        let result=compose(&visible,&bare,&json!({"frame":"world","includeExactSeamJoinedBodyGlb":true}),
            &json!({"characterForm":"fixture"}),&enrolled,&mut Budget::new(1<<28,1<<28),&AtomicBool::new(false)).unwrap();
        let stitched=&result["exactSeamJoinedBody"];
        assert_eq!(stitched["state"],"independently-checked-exact-from-measured-body-seams");
        assert_eq!(stitched["nativeBody"]["components"][0]["vertices"][1],json!(z));
        assert_eq!(stitched["glbVerification"]["state"],"unavailable-body-glb-coordinate-shift");
        assert!(stitched["glb"].is_null());
    }
    #[test]
    fn exact_supplemental_locator_contributes_native_source_pinned_geometry_to_body_assembly(){
        let source=json!([visible(2,[[0.,0.,1.],[0.5,0.,1.],[0.,0.5,1.]])]);
        let mut patched=bare(6,[[2.,0.,1.],[2.5,0.,1.],[2.,0.5,1.]]);
        let mut second=bare(8,[[4.,0.,1.],[4.5,0.,1.],[4.,0.5,1.]]);
        second["patches"][0]["sourceFitPair"]=json!("alternate-measured-root");
        second["patches"][0]["sourceFitBareSha256"]=json!("a".repeat(64));
        patched["alternateFitCharts"]=json!([second]);
        patched["multiViewSupplement"]=json!({"state":"independent-disjoint-supplemental-bare-body-available","patches":[
            {"chart":0,"patch":0,"sourceFitPair":"alternate-measured-root","sourceFitBareSha256":"a".repeat(64)}]});
        patched["multiViewSupplement"]["exactSupportReconciliations"]=json!([{"representative":{"chart":0,"patch":0}}]);
        let result=apply(&source,&patched,&json!({"frame":"world"})).unwrap();
        assert_eq!(result["nativeBody"]["components"].as_array().unwrap().len(),3);
        assert!(result["partSourceEvidence"].as_array().unwrap().iter().any(|row|row["sourceFaceIndices"]==json!([8])));
        let provenance=result["partSourceEvidence"].as_array().unwrap().iter().find(|row|row["sourceFaceIndices"]==json!([8])).unwrap();
        assert_eq!(provenance["barePatchIncidence"]["exactSupportReconciliationInMeasuredBareCounterpart"],0);
        patched["multiViewSupplement"]["patches"][0]["sourceFitPair"]=json!("not-the-actual-original");
        assert!(apply(&source,&patched,&json!({"frame":"world"})).is_err());
    }
    #[test]
    fn conventional_binary32_loss_never_mutates_or_invalidates_the_exact_editable_source_body(){
        let visible=visible(3,[[10000000.,0.,1.],[10000000.1,0.,1.],[10000000.,1.,1.]]);
        let result=apply(&json!([visible]),&Value::Null,&json!({"frame":"world","includeIndependentBodyGlb":true})).unwrap();
        assert_eq!(result["state"],"native-independent-partial-body-available");
        assert_eq!(result["glbVerification"]["state"],"unavailable-body-glb-coordinate-shift");
        assert_eq!(result["nativeBody"]["components"][0]["vertices"][1][0],json!(10000000.1));
        assert!(result["glb"].is_null());
    }
}

#[cfg(test)]
mod directed_body_overlap_source{
    use super::*;
    #[test]
    fn exact_enclosures_keep_touches_and_exclude_disjoint_original_faces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|x:f64,y:f64,z:f64|[Range::exact(x),Range::exact(y),Range::exact(z)];
        let box_of=|x:f64|DirectedFaceBox::read([point(x,0.,0.),point(x+1.,0.,0.),point(x,1.,0.)]).unwrap();
        let mut a=box_of(8.);let mut d=box_of(4.);
        a.lo[0]=5.;d.hi[0]=5.; // two actual enclosures touch although their projected faces do not
        let separate_axis=DirectedFaceBox{lo:[4.,2.,0.],hi:[6.,3.,0.]};
        let all=[a,box_of(0.),d,separate_axis,box_of(11.)];
        let mut actual=Vec::new();
        sweep_directed_face_boxes(&all,&mut b,&c,|i,j,_|{actual.push([i,j]);Ok(true)}).unwrap();
        assert_eq!(actual,[[0,2]]);
    }
}
