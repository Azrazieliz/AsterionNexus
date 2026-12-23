//! Reuse a measured K01 rest rig without changing its catalog or original
//! influence atoms. Only inferred geometry receives a provisional weight
//! extension, and the actual combined original-pose verifier must admit it.
use super::*;

type WeightRow=BTreeMap<usize,f64>;
fn size_of_scope(profile:&Value,key:&str,maximum:usize)->Result<usize>{
    let n=size(&profile[key])?;
    if n>maximum{return Err("E_LIMIT: conservative actual reconstructed rig extent".into());}
    Ok(n)
}
fn model(member:&Value,vertex:usize,maximum:usize,joints:usize,unity:f64,b:&mut Budget,c:&AtomicBool)->Result<WeightRow>{
    let lookup=|key:&str|member[key].as_array().and_then(|v|v.get(vertex)).and_then(Value::as_array);
    let ids=lookup("joint_indices").ok_or("E_BINDING: exact retained original joint indices per measured vertex")?;
    let weights=lookup("weights").filter(|v|!v.is_empty()&&v.len()==ids.len()&&v.len()<=maximum)
        .ok_or("E_BINDING: complete measured original skin weights")?;
    let mut row=BTreeMap::new();let mut total=0.;
    for (i,w) in ids.iter().zip(weights){
        b.charge(32,c)?;
        let id=count(i)?;
        let value=w.as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.).ok_or("E_BINDING: unit original measured skin coefficient")?;
        if id>=joints||row.insert(id,value).is_some(){return Err("E_BINDING: unique original measured joint roster".into());}
        total+=value;
    }
    if (total-1.).abs()>unity{return Err("E_BINDING: retained original weight partition cannot be refitted".into());}
    Ok(row)
}
fn correction(original:&WeightRow,other:&WeightRow)->f64{
    original.iter().chain(other).map(|(id,_)|(original.get(id).copied().unwrap_or(0.)-other.get(id).copied().unwrap_or(0.)).abs()).fold(0.,f64::max)
}
fn source_row(authority:&Value,member:&Value,piece:&Piece,source_face:usize,
    display:Point,source_corner:usize,maximum:usize,joints:usize,unity:f64,b:&mut Budget,c:&AtomicBool)->Result<(WeightRow,Option<usize>)>{
    let f=*piece.faces.get(source_face).ok_or("E_BINDING: source measured rig face incidence")?;
    let expected=f.map(|i|piece.vertices[i]);
    let w=exact_seam::source_corner_weights(display,expected,b,c)?
        .ok_or("E_BINDING: emitted measured skin vertex is not an exact source-face point")?;
    if authority["originalFaceCornerCorrespondence"]["sourceVertexIndices"]!=json!(f)||
        authority["originalFaceCornerCorrespondence"]["cornerBarycentricBounds"][source_corner]!=json!(w){
        return Err("E_INTEGRITY: independently reopened measured skin face differs from assembly correspondence".into());
    }
    if let Some(i)=w.iter().position(|v|*v==[1.,1.]){return Ok((model(member,f[i],maximum,joints,unity,b,c)?,Some(f[i])));}
    let mut blend=BTreeMap::<usize,Range>::new();
    for (i,[lo,hi]) in w.into_iter().enumerate(){
        if hi==0.{continue;}
        for (j,v) in model(member,f[i],maximum,joints,unity,b,c)?{
            b.charge(32,c)?;
            if v==0.{continue;}
            let amount=blend.entry(j).or_insert(Range::exact(0.));
            *amount=amount.add(Range::interval(lo,hi).mul(Range::exact(v)));
        }
    }
    let chosen=blend.into_iter().map(|(j,v)|->Result<(usize,f64)>{
        if !v.defined||v.low>1.||v.high<0.{return Err("E_UNRESOLVED: measured subface lift cannot preserve weight intervals".into());}
        Ok((j,v.low.max(0.)+(v.high.min(1.)-v.low.max(0.))*0.5))
    }).collect::<Result<WeightRow>>()?;
    Ok((chosen,None))
}
fn average(rows:&[WeightRow],adj:&[(usize,f64)],b:&mut Budget,c:&AtomicBool)->Result<WeightRow>{
    let mut out=WeightRow::new();let mut sum=0.;
    for &(z,w) in adj{
        b.charge(24,c)?;
        sum+=w;
        for (&j,&value) in &rows[z]{
            b.charge(24,c)?;
            if value>0.{*out.entry(j).or_insert(0.)+=value*w;}
        }
    }
    if !sum.is_finite()||sum<=0.{return Err("E_UNRESOLVED: bounded inferred skin Laplacian has no finite support".into());}
    for v in out.values_mut(){*v/=sum;}
    Ok(out)
}

pub(super) fn extend(assembled:&Value,original:&Value,pieces:&[Piece],request:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(Value,Value)>>{
    b.with_live_scope(|b|{
        let p=&grant["rigPoseReadback"]["measuredRigExtension"];
        let source=&request["retainedBodyAttachment"]["rigPoseReadback"]["measuredRigExtension"];
        let geometry=&assembled["nativeBody"];
        if p["schema"]!="asterion.character-retained-measured-rig-extension/1"||
            source["state"]!="exact-body-rig-bound-to-independently-measured-alternate-poses"||
            source["canonicalMutation"]!=false||source["heldoutUsedForFitting"]!=false||source["rigAltered"]!=false||
            source["frame"]!=geometry["frame"]||source["characterForm"]!=grant["characterForm"]||
            source["restPoseSha256"]!=grant["registeredPoseSha256"]||source["bareConfigurationSha256"]!=grant["bareConfigurationSha256"]||
            super::super::body_rig::digest("K01-measured-rig-extension-source/v1",source,b,c)?
                !=p["resultDigest"].as_str().ok_or("E_BINDING: immutable measured rig result digest")?||
            source["bindingGeometryDigest"]!=super::super::body_rig::body_geometry_digest(original,b,c)?||
            source["actualRigCatalogDigest"]!=p["rigCatalogDigest"]{
            return Err("E_BINDING: exact independently measured original body rig, full source result and unchanged rest catalog".into());
        }
        let measured=&source["nativeRiggedBody"];let scope=&grant["rigPoseReadback"]["skinPolicy"];
        if measured["space"]!="rig-bind-world"||measured["units"]!="m"||measured["matrixConvention"]!="row-major"||
            measured["frame"]!=geometry["frame"]||measured["restPoseSha256"]!=grant["registeredPoseSha256"]||
            measured["characterForm"]!=grant["characterForm"]{
            return Err("E_BINDING: actual unchanged measured native rest frame and skeleton".into());
        }
        let catalog=json!({"joints":measured["joints"],"inverse_bind_matrices":measured["inverse_bind_matrices"],
            "matrixConvention":measured["matrixConvention"]});
        if super::super::body_rig::digest("K01-measured-body-rig-catalog/v1",&catalog,b,c)?
            !=p["rigCatalogDigest"].as_str().ok_or("E_BINDING: exact immutable original joint catalog")?{
            return Err("E_BINDING: no substituted joints or original inverse binds".into());
        }
        attached_rig::check_extension_originals(source,request,grant,b,c)?;
        let max=size_of_scope(scope,"maximumInfluences",64)?;
        let rounds=size_of_scope(p,"maximumIterations",65536)?;
        let seam=positive(&p["maximumSharedMeasuredWeightDifference"])?;
        let residual=positive(&p["maximumExtensionResidual"])?;
        let unity=positive(&scope["weightTolerance"])?;
        if seam>unity||residual>0.01{return Err("E_SCOPE: signed small native rig extension error budgets".into());}
        let joint_limit=size(scope.get("maximumJoints").ok_or("E_LIMIT: retained measured joint catalog admission")?)?;
        let joints=measured["joints"].as_array().filter(|v|!v.is_empty()&&v.len()<=joint_limit)
            .ok_or("E_LIMIT: actual retained rig joint palette")?.len();
        let base=original["components"].as_array().ok_or("E_BINDING: actual original captured components")?;
        let originals=measured["components"].as_array().filter(|v|v.len()==base.len())
            .ok_or("E_BINDING: exact complete measured rig and rest-body component rosters")?;
        for (a,z) in base.iter().zip(originals){
            b.charge(48,c)?;
            if a["id"]!=z["id"]||a["vertices"]!=z["vertices"]||a["triangles"]!=z["triangles"]{
                return Err("E_BINDING: measured body skin positions and topology may not be modified prior to extension".into());
            }
        }
        let parts=geometry["components"].as_array().ok_or("E_BINDING: assembled recon parts")?;
        let maps=assembled["sourceMaps"].as_array().filter(|v|v.len()==parts.len()).ok_or("E_BINDING: actual independently rebound attachment sources")?;
        let copied=crate::native_program::value_bytes(geometry,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let cat=crate::native_program::value_bytes(&catalog,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(copied.checked_add(cat).and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: retained measured/inferred rest candidate")?)?;
        let mut rig=geometry.clone();let mut direct=0usize;let mut restricted=0usize;let mut inferred=0usize;let mut worst=0.0_f64;
        for (part_index,(part,map)) in parts.iter().zip(maps).enumerate(){
            let vertices=part["vertices"].as_array().ok_or("E_BINDING: assembled original body positions")?;
            let faces=part["triangles"].as_array().ok_or("E_BINDING: actual assembled topology")?;
            let original_faces=map["faceSources"].as_array().filter(|v|v.len()==faces.len()&&map["component"]==part["id"])
                .ok_or("E_BINDING: same ordered assembled skin source faces")?;
            let points=vertices.iter().map(|v|{b.charge(32,c)?;tuple::<3>(v)}).collect::<Result<Vec<_>>>()?;
            b.reserve(u64::try_from(points.len())?.checked_mul(u64::try_from(joints)?.checked_mul(192)
                .and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: live inferred joint-palette storage")?)
                .and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(320)?))
                .ok_or("E_LIMIT: bounded complete rig extension and connectivity")?)?;
            let mut rows=vec![WeightRow::new();points.len()];
            let mut lock=vec![0u8;points.len()]; // 0 unknown; 1 exact subface; 2 retained vertex.
            let mut atoms=vec![None;points.len()];
            let mut edge=vec![BTreeSet::<usize>::new();points.len()];
            for (face,source_face) in faces.iter().zip(original_faces){
                let row=face.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact skin triangle incidence")?;
                let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
                if ids.iter().any(|v|*v>=points.len()){return Err("E_BINDING: actual rigged face vertex range".into());}
                for k in 0..3{
                    b.charge(32,c)?;
                    edge[ids[k]].insert(ids[(k+1)%3]);edge[ids[(k+1)%3]].insert(ids[k]);
                }
                let src=count(&source_face["sourcePatchIndex"])?;
                let piece=pieces.get(src).ok_or("E_BINDING: retained original skin source part scope")?;
                if source_face["sourceKind"]!=piece.family{return Err("E_BINDING: measured/inferred skin source authority changed".into());}
                if src>=originals.len(){continue;}
                let local=count(&source_face["sourceFace"])?;
                for (corner,v) in ids.into_iter().enumerate(){
                    let (measured_row,exact)=b.with_live_scope(|b|source_row(source_face,&originals[src],piece,local,points[v],corner,max,joints,unity,b,c))?;
                    let class=if exact.is_some(){2}else{1};
                    let tolerance=if lock[v]==2&&class==2{0.}else{seam};
                    if lock[v]>0&&correction(&rows[v],&measured_row)>tolerance{return Ok(None);}
                    if class>lock[v]{rows[v]=measured_row;lock[v]=class;atoms[v]=exact.map(|point|(src,point));}
                }
            }
            if lock.iter().all(|v|*v==0){return Ok(None);}
            let mut adj=Vec::<Vec<(usize,f64)>>::with_capacity(points.len());
            for (i,row) in edge.into_iter().enumerate(){
                let mut out=Vec::new();
                for j in row{
                    b.charge(32,c)?;
                    let a=std::array::from_fn::<_,3,_>(|k|points[j][k]-points[i][k]);
                    let length=a[0].hypot(a[1]).hypot(a[2]);
                    let conductance=1./length;
                    if length==0.||!conductance.is_finite()||conductance<=0.{return Ok(None);}
                    out.push((j,conductance));
                }
                adj.push(out);
            }
            // Initial nearest topological seed ranks only the starting
            // iterate. The accepted complete field must satisfy the source
            // graph equations against unaltered measured weights.
            let mut queue=std::collections::VecDeque::new();
            for (i,&known) in lock.iter().enumerate(){if known>0{queue.push_back(i);}}
            while let Some(i)=queue.pop_front(){
                b.charge(16,c)?;
                for &(j,_) in &adj[i]{
                    b.charge(16,c)?;
                    if rows[j].is_empty(){rows[j]=rows[i].clone();queue.push_back(j);}
                }
            }
            if rows.iter().any(BTreeMap::is_empty){return Ok(None);}
            let mut obtained=None;
            for step in 0..=rounds{
                let mut maximum=0.0_f64;
                let mut next=Vec::<(usize,WeightRow)>::new();
                for (i,known) in lock.iter().enumerate(){
                    b.charge(12,c)?;
                    if *known!=0{continue;}
                    let value=average(&rows,&adj[i],b,c)?;
                    maximum=maximum.max(correction(&rows[i],&value));
                    next.push((i,value));
                }
                if maximum<=residual{obtained=Some(maximum);break;}
                if step!=rounds{for (i,v) in next{rows[i]=v;}}
            }
            let Some(remainder)=obtained else{return Ok(None);};
            worst=worst.max(remainder);
            let mut indices=Vec::new();let mut weights=Vec::new();
            for (i,row) in rows.into_iter().enumerate(){
                b.charge(48,c)?;
                let entries=row.into_iter().filter(|(_,w)|*w>0.).collect::<Vec<_>>();
                let total=entries.iter().map(|(_,w)|w).sum::<f64>();
                if entries.is_empty()||entries.len()>max||!total.is_finite()||(total-1.).abs()>unity{return Ok(None);}
                match lock[i]{2=>direct+=1,1=>restricted+=1,_=>inferred+=1}
                if let Some((src,point))=atoms[i]{
                    weights.push(originals[src]["weights"][point].clone());
                    indices.push(originals[src]["joint_indices"][point].clone());
                }else{
                    weights.push(json!(entries.iter().map(|(_,v)|*v).collect::<Vec<_>>()));
                    indices.push(json!(entries.iter().map(|(j,_)|*j).collect::<Vec<_>>()));
                }
            }
            rig["components"][part_index]["weights"]=json!(weights);
            rig["components"][part_index]["joint_indices"]=json!(indices);
        }
        rig["space"]=json!("rig-bind-world");rig["matrixConvention"]=measured["matrixConvention"].clone();
        rig["joints"]=measured["joints"].clone();rig["inverse_bind_matrices"]=measured["inverse_bind_matrices"].clone();
        rig["restPoseSha256"]=measured["restPoseSha256"].clone();
        Ok(Some((rig,json!({"schema":"asterion.character-original-bound-harmonic-rig-extension/1",
            "sourceRigEvidenceRoot":p["evidenceRoot"],"sourceMeasuredResultDigest":p["resultDigest"],"actualRigCatalogDigest":p["rigCatalogDigest"],
            "unchangedMeasuredVertexWeights":direct,"measuredSubfaceInterpolatedWeights":restricted,"inferredVertexWeights":inferred,
            "maximumActualGraphResidual":worst,"heldoutUsedForFitting":false,"originalJointCatalogUnchanged":true,
            "inferredSkinIsNotOriginalMeasuredAnatomy":true,"canonicalMutation":false}))))
    })
}

/// The source is usable by ordinary E04 even when no posed material has
/// been measured. Native color can be retained as rest appearance, not as
/// evidence its response was observed at all animated poses.
pub(super) fn ready_scene(assembled:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let p=&assembled["combinedRigPoseVerification"];
        if p["state"]!="retained-combined-rig-replayed-and-independently-measured"{return Ok(Value::Null);}
        let original=&p["nativeRiggedBody"];
        let actual=&assembled["nativeBody"];
        let geom=super::super::body_rig::body_geometry_digest(actual,b,c)?;
        let anchors=attached_rig::original_attachment_digest(assembled,b,c)?;
        if p["originalRestGeometryDigest"]!=geom||p["originalAttachmentCorrespondenceDigest"]!=anchors||
            p["heldoutUsedForFitting"]!=false||super::super::body_rig::body_geometry_digest(original,b,c)?!=geom||
            original["space"]!="rig-bind-world"||original["matrixConvention"]!="row-major"||original["units"]!="m"{
            return Err("E_BINDING: ordinary rigged reconstruction must reuse the exact independently observed assembled body".into());
        }
        let catalog=json!({"joints":original["joints"],"inverse_bind_matrices":original["inverse_bind_matrices"],
            "matrixConvention":original["matrixConvention"]});
        let catalog_digest=super::super::body_rig::digest("K01-measured-body-rig-catalog/v1",&catalog,b,c)?;
        let posed=&assembled["combinedMaterialAndRig"]["nativePosedMaterial"]["nativeRendererBinding"];
        let editable=&assembled["editableBody"];
        let rig_extent=crate::native_program::value_bytes(original,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(rig_extent.checked_add(8192).ok_or("E_LIMIT: reusable reconstructed native rig scene")?)?;
        let mut scene=original.clone();
        let mut observed=0usize;let mut inferred=0usize;let mut unresolved=0usize;
        let mut chosen="diagnostic-only-no-original-diffuse";
        if !posed.is_null(){
            if posed["bindingGeometryDigest"]!=geom||posed["attachmentCorrespondenceDigest"]!=anchors||posed["actualRigCatalogDigest"]!=catalog_digest{
                return Err("E_BINDING: posed native appearance refers to a different measured/inferred rest body".into());
            }
            let ready=&posed["nativeRiggedAppearanceBody"];
            let extent=crate::native_program::value_bytes(ready,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent)?;
            scene=ready.clone();
            observed=count(&posed["supportedNativeFaces"])?;unresolved=count(&posed["unresolvedNativeFaces"])?;
            chosen="independently-reobserved-native-posed-diffuse";
        }else if !editable.is_null(){
            if editable["bindingGeometryDigest"]!=geom||editable["attachmentCorrespondenceDigest"]!=anchors{
                return Err("E_BINDING: native editable rest diffuse uses the same original silhouette and geometry scope".into());
            }
            let colored=&editable["asset"];
            let visual=colored["components"].as_array().ok_or("E_BINDING: complete registered rest material parts")?;
            let painted=colored["materials"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: real native rest material catalog")?;
            let extent=crate::native_program::value_bytes(colored,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent)?;
            let parts=scene["components"].as_array_mut().filter(|v|v.len()==visual.len()).ok_or("E_BINDING: actual unchanged rig part roster")?;
            for (bound,paint) in parts.iter_mut().zip(visual){
                b.charge(96,c)?;
                if bound["id"]!=paint["id"]||bound["vertices"]!=paint["vertices"]||bound["triangles"]!=paint["triangles"]{
                    return Err("E_BINDING: every rest appearance chart must stay on the original supported rig face".into());
                }
                for field in ["normals","material","faceMaterials"]{bound[field]=paint[field].clone();}
            }
            scene["materials"]=json!(painted);
            observed=count(&editable["appearanceCoverage"]["independentlySupportedFaces"])?;
            inferred=count(&editable["appearanceCoverage"]["inferredDiffuseFaces"])?;
            unresolved=count(&editable["appearanceCoverage"]["unresolvedFaces"])?;
            chosen="original-bound-rest-diffuse-not-future-pose-observation";
        }else{
            scene["materials"]=json!([{"id":"unknown-body-appearance-diagnostic","baseColor":[0.5,0.5,0.5,1.]}]);
            for part in scene["components"].as_array_mut().ok_or("E_BINDING: actual rigged body components")?{
                b.charge(32,c)?;
                part["material"]=json!(0);
                unresolved=unresolved.checked_add(part["triangles"].as_array().ok_or("E_BINDING: actual oriented rig faces")?.len())
                    .ok_or("E_LIMIT: rigged display unresolved face count")?;
            }
        }
        let a=original["components"].as_array().ok_or("E_BINDING: original independently admitted rig component roster")?;
        let z=scene["components"].as_array().filter(|v|v.len()==a.len()).ok_or("E_BINDING: exactly the same materialized rig components")?;
        if super::super::body_rig::body_geometry_digest(&scene,b,c)?!=geom||
            ["joints","inverse_bind_matrices","frame","matrixConvention","restPoseSha256"].iter().any(|k|original[*k]!=scene[*k]){
            return Err("E_INTEGRITY: reusable reconstructed rig changes exact original geometry, joints or inverse binds".into());
        }
        let mut faces=0usize;
        for (one,two) in a.iter().zip(z){
            b.charge(64,c)?;
            if one["id"]!=two["id"]||one["weights"]!=two["weights"]||one["joint_indices"]!=two["joint_indices"]{
                return Err("E_INTEGRITY: appearance choice changed the independently supported original skin".into());
            }
            faces=faces.checked_add(one["triangles"].as_array().ok_or("E_BINDING: complete rig triangle incidence")?.len())
                .ok_or("E_LIMIT: rigged native surface coverage")?;
        }
        if observed.checked_add(inferred).and_then(|n|n.checked_add(unresolved))!=Some(faces){
            return Err("E_INTEGRITY: ordinary native rig source overclaims observed or inferred body material".into());
        }
        Ok(json!({"schema":"asterion.character-verified-reconstructed-rig-binding/1",
            "state":"native-reconstructed-body-rig-independently-replayed","nativeRiggedAppearanceBody":scene,
            "bindingGeometryDigest":geom,"actualRigCatalogDigest":catalog_digest,"attachmentCorrespondenceDigest":anchors,
            "originalFitAndHeldoutRecordDigests":p["sourceRecordDigests"],
            "registeredHeldoutPoseSha256":p["registeredPoseSha256"],
            "independentContinuousPoseProof":p["continuousPoseVerification"]["continuousShellProof"]==true,
            "measuredRigExtension":p["measuredRigExtension"],
            "supportedNativeFaces":observed,"inferredNativeFaces":inferred,"unresolvedNativeFaces":unresolved,
            "materialAuthority":chosen,"unknownAppearanceUsesNeutralDiagnosticOnly":true,"receiverTrainingRequired":false,
            "futurePoseCoverageCertified":false,"heldoutUsedForFitting":false,"canonicalMutation":false}))
    })
}
