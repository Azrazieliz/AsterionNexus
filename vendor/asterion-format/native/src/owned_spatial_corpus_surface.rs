//! Native surface-sequence targets derived from a genuine original GLB.
//! These are local rest-surface studies, not new authored rig/physical claims.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
#[path="owned_spatial_corpus_rig_surface.rs"]pub(crate) mod rig;
#[path="owned_spatial_corpus_morph_surface.rs"]pub(crate) mod morph;
#[path="owned_spatial_corpus_assembly_surface.rs"]mod assembly;
#[path="owned_spatial_corpus_hierarchy.rs"]pub(crate) mod hierarchy;
#[path="owned_spatial_corpus_articulated.rs"]pub(crate) mod articulated;

fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_SHAPE: actual source surface field".into())}
fn cap(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().ok_or("E_TYPE: signed surface extent")?)?)}
fn n(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: original surface value".into())}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: original source face index")?)?)}
fn sub(a:[f64;3],z:[f64;3])->[f64;3]{std::array::from_fn(|i|a[i]-z[i])}
fn d(a:[f64;3])->f64{a[0].hypot(a[1]).hypot(a[2])}
fn cross(a:[f64;3],z:[f64;3])->[f64;3]{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn tensor(shape:&[usize],values:Vec<i64>)->Value{json!({"shape":shape,"dtype":"int64","values":values})}
fn collect<const W:usize>(v:&[Value],count:usize)->Result<Vec<[f64;W]>>{
    if v.len()<count.checked_mul(W).ok_or("E_LIMIT: actual surface rows")?{return Err("E_SHAPE: actual complete surface field".into());}
    v.chunks_exact(W).take(count).map(|row|{
        let mut a=[0.;W];for (i,value) in row.iter().enumerate(){a[i]=n(value)?;}Ok(a)
    }).collect()
}
fn from_field<'a>(patch:&'a Value,name:&str)->Result<&'a Vec<Value>>{rows(&patch["fields"][name]["values"])}
fn count_mask(patch:&Value,name:&str)->Result<usize>{Ok(from_field(patch,name)?.iter().filter(|v|v.as_f64()==Some(1.)).count())}
fn connected(vertices:usize,faces:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<(usize,Option<usize>,Option<usize>)>{
    let mut edges=BTreeMap::<(usize,usize),Vec<bool>>::new();
    let mut graph=vec![BTreeSet::<usize>::new();vertices];
    for &[a,z,q] in faces{
        b.charge(12,c)?;
        for (x,y) in [(a,z),(z,q),(q,a)]{
            if x==y||x>=vertices||y>=vertices{return Err("E_TOPOLOGY: actual distinct face incidence".into());}
            graph[x].insert(y);graph[y].insert(x);edges.entry((x.min(y),x.max(y))).or_default().push(x<y);
        }
    }
    let visit=|g:&[BTreeSet<usize>],active:&BTreeSet<usize>,b:&mut Budget,c:&AtomicBool|->Result<usize>{
        let mut seen=BTreeSet::new();let mut count=0;
        for &root in active{if seen.contains(&root){continue;}count+=1;let mut stack=vec![root];while let Some(v)=stack.pop(){
            b.charge(1,c)?;if seen.insert(v){for &other in &g[v]{if !seen.contains(&other){stack.push(other);}}}
        }}Ok(count)
    };
    let active=(0..vertices).collect::<BTreeSet<_>>();
    let components=visit(&graph,&active,b,c)?;
    let mut boundary=BTreeSet::new();let mut boundary_graph=vec![BTreeSet::new();vertices];
    let mut manifold_oriented=true;
    for (&(x,y),directions) in &edges{
        b.charge(4,c)?;
        if directions.len()==1{boundary.insert(x);boundary.insert(y);boundary_graph[x].insert(y);boundary_graph[y].insert(x);}
        else if directions.len()!=2||directions[0]==directions[1]{manifold_oriented=false;}
    }
    // A vertex incident to multiple disconnected face fans is a
    // nonmanifold pinch even when every edge has at most two faces.
    let mut links=vec![BTreeMap::<usize,BTreeSet<usize>>::new();vertices];
    for &[a,z,q] in faces{for (x,y,v) in [(a,z,q),(z,q,a),(q,a,z)]{
        links[x].entry(y).or_default().insert(v);links[x].entry(v).or_default().insert(y);
    }}
    for link in &links{
        let Some((&root,_))=link.first_key_value() else{manifold_oriented=false;continue};
        let mut seen=BTreeSet::new();let mut stack=vec![root];
        while let Some(v)=stack.pop(){b.charge(1,c)?;if seen.insert(v){for &next in &link[&v]{if !seen.contains(&next){stack.push(next);}}}}
        if seen.len()!=link.len()||link.values().any(|r|r.len()>2){manifold_oriented=false;}
    }
    let loops=if manifold_oriented&&boundary.iter().all(|i|boundary_graph[*i].len()==2){
        Some(visit(&boundary_graph,&boundary,b,c)?)
    }else{None};
    let chi=vertices as i128-edges.len() as i128+faces.len() as i128;
    let genus=loops.and_then(|loops|{let v=2*components as i128-loops as i128-chi;
        if v>=0&&v%2==0{usize::try_from(v/2).ok()}else{None}});
    Ok((components,loops,genus))
}

fn sequence_fields(wire:&str,t:usize,brief:usize,label:&str)->Result<Value>{
    if wire.len().checked_add(1).is_none_or(|x|x>t){return Err("E_LIMIT: exact original native surface JSON exceeds the signed sequence capacity; enlarge actual topology or use finer complete windows".into());}
    let mut tokens=vec![0;t];let mut targets=vec![-100;t];tokens[0]=1;
    for (i,v) in wire.as_bytes().iter().enumerate(){targets[i]=8+*v as i64;tokens[i+1]=8+*v as i64;}
    targets[wire.len()]=2;
    let mut brief_tokens=vec![0;brief];brief_tokens[0]=1;
    let mut at=1;
    for ch in label.chars(){let mut utf=[0;4];let bytes=ch.encode_utf8(&mut utf).as_bytes();if at+bytes.len()>=brief{break;}
        for v in bytes{brief_tokens[at]=8+*v as i64;at+=1;}}
    brief_tokens[at]=2;
    Ok(json!({"brief_tokens":tensor(&[1,brief],brief_tokens),"tokens":tensor(&[1,t],tokens),"targets":tensor(&[1,t],targets)}))
}
pub(crate) fn prepare(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if selection["role"]=="surface-assembly"{
        let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
        let combined=b.with_live_scope(|b|assembly::prepare(decoded,selection,policy,b,c));b.max_work=limit;
        match combined{
            Ok(Some(out))=>{
                if let Ok(bytes)=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0){
                    b.reserve(bytes)?;return Ok(out);
                }
            },
            Ok(None)=>{},
            Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE","E_EVIDENCE","E_TOPOLOGY"].iter().any(|code|e.to_string().contains(code))=>{},
            Err(e)=>return Err(e),
        }
        let mut original=selection.clone();original["role"]=json!("surface-morph");
        return prepare_single(decoded,&original,policy,true,None,b,c);
    }
    prepare_single(decoded,selection,policy,true,None,b,c)
}
fn prepare_single(decoded:&Value,selection:&Value,policy:&Value,with_sequence:bool,worlds:Option<&[Option<crate::owned_spatial_corpus_patch::M4>]>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let events=&policy["events"];let t=cap(events,"tokenCapacity")?;let brief=cap(events,"briefCapacity")?;
        let patch_policy=crate::owned_spatial_corpus_events::patch_policy(events)?;
        // Native surface JSON has a different byte-token budget from event
        // tokens. Conservative per-face accounting is based on actual f64 JSON
        // width; the exact serialization is checked below, never truncated.
        let max_faces=if selection["hierarchyCompletePage"]==true{cap(&patch_policy,"maximumFaces")?}else{(t.saturating_sub(1024)/900).max(1)};
        let mut patch_policy=patch_policy;patch_policy["maximumFaces"]=json!(cap(&patch_policy,"maximumFaces")?.min(max_faces));
        if selection["role"]=="surface-morph"&&selection["hierarchyCompletePage"]!=true{patch_policy["maximumSurfaceTokenBytes"]=json!(t);}
        let patch=crate::owned_spatial_corpus_patch::extract_with_worlds(decoded,selection,&patch_policy,worlds,b,c)?;
        let vertices=count_mask(&patch,"positionValid")?;let faces=count_mask(&patch,"faceValid")?;
        // Legacy signed recipes remain static-only: a bind accessor is
        // neither the current world pose nor a measured posed surface.
        // The new explicit surface-uv curriculum rebases a real original
        // skin to an internally consistent editable bind-world model.
        let source_node=index(&patch["source"]["node"])?;
        let actual_morph=selection["role"]=="surface-morph"&&patch["source"]["frame"]=="original-accessor";
        let rigged=patch["source"]["frame"]=="original-accessor"&&(matches!(selection["role"].as_str(),Some("surface-uv"|"surface-geometry"))||
            actual_morph&&!decoded["nodes"][source_node]["skin"].is_null());
        if !rigged&&!actual_morph&&patch["source"]["frame"]!="original-active-world-metres"{return Err("E_EVIDENCE: original static world-surface label not established; use original rig event curriculum".into());}
        let uv_count=count_mask(&patch,"texcoordValid")?;
        let has_uv=uv_count==vertices;
        let recover_uv=matches!(selection["role"].as_str(),Some("surface-geometry"|"surface-morph"))&&uv_count==0&&
            crate::owned_spatial_corpus_patch::no_material_maps(decoded,&patch["source"]["observedSourceMaterial"]);
        if !has_uv&&!recover_uv{return Err("E_EVIDENCE: original UV observation missing; do not invent a trained texture chart".into());}
        b.reserve((vertices as u64).checked_mul(512).and_then(|n|n.checked_add((faces as u64).checked_mul(1024)?))
            .and_then(|n|n.checked_add(if with_sequence{(t as u64).checked_mul(128)?}else{0})).ok_or("E_LIMIT: actual surface teaching workspace")?)?;
        let positions=collect::<3>(from_field(&patch,"positions")?,vertices)?;
        let uv=if has_uv{Some(collect::<2>(from_field(&patch,"texcoords")?,vertices)?)}else{None};
        let flat=from_field(&patch,"topology")?;
        let mut triangles=Vec::new();let mut edge_lengths=Vec::new();
        let mut generated=vec![[0.;3];vertices];
        for row in flat.chunks_exact(3).take(faces){
            b.charge(24,c)?;let ids=[index(&row[0])?,index(&row[1])?,index(&row[2])?];
            if ids.iter().any(|x|*x>=vertices){return Err("E_INTEGRITY: original face target".into());}
            let [a,z,q]=ids.map(|i|positions[i]);let normal=cross(sub(z,a),sub(q,a));
            for i in ids{for k in 0..3{generated[i][k]+=normal[k];}}
            for (x,y) in [(a,z),(z,q),(q,a)]{edge_lengths.push(d(sub(x,y)));}
            triangles.push(ids);
        }
        let mut normals=collect::<3>(from_field(&patch,"normals")?,vertices)?;
        let validity=from_field(&patch,"normalValid")?;let mut derived=0usize;
        for (i,row) in normals.iter_mut().enumerate(){
            if validity[i].as_f64()!=Some(1.){
                let norm=d(generated[i]);if !norm.is_finite()||norm<=0.{return Err("E_EVIDENCE: selected geometry normal unresolved".into());}
                *row=generated[i].map(|v|v/norm);derived+=1;
            }
        }
        let (components,boundary,genus)=connected(vertices,&triangles,b,c)?;
        edge_lengths.sort_by(f64::total_cmp);
        let edge=*edge_lengths.get(edge_lengths.len()/2).filter(|v|v.is_finite()&&**v>0.).ok_or("E_EVIDENCE: actual source edge length")?;
        let material_index=patch["source"]["observedSourceMaterial"].as_u64();
        let mat=material_index.and_then(|i|decoded["document"]["materials"].get(i as usize)).cloned().unwrap_or(json!({}));
        let p=&mat["pbrMetallicRoughness"];
        let color=if p["baseColorFactor"].is_null(){json!([1.,1.,1.,1.])}else{p["baseColorFactor"].clone()};
        let metallic=if p["metallicFactor"].is_null(){1.}else{n(&p["metallicFactor"])?};
        let roughness=if p["roughnessFactor"].is_null(){1.}else{n(&p["roughnessFactor"])?};
        // "c" and "m" are local IDs, not semantic labels. Source identity
        // and face ordinals remain explicitly bound outside the model target.
        let mut material=json!({"id":"m","base_color":color,"metallic":metallic,"roughness":roughness,"native_controls":[0.,0.,0.,0.,0.,0.]});
        if let Some(value)=mat.get("doubleSided"){material["doubleSided"]=value.clone();}
        if let Some(value)=mat.get("emissiveFactor"){material["emissive"]=value.clone();}
        if selection["materialMapCurriculum"]=="glTF-PBR-map-role/3"{
            material["native_controls"]=json!(crate::owned_spatial_corpus_texture::material_map_flags(decoded,&mat));
        }else if selection.get("materialMapCurriculum").is_some(){return Err("E_TYPE: signed PBR surface role".into());}

        let mut target=json!({"lengthUnit":"m","frame":"world","matrixConvention":"row-major","componentCoordinates":"bind-world","skinConvention":"world-joint-times-inverse-bind",
            "components":[{"id":"c","vertices":positions,"triangles":triangles,"normals":normals,"uv":uv,"material":0,"weights":[],"joint_indices":[]}],
            "materials":[material],"joints":[],"inverse_bind_matrices":[],
            "surfaceConstruction":{"components":[{"component":"c","faceLabels":(0..faces).map(|i|format!("f{i}")).collect::<Vec<_>>(),
                "protectedVertices":[],"featureEdges":[],"targetEdgeLength":edge,"connectedComponents":components,"boundaryLoops":boundary,"genusSum":genus,"uvMode":if has_uv{"preserve"}else{"recover"}}]},
            "solidReconstruction":null});
        if recover_uv{
            // Padded tensor zeros are never geometry sequence targets.
            // Omit the unobserved chart, and teach the existing native
            // reconstruction contract as a future operation.
            target["components"][0].as_object_mut().unwrap().remove("uv");
        }
        let mut rig_receipt=None;
        if rigged{
            let learned=rig::prepare(decoded,&patch,cap(events,"jointCapacity")?,b,c)?;
            target["joints"]=learned["joints"].clone();target["inverse_bind_matrices"]=learned["inverse_bind_matrices"].clone();
            target["components"][0]["weights"]=learned["weights"].clone();
            target["components"][0]["joint_indices"]=learned["joint_indices"].clone();
            // The sequence uses all actual source vertex attributes,
            // represented in the source GLB binary32 round-trip precision.
            rig_receipt=Some(learned["receipt"].clone());
        }
        let morph_receipt=if selection["role"]=="surface-morph"{morph::prepare(decoded,&patch,&mut target,b,c)?}else{None};
        if actual_morph&&!rigged&&morph_receipt.is_none(){return Err("E_EVIDENCE: actual accessor source lacks an independently verified morph or skin basis".into());}
        let mut fields=if with_sequence{
            let wire=serde_json::to_string(&target)?;
            if rigged&&wire.len().checked_add(1).is_none_or(|x|x>t){return Err("E_EVIDENCE: complete original rig surface target exceeds actual signed sequence capacity".into());}
            let label=decoded["nodes"][source_node]["name"].as_str().unwrap_or("");
            sequence_fields(&wire,t,brief,label)?
        }else{json!({})};
        let mut construction=Value::Null;
        if selection["kind"]=="conditioning"{
            // Same typed field/relationship projection as actual production.
            // Source geometry facts are measured/derived, not invented semantic labels.
            let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
            for v in rows(&target["components"][0]["vertices"])?{b.charge(4,c)?;let v=rows(v)?;
                for axis in 0..3{let f=n(&v[axis])?;lo[axis]=lo[axis].min(f);hi[axis]=hi[axis].max(f);}}
            let extent=std::array::from_fn::<_,3,_>(|i|hi[i]-lo[i]);
            construction=json!({"component":{"id":"c","extent":extent,"vertices":vertices,"faces":faces,
                "connectedComponents":components,"material":"m"},"materials":[{"id":"m","metallic":metallic,"roughness":roughness}]});
            let mut limits=crate::operative::Limits::default();
            limits.memory_bytes=b.max_bytes.saturating_sub(b.live_bytes);limits.work=b.max_work.saturating_sub(b.work);
            let mut projection=crate::operative::Budget::new(limits,c);
            let result=crate::native_session::typed_geometry(&construction,&policy["construction"],&policy["merges"],&mut projection);
            b.charge(projection.work,c)?;
            let typed=result?;
            for (name,value) in typed.as_object().ok_or("E_INTEGRITY: actual Geometry typed fields")?{fields[name]=value.clone();}
        }
        let mut result=json!({"fields":fields,
            "source":{"schema":"asterion.e03-original-native-surface-sequence/1","originalSha256":decoded["sourceSha256"],"patch":patch["source"],
                "localSurfaceStudy":true,"surfaceJson":target,"actualAuthoredUVs":has_uv,"derivedNormalCount":derived,"typedConstruction":construction,
                "neutralNativeControlsUnobserved":true,"physicalCalibrationClaimed":false,"independentEvaluation":false}});
        if let Some(receipt)=rig_receipt{result["source"]["originalRigBindSurface"]=receipt;}
        if let Some(receipt)=morph_receipt{result["source"]["originalMorphBasis"]=receipt;}
        if recover_uv{result["source"]["uvObservationScope"]=json!({"state":"unobserved-original-chart","derivedUvTargets":false,"nativeRecoveryRequested":true,"actualMaterialMapsAbsent":true});}
        if selection["materialMapCurriculum"]=="glTF-PBR-map-role/3"{result["source"]["nativeControlsUnobserved"]=json!(false);result["source"]["materialMapCurriculum"]=selection["materialMapCurriculum"].clone();}
        Ok(result)
    }).and_then(|out|{let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes)?;Ok(out)})
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn complete_original_surface_teacher_preserves_uv_and_open_topology(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"sourceSha256":"a".repeat(64),"document":{"scene":0,"scenes":[{"nodes":[0]}]},
            "nodes":[{"index":0,"name":"panel","matrixLayout":"column-major","mesh":0,"children":[],"matrix":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[1.,2.,3.,1.]]}],
            "parts":[{"mesh":0,"primitive":0,"mode":"Triangles","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"indices":[0,1,2],
                "uv":[[0.,0.],[1.,0.],[0.,1.]],"morphTargets":[]}]});
        let policy=json!({"events":{"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":4096,"jointCapacity":4,"briefCapacity":32}});
        let actual=prepare(&source,&json!({"schema":"asterion.original-spatial-patch-auto/1","window":0}),&policy,&mut b,&c).unwrap();
        let target=&actual["source"]["surfaceJson"];
        assert_eq!(target["components"][0]["vertices"],json!([[1.,2.,3.],[2.,2.,3.],[1.,3.,3.]]));
        assert_eq!(target["components"][0]["uv"],json!([[0.,0.],[1.,0.],[0.,1.]]));
        assert_eq!(target["surfaceConstruction"]["components"][0]["connectedComponents"],1);
        assert_eq!(target["surfaceConstruction"]["components"][0]["boundaryLoops"],1);
        assert_eq!(target["surfaceConstruction"]["components"][0]["genusSum"],0);
        let bytes=actual["fields"]["targets"]["values"].as_array().unwrap().iter().take_while(|v|v.as_i64()!=Some(2)).map(|v|u8::try_from(v.as_i64().unwrap()-8).unwrap()).collect::<Vec<_>>();
        let recovered:Value=serde_json::from_slice(&bytes).unwrap();
        assert_eq!(recovered,*target);
        assert_eq!(actual["source"]["derivedNormalCount"],3);
        assert_eq!(actual["source"]["independentEvaluation"],false);
    }
    #[test]fn actual_uvless_plain_original_teaches_only_observed_surface_and_native_chart_recovery()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"sourceSha256":"a".repeat(64),"document":{"scene":0,"scenes":[{"nodes":[0]}],
            "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.2,0.6,0.4,1.],"metallicFactor":0.1}}]},
            "nodes":[{"index":0,"name":"unmapped sculpt","matrixLayout":"column-major","mesh":0,"children":[],"matrix":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[1.,2.,3.,1.]]}],
            "parts":[{"mesh":0,"primitive":0,"mode":"Triangles","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"indices":[0,1,2],"material":0,"morphTargets":[]}]});
        let policy=json!({"events":{"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":4096,"jointCapacity":4,"briefCapacity":32}});
        let old=json!({"schema":"asterion.original-spatial-patch-auto/1","window":0,"role":"surface-uv"});
        assert!(prepare(&source,&old,&policy,&mut b,&c).is_err());
        let selection=json!({"schema":"asterion.original-spatial-patch-auto/1","window":0,"role":"surface-geometry","materialMapCurriculum":"glTF-PBR-map-role/3"});
        let actual=prepare(&source,&selection,&policy,&mut b,&c)?;
        let target=&actual["source"]["surfaceJson"];
        assert_eq!(target["components"][0]["vertices"],json!([[1.,2.,3.],[2.,2.,3.],[1.,3.,3.]]));
        assert!(target["components"][0].get("uv").is_none());
        assert_eq!(target["surfaceConstruction"]["components"][0]["uvMode"],"recover");
        assert_eq!(target["materials"][0]["base_color"],json!([0.2,0.6,0.4,1.]));
        assert_eq!(actual["source"]["actualAuthoredUVs"],false);
        assert_eq!(actual["source"]["uvObservationScope"]["derivedUvTargets"],false);
        let bytes=actual["fields"]["targets"]["values"].as_array().unwrap().iter().take_while(|v|v.as_i64()!=Some(2)).map(|v|u8::try_from(v.as_i64().unwrap()-8).unwrap()).collect::<Vec<_>>();
        assert_eq!(serde_json::from_slice::<Value>(&bytes)?,*target);
        // A material map exists but its actual chart is absent. This is
        // not a valid untextured lesson; preserve the original evidence.
        let mut missing=source.clone();
        missing["document"]["materials"][0]["extensions"]["KHR_materials_clearcoat"]["clearcoatTexture"]=json!({"index":0,"texCoord":1});
        assert!(prepare(&missing,&selection,&policy,&mut b,&c).is_err());
        // Normal historical surface remains represented identically when
        // its actual chart is supplied; the new selector doesn't replace it.
        let mut mapped=source; mapped["parts"][0]["uv"]=json!([[0,0],[1,0],[0,1]]);
        let observed=prepare(&mapped,&selection,&policy,&mut b,&c)?;
        assert_eq!(observed["source"]["surfaceJson"]["components"][0]["uv"],json!([[0.,0.],[1.,0.],[0.,1.]]));
        assert_eq!(observed["source"]["surfaceJson"]["surfaceConstruction"]["components"][0]["uvMode"],"preserve");
        Ok(())
    }
    #[test]fn actual_morph_glb_teaches_complete_editable_coefficients_and_default_weights()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"lengthUnit":"m","frame":"world","componentCoordinates":"bind-world","matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "components":[{"id":"expression","vertices":[[0.,0.,0.],[2.,0.,0.],[1.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.5,1.]],"material":0,
                "tangents":[[1.,0.,0.,1.],[1.,0.,0.,1.],[1.,0.,0.,1.]],
                "morphTargets":[{"positions":[[0.,0.,0.],[0.,0.,0.],[0.125,0.,0.25]],"normals":[[0.,0.,0.],[0.,0.,0.],[0.125,0.,0.]]},
                    {"positions":[[0.,0.,0.],[0.25,0.,0.],[0.,0.,0.]],"tangents":[[0.,0.,0.],[0.,0.125,0.],[0.,0.,0.]]}],
                "morphWeights":[0.375,0.125],"joint_indices":[],"weights":[]}],
            "joints":[],"inverse_bind_matrices":[],"materials":[{"id":"skin","base_color":[1.,1.,1.,1.],"metallic":0.,"roughness":1.}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&cancel)?;
        let policy=json!({"events":{"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":8192,"jointCapacity":8,"briefCapacity":32}});
        let selection=json!({"schema":"asterion.original-spatial-patch-auto/1","window":0,"role":"surface-morph"});
        let actual=prepare(&decoded,&selection,&policy,&mut b,&cancel)?;
        let target=&actual["source"]["surfaceJson"];
        assert_eq!(target["components"][0]["vertices"],source["components"][0]["vertices"]);
        assert_eq!(target["components"][0]["morphTargets"],source["components"][0]["morphTargets"]);
        assert_eq!(target["components"][0]["morphWeights"],source["components"][0]["morphWeights"]);
        assert_eq!(target["components"][0]["tangents"],source["components"][0]["tangents"]);
        assert_eq!(actual["source"]["originalMorphBasis"]["posedSurfaceClaimed"],false);
        assert_eq!(actual["source"]["originalMorphBasis"]["completeTargetRoster"],true);
        let reopened=crate::owned_codec::encode(&program,&json!({"media":target}),&mut b,&cancel)?;
        let reopened=crate::owned_codec::decode(&program,&json!({"bytes":reopened["bytes"]}),&mut b,&cancel)?;
        assert_eq!(reopened["parts"][0]["morphTargets"],decoded["parts"][0]["morphTargets"]);
        assert_eq!(reopened["parts"][0]["morphWeights"],decoded["parts"][0]["morphWeights"]);
        Ok(())
    }
    #[test]fn real_rigged_glb_surface_teacher_keeps_editable_bind_skin()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"lengthUnit":"m","frame":"world","componentCoordinates":"bind-world","matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "components":[{"id":"cloth","vertices":[[0.,0.,0.],[2.,0.,0.],[1.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.5,1.]],"material":0,
                "joint_indices":[[0],[1],[0,1]],"weights":[[1.],[1.],[0.25,0.75]]}],
            "joints":[{"id":"root","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]},
                {"id":"tip","parent":0,"translation":[2.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}],
            "inverse_bind_matrices":[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]],
                [[1.,0.,0.,-2.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]],
            "materials":[{"id":"cloth","base_color":[1.,1.,1.,1.],"metallic":0.,"roughness":1.}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&cancel)?;
        let policy=json!({"events":{"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":4096,"jointCapacity":8,"briefCapacity":32}});
        let selection=json!({"schema":"asterion.original-spatial-patch-auto/1","window":0,"role":"surface-uv"});
        let actual=prepare(&decoded,&selection,&policy,&mut b,&cancel)?;
        let target=&actual["source"]["surfaceJson"];
        assert_eq!(target["joints"].as_array().unwrap().len(),2);
        assert_eq!(target["components"][0]["weights"],source["components"][0]["weights"]);
        assert_eq!(target["components"][0]["joint_indices"],source["components"][0]["joint_indices"]);
        assert_eq!(actual["source"]["originalRigBindSurface"]["verifiedBindIdentityResidual"],0.);
        let reopened=crate::owned_codec::encode(&program,&json!({"media":target}),&mut b,&cancel)?;
        let rendered=crate::owned_codec::decode(&program,&json!({"bytes":reopened["bytes"]}),&mut b,&cancel)?;
        assert_eq!(rendered["skins"][0]["joints"].as_array().unwrap().len(),2);
        Ok(())
    }

}
