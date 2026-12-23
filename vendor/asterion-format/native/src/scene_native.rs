//! Exact material and deformation ingestion for retained native construction.
//! Source component/material/joint objects remain authoritative; no interchange
//! conversion or external renderer checkpoint is required for inspection.
use super::*;

fn optional_number(value:&Value,key:&str,default:f64)->Result<f64>{value.get(key).map(|v|v.as_f64().filter(|n|n.is_finite()).ok_or_else(||format!("E_TYPE: finite material {key}").into())).unwrap_or(Ok(default))}
fn optional_unsigned(value:&Value,key:&str)->Result<Option<u64>>{value.get(key).map(|v|v.as_u64().ok_or_else(||format!("E_TYPE: nonnegative material {key}").into())).transpose()}
fn optional_boolean(value:&Value,key:&str,default:bool)->Result<bool>{value.get(key).map(|v|v.as_bool().ok_or_else(||format!("E_TYPE: material boolean {key}").into())).unwrap_or(Ok(default))}

// Resolve the same stable native catalog identity used by conventional
// export. A string is a reference, never an inline material with implicit
// defaults. A component-owned object or absent binding stays independent.
pub(super) fn material_slot(root:&Value,reference:&Value,mut admit:impl FnMut(u64)->Result<()>)->Result<Option<usize>>{
    if reference.is_null()||reference.is_object(){return Ok(None);}
    let rows=root["materials"].as_array().ok_or("E_SCOPE: native material catalog")?;
    if let Some(name)=reference.as_str(){
        let component=root["components"].is_array();
        let flat=!component&&!root["parts"].is_array();
        let scan=48u64.checked_add(u64::try_from(name.len())?).ok_or("E_LIMIT: material identity work")?;
        for (index,row) in rows.iter().enumerate(){
            admit(scan)?;
            let original=row.get("gltf").unwrap_or(row);
            let label=if component&&row.get("gltf").is_none(){row["id"].as_str()}
                else if flat{row["id"].as_str().or_else(||original["name"].as_str())}
                else if component{original["name"].as_str()}else{row["name"].as_str()};
            if label==Some(name){
                if !row.is_object(){return Err("E_TYPE: actual named native material".into());}
                return Ok(Some(index));
            }
        }
        return Err("E_NOT_FOUND: assigned native material name is absent from the original palette".into());
    }
    admit(32)?;
    let index=usize::try_from(reference.as_u64().ok_or("E_TYPE: exact native material index, name or inline object")?)?;
    if rows.get(index).is_none_or(|row|!row.is_object()){return Err("E_SCOPE: actual native material index".into());}
    Ok(Some(index))
}

pub(super) fn floats<const N:usize>(value:&Value,c:&AtomicBool)->Result<Vec<[f32;N]>>{
    let rows=value.as_array().ok_or("E_TYPE: native attribute array")?;let mut result=Vec::with_capacity(rows.len());
    for(index,row)in rows.iter().enumerate(){if index%4096==0{check(c)?;}let row=row.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: native attribute row")?;
        let mut out=[0.;N];for k in 0..N{out[k]=row[k].as_f64().filter(|v|v.is_finite()&&v.abs()<=f32::MAX as f64).ok_or("E_TYPE: finite native attribute")?as f32;}result.push(out);
    }Ok(result)
}
pub(super) fn indices<const N:usize>(value:&Value,c:&AtomicBool)->Result<Vec<[u32;N]>>{
    let rows=value.as_array().ok_or("E_TYPE: native index array")?;let mut result=Vec::with_capacity(rows.len());
    for(index,row)in rows.iter().enumerate(){if index%4096==0{check(c)?;}let row=row.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: native index row")?;
        let mut out=[0;N];for k in 0..N{out[k]=u32::try_from(row[k].as_u64().ok_or("E_TYPE: native nonnegative index")?)?;}result.push(out);
    }Ok(result)
}
pub(super) struct Textures<'a>{
    pub images:Vec<TextureImage>,pub bytes:usize,pub sources:Vec<Value>,pub work:u64,pixels:usize,cache:BTreeMap<String,usize>,
    resolve:&'a dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,budget:&'a RenderBudget,scene_work:&'a Cell<u64>,
}
impl<'a> Textures<'a>{
    pub(super) fn portable_texture_parameters(value:&Value)->Result<(Value,Value)>{
        use gltf::texture::{MagFilter,MinFilter,WrappingMode};
        let native=Self::parameters(0,value)?;
        let wrapping=|mode|match mode{WrappingMode::Repeat=>10497,WrappingMode::ClampToEdge=>33071,WrappingMode::MirroredRepeat=>33648};
        let min=match native.min{MinFilter::Nearest=>9728,MinFilter::Linear=>9729,MinFilter::NearestMipmapNearest=>9984,
            MinFilter::LinearMipmapNearest=>9985,MinFilter::NearestMipmapLinear=>9986,MinFilter::LinearMipmapLinear=>9987};
        let mag=match native.mag{MagFilter::Nearest=>9728,MagFilter::Linear=>9729};
        let sampler=json!({"minFilter":min,"magFilter":mag,"wrapS":wrapping(native.wrap_s),"wrapT":wrapping(native.wrap_t)});
        let mut info=json!({"texCoord":native.texcoord});
        let scale=value.get("scale").filter(|v|v.is_array()).cloned();
        if value.get("offset").is_some()||value.get("rotation").is_some()||scale.is_some(){
            info["extensions"]=json!({"KHR_texture_transform":{"offset":value.get("offset").cloned().unwrap_or(json!([0.,0.])),
                "scale":scale.unwrap_or(json!([1.,1.])),"rotation":optional_number(value,"rotation",0.)?}});
        }
        Ok((info,sampler))
    }

    pub fn new(resolve:&'a dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,budget:&'a RenderBudget,scene_work:&'a Cell<u64>)->Self{
        Self{images:Vec::new(),bytes:0,sources:Vec::new(),work:0,pixels:0,cache:BTreeMap::new(),resolve,budget,scene_work}
    }
    fn charge(&mut self,work:u64)->Result<()>{
        let next=self.work.checked_add(work).filter(|n|*n<=self.budget.fragment_work).ok_or("E_RESOURCE_EXHAUSTED: bounded scene image decode work")?;
        self.scene_work.set(self.scene_work.get().checked_add(work).ok_or("E_LIMIT: observed scene texture work")?);
        self.work=next;Ok(())
    }
    fn image(&mut self,source:&Value,geometry_bytes:usize,c:&AtomicBool)->Result<usize>{
        let resource=source.as_str().or_else(||source["resource"].as_str());
        let encoded=source["bytes"]["nativeBytes"].as_array();
        // An optional pin on an authorized resource is still an exact byte
        // commitment. Embedded original bytes always require that commitment.
        let expected=if resource.is_some()||encoded.is_some(){
            match source.get("sha256"){
                Some(pin)=>{
                    check(c)?;self.charge(128)?;
                    Some(pin.as_str().filter(|v|v.len()==64&&v.bytes().all(|b|
                        b.is_ascii_digit()||matches!(b,b'a'..=b'f')))
                        .ok_or("E_INTEGRITY: exact native texture source digest")?)
                },
                None if encoded.is_some()=>return Err("E_INTEGRITY: retained glTF image digest".into()),
                None=>None,
            }
        }else{None};
        // This address is a disposable cache key within one immutable source
        // traversal only. Receipts below retain actual verified byte hashes.
        let key=if let Some(resource)=resource{format!("resource:{resource}")}else if encoded.is_some(){format!("encoded-source:{:p}",source)}else{
            let(_,encoded)=crate::native_program::canonical_extent(source,self.budget.decoded_bytes as u64,0)?;
            if encoded.checked_mul(8).is_none_or(|n|n>self.budget.decoded_bytes.saturating_sub(geometry_bytes+self.bytes)as u64){return Err("E_LIMIT: native texture identity scratch".into());}
            self.charge(encoded.checked_mul(4).ok_or("E_LIMIT: texture identity work")?)?;crate::operative::digest("native-material-pixels",source)?};
        if let Some(&index)=self.cache.get(&key){
            // The cache only shares decoded pixels. A later material's pin
            // must match the raw hash observed by the first real resolve.
            if expected.is_some_and(|pin|self.sources.get(index).and_then(|row|row["sha256"].as_str())!=Some(pin)){
                return Err("E_INTEGRITY: cached native texture source digest".into());
            }
            return Ok(index);
        }
        let allowance=self.budget.decoded_bytes.checked_sub(geometry_bytes+self.bytes).ok_or("E_LIMIT: native texture memory")?;
        let (width,height,rgba,receipt)=if resource.is_some()||encoded.is_some(){
            let raw=if let Some(resource)=resource{(self.resolve)(resource,self.budget.resource_bytes.min(allowance),c)?}else{
                if source["state"]!="materialized"{return Err("E_DEPENDENCY: retained glTF image is not materialized".into());}
                let values=encoded.ok_or("E_TYPE: owned image bytes")?;if values.len()>self.budget.resource_bytes.min(allowance){return Err("E_LIMIT: retained glTF image bytes".into());}
                let mut raw=Vec::with_capacity(values.len());for(index,value)in values.iter().enumerate(){if index%65536==0{check(c)?;}raw.push(u8::try_from(value.as_u64().ok_or("E_TYPE: actual glTF image byte")?)?);}raw
            };
            if raw.capacity()>self.budget.resource_bytes.min(allowance){return Err("E_LIMIT: texture resolver extent".into());}
            check(c)?;self.charge((raw.len()as u64).checked_mul(4).ok_or("E_LIMIT: texture header and digest work")?)?;
            let verified=hash(&raw);
            if expected.is_some_and(|pin|pin!=verified.as_str()){
                return Err("E_INTEGRITY: resolved native texture source digest".into());
            }
            let format=image::guess_format(&raw)?;if !matches!(format,image::ImageFormat::Png|image::ImageFormat::Jpeg){return Err("E_CAPABILITY: native texture codec".into());}
            let(w,h)=image::ImageReader::with_format(Cursor::new(&raw),format).into_dimensions()?;
            let pixels=(w as usize).checked_mul(h as usize).filter(|n|*n>0&&*n<=self.budget.texture_pixels.saturating_sub(self.pixels)).ok_or("E_LIMIT: native texture dimensions")?;
            let decoder=allowance.checked_sub(raw.capacity()).and_then(|n|n.checked_sub(pixels.checked_mul(4)?)).and_then(|n|n.checked_sub(65536))
                .filter(|n|*n>=pixels*8).ok_or("E_LIMIT: native texture decode scratch")?;
            let mut reader=image::ImageReader::with_format(Cursor::new(&raw),format);let mut limits=image::Limits::default();limits.max_alloc=Some(decoder as u64);reader.limits(limits);
            check(c)?;self.charge((pixels as u64).checked_mul(256).ok_or("E_LIMIT: texture decode work")?)?;
            let image=reader.decode()?.into_rgba8();check(c)?;if image.dimensions()!=(w,h){return Err("E_INTEGRITY: native texture decoded extent".into());}
            (w,h,image.into_raw(),json!({"resource":resource,"sourceImage":source["index"],"sha256":verified,"width":w,"height":h}))
        }else if let Some(shape)=source["shape"].as_array().filter(|v|v.len()==3){
            let height=u32::try_from(shape[0].as_u64().ok_or("E_SHAPE: native material texture height")?)?;
            let width=u32::try_from(shape[1].as_u64().ok_or("E_SHAPE: native material texture width")?)?;
            let channels=usize::try_from(shape[2].as_u64().filter(|n|matches!(*n,1|3|4)).ok_or("E_SHAPE: native material texture channels")?)?;
            let count=(width as usize).checked_mul(height as usize).filter(|n|*n>0&&*n<=self.budget.texture_pixels.saturating_sub(self.pixels))
                .ok_or("E_LIMIT: native material texture pixels")?;
            let extent=count.checked_mul(channels).ok_or("E_LIMIT: native material texture extent")?;
            let input=source["values"].as_array().filter(|v|v.len()==extent).ok_or("E_SHAPE: complete HWC texture samples")?;
            if count.checked_mul(8).is_none_or(|n|n>allowance){return Err("E_LIMIT: native HWC texture allocation".into());}
            let mut rgba=Vec::with_capacity(count*4);
            for (i,pixel) in input.chunks_exact(channels).enumerate(){
                if i%4096==0{check(c)?;}
                let mut color=[255u8;4];
                for (j,value) in pixel.iter().enumerate(){
                    let sample=value.as_f64().filter(|n|n.is_finite()&&(0. ..=255.).contains(n)&&n.fract()==0.)
                        .ok_or("E_TYPE: exact native HWC texture byte channel")? as u8;
                    color[j]=sample;
                }
                if channels==1{color[1]=color[0];color[2]=color[0];}
                rgba.extend_from_slice(&color);
            }
            self.charge((count as u64).checked_mul(64).ok_or("E_LIMIT: native HWC texture work")?)?;
            (width,height,rgba,json!({"nativePixels":key,"width":width,"height":height}))
        }else{
            let rows=source.get("rgba").unwrap_or(source).as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: native texture RGBA rows")?;
            let height=u32::try_from(rows.len())?;let width=u32::try_from(rows[0].as_array().ok_or("E_SHAPE: native texture row")?.len())?;
            let count=(width as usize).checked_mul(height as usize).filter(|n|*n>0&&*n<=self.budget.texture_pixels.saturating_sub(self.pixels)).ok_or("E_LIMIT: native texture pixels")?;
            self.charge((count as u64).checked_mul(64).ok_or("E_LIMIT: native texture conversion work")?)?;
            if count.checked_mul(8).is_none_or(|n|n>allowance){return Err("E_LIMIT: native texture allocation".into());}
            let byte_values=source["dtype"]=="u8";let mut rgba=Vec::with_capacity(count*4);
            for(index,row)in rows.iter().enumerate(){if index%64==0{check(c)?;}let row=row.as_array().filter(|v|v.len()==width as usize).ok_or("E_SHAPE: native texture rectangular rows")?;
                for pixel in row{let pixel=pixel.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: native texture RGBA pixel")?;
                    for channel in pixel{let v=channel.as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=if byte_values{255.}else{1.}).ok_or("E_RANGE: native texture channel")?;rgba.push((v*if byte_values{1.}else{255.}).round()as u8);}
                }
            }(width,height,rgba,json!({"nativePixels":key,"width":width,"height":height}))
        };
        let pixels=width as usize*height as usize;let(mut w,mut h)=(width,height);let mut mip_pixels=0usize;
        while w>1||h>1{w=(w/2).max(1);h=(h/2).max(1);mip_pixels=mip_pixels.checked_add(w as usize*h as usize).ok_or("E_LIMIT: native texture mips")?;}
        self.charge((mip_pixels as u64).checked_mul(128).ok_or("E_LIMIT: texture mip construction work")?)?;
        let bytes=pixels.checked_mul(4).and_then(|n|n.checked_add(mip_pixels*8)).and_then(|n|n.checked_add(4096+key.capacity())).ok_or("E_LIMIT: native texture memory")?;
        if bytes>allowance{return Err("E_LIMIT: native texture mip memory".into());}
        let base=Level{width,height,rgba:Arc::new(rgba)};let image=TextureImage{linear:mipmaps(base.clone(),false,c)?,srgb:mipmaps(base,true,c)?};
        let index=self.images.len();self.images.push(image);self.sources.push(receipt);self.pixels+=pixels;self.bytes+=bytes;self.cache.insert(key,index);Ok(index)
    }
    fn texture(&mut self,value:&Value,geometry_bytes:usize,c:&AtomicBool)->Result<Texture>{
        let image=self.image(value,geometry_bytes,c)?;Self::parameters(image,value)
    }
    fn parameters(image:usize,value:&Value)->Result<Texture>{
        let texcoord=optional_unsigned(value,"texCoord")?;let uvset=optional_unsigned(value,"uvSet")?;
        if texcoord.zip(uvset).is_some_and(|(a,b)|a!=b){return Err("E_CONFLICT: texture UV aliases differ".into());}
        let texcoord=u32::try_from(texcoord.or(uvset).unwrap_or(0))?;
        let sampler=&value["sampler"];
        if !sampler.is_null()&&!sampler.is_object(){return Err("E_TYPE: native texture sampler".into());}
        let wrapping=|v:&Value|->Result<gltf::texture::WrappingMode>{use gltf::texture::WrappingMode::*;match v.as_str(){Some("repeat")=>Ok(Repeat),Some("clamp"|"clamp-to-edge")=>Ok(ClampToEdge),Some("mirror"|"mirrored-repeat")=>Ok(MirroredRepeat),None if v.is_null()=>Ok(Repeat),None=>match v.as_u64(){Some(10497)=>Ok(Repeat),Some(33071)=>Ok(ClampToEdge),Some(33648)=>Ok(MirroredRepeat),_=>Err("E_TYPE: native texture wrapping".into())},_=>Err("E_TYPE: native texture wrapping".into())}};
        let min=match sampler.get("min").map(|v|v.as_str().ok_or("E_TYPE: native minification filter")).transpose()?.unwrap_or("linear-mipmap-linear"){
            "nearest"=>gltf::texture::MinFilter::Nearest,"linear"=>gltf::texture::MinFilter::Linear,"nearest-mipmap-nearest"=>gltf::texture::MinFilter::NearestMipmapNearest,
            "linear-mipmap-nearest"=>gltf::texture::MinFilter::LinearMipmapNearest,"nearest-mipmap-linear"=>gltf::texture::MinFilter::NearestMipmapLinear,
            "linear-mipmap-linear"=>gltf::texture::MinFilter::LinearMipmapLinear,_=>return Err("E_TYPE: native minification filter".into()),};
        let mag=match sampler.get("mag").map(|v|v.as_str().ok_or("E_TYPE: native magnification filter")).transpose()?.unwrap_or("linear"){"linear"=>gltf::texture::MagFilter::Linear,"nearest"=>gltf::texture::MagFilter::Nearest,_=>return Err("E_TYPE: native magnification filter".into())};
        let offset=value.get("offset").map(|v|serde_json::from_value::<[f32;2]>(v.clone())).transpose()?.unwrap_or([0.;2]);
        // A numeric scale belongs to a native normal-map multiplier; a pair
        // is the retained UV transform. Other types are never defaulted away.
        if value.get("scale").is_some_and(|v|!v.is_array()&&!v.is_number()){return Err("E_TYPE: native texture scale".into());}
        let scale=value.get("scale").filter(|v|v.is_array()).map(|v|serde_json::from_value::<[f32;2]>(v.clone())).transpose()?.unwrap_or([1.;2]);
        let angle=optional_number(value,"rotation",0.)?as f32;if offset.iter().chain(scale.iter()).any(|n|!n.is_finite())||!angle.is_finite(){return Err("E_RANGE: native texture transform".into());}
        let(cos,sin)=(angle.cos(),angle.sin());let transform=[[cos*scale[0],-sin*scale[1],offset[0]],[sin*scale[0],cos*scale[1],offset[1]]];
        Ok(Texture{image,texcoord,wrap_s:wrapping(&sampler["wrapS"])?,wrap_t:wrapping(&sampler["wrapT"])?,mag,min,transform})
    }
    fn gltf_texture(&mut self,root:&Value,info:&Value,geometry_bytes:usize,c:&AtomicBool)->Result<Texture>{
        let document=&root["sourceGltf"]["document"];let index=usize::try_from(info["index"].as_u64().ok_or("E_TYPE: glTF texture index")?)?;
        let texture=document["textures"].get(index).ok_or("E_SCOPE: original glTF texture")?;
        for value in [&texture["extensions"],&info["extensions"]]{if !value.is_null()&&!value.is_object(){return Err("E_TYPE: original glTF extension map".into());}}
        if texture["extensions"].as_object().is_some_and(|v|!v.is_empty()){return Err("E_CAPABILITY: retained glTF texture-source extension".into());}
        for extension in info["extensions"].as_object().into_iter().flat_map(|v|v.keys()){if extension!="KHR_texture_transform"{return Err(format!("E_CAPABILITY: glTF texture-info extension {extension}").into());}}
        let source=texture["source"].as_u64().ok_or("E_DEPENDENCY: original texture image index")?;
        let images=root["sourceGltf"]["images"].as_array().ok_or("E_DEPENDENCY: original material image closure")?;
        let mut matches=images.iter().filter(|image|image["index"].as_u64()==Some(source));let image=matches.next().ok_or("E_DEPENDENCY: original texture image bytes")?;
        if matches.next().is_some(){return Err("E_IDENTITY: duplicate retained glTF image index".into());}
        if image["state"]!="materialized"{return Err("E_DEPENDENCY: external glTF image has not been acquired into the owned closure".into());}
        let image=self.image(image,geometry_bytes,c)?;let sampler=if let Some(index)=optional_unsigned(texture,"sampler")?{document["samplers"].get(usize::try_from(index)?).ok_or("E_SCOPE: original glTF sampler")?}else{&Value::Null};
        if !sampler.is_null()&&!sampler.is_object(){return Err("E_TYPE: retained original sampler".into());}
        let min=match optional_unsigned(sampler,"minFilter")?{None|Some(9987)=>"linear-mipmap-linear",Some(9728)=>"nearest",Some(9729)=>"linear",Some(9984)=>"nearest-mipmap-nearest",Some(9985)=>"linear-mipmap-nearest",Some(9986)=>"nearest-mipmap-linear",_=>return Err("E_TYPE: glTF minification filter".into())};
        let mag=match optional_unsigned(sampler,"magFilter")?{None|Some(9729)=>"linear",Some(9728)=>"nearest",_=>return Err("E_TYPE: glTF magnification filter".into())};
        let transform=&info["extensions"]["KHR_texture_transform"];
        if !transform.is_null()&&!transform.is_object(){return Err("E_TYPE: retained original texture transform".into());}
        for key in ["offset","scale"]{if transform.get(key).is_some_and(|v|v.as_array().is_none_or(|a|a.len()!=2)){return Err("E_SHAPE: original texture transform pair".into());}}
        let value=json!({"texCoord":transform.get("texCoord").or_else(||info.get("texCoord")).cloned().unwrap_or(json!(0)),
            "offset":transform.get("offset").cloned().unwrap_or(json!([0,0])),"scale":transform.get("scale").cloned().unwrap_or(json!([1,1])),"rotation":transform.get("rotation").cloned().unwrap_or(json!(0)),
            "sampler":{"min":min,"mag":mag,"wrapS":sampler.get("wrapS").cloned().unwrap_or(json!(10497)),"wrapT":sampler.get("wrapT").cloned().unwrap_or(json!(10497))}});
        Self::parameters(image,&value)
    }
    pub fn material_for(&mut self,root:&Value,value:&Value,geometry_bytes:usize,c:&AtomicBool)->Result<Material>{
        if value.is_null()&&root["sourceGltf"]["document"].is_object(){return self.material_for(root,&json!({"gltf":{}}),geometry_bytes,c);}
        let Some(original)=value.get("gltf")else{return self.material(value,geometry_bytes,c)};
        if !original.is_object(){return Err("E_TYPE: retained original glTF material".into());}
        if original.get("extensions").is_some_and(|v|!v.is_object())||original.get("pbrMetallicRoughness").is_some_and(|v|!v.is_object()){return Err("E_TYPE: original material property object".into());}
        if let Some(index)=optional_unsigned(&value["source"],"material")?{if root["sourceGltf"]["document"]["materials"].get(usize::try_from(index)?)!=Some(original){return Err("E_INTEGRITY: retained material differs from its owned original document".into());}}
        for extension in original["extensions"].as_object().into_iter().flat_map(|v|v.keys()){
            if !matches!(extension.as_str(),"KHR_materials_unlit"|"KHR_materials_emissive_strength"|"KHR_materials_ior"|"KHR_materials_specular"|CLEARCOAT){return Err(format!("E_CAPABILITY: original glTF material extension {extension}").into());}
            if !original["extensions"][extension].is_object(){return Err("E_TYPE: original material extension object".into());}}
        let pbr=&original["pbrMetallicRoughness"];let mut normalized=json!({
            "baseColor":value.get("base_color").or_else(||pbr.get("baseColorFactor")).cloned().unwrap_or(json!([1,1,1,1])),
            "metallic":value.get("metallic").or_else(||pbr.get("metallicFactor")).cloned().unwrap_or(json!(1)),
            "roughness":value.get("roughness").or_else(||pbr.get("roughnessFactor")).cloned().unwrap_or(json!(1)),
            "emissive":original.get("emissiveFactor").cloned().unwrap_or(json!([0,0,0])),"doubleSided":optional_boolean(original,"doubleSided",false)?,
            "alphaMode":original.get("alphaMode").cloned().unwrap_or(json!("OPAQUE")),"alphaCutoff":original.get("alphaCutoff").cloned().unwrap_or(json!(0.5)),
            "unlit":original["extensions"].get("KHR_materials_unlit").is_some()});
        if let Some(ior)=value.get("ior").or_else(||original.pointer("/extensions/KHR_materials_ior/ior")){
            normalized["ior"]=ior.clone();
        }
        for key in ["nativeRayTransmission","nativeDiffuseReflectance","nativeMirrorReflectance","nativeRoughConductorReflectance","nativeVolumeAbsorption"]{
            if let Some(law)=value.get(key){normalized[key]=law.clone();}
        }
        let mut material=self.material(&normalized,geometry_bytes,c)?;
        let strength=optional_number(&original["extensions"]["KHR_materials_emissive_strength"],"emissiveStrength",1.)?;
        if !strength.is_finite()||strength<0.{return Err("E_RANGE: original emissive strength".into());}
        for channel in &mut material.emissive{let scaled=f64::from(*channel)*strength;if scaled>f32::MAX as f64{return Err("E_RANGE: material radiance representation".into());}*channel=scaled as f32;}
        material.base_texture=if let Some(texture)=value.get("texture_rgba"){
            Some(self.texture(texture,geometry_bytes,c)?)
        }else{pbr.get("baseColorTexture").map(|v|self.gltf_texture(root,v,geometry_bytes,c)).transpose()?};
        material.metal_texture=pbr.get("metallicRoughnessTexture").map(|v|self.gltf_texture(root,v,geometry_bytes,c)).transpose()?;
        material.emissive_texture=original.get("emissiveTexture").map(|v|self.gltf_texture(root,v,geometry_bytes,c)).transpose()?;
        material.normal_texture=original.get("normalTexture").map(|v|->Result<_>{let scale=optional_number(v,"scale",1.)?;
            if scale.abs()>f32::MAX as f64{return Err("E_RANGE: glTF normal strength".into());}Ok((self.gltf_texture(root,v,geometry_bytes,c)?,scale as f32))}).transpose()?;
        material.occlusion_texture=original.get("occlusionTexture").map(|v|->Result<_>{let strength=optional_number(v,"strength",1.)?;
            if !strength.is_finite()||!(0.0..=1.0).contains(&strength){return Err("E_RANGE: glTF occlusion strength".into());}Ok((self.gltf_texture(root,v,geometry_bytes,c)?,strength as f32))}).transpose()?;
        if let Some(specular)=original["extensions"].get("KHR_materials_specular"){
            if value["extensions"].get("KHR_materials_specular").is_some(){
                return Err("E_CONFLICT: native specular is not a second authority over an exact original material".into());
            }
            Self::check_specular_authority(&material)?;
            material.specular=Some(Self::resolve_specular(specular,|v|self.gltf_texture(root,v,geometry_bytes,c))?);
        }else if value["extensions"].get("KHR_materials_specular").is_some(){
            return Err("E_CONFLICT: material with retained original cannot acquire an unpinned optical override".into());
        }
        if let Some(coat)=original["extensions"].get(CLEARCOAT){
            if value["extensions"].get(CLEARCOAT).is_some(){return Err("E_CONFLICT: clearcoat keeps the exact original material authority".into());}
            Self::check_clearcoat_authority(&material)?;
            material.clearcoat=Some(Clearcoat::read(coat,|v|self.gltf_texture(root,v,geometry_bytes,c))?);
        }else if value["extensions"].get(CLEARCOAT).is_some(){
            return Err("E_CONFLICT: clearcoat on a retained original must be a scoped original operation".into());
        }
        Ok(material)
    }
    fn check_clearcoat_authority(material:&Material)->Result<()>{
        if material.unlit||material.ray_transmission.is_some(){return Err("E_CONFLICT: clearcoat needs an actual compatible lit surface".into());}
        Self::check_specular_authority(material)
    }
    fn check_specular_authority(material:&Material)->Result<()>{
        if material.diffuse_reflectance.is_some()||material.mirror_reflectance.is_some()||
            material.rough_conductor.is_some()||material.volume_absorption.is_some()||material.dielectric_slab.is_some(){
            return Err("E_CONFLICT: ordinary standard specular cannot own a separate native scattering law".into());
        }
        Ok(())
    }
    fn resolve_specular(value:&Value,mut texture:impl FnMut(&Value)->Result<Texture>)->Result<Specular>{
        if !value.is_object(){return Err("E_TYPE: actual standard specular material extension".into());}
        let strength=optional_number(value,"specularFactor",1.)?;
        if !(0.0..=1.0).contains(&strength){return Err("E_RANGE: authored specular weight".into());}
        let color=value.get("specularColorFactor").map(super::vector3).transpose()?.unwrap_or([1.;3]);
        let strength_map=value.get("specularTexture").map(&mut texture).transpose()?;
        let color_map=value.get("specularColorTexture").map(texture).transpose()?;
        Specular::checked(strength as f32,color,strength_map,color_map)
    }
    fn ray_transmission(value:&Value)->Result<Option<V3>>{
        let Some(port)=value.get("nativeRayTransmission")else{return Ok(None);};
        if port["schema"]!="asterion.native-rgb-surface-light-transmission/1"
            ||port.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_SCOPE: actual typed RGB light transmission law".into());
        }
        let result=super::vector3(&port["linearRGB"])?;
        if result.iter().any(|v|!(0. ..=1.).contains(v)){
            return Err("E_RANGE: native RGB per-interface light transmission".into());
        }
        Ok(Some(result))
    }
    pub fn material(&mut self,value:&Value,geometry_bytes:usize,c:&AtomicBool)->Result<Material>{
        let base=value.get("baseColor").or_else(||value.get("base_color")).map(|v|serde_json::from_value::<[f32;4]>(v.clone())).transpose()?.unwrap_or([1.;4]);
        let scalar=|key:&str,default:f32|->Result<f32>{value.get(key).map_or(Ok(default),|v|v.as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).map(|v|v as f32).ok_or_else(||format!("E_RANGE: native material {key}").into()))};
        if base.iter().any(|v|!v.is_finite()||*v<0.||*v>1.){return Err("E_RANGE: native base color".into());}
        let emissive=value.get("emissive").map(|v|serde_json::from_value::<V3>(v.clone())).transpose()?.unwrap_or([0.;3]);if emissive.iter().any(|v|!v.is_finite()||*v<0.){return Err("E_RANGE: native emissive material".into());}
        let base_texture=value.get("baseTexture").or_else(||value.get("texture_rgba")).map(|v|self.texture(v,geometry_bytes,c)).transpose()?;
        let metal_texture=value.get("metallicRoughnessTexture").map(|v|self.texture(v,geometry_bytes,c)).transpose()?;
        let normal_texture=value.get("normalTexture").map(|v|->Result<_>{let scale=if v.get("strength").is_some(){optional_number(v,"strength",1.)?}else if v["scale"].is_number(){optional_number(v,"scale",1.)?}else{1.}as f32;
            if !scale.is_finite(){return Err("E_RANGE: native normal strength".into());}Ok((self.texture(v,geometry_bytes,c)?,scale))}).transpose()?;
        let occlusion_texture=value.get("occlusionTexture").map(|v|->Result<_>{let strength=optional_number(v,"strength",1.)?as f32;if !(0.0..=1.0).contains(&strength){return Err("E_RANGE: native occlusion strength".into());}Ok((self.texture(v,geometry_bytes,c)?,strength))}).transpose()?;
        let emissive_texture=value.get("emissiveTexture").map(|v|self.texture(v,geometry_bytes,c)).transpose()?;
        let mask=if value["alphaMode"]=="MASK"{let cutoff=optional_number(value,"alphaCutoff",0.5)?;if cutoff<0.||cutoff>f32::MAX as f64{return Err("E_RANGE: native alpha cutoff".into());}Some(cutoff as f32)}else{None};
        let mode=value.get("alphaMode").map(|v|v.as_str().ok_or("E_TYPE: native alpha mode")).transpose()?;
        let blend=match mode{None=>base[3]<1.,Some("OPAQUE"|"MASK")=>false,Some("BLEND")=>true,_=>return Err("E_TYPE: native alpha mode".into())};
        let ray_transmission=Self::ray_transmission(value)?;
        let unlit=optional_boolean(value,"unlit",false)?;
        let diffuse_reflectance=value.get("nativeDiffuseReflectance").map(|law|->Result<super::lambertian::Law>{
            let valid=super::lambertian::Law::read(law)?;
            if unlit||blend||mask.is_some()||ray_transmission.is_some()||valid.is_chart()&&(base_texture.is_some()
                ||normal_texture.is_some()||metal_texture.is_some()||occlusion_texture.is_some()){
                return Err("E_SCOPE: native Lambertian boundary must have a single passive opaque reflectance authority".into());
            }
            Ok(valid)
        }).transpose()?;
        let mirror_reflectance=value.get("nativeMirrorReflectance").map(|law|->Result<V3>{
            if law["schema"]!="asterion.native-ideal-mirror-reflectance/1"||law.as_object().is_none_or(|v|v.len()!=2){
                return Err("E_SCOPE: actual authored ideal native mirror interface".into());
            }
            let rgb=super::vector3(&law["linearRGB"])?;
            if rgb.iter().any(|v|!(0. ..=1.).contains(v))||unlit||blend||mask.is_some()||ray_transmission.is_some()
                ||diffuse_reflectance.is_some()||base_texture.is_some()||occlusion_texture.is_some()
                ||normal_texture.is_some()||metal_texture.is_some(){
                return Err("E_SCOPE: ideal native mirror needs a passive opaque geometric interface without competing reflection laws".into());
            }
            Ok(rgb)
        }).transpose()?;
        let rough_conductor=value.get("nativeRoughConductorReflectance").map(|law|->Result<V3>{
            if law["schema"]!="asterion.native-ggx-conductor-reflectance/1"||law.as_object().is_none_or(|v|
                v.keys().any(|key|!matches!(key.as_str(),"schema"|"linearNormalFresnelRGB"|"anisotropy"))){
                return Err("E_SCOPE: actual authored native rough conductor interface".into());
            }
            let f0=super::vector3(&law["linearNormalFresnelRGB"])?;
            if f0.iter().any(|v|!(0. ..=1.).contains(v))||unlit||blend||mask.is_some()||ray_transmission.is_some()
                ||diffuse_reflectance.is_some()||mirror_reflectance.is_some()||base_texture.is_some()
                ||normal_texture.is_some()||metal_texture.is_some()||occlusion_texture.is_some(){
                return Err("E_SCOPE: native GGX conductor needs its own passive opaque geometric interface".into());
            }
            if scalar("roughness",1.)?<=0.{return Err("E_SCOPE: a delta interface requires the separate ideal-mirror law".into());}
            Ok(f0)
        }).transpose()?;
        let rough_axes=value["nativeRoughConductorReflectance"].get("anisotropy").map(|port|->Result<super::RoughAxes>{
            if port["schema"]!="asterion.native-world-tangent-ggx-axes/1"||port.as_object().is_none_or(|row|row.len()!=3){
                return Err("E_SCOPE: actual native anisotropy axis and GGX widths".into());
            }
            let world=super::vector3(&port["worldTangentReference"])?;
            let alpha=serde_json::from_value::<[f32;2]>(port["alpha"].clone())?;
            if world.iter().all(|v|*v==0.)||alpha.iter().any(|v|!v.is_finite()||*v<=0.||*v>1.){
                return Err("E_SCOPE: finite nonzero source direction and positive passive GGX widths".into());
            }
            Ok(super::RoughAxes{world,alpha})
        }).transpose()?;
        let volume_absorption=value.get("nativeVolumeAbsorption").map(|law|->Result<super::volume_absorption::Law>{
            use super::volume_absorption::Law;
            let rgb=super::vector3(&law["inverseMetresLinearRGB"])?;
            let absorption=match law["schema"].as_str(){
                Some("asterion.native-homogeneous-absorption-coefficient/1") if law.as_object().is_some_and(|v|v.len()==2)=>{
                    if rgb==[0.;3]||rgb.iter().any(|v|*v<0.){
                        return Err("E_SCOPE: nonzero passive homogeneous absorption".into());
                    }
                    Law::Homogeneous(rgb)
                },
                Some("asterion.native-homogeneous-participating-medium/1") if law.as_object().is_some_and(|v|v.len()==4)=>{
                    let scattering=super::vector3(&law["scatteringInverseMetresLinearRGB"])?;
                    let anisotropy=law["phaseAnisotropy"].as_f64().filter(|v|*v> -1.&&*v<1.)
                        .ok_or("E_RANGE: normalized signed Henyey-Greenstein phase anisotropy")? as f32;
                    if scattering==[0.;3]||scattering.iter().chain(&rgb).any(|v|*v<0.)||anisotropy.abs()>=1.{
                        return Err("E_SCOPE: actual finite passive absorption and nonzero scattering coefficients".into());
                    }
                    Law::Participating{absorption:rgb,scattering,anisotropy}
                },
                Some("asterion.native-world-affine-absorption-coefficient/1") if law.as_object().is_some_and(|v|v.len()==4)=>{
                    let origin=super::vector3(&law["originWorldMetres"])?;
                    let rows=law["gradientInverseSquareMetresLinearRGB"].as_array().filter(|v|v.len()==3)
                        .ok_or("E_SCOPE: actual three-channel world absorption gradient")?;
                    let gradients=[super::vector3(&rows[0])?,super::vector3(&rows[1])?,super::vector3(&rows[2])?];
                    Law::Affine{base:rgb,origin,gradients}
                },
                _=>return Err("E_SCOPE: actual typed homogeneous, affine or participating native optical material".into()),
            };
            if base[3]!=0.||!blend||unlit||emissive!=[0.;3]
                ||ray_transmission.is_some()||mirror_reflectance.is_some()||rough_conductor.is_some()||diffuse_reflectance.is_some()
                ||base_texture.is_some()||normal_texture.is_some()||metal_texture.is_some()||occlusion_texture.is_some()||emissive_texture.is_some()
                ||mask.is_some(){
                return Err("E_SCOPE: volume absorption needs a passive clear geometric boundary with no competing surface laws".into());
            }
            Ok(absorption)
        }).transpose()?;
        let dielectric_slab=value.get("nativeDielectricSlabTransmission").map(|law|->Result<_>{
            if base[3]!=0.||!blend||unlit||emissive!=[0.;3]||mask.is_some()||ray_transmission.is_some()||
                diffuse_reflectance.is_some()||mirror_reflectance.is_some()||rough_conductor.is_some()||volume_absorption.is_some()||
                base_texture.is_some()||metal_texture.is_some()||normal_texture.is_some()||occlusion_texture.is_some()||emissive_texture.is_some(){
                return Err("E_SCOPE: the parallel dielectric sheet must own the single passive transmitted law and no competing surface shader".into());
            }
            super::dielectric_slab::Law::read(law)
        }).transpose()?;
        let explicit_ior=value.get("ior");
        if explicit_ior.is_some()&&(diffuse_reflectance.is_some()||mirror_reflectance.is_some()||rough_conductor.is_some()||volume_absorption.is_some()||dielectric_slab.is_some()){
            return Err("E_CONFLICT: explicit ordinary dielectric Fresnel cannot own a separate native scattering law".into());
        }
        let ior=explicit_ior.map(super::ordinary_ior).transpose()?.unwrap_or(1.5);
        let dielectric_f0=super::dielectric_fresnel(ior)?;
        let mut material=Material{base,roughness:scalar("roughness",1.)?,metallic:scalar("metallic",0.)?,dielectric_ior:ior,dielectric_f0,emissive,double_sided:optional_boolean(value,"doubleSided",false)?,
            mask,unlit,blend,base_texture,metal_texture,normal_texture,occlusion_texture,emissive_texture,specular:None,clearcoat:None,
            ray_transmission,dielectric_slab,diffuse_reflectance,mirror_reflectance,rough_conductor,rough_axes,volume_absorption,volume_density:1.};
        if let Some(specular)=value["extensions"].get("KHR_materials_specular"){
            Self::check_specular_authority(&material)?;
            material.specular=Some(Self::resolve_specular(specular,|v|self.texture(v,geometry_bytes,c))?);
        }
        if let Some(coat)=value["extensions"].get(CLEARCOAT){
            Self::check_clearcoat_authority(&material)?;
            material.clearcoat=Some(Clearcoat::read(coat,|v|self.texture(v,geometry_bytes,c))?);
        }
        Ok(material)
    }
}
