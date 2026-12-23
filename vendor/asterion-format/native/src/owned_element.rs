//! Actual independent element extraction over source-owned primitive incidence.
//! Generic math/collection code; semantic ownership remains acquired Knowledge.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
/// Verify the exact independently authored native plate using the native card
/// renderer with no authority to read arbitrary resources.
pub(crate) fn verify_plate(native:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    fn self_contained(node:&Value,b:&mut Budget,c:&AtomicBool,depth:u32,layer:bool)->Result<bool>{
        if depth>64{return Err("E_LIMIT: independent vector plate payload depth".into());}
        b.charge(1,c)?;
        let mut has_bitmap=false;
        match node{
            Value::Object(entries)=>for (key,child) in entries{
                if matches!(key.as_str(),"nativeRef"|"ownedAsset"|"nativeResource"|"nativeFit"|"nativeFitResource"|
                    "nativeOwner"|"resource"|"media"|"representation"|"actions"|"feature"|"target"|"registeredBitmapSource"){
                    return Err("E_EVIDENCE: vector plate has an unbound external or closure reference".into());
                }
                if key=="registeredBitmap"{
                    if !layer{return Err("E_EVIDENCE: original plate raster must be a distinct editable layer".into());}
                    // Verify even a currently hidden original. Visibility is
                    // tested separately on the actual composited plate.
                    let mut work=0;
                    let admitted=b.max_work.saturating_sub(b.work);
                    b.charge(admitted,c)?;
                    let bitmap=crate::neutral_view::registered_plate_bitmap(child,b.max_bytes.saturating_sub(b.live_bytes),
                        &mut work,admitted,c);
                    b.settle_admitted_work(admitted,work.min(admitted))?;
                    let(raw,_)=bitmap?;
                    let bytes=raw.capacity()as u64;b.reserve(bytes)?;drop(raw);b.release(bytes);
                    has_bitmap=true;
                }else if key=="layers"&&child.is_array(){
                    for element in child.as_array().ok_or("E_INVARIANT: actual native layer roster")?{
                        has_bitmap|=self_contained(element,b,c,depth+1,true)?;
                    }
                }else{
                    has_bitmap|=self_contained(child,b,c,depth+1,false)?;
                }
            },
            Value::Array(children)=>for child in children{has_bitmap|=self_contained(child,b,c,depth+1,false)?;},
            _=>(),
        }
        Ok(has_bitmap)
    }
    if native["kind"]!="native-illustration"||native["independent"]!=true||native["construction"]["method"]=="crop"||
        native.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),
            "kind"|"independent"|"title"|"width"|"height"|"extent"|"paths"|"layers"|"regions"|"background"|
            "palette"|"legend"|"frame"|"units"|"construction"|"transform"|"opacity"|"blend")))||
        !["paths","layers","regions"].iter().any(|field|native[*field].as_array().is_some_and(|rows|!rows.is_empty())){
        return Err("E_EVIDENCE: exact self-contained native element illustration required".into());
    }
    let has_bitmap=self_contained(native,b,c,0,false)?;
    let palette=&native["palette"];
    let swatches=palette.as_array().or_else(||palette["swatches"].as_array()).or_else(||palette["colors"].as_array())
        .filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: independently authored element palette")?;
    for row in swatches{
        b.charge(1,c)?;
        let rgb=row["rgb"].as_array().is_some_and(|v|v.len()==3&&v.iter().all(|n|n.as_u64().is_some_and(|n|n<=255)));
        let hex=row["hex"].as_str().or_else(||row["color"].as_str()).is_some_and(|s|{
            let s=s.trim_start_matches('#');s.len()==6&&s.as_bytes().iter().all(u8::is_ascii_hexdigit)
        });
        if !(if row.get("rgb").is_some(){rgb}else{hex}){
            return Err("E_TYPE: retained element palette color".into());
        }
    }
    let legend=&native["legend"];
    if legend["text"].as_str().is_none_or(|s|s.trim().is_empty()){
        let entries=legend.as_array().or_else(||legend["entries"].as_array()).filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: independently authored element legend")?;
        for row in entries{
            b.charge(1,c)?;
            if row["text"].as_str().or_else(||row["description"].as_str()).is_none_or(|s|s.trim().is_empty()){
                return Err("E_TYPE: retained element legend entry".into());
            }
        }
    }
    let deny=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: isolated element vectors cannot read resources".into())};
    for vector_only in [false,true].into_iter().take(if has_bitmap{2}else{1}){
        let allowance=b.max_work.saturating_sub(b.work);
        b.charge(allowance,c)?;
        let mut work=0;
        let observed=if vector_only{
            crate::neutral_view::rasterize_illustration_vectors_only(native,c,
                b.max_bytes.saturating_sub(b.live_bytes),allowance,&mut work)
        }else{
            crate::neutral_view::rasterize_illustration_observed(native,None,&deny,c,
                b.max_bytes.saturating_sub(b.live_bytes),allowance,&mut work)
        };
        // Charge at most what was admitted, even on failure/cancellation.
        b.settle_admitted_work(allowance,work.min(allowance))?;
        let (image,peak)=observed?;
        b.reserve(peak)?;
        let mut visible=false;
        for block in image.as_raw().chunks(4096){
            b.charge(block.len() as u64,c)?;
            if block.chunks_exact(4).any(|p|p[3]!=0){visible=true;break;}
        }
        drop(image);b.release(peak);
        if !visible{return Err("E_EVIDENCE: independent element illustration has no visible original drawing apart from bitmap backing".into());}
    }
    let bytes=crate::native_program::value_bytes(native,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(bytes,c)?;b.reserve(bytes)?;
    Ok(native.clone())
}

/// Exact visible contribution of a registered independent editable path.
fn composed_registration_image(plate:&Value,b:&mut Budget,c:&AtomicBool)->Result<(image::RgbaImage,u64)>{
    let deny=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: a registered exact drawing may not open new resources".into())};
    let allowance=b.max_work.saturating_sub(b.work);
    b.charge(allowance,c)?;
    let mut work=0;
    let observed=crate::neutral_view::rasterize_illustration_observed(plate,None,&deny,c,
        b.max_bytes.saturating_sub(b.live_bytes),allowance,&mut work);
    b.settle_admitted_work(allowance,work.min(allowance))?;
    let (image,peak)=observed?;
    // The full-image allocation, not the renderer's released scratch, is
    // retained across links. The admitted rasterizer checks its own peak.
    let bytes=u64::try_from(image.as_raw().capacity())?;
    if bytes>peak{return Err("E_LIMIT: actual composed registration raster accounting".into());}
    b.reserve(bytes)?;
    Ok((image,bytes))
}
fn verify_composed_registration(plate:&Value,baseline:&image::RgbaImage,pointer:&str,point:[f64;2],
    scope:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(512,c)?;
    let source=scope["sourceSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|n|
        n.is_ascii_digit()||matches!(n,b'a'..=b'f'))).ok_or("E_EVIDENCE: exact original registered appearance digest")?;
    let raw=rows(&scope["pixel"])?;
    if raw.len()!=2{return Err("E_TYPE: exact registered appearance pixel coordinate arity".into());}
    let x=u32::try_from(raw[0].as_u64().ok_or("E_TYPE: original registered pixel x")?)?;
    let y=u32::try_from(raw[1].as_u64().ok_or("E_TYPE: original registered pixel y")?)?;
    let radius=u32::try_from(scope["radius"].as_u64().ok_or("E_TYPE: signed original registration radius")?)?;
    let maximum=scope["maximumAnchorDistancePixels"].as_f64().filter(|v|v.is_finite()&&*v>=0.)
        .ok_or("E_TYPE: signed distance from registered path point to appearance witness")?;
    let distance=(point[0]-(f64::from(x)+0.5)).hypot(point[1]-(f64::from(y)+0.5));
    let (Some(left),Some(top),Some(right),Some(bottom))=(x.checked_sub(radius),y.checked_sub(radius),
        x.checked_add(radius).filter(|v|*v<baseline.width()),y.checked_add(radius).filter(|v|*v<baseline.height()))else{
        return Err("E_EVIDENCE: actual enrolled appearance footprint escapes the composed plate".into());
    };
    if distance>maximum{return Err("E_EVIDENCE: enrolled appearance footprint does not correspond to the registered path point".into());}
    let rgba=rows(&scope["rgba"])?;
    if rgba.len()!=4{return Err("E_TYPE: exact original registered RGBA".into());}
    let mut color=[0u8;4];for (i,value) in rgba.iter().enumerate(){
        color[i]=u8::try_from(value.as_u64().ok_or("E_TYPE: actual original registered byte color")?)?;
    }
    if color[3]!=255{return Err("E_EVIDENCE: independent registered appearance witness must be opaque".into());}
    b.with_live_scope(|b|{
        let bytes=crate::native_program::value_bytes(plate,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(bytes,c)?;b.reserve(bytes.checked_add(1024).ok_or("E_LIMIT: exact registered path ablation")?)?;
        let mut removed=plate.clone();
        let suppressed=removed.pointer_mut(pointer).and_then(Value::as_object_mut)
            .ok_or("E_BINDING: actual editable path to suppress in the original composed registration")?;
        suppressed.insert("visible".into(),Value::Bool(false));
        let (counterfactual,_)=composed_registration_image(&removed,b,c)?;
        if counterfactual.dimensions()!=baseline.dimensions(){return Err("E_INTEGRITY: registered path ablation changed base canvas".into());}
        let mut pixels=0u64;
        for row in top..=bottom{
            b.charge(u64::from(right-left+1).checked_mul(64).ok_or("E_LIMIT: actual appearance footprint work")?,c)?;
            for col in left..=right{
                if baseline.get_pixel(col,row).0!=color||counterfactual.get_pixel(col,row).0==color{
                    return Err("E_EVIDENCE: selected editable path has no independently distinguishable composed appearance at its enrolled landmark".into());
                }
                pixels+=1;
            }
        }
        Ok(json!({"state":"observed-exact-composed-registered-path-contribution","sourceSha256":source,"pixel":[x,y],
            "radius":radius,"rgba":color,"checkedOpaquePixels":pixels,"pathSuppressionChangedEveryEnrolledPixel":true,
            "originalDrawingModified":false}))
    })
}

/// Check signed equipment feature claims against actual plate path incidence
/// and exact selected rest-mesh coordinates. No semantics are inferred from
/// palette colour or geometry alone.
pub(crate) fn observe_plate_links(mesh:&Value,plate:&Value,request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    fn vector<const N:usize>(value:&Value)->Result<[f64;N]>{
        let row=rows(value)?;
        if row.len()!=N{return Err("E_TYPE: equipment registration coordinate arity".into());}
        let mut result=[0.;N];for (i,v) in row.iter().enumerate(){
            result[i]=v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: finite equipment registration coordinate")?;
        }Ok(result)
    }
    fn visible(value:&Value)->Result<()>{
        if value["included"]==false||value["visible"]==false||
            value.get("opacity").is_some_and(|v|v.as_f64().is_none_or(|v|!v.is_finite()||v<=0.||v>1.)){
            return Err("E_EVIDENCE: original registration does not address a visible authored plate path".into());
        }
        Ok(())
    }
    fn transform(value:&Value,p:[f64;2])->Result<[f64;2]>{
        let Some(t)=value.get("transform") else{return Ok(p);};
        // These are the six actual layer affine coefficients of paint_layer;
        // use their admitted f32 values, not the pre-conversion source JSON.
        let [a,b,d,e,x,y]=vector::<6>(t)?.map(|v|f64::from(v as f32));
        let next=[a*p[0]+d*p[1]+x,b*p[0]+e*p[1]+y];
        if next.iter().any(|v|!v.is_finite())||a*e==b*d{
            return Err("E_EVIDENCE: non-singular calibrated plate layer transform required".into());
        }
        Ok(next)
    }
    fn authored_point(path:&Value, link:&Value,b:&mut Budget,c:&AtomicBool)->Result<([f64;2],usize)>{
        if let Some(commands)=path.get("commands"){
            let commands=rows(commands)?;
            let target=index(&link["pointIndex"],commands.len())?;
            let parameter=link.get("curveParameter").map(|v|v.as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.)
                .ok_or("E_EVIDENCE: the original path parameter lies outside its curve")).transpose()?;
            let mut last=None; let mut start=None;
            for (i,cmd) in commands.iter().enumerate().take(target+1){
                b.charge(12,c)?;
                let movement=cmd["op"].as_str().ok_or("E_TYPE: registered curve command")?;
                if matches!(movement,"close"|"Z"){
                    if i==target{return Err("E_EVIDENCE: use an explicitly authored path endpoint for closure".into());}
                    last=start;continue;
                }
                let p=vector::<2>(&cmd["point"])?;
                let p=p.map(|v|f64::from(v as f32));
                if matches!(movement,"move"|"M"){start=Some(p);}
                if i==target{
                    let Some(t)=parameter else{return Ok((p,target));};
                    let source=last.ok_or("E_EVIDENCE: native curve has no preceding authored point")?;
                    let mix=|a:[f64;2],b:[f64;2]|std::array::from_fn(|k|(1.-t)*a[k]+t*b[k]);
                    let control=|name:&str| -> Result<[f64;2]>{
                        Ok(vector::<2>(&cmd[name])?.map(|v|f64::from(v as f32)))
                    };
                    let p=match movement{
                        "line"|"L"=>mix(source,p),
                        "quadratic"|"Q"=>{let e=control("control")?;mix(mix(source,e),mix(e,p))},
                        "cubic"|"C"=>{let e=control("control1")?;let f=control("control2")?;
                            let a=mix(source,e);let b=mix(e,f);let d=mix(f,p);mix(mix(a,b),mix(b,d))},
                        _=>return Err("E_EVIDENCE: explicit curve parameter must address an actual native segment".into()),
                    };
                    return Ok((p,target));
                }
                last=Some(p);
            }
            return Err("E_EVIDENCE: original authored path command disappeared".into());
        }
        if link.get("curveParameter").is_some(){
            return Err("E_EVIDENCE: a calibrated curve parameter needs an actual editable command path".into());
        }
        let points=rows(path.get("points").unwrap_or(&path["polygon"]))?;
        let i=index(&link["pointIndex"],points.len())?;
        Ok((vector::<2>(&points[i])?.map(|v|f64::from(v as f32)),i))
    }
    let links=rows(&request["links"])?;
    if links.is_empty(){return Ok(json!([]));}
    if mesh["isolation"]["bodyGeometryIncluded"]!=false||mesh["units"]!="m"||
        !matches!(mesh["space"].as_str(),Some("world"|"rig-bind-world"))||
        mesh.get("transform").is_some_and(|t|t!=&json!([[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]])){
        return Err("E_EVIDENCE: exact common world's calibrated independent equipment rest geometry".into());
    }
    let camera=rows(&request["camera"])?;
    if camera.len()!=3{return Err("E_TYPE: 3-by-4 independently calibrated equipment plate camera".into());}
    let [a,d,n]=[vector::<4>(&camera[0])?,vector::<4>(&camera[1])?,vector::<4>(&camera[2])?];
    let det=|i:usize,j:usize,k:usize|a[i]*(d[j]*n[k]-d[k]*n[j])-a[j]*(d[i]*n[k]-d[k]*n[i])+a[k]*(d[i]*n[j]-d[j]*n[i]);
    let rank=[det(0,1,2),det(0,1,3),det(0,2,3),det(1,2,3)];
    if !rank.iter().all(|v|v.is_finite())||!rank.iter().any(|v|*v!=0.){
        return Err("E_EVIDENCE: degenerate equipment camera calibration".into());
    }
    let epsilon=request["maximumPixelError"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=0.5)
        .ok_or("E_EVIDENCE: point-registration requires its signed subpixel tolerance")?;
    let vertices=rows(&mesh["vertices"])?;let faces=rows(&mesh["faces"])?;
    let swatches=plate["palette"].as_array().or_else(||plate["palette"]["swatches"].as_array())
        .or_else(||plate["palette"]["colors"].as_array()).ok_or("E_EVIDENCE: actual landmark colour palette")?;
    let height=plate["height"].as_u64().or_else(||plate["extent"][1].as_u64()).ok_or("E_TYPE: registered plate height")?;
    let width=plate["width"].as_u64().or_else(||plate["extent"][0].as_u64()).ok_or("E_TYPE: registered plate width")?;
    let bytes=u64::try_from(links.len())?.checked_mul(4096).ok_or("E_LIMIT: retained equipment correspondence rows")?;
    b.reserve(bytes)?;
    let mut identities=BTreeSet::new();let mut triangles=BTreeSet::new();let mut swatch_ids=BTreeSet::new();
    let mut observed=Vec::new();observed.try_reserve_exact(links.len())?;
    let require_appearance=request["requireComposedFootprints"]==true;
    let mut baseline=None;
    for link in links{
        b.charge(96,c)?;
        let name=link["name"].as_str().filter(|s|!s.trim().is_empty()&&s.len()<=256).ok_or("E_TYPE: independent measured feature name")?;
        let triangle=index(&link["triangle"],faces.len())?;
        let mut ancestor=[plate;33];
        let mut depth=1usize;
        let mut scope=plate;
        let mut pointer=String::new();
        visible(scope)?;
        if let Some(route)=link.get("layerIndices"){
            for part in rows(route)?{
                b.charge(12,c)?;
                if depth>=ancestor.len(){return Err("E_LIMIT: calibrated plate layer ancestry".into());}
                let children=rows(&scope["layers"])?;let i=index(part,children.len())?;
                scope=&children[i];visible(scope)?;ancestor[depth]=scope;depth+=1;
                use std::fmt::Write;write!(&mut pointer,"/layers/{i}")?;
            }
        }
        let paths=rows(&scope["paths"])?;
        let path_index=index(&link["pathIndex"],paths.len())?;
        use std::fmt::Write;write!(&mut pointer,"/paths/{path_index}")?;
        let palette_index=index(&link["paletteIndex"],swatches.len())?;
        let swatch=swatches[palette_index]["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: exact source swatch identity")?;
        if !identities.insert(name)||!triangles.insert(triangle)||!swatch_ids.insert(swatch){
            return Err("E_AMBIGUOUS: equipment feature lacks distinct exact face and palette observations".into());
        }
        let mut count=0;
        for row in swatches{b.charge(1,c)?;if row["id"]==swatch{count+=1;}}
        if count!=1{return Err("E_AMBIGUOUS: equipment plate repeats a measured source swatch".into());}
        let path=&paths[path_index];
        let path_id=path["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: actual editable element path identity")?;
        visible(path)?;
        let (mut p,point_index)=authored_point(path,link,b,c)?;
        // Vector element drawing itself uses identity; the enclosing actual
        // group transforms are applied inside-out, as in paint_layer.
        if path.get("transform").is_some(){return Err("E_EVIDENCE: retained path-local transform is not rendered by the native plate".into());}
        for layer in ancestor[..depth].iter().rev(){b.charge(6,c)?;p=transform(layer,p)?;}
        if p[0]<0.||p[1]<0.||p[0]>=width as f64||p[1]>=height as f64{return Err("E_EVIDENCE: measured original element point outside plate".into());}
        let weights=vector::<3>(&link["barycentric"])?;
        if weights.iter().any(|v|*v<0.||*v>1.)||((weights[0]+weights[1]+weights[2])-1.).abs()>1e-12{
            return Err("E_EVIDENCE: finite source triangle barycentric location".into());
        }
        let ids=rows(&faces[triangle])?;
        if ids.len()!=3{return Err("E_TYPE: exact measured source triangle incidence".into());}
        let mut world=[0.,0.,0.,1.];
        for i in 0..3{let v=vector::<3>(&vertices[index(&ids[i],vertices.len())?])?;
            for k in 0..3{world[k]+=weights[i]*v[k];}}
        let dot=|row:[f64;4]|(0..4).map(|k|row[k]*world[k]).sum::<f64>();
        let z=dot(n);let q=[dot(a)/z,dot(d)/z];
        let error=(q[0]-p[0]).hypot(q[1]-p[1]);
        if !z.is_finite()||z<=0.||!error.is_finite()||error>epsilon{
            return Err("E_EVIDENCE: actual rest-mesh anchor does not project to the measured editable plate point".into());
        }
        let mut result=json!({"name":name,"triangle":triangle,"barycentric":weights,"worldPosition":[world[0],world[1],world[2]],
            "path":pointer,"pathId":path_id,"pointIndex":point_index,"point":p,"swatch":swatch,
            "curveParameter":link.get("curveParameter"),
            "projectedPixel":q,"errorPixels":error,"maximumErrorPixels":epsilon});
        if let Some(scope)=link.get("composedFootprint"){
            if baseline.is_none(){baseline=Some(composed_registration_image(plate,b,c)?);}
            let (full,_)=baseline.as_ref().ok_or("E_INTEGRITY: full independent drawing reproduction")?;
            result["composedFootprint"]=verify_composed_registration(plate,full,&pointer,p,scope,b,c)?;
        }else if require_appearance{
            return Err("E_EVIDENCE: enrolled exact composed footprint required for every measured path link".into());
        }
        observed.push(result);
    }
    if let Some((image,bytes))=baseline{drop(image);b.release(bytes);}
    Ok(Value::Array(observed))
}

fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual independent element incidence".into())}
fn index(v:&Value,n:usize)->Result<usize>{let i=usize::try_from(v.as_u64().ok_or("E_TYPE: exact element index")?)?;if i<n{Ok(i)}else{Err("E_RANGE: actual element incidence".into())}}
fn owned(v:&Value,owner:&str)->Result<bool>{let row=rows(v)?;let mut unique=BTreeSet::new();for id in row{let id=id.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual semantic element owner")?;
    if !unique.insert(id){return Err("E_TYPE: repeated semantic primitive owner".into());}}
    if unique.contains(owner)&&unique.len()!=1{return Err("E_UNIDENTIFIED: shared primitive needs actual independent decomposition".into());}Ok(unique.contains(owner))}
fn annotations(v:&Value,count:usize,owner:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{let rows=rows(v)?;if rows.len()!=count{return Err("E_EVIDENCE: every actual primitive needs acquired ownership incidence".into());}
    let mut selected=Vec::new();for(i,row)in rows.iter().enumerate(){b.charge(row.as_array().map(Vec::len).unwrap_or(1)as u64+1,c)?;if owned(row,owner)?{selected.push(i);}}Ok(selected)}
fn attributes(native:&Value,names:&[&str])->Value{let mut result=serde_json::Map::new();for &name in names{if let Some(value)=native.get(name){result.insert(name.into(),value.clone());}}Value::Object(result)}
// Only the influencing joints and their true ancestors are scaffolding for
// the isolated element. Keep their rest/inverse-bind payloads verbatim and
// reindex actual positive skinning influences, never infer a body mesh.
fn isolate_skin(native:&Value,out:&mut Value,used:&[usize],vertices:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let authored=native.get("joints").map(rows).transpose()?;
    let skeleton=native.get("skeleton").map(rows).transpose()?;
    let modern=native.get("joint_indices").map(rows).transpose()?;
    let weights=native.get("weights").map(rows).transpose()?;
    let joint_records=authored.and_then(|rows|rows.first()).is_some_and(Value::is_object);
    if let Some(authored)=authored{
        b.charge(authored.len() as u64,c)?;
        if authored.iter().any(|row|row.is_object()!=joint_records){return Err("E_TYPE: mixed actual joint records and palette rows".into());}
    }
    let records=if joint_records{authored}else{skeleton};
    let alias=if joint_records{None}else{authored};
    if joint_records&&skeleton.is_some(){
        b.charge(crate::native_program::value_bytes(&native["skeleton"],b.max_bytes,0)?,c)?;
        if skeleton!=records{return Err("E_CONFLICT: actual native joint record authorities".into());}
    }
    if let (Some(a),Some(m))=(alias,modern){
        b.charge(crate::native_program::value_bytes(&native["joint_indices"],b.max_bytes,0)?,c)?;
        if a!=m{return Err("E_CONFLICT: actual native per-vertex palette aliases".into());}
    }
    let Some(refs)=modern.or(alias).filter(|v|!v.is_empty()) else{
        if weights.is_some_and(|v|!v.is_empty()){return Err("E_TYPE: actual independent skin weights lack joint identities".into());}
        // Absent skin, not empty matrices falsely advertising a skin.
        return Ok(Vec::new());
    };
    if native["space"]=="world"&&native["deformation"]=="final"{return Err("E_CONFLICT: already deformed equipment has unapplied skin influences".into());}
    let records=records.filter(|v|!v.is_empty()).ok_or("E_TYPE: actual native rig records")?;
    let weights=weights.ok_or("E_TYPE: actual native skin weights")?;
    if refs.len()!=vertices||weights.len()!=vertices{return Err("E_SHAPE: complete isolated native skin rows".into());}
    let mut names=BTreeMap::new();
    for(i,row)in records.iter().enumerate(){
        b.charge(32,c)?;
        let row=row.as_object().ok_or("E_TYPE: actual native joint record")?;
        if let Some(name)=row.get("id").filter(|v|!v.is_null()){
            let name=name.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual native joint ID")?;
            if names.insert(name,i).is_some(){return Err("E_CONFLICT: repeated native joint ID".into());}
        }
    }
    let matrices=native.get("inverse_bind_matrices").map(rows).transpose()?;
    if joint_records&&matrices.is_none(){return Err("E_INCOMPLETE: actual native inverse bind matrices".into());}
    if let Some(matrices)=matrices{
        if matrices.len()!=records.len()||!matches!(native["matrixConvention"].as_str(),Some("row-major"|"column-major")){
            return Err("E_SHAPE: aligned native inverse binds and explicit matrix convention".into());
        }
        for matrix in matrices{
            b.charge(16,c)?;
            if rows(matrix)?.len()!=4{return Err("E_SHAPE: actual native 4-by-4 inverse bind".into());}
            for row in rows(matrix)?{
                if rows(row)?.len()!=4||rows(row)?.iter().any(|v|v.as_f64().is_none_or(|v|!v.is_finite()||v.abs()>f32::MAX as f64)){
                    return Err("E_TYPE: representable finite inverse bind entries".into());
                }
            }
        }
    }
    let parent=|i:usize|->Result<Option<usize>>{
        let Some(p)=records[i].get("parent").filter(|p|!p.is_null()) else{return Ok(None);};
        if let Some(name)=p.as_str(){
            return names.get(name).copied().map(Some).ok_or_else(||"E_SCOPE: actual native parent identity".into());
        }
        index(p,records.len()).map(Some)
    };
    let mut positive=BTreeSet::<usize>::new();let mut selected=Vec::new();
    selected.try_reserve_exact(used.len())?;
    for &vertex in used{
        let ids=rows(&refs[vertex])?;let measures=rows(&weights[vertex])?;
        if ids.is_empty()||ids.len()!=measures.len(){return Err("E_SHAPE: paired actual native skin influences".into());}
        let mut sum=0.;let mut row=Vec::new();
        for (reference,weight)in ids.iter().zip(measures){
            b.charge(16,c)?;let joint=index(reference,records.len())?;
            let w=weight.as_f64().filter(|w|w.is_finite()&&(0. ..=1.).contains(w)).ok_or("E_TYPE: actual nonnegative skin weight")?;
            sum+=w;if w>0.{positive.insert(joint);row.push((joint,weight));}
        }
        if !sum.is_finite()||(sum-1.).abs()>1e-6{return Err("E_PREDICATE: actual isolated skin weights do not form a partition".into());}
        selected.push(row);
    }
    let mut closure=BTreeSet::<usize>::new();
    for joint in positive{
        let mut path=BTreeSet::<usize>::new();let mut current=Some(joint);
        while let Some(i)=current{
            b.charge(16,c)?;
            if closure.contains(&i){break;}
            if !path.insert(i){return Err("E_TOPOLOGY: cyclic native skeleton ancestry".into());}
            current=parent(i)?;
        }
        closure.extend(path);
    }
    let source=closure.into_iter().collect::<Vec<_>>();
    let map=source.iter().enumerate().map(|(i,j)|(*j,i)).collect::<BTreeMap<_,_>>();
    let mut bones=Vec::new();bones.try_reserve_exact(source.len())?;
    for &joint in &source{
        let value=&records[joint];
        b.charge(crate::native_program::value_bytes(value,b.max_bytes,0)?,c)?;
        let mut retained=value.clone();
        let p=parent(joint)?.map(|p|map.get(&p).copied().ok_or("E_INVARIANT: actual retained parent")).transpose()?;
        retained["parent"]=json!(p);bones.push(retained);
    }
    let mut weights=Vec::new();let mut indices=Vec::new();
    for row in selected{
        let mut refs=Vec::new();let mut measures=Vec::new();
        for (joint,weight)in row{
            b.charge(16,c)?;refs.push(*map.get(&joint).ok_or("E_INVARIANT: positive native joint remap")?);
            measures.push(weight);
        }
        indices.push(refs);weights.push(measures);
    }
    if modern.is_some(){out["joint_indices"]=json!(&indices);}
    if alias.is_some(){out["joints"]=json!(&indices);}
    if skeleton.is_some(){out["skeleton"]=json!(&bones);}
    if joint_records{out["joints"]=Value::Array(bones);}
    if let Some(matrices)=matrices{b.charge(source.len() as u64*16,c)?;out["inverse_bind_matrices"]=json!(source.iter().map(|i|&matrices[*i]).collect::<Vec<_>>());}
    out["weights"]=json!(weights);
    Ok(source)
}

// These native K01 lanes are one source map, not independent annotations.
// Legacy element payloads without the explicit denominator keep their
// existing contract. A new measured map must be complete before projection.
fn measured_element_source_authority(native:&Value,vertices:usize,faces:&[Value],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let denominator=native.get("sourceVertexAuthorityDenominator");
    let authority=native.get("sourceFaceAuthority");
    if denominator.is_none()&&authority.is_none(){return Ok(false);}
    let n=denominator.and_then(Value::as_u64).filter(|n|(1..=1<<20).contains(n))
        .ok_or("E_BINDING: bounded exact measured element source-weight denominator")?;
    let weights=rows(&native["sourceVertexWeights"])?;
    let source_faces=rows(&native["sourceFaces"])?;
    let authority=rows(authority.ok_or("E_BINDING: complete measured element face authority")?)?;
    if weights.len()!=vertices||source_faces.len()!=faces.len()||authority.len()!=faces.len(){
        return Err("E_BINDING: complete measured element source incidence".into());
    }
    for weight in weights{
        b.charge(32,c)?;
        let entries=rows(weight)?;
        if !(1..=3).contains(&entries.len()){return Err("E_BINDING: actual measured source vertex arity".into());}
        let mut last=None;let mut sum=0u64;
        for entry in entries{
            b.charge(16,c)?;
            let tuple=rows(entry)?;
            if tuple.len()!=2{return Err("E_BINDING: actual measured source vertex numerator pair".into());}
            let id=tuple[0].as_u64().ok_or("E_BINDING: exact measured source vertex identity")?;
            let value=tuple[1].as_u64().filter(|v|(1..=n).contains(v)).ok_or("E_BINDING: positive measured source vertex numerator")?;
            if last.is_some_and(|p|p>=id){return Err("E_BINDING: ordered distinct measured source vertices".into());}
            last=Some(id);sum=sum.checked_add(value).ok_or("E_LIMIT: actual measured source vertex weight sum")?;
        }
        if sum!=n{return Err("E_BINDING: measured source vertex coefficients do not match their retained denominator".into());}
    }
    // Recover each parent basis once from its actual stencils. Multiple
    // sibling refinements must agree on that same ordered original roster.
    let mut parent_orders=BTreeMap::<u64,[u64;3]>::new();
    for ((row,face),triangle) in authority.iter().zip(source_faces).zip(faces){
        b.charge(64,c)?;
        let parent=face.as_u64().ok_or("E_BINDING: exact measured source face index")?;
        if row["face"]!=*face{
            return Err("E_BINDING: measured element face authority differs from its original face index".into());
        }
        let fields=row.as_object().map_or(0,|v|v.len());
        let valid=match row["kind"].as_str(){
            Some("whole-face")=>fields==3&&row["region"].as_u64().is_some(),
            Some("measured-child")=>fields==4&&row["subcell"].as_u64().is_some()&&row["mixedRegionIndex"].as_u64().is_some(),
            Some("exact-whole-face-refinement")=>{
                if fields!=5||row["region"].as_u64().is_none()||
                    row["sourceBarycentricDenominator"].as_u64()!=Some(n){false}
                else if let Some(order)=measured_refinement_parent_order(row,triangle,weights,n,b,c)?{
                    if let Some(prior)=parent_orders.get(&parent){
                        if *prior!=order{return Err("E_BINDING: measured sibling refinements disagree on ordered original parent vertices".into());}
                    }else{
                        b.reserve(128)?;
                        parent_orders.insert(parent,order);
                    }
                    true
                }else{false}
            }
            _=>false,
        };
        if !valid{return Err("E_BINDING: exact measured whole, refined or child face source authority".into());}
    }
    Ok(true)
}

// The detached element can recover the parent basis from actual transported
// stencils, but has no external source-face winding table. Require one common
// ordered basis reproducing every corner and positive area in that basis.
// This does not claim a new external winding authority for a single child.
fn measured_refinement_parent_order(row:&Value,triangle:&Value,weights:&[Value],n:u64,
    b:&mut Budget,c:&AtomicBool)->Result<Option<[u64;3]>>{
    let corners=rows(&row["sourceBarycentricNumerators"])?;
    if corners.len()!=3{return Ok(None);}
    let mut declared=[[0u64;3];3];
    for (out,corner) in declared.iter_mut().zip(corners){
        b.charge(16,c)?;
        let corner=rows(corner)?;
        if corner.len()!=3{return Ok(None);}
        for (out,value) in out.iter_mut().zip(corner){
            *out=value.as_u64().filter(|v|*v<=n).ok_or("E_BINDING: exact measured source numerator")?;
        }
        if out.iter().sum::<u64>()!=n{return Ok(None);}
    }
    let [[ax,ay],[bx,by],[cx,cy]]=declared.map(|v|[i128::from(v[1]),i128::from(v[2])]);
    if (bx-ax)*(cy-ay)-(by-ay)*(cx-ax)<=0{return Ok(None);}
    let mut support=[None;3];
    let mut actual=[[0u64;3];3];
    for (out,vertex) in actual.iter_mut().zip(rows(triangle)?){
        for entry in rows(&weights[index(vertex,weights.len())?])?{
            b.charge(16,c)?;
            let tuple=rows(entry)?;
            let id=Some(tuple[0].as_u64().ok_or("E_BINDING: actual measured source vertex identity")?);
            let slot=if let Some(slot)=support.iter().position(|v|*v==id){slot}
                else if let Some(slot)=support.iter().position(Option::is_none){support[slot]=id;slot}
                else{return Ok(None);};
            out[slot]=tuple[1].as_u64().ok_or("E_BINDING: actual measured source numerator")?;
        }
    }
    let [Some(a),Some(z),Some(u)]=support else{return Ok(None);};
    let support=[a,z,u];
    for order in [[0,1,2],[0,2,1],[1,0,2],[1,2,0],[2,0,1],[2,1,0]]{
        b.charge(12,c)?;
        if actual.map(|stencil|order.map(|i|stencil[i]))==declared{return Ok(Some(order.map(|i|support[i])));}
    }
    Ok(None)
}

fn mesh(native:&Value,owner:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{let vertices=rows(&native["vertices"])?;let faces=rows(native.get("faces").or_else(||native.get("triangles")).ok_or("E_TYPE: actual independent faces")?)?;
    if let (Some(a),Some(t))=(native.get("faces"),native.get("triangles")){
        b.charge(crate::native_program::value_bytes(t,b.max_bytes,0)?,c)?;
        if a!=t{return Err("E_CONFLICT: actual face and triangle aliases".into());}
    }
    if vertices.is_empty()||faces.is_empty(){return Err("E_TYPE: actual nonempty independent geometry".into());}
    for point in vertices{b.charge(3,c)?;if rows(point)?.len()!=3||rows(point)?.iter().any(|v|v.as_f64().is_none_or(|v|!v.is_finite())){return Err("E_TYPE: actual finite native positions".into());}}
    for face in faces{b.charge(3,c)?;let face=rows(face)?;if face.len()!=3{return Err("E_TYPE: actual triangle incidence".into());}let ids=face.iter().map(|i|index(i,vertices.len())).collect::<Result<BTreeSet<_>>>()?;if ids.len()!=3{return Err("E_TOPOLOGY: degenerate actual isolated face".into());}}
    let selected=annotations(&native["faceOwnership"],faces.len(),owner,b,c)?;if selected.is_empty(){return Err("E_EMPTY: no actually owned element surface".into());}
    let mut active=BTreeSet::new();for &face in &selected{for i in rows(&faces[face])?{active.insert(index(i,vertices.len())?);}}
    let source=active.into_iter().collect::<Vec<_>>();let mapping=source.iter().enumerate().map(|(i,j)|(*j,i)).collect::<BTreeMap<_,_>>();
    let measured=measured_element_source_authority(native,vertices.len(),faces,b,c)?;
    let mut result=attributes(native,&["frame","units","material","materials","morphWeights","morph_weights","name","skin","skinConvention","matrixConvention","transform","space","deformation","uvMode","surfaceFeatureIndexSpace"]);
    if measured{
        result["sourceVertexAuthorityDenominator"]=native["sourceVertexAuthorityDenominator"].clone();
    }
    result["vertices"]=json!(source.iter().map(|i|&vertices[*i]).collect::<Vec<_>>());
    result["faces"]=json!(selected.iter().map(|i|rows(&faces[*i]).and_then(|row|row.iter().map(|v|Ok(mapping[&index(v,vertices.len())?])).collect::<Result<Vec<_>>>())).collect::<Result<Vec<_>>>()?);
    if native.get("triangles").is_some(){result["triangles"]=result["faces"].clone();}
    result["faceOwnership"]=json!(vec![vec![owner];selected.len()]);
    for name in ["normals","tangents","uv","topologyVertices","uvVertices","sourceVertexWeights"]{if let Some(value)=native.get(name){let values=rows(value)?;if !values.is_empty()&&values.len()!=vertices.len(){return Err("E_TYPE: complete isolated native attribute incidence".into());}
        result[name]=if values.is_empty(){json!([])}else{json!(source.iter().map(|i|&values[*i]).collect::<Vec<_>>())};}}
    for name in ["faceLabels","faceMaterials","sourceFaces","topologyFaces","sourceFaceAuthority"]{if let Some(value)=native.get(name){
        let values=rows(value)?;if values.len()!=faces.len(){return Err("E_TYPE: complete isolated face attribute incidence".into());}
        b.charge(selected.len()as u64,c)?;result[name]=json!(selected.iter().map(|i|&values[*i]).collect::<Vec<_>>());
    }}
    let attribute=|value:&Value,b:&mut Budget|->Result<Value>{
        let values=rows(value)?;if values.len()!=vertices.len(){return Err("E_TYPE: complete named source vertex attribute set".into());}
        b.charge(source.len()as u64,c)?;Ok(json!(source.iter().map(|i|&values[*i]).collect::<Vec<_>>()))
    };
    for name in ["uvSets","texcoords","colors"]{if let Some(sets)=native.get(name){
        if name=="colors"&&sets.is_array(){result[name]=attribute(sets,b)?;continue;}
        let mut out=serde_json::Map::new();for(key,value)in sets.as_object().ok_or("E_TYPE: actual named vertex attribute incidence")?{
            out.insert(key.clone(),attribute(value,b)?);
        }result[name]=Value::Object(out);
    }}
    for (a,b_alias) in [("morphTargets","morph_targets"),("morphWeights","morph_weights")]{
        if let (Some(a),Some(alias))=(native.get(a),native.get(b_alias)){
            b.charge(crate::native_program::value_bytes(alias,b.max_bytes,0)?,c)?;
            if a!=alias{return Err("E_CONFLICT: incompatible native morph aliases".into());}
        }
    }
    for key in ["morphTargets","morph_targets"]{
        if let Some(targets)=native.get(key){
            let mut out=Vec::new();
            for target in rows(targets)?{
                let target=target.as_object().ok_or("E_TYPE: actual isolated native morph target")?;
                let mut row=serde_json::Map::new();
                for (name,value) in target{
                    row.insert(name.clone(),if matches!(name.as_str(),"positions"|"normals"|"tangents"){
                        attribute(value,b)?
                    }else{b.charge(crate::native_program::value_bytes(value,b.max_bytes,0)?,c)?;value.clone()});
                }
                out.push(Value::Object(row));
            }
            result[key]=Value::Array(out);
        }
    }
    let source_joints=isolate_skin(native,&mut result,&source,vertices.len(),b,c)?;
    // No original scene/mesh/document or byte-resource reference is copied.
    Ok((result,json!({"kind":"actual-face-and-vertex-extraction","sourceVertices":source,"sourceFaces":selected,"sourceVertexCount":vertices.len(),"sourceFaceCount":faces.len(),
        "sourceJoints":source_joints})))
}
fn component_materials(result:&mut Value,catalog:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let mut names=BTreeMap::new();
    for (index,row) in catalog.iter().enumerate(){
        b.charge(32,c)?;
        let row=row.as_object().ok_or("E_TYPE: actual shared native material")?;
        if let Some(name)=row.get("id").or_else(||row.get("name")).filter(|v|!v.is_null()){
            let name=name.as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual shared material ID")?;
            if names.insert(name,index).is_some(){return Err("E_CONFLICT: repeated shared native material identity".into());}
        }
    }
    // A flat native element may have a separate inline material in addition
    // to its indexed catalogue. The ordinary Character scene consumer
    // appends that exact inline record at catalogue.len(), so the
    // extraction must preserve this slot convention as well.
    let inline=result["material"].is_object();
    let inline_slot=catalog.len();
    let resolve=|v:&Value|->Result<usize>{if let Some(name)=v.as_str(){
        names.get(name).copied().ok_or_else(||"E_SCOPE: actual retained material identity".into())
    }else{index(v,catalog.len().checked_add(usize::from(inline)).ok_or("E_LIMIT: exact local material slots")?)}};
    let validate=|row:&Value|->Result<()>{
        for pointer in ["/gltf","/gltf/pbrMetallicRoughness","/source"]{
            if row.pointer(pointer).is_some_and(|v|!v.is_object()){return Err("E_TYPE: actual independent source material record".into());}
        }
        let pbr=&row["gltf"]["pbrMetallicRoughness"];
        if !row["source"]["material"].is_null()||(pbr.get("baseColorTexture").is_some()&&row.get("texture_rgba").is_none()){
            return Err("E_DEPENDENCY: actual selected material requires independent materialization of original scene closure".into());
        }
        crate::owned_codec::require_independent_native_maps(row)?;
        Ok(())
    };
    let default=result.get("material").filter(|row|!row.is_null()&&!row.is_object()).map(resolve).transpose()?;
    if result["material"].is_object(){validate(&result["material"])?;}
    let mut faces=Vec::new();
    if let Some(assignments)=result.get("faceMaterials"){
        for assignment in rows(assignments)?{b.charge(4,c)?;faces.push(resolve(assignment)?);}
    }
    let sources=faces.iter().copied().chain(default).filter(|i|*i<catalog.len()).collect::<BTreeSet<_>>().into_iter().collect::<Vec<_>>();
    let map=sources.iter().enumerate().map(|(i,j)|(*j,i)).collect::<BTreeMap<_,_>>();
    let remap=|id:usize|->Result<usize>{
        if inline&&id==inline_slot{Ok(sources.len())}
        else{map.get(&id).copied().ok_or_else(||"E_INVARIANT: actual selected material slot".into())}
    };
    if result.get("faceMaterials").is_some(){result["faceMaterials"]=json!(faces.iter().map(|&i|remap(i)).collect::<Result<Vec<_>>>()?);}
    if let Some(id)=default{result["material"]=json!(remap(id)?);}
    // The full original catalogue must not escape through a flat native
    // mesh. Keep only actual default/selected-face material references.
    result.as_object_mut().ok_or("E_INVARIANT: isolated native material object")?.remove("materials");
    if !sources.is_empty(){
        let mut selected=Vec::new();for &i in &sources{
            let row=&catalog[i];b.charge(crate::native_program::value_bytes(row,b.max_bytes,0)?,c)?;
            validate(row)?;selected.push(row);
        }
        result["materials"]=json!(selected);
    }
    Ok(sources)
}
fn selected_component(native:&Value,owner:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    if ["vertices","triangles","faces","parts"].into_iter().any(|key|native.get(key).is_some()){
        return Err("E_CONFLICT: independent scene selection has another geometry authority".into());
    }
    let selector=native["elementComponent"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact signed native element component selector")?;
    let mut seen=BTreeSet::new();let mut chosen=None;
    for part in rows(&native["components"])?{
        b.charge(32,c)?;
        let id=part["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: stable actual E03 component ID")?;
        if !seen.insert(id){return Err("E_CONFLICT: repeated native component identity".into());}
        if id==selector{chosen=Some(part);}
    }
    let source=chosen.ok_or("E_SCOPE: selected native component is absent")?;
    if ["components","parts","resource"].into_iter().any(|key|source.get(key).is_some()){
        return Err("E_DEPENDENCY: actual single E03 component buffers are required".into());
    }
    let mut part=attributes(source,&["name","vertices","triangles","faces","faceOwnership","frame","units","material","morphWeights",
        "morph_weights","skin","skinConvention","transform","space","deformation","uvMode","surfaceFeatureIndexSpace",
        "normals","tangents","uv","topologyVertices","uvVertices","sourceVertexWeights","faceLabels","faceMaterials","sourceFaces",
        "topologyFaces","sourceFaceAuthority","sourceVertexAuthorityDenominator",
        "uvSets","texcoords","colors","morphTargets","morph_targets","joints","joint_indices","weights",
        "skeleton","inverse_bind_matrices"]);
    if part.get("name").is_none(){part["name"]=json!(selector);}
    for key in ["joints","skeleton","inverse_bind_matrices","materials"]{
        if let Some(shared)=native.get(key){
            b.charge(crate::native_program::value_bytes(shared,b.max_bytes,0)?,c)?;
            if source.get(key).is_some_and(|v|v!=shared){return Err("E_CONFLICT: selected E03 part and root authorities differ".into());}
            if key!="materials"{part[key]=shared.clone();}
        }
    }
    for field in ["frame","units"]{if let Some(value)=native.get(field){if part.get(field).is_none(){part[field]=value.clone();}}}
    let convention=|value:&Value|->Result<bool>{match value.get("matrixConvention"){
        None=>Ok(false),Some(v)=>match v.as_str(){Some("column-major")=>Ok(true),Some("row-major")=>Ok(false),
            _=>Err("E_TYPE: actual component matrix convention".into())},
    }};
    let root_column=convention(native)?;let part_column=convention(source)?;
    if let Some(transform)=source.get("transform"){
        let matrix=rows(transform)?;
        if matrix.len()!=4{return Err("E_SHAPE: actual independent component transform".into());}
        for row in matrix{
            if rows(row)?.len()!=4||rows(row)?.iter().any(|v|v.as_f64().is_none_or(|v|!v.is_finite()||v.abs()>f32::MAX as f64)){
                return Err("E_TYPE: representable actual native transform".into());
            }
        }
        if root_column!=part_column{part["transform"]=json!((0..4).map(|row|(0..4).map(|column|&matrix[column][row]).collect::<Vec<_>>()).collect::<Vec<_>>());}
    }
    part["matrixConvention"]=json!(if root_column{"column-major"}else{"row-major"});
    let (mut output,mut witness)=mesh(&part,owner,b,c)?;
    let catalog=native.get("materials").or_else(||source.get("materials")).map(rows).transpose()?.map_or(&[][..],Vec::as_slice);
    witness["sourceMaterials"]=json!(component_materials(&mut output,catalog,b,c)?);
    witness["sourceComponent"]=json!(selector);
    Ok((output,witness))
}

fn paths(value:&Value,owner:&str,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{if depth>128{return Err("E_LIMIT: actual nested illustration depth".into());}
    let mut out=Vec::new();for row in rows(value)?{b.charge(1,c)?;let children=["paths","layers"].into_iter().filter(|name|row.get(*name).is_some()).collect::<Vec<_>>();
        if !children.is_empty(){if children.len()!=1||row.get("resource").is_some()||row.get("commands").is_some()||row.get("clipPath").is_some()||row.get("mask").is_some(){return Err("E_UNIDENTIFIED: actual mixed drawing group needs decomposition".into());}
            let selected=paths(&row[children[0]],owner,depth+1,b,c)?;if !selected.is_empty(){let mut copied=row.clone();copied[children[0]]=json!(selected);out.push(copied);}}
        else if owned(&row["owners"],owner)?{if row.get("resource").is_some()||row.get("clipPath").is_some()||row.get("mask").is_some(){return Err("E_UNIDENTIFIED: actual clipping/raster dependencies need independent materialization".into());}
            if row.get("commands").is_none()&&row.get("points").is_none(){return Err("E_TYPE: actual owned drawing controls".into());}out.push(row.clone());}
    }Ok(out)
}
fn drawing(native:&Value,owner:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{let mut out=attributes(native,&["width","height","dimensions","frame","units","colorSpace","viewBox"]);let mut count=0;
    for name in ["paths","layers"]{if let Some(value)=native.get(name){let selected=paths(value,owner,0,b,c)?;count+=selected.len();out[name]=json!(selected);}}
    if count==0{return Err("E_EMPTY: no actual independent drawing primitives".into());}out["background"]=json!([0.,0.,0.,0.]);Ok((out,json!({"kind":"actual-native-path-extraction"})))
}
fn raster(native:&Value,owner:&str,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{let shape=rows(&native["pixels"]["shape"])?;
    if shape.len()!=4||shape[0]!=1||shape[1]!=4||native["sampleDomain"]!="signed-unit"{return Err("E_TYPE: actual independent NCHW signed-unit RGBA raster".into());}
    let height=usize::try_from(shape[2].as_u64().ok_or("E_TYPE: actual image height")?)?;let width=usize::try_from(shape[3].as_u64().ok_or("E_TYPE: actual image width")?)?;
    let count=height.checked_mul(width).filter(|n|*n>0).ok_or("E_LIMIT: actual element raster extent")?;let values=rows(&native["pixels"]["values"])?;
    if count.checked_mul(4)!=Some(values.len()){return Err("E_TYPE: actual complete element RGBA buffer".into());}
    let selected=annotations(&native["pixelOwnership"],count,owner,b,c)?.into_iter().collect::<BTreeSet<_>>();if selected.is_empty(){return Err("E_EMPTY: no actual independent image samples".into());}
    let mut result=attributes(native,&["frame","units","colorSpace","sampleDomain"]);let mut pixels=Vec::with_capacity(values.len());
    for(i,value)in values.iter().enumerate(){b.charge(1,c)?;let scalar=value.as_f64().filter(|n|n.is_finite()&&(-1.0..=1.0).contains(n)).ok_or("E_NUMERIC: actual signed-unit element sample")?;pixels.push(if selected.contains(&(i%count)){scalar}else{-1.});}
    result["pixels"]=json!({"shape":shape,"values":pixels});result["pixelOwnership"]=json!((0..count).map(|i|if selected.contains(&i){vec![owner]}else{Vec::new()}).collect::<Vec<_>>());
    Ok((result,json!({"kind":"actual-separate-rgba-extraction","sourcePixelCount":count,"retainedPixels":selected.len()})))
}
pub(crate) fn isolate(native:&Value,owner:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{let owner=owner.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual stable element identity")?;
    let baseline=b.live_bytes;let size=crate::native_program::value_bytes(native,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size.checked_mul(8).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: actual independent extraction workspace")?)?;
    let result=(||->Result<Value>{let(mut result,mut witness)=if native.get("components").is_some(){selected_component(native,owner,b,c)?}
        else if native.get("vertices").is_some(){
            let(mut output,mut proof)=mesh(native,owner,b,c)?;
            if let Some(catalog)=native.get("materials"){
                proof["sourceMaterials"]=json!(component_materials(&mut output,rows(catalog)?,b,c)?);
            }
            (output,proof)
        }else if native.get("paths").is_some()||native.get("layers").is_some(){drawing(native,owner,b,c)?}
        else if native.get("pixels").is_some(){raster(native,owner,b,c)?}else{return Err("E_UNIDENTIFIED: actual decoded independent native primitives are absent".into());};
        let retained=&native["isolation"];
        if retained["schema"]=="asterion.element-isolation/1"&&retained["owner"]==owner{
            if let Some(prior)=retained.get("upstreamMaterialSource").filter(|v|v.is_object()){
                witness["upstreamMaterialSource"]=prior.clone();
            }else if retained.get("sourceMaterials").is_some()&&retained.get("sourceComponent").is_none(){
                // Prior ordinals are history, not new observation. The
                // current extraction still recomputes its own local map.
                witness["upstreamMaterialSource"]=attributes(retained,&["sourceMaterials","sourceFaces","sourceVertices"]);
            }
            if let Some(prior)=retained.get("upstreamComponentSource").filter(|v|v.is_object()){
                witness["upstreamComponentSource"]=prior.clone();
            }else if retained.get("sourceComponent").is_some(){
                witness["upstreamComponentSource"]=attributes(retained,&["sourceComponent","sourceDigest","sourceMaterials","sourceJoints","sourceFaces","sourceVertices"]);
            }
        }
        witness["schema"]=json!("asterion.element-isolation/1");witness["owner"]=json!(owner);witness["bodyGeometryIncluded"]=json!(false);witness["independentEmpiricalIdentity"]=json!("pending");
        result["isolation"]=witness;Ok(result)})();b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}result
}

#[cfg(test)]
mod independent_skin_extraction_tests{
    use super::*;
    #[test]
    fn native_element_skin_preserves_positive_influences_and_true_ancestors_only(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<22);
        let asset=json!({"vertices":[[0,0,0],[1,0,0],[0,1,0]],"faces":[[0,1,2]],"faceOwnership":[["garment"]],
            "skeleton":[{"id":"root","parent":null},{"id":"irrelevant","parent":0},{"id":"mount","parent":0},
                        {"id":"hinge","parent":2,"inverseBind":[1,2,3]}],
            "joints":[[3,1],[3,1],[3,1]],"weights":[[1,0],[1,0],[1,0]]});
        let answer=isolate(&asset,&json!("garment"),&mut b,&cancel).unwrap();
        assert_eq!(answer["isolation"]["sourceJoints"],json!([0,2,3]));
        assert_eq!(answer["skeleton"][2]["parent"],1);
        assert_eq!(answer["skeleton"][2]["inverseBind"],json!([1,2,3]));
        assert_eq!(answer["joints"],json!([[2],[2],[2]]));
    }
    #[test]
    fn native_element_roundtrip_preserves_modern_ancestor_palette_and_actual_incidence(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<22);
        let matrices=(0..4).map(|i|json!([[1,0,0,-i],[0,1,0,0],[0,0,1,0],[0,0,0,1]])).collect::<Vec<_>>();
        let mut asset=json!({"vertices":[[0,0,0],[1,0,0],[0,1,0],[3,0,0],[4,0,0],[3,1,0]],
            "triangles":[[0,1,2],[3,4,5]],"faceOwnership":[["body"],["garment"]],
            "joints":[{"id":"root"},{"id":"body","parent":"root"},{"id":"mount","parent":0,"translation":[1,0,0]},
                      {"id":"hinge","parent":"mount","translation":[0,1,0]}],
            "matrixConvention":"row-major","inverse_bind_matrices":matrices,
            "joint_indices":[[1],[1],[1],[3,1],[2,3],[3,1]],"weights":[[1],[1],[1],[1,0],[0.25,0.75],[1,0]],
            "topologyVertices":[20,21,22,10,11,12],"topologyFaces":[[20,21,22],[10,11,12]],
            "sourceFaces":[[43],[19,20]],"sourceVertexWeights":[[[0,1]],[[1,1]],[[2,1]],[[3,1]],[[4,1]],[[5,1]]],
            "morph_targets":[{"id":"hem","positions":[[0,0,0],[0,0,0],[0,0,0],[0,0,1],[0,0,0],[0,0,0]]}],
            "morph_weights":[0.2]});
        let answer=isolate(&asset,&json!("garment"),&mut b,&cancel).unwrap();
        assert_eq!(answer["isolation"]["sourceJoints"],json!([0,2,3]));
        assert_eq!(answer["isolation"]["sourceFaces"],json!([1]));
        assert_eq!(answer["sourceFaces"],json!([[19,20]]));
        assert_eq!(answer["topologyFaces"],json!([[10,11,12]]));
        assert_eq!(answer["sourceVertexWeights"],json!([[[3,1]],[[4,1]],[[5,1]]]));
        assert_eq!(answer["triangles"],answer["faces"]);
        assert_eq!(answer["joints"][0]["id"],"root");
        assert_eq!(answer["joints"][1]["translation"],json!([1,0,0]));
        assert_eq!(answer["joints"][2]["parent"],1);
        assert_eq!(answer["joint_indices"],json!([[2],[1,2],[2]]));
        assert_eq!(answer["weights"],json!([[1],[0.25,0.75],[1]]));
        assert_eq!(answer["inverse_bind_matrices"],json!([&matrices[0],&matrices[2],&matrices[3]]));
        assert_eq!(answer["morph_targets"][0]["positions"],json!([[0,0,1],[0,0,0],[0,0,0]]));
        let reopened=isolate(&answer,&json!("garment"),&mut b,&cancel).unwrap();
        for field in ["vertices","triangles","joints","joint_indices","weights","inverse_bind_matrices","sourceFaces","topologyFaces","morph_targets"]{
            assert_eq!(reopened[field],answer[field]);
        }
        asset["inverse_bind_matrices"][2].as_array_mut().unwrap().pop();
        assert!(isolate(&asset,&json!("garment"),&mut b,&cancel).is_err());
    }

    #[test]
    fn flat_independent_equipment_rebinds_only_owned_material_slots_and_inline_fallback(){
        let c=AtomicBool::new(false);
        let budget=||Budget::new(1<<24,1<<22);
        let original=json!({"vertices":[[0,0,0],[1,0,0],[0,1,0],[3,0,0],[4,0,0],[3,1,0],[4,1,0]],
            "triangles":[[0,1,2],[3,4,5],[4,6,5]],"faceOwnership":[["body"],["coat"],["coat"]],
            "uv":[[0,0],[1,0],[0,1],[0,0],[1,0],[0,1],[1,1]],
            "materials":[{"id":"private-body","gltf":{"normalTexture":{"index":2}}},
                {"id":"outer","base_color":[0,1,0,1]},{"id":"unreferenced"}],
            "material":{"id":"inline-trim","base_color":[0,0,1,1]},
            "faceMaterials":[0,1,3]});
        let answer=isolate(&original,&json!("coat"),&mut budget(),&c).unwrap();
        assert_eq!(answer["isolation"]["sourceMaterials"],json!([1]));
        assert_eq!(answer["isolation"]["sourceFaces"],json!([1,2]));
        assert_eq!(answer["materials"],json!([&original["materials"][1]]));
        assert_eq!(answer["material"],original["material"]);
        assert_eq!(answer["faceMaterials"],json!([0,1]));
        assert_eq!(answer["uv"],json!([[0,0],[1,0],[0,1],[1,1]]));
        let reopened=isolate(&answer,&json!("coat"),&mut budget(),&c).unwrap();
        for field in ["material","materials","faceMaterials","vertices","triangles","uv","faceOwnership"]{
            assert_eq!(reopened[field],answer[field],"{field}");
        }
        assert_eq!(reopened["isolation"]["upstreamMaterialSource"]["sourceMaterials"],json!([1]));
        let mut bad=original.clone();
        bad["faceMaterials"][1]=json!(4);
        assert!(isolate(&bad,&json!("coat"),&mut budget(),&c).is_err());
        bad=original.clone();bad["faceMaterials"][1]=json!(0);
        // A selected original map with an unresolved scene texture is
        // rejected; the same unrelated body record never enters the coat.
        assert!(isolate(&bad,&json!("coat"),&mut budget(),&c).is_err());
        let mut named=original.clone();named["material"]=json!("outer");named["faceMaterials"][2]=json!(1);
        let named=isolate(&named,&json!("coat"),&mut budget(),&c).unwrap();
        assert_eq!(named["material"],0);
        assert_eq!(named["faceMaterials"],json!([0,0]));
        assert_eq!(named["materials"],answer["materials"]);

        // The actual independent native garment and its conventional
        // standalone GLB must use the garment's own material image, not
        // an unrelated body's equally numbered source texture.
        let mut mapped=original.clone();
        mapped["materials"][1]["normalTexture"]=json!({"shape":[1,1,4],"values":[128,128,255,255],"strength":0.5});
        mapped["materials"][1]["metallicRoughnessTexture"]=json!({"shape":[1,1,4],"values":[255,64,32,255]});
        let mut b=Budget::new(1<<28,1<<29);
        let scoped=isolate(&mapped,&json!("coat"),&mut b,&c).unwrap();
        assert_eq!(scoped["materials"],json!([&mapped["materials"][1]]));
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"mesh"});
        let encoded=crate::owned_codec::encode(&codec,&json!({"mesh":scoped}),&mut b,&c).unwrap();
        let actual=crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let doc=&actual["document"];
        let coat=&doc["materials"][0];
        let normal=coat["normalTexture"]["index"].as_u64().unwrap()as usize;
        let roughness=coat["pbrMetallicRoughness"]["metallicRoughnessTexture"]["index"].as_u64().unwrap()as usize;
        assert_ne!(doc["textures"][normal]["source"],doc["textures"][roughness]["source"]);
        assert_eq!(coat["normalTexture"]["scale"],json!(0.5));
        assert_eq!(doc["meshes"][0]["primitives"][0]["material"],0);
        assert!(doc["materials"][1]["normalTexture"].is_null());
        mapped["materials"][1]["normalTexture"]=json!({"index":0});
        assert!(isolate(&mapped,&json!("coat"),&mut b,&c).is_err());
    }

    #[test]
    fn measured_sibling_refinements_keep_one_ordered_original_parent(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let owner=json!("garment");
        let mut asset=json!({"vertices":[[0,0,0],[2,0,0],[1,1,0],[0,2,0]],
            "triangles":[[0,1,2],[0,2,3]],"faceOwnership":[[owner],[owner]],
            "sourceFaces":[7,7],"sourceVertexAuthorityDenominator":2,
            "sourceVertexWeights":[[[12,2]],[[16,2]],[[16,1],[19,1]],[[19,2]]],
            "sourceFaceAuthority":[
                {"kind":"exact-whole-face-refinement","face":7,"region":3,
                 "sourceBarycentricDenominator":2,"sourceBarycentricNumerators":[[2,0,0],[0,2,0],[0,1,1]]},
                {"kind":"exact-whole-face-refinement","face":7,"region":3,
                 "sourceBarycentricDenominator":2,"sourceBarycentricNumerators":[[2,0,0],[0,1,1],[0,0,2]]}]});
        let retained=isolate(&asset,&owner,&mut b,&c).unwrap();
        assert_eq!(retained["sourceFaceAuthority"],asset["sourceFaceAuthority"]);
        // A cyclic relabel keeps area and each stencil valid by itself.
        // On this same original parent it disagrees with the sibling.
        asset["sourceFaceAuthority"][1]["sourceBarycentricNumerators"]=json!([[0,2,0],[1,0,1],[2,0,0]]);
        let error=isolate(&asset,&owner,&mut b,&c).unwrap_err().to_string();
        assert!(error.contains("sibling refinements disagree"),"{error}");
    }

    #[test]
    fn exact_e03_selection_reopens_as_a_flat_independent_equipment_component(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let id=json!([[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]);
        let mut scene=json!({"elementComponent":"cloth-piece","frame":"metric-scene","units":"m","matrixConvention":"column-major",
            "joints":[{"id":"root"},{"id":"body","parent":0},{"id":"cloth-joint","parent":0}],
            "inverse_bind_matrices":[id,id,id],"materials":[{"id":"body","base_color":[1,0,0,1]},{"id":"fabric","base_color":[0,1,0,1]}],
            "components":[
                {"id":"other","vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]],"faceOwnership":[["body"]]},
                {"id":"cloth-piece","vertices":[[7,0,0],[8,0,0],[7,1,0]],"triangles":[[0,1,2]],"faceOwnership":[["coat"]],
                 "transform":[[1,0,0,2],[0,1,0,3],[0,0,1,4],[0,0,0,1]],"matrixConvention":"row-major",
                 "joint_indices":[[2],[2],[2]],"weights":[[1],[1],[1]],"material":"fabric","faceMaterials":[1]}
            ]});
        let answer=isolate(&scene,&json!("coat"),&mut b,&cancel).unwrap();
        assert_eq!(answer["isolation"]["sourceComponent"],"cloth-piece");
        assert_eq!(answer["isolation"]["sourceMaterials"],json!([1]));
        assert_eq!(answer["isolation"]["sourceJoints"],json!([0,2]));
        assert_eq!(answer["materials"],json!([&scene["materials"][1]]));
        assert_eq!(answer["faceMaterials"],json!([0]));
        assert_eq!(answer["material"],0);
        assert_eq!(answer["transform"][3],json!([2,3,4,1]));
        assert_eq!(answer["matrixConvention"],"column-major");
        assert_eq!(answer["joint_indices"],json!([[1],[1],[1]]));
        assert!(answer.get("components").is_none());
        let reopened=isolate(&answer,&json!("coat"),&mut b,&cancel).unwrap();
        assert_eq!(reopened["materials"],answer["materials"]);
        assert_eq!(reopened["isolation"]["upstreamComponentSource"]["sourceMaterials"],json!([1]));
        assert_eq!(reopened["isolation"]["upstreamComponentSource"]["sourceComponent"],"cloth-piece");
        scene["components"][1]["faceOwnership"]=json!([["coat","body"]]);
        assert!(isolate(&scene,&json!("coat"),&mut b,&cancel).is_err());
        scene["components"][1]["faceOwnership"]=json!([["coat"]]);
        scene["elementComponent"]=json!("unknown");
        assert!(isolate(&scene,&json!("coat"),&mut b,&cancel).is_err());
    }

}

#[cfg(test)]
mod independent_illustration_tests {
    use super::*;

    #[test]
    fn exact_embedded_original_png_is_distinct_from_the_editable_illustration()->Result<()>{
        use image::ImageEncoder;
        use sha2::{Digest,Sha256};
        let cancel=AtomicBool::new(false);
        let mut png=Vec::new();
        image::codecs::png::PngEncoder::new(&mut png)
            .write_image(&[235,30,40,255,235,30,40,255,235,30,40,255,235,30,40,255],2,2,image::ExtendedColorType::Rgba8)?;
        let sha=format!("{:x}",Sha256::digest(&png));
        let bitmap=json!({"schema":"asterion.registered-original-plate-png/1","mime":"image/png",
            "bytes":png,"sha256":sha,"width":2,"height":2});
        let plate=json!({"kind":"native-illustration","independent":true,"width":12,"height":12,
            "palette":[{"label":"ink","rgb":[3,4,5]}],"legend":{"text":"A retained original paired with editable ink."},
            "layers":[{"id":"frozen-original","registeredBitmap":bitmap},{"id":"line","paths":[
                {"points":[[5,5],[8,8]],"strokeColor":"#030405","width":2}]}]});
        let budget=||Budget::new(72<<20,80_000_000);
        assert_eq!(verify_plate(&plate,&mut budget(),&cancel)?,plate);
        let no_external=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("unexpected external plate read".into())};
        let (full,_,_)=crate::neutral_view::rasterize_illustration_bounded(&plate,None,&no_external,&cancel,72<<20,80_000_000)?;
        assert_eq!(full.get_pixel(0,0).0,[235,30,40,255]);
        let mut no_vectors=plate.clone();
        no_vectors["background"]=json!("#ffffff");
        no_vectors["layers"][1]["included"]=json!(false);
        assert!(verify_plate(&no_vectors,&mut budget(),&cancel).is_err());
        let mut changed=plate.clone();changed["layers"][0]["registeredBitmap"]["bytes"][16]=json!(1);
        assert!(verify_plate(&changed,&mut budget(),&cancel).is_err());
        changed["layers"][0]["included"]=json!(false);
        assert!(verify_plate(&changed,&mut budget(),&cancel).is_err());
        Ok(())
    }

    #[test]
    fn exact_independent_plate_reopens_and_cannot_resolve_foreign_artwork() -> Result<()> {
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,2_000_000);
        let original=json!({"kind":"native-illustration","independent":true,"width":24,"height":24,
            "paths":[{"points":[[2,2],[20,12],[2,20]],"strokeColor":"#761a29","width":3}],
            "palette":[{"label":"Burgundy","hex":"#761a29"}],
            "legend":[{"text":"Exterior trim; own element plate."}]});
        assert_eq!(verify_plate(&original,&mut b,&c)?,original);
        let mut wrong=original.clone();
        wrong["paths"][0]["other"]=json!({"nativeRef":"foreign"});
        assert!(verify_plate(&wrong,&mut b,&c).is_err());
        let mut invisible=original.clone();
        invisible["paths"][0]["included"]=json!(false);
        assert!(verify_plate(&invisible,&mut b,&c).is_err());
        let mut layered=original.clone();
        let paths=layered["paths"].take();
        layered["layers"]=json!([{"id":"seam-lines","paths":paths,"transform":[0.75,0.,0.,0.75,4.,1.]}]);
        layered["palette"]=json!({"swatches":[{"label":"Burgundy","hex":"#761a29"}]});
        layered["legend"]=json!({"text":"Exterior trim; own element plate."});
        assert_eq!(verify_plate(&layered,&mut b,&c)?,layered);
        layered["layers"][0]["resource"]=json!("foreign");
        assert!(verify_plate(&layered,&mut b,&c).is_err());
        let mut wrong=original;
        wrong["palette"][0]["rgb"]=json!([256,0,0]);
        assert!(verify_plate(&wrong,&mut b,&c).is_err());
        Ok(())
    }
}

#[cfg(test)]
mod independent_equipment_registration_tests {
    use super::*;
    #[test]
    fn apparently_matching_opaque_pixels_do_not_qualify_an_occluded_registered_native_path()->Result<()>{
        let c=AtomicBool::new(false);
        let mesh=json!({"units":"m","space":"world","isolation":{"bodyGeometryIncluded":false},
            "vertices":[[0,0,1],[1,0,1],[0,1,1]],"faces":[[0,1,2]]});
        let plate=json!({"width":24,"height":24,"paths":[{"id":"trim-path","width":6,"strokeColor":"#ff0000",
            "commands":[{"op":"move","point":[4,6]},{"op":"line","point":[18,6]}]}],
            "palette":[{"id":"trim-cloth","rgb":[255,0,0]}]});
        let request=json!({"camera":[[24,0,0,5],[0,24,0,0],[0,0,1,0]],"maximumPixelError":0.1,
            "requireComposedFootprints":true,
            "links":[{"name":"trim","triangle":0,"barycentric":[0.5,0.25,0.25],"pathIndex":0,"pointIndex":1,
                "curveParameter":0.5,"paletteIndex":0,
                "composedFootprint":{"sourceSha256":"a".repeat(64),"pixel":[11,6],"radius":1,"rgba":[255,0,0,255],
                    "maximumAnchorDistancePixels":1.}}]});
        let run=|native:&Value,grant:&Value|observe_plate_links(&mesh,native,grant,&mut Budget::new(1<<24,1<<25),&c);
        let accepted=run(&plate,&request)?;
        assert_eq!(accepted[0]["composedFootprint"]["checkedOpaquePixels"],9);
        let mut covered=plate.clone();
        // Same opaque color means the full export's measured patch remains
        // visually identical although the registered path is behind a layer.
        covered["layers"]=json!([{"id":"front-paint","regions":[{"points":[[2,2],[22,2],[22,11],[2,11]],
            "closed":true,"fill":"#ff0000"}]}]);
        assert!(run(&covered,&request).err().ok_or("hidden path passed actual composed witness")?
            .to_string().contains("no independently distinguishable composed appearance"));
        let mut unsigned=request.clone();
        unsigned["links"][0].as_object_mut().ok_or("actual link")?.remove("composedFootprint");
        assert!(run(&plate,&unsigned).is_err());
        Ok(())
    }

    #[test]
    fn actual_rest_face_reprojects_to_a_distinct_editable_path_and_palette_swatch()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,2_000_000);
        let mesh=json!({"units":"m","space":"world","isolation":{"bodyGeometryIncluded":false},
            "vertices":[[0,0,1],[1,0,1],[0,1,1]],"faces":[[0,1,2]]});
        let plate=json!({"width":24,"height":24,"paths":[{"id":"trim-path","points":[[6,6],[12,6]]}],
            "palette":[{"id":"trim-cloth","rgb":[100,40,25]}]});
        let request=json!({"camera":[[24,0,0,0],[0,24,0,0],[0,0,1,0]],"maximumPixelError":0.1,
            "links":[{"name":"trim","triangle":0,"barycentric":[0.5,0.25,0.25],"pathIndex":0,"pointIndex":0,"paletteIndex":0}]});
        let observed=observe_plate_links(&mesh,&plate,&request,&mut b,&c)?;
        assert_eq!(observed[0]["projectedPixel"],json!([6.,6.]));
        assert_eq!(observed[0]["swatch"],"trim-cloth");
        let mut wrong=plate.clone();wrong["paths"][0]["points"][0]=json!([7,6]);
        assert!(observe_plate_links(&mesh,&wrong,&request,&mut b,&c).is_err());
        let mut wrong=mesh.clone();wrong["vertices"][0][2]=json!(2);
        assert!(observe_plate_links(&wrong,&plate,&request,&mut b,&c).is_err());
        let layered=json!({"extent":[24,24],"palette":plate["palette"],"layers":[
            {"id":"engraving","transform":[1,0,0,1,4,2],"paths":[{"id":"trim-path","commands":[
                {"op":"move","point":[0,0]},{"op":"cubic","control1":[4,4],"control2":[8,8],"point":[12,12]}]}]}]});
        let mut registered=request;
        registered["camera"]=json!([[24,0,0,4],[0,24,0,2],[0,0,1,0]]);
        registered["links"][0]["layerIndices"]=json!([0]);
        registered["links"][0]["pointIndex"]=json!(1);
        registered["links"][0]["curveParameter"]=json!(0.5);
        let source=observe_plate_links(&mesh,&layered,&registered,&mut b,&c)?;
        assert_eq!(source[0]["projectedPixel"],json!([10.,8.]));
        assert_eq!(source[0]["path"],"/layers/0/paths/0");
        let mut hidden=layered;
        hidden["layers"][0]["visible"]=json!(false);
        assert!(observe_plate_links(&mesh,&hidden,&registered,&mut b,&c).is_err());
        Ok(())
    }
}
