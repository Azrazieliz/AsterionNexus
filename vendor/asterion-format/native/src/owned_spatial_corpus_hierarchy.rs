//! Learn complete original static component pages even when the sum of
//! their editable surfaces exceeds a single native decoder token window.
use super::*;
use crate::owned_geometry_hierarchy as wire;
pub(super) fn source_name(v:&Value,capacity:usize)->Option<String>{v.as_str().filter(|s|s.len()<=capacity&&!s.trim().is_empty()).map(|s|s.trim().to_owned())}
pub(super) fn text_fields(text:&str,prompt:&str,t:usize,brief:usize,policy:&Value,b:&mut Budget)->Result<Value>{
    b.reserve((t as u64).checked_mul(128).and_then(|n|n.checked_add((brief as u64).checked_mul(64)?)).ok_or("E_LIMIT: actual hierarchy byte sequence workspace")?)?;
    let mut fields=sequence_fields(text,t,brief,prompt)?;
        let (h,w,views,channels)=(cap(&policy["reference"],"height")?,cap(&policy["reference"],"width")?,
            cap(&policy["reference"],"views")?,cap(&policy["reference"],"channels")?);
        let pixels=h.checked_mul(w).and_then(|n|n.checked_mul(views)).and_then(|n|n.checked_mul(channels)).ok_or("E_LIMIT: actual hierarchy text-only reference extent")?;
        b.reserve((pixels as u64).checked_mul(64).ok_or("E_LIMIT: actual hierarchy text-only references")?)?;
        fields["reference_images"]=tensor(&[1,views,channels,h,w],vec![0;pixels]);fields["reference_images"]["dtype"]=json!("f32");
        fields["reference_valid"]=tensor(&[1,views],vec![0;views]);fields["reference_valid"]["dtype"]=json!("f32");
    Ok(fields)
}
pub(crate) fn prepare(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if selection.get("hierarchicalSurfaceCurriculum").is_none(){return Ok(None);}
    if selection["hierarchicalSurfaceCurriculum"]!=wire::MARKER||selection["kind"]!="surface-reference"{return Err("E_TYPE: signed native hierarchy curriculum".into());}
    let visit=selection["window"].as_u64().ok_or("E_TYPE: actual hierarchy visit")?;
    let sha=decoded["sourceSha256"].as_str().filter(|s|s.len()==64).ok_or("E_INTEGRITY: actual hierarchy original")?;
    let phase=u64::from(u8::from_str_radix(&sha[..2],16)?);
    let mode=(visit%3+phase%3)%3;
    if mode==0{return Ok(None);} // preserve direct, visual and rig curriculum
    b.with_live_scope(|b|{
        let events=&policy["surface"]["events"];let t=cap(events,"tokenCapacity")?;let brief=cap(events,"briefCapacity")?;
        let patch_policy=crate::owned_spatial_corpus_events::patch_policy(events)?;
        let Some(roster)=crate::owned_spatial_corpus_patch::assembly_roster(decoded,&patch_policy,b,c)?else{
            if mode!=1{return Ok(None);}
            let doc=&decoded["document"];let scene=usize::try_from(doc["scene"].as_u64().unwrap_or(0))?;
            let subject=source_name(&doc["scenes"][scene]["extras"]["title"],brief).or_else(||source_name(&doc["scenes"][scene]["name"],brief))
                .or_else(||source_name(&doc["asset"]["extras"]["title"],brief))
                .or_else(||decoded["nodes"].as_array().and_then(|r|r.iter().find(|n|!n["mesh"].is_null())).and_then(|n|source_name(&n["name"],brief)));
            let Some(subject)=subject else{return Ok(None);};
            let prompt=match wire::prompt("layout",&subject,None,brief){Ok(v)=>v,Err(_)=>return Ok(None)};
            let text="{\"materials\":[],\"parts\":[]}";
            let fields=text_fields(text,&prompt,t,brief,policy,b)?;
            return Ok(Some(json!({"fields":fields,"source":{"schema":"asterion.e03-original-model-derived-views/1",
                "originalSha256":sha,"observations":[],"appearanceSurfaceTarget":{"actualOriginalDerived":true,"explicitReferenceDropout":true,
                    "nativeHierarchy":{"schema":wire::MARKER,"mode":"direct-route","actualTarget":{"parts":[],"materials":[]},"sourcePrompt":prompt,
                        "reason":"original does not establish multiple static independently editable primitives"}},
                "independentEvaluation":false,"physicalCalibrationClaimed":false,"sourceUnmodified":true}})));
        };
        if roster.parts.len()>cap(selection,"assemblyComponentCapacity")?{return Ok(None);}
        let names=roster.parts.iter().enumerate().map(|(i,p)|{
            let name=source_name(&decoded["nodes"][p.node]["name"],brief).or_else(||source_name(&decoded["document"]["nodes"][p.node]["name"],brief));
            name.map_or_else(||format!("part {}",i+1),|name|format!("{}: {name}",i+1))
        }).collect::<Vec<_>>();
        let name_capacity=cap(selection,"hierarchyNameCapacity")?;
        if names.iter().any(|n|n.len()>name_capacity){return Ok(None);}
        let doc=&decoded["document"];let scene=usize::try_from(doc["scene"].as_u64().unwrap_or(0))?;
        let subject=source_name(&doc["scenes"][scene]["extras"]["title"],brief).or_else(||source_name(&doc["scenes"][scene]["name"],brief))
            .or_else(||source_name(&doc["asset"]["extras"]["title"],brief)).unwrap_or_else(||names.join(", "));
        let layout_prompt=match wire::prompt("layout",&subject,None,brief){Ok(v)=>v,Err(_)=>return Ok(None)};
        let selected=usize::try_from((visit/3).wrapping_add(phase)%roster.parts.len()as u64)?;
        let mut poses=Vec::new();let mut provenance=Vec::new();let mut selected_page=None;let mut total=0usize;
        let mut materials=Vec::<Value>::new();let mut groups=BTreeMap::<Option<u64>,usize>::new();
        for (i,p) in roster.parts.iter().enumerate(){
            if p.faces>cap(&patch_policy,"maximumFaces")?{return Ok(None);}
            let q=json!({"schema":"asterion.original-spatial-patch/1","node":p.node,"primitive":p.primitive,"firstFace":0,"faceCount":p.faces,
              "frame":"original-active-world-metres","role":"surface-morph","materialMapCurriculum":selection["materialMapCurriculum"],"hierarchyCompletePage":true});
            let result=b.with_live_scope(|b|{
                let original=prepare_single(decoded,&q,&policy["surface"],false,Some(&roster.worlds),b,c)?;
                let source=&original["source"];let patch=&source["patch"];
                if patch["firstOriginalFace"]!=0||patch["pastLastOriginalFace"]!=p.faces as u64{return Err("E_EVIDENCE: actual complete hierarchy primitive not available".into());}
                let mut asset=source["surfaceJson"].clone();
                if p.reflected{
                    for face in asset["components"][0]["triangles"].as_array_mut().unwrap(){face.as_array_mut().unwrap().swap(1,2);}
                    if source["derivedNormalCount"].as_u64().unwrap_or(0)>0{
                        if source["derivedNormalCount"].as_u64()!=asset["components"][0]["normals"].as_array().map(|v|v.len()as u64){
                            return Err("E_EVIDENCE: original hierarchy reflection has uncertain mixed normals".into());
                        }
                        for n in asset["components"][0]["normals"].as_array_mut().unwrap(){for v in n.as_array_mut().unwrap(){*v=json!(-super::n(v)?);}}
                    }
                }
                let (pose,page,material)=wire::page(&asset,&names[i],b,c)?;
                // Complete page, never clipped faces or bytes; original geometry
                // and local transforms are exact, normal/UV/topology unchanged.
                let text=serde_json::to_string(&page)?;
                b.charge(text.len()as u64,c)?;
                if text.len()+1>t{return Err("E_EVIDENCE: exact hierarchy page exceeds signed token context".into());}
                let prompt=wire::prompt("page",&subject,Some(&names[i]),brief)?;
                Ok((pose,text,prompt,patch.clone(),material))
            });
            let (mut pose,text,prompt,patch,mut material)=match result{
                Ok(v)=>v,
                Err(e)if ["E_EVIDENCE","E_LIMIT","E_TOPOLOGY","E_BUDGET"].iter().any(|v|e.to_string().contains(v))=>return Ok(None),
                Err(e)=>return Err(e),
            };
            total=total.checked_add(text.len()).ok_or("E_LIMIT: actual aggregate hierarchy teaching bytes")?;
            let retained=[&pose,&patch,&material].into_iter().try_fold(0u64,|sum,v|->Result<u64>{
                sum.checked_add(crate::native_program::value_bytes(v,b.max_bytes.saturating_sub(b.live_bytes),0)?).ok_or_else(||"E_LIMIT: actual retained hierarchy source facts".into())
            })?;
            b.reserve(retained.checked_add(if i==selected{text.len()as u64+prompt.len()as u64}else{0}).ok_or("E_LIMIT: actual hierarchy selected lesson")?)?;
            let source_material=patch["observedSourceMaterial"].as_u64();
            let slot=groups.get(&source_material).copied().unwrap_or(materials.len());
            material["id"]=json!(format!("m{slot}"));
            if slot==materials.len(){
                if materials.len()>=cap(selection,"assemblyMaterialCapacity")?{return Ok(None);}
                groups.insert(source_material,slot);materials.push(material);
            }else if material!=materials[slot]{return Err("E_INTEGRITY: same original hierarchy material changed".into());}
            pose["material"]=json!(slot);poses.push(pose);provenance.push(patch);
            if i==selected{selected_page=Some((prompt,text));}
        }
        let layout=json!({"parts":poses,"materials":materials});let layout_text=serde_json::to_string(&layout)?;
        if layout_text.len()+1>t{return Ok(None);}
        // The plan is learnable even before a source's component pages have
        // been studied on later targeted visits, not fabricated output.
        let (prompt,text)=if mode==1{(layout_prompt,layout_text)}else{selected_page.ok_or("E_INTERNAL: actual hierarchy selected page")?};
        let fields=text_fields(&text,&prompt,t,brief,policy,b)?;
        Ok(Some(json!({"fields":fields,"source":{"schema":"asterion.e03-original-model-derived-views/1","originalSha256":sha,
            "patch":provenance[selected],"observations":[],"appearanceSurfaceTarget":{"actualOriginalDerived":true,"explicitReferenceDropout":true,
               "nativeHierarchy":{"schema":wire::MARKER,"mode":if mode==1{"layout"}else{"page"},"selectedPart":selected,"layout":layout,
                   "componentPatches":provenance,"aggregatePageBytes":total,"independentPageContext":t,"completeOriginalStaticGeometry":true,
                   "sourcePrompt":prompt,"actualTarget":serde_json::from_str::<Value>(&text)?}},
            "correspondenceTarget":null,"solidTarget":null,"independentEvaluation":false,"physicalCalibrationClaimed":false,"sourceUnmodified":true}})))
    })
}

#[cfg(test)]mod tests{
use super::*;
#[test]fn hierarchy_pages_cover_actual_original_beyond_one_token_window(){
 let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<30);
 let node=|id:usize,x:f64|json!({"index":id,"name":format!("panel{id}"),"matrixLayout":"column-major","mesh":id,"children":[],"matrix":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[x,0.,0.,1.]]});
 let part=|id:usize|json!({"mesh":id,"primitive":0,"mode":"Triangles","material":id%2,"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"indices":[0,1,2],"morphTargets":[]});
 let source=json!({"sourceSha256":"aa".repeat(32),"document":{"scene":0,"scenes":[{"name":"Panel system","nodes":[0,1,2,3,4]}],"materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.2,0.4,0.6,1.]}},{"pbrMetallicRoughness":{"baseColorFactor":[0.9,0.2,0.1,1.]}}]},"nodes":(0..5).map(|i|node(i,i as f64*3.)).collect::<Vec<_>>(),"parts":(0..5).map(part).collect::<Vec<_>>()});
 let events=json!({"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":1024,"jointCapacity":4,"briefCapacity":128});
 let policy=json!({"surface":{"events":events},"reference":{"height":8,"width":8,"views":4,"channels":4}});
 let mut s=json!({"window":2,"kind":"surface-reference","role":"surface-assembly","assemblyComponentCapacity":8,"assemblyMaterialCapacity":8,"hierarchyNameCapacity":128,"hierarchicalSurfaceCurriculum":"actual-original-local-surface-hierarchy/8","materialMapCurriculum":"glTF-PBR-map-role/3"});
 // 0xaa % 3 = 2, visit 2 -> layout, visit 0 -> page.
 let plan=prepare(&source,&s,&policy,&mut b,&c).unwrap().unwrap();
 let witness=&plan["source"]["appearanceSurfaceTarget"]["nativeHierarchy"];
 assert_eq!(witness["mode"],"layout");assert_eq!(witness["completeOriginalStaticGeometry"],true);
 assert_eq!(witness["layout"]["parts"].as_array().unwrap().len(),5);
 assert!(witness["aggregatePageBytes"].as_u64().unwrap()>1024);
 s["window"]=json!(0);let page=prepare(&source,&s,&policy,&mut b,&c).unwrap().unwrap();
 let actual=&page["source"]["appearanceSurfaceTarget"]["nativeHierarchy"];
 assert_eq!(actual["mode"],"page");let tokens=page["fields"]["targets"]["values"].as_array().unwrap();
 let bytes=tokens.iter().take_while(|v|v.as_i64()!=Some(2)).map(|v|u8::try_from(v.as_i64().unwrap()-8).unwrap()).collect::<Vec<_>>();
 assert_eq!(serde_json::from_slice::<Value>(&bytes).unwrap(),actual["actualTarget"]);
 assert!(bytes.len()+1<=1024);assert!(page["fields"]["reference_valid"]["values"].as_array().unwrap().iter().all(|v|v==0));
}

}
