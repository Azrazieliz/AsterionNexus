//! E03 imported-scene editing from pinned original GLB bytes.
//! This is an editable conventional carrier, not a reconstruction, an implicit
//! alternative to Asterion-native creation or a destructive source rewrite.
use super::{number,material_glb,Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

struct Policy{source_bytes:usize,nodes:usize,edits:usize,accessor_values:usize,pairs:usize}
impl Policy{
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.e03-editable-original-glb-policy/1"||value.as_object().is_none_or(|v|v.len()!=6){
            return Err("E_AUTHORITY: exact signed editable original GLB operation limits".into());
        }
        let count=|key:&str|->Result<usize>{let n=index(&value[key])?;
            if n==0{return Err("E_LIMIT: explicit nonzero editable original GLB extent".into());}Ok(n)};
        Ok(Self{source_bytes:count("maximumSourceBytes")?,nodes:count("maximumSceneNodes")?,edits:count("maximumEdits")?,
            accessor_values:count("maximumAccessorValues")?,pairs:count("maximumChangedGeometryPairs")?})
    }
}
fn index(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_BINDING: exact editable conventional ordinal")?)?)}
fn rows(value:&Value)->Result<&Vec<Value>>{value.as_array().ok_or_else(||"E_SHAPE: actual conventional scene collection".into())}
fn optional_rows(value:&Value)->Result<&[Value]>{if value.is_null(){Ok(&[])}else{Ok(rows(value)?.as_slice())}}
fn row_mut<'a>(value:&'a mut Value,i:usize)->Result<&'a mut Value>{
    value.as_array_mut().and_then(|v|v.get_mut(i)).ok_or_else(||"E_BINDING: actual conventional edit row outside original catalog".into())
}
fn exact_digest(value:&Value)->Result<&str>{
    value.as_str().filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_digit()||(b'a'..=b'f').contains(&n)))
        .ok_or_else(||"E_BINDING: exact pinned original editable GLB SHA-256".into())
}
fn numeric(value:&Value)->Result<f32>{
    let x=number(value)?;
    if x.abs()>f64::from(f32::MAX){return Err("E_RANGE: actual conventional editable value exceeds binary32".into());}
    Ok(x as f32)
}
fn vector(value:&Value,width:usize)->Result<Vec<f32>>{
    let values=rows(value)?;
    if values.len()!=width{return Err("E_SHAPE: actual preserved authored property lane width".into());}
    values.iter().map(numeric).collect()
}
fn compare(actual:&Value,expected:&Value)->Result<()>{
    let matches=if actual.is_number()&&expected.is_number(){numeric(actual)?.to_bits()==numeric(expected)?.to_bits()}
        else if let Some((a,z))=actual.as_array().zip(expected.as_array()){
            a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|matches!((numeric(a),numeric(z)),(Ok(a),Ok(z))if a.to_bits()==z.to_bits()))
        }else{actual==expected};
    if !matches{return Err("E_CONFLICT: actual original property no longer matches the captured edit selection".into());}
    Ok(())
}
fn reserve_tree(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes.checked_add(1024).ok_or("E_LIMIT: owned conventional edit tree copy")?)?;
    b.charge(bytes.div_ceil(16)+1,c)
}
struct Scope{active:BTreeSet<usize>,membership:Vec<u32>,nodes:usize}
impl Scope{
    fn read(doc:&Value,scene:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let nodes=rows(&doc["nodes"])?;let scenes=rows(&doc["scenes"])?;
        if nodes.len()>p.nodes||nodes.is_empty()||scene>=scenes.len(){
            return Err("E_LIMIT: exact original conventional scene/node extent".into());
        }
        b.reserve(u64::try_from(nodes.len())?.checked_mul(240).ok_or("E_LIMIT: original active graph indexing")?)?;
        let mut membership=vec![0u32;nodes.len()];let mut active=BTreeSet::new();
        let mut seen=vec![false;nodes.len()];
        let mut pending=Vec::new();pending.try_reserve_exact(nodes.len())?;
        for (ordinal,scene_row) in scenes.iter().enumerate(){
            seen.fill(false);b.charge(u64::try_from(nodes.len())?+1,c)?;
            let add=|id:usize,visited:&mut [bool],pending:&mut Vec<usize>|->Result<()>{
                let occupied=visited.get_mut(id).ok_or("E_BINDING: conventional scene child outside node catalog")?;
                if *occupied{return Err("E_BINDING: actual original scene has a cycle, repeated root or multiply parented node".into());}
                *occupied=true;pending.push(id);Ok(())
            };
            for root in optional_rows(&scene_row["nodes"])?{b.charge(8,c)?;add(index(root)?,&mut seen,&mut pending)?;}
            while let Some(node)=pending.pop(){
                b.charge(48,c)?;
                membership[node]=membership[node].checked_add(1).ok_or("E_LIMIT: scene membership count")?;
                if ordinal==scene{active.insert(node);}
                for child in optional_rows(&nodes[node]["children"])?{b.charge(8,c)?;add(index(child)?,&mut seen,&mut pending)?;}
            }
        }
        if active.is_empty(){return Err("E_BINDING: editable original selected scene is empty".into());}
        Ok(Self{active,membership,nodes:nodes.len()})
    }
    fn node(&self,change:&Value)->Result<usize>{
        let node=index(&change["node"])?;
        if !self.active.contains(&node){return Err("E_SCOPE: original edit target is outside the selected actual scene".into());}
        if self.membership[node]>1&&change["allowSharedSceneNode"]!=true{
            return Err("E_SCOPE: this exact original node also occurs in another scene; explicit shared-node authorization is required".into());
        }
        Ok(node)
    }
}
fn quaternion(values:&[f32])->Result<()>{
    if values.len()!=4||(values.iter().map(|n|f64::from(*n).powi(2)).sum::<f64>()-1.).abs()>1e-5{
        return Err("E_RANGE: ordinary GLB rotation requires an authored unit xyzw quaternion".into());
    }
    Ok(())
}
fn node_rest(doc:&mut Value,scope:&Scope,change:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(128,c)?;
    let node=scope.node(change)?;
    let property=change["property"].as_str().ok_or("E_TYPE: actual original node property")?;
    let (width,default)=match property{
        "translation"=>(3,json!([0,0,0])),"rotation"=>(4,json!([0,0,0,1])),"scale"=>(3,json!([1,1,1])),
        "matrix"=>(16,Value::Null),_=>return Err("E_SCOPE: typed conventional node transform property".into()),
    };
    let original=&doc["nodes"][node];
    if property=="matrix"&&original["matrix"].is_null()||property!="matrix"&&!original["matrix"].is_null(){
        return Err("E_CAPABILITY: rest edit cannot change actual matrix versus TRS authority".into());
    }
    let before=if original[property].is_null(){default}else{original[property].clone()};
    compare(&before,&change["expected"])?;
    if property!="matrix"{
        for clip in optional_rows(&doc["animations"])?{for channel in rows(&clip["channels"])?{
            b.charge(16,c)?;
            if channel["target"]["node"].as_u64()==Some(node as u64)&&channel["target"]["path"]==property{
                return Err("E_SCOPE: this actual node property is animated; edit the retained animation key instead of overriding its rest value".into());
            }
        }}
    }
    let values=vector(&change["value"],width)?;
    if property=="rotation"{quaternion(&values)?;}
    if property=="scale"&&values.contains(&0.){return Err("E_RANGE: actual original node scale cannot become singular".into());}
    if property=="matrix"{
        let columns=[0,1,2].map(|i|[f64::from(values[4*i]),f64::from(values[4*i+1]),f64::from(values[4*i+2])]);
        let [a,z,u]=columns;
        let orientation=a[0]*(z[1]*u[2]-z[2]*u[1])-a[1]*(z[0]*u[2]-z[2]*u[0])+a[2]*(z[0]*u[1]-z[1]*u[0]);
        if [values[3],values[7],values[11],values[15]]!=[0.,0.,0.,1.]||!orientation.is_finite()||orientation==0.{
            return Err("E_RANGE: independently editable original affine placement cannot become projective or singular".into());
        }
    }
    row_mut(&mut doc["nodes"],node)?[property]=json!(values);
    Ok(json!({"action":"set-node-rest","node":node,"property":property,"before":before,"after":values}))
}

#[derive(Default)]
struct Editor{
    mesh_scopes:BTreeMap<usize,usize>,material_scopes:BTreeMap<(usize,usize),usize>,tail:Vec<u8>,
}
impl Editor{
    fn dedicated_mesh(&mut self,doc:&mut Value,node:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if let Some(&known)=self.mesh_scopes.get(&node){return Ok(known);}
        let original=index(&doc["nodes"][node]["mesh"])?;
        let mut uses=0usize;
        for row in rows(&doc["nodes"])?{b.charge(8,c)?;uses+=usize::from(row["mesh"].as_u64()==Some(original as u64));}
        let current=if uses==1{original}else{
            let original=doc["meshes"].get(original).ok_or("E_BINDING: actual source mesh")?;
            reserve_tree(original,b,c)?;let replacement=original.clone();
            let catalog=doc["meshes"].as_array_mut().ok_or("E_SHAPE: actual retained editable mesh catalog")?;
            let next=catalog.len();catalog.push(replacement);
            row_mut(&mut doc["nodes"],node)?["mesh"]=json!(next);next
        };
        b.reserve(128)?;self.mesh_scopes.insert(node,current);
        Ok(current)
    }
    fn dedicated_material(&mut self,doc:&mut Value,node:usize,primitive:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if let Some(&known)=self.material_scopes.get(&(node,primitive)){return Ok(known);}
        let mesh=self.dedicated_mesh(doc,node,b,c)?;
        let current=index(&doc["meshes"][mesh]["primitives"][primitive]["material"])?;
        let mut uses=0usize;
        for node in rows(&doc["nodes"])?{
            b.charge(16,c)?;
            if node["mesh"].is_null(){continue;}
            for primitive in rows(&doc["meshes"][index(&node["mesh"])?]["primitives"])?{
                b.charge(8,c)?;uses+=usize::from(primitive["material"].as_u64()==Some(current as u64));
            }
        }
        let slot=if uses==1{current}else{
            let original=doc["materials"].get(current).ok_or("E_BINDING: actual original material")?;
            reserve_tree(original,b,c)?;let replacement=original.clone();
            let catalog=doc["materials"].as_array_mut().ok_or("E_SHAPE: exact retained original material catalog")?;
            let next=catalog.len();catalog.push(replacement);
            row_mut(&mut doc["meshes"][mesh]["primitives"],primitive)?["material"]=json!(next);
            // Keep every already authored animation of a shared material on
            // the new local material scope. Unselected materials/curves and
            // original binary values remain exactly where they were.
            let prefix=format!("/materials/{current}/");
            for clip in doc["animations"].as_array_mut().into_iter().flatten(){
                let channels=clip["channels"].as_array_mut().ok_or("E_SHAPE: actual original animation channels")?;
                let mut copies=Vec::new();
                for channel in channels.iter(){
                    b.charge(24,c)?;
                    if let Some(suffix)=channel.pointer("/target/extensions/KHR_animation_pointer/pointer")
                        .and_then(Value::as_str).and_then(|path|path.strip_prefix(&prefix)){
                        reserve_tree(channel,b,c)?;let mut replacement=channel.clone();
                        replacement["target"]["extensions"]["KHR_animation_pointer"]["pointer"]=json!(format!("/materials/{next}/{suffix}"));
                        copies.push(replacement);
                    }
                }
                channels.extend(copies);
            }
            next
        };
        b.reserve(128)?;self.material_scopes.insert((node,primitive),slot);
        Ok(slot)
    }
}
fn ensure_extension(doc:&mut Value,name:&str,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if doc["extensionsUsed"].is_null(){doc["extensionsUsed"]=json!([]);}
    let values=doc["extensionsUsed"].as_array_mut().ok_or("E_SHAPE: original extension domain")?;
    b.charge(u64::try_from(values.len())?*24+32,c)?;
    if !values.iter().any(|v|v==name){b.reserve(128)?;values.push(json!(name));}
    Ok(())
}
fn replace_material_field(slot:&mut Value,path:&str,value:Value)->Result<()>{
    let mut parts=path.strip_prefix('/').ok_or("E_INTERNAL: selected original material path")?.split('/').peekable();
    let mut field=slot;
    while let Some(key)=parts.next(){
        if parts.peek().is_none(){field[key]=value;return Ok(());}
        field=&mut field[key];
    }
    Err("E_INTERNAL: empty standard map path".into())
}
fn require_untimed_material_field(doc:&Value,material:usize,path:&str,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let lane=format!("/materials/{material}{path}");
    for clip in optional_rows(&doc["animations"])?{for channel in rows(&clip["channels"])?{
        b.charge(16,c)?;
        if channel.pointer("/target/extensions/KHR_animation_pointer/pointer").and_then(Value::as_str)==Some(lane.as_str()){
            return Err("E_SCOPE: edit the actual retained material animation key rather than its rest field".into());
        }
    }}
    Ok(())
}
fn material_factor(doc:&mut Value,ed:&mut Editor,scope:&Scope,change:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let node=scope.node(change)?;let primitive=index(&change["primitive"])?;
    let mesh=index(&doc["nodes"][node]["mesh"])?;
    let material=index(&doc["meshes"][mesh]["primitives"][primitive]["material"])?;
    let pinned_finish=change["action"]=="set-source-pinned-roughness";
    let name=if pinned_finish{"roughness"}else{change["property"].as_str().ok_or("E_TYPE: exact editable original material field")?};
    let (path,default,width,domain)=match name{
        "base-color"=>("/pbrMetallicRoughness/baseColorFactor",json!([1,1,1,1]),4,[0.,1.]),
        "metalness"=>("/pbrMetallicRoughness/metallicFactor",json!(1),1,[0.,1.]),
        "roughness"=>("/pbrMetallicRoughness/roughnessFactor",json!(1),1,[0.,1.]),
        "dielectric-ior"=>("/extensions/KHR_materials_ior/ior",json!(1.5),1,[1.,f32::MAX]),
        "specular-strength"=>("/extensions/KHR_materials_specular/specularFactor",json!(1),1,[0.,1.]),
        "clearcoat-strength"=>("/extensions/KHR_materials_clearcoat/clearcoatFactor",json!(0),1,[0.,1.]),
        "clearcoat-roughness"=>("/extensions/KHR_materials_clearcoat/clearcoatRoughnessFactor",json!(0),1,[0.,1.]),
        "clearcoat-normal-scale"=>("/extensions/KHR_materials_clearcoat/clearcoatNormalTexture/scale",json!(1),1,[-f32::MAX,f32::MAX]),
        "specular-color"=>("/extensions/KHR_materials_specular/specularColorFactor",json!([1,1,1]),3,[0.,f32::MAX]),
        "emissive-color"=>("/emissiveFactor",json!([0,0,0]),3,[0.,1.]),
        "emissive-strength"=>("/extensions/KHR_materials_emissive_strength/emissiveStrength",json!(1),1,[0.,f32::MAX]),
        "normal-scale"=>("/normalTexture/scale",json!(1),1,[-f32::MAX,f32::MAX]),
        "occlusion-strength"=>("/occlusionTexture/strength",json!(1),1,[0.,1.]),
        "alpha-cutoff"=>("/alphaCutoff",json!(0.5),1,[0.,f32::MAX]),
        _=>return Err("E_SCOPE: ordinary original material edit cannot replace another optical extension".into()),
    };
    let m=&doc["materials"][material];
    if !matches!(name,"base-color"|"alpha-cutoff")&&!m["extensions"]["KHR_materials_unlit"].is_null(){return Err("E_SCOPE: actual material has no lit factor authoring authority".into());}
    if name=="alpha-cutoff"&&m["alphaMode"]!="MASK"||name=="normal-scale"&&m["normalTexture"].is_null()||
        name=="occlusion-strength"&&m["occlusionTexture"].is_null()||
        name=="clearcoat-normal-scale"&&m["extensions"]["KHR_materials_clearcoat"]["clearcoatNormalTexture"].is_null(){
        return Err("E_SCOPE: selected material does not actually consume this field".into());
    }
    let before=m.pointer(path).cloned().unwrap_or(default);
    if !pinned_finish{compare(&before,&change["expected"])?;}
    if name=="dielectric-ior"&&numeric(&before)?<1.{return Err("E_SCOPE: ordinary exact edit cannot reinterpret the original fixed-Fresnel legacy sentinel".into());}
    require_untimed_material_field(doc,material,path,b,c)?;
    let after=if width==1{
        let n=numeric(&change["value"])?;
        if !(domain[0]..=domain[1]).contains(&n){return Err("E_RANGE: actual editable standard material factor".into());}
        json!(n)
    }else{
        let n=vector(&change["value"],width)?;
        if n.iter().any(|x|!(domain[0]..=domain[1]).contains(x)){return Err("E_RANGE: ordinary editable material RGBA".into());}
        json!(n)
    };
    let slot=ed.dedicated_material(doc,node,primitive,b,c)?;
    replace_material_field(&mut doc["materials"][slot],path,after.clone())?;
    if name=="dielectric-ior"{ensure_extension(doc,"KHR_materials_ior",b,c)?;}
    if matches!(name,"specular-strength"|"specular-color"){ensure_extension(doc,"KHR_materials_specular",b,c)?;}
    if matches!(name,"clearcoat-strength"|"clearcoat-roughness"|"clearcoat-normal-scale"){ensure_extension(doc,"KHR_materials_clearcoat",b,c)?;}
    if name=="emissive-strength"{ensure_extension(doc,"KHR_materials_emissive_strength",b,c)?;}
    Ok(json!({"action":"set-material-factor","node":node,"primitive":primitive,"sourceMaterial":material,"material":slot,
        "property":name,"path":path,"before":before,"after":after,"otherAnimatedMaterialChannelsRetained":true}))
}

fn map_scope(name:&str)->Result<&'static str>{match name{
    "base-color"=>Ok("/pbrMetallicRoughness/baseColorTexture"),
    "metallic-roughness"=>Ok("/pbrMetallicRoughness/metallicRoughnessTexture"),
    "normal"=>Ok("/normalTexture"),"occlusion"=>Ok("/occlusionTexture"),"emissive"=>Ok("/emissiveTexture"),
    "specular-strength"=>Ok("/extensions/KHR_materials_specular/specularTexture"),
    "specular-color"=>Ok("/extensions/KHR_materials_specular/specularColorTexture"),
    "clearcoat-strength"=>Ok("/extensions/KHR_materials_clearcoat/clearcoatTexture"),
    "clearcoat-roughness"=>Ok("/extensions/KHR_materials_clearcoat/clearcoatRoughnessTexture"),
    "clearcoat-normal"=>Ok("/extensions/KHR_materials_clearcoat/clearcoatNormalTexture"),
    _=>Err("E_SCOPE: exact standard texture usage selector".into()),
}}
fn bound_map(doc:&Value,part:&Value,map:usize,uv:usize)->Result<()>{
    let texture=doc["textures"].get(map).ok_or("E_BINDING: selected texture must be an exact original embedded texture")?;
    let image=doc["images"].get(index(&texture["source"])?).ok_or("E_BINDING: actual original texture image")?;
    if image["bufferView"].is_null()||!image["uri"].is_null(){
        return Err("E_CAPABILITY: exact original texture lane requires embedded image data, not a remote resource".into());
    }
    if part["attributes"].get(&format!("TEXCOORD_{uv}")).is_none(){
        return Err("E_BINDING: selected material map cannot consume an unauthored UV set".into());
    }
    Ok(())
}
fn material_visual(doc:&mut Value,ed:&mut Editor,scope:&Scope,change:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let node=scope.node(change)?;let primitive=index(&change["primitive"])?;
    let mesh=index(&doc["nodes"][node]["mesh"])?;
    let part=&doc["meshes"][mesh]["primitives"][primitive];
    let material=index(&part["material"])?;
    let body=&doc["materials"][material];
    let action=change["action"].as_str().ok_or("E_INTERNAL: scoped material action")?;
    b.charge(256,c)?;
    let (path,before,after,extension,binding)=if action=="set-alpha-mode"{
        let after=change["value"].as_str().filter(|v|matches!(*v,"OPAQUE"|"MASK"|"BLEND"))
            .ok_or("E_TYPE: ordinary original GLB alpha coverage mode")?;
        ("/alphaMode".to_owned(),body.get("alphaMode").cloned().unwrap_or_else(||json!("OPAQUE")),json!(after),false,Value::Null)
    }else{
        let channel=change["textureSlot"].as_str().ok_or("E_TYPE: exact original map slot")?;
        let base=map_scope(channel)?;
        let info=body.pointer(base).filter(|v|v.is_object()).ok_or("E_SCOPE: selected original material does not own this map")?;
        if channel!="base-color"&&!body["extensions"]["KHR_materials_unlit"].is_null(){
            return Err("E_SCOPE: selected unlit material does not consume this optical map".into());
        }
        let property=change["property"].as_str().ok_or("E_TYPE: exact original map property")?;
        let transform=info.get("extensions").and_then(|v|v.get("KHR_texture_transform"));
        let field=|key:&str,default:Value|transform.and_then(|v|v.get(key)).cloned().unwrap_or(default);
        let default_uv=info.get("texCoord").cloned().unwrap_or_else(||json!(0));
        let prior_uv=field("texCoord",default_uv);
        let (suffix,before,after,extension)=match property{
            "texture"=>("/index",info["index"].clone(),json!(index(&change["value"])?),false),
            "uv-set"=>("/extensions/KHR_texture_transform/texCoord",prior_uv.clone(),json!(index(&change["value"])?),true),
            "offset"=>("/extensions/KHR_texture_transform/offset",field("offset",json!([0,0])),json!(vector(&change["value"],2)?),true),
            "scale"=>("/extensions/KHR_texture_transform/scale",field("scale",json!([1,1])),json!(vector(&change["value"],2)?),true),
            "rotation"=>("/extensions/KHR_texture_transform/rotation",field("rotation",json!(0)),json!(numeric(&change["value"])?),true),
            _=>return Err("E_SCOPE: exact original material texture property".into()),
        };
        let map=if property=="texture"{index(&after)?}else{index(&info["index"])?};
        let uv=if property=="uv-set"{index(&after)?}else{index(&prior_uv)?};
        bound_map(doc,part,map,uv)?;
        (format!("{base}{suffix}"),before,after,extension,json!({"slot":channel,"originalTexture":map,"originalUvSet":uv}))
    };
    compare(&before,&change["expected"])?;
    require_untimed_material_field(doc,material,&path,b,c)?;
    let slot=ed.dedicated_material(doc,node,primitive,b,c)?;
    replace_material_field(&mut doc["materials"][slot],&path,after.clone())?;
    if extension{ensure_extension(doc,"KHR_texture_transform",b,c)?;}
    Ok(json!({"action":action,"node":node,"primitive":primitive,"sourceMaterial":material,"material":slot,
        "path":path,"before":before,"after":after,"textureBinding":binding,"otherAnimatedMaterialChannelsRetained":true}))
}
fn camera_lens(doc:&mut Value,scope:&Scope,change:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let node=scope.node(change)?;let source=index(&doc["nodes"][node]["camera"])?;
    let previous=&doc["cameras"][source];
    if previous["type"]!="perspective"{return Err("E_SCOPE: standard camera lens change requires the original perspective camera".into());}
    if doc.get("extras").is_some_and(|v|v.get("asterionProductionCamera").is_some()){
        return Err("E_SCOPE: this source owns a signed calibrated production camera; use its bound camera operation".into());
    }
    let before=previous["perspective"]["yfov"].clone();compare(&before,&change["expected"])?;
    let after=numeric(&change["value"])?;
    if !(0.<after&&after<std::f32::consts::PI){return Err("E_RANGE: actual ordinary camera vertical field of view in radians".into());}
    let lane=format!("/cameras/{source}/perspective/yfov");
    for clip in optional_rows(&doc["animations"])?{for channel in rows(&clip["channels"])?{
        b.charge(16,c)?;
        if channel.pointer("/target/extensions/KHR_animation_pointer/pointer").and_then(Value::as_str)==Some(lane.as_str()){
            return Err("E_SCOPE: use the actual authored lens key for this animated original".into());
        }
    }}
    let mut census=0usize;for n in rows(&doc["nodes"])?{b.charge(8,c)?;census+=usize::from(n["camera"].as_u64()==Some(source as u64));}
    let slot=if census==1{source}else{
        reserve_tree(previous,b,c)?;let clone=previous.clone();
        let catalog=doc["cameras"].as_array_mut().ok_or("E_SHAPE: original camera catalog")?;
        let next=catalog.len();catalog.push(clone);row_mut(&mut doc["nodes"],node)?["camera"]=json!(next);next
    };
    doc["cameras"][slot]["perspective"]["yfov"]=json!(after);
    Ok(json!({"action":"set-camera-yfov","node":node,"originalCamera":source,"camera":slot,"before":before,"after":after}))
}

struct Access{start:usize,stride:usize,count:usize,width:usize,component_bytes:usize,kind:u64}
fn accessor(doc:&Value,id:usize,p:&Policy)->Result<Access>{
    let a=doc["accessors"].get(id).ok_or("E_BINDING: exact original accessor")?;
    if !a["sparse"].is_null()||a["normalized"]==true{
        return Err("E_CAPABILITY: this exact editable accessor needs preservation of its separately encoded sparse/normalized representation".into());
    }
    let width=match a["type"].as_str(){
        Some("SCALAR")=>1,Some("VEC2")=>2,Some("VEC3")=>3,Some("VEC4")=>4,
        _=>return Err("E_CAPABILITY: exact primitive or animation payload lane is not an ordinary dense vector".into()),
    };
    let kind=a["componentType"].as_u64().ok_or("E_TYPE: actual original accessor component encoding")?;
    let component_bytes=match kind{5121=>1,5123=>2,5125|5126=>4,_=>return Err("E_CAPABILITY: unsupported exact accessor component encoding for this edit".into())};
    let packed=width*component_bytes;
    let count=index(&a["count"])?;
    if count==0||count.checked_mul(width).is_none_or(|n|n>p.accessor_values){
        return Err("E_LIMIT: actual editable original dense payload extent".into());
    }
    let view=doc["bufferViews"].get(index(&a["bufferView"])?).ok_or("E_BINDING: exact original accessor view")?;
    if view["buffer"].as_u64()!=Some(0){
        return Err("E_CAPABILITY: scoped source editor cannot resolve an undeclared geometry buffer".into());
    }
    let start=view["byteOffset"].as_u64().map(usize::try_from).transpose()?.unwrap_or(0);
    let offset=a["byteOffset"].as_u64().map(usize::try_from).transpose()?.unwrap_or(0);
    let stride=view["byteStride"].as_u64().map(usize::try_from).transpose()?.unwrap_or(packed);
    if stride<packed||stride%component_bytes!=0||
        offset.checked_add((count-1).checked_mul(stride).ok_or("E_LIMIT: editable original stride extent")?)
            .and_then(|n|n.checked_add(packed)).is_none_or(|n|n>view["byteLength"].as_u64().and_then(|v|usize::try_from(v).ok()).unwrap_or(0)){
        return Err("E_INTEGRITY: editable original accessor does not fit its exact declared view".into());
    }
    let start=start.checked_add(offset).ok_or("E_LIMIT: actual original accessor address")?;
    Ok(Access{start,stride,count,width,component_bytes,kind})
}
fn span<'a>(source:&'a [u8],tail:&'a [u8],first:usize,len:usize)->Result<&'a [u8]>{
    let end=first.checked_add(len).ok_or("E_LIMIT: complete original editable byte span")?;
    if first<source.len(){source.get(first..end).ok_or_else(||"E_INTEGRITY: original accessible lane outside source span".into())}
    else{tail.get(first-source.len()..end-source.len()).ok_or_else(||"E_INTEGRITY: appended editable lane outside retained span".into())}
}
fn float_rows(doc:&Value,source:&[u8],tail:&[u8],id:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Access,Vec<f32>)>{
    let domain=accessor(doc,id,p)?;
    if domain.kind!=5126{return Err("E_CAPABILITY: editable conventional numeric changes require exact original float lane".into());}
    let elements=domain.count.checked_mul(domain.width).ok_or("E_LIMIT: original editable float elements")?;
    b.reserve(u64::try_from(elements)?.checked_mul(4).ok_or("E_LIMIT: original editable float workset")?)?;
    let mut values=Vec::new();values.try_reserve_exact(elements)?;
    for row in 0..domain.count{
        b.charge(u64::try_from(domain.width)?*8+32,c)?;
        let offset=domain.start.checked_add(row.checked_mul(domain.stride).ok_or("E_LIMIT: actual accessor row")?).ok_or("E_LIMIT: actual editable row offset")?;
        for sample in span(source,tail,offset,domain.width*4)?.chunks_exact(4){
            let value=f32::from_le_bytes(sample.try_into()?);
            if !value.is_finite(){return Err("E_INTEGRITY: nonfinite original editable lane".into());}
            values.push(value);
        }
    }
    Ok((domain,values))
}
fn triangle_indices(doc:&Value,source:&[u8],tail:&[u8],primitive:&Value,vertices:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    if primitive["mode"].as_u64().unwrap_or(4)!=4{
        return Err("E_CAPABILITY: exact per-vertex topology edit requires existing ordinary triangle primitives".into());
    }
    let domain=primitive.get("indices").filter(|v|!v.is_null()).map(index).transpose()?.map(|i|accessor(doc,i,p)).transpose()?;
    let count=domain.as_ref().map_or(vertices,|v|v.count);
    if count==0||count%3!=0||count>p.accessor_values{return Err("E_SHAPE: complete original triangle incidence".into());}
    if domain.as_ref().is_some_and(|v|v.width!=1||v.kind==5126){return Err("E_TYPE: conventional triangle indices need actual unsigned scalar storage".into());}
    b.reserve(u64::try_from(count)?.checked_mul(8).ok_or("E_LIMIT: actual original editable triangle incidence")?)?;
    let mut triangles=Vec::new();triangles.try_reserve_exact(count/3)?;
    for triangle in 0..count/3{
        b.charge(96,c)?;
        let mut face=[0;3];
        for corner in 0..3{
            let i=triangle*3+corner;
            let v=if let Some(source_domain)=&domain{
                let offset=source_domain.start.checked_add(i.checked_mul(source_domain.stride).ok_or("E_LIMIT: exact editable index row")?)
                    .ok_or("E_LIMIT: exact editable index offset")?;
                let data=span(source,tail,offset,source_domain.component_bytes)?;
                match source_domain.kind{
                    5121=>usize::from(data[0]),5123=>usize::from(u16::from_le_bytes(data.try_into()?)),
                    5125=>usize::try_from(u32::from_le_bytes(data.try_into()?))?,
                    _=>return Err("E_TYPE: original conventional unsigned vertex index".into()),
                }
            }else{i};
            if v>=vertices{return Err("E_INTEGRITY: original primitive triangle index out of bounds".into());}face[corner]=v;
        }
        triangles.push(face);
    }
    Ok(triangles)
}
impl Editor{
    fn replacement_accessor(&mut self,doc:&mut Value,source:&[u8],original:usize,width:usize,values:&[f32],b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if width==0||values.is_empty()||values.len()%width!=0{return Err("E_SHAPE: exact edited binary accessor payload".into());}
        let old=doc["accessors"].get(original).ok_or("E_BINDING: original editable accessor row")?;
        reserve_tree(old,b,c)?;let mut replacement=old.clone();
        let old_view=doc["bufferViews"].get(index(&old["bufferView"])?).ok_or("E_BINDING: original payload view")?;
        let target=old_view["target"].clone();
        let start=source.len().checked_add(self.tail.len()).ok_or("E_LIMIT: append-only edited GLB address")?;
        if start%4!=0{return Err("E_INTEGRITY: original padded conventional asset cannot align a new editable lane".into());}
        let size=values.len().checked_mul(4).ok_or("E_LIMIT: actual edited binary lane")?;
        b.reserve(u64::try_from(size)?.checked_add(1536).ok_or("E_LIMIT: new independently retained edited buffer view")?)?;
        self.tail.try_reserve_exact(size)?;
        let mut lo=vec![f32::INFINITY;width];let mut hi=vec![f32::NEG_INFINITY;width];
        for (i,&value) in values.iter().enumerate(){
            if i%1024==0{b.charge(u64::try_from((values.len()-i).min(1024))?*12,c)?;}
            self.tail.extend_from_slice(&value.to_le_bytes());let axis=i%width;
            lo[axis]=lo[axis].min(value);hi[axis]=hi[axis].max(value);
        }
        let views=doc["bufferViews"].as_array_mut().ok_or("E_SHAPE: actual editable conventional buffer views")?;
        let view=views.len();let mut definition=json!({"buffer":0,"byteOffset":start,"byteLength":size});
        if !target.is_null(){definition["target"]=target;}
        views.push(definition);
        replacement["bufferView"]=json!(view);
        let object=replacement.as_object_mut().ok_or("E_TYPE: actual new accessor object")?;
        object.remove("byteOffset");
        if object.contains_key("min"){object.insert("min".into(),json!(lo));}
        if object.contains_key("max"){object.insert("max".into(),json!(hi));}
        let accessors=doc["accessors"].as_array_mut().ok_or("E_SHAPE: retained conventional accessor catalog")?;
        let i=accessors.len();accessors.push(replacement);Ok(i)
    }
}
fn local_point(values:&[f32],i:usize)->[f64;3]{[f64::from(values[3*i]),f64::from(values[3*i+1]),f64::from(values[3*i+2])]}
fn local_orientation(vertices:[[f64;3];3])->[f64;3]{
    let [a,z,u]=vertices;
    let v:[f64;3]=std::array::from_fn(|i|z[i]-a[i]);let w:[f64;3]=std::array::from_fn(|i|u[i]-a[i]);
    [v[1]*w[2]-v[2]*w[1],v[2]*w[0]-v[0]*w[2],v[0]*w[1]-v[1]*w[0]]
}
fn verify_position_change(before:&[f32],after:&[f32],triangles:&[[usize;3]],vertex:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize)>{
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(triangles.len())?.checked_mul(16).ok_or("E_LIMIT: edited face and unchanged face exact domains")?)?;
        let mut domains=Vec::new();domains.try_reserve_exact(triangles.len())?;
        let mut edited=0usize;
        for (i,row) in triangles.iter().enumerate(){
            b.charge(48,c)?;
            if row.contains(&vertex){
                let a=local_orientation(row.map(|i|local_point(before,i)));
                let z=local_orientation(row.map(|i|local_point(after,i)));
                let side=a.into_iter().zip(z).map(|(a,z)|a*z).sum::<f64>();
                if !side.is_finite()||side<=0.{return Err("E_GEOMETRY: edit would degenerate or reverse an actually incident original triangle".into());}
                domains.push(i+1);edited+=1;
            }else{domains.push(0);}
        }
        if edited==0{return Err("E_BINDING: selected edit vertex is not part of any actual source face".into());}
        let bound=|values:&[f32],b:&mut Budget|->Result<(usize,BTreeSet<[usize;2]>)>{
            let tree=crate::native_geometry::Bvh::build(triangles.len(),8,|i|Ok(triangles[i].map(|v|local_point(values,v))),b,c)?;
            let scan=tree.cross_surface_intersections(triangles,&domains,p.pairs,p.pairs,b,c);
            b.release(tree.resident_bytes());drop(tree);
            let (tested,pairs)=scan?;
            if pairs.len()>=p.pairs{return Err("E_LIMIT: actual original local intersection readback exceeds the admitted witness budget".into());}
            b.reserve(u64::try_from(pairs.len())?.checked_mul(80).ok_or("E_LIMIT: actual distinct topology witnesses")?)?;
            let ordered=pairs.into_iter().map(|mut p|{p.sort();p}).collect();
            Ok((tested,ordered))
        };
        let (old_count,old)=bound(before,b)?;let (new_count,new)=bound(after,b)?;
        if !new.is_subset(&old){return Err("E_GEOMETRY: scoped original position edit introduces an actual local self-intersection".into());}
        Ok((edited,old_count.checked_add(new_count).ok_or("E_LIMIT: actual local topology checks")?))
    })
}
fn vertex_position(doc:&mut Value,source:&[u8],ed:&mut Editor,scope:&Scope,change:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let node=scope.node(change)?;let primitive=index(&change["primitive"])?;let vertex=index(&change["vertex"])?;
    let source_mesh=index(&doc["nodes"][node]["mesh"])?;
    let part=&doc["meshes"][source_mesh]["primitives"][primitive];
    let position=index(&part["attributes"]["POSITION"])?;
    let (domain,before)=float_rows(doc,source,&ed.tail,position,p,b,c)?;
    if domain.width!=3||vertex>=domain.count{return Err("E_BINDING: exact editable original primitive POSITION vertex".into());}
    let start=vertex*3;
    compare(&json!(&before[start..start+3]),&change["expected"])?;
    let new=vector(&change["value"],3)?;
    // Preserve independently authored normals, tangents, morph deltas,
    // uv/colour and skin accessors. Geometric position is the only explicit
    // selected authority; shading changes must be authored separately.
    let faces=triangle_indices(doc,source,&ed.tail,part,domain.count,p,b,c)?;
    b.reserve(u64::try_from(before.len())?.checked_mul(4).ok_or("E_LIMIT: concurrent original and changed POSITION lanes")?)?;
    let mut after=before.clone();after[start..start+3].copy_from_slice(&new);
    let (incident,checks)=verify_position_change(&before,&after,&faces,vertex,p,b,c)?;
    let selected=ed.dedicated_mesh(doc,node,b,c)?;
    let replacement=ed.replacement_accessor(doc,source,position,3,&after,b,c)?;
    row_mut(&mut doc["meshes"][selected]["primitives"],primitive)?["attributes"]["POSITION"]=json!(replacement);
    Ok(json!({"action":"set-vertex-position","node":node,"originalMesh":source_mesh,"mesh":selected,"primitive":primitive,
        "vertex":vertex,"before":&before[start..start+3],"after":new,"incidentTriangles":incident,"independentLocalPairChecks":checks,
        "otherAuthoredVertexAndMorphFieldsUnchanged":true,"originalBinaryPreserved":true}))
}

fn pointer_owner_active(path:&str,doc:&Value,scope:&Scope,allow_shared:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let parse=|prefix:&str|->Option<usize>{path.strip_prefix(prefix)?.split('/').next()?.parse().ok()};
    let material=parse("/materials/");let camera=parse("/cameras/");let light=parse("/extensions/KHR_lights_punctual/lights/");
    if material.is_none()&&camera.is_none()&&light.is_none(){
        return Err("E_SCOPE: exact pointer edit requires admitted standard material, camera or light authority".into());
    }
    let mut active=false;let mut also_other_scene=false;
    for node in 0..scope.nodes{
        b.charge(24,c)?;
        let n=&doc["nodes"][node];
        let used=if let Some(id)=material{
            if n["mesh"].is_null(){false}else{
                let mut found=false;
                for part in rows(&doc["meshes"][index(&n["mesh"])?]["primitives"])?{
                    b.charge(8,c)?;found|=part["material"].as_u64()==Some(id as u64);
                }
                found
            }
        }else if let Some(id)=camera{n["camera"].as_u64()==Some(id as u64)}
        else{n.pointer("/extensions/KHR_lights_punctual/light").and_then(Value::as_u64)==light.map(|n|n as u64)};
        if used{
            let selected=scope.active.contains(&node);
            active|=selected;
            also_other_scene|=scope.membership[node]>u32::from(selected);
        }
    }
    if !active{return Err("E_SCOPE: original pointer key does not address admitted active material, camera or light authority".into());}
    if also_other_scene&&!allow_shared{return Err("E_SCOPE: timed pointer also has a different scene audience; explicit shared-node authorization is required".into());}
    Ok(())
}
fn animation_key(doc:&mut Value,source:&[u8],ed:&mut Editor,scope:&Scope,change:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(192,c)?;
    let clip=index(&change["clip"])?;let lane=index(&change["channel"])?;let key=index(&change["key"])?;
    let channel=&doc["animations"][clip]["channels"][lane];let target=&channel["target"];
    let path=target["path"].as_str().ok_or("E_SCOPE: actual original animated channel path")?;
    let node=if path=="pointer"{
        let pointer=target.pointer("/extensions/KHR_animation_pointer/pointer").and_then(Value::as_str)
            .ok_or("E_SCOPE: actual editable standard animation pointer")?;
        pointer_owner_active(pointer,doc,scope,change["allowSharedSceneNode"]==true,b,c)?;None
    }else{
        if !matches!(path,"translation"|"rotation"|"scale"|"weights"){return Err("E_SCOPE: unrecognized conventional animation target lane".into());}
        let node=index(&target["node"])?;
        if !scope.active.contains(&node){return Err("E_SCOPE: original animation targets a node outside this exact selected scene".into());}
        if scope.membership[node]>1&&change["allowSharedSceneNode"]!=true{
            return Err("E_SCOPE: actual authored animation node is shared with another source scene".into());
        }
        Some(node)
    };
    let sampler=index(&channel["sampler"])?;
    let record=doc["animations"][clip]["samplers"].get(sampler).ok_or("E_BINDING: actual edited sampler")?;
    let mode=record["interpolation"].as_str().unwrap_or("LINEAR");
    let multiplicity=if mode=="CUBICSPLINE"{3}else if matches!(mode,"LINEAR"|"STEP"){1}else{return Err("E_CAPABILITY: actual authored sampler interpolation".into());};
    let (clock,times)=float_rows(doc,source,&ed.tail,index(&record["input"])?,p,b,c)?;
    let output=index(&record["output"])?;
    let (domain,mut values)=float_rows(doc,source,&ed.tail,output,p,b,c)?;
    if clock.width!=1||key>=clock.count||times.windows(2).any(|p|p[0]>=p[1])||times.first().is_none_or(|v|*v<0.){
        return Err("E_CLOCK: indexed independently retained original animation key is absent or out of order".into());
    }
    let slots=clock.count.checked_mul(multiplicity).ok_or("E_LIMIT: exact original animation slots")?;
    let width=values.len()/slots;
    if width==0||width.checked_mul(slots)!=Some(values.len())||path!="weights"&&width!=domain.width||
        path=="rotation"&&width!=4||matches!(path,"translation"|"scale")&&width!=3||
        path=="weights"&&domain.width!=1{
        return Err("E_SHAPE: actual animation keys, tangent slots and original output component count disagree".into());
    }
    let target_index=(key*multiplicity+usize::from(multiplicity==3))*width;
    let before=json!(&values[target_index..target_index+width]);
    compare(&before,&change["expected"])?;
    let replacement=vector(&change["value"],width)?;
    if path=="rotation"{quaternion(&replacement)?;}
    values[target_index..target_index+width].copy_from_slice(&replacement);
    if path=="scale"{
        let seconds=times.iter().copied().map(f64::from).collect::<Vec<_>>();
        b.reserve(u64::try_from(times.len())?.checked_mul(8).ok_or("E_LIMIT: actual directed scale clock copy")?)?;
        let work=std::cell::Cell::new(0u64);let maximum=b.max_work.saturating_sub(b.work);
        let allowed=crate::scene_asset::component_pose::admit_scale(&seconds,&values,mode,&|cost|{
            if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED: editable original scale lane".into());}
            let next=work.get().checked_add(cost).filter(|n|*n<=maximum).ok_or("E_BUDGET: actual original scale interval proof")?;
            work.set(next);Ok(())
        });
        b.charge(work.get(),c)?;allowed?;
    }
    let actual_target=target.clone();
    let mut stored=record.clone();
    let after=ed.replacement_accessor(doc,source,output,domain.width,&values,b,c)?;
    stored["output"]=json!(after);
    let list=doc["animations"][clip]["samplers"].as_array_mut().ok_or("E_SHAPE: actual authored clip sampler catalog")?;
    let new_sampler=list.len();list.push(stored);
    doc["animations"][clip]["channels"][lane]["sampler"]=json!(new_sampler);
    Ok(json!({"action":"set-key-value","node":node,"clip":clip,"channel":lane,"originalSampler":sampler,"sampler":new_sampler,
        "key":key,"timeSecondsExactBinary32":times[key],"target":actual_target,"before":before,"after":replacement,
        "clockTangentsAndUnaffectedSamplerChannelsPreserved":true}))
}

fn address(raw:&Value,digest:&str,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let bytes=raw.get("nativeBytes").unwrap_or(raw).as_array().filter(|v|!v.is_empty()&&v.len()<=p.source_bytes)
        .ok_or("E_LIMIT: actual pinned original editable GLB byte extent")?;
    b.reserve(u64::try_from(bytes.len())?)?;let mut result=Vec::new();result.try_reserve_exact(bytes.len())?;
    let mut sha=Sha256::new();
    for chunk in bytes.chunks(65536){
        b.charge(u64::try_from(chunk.len())?*4,c)?;
        let first=result.len();
        for n in chunk{result.push(u8::try_from(n.as_u64().ok_or("E_TYPE: actual original GLB byte")?)?);}
        sha.update(&result[first..]);
    }
    if format!("{:x}",sha.finalize())!=digest{return Err("E_BINDING: selected conventional source bytes no longer match their immutable digest".into());}
    Ok(result)
}
fn original_core(raw:&[u8])->Result<gltf::binary::Glb<'_>>{
    if raw.len()<28||raw.len()%4!=0||usize::try_from(u32::from_le_bytes(raw[8..12].try_into()?))?!=raw.len(){
        return Err("E_INTEGRITY: exact bounded original GLB container extent".into());
    }
    Ok(gltf::binary::Glb::from_slice(raw)?)
}
fn verify_preservation(before:&Value,after:&Value,scope:&Scope,results:&[Value],original:&[u8],reopened:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    // Static document hierarchy and actual original media/skin bindings
    // are intentionally untouched. The old binary, including original
    // inverse-bind, vertex, texture and untouched key spans, is retained
    // byte-for-byte before any append-only replacement accessor.
    b.charge(u64::try_from(original.len())?,c)?;
    if !reopened.starts_with(original){return Err("E_INTEGRITY: changed original binary payload prefix".into());}
    for key in ["asset","scenes","scene","skins","textures","images","samplers","extensions","extras"]{
        let bytes=crate::native_program::value_bytes(&before[key],b.max_bytes,0)?;
        b.charge(bytes.div_ceil(8)+1,c)?;
        if before[key]!=after[key]{return Err(format!("E_INTEGRITY: unexpected alteration of protected original {key} domain").into());}
    }
    let prior=rows(&before["nodes"])?;let current=rows(&after["nodes"])?;
    if prior.len()!=current.len()||current.len()!=scope.nodes{return Err("E_INTEGRITY: actual original graph vocabulary changed".into());}
    let mut changes=BTreeSet::<(usize,&str)>::new();
    for edit in results{
        b.charge(32,c)?;
        let action=edit["action"].as_str().ok_or("E_INTERNAL: actual original edit receipt")?;
        match action{
            "set-node-rest"=>{changes.insert((index(&edit["node"])?,edit["property"].as_str().ok_or("E_INTERNAL: selected numeric field")?));},
            "set-material-factor"|"set-material-map"|"set-alpha-mode"|"set-vertex-position"=>{changes.insert((index(&edit["node"])?,"mesh"));},
            "set-camera-yfov"=>{changes.insert((index(&edit["node"])?,"camera"));},
            "set-key-value"=>{},
            _=>return Err("E_INTERNAL: untyped conventional edit receipt".into()),
        }
    }
    for (i,(a,z)) in prior.iter().zip(current).enumerate(){
        let a=a.as_object().ok_or("E_TYPE: actual original graph node")?;let z=z.as_object().ok_or("E_TYPE: actual reopened graph node")?;
        for key in a.keys().chain(z.keys()){
            b.charge(u64::try_from(key.len())?+24,c)?;
            if !changes.contains(&(i,key.as_str()))&&a.get(key)!=z.get(key){
                return Err("E_INTEGRITY: unaffected authored scene node property changed in independent reopening".into());
            }
        }
    }
    for key in ["accessors","bufferViews"]{
        let a=rows(&before[key])?;let z=rows(&after[key])?;
        if z.len()<a.len(){return Err("E_INTEGRITY: original accessor or view catalog truncated".into());}
        for (old,new) in a.iter().zip(z){
            b.charge(64,c)?;
            if old!=new{return Err("E_INTEGRITY: preserved original accessors or byte views changed".into());}
        }
    }
    Ok(json!({"activeOriginalNodeCount":scope.active.len(),"originalSceneGraphAndSkinBindingsPreserved":true,
        "originalEmbeddedTextureAndBufferBytesPreserved":true,"originalBinaryBytes":original.len(),
        "appendedChangedAccessorBytes":reopened.len()-original.len(),"kind":"actual reopened original graph and append-only edited standard binary carrier"}))
}

fn sampled_lane(doc:&Value,raw:&[u8],access:usize,start:usize,width:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let d=accessor(doc,access,p)?;
    if d.kind!=5126||width==0||start.checked_add(width).is_none_or(|n|n>d.count*d.width){
        return Err("E_EXPORT: exact independently reopened affected lane coordinates".into());
    }
    b.reserve(u64::try_from(width)?.checked_mul(96).ok_or("E_LIMIT: decoded edited key values")?)?;
    let mut values=Vec::new();values.try_reserve_exact(width)?;
    for value in start..start+width{
        b.charge(32,c)?;
        let row=(value/d.width).checked_mul(d.stride).and_then(|n|n.checked_add(d.start))
            .and_then(|n|n.checked_add((value%d.width)*4)).ok_or("E_LIMIT: independently decoded changed lane address")?;
        let got=f32::from_le_bytes(span(raw,&[],row,4)?.try_into()?);
        if !got.is_finite(){return Err("E_EXPORT: nonfinite independently decoded changed value".into());}values.push(got);
    }
    Ok(json!(values))
}
type ExactGuardPose=(Option<usize>,u64,u64);
fn world_guard_pose(value:&Value)->Result<ExactGuardPose>{
    if value.as_object().is_none_or(|v|v.len()!=2)||value.get("clip").is_none()||
        value["time"].as_object().is_none_or(|v|v.len()!=2){
        return Err("E_SCOPE: world-surface verification needs its exact signed clip and rational seconds".into());
    }
    let clip=value.get("clip").filter(|v|!v.is_null()).map(index).transpose()?;
    let numerator=value["time"]["numerator"].as_u64().ok_or("E_CLOCK: nonnegative exact world pose numerator")?;
    let denominator=value["time"]["denominator"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: positive exact world pose denominator")?;
    let mut a=numerator;let mut z=denominator;
    while z!=0{let remainder=a%z;a=z;z=remainder;}
    if clip.is_none()&&numerator!=0{return Err("E_CLOCK: a rest-pose guard cannot name nonzero playback time without a clip".into());}
    Ok((clip,numerator/a,denominator/a))
}
fn guard_edited_world(raw:&[u8],edited:&[u8],scene:usize,receipts:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut poses=BTreeMap::<ExactGuardPose,BTreeSet<usize>>::new();
    for receipt in receipts{
        if let Some(pose)=receipt.get("worldGuardPose"){
            b.charge(64,c)?;b.reserve(384)?;
            poses.entry(world_guard_pose(pose)?).or_default().insert(index(&receipt["node"])?);
        }
    }
    let mut witnesses=Vec::new();witnesses.try_reserve_exact(poses.len())?;
    for ((clip,numerator,denominator),targets) in poses{
        let seconds=numerator as f64/denominator as f64;
        let receipt=b.with_live_scope(|b|{
            let old=crate::scene_asset::original_world_guard::scoped_world_witness(raw,scene,clip,seconds,&targets,p.pairs,b,c)?;
            let new=crate::scene_asset::original_world_guard::scoped_world_witness(edited,scene,clip,seconds,&targets,p.pairs,b,c)?;
            b.charge(u64::try_from(old.pairs.len().checked_add(new.pairs.len()).ok_or("E_LIMIT: exact world intersection comparison")?)?
                .checked_mul(256).ok_or("E_LIMIT: original world witnesses comparison work")?,c)?;
            if old.triangles!=new.triangles||old.edited_components!=new.edited_components{
                return Err("E_INTEGRITY: independently sampled edited-world triangle universe changed".into());
            }
            if let Some(first)=new.pairs.difference(&old.pairs).next(){
                return Err(format!("E_GEOMETRY: edited original introduces a cross-component world-boundary intersection between node/primitive/face {:?} and {:?}",first[0],first[1]).into());
            }
            Ok(json!({"schema":"asterion.e03-original-world-guard/1","scene":scene,"clip":clip,
                "time":{"numerator":numerator,"denominator":denominator},"observedBinary64Seconds":seconds,
                "editedOriginalNodeIds":targets,"retainedWorldTriangles":new.triangles,"editedActualComponents":new.edited_components,
                "originalTestedPairs":old.tested,"reopenedEditedTestedPairs":new.tested,"previousExactIntersections":old.pairs.len(),
                "retainedExactIntersections":new.pairs.len(),"newCrossComponentBoundaryIntersections":0,
                "originalAndEditedConventionalSourcesReopened":true,"continuousPoseOrSolidContainmentCertified":false}))
        })?;
        reserve_tree(&receipt,b,c)?;witnesses.push(receipt);
    }
    Ok(Value::Array(witnesses))
}
fn world_sweep_axes(value:&Value)->Result<(usize,crate::operative::contracts::Rational,crate::operative::contracts::Rational)>{
    use crate::operative::contracts::Rational;
    if value.as_object().is_none_or(|fields|fields.len()!=3){
        return Err("E_SCOPE: whole original sweep requires one actual clip and two rational bounds".into());
    }
    let clip=index(&value["clip"])?;
    let start:Rational=serde_json::from_value(value["start"].clone())?;
    let end:Rational=serde_json::from_value(value["end"].clone())?;
    if start.numerator<0||!start.compare(&end)?.is_lt(){
        return Err("E_CLOCK: positive exact original world sweep extent".into());
    }
    Ok((clip,start,end))
}
fn guard_swept_world(raw:&[u8],edited:&[u8],scene:usize,receipts:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut witnessed=Vec::new();let mut selected=BTreeSet::new();let mut selected_keys=BTreeSet::new();
    for receipt in receipts{
        if let Some(sweep)=receipt.get("worldSweep"){
            let (clip,start,end)=world_sweep_axes(sweep)?;let node=index(&receipt["node"])?;
            b.charge(256,c)?;b.reserve(256)?;
            if !selected.insert((node,clip,start.numerator,start.denominator,end.numerator,end.denominator)){continue;}
            let proof=b.with_live_scope(|b|{
                let original=crate::scene_asset::original_world_guard::scoped_world_sweep(raw,scene,clip,start,end,node,p.pairs,b,c)?;
                let actual=crate::scene_asset::original_world_guard::scoped_world_sweep(edited,scene,clip,start,end,node,p.pairs,b,c)?;
                if original["actualTriangles"]!=actual["actualTriangles"]{
                    return Err("E_INTEGRITY: actual independently reopened swept triangle census changed".into());
                }
                Ok(json!({"oracle":"independent complete original and edited world-surface bounds on the same signed interval",
                    "boundaryOnly":true,"original":original,"reopenedEdited":actual}))
            })?;
            reserve_tree(&proof,b,c)?;witnessed.push(proof);
        }
        if receipt["completeWorldKeySweep"]==true{
            let node=index(&receipt["node"])?;let clip=index(&receipt["clip"])?;
            let lane=index(&receipt["channel"])?;let key=index(&receipt["key"])?;
            let path=receipt["target"]["path"].as_str().ok_or("E_SCOPE: actual guarded original geometry channel")?;
            b.charge(128,c)?;b.reserve(256)?;
            if !selected_keys.insert((clip,lane,key)){continue;}
            let proof=b.with_live_scope(|b|{
                let original=crate::scene_asset::original_world_guard::scoped_world_key_sweep(raw,scene,clip,node,path,key,p.pairs,b,c)?;
                let reopened=crate::scene_asset::original_world_guard::scoped_world_key_sweep(edited,scene,clip,node,path,key,p.pairs,b,c)?;
                for field in ["actualTriangles","authoredBinary32PoseEnclosure","affectedActualSurfacePrimitives"]{
                    if original[field]!=reopened[field]{return Err("E_INTEGRITY: original animation edit changed geometry support or its actual time domain".into());}
                }
                Ok(json!({"oracle":"independently reopen the complete active original and edited world over the actual changed key domain",
                    "boundaryOnly":true,"channel":lane,"original":original,"reopenedEdited":reopened}))
            })?;
            reserve_tree(&proof,b,c)?;witnessed.push(proof);
        }
    }
    Ok(Value::Array(witnessed))
}
fn verify_changed_lanes(doc:&Value,raw:&[u8],receipts:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let mut complete=BTreeSet::<(usize,usize,usize,&str)>::new();let mut total=0usize;
        for receipt in receipts.iter().rev(){
            b.charge(96,c)?;
            let id=|name:&str|index(&receipt[name]);
            let kind=receipt["action"].as_str().ok_or("E_INTERNAL: actual verified original edit kind")?;
            b.reserve(128)?;
            let (key,observed)=match kind{
                "set-node-rest"=>{
                    let n=id("node")?;let field=receipt["property"].as_str().ok_or("E_INTERNAL: selected authored rest field")?;
                    ((n,usize::MAX,0,field),doc["nodes"][n][field].clone())
                },
                "set-material-factor"|"set-material-map"|"set-alpha-mode"=>{
                    let n=id("node")?;let part=id("primitive")?;let mesh=index(&doc["nodes"][n]["mesh"])?;
                    let part=&doc["meshes"][mesh]["primitives"][part];
                    let actual=index(&part["material"])?;
                    let field=receipt["path"].as_str().ok_or("E_INTERNAL: actual selected conventional PBR field")?;
                    if let Some(slot)=receipt["textureBinding"]["slot"].as_str(){
                        let map=doc["materials"][actual].pointer(map_scope(slot)?).ok_or("E_EXPORT: actual independently reopened original map")?;
                        let uv=map.pointer("/extensions/KHR_texture_transform/texCoord").or_else(||map.get("texCoord")).map(index).transpose()?.unwrap_or(0);
                        bound_map(doc,part,index(&map["index"])?,uv)?;
                    }
                    let part=id("primitive")?;
                    ((n,part,usize::MAX,field),doc["materials"][actual].pointer(field).ok_or("E_EXPORT: selected edited PBR factor missing")?.clone())
                },
                "set-camera-yfov"=>{
                    let n=id("node")?;let actual=index(&doc["nodes"][n]["camera"])?;
                    ((n,usize::MAX,0,kind),doc["cameras"][actual]["perspective"]["yfov"].clone())
                },
                "set-vertex-position"=>{
                    let n=id("node")?;let part=id("primitive")?;let index_=id("vertex")?;let mesh=index(&doc["nodes"][n]["mesh"])?;
                    let position=index(&doc["meshes"][mesh]["primitives"][part]["attributes"]["POSITION"])?;
                    let first=index_.checked_mul(3).ok_or("E_LIMIT: actual edited vertex row")?;
                    ((n,part,index_,kind),sampled_lane(doc,raw,position,first,3,p,b,c)?)
                },
                "set-key-value"=>{
                    let clip=id("clip")?;let lane=id("channel")?;let key=id("key")?;
                    let chan=&doc["animations"][clip]["channels"][lane];let sampler=index(&chan["sampler"])?;
                    let actual=&doc["animations"][clip]["samplers"][sampler];
                    let clock=sampled_lane(doc,raw,index(&actual["input"])?,key,1,p,b,c)?;
                    compare(&clock[0],&receipt["timeSecondsExactBinary32"])?;
                    let tracks=if actual["interpolation"]=="CUBICSPLINE"{3}else{1};
                    let width=rows(&receipt["after"])?.len();
                    let first=key.checked_mul(tracks).and_then(|v|v.checked_add(usize::from(tracks==3)))
                        .and_then(|v|v.checked_mul(width)).ok_or("E_LIMIT: exact original edited animation key row")?;
                    ((clip,lane,key,kind),sampled_lane(doc,raw,index(&actual["output"])?,first,width,p,b,c)?)
                },
                _=>return Err("E_INTERNAL: unknown edited scene property in independent readback".into()),
            };
            if complete.insert(key){compare(&observed,&receipt["after"])?;total+=1;}
        }
        Ok(total)
    })
}

pub(super) fn revise(encoded:&Value,digest:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    revise_source(Some(encoded),None,exact_digest(digest)?,request,policy,b,c,None)
}

// Ordinary Knowledge runs own a verified source file and a private staging
// directory. Preserve the same edit and reopening checks without expanding
// every octet of two GLBs into serde_json::Value instances.
pub(crate) fn revise_native_bytes(bytes:Vec<u8>,request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let digest=format!("{:x}",Sha256::digest(&bytes));
    let limits=crate::scene_asset::RenderBudget::default();
    let policy=json!({"schema":"asterion.e03-editable-original-glb-policy/1",
        "maximumSourceBytes":limits.resource_bytes,"maximumSceneNodes":limits.nodes,
        "maximumEdits":limits.vertices,"maximumAccessorValues":limits.vertices*16,
        "maximumChangedGeometryPairs":limits.triangles});
    let mut output=Vec::new();
    revise_source(None,Some(bytes),&digest,request,&policy,b,c,Some(&mut output))?;
    b.reserve(u64::try_from(output.capacity())?)?;
    Ok(output)
}

fn revise_source(encoded:Option<&Value>,direct:Option<Vec<u8>>,digest:&str,request:&Value,policy:&Value,
                 b:&mut Budget,c:&AtomicBool,mut sink:Option<&mut Vec<u8>>)->Result<Value>{
    let p=Policy::read(policy)?;
    if request["schema"]!="asterion.e03-edit-original-glb/1"||request.as_object().is_none_or(|row|row.len()!=3){
        return Err("E_TYPE: exact typed independently editable original GLB request".into());
    }
    let selected_scene=request.get("scene").filter(|row|!row.is_null());
    let edits=rows(&request["edits"])?;
    if edits.len()>p.edits{return Err("E_LIMIT: signed artifact edit count".into());}
    let output=b.with_live_scope(|b|{
        let raw=match (encoded,direct){
            (Some(value),None)=>address(value,digest,&p,b,c)?,
            (None,Some(bytes)) if !bytes.is_empty()&&bytes.len()<=p.source_bytes=>{
                b.reserve(u64::try_from(bytes.capacity())?)?;
                b.charge(u64::try_from(bytes.len())?*4,c)?;
                bytes
            },
            _=>return Err("E_LIMIT: exact original GLB extent".into()),
        };
        let initial=original_core(&raw)?;
        let bin=initial.bin.as_deref().ok_or("E_TYPE: actual original embedded conventional binary")?;
        let (typed,original,_)=crate::scene_asset::reopen_editable_glb_document(&raw,&initial.json,bin,selected_scene,b,c)?;
        let scene=if let Some(scene)=selected_scene{index(scene)?}else{
            typed.default_scene().or_else(||if typed.scenes().len()==1{typed.scenes().next()}else{None})
                .ok_or("E_SCOPE: multiple existing source scenes need an explicit selection when no default is declared")?.index()
        };
        if typed.buffers().count()!=1{return Err("E_CAPABILITY: actual editable GLB must own one embedded primary buffer".into());}
        drop(typed);
        let original_scope=Scope::read(&original,scene,&p,b,c)?;
        reserve_tree(&original,b,c)?;let mut candidate=original.clone();
        let mut ed=Editor::default();let mut receipts=Vec::new();
        receipts.try_reserve_exact(edits.len())?;
        for change in edits{
            b.charge(64,c)?;
            let action=change["action"].as_str().ok_or("E_TYPE: exact scoped conventional edit action")?;
            let selector:&[&str]=match action{
                "set-node-rest"=>&["node","property"],"set-material-factor"=>&["node","primitive","property"],
                "set-source-pinned-roughness"=>&["node","primitive"],
                "set-material-map"=>&["node","primitive","textureSlot","property"],"set-alpha-mode"=>&["node","primitive"],
                "set-world-guarded-vertex-position"=>&["node","primitive","vertex","pose"],
                "set-world-swept-vertex-position"=>&["node","primitive","vertex","sweep"],
                "set-camera-yfov"=>&["node"],"set-vertex-position"=>&["node","primitive","vertex"],
                "set-key-value"|"set-world-swept-key-value"=>&["clip","channel","key"],
                _=>return Err("E_SCOPE: unknown scoped independently editable scene action".into()),
            };
            let fields=change.as_object().ok_or("E_TYPE: exact original edit object")?;
            if !["action","expected","value"].iter().chain(selector).all(|key|fields.contains_key(*key))||
                fields.keys().any(|key|!["action","expected","value","allowSharedSceneNode"].contains(&key.as_str())
                    &&!selector.contains(&key.as_str()))||
                fields.get("allowSharedSceneNode").is_some_and(|v|!v.is_boolean()){
                return Err("E_SCOPE: undeclared or missing selector in exact conventional change".into());
            }
            if action=="set-source-pinned-roughness"&&exact_digest(&change["expected"])?!=digest{
                return Err("E_CONFLICT: picked original surface does not belong to the referenced exact model bytes".into());
            }
            let receipt=match Some(action){
                Some("set-node-rest")=>node_rest(&mut candidate,&original_scope,change,b,c)?,
                Some("set-material-factor"|"set-source-pinned-roughness")=>material_factor(&mut candidate,&mut ed,&original_scope,change,b,c)?,
                Some("set-material-map"|"set-alpha-mode")=>material_visual(&mut candidate,&mut ed,&original_scope,change,b,c)?,
                Some("set-camera-yfov")=>camera_lens(&mut candidate,&original_scope,change,b,c)?,
                Some("set-vertex-position")=>vertex_position(&mut candidate,bin,&mut ed,&original_scope,change,&p,b,c)?,
                Some("set-world-guarded-vertex-position")=>{
                    let (clip,numerator,denominator)=world_guard_pose(&change["pose"])?;
                    let mut receipt=vertex_position(&mut candidate,bin,&mut ed,&original_scope,change,&p,b,c)?;
                    receipt["worldGuardPose"]=json!({"clip":clip,"time":{"numerator":numerator,"denominator":denominator}});
                    receipt
                },
                Some("set-world-swept-vertex-position")=>{
                    let (clip,start,end)=world_sweep_axes(&change["sweep"])?;
                    let mut receipt=vertex_position(&mut candidate,bin,&mut ed,&original_scope,change,&p,b,c)?;
                    receipt["worldSweep"]=json!({"clip":clip,"start":start,"end":end});
                    receipt
                },
                Some("set-key-value")=>animation_key(&mut candidate,bin,&mut ed,&original_scope,change,&p,b,c)?,
                Some("set-world-swept-key-value")=>{
                    let mut receipt=animation_key(&mut candidate,bin,&mut ed,&original_scope,change,&p,b,c)?;
                    if receipt["node"].is_null(){return Err("E_SCOPE: optical property change is not a geometric world-motion key".into());}
                    receipt["completeWorldKeySweep"]=json!(true);
                    receipt
                },
                _=>return Err("E_SCOPE: unknown scoped independently editable scene action".into()),
            };
            reserve_tree(&receipt,b,c)?;receipts.push(receipt);
        }
        if !ed.tail.is_empty(){
            candidate["buffers"][0]["byteLength"]=json!(bin.len().checked_add(ed.tail.len()).ok_or("E_LIMIT: actual edited conventional buffer")?);
        }
        let edited=if edits.is_empty(){b.reserve(u64::try_from(raw.len())?)?;raw.clone()}
            else{material_glb::serialize(&candidate,bin,&ed.tail,b,c)?};
        if edited.len()>p.source_bytes{return Err("E_LIMIT: signed independently editable output byte extent".into());}
        let independently_reopened=original_core(&edited)?;
        let outgoing=independently_reopened.bin.as_deref().ok_or("E_EXPORT: exact edited asset embedded bytes")?;
        let selected=json!(scene);
        let (_,readback,appearance)=crate::scene_asset::reopen_editable_glb_document(&edited,&independently_reopened.json,outgoing,Some(&selected),b,c)?;
        b.charge(u64::try_from(edited.len())?,c)?;
        let sha=format!("{:x}",Sha256::digest(&edited));
        if readback!=candidate{return Err("E_INTEGRITY: independently reopened editable source document differs from the exact authored revision".into());}
        let mut proof=verify_preservation(&original,&readback,&original_scope,&receipts,bin,outgoing,b,c)?;
        proof["independentlyReopenedFinalChangedLanes"]=json!(verify_changed_lanes(&readback,outgoing,&receipts,&p,b,c)?);
        proof["independentWorldMotionPoseGuard"]=guard_edited_world(&raw,&edited,scene,&receipts,&p,b,c)?;
        proof["independentContinuousOriginalWorldGuard"]=guard_swept_world(&raw,&edited,scene,&receipts,&p,b,c)?;
        if let Some(target)=sink.take(){
            *target=edited;
            return Ok(Value::Null);
        }
        let sizes=|key:&str|readback[key].as_array().map_or(0,Vec::len);
        let view=readback["nodes"].as_array().ok_or("E_SHAPE: actual reopened scene graph")?;
        b.reserve(u64::try_from(view.len())?.checked_mul(384).ok_or("E_LIMIT: retained editable graph view")?)?;
        let active=view.iter().enumerate().filter(|(i,_)|original_scope.active.contains(i)).map(|(i,v)|
            json!({"node":i,"name":v["name"],"mesh":v["mesh"],"skin":v["skin"],"camera":v["camera"],"children":v["children"]})).collect::<Vec<_>>();
        let size=u64::try_from(edited.len())?.checked_mul(std::mem::size_of::<Value>()as u64)
            .and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: portable editable octet output alongside source")?;
        b.reserve(size)?;
        Ok(json!({"schema":"asterion.e03-editable-original-glb-revision/1","state":"editable-import-revised","canonicalMutation":false,
            "originalSha256":digest,"editedSha256":sha,"scene":scene,"originalSourcePreserved":true,
            "activeGraph":active,"reopenedNativeOpticalTracks":appearance,"proof":proof,"edits":receipts,
            "catalogue":{"meshes":sizes("meshes"),"materials":sizes("materials"),"skins":sizes("skins"),
                "animations":sizes("animations"),"images":sizes("images"),"cameras":sizes("cameras")},
            "artifact":{"bytes":{"nativeBytes":edited},"mime":"model/gltf-binary","format":"glb","sha256":sha}}))
    })?;
    let actual=crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(actual)?;b.charge(actual.div_ceil(32)+1,c)?;Ok(output)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn original(b:&mut Budget,c:&AtomicBool)->Vec<u8>{
        let mut bin=Vec::<u8>::new();
        for value in [-1f32,-1.,0.,1.,-1.,0.,0.,1.,0.,0.,1.,0.,0.,0.,0.,0.25,0.]{
            bin.extend_from_slice(&value.to_le_bytes());
        }
        let doc=json!({"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0,2,3,4]}],
            "nodes":[{"name":"assembly","children":[1]},
                {"name":"plate","mesh":0},{"name":"unchanged plate","mesh":0,"translation":[0,0,-1]},
                {"name":"independent articulation"},{"name":"original camera","camera":0,"translation":[0,0,3]}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0}]}],
            "materials":[{"pbrMetallicRoughness":{"roughnessFactor":0.75,"baseColorFactor":[1,0.5,0.25,1]}}],
            "cameras":[{"type":"perspective","perspective":{"yfov":0.75,"znear":0.125,"zfar":20}}],
            "animations":[{"name":"independent articulation","samplers":[{"input":1,"output":2,"interpolation":"LINEAR"}],
                "channels":[{"sampler":0,"target":{"node":3,"path":"translation"}}]}],
            "buffers":[{"byteLength":68}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36,"target":34962},
                {"buffer":0,"byteOffset":36,"byteLength":8},{"buffer":0,"byteOffset":44,"byteLength":24}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[-1,-1,0],"max":[1,1,0]},
                {"bufferView":1,"componentType":5126,"count":2,"type":"SCALAR","min":[0],"max":[1]},
                {"bufferView":2,"componentType":5126,"count":2,"type":"VEC3"}]});
        material_glb::serialize(&doc,&bin,&[],b,c).unwrap()
    }
    fn policy()->Value{
        json!({"schema":"asterion.e03-editable-original-glb-policy/1","maximumSourceBytes":65536,
            "maximumSceneNodes":64,"maximumEdits":16,"maximumAccessorValues":1024,"maximumChangedGeometryPairs":128})
    }

    #[test]
    fn editable_original_texture_and_mask_control_actual_selected_component_only(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let raw=original(&mut b,&c);let core=original_core(&raw).unwrap();
        let mut doc:Value=serde_json::from_slice(&core.json).unwrap();
        let mut bin=core.bin.as_deref().unwrap().to_vec();let uv_start=bin.len();
        for value in [0.25f32,0.5,0.25,0.5,0.25,0.5]{bin.extend_from_slice(&value.to_le_bytes());}
        let mut picture=Vec::new();
        {
            image::ImageEncoder::write_image(image::codecs::png::PngEncoder::new(&mut picture),&[255,0,0,255,0,255,0,0],2,1,image::ExtendedColorType::Rgba8).unwrap();
        }
        let image_start=bin.len();bin.extend_from_slice(&picture);while bin.len()%4!=0{bin.push(0);}
        doc["bufferViews"].as_array_mut().unwrap().extend([
            json!({"buffer":0,"byteOffset":uv_start,"byteLength":24,"target":34962}),
            json!({"buffer":0,"byteOffset":image_start,"byteLength":picture.len()})]);
        doc["accessors"].as_array_mut().unwrap().push(json!({"bufferView":3,"componentType":5126,"count":3,"type":"VEC2"}));
        doc["meshes"][0]["primitives"][0]["attributes"]["TEXCOORD_0"]=json!(3);
        doc["images"]=json!([{"mimeType":"image/png","bufferView":4}]);
        doc["samplers"]=json!([{"magFilter":9728,"minFilter":9728,"wrapS":33071,"wrapT":33071}]);
        doc["textures"]=json!([{"source":0,"sampler":0}]);
        doc["materials"][0]["pbrMetallicRoughness"]["baseColorTexture"]=json!({"index":0});
        doc["materials"][0]["doubleSided"]=json!(true);
        doc["buffers"][0]["byteLength"]=json!(bin.len());
        let original=material_glb::serialize(&doc,&bin,&[],&mut b,&c).unwrap();
        let digest=json!(format!("{:x}",Sha256::digest(&original)));let bytes=json!({"nativeBytes":original});
        let request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[
            {"action":"set-material-map","node":1,"primitive":0,"textureSlot":"base-color","property":"offset","expected":[0,0],"value":[0.5,0]},
            {"action":"set-alpha-mode","node":1,"primitive":0,"expected":"OPAQUE","value":"MASK"},
            {"action":"set-material-factor","node":1,"primitive":0,"property":"alpha-cutoff","expected":0.5,"value":0.75}]});
        let result=revise(&bytes,&digest,&request,&policy(),&mut b,&c).unwrap();
        assert_eq!(result["proof"]["independentlyReopenedFinalChangedLanes"],3);
        let actual=result["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let budget=crate::scene_asset::RenderBudget::default();
        let asset=crate::scene_asset::NativeAsset::load(&actual,&Value::Null,json!({}),&budget,&c).unwrap();
        let render=|node|asset.render(48,48,&crate::scene_asset::NativeView::from_value(
            &json!({"authoredCameraNode":4,"isolation":[node],"background":[0,0,0,0]})).unwrap(),&budget,&c).unwrap();
        assert!(render(1).face_ids().iter().all(|id|*id==u32::MAX));
        assert!(render(2).face_ids().iter().any(|id|*id!=u32::MAX));
        let mut wrong=request;
        wrong["edits"][0]["property"]=json!("uv-set");wrong["edits"][0]["expected"]=json!(0);wrong["edits"][0]["value"]=json!(1);
        assert!(revise(&bytes,&digest,&wrong,&policy(),&mut b,&c).unwrap_err().to_string().contains("unauthored UV set"));
    }

    #[test]
    fn selected_original_specular_tint_changes_lit_pixels_without_retinting_sibling(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let raw=original(&mut b,&c);let core=original_core(&raw).unwrap();
        let mut doc:Value=serde_json::from_slice(&core.json).unwrap();
        doc["materials"][0]=json!({"doubleSided":true,"pbrMetallicRoughness":{
            "roughnessFactor":0.35,"metallicFactor":0,"baseColorFactor":[0,0,0,1]}});
        let original=material_glb::serialize(&doc,core.bin.as_deref().unwrap(),&[],&mut b,&c).unwrap();
        let request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[
            {"action":"set-material-factor","node":1,"primitive":0,"property":"specular-color","expected":[1,1,1],"value":[2,0,0]},
            {"action":"set-material-factor","node":1,"primitive":0,"property":"specular-strength","expected":1,"value":0.5}]});
        let result=revise(&json!({"nativeBytes":original.clone()}),&json!(format!("{:x}",Sha256::digest(&original))),
            &request,&policy(),&mut b,&c).unwrap();
        assert_eq!(result["proof"]["independentlyReopenedFinalChangedLanes"],2);
        let edited=result["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let budget=crate::scene_asset::RenderBudget::default();
        let render=|raw:&[u8],node:usize|{
            let asset=crate::scene_asset::NativeAsset::load(raw,&Value::Null,json!({}),&budget,&c).unwrap();
            let view=crate::scene_asset::NativeView::from_value(&json!({"authoredCameraNode":4,
                "isolation":[node],"background":[0,0,0,0],"lighting":{"ambient":[0,0,0],"hemisphere":[0,0,0],
                "directional":[{"direction":[0,0,1],"radiance":[4,4,4]}],"exposure":1,"toneMap":"linear"}})).unwrap();
            let pixels=asset.render(48,48,&view,&budget,&c).unwrap();
            let pixel=24*48+24;assert_ne!(pixels.face_ids()[pixel],u32::MAX);
            let value=pixels.rgba();[value[4*pixel],value[4*pixel+1],value[4*pixel+2]]
        };
        let reference=render(&original,1);assert!(reference[0]>24&&reference[0]==reference[1]&&reference[1]==reference[2]);
        let changed=render(&edited,1);assert!(changed[0]>24&&changed[1]<4&&changed[2]<4);
        assert_eq!(render(&original,2),render(&edited,2));
    }

    #[test]
    fn required_clearcoat_reopens_and_scoped_edit_changes_only_the_actual_coated_lobe(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let baseline=original(&mut b,&c);let core=original_core(&baseline).unwrap();
        let mut doc:Value=serde_json::from_slice(&core.json).unwrap();
        doc["extensionsUsed"]=json!(["KHR_materials_clearcoat","KHR_materials_specular"]);
        doc["extensionsRequired"]=json!(["KHR_materials_clearcoat"]);
        doc["materials"][0]=json!({"doubleSided":true,
            "pbrMetallicRoughness":{"roughnessFactor":0.75,"metallicFactor":0,"baseColorFactor":[0,0,0,1]},
            "extensions":{"KHR_materials_specular":{"specularFactor":0},
                "KHR_materials_clearcoat":{"clearcoatFactor":1,"clearcoatRoughnessFactor":0.3}}});
        let sealed=material_glb::serialize(&doc,core.bin.as_deref().unwrap(),&[],&mut b,&c).unwrap();
        let proof=revise(&json!({"nativeBytes":sealed.clone()}),&json!(format!("{:x}",Sha256::digest(&sealed))),
            &json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[
                {"action":"set-material-factor","node":1,"primitive":0,"property":"clearcoat-strength","expected":1,"value":0}]}),&policy(),&mut b,&c).unwrap();
        let edited=proof["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let budget=crate::scene_asset::RenderBudget::default();
        let render=|raw:&[u8],node:usize|{
            let asset=crate::scene_asset::NativeAsset::load(raw,&Value::Null,json!({}),&budget,&c).unwrap();
            let view=crate::scene_asset::NativeView::from_value(&json!({"authoredCameraNode":4,
                "isolation":[node],"lighting":{"ambient":[0,0,0],"directional":[{"direction":[0,0,1],"radiance":[1,1,1]}],
                "exposure":1,"toneMap":"linear"}})).unwrap();
            let shown=asset.render(48,48,&view,&budget,&c).unwrap();
            shown.rgba()[4*(24*48+24)]
        };
        assert!(render(&sealed,1)>30);
        assert_eq!(render(&edited,1),0);
        assert_eq!(render(&edited,2),render(&sealed,2));
    }

    #[test]
    fn original_hierarchy_local_primitive_edits_and_original_animation_reopen_without_flattening(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=original(&mut b,&c);
        let digest=json!(format!("{:x}",Sha256::digest(&source)));let bytes=json!({"nativeBytes":source});
        let request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":null,"edits":[
            {"action":"set-node-rest","node":0,"property":"translation","expected":[0,0,0],"value":[0.25,0,0]},
            {"action":"set-vertex-position","node":1,"primitive":0,"vertex":0,"expected":[-1,-1,0],"value":[-0.875,-1,0]},
            {"action":"set-material-factor","node":1,"primitive":0,"property":"roughness","expected":0.75,"value":0.5},
            {"action":"set-camera-yfov","node":4,"expected":0.75,"value":0.875},
            {"action":"set-key-value","clip":0,"channel":0,"key":1,"expected":[0,0.25,0],"value":[0,0.5,0]}]});
        let outcome=revise(&bytes,&digest,&request,&policy(),&mut b,&c).unwrap();
        assert_eq!(outcome["proof"]["independentlyReopenedFinalChangedLanes"],5);
        assert_eq!(outcome["proof"]["originalSceneGraphAndSkinBindingsPreserved"],true);
        let actual=outcome["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()as u8).collect::<Vec<_>>();
        let old_core=original_core(&source).unwrap();let new_core=original_core(&actual).unwrap();
        assert!(new_core.bin.as_deref().unwrap().starts_with(old_core.bin.as_deref().unwrap()));
        let reopened:Value=serde_json::from_slice(&new_core.json).unwrap();
        assert_eq!(reopened["nodes"][0]["children"],json!([1]));
        assert_eq!(reopened["nodes"][2]["mesh"],0);
        assert_eq!(reopened["meshes"][0]["primitives"][0]["material"],0);
        assert_eq!(reopened["materials"][0]["pbrMetallicRoughness"]["roughnessFactor"],0.75);
        assert_eq!(reopened["animations"][0]["samplers"][0]["output"],2);
        let no_edits=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[]});
        let unchanged=revise(&bytes,&digest,&no_edits,&policy(),&mut b,&c).unwrap();
        assert_eq!(unchanged["editedSha256"],digest);
        assert_eq!(unchanged["artifact"]["bytes"],bytes);
        let mut stale=request;
        stale["edits"][0]["expected"]=json!([1,0,0]);
        assert!(revise(&bytes,&digest,&stale,&policy(),&mut b,&c).unwrap_err().to_string().contains("E_CONFLICT"));
        stale["edits"]=json!([{"action":"set-source-pinned-roughness","node":1,"primitive":0,"expected":digest,"value":0.35}]);
        let scoped=revise(&bytes,&digest,&stale,&policy(),&mut b,&c).unwrap();
        assert_eq!(scoped["edits"][0]["before"],0.75);
        assert_eq!(scoped["proof"]["independentlyReopenedFinalChangedLanes"],1);
        stale["edits"][0]["expected"]=json!("0000000000000000000000000000000000000000000000000000000000000000");
        assert!(revise(&bytes,&digest,&stale,&policy(),&mut b,&c).unwrap_err().to_string().contains("exact model bytes"));
    }
    #[test]
    fn exact_posed_world_guard_rejects_intersections_absent_from_a_local_source_mesh(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let raw=original(&mut b,&c);let digest=json!(format!("{:x}",Sha256::digest(&raw)));let bytes=json!({"nativeBytes":raw});
        let mut request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[
            {"action":"set-world-guarded-vertex-position","node":1,"primitive":0,"vertex":0,"expected":[-1,-1,0],
                "value":[-1.,-1.,-0.25],"pose":{"clip":0,"time":{"numerator":1,"denominator":2}}}]});
        let clean=revise(&bytes,&digest,&request,&policy(),&mut b,&c).unwrap();
        let witnessed=&clean["proof"]["independentWorldMotionPoseGuard"][0];
        assert_eq!(witnessed["newCrossComponentBoundaryIntersections"],0);
        assert_eq!(witnessed["continuousPoseOrSolidContainmentCertified"],false);
        request["edits"][0]["value"]=json!([-1,-1,-2]);
        assert!(revise(&bytes,&digest,&request,&policy(),&mut b,&c).unwrap_err().to_string().contains("cross-component world-boundary intersection"));
        request["edits"][0]["action"]=json!("set-vertex-position");
        request["edits"][0].as_object_mut().unwrap().remove("pose");
        let only_local=revise(&bytes,&digest,&request,&policy(),&mut b,&c).unwrap();
        assert_eq!(only_local["proof"]["independentWorldMotionPoseGuard"],json!([]));
    }
    #[test]
    fn real_translating_sibling_can_hit_between_the_otherwise_clear_original_edit_endpoints(){
        let stop=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<33);
        let template=original(&mut b,&stop);let core=original_core(&template).unwrap();
        let mut document:Value=serde_json::from_slice(&core.json).unwrap();
        let mut bin=core.bin.as_deref().unwrap().to_vec();
        document["animations"][0]["channels"][0]["target"]["node"]=json!(2);
        for (i,n) in [-5f32,0.,-0.5,5.,0.,-0.5].into_iter().enumerate(){
            let offset=44+i*4;bin[offset..offset+4].copy_from_slice(&n.to_le_bytes());
        }
        let raw=material_glb::serialize(&document,&bin,&[],&mut b,&stop).unwrap();
        let digest=json!(format!("{:x}",Sha256::digest(&raw)));let bytes=json!({"nativeBytes":raw});
        let mut extremes=policy();extremes["maximumChangedGeometryPairs"]=json!(1024);
        let mut request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[{
            "action":"set-world-swept-vertex-position","node":1,"primitive":0,"vertex":0,"expected":[-1,-1,0],"value":[-1,-1,-0.25],
            "sweep":{"clip":0,"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1}}}]});
        let valid=revise(&bytes,&digest,&request,&extremes,&mut b,&stop).unwrap();
        assert_eq!(valid["proof"]["independentContinuousOriginalWorldGuard"][0]["reopenedEdited"]
            ["wholeActiveWorldBoundaryIntersectionFreeApartFromExplicitIncidence"],true);
        request["edits"][0]["value"]=json!([-1,-1,-1]);
        assert!(revise(&bytes,&digest,&request,&extremes,&mut b,&stop).is_err());
        let selected=&mut request["edits"][0];
        selected["action"]=json!("set-world-guarded-vertex-position");selected.as_object_mut().unwrap().remove("sweep");
        for numerator in [0,1]{
            request["edits"][0]["pose"]=json!({"clip":0,"time":{"numerator":numerator,"denominator":1}});
            assert!(revise(&bytes,&digest,&request,&extremes,&mut b,&stop).is_ok(),"endpoints alone both miss the original moving collision");
        }
        request["edits"][0]["pose"]=json!({"clip":0,"time":{"numerator":1,"denominator":2}});
        assert!(revise(&bytes,&digest,&request,&extremes,&mut b,&stop).unwrap_err().to_string().contains("world-boundary intersection"));
    }
    #[test]
    fn swept_original_surface_reopens_actual_skin_morph_and_normalized_cubic_articulation_together(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<33);
        let template=original(&mut b,&c);let core=original_core(&template).unwrap();
        let mut doc:Value=serde_json::from_slice(&core.json).unwrap();let mut bin=core.bin.as_deref().unwrap().to_vec();
        let f32s=|values:&[f32]|values.iter().flat_map(|value|value.to_le_bytes()).collect::<Vec<_>>();
        let mut append=|data:&[u8],kind:&str,component:usize,count:usize,target:Option<usize>,bounds:Option<([f32;3],[f32;3])>|{
            let offset=bin.len();bin.extend_from_slice(data);
            let mut view=json!({"buffer":0,"byteOffset":offset,"byteLength":data.len()});
            if let Some(target)=target{view["target"]=json!(target);}
            let views=doc["bufferViews"].as_array_mut().unwrap();let view_index=views.len();views.push(view);
            let mut entry=json!({"bufferView":view_index,"componentType":component,"type":kind,"count":count});
            if let Some((min,max))=bounds{entry["min"]=json!(min);entry["max"]=json!(max);}
            let access=doc["accessors"].as_array_mut().unwrap();let index=access.len();access.push(entry);index
        };
        let joints=append(&[0;12],"VEC4",5121,3,Some(34962),None);
        let weights=append(&f32s(&[1.,0.,0.,0.,1.,0.,0.,0.,1.,0.,0.,0.]),"VEC4",5126,3,Some(34962),None);
        let morph=append(&f32s(&[0.,0.,0.,0.,0.,0.,0.,0.,0.125]),"VEC3",5126,3,Some(34962),Some(([0.;3],[0.,0.,0.125])));
        let rotation=append(&f32s(&[
            0.,0.,0.,0., 0.,0.,0.,1., 0.,0.,0.,0.,
            0.,0.,0.,0., 0.,0.,0.70710677,0.70710677, 0.,0.,0.,0.
        ]),"VEC4",5126,6,None,None);
        let morph_timing=append(&f32s(&[0.,0.75]),"SCALAR",5126,2,None,None);
        let linear_rotation=append(&f32s(&[0.,0.,0.,1.,0.,0.,0.70710677,0.70710677]),"VEC4",5126,2,None,None);
        drop(append);doc["buffers"][0]["byteLength"]=json!(bin.len());
        doc["skins"]=json!([{"joints":[3]}]);doc["nodes"][1]["skin"]=json!(0);
        doc["meshes"][0]["weights"]=json!([0]);
        let primitive=&mut doc["meshes"][0]["primitives"][0];
        primitive["attributes"]["JOINTS_0"]=json!(joints);primitive["attributes"]["WEIGHTS_0"]=json!(weights);
        primitive["targets"]=json!([{"POSITION":morph}]);
        doc["animations"][0]["samplers"].as_array_mut().unwrap().extend([
            json!({"input":1,"output":rotation,"interpolation":"CUBICSPLINE"}),
            json!({"input":1,"output":morph_timing,"interpolation":"LINEAR"})]);
        doc["animations"][0]["channels"].as_array_mut().unwrap().extend([
            json!({"sampler":1,"target":{"node":3,"path":"rotation"}}),
            json!({"sampler":2,"target":{"node":1,"path":"weights"}})]);
        let raw=material_glb::serialize(&doc,&bin,&[],&mut b,&c).unwrap();
        let sha=json!(format!("{:x}",Sha256::digest(&raw)));let bytes=json!({"nativeBytes":raw});
        let mut guard=policy();guard["maximumChangedGeometryPairs"]=json!(2048);
        let request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[{
            "action":"set-world-swept-vertex-position","node":1,"primitive":0,"vertex":0,"expected":[-1,-1,0],"value":[-1,-1,-0.25],
            "sweep":{"clip":0,"start":{"numerator":0,"denominator":1},"end":{"numerator":1,"denominator":1}}}]});
        let output=revise(&bytes,&sha,&request,&guard,&mut b,&c).unwrap();
        let proof=&output["proof"]["independentContinuousOriginalWorldGuard"][0]["reopenedEdited"];
        assert_eq!(proof["wholeActiveWorldBoundaryIntersectionFreeApartFromExplicitIncidence"],true);
        assert!(proof["closedTimeCellsCertified"].as_u64().unwrap()>1);
        let key=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[{
            "action":"set-world-swept-key-value","clip":0,"channel":1,"key":1,
            "expected":[0.,0.,0.70710677,0.70710677],"value":[0.,0.,0.,1.]}]});
        let updated=revise(&bytes,&sha,&key,&guard,&mut b,&c).unwrap();
        let proof=&updated["proof"]["independentContinuousOriginalWorldGuard"][0]["reopenedEdited"];
        assert_eq!(proof["editedOriginalNode"],3); // the joint is not a mesh node
        assert_eq!(proof["affectedActualSurfacePrimitives"],1);
        assert_eq!(proof["authoredBinary32PoseEnclosure"],json!([0.,1.]));
        assert_eq!(updated["proof"]["independentlyReopenedFinalChangedLanes"],1);
        let mut crosses=key.clone();
        crosses["edits"][0]["channel"]=json!(0);
        crosses["edits"][0]["expected"]=json!([0.,0.25,0.]);
        crosses["edits"][0]["value"]=json!([0.,0.25,-2.]);
        assert!(revise(&bytes,&sha,&crosses,&guard,&mut b,&c).is_err(),
            "actual weighted skin moves through a sibling even though both original time endpoints can be clear");
        let mut unguarded=crosses;
        unguarded["edits"][0]["action"]=json!("set-key-value");
        let still_valid_document=revise(&bytes,&sha,&unguarded,&guard,&mut b,&c).unwrap();
        assert_eq!(still_valid_document["proof"]["independentContinuousOriginalWorldGuard"],json!([]));
        doc["animations"][0]["samplers"][1]=json!({"input":1,"output":linear_rotation,"interpolation":"LINEAR"});
        let linear=material_glb::serialize(&doc,&bin,&[],&mut b,&c).unwrap();
        let sha=json!(format!("{:x}",Sha256::digest(&linear)));let bytes=json!({"nativeBytes":linear});
        let output=revise(&bytes,&sha,&request,&guard,&mut b,&c).unwrap();
        assert_eq!(output["proof"]["independentContinuousOriginalWorldGuard"][0]["reopenedEdited"]
            ["wholeActiveWorldBoundaryIntersectionFreeApartFromExplicitIncidence"],true);
    }
    #[test]
    fn edited_geometry_proof_does_not_decode_or_misrepresent_original_texture_payloads(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let first=original(&mut b,&c);let core=original_core(&first).unwrap();
        let mut doc:Value=serde_json::from_slice(&core.json).unwrap();let mut data=core.bin.as_deref().unwrap().to_vec();
        let offset=data.len();data.extend_from_slice(&[1,2,3,4]);
        doc["buffers"][0]["byteLength"]=json!(data.len());
        doc["bufferViews"].as_array_mut().unwrap().push(json!({"buffer":0,"byteOffset":offset,"byteLength":4}));
        doc["images"]=json!([{"bufferView":3,"mimeType":"image/png"}]);
        let raw=material_glb::serialize(&doc,&data,&[],&mut b,&c).unwrap();
        let digest=json!(format!("{:x}",Sha256::digest(&raw)));let bytes=json!({"nativeBytes":raw});
        assert!(crate::scene_asset::NativeAsset::load(&raw,&Value::Null,json!({}),&crate::scene_asset::RenderBudget::default(),&c).is_err());
        let request=json!({"schema":"asterion.e03-edit-original-glb/1","scene":0,"edits":[{
            "action":"set-world-guarded-vertex-position","node":1,"primitive":0,"vertex":0,"expected":[-1,-1,0],"value":[-1,-1,-0.25],
            "pose":{"clip":0,"time":{"numerator":1,"denominator":2}}}]});
        let result=revise(&bytes,&digest,&request,&policy(),&mut b,&c).unwrap();
        assert_eq!(result["proof"]["originalEmbeddedTextureAndBufferBytesPreserved"],true);
        assert_eq!(result["proof"]["independentWorldMotionPoseGuard"][0]["newCrossComponentBoundaryIntersections"],0);
    }
}
