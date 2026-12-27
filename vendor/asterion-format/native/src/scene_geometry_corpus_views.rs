//! Exact mesh-derived multiview construction studies for E03. These are
//! renderings of the retained original, not independently photographed truth
//! or protected evaluation. The same geometry-event face span is supervised.
use super::*;
use crate::owned_inference::Budget;
#[path="scene_geometry_source_brief.rs"]mod source_brief;
fn count(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().ok_or("E_TYPE: signed geometry view extent")?)?)}
fn dimensions(v:&Value)->Result<(u32,u32,usize)>{
    let h=u32::try_from(count(v,"height")?)?;let w=u32::try_from(count(v,"width")?)?;
    let n=count(v,"views")?;
    if h==0||w==0||n==0{return Err("E_LIMIT: positive geometry study raster and view count".into());}
    Ok((w,h,n))
}
fn tensor(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32","values":values})}
fn direction(axis:V3,view:usize,views:usize,phase:u64)->Result<V3>{
    let length=axis[0].hypot(axis[1]).hypot(axis[2]);
    if !length.is_finite()||length<=0.{return Err("E_NUMERIC: original surface direction unresolved".into());}
    let axis=mul(axis,1./length);
    // Construct an orthogonal local frame even for floors, ceilings and
    // nearly vertical surfaces. Always provide one front-facing observation
    // of the largest actual selected triangle; distribute other views over
    // the sphere, rather than repeatedly looking near the world equator.
    let helper=if axis[1].abs()<0.8{[0.,1.,0.]}else{[1.,0.,0.]};
    let tangent=cross(helper,axis);
    let tangent=mul(tangent,1./tangent[0].hypot(tangent[1]).hypot(tangent[2]));
    let bitangent=cross(axis,tangent);
    // A wrapping fixed-point golden-angle phase advances meaningfully from
    // one visit to the next without losing increment precision at high u64.
    let rotation=(phase.wrapping_mul(0x61c8864680b583eb)>>11)as f64/(1u64<<53)as f64;
    let az=(std::f64::consts::TAU*(rotation+view as f64*0.3819660112501051))as f32;
    let axial=if view==0{0.94}else{(1.-2.*(view as f32-0.5)/(views-1)as f32).clamp(-0.88,0.88)};
    let radial=(1.-axial*axial).sqrt();
    Ok(add(mul(axis,axial),mul(add(mul(tangent,az.cos()),mul(bitangent,az.sin())),radial)))
}
fn camera(center:V3,radius:f32,axis:V3,view:usize,views:usize,w:u32,h:u32,phase:u64)->Result<Value>{
    let facing=direction(axis,view,views,phase)?;
    let p=add(center,mul(facing,radius*3.1*(h as f32/w.min(h) as f32)));
    let dist=sub(center,p);let d=dist[0].hypot(dist[1]).hypot(dist[2]);
    if !d.is_finite()||d<=radius||p.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original mesh camera extent".into());}
    let up=if facing[1].abs()>0.95{[1.,0.,0.]}else{[0.,1.,0.]};
    Ok(json!({"camera":{"position":p,"target":center,"up":up,"projection":"perspective","verticalFovDegrees":45.,
        "near":(radius*1e-4).max(f32::MIN_POSITIVE),"far":d+radius*2.},
        "mode":"surface","background":[0,0,0,0],"loopAnimation":false}))
}

fn depth_valid_indices(field:&Value)->Result<Vec<usize>>{
    let rows=field["values"].as_array().ok_or("E_SHAPE: actual depth view validity")?;
    let support=rows.iter().enumerate().filter(|(_,v)|v.as_f64()==Some(1.)).map(|(i,_)|i).collect::<Vec<_>>();
    if support.is_empty(){return Err("E_EVIDENCE: no actual derived depth support".into());}Ok(support)
}

fn appearance_view_count(source:&Value,visit:u64,maximum:usize)->Result<usize>{
    let digest=source.as_str().filter(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_hexdigit()))
        .ok_or("E_INTEGRITY: actual original appearance source digest")?;
    let phase=u64::from(u8::from_str_radix(&digest[..2],16)?);
    let extent=u64::try_from(maximum)?.checked_add(1).ok_or("E_LIMIT: actual reference count")?;
    // Vary the actual available reference count across original identities
    // even during the first corpus pass. Subsequent visits rotate all counts.
    Ok(usize::try_from((visit%extent+phase%extent)%extent)?)
}

pub(crate) fn geometry_corpus_views(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let requested=selection["window"].as_u64().ok_or("E_TYPE: actual original geometry view window")?;
        let requested_kind=selection["kind"].as_str().ok_or("E_TYPE: actual derived geometry study kind")?;
        let mut articulated_study=None;
        if requested_kind=="surface-reference"&&selection.get("articulatedHierarchyCurriculum").is_some(){
            let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
            let result=crate::owned_spatial_corpus_surface::articulated::prepare(decoded,selection,policy,b,c);b.max_work=limit;
            match result{Ok(Some(v))=>{
                if v["source"]["appearanceSurfaceTarget"]["nativeArticulatedHierarchy"]["requestedVisualTeacher"]==true{
                    b.reserve(crate::native_program::value_bytes(&v,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                    articulated_study=Some(v);
                }else{return Ok(v)}
            },Ok(None)=>{},Err(e)if ["E_LIMIT","E_BUDGET","E_RESOURCE"].iter().any(|v|e.to_string().contains(v))=>{},Err(e)=>return Err(e)}
        }
        if articulated_study.is_none()&&requested_kind=="surface-reference"&&selection.get("hierarchicalSurfaceCurriculum").is_some(){
            let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
            let result=crate::owned_spatial_corpus_surface::hierarchy::prepare(decoded,selection,policy,b,c);b.max_work=limit;
            match result{
                Ok(Some(v))=>return Ok(v),
                Ok(None)=>{},
                Err(e)if ["E_LIMIT","E_BUDGET","E_RESOURCE"].iter().any(|v|e.to_string().contains(v))=>{},
                Err(e)=>return Err(e),
            }
        }
        let surface=if articulated_study.is_none()&&matches!(requested_kind,"solid"|"surface-reference"){Some(crate::owned_spatial_corpus_surface::prepare(decoded,selection,&policy["surface"],b,c)?)}else{None};
        let patch=if surface.is_none()&&articulated_study.is_none(){Some(crate::owned_spatial_corpus_patch::extract(decoded,selection,
            &crate::owned_spatial_corpus_events::patch_policy(&policy["events"])?,b,c)?)}else{None};
        // Reuse the immutable observed patch throughout the render. Only
        // its source-coordinate metadata is copied, not the weighted mesh
        // or full training fields subsequently moved into the result.
        let articulated_patch=if let Some(study)=articulated_study.as_ref(){
            let bytes=crate::native_program::value_bytes(&study["source"]["patch"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes)?;Some(study["source"]["patch"].clone())
        }else{None};
        let source=articulated_patch.as_ref().or_else(||surface.as_ref().map(|v|&v["source"]["patch"])).or_else(||patch.as_ref().map(|v|&v["source"]))
            .ok_or("E_INTERNAL: actual original patch")?;
        let wanted=if requested_kind=="surface-reference"{
            let count=appearance_view_count(&decoded["sourceSha256"],requested,dimensions(&policy["reference"])?.2)?;
            Some(if articulated_study.is_some(){count.max(1)}else{count})
        }else{None};
        if wanted==Some(0){
            // Preserve a text-only training route without unnecessarily
            // reopening/rendering the source GLB merely to discard pixels.
            // Exact surface teacher already resolved the original patch.
            let (w,h,views)=dimensions(&policy["reference"])?;
            let channels=count(&policy["reference"],"channels")?;
            let n=(w as usize).checked_mul(h as usize).and_then(|n|n.checked_mul(views)).and_then(|n|n.checked_mul(channels))
                .ok_or("E_LIMIT: actual reference dropout extent")?;
            b.reserve((n as u64).checked_mul(64).ok_or("E_LIMIT: reference dropout tensor")?)?;
            b.charge(n as u64,c)?;
            let original=surface.as_ref().ok_or("E_INTERNAL: exact original surface dropout")?;
            let mut fields=original["fields"].clone();
            fields["reference_images"]=tensor(&[1,views,channels,h as usize,w as usize],vec![0.;n]);
            fields["reference_valid"]=tensor(&[1,views],vec![0.;views]);
            let mut result=json!({"fields":fields,"source":{"schema":"asterion.e03-original-model-derived-views/1",
                "originalSha256":decoded["sourceSha256"],"patch":source,"observations":[],
                "appearanceSurfaceTarget":{"actualOriginalDerived":true,"surfaceTarget":original["source"]["surfaceJson"],"explicitReferenceDropout":true,"activeViewRequest":0,"independentCalibration":false},
                "correspondenceTarget":null,"solidTarget":null,"independentEvaluation":false,"physicalCalibrationClaimed":false,
                "bindAccessorMayDifferFromRenderedPose":source["frame"]=="original-accessor","sourceUnmodified":true}});
            if let Some(rig)=original["source"].get("originalRigBindSurface"){result["source"]["appearanceSurfaceTarget"]["originalRigBindSurface"]=rig.clone();}
            if let Some(uv)=original["source"].get("uvObservationScope"){result["source"]["appearanceSurfaceTarget"]["uvObservationScope"]=uv.clone();}
            if let Some(morph)=original["source"].get("originalMorphBasis"){result["source"]["appearanceSurfaceTarget"]["originalMorphBasis"]=morph.clone();}
            if let Some(assembly)=original["source"].get("actualOriginalAssembly"){result["source"]["appearanceSurfaceTarget"]["actualOriginalAssembly"]=assembly.clone();}
            let mut appearance=result["source"]["appearanceSurfaceTarget"].take();
            source_brief::apply(decoded,selection,original,&mut result["fields"],&mut appearance,b,c)?;
            result["source"]["appearanceSurfaceTarget"]=appearance;
            return Ok(result);
        }
        let node=usize::try_from(source["node"].as_u64().ok_or("E_TYPE: selected source node")?)?;
        let primitive=usize::try_from(source["primitive"].as_u64().ok_or("E_TYPE: selected source primitive")?)?;
        let first=usize::try_from(source["firstOriginalFace"].as_u64().ok_or("E_TYPE: selected original face")?)?;
        let past=usize::try_from(source["pastLastOriginalFace"].as_u64().ok_or("E_TYPE: selected original face end")?)?;
        let mut spans=vec![(node,primitive,first,past)];
        if let Some(assembly)=surface.as_ref().and_then(|v|v["source"].get("actualOriginalAssembly")){
            if requested_kind!="surface-reference"{return Err("E_BINDING: only native assembly surface studies consume multiple source patches".into());}
            spans.clear();
            for component in assembly["componentPatches"].as_array().ok_or("E_BINDING: actual assembly component source roster")?{
                let source=&component["source"];
                let at=|key:&str|->Result<usize>{Ok(usize::try_from(source[key].as_u64().ok_or("E_BINDING: actual assembly source face scope")?)?)};
                spans.push((at("node")?,at("primitive")?,at("firstOriginalFace")?,at("pastLastOriginalFace")?));
            }
            if spans.len()<2||spans[0]!=(node,primitive,first,past){return Err("E_BINDING: actual assembly primary source face scope".into());}
        }
        if let Some(study)=&articulated_study{
            let lesson=&study["source"]["appearanceSurfaceTarget"]["nativeArticulatedHierarchy"];
            let mut actual=Vec::new();
            for source in lesson["componentPatches"].as_array().ok_or("E_BINDING: complete articulated render scope")?{
                let at=|key:&str|->Result<usize>{Ok(usize::try_from(source[key].as_u64().ok_or("E_BINDING: actual articulated source face scope")?)?)};
                actual.push((at("node")?,at("primitive")?,at("firstOriginalFace")?,at("pastLastOriginalFace")?));
            }
            let selected=usize::try_from(lesson["selectedPart"].as_u64().ok_or("E_BINDING: actual selected articulated page")?)?;
            if actual.len()<2||actual.get(selected)!=Some(&(node,primitive,first,past)){return Err("E_BINDING: articulated render and page scope mismatch".into());}
            spans=actual;
        }
        let original=&decoded["nativeBytes"];let bytes=original.get("nativeBytes").unwrap_or(original).as_array().ok_or("E_EVIDENCE: exact original GLB bytes for derived study")?;
        let mut budget=RenderBudget::from_value(Some(&policy["render"]))?;
        if bytes.is_empty()||bytes.len()>budget.resource_bytes{return Err("E_LIMIT: signed model original bytes".into());}
        b.reserve(bytes.len() as u64)?;
        let mut raw=Vec::with_capacity(bytes.len());for (i,byte) in bytes.iter().enumerate(){
            if i%4096==0{b.charge(1,c)?;}raw.push(u8::try_from(byte.as_u64().ok_or("E_TYPE: original GLB octet")?)?);
        }
        let kind=selection["kind"].as_str().ok_or("E_TYPE: actual derived geometry study kind")?;
        if !matches!(kind,"reference"|"depth"|"both"|"correspondence"|"solid"|"surface-reference"){return Err("E_TYPE: geometry study role".into());}
        let (rw,rh,reference_count)=dimensions(&policy["reference"])?;
        let (dw,dh,depth_count)=dimensions(&policy["depth"])?;
        let rn=if matches!(kind,"depth"|"solid"){0}else{reference_count};
        let dn=if matches!(kind,"reference"|"correspondence"|"surface-reference"){0}else{depth_count};
        let channels=count(&policy["reference"],"channels")?;
        if !matches!(channels,3|4){return Err("E_TYPE: exact geometry reference RGB or RGBA".into());}
        let ref_size=(rw as usize).checked_mul(rh as usize).and_then(|n|n.checked_mul(rn)).and_then(|n|n.checked_mul(channels)).ok_or("E_LIMIT: reference study extent")?;
        let depth_size=(dw as usize).checked_mul(dh as usize).and_then(|n|n.checked_mul(dn)).and_then(|n|n.checked_mul(6)).ok_or("E_LIMIT: depth study extent")?;
        b.reserve((ref_size as u64).checked_add(depth_size as u64).and_then(|n|n.checked_mul(64))
            .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: derived study output residency")?)?;
        budget.decoded_bytes=budget.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
        budget.fragment_work=budget.fragment_work.min(b.max_work.saturating_sub(b.work));
        let scene=decoded["document"]["scene"].as_u64().unwrap_or(0);
        let work=Cell::new(0);
        let loaded=NativeAsset::load_observed(&raw,&json!({"scene":scene}),json!({"source":"geometry acquisition original GLB"}),&budget,c,&work);
        b.charge(work.get(),c)?;let asset=loaded?;
        if asset.source!=decoded["sourceSha256"].as_str().ok_or("E_INTEGRITY: original geometry digest")?{return Err("E_INTEGRITY: derived study original differs".into());}
        let asset_memory=asset.resident_bytes()?;b.reserve(asset_memory)?;
        let mut lo=[f32::INFINITY;3];let mut hi=[f32::NEG_INFINITY;3];
        let mut axis=[0.,0.,0.];let mut area=0f32;
        for &(node,primitive,first,past) in &spans{
            let inst=asset.asset.instances.iter().find(|i|i.node==node&&i.primitive==primitive).ok_or("E_INTEGRITY: actual selected rendered original primitive")?;
            let triangles=&inst.geometry.triangles;
            if first>=past||past>triangles.len(){return Err("E_INTEGRITY: exact original face span is not the renderer's triangle span".into());}
            for triangle in &triangles[first..past]{
                b.charge(48,c)?;
                let corners=triangle.map(|vertex|position(inst.world,inst.geometry.positions[vertex as usize]));
                for v in corners{for k in 0..3{lo[k]=lo[k].min(v[k]);hi[k]=hi[k].max(v[k]);}}
                let normal=cross(sub(corners[1],corners[0]),sub(corners[2],corners[0]));
                let size=normal[0].hypot(normal[1]).hypot(normal[2]);
                if size>area&&size.is_finite(){axis=normal;area=size;}
            }
        }
        let ext=sub(hi,lo);let center=add(lo,mul(ext,0.5));let radius=ext[0].hypot(ext[1]).hypot(ext[2])*0.5;
        if !radius.is_finite()||radius<=0.||area<=0.{return Err("E_NUMERIC: actual selected geometry study extent".into());}
        let mut refs=vec![0f32;ref_size];let mut ref_valid=vec![0f32;rn];
        let mut depths=vec![0f32;depth_size];let mut depth_valid=vec![0f32;dn];
        let mut observations=Vec::new();
        let mut correspondences=Vec::<Vec<Value>>::new();
        let source_vertices=source["originalVertexOrdinals"].as_array().ok_or("E_INTEGRITY: actual selected original vertex ordinals")?;
        // Keep source-derived study cameras in the same source partition.
        // Never reclassify these views into independent sealed evidence.
        for mode in ["reference","depth"]{
            let (w,h,views)=if mode=="reference"{(rw,rh,rn)}else{(dw,dh,dn)};
            let pixels=w as usize*h as usize;
            for k in 0..views{
                b.charge(1,c)?;
                if mode=="reference"&&wanted.is_some_and(|n|k>=n){continue;}
                let settings=camera(center,radius,axis,k,views,w,h,requested)?;
                let view=NativeView::from_value(&settings)?;
                let mut render_budget=budget.clone();
                render_budget.decoded_bytes=render_budget.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
                render_budget.fragment_work=render_budget.fragment_work.min(b.max_work.saturating_sub(b.work));
                let mut work=0;
                let frame=asset.render_observed(w,h,&view,&render_budget,c,512,&mut work);
                b.charge(work,c)?;let frame=frame?;
                let baseline=b.live_bytes;
                b.reserve(frame.resident_bytes()?)?;
                let mut intervals=Vec::new();let mut primary_face_base=None;
                for (ordinal,&(node,primitive,first,past))in spans.iter().enumerate(){
                    let found=(0..frame.rendered_surface_count()).find_map(|i|{
                        let (base,_,_,prim)=frame.rendered_surface_primitive(i)?;
                        let (_,num,n,_)=frame.rendered_surface(i)?;
                        if n==node&&prim==primitive{Some((base,num))}else{None}
                    }).ok_or("E_INTEGRITY: rendered study selected original instance absent")?;
                    if found.1<past{return Err("E_INTEGRITY: actual rendered face source identity".into());}
                    if primary_face_base.is_none(){primary_face_base=Some(found.0);}
                    let start=found.0.checked_add(u32::try_from(first)?).ok_or("E_LIMIT: actual rendered face ordinal")?;
                    let end=found.0.checked_add(u32::try_from(past)?).ok_or("E_LIMIT: actual rendered face ordinal")?;
                    intervals.push((start,end,ordinal));
                }
                intervals.sort_unstable();
                if intervals.windows(2).any(|r|r[0].1>r[1].0){return Err("E_INTEGRITY: overlapping original assembly rendered face scope".into());}
                let selected_index=|i:usize|{
                    let id=frame.face_ids()[i];
                    let next=intervals.partition_point(|r|r.0<=id);
                    (next>0&&id<intervals[next-1].1&&frame.depth()[i].is_finite()&&frame.depth()[i]>0.).then(||intervals[next-1].2)
                };
                let active=|i:usize|selected_index(i).is_some();
                b.charge(pixels as u64*(24+spans.len().next_power_of_two().trailing_zeros()as u64),c)?;
                let mut visible=0usize;let mut max_depth=0f32;let mut component_pixels=vec![0usize;spans.len()];
                for i in 0..pixels{if let Some(ordinal)=selected_index(i){visible+=1;component_pixels[ordinal]+=1;max_depth=max_depth.max(frame.depth()[i]);}}
                if visible>0 {
                    if mode=="reference"{
                        ref_valid[k]=1.;
                        for channel in 0..channels{for i in 0..pixels{
                            let value=if active(i){frame.rgba()[i*4+channel]}else{0};
                            refs[(k*channels+channel)*pixels+i]=value as f32/127.5-1.;
                        }}
                    }else{
                        depth_valid[k]=1.;
                        for i in 0..pixels{if active(i){
                            let z=frame.depth()[i];let base=k*6*pixels;
                            depths[base+i]=z/max_depth;
                            // The same six-channel depth encoding as runtime:
                            // source-normalized distance, numeric raster
                            // precision, confidence, validity, free depth,
                            // free coverage. No free-space claim is invented.
                            depths[base+pixels+i]=(z.abs()*f32::EPSILON*8.)/max_depth;
                            depths[base+2*pixels+i]=frame.front_fragment_opacity()[i] as f32/255.;
                            depths[base+3*pixels+i]=1.;
                        }}
                    }
                }
                if kind=="correspondence"&&mode=="reference"{
                    let mut anchors=Vec::new();
                    let actual=frame.evaluated.instances.iter().find(|i|i.node==node&&i.primitive==primitive)
                        .ok_or("E_INTEGRITY: original rendered correspondence instance")?;
                    let camera=Camera::configured(frame.evaluated.bounds,w,h,&frame.view)?;
                    for (ordinal,source_vertex) in source_vertices.iter().enumerate(){
                        b.charge(96,c)?;
                        let index=usize::try_from(source_vertex.as_u64().ok_or("E_INTEGRITY: original vertex identity")?)?;
                        let point=position(actual.world,*actual.geometry.positions.get(index).ok_or("E_INTEGRITY: rendered source vertex")?);
                        let Some(screen)=camera.project(point,[0.,0.,1.])else{continue;};
                        let px=screen.xy[0];let py=screen.xy[1];
                        if !px.is_finite()||!py.is_finite()||px<0.||py<0.||px>=w as f32||py>=h as f32{continue;}
                        let ix=px.floor()as i64;let iy=py.floor()as i64;
                        let mut nearest=None::<(f32,usize)>;
                        // A source vertex sits at triangle boundaries, not at
                        // pixel centres. Revalidate actual nearby source-face
                        // raster IDs against its incident original triangles.
                        for y in (iy-1)..=(iy+1){for x in (ix-1)..=(ix+1){
                            if x<0||y<0||x>=w as i64||y>=h as i64{continue;}
                            let i=y as usize*w as usize+x as usize;if !active(i){continue;}
                            let face=usize::try_from(frame.face_ids()[i]-primary_face_base.ok_or("E_INTEGRITY: original correspondence face base")?)?;
                            if actual.geometry.triangles.get(face).is_none_or(|tri|!tri.contains(&(index as u32))){continue;}
                            let distance=(x as f32+0.5-px).hypot(y as f32+0.5-py);
                            if nearest.is_none_or(|old|distance<old.0){nearest=Some((distance,i));}
                        }}
                        let Some((distance,i))=nearest else{continue};
                        let x=i%w as usize;let y=i/w as usize;
                        let luminance=|at:usize|{let a=&frame.rgba()[at*4..at*4+4];(0.2126*a[0]as f32+0.7152*a[1]as f32+0.0722*a[2]as f32)/255.};
                        let dx=if x>0&&x+1<w as usize{(luminance(i+1)-luminance(i-1)).abs()}else{0.};
                        let dy=if y>0&&y+1<h as usize{(luminance(i+w as usize)-luminance(i-w as usize)).abs()}else{0.};
                        let boundary=(x>0&&!active(i-1))||(x+1<w as usize&&!active(i+1))||
                            (y>0&&!active(i-w as usize))||(y+1<h as usize&&!active(i+w as usize));
                        if dx==0.&&dy==0.&&!boundary{continue;}
                        let confidence=(frame.front_fragment_opacity()[i]as f32/255.)/(1.+distance);
                        anchors.push(json!({"component":"c","vertex":ordinal,"visibility":"visible",
                            "feature":if boundary{"alpha-boundary"}else if dx>0.&&dy>0.{"corner"}else{"edge"},
                            "image":[px/w as f32,py/h as f32],"sigma":[(distance+0.5)/w as f32,(distance+0.5)/h as f32],
                            "confidence":confidence,"reason":"derived-original-render-support"}));
                    }
                    correspondences.push(anchors);
                }
                let mut observation=json!({"role":mode,"window":requested,"view":k,"camera":settings["camera"],"visibleOriginalFacePixels":visible,
                    "width":w,"height":h,"normalizationDepth":max_depth,"actualOriginalGlb":asset.source,
                    "derivedFromOriginal":true,"cameraSchedule":"surface-front-and-golden-sphere/1","physicalMeasurement":false,"heldout":false,"freeSpaceNotClaimed":true});
                if spans.len()>1{observation["visibleOriginalAssemblyComponentPixels"]=json!(component_pixels);}
                observations.push(observation);
                drop(frame);b.live_bytes=baseline;
            }
        }
        if let Some(mut original)=articulated_study.take(){
            let lesson=&mut original["source"]["appearanceSurfaceTarget"]["nativeArticulatedHierarchy"];
            let selected=usize::try_from(lesson["selectedPart"].as_u64().ok_or("E_BINDING: selected actual weighted page")?)?;
            let mut coverage=vec![0u64;spans.len()];
            for observation in &observations{
                let pixels=observation["visibleOriginalAssemblyComponentPixels"].as_array().ok_or("E_BINDING: actual rendered articulated component evidence")?;
                if pixels.len()!=coverage.len(){return Err("E_BINDING: complete rendered articulated roster".into());}
                for (i,value) in pixels.iter().enumerate(){coverage[i]=coverage[i].checked_add(value.as_u64().ok_or("E_TYPE: exact source component pixel count")?).ok_or("E_LIMIT: rendered source support")?;}
            }
            // Retain the exact source-derived target but never claim an
            // unsupported visual lesson for a wholly hidden page/layout.
            let supported=ref_valid.iter().any(|v|*v>0.)&&if lesson["mode"]=="layout"{coverage.iter().all(|&n|n>0)}else{coverage.get(selected).is_some_and(|&n|n>0)};
            lesson["sourceRenderedComponentPixels"]=json!(coverage);
            lesson["actualReferenceTeacher"]=json!(supported);
            if supported{
                original["fields"]["reference_images"]=tensor(&[1,rn,channels,rh as usize,rw as usize],refs);
                original["fields"]["reference_valid"]=tensor(&[1,rn],ref_valid);
                original["source"]["appearanceSurfaceTarget"]["explicitReferenceDropout"]=json!(false);
                original["source"]["appearanceSurfaceTarget"]["exactRenderedSourceFaceUnion"]=json!(true);
                original["source"]["observations"]=json!(observations);
            }
            return Ok(original)
        }
        let rig_without_visible=kind=="surface-reference"&&surface.as_ref().is_some_and(|s|s["source"].get("originalRigBindSurface").is_some())&&
            ref_valid.iter().all(|v|*v==0.);
        let morph_without_visible=kind=="surface-reference"&&surface.as_ref().is_some_and(|s|s["source"].get("originalMorphBasis").is_some())&&
            ref_valid.iter().all(|v|*v==0.);
        if rn>0&&ref_valid.iter().all(|v|*v==0.)&&!rig_without_visible&&!morph_without_visible||dn>0&&depth_valid.iter().all(|v|*v==0.){
            return Err("E_EVIDENCE: selected geometry span has no visible source-derived study support".into());
        }
        let mut fields=json!({});
        if rn>0{fields["reference_images"]=tensor(&[1,rn,channels,rh as usize,rw as usize],refs);fields["reference_valid"]=tensor(&[1,rn],ref_valid);}
        if dn>0{fields["depth_images"]=tensor(&[1,dn,6,dh as usize,dw as usize],depths);fields["depth_valid"]=tensor(&[1,dn],depth_valid);}
        let mut correspondence_target=Value::Null;
        let mut appearance_target=Value::Null;
        if kind=="surface-reference"{
            let original=surface.as_ref().ok_or("E_INTERNAL: actual appearance-conditioned original surface")?;
            for key in ["brief_tokens","tokens","targets"]{fields[key]=original["fields"][key].clone();}
            appearance_target=json!({"actualOriginalDerived":true,"surfaceTarget":original["source"]["surfaceJson"],
                "explicitReferenceDropout":rig_without_visible||morph_without_visible,"activeViewRequest":wanted,"independentCalibration":false});
            if let Some(uv)=original["source"].get("uvObservationScope"){appearance_target["uvObservationScope"]=uv.clone();}
            if let Some(assembly)=original["source"].get("actualOriginalAssembly"){appearance_target["actualOriginalAssembly"]=assembly.clone();appearance_target["exactRenderedSourceFaceUnion"]=json!(true);}
            if let Some(morph)=original["source"].get("originalMorphBasis"){appearance_target["originalMorphBasis"]=morph.clone();
                if morph_without_visible{appearance_target["referenceState"]=json!("actual-morph-basis-retained-no-visible-default-posed-view");}}
            if let Some(rig)=original["source"].get("originalRigBindSurface"){
                appearance_target["originalRigBindSurface"]=rig.clone();
                if rig_without_visible{appearance_target["referenceState"]=json!("actual-rig-bind-teacher-retained-no-visible-posed-view");}
            }
            source_brief::apply(decoded,selection,original,&mut fields,&mut appearance_target,b,c)?;
        }
        if kind=="correspondence"{
            let tokens=count(&policy["events"],"tokenCapacity")?;
            let brief=count(&policy["events"],"briefCapacity")?;
            let mut target=json!({"views":(0..rn).map(|view|json!({"view":view,"model":"perspective","anchors":[]})).collect::<Vec<_>>()});
            // Only observations that fit the signed lexical budget are
            // selected; rotate the actual anchor order on each source visit.
            // These are a measured subset of a derived view, never a count
            // of all corresponding geometry or independent calibration.
            let possible:usize=correspondences.iter().map(Vec::len).sum();
            let rounds=correspondences.iter().map(Vec::len).max().unwrap_or(0);
            let mut accepted=0usize;
            let mut wire_bytes=serde_json::to_string(&target)?.len();
            let mut roster_counts=vec![0usize;rn];
            'outer: for round in 0..rounds{for view in 0..rn{
                let anchors=&correspondences[view];if round>=anchors.len(){continue;}
                let at=(round+(requested%anchors.len()as u64)as usize)%anchors.len();
                // JSON insertion into an array changes only the anchor's
                // exact lexical bytes and, after its first element, a comma.
                // Keep the original accepted roster/ordering, but do not
                // repeatedly serialize the entire growing sequence.
                b.charge(128,c)?;
                let item_bytes=serde_json::to_string(&anchors[at])?.len();
                let next=wire_bytes.checked_add(item_bytes).and_then(|n|n.checked_add(usize::from(roster_counts[view]>0)))
                    .ok_or("E_LIMIT: actual correspondence sequence bytes")?;
                if next.checked_add(1).is_none_or(|n|n>tokens){break 'outer;}
                target["views"][view]["anchors"].as_array_mut().ok_or("E_INTERNAL: geometry anchors")?.push(anchors[at].clone());
                wire_bytes=next;roster_counts[view]+=1;accepted+=1;
            }}
            let wire=serde_json::to_string(&target)?;
            if wire.len()!=wire_bytes{return Err("E_INTEGRITY: actual correspondence lexical extent differs".into());}
            if accepted==0{return Err("E_EVIDENCE: original renderer exposed no complete supported reference correspondence target".into());}
            let mut input=vec![0i64;tokens];let mut truth=vec![-100i64;tokens];input[0]=1;
            for (i,byte) in wire.as_bytes().iter().enumerate(){truth[i]=8+*byte as i64;input[i+1]=8+*byte as i64;}
            truth[wire.len()]=2;
            let mut literal=vec![0i64;brief];literal[0]=1;literal[1]=2;
            fields["tokens"]=json!({"shape":[1,tokens],"dtype":"int64","values":input});
            fields["targets"]=json!({"shape":[1,tokens],"dtype":"int64","values":truth});
            fields["brief_tokens"]=json!({"shape":[1,brief],"dtype":"int64","values":literal});
            correspondence_target=json!({"target":target,"actualSupportedAnchors":possible,"selectedAnchors":accepted,
                "sameOriginalDerived":true,"physicalMeasurement":false,"independentCalibration":false});
        }
        let mut solid_target=Value::Null;
        if kind=="solid"{
            let original=surface.as_ref().ok_or("E_INTERNAL: actual static geometry target")?;
            let mut target=original["source"]["surfaceJson"].clone();
            let topology=&target["surfaceConstruction"]["components"][0];
            let boundary=topology["boundaryLoops"].as_u64().ok_or("E_EVIDENCE: original surface boundary topology unresolved")?;
            let edge=topology["targetEdgeLength"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_NUMERIC: original surface target edge")?;
            let support=depth_valid_indices(&fields["depth_valid"])?;
            let domain=json!({"origin":lo.map(|x|x as f64-edge),"size":f64::from(ext[0].max(ext[1]).max(ext[2]))+2.*edge});
            let mut plan=json!({"component":"c","surfaceRole":"original-surface","depthSources":support,"domain":domain,
                "targetEdgeLength":edge,"connectedComponents":topology["connectedComponents"],"genusSum":topology["genusSum"]});
            if boundary==0{
                plan["targetCellSize"]=json!(edge*0.5);
            }else{
                let sigma=policy["solidPolicy"]["freeSpaceSigmaMargin"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_TYPE: signed solid source precision policy")?;
                plan["mode"]=json!("open-depth-patch");plan["boundaryLoops"]=json!(boundary);
                plan["topologySource"]=json!(support[0]);
                plan["maximumPatchEdgeMetres"]=json!(f64::from(ext[0].hypot(ext[1]).hypot(ext[2])));
                plan["maximumHeldoutRayErrorSigma"]=json!(sigma);
            }
            target["solidReconstruction"]=json!({"components":[plan]});
            let tokens=count(&policy["events"],"tokenCapacity")?;
            let wire=serde_json::to_string(&target)?;
            if wire.len()+1>tokens{return Err("E_LIMIT: exact original-derived solid construction needs complete signed sequence capacity".into());}
            let mut input=vec![0i64;tokens];let mut truth=vec![-100i64;tokens];input[0]=1;
            for (i,byte) in wire.as_bytes().iter().enumerate(){truth[i]=8+*byte as i64;input[i+1]=8+*byte as i64;}
            truth[wire.len()]=2;
            fields["tokens"]=json!({"shape":[1,tokens],"dtype":"int64","values":input});
            fields["targets"]=json!({"shape":[1,tokens],"dtype":"int64","values":truth});
            fields["brief_tokens"]=original["fields"]["brief_tokens"].clone();
            solid_target=json!({"target":target,"actualOriginalDerivedFittingViews":support,"independentHeldoutProof":false,"physicalCalibrationClaimed":false});
        }
        let mut result=json!({"fields":fields,
            "source":{"schema":"asterion.e03-original-model-derived-views/1","originalSha256":asset.source,"patch":source,
            "observations":observations,"correspondenceTarget":correspondence_target,"solidTarget":solid_target,"independentEvaluation":false,"physicalCalibrationClaimed":false,
            "bindAccessorMayDifferFromRenderedPose":source["frame"]=="original-accessor","sourceUnmodified":true}});
        if kind=="surface-reference"{result["source"]["appearanceSurfaceTarget"]=appearance_target;}
        Ok(result)
    }).and_then(|out|{let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes)?;Ok(out)})
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn geometry_views_cover_floor_and_ceiling_with_nonrepeating_visit_directions()->Result<()>{
        for axis in [[0.,1.,0.],[0.,-1.,0.],[1.,0.,0.],[0.,0.,1.]]{
            let first=direction(axis,0,4,0)?;
            assert!(dot(first,axis)>0.9);
            assert!(dot(direction(axis,3,4,0)?,axis)< -0.6);
            let rotated=direction(axis,0,4,1)?;
            assert!(dot(first,rotated)<0.95);
            for k in 0..4{let v=direction(axis,k,4,u64::MAX)?;
                assert!((dot(v,v)-1.).abs()<1e-5);
                assert!(v.iter().all(|n|n.is_finite()));
            }
        }
        Ok(())
    }
    #[test]
    fn actual_multi_part_glb_preserves_world_placement_material_roster_and_union_reference()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<30);
        let part=|id:&str,x:f64,material:usize|json!({"id":id,"vertices":[[x,-0.5,0.],[x+0.8,-0.5,0.],[x,0.5,0.]],
            "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"material":material});
        let source=json!({"components":[part("left",-1.5,0),part("middle",-0.3,1),part("right",0.9,0)],
            "joints":[],"materials":[{"id":"paint","base_color":[0.8,0.2,0.1,1.],"metallic":0.,"roughness":0.8,"doubleSided":true},
                {"id":"panel","base_color":[0.1,0.4,0.7,1.],"metallic":0.,"roughness":0.9,"doubleSided":true}]});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&codec,&json!({"media":source}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        let events=json!({"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":8192,"jointCapacity":4,"briefCapacity":64});
        let policy=json!({"events":events,"surface":{"events":events},"reference":{"height":48,"width":64,"views":4,"channels":4},"depth":{"height":16,"width":16,"views":4},
            "render":{"resourceBytes":1<<25,"decodedBytes":1<<27,"vertices":1024,"triangles":1024,"texturePixels":1<<20,"fragmentWork":100_000_000,"nodes":16}});
        let window=(0..5).find(|visit|appearance_view_count(&encoded["sha256"],*visit,4).unwrap()==4).unwrap();
        let selected=json!({"schema":"asterion.original-spatial-patch-auto/1","window":window,"kind":"surface-reference","role":"surface-assembly",
            "materialMapCurriculum":"glTF-PBR-map-role/3","assemblyComponentCapacity":8,"assemblyMaterialCapacity":8});
        let actual=geometry_corpus_views(&decoded,&selected,&policy,&mut b,&c)?;
        let appearance=&actual["source"]["appearanceSurfaceTarget"];let assembly=&appearance["actualOriginalAssembly"];
        assert_eq!(assembly["wholeOriginalStaticGeometryCovered"],true);assert_eq!(assembly["selectedOriginalFaces"],3);
        assert_eq!(appearance["surfaceTarget"]["components"].as_array().unwrap().len(),3);
        assert_eq!(appearance["surfaceTarget"]["materials"].as_array().unwrap().len(),2);
        let parts=appearance["surfaceTarget"]["components"].as_array().unwrap();
        for old in source["components"].as_array().unwrap(){
            let expected=old["vertices"].as_array().unwrap().iter().map(|row|row.as_array().unwrap().iter().map(|v|v.as_f64().unwrap()as f32 as f64).collect::<Vec<_>>()).collect::<Vec<_>>();
            assert!(parts.iter().any(|p|p["vertices"]==json!(expected)));
        }
        assert_eq!(appearance["exactRenderedSourceFaceUnion"],true);
        assert!(actual["source"]["observations"].as_array().unwrap().iter().any(|v|v["visibleOriginalAssemblyComponentPixels"].as_array().is_some_and(|r|r.iter().all(|v|v.as_u64().unwrap_or(0)>0))));
        assert_eq!(actual["source"]["independentEvaluation"],false);Ok(())
    }
    #[test]
    fn actual_shared_bind_reference_layout_and_page_use_native_rendered_face_union()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let part=|id:&str,x:f64,m:usize,j:usize|json!({"id":id,"vertices":[[x,-0.5,0.],[x+0.8,-0.5,0.],[x,0.5,0.]],
            "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"material":m,
            "joint_indices":[[j],[j],[0,j]],"weights":[[1.],[1.],[0.25,0.75]]});
        let source=json!({"lengthUnit":"m","frame":"world","componentCoordinates":"bind-world","matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "components":[part("left",-1.5,0,1),part("right",0.8,1,2)],
            "joints":[{"id":"root","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]},
                {"id":"left","parent":0,"translation":[-1.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]},
                {"id":"right","parent":0,"translation":[1.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}],
            "inverse_bind_matrices":[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]],
                [[1.,0.,0.,1.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]],
                [[1.,0.,0.,-1.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]],
            "materials":[{"id":"left","base_color":[0.8,0.2,0.1,1.],"metallic":0.,"roughness":0.8,"doubleSided":true},
                {"id":"right","base_color":[0.1,0.4,0.7,1.],"metallic":0.,"roughness":0.9,"doubleSided":true}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        let events=json!({"maximumVertices":32,"maximumFaces":32,"maximumNodes":32,"tokenCapacity":8192,"jointCapacity":16,"briefCapacity":128});
        let policy=json!({"events":events,"surface":{"events":events},"reference":{"height":48,"width":64,"views":4,"channels":4},"depth":{"height":16,"width":16,"views":4},
            "render":{"resourceBytes":1<<25,"decodedBytes":1<<27,"vertices":1024,"triangles":1024,"texturePixels":1<<20,"fragmentWork":100_000_000,"nodes":32}});
        let mut seen=std::collections::BTreeSet::new();
        let phase=u64::from(u8::from_str_radix(&decoded["sourceSha256"].as_str().unwrap()[..2],16)?);
        for visit in (0..10).filter(|v|(*v+phase)%5>=3){
            let selected=json!({"schema":"asterion.original-spatial-patch-auto/1","window":visit,"kind":"surface-reference","role":"surface-assembly",
                "materialMapCurriculum":"glTF-PBR-map-role/3","assemblyComponentCapacity":8,"assemblyMaterialCapacity":8,"hierarchyNameCapacity":128,
                "articulatedHierarchyCurriculum":crate::owned_geometry_articulated_hierarchy::MARKER,
                "articulatedReferenceCurriculum":crate::owned_geometry_articulated_hierarchy::REFERENCE_MARKER});
            let mut lesson_budget=Budget::new(1<<29,1<<30);
            let actual=geometry_corpus_views(&decoded,&selected,&policy,&mut lesson_budget,&c)?;
            let a=&actual["source"]["appearanceSurfaceTarget"];let lesson=&a["nativeArticulatedHierarchy"];
            if lesson["actualReferenceTeacher"]!=true{continue;}
            assert_eq!(a["explicitReferenceDropout"],false);assert_eq!(a["exactRenderedSourceFaceUnion"],true);
            assert_eq!(lesson["actualSceneBindMatchesTarget"],true);assert!(actual["fields"]["reference_valid"]["values"].as_array().unwrap().iter().any(|v|v==1.));
            assert_eq!(actual["source"]["independentEvaluation"],false);
            seen.insert(lesson["mode"].as_str().unwrap().to_owned());
        }
        assert_eq!(seen,std::collections::BTreeSet::from(["layout".to_owned(),"page".to_owned()]));Ok(())
    }
    #[test]
    fn actual_glb_derived_views_reopen_source_faces_and_never_claim_independent_evidence()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<30);
        let source=json!({"components":[{"id":"surface","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[-1.,1.,0.],[1.,1.,0.]],
            "triangles":[[0,1,2],[1,3,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "uv":[[0.,0.],[1.,0.],[0.,1.],[1.,1.]],"material":0}],
            "joints":[],"materials":[{"id":"paint","base_color":[0.2,0.6,0.4,1.],"metallic":0.,"roughness":0.8,"doubleSided":true}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&cancel)?;
        let policy=json!({"events":{"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":32,"jointCapacity":4,"briefCapacity":16},
            "reference":{"height":32,"width":32,"views":4,"channels":4},"depth":{"height":16,"width":16,"views":4},
            "render":{"resourceBytes":1<<25,"decodedBytes":1<<27,"vertices":1024,"triangles":1024,"texturePixels":1<<20,"fragmentWork":100_000_000,"nodes":16}});
        let selection=json!({"schema":"asterion.original-spatial-patch-auto/1","window":0,"kind":"both"});
        let actual=geometry_corpus_views(&decoded,&selection,&policy,&mut b,&cancel)?;
        assert_eq!(actual["source"]["originalSha256"],encoded["sha256"]);
        assert_eq!(actual["source"]["independentEvaluation"],false);
        assert_eq!(actual["fields"]["reference_images"]["shape"],json!([1,4,4,32,32]));
        assert_eq!(actual["fields"]["depth_images"]["shape"],json!([1,4,6,16,16]));
        assert_eq!(actual["source"]["patch"]["pastLastOriginalFace"],1);
        assert!(actual["fields"]["reference_valid"]["values"].as_array().unwrap().iter().any(|v|v==1.));
        assert!(actual["fields"]["depth_valid"]["values"].as_array().unwrap().iter().any(|v|v==1.));
        for v in actual["source"]["observations"].as_array().unwrap(){assert_eq!(v["heldout"],false);assert_eq!(v["freeSpaceNotClaimed"],true);}
        let mut surface_policy=policy.clone();surface_policy["events"]["tokenCapacity"]=json!(4096);
        surface_policy["surface"]=json!({"events":surface_policy["events"]});
        let dropout=(0..5).find(|visit|appearance_view_count(&encoded["sha256"],*visit,4).unwrap()==0).unwrap();
        let single=(0..5).find(|visit|appearance_view_count(&encoded["sha256"],*visit,4).unwrap()==1).unwrap();
        for window in [single,dropout]{
            let selected=json!({"schema":"asterion.original-spatial-patch-auto/1","window":window,"kind":"surface-reference"});
            let actual=geometry_corpus_views(&decoded,&selected,&surface_policy,&mut b,&cancel)?;
            let teacher=crate::owned_spatial_corpus_surface::prepare(&decoded,&selected,&surface_policy["surface"],&mut b,&cancel)?;
            assert_eq!(actual["fields"]["targets"],teacher["fields"]["targets"]);
            assert_eq!(actual["source"]["patch"],teacher["source"]["patch"]);
            assert_eq!(actual["source"]["originalSha256"],encoded["sha256"]);
            assert!(actual["fields"].get("depth_images").is_none());
            assert_eq!(actual["source"]["appearanceSurfaceTarget"]["explicitReferenceDropout"],window==dropout);
            let visible=actual["fields"]["reference_valid"]["values"].as_array().unwrap().iter().any(|v|v==1.);
            assert_eq!(visible,window==single);
            if window==dropout{assert_eq!(actual["source"]["observations"],json!([]));}
            // The versioned text curriculum uses the exact same native
            // target with more informative instruction, even with no images.
            let mut v7=selected.clone();v7["sourceBriefCurriculum"]=json!("actual-authored-and-measured-surface-brief/7");
            let mut p7=surface_policy.clone();p7["events"]["briefCapacity"]=json!(128);p7["surface"]["events"]["briefCapacity"]=json!(128);
            let lesson=geometry_corpus_views(&decoded,&v7,&p7,&mut b,&cancel)?;
            assert_eq!(lesson["fields"]["targets"],actual["fields"]["targets"]);
            assert_eq!(lesson["fields"]["reference_valid"],actual["fields"]["reference_valid"]);
            let brief=&lesson["source"]["appearanceSurfaceTarget"]["sourceBrief"];
            assert_eq!(brief["actualTargetDerived"],true);assert_eq!(brief["inferredObjectIdentity"],false);
            assert!(brief["instruction"].as_str().unwrap().contains("surface section"));
        }
        Ok(())
    }
}
