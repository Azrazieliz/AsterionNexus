//! Revision-bound study pass isolation and registered image comparison.
//! Registration is checked against actual source landmark selectors. Rendering
//! compares retained pixels and preserves alpha; it never certifies artistic
//! attribution or replaces the separate independent acceptance machinery.
use super::*;

fn layer_indices(path:&str)->Result<Vec<usize>>{
    let tail=path.strip_prefix("/layers/").ok_or("E_SCOPE: a rendering pass must select actual native layers")?;
    tail.split("/layers/").map(|part|{
        if part.is_empty()||part.bytes().any(|c|!c.is_ascii_digit())||part.len()>1&&part.starts_with('0'){
            return Err("E_TYPE: exact native layer index".into());
        }Ok(part.parse()?)
    }).collect()
}
pub(super) fn project(native:&Value,path:&str,mode:&str)->Result<Value>{
    if !matches!(mode,"isolate"|"cumulative"){return Err("E_TYPE: isolate or cumulative native pass required".into());}
    fn select(value:&Value,indices:&[usize],cumulative:bool)->Result<Value>{
        let rows=value["layers"].as_array().ok_or("E_TYPE: actual native layer stack required")?;
        let index=*indices.first().ok_or("E_TYPE: selected native layer")?;
        let selected=rows.get(index).ok_or("E_RANGE: native pass layer")?;
        let mut result=value.clone();
        let mut layers=if cumulative{rows[..index].to_vec()}else{Vec::new()};
        layers.push(if indices.len()==1{selected.clone()}else{select(selected,&indices[1..],cumulative)?});
        result["layers"]=Value::Array(layers);
        if !cumulative{let fields=result.as_object_mut().ok_or("E_TYPE: native layer group")?;
            // Ancestor group transforms, opacity and blend remain intact.
            // Only that ancestor's own paint and raster are removed.
            for key in ["paths","regions","resource","media"]{fields.remove(key);}
            if let Some(source)=fields.get_mut("source").and_then(Value::as_object_mut){source.remove("resource");}
        }Ok(result)
    }
    let indices=layer_indices(path)?;if indices.len()>128{return Err("E_RESOURCE_EXHAUSTED: native pass selector depth".into());}
    select(native,&indices,mode=="cumulative")
}
pub(super) fn project_card(card:&mut Value,reference:&Value,grant:&media::Grant<'_>)->Result<u64>{
    let Some(path)=reference["nativePath"].as_str()else{return Ok(0);};
    let bytes=value_memory(&[&card["native"]])?.checked_mul(4).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: actual native pass projection")?;
    let _memory=grant.hold(bytes)?;grant.charge(bytes.div_ceil(16)+1)?;
    let mode=reference["projection"].as_str().unwrap_or("isolate");
    card["native"]=project(&card["native"],path,mode)?;card["nativePath"]=json!(path);card["studyProjection"]=json!(mode);
    Ok(0)
}
pub(super) struct Registration{matrix:[[f64;3];3],reference:[u32;2],generated:[u32;2],maximum_error:f64,evaluation_error:f64,anchors:usize}
fn map(matrix:&[[f64;3];3],point:[f64;2])->Result<[f64;2]>{
    let denominator=matrix[2][0]*point[0]+matrix[2][1]*point[1]+matrix[2][2];
    let scale=(matrix[2][0]*point[0]).abs()+(matrix[2][1]*point[1]).abs()+matrix[2][2].abs();
    if !denominator.is_finite()||denominator.abs()<=scale*64.*f64::EPSILON{return Err("E_NUMERIC: singular study registration at selected point".into());}
    let result=[(matrix[0][0]*point[0]+matrix[0][1]*point[1]+matrix[0][2])/denominator,
        (matrix[1][0]*point[0]+matrix[1][1]*point[1]+matrix[1][2])/denominator];
    if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: nonfinite registered study point".into());}Ok(result)
}
fn extent(value:&Value)->Result<[u32;2]>{let size:Vec<u32>=serde_json::from_value(value.clone())?;
    if size.len()!=2||size.iter().any(|n|*n==0){return Err("E_TYPE: actual registration image extent".into());}Ok([size[0],size[1]])}
pub(super) fn registration(snapshot:&Value,selected:&Entry<'_>,grant:&media::Grant<'_>)->Result<Registration>{
    let right=selected.right.ok_or("E_TYPE: actual registered study pair")?;
    let record=&selected.pair.ok_or("E_TYPE: actual registration owner")?["alignment"]["imageRegistration"];
    if record["schema"]!="asterion.study-image-registration/1"||record["coordinateSpace"]!="pixel-centers"{
        return Err("E_UNSUPPORTED: explicit native image registration and pixel-center coordinates required".into());
    }
    for(name,reference)in [("reference",selected.left),("generated",right)]{
        if identity(&record[name],snapshot)?!=identity(reference,snapshot)?||record[name]["nativePath"]!=reference["nativePath"]||
            record[name]["projection"]!=reference["projection"]{
            return Err("E_STALE: image registration is bound to another source or native pass".into());
        }
    }
    let matrix:[[f64;3];3]=serde_json::from_value(record["homography"].clone())?;
    if matrix.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual finite image registration".into());}
    let mut normalized=matrix;for row in &mut normalized{let scale=row.iter().map(|v|v.abs()).fold(0.,f64::max);
        if scale==0.{return Err("E_NUMERIC: singular registration row".into());}for value in row{*value/=scale;}}
    let m=normalized;let positive=[m[0][0]*m[1][1]*m[2][2],m[0][1]*m[1][2]*m[2][0],m[0][2]*m[1][0]*m[2][1]];
    let negative=[m[0][2]*m[1][1]*m[2][0],m[0][1]*m[1][0]*m[2][2],m[0][0]*m[1][2]*m[2][1]];
    let determinant=positive.iter().sum::<f64>()-negative.iter().sum::<f64>();
    if determinant.abs()<=positive.iter().chain(&negative).map(|v|v.abs()).sum::<f64>()*128.*f64::EPSILON{
        return Err("E_NUMERIC: rank-deficient native registration".into());
    }
    let reference=extent(&record["referenceExtent"])?;let generated=extent(&record["generatedExtent"])?;
    // A projective pole anywhere inside the reference rectangle invalidates
    // the whole view. The denominator is affine, so its corner signs suffice.
    let mut sign=0.;for x in [0.,f64::from(reference[0]-1)]{for y in [0.,f64::from(reference[1]-1)]{
        map(&matrix,[x,y])?;let denominator=matrix[2][0]*x+matrix[2][1]*y+matrix[2][2];
        if sign!=0.&&sign*denominator<0.{return Err("E_NUMERIC: registration crosses a projective pole".into());}sign=denominator;
    }}
    let left=body(object(snapshot,identity(selected.left,snapshot)?)?);let right=body(object(snapshot,identity(right,snapshot)?)?);
    let tolerance=record["maximumErrorPixels"].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_TYPE: explicit registration error tolerance")?;
    let anchors=record["landmarks"].as_array().ok_or("E_INCOMPLETE: actual source landmark registration checks")?;
    let mut fitting=0usize;let mut evaluated=0usize;let mut maximum_error=0f64;let mut evaluation_error=0f64;let mut seen_left=BTreeSet::new();let mut seen_right=BTreeSet::new();
    let _indices=grant.hold((anchors.len()as u64).checked_mul(512).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: registration source selector index")?)?;
    for anchor in anchors{grant.charge(256)?;
        let a=anchor["referencePath"].as_str().ok_or("E_TYPE: actual reference landmark selector")?;
        let z=anchor["generatedPath"].as_str().ok_or("E_TYPE: actual generated landmark selector")?;
        if !a.starts_with('/')||!z.starts_with('/')||!seen_left.insert(a)||!seen_right.insert(z){return Err("E_INTEGRITY: distinct exact registration landmark selectors required".into());}
        let source=real_array::<2>(left.pointer(a).ok_or("E_REFERENT: native reference landmark")?)?;
        let target=real_array::<2>(right.pointer(z).ok_or("E_REFERENT: native generated landmark")?)?;
        let actual=map(&matrix,source)?;let error=(actual[0]-target[0]).hypot(actual[1]-target[1]);
        if !error.is_finite()||error>tolerance{return Err("E_GEOMETRY: retained image registration fails actual landmark correspondence".into());}
        maximum_error=maximum_error.max(error);
        match anchor["partition"].as_str(){Some("fit")=>fitting+=1,Some("evaluation")=>{evaluated+=1;evaluation_error=evaluation_error.max(error);},
            _=>return Err("E_TYPE: explicit registration fit/evaluation landmark partition".into())}
    }
    if fitting<4||evaluated==0{return Err("E_INCOMPLETE: projective registration needs actual fit and withheld landmark checks".into());}
    Ok(Registration{matrix,reference,generated,maximum_error,evaluation_error,anchors:anchors.len()})
}
fn linear(value:u8)->f64{let v=f64::from(value)/255.;if v<=0.04045{v/12.92}else{((v+0.055)/1.055).powf(2.4)}}
fn srgb(value:f64)->f64{let v=value.clamp(0.,1.);if v<=0.0031308{12.92*v}else{1.055*v.powf(1./2.4)-0.055}}
fn sample(image:&image::RgbaImage,point:[f64;2])->[f64;4]{
    if point[0]<0.||point[1]<0.||point[0]>f64::from(image.width()-1)||point[1]>f64::from(image.height()-1){return [0.;4];}
    let x=point[0].floor()as u32;let y=point[1].floor()as u32;let u=point[0]-f64::from(x);let v=point[1]-f64::from(y);
    let mut out=[0.;4];for(tx,ty,weight)in[(x,y,(1.-u)*(1.-v)),((x+1).min(image.width()-1),y,u*(1.-v)),
        (x,(y+1).min(image.height()-1),(1.-u)*v),((x+1).min(image.width()-1),(y+1).min(image.height()-1),u*v)]{
        let pixel=image.get_pixel(tx,ty).0;let alpha=f64::from(pixel[3])/255.;for k in 0..3{out[k]+=linear(pixel[k])*alpha*weight;}out[3]+=alpha*weight;
    }out
}
fn card(snapshot:&Value,reference:&Value,grant:&media::Grant<'_>)->Result<Value>{
    let mut card=card_for(snapshot,identity(reference,snapshot)?,grant)?;project_card(&mut card,reference,grant)?;Ok(card)
}
pub(super) fn draw(s:&NativeSession,snapshot:&Value,selected:&Entry<'_>,id:&str,index:usize,f:&mut Frame,r:[f32;4],
    grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let _live=grant.cap(available(s,held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: registered study view")?)?)?;
    let registration=registration(snapshot,selected,grant)?;
    let left=card(snapshot,selected.left,grant)?;let _left=grant.hold(value_memory(&[&left])?)?;
    let right=card(snapshot,selected.right.ok_or("E_TYPE: actual counterpart")?,grant)?;let _right=grant.hold(value_memory(&[&right])?)?;
    let a=media::image_granted(grant,&left["native"],0,c)?;let _a=grant.hold(a.as_raw().capacity()as u64+256)?;
    let z=media::image_granted(grant,&right["native"],0,c)?;let _z=grant.hold(z.as_raw().capacity()as u64+256)?;
    if [a.width(),a.height()]!=registration.reference||[z.width(),z.height()]!=registration.generated{return Err("E_STALE: actual decoded study image dimensions changed".into());}
    let ui=Ui{session:s,grant,held,cancel:c};let heading=format!("{} actual landmarks · max {:.4}px · withheld {:.4}px",registration.anchors,registration.maximum_error,registration.evaluation_error);
    ui.text(f,r[0],r[1]+16.,12.,&heading,MUTED,r[2],Face::Sans)?;
    let clip=[r[0],r[1]+26.,r[2],(r[3]-26.).max(1.)];let rect=image_rect(&a,clip,&s.view_state);
    grant.charge(pixel_extent(f,rect,clip)?.checked_mul(1024).ok_or("E_LIMIT: actual registered pixel comparison work")?)?;
    let width=f.pixels.width();let height=f.pixels.height();let dst=f.pixels.data_mut();
    let x0=rect[0].max(clip[0]).max(0.).ceil()as u32;let x1=(rect[0]+rect[2]).min(clip[0]+clip[2]).min(width as f32).floor().max(0.)as u32;
    let y0=rect[1].max(clip[1]).max(0.).ceil()as u32;let y1=(rect[1]+rect[3]).min(clip[1]+clip[3]).min(height as f32).floor().max(0.)as u32;
    let difference=s.view_state["studyMode"]=="difference";
    for y in y0..y1{if y%8==0{check(c)?;}for x in x0..x1{
        let point=[((f64::from(x)+0.5-f64::from(rect[0]))/f64::from(rect[2])*f64::from(a.width())-0.5).clamp(0.,f64::from(a.width()-1)),
            ((f64::from(y)+0.5-f64::from(rect[1]))/f64::from(rect[3])*f64::from(a.height())-0.5).clamp(0.,f64::from(a.height()-1))];
        let left=sample(&a,point);let right=sample(&z,map(&registration.matrix,point)?);let mut color=[0.;4];
        if difference{color[3]=left[3].max(right[3]);for k in 0..3{color[k]=(left[k]-right[k]).abs().max((left[3]-right[3]).abs());}}
        else{for k in 0..4{color[k]=(left[k]+right[k])*0.5;}}
        let at=((y*width+x)*4)as usize;let alpha=color[3];
        for k in 0..3{let channel=if alpha>0.{srgb(color[k]/alpha)*alpha*255.}else{0.};dst[at+k]=(channel+f64::from(dst[at+k])*(1.-alpha)).round().clamp(0.,255.)as u8;}
        dst[at+3]=(alpha*255.+f64::from(dst[at+3])*(1.-alpha)).round().clamp(0.,255.)as u8;
    }}
    let mut q=action(snapshot,"viewStudy");q["operation"]=json!("point");q["object"]=json!(id);q["index"]=json!(index);q["imageRect"]=json!(rect);
    ui.interaction(f,clip,q,Some(("image","Select corresponding points in the actual registered sources")))?;Ok(())
}
pub(super) fn pick(_s:&NativeSession,snapshot:&Value,selected:&Entry<'_>,id:&str,index:usize,q:&Value,grant:&media::Grant<'_>,_held:u64,state:&mut Value,_c:&AtomicBool)->Result<Value>{
    let registration=registration(snapshot,selected,grant)?;let rect=real_array::<4>(&q["imageRect"])?;
    let x=q["x"].as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: actual study point")?;let y=q["y"].as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: actual study point")?;
    if rect[2]<=0.||rect[3]<=0.{return Err("E_RANGE: actual registered study viewport".into());}
    let point=[(x-rect[0])/rect[2]*f64::from(registration.reference[0])-0.5,(y-rect[1])/rect[3]*f64::from(registration.reference[1])-0.5];
    if point[0]<0.||point[1]<0.||point[0]>=f64::from(registration.reference[0])||point[1]>=f64::from(registration.reference[1]){return Ok(json!({"selection":null}));}
    let counterpart=map(&registration.matrix,point)?;let right=selected.right.ok_or("E_TYPE: actual study counterpart")?;
    state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"nativePath":format!("{}/alignment/imageRegistration",selected.path),
        "point":point,"registeredCounterpart":{"object":identity(right,snapshot)?,"point":counterpart}});
    state["studyOwner"]=json!(id);state["studyIndex"]=json!(index);
    Ok(json!({"selection":state["selected"],"reference":{"object":identity(selected.left,snapshot)?,"point":point},
        "generated":{"object":identity(right,snapshot)?,"point":counterpart},"scope":"actual source registration only; no quality acceptance","revision":snapshot["revision"]}))
}

#[cfg(test)]
mod future_study_tests{
    use super::*;
    #[test]fn isolated_nested_pass_preserves_every_ancestor_transform_and_opacity(){
        let native=json!({"width":12,"height":7,"paths":[{"id":"base"}],"opacity":0.7,"layers":[{"id":"outer","transform":[1,0,0,1,3,2],"opacity":0.5,
            "regions":[{"id":"other-paint"}],"layers":[{"id":"line","paths":[{"id":"actual-stroke"}]},{"id":"texture","resource":"pixels"}]},{"id":"above"}]});
        let pass=project(&native,"/layers/0/layers/0","isolate").unwrap();
        assert_eq!(pass["opacity"],0.7);assert!(pass.get("paths").is_none());assert_eq!(pass["layers"].as_array().unwrap().len(),1);
        assert_eq!(pass["layers"][0]["transform"],json!([1,0,0,1,3,2]));assert_eq!(pass["layers"][0]["opacity"],0.5);
        assert!(pass["layers"][0].get("regions").is_none());assert_eq!(pass["layers"][0]["layers"][0]["paths"][0]["id"],"actual-stroke");
        assert_eq!(native["layers"][0]["layers"].as_array().unwrap().len(),2);
    }
    #[test]fn hidden_rgb_cannot_create_a_registered_difference(){
        let pixels=image::RgbaImage::from_raw(2,1,vec![255,0,0,0,0,0,255,255]).unwrap();let value=sample(&pixels,[0.5,0.]);
        assert_eq!(value[0],0.);assert_eq!(value[2],0.5);assert_eq!(value[3],0.5);
        assert!(map(&[[1.,0.,0.],[0.,1.,0.],[1.,0.,-1.]],[1.,0.]).is_err());
    }
}
