//! Build the actual editable native body from one already checked assembly.
//! Original coverage, independently supported charts, extrapolation and
//! diagnostic display remain separate authorities, even on one triangle.
use super::*;
#[path="owned_character_editable_portable.rs"]mod portable;

pub(super) fn export_portable(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    portable::export(request,policy,b,c)
}

const CHART_RGB:&str="asterion.native-triangular-bernstein-diffuse/1";
const SOURCE_SCHEMA:&str="asterion.character-editable-reconstructed-body/1";
type Weights=[[[f64;2];3];3];

struct Paint{degree:usize,controls:Vec<Point>,authority:&'static str,error:f64,independent_residual:Option<f64>}
fn vector_bank(rows:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Point>>{
    b.reserve(u64::try_from(n)?.checked_mul(32).ok_or("E_LIMIT: actual editable chart coefficient bank")?)?;
    rows.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: exact editable diffuse control extent")?.iter().map(|row|{
        b.charge(32,c)?;
        let p=tuple::<3>(row)?;
        if p.iter().any(|v|!(0. ..=1.).contains(v)){
            return Err("E_EVIDENCE: owned editable diffuse coefficients must be finite unit reflectance".into());
        }
        Ok(p)
    }).collect()
}
fn chart_count(degree:usize)->Result<usize>{
    if !(1..=12).contains(&degree){return Err("E_LIMIT: native drawable diffuse chart degree".into());}
    Ok((degree+1)*(degree+2)/2)
}
fn residual(value:&Value)->Result<f64>{
    value.as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or_else(||"E_EVIDENCE: actual independent original color residual required".into())
}
fn accepted_body_paint(field:&Value,row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Paint>>{
    if row["controls"].is_null(){return Ok(None);}
    if row["state"]!="independently-reobserved-retained-material-on-actual-native-pose"||row["refitPerformed"]!=false||
        field["schema"]!="asterion.character-depth-diffuse-texture-field/1"||field["colorSpace"]!="linear-srgb"{
        return Err("E_EVIDENCE: only independently reobserved chart coefficients can be rebound from the accepted rig".into());
    }
    let coverage=&row["independentCoverage"];
    if count(&coverage["minimumIndependentChecks"])?==0||
        count(&coverage["qualifiedIndependentChecks"])?<count(&coverage["minimumIndependentChecks"])?{
        return Err("E_EVIDENCE: exact independent posed color coverage for editable reuse".into());
    }
    let degree=size(&field["degree"])?;
    let controls=vector_bank(&row["controls"],chart_count(degree)?,b,c)?;
    Ok(Some(Paint{degree,controls,authority:"independently-observed-rest-and-posed-native-diffuse",
        error:row["maximumSubtriangleCoefficientError"].as_f64().unwrap_or(0.),
        independent_residual:Some(residual(&row["maximumVerifiedChannelResidual"])?)}))
}
fn accepted_rest_paint(field:&Value,row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Paint>>{
    if row["controls"].is_null(){return Ok(None);}
    if row["state"]!="independently-supported-nonuniform-diffuse-chart"||
        field["schema"]!="asterion.character-depth-diffuse-texture-field/1"||field["colorSpace"]!="linear-srgb"||
        count(&row["fitIndependentViews"])?<2||count(&row["heldoutIndependentViews"])?==0{
        return Err("E_EVIDENCE: editable rest material requires actual disjoint fitted and held-out original color views".into());
    }
    let degree=size(&field["degree"])?;
    let controls=vector_bank(&row["controls"],chart_count(degree)?,b,c)?;
    Ok(Some(Paint{degree,controls,authority:"directly-reobserved-editable-rest-diffuse",error:0.,
        independent_residual:Some(residual(&row["maximumHeldoutChannelResidualWithUncertainty"])?) }))
}

fn patch_paint(patch:&Value,face:usize,source:[usize;3],weights:Weights,maximum:f64,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Paint>>{
    if let Some(field)=patch.get("hiddenTexture").filter(|v|!v.is_null()){
        if field["schema"]!="asterion.character-depth-diffuse-texture-field/1"||field["colorSpace"]!="linear-srgb"{
            return Err("E_BINDING: actual separately qualified hidden texture chart form".into());
        }
        let row=field["charts"].as_array().and_then(|v|v.get(face)).ok_or("E_BINDING: actual hidden texture face catalog")?;
        if row["face"]!=json!(face){return Err("E_BINDING: hidden texture face ownership differs from its original surface".into());}
        if !row["controls"].is_null(){
            let authority=match row["state"].as_str(){
                Some("independently-supported-nonuniform-diffuse-chart")=>"independently-observed-original-hidden-chart",
                Some("independently-checked-inferred-diffuse-texture-from-verified-boundaries")=>"boundary-inferred-diffuse-on-occluded-native-chart",
                _=>return Err("E_EVIDENCE: unqualified hidden color controls must remain unresolved".into()),
            };
            let degree=size(&field["degree"])?;
            let original=vector_bank(&row["controls"],chart_count(degree)?,b,c)?;
            let (controls,error)=super::super::independent_body_appearance::restrict_controls(&original,degree,weights,b,c)?;
            if error>maximum{return Ok(None);}
            return Ok(Some(Paint{degree,controls,authority,error,
                independent_residual:row["maximumHeldoutChannelResidualWithUncertainty"].as_f64().or_else(||
                    row.pointer("/continuation/independentColorObservation/maximumHeldoutChannelResidualWithUncertainty").and_then(Value::as_f64))}));
        }
    }
    let Some(field)=patch.get("appearance").filter(|v|!v.is_null())else{return Ok(None);};
    if field["schema"]!="asterion.character-surface-appearance/1"||field["kind"]!="vertex-diffuse-albedo"||
        field["colorSpace"]!="linear-srgb"||field["inferredVerticesNeverObserved"]!=true||field["interpolation"]!="barycentric"{
        return Err("E_EVIDENCE: inferred diffuse needs its actual admitted harmonic source field".into());
    }
    let colors=field["valuePerVertex"].as_array().ok_or("E_BINDING: actual inferred vertex diffuse roster")?;
    b.reserve(128)?;
    let mut original=Vec::with_capacity(3);
    for id in source.into_iter().rev(){
        let value=tuple::<3>(colors.get(id).ok_or("E_BINDING: original inferred vertex diffuse index")?)?;
        if value.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_EVIDENCE: inferred original diffuse is out of gamut".into());}
        original.push(value);
    }
    let (controls,error)=super::super::independent_body_appearance::restrict_controls(&original,1,weights,b,c)?;
    if error>maximum{return Ok(None);}
    Ok(Some(Paint{degree:1,controls,authority:"harmonic-diffuse-inference-from-checked-source-vertices",error,
        independent_residual:None}))
}
fn add(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]+z[i])}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn normal(v:Point)->Result<Point>{
    let d=v[0].hypot(v[1]).hypot(v[2]);
    if !d.is_finite()||d==0.{return Err("E_UNRESOLVED: editable actual body normal cannot be represented".into());}
    Ok(v.map(|x|x/d))
}
fn source_chart(piece:&Piece,face:usize,display:[Point;3],receipt:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<([usize;3],Weights)>{
    let source=*piece.faces.get(face).ok_or("E_BINDING: exact original face address behind editable reconstruction")?;
    let actual=source.map(|v|piece.vertices[v]);
    let mut weights=[[[0.;2];3];3];
    for (i,p) in display.into_iter().enumerate(){
        weights[i]=exact_seam::source_corner_weights(p,actual,b,c)?
            .ok_or("E_UNACCEPTED: editable reconstructed face left its original oriented material chart")?;
    }
    if receipt["originalFaceCornerCorrespondence"]["sourceVertexIndices"]!=json!(source)
        ||receipt["originalFaceCornerCorrespondence"]["cornerBarycentricBounds"]!=json!(weights){
        return Err("E_INTEGRITY: editable native face correspondence disagrees with independently reopened original atoms".into());
    }
    Ok((source,weights))
}

// This per-patch roster resolves dense source face ordinals in the editable
// output. Preserve measured, registered-collar and inferred charts separately;
// a reconstructed face must not become direct original anatomy by retessellation.
fn original_patch_authorities(assembled:&Value,pieces:&[Piece],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(u64::try_from(pieces.len())?.checked_mul(384).ok_or("E_LIMIT: editable geometry source roster")?)?;
    let measured=&assembled["retainedMeasuredBodySource"];
    let components=measured["sourceComponents"].as_array().ok_or("E_BINDING: exact retained measured-body component roster")?;
    let inferred=assembled["inferredPatchSources"].as_array().map(Vec::as_slice)
        .unwrap_or_else(||std::slice::from_ref(&assembled["inferredPatchSource"]));
    let collar=&assembled["registeredMeasuredCollar"];
    let mut result=Vec::new();result.try_reserve_exact(pieces.len())?;
    for (i,piece) in pieces.iter().enumerate(){
        b.charge(96,c)?;
        let mut row=json!({"sourcePatchIndex":i,"faceCount":piece.faces.len()});
        match piece.family{
            "retained-measured-body"=>{
                let component=components.get(i).ok_or("E_BINDING: original measured body component index")?;
                if component["sourcePatchIndex"]!=json!(i)||component["component"].as_str().is_none_or(str::is_empty){
                    return Err("E_BINDING: original measured body patch identity".into());
                }
                let digest=super::super::digest_pin(&measured["candidateDigest"])?;
                row["kind"]=json!("retained-original-measured-anatomy");
                row["sourceDigest"]=json!(digest);
                row["evidenceRoot"]=measured["evidenceRoot"].clone();
                row["bodySurface"]=measured["bodySurface"].clone();
                row["originalComponent"]=component["component"].clone();
            },
            registration_collar::FAMILY=>{
                if collar["sourcePatchIndex"]!=json!(i)||collar["actualOriginalFaceCount"]!=json!(piece.faces.len()){
                    return Err("E_BINDING: original measured collar source incidence".into());
                }
                let digest=super::super::digest_pin(&collar["fitOriginal"]["recordDigest"])?;
                row["kind"]=json!("retained-original-measured-anatomy");
                row["sourceDigest"]=json!(digest);
                row["separatelyObservedRegistrationCollar"]=json!(true);
                row["evidenceRoot"]=collar["fitOriginal"]["evidenceRoot"].clone();
                row["independentHeldoutRoot"]=collar["independentHeldoutOriginal"]["evidenceRoot"].clone();
            },
            "inferred-hidden-patch"=>{
                // Measured pieces precede the optional collar; the
                // actual inferred chart roster is in the same source order.
                let first=components.len().checked_add(usize::from(u8::from(!collar.is_null())))
                    .ok_or("E_LIMIT: exact editable inferred source index")?;
                let original=i.checked_sub(first).and_then(|j|inferred.get(j))
                    .filter(|row|row["sourcePatchIndex"]==json!(i))
                    .ok_or("E_BINDING: exact inferred source geometry chart index")?;
                let digest=super::super::digest_pin(&original["sourceChartDigest"])?;
                row["kind"]=json!("inferred-supported-anatomy");
                row["sourceDigest"]=json!(digest);
                row["retainedCompletion"]=original["retainedOriginal"].clone();
                row["inferredInteriorIsOriginalMeasurement"]=json!(false);
            },
            _=>return Err("E_BINDING: unsupported editable original geometry authority kind".into()),
        }
        let extent=crate::native_program::value_bytes(&row,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_add(64).ok_or("E_LIMIT: retained editable original body authority row")?)?;
        result.push(row);
    }
    Ok(Value::Array(result))
}

pub(super) fn build(assembled:&Value,pieces:&[Piece],patches:&BTreeMap<usize,&Value>,policy:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Value>{
    b.charge(0,c)?;
    if policy["schema"]!="asterion.character-editable-inferred-body-policy/1"||
        assembled["state"]!="independently-checked-inferred-patch-attached-to-retained-body"||
        assembled["allInferredPatchBoundaryEdgesAttached"]!=true||assembled["canonicalMutation"]!=false{
        return Err("E_SCOPE: actual independently attached original K01 reconstruction and editable body grant".into());
    }
    b.with_live_scope(|b|{
        let maximum=positive(&policy["maximumChartProjectionChannelError"])?;
        let target=positive(&policy["targetEdgeLengthMetres"])?;
        let displacement=positive(&policy["maximumEditDisplacementMetres"])?;
        let pairs=size(&policy["maximumEditPairChecks"])?;
        if pairs>16_777_216{return Err("E_LIMIT: admitted editable reconstruction pair bound".into());}
        if maximum>1.{return Err("E_SCOPE: normalized editable color projection bound".into());}
        let native=&assembled["nativeBody"];
        if native["space"]!="world"||native["deformation"]!="final"||native["units"]!="m"{
            return Err("E_BINDING: exact native editable reconstruction frame and metric positions".into());
        }
        let geom=super::super::body_rig::body_geometry_digest(native,b,c)?;
        let correspondence=attached_rig::original_attachment_digest(assembled,b,c)?;
        let source=native["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual reconstructed parts")?;
        let maps=assembled["sourceMaps"].as_array().filter(|v|v.len()==source.len()).ok_or("E_BINDING: actual editable face lineage")?;
        let source_authorities=original_patch_authorities(assembled,pieces,b,c)?;
        let material=&assembled["combinedMaterialAndRig"]["nativePosedMaterial"];
        let posed=if material.is_null(){None}else{
            if material["restGeometryDigest"]!=geom||material["attachmentCorrespondenceDigest"]!=correspondence{
                return Err("E_BINDING: independently checked material is from a different reconstructed body".into());
            }
            Some(material["posedMaterialComponents"].as_array().filter(|v|v.len()==source.len())
                .ok_or("E_BINDING: complete accepted body paint incidence")?)
        };
        let rest=&assembled["editableRestMaterial"]["retainedFieldCandidate"]["payload"];
        let mut rest_bindings=BTreeMap::new();
        if !rest.is_null(){
            if posed.is_some()||rest["schema"]!="asterion.character-retained-body-diffuse-field/1"||
                rest["bodyGeometryDigest"]!=geom||rest["frame"]!=native["frame"]||
                rest["characterForm"]!=native["characterForm"]||rest["registeredStateSha256"]!=native["registeredPoseSha256"]||
                rest["bareConfigurationSha256"]!=native["bareConfigurationSha256"]||
                rest["captureProvenance"]["attachedSourceCorrespondenceDigest"]!=correspondence||
                super::super::independent_body_appearance::field_digest(rest,b,c)?!=rest["retainedFieldDigest"].as_str().unwrap_or(""){
                return Err("E_BINDING: direct same-state editable material must bind exact original body geometry and face lineage".into());
            }
            for row in rest["bindings"].as_array().ok_or("E_BINDING: actual direct editable material face bindings")?{
                b.charge(32,c)?;b.reserve(128)?;
                let k=(row["targetComponent"].as_str().ok_or("E_BINDING: actual editable material destination")?,count(&row["targetTriangle"])?);
                if rest_bindings.insert(k,count(&row["sourceTriangle"])?).is_some(){
                    return Err("E_BINDING: duplicate direct editable native face assignment".into());
                }
            }
        }
        let resident=crate::native_program::value_bytes(native,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(resident.checked_add(8192).ok_or("E_LIMIT: native reconstructed body materialization")?)?;
        let mut asset=native.clone();
        if let Some(dispute)=assembled.get("unresolvedOriginalGeometry"){
            if dispute["schema"]!="asterion.character-partial-body-dispute-isolation/1"||
                dispute["additionalImmutableSourceEditAllowanceMetres"]!=json!(displacement)||
                dispute["state"]!="new-inferred-and-collar-faces-separate-from-every-unresolved-original-dispute"||
                dispute["wholeBodyCoverageCertified"]!=false||dispute["canonicalMutation"]!=false{
                return Err("E_BINDING: editable source does not preserve bounded original geometry disputes".into());
            }
            let extent=crate::native_program::value_bytes(dispute,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent.checked_add(512).ok_or("E_LIMIT: retained contested source geometry alongside editable body")?)?;
            b.charge(extent.div_ceil(16)+1,c)?;
            asset["unresolvedOriginalGeometry"]=dispute.clone();
        }
        let mut materials=vec![json!({"nativeDiffuseReflectance":{"schema":"asterion.native-lambertian-reflectance/1",
            "linearRGB":[0.5,0.5,0.5]}})];
        let mut requirements=Vec::new();let mut regions=Vec::new();let mut all=Vec::new();
        let(mut observed,mut inferred,mut unresolved)=(0usize,0usize,0usize);
        let mut global_face=0usize;
        for (part_index,(part,map)) in source.iter().zip(maps).enumerate(){
            let name=part["id"].as_str().ok_or("E_BINDING: exact editable body part identity")?;
            if map["component"]!=name{return Err("E_BINDING: exact parallel editable body part identity".into());}
            let raw_points=part["vertices"].as_array().ok_or("E_BINDING: actual reconstructed positions")?;
            let faces=part["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual reconstructed surface")?;
            let lineage=map["faceSources"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: complete reconstructed face sources")?;
            b.reserve(u64::try_from(raw_points.len())?.checked_mul(224)
                .and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(1024)?))
                .ok_or("E_LIMIT: bounded native editable face and position tables")?)?;
            let mut points=Vec::new();
            for point in raw_points{b.charge(24,c)?;points.push(tuple::<3>(point)?);}
            let mut normals=vec![[0.;3];points.len()];
            let mut fixed=BTreeSet::new();let mut editable=BTreeSet::new();
            let(mut labels,mut colors,mut evidence)=(Vec::new(),Vec::new(),Vec::new());
            for (f,(face,receipt)) in faces.iter().zip(lineage).enumerate(){
                b.charge(128,c)?;
                // Three indexed vertices and nine interval pairs; admit the
                // additional fixed-shape JSON receipt before constructing it.
                b.reserve(2048)?;
                let row=face.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual triangular surface")?;
                let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                if ids.iter().any(|v|*v>=points.len()){return Err("E_BINDING: actual editable vertex incidence".into());}
                let display=ids.map(|j|points[j]);
                let n=cross(sub(display[1],display[0]),sub(display[2],display[0]));
                for id in ids{normals[id]=add(normals[id],n);}
                let src=count(&receipt["sourcePatchIndex"])?;
                let original=count(&receipt["sourceFace"])?;
                let piece=pieces.get(src).ok_or("E_BINDING: actual retained editable source component")?;
                if receipt["sourceKind"]!=piece.family||piece.face_source.get(original)!=Some(&original){
                    return Err("E_INTEGRITY: reconstructed editable source changes its original face identity".into());
                }
                let (corner_ids,weights)=source_chart(piece,original,display,receipt,b,c)?;
                let patch=patches.get(&src);
                let label=if let Some(patch)=patch{
                    let locked=patch["directlyMeasuredOrAnchored"].as_array().filter(|v|v.len()==piece.vertices.len())
                        .ok_or("E_BINDING: actual acquired shape must keep all independently locked source vertices")?;
                    for (id,mix) in ids.into_iter().zip(weights){
                        let free=(0..3).any(|k|locked[corner_ids[k]]==false&&mix[k][0]>0.);
                        if !free{fixed.insert(id);}
                    }
                    let name=format!("inferred-chart:{src}");
                    editable.insert(name.clone());name
                }else{fixed.extend(ids);String::from("measured-protected")};
                labels.push(label);
                let mut paint=None;
                if let Some(fields)=posed{
                    let field=&fields[part_index];
                    let rows=field["charts"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: actual body material chart extent")?;
                    if field["component"]!=name||rows[f]["face"]!=json!(f){return Err("E_BINDING: actual accepted material face identity".into());}
                    paint=accepted_body_paint(field,&rows[f],b,c)?;
                }
                if !rest.is_null(){
                    let field=&rest["texture"];
                    let row=field["charts"].as_array().and_then(|v|v.get(global_face))
                        .ok_or("E_BINDING: exact measured native rest texture incidence")?;
                    if row["face"]!=json!(global_face)||
                        rest_bindings.remove(&(name,f))!=(!row["controls"].is_null()).then_some(global_face){
                        return Err("E_BINDING: editable body cannot misassign independently observed rest diffuse".into());
                    }
                    paint=accepted_rest_paint(field,row,b,c)?;
                }
                global_face=global_face.checked_add(1).ok_or("E_LIMIT: actual editable body face count")?;
                if paint.is_none(){
                    if let Some(patch)=patch{paint=patch_paint(patch,original,corner_ids,weights,maximum,b,c)?;}
                }
                let authority=if patch.is_some(){"inferred-supported-anatomy"}else{"retained-original-measured-anatomy"};
                // source_chart independently checked the original corners/weights;
                // keep the entire exact attached provenance, including the
                // source's original-corner versus planar-child classification.
                let original_corners=receipt["originalFaceCornerCorrespondence"].clone();
                if let Some(paint)=paint.filter(|p|p.error.is_finite()&&p.error>=0.&&p.error<=maximum){
                    let index=materials.len();
                    b.reserve(u64::try_from(paint.controls.len())?.checked_mul(256).and_then(|v|v.checked_add(512))
                        .ok_or("E_LIMIT: actual drawable reconstructed color field")?)?;
                    materials.push(json!({"nativeDiffuseReflectance":{"schema":CHART_RGB,"degree":paint.degree,
                        "controlsLinearRGB":paint.controls}}));
                    colors.push(index);
                    if paint.authority.contains("inferred")||paint.authority.contains("inference"){inferred+=1;}else{observed+=1;}
                    evidence.push(json!({"face":f,"sourcePatchIndex":src,"originalFace":original,"anatomyAuthority":authority,
                        "originalFaceCornerCorrespondence":original_corners,"diffuseAuthority":paint.authority,"originalHeldoutChannelResidual":paint.independent_residual,
                        "maximumChartProjectionChannelError":paint.error,"unknownSurfaceColorIsNotAClaim":false}));
                }else{
                    unresolved+=1;colors.push(0);
                    evidence.push(json!({"face":f,"sourcePatchIndex":src,"originalFace":original,"anatomyAuthority":authority,
                        "originalFaceCornerCorrespondence":original_corners,"diffuseAuthority":"unresolved","originalHeldoutChannelResidual":null,
                        "maximumChartProjectionChannelError":null,"unknownSurfaceColorIsNotAClaim":true}));
                }
            }
            let boundary=map["nativeOpenBoundaryEdges"].as_array().ok_or("E_BINDING: actual native open-edge roster")?;
            let mut features=Vec::new();
            for edge in boundary{
                let edge=edge.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual native open edge")?;
                let ids=[count(&edge[0])?,count(&edge[1])?];
                if ids.iter().any(|v|*v>=points.len()){return Err("E_BINDING: actual native open vertex".into());}
                fixed.extend(ids);
                features.push(json!({"vertices":ids,"kind":"seam"}));
            }
            // A face label is actionable only if it owns at least one
            // unlocked interior vertex that no other region can move.
            let mut ownership=vec![None::<&str>;points.len()];
            let mut mixed=vec![false;points.len()];
            for (face,label) in faces.iter().zip(&labels){
                for atom in face.as_array().ok_or("E_INTEGRITY: editable triangle roster")?{
                    b.charge(16,c)?;
                    let vertex=count(atom)?;
                    if let Some(prior)=ownership[vertex]{
                        if prior!=label{mixed[vertex]=true;}
                    }else{ownership[vertex]=Some(label);}
                }
            }
            let mut actionable=BTreeSet::new();
            for (vertex,label) in ownership.into_iter().enumerate(){
                if let Some(label)=label.filter(|l|editable.contains(*l)){
                    if !mixed[vertex]&&!fixed.contains(&vertex){actionable.insert(label.to_owned());}
                }
            }
            let emitted=&mut asset["components"][part_index];
            let scoped=normals.into_iter().map(normal).collect::<Result<Vec<_>>>()?;
            emitted["normals"]=json!(scoped);emitted["material"]=json!(0);emitted["faceMaterials"]=json!(colors);
            emitted["topologyVertices"]=json!((0..points.len()).collect::<Vec<_>>());
            emitted["faceLabels"]=json!(labels);
            emitted["uv"]=json!(vec![[0.;2];points.len()]);
            emitted["weights"]=json!([]);emitted["joint_indices"]=json!([]);
            requirements.push(json!({"component":name,"connectedComponents":1,"boundaryLoops":if boundary.is_empty(){Some(0)}else{None},
                "genusSum":null,"targetEdgeLength":target,"uvMode":"recover","protectedVertices":fixed,"featureEdges":features,
                "faceLabels":labels}));
            if !actionable.is_empty(){regions.push(json!({"component":name,"faceLabels":actionable}));}
            all.push(json!({"component":name,"faces":evidence,"protectedVertices":fixed}));
        }
        if !rest_bindings.is_empty()||!rest.is_null()&&rest["texture"]["charts"].as_array().is_none_or(|v|v.len()!=global_face){
            return Err("E_BINDING: every actual direct editable body chart must bind one native face exactly".into());
        }
        asset["lengthUnit"]=json!("m");asset["joints"]=json!([]);asset["materials"]=Value::Array(materials);
        asset["surfaceConstruction"]=json!({"components":requirements});
        let mut result=json!({"schema":SOURCE_SCHEMA,"state":"editable-original-bound-inferred-native-body",
            "asset":asset,"reconstructionIdentity":{"characterForm":native["characterForm"],"frame":native["frame"],
                "registeredPoseSha256":native["registeredPoseSha256"],"bareConfigurationSha256":native["bareConfigurationSha256"]},
            "bindingGeometryDigest":geom,"attachmentCorrespondenceDigest":correspondence,"faceEvidence":all,
            "originalGeometrySourcePatches":source_authorities,
             "inferredEditRegions":regions,"editGrant":{"maximumEditDisplacementMetres":displacement,"maximumEditPairChecks":pairs},
            "appearanceCoverage":{"independentlySupportedFaces":observed,
                "inferredDiffuseFaces":inferred,"unresolvedFaces":unresolved,
                 "unknownFacesUseDiagnosticAppearanceOnly":unresolved>0},
            "restDiffuseAuthority":if rest.is_null(){Value::Null}else{json!({"retainedFieldDigest":rest["retainedFieldDigest"],
                "sourceEvidenceRoot":rest["evidenceRoot"],"originalCapturePins":rest["captureProvenance"]["previousBareBodyVerificationPins"],
                "rigDependent":false,"heldoutUsedForFitting":false})},
            "rigState":"not-substituted-by-editable-frozen-body","claimsWholeBodyCoverage":false,"canonicalMutation":false,
            "receiverTrainingRequired":false,"empiricalAcceptance":"pending"});
        result["editableDigest"]=json!(super::super::body_rig::digest("K01-editable-reconstructed-body/v1",&result,b,c)?);
        Ok(result)
    })
}

fn mesh_rows(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Point>,Vec<[usize;3]>)>{
    let vertices=source["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: editable body vertex rows")?;
    let triangles=source["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: editable body face rows")?;
    b.reserve(u64::try_from(vertices.len())?.checked_mul(64)
        .and_then(|n|n.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(64)?))
        .ok_or("E_LIMIT: actual editable frozen geometry")?)?;
    let mut points=Vec::with_capacity(vertices.len());
    let mut faces=Vec::with_capacity(triangles.len());
    for point in vertices{b.charge(16,c)?;points.push(tuple::<3>(point)?);}
    for face in triangles{
        b.charge(24,c)?;
        let row=face.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual editable body triangle")?;
        let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
        if ids.iter().any(|&v|v>=points.len()){return Err("E_BINDING: actual body triangle index".into());}
        faces.push(ids);
    }
    Ok((points,faces))
}

fn advance_rational_edit(part:&mut Value,base:&[Point],changed:&[Point],touched:&[bool],faces:&[[usize;3]],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let Some(exact)=part.pointer_mut("/sourceAuthority/rationalRefinement").filter(|v|!v.is_null())
        else{return Ok(());};
    if exact["schema"]!="asterion.character-exact-rational-chart-refinement/1"||exact["completeDirectedShellProof"]!=true{
        return Err("E_BINDING: actual exact coordinate authority for editable reconstruction".into());
    }
    let rows=exact["exactVertices"].as_array_mut().filter(|v|v.len()==base.len()&&v.len()==changed.len()&&v.len()==touched.len())
        .ok_or("E_BINDING: exact source point roster for adjusted anatomy")?;
    let mut original=Vec::new();original.try_reserve_exact(rows.len())?;
    let mut next=Vec::new();next.try_reserve_exact(rows.len())?;
    b.reserve(u64::try_from(rows.len())?.checked_mul(192).ok_or("E_LIMIT: original and adjusted rational coordinate enclosures")?)?;
    for (i,row) in rows.iter_mut().enumerate(){
        b.charge(64,c)?;
        let (presentation,enclosure)=b.with_live_scope(|b|RationalVertex::read(row,b,c)?.presentation(b,c))?;
        if presentation!=base[i]{return Err("E_BINDING: original exact point does not match its independently retained presentation".into());}
        let prior=enclosure.map(|pair|Range::interval(pair[0],pair[1]));
        original.push(prior);
        if touched[i]{
            let wire=b.with_live_scope(|b|RationalVertex::from_binary64(changed[i],b,c)?.wire(b,c))?;
            let bytes=crate::native_program::value_bytes(&wire,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes)?;
            *row=wire;
            next.push(changed[i].map(Range::exact));
        }else{next.push(prior);}
    }
    fn norm(t:[[Range;3];3])->[Range;3]{
        let a:[Range;3]=std::array::from_fn(|i|t[1][i].sub(t[0][i]));
        let z:[Range;3]=std::array::from_fn(|i|t[2][i].sub(t[0][i]));
        std::array::from_fn(|i|a[(i+1)%3].mul(z[(i+2)%3]).sub(a[(i+2)%3].mul(z[(i+1)%3])))
    }
    for &face in faces{
        b.charge(16,c)?;
        if !face.iter().any(|&i|touched[i]){continue;}
        let old=norm(face.map(|i|original[i]));let new=norm(face.map(|i|next[i]));
        let cosine=(0..3).fold(Range::exact(0.),|total,i|total.add(old[i].mul(new[i])));
        if !cosine.defined||cosine.low<=0.{return Err("E_UNRESOLVED: original exact and adjusted face orientation is not certified".into());}
    }
    exact["coordinateDerivation"]=json!("unchanged exact source atoms plus explicitly owner-adjusted dyadic inferred atoms");
    // This bit is only restored after a whole native surface check below.
    exact["completeDirectedShellProof"]=json!(false);
    if let Some(source)=part["sourceAuthority"].as_object_mut(){
        if let Some(receipt)=source.remove("reopenedMeasuredClosure"){
            source.insert("preAdjustmentMeasuredClosure".to_owned(),receipt);
        }
    }
    Ok(())
}

fn directed_adjusted_surface(parts:&[Value],faces:&[[usize;3]],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let mut points=Vec::new();
        for part in parts{
            let display=part["vertices"].as_array().ok_or("E_BINDING: actual native adjusted coordinate roster")?;
            let authority=&part["sourceAuthority"]["rationalRefinement"];
            let exact=if authority.is_null(){None}else{
                Some(authority["exactVertices"].as_array().filter(|v|v.len()==display.len())
                    .ok_or("E_BINDING: actual rational coordinate roster after adjustment")?)
            };
            b.reserve(u64::try_from(display.len())?.checked_mul(96).ok_or("E_LIMIT: adjusted full directed geometry coordinates")?)?;
            points.try_reserve_exact(display.len())?;
            for (i,v) in display.iter().enumerate(){
                b.charge(32,c)?;
                let p=tuple::<3>(v)?;
                let range=if let Some(rows)=exact{
                    b.with_live_scope(|b|{
                        let (shown,limits)=RationalVertex::read(&rows[i],b,c)?.presentation(b,c)?;
                        if shown!=p{return Err("E_BINDING: adjusted rational coordinate cannot use a stale original vertex".into());}
                        Ok(limits.map(|[a,z]|Range::interval(a,z)))
                    })?
                }else{p.map(Range::exact)};
                points.push(range);
            }
        }
        let mut remaining=maximum;
        if !crate::owned_mechanics::verify_directed_shell_cell(&points,faces,maximum,&mut remaining,b,c)?{
            return Err("E_UNRESOLVED: whole adjusted exact rational surface could not prove nonintersection".into());
        }
        Ok(maximum-remaining)
    })
}

pub(super) fn edit(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use std::{cmp::Reverse,collections::BinaryHeap};
    use crate::native_geometry::exact_point_radius_order;
    b.charge(0,c)?;
    let source=&request["candidate"];
    if request.as_object().is_none_or(|v|v.len()!=6)||source["schema"]!=SOURCE_SCHEMA||
        source["state"]!="editable-original-bound-inferred-native-body"||source["canonicalMutation"]!=false||
        super::super::body_rig::digest("K01-retained-editable-reconstructed-body/v1",source,b,c)?
            !=policy["candidateDigest"].as_str().ok_or("E_BINDING: immutable editable source digest")?{
        return Err("E_BINDING: exact signed reconstructed body and bounded contextual correction".into());
    }
    let edit_component=request["component"].as_str().ok_or("E_TYPE: actual editable body component")?;
    let edit_region=request["region"].as_str().ok_or("E_TYPE: actual inferred anatomical region")?;
    let delta=tuple::<3>(&request["displacementMetres"])?;
    let radius=positive(&request["fadeDistanceMetres"])?;
    let grant=&source["editGrant"];
    let max=positive(&grant["maximumEditDisplacementMetres"])?;
    if let Some(disputed)=source["asset"].get("unresolvedOriginalGeometry"){
        if disputed["additionalImmutableSourceEditAllowanceMetres"]!=json!(max)||
            disputed["allDirectedBoxesComparedForOverlap"]!=true||disputed["originalAlternativesRetainedButUnresolved"]!=true{
            return Err("E_SCOPE: contextual shape edit lacks the exact retained dispute isolation allowance".into());
        }
    }
    let pairs=size(&grant["maximumEditPairChecks"])?;
    if pairs>16_777_216||exact_point_radius_order(delta,[0.;3],max,b,c)?==Ordering::Greater{
        return Err("E_SCOPE: requested original-bound anatomical edit exceeds the signed metric or work grant".into());
    }
    if !source["inferredEditRegions"].as_array().is_some_and(|rows|rows.iter().any(|row|row["component"]==edit_component&&
        row["faceLabels"].as_array().is_some_and(|labels|labels.iter().any(|label|label==edit_region)))){
        return Err("E_SCOPE: only an actual editable inferred region can be corrected; measured parts and anchors stay fixed".into());
    }
    b.with_live_scope(|b|{
        let old=&source["asset"];
        let components=old["components"].as_array().ok_or("E_BINDING: actual editable Character component roster")?;
        let requirements=old["surfaceConstruction"]["components"].as_array().filter(|r|r.len()==components.len())
            .ok_or("E_BINDING: actual pinned Character protection and topology roster")?;
        let index=components.iter().position(|v|v["id"]==edit_component).ok_or("E_BINDING: exact active editable Character component")?;
        let part=&components[index];
        let (base,faces)=mesh_rows(part,b,c)?;
        let labels=part["faceLabels"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: actual anatomical face regions")?;
        let mut fixed=vec![false;base.len()];
        let mut active=vec![false;base.len()];
        let mut neighbours=vec![Vec::<(usize,f64)>::new();base.len()];
        b.reserve(u64::try_from(faces.len())?.checked_mul(384)
            .and_then(|n|n.checked_add(u64::try_from(base.len()).ok()?.checked_mul(320)?))
            .ok_or("E_LIMIT: bounded contextual shape correction and distance frontier")?)?;
        for owned in requirements[index]["protectedVertices"].as_array().ok_or("E_BINDING: original anatomy protection roster")?{
            let i=count(owned)?;
            *fixed.get_mut(i).ok_or("E_BINDING: original measured anatomical vertex")?=true;
        }
        for (&f,label) in faces.iter().zip(labels){
            b.charge(96,c)?;
            if label==edit_region{for i in f{active[i]=true;}}
            else{for i in f{fixed[i]=true;}}
            for (a,z) in [(f[0],f[1]),(f[1],f[2]),(f[2],f[0])]{
                let [x,y,v]=sub(base[a],base[z]);
                let d=x.hypot(y).hypot(v);
                if !d.is_finite()||d==0.{return Err("E_INTEGRITY: editable body edge distance is unresolved".into());}
                neighbours[a].push((z,d));neighbours[z].push((a,d));
            }
        }
        for (i,&selected) in active.iter().enumerate(){if !selected{fixed[i]=true;}}
        let mut flow=vec![f64::INFINITY;base.len()];
        let mut heap=BinaryHeap::<(Reverse<u64>,usize)>::new();
        for (i,value) in fixed.iter().copied().enumerate(){
            if value{flow[i]=0.;heap.push((Reverse(0),i));}
        }
        while let Some((Reverse(d),i))=heap.pop(){
            b.charge(8,c)?;
            if d!=flow[i].to_bits(){continue;}
            for &(j,length) in &neighbours[i]{
                b.charge(32,c)?;
                let distance=flow[i]+length;
                if distance<flow[j]{
                    flow[j]=distance;
                    heap.push((Reverse(distance.to_bits()),j));
                }
            }
        }
        let mut changed=base.clone();let mut touched=vec![false;base.len()];let mut actual=0usize;
        for (i,p) in base.iter().copied().enumerate(){
            b.charge(64,c)?;
            if fixed[i]{continue;}
            if !flow[i].is_finite(){return Err("E_UNRESOLVED: inferred edit has no measurable fixed boundary path".into());}
            let x=(flow[i]/radius).clamp(0.,1.);let w=x*x*(3.-2.*x);
            let revised=add(p,delta.map(|v|v*w));
            if exact_point_radius_order(revised,p,max,b,c)?==Ordering::Greater{
                return Err("E_SCOPE: rounded actual vertex displacement exceeds the signed original geometry bound".into());
            }
            if revised!=p{changed[i]=revised;touched[i]=true;actual+=1;}
        }
        if actual==0{return Err("E_UNRESOLVED: requested adjustment realizes no distinct position in this inferred region".into());}
        let mut normals=vec![[0.;3];base.len()];let mut changed_faces=Vec::new();
        // These are derived area-weighted display normals, not retained
        // original measurements (build computes them from this incidence).
        // A vertex whose position is fixed can still have a tilted incident
        // inferred facet; leave only unrelated derived normals untouched.
        let mut incident_to_edit=vec![false;base.len()];
        for (f,face) in faces.iter().enumerate(){
            b.charge(64,c)?;
            let previous=face.map(|v|base[v]);let updated=face.map(|v|changed[v]);
            if face.iter().any(|&v|touched[v]){
                changed_faces.push(f);
                for &v in face{incident_to_edit[v]=true;}
                if crate::native_geometry::exact_normal_alignment(previous,updated,b,c)?!=Ordering::Greater{
                    return Err("E_UNACCEPTED: adjusted anatomy degenerates or reverses its original oriented face".into());
                }
            }
            let n=cross(sub(updated[1],updated[0]),sub(updated[2],updated[0]));
            for &i in face{normals[i]=add(normals[i],n);}
        }
        let source_size=crate::native_program::value_bytes(old,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(source_size.checked_add(8192).ok_or("E_LIMIT: actual derived editable body asset")?)?;
        let mut asset=old.clone();
        let geometry=&mut asset["components"][index];
        advance_rational_edit(geometry,&base,&changed,&touched,&faces,b,c)?;
        geometry["vertices"]=json!(changed);
        let derived=geometry["normals"].as_array_mut().filter(|v|v.len()==base.len())
            .ok_or("E_BINDING: exact derived editable display normal roster")?;
        let mut normal_vertices=Vec::new();
        for (i,affected) in incident_to_edit.into_iter().enumerate(){
            b.charge(16,c)?;
            if affected{
                derived[i]=json!(normal(normals[i])?);
                normal_vertices.push(i);
            }
        }
        let mut global_points=Vec::<Point>::new();
        let mut incidence=Vec::<[usize;3]>::new();
        for part in asset["components"].as_array().ok_or("E_BINDING: actual derived native parts")?{
            let (points,faces)=mesh_rows(part,b,c)?;
            let offset=global_points.len();
            b.reserve(u64::try_from(points.len())?.checked_mul(48)
                .and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(48)?))
                .ok_or("E_LIMIT: whole derived body intersection scope")?)?;
            global_points.extend(points);
            for f in faces{
                b.charge(16,c)?;
                incidence.push([offset.checked_add(f[0]).ok_or("E_LIMIT: body intersection index")?,
                    offset.checked_add(f[1]).ok_or("E_LIMIT: body intersection index")?,
                    offset.checked_add(f[2]).ok_or("E_LIMIT: body intersection index")?]);
            }
        }
        let parts=asset["components"].as_array().ok_or("E_BINDING: actual derived native parts")?;
        let directed=parts.iter().any(|v|!v["sourceAuthority"]["rationalRefinement"].is_null());
        let tested=if directed{
            directed_adjusted_surface(parts,&incidence,pairs,b,c)?
        }else{
            let h=Bvh::build(incidence.len(),8,|i|Ok(incidence[i].map(|v|global_points[v])),b,c)?;
            let (tested,hits)=h.surface_intersections(&incidence,pairs,1,b,c)?;
            if !hits.is_empty(){return Err("E_UNACCEPTED: actual globally reconstructed Character surfaces intersect after adjustment".into());}
            tested
        };
        if let Some(actual)=asset["components"][index].pointer_mut("/sourceAuthority/rationalRefinement").filter(|v|!v.is_null()){
            actual["completeDirectedShellProof"]=json!(true);
        }
        asset["geometryProvenance"]=json!({"state":"owner-adjusted-inferred-candidate","topologyUnchanged":true,
            "sameMaterialCoordinates":true,"originalObservationsReverified":false,"canonicalMutation":false});
        Ok(json!({"state":"adjusted-inferred-native-body","asset":asset,"source":{"editableDigest":source["editableDigest"],
                "bindingGeometryDigest":source["bindingGeometryDigest"],"attachmentCorrespondenceDigest":source["attachmentCorrespondenceDigest"]},
            "editReceipts":{"component":edit_component,"region":edit_region,"changedFaces":changed_faces,
                "derivedDisplayNormalVerticesRecomputed":normal_vertices,"originalMeasuredAtomsUnchanged":true},
            "changedNativeVertices":actual,"independentGeometryChecks":{"actualPairs":tested,"intersection":false,"originalFaceOrientationRetained":true,
                "directedRationalCoordinateBoundsUsed":directed},
            "appearanceClaim":"original-bound-material-coordinates-retained; adjusted geometry not reobservation",
            "canonicalMutation":false,"empiricalAcceptance":"pending"}))
    })
}
