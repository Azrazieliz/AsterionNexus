//! Independent original complete skinned pages in a shared bind chart.
//! Each page compact palette is derived from actual source skin accessors,
//! not inferred from names, and can exceed total monolithic decoder context.
use super::*;
use crate::owned_geometry_articulated_hierarchy as wire;
use super::hierarchy::{source_name,text_fields};
struct Joint{parent:Option<usize>,record:Value,bind:Value}
pub(crate) fn prepare(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if selection.get("articulatedHierarchyCurriculum").is_none(){return Ok(None);}
    if selection["articulatedHierarchyCurriculum"]!=wire::MARKER||selection["kind"]!="surface-reference"{return Err("E_TYPE: signed articulated original curriculum".into());}
    let visit=selection["window"].as_u64().ok_or("E_TYPE: actual articulated visit")?;
    let sha=decoded["sourceSha256"].as_str().filter(|s|s.len()==64).ok_or("E_INTEGRITY: exact articulated original")?;
    let phase=u64::from(u8::from_str_radix(&sha[..2],16)?);
    let reference=selection["articulatedReferenceCurriculum"]==wire::REFERENCE_MARKER;
    if selection.get("articulatedReferenceCurriculum").is_some()&&!reference{return Err("E_TYPE: exact articulated reference curriculum".into());}
    // Alternate visual and dropout lessons with source-stable phase. All
    // historical V9 visits retain their original mode and reference zeros.
    let cycle=if reference{(visit%5+phase%5)%5}else{(visit%3+phase%3)%3};
    let mode=if cycle>2{cycle-2}else{cycle};if mode==0{return Ok(None);}
    let request_visual=reference&&cycle>=3;
    b.with_live_scope(|b|{
        let events=&policy["surface"]["events"];let t=cap(events,"tokenCapacity")?;let brief=cap(events,"briefCapacity")?;
        let patch_policy=crate::owned_spatial_corpus_events::patch_policy(events)?;
        let Some(roster)=crate::owned_spatial_corpus_patch::articulated_roster(decoded,&patch_policy,b,c)?else{return Ok(None)};
        if roster.parts.len()>cap(selection,"assemblyComponentCapacity")?{return Ok(None);}
        let names=roster.parts.iter().enumerate().map(|(i,p)|{
            let name=source_name(&decoded["nodes"][p.node]["name"],brief).or_else(||source_name(&decoded["document"]["nodes"][p.node]["name"],brief));
            name.map_or_else(||format!("part {}",i+1),|v|format!("{}: {v}",i+1))
        }).collect::<Vec<_>>();
        if names.iter().any(|n|n.len()>cap(selection,"hierarchyNameCapacity").unwrap_or(0)){return Ok(None);}
        let doc=&decoded["document"];let scene=usize::try_from(doc["scene"].as_u64().unwrap_or(0))?;
        let subject=source_name(&doc["scenes"][scene]["extras"]["title"],brief).or_else(||source_name(&doc["scenes"][scene]["name"],brief))
            .or_else(||source_name(&doc["asset"]["extras"]["title"],brief)).unwrap_or_else(||names.join(", "));
        let selected=usize::try_from((visit/if reference{5}else{3}).wrapping_add(phase)%roster.parts.len()as u64)?;
        let mut poses:Vec<Value>=Vec::new();let mut source_palettes:Vec<Vec<usize>>=Vec::new();let mut saved_page=None;
        let mut material_slots=BTreeMap::<Option<u64>,usize>::new();let mut materials=Vec::new();let mut joint_catalog=BTreeMap::<usize,Joint>::new();
        let mut provenance=Vec::new();let mut aggregate=0usize;
        for (i,p)in roster.parts.iter().enumerate(){
            if p.faces>cap(&patch_policy,"maximumFaces")?{return Ok(None);}
            let q=json!({"schema":"asterion.original-spatial-patch/1","node":p.node,"primitive":p.primitive,"firstFace":0,"faceCount":p.faces,
                "frame":"original-accessor","role":"surface-morph","materialMapCurriculum":selection["materialMapCurriculum"],"hierarchyCompletePage":true});
            let result=b.with_live_scope(|b|{
                let original=prepare_single(decoded,&q,&policy["surface"],false,Some(&roster.worlds),b,c)?;
                let source=&original["source"];let patch=&source["patch"];
                if patch["firstOriginalFace"]!=0||patch["pastLastOriginalFace"]!=p.faces as u64{return Err("E_EVIDENCE: actual complete original skin page absent".into());}
                let asset=&source["surfaceJson"];let observed=&source["originalRigBindSurface"];
                if observed["schema"]!="asterion.e03-original-rig-bind-surface/1"||source.get("originalMorphBasis").is_some(){
                    return Err("E_EVIDENCE: actual original bind surface prerequisite".into());}
                let ordinals=rows(&observed["originalJointNodeOrdinals"])?.iter().map(index).collect::<Result<Vec<_>>>()?;
                let joints=rows(&asset["joints"])?;let binds=rows(&asset["inverse_bind_matrices"])?;
                if joints.len()!=ordinals.len()||joints.len()!=binds.len(){return Err("E_EVIDENCE: actual original skin palette incidence".into());}
                let(mut pose,page,material)=wire::page(asset,&names[i],b,c)?;
                pose["material"]=Value::Null;
                Ok((pose,page,material,patch.clone(),ordinals,joints.clone(),binds.clone()))
            });
            let (mut pose,page,mut material,patch,ordinals,joints,binds)=match result{
                Ok(v)=>v,Err(e)if ["E_EVIDENCE","E_LIMIT","E_RESOURCE","E_TOPOLOGY","E_BUDGET"].iter().any(|x|e.to_string().contains(x))=>return Ok(None),Err(e)=>return Err(e)};
            let text=serde_json::to_string(&page)?;if text.len()+1>t{return Ok(None);}
            aggregate=aggregate.checked_add(text.len()).ok_or("E_LIMIT: actual aggregate weighted surface bytes")?;
            for (k,&ordinal)in ordinals.iter().enumerate(){
                let joint=&joints[k];let parent=if joint["parent"].is_null(){None}else{Some(*ordinals.get(index(&joint["parent"])?).ok_or("E_EVIDENCE: actual original compact parent")?)};
                let mut row=joint.clone();row["parent"]=json!(parent);
                let name=source_name(&decoded["nodes"][ordinal]["name"],brief).map_or_else(||format!("joint {ordinal}"),|name|format!("{ordinal}: {name}"));
                if name.len()>cap(selection,"hierarchyNameCapacity")?{return Ok(None);}
                row["id"]=json!(name);
                if let Some(prior)=joint_catalog.get(&ordinal){
                    if prior.parent!=parent||prior.record!=row||prior.bind!=binds[k]{return Ok(None);}
                }else{
                    let extent=crate::native_program::value_bytes(&row,b.max_bytes.saturating_sub(b.live_bytes),0)?
                        .checked_add(crate::native_program::value_bytes(&binds[k],b.max_bytes.saturating_sub(b.live_bytes),0)?).ok_or("E_LIMIT: actual shared bind catalogue")?;
                    b.reserve(extent)?;joint_catalog.insert(ordinal,Joint{parent,record:row,bind:binds[k].clone()});
                }
            }
            let source_material=patch["observedSourceMaterial"].as_u64();let slot=material_slots.get(&source_material).copied().unwrap_or(materials.len());
            material["id"]=json!(format!("m{slot}"));
            if slot==materials.len(){if materials.len()>=cap(selection,"assemblyMaterialCapacity")?{return Ok(None);}
                b.reserve(crate::native_program::value_bytes(&material,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                material_slots.insert(source_material,slot);materials.push(material);
            }else if material!=materials[slot]{return Ok(None);}
            pose["material"]=json!(slot);
            b.reserve(crate::native_program::value_bytes(&pose,b.max_bytes.saturating_sub(b.live_bytes),0)?
                .checked_add(crate::native_program::value_bytes(&patch,b.max_bytes.saturating_sub(b.live_bytes),0)?).and_then(|n|n.checked_add((ordinals.len()as u64)*24))
                .ok_or("E_LIMIT: retained authored part relation")?)?;
            poses.push(pose);provenance.push(patch);source_palettes.push(ordinals);
            if i==selected{b.reserve(text.len()as u64)?;saved_page=Some(text);}
        }
        if joint_catalog.is_empty()||joint_catalog.len()>cap(events,"jointCapacity")?{return Ok(None);}
        let mut order=Vec::new();let mut pending=joint_catalog.keys().copied().collect::<BTreeSet<_>>();
        while !pending.is_empty(){b.charge(pending.len()as u64,c)?;
            let Some(next)=pending.iter().copied().find(|key|joint_catalog[key].parent.is_none_or(|p|order.contains(&p)))else{return Ok(None)};
            pending.remove(&next);order.push(next);}
        let slots=order.iter().enumerate().map(|(i,&ordinal)|(ordinal,i)).collect::<BTreeMap<_,_>>();
        let joints=order.iter().map(|ordinal|{let mut row=joint_catalog[ordinal].record.clone();row["parent"]=json!(joint_catalog[ordinal].parent.map(|p|slots[&p]));row}).collect::<Vec<_>>();
        let required=json!(joints);let (_,derived_binds)=match wire::binds(&required,b,c){Ok(v)=>v,Err(_)=>return Ok(None)};
        // Validate that global reconstructed bind palettes preserve the
        // original accessor's metric transform, not merely close themselves.
        for(i,ordinal)in order.iter().enumerate(){let a=rows(&derived_binds[i])?;let z=rows(&joint_catalog[ordinal].bind)?;
            for r in 0..4{for k in 0..4{if (n(&a[r][k])?-n(&z[r][k])?).abs()>1e-5{return Ok(None);}}}}
        // A current scene pose is not automatically the actual bind
        // target. Only a measured shared identity mesh chart and every
        // world joint times original inverse-bind closing to identity
        // establishes a valid render-to-bind training pair.
        let mut bind_matches_scene=false;
        if reference{
            use super::rig::{identity,mul,Matrix};
            let unit=identity();
            let mesh_ok=roster.parts.iter().all(|p|roster.worlds[p.node].is_some_and(|m|
                (0..4).all(|r|(0..4).all(|k|(m[k][r]-unit[r][k]).abs()<=1e-6))));
            bind_matches_scene=mesh_ok;
            for ordinal in &order{
                b.charge(256,c)?;
                let Some(world)=roster.worlds[*ordinal]else{bind_matches_scene=false;break;};
                let world:Matrix=std::array::from_fn(|r|std::array::from_fn(|k|world[k][r]));
                let bind=&joint_catalog[ordinal].bind;let mut inverse=unit;
                for r in 0..4{for k in 0..4{inverse[r][k]=n(&bind[r][k])?;}}
                let residual=mul(world,inverse);
                if (0..4).any(|r|(0..4).any(|k|(residual[r][k]-unit[r][k]).abs()>1e-5)){bind_matches_scene=false;break;}
            }
        }
        for(i,row)in poses.iter_mut().enumerate(){row["jointPalette"]=json!(source_palettes[i].iter().map(|v|slots[v]).collect::<Vec<_>>());}
        let layout=json!({"parts":poses,"materials":materials,"joints":required});let encoded=serde_json::to_string(&layout)?;
        if encoded.len()+1>t{return Ok(None);}
        let names_for_page=source_palettes[selected].iter().map(|ordinal|joint_catalog[ordinal].record["id"].as_str().unwrap().to_owned()).collect::<Vec<_>>();
        let prompt=if mode==1{wire::prompt("layout",&subject,None,None,brief)}else{wire::prompt("page",&subject,Some(&names[selected]),Some(&names_for_page),brief)};
        let prompt=match prompt{Ok(v)=>v,Err(_)=>return Ok(None)};
        let text=if mode==1{encoded}else{saved_page.ok_or("E_INTERNAL: actual selected articulated page")?};
        let fields=text_fields(&text,&prompt,t,brief,policy,b)?;
        let mut result=json!({"fields":fields,"source":{"schema":"asterion.e03-original-model-derived-views/1","originalSha256":sha,
            "patch":provenance[selected],"observations":[],"appearanceSurfaceTarget":{"actualOriginalDerived":true,"explicitReferenceDropout":true,
                "nativeArticulatedHierarchy":{"schema":wire::MARKER,"mode":if mode==1{"layout"}else{"page"},"selectedPart":selected,
                    "layout":layout,"componentPatches":provenance,"aggregatePageBytes":aggregate,"completeOriginalSharedBindGeometry":true,
                    "actualTarget":serde_json::from_str::<Value>(&text)?,"sourcePrompt":prompt}},
            "correspondenceTarget":null,"solidTarget":null,"sourceUnmodified":true,"physicalCalibrationClaimed":false,"independentEvaluation":false}});
        if reference{
            result["source"]["appearanceSurfaceTarget"]["nativeArticulatedHierarchy"]["referenceCurriculum"]=json!(wire::REFERENCE_MARKER);
            result["source"]["appearanceSurfaceTarget"]["nativeArticulatedHierarchy"]["actualSceneBindMatchesTarget"]=json!(bind_matches_scene);
            result["source"]["appearanceSurfaceTarget"]["nativeArticulatedHierarchy"]["requestedVisualTeacher"]=json!(request_visual&&bind_matches_scene);
        }
        Ok(Some(result))
    })
}
