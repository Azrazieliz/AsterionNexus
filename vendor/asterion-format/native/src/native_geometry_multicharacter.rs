//! Independent original-view groups for multi-Character E03. Source group
//! membership is verified custody, while component ownership remains a
//! learned proposal corroborated by actual image anchors, not identity truth.
use super::*;
struct View{original:usize,group:String,held:bool,handle:Value,digest:String,model:String,rows:Vec<Value>}
fn roster(views:&[View])->BTreeMap<String,String>{
    // No heldout row can select a component's source group. A component
    // with even one actual competing fit-group observation remains unknown.
    let mut seen=BTreeMap::<String,BTreeMap<String,BTreeSet<usize>>>::new();
    for view in views.iter().filter(|v|!v.held){for row in &view.rows{
        if let Some(component)=row["component"].as_str(){
            seen.entry(component.to_owned()).or_default().entry(view.group.clone()).or_default().insert(view.original);
        }
    }}
    seen.into_iter().filter_map(|(component,groups)|{
        if groups.len()!=1{return None;}let (group,views)=groups.into_iter().next()?;
        (views.len()>=2).then_some((component,group))
    }).collect()
}
fn scoped(asset:&Value,components:&BTreeSet<String>)->Result<Value>{
    let selected=rows(&asset["components"])?.iter().filter(|p|p["id"].as_str().is_some_and(|id|components.contains(id)))
        .map(|p|json!({"id":p["id"],"vertices":p["vertices"],"triangles":p["triangles"]})).collect::<Vec<_>>();
    Ok(json!({"components":selected}))
}
pub(super) fn refine(asset:&Value,references:&[Value],decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        let Some(proposal)=decoded["values"].as_array().and_then(|v|v.first()).map(|v|&v["value"])else{return Ok(unresolved("acquired-group-correspondence-did-not-decode",asset,json!([])));};
        let proposals=rows(&proposal["views"])?;
        if proposals.len()!=references.len(){return Ok(unresolved("incomplete-acquired-group-view-roster",asset,json!([])));}
        let mut groups=BTreeMap::<String,Vec<usize>>::new();
        for (i,r) in references.iter().enumerate(){
            let id=r["source"]["characterSha256"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual original Character group")?;
            groups.entry(id.to_owned()).or_default().push(i);
        }
        let vertices=points(asset)?;let mut seen_views=BTreeSet::new();let mut seen_sources=BTreeSet::new();let mut measured=Vec::new();
        for view in proposals{
            let i=count(&view["view"])?;if i>=references.len()||!seen_views.insert(i){return Ok(unresolved("invalid-group-view-identity",asset,json!([])));}
            let group=references[i]["source"]["characterSha256"].as_str().unwrap().to_owned();
            let image=Image::open(&references[i],b,c)?;
            if !seen_sources.insert(image.digest.clone()){return Ok(unresolved("repeated-signed-original-across-character-groups",asset,json!([])));}
            let mut unique=BTreeSet::new();let mut supported=Vec::new();
            for anchor in rows(&view["anchors"])?{b.charge(32,c)?;
                let component=anchor["component"].as_str().ok_or("E_TYPE: actual source-group component")?;
                let vertex=count(&anchor["vertex"])?;
                let Some(point)=vertices.get(component).and_then(|r|r.get(vertex))else{continue;};
                if !unique.insert((component,vertex)){continue;}
                if let Some((pixel,sigma))=image.measure(anchor,b,c)?{
                    b.reserve(512+component.len()as u64)?;supported.push(json!({"component":component,"vertex":vertex,"point":point,"image":pixel,"sigma":sigma}));
                }
            }
            image.gradient_cache.borrow_mut().take();b.release(image.gradient_bytes);
            measured.push(View{original:i,held:groups[&group].last()==Some(&i),group,handle:image.handle,digest:image.digest,
                model:view["model"].as_str().ok_or("E_TYPE: actual source-group camera family")?.to_owned(),rows:supported});
        }
        measured.sort_by_key(|v|v.original);
        let ownership=roster(&measured);
        if ownership.is_empty(){return Ok(unresolved("no-exclusive-multiview-component-support",asset,json!([])));}
        let mut cameras=Vec::new();let mut sources=Vec::new();let mut observations=Vec::new();let mut source_indices=Vec::new();
        let mut accepted_groups=BTreeMap::<String,BTreeSet<String>>::new();let mut camera_groups=Vec::new();let mut summary=Vec::new();
        for (group,view_ids) in &groups{
            if view_ids.len()<3{continue;}
            let owned=ownership.iter().filter(|(_,g)|*g==group).map(|(id,_)|id.clone()).collect::<BTreeSet<_>>();
            if owned.is_empty(){continue;}
            let mut fits=Vec::new();let mut hold=None;let mut conflicted=false;
            for view in measured.iter().filter(|v|&v.group==group){
                // Heldout evidence of a different fitting group's component
                // can reject this proposal but never reassign its identity.
                if view.held&&view.rows.iter().any(|r|r["component"].as_str().and_then(|id|ownership.get(id)).is_some_and(|g|g!=group)){
                    conflicted=true;continue;
                }
                let mut support=view.rows.iter().filter(|r|r["component"].as_str().is_some_and(|v|owned.contains(v))).cloned().collect::<Vec<_>>();
                support.sort_by(|a,z|a["component"].as_str().cmp(&z["component"].as_str()).then(a["vertex"].as_u64().cmp(&z["vertex"].as_u64())));
                let excluded=support.iter().map(|v|->Result<(String,usize)>{Ok((v["component"].as_str().unwrap().to_owned(),count(&v["vertex"])?))}).collect::<Result<BTreeSet<_>>>()?;
                let mut fit=Vec::new();let mut check=Vec::new();let mut shape=Vec::new();
                for (i,row) in support.into_iter().enumerate(){match i%4{0=>check.push(row),1=>shape.push(row),_=>fit.push(row)}}
                let mut camera=b.with_live_scope(|b|super::super::camera_fit::fit(&json!(fit),&json!(check),&view.model,&camera_policy(&view.model),b,c))?;
                summary.push(json!({"source":view.handle,"characterSha256":group,"camera":camera,"cameraFitAnchors":fit.len(),"cameraCheckAnchors":check.len(),"disjointShapeAnchors":shape.len(),"fixedHeldout":view.held}));
                if camera["state"]!="fitted"||shape.is_empty(){continue;}
                camera["source"]=view.handle.clone();camera["origin"]=json!("acquired-image-proposed-camera");
                let bytes=shape.iter().try_fold(crate::native_program::value_bytes(&camera,b.max_bytes,0)?,|sum,row|->Result<u64>{
                    sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: actual source-group camera observations".into())
                })?;b.reserve(bytes)?;
                let row=(view.original,view.handle.clone(),view.digest.clone(),camera,shape,excluded);
                if view.held{hold=Some(row);}else{fits.push(row);}
            }
            if conflicted&&fits.len()>=2{return Ok(unresolved("fixed-heldout-source-group-contradicts-proposed-component-ownership",asset,json!(summary)));}
            if fits.len()<2||hold.is_none(){continue;}
            let held_index=fits.len();fits.push(hold.unwrap());
            for (i,(source,handle,digest,camera,shape,excluded)) in fits.into_iter().enumerate(){
                let view=cameras.len();cameras.push(camera);sources.push(json!({"handle":handle,"sha256":digest}));camera_groups.push(group.clone());
                source_indices.push((source,excluded,i==held_index));
                for mut row in shape{row["view"]=json!(view);row["partition"]=json!(if i==held_index{"heldout"}else{"fit"});observations.push(row);}
            }
            accepted_groups.insert(group.clone(),owned);
        }
        if accepted_groups.is_empty(){return Ok(unresolved("insufficient-separated-fit-and-heldout-character-views",asset,json!(summary)));}
        // Complete independent source-group silhouettes, if present, are
        // scoped to only that subject's actual assigned component mesh.
        // The full model still participates in global contact verification.
        let mut silhouettes=Vec::new();let mut contour_rows=Vec::new();let work_limit=b.max_work;
        b.max_work=b.work.saturating_add(work_limit.saturating_sub(b.work)/4);
        let optional=(||->Result<()>{
            for(group,owned)in &accepted_groups{
                let part=scoped(asset,owned)?;let mut group_evidence=Vec::new();
                for (view,((source,excluded,held),g)) in source_indices.iter().zip(&camera_groups).enumerate(){if g!=group{continue;}
                    if let Some(e)=silhouette::measure_without_subdivision(&part,&references[*source],&cameras[view],view,*held,excluded,b,c)?{
                        let bytes=e.rows.iter().try_fold(0u64,|sum,row|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: actual group silhouette raster evidence".into())})?;
                        b.reserve(bytes)?;group_evidence.push(e);
                    }
                }
                if group_evidence.iter().any(|e|source_indices[e.view].2)&&group_evidence.iter().filter(|e|!source_indices[e.view].2&&!e.rows.is_empty()).count()>=2{
                    for e in &group_evidence{
                        let n=observations.iter().filter(|r|r["view"]==e.view&&r["partition"]=="fit").count().max(1);
                        let sigma=(e.rows.len()as f64/n as f64).sqrt().max(1.);
                        for row in &e.rows{let mut row=row.clone();row["sigma"]=json!([sigma,sigma]);b.reserve(crate::native_program::value_bytes(&row,b.max_bytes,0)?)?;contour_rows.push(row);}
                    }
                    silhouettes.extend(group_evidence);
                }
            }Ok(())
        })();b.max_work=work_limit;
        match optional{Ok(())=>{},Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>{silhouettes.clear();contour_rows.clear();},Err(e)=>return Err(e)}
        let bytes=observations.iter().try_fold(0u64,|sum,row|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: actual independent group point bank".into())})?;
        b.reserve(bytes)?;let point_observations=observations.clone();observations.extend(contour_rows);
        let mut prior=BTreeMap::new();
        for group in accepted_groups.keys(){
            let rows=point_observations.iter().filter(|r|camera_groups[count(&r["view"]).unwrap()]==*group).cloned().collect::<Vec<_>>();
            let (Some(fit),Some(held))=(project_error(asset,&cameras,&rows,"fit",b,c)?,project_error(asset,&cameras,&rows,"heldout",b,c)?)else{return Ok(unresolved("unknown-projected-source-group-points",asset,json!(summary)));};
            prior.insert(group.clone(),(fit,held));
        }
        let mut request=fit_policy(asset,observations,b,c)?;
        // Never let a missing or ambiguous source group drift indirectly
        // through regularization or exact shared seam constraints.
        let owned=accepted_groups.values().flatten().cloned().collect::<BTreeSet<_>>();
        for part in rows(&asset["components"])?{let id=part["id"].as_str().ok_or("E_TYPE: actual editable component identity")?;
            if !owned.contains(id){for vertex in 0..rows(&part["vertices"])?.len(){request["protected"].as_array_mut().unwrap().push(json!({"component":id,"vertex":vertex}));}}
        }
        let fitted=match b.with_live_scope(|b|super::super::surface_fit::fit_reference_contact(asset,&json!(cameras),&json!(sources),&request,b,c)){
            Ok(v)=>v,Err(e)if e.to_string().starts_with("E_GEOMETRY:")||e.to_string().starts_with("E_TOPOLOGY:")=>return Ok(unresolved("independent-group-shape-solve-unresolved",asset,json!(summary))),Err(e)=>return Err(e)};
        b.reserve(crate::native_program::value_bytes(&fitted,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        if fitted["state"]!="fitted"{return Ok(unresolved("independent-group-shape-solve-not-fitted",asset,json!(summary)));}
        let candidate=&fitted["asset"];let mut groups_proof=Vec::new();
        for(group,(old_fit,old_held))in prior{
            let rows=point_observations.iter().filter(|r|camera_groups[count(&r["view"]).unwrap()]==group).cloned().collect::<Vec<_>>();
            let (Some(after_fit),Some(after_held))=(project_error(candidate,&cameras,&rows,"fit",b,c)?,project_error(candidate,&cameras,&rows,"heldout",b,c)?)else{return Ok(unresolved("unknown-fitted-group-projection",asset,json!(summary)));};
            if after_fit>=old_fit||after_held>=old_held{return Ok(unresolved("one-source-group-did-not-independently-improve",asset,json!(summary)));}
            groups_proof.push(json!({"characterSha256":group,"components":accepted_groups[&group],"originalFitRmsSigma":old_fit,
                "fittedFitRmsSigma":after_fit,"originalHeldoutRmsSigma":old_held,"fittedHeldoutRmsSigma":after_held}));
        }
        if !intersection_free(candidate,b,c)?{return Ok(unresolved("group-fit-has-self-intersection",asset,json!(summary)));}
        let contacts=if let Some(proof)=fitted.get("contactCorrection"){proof["finalDelta"].clone()}else{contact_delta(asset,candidate,b,c)?};
        if contacts["sameExactFaceContactIncidence"]!=true{return Ok(unresolved("group-fit-changed-global-component-contact",asset,json!(summary)));}
        let mut silhouette_proof=Vec::new();
        let work_limit=b.max_work;b.max_work=b.work.saturating_add(work_limit.saturating_sub(b.work)/3);
        let comparison=(||->Result<bool>{
            for (group,owned) in &accepted_groups{
                if !silhouettes.iter().any(|e|&camera_groups[e.view]==group){continue;}
                let part=scoped(candidate,owned)?;
                for e in silhouettes.iter().filter(|e|&camera_groups[e.view]==group){
                    let (source,_,held)=&source_indices[e.view];
                    let Some(mut row)=silhouette::evaluate(e,&part,&references[*source],&cameras[e.view],b,c)?else{return Ok(false)};
                    if scalar(&row["refinedRelativeSilhouetteError"])?>scalar(&row["originalRelativeSilhouetteError"])?{return Ok(false);}
                    row["characterSha256"]=json!(group);row["heldout"]=json!(held);silhouette_proof.push(row);
                }
            }Ok(true)
        })();b.max_work=work_limit;
        let passed=match comparison{Ok(v)=>v,Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>false,Err(e)=>return Err(e)};
        if !passed{return Ok(unresolved("group-cutout-whole-shape-not-independently-established",asset,json!(summary)));}
        let mut output=fitted;
        let point_support=output.as_object_mut().unwrap().remove("pointSupport").unwrap_or(Value::Null);
        let rig=reference_rig::refine(asset,&mut output["asset"],&point_support,b,c)?;
        output["pointSupport"]=point_support;if !rig.is_null(){output["sourceRigTransport"]=rig;}
        // Each source group can contribute actual visible local texture
        // evidence later, never a global material recolour on another actor.
        let texture_groups=accepted_groups.iter().map(|(g,parts)|{
            let indices=camera_groups.iter().enumerate().filter(|(_,group)|*group==g).map(|(i,_)|i).collect::<Vec<_>>();
            json!({"characterSha256":g,"components":parts,"cameras":indices.iter().map(|&i|cameras[i].clone()).collect::<Vec<_>>(),
                "sources":indices.iter().map(|&i|sources[i].clone()).collect::<Vec<_>>()})
        }).collect::<Vec<_>>();
        output["textureSources"]=json!({"schema":"asterion.e03-reference-texture-source-groups/2","groups":texture_groups});
        output["state"]=json!("reference-reprojection-improved-candidate");output["views"]=json!(summary);
        output["independentCharacterSourceGroups"]=json!({"schema":"asterion.e03-independent-reference-component-fit/1",
            "groups":groups_proof,"unassignedComponents":rows(&asset["components"])?.iter().filter(|r|r["id"].as_str().is_some_and(|id|!owned.contains(id))).map(|v|v["id"].clone()).collect::<Vec<_>>(),
            "heldoutExcludedFromComponentOwnershipAndFit":true,"competingFitGroupObservationsUnassigned":true,"wholeGroupCutoutObservations":silhouette_proof,
            "combinedGlobalComponentContactPreserved":true,"identityIndependentlyEstablished":false,"metricScenePlacementEstablished":false});
        output["worldCalibrationEstablished"]=json!(false);output["independentGeometryVerified"]=json!(false);
        output["exactCrossComponentFaceContactIncidencePreserved"]=json!(true);output["crossComponentContactDelta"]=contacts;
        output["heldoutViewExcludedFromShapeFit"]=json!(true);output["disjointCameraAndShapeRows"]=json!(true);
        Ok(output)
    })?;
    Ok(result)
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exclusive_component_mapping_never_uses_heldout_or_ambiguous_actor_evidence(){
        let view=|original,group:&str,held,components:&[&str]|View{original,group:group.into(),held,handle:Value::Null,digest:String::new(),model:String::new(),
            rows:components.iter().map(|id|json!({"component":id})).collect()};
        let v=vec![view(0,"A",false,&["left","shared"]),view(1,"A",false,&["left","shared"]),view(2,"A",true,&["right","held-only"]),
            view(3,"B",false,&["right","shared"]),view(4,"B",false,&["right"]),view(5,"B",true,&["left"])];
        let mapped=roster(&v);
        assert_eq!(mapped.get("left").map(String::as_str),Some("A"));
        assert_eq!(mapped.get("right").map(String::as_str),Some("B"));
        assert!(!mapped.contains_key("shared")&&!mapped.contains_key("held-only"));
    }
}
