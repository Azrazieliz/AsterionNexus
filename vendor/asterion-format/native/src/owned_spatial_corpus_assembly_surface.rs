//! Real source assembly teacher. The same native scene's original static
//! primitives retain their shared world placement and actual material
//! ownership. A partial selected source-face roster never becomes a
//! claimed complete original asset or invented semantic relationship.
use super::*;
use crate::owned_spatial_corpus_patch::{self,AssemblyPart};
fn selection(part:&AssemblyPart,amount:usize,visit:u64,material_scope:&Value)->Value{
    let spans=part.faces.div_ceil(amount);let first=(visit%spans as u64)as usize*amount;
    let mut q=json!({"schema":"asterion.original-spatial-patch/1","node":part.node,"primitive":part.primitive,
        "firstFace":first,"faceCount":amount.min(part.faces-first),"frame":"original-active-world-metres","role":"surface-morph"});
    if !material_scope.is_null(){q["materialMapCurriculum"]=material_scope.clone();}q
}
pub(super) fn prepare(decoded:&Value,chosen:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let events=&policy["events"];let t=cap(events,"tokenCapacity")?;let brief=cap(events,"briefCapacity")?;
    let source_capacity=cap(chosen,"assemblyComponentCapacity")?;
    let material_capacity=cap(chosen,"assemblyMaterialCapacity")?;
    if source_capacity<2||material_capacity==0{return Ok(None);}
    let patch_policy=crate::owned_spatial_corpus_events::patch_policy(events)?;
    let Some(roster)=owned_spatial_corpus_patch::assembly_roster(decoded,&patch_policy,b,c)?else{return Ok(None);};
    let visit=chosen["window"].as_u64().ok_or("E_TYPE: actual assembly source window")?;
    let max_faces=(t.saturating_sub(1024)/900).max(1).min(cap(&patch_policy,"maximumFaces")?).min(cap(&patch_policy,"maximumVertices")?/3);
    if max_faces==0{return Ok(None);}
    let count=roster.parts.len().min(source_capacity);
    // A conservative per-part share proposes complete source windows,
    // never truncates a serialized target. Actual measured wire extent
    // may allow additional complete parts; retain every one that fits.
    let share=max_faces.saturating_mul(2).div_ceil(count).max(1).min(max_faces);
    let start=(visit%roster.parts.len()as u64)as usize;
    let mut target=json!({"lengthUnit":"m","frame":"world","matrixConvention":"row-major","componentCoordinates":"bind-world","skinConvention":"world-joint-times-inverse-bind",
        "components":[],"materials":[],"joints":[],"inverse_bind_matrices":[],"surfaceConstruction":{"components":[]},"solidReconstruction":null});
    let mut materials=BTreeMap::<Option<u64>,usize>::new();
    let mut sources=Vec::new();let mut labels=Vec::new();let mut accepted_faces=0usize;let mut derived_normals=0usize;let mut all_uv=true;
    for serial in 0..roster.parts.len(){
        if sources.len()>=source_capacity{break;}
        let part=&roster.parts[(start+serial)%roster.parts.len()];
        let mut amount=part.faces.min(if part.faces<=share{part.faces}else{share});
        while amount>0{
            let q=selection(part,amount,visit,&chosen["materialMapCurriculum"]);
            let prepared=b.with_live_scope(|b|prepare_single(decoded,&q,policy,false,Some(&roster.worlds),b,c));
            let mut original=match prepared{
                Ok(v)=>v,Err(e)if ["E_EVIDENCE","E_LIMIT","E_TOPOLOGY"].iter().any(|code|e.to_string().contains(code))=>{amount/=2;continue;},
                Err(e)=>return Err(e),
            };
            let mut source=original["source"].take();
            let mut surface=source["surfaceJson"].take();
            let mut component=surface["components"][0].take();
            let mut material=surface["materials"][0].take();
            let mut requirement=surface["surfaceConstruction"]["components"][0].take();
            let patch=source["patch"].take();let material_key=patch["observedSourceMaterial"].as_u64();
            let slot=target["components"].as_array().unwrap().len();let id=format!("c{slot}");
            let new_material=!materials.contains_key(&material_key);
            if new_material&&materials.len()>=material_capacity{break;}
            let material_index=materials.get(&material_key).copied().unwrap_or(materials.len());
            let name=format!("m{material_index}");material["id"]=json!(name);
            if !new_material&&target["materials"][material_index]!=material{return Err("E_INTEGRITY: same original source material changed between assembly components".into());}
            component["id"]=json!(id);component["material"]=json!(material_index);requirement["component"]=json!(id);
            if part.reflected{
                // The GLB active node instance has a negative determinant.
                // Its authored front face is reversed when baking to world.
                for face in component["triangles"].as_array_mut().unwrap(){face.as_array_mut().unwrap().swap(1,2);}
                let derived=source["derivedNormalCount"].as_u64().unwrap_or(0);
                if derived!=0{
                    let normals=component["normals"].as_array_mut().unwrap();
                    if derived!=normals.len()as u64{return Err("E_INTEGRITY: partial derived source normals under reflection".into());}
                    for row in normals{let values=row.as_array_mut().unwrap();for v in values{*v=json!(-n(v)?);}}
                }
            }
            // The exact complete lexical sequence, not an estimated
            // number of triangles, decides whether the proposal fits.
            let retained=[&component,&requirement,&material].into_iter().try_fold(0u64,|sum,row|->Result<u64>{
                sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: actual retained assembly component".into())
            })?;
            b.reserve(retained)?;
            target["components"].as_array_mut().unwrap().push(component);
            target["surfaceConstruction"]["components"].as_array_mut().unwrap().push(requirement);
            if new_material{target["materials"].as_array_mut().unwrap().push(material);}
            let wire=serde_json::to_string(&target)?;b.charge(wire.len()as u64,c)?;
            if wire.len().checked_add(1).is_none_or(|v|v>t){
                target["components"].as_array_mut().unwrap().pop();
                target["surfaceConstruction"]["components"].as_array_mut().unwrap().pop();
                if new_material{target["materials"].as_array_mut().unwrap().pop();}
                b.release(retained);amount/=2;continue;
            }
            let before=cap(&patch,"firstOriginalFace")?;let after=cap(&patch,"pastLastOriginalFace")?;
            accepted_faces=accepted_faces.checked_add(after-before).ok_or("E_LIMIT: actual assembly accepted faces")?;
            derived_normals=derived_normals.checked_add(cap(&source,"derivedNormalCount")?).ok_or("E_LIMIT: source assembly normal count")?;
            all_uv&=source["actualAuthoredUVs"]==true;
            if new_material{materials.insert(material_key,material_index);}
            let exact_patch=json!({"component":id,"source":patch,"completeOriginalPrimitive":before==0&&after==part.faces,"originalFrontWindingReflected":part.reflected});
            let bytes=crate::native_program::value_bytes(&exact_patch,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes)?;
            sources.push(exact_patch);
            if let Some(name)=decoded["nodes"][part.node]["name"].as_str().filter(|v|!v.is_empty()){
                if !labels.iter().any(|v|v==name){labels.push(name.to_owned());}
            }
            break;
        }
    }
    if sources.len()<2{return Ok(None);}
    let complete=sources.len()==roster.parts.len()&&sources.iter().all(|v|v["completeOriginalPrimitive"]==true);
    let primary=sources[0]["source"].clone();
    let wire=serde_json::to_string(&target)?;
    b.reserve((t as u64).checked_mul(128).ok_or("E_LIMIT: actual assembly sequence workspace")?)?;
    let fields=sequence_fields(&wire,t,brief,&labels.join("\n"))?;
    Ok(Some(json!({"fields":fields,"source":{"schema":"asterion.e03-original-native-surface-sequence/1","originalSha256":decoded["sourceSha256"],
        "patch":primary,"surfaceJson":target,"localSurfaceStudy":!complete,"actualAuthoredUVs":all_uv,"derivedNormalCount":derived_normals,
        "typedConstruction":null,"neutralNativeControlsUnobserved":false,"physicalCalibrationClaimed":false,"independentEvaluation":false,
        "actualOriginalAssembly":{"schema":"asterion.e03-shared-world-source-assembly/1","componentPatches":sources,
            "actualActivePrimitiveCount":roster.parts.len(),"selectedOriginalFaces":accepted_faces,"wholeOriginalStaticGeometryCovered":complete,
            "actualSharedWorldCoordinates":true,"actualSourceMaterialIdentityPreserved":true,"surfaceTargetContainsOriginalTextureImageBytes":false,"inventedSemanticRelations":false,
            "sourceUnmodified":true,"cameraCalibrationClaimed":false}}})))
}
