//! Bounded view-local projection of actual posed E04 geometry for a K04 call.
//! The Art Style, not this transport, constructs contour/occlusion intervals.
use super::*;

pub(super) fn observe(native:&Value, settings:&Value, request:&Value, frame:&NativeRendered,
                      budget:&mut crate::owned_inference::Budget, cancel:&AtomicBool)->Result<Value>{
    let limits=request.as_object().filter(|v|v.len()==3).ok_or("E_TYPE: exact spatial style projection grant")?;
    let positive=|name:&str|->Result<usize>{Ok(usize::try_from(limits.get(name).and_then(Value::as_u64)
        .filter(|n|*n>0).ok_or("E_TYPE: positive spatial style projection bound")?)?)};
    let (max_instances,max_vertices,max_faces)=(positive("maximumInstances")?,positive("maximumVertices")?,
        positive("maximumTriangles")?);
    let extent=frame.evaluated.as_ref();
    let rendered=&frame.rendered;
    if frame.view.legacy||frame.view.mode!=NativeMode::Surface||rendered.faces.is_empty()||rendered.faces.len()>max_instances{
        return Err("E_SCOPE: K04 needs a bounded actual native surface view".into());
    }
    let clock=crate::scene_camera_dolly::exact_time(&settings["cameraSourceTime"])?;
    if clock[0]as f64/clock[1]as f64!=frame.view.time{return Err("E_CLOCK: K04 actual rendered source time".into());}
    let frame_name=native["frame"].as_str().filter(|s|!s.is_empty()&&s.len()<=1024).ok_or("E_SCOPE: native metric style projection frame")?;
    let units=native["lengthUnit"].as_str().or_else(||native["units"].as_str())
        .filter(|v|*v=="m").ok_or("E_UNIT: native style projection must preserve the admitted metric scene")?;
    let parts=native["parts"].as_array().or_else(||native["components"].as_array())
        .ok_or("E_SCOPE: actual authored spatial components for style projection")?;
    let mut vertices=0usize;let mut faces=0usize;
    for &(_,index) in &rendered.faces {
        budget.charge(32,cancel)?;
        let draw=extent.instances.get(index).ok_or("E_INTEGRITY: native style draw index")?;
        vertices=vertices.checked_add(draw.geometry.positions.len()).filter(|n|*n<=max_vertices)
            .ok_or("E_RESOURCE_EXHAUSTED: K04 actual posed vertex roster")?;
        faces=faces.checked_add(draw.geometry.triangles.len()).filter(|n|*n<=max_faces)
            .ok_or("E_RESOURCE_EXHAUSTED: K04 actual posed triangle roster")?;
    }
    budget.reserve((vertices as u64).checked_mul(512).and_then(|n|n.checked_add((faces as u64).checked_mul(6144)?))
        .and_then(|n|n.checked_add((rendered.faces.len()as u64).checked_mul(4096)?))
        .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: K04 posed native projection allocation")?)?;
    let camera=Camera::configured(extent.bounds,rendered.width,rendered.height,&frame.view)?;
    let mut posed=Vec::new();posed.try_reserve_exact(rendered.faces.len())?;
    for &(first,index) in &rendered.faces{
        budget.charge(128,cancel)?;
        let draw=&extent.instances[index];
        let source=parts.get(draw.mesh).ok_or("E_SCOPE: K04 requires actual native authored component identity")?;
        let source_identity=source["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=1024)
            .ok_or("E_SCOPE: K04 native component name")?;
        let source_role=source["role"].as_str().filter(|s|!s.is_empty()).unwrap_or(source_identity);
        let semantics=source["faceSemantics"].as_array();
        let labels=source["faceLabels"].as_array();
        let geometry=&draw.geometry;
        let mut world=Vec::new();world.try_reserve_exact(geometry.positions.len())?;
        for vertex in &geometry.positions{
            budget.charge(48,cancel)?;
            let result=position(draw.world,*vertex);
            if result.iter().any(|value|!value.is_finite()){return Err("E_NUMERIC: posed K04 native surface vertex".into());}
            world.push(result);
        }
        let w=draw.world;
        let mirrored=dot([w[0][0],w[0][1],w[0][2]],cross([w[1][0],w[1][1],w[1][2]],[w[2][0],w[2][1],w[2][2]]))<0.;
        let mut classes=Vec::new();classes.try_reserve_exact(geometry.triangles.len())?;
        for (face,&indices) in geometry.triangles.iter().enumerate(){
            budget.charge(640,cancel)?;
            let material_id=draw.face_material(face);
            let material=extent.materials.get(material_id).ok_or("E_BINDING: actual K04 face material")?;
            // Geometric hidden-surface contours do not decide alpha-mask,
            // transparent or RGB-transmissive coverage. They require a
            // separate K04 alpha-aware policy, not an invented opaque face.
            if material.mask.is_some()||material.blend||material.ray_transmission.is_some()||material.volume_absorption.is_some(){
                return Err("E_SCOPE: spatial K04 projection requires supported camera-opaque boundaries".into());
            }
            let mut corners=[[0.;3];3];
            for i in 0..3{corners[i]=*world.get(indices[i]as usize).ok_or("E_INTEGRITY: K04 actual source index")?;}
            // Match the source raster's projected-vertex admission before
            // near/far clipping (a corner behind the eye does not contribute).
            let camera_opaque=if let [Some(a),Some(b),Some(c)]=corners.map(|world|camera.project(world,[0.;3])){
                camera.clipped([a,b,c])?.iter().any(|(screen,_)|{
                    let area=edge(screen[0].xy,screen[1].xy,screen[2].xy);
                    area.is_finite()&&area.abs()>=1e-6&&(material.double_sided||((area>0.)^mirrored))
                })
            }else{false};
            let declared=semantics.and_then(|rows|rows.get(face));
            let role=labels.and_then(|v|v.get(face)).and_then(Value::as_str)
                .or_else(||declared.and_then(|row|row["role"].as_str()))
                .filter(|s|!s.is_empty()).unwrap_or(source_role);
            let feature=declared.and_then(|row|row["feature"].as_str()).or_else(||source["feature"].as_str());
            if role.len()>1024||feature.is_some_and(|x|x.len()>1024){return Err("E_LIMIT: spatial style semantic names".into());}
            let material_name=native["materials"].as_array().and_then(|v|v.get(material_id))
                .and_then(|row|row["id"].as_str()).filter(|s|!s.is_empty()).map(str::to_owned)
                .unwrap_or_else(||material_id.to_string());
            if material_name.len()>1024{return Err("E_LIMIT: K04 actual material name".into());}
            classes.push(json!({"role":role,"feature":feature,"material":material_name,
                "occludes":camera_opaque,"nativeRenderedFace":first.checked_add(u32::try_from(face)?)
                    .ok_or("E_LIMIT: exact posed style face identity")?}));
        }
        let identity=format!("{}:{}:{}",source_identity,draw.node,draw.primitive);
        posed.push(json!({"id":identity,"sourceComponent":source_identity,"firstRenderedFace":first,
            "vertices":world,"faces":geometry.triangles,"faceSemantics":classes}));
    }
    check(cancel)?;
    Ok(json!({"schema":"asterion.native-style-projection/1","width":rendered.width,"height":rendered.height,
        "frame":frame_name,"units":units,"sourceClock":{"numerator":clock[0],"denominator":clock[1]},
        "paths":[],"regions":[],"layers":[],"parts":posed,
        "camera":{"projection":if camera.orthographic{"orthographic"}else{"perspective"},
            "origin":camera.eye,"right":camera.right,"up":camera.up,"forward":camera.forward,
            "focalPixels":camera.scale,"pixelsPerUnit":camera.scale,"near":camera.near,"far":camera.far,
            "principalPoint":[rendered.width as f64*0.5,rendered.height as f64*0.5],"frame":frame_name,"units":units}}))
}
