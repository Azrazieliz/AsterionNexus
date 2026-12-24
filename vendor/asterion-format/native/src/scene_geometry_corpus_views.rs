//! Exact mesh-derived multiview construction studies for E03. These are
//! renderings of the retained original, not independently photographed truth
//! or protected evaluation. The same geometry-event face span is supervised.
use super::*;
use crate::owned_inference::Budget;
fn count(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().ok_or("E_TYPE: signed geometry view extent")?)?)}
fn dimensions(v:&Value)->Result<(u32,u32,usize)>{
    let h=u32::try_from(count(v,"height")?)?;let w=u32::try_from(count(v,"width")?)?;
    let n=count(v,"views")?;
    if h==0||w==0||n==0{return Err("E_LIMIT: positive geometry study raster and view count".into());}
    Ok((w,h,n))
}
fn tensor(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32","values":values})}
fn camera(center:V3,radius:f32,view:usize,views:usize,w:u32,h:u32,phase:u64)->Result<Value>{
    // Derived from exact mesh extent, not a purported authored camera.
    // Evenly distributed azimuths and staggered elevations, with adjacent
    // visits rotating the orbit; no fixed image resolution or fixed model.
    let az=(std::f64::consts::TAU*((view as f64/ views as f64)+(phase%4096) as f64/4096.)) as f32;
    let pitch=if views==1{0.25}else if view%2==0{0.28}else{-0.28};
    let p=add(center,mul([az.sin()*f32::cos(pitch),f32::sin(pitch),az.cos()*f32::cos(pitch)],
        radius*3.1*(h as f32/w.min(h) as f32)));
    let dist=sub(center,p);let d=dist[0].hypot(dist[1]).hypot(dist[2]);
    if !d.is_finite()||d<=radius||p.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original mesh camera extent".into());}
    Ok(json!({"camera":{"position":p,"target":center,"up":[0.,1.,0.],"projection":"perspective","verticalFovDegrees":45.,
        "near":(radius*1e-4).max(f32::MIN_POSITIVE),"far":d+radius*2.},
        "mode":"surface","background":[0,0,0,0],"loopAnimation":false}))
}

pub(crate) fn geometry_corpus_views(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let requested=selection["window"].as_u64().ok_or("E_TYPE: actual original geometry view window")?;
        let patch=crate::owned_spatial_corpus_patch::extract(decoded,selection,
            &crate::owned_spatial_corpus_events::patch_policy(&policy["events"])?,b,c)?;
        let source=&patch["source"];
        let node=usize::try_from(source["node"].as_u64().ok_or("E_TYPE: selected source node")?)?;
        let primitive=usize::try_from(source["primitive"].as_u64().ok_or("E_TYPE: selected source primitive")?)?;
        let first=usize::try_from(source["firstOriginalFace"].as_u64().ok_or("E_TYPE: selected original face")?)?;
        let past=usize::try_from(source["pastLastOriginalFace"].as_u64().ok_or("E_TYPE: selected original face end")?)?;
        let bytes=decoded["nativeBytes"].as_array().ok_or("E_EVIDENCE: exact original GLB bytes for derived study")?;
        let mut budget=RenderBudget::from_value(Some(&policy["render"]))?;
        if bytes.is_empty()||bytes.len()>budget.resource_bytes{return Err("E_LIMIT: signed model original bytes".into());}
        b.reserve(bytes.len() as u64)?;
        let mut raw=Vec::with_capacity(bytes.len());for (i,byte) in bytes.iter().enumerate(){
            if i%4096==0{b.charge(1,c)?;}raw.push(u8::try_from(byte.as_u64().ok_or("E_TYPE: original GLB octet")?)?);
        }
        let kind=selection["kind"].as_str().ok_or("E_TYPE: actual derived geometry study kind")?;
        if !matches!(kind,"reference"|"depth"|"both"){return Err("E_TYPE: geometry study role".into());}
        let (rw,rh,reference_count)=dimensions(&policy["reference"])?;
        let (dw,dh,depth_count)=dimensions(&policy["depth"])?;
        let rn=if kind=="depth"{0}else{reference_count};
        let dn=if kind=="reference"{0}else{depth_count};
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
        let inst=asset.asset.instances.iter().find(|i|i.node==node&&i.primitive==primitive).ok_or("E_INTEGRITY: actual selected rendered original primitive")?;
        let triangles=&inst.geometry.triangles;
        if first>=past||past>triangles.len(){return Err("E_INTEGRITY: exact original face span is not the renderer's triangle span".into());}
        let mut lo=[f32::INFINITY;3];let mut hi=[f32::NEG_INFINITY;3];
        for triangle in &triangles[first..past]{
            b.charge(12,c)?;
            for vertex in triangle{let v=position(inst.world,inst.geometry.positions[*vertex as usize]);for k in 0..3{lo[k]=lo[k].min(v[k]);hi[k]=hi[k].max(v[k]);}}
        }
        let ext=sub(hi,lo);let center=add(lo,mul(ext,0.5));let radius=ext[0].hypot(ext[1]).hypot(ext[2])*0.5;
        if !radius.is_finite()||radius<=0.{return Err("E_NUMERIC: actual selected geometry study extent".into());}
        let mut refs=vec![0f32;ref_size];let mut ref_valid=vec![0f32;rn];
        let mut depths=vec![0f32;depth_size];let mut depth_valid=vec![0f32;dn];
        let mut observations=Vec::new();
        // Keep source-derived study cameras in the same source partition.
        // Never reclassify these views into independent sealed evidence.
        for mode in ["reference","depth"]{
            let (w,h,views)=if mode=="reference"{(rw,rh,rn)}else{(dw,dh,dn)};
            let pixels=w as usize*h as usize;
            for k in 0..views{
                b.charge(1,c)?;
                let settings=camera(center,radius,k,views,w,h,requested)?;
                let view=NativeView::from_value(&settings)?;
                let mut render_budget=budget.clone();
                render_budget.decoded_bytes=render_budget.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
                render_budget.fragment_work=render_budget.fragment_work.min(b.max_work.saturating_sub(b.work));
                let mut work=0;
                let frame=asset.render_observed(w,h,&view,&render_budget,c,512,&mut work);
                b.charge(work,c)?;let frame=frame?;
                let baseline=b.live_bytes;
                b.reserve(frame.resident_bytes()?)?;
                let found=(0..frame.rendered_surface_count()).find_map(|i|{
                    let (base,_,_,prim)=frame.rendered_surface_primitive(i)?;
                    let (_,num,n,_)=frame.rendered_surface(i)?;
                    if n==node&&prim==primitive{Some((base,num))}else{None}
                }).ok_or("E_INTEGRITY: rendered study selected original instance absent")?;
                if found.1<past{return Err("E_INTEGRITY: actual rendered face source identity".into());}
                let start=found.0.checked_add(u32::try_from(first)?).ok_or("E_LIMIT: actual rendered face ordinal")?;
                let end=found.0.checked_add(u32::try_from(past)?).ok_or("E_LIMIT: actual rendered face ordinal")?;
                let active=|i:usize|frame.face_ids()[i]>=start&&frame.face_ids()[i]<end&&frame.depth()[i].is_finite()&&frame.depth()[i]>0.;
                b.charge(pixels as u64*24,c)?;
                let mut visible=0usize;let mut max_depth=0f32;
                for i in 0..pixels{if active(i){visible+=1;max_depth=max_depth.max(frame.depth()[i]);}}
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
                observations.push(json!({"role":mode,"window":requested,"view":k,"camera":settings["camera"],"visibleOriginalFacePixels":visible,
                    "width":w,"height":h,"normalizationDepth":max_depth,"actualOriginalGlb":asset.source,
                    "derivedFromOriginal":true,"physicalMeasurement":false,"heldout":false,"freeSpaceNotClaimed":true}));
                drop(frame);b.live_bytes=baseline;
            }
        }
        if rn>0&&ref_valid.iter().all(|v|*v==0.)||dn>0&&depth_valid.iter().all(|v|*v==0.){return Err("E_EVIDENCE: selected geometry span has no visible source-derived study support".into());}
        let mut fields=json!({});
        if rn>0{fields["reference_images"]=tensor(&[1,rn,channels,rh as usize,rw as usize],refs);fields["reference_valid"]=tensor(&[1,rn],ref_valid);}
        if dn>0{fields["depth_images"]=tensor(&[1,dn,6,dh as usize,dw as usize],depths);fields["depth_valid"]=tensor(&[1,dn],depth_valid);}
        Ok(json!({"fields":fields,
            "source":{"schema":"asterion.e03-original-model-derived-views/1","originalSha256":asset.source,"patch":source,
            "observations":observations,"independentEvaluation":false,"physicalCalibrationClaimed":false,
            "bindAccessorMayDifferFromRenderedPose":source["frame"]=="original-accessor","sourceUnmodified":true}}))
    }).and_then(|out|{let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes)?;Ok(out)})
}

#[cfg(test)]
mod tests{
    use super::*;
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
        Ok(())
    }
}
