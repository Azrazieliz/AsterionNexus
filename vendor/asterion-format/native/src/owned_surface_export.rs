//! Re-read the actual conventional asset, then inspect decoded coordinates,
//! topology, UVs and every skin influence. Candidate receipts are not inputs
//! to these checks. A cloned decoded surface undergoes an actual local edit.
use super::*;

fn tolerance(policy:&Value,key:&str)->Result<f64>{let value=number(&policy[key])?;if value<0.{return Err("E_TYPE: nonnegative actual export tolerance".into());}Ok(value)}
fn equal_numbers(actual:&Value,expected:&Value,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<()> {
    b.charge(1,c)?;
    if let Some(expected)=expected.as_array(){let actual=array(actual)?;if actual.len()!=expected.len(){return Err("E_EXPORT: conventional numeric extent changed".into());}
        for(a,z)in actual.iter().zip(expected){equal_numbers(a,z,tolerance,b,c)?;}
    }else if (number(actual)?-number(expected)?).abs()>tolerance{return Err("E_EXPORT: actual decoded numeric value exceeds its declared conversion error".into());}Ok(())
}
fn compare_texture_bytes(texture:&Value,image:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    use sha2::{Digest,Sha256};
    let state=b.live_bytes;
    let result=(||->Result<String>{
        let (width,height,channels,flat,rows)=if let Some(shape)=texture.get("shape"){
            let shape=shape.as_array().filter(|v|v.len()==3).ok_or("E_EXPORT: exact native HWC texture shape")?;
            let (h,w,channels)=(count(&shape[0])?,count(&shape[1])?,count(&shape[2])?);
            let flat=texture["values"].as_array().filter(|v|Some(v.len())==w.checked_mul(h).and_then(|n|n.checked_mul(channels)))
                .ok_or("E_EXPORT: exact native HWC texture samples")?;
            (w,h,channels,Some(flat),None)
        }else{
            let raster=texture.get("rgba").unwrap_or(texture).as_array().filter(|values|!values.is_empty())
                .ok_or("E_EXPORT: exact native RGBA image rows")?;
            (array(&raster[0])?.len(),raster.len(),4,None,Some(raster))
        };
        if !matches!(channels,1|3|4)||width==0||height==0{
            return Err("E_EXPORT: supported native material byte texture layout".into());
        }
        let count=width.checked_mul(height).ok_or("E_LIMIT: decoded material texture extent")?;
        if texture.as_object().is_some_and(|known|known.keys().any(|key|!matches!(key.as_str(),"shape"|"values"|"rgba"|"dtype"|
            "texCoord"|"uvSet"|"sampler"|"offset"|"rotation"|"scale"|"strength"))){
            return Err("E_EXPORT: native texture sampling metadata needs an exact conventional lowering".into());
        }
        if image["state"]!="materialized"||image["mime"]!="image/png"{return Err("E_EXPORT: native texture is not embedded as actual lossless pixels".into());}
        let encoded=array(&image["bytes"]["nativeBytes"])?;
        b.reserve(bytes(encoded.len(),1)?)?;b.charge(u64::try_from(encoded.len())?,c)?;
        let mut raw=Vec::new();raw.try_reserve_exact(encoded.len())?;
        for value in encoded{raw.push(u8::try_from(value.as_u64().ok_or("E_TYPE: decoded material texture byte")?)?);}
        let rgba=crate::owned_video::decode_image(&raw,image::ImageFormat::Png,count,count,
            Some((u32::try_from(width)?,u32::try_from(height)?)),b,c)?;
        for (i,actual) in rgba.as_raw().chunks_exact(4).enumerate(){
            b.charge(4,c)?;
            let original=if let Some(flat)=flat{&flat[i*channels..i*channels+channels]}else{
                let scan=rows.and_then(|rows|rows.get(i/width)).and_then(Value::as_array).filter(|row|row.len()==width)
                    .ok_or("E_EXPORT: complete native rectangular RGBA texture")?;
                scan[i%width].as_array().filter(|pixel|pixel.len()==4).ok_or("E_EXPORT: exact native RGBA pixel")?
            };
            let mut native=[255u8;4];
            for (j,value) in original.iter().enumerate(){
                let n=number(value)?;
                native[j]=if flat.is_some(){
                    if !(0. ..=255.).contains(&n)||n.fract()!=0.{return Err("E_TYPE: exact native material pixel byte".into());}
                    n as u8
                }else{let unit=texture["dtype"]!="u8";
                    if !(0. ..=(if unit{1.}else{255.})).contains(&n){return Err("E_TYPE: authored native RGBA pixel domain".into());}
                    (n*if unit{255.}else{1.}).round()as u8
                };
            }
            if channels==1{native[1]=native[0];native[2]=native[0];}
            if native.as_slice()!=actual{return Err("E_EXPORT: decoded material texels differ from actual native authority".into());}
        }
        let mut hash=Sha256::new();
        for chunk in rgba.as_raw().chunks(65536){
            b.charge(u64::try_from(chunk.len())?,c)?;hash.update(chunk);
        }
        Ok(format!("{:x}",hash.finalize()))
    })();
    b.live_bytes=state;
    if result.is_ok(){b.reserve(128)?;}
    result
}

// Observe the effective numerical map convention independently of the GLB
// lowering. In particular a numeric scale is a normal gain; a pair is a UV
// transformation. A named sampler can never silently become GLB defaults.
fn map_parameters(source:&Value,slot:&str)->Result<(Value,Value)>{
    let read_set=|name:&str|source.get(name).map(|v|v.as_u64().ok_or("E_EXPORT: native map UV set")).transpose();
    let (a,z)=(read_set("texCoord")?,read_set("uvSet")?);
    if a.zip(z).is_some_and(|(x,y)|x!=y){return Err("E_EXPORT: native map UV aliases disagree".into());}
    let mut info=json!({"texCoord":u32::try_from(a.or(z).unwrap_or(0))?});
    let sampler=&source["sampler"];
    if !sampler.is_object()&&!sampler.is_null(){return Err("E_EXPORT: explicit native map sampler".into());}
    if sampler.as_object().is_some_and(|row|row.keys().any(|s|!matches!(s.as_str(),"min"|"mag"|"wrapS"|"wrapT"))){
        return Err("E_EXPORT: native map sampler field has no conventional proof".into());
    }
    let wrap=|v:&Value|->Result<u64>{Ok(match (v.as_str(),v.as_u64()){
        (Some("repeat"),_)|(_,Some(10497))=>10497,
        (Some("clamp"|"clamp-to-edge"),_)|(_,Some(33071))=>33071,
        (Some("mirror"|"mirrored-repeat"),_)|(_,Some(33648))=>33648,
        _ if v.is_null()=>10497,_=>return Err("E_EXPORT: native map wrapping".into()),
    })};
    let label=|key:&str,default:&str|->Result<String>{
        Ok(match sampler.get(key){None=>default,Some(value)=>value.as_str().ok_or("E_EXPORT: named native map filter")?}.to_owned())
    };
    let min=match label("min","linear-mipmap-linear")?.as_str(){
        "nearest"=>9728,"linear"=>9729,"nearest-mipmap-nearest"=>9984,"linear-mipmap-nearest"=>9985,
        "nearest-mipmap-linear"=>9986,"linear-mipmap-linear"=>9987,_=>return Err("E_EXPORT: native map minification filter".into()),
    };
    let mag=match label("mag","linear")?.as_str(){
        "nearest"=>9728,"linear"=>9729,_=>return Err("E_EXPORT: native map magnification filter".into()),
    };
    let scale=source.get("scale");
    if scale.is_some_and(|v|!v.is_number()&&!v.is_array())||
        !matches!(slot,"normalTexture"|"clearcoatNormalTexture")&&scale.is_some_and(Value::is_number){
        return Err("E_EXPORT: native map scale does not designate a supported UV pair or normal gain".into());
    }
    let pair=|v:Option<&Value>,fallback:[f64;2]|->Result<Value>{
        let Some(v)=v else{return Ok(json!(fallback));};
        let row=v.as_array().filter(|v|v.len()==2).ok_or("E_EXPORT: native map transform pair")?;
        for x in row{if number(x)?.abs()>f64::from(f32::MAX){return Err("E_EXPORT: native map transform extent".into());}}
        Ok(v.clone())
    };
    let scale_pair=scale.filter(|v|v.is_array());
    if source.get("offset").is_some()||source.get("rotation").is_some()||scale_pair.is_some(){
        let angle=source.get("rotation").map(number).transpose()?.unwrap_or(0.);
        if angle.abs()>f64::from(f32::MAX){return Err("E_EXPORT: native map rotation extent".into());}
        info["extensions"]=json!({"KHR_texture_transform":{"offset":pair(source.get("offset"),[0.;2])?,
            "scale":pair(scale_pair,[1.;2])?,"rotation":angle}});
    }
    let strength=source.get("strength").or_else(||if matches!(slot,"normalTexture"|"clearcoatNormalTexture"){scale.filter(|v|v.is_number())}else{None})
        .map(number).transpose()?.unwrap_or(1.);
    if strength.abs()>f64::from(f32::MAX)||slot=="occlusionTexture"&&!(0. ..=1.).contains(&strength){
        return Err("E_EXPORT: actual authored normal gain or occlusion strength".into());
    }
    if matches!(slot,"normalTexture"|"clearcoatNormalTexture"){info["scale"]=json!(strength);}
    if slot=="occlusionTexture"{info["strength"]=json!(strength);}
    Ok((info,json!({"minFilter":min,"magFilter":mag,"wrapS":wrap(&sampler["wrapS"])?,"wrapT":wrap(&sampler["wrapT"])?})))
}

fn map_source<'a>(material:&'a Value,slot:&str)->Option<&'a Value>{
    let imported=material.get("gltf");
    let value=match slot{
        "baseColorTexture"=>if imported.is_some(){material.get("texture_rgba").or_else(||imported?.pointer("/pbrMetallicRoughness/baseColorTexture"))}
            else{material.get("baseTexture").or_else(||material.get("texture_rgba"))},
        "metallicRoughnessTexture"=>imported.map_or_else(||material.get(slot),|original|original["pbrMetallicRoughness"].get(slot)),
        "specularTexture"|"specularColorTexture"=>imported.unwrap_or(material)["extensions"]["KHR_materials_specular"].get(slot),
        "clearcoatTexture"|"clearcoatRoughnessTexture"|"clearcoatNormalTexture"=>
            imported.unwrap_or(material)["extensions"]["KHR_materials_clearcoat"].get(slot),
        _=>imported.unwrap_or(material).get(slot),
    };
    value.filter(|map|map["index"].is_null())
}
fn texture_uv(decoded:&Value,material:usize,set:u32,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let key=set.to_string();
    for part in array(&decoded["parts"])?{
        b.charge(1,c)?;
        if part["material"].as_u64()!=Some(u64::try_from(material)?){continue;}
        let positions=array(&part["vertices"])?;
        let rows=array(&part["texcoords"][key.as_str()])?;
        if rows.len()!=positions.len(){return Err("E_EXPORT: authored material map has no complete decoded UV incidence".into());}
        for uv in rows{
            b.charge(4,c)?;
            if uv.as_array().is_none_or(|v|v.len()!=2)||number(&uv[0]).is_err()||number(&uv[1]).is_err(){
                return Err("E_EXPORT: actual material map UV is not a finite decoded pair".into());
            }
        }
    }
    Ok(())
}

pub(super) fn verify_materials(expected:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_materials_with_uv(expected,decoded,&|material,set,b,c|texture_uv(decoded,material,set,b,c),b,c)
}
pub(super) fn verify_materials_with_uv(expected:&Value,decoded:&Value,uv:&dyn Fn(usize,u32,&mut Budget,&AtomicBool)->Result<()>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let observed=b.with_live_scope(|b|verify_materials_scoped(expected,decoded,uv,b,c))?;
    let amount=crate::native_program::value_bytes(&observed,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(amount)?;
    Ok(observed)
}
fn optional_material_array(value:&Value)->Result<&[Value]>{
    if value.is_null(){Ok(&[])}else{Ok(array(value)?.as_slice())}
}
fn verify_materials_scoped(expected:&Value,decoded:&Value,uv:&dyn Fn(usize,u32,&mut Budget,&AtomicBool)->Result<()>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    const MAPS:[&str;10]=["normalTexture","occlusionTexture","metallicRoughnessTexture","emissiveTexture",
        "baseColorTexture","specularTexture","specularColorTexture","clearcoatTexture","clearcoatRoughnessTexture","clearcoatNormalTexture"];
    // glTF omits an empty material catalog; absence must mean zero entries,
    // not a failed observation. Nonempty catalogs still require exact counts.
    let materials=match expected.get("materials"){Some(value)=>array(value)?.as_slice(),None=>&[]};
    let actual=optional_material_array(&decoded["document"]["materials"])?;
    if materials.len()!=actual.len(){return Err("E_EXPORT: complete native material catalog changed".into());}
    let original_doc=&expected["sourceGltf"]["document"];
    let old_textures=optional_material_array(&original_doc["textures"])?;
    let old_images=optional_material_array(&expected["sourceGltf"]["images"])?;
    let old_samplers=optional_material_array(&original_doc["samplers"])?;
    let document=&decoded["document"];let textures=optional_material_array(&document["textures"])?;let images=array(&decoded["images"])?;
    let samplers=optional_material_array(&document["samplers"])?;
    let mut maps=0usize;
    for mat in materials{
        b.charge(1,c)?;
        for slot in MAPS{maps=maps.checked_add(if map_source(mat,slot).is_some(){1}else{0}).ok_or("E_LIMIT: authored map count")?;}
    }
    let additional=maps;
    if textures.len()!=old_textures.len().checked_add(additional).ok_or("E_LIMIT: material texture catalog")?||
        images.len()!=old_images.len().checked_add(additional).ok_or("E_LIMIT: material image catalog")?||
        samplers.len()!=old_samplers.len().checked_add(maps).ok_or("E_LIMIT: material sampler catalog")?{
        return Err("E_EXPORT: dropped or unexpected material image or sampling dependencies".into());
    }
    for (index,texture) in old_textures.iter().enumerate(){
        let size=crate::native_program::value_bytes(texture,b.max_bytes,0)?;
        b.charge(size,c)?;
        if textures[index]!=*texture{return Err("E_EXPORT: inherited texture source or sampler binding changed".into());}
    }
    for (index,old) in old_samplers.iter().enumerate(){
        let size=crate::native_program::value_bytes(old,b.max_bytes,0)?;
        b.charge(size,c)?;
        if samplers[index]!=*old{return Err("E_EXPORT: inherited texture sampler changed".into());}
    }
    for (index,image) in old_images.iter().enumerate(){
        b.charge(256,c)?;
        let got=&images[index];
        if got["index"].as_u64()!=Some(u64::try_from(index)?)||got["state"]!="materialized"||
            got["sha256"]!=image["sha256"]||got["mime"]!=image["mime"]{
            return Err("E_EXPORT: embedded original material bytes or MIME changed".into());
        }
    }
    if document["extensionsRequired"]!=original_doc["extensionsRequired"]{
        return Err("E_EXPORT: required original appearance extensions changed".into());
    }
    let (mut next_texture,mut next_image,mut next_sampler)=(old_textures.len(),old_images.len(),old_samplers.len());
    b.reserve(bytes(materials.len(),std::mem::size_of::<Option<String>>())?.checked_add(bytes(maps,1024)?)
        .ok_or("E_LIMIT: material comparison receipts")?)?;
    let mut native_rgba=Vec::new();native_rgba.try_reserve_exact(materials.len())?;
    let mut observed_maps=Vec::new();observed_maps.try_reserve_exact(maps)?;
    let mut authored_transform=false;
    for (material,(original,got)) in materials.iter().zip(actual).enumerate(){
        let extent=crate::native_program::value_bytes(&original["gltf"],b.max_bytes,0)?;
        let extra=MAPS.into_iter().try_fold(0u64,|sum,slot|->Result<u64>{
            let value=map_source(original,slot);
            let parameters=value.map_or(Ok(0u64),|value|{
                ["sampler","scale","offset","rotation"].into_iter().try_fold(0u64,|sum,key|->Result<u64>{
                    let observed=crate::native_program::value_bytes(&value[key],b.max_bytes,0)?;
                    Ok(sum.checked_add(observed).ok_or("E_LIMIT: native map parameters")?)
                })
            })?;
            Ok(sum.checked_add(parameters).ok_or("E_LIMIT: native map parameter owner")?)
        })?;
        let transient=extent.checked_add(extra).and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: material comparison workspace")?;
        b.reserve(transient)?;b.charge(transient.div_ceil(4),c)?;
        let mut wanted=original.get("gltf").filter(|v|v.is_object()).cloned()
            .unwrap_or_else(||json!({"name":original["id"],"pbrMetallicRoughness":{}}));
        for (native,ordinary) in [("base_color","baseColorFactor"),("metallic","metallicFactor"),("roughness","roughnessFactor")]{
            let expected=original.get(native).or_else(||if original.get("gltf").is_none()&&native=="base_color"{original.get("baseColor")}else{None});
            if let Some(value)=expected{wanted["pbrMetallicRoughness"][ordinary]=value.clone();}
        }
        if original.get("gltf").is_none(){
            if wanted["pbrMetallicRoughness"]["metallicFactor"].is_null(){
                wanted["pbrMetallicRoughness"]["metallicFactor"]=json!(0.);
            }
            for field in ["alphaMode","alphaCutoff","doubleSided"]{
                if let Some(value)=original.get(field){wanted[field]=value.clone();}
            }
            if wanted["alphaMode"].is_null()&&wanted["pbrMetallicRoughness"]["baseColorFactor"][3].as_f64().is_some_and(|x|x<1.){
                wanted["alphaMode"]=json!("BLEND");
            }
            if original["unlit"]==true{wanted["extensions"]["KHR_materials_unlit"]=json!({});}
            if let Some(coat)=original.pointer("/extensions/KHR_materials_clearcoat"){
                wanted["extensions"]["KHR_materials_clearcoat"]=coat.clone();
            }
            if let Some(specular)=original.pointer("/extensions/KHR_materials_specular"){
                wanted["extensions"]["KHR_materials_specular"]=specular.clone();
            }
            if let Some(emission)=original.get("emissive"){
                let values=array(emission)?;
                if values.len()!=3{return Err("E_EXPORT: explicit RGB emissive authority".into());}
                let mut color=[0.;3];let mut scale=1f64;
                for (i,v) in values.iter().enumerate(){
                    color[i]=number(v)?;
                    if color[i]<0.||color[i]>f64::from(f32::MAX){return Err("E_EXPORT: native material emission exceeds the ordinary optical domain".into());}
                    scale=scale.max(color[i]);
                }
                wanted["emissiveFactor"]=json!(color.map(|channel|channel/scale));
                if scale>1.{wanted["extensions"]["KHR_materials_emissive_strength"]=json!({"emissiveStrength":scale});}
            }
        }
        if let Some(ior)=original.get("ior"){
            wanted["extensions"]["KHR_materials_ior"]=json!({"ior":crate::scene_asset::ordinary_ior(ior)?});
        }
        if wanted["extensions"]["KHR_materials_ior"]["ior"].is_null()&&
            document["extensionsUsed"].as_array().is_some_and(|rows|rows.iter().any(|v|v=="KHR_animation_pointer"))&&
            expected["timeline"]["materialChannels"]["channels"].as_array().is_some_and(|rows|
                rows.iter().any(|row|row["property"]=="dielectric-ior"&&row["material"].as_u64()==Some(material as u64))){
            wanted["extensions"]["KHR_materials_ior"]["ior"]=json!(1.5);
        }
        let mut diffuse_hash=None;
        for slot in MAPS{
            let pbr=matches!(slot,"baseColorTexture"|"metallicRoughnessTexture");
            let specular=matches!(slot,"specularTexture"|"specularColorTexture");
            let clearcoat=matches!(slot,"clearcoatTexture"|"clearcoatRoughnessTexture"|"clearcoatNormalTexture");
            let Some(source)=map_source(original,slot)else{
                if original.get("gltf").is_none(){
                    if let Some(reference)=original.get(slot){if pbr{wanted["pbrMetallicRoughness"][slot]=reference.clone();}
                        else{wanted[slot]=reference.clone();}}
                }
                continue;
            };
            let (mut info,sampler)=map_parameters(source,slot)?;
            let set=u32::try_from(info["texCoord"].as_u64().ok_or("E_EXPORT: independent map UV selector")?)?;
            authored_transform|=info.get("extensions").is_some();
            info["index"]=json!(next_texture);
            if samplers[next_sampler]!=sampler||textures[next_texture]!=json!({"source":next_image,"sampler":next_sampler}){
                return Err("E_EXPORT: actual native map image or sampler binding changed".into());
            }
            uv(material,set,b,c)?;
            let digest=compare_texture_bytes(source,&images[next_image],b,c)?;
            if slot=="baseColorTexture"{diffuse_hash=Some(digest.clone());}
            observed_maps.push(json!({"material":material,"channel":slot,"uvSet":set,
                "image":next_image,"texture":next_texture,"sampler":next_sampler,"rgbaSha256":digest}));
            if pbr{wanted["pbrMetallicRoughness"][slot]=info;}
            else if specular{wanted["extensions"]["KHR_materials_specular"][slot]=info;}
            else if clearcoat{wanted["extensions"]["KHR_materials_clearcoat"][slot]=info;}
            else{wanted[slot]=info;}
            next_texture+=1;next_image+=1;next_sampler+=1;
        }
        native_rgba.push(diffuse_hash);
        if &wanted!=got{return Err("E_EXPORT: actual material factors, channels or retained property record changed".into());}
        drop(wanted);b.release(transient);
    }
    let inherited=optional_material_array(&original_doc["extensionsUsed"])?;
    let mut extensions=inherited.iter().map(|value|value.as_str().ok_or("E_EXPORT: original extension name")).collect::<std::result::Result<Vec<_>,_>>()?;
    if authored_transform&&!extensions.contains(&"KHR_texture_transform"){extensions.push("KHR_texture_transform");}
    for material in actual{
        if let Some(names)=material["extensions"].as_object(){
            for name in names.keys(){b.charge(1,c)?;if !extensions.contains(&name.as_str()){extensions.push(name.as_str());}}
        }
    }
    let actual_extensions=optional_material_array(&document["extensionsUsed"])?;
    if actual_extensions.len()!=extensions.len()||actual_extensions.iter().zip(extensions).any(|(actual,wanted)|actual.as_str()!=Some(wanted)){
        return Err("E_EXPORT: original or authored material extension bindings changed".into());
    }
    Ok(json!({"materialCount":materials.len(),"originalImageByteDigests":old_images.len(),"nativeTexturesDecodedAndCompared":additional,
        "decodedNativeRgbaSha256ByMaterial":native_rgba,"authoredMapObservations":observed_maps,
        "scope":"material factors, embedded dependencies, actual native diffuse/normal/occlusion/metal-roughness/emission/dielectric specular texels and authored UV/sampler semantics; no scene lighting or perceptual equivalence claim"}))
}

fn skin(decoded:&Value,count_:usize,joints:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Vec<usize>>,Vec<Vec<f64>>)> {
    let a=decoded["jointSets"].as_object().ok_or("E_TYPE: actual decoded joint sets")?;let z=decoded["weightSets"].as_object().ok_or("E_TYPE: actual decoded weight sets")?;
    if a.keys().collect::<Vec<_>>()!=z.keys().collect::<Vec<_>>(){return Err("E_EXPORT: joint and weight sets differ".into());}
    if a.is_empty(){return Ok((vec![],vec![]));}let mut rows=vec![BTreeMap::<usize,f64>::new();count_];
    if a.len().checked_mul(4).is_none_or(|n|n>p.influences.checked_add(3).unwrap_or(usize::MAX)){return Err("E_LIMIT: decoded complete skin palette".into());}
    for(set,indices)in a{let _=set.parse::<usize>().map_err(|_|"E_TYPE: actual decoded influence set index")?;
        let ids=array(indices)?;let weights=array(&z[set])?;if ids.len()!=count_||weights.len()!=count_{return Err("E_EXPORT: decoded skin vertex incidence".into());}
        for(vertex,(ids,weights))in ids.iter().zip(weights).enumerate(){let ids=array(ids)?;let weights=array(weights)?;if ids.len()!=4||weights.len()!=4{return Err("E_EXPORT: actual conventional four-slot influence set".into());}
            for(id,weight)in ids.iter().zip(weights){b.charge(2,c)?;let id=count(id)?;let weight=number(weight)?;
                if weight<0.||id>=joints{return Err("E_EXPORT: actual decoded skin support".into());}if weight!=0.{*rows[vertex].entry(id).or_insert(0.)+=weight;}
            }
        }
    }
    Ok((rows.iter().map(|row|row.keys().copied().collect()).collect(),rows.iter().map(|row|row.values().copied().collect()).collect()))
}
pub(super) fn collapsed(decoded:&Value,expected:&Value,indices:&[Value],skin_indices:Vec<Vec<usize>>,skin_weights:Vec<Vec<f64>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let positions=array(&decoded["vertices"])?;let uv=array(&decoded["uv"])?;let topology_ids=array(&expected["topologyVertices"])?;
    if topology_ids.len()!=positions.len()||uv.len()!=positions.len(){return Err("E_EXPORT: actual retained seam correspondence extent".into());}
    let mut ids=BTreeMap::new();let mut vertices=Vec::<Value>::new();let mut coordinates=Vec::<Value>::new();let mut joints=Vec::new();let mut weights=Vec::new();let mut remap=Vec::new();
    for(i,id)in topology_ids.iter().enumerate(){b.charge(4,c)?;let id=count(id)?;let next=vertices.len();let selected=if let Some(&j)=ids.get(&id){
            if vertices[j]!=positions[i]||!skin_weights.is_empty()&&(weights[j]!=skin_weights[i]||joints[j]!=skin_indices[i]){return Err("E_EXPORT: one retained topology vertex acquired differing geometry or skin across a seam".into());}j
        }else{vertices.push(positions[i].clone());coordinates.push(uv[i].clone());if !skin_weights.is_empty(){joints.push(skin_indices[i].clone());weights.push(skin_weights[i].clone());}ids.insert(id,next);next};remap.push(selected);
    }
    let mut faces=Vec::new();for row in indices.chunks_exact(3){let mut face=[0usize;3];for corner in 0..3{face[corner]=*remap.get(count(&row[corner])?).ok_or("E_EXPORT: decoded triangle index")?;}faces.push(face);}
    Ok(json!({"id":expected["id"],"vertices":vertices,"triangles":faces,"uv":coordinates,"weights":weights,"joint_indices":joints,"material":decoded["material"]}))
}
// Use actual decoded displacement accessors in the topology-welded pose
// observer; never copy the native fitted displacements into the readback.
fn corrective_fields(component:&Value,part:&Value,source:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let originals=array(&component["morphTargets"])?;
    let targets=array(&part["morphTargets"])?;
    let weights=array(&part["morphWeights"])?;
    let ids=array(&component["topologyVertices"])?;
    if originals.is_empty()||originals.len()>crate::owned_skin::cap_corrective::MAX_BASIS_TERMS||targets.len()!=originals.len()||
        weights.len()!=targets.len()||weights.iter().any(|w|w.as_f64()!=Some(0.)){
        return Err("E_EXPORT: exact corrective morph basis/default weights changed".into());
    }
    let extent=bytes(ids.len(),128)?.checked_mul(u64::try_from(targets.len())?).ok_or("E_LIMIT: decoded corrective field storage")?;
    let metadata=crate::native_program::value_bytes(&component["capCorrective"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(extent.checked_add(metadata).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: decoded corrective field and authority")?)?;
    let mut fields=Vec::new();
    for (native,actual) in originals.iter().zip(targets){
        if !actual["normals"].is_null()||!actual["tangents"].is_null(){return Err("E_EXPORT: unexpected corrective shading morph".into());}
        let a=array(&actual["positions"])?;let z=array(&native["positions"])?;
        if a.len()!=ids.len()||z.len()!=ids.len(){return Err("E_BINDING: exact corrective vertex incidence".into());}
        let mut map=BTreeMap::new();let mut unique=Vec::<Value>::new();
        for (i,id) in ids.iter().enumerate(){
            b.charge(32,c)?;
            let id=count(id)?;
            equal_numbers(&a[i],&z[i],0.,b,c)?;
            let next=unique.len();
            if let Some(&j)=map.get(&id){
                if unique[j]!=a[i]{return Err("E_EXPORT: differing corrective displacement across a material seam".into());}
            }else{map.insert(id,next);unique.push(a[i].clone());}
        }
        if unique.len()!=array(&source["vertices"])?.len(){return Err("E_BINDING: corrective welded topology extent".into());}
        fields.push(json!({"positions":unique}));
    }
    source["capCorrective"]=component["capCorrective"].clone();
    source["morphTargets"]=json!(fields);source["morphWeights"]=part["morphWeights"].clone();
    Ok(())
}
fn verify_native_solid_correspondence(mesh:&Mesh,expected:&Value,requirements:&Value,decoded_solid:Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if decoded_solid.is_null(){return Ok(Value::Null);}
    let readback=b.with_live_scope(|b|->Result<Value>{
        let vertices=array(&expected["vertices"])?;
        let ids=array(&expected["topologyVertices"])?;
        if vertices.len()!=ids.len(){return Err("E_EXPORT: exact native source shell topology chart extent".into());}
        let source_size=crate::native_program::value_bytes(expected,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let scratch=source_size.checked_mul(4).and_then(|n|n.checked_add(bytes(mesh.vertices.len(),192).ok()?))
            .ok_or("E_LIMIT: simultaneous exact native and decoded solid shell state")?;
        b.reserve(scratch)?;
        let mut original=mesh.clone();
        let mut seen=BTreeMap::new();
        for (i,key) in ids.iter().enumerate(){
            b.charge(96,c)?;
            let id=count(key)?;
            let point=vector::<3>(&vertices[i])?;
            let next=seen.len();
            match seen.entry(id){
                std::collections::btree_map::Entry::Vacant(slot)=>{
                    original.vertices.get_mut(next).ok_or("E_EXPORT: larger original than decoded topological shell")?.position=point;
                    slot.insert(next);
                },
                std::collections::btree_map::Entry::Occupied(slot)=>{
                    if original.vertices[*slot.get()].position!=point{
                        return Err("E_EXPORT: exact native original shell has two points for one retained original vertex".into());
                    }
                },
            }
        }
        if seen.len()!=mesh.vertices.len(){return Err("E_EXPORT: missing retained native shell topology correspondence".into());}
        let original_topology=topology(&original,p,b,c)?;
        let original_intersections=intersections(&original,p,b,c)?;
        if original_intersections["complete"]!=true{
            return Err("E_EXPORT: exact native solid boundary is not independently separated".into());
        }
        let proof=solid_nesting::observe(&original,&original_topology,requirements,p.pairs,b,c)?;
        if proof["shells"]!=decoded_solid["shells"]{
            return Err("E_EXPORT: actual decoded cavity or inclusion changed its exact native material nesting".into());
        }
        Ok(proof)
    })?;
    let retained=crate::native_program::value_bytes(&readback,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained.checked_add(2048).ok_or("E_LIMIT: retained independently identical solid composition")?)?;
    Ok(json!({"state":"exact-native-and-decoded-material-nesting-agree","original":readback,"reopened":decoded_solid}))
}

/// Evaluate the *real decoded* default corrective geometry, with the
/// actual standard skin hierarchy when the active scene owns one.
/// An admissible byte field is not evidence that the actual active surface is
/// usable. This is intentionally not a motion or arbitrary-weight gate.
fn observe_default_morph_surface(component:&Value,part:&Value,indices:&[Value],wanted:&Value,p:&Policy,
    palette:&[SceneMatrix],skin:(&[Vec<usize>],&[Vec<f64>]),retain_positions:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<(Value,Option<Vec<Point>>)>{
    let (observed,positions)=b.with_live_scope(|b|{
        let targets=array(&part["morphTargets"])?;
        let (joint_indices,skin_weights)=skin;
        let skinned=!joint_indices.is_empty();
        if targets.is_empty()&&!(retain_positions&&skinned){return Ok((Value::Null,None));}
        let weights=if targets.is_empty(){&[][..]}else{array(&part["morphWeights"])?.as_slice()};
        if weights.len()!=targets.len(){return Err("E_EXPORT: exact actual morph control incidence".into());}
        let mut active=Vec::new();b.reserve(bytes(targets.len(),48)?)?;
        for (target,weight) in targets.iter().zip(weights){
            b.charge(16,c)?;
            let w=number(weight)? as f32;
            if w!=0.&&!target["positions"].is_null(){active.push((array(&target["positions"])?,w));}
        }
        if active.is_empty()&&!(retain_positions&&skinned){
            return Ok((json!({"state":"no-active-default-position-correction","completePoseQualification":false}),None));
        }
        let source=array(&part["vertices"])?;
        if skinned&&(palette.is_empty()||joint_indices.len()!=source.len()||skin_weights.len()!=source.len()){
            return Err("E_EXPORT: exact decoded default corrective pose and skin incidence".into());
        }
        if active.iter().any(|(rows,_)|rows.len()!=source.len()){
            return Err("E_EXPORT: actual decoded corrective target position incidence".into());
        }
        b.reserve(bytes(source.len(),768)?.checked_add(bytes(indices.len(),128)?)
            .ok_or("E_LIMIT: decoded default corrective surface workspace")?)?;
        let mut corrected=Vec::new();corrected.try_reserve_exact(source.len())?;
        let mut maximum=0f64;
        let mut minimum=[f64::INFINITY;3];let mut farthest=[f64::NEG_INFINITY;3];
        for (i,p) in source.iter().enumerate(){
            b.charge(32,c)?;
            let rest=vector::<3>(p)?;
            let mut xyz=rest.map(|x|x as f32);
            // Use independently decoded source order, weights and raw
            // accessor coefficients, with binary32 arithmetic as displayed.
            for (values,weight) in &active{
                b.charge(32,c)?;
                let coefficient=vector::<3>(&values[i])?;
                for axis in 0..3{xyz[axis]+=*weight*(coefficient[axis] as f32);}
            }
            if xyz.iter().any(|v|!v.is_finite()){
                return Err("E_EXPORT: default decoded corrective positions overflow the actual representation".into());
            }
            let mut point=xyz.map(f64::from);
            let mut rest=rest;
            if skinned{
                let ids=&joint_indices[i];let weights=&skin_weights[i];
                if ids.len()!=weights.len()||ids.is_empty(){return Err("E_EXPORT: exact actual corrective skin support".into());}
                let mut transform=[[0.;4];4];let mut sum=0.;
                for (&joint,&weight) in ids.iter().zip(weights){
                    b.charge(96,c)?;
                    let one=palette.get(joint).ok_or("E_EXPORT: actual corrective vertex references an absent joint")?;
                    if !weight.is_finite()||weight<0.{return Err("E_EXPORT: invalid independently decoded corrective skin weight".into());}
                    for col in 0..4{for row in 0..4{transform[col][row]+=one[col][row]*weight;}}
                    sum+=weight;
                }
                if !sum.is_finite()||sum<=0.{return Err("E_EXPORT: unusable independently decoded corrective skin weights".into());}
                for entry in transform.iter_mut().flatten(){*entry/=sum;}
                point=scene_position(&transform,point)?;
                rest=scene_position(&transform,rest)?;
            }
            maximum=maximum.max(length(sub(rest,point)));
            for k in 0..3{minimum[k]=minimum[k].min(point[k]);farthest[k]=farthest[k].max(point[k]);}
            corrected.push(point);
        }
        let projected=json!({"vertices":corrected,"uv":part["uv"],"material":part["material"]});
        let actual=collapsed(&projected,component,indices,vec![],vec![],b,c)?;
        let mesh=admit(&actual,wanted,0,p,b,c).map_err(|why|{
            let scope=if skinned{"posed"}else{"bind"};
            format!("E_EXPORT: inadmissible actual/default corrective {scope} surface: {why}")
        })?;
        let topology=topology(&mesh,p,b,c)?;
        declared_topology(&mesh,&topology)?;
        let overlap=intersections(&mesh,p,b,c)?;
        if overlap["complete"]!=true{return Err("E_EXPORT: actual default corrective surface intersects itself".into());}
        let mut report=json!({"state":if skinned{"observed-actual-decoded-default-skinned-corrective-surface"}
            else{"observed-actual-decoded-default-corrective-bind-surface"},
            "decodedActivePositionTargets":active.len(),"actualDecodedSkinPaletteUsed":skinned,
            "actualDecodedBoundsMetres":[minimum,farthest],
            "actualTopology":topology_value(&topology),"selfIntersection":overlap,
            "fullPosedOrArbitraryWeightQualification":false});
        report[if skinned{"maximumDecodedWorldCorrectionMetres"}else{"maximumDecodedBindDisplacementMetres"}]=json!(maximum);
        let canonical=if retain_positions{
            b.reserve(bytes(mesh.vertices.len(),std::mem::size_of::<Point>())?)?;
            let mut rows=Vec::new();rows.try_reserve_exact(mesh.vertices.len())?;
            for v in &mesh.vertices{b.charge(16,c)?;rows.push(v.position);}
            Some(rows)
        }else{None};
        Ok((report,canonical))
    })?;
    if let Some(rows)=positions.as_ref(){b.reserve(bytes(rows.capacity(),std::mem::size_of::<Point>())?)?;}
    Ok((observed,positions))
}

fn actual_edit(mesh:&Mesh,p:&Policy,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let ratio=positive(&policy["exportEditRatio"])?;let trials=count(&policy["maximumEditTrials"])?;
    if ratio>0.1||trials==0{return Err("E_TYPE: bounded local edit probe policy".into());}
    let before=topology(mesh,p,b,c)?;let mut steps=0usize;
    for vertex in 0..mesh.vertices.len(){if !mesh.vertices[vertex].active{continue;}let mut n=[0.;3];for &i in &before.incident[vertex]{n=add(n,normal(mesh,&mesh.faces[i]));}
        let norm=length(n);if !norm.is_finite()||norm==0.{continue;}let direction=scale(n,1./norm);let mut amount=mesh.target*ratio;
        while steps<trials{steps+=1;b.charge((mesh.vertices.len()*8+mesh.faces.len()*16)as u64,c)?;let after=add(mesh.vertices[vertex].position,scale(direction,amount));
            if after==mesh.vertices[vertex].position||after.iter().any(|v|!v.is_finite()){break;}
            let mut changed=mesh.clone();changed.vertices[vertex].position=after;
            let valid=before.incident[vertex].iter().all(|i|{let a=normal(mesh,&mesh.faces[*i]);let z=normal(&changed,&changed.faces[*i]);
                let al=length(a);let zl=length(z);zl.is_finite()&&zl>p.area&&dot(scale(a,1./al),scale(z,1./zl))>=p.normal_cosine});
            let candidate=if valid{match topology(&changed,p,b,c){Ok(t)=>Some(t),Err(error)if error.to_string().starts_with("E_TOPOLOGY")=>None,Err(error)=>return Err(error)}}else{None};
            if let Some(t)=candidate{if t.components==before.components&&t.genus==before.genus&&t.boundaries.len()==before.boundaries.len(){
                let proof=intersections(&changed,p,b,c)?;if proof["complete"]==true{return Ok(json!({"operation":"move-decoded-vertex","vertex":vertex,
                    "before":mesh.vertices[vertex].position,"after":after,"changedIncidentFaces":before.incident[vertex],"topology":topology_value(&t),
                    "selfIntersection":proof,"attempts":steps,"scope":"local coordinate edit of a private independently decoded copy; original result unchanged"}));}
            }}
            amount*=0.5;
        }
        if steps==trials{break;}
    }
    Err("E_UNACCEPTED: actual decoded asset did not admit its bounded local editing probe".into())
}

// A GLB can retain all mesh accessors yet render nothing (a missing scene
// binding), render an extra instance, place a component elsewhere, or omit
// its skin. Inspect the decoded active scene, not just the mesh catalog.
type SceneMatrix=[[f64;4];4];
const IDENTITY_SCENE:SceneMatrix=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
#[derive(Debug)]
struct SceneInstances{worlds:Vec<SceneMatrix>,world_roots:usize}

fn scene_matrix(value:&Value)->Result<SceneMatrix>{
    let rows=array(value)?;
    if rows.len()!=4{return Err("E_EXPORT: exact decoded 4 by 4 transform".into());}
    let matrix=[vector(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?,vector(&rows[3])?];
    if [matrix[0][3],matrix[1][3],matrix[2][3],matrix[3][3]]!=[0.,0.,0.,1.]{
        return Err("E_EXPORT: independently observed rest geometry requires an affine node frame".into());
    }
    Ok(matrix)
}
fn compose_scene_matrix(parent:SceneMatrix,child:SceneMatrix)->Result<SceneMatrix>{
    let world:SceneMatrix=std::array::from_fn(|column|std::array::from_fn(|row|
        (0..4).map(|i|parent[i][row]*child[column][i]).sum()));
    for value in world.iter().flatten(){if !value.is_finite()||value.abs()>f64::from(f32::MAX){
        return Err("E_EXPORT: nonrepresentable decoded composed rest transform".into());
    }}
    let axis=|i:usize|[world[i][0],world[i][1],world[i][2]];
    let orientation=dot(axis(0),cross(axis(1),axis(2)));
    if !orientation.is_finite()||orientation==0.{return Err("E_EXPORT: singular active decoded rest geometry".into());}
    Ok(world)
}

fn scene_position(world:&SceneMatrix,point:Point)->Result<Point>{
    let [x,y,z]=point;
    let result:Point=std::array::from_fn(|row|world[0][row]*x+world[1][row]*y+world[2][row]*z+world[3][row]);
    if result.iter().any(|v|!v.is_finite()||v.abs()>f64::from(f32::MAX)){
        return Err("E_EXPORT: active decoded rest geometry exceeds the represented frame".into());
    }
    Ok(result)
}

fn decoded_default_skin_palette(decoded:&Value,count_:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<SceneMatrix>>{
    b.with_live_scope(|b|{
        let nodes=array(&decoded["nodes"])?;let skins=array(&decoded["skins"])?;
        let skin=skins.first().filter(|_|skins.len()==1).ok_or("E_EXPORT: actual decoded corrective scene skin")?;
        let ids=array(&skin["joints"])?;let inverse=array(&skin["inverseBindMatrices"])?;
        if count_==0||ids.len()!=count_||inverse.len()!=count_{
            return Err("E_EXPORT: actual decoded joint palette and inverse bind incidence".into());
        }
        b.reserve(bytes(nodes.len(),160)?.checked_add(bytes(count_,768)?)
            .ok_or("E_LIMIT: decoded default skin hierarchy and matrix workspace")?)?;
        let mut index=BTreeMap::new();
        for (i,node) in ids.iter().enumerate(){
            b.charge(24,c)?;
            let id=count(node)?;
            if id>=nodes.len()||index.insert(id,i).is_some(){
                return Err("E_EXPORT: exact distinct decoded skin joint node identity".into());
            }
        }
        let doc=&decoded["document"];
        let scene=array(&doc["scenes"])?.get(count(&doc["scene"])?).ok_or("E_EXPORT: active default skin scene")?;
        let mut roots=BTreeSet::new();
        for root in array(&scene["nodes"])?{b.charge(16,c)?;roots.insert(count(root)?);}
        let mut children=vec![Vec::<usize>::new();count_];let mut parents=vec![None;count_];
        for (owner,node) in nodes.iter().enumerate(){
            b.charge(24,c)?;
            for child in array(&node["children"])?{
                b.charge(32,c)?;
                let Some(&j)=index.get(&count(child)?)else{continue;};
                let parent=*index.get(&owner).ok_or("E_EXPORT: decoded corrective joint belongs to an unattested foreign hierarchy")?;
                if parents[j].replace(parent).is_some(){
                    return Err("E_EXPORT: actual decoded corrective joint has multiple parents".into());
                }
                children[parent].push(j);
            }
        }
        let mut local=Vec::new();let mut binds=Vec::new();let mut ready=VecDeque::new();
        local.try_reserve_exact(count_)?;binds.try_reserve_exact(count_)?;
        for (i,node) in ids.iter().enumerate(){
            b.charge(192,c)?;
            let id=count(node)?;
            if parents[i].is_none(){
                if !roots.contains(&id){return Err("E_EXPORT: decoded corrective joint subtree is not in the active scene".into());}
                ready.push_back(i);
            }else if roots.contains(&id){return Err("E_EXPORT: relisted nonroot decoded corrective joint".into());}
            let node=&nodes[id];
            if node["matrixLayout"]!="column-major"{return Err("E_EXPORT: actual decoded corrective joint frame layout".into());}
            local.push(scene_matrix(&node["matrix"])?);
            let raw=array(&inverse[i])?;
            if raw.len()!=16{return Err("E_EXPORT: actual binary inverse binds must have sixteen coefficients".into());}
            let mut matrix=IDENTITY_SCENE;
            for k in 0..16{matrix[k/4][k%4]=number(&raw[k])?;}
            if [matrix[0][3],matrix[1][3],matrix[2][3],matrix[3][3]]!=[0.,0.,0.,1.]{
                return Err("E_EXPORT: actual corrective skin inverse bind is not affine".into());
            }
            binds.push(matrix);
        }
        let mut world=vec![IDENTITY_SCENE;count_];let mut palette=vec![IDENTITY_SCENE;count_];
        let mut visited=0usize;
        while let Some(i)=ready.pop_front(){
            b.charge(256,c)?;
            world[i]=compose_scene_matrix(parents[i].map(|p|world[p]).unwrap_or(IDENTITY_SCENE),local[i])?;
            palette[i]=compose_scene_matrix(world[i],binds[i])?;
            visited+=1;
            ready.extend(children[i].iter().copied());
        }
        if visited!=count_{return Err("E_EXPORT: decoded default skin contains an ungrounded or cyclic joint chain".into());}
        Ok(palette)
    })
}

fn qualified_component_frame(expected:&Value,node:&Value,wire:&Value,ordinary:bool,b:&mut Budget,c:&AtomicBool)->Result<SceneMatrix>{
    let used=scene_matrix(&node["matrix"])?;
    if !ordinary{
        if used!=IDENTITY_SCENE{return Err("E_EXPORT: decoded world-root base frame changed".into());}
        return Ok(used);
    }
    if node["matrixLayout"]!="column-major"{return Err("E_EXPORT: explicit conventional frame axis convention".into());}
    if let Some(value)=crate::scene_asset::component_pose::Trs::rest(expected)?{
        if !wire["matrix"].is_null(){return Err("E_EXPORT: ordinary retained local TRS replaced by a matrix".into());}
        for (key,values,default) in [("translation",&value.translation[..],&[0f32,0.,0.][..]),
            ("rotation",&value.rotation[..],&[0f32,0.,0.,1.][..]),("scale",&value.scale[..],&[1f32,1.,1.][..])]{
            b.charge(32,c)?;
            if wire[key].is_null(){
                if values!=default{return Err("E_EXPORT: authored local TRS disappeared from the conventional node".into());}
            }else{
                let got=array(&wire[key])?;
                if got.len()!=values.len()||got.iter().zip(values).any(|(actual,expected)|actual.as_f64().map(|n|n as f32)!=Some(*expected)){
                    return Err("E_EXPORT: authored local TRS differs from the actual conventional node".into());
                }
            }
            equal_numbers(&node[key],&json!(values),0.,b,c)?;
        }
        let direct=gltf::scene::Transform::Decomposed{translation:value.translation,rotation:value.rotation,scale:value.scale}.matrix();
        if used.map(|col|col.map(|v|v as f32))!=direct{
            return Err("E_EXPORT: active local matrix disagrees with actual verified standard TRS".into());
        }
    }else if !expected["transform"].is_null(){
        let rows=array(&expected["transform"])?;
        if rows.len()!=4{return Err("E_EXPORT: native authored matrix extent".into());}
        let parsed:SceneMatrix=[vector(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?,vector(&rows[3])?];
        let authored=if expected["matrixConvention"]=="column-major"{parsed}else{
            std::array::from_fn(|i|std::array::from_fn(|j|parsed[j][i]))
        }.map(|col|col.map(|v|f64::from(v as f32)));
        // A decoded TRS decomposition is not the original editable affine
        // matrix authority. Compare both exact source wire and readback.
        if used!=authored{return Err("E_EXPORT: independently decoded authored local affine frame changed".into());}
        let entries=array(&wire["matrix"])?;
        if entries.len()!=16{return Err("E_EXPORT: original local affine matrix record missing".into());}
        for (actual,expected) in entries.iter().zip(authored.iter().flatten()){
            b.charge(4,c)?;
            if actual.as_f64().map(|v|f64::from(v as f32))!=Some(*expected){return Err("E_EXPORT: actual authored affine wire differs".into());}
        }
    }else{
        if used!=IDENTITY_SCENE{return Err("E_EXPORT: unattested ordinary component rest override".into());}
        if !wire["matrix"].is_null(){
            let entries=array(&wire["matrix"])?;
            if entries.len()!=16||entries.iter().zip(IDENTITY_SCENE.iter().flatten()).any(|(v,n)|v.as_f64()!=Some(*n)){
                return Err("E_EXPORT: unattested ordinary component on-wire matrix".into());
            }
        }else{
            for (key,default) in [("translation",json!([0,0,0])),("rotation",json!([0,0,0,1])),("scale",json!([1,1,1]))]{
                if !wire[key].is_null(){equal_numbers(&wire[key],&default,0.,b,c)?;}
            }
        }
    }
    Ok(used)
}

fn active_scene_instances(decoded:&Value,components:&[Value],joint_count:usize,b:&mut Budget,c:&AtomicBool)->Result<SceneInstances>{
    let nodes=array(&decoded["nodes"])?;
    let document=&decoded["document"];
    let scene_index=count(&document["scene"])?;
    let scene=array(&document["scenes"])?.get(scene_index).ok_or("E_EXPORT: active scene index")?;
    let roots=array(&scene["nodes"])?;
    let expected_nodes=components.len().checked_add(joint_count).ok_or("E_LIMIT: decoded scene instance count")?;
    let ordinary=components.iter().any(|v|!v["parentComponent"].is_null()||!v["nodeTransform"].is_null()||!v["transform"].is_null());
    if nodes.len()<expected_nodes||roots.len()>nodes.len()||!ordinary&&nodes.len()!=expected_nodes{
        return Err("E_EXPORT: extra or missing decoded scene node".into());
    }
    let scratch=bytes(nodes.len(),256)?.checked_add(bytes(components.len(),512)?).ok_or("E_LIMIT: decoded scene traversal scratch")?;
    b.reserve(scratch)?;
    let result=(||->Result<SceneInstances>{
        let mut stack=Vec::new();stack.try_reserve_exact(nodes.len())?;
        let mut seen=vec![false;nodes.len()];let mut instances=vec![None;components.len()];
        let graph=if ordinary{crate::scene_asset::component_pose::Hierarchy::read(&components.iter().collect::<Vec<_>>(),|n|b.charge(n,c))?}else{None};
        let enqueue=|index:usize,parent:Option<usize>,world:SceneMatrix,stack:&mut Vec<(usize,Option<usize>,SceneMatrix)>,seen:&mut[bool]|->Result<()>{
            let visited=seen.get_mut(index).ok_or("E_EXPORT: active scene references missing node")?;
            if *visited{return Err("E_EXPORT: active scene repeats or cyclically instances a node".into());}
            *visited=true;stack.push((index,parent,world));Ok(())
        };
        let mut world_roots=0;
        for root in roots{b.charge(1,c)?;enqueue(count(root)?,None,IDENTITY_SCENE,&mut stack,&mut seen)?;}
        while let Some((index,parent,parent_world))=stack.pop(){
            b.charge(240,c)?;
            let node=&nodes[index];let wire=&document["nodes"][index];
            if node["index"].as_u64()!=Some(index as u64){return Err("E_EXPORT: decoded scene node index mismatch".into());}
            let world=if !node["mesh"].is_null(){
                let mesh=count(&node["mesh"])?;
                let expected=components.get(mesh).ok_or("E_EXPORT: active scene references a foreign mesh")?;
                let expected_parent=graph.as_ref().and_then(|v|v.parents[mesh]);
                if parent!=expected_parent||instances[mesh].is_some()||node["name"]!=expected["id"]||
                    ordinary&&(index!=mesh||wire["mesh"]!=node["mesh"]){
                    return Err("E_EXPORT: actual decoded component placement or stable identity differs".into());
                }
                let local=qualified_component_frame(expected,node,wire,ordinary,b,c)?;
                let world=compose_scene_matrix(parent_world,local)?;
                if parent.is_none(){world_roots+=1;}
                if !node["weights"].is_null()||!wire["weights"].is_null(){
                    return Err("E_EXPORT: active scene overrides the owned mesh morph defaults".into());
                }
                let skinned=array(&expected["joint_indices"])?.iter().any(|row|row.as_array().is_some_and(|r|!r.is_empty()));
                if (skinned&&(joint_count==0||node["skin"].as_u64()!=Some(0)))||(!skinned&&!node["skin"].is_null())||
                    skinned&&(world!=IDENTITY_SCENE||parent.is_some()){
                    return Err("E_EXPORT: actual scene instance competes with the owned skin frame".into());
                }
                instances[mesh]=Some(world);world
            }else{
                if !node["skin"].is_null(){return Err("E_EXPORT: skin on non-mesh scene node".into());}
                if index>=expected_nodes&&(!ordinary||parent.is_some()||
                    wire["camera"].is_null()&&wire.pointer("/extensions/KHR_lights_punctual/light").is_none()){
                    return Err("E_EXPORT: extra active node has no admitted conventional view or lighting role".into());
                }
                parent_world
            };
            let children=array(&node["children"])?;
            if ordinary{
                let encoded=if wire["children"].is_null(){&[][..]}else{array(&wire["children"])?.as_slice()};
                if children.as_slice()!=encoded{return Err("E_EXPORT: encoded scene links differ from their active traversal".into());}
            }
            for child in children{b.charge(1,c)?;enqueue(count(child)?,Some(index),world,&mut stack,&mut seen)?;}
        }
        if seen.iter().any(|v|!*v)||instances.iter().any(Option::is_none){
            return Err("E_EXPORT: prepared components or rig are unreachable from the decoded active scene".into());
        }
        let worlds=instances.into_iter().collect::<Option<Vec<_>>>().ok_or("E_EXPORT: independently composed rest worlds")?;
        Ok(SceneInstances{worlds,world_roots})
    })();
    b.release(scratch);
    if let Ok(value)=&result{b.reserve(bytes(value.worlds.capacity(),std::mem::size_of::<SceneMatrix>())?)?;}
    result
}

type SceneTriangle=([[f64;3];3],[usize;3],usize,usize);
#[path="owned_surface_port_observation.rs"]mod assembly_ports;
#[path="owned_surface_rational_observation.rs"]mod rational_surface;

fn cross_instance_observation(rows:&[SceneTriangle],p:&Policy,observe_relations:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(rows.len()as u64,c)?;
    let memory=bytes(rows.len(),std::mem::size_of::<[usize;3]>()+std::mem::size_of::<usize>())?;
    b.reserve(memory)?;
    let result=(||->Result<Value>{
        let mut ids=Vec::new();ids.try_reserve_exact(rows.len())?;
        let mut ownership=Vec::new();ownership.try_reserve_exact(rows.len())?;
        for (_,indices,owner,_) in rows{b.charge(1,c)?;ids.push(*indices);ownership.push(*owner);}
        let tree=crate::native_geometry::Bvh::build(rows.len(),8,|index|Ok(rows[index].0),b,c)?;
        let result=tree.cross_surface_intersections(&ids,&ownership,p.pairs,1,b,c);
        // Where physically feasible retain the complete sparse actual part
        // relation graph, not merely the first intersecting face witness.
        // This is independently reopened output geometry, not a decoded
        // candidate's proposed relation or an inferred contact intention.
        let mut relations=Value::Null;
        if observe_relations&&result.is_ok(){
            let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/4);
            let graph=tree.cross_transverse_relation_counts(&ids,&ownership,p.pairs,b,c);
            b.max_work=limit;
            match graph{
                Ok(v)=>relations=v,
                Err(e) if ["E_RESOURCE","E_LIMIT","E_BUDGET"].iter().any(|code|e.to_string().contains(code))=>{},
                Err(e)=>{b.release(tree.resident_bytes());return Err(e)}
            }
        }
        b.release(tree.resident_bytes());drop(tree);
        let(tested,found)=result?;
        let witness=found.first().map(|pair|pair.map(|index|[rows[index].2,rows[index].3]));
        Ok(json!({"state":if witness.is_some(){"interaction-observed"}else{"no-boundary-intersection-observed"},
            "testedPairs":tested,"boundaryEnumerationComplete":witness.is_none(),
            "firstWitnessComponentAndFaceIndices":witness,"actualReopenedTransverseRelations":relations,
            "scope":"independently decoded active base triangles in the actual composed rest-scene frame; no pose, intent or solid containment claim"}))
    })();
    b.release(memory);result
}

// Reassemble the actual decoded primitive index streams in the original
// native face order. Neither a copied face tag nor the encoder's partition
// constitutes evidence. Every actual index and material is consumed exactly
// once, and all partitions must address the same decoded vertex domain.
fn material_partition<'a>(component:&Value,parts:&[&'a Value],b:&mut Budget,c:&AtomicBool)->Result<(&'a Value,Vec<Value>)>{
    let baseline=*parts.first().ok_or("E_EXPORT: independent component has no decoded triangles")?;
    let triangles=array(&component["triangles"])?;
    if parts.len()>triangles.len(){return Err("E_EXPORT: excess decoded material partitions".into());}
    let assignments=if component["faceMaterials"].is_null(){None}else{
        Some(component["faceMaterials"].as_array().filter(|v|v.len()==triangles.len()).ok_or("E_EXPORT: incomplete expected material assignments")?)
    };
    let material=|value:&Value|->Result<Option<u64>>{
        if value.is_null(){Ok(None)}else{Ok(Some(value.as_u64().ok_or("E_EXPORT: actual material index")?))}
    };
    let mut groups=BTreeMap::new();
    for (number,part) in parts.iter().copied().enumerate(){
        b.charge(1,c)?;
        if part["primitive"].as_u64()!=Some(u64::try_from(number)?)||part["mode"]!="Triangles"{
            return Err("E_EXPORT: exact decoded material primitive incidence".into());}
        let indices=array(&part["indices"])?;
        if indices.is_empty()||indices.len()%3!=0||groups.insert(material(&part["material"])?,(indices.as_slice(),0usize)).is_some(){
            return Err("E_EXPORT: duplicate or empty decoded material primitive".into());}
        if number>0{
            for key in ["vertices","normals","uv","texcoords","colors","tangents","jointSets","weightSets","morphTargets","morphWeights"]{
                let extent=crate::native_program::value_bytes(&part[key],b.max_bytes,0)?;
                b.charge(extent.div_ceil(8)+1,c)?;
                if part[key]!=baseline[key]{return Err("E_EXPORT: one material primitive changed the common vertex domain".into());}
            }
        }
    }
    let count=triangles.len().checked_mul(3).ok_or("E_LIMIT: decoded surface index extent")?;
    b.reserve(bytes(count,std::mem::size_of::<Value>())?)?;
    let mut reordered=Vec::new();reordered.try_reserve_exact(count)?;
    for (face,source) in triangles.iter().enumerate(){
        b.charge(8,c)?;
        let wanted=material(assignments.map_or(&component["material"],|v|&v[face]))?;
        let (indices,offset)=groups.get_mut(&wanted).ok_or("E_EXPORT: intended native face material is absent from decoded primitives")?;
        let next=offset.checked_add(3).ok_or("E_LIMIT: actual decoded material index offset")?;
        let row=indices.get(*offset..next).ok_or("E_EXPORT: decoded material partition lost faces")?;
        if row!=array(source)?.as_slice(){return Err("E_EXPORT: decoded face incidence or material assignment changed".into());}
        reordered.extend_from_slice(row);*offset=next;
    }
    if groups.values().any(|(indices,consumed)|*consumed!=indices.len()){
        return Err("E_EXPORT: unused, duplicated or wrongly assigned decoded faces".into());
    }
    Ok((baseline,reordered))
}

struct DecodedDomain{closed:bool,first:usize,end:usize,representatives:Vec<(usize,Point)>}
fn decoded_domain(mesh:&Mesh,topology:&Topology,first:usize,end:usize,
    position:impl Fn(usize)->Result<Point>,b:&mut Budget,c:&AtomicBool)->Result<DecodedDomain>{
    let baseline=b.live_bytes;
    let result=(||->Result<DecodedDomain>{
        b.reserve(bytes(mesh.vertices.len(),16)?.checked_add(bytes(topology.components,64)?).ok_or("E_LIMIT: decoded solid connectivity scratch")?)?;
        let mut visited=vec![false;mesh.vertices.len()];let mut pending=Vec::new();pending.try_reserve_exact(mesh.vertices.len())?;
        let mut representatives=Vec::new();representatives.try_reserve_exact(topology.components)?;
        for (root,vertex) in mesh.vertices.iter().enumerate(){
            b.charge(1,c)?;if visited[root]||!vertex.active{continue;}
            representatives.push((root,position(root)?));visited[root]=true;pending.push(root);
            while let Some(i)=pending.pop(){
                b.charge(1,c)?;
                for &other in &topology.neighbors[i]{
                    b.charge(1,c)?;
                    if !visited[other]{visited[other]=true;pending.push(other);}
                }
            }
        }
        if representatives.len()!=topology.components{return Err("E_INVARIANT: independent decoded connected shell enumeration".into());}
        Ok(DecodedDomain{closed:topology.boundaries.is_empty(),first,end,representatives})
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(bytes(value.representatives.capacity(),std::mem::size_of::<(usize,Point)>())?)?;}
    result
}
fn decoded_containment(rows:&[SceneTriangle],domains:&[DecodedDomain],boundary:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use crate::native_geometry::ShellLocation;
    if boundary["state"]!="no-boundary-intersection-observed"{
        return Ok(json!({"state":"unresolved-distinct-boundaries-not-separated","relations":[]}));
    }
    let directions=[[1.,0.4375,0.3125],[0.25,1.,-0.1875],[-0.625,0.375,1.],[-1.,0.125,-0.75],[0.375,-1.,0.5625]];
    let mut relations=Vec::new();let mut inside=false;let mut ambiguous=false;let mut probes=0usize;
    for (target,domain) in domains.iter().enumerate(){
        b.charge(1,c)?;
        if !domain.closed{continue;}
        let count=domain.end.checked_sub(domain.first).ok_or("E_INVARIANT: actual decoded target triangle range")?;
        let target_rows=rows.get(domain.first..domain.end).ok_or("E_INVARIANT: actual decoded target triangle slice")?;
        let tree=crate::native_geometry::Bvh::build(count,8,|i|Ok(target_rows[i].0),b,c)?;
        let observed=(||->Result<()>{
            for (source,other) in domains.iter().enumerate(){
                if source==target{continue;}
                for (shell,&(vertex,query)) in other.representatives.iter().enumerate(){
                    probes=probes.checked_add(1).filter(|n|*n<=p.pairs).ok_or("E_LIMIT: complete decoded containment query count")?;
                    let (whereabouts,attempts)=tree.strict_shell_location(query,&directions,b,c)?;
                    inside|=whereabouts==ShellLocation::Inside;ambiguous|=whereabouts==ShellLocation::Unresolved;
                    b.reserve(1024)?;
                    relations.push(json!({"sourceComponentIndex":source,"sourceConnectedShell":shell,"targetComponentIndex":target,
                        "sourceRepresentativeVertex":vertex,"raysTried":attempts,"location":match whereabouts{
                            ShellLocation::Inside=>"inside",ShellLocation::Outside=>"outside",ShellLocation::Unresolved=>"unresolved"}}));
                }
            }
            Ok(())
        })();
        b.release(tree.resident_bytes());drop(tree);observed?;
    }
    Ok(json!({"state":if ambiguous{"partially-unresolved"}else if inside{"interior-relation-observed"}
        else if probes>0{"all-checked-connected-shells-outside"}else{"not-applicable-no-candidate-closed-target"},
        "rule":"exact even/odd ray parity in independently reopened base geometry",
        "scope":"observed nested component shells; no physical-solid declaration or author-intent inference","relations":relations}))
}

#[path="owned_surface_feature_refinement.rs"]mod protected_feature_refinement;
#[path="owned_surface_morph_refinement.rs"]mod position_morph_refinement;
#[path="owned_surface_attribute_refinement.rs"]mod split_attribute_refinement;
#[path="owned_surface_diagonal_points.rs"]mod diagonal_points;
#[path="owned_surface_diagonal_fields.rs"]mod diagonal_fields;

pub fn verify_export(expected:&Value,decoded:&Value,requirements:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_export_with_evidence(expected,decoded,requirements,policy,&Value::Null,&Value::Null,&Value::Null,&Value::Null,b,c)
}
pub(super) fn verify_export_with_evidence(expected:&Value,decoded:&Value,requirements:&Value,policy:&Value,open_depth:&Value,closed_depth:&Value,trim:&Value,decoded_cap:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;let p=Policy::read(policy)?;let coordinate_error=tolerance(policy,"maximumExportCoordinateError")?;
    let normal_error=tolerance(policy,"maximumExportNormalError")?;let uv_error=tolerance(policy,"maximumExportUVError")?;let weight_error=tolerance(policy,"maximumExportWeightError")?;
    let source_bytes=crate::native_program::value_bytes(decoded,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(source_bytes.checked_add(1).ok_or("E_LIMIT: actual decoded surface scan")?,c)?;
    let baseline=b.live_bytes;let mut export_workspace=p.clone();export_workspace.vertices=p.output_vertices;b.reserve(export_workspace.workspace(source_bytes)?)?;
    let result=(||->Result<Value>{
        use crate::owned_codec::character_diffuse;
        let projection=character_diffuse::project(expected,b,c)?;
        let expected=projection.as_ref().unwrap_or(expected);
        if projection.is_some()&&decoded["document"]["extras"][character_diffuse::OUTPUT]!=expected["extras"][character_diffuse::OUTPUT]{
            return Err("E_EXPORT: frozen native diffuse projection declaration differs on actual conventional readback".into());
        }
        let components=array(&expected["components"])?;let parts=array(&decoded["parts"])?;
        if components.len()>p.components||parts.len()<components.len()||array(&decoded["document"]["meshes"])?.len()!=components.len(){
            return Err("E_EXPORT: every actual component must survive as exactly one conventional mesh".into());}
        b.reserve(bytes(parts.len(),std::mem::size_of::<&Value>())?.checked_add(bytes(components.len(),128)?)
            .ok_or("E_LIMIT: decoded mesh partition map")?)?;
        let mut per_mesh=vec![Vec::<&Value>::new();components.len()];
        for part in parts{
            b.charge(1,c)?;
            per_mesh.get_mut(count(&part["mesh"])?).ok_or("E_EXPORT: unexpected decoded mesh partition")?.push(part);
        }
        if decoded.pointer("/document/extras/asterionSurfaceCorrespondence")!=expected.pointer("/extras/asterionSurfaceCorrespondence"){
            return Err("E_EXPORT: actual native seam/source correspondences did not survive the conventional container".into());}
        let rational_recipe=&requirements["verifyAuthoredRationalAssembly"];
        if !rational_recipe.is_null()&&(
            rational_recipe!=&expected["extras"]["asterionAxisAssembly"]["nativeInputs"]||
            rational_recipe!=&decoded["document"]["extras"]["asterionAxisAssembly"]["nativeInputs"]){
            return Err("E_EXPORT: actual rational assembly controls were lost or substituted".into());
        }
        let diagonal_envelope=&expected["extras"]["asterionDiagonalMaterialPoints"];
        if decoded["document"]["extras"]["asterionDiagonalMaterialPoints"]!=*diagonal_envelope{
            return Err("E_EXPORT: exact diagonal material-point authority omitted or substituted".into());
        }
        let mut seen_diagonal_points=BTreeSet::new();
        let diagonal_fields_envelope=&expected["extras"]["asterionDiagonalFields"];
        if decoded["document"]["extras"]["asterionDiagonalFields"]!=*diagonal_fields_envelope{
            return Err("E_EXPORT: retained diagonal field domains omitted or substituted".into());
        }
        let mut observed_diagonal_fields=0usize;
        let mut depth_rows=BTreeMap::new();
        if !open_depth.is_null(){
            if open_depth["schema"]!="asterion.open-depth-export-evidence/1"{return Err("E_TYPE: actual retained open-depth export witnesses".into());}
            for row in array(&open_depth["components"])?{
                b.charge(16,c)?;b.reserve(128)?;
                let id=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: open-depth component binding")?;
                if depth_rows.insert(id,row).is_some(){return Err("E_BINDING: repeated final open-depth component".into());}
            }
        }
        let mut closed_depth_rows=BTreeMap::new();
        if !closed_depth.is_null(){
            if closed_depth["schema"]!="asterion.closed-depth-export-evidence/1"||expected["lengthUnit"]!="m"{
                return Err("E_TYPE: original closed-depth verification requires the retained metric witness".into());
            }
            for row in array(&closed_depth["components"])?{
                b.charge(16,c)?;b.reserve(128)?;
                let id=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: closed-depth component binding")?;
                if depth_rows.contains_key(id)||closed_depth_rows.insert(id,row).is_some(){
                    return Err("E_BINDING: repeated final depth component record".into());
                }
            }
        }
        let mut trim_pending=!trim.is_null();
        if trim_pending&&expected["lengthUnit"]!="m"{return Err("E_BINDING: final trim verification needs a metric native asset".into());}
        if trim["schema"]=="asterion.native-contained-solid-difference/1"&&
            (decoded.pointer("/document/extras/asterionSolidDifference")!=Some(trim)||
             expected.pointer("/extras/asterionSolidDifference")!=Some(trim)){
            return Err("E_EXPORT: conventional solid difference lost its exact source witness".into());
        }
        let boolean_witness=match trim["schema"].as_str(){
            Some("asterion.native-rectilinear-solid-boolean/1")=>Some("asterionRectilinearBoolean"),
            Some("asterion.native-planar-solid-boolean/1")=>Some("asterionPlanarSolidBoolean"),
            _=>None,
        };
        if let Some(key)=boolean_witness{
            let retained=expected["extras"].get(key).ok_or("E_BINDING: original solid Boolean witness")?;
            if decoded["document"]["extras"].get(key)!=Some(retained){
                return Err("E_EXPORT: conventional solid Boolean omitted its retained source geometry witness".into());
            }
            let facts=retained.as_object().ok_or("E_BINDING: actual Boolean geometry witness")?;
            let proof_inputs=if facts.contains_key("protectedTargetAuthority"){
                if trim["originalRequirements"].is_null(){return Err("E_BINDING: exact prior protected surface requirements absent".into());}
                2
            }else{1};
            if trim.as_object().is_none_or(|value|value.len()!=facts.len()+proof_inputs)||facts.iter().any(|(key,value)|trim.get(key)!=Some(value)){
                return Err("E_BINDING: solid Boolean verification input does not match the retained source witness".into());
            }
        }
        let material_observation=verify_materials(expected,decoded,b,c)?;
        let mut cap_labels=Vec::new();let mut required_measured_caps=Vec::new();
        if !decoded_cap.is_null(){
            let cuts=if trim["schema"]=="asterion.native-convex-solid-trim/1"{array(&trim["planes"])?.as_slice()}
                else{std::slice::from_ref(trim)};
            for cut in cuts{
                b.charge(8,c)?;
                if !cut["cap"]["rigAttachment"].is_null(){
                    let role=cut["cap"]["faceLabel"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact rigged cap face label")?;
                    b.reserve(u64::try_from(role.len())?.checked_add(128).ok_or("E_LIMIT: decoded cap role admission")?)?;
                    let required=&cut["cap"]["requireHeldOutInteriorMeasurements"];
                    if !required.is_null()&&required.as_bool().is_none(){
                        return Err("E_TYPE: explicit held-out cap interior evidence gate".into());
                    }
                    if required==true{
                        b.reserve(u64::try_from(role.len())?+128)?;
                        let fit=&cut["cap"]["interiorDeformationFit"];
                        if fit.is_null(){required_measured_caps.push(json!(role));}
                        else{
                            let anchors=array(&fit["anchors"])?;
                            b.reserve(bytes(anchors.len(),512)?)?;
                            let mut points=Vec::new();
                            for anchor in anchors{
                                b.charge(8,c)?;
                                if anchor["bindPointMeters"].as_array().is_none_or(|v|v.len()!=3){
                                    return Err("E_BINDING: exact retained fitted cap material coordinate".into());
                                }
                                points.push(&anchor["bindPointMeters"]);
                            }
                            required_measured_caps.push(json!({"role":role,"points":points}));
                        }
                    }
                    cap_labels.push(json!(role));
                }else if !cut["cap"]["requireHeldOutInteriorMeasurements"].is_null(){
                    return Err("E_SCOPE: cap interior deformation observations require a retained articulated attachment".into());
                }
            }
        }
        let corrective=&expected["extras"]["asterionCapCorrective"];
        if decoded["document"]["extras"]["asterionCapCorrective"]!=*corrective{
            return Err("E_BINDING: conventional cap corrective authority changed".into());
        }
        let mut corrective_count=0usize;
        for component in components{
            if component["capCorrective"].is_null(){continue;}
            corrective_count+=1;
            let fit=&trim["cap"]["interiorDeformationFit"];
            if &component["capCorrective"]!=corrective||component["id"]!=trim["component"]||
                fit["schema"]!=crate::owned_skin::cap_corrective::FIT_SCHEMA||
                trim["cap"]["requireHeldOutInteriorMeasurements"]!=true||
                crate::owned_skin::cap_corrective::envelope(fit,&trim["cap"]["faceLabel"])!=*corrective||
                decoded_cap["policy"]["continuousCapPoseChecks"]["schema"]!="asterion.native-decoded-cap-directed-trs-path-proof/1"{
                return Err("E_BINDING: actual corrective field must reopen with the signed original cap, held-out bank and directed path authority".into());
            }
        }
        if corrective_count!=usize::from(!corrective.is_null()){return Err("E_BINDING: unique actual cap corrective component".into());}
        let mut decoded_pose_target=None;
        let mut reports=Vec::new();let joints=array(&expected["joints"])?;
        let instance_frames=active_scene_instances(decoded,components,joints.len(),b,c)?;
        let active_instances=instance_frames.worlds.len();
        let mut needs_corrective_skin=false;let mut any_skin=false;let mut any_default_positions=false;
        for (component,primitive) in components.iter().zip(&per_mesh){
            b.charge(16,c)?;
            let skinned=component["joint_indices"].as_array().is_some_and(|v|!v.is_empty());
            any_skin|=skinned;
            if let Some((targets,weights))=primitive.first().and_then(|part|
                part["morphTargets"].as_array().zip(part["morphWeights"].as_array())){
                b.charge(bytes(targets.len(),16)?,c)?;
                if targets.iter().zip(weights).any(|(target,weight)|!target["positions"].is_null()&&weight.as_f64().is_some_and(|v|v!=0.)){
                    any_default_positions=true;needs_corrective_skin|=skinned;
                }
            }
        }
        let inspect_default_scene=active_instances>1&&(any_default_positions||any_skin);
        let default_skin=if needs_corrective_skin||(inspect_default_scene&&any_skin){
            let palette=decoded_default_skin_palette(decoded,joints.len(),b,c)?;
            b.reserve(bytes(palette.capacity(),std::mem::size_of::<SceneMatrix>())?)?;
            palette
        }else{Vec::new()};
        let mut scene_triangles=Vec::<SceneTriangle>::new();let mut vertex_base=0usize;
        b.reserve(bytes(components.len(),128)?)?;let mut scene_domains=Vec::with_capacity(components.len());
        let mut default_scene_triangles=Vec::<SceneTriangle>::new();let mut default_scene_domains=Vec::new();
        if inspect_default_scene{
            b.reserve(bytes(components.len(),128)?)?;
            default_scene_domains.try_reserve_exact(components.len())?;
        }
        for(index,component)in components.iter().enumerate(){b.charge(1,c)?;
            if decoded["document"]["meshes"][index]["name"]!=component["id"]{return Err("E_EXPORT: stable component identity changed".into());}
            let (part,indices)=material_partition(component,&per_mesh[index],b,c)?;
            let positions=array(&part["vertices"])?;if positions.len()>p.output_vertices{return Err("E_LIMIT: actual decoded output vertex extent".into());}
            let retained_appearance=trim_pending&&component["id"]==trim["component"]&&
                trim["schema"]=="asterion.native-planar-solid-boolean/1"&&trim["retainedOriginalTextureAndNormalPort"]==true;
            equal_numbers(&part["vertices"],&component["vertices"],coordinate_error,b,c)?;
            equal_numbers(&part["normals"],&component["normals"],if retained_appearance{0.}else{normal_error},b,c)?;
            equal_numbers(&part["uv"],&component["uv"],if retained_appearance{0.}else{uv_error},b,c)?;
            let color_lanes=split_attribute_refinement::observe_color_catalogue(&component["colors"],&part["colors"],positions.len(),b,c)?;
            let tangent_basis=split_attribute_refinement::observe_tangent_basis(component,part,positions.len(),b,c)?;
            let morph_lanes=split_attribute_refinement::observe_morph_catalogue(component,part,positions.len(),b,c)?;
            if projection.is_some()&&!component["colors"].is_null(){
                equal_numbers(&part["colors"]["0"],&component["colors"]["0"],0.,b,c)?;
            }
            if let Some(fields)=uv::authored_fields(component)?{
                let actual=part["texcoords"].as_object().ok_or("E_EXPORT: independent alternate UV sets")?;
                let expected_count=fields.len().checked_add(usize::from(!fields.contains_key("0")))
                    .ok_or("E_LIMIT: decoded alternate UV sets")?;
                if actual.len()!=expected_count{return Err("E_EXPORT: alternate UV set incidence changed".into());}
                for (id,field) in fields{
                    b.charge(24,c)?;
                    equal_numbers(actual.get(id).ok_or("E_EXPORT: transferred UV lane missing from reopened representation")?,field,
                        if retained_appearance{0.}else{uv_error},b,c)?;
                }
            }
            let original=array(&component["triangles"])?;
            let diagonal_point_observation=diagonal_points::observe(expected,decoded,component,
                positions,&indices,coordinate_error,&mut seen_diagonal_points,b,c)?;
            // The observer retains only an ordinal per successfully consumed
            // witness; the actual rational scratch is retired per point.
            b.reserve(crate::native_program::value_bytes(&diagonal_point_observation,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let(si,sw)=skin(part,positions.len(),joints.len(),&p,b,c)?;
            let expected_indices=array(&component["joint_indices"])?;let expected_weights=array(&component["weights"])?;
            if expected_indices.is_empty()!=si.is_empty()||expected_weights.is_empty()!=sw.is_empty(){return Err("E_EXPORT: native skin binding disappeared or was introduced".into());}
            for(vertex,(ids,weights))in si.iter().zip(&sw).enumerate(){let expected_ids=array(&expected_indices[vertex])?;let expected_weights=array(&expected_weights[vertex])?;
                let expected_nonzero=expected_ids.iter().zip(expected_weights).filter(|(_,w)|w.as_f64().unwrap_or(0.)!=0.).map(|(i,w)|Ok((count(i)?,number(w)?))).collect::<Result<BTreeMap<_,_>>>()?;
                if expected_nonzero.len()!=ids.len(){return Err("E_EXPORT: complete owned skin influences were truncated or merged".into());}
                for(&id,&weight)in ids.iter().zip(weights){b.charge(2,c)?;if (weight-*expected_nonzero.get(&id).ok_or("E_EXPORT: unexpected skin joint")?).abs()>weight_error{return Err("E_EXPORT: actual decoded skin influence changed".into());}}
                if (weights.iter().sum::<f64>()-1.).abs()>weight_error*weights.len().max(1)as f64{return Err("E_EXPORT: decoded skin partition of unity".into());}
            }
            if trim_pending&&component["id"]==trim["component"]{
                crate::owned_surface_edit::verify_decoded_cut_attachments(trim,component,positions,&si,&sw,joints,b,c)?;
            }
            let (diagonal_field_observation,domain_count)=b.with_live_scope(|b|{
                use crate::owned_surface_edit::topology_edit::morph_path;
                let mut owns_diagonal=false;
                if !diagonal_fields_envelope.is_null(){
                    for domain in array(&diagonal_fields_envelope["domains"])?{
                        b.charge(8,c)?;
                        if domain["component"]==component["id"]{owns_diagonal=true;break;}
                    }
                }
                let actual=if owns_diagonal{
                    let native=morph_path::native_track(&expected["timeline"],component,b,c)?;
                    morph_path::reopened_track(decoded,index,part,native.as_ref(),b,c)?
                }else{None};
                diagonal_fields::observe(diagonal_fields_envelope,component,part,requirements,actual.as_ref(),
                    Some((expected,decoded)),&si,&sw,b,c)
            })?;
            b.reserve(crate::native_program::value_bytes(&diagonal_field_observation,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            observed_diagonal_fields=observed_diagonal_fields.checked_add(domain_count).ok_or("E_LIMIT: actual verified diagonal field domain count")?;
            let exact_split=b.with_live_scope(|b|split_attribute_refinement::observe(component,part,&si,&sw,b,c))?;
            let split_bytes=crate::native_program::value_bytes(&exact_split,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(split_bytes)?;
            let actual_interior_track=crate::owned_surface_edit::interior_refinement::verify_active_component_program(expected,decoded,component,index,b,c)?;
            let interior=b.with_live_scope(|b|crate::owned_surface_edit::interior_refinement::observe(component,part,&si,&sw,Some((expected,decoded)),actual_interior_track.as_ref(),b,c))?;
            b.reserve(crate::native_program::value_bytes(&interior,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let matches=array(&requirements["components"])?.iter().filter(|row|row["component"]==component["id"]).collect::<Vec<_>>();
            if matches.len()!=1{return Err("E_SCOPE: actual independent component topology target".into());}
            let mut wanted=(*matches[0]).clone();wanted["protectedVertices"]=json!([]);wanted["featureEdges"]=json!([]);wanted["faceLabels"]=component["faceLabels"].clone();wanted["uvMode"]=json!("preserve");
            let mut check=p.clone();check.vertices=p.output_vertices;check.solve_tolerance=check.solve_tolerance.max(weight_error*p.influences as f64);
            let skinned=!si.is_empty();
            let (default_corrective,default_positions)=if morph_lanes!=0||inspect_default_scene&&skinned{
                observe_default_morph_surface(component,part,&indices,&wanted,&check,&default_skin,(&si,&sw),inspect_default_scene,b,c)?
            }else{(Value::Null,None)};
            b.reserve(crate::native_program::value_bytes(&default_corrective,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let mut source=collapsed(part,component,&indices,si,sw,b,c)?;
            let mesh=admit(&source,&wanted,joints.len(),&check,b,c)?;let topology=topology(&mesh,&check,b,c)?;
            let baseline=intersections(&mesh,&check,b,c)?;
            if baseline["complete"]!=true{return Err("E_EXPORT: independently decoded component self-intersects before editing".into());}
            let decoded_solid_boundary=solid_nesting::observe(&mesh,&topology,&wanted,check.pairs,b,c)?;
            let decoded_solid_boundary=verify_native_solid_correspondence(&mesh,component,&wanted,decoded_solid_boundary,&check,b,c)?;
            if active_instances>1{
                let first=scene_triangles.len();
                let extent=bytes(mesh.faces.len(),std::mem::size_of::<SceneTriangle>())?;
                b.reserve(extent)?;
                scene_triangles.try_reserve_exact(mesh.faces.len())?;
                if inspect_default_scene{
                    if default_positions.as_ref().is_some_and(|v|v.len()!=mesh.vertices.len()){
                        return Err("E_EXPORT: actual default posed and bind topology domains differ".into());
                    }
                    b.reserve(extent)?;
                    default_scene_triangles.try_reserve_exact(mesh.faces.len())?;
                }
                let world=&instance_frames.worlds[index];
                let base=|id:usize|scene_position(world,mesh.vertices[id].position);
                let visible_default=|id:usize|->Result<Point>{
                    if let Some(positions)=default_positions.as_ref(){
                        if skinned{Ok(positions[id])}else{scene_position(world,positions[id])}
                    }else{base(id)}
                };
                for(face_index,face)in mesh.faces.iter().enumerate(){
                    b.charge(16,c)?;
                    let[a,z,q]=face.vertices;
                    let global=|vertex:usize|vertex_base.checked_add(vertex).ok_or("E_LIMIT: decoded independent global topology identity");
                    let ids=[global(a)?,global(z)?,global(q)?];
                    scene_triangles.push(([base(a)?,base(z)?,base(q)?],ids,index,face_index));
                    if inspect_default_scene{
                        b.charge(48,c)?;
                        default_scene_triangles.push(([visible_default(a)?,visible_default(z)?,visible_default(q)?],ids,index,face_index));
                    }
                }
                vertex_base=vertex_base.checked_add(mesh.vertices.len()).ok_or("E_LIMIT: decoded scene topology extent")?;
                scene_domains.push(decoded_domain(&mesh,&topology,first,scene_triangles.len(),|id|base(id),b,c)?);
                if inspect_default_scene{
                    default_scene_domains.push(decoded_domain(&mesh,&topology,first,default_scene_triangles.len(),visible_default,b,c)?);
                }
            }
            if let Some(rows)=default_positions{
                let allocation=bytes(rows.capacity(),std::mem::size_of::<Point>())?;
                drop(rows);b.release(allocation);
            }
            let coordinate_set=uv::recovered_coordinate_set(component,b,c)?;
            let coordinate_uv=if coordinate_set==0{array(&part["uv"])?}else{
                let name=coordinate_set.to_string();
                let actual=part["texcoords"].get(&name)
                    .ok_or("E_EXPORT: actual decoded auxiliary recovered UV accessor is absent")?;
                array(actual)?
            };
            let uv_ids=array(&component["uvVertices"])?;
            if uv_ids.len()!=coordinate_uv.len(){return Err("E_EXPORT: actual UV seam identity extent".into());}
            let mut unique=BTreeMap::new();for(i,id)in uv_ids.iter().enumerate(){let id=count(id)?;
                if let Some(previous)=unique.insert(id,coordinate_uv[i].clone()){if previous!=coordinate_uv[i]{return Err("E_EXPORT: one retained UV vertex acquired inconsistent coordinates".into());}}}
            // Independent originally separate atlas domains do not become
            // overlapping charts merely because they now share one solid.
            // Source donor domains below are rederived from the pinned
            // original triangles by verify_reopened_trim before publication.
            let mut domains=[Vec::new(),Vec::new(),Vec::new()];
            let mut shared=[Vec::new(),Vec::new(),Vec::new()];
            let mut chart_scopes=Vec::new();
            if retained_appearance{
                let face_count=indices.len()/3;
                b.reserve(bytes(face_count,std::mem::size_of::<usize>())?)?;
                chart_scopes.try_reserve_exact(face_count)?;
                for row in array(&component["constructedFaceDomains"])?{
                    b.charge(16,c)?;
                    let first=count(&row["firstFace"])?;let extent=count(&row["faceCount"])?;
                    if first!=chart_scopes.len()||extent==0||first.checked_add(extent).is_none_or(|v|v>face_count){
                        return Err("E_EXPORT: exact independent original atlas face incidence".into());
                    }
                    let source=&row["originalAppearance"];
                    let domain=if source.is_null(){2}else{
                        let source=count(&source["sourcePart"])?;
                        if source>1{return Err("E_EXPORT: unknown original atlas domain".into());}source
                    };
                    chart_scopes.resize(first+extent,domain);
                }
                if chart_scopes.len()!=face_count{return Err("E_EXPORT: unbound reopened native texture face".into());}
            }
            b.reserve(bytes(indices.len()/3,std::mem::size_of::<([[f64;3];3],[usize;3])>()*2)?)?;
            for (face,row) in indices.chunks_exact(3).enumerate(){
                b.charge(16,c)?;
                let mut points=[[0.;3];3];let mut ids=[0usize;3];let scope=chart_scopes.get(face).copied().unwrap_or(0);
                for corner in 0..3{let i=count(&row[corner])?;let uv=vector::<2>(coordinate_uv.get(i).ok_or("E_EXPORT: actual UV face incidence")?)?;points[corner]=[uv[0],uv[1],0.];ids[corner]=count(&uv_ids[i])?;}
                let direction=crate::native_geometry::orientation_2d(points.map(|v|[v[0],v[1]]),b,c)?;
                if direction==std::cmp::Ordering::Equal||(p.positive_uv||component["uvMode"]=="recovered")&&direction!=std::cmp::Ordering::Greater{return Err("E_EXPORT: quantized UV orientation or degeneracy".into());}
                domains[scope].push(points);shared[scope].push(ids);
            }
            let mut tested=0usize;
            if p.unique_uv||component["uvMode"]=="recovered"{
                for (triangles,identities) in domains.iter().zip(&shared){
                    if triangles.is_empty(){continue;}
                    let hierarchy=crate::native_geometry::Bvh::build(triangles.len(),8,|i|Ok(triangles[i]),b,c)?;
                    let remaining=p.pairs.checked_sub(tested).ok_or("E_BUDGET: aggregate independent UV domain pairs")?;
                    let proof=hierarchy.surface_intersections(identities,remaining,1,b,c);
                    b.release(hierarchy.resident_bytes());let(n,findings)=proof?;
                    tested=tested.checked_add(n).ok_or("E_LIMIT: observed decoded UV domain pairs")?;
                    if !findings.is_empty(){return Err("E_EXPORT: independently decoded UVs overlap within one actual original atlas".into());}
                }
            }
            let uv_distortion=if component["uvMode"]=="recovered"{
                let mut observed=uv::observe_decoded_distortion(component,positions,coordinate_uv,&indices,&p,b,c)?;
                observed["actualDecodedTexcoordSet"]=json!(coordinate_set);
                observed
            }else{Value::Null};
            b.reserve(crate::native_program::value_bytes(&uv_distortion,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let component_id=component["id"].as_str().ok_or("E_TYPE: exact final decoded component")?;
            let observed_depth=if let Some(row)=depth_rows.remove(component_id){
                let extra=bytes(mesh.vertices.len(),std::mem::size_of::<[f64;3]>())?
                    .checked_add(bytes(mesh.faces.len(),std::mem::size_of::<[usize;3]>())?).ok_or("E_LIMIT: actual decoded open-depth mesh projection")?;
                b.reserve(extra)?;
                let vertices=mesh.vertices.iter().map(|vertex|vertex.position).collect::<Vec<_>>();
                let faces=mesh.faces.iter().map(|face|face.vertices).collect::<Vec<_>>();
                let result=crate::owned_poisson::observe_reopened_open_depth(row,&vertices,&faces,b,c);
                drop((vertices,faces));b.release(extra);
                let mut result=result?;
                if let Some(texture)=crate::owned_poisson::observe_reopened_open_depth_texture(row,component,&part["uv"],
                    &material_observation["decodedNativeRgbaSha256ByMaterial"],uv_error,b,c)?{
                    result["registeredOriginalAppearance"]=texture;
                }
                result
            }else{Value::Null};
            let closed_depth_observation=if let Some(row)=closed_depth_rows.remove(component_id){
                b.with_live_scope(|b|{
                    b.reserve(bytes(mesh.faces.len(),std::mem::size_of::<[[f64;3];3]>())?)?;
                    let mut triangles=Vec::new();triangles.try_reserve_exact(mesh.faces.len())?;
                    for face in &mesh.faces{
                        b.charge(9,c)?;triangles.push(face.vertices.map(|i|mesh.vertices[i].position));
                    }
                    crate::owned_poisson::observe_reopened_closed_depth(row,&triangles,b,c)
                })?
            }else{Value::Null};
            let trim_observation=if trim_pending&&component["id"]==trim["component"]{
                let mut proof=crate::owned_surface_edit::verify_reopened_trim(trim,component,positions,&indices,b,c)?;
                if let Some(normal)=crate::owned_surface_edit::verify_decoded_cut_normals(trim,component,positions,
                    array(&part["normals"])?,&indices,b,c)?{
                    if expected.pointer("/extras/asterionSmoothTrimNormal")!=Some(&trim["normalWitness"])
                        ||decoded.pointer("/document/extras/asterionSmoothTrimNormal")!=Some(&trim["normalWitness"]){
                        return Err("E_EXPORT: conventional smooth trim lost its actual source correspondence witness".into());
                    }
                    proof["normalPreservation"]=normal;
                }
                trim_pending=false;proof
            }else{Value::Null};
            let protected_features=b.with_live_scope(|b|protected_feature_refinement::observe(component,positions,&indices,b,c))?;
            let protected_feature_bytes=crate::native_program::value_bytes(&protected_features,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(protected_feature_bytes)?;
            let refined_morphs=b.with_live_scope(|b|position_morph_refinement::observe(component,part,b,c))?;
            let morph_bytes=crate::native_program::value_bytes(&refined_morphs,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(morph_bytes)?;
            let rational_replay=if rational_recipe.is_null(){Value::Null}else{
                rational_surface::observe(rational_recipe,part,component,&indices,coordinate_error,normal_error,b,c)?
            };
            b.reserve(crate::native_program::value_bytes(&rational_replay,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            let edit=actual_edit(&mesh,&check,policy,b,c)?;
            if !cap_labels.is_empty()&&component["id"]==trim["component"]&&!array(&decoded_cap["poses"])?.is_empty(){
                let roles=array(&component["faceLabels"])?;
                if roles.iter().any(|label|cap_labels.contains(label)){
                    if !component["capCorrective"].is_null(){corrective_fields(component,part,&mut source,b,c)?;}
                    decoded_pose_target=Some((source,roles.as_slice(),index));
                }
            }
            reports.push(json!({"component":component["id"],"vertices":positions.len(),"faces":original.len(),"topology":topology_value(&topology),
                 "uvPairChecks":tested,"decodedUvDistortion":uv_distortion, "decodedVertexColorSets":color_lanes, "actualAuthoredNormalTangentBasisDecoded":tangent_basis, "actualDecodedCorrectiveMorphTargets":morph_lanes,"defaultCorrectiveBindSurface":default_corrective,"baseSelfIntersection":baseline,"nestedMaterialBoundary":decoded_solid_boundary,"openDepthSurfaceVerification":observed_depth,"closedDepthSurfaceVerification":closed_depth_observation,"trimSurfaceVerification":trim_observation,"protectedFeatureRefinementVerification":protected_features,"positionMorphRefinementVerification":refined_morphs,"exactEdgeAttributeRefinementVerification":exact_split,"interiorSubdivisionVerification":interior,"diagonalMaterialPointVerification":diagonal_point_observation,"diagonalFieldVerification":diagonal_field_observation,"authoredRationalSurfaceReplay":rational_replay,"localEdit":edit,"allSkinInfluencesCompared":true,"decodedMaterialPartitions":per_mesh[index].len(),"actualCoordinateAndUVConversionChecked":true}));
        }
        if !diagonal_fields_envelope.is_null()&&observed_diagonal_fields!=array(&diagonal_fields_envelope["domains"])?.len(){
            return Err("E_BINDING: an original diagonal field domain has no actual active decoded component".into());
        }
        if !diagonal_envelope.is_null()&&
            seen_diagonal_points.len()!=array(&diagonal_envelope["points"])?.len(){
            return Err("E_BINDING: an exact original diagonal point has no unique active decoded component".into());
        }
        if !depth_rows.is_empty(){return Err("E_BINDING: actual decoded scene omitted an open-depth witness component".into());}
        if !closed_depth_rows.is_empty(){return Err("E_BINDING: actual decoded scene omitted a closed-depth witness component".into());}
        if trim_pending{return Err("E_BINDING: actual decoded scene omitted the authorized trim component".into());}
        // Skeleton hierarchy and bind matrices remain actual conventional
        // data; they are not satisfied by a native metadata copy alone.
        let mut decoded_poses=Value::Null;
        let skins=array(&decoded["skins"])?;if joints.is_empty(){if !skins.is_empty(){return Err("E_EXPORT: unexpected skin hierarchy".into());}}
        else{
            if skins.len()!=1||array(&skins[0]["joints"])?.len()!=joints.len(){return Err("E_EXPORT: complete actual joint hierarchy".into());}
            let nodes=array(&decoded["nodes"])?;let ids=array(&skins[0]["joints"])?;let inverse=array(&skins[0]["inverseBindMatrices"])?;
            if inverse.len()!=joints.len(){return Err("E_EXPORT: actual inverse bind matrices are absent".into());}
            let mut observed_joints=Vec::new();let mut observed_inverse=Vec::new();
            if decoded_pose_target.is_some(){
                b.reserve(bytes(joints.len(),4096)?)?;
                observed_joints.try_reserve_exact(joints.len())?;observed_inverse.try_reserve_exact(joints.len())?;
            }
            for(i,joint)in joints.iter().enumerate(){let id=count(&ids[i])?;let node=nodes.iter().find(|node|node["index"].as_u64()==Some(id as u64)).ok_or("E_EXPORT: actual joint node")?;
                if node["name"]!=joint["id"]{return Err("E_EXPORT: stable joint identity changed".into());}
                let parents=nodes.iter().filter(|node|node["children"].as_array().is_some_and(|children|children.contains(&ids[i]))).collect::<Vec<_>>();
                if joint["parent"].is_null(){if !parents.is_empty(){return Err("E_EXPORT: root joint was reparented".into());}}
                else{let parent=count(&joint["parent"])?;if parent>=ids.len()||parents.len()!=1||parents[0]["index"]!=ids[parent]{return Err("E_EXPORT: actual joint hierarchy changed".into());}}
                let expected_matrix=&expected["inverse_bind_matrices"][i];let mut flat=Vec::new();for column in 0..4{for row in 0..4{flat.push(expected_matrix[row][column].clone());}}
                equal_numbers(&inverse[i],&json!(flat),coordinate_error,b,c)?;
                for field in ["translation","rotation","scale"]{equal_numbers(&node[field],&joint[field],coordinate_error,b,c)?;}
                if decoded_pose_target.is_some(){
                    observed_joints.push(json!({"id":node["name"],"parent":joint["parent"],"translation":node["translation"],
                        "rotation":node["rotation"],"scale":node["scale"]}));
                    let native=array(&inverse[i])?;
                    if native.len()!=16{return Err("E_EXPORT: complete decoded column-major inverse bind".into());}
                    let matrix=(0..4).map(|row|(0..4).map(|col|native[col*4+row].clone()).collect::<Vec<_>>()).collect::<Vec<_>>();
                    observed_inverse.push(json!(matrix));
                }
            }
            if let Some((part,face_labels,index))=decoded_pose_target{
                let decoded_rig=json!({"joints":observed_joints,"inverse_bind_matrices":observed_inverse,"matrixConvention":"row-major"});
                let poses=array(&decoded_cap["poses"])?;
                let playback=if !part["capCorrective"].is_null(){
                    crate::owned_skin::cap_corrective::observe_timeline(&part["capCorrective"],decoded,index,array(&decoded_rig["joints"])?,poses,b,c)?
                }else{None};
                decoded_poses=crate::owned_skin::observe_decoded_cap_poses(&part,&decoded_rig,poses,
                    &decoded_cap["policy"],&cap_labels,face_labels,&required_measured_caps,b,c)?;
                if let Some(playback)=&playback{
                    // Check both complete surfaces and the same independent measurements.
                    // The decoded morph channel is not the native rotation law.
                    let actual=crate::owned_skin::observe_decoded_cap_poses_with_playback(&part,&decoded_rig,poses,
                        &decoded_cap["policy"],&cap_labels,face_labels,&required_measured_caps,Some(playback),b,c)?;
                    let native=std::mem::replace(&mut decoded_poses,actual);
                    decoded_poses["nativeRotationCorrectivePath"]=native;
                    decoded_poses["actualConventionalRotationalPlaybackVerified"]=json!(true);
                    decoded_poses["maximumCertifiedNativePortablePosedDifferenceMeters"]=json!(playback.maximum_posed_difference);
                }
                if !part["capCorrective"].is_null(){
                    let degree=part["capCorrective"]["basisTerms"].as_array().and_then(|terms|terms.iter().filter_map(|v|v.as_array().map(Vec::len)).max()).unwrap_or(2);
                    decoded_poses["actualConventionalPolynomialPlaybackVerified"]=json!(playback.is_none());
                    decoded_poses["actualConventionalQuadraticPlaybackVerified"]=json!(playback.is_none()&&degree<=2);
                    decoded_poses["actualConventionalCorrectiveMaximumDegree"]=json!(degree);
                }
            }
        }
        if !decoded_cap["policy"]["continuousCapPoseChecks"].is_null()&&decoded_poses["betweenPoseGuarantee"]!=true{
            return Err("E_EVIDENCE: requested continuous cap path lacks an independently reopened articulated pose bank and verified intervals".into());
        }
        if corrective_count!=0&&decoded_poses["actualConventionalPolynomialPlaybackVerified"]!=true&&decoded_poses["actualConventionalRotationalPlaybackVerified"]!=true{
            return Err("E_EVIDENCE: nonlinear cap playback did not reach independent actual decoded geometry and motion verification".into());
        }
        if !required_measured_caps.is_empty()&&decoded_poses.is_null(){
            return Err("E_EVIDENCE: requested held-out cap deformation measurements did not bind to a decoded cap and pose bank".into());
        }
        let radial=super::radial_interface::observe(&requirements["radialInterfaces"],components,p.pairs,
            |component,observe,b|{
                let domain=scene_domains.get(component).ok_or("E_EXPORT: distinct actual composed rest-scene radial interface domains")?;
                let rows=scene_triangles.get(domain.first..domain.end).ok_or("E_EXPORT: actual decoded radial interface triangles")?;
                for row in rows{
                    if row.2!=component{return Err("E_EXPORT: exact component identity of decoded radial interface".into());}
                    let label=components[component]["faceLabels"].as_array().and_then(|labels|labels.get(row.3)).and_then(Value::as_str)
                        .ok_or("E_EXPORT: exact independently decoded radial interface face role")?;
                    observe(row.0,label,b)?;
                }
                Ok(())
            },b,c)?;
        let hinge=super::radial_interface::reopened_hinges(&radial,decoded,joints,coordinate_error,b,c)?;
        let ports=assembly_ports::observe(expected,decoded,requirements,components,&scene_triangles,&scene_domains,b,c)?;
        let rest_clearance=assembly_ports::observe_clearance(expected,decoded,requirements,components,&scene_triangles,&scene_domains,&p,b,c)?;
        let observe_relations=expected["extras"]["asterionHierarchyRelationRequest"]=="asterion.e03-native-coordinated-page-selection/1";
        let interaction=if active_instances>1{cross_instance_observation(&scene_triangles,&p,observe_relations,b,c)?}
            else{json!({"state":"not-applicable","scope":"single decoded component"})};
        let containment=if active_instances>1{decoded_containment(&scene_triangles,&scene_domains,&interaction,&p,b,c)?}
            else{json!({"state":"not-applicable","scope":"single decoded component"})};
        let (default_scene,clearance)=if inspect_default_scene{
            let mut boundary=cross_instance_observation(&default_scene_triangles,&p,observe_relations,b,c)?;
            boundary["scope"]=json!("independently decoded active default-pose triangles in world space with actual skin and corrective positions");
            let mut interior=decoded_containment(&default_scene_triangles,&default_scene_domains,&boundary,&p,b,c)?;
            if interior.get("rule").is_some(){interior["rule"]=json!("exact even/odd ray parity in independently reopened active default-pose geometry");}
            let mut clearance=assembly_ports::observe_clearance(expected,decoded,requirements,components,
                &default_scene_triangles,&default_scene_domains,&p,b,c)?;
            if !clearance.is_null(){clearance["actualDefaultPoseChecked"]=json!(true);}
            (json!({"state":"observed-active-default-scene","boundaryObservation":boundary,
                "containmentObservation":interior,"allAnimationPosesClaimed":false}),clearance)
        }else{(Value::Null,rest_clearance.clone())};
        Ok(json!({"state":"verified-structure","sourceSha256":decoded["sourceSha256"],"components":reports,"activeWorldRootInstances":instance_frames.world_roots,"activeMeshInstances":active_instances,"crossComponentBoundaryObservation":interaction,
             "crossComponentContainmentObservation":containment,"actualDecodedDefaultScene":default_scene,
            "independentDecodedRestBoundaryClearances":if inspect_default_scene{rest_clearance}else{Value::Null},"independentDecodedCapPoseObservation":decoded_poses,
            "independentDecodedRadialInterfaceObservation":radial,"independentDecodedHingeObservation":hinge,"independentDecodedPortPlacement":ports,"independentDecodedBoundaryClearances":clearance,"explicitGeometryReopened":true,"materialObservation":material_observation,
            "nativeResultUnchanged":true,"independentEmpiricalAcceptance":"pending","scope":"actual independently decoded GLB structure and local edit; not a visual, rig-quality or canonical-truth acceptance claim"}))
    })();b.live_bytes=baseline;if let Ok(value)=&result{let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.charge(bytes.div_ceil(16)+1,c)?;b.reserve(bytes)?;}result
}

#[cfg(test)]
mod wp04_scene_source_tests{
    use super::*;
    #[test]
    fn omitted_empty_material_catalog_is_observed_without_fabricating_materials(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let source=json!({"components":[{"id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]}],"joints":[],"materials":[]});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let encoded=crate::owned_codec::encode(&codec,&json!({"actual":source}),&mut b,&c).unwrap();
        let mut decoded=crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        assert!(decoded["document"].get("materials").is_none());
        assert_eq!(verify_materials(&source,&decoded,&mut b,&c).unwrap()["materialCount"],0);
        decoded["document"]["materials"]=json!([{"name":"unrequested"}]);
        assert!(verify_materials(&source,&decoded,&mut b,&c).is_err());
    }
    #[test]
    fn exact_face_material_edit_survives_reopen_and_rejects_reassigned_indices(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let source=json!({"components":[{
            "id":"cloth","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[-1.,0.,0.],[0.,-1.,0.]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "uv":[[0.5,0.5],[1.,0.5],[0.5,1.],[0.,0.5],[0.5,0.]],"triangles":[[0,1,2],[0,2,3],[0,3,4]],
            "faceLabels":["hem","panel","hem"],"material":0}],"joints":[],
            "materials":[{"base_color":[1.,1.,1.,1.],"metallic":0.,"roughness":0.7}]});
        let scope=json!({"schema":"asterion.surface-correction/1","mode":"material",
            "regions":[{"component":"cloth","faceLabels":["hem"]}],
            "materialEdits":[{"component":"cloth","baseColor":[0.2,0.4,0.6,1.]}]});
        let edited=crate::owned_surface_edit::apply(&json!({"source":source,"scope":scope}),&mut b,&c).unwrap();
        let asset=&edited["asset"];let component=&asset["components"][0];
        assert_eq!(component["vertices"],source["components"][0]["vertices"]);
        assert_eq!(component["triangles"],source["components"][0]["triangles"]);
        assert_eq!(component["faceMaterials"],json!([1,0,1]));
        assert_eq!(asset["materials"][0],source["materials"][0]);
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":asset}),&mut b,&c).unwrap();
        let mut reopened=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        assert_eq!(reopened["sourceSha256"],encoded["sha256"]);
        let parts=array(&reopened["parts"]).unwrap().iter().collect::<Vec<_>>();
        let (_,ordered)=material_partition(component,&parts,&mut b,&c).unwrap();
        assert_eq!(json!(ordered),json!([0,1,2,0,2,3,0,3,4]));
        assert_eq!(reopened["document"]["meshes"].as_array().unwrap().len(),1);
        assert_eq!(reopened["document"]["materials"][0]["pbrMetallicRoughness"]["baseColorFactor"],json!([1.,1.,1.,1.]));
        assert_eq!(reopened["document"]["materials"][1]["pbrMetallicRoughness"]["baseColorFactor"],json!([0.2,0.4,0.6,1.]));
        reopened["parts"][0]["material"]=json!(1);
        let parts=array(&reopened["parts"]).unwrap().iter().collect::<Vec<_>>();
        assert!(material_partition(component,&parts,&mut b,&c).is_err());
    }

    #[test]
    fn native_diffuse_texels_and_surface_factors_are_observed_from_actual_glb_bytes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let mut asset=json!({"components":[{
            "id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "uv":[[0.,0.],[1.,0.],[0.,1.]],"material":0}],"joints":[],
            "materials":[{"id":"cloth","base_color":[0.4,0.5,0.6,1.],"metallic":0.,"roughness":0.7,
                "texture_rgba":{"shape":[1,2,4],"values":[200,40,30,255,1,3,200,125]}}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":asset}),&mut b,&c).unwrap();
        let mut reopened=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let proof=verify_materials(&asset,&reopened,&mut b,&c).unwrap();
        assert_eq!(proof["nativeTexturesDecodedAndCompared"],1);
        asset["materials"][0]["texture_rgba"]["values"][5]=json!(2);
        assert!(verify_materials(&asset,&reopened,&mut b,&c).is_err());
        asset["materials"][0]["texture_rgba"]["values"][5]=json!(3);
        reopened["document"]["materials"][0]["pbrMetallicRoughness"]["roughnessFactor"]=json!(0.9);
        assert!(verify_materials(&asset,&reopened,&mut b,&c).is_err());
    }

    #[test]
    fn native_normal_and_occlusion_maps_are_observed_with_their_actual_uv_sampler_and_texels(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut asset=json!({"components":[{
            "id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "uv":[[0.,0.],[1.,0.],[0.,1.]],"uvSets":{"1":[[0.1,0.2],[0.8,0.15],[0.2,0.9]]},"material":0}],"joints":[],
            "materials":[{"id":"cloth","base_color":[0.4,0.5,0.6,1.],"metallic":0.,"roughness":0.7,
                "texture_rgba":{"shape":[1,2,4],"values":[200,40,30,255,1,3,200,125]},
                "normalTexture":{"shape":[1,2,3],"values":[128,120,255,160,100,235],"uvSet":1,
                    "strength":0.75,"offset":[0.25,0.0],"scale":[0.5,1.0],"rotation":0.25,
                    "sampler":{"min":"nearest-mipmap-linear","mag":"nearest","wrapS":"clamp","wrapT":"mirror"}},
                "occlusionTexture":{"shape":[1,2,1],"values":[51,241],"strength":0.5}}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":asset}),&mut b,&c).unwrap();
        let mut reopened=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let proof=verify_materials(&asset,&reopened,&mut b,&c).unwrap();
        assert_eq!(proof["nativeTexturesDecodedAndCompared"],3);
        assert_eq!(proof["authoredMapObservations"][0]["uvSet"],1);
        assert_eq!(proof["authoredMapObservations"][1]["channel"],"occlusionTexture");
        assert_ne!(proof["authoredMapObservations"][0]["rgbaSha256"],proof["authoredMapObservations"][1]["rgbaSha256"]);
        // Geometry/source metadata can remain valid while a real map
        // selects the wrong sampler, texels, UV set or gain.
        reopened["document"]["samplers"][0]["minFilter"]=json!(9729);
        let before=b.live_bytes;
        assert!(verify_materials(&asset,&reopened,&mut b,&c).is_err());
        assert_eq!(b.live_bytes,before);
        reopened["document"]["samplers"][0]["minFilter"]=json!(9986);
        reopened["document"]["materials"][0]["normalTexture"]["scale"]=json!(1.0);
        assert!(verify_materials(&asset,&reopened,&mut b,&c).is_err());
        reopened["document"]["materials"][0]["normalTexture"]["scale"]=json!(0.75);
        asset["materials"][0]["occlusionTexture"]["values"][0]=json!(33);
        assert!(verify_materials(&asset,&reopened,&mut b,&c).is_err());
        asset["materials"][0]["occlusionTexture"]["values"][0]=json!(51);
        reopened["parts"][0]["texcoords"].as_object_mut().unwrap().remove("1");
        assert!(verify_materials(&asset,&reopened,&mut b,&c).is_err());
    }

    #[test]
    fn ordinary_native_materials_reload_complete_optics_and_alternate_uv_samplers(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let source=json!({"components":[{
            "id":"surface","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
            "uvSets":{"0":[[0.,0.],[1.,0.],[0.,1.]],"1":[[0.1,0.2],[0.8,0.15],[0.2,0.9]]},"material":0}],"joints":[],
            "materials":[{"id":"painted-glaze","baseColor":[0.8,0.6,0.4,0.5],"doubleSided":true,"roughness":0.55,
                "emissive":[2.,0.5,0.25],
                "baseTexture":{"rgba":[[[0.25,0.5,0.75,0.25]]],"uvSet":1,"offset":[0.25,0.5],
                    "sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"mirror"}},
                "metallicRoughnessTexture":{"shape":[1,1,3],"values":[230,72,200]},
                "emissiveTexture":{"shape":[1,1,3],"values":[200,100,60],"uvSet":1},
                "extensions":{"KHR_materials_specular":{"specularFactor":0.7,"specularColorFactor":[1.2,0.8,0.1],
                    "specularTexture":{"shape":[1,1,4],"values":[200,100,60,50],"uvSet":0},
                    "specularColorTexture":{"shape":[1,1,3],"values":[120,200,60],"uvSet":1}}}}]});
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&c).unwrap();
        let mut reopened=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap();
        let proof=verify_materials(&source,&reopened,&mut b,&c).unwrap();
        assert_eq!(proof["nativeTexturesDecodedAndCompared"],5);
        assert_eq!(proof["authoredMapObservations"][2]["uvSet"],1);
        assert_eq!(proof["authoredMapObservations"][3]["channel"],"specularTexture");
        assert_eq!(proof["authoredMapObservations"][4]["channel"],"specularColorTexture");
        assert_eq!(proof["authoredMapObservations"][4]["uvSet"],1);
        let material=&reopened["document"]["materials"][0];
        assert_eq!(material["doubleSided"],true);assert_eq!(material["alphaMode"],"BLEND");
        assert_eq!(material["pbrMetallicRoughness"]["metallicFactor"],0.);
        assert_eq!(material["extensions"]["KHR_materials_emissive_strength"]["emissiveStrength"],2.);
        assert_eq!(material["extensions"]["KHR_materials_specular"]["specularFactor"],0.7);
        reopened["document"]["materials"][0]["extensions"]["KHR_materials_specular"]["specularTexture"]["texCoord"]=json!(1);
        assert!(verify_materials(&source,&reopened,&mut b,&c).is_err());
        reopened["document"]["materials"][0]["extensions"]["KHR_materials_specular"]["specularTexture"]["texCoord"]=json!(0);
        reopened["document"]["materials"][0]["pbrMetallicRoughness"]["baseColorTexture"]["texCoord"]=json!(0);
        assert!(verify_materials(&source,&reopened,&mut b,&c).is_err());
    }

    #[test]
    fn actual_reopened_attachment_frame_drives_world_boundary_pairs(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"materials":[],
            "components":[
                {"id":"child","parentComponent":"parent","nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[-1.,0.,0.]},
                    "vertices":[[1.5,0.5,-1.],[1.5,0.5,1.],[1.5,1.,1.]],"triangles":[[0,1,2]],"joint_indices":[]},
                {"id":"parent","nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[1.,0.,0.]},
                    "vertices":[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]],"triangles":[[0,1,2]],"joint_indices":[]}]});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let export=crate::owned_codec::encode(&codec,&json!({"actual":source}),&mut b,&c).unwrap();
        let mut decoded=crate::owned_codec::decode(&codec,&json!({"bytes":export["bytes"]}),&mut b,&c).unwrap();
        let components=array(&source["components"]).unwrap();
        let worlds=active_scene_instances(&decoded,components,0,&mut b,&c).unwrap();
        assert_eq!(worlds.world_roots,1);
        assert_eq!(worlds.worlds[0][3],IDENTITY_SCENE[3]);
        assert_eq!(worlds.worlds[1][3],[1.,0.,0.,1.]);
        let reopened=array(&decoded["parts"]).unwrap();
        let actual=(0..2).map(|i|{
            let vertices=array(&reopened[i]["vertices"]).unwrap();
            std::array::from_fn(|j|scene_position(&worlds.worlds[i],vector(&vertices[j]).unwrap()).unwrap())
        }).collect::<Vec<_>>();
        let tree=crate::native_geometry::Bvh::build(actual.len(),8,|i|Ok(actual[i]),&mut b,&c).unwrap();
        let (_,pairs)=tree.cross_surface_intersections(&[[0,1,2],[3,4,5]],&[0,1],64,4,&mut b,&c).unwrap();
        assert_eq!(pairs,vec![[0,1]]);
        decoded["nodes"][0]["matrix"][3][0]=json!(2.);
        assert!(active_scene_instances(&decoded,components,0,&mut b,&c).unwrap_err().to_string().contains("matrix disagrees"));
        decoded["nodes"][0]["matrix"][3][0]=json!(-1.);
        decoded["document"]["scenes"][0]["nodes"]=json!([0,1]);
        decoded["nodes"][1]["children"]=json!([]);
        decoded["document"]["nodes"][1]["children"]=json!([]);
        assert!(active_scene_instances(&decoded,components,0,&mut b,&c).is_err());
    }

    #[test]
    fn catalog_geometry_is_not_proof_of_a_correct_active_instance(){
        let c=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        let components=[json!({"id":"body","joint_indices":[]})];
        let mut decoded=json!({"document":{"scene":0,"scenes":[{"nodes":[0]}]},
            "nodes":[{"index":0,"name":"body","mesh":0,"skin":null,"children":[],
                "matrix":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]}]});
        assert_eq!(active_scene_instances(&decoded,&components,0,&mut budget,&c).unwrap().worlds.len(),1);
        decoded["document"]["scenes"][0]["nodes"]=json!([]);
        assert!(active_scene_instances(&decoded,&components,0,&mut budget,&c).is_err());
        decoded["document"]["scenes"][0]["nodes"]=json!([0]);
        decoded["nodes"][0]["matrix"][3][0]=json!(2.);
        assert!(active_scene_instances(&decoded,&components,0,&mut budget,&c).is_err());
        decoded["nodes"][0]["matrix"][3][0]=json!(0.);
        decoded["nodes"][0]["skin"]=json!(0);
        assert!(active_scene_instances(&decoded,&components,0,&mut budget,&c).is_err());
        decoded["nodes"][0]["skin"]=Value::Null;
        decoded["document"]["nodes"]=json!([{"weights":[1.]}]);
        assert!(active_scene_instances(&decoded,&components,0,&mut budget,&c).unwrap_err().to_string().contains("morph defaults"));
        decoded["document"]["nodes"][0]["weights"]=Value::Null;
        decoded["nodes"][0]["weights"]=json!([1.]);
        assert!(active_scene_instances(&decoded,&components,0,&mut budget,&c).is_err());
        decoded["nodes"][0]["weights"]=Value::Null;
        assert_eq!(active_scene_instances(&decoded,&components,0,&mut budget,&c).unwrap().worlds.len(),1);
    }
}
