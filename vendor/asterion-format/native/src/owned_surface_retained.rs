//! Observe an already acquired editable surface without changing its authored
//! positions, UVs, shading, skin, components, or face order.
use super::*;

fn identities(part:&Value,field:&str,extent:usize)->Result<Value>{
    if part[field].is_null(){return Ok(json!((0..extent).collect::<Vec<_>>()));}
    let rows=array(&part[field])?;
    if rows.len()!=extent{return Err("E_BINDING: original surface seam identity extent".into());}
    for row in rows{count(row)?;}
    Ok(part[field].clone())
}

fn row_weights(part:&Value)->Result<(Vec<Vec<usize>>,Vec<Vec<f64>>)>{
    let indices=array(&part["joint_indices"])?.iter().map(|row|{
        array(row)?.iter().map(count).collect::<Result<Vec<_>>>()
    }).collect::<Result<Vec<_>>>()?;
    let weights=array(&part["weights"])?.iter().map(|row|{
        array(row)?.iter().map(number).collect::<Result<Vec<_>>>()
    }).collect::<Result<Vec<_>>>()?;
    if indices.len()!=weights.len(){return Err("E_BINDING: exact retained joint and weight incidence".into());}
    let mut joints=Vec::with_capacity(indices.len());let mut positive=Vec::with_capacity(indices.len());
    for (i,w) in indices.into_iter().zip(weights){
        if i.len()!=w.len()||w.iter().any(|n|*n<0.){return Err("E_BINDING: normalized retained native skin pairs".into());}
        let (is,ws)=i.into_iter().zip(w).filter(|(_,n)|*n>0.).unzip::<_,_,Vec<_>,Vec<_>>();
        if is.is_empty(){return Err("E_BINDING: original skinned vertex has no positive authority".into());}
        joints.push(is);positive.push(ws);
    }
    Ok((joints,positive))
}

// The retained ordinary surface need not store faces in chart order. Keep
// original ordinals for semantic anchors and export, and carry connected
// chart identity across multiple stable contiguous runs.
fn observe_chart_runs(faces:&[Value],geometry:&[[Value;3]],texture:&[[usize;3]],p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<Value>,usize)>{
    if faces.len()!=geometry.len()||geometry.len()!=texture.len()||faces.is_empty(){
        return Err("E_BINDING: actual retained chart face incidence".into());
    }
    let output=b.with_live_scope(|b|{
        b.reserve(bytes(faces.len(),2048)?.checked_add(65536).ok_or("E_LIMIT: bounded retained actual UV incidence")?)?;
        fn root(parents:&mut [usize],mut i:usize)->usize{
            while parents[i]!=i{parents[i]=parents[parents[i]];i=parents[i];}
            i
        }
        let mut parents=(0..faces.len()).collect::<Vec<_>>();
        let mut uses=BTreeMap::<[usize;4],(usize,bool,usize)>::new();
        for (face,(native,uv)) in geometry.iter().zip(texture).enumerate(){
            let world=[count(&native[0])?,count(&native[1])?,count(&native[2])?];
            for corner in 0..3{
                b.charge(48,c)?;
                let next=(corner+1)%3;
                let forward=world[corner]<world[next];
                let (a,z)=if forward{(corner,next)}else{(next,corner)};
                let key=[world[a],world[z],uv[a],uv[z]];
                if world[a]==world[z]||uv[a]==uv[z]{
                    return Err("E_UV: actual retained chart cannot collapse a world or UV edge".into());
                }
                if let Some((other,previous,incidence))=uses.get_mut(&key){
                    if *incidence!=1||*previous==forward||*other==face{
                        return Err("E_UV: retained chart edge has inconsistent actual directed incidence".into());
                    }
                    let (a,z)=(root(&mut parents,*other),root(&mut parents,face));
                    parents[a.max(z)]=a.min(z);
                    *incidence+=1;
                }else{uses.insert(key,(face,forward,1));}
            }
        }
        let mut grouped=BTreeMap::new();let mut chart=vec![0usize;faces.len()];let mut sizes=Vec::new();
        for (i,id) in chart.iter_mut().enumerate(){
            b.charge(32,c)?;
            let actual=root(&mut parents,i);
            let next=grouped.len();
            let ordinal=*grouped.entry(actual).or_insert(next);
            if ordinal==sizes.len(){sizes.push(0usize);}
            sizes[ordinal]+=1;*id=ordinal;
        }
        if grouped.len()>p.charts||sizes.iter().any(|n|*n>p.chart_faces){
            return Err("E_LIMIT: actual retained connected UV chart population".into());
        }
        let mut boundary=vec![BTreeSet::new();sizes.len()];
        for (edge,(face,_,incidence)) in uses{
            b.charge(24,c)?;
            if incidence==1{boundary[chart[face]].insert(edge[2]);boundary[chart[face]].insert(edge[3]);}
        }
        let mut seen=BTreeSet::new();
        let mut charts=Vec::new();let mut first=0usize;
        while first<faces.len(){
            let id=chart[first];let mut end=first+1;
            while end<faces.len()&&chart[end]==id{end+=1;}
            let mut vertices=BTreeSet::new();
            for f in &faces[first..end]{for v in array(f)?{b.charge(12,c)?;vertices.insert(count(v)?);}}
            let first_run=seen.insert(id);
            charts.push(json!({"index":charts.len(),"firstFace":first,"faceCount":end-first,
                "connectedChart":id,"actualChartTotalFaces":sizes[id],"sourceFaces":(first..end).collect::<Vec<_>>(),
                "sourceVertices":vertices,"sourceBoundary":[],
                "connectedBoundaryUvVertexIDs":if first_run{boundary[id].iter().copied().collect::<Vec<_>>()}else{Vec::new()},
                "solverIterations":0,"sourceCoordinatesPreserved":true}));
            first=end;
        }
        Ok((charts,grouped.len()))
    })?;
    let retained=output.0.iter().try_fold(0u64,|total,record|->Result<u64>{
        let record=crate::native_program::value_bytes(record,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        total.checked_add(record).ok_or_else(||"E_LIMIT: retained actual chart records".into())
    })?;
    b.reserve(retained)?;
    Ok(output)
}

/// The original frozen Character stores its observed/inferred diffuse in
/// signed face barycentric fields. A legacy zero UV lane is a declaration of
/// absent atlas parameterization, not usable conventional texture geometry.
/// Compute only the missing lane with the ordinary bounded harmonic solver.
fn prepare_frozen_uv(part:&Value,required:&Value,observed_rig_joints:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if required["uvMode"]!="recover"||observed_rig_joints==0&&(part["weights"]!=json!([])||part["joint_indices"]!=json!([])){
        return Err("E_BINDING: Character UV recovery must preserve the exact independently scoped source".into());
    }
    let corners=array(&part["vertices"])?.len();
    let faces=array(&part["triangles"])?;
    let old_ids=array(&part["topologyVertices"])?;
    let old_normals=array(&part["normals"])?;
    if old_ids.len()!=corners||old_normals.len()!=corners{
        return Err("E_BINDING: immutable Character original positions, topology and normals".into());
    }
    let (old_skin,old_weights)=(array(&part["joint_indices"])?,array(&part["weights"])?);
    if observed_rig_joints>0&&(old_skin.len()!=corners||old_weights.len()!=corners){
        return Err("E_BINDING: UV-only preparation may not substitute absent measured articulated vertices".into());
    }
    let mesh=admit_internal(part,required,observed_rig_joints,p,false,b,c)?;
    let topo=topology(&mesh,p,b,c)?;
    let (mut projected,atlas)=uv::construct(part,&mesh,&topo,p,b,c)?;
    let extent=array(&projected["vertices"])?.len();
    let held=crate::native_program::value_bytes(&projected,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(held.checked_add(bytes(extent,384)?).and_then(|n|n.checked_add(bytes(faces.len(),512).ok()?))
        .ok_or("E_LIMIT: exact frozen Character atlas, ancestry and verification copies")?)?;
    let mut map=Vec::new();map.try_reserve_exact(extent)?;
    let mut normals_=Vec::new();normals_.try_reserve_exact(extent)?;
    let mut original_positions=Vec::new();original_positions.try_reserve_exact(extent)?;
    let mut geometry=Vec::new();geometry.try_reserve_exact(extent)?;
    let mut seen=BTreeSet::new();
    let mut exact_skin=Vec::new();let mut exact_weights=Vec::new();
    if observed_rig_joints>0{exact_skin.try_reserve_exact(extent)?;exact_weights.try_reserve_exact(extent)?;}
    let uv_rows=array(&projected["uv"])?;
    for (row,position) in array(&projected["sourceVertexWeights"])?.iter().zip(array(&projected["vertices"])?){
        b.charge(32,c)?;
        let origin=array(row)?.first().filter(|_|row.as_array().is_some_and(|v|v.len()==1))
            .ok_or("E_INTEGRITY: arbitrary blending would change frozen original Character geometry")?;
        let origin=array(origin)?;
        if origin.len()!=2||origin[1].as_f64()!=Some(1.){
            return Err("E_INTEGRITY: frozen Character vertex must have exact one-to-one ancestry".into());
        }
        let index=count(&origin[0])?;
        if index>=corners||vector::<3>(position)?.map(f64::to_bits)!=vector::<3>(&part["vertices"][index])?.map(f64::to_bits){
            return Err("E_INTEGRITY: UV-only Character preparation cannot move a native position".into());
        }
        seen.insert(index);map.push(index);
        original_positions.push(part["vertices"][index].clone());
        normals_.push(old_normals[index].clone());
        geometry.push(old_ids[index].clone());
        if observed_rig_joints>0{
            let max=b.max_bytes.saturating_sub(b.live_bytes);
            b.reserve(crate::native_program::value_bytes(&old_skin[index],max,0)?
                .checked_add(crate::native_program::value_bytes(&old_weights[index],max,0)?)
                .ok_or("E_LIMIT: exact observed skin rows duplicated along new UV seams")?)?;
            exact_skin.push(old_skin[index].clone());exact_weights.push(old_weights[index].clone());
        }
    }
    if map.len()!=extent||seen.len()!=corners||uv_rows.len()!=extent{
        return Err("E_INTEGRITY: UV preparation changed the admitted original frozen native vertex coverage".into());
    }
    // Conformal charts may group non-contiguous faces. Restore original
    // semantic face ordinals and the exact oriented owner material mapping.
    let mut original_order=vec![None;faces.len()];
    for (new,row) in array(&projected["sourceFaces"])?.iter().enumerate(){
        b.charge(32,c)?;
        let entries=array(row)?;
        if entries.len()!=1{return Err("E_INTEGRITY: UV-only chart changed native face lineage".into());}
        let original=count(&entries[0])?;
        let current=array(&projected["triangles"][new])?;
        let authored=array(faces.get(original).ok_or("E_INTEGRITY: UV chart source face ordinal")?)?;
        if current.len()!=3||authored.len()!=3{return Err("E_BINDING: actual signed oriented Character triangles".into());}
        for (new_corner,old_corner) in current.iter().zip(authored){
            if map.get(count(new_corner)?)!=Some(&count(old_corner)?){
                return Err("E_INTEGRITY: UV-only chart changed exact oriented Character face incidence".into());
            }
        }
        if original_order[original].replace(new).is_some(){
            return Err("E_INTEGRITY: UV-only chart duplicated an original native face".into());
        }
        if projected["faceLabels"][new]!=part["faceLabels"][original]||
            projected["faceMaterials"][new]!=part["faceMaterials"][original]{
            return Err("E_INTEGRITY: UV-only chart changed native face material or anatomical label".into());
        }
    }
    let order=original_order.into_iter().collect::<Option<Vec<_>>>()
        .ok_or("E_INTEGRITY: original frozen Character face missing from atlas")?;
    let triangles=order.iter().map(|&i|projected["triangles"][i].clone()).collect::<Vec<_>>();
    projected["triangles"]=json!(triangles);projected["normals"]=json!(normals_);
    projected["vertices"]=json!(original_positions);
    projected["topologyVertices"]=json!(geometry);
    if observed_rig_joints>0{
        projected["joint_indices"]=json!(exact_skin);projected["weights"]=json!(exact_weights);
    }
    projected["faceMaterials"]=part["faceMaterials"].clone();
    projected["faceLabels"]=part["faceLabels"].clone();
    // The downstream exact atlas observer recalculates per-chart runs after
    // restoring face order. Its ordinary geometry incidence check also
    // independently re-welds the unchanged topology IDs.
    projected["uvCharts"]=Value::Null;
    projected["retainedFrozenUvProjection"]=json!({"schema":"asterion.K01-frozen-conventional-uv-projection/1",
        "actualSourceVertexIndices":map,"originalProtectedTopologyVertices":required["protectedVertices"],
        "originalSemanticFeatureEdges":required["featureEdges"],"actualUvSolver":atlas,
        "sourcePositionsNormalsAndOrientedFacesPreserved":true,"originalDiffuseAndScopePreserved":true,
        "exactOriginalSkinRowsAndWeightsPreserved":observed_rig_joints>0,
        "sourceUvsWereUnparameterized":true,"sourceOwnerUnchanged":true});
    Ok(projected)
}

pub(crate) fn prepare_retained(asset:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let p=Policy::read(policy)?;
        let components=array(&asset["components"])?;let joints=array(&asset["joints"])?;
        if asset["lengthUnit"]!="m"||components.is_empty()||components.len()>p.components{
            return Err("E_BINDING: exact retained original metre scene".into());
        }
        let source_size=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let total_vertices=components.iter().try_fold(0usize,|acc,row|->Result<usize>{Ok(acc.checked_add(array(&row["vertices"])?.len()).ok_or("E_LIMIT: retained vertex totals")?)})?;
        let total_faces=components.iter().try_fold(0usize,|acc,row|->Result<usize>{Ok(acc.checked_add(array(&row["triangles"])?.len()).ok_or("E_LIMIT: retained face totals")?)})?;
        if total_vertices>p.vertices||total_vertices>p.output_vertices||total_faces>p.faces{
            return Err("E_LIMIT: complete retained source surface incidence".into());
        }
        b.reserve(source_size.checked_mul(4).and_then(|n|n.checked_add(bytes(total_vertices,512).ok()?))
            .and_then(|n|n.checked_add(bytes(total_faces,p.label_bytes.saturating_add(1024)).ok()?))
            .ok_or("E_LIMIT: simultaneous retained original surface verification")?)?;
        let mut output=asset.clone();
        let mut reports=Vec::new();let mut requirements=Vec::new();let mut ids=BTreeSet::new();let mut emitted=0usize;
        let native=&asset["nativeCharacterSource"];
        let eligible=asset["space"]=="world"&&asset["deformation"]=="final"&&joints.is_empty()&&
            native["receiverTrainingRequired"]==false&&native["measuredWholeBodyClaim"]==false&&
            native["affectsPose"]==false&&native["rigCatalogDigest"].is_null()&&
            native["candidateDigest"].as_str().is_some_and(|claim|claim.len()==64);
        let observed_rig=asset["space"]=="rig-bind-world"&&asset["matrixConvention"]=="row-major"&&!joints.is_empty()&&
            native["receiverTrainingRequired"]==false&&native["measuredWholeBodyClaim"]==false&&native["observedSurfaceRigOnly"]==true&&
            native["candidateDigest"].as_str().is_some_and(|pin|pin.len()==64)&&
            native["rigCatalogDigest"].as_str().is_some_and(|pin|pin.len()==64)&&
            asset["retainedGeometryCoverage"]["observedOpenPatchOnly"]==true&&
            asset["originalOpenDepthEvidence"]["schema"]=="asterion.open-depth-export-evidence/1";
        let authored=&asset["surfaceConstruction"]["components"];
        for part in output["components"].as_array_mut().ok_or("E_BINDING: exact retained body components")?{
            b.charge(1,c)?;
            let id=part["id"].as_str().filter(|n|!n.is_empty()&&n.len()<=p.label_bytes).ok_or("E_BINDING: original component identity")?.to_owned();
            if !ids.insert(id.clone()){return Err("E_IDENTITY: duplicate retained component".into());}
            let observed_rig_component=observed_rig&&array(&asset["originalOpenDepthEvidence"]["components"])?
                .iter().any(|row|row["component"]==id);
            if (eligible||observed_rig_component)&&array(&part["uv"])?.iter().all(|row|vector::<2>(row).ok()==Some([0.;2])){
                let declared=array(authored)?.iter().find(|row|row["component"]==id)
                    .ok_or("E_BINDING: exact owner-enrolled Character UV recovery component")?;
                let mut local=p.clone();
                local.output_vertices=p.output_vertices.checked_sub(emitted).ok_or("E_LIMIT: aggregate frozen atlas output")?;
                *part=prepare_frozen_uv(part,declared,if observed_rig_component{joints.len()}else{0},&local,b,c)?;
            }
            let extent=array(&part["vertices"])?.len();
            emitted=emitted.checked_add(extent).filter(|&n|n<=p.output_vertices)
                .ok_or("E_LIMIT: complete retained scene after exact UV seam duplication")?;
            part["topologyVertices"]=identities(part,"topologyVertices",extent)?;
            part["uvVertices"]=identities(part,"uvVertices",extent)?;
            if part["weights"].is_null(){part["weights"]=json!([]);}
            if part["joint_indices"].is_null(){part["joint_indices"]=json!([]);}
            let normals=array(&part["normals"])?;
            if normals.len()!=extent||normals.iter().any(|row|vector::<3>(row).map_or(true,|v|length(v)==0.)){
                return Err("E_BINDING: actual retained normal field incidence".into());
            }
            let faces=array(&part["triangles"])?;
            if faces.is_empty(){return Err("E_GEOMETRY: retained surface contains no faces".into());}
            let original_labels=part["faceLabels"].as_array();
            let labels=if let Some(labels_)=original_labels{
                if labels_.len()!=faces.len(){return Err("E_BINDING: exact retained face labels".into());}
                labels_.clone()
            }else{vec![json!("retained-source-surface");faces.len()]};
            let mut flat=Vec::with_capacity(faces.len().checked_mul(3).ok_or("E_LIMIT: retained surface face incidence")?);
            let mut raster=Vec::with_capacity(faces.len());let mut uv_faces=Vec::with_capacity(faces.len());
            let mut topology_faces=Vec::with_capacity(faces.len());let mut target=0f64;
            let xyz=array(&part["vertices"])?;let uv=array(&part["uv"])?;
            let topology_ids=array(&part["topologyVertices"])?;let uv_ids=array(&part["uvVertices"])?;
            if uv.len()!=extent{return Err("E_UV: actual retained source coordinate incidence".into());}
            let mut identical_uv=BTreeMap::new();
            for(i,value)in uv.iter().enumerate(){
                b.charge(2,c)?;
                let coordinate=vector::<2>(value)?;let id=count(&uv_ids[i])?;
                if identical_uv.insert(id,coordinate).is_some_and(|prior|prior!=coordinate){
                    return Err("E_UV: same original UV identity has differing coordinates".into());
                }
            }
            for face in faces{
                b.charge(72,c)?;
                let ids=array(face)?.iter().map(count).collect::<Result<Vec<_>>>()?;
                let ids:[usize;3]=ids.try_into().map_err(|_|"E_TYPE: actual retained triangle incidence")?;
                if ids.iter().any(|i|*i>=extent){return Err("E_BINDING: retained triangle addresses outside its surface".into());}
                let f=[vector::<3>(&xyz[ids[0]])?,vector::<3>(&xyz[ids[1]])?,vector::<3>(&xyz[ids[2]])?];
                for (i,j) in [(0,1),(1,2),(2,0)]{target=target.max(length(sub(f[i],f[j])));}
                flat.extend(ids.into_iter().map(|id|json!(id)));
                let uv=[vector::<2>(&uv[ids[0]])?,vector::<2>(&uv[ids[1]])?,vector::<2>(&uv[ids[2]])?];
                let orientation=crate::native_geometry::orientation_2d(uv,b,c)?;
                if orientation==std::cmp::Ordering::Equal||p.positive_uv&&orientation!=std::cmp::Ordering::Greater{
                    return Err("E_UV: original explicit surface chart has forbidden orientation".into());
                }
                topology_faces.push(ids.map(|i|topology_ids[i].clone()));
                uv_faces.push([count(&uv_ids[ids[0]])?,count(&uv_ids[ids[1]])?,count(&uv_ids[ids[2]])?]);
                raster.push(uv.map(|row|[row[0],row[1],0.]));
            }
            let tested=if p.unique_uv{
                let tree=crate::native_geometry::Bvh::build(raster.len(),8,|i|Ok(raster[i]),b,c)?;
                let proof=tree.surface_intersections(&uv_faces,p.pairs,1,b,c);
                b.release(tree.resident_bytes());let (tested,overlap)=proof?;
                if !overlap.is_empty(){return Err("E_UV: actual retained source atlas overlap".into());}
                tested
            }else{0};
            let (skin_indices,skin_weights)=row_weights(part)?;
            if skin_indices.len()!=skin_weights.len()||!skin_weights.is_empty()&&skin_weights.len()!=extent{
                return Err("E_BINDING: actual retained skin whole vertex incidence".into());
            }
            // Decode-style welding is only a recall/verification projection.
            // It is never allowed to replace a single authored output vertex.
            let logical=export::collapsed(part,part,&flat,skin_indices,skin_weights,b,c)?;
            let mut wanted=json!({"component":&id,"protectedVertices":[],"featureEdges":[],"faceLabels":labels,
                "uvMode":"preserve","targetEdgeLength":finite(target)?});
            let mesh=admit_internal(&logical,&wanted,joints.len(),&p,true,b,c)?;
            let topo=topology(&mesh,&p,b,c)?;
            wanted["connectedComponents"]=json!(topo.components);
            wanted["boundaryLoops"]=json!(topo.boundaries.len());wanted["genusSum"]=json!(topo.genus);
            let (charts,connected_uv_charts)=observe_chart_runs(faces,&topology_faces,&uv_faces,&p,b,c)?;
            let ancestry=(0..faces.len()).map(|i|[i]).collect::<Vec<_>>();
            let recovered=part["retainedFrozenUvProjection"]["schema"]=="asterion.K01-frozen-conventional-uv-projection/1";
            if !recovered{
                let origins=(0..extent).map(|i|[(i,1.0)]).collect::<Vec<_>>();
                part["sourceVertexWeights"]=json!(origins);
            }
            part["faceLabels"]=wanted["faceLabels"].clone();
            part["uvMode"]=json!(if recovered{"recovered-with-exact-original-geometry"}else{"preserved"});
            part["topologyFaces"]=json!(topology_faces);
            part["sourceFaces"]=json!(ancestry);part["uvCharts"]=json!(charts);
            reports.push(json!({"component":id,"retainedNativeTopology":topology_value(&topo),
                "renderPositionsAndIndicesUnchanged":!recovered,"preservedSkinAndAppearance":true,
                "originalUVCoordinatePairsObserved":if recovered{0}else{tested},"independentUVPairsCheckedAfterRecovery":if recovered{tested}else{0},
                "frozenUvProjection":part["retainedFrozenUvProjection"],"actualRetainedUVConnectedCharts":connected_uv_charts,
                "independentEmpiricalAcceptance":"pending"}));
            requirements.push(wanted);
        }
        if output["extras"].is_null(){output["extras"]=json!({});}
        if !output["extras"].is_object(){return Err("E_TYPE: retainable native asset extras".into());}
        if (eligible||observed_rig)&&array(&output["materials"])?.iter().any(|value|!value["nativeDiffuseReflectance"].is_null()){
            output["extras"][crate::owned_codec::character_diffuse::REQUEST]=json!("exact-constant-or-affine-native-triangle-diffuse");
        }
        output["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1",
            "components":array(&output["components"])?.iter().map(|part|json!({"id":part["id"],"topologyVertices":part["topologyVertices"],
                "uvVertices":part["uvVertices"],"sourceVertexWeights":part["sourceVertexWeights"],"sourceFaces":part["sourceFaces"],
                "charts":part["uvCharts"]})).collect::<Vec<_>>()});
        let requirements=json!({"components":requirements});
        output["surfaceConstruction"]=requirements.clone();
        Ok(json!({"state":"prepared","asset":output,"requirements":requirements,"observations":reports,
            "canonicalWrite":false,"independentAcceptance":"pending","ownedGeometryRefitted":false}))
    })?;
    let output=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(output)?;b.charge(output.div_ceil(16)+1,c)?;Ok(out)
}

#[cfg(test)]
mod future_retained_check{
    use super::*;
    fn local_policy()->Value{
        json!({"maximumVertices":16,"maximumFaces":16,"maximumComponents":4,"maximumOperations":16,
            "maximumSweeps":8,"maximumCharts":8,"maximumChartFaces":16,"maximumPairChecks":128,
            "maximumConstraintEdges":32,"maximumVertexSources":4,"maximumFaceSources":4,"maximumSkinInfluences":4,
            "maximumSolverIterations":20,"maximumOutputVertices":32,"maximumLabelBytes":64,"minimumDoubleArea":1.0e-10,
            "splitRatio":1.5,"collapseRatio":0.4,"maximumSurfaceDeviation":0.01,"minimumFaceNormalCosine":0.5,
            "creaseCosine":0.5,"maximumSkinWeightChange":0.2,"minimumFlipImprovement":0.0,"uvTolerance":1.0e-10,
            "uvSolverTolerance":1.0e-9,"maximumConformalStretch":10.0,"maximumAreaRatio":10.0,
            "maximumSeamLength":100.0,"maximumSeamEdges":32,"atlasPadding":0.04,"requireTargetBand":false,
            "requireUniqueUV":true,"requirePositiveUV":true})
    }

    #[test]
    fn absent_original_frozen_chart_recovers_an_atlas_without_replacing_actual_anchors_or_diffuse(){
        let original=json!({"lengthUnit":"m","space":"world","deformation":"final","joints":[],
            "nativeCharacterSource":{"receiverTrainingRequired":false,"measuredWholeBodyClaim":false,"affectsPose":false,
                "rigCatalogDigest":null,"candidateDigest":"a".repeat(64)},
            "materials":[{"nativeDiffuseReflectance":{"schema":"asterion.native-lambertian-reflectance/1","linearRGB":[0.25,0.5,0.75]}},
                {"nativeDiffuseReflectance":{"schema":"asterion.native-triangular-bernstein-diffuse/1","degree":1,
                    "controlsLinearRGB":[[0.25,0.5,0.75],[0.5,0.5,0.5],[0.75,0.5,0.25]]}}],
            "components":[{"id":"body","material":0,"faceMaterials":[1,0],"weights":[],"joint_indices":[],
                "topologyVertices":[0,1,2,3],"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
                "triangles":[[0,1,2],[0,2,3]],"faceLabels":["inferred-chart:0","measured-protected"],"uv":vec![[0.,0.];4]}],
            "surfaceConstruction":{"components":[{"component":"body","uvMode":"recover","connectedComponents":1,
                "boundaryLoops":1,"genusSum":0,"targetEdgeLength":0.75,"faceLabels":["inferred-chart:0","measured-protected"],
                "protectedVertices":[0,2,3],"featureEdges":[{"vertices":[0,2],"kind":"seam"}]}]}});
        let mut b=Budget::new(1<<26,1<<28);let c=AtomicBool::new(false);
        let result=prepare_retained(&original,&local_policy(),&mut b,&c).unwrap();
        let actual=&result["asset"]["components"][0];let old=&original["components"][0];
        assert_eq!(result["asset"]["materials"],original["materials"]);
        assert_eq!(actual["faceMaterials"],old["faceMaterials"]);
        assert_eq!(actual["faceLabels"],old["faceLabels"]);
        assert_eq!(actual["topologyFaces"],old["triangles"]);
        assert_eq!(actual["retainedFrozenUvProjection"]["originalProtectedTopologyVertices"],json!([0,2,3]));
        let origins=actual["retainedFrozenUvProjection"]["actualSourceVertexIndices"].as_array().unwrap();
        assert!(!actual["uv"].as_array().unwrap().iter().all(|v|v==&json!([0.,0.])));
        for (i,source) in origins.iter().enumerate(){
            let source=count(source).unwrap();
            assert_eq!(actual["vertices"][i],old["vertices"][source]);
            assert_eq!(actual["normals"][i],old["normals"][source]);
        }
        let mut unrelated=original.clone();unrelated.as_object_mut().unwrap().remove("nativeCharacterSource");
        assert!(prepare_retained(&unrelated,&local_policy(),&mut b,&c).is_err());
    }

    #[test]
    fn conservative_observed_open_rig_uv_projection_copies_exact_skin_rows(){
        let original=json!({"lengthUnit":"m","space":"rig-bind-world","matrixConvention":"row-major","joints":[{},{}],
            "nativeCharacterSource":{"receiverTrainingRequired":false,"measuredWholeBodyClaim":false,"observedSurfaceRigOnly":true,
                "rigCatalogDigest":"c".repeat(64),"candidateDigest":"a".repeat(64)},
            "retainedGeometryCoverage":{"observedOpenPatchOnly":true,"wholeCharacterCoverageCertified":false},
            "originalOpenDepthEvidence":{"schema":"asterion.open-depth-export-evidence/1","components":[{"component":"body"}]},
            "materials":[{"id":"only-diagnostic"}],
            "components":[{"id":"body","material":0,"faceMaterials":[0,0],
                "weights":[[0.4,0.6],[1.],[0.1,0.9],[1.]],"joint_indices":[[1,0],[0],[0,1],[1]],
                "topologyVertices":[0,1,2,3],"vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
                "normals":vec![[0.,0.,1.];4],"triangles":[[0,1,2],[0,2,3]],"faceLabels":["observed","observed"],
                "uv":vec![[0.,0.];4]}],
            "surfaceConstruction":{"components":[{"component":"body","uvMode":"recover","connectedComponents":1,
                "boundaryLoops":1,"genusSum":0,"targetEdgeLength":0.75,"faceLabels":["observed","observed"],
                "protectedVertices":[],"featureEdges":[{"vertices":[0,2],"kind":"seam"}]}]}});
        let mut b=Budget::new(1<<26,1<<28);let c=AtomicBool::new(false);
        let result=prepare_retained(&original,&local_policy(),&mut b,&c).unwrap();
        let part=&result["asset"]["components"][0];
        assert_eq!(part["retainedFrozenUvProjection"]["exactOriginalSkinRowsAndWeightsPreserved"],true);
        assert_eq!(part["topologyFaces"],original["components"][0]["triangles"]);
        let exact=array(&part["retainedFrozenUvProjection"]["actualSourceVertexIndices"]).unwrap();
        for (i,v) in exact.iter().enumerate(){
            let old=count(v).unwrap();
            assert_eq!(part["weights"][i],original["components"][0]["weights"][old]);
            assert_eq!(part["joint_indices"][i],original["components"][0]["joint_indices"][old]);
        }
        let mut detached=original.clone();
        detached["nativeCharacterSource"]["observedSurfaceRigOnly"]=json!(false);
        assert!(prepare_retained(&detached,&local_policy(),&mut b,&c).is_err());
    }

    #[test]
    fn retained_mesh_observes_actual_topology_without_refitting_positions_or_color(){
        let original=json!({"lengthUnit":"m","joints":[],"materials":[{"id":"display"}],"components":[{
            "id":"surface","material":0,"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "uv":[[0.,0.],[1.,0.],[0.,1.]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "colors":[[1.,0.,0.,1.],[0.,1.,0.,1.],[0.,0.,1.,1.]],"joint_indices":[],"weights":[]}]});
        let policy=local_policy();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let result=prepare_retained(&original,&policy,&mut b,&c).unwrap();
        for field in ["vertices","triangles","uv","normals","colors","weights","joint_indices"]{
            assert_eq!(result["asset"]["components"][0][field],original["components"][0][field]);
        }
        assert_eq!(result["requirements"]["components"][0]["boundaryLoops"],1);
        // Distinct UV islands may interleave by original face order; they
        // must keep stable adjacency without rewriting face selectors.
        let all_faces=vec![json!([0,1,2]),json!([4,5,6]),json!([0,2,3])];
        let topo=[[json!(0),json!(1),json!(2)],[json!(4),json!(5),json!(6)],[json!(0),json!(2),json!(3)]];
        let texture=[[0,1,2],[4,5,6],[0,2,3]];
        let (chart_groups,distinct)=observe_chart_runs(&all_faces,&topo,&texture,&Policy::read(&policy).unwrap(),&mut b,&c).unwrap();
        assert_eq!(distinct,2);
        assert_eq!(chart_groups.iter().map(|row|row["connectedChart"].clone()).collect::<Vec<_>>(),
            vec![json!(0),json!(1),json!(0)]);
        assert_eq!(chart_groups[2]["sourceFaces"],json!([2]));
    }
}
