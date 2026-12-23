//! An independently reopened conventional profile for scoped native PBR
//! factor animation. Standard pointer channels never erase the verified
//! mechanical scene or imply that another renderer matches its pixels.
use super::{glb_times,mechanical_glb,number,padded,Budget,Result,Value};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const EXT:&str="KHR_animation_pointer";
fn unsupported(reason:&'static str)->Box<dyn std::error::Error>{Box::new(mechanical_glb::Unavailable(reason))}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_EXPORT: conventional material animation index")?)?)}
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_EXPORT: conventional material animation extent".into())}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Factor{Metallic,Roughness,Ior,SpecularStrength,SpecularColor,CoatWeight,CoatRoughness,Color,Opacity,Visibility,Emissive,UvOffset,NormalMapScale,OcclusionMapStrength}
impl Factor{
    fn suffix(self)->&'static str{match self{
        Self::Metallic=>"/pbrMetallicRoughness/metallicFactor",Self::Roughness=>"/pbrMetallicRoughness/roughnessFactor",
        Self::Ior=>"/extensions/KHR_materials_ior/ior",
        Self::SpecularStrength=>"/extensions/KHR_materials_specular/specularFactor",
        Self::SpecularColor=>"/extensions/KHR_materials_specular/specularColorFactor",
        Self::CoatWeight=>"/extensions/KHR_materials_clearcoat/clearcoatFactor",
        Self::CoatRoughness=>"/extensions/KHR_materials_clearcoat/clearcoatRoughnessFactor",
        Self::Color|Self::Opacity=>"/pbrMetallicRoughness/baseColorFactor",
        // The glTF Object Model targets baseColorFactor as a whole
        // float4, not individual vector components. The independent
        // alphaCutoff scalar is mutable and has no schema maximum.
        Self::Visibility=>"/alphaCutoff",
        Self::Emissive=>"/emissiveFactor",
        Self::UvOffset=>"/pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset",
        Self::NormalMapScale=>"/normalTexture/scale",
        Self::OcclusionMapStrength=>"/occlusionTexture/strength",
    }}
    fn width(self)->usize{match self{Self::Color|Self::Opacity=>4,Self::Emissive|Self::SpecularColor=>3,Self::UvOffset=>2,_=>1}}
    fn is_specular(self)->bool{matches!(self,Self::SpecularStrength|Self::SpecularColor)}
    fn is_clearcoat(self)->bool{matches!(self,Self::CoatWeight|Self::CoatRoughness)}
    fn ty(self)->&'static str{match self.width(){4=>"VEC4",3=>"VEC3",2=>"VEC2",_=>"SCALAR"}}
}
fn output_shape(row:&Value)->Result<(usize,Factor,&str)>{
    if row["interpolation"]=="harmonic-periodic"{
        return Err(unsupported("native harmonic material factors require bounded conventional approximation; no exact GLB curve exists"));
    }
    let keys=row.as_object().ok_or("E_TYPE: actual native material record")?;
    if keys.len()!=5||!["component","material","property","interpolation","values"].iter().all(|k|keys.contains_key(*k)){
        return Err("E_TYPE: exact native material animation fields".into());
    }
    let factor=match row["property"].as_str(){
        Some("metallic-factor")=>Factor::Metallic,Some("roughness-factor")=>Factor::Roughness,Some("dielectric-ior")=>Factor::Ior,
        Some("specular-strength")=>Factor::SpecularStrength,Some("specular-linear-rgb")=>Factor::SpecularColor,
        Some("clearcoat-strength")=>Factor::CoatWeight,Some("clearcoat-roughness")=>Factor::CoatRoughness,
        Some("base-color-linear-rgb")=>Factor::Color,Some("blend-opacity")=>Factor::Opacity,Some("surface-visibility")=>Factor::Visibility,
        Some("emissive-linear-rgb")=>Factor::Emissive,Some("base-color-uv-offset")=>Factor::UvOffset,
        Some("normal-map-scale")=>Factor::NormalMapScale,Some("occlusion-map-strength")=>Factor::OcclusionMapStrength,
        _=>return Err(unsupported("the conventional alternate has no matching material property")),
    };
    let interpolation=match (factor,row["interpolation"].as_str()){
        (Factor::Visibility,Some("step"))=>"STEP",
        (Factor::Visibility,_)=>return Err("E_TYPE: exact discrete native surface visibility".into()),
        (_,Some("linear"))=>"LINEAR",(_,Some("smooth-c1"))=>"CUBICSPLINE",
        _=>return Err("E_TYPE: actual linear or smooth native factor interpolation".into()),
    };
    Ok((index(&row["material"])?,factor,interpolation))
}
fn harmonic_policy(policy:&Value)->Result<f64>{
    if policy.is_null(){
        return Err(unsupported("native harmonic material factors require a signed bounded conventional approximation"));
    }
    if policy["schema"]!="asterion.native-harmonic-material-glb-policy/1"||policy.as_object().is_none_or(|v|v.len()!=2){
        return Err("E_TYPE: actual signed harmonic material GLB policy".into());
    }
    let limit=number(&policy["maximumAbsoluteNativeFactorError"])?;
    if limit<=0.{return Err("E_RANGE: positive portable harmonic factor error grant".into());}
    Ok(limit)
}
fn ordinary_ior_source(source:&Value,track:&Value)->Result<()>{
    if track["property"]!="dielectric-ior"{return Ok(());}
    let material=source["materials"].get(index(&track["material"])?).ok_or("E_BINDING: native ordinary dielectric track source material")?;
    if ["nativeDiffuseReflectance","nativeMirrorReflectance","nativeRoughConductorReflectance","nativeVolumeAbsorption"]
        .into_iter().any(|key|!material[key].is_null()){
        return Err(unsupported("a timed dielectric curve cannot replace a different native scattering authority"));
    }
    Ok(())
}
use crate::scene_asset::material_timeline::{CONSERVED_DYE_INTERPOLATION,dye_amount,dye_fields};
fn exact_dyadic_product(x:f64,y:f64)->(u128,i32){
    let number=|v:f64|{
        let bits=v.to_bits();let exponent=((bits>>52)&0x7ff) as i32;let fraction=bits&((1u64<<52)-1);
        if exponent==0{(fraction,-1074)}else{(fraction|(1u64<<52),exponent-1075)}
    };
    let (a,p)=number(x);let (z,q)=number(y);
    let product=u128::from(a)*u128::from(z);
    if product==0{return (0,0);}
    let shift=product.trailing_zeros();
    (product>>shift,p+q+shift as i32)
}
fn certify_affine_dye(source:&Value,row:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let timeline=&source["timeline"];
    let keys=rows(&timeline["times"])?;
    let solved=&timeline["closure"]["conservation"];
    let frames=rows(&solved["frames"])?;
    let (clear,full,amounts)=dye_fields(row,keys.len())?;
    let rgb=rows(&row["values"])?;
    let cell=index(&row["conservedTracer"]["cell"])?;
    if keys.len()<2||frames.len()+1!=keys.len()||rgb.len()!=keys.len(){
        return Err("E_BINDING: complete original extensive dye and conventional clock".into());
    }
    let mut previous:Option<[f64;2]>=None;
    for (i,raw) in amounts.iter().enumerate(){
        b.charge(230,c)?;
        let phase=dye_amount(raw)?;
        let field=if i==0{&solved["initialState"]}else{
            if frames[i-1]["time"]!=keys[i]{return Err("E_CLOCK: matching original dye solve and portability clock".into());}
            &frames[i-1]["state"]
        };
        let actual=field.get(cell).ok_or("E_BINDING: actual material transport cell")?;
        if actual[0].as_f64()!=Some(phase[0])||actual[2].as_f64()!=Some(phase[1]){
            return Err("E_EVIDENCE: conventional dye does not match original solved extensive registers".into());
        }
        let f=if phase[0]==0.{0.}else{phase[1]/phase[0]};
        let color=rows(&rgb[i])?;
        if color.len()!=3||color.iter().enumerate().any(|(k,v)|v.as_f64().is_none_or(|x|
            (x-(clear[k]+f*(full[k]-clear[k]))).abs()>8.*f64::EPSILON)){
            return Err("E_EVIDENCE: conventional dye key does not match independently projected original color".into());
        }
        if let Some(a)=previous{
            // The ratio of two affine functions is affine only when
            // the denominator is constant or the ratio is constant.
            // A colored wet lane adjoining a dry clear key is a jump,
            // not constant even when the cross-products are zero.
            let proportional=if a[0]>0.&&phase[0]>0.{
                exact_dyadic_product(a[1],phase[0])==exact_dyadic_product(phase[1],a[0])
            }else{a[1]==0.&&phase[1]==0.};
            if clear!=full&&a[0]!=phase[0]&&!proportional{
                return Err(unsupported("volume-weighted liquid color is not affine on all original intervals; retain native and same-render playback"));
            }
        }
        previous=Some(phase);
    }
    Ok(())
}
pub(super) fn check_profile(source:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let tracks=rows(&source["timeline"]["materialChannels"]["channels"])?;
    if tracks.is_empty(){return Err("E_TYPE: actual nonempty material animation".into());}
    for track in tracks{
        b.charge(32,c)?;ordinary_ior_source(source,track)?;
        if track["interpolation"]=="harmonic-periodic"{harmonic_policy(policy)?;}
        else if track["interpolation"]==CONSERVED_DYE_INTERPOLATION{certify_affine_dye(source,track,b,c)?;}
        else{output_shape(track)?;}
    }
    Ok(())
}
fn material_factor(factor:Factor,material:&Value)->Result<(f64,[f64;4])>{
    let unlit=!material["extensions"]["KHR_materials_unlit"].is_null();
    if (matches!(factor,Factor::Metallic|Factor::Roughness|Factor::Ior|Factor::Emissive|Factor::NormalMapScale|Factor::OcclusionMapStrength)||factor.is_specular()||factor.is_clearcoat())&&unlit{
        return Err(unsupported("the material curve needs an actual lit renderer path"));
    }
    if factor.is_specular()&&!material["extensions"]["KHR_materials_specular"].is_object(){
        return Err(unsupported("the native specular curve requires its actual authored standard material response"));
    }
    if factor.is_clearcoat()&&!material["extensions"]["KHR_materials_clearcoat"].is_object(){
        return Err(unsupported("the native coat curve needs an actual authored standard coating layer"));
    }
    if matches!(factor,Factor::Metallic|Factor::Roughness|Factor::Color|Factor::Opacity)
        &&!material["pbrMetallicRoughness"].is_object(){
        return Err(unsupported("the material curve needs an actual conventional PBR factor object"));
    }
    if factor==Factor::Opacity&&material["alphaMode"]!="BLEND"{
        return Err(unsupported("native varying opacity needs actual conventional alpha blending"));
    }
    if factor==Factor::Ior{
        let ior=material.pointer("/extensions/KHR_materials_ior/ior").ok_or("E_EXPORT: target must own its actual standard dielectric index")?;
        if crate::scene_asset::ordinary_ior(ior)?<1.{
            return Err(unsupported("static legacy Fresnel mode cannot be animated as a normal dielectric"));
        }
    }
    let cutoff=if factor==Factor::Visibility{
        let cut=material.get("alphaCutoff").map(number).transpose()?.unwrap_or(0.5);
        if material["alphaMode"]!="MASK"||cut<0.||cut>f64::from(f32::MAX){
            return Err(unsupported("exact native surface visibility needs the actual conventional alpha mask"));
        }
        Some(cut)
    }else{None};
    if factor==Factor::UvOffset&&(!material.pointer("/pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform")
        .is_some_and(Value::is_object)){
        return Err(unsupported("native UV offset needs an existing portable base-texture transform"));
    }
    for (property,slot) in [(Factor::NormalMapScale,"normalTexture"),(Factor::OcclusionMapStrength,"occlusionTexture")]{
        if factor==property&&(!material[slot].is_object()||material[slot]["index"].as_u64().is_none()){
            return Err(unsupported("animated normal or occlusion gain requires its actual attached original portable texture"));
        }
    }
    let strength=if factor==Factor::Emissive{
        material.pointer("/extensions/KHR_materials_emissive_strength/emissiveStrength").map(number).transpose()?.unwrap_or(1.)
    }else{1.};
    if strength<=0.||strength>f64::from(f32::MAX){
        return Err(unsupported("the actual emissive-strength response is not a finite positive scale"));
    }
    let mut base=[1.;4];
    if let Some(cutoff)=cutoff{base[0]=cutoff;}
    if matches!(factor,Factor::Color|Factor::Opacity){
        if let Some(value)=material.pointer("/pbrMetallicRoughness/baseColorFactor"){
            let rgba=rows(value)?;
            if rgba.len()!=4{return Err("E_SHAPE: actual conventional base color factor".into());}
            for (dst,src) in base.iter_mut().zip(rgba){*dst=number(src)?;}
        }
    }
    Ok((strength,base))
}
#[derive(Clone,Copy)]
struct Target<'a>{first:&'a Value,combined:Option<&'a Value>}
fn targets<'a>(track:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Target<'a>>>{
    let source=rows(&track["channels"])?;
    let mut keys=std::collections::BTreeMap::new();
    let mut result:Vec<Target<'a>>=Vec::new();result.try_reserve_exact(source.len())?;
    for row in source{
        let (slot,factor,_)=output_shape(row)?;
        let component=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual curve component")?;
        b.charge(u64::try_from(component.len())?.checked_add(96).ok_or("E_LIMIT: actual curve grouping")?,c)?;
        let key=(slot,component,factor.suffix());
        if let Some(&known)=keys.get(&key){
            let existing:&mut Target<'a>=result.get_mut(known).ok_or("E_INVARIANT: actual material group index")?;
            let (_,earlier,_)=output_shape(existing.first)?;
            if existing.combined.is_some()||factor==earlier||!matches!(factor,Factor::Color|Factor::Opacity){
                return Err("E_CONFLICT: more than one native law on the actual material property".into());
            }
            existing.combined=Some(row);
        }else{
            keys.insert(key,result.len());
            result.push(Target{first:row,combined:None});
        }
    }
    Ok(result)
}
impl Target<'_>{
    fn read_key(&self,material:&Value,n:usize)->Result<[f64;4]>{
        let (_,primary,_)=output_shape(self.first)?;
        let (strength,base)=material_factor(primary,material)?;
        let key=rows(&self.first["values"])?.get(n).ok_or("E_SHAPE: primary native material key extent")?;
        let initial=key_values(primary,key,strength,base)?;
        if let Some(row)=self.combined{
            let (_,extra,_)=output_shape(row)?;
            let (strength,_)=material_factor(extra,material)?;
            let key=rows(&row["values"])?.get(n).ok_or("E_SHAPE: native material alpha/color key extent")?;
            key_values(extra,key,strength,initial)
        }else{Ok(initial)}
    }
    fn interpolation(&self)->Result<&'static str>{
        let (_,_,first)=output_shape(self.first)?;
        let second=self.combined.map(output_shape).transpose()?.map(|(_,_,mode)|mode);
        Ok(if first=="CUBICSPLINE"||second==Some("CUBICSPLINE"){"CUBICSPLINE"}else if first=="LINEAR"{"LINEAR"}else if first=="STEP"{"STEP"}else{return Err("E_BINDING: unsupported native material interpolation".into());})
    }
    fn moving_linear_axis(&self,k:usize)->Result<bool>{
        if self.combined.is_none()||self.interpolation()?=="LINEAR"{return Ok(false);}
        let (_,factor,mode)=output_shape(self.first)?;
        let first_controls_axis=if factor==Factor::Opacity{k==3}else{k<3};
        if first_controls_axis{return Ok(mode=="LINEAR");}
        Ok(self.combined.map(output_shape).transpose()?.is_some_and(|(_,_,mode)|mode=="LINEAR"))
    }
    fn check_keys(&self,n:usize)->Result<()>{
        if rows(&self.first["values"])?.len()!=n||
            self.combined.is_some_and(|row|row["values"].as_array().is_none_or(|v|v.len()!=n)){
            return Err("E_SHAPE: material factors must cover the entire actual clock".into());
        }
        Ok(())
    }
}
fn extension_list(base:&Value,track:&Value,field:&str)->Result<Value>{
    let mut list=base[field].as_array().cloned().unwrap_or_default();
    if list.iter().any(|name|name==EXT){
        return Err("E_CONFLICT: base GLB already claims a pointer animation authority".into());
    }
    list.push(json!(EXT));
    if rows(&track["channels"])?.iter().any(|row|row["property"]=="base-color-uv-offset"){
        let texture="KHR_texture_transform";
        if !base["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|v|v==texture)){
            return Err(unsupported("the source texture transform is not declared in the portable asset"));
        }
        if !list.iter().any(|v|v==texture){list.push(json!(texture));}
    }
    if rows(&track["channels"])?.iter().any(|row|row["property"]=="emissive-linear-rgb"
        &&row["material"].as_u64().and_then(|i|usize::try_from(i).ok()).is_some_and(|i|
        !base["materials"][i]["extensions"]["KHR_materials_emissive_strength"].is_null())){
        let emission="KHR_materials_emissive_strength";
        if !base["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|v|v==emission)){
            return Err(unsupported("the source native emission scaling is not declared in the portable asset"));
        }
        if !list.iter().any(|v|v==emission){list.push(json!(emission));}
    }
    if rows(&track["channels"])?.iter().any(|row|row["property"]=="dielectric-ior"){
        let ior="KHR_materials_ior";
        if !base["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|v|v==ior)){
            return Err(unsupported("the source dielectric index is not declared in the portable asset"));
        }
        if !list.iter().any(|v|v==ior){list.push(json!(ior));}
    }
    if rows(&track["channels"])?.iter().any(|row|matches!(row["property"].as_str(),Some("specular-strength"|"specular-linear-rgb"))){
        let specular="KHR_materials_specular";
        if !base["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|v|v==specular)){
            return Err(unsupported("the actual authored standard specular response is not declared in the portable asset"));
        }
        if !list.iter().any(|v|v==specular){list.push(json!(specular));}
    }
    if rows(&track["channels"])?.iter().any(|row|matches!(row["property"].as_str(),Some("clearcoat-strength"|"clearcoat-roughness"))){
        let coat="KHR_materials_clearcoat";
        if !base["extensionsUsed"].as_array().is_some_and(|v|v.iter().any(|v|v==coat)){
            return Err(unsupported("the actually authored clearcoat layer is absent from the portable extension catalog"));
        }
        if !list.iter().any(|v|v==coat){list.push(json!(coat));}
    }
    Ok(Value::Array(list))
}
fn key_values(factor:Factor,row:&Value,strength:f64,base:[f64;4])->Result<[f64;4]>{
    let values=rows(row)?;
    let (begin,width)=match factor{Factor::Color=>(0,3),Factor::Opacity=>(3,1),_ =>(0,factor.width())};
    if values.len()!=width{return Err("E_SHAPE: actual typed material key".into());}
    let mut result=base;
    for (i,key) in values.iter().enumerate(){
        let value=number(key)?;
        let projected=if factor==Factor::Visibility{
            if value!=0.&&value!=1.{return Err("E_TYPE: designated visible state must be exactly zero or one".into());}
            if value==0.{2.}else{base[0]}
        }else{value/strength};
        if factor==Factor::Visibility{
            if projected<0.||projected>f64::from(f32::MAX){return Err("E_RANGE: actual portable MASK cutoff".into());}
        }else if factor==Factor::Ior{
            if !(1. ..=f64::from(f32::MAX)).contains(&projected){
                return Err("E_RANGE: timed ordinary dielectric index cannot take a static legacy or nonfinite value".into());
            }
        }else if factor==Factor::SpecularColor{
            if !(0. ..=f64::from(f32::MAX)).contains(&projected){return Err("E_RANGE: actual portable specular RGB factor".into());}
        }else if matches!(factor,Factor::UvOffset|Factor::NormalMapScale){
            if projected.abs()>f64::from(f32::MAX){return Err("E_RANGE: actual signed portable UV offset or normal scale".into());}
        }else if !(0.0..=1.0).contains(&projected){
            return Err(unsupported("the actual material factor does not fit the conventional normalized domain"));
        }
        result[begin+i]=projected;
    }
    Ok(result)
}
#[derive(Clone,Copy)]
struct Incidence{mesh:usize,uses:usize}
fn occurrence(doc:&Value,row:&Value,slot:usize,b:&mut Budget,c:&AtomicBool)->Result<Incidence>{
    let wanted=row["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: targeted owned material component")?;
    rows(&doc["materials"])?.get(slot).ok_or("E_BINDING: actual animated conventional material")?;
    let meshes=rows(&doc["meshes"])?;
    let mut matched=None;let mut uses=0usize;
    for node in rows(&doc["nodes"])?{
        b.charge(32,c)?;
        let Some(mesh)=node.get("mesh") else{continue};
        let mesh=index(mesh)?;
        let geometry=meshes.get(mesh).ok_or("E_EXPORT: actual material component mesh")?;
        let mut active=false;
        for primitive in rows(&geometry["primitives"])?{
            b.charge(16,c)?;
            if primitive["material"].as_u64()==Some(slot as u64){active=true;}
        }
        if active{
            uses+=1;
            if node["name"]==wanted&&matched.replace(mesh).is_some(){
                return Err("E_BINDING: actual native material component is ambiguous".into());
            }
        }
    }
    let mesh=matched.ok_or("E_BINDING: actual native material target is absent")?;
    // The existing mechanical encoder uses an independent mesh for every
    // component. Refuse an underlying instanced mesh instead of retargeting
    // another node that happens to refer to the same primitive.
    let mut same_mesh=0;
    for node in rows(&doc["nodes"])?{b.charge(8,c)?;if node["mesh"].as_u64()==Some(mesh as u64){same_mesh+=1;}}
    if same_mesh!=1{return Err(unsupported("conventional animated component geometry unexpectedly shares an underlying mesh"));}
    Ok(Incidence{mesh,uses})
}
type Slots=std::collections::BTreeMap<(usize,usize),usize>;
fn target_slot(base:&Value,doc:&mut Value,slots:&mut Slots,row:&Value,source:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let Incidence{mesh,uses}=occurrence(base,row,source,b,c)?;
    if uses==1{return Ok(source);}
    if let Some(slot)=slots.get(&(mesh,source)){return Ok(*slot);}
    let material=&base["materials"][source];
    let extent=crate::native_program::value_bytes(material,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(extent.checked_mul(4).ok_or("E_LIMIT: scoped conventional animation material copy")?)?;
    b.charge(extent,c)?;
    let catalog=doc["materials"].as_array_mut().ok_or("E_EXPORT: actual conventional material catalog")?;
    let slot=catalog.len();catalog.push(material.clone());
    let mut moved=0usize;
    let primitives=doc["meshes"][mesh]["primitives"].as_array_mut().ok_or("E_EXPORT: actual scoped conventional faces")?;
    for primitive in primitives{
        b.charge(16,c)?;
        if primitive["material"].as_u64()==Some(source as u64){primitive["material"]=json!(slot);moved+=1;}
    }
    if moved==0{return Err("E_EXPORT: no actual primitive incidence to scope material animation".into());}
    slots.insert((mesh,source),slot);
    Ok(slot)
}
fn parsed(bytes:&[u8])->Result<gltf::binary::Glb<'_>>{
    let total=bytes.get(8..12).ok_or("E_EXPORT: truncated pointer GLB header")?;
    if usize::try_from(u32::from_le_bytes(total.try_into()?))?!=bytes.len()||bytes.len()%4!=0{
        return Err("E_EXPORT: actual complete pointer GLB container extent".into());
    }
    Ok(gltf::binary::Glb::from_slice(bytes)?)
}
pub(super) fn serialize(doc:&Value,bin:&[u8],tail:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let data=bin.len().checked_add(tail.len()).ok_or("E_LIMIT: pointer GLB buffer extent")?;
    let mut out=prefix(doc,data,true,b,c)?;
    out.extend_from_slice(bin);out.extend_from_slice(tail);
    Ok(out)
}
// Shared framing for in-memory exports and the E04 stream writer. The
// latter owns the source BIN and appends admitted accessors page by page.
pub(super) fn prefix(doc:&Value,data:usize,materialize:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let mut json=serde_json::to_vec(doc)?;padded(&mut json,b' ');
    let length=28usize.checked_add(json.len()).and_then(|v|v.checked_add(data)).ok_or("E_LIMIT: pointer GLB length")?;
    let capacity=if materialize{length}else{length-data};
    b.reserve(u64::try_from(capacity)?)?;
    b.charge(u64::try_from(capacity)?,c)?;
    let mut out=Vec::new();out.try_reserve_exact(capacity)?;
    out.extend_from_slice(b"glTF");
    for word in [2,u32::try_from(length)?,u32::try_from(json.len())?,0x4e4f534a]{out.extend_from_slice(&word.to_le_bytes());}
    out.extend_from_slice(&json);
    for word in [u32::try_from(data)?,0x004e4942]{out.extend_from_slice(&word.to_le_bytes());}
    Ok(out)
}
fn samples<'a>(doc:&Value,bin:&'a[u8],access:&Value,expected:usize,kind:&str,width:usize,start:usize,b:&mut Budget,c:&AtomicBool)->Result<&'a[u8]>{
    b.charge(128,c)?;
    let accessor=rows(&doc["accessors"])?.get(index(access)?).ok_or("E_EXPORT: actual curve accessor")?;
    if accessor["componentType"]!=5126||accessor["type"]!=kind||index(&accessor["count"])?!=expected
        ||accessor.get("sparse").is_some()||accessor.get("normalized").is_some()||accessor.get("byteOffset").is_some(){
        return Err("E_EXPORT: exact conventional float curve accessor".into());
    }
    let view=rows(&doc["bufferViews"])?.get(index(&accessor["bufferView"])?).ok_or("E_EXPORT: actual curve view")?;
    let offset=index(&view["byteOffset"])?;let length=expected.checked_mul(width).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: conventional curve bytes")?;
    if offset<start||offset%4!=0||view["buffer"]!=0||view.get("byteStride").is_some()||index(&view["byteLength"])?!=length{
        return Err("E_EXPORT: conventional curve view does not bind appended samples".into());
    }
    bin.get(offset..offset.checked_add(length).ok_or("E_LIMIT: conventional curve range")?).ok_or_else(||"E_EXPORT: truncated curve buffer".into())
}
fn f32_at(bytes:&[u8],n:usize)->f32{
    let start=n*4;
    f32::from_le_bytes([bytes[start],bytes[start+1],bytes[start+2],bytes[start+3]])
}
/// Read actual pointers and samples back from final bytes. Native smooth C1
/// interpolation is a cubic with zero tangents, so coefficients of the
/// actual Hermite and native Bernstein bases agree apart from key rounding.
// Read the actual binary index accessor of each one-face wet primitive.
// The preceding mechanical readback already verifies shared vertex domains.
fn wet_triangle(doc:&Value,raw:&[u8],primitive:&Value,b:&mut Budget,c:&AtomicBool)->Result<[u32;3]>{
    if primitive["mode"].as_u64().unwrap_or(4)!=4||!primitive["attributes"]["COLOR_0"].is_null(){
        return Err("E_SCOPE: portable wet complex requires triangles without an extra vertex-alpha field".into());
    }
    let accessor=rows(&doc["accessors"])?.get(index(&primitive["indices"])?).ok_or("E_EXPORT: wet index accessor")?;
    if accessor["type"]!="SCALAR"||accessor["count"]!=3||!accessor["sparse"].is_null()||accessor["normalized"]==true{
        return Err("E_EXPORT: actual wet primitive is not exactly one indexed triangle".into());
    }
    let width=match accessor["componentType"].as_u64(){Some(5121)=>1,Some(5123)=>2,Some(5125)=>4,_=>return Err("E_EXPORT: actual wet index format".into())};
    let view=rows(&doc["bufferViews"])?.get(index(&accessor["bufferView"])?).ok_or("E_EXPORT: wet index view")?;
    if view["buffer"]!=0||!view["byteStride"].is_null(){return Err("E_EXPORT: actual packed wet index view".into());}
    let offset=|v:&Value|if v.is_null(){Ok(0usize)}else{index(v)};
    let local=offset(&accessor["byteOffset"])?;let count=3*width;
    if local.checked_add(count).is_none_or(|end|end>index(&view["byteLength"]).unwrap_or(0)){return Err("E_EXPORT: wet index view range".into());}
    let start=offset(&view["byteOffset"])?.checked_add(local).ok_or("E_LIMIT: wet index offset")?;
    let data=raw.get(start..start.checked_add(count).ok_or("E_LIMIT: wet index extent")?).ok_or("E_EXPORT: wet index buffer range")?;
    b.charge(128,c)?;
    let mut face=[0u32;3];
    for (i,chunk) in data.chunks_exact(width).enumerate(){
        let mut bytes=[0u8;4];bytes[..width].copy_from_slice(chunk);face[i]=u32::from_le_bytes(bytes);
    }
    Ok(face)
}
fn verify_wet_complex(source:&Value,doc:&Value,raw:&[u8],mesh:usize,curves:&BTreeMap<usize,(usize,Vec<bool>)>,keys:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let wet=&source["timeline"]["closure"]["conservation"]["wetTopology"];
    let name=wet["component"].as_str().ok_or("E_BINDING: actual wet component name")?;
    let parts=source["parts"].as_array().or_else(||source["components"].as_array()).ok_or("E_BINDING: actual portable wet source parts")?;
    let mut found=None;
    for part in parts{b.charge(32,c)?;if part["id"]==name&&found.replace(part).is_some(){return Err("E_BINDING: ambiguous actual wet component".into());}}
    let part=found.ok_or("E_BINDING: missing actual wet component")?;
    let source_slots=rows(&part["faceMaterials"])?;
    let primitives=rows(&doc["meshes"][mesh]["primitives"])?;
    let n=source_slots.len();
    if n==0||curves.len()!=n||primitives.len()!=n{return Err("E_EXPORT: actual wet primitive count differs from source face universe".into());}
    b.reserve(u64::try_from(n)?.checked_mul(256).ok_or("E_LIMIT: actual wet index incidence")?)?;
    let mut by_slot=BTreeMap::new();let mut materials=Vec::new();
    for (i,source_slot) in source_slots.iter().enumerate(){
        b.charge(32,c)?;
        let material=index(source_slot)?;
        let (slot,values)=curves.get(&material).ok_or("E_EXPORT: missing wet primitive visibility curve")?;
        if values.len()!=keys||by_slot.insert(*slot,i).is_some(){return Err("E_EXPORT: duplicate or incomplete wet primitive visibility".into());}
        materials.push(material);
    }
    let mut actual=vec![None;n];
    for primitive in primitives{
        b.charge(32,c)?;
        let ordinal=*by_slot.get(&index(&primitive["material"])?).ok_or("E_EXPORT: unexpected actual wet primitive material")?;
        let face=wet_triangle(doc,raw,primitive,b,c)?;
        if actual[ordinal].replace(face).is_some(){return Err("E_EXPORT: duplicated actual wet triangle".into());}
    }
    let faces=actual.into_iter().collect::<Option<Vec<_>>>().ok_or("E_EXPORT: missing actual wet triangle")?;
    if wet["schema"]==crate::owned_mechanics::wet_topology::footprints::SCHEMA{
        b.with_live_scope(|b|->Result<()>{
            let count=rows(&wet["sourceCellVertices"])?.len().checked_mul(4).ok_or("E_LIMIT: actual portable wet corners")?;
            let first=&primitives[0]["attributes"]["POSITION"];
            for primitive in primitives{b.charge(16,c)?;if primitive["attributes"]["POSITION"]!=*first{return Err("E_EXPORT: portable wet primitives lost their shared position domain".into());}}
            let decoded=samples(doc,raw,first,count,"VEC3",3,0,b,c)?;
            b.reserve(u64::try_from(count)?.checked_mul(12).ok_or("E_LIMIT: actual portable wet positions")?)?;
            let mut positions=Vec::new();positions.try_reserve_exact(count)?;
            for i in 0..count{b.charge(32,c)?;positions.push([f32_at(decoded,3*i),f32_at(decoded,3*i+1),f32_at(decoded,3*i+2)]);}
            crate::owned_mechanics::wet_topology::footprints::verify_projected_positions(wet,&positions,b,c)
        })?;
    }
    for key in 0..keys{
        b.with_live_scope(|b|->Result<()>{
            b.reserve(u64::try_from(n)?.checked_mul(8).ok_or("E_LIMIT: actual portable wet mask key")?)?;
            let mut visible=Vec::new();visible.try_reserve_exact(n)?;
            for material in &materials{b.charge(16,c)?;visible.push(curves[material].1[key]);}
            crate::owned_mechanics::wet_topology::observe(source,name,&faces,&materials,&visible,key,b,c)?;
            Ok(())
        })?;
    }
    Ok(keys)
}

#[cfg(test)]
fn verify(source:&Value,base:&Value,original_bin:&[u8],finished:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    verify_seeded(source,&source["timeline"]["materialChannels"],base,&None,original_bin,finished,b,c)
}
fn verify_seeded(source:&Value,source_track:&Value,base:&Value,seed:&Option<Value>,original_bin:&[u8],finished:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let blob=parsed(finished)?;
    let raw=blob.bin.as_deref().ok_or("E_EXPORT: actual animated material buffer")?;
    b.charge(u64::try_from(original_bin.len())?,c)?;
    if !raw.starts_with(original_bin){return Err("E_EXPORT: material extension modified verified base payloads".into());}
    let mut doc:Value=serde_json::from_slice(&blob.json)?;
    if index(&doc["buffers"][0]["byteLength"])?!=raw.len(){return Err("E_EXPORT: actual animated material buffer length".into());}
    let key=rows(&source["timeline"]["times"])?;
    let input=targets(source_track,b,c)?;
    super::primary_glb_clip::check(&doc,base,seed,input.len())?;
    let position=super::primary_glb_clip::prefix(base,seed,"channels")?.len();
    let base_samplers=super::primary_glb_clip::prefix(base,seed,"samplers")?.len();
    let channels=rows(&doc["animations"][0]["channels"])?;
    let samplers=rows(&doc["animations"][0]["samplers"])?;
    for field in ["extensionsRequired","extensionsUsed"]{
        if doc[field]!=extension_list(base,source_track,field)?{
            return Err("E_EXPORT: actual animated material extension declarations differ from the verified base".into());
        }
    }
    for field in ["accessors","bufferViews"]{
        if rows(&doc[field])?.len()!=rows(&base[field])?.len()+input.len()+1{
            return Err("E_EXPORT: actual material animation appended unexpected accessors or ranges".into());
        }
    }
    let wet=&source["timeline"]["closure"]["conservation"]["wetTopology"];
    let mut wet_curves=BTreeMap::<usize,(usize,Vec<bool>)>::new();let mut wet_mesh=None;
    let mut max_error=0f64;
    let mut claimed=BTreeSet::new();
    let mut copies=Slots::new();
    let mut expected_splits=BTreeSet::new();
    for (i,(channel,group)) in channels[position..].iter().zip(&input).enumerate(){
        b.charge(256,c)?;
        let expected=group.first;
        let (source_slot,field,_)=output_shape(expected)?;
        let mode=group.interpolation()?;
        let incidence=occurrence(base,expected,source_slot,b,c)?;
        let slot=if incidence.uses==1{source_slot}else{
            let original_catalog=rows(&base["materials"])?.len();
            let next=original_catalog.checked_add(copies.len()).ok_or("E_LIMIT: independent conventional material slot count")?;
            let slot=*copies.entry((incidence.mesh,source_slot)).or_insert(next);
            if doc["materials"].get(slot)!=base["materials"].get(source_slot){
                return Err("E_EXPORT: independently scoped material copy changed its original content".into());
            }
            expected_splits.insert((incidence.mesh,source_slot,slot));
            slot
        };
        let final_incidence=occurrence(&doc,expected,slot,b,c)?;
        if final_incidence.mesh!=incidence.mesh||final_incidence.uses!=1{
            return Err("E_EXPORT: actual animated material slot escaped its retained component scope".into());
        }
        let target=&channel["target"];
        let pointer=format!("/materials/{slot}{}",field.suffix());
        if target.get("node").is_some()||target["path"]!="pointer"||target["extensions"][EXT]["pointer"]!=pointer
            ||index(&channel["sampler"])?!=base_samplers+i||!claimed.insert(pointer){
            return Err("E_EXPORT: actual material target differs from the native property incidence".into());
        }
        let sampler=&samplers[base_samplers+i];
        if sampler["interpolation"]!=mode{return Err("E_EXPORT: actual material interpolation changed".into());}
        let clock=samples(&doc,raw,&sampler["input"],key.len(),"SCALAR",1,original_bin.len(),b,c)?;
        let slots=if mode=="CUBICSPLINE"{3}else{1};
        let width=field.width();
        let output=samples(&doc,raw,&sampler["output"],key.len().checked_mul(slots).ok_or("E_LIMIT: material curve count")?,
            field.ty(),width,original_bin.len(),b,c)?;
        let material=&doc["materials"][slot];
        let (strength,_)=material_factor(field,material)?;
        let values=rows(&expected["values"])?;
        group.check_keys(key.len())?;
        if !wet.is_null()&&expected["component"]==wet["component"]&&field==Factor::Visibility{
            let cutoff=material["alphaCutoff"].as_f64().unwrap_or(0.5);
            let pbr=&material["pbrMetallicRoughness"];
            if slots!=1||width!=1||mode!="STEP"||material["alphaMode"]!="MASK"||!(cutoff>0.&&cutoff<=1.)||
                !pbr["baseColorTexture"].is_null()||(!pbr["baseColorFactor"].is_null()&&pbr["baseColorFactor"][3].as_f64()!=Some(1.)){
                return Err("E_SCOPE: wet GLB faces need opaque admitted MASK material".into());
            }
            b.reserve(u64::try_from(key.len())?.checked_mul(8).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: actual wet pointer samples")?)?;
            let mut observed=Vec::new();observed.try_reserve_exact(key.len())?;
            for j in 0..key.len(){b.charge(16,c)?;let v=f32_at(output,j);
                if v!=2.&&v!=cutoff as f32{return Err("E_EVIDENCE: actual portable wet mask is not binary".into());}
                observed.push(v!=2.);
            }
            if wet_mesh.replace(final_incidence.mesh).is_some_and(|m|m!=final_incidence.mesh)||
                wet_curves.insert(source_slot,(slot,observed)).is_some(){return Err("E_BINDING: divergent wet portable material incidence".into());}
        }
        let mut previous=None;
        for (j,clock_key) in key.iter().enumerate(){
            let time=f32_at(clock,j);
            if previous.is_some_and(|p|p>=time)||!mechanical_glb::exact_clock_key(clock_key,time,b,c)?{
                return Err("E_EXPORT: actual pointer channel shifted native rational time".into());
            }
            previous=Some(time);
            let expected=group.read_key(material,j)?;
            for k in 0..width{
                let actual=f32_at(output,(j*slots+if slots==3{1}else{0})*width+k);
                let native=expected[k];
                if actual.to_bits()!=(native as f32).to_bits()||
                    (slots==3&&!group.moving_linear_axis(k)?&&
                        (f32_at(output,j*3*width+k)!=0.||f32_at(output,(j*3+2)*width+k)!=0.)){
                    return Err("E_EXPORT: actual material key or cubic tangent is not the native law".into());
                }
                let error=if field==Factor::Emissive{
                    use crate::owned_mechanics::interval::Range;
                    let authored=number(&values[j][k])?;
                    let difference=Range::exact(f64::from(actual)).mul(Range::exact(strength)).sub(Range::exact(authored));
                    if !difference.defined{return Err("E_EXPORT: actual emitted factor error could not be bounded".into());}
                    difference.low.abs().max(difference.high.abs())
                }else{(native-f64::from(actual)).abs()};
                max_error=max_error.max(error);
                if slots==3&&group.moving_linear_axis(k)?{
                    use crate::owned_mechanics::interval::Range;
                    let encoded_endpoint=Range::exact(f64::from(actual));
                    let current=Range::exact(native);
                    if (j==0&&f32_at(output,k)!=0.)||(j==key.len()-1&&f32_at(output,(j*3+2)*width+k)!=0.){
                        return Err("E_EXPORT: unused endpoint material tangents must be zero".into());
                    }
                    if j+1<key.len(){
                        let end_native=group.read_key(material,j+1)?[k];
                        let z=Range::exact(end_native);
                        let actual_end=Range::exact(f64::from(f32_at(output,((j+1)*3+1)*width+k)));
                        let dt=Range::exact(f64::from(f32_at(clock,j+1))).sub(Range::exact(f64::from(time)));
                        let outgoing=Range::exact(f64::from(f32_at(output,(j*3+2)*width+k)));
                        let incoming=Range::exact(f64::from(f32_at(output,(j+1)*3*width+k)));
                        let third=Range::exact(3.);
                        let expected_delta=z.sub(current).div(third);
                        let actual_first=encoded_endpoint.add(dt.mul(outgoing).div(third));
                        let actual_second=actual_end.sub(dt.mul(incoming).div(third));
                        if [actual_first,actual_second].iter().any(|r|!r.defined||r.low<0.||r.high>1.){
                            return Err(unsupported("converted RGBA tangents exceed the normalized conventional control domain"));
                        }
                        for bound in [actual_first.sub(current.add(expected_delta)),actual_second.sub(z.sub(expected_delta))]{
                            if !bound.defined||bound.low.abs().max(bound.high.abs())>1e-6{
                                return Err(unsupported("decoded combined color and opacity cannot reproduce the actual between-key native law"));
                            }
                            max_error=max_error.max(bound.low.abs().max(bound.high.abs()));
                        }
                    }
                }
            }
        }
    }
    let wet_verified=if wet.is_null(){0}else{
        verify_wet_complex(source,&doc,raw,wet_mesh.ok_or("E_EXPORT: no actual wet visibility mesh")?,&wet_curves,key.len(),b,c)?
    };
    // Eliminate only independently expected scoped copies. Every exact
    // index partition must still agree after reversing that material remap.
    for (mesh,source,slot) in expected_splits{
        let original=rows(&base["meshes"][mesh]["primitives"])?;
        let actual=doc["meshes"][mesh]["primitives"].as_array_mut().ok_or("E_EXPORT: actual scoped conventional primitives")?;
        if actual.len()!=original.len(){return Err("E_EXPORT: scoped material changed primitive topology".into());}
        for (one,before) in actual.iter_mut().zip(original){
            b.charge(16,c)?;
            if before["material"].as_u64()==Some(source as u64){
                if one["material"].as_u64()!=Some(slot as u64){return Err("E_EXPORT: a source primitive missed its scoped animated material copy".into());}
                one["material"]=json!(source);
            }
        }
    }
    let catalog=doc["materials"].as_array_mut().ok_or("E_EXPORT: actual final material catalog")?;
    let original_count=rows(&base["materials"])?.len();
    if catalog.len()!=original_count+copies.len(){return Err("E_EXPORT: unbound material data appended to animated GLB".into());}
    catalog.truncate(original_count);
    // Prove all pre-existing scene data, accessors and animation channels
    // are identical to the already reopened non-pointer conventional base.
    super::primary_glb_clip::restore(&mut doc,base,seed)?;
    for field in ["accessors","bufferViews"]{
        doc[field].as_array_mut().ok_or("E_EXPORT: actual base GLB arrays")?.truncate(rows(&base[field])?.len());
    }
    doc["buffers"][0]["byteLength"]=base["buffers"][0]["byteLength"].clone();
    for field in ["extensionsUsed","extensionsRequired"]{
        if let Some(value)=base.get(field){doc[field]=value.clone();}
        else{doc.as_object_mut().ok_or("E_EXPORT: actual base GLB document")?.remove(field);}
    }
    if &doc!=base{return Err("E_EXPORT: material animation modified previously verified scene data".into());}
    Ok(json!({"requiredExtension":EXT,"actualChannels":input.len(),"exactClock":true,
        "decodedFullIntervalAbsoluteFactorErrorBound":if max_error==0.{0.}else{f64::from_bits(max_error.to_bits()+1)},
        "preservedVerifiedMechanicalScene":!source["timeline"]["coordinatePath"].is_null(),
        "preservedVerifiedBaseScene":true,"formedActualAppearanceOnlyClip":seed.is_some(),"independentlyScopedMaterialCopies":copies.len(),
        "wetTopologyVerifiedKeys":wet_verified,"foreignRendererLightingOrPixelsVerified":false}))
}

pub(super) fn extend(source:&Value,core:&[u8],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let timeline=&source["timeline"];
    let native=&timeline["materialChannels"];
    let tracks=rows(&native["channels"])?;
    for track in tracks{b.charge(32,c)?;ordinary_ior_source(source,track)?;}
    let dye_count=tracks.iter().filter(|v|v["interpolation"]==CONSERVED_DYE_INTERPOLATION).count();
    let projected_dye=|row:&Value,b:&mut Budget|->Result<Value>{
        certify_affine_dye(source,row,b,c)?;
        let resident=crate::native_program::value_bytes(&row["values"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(resident.checked_add(1024).ok_or("E_LIMIT: exact portable original extensive dye projection")?)?;
        Ok(json!({"component":row["component"],"material":row["material"],"property":row["property"],
            "interpolation":"linear","values":row["values"]}))
    };
    if !tracks.iter().any(|row|row["interpolation"]=="harmonic-periodic"){
        if dye_count==0{return extend_linear(source,native,core,b,c);}
        let result=b.with_live_scope(|b|->Result<_>{
            let extent=crate::native_program::value_bytes(&native["times"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent.checked_add(u64::try_from(tracks.len())?.checked_mul(128).ok_or("E_LIMIT: actual converted material scope")?)
                .ok_or("E_LIMIT: actual converted material timeline extent")?)?;
            let mut converted=Vec::new();converted.try_reserve_exact(tracks.len())?;
            for row in tracks{
                if row["interpolation"]==CONSERVED_DYE_INTERPOLATION{converted.push(projected_dye(row,b)?);}
                else{
                    let resident=crate::native_program::value_bytes(row,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                    b.reserve(resident)?;b.charge(resident.div_ceil(16)+1,c)?;converted.push(row.clone());
                }
            }
            let projected=json!({"schema":"asterion.native-material-timeline/1","times":native["times"],"channels":converted});
            let (bytes,mut proof)=extend_linear(source,&projected,core,b,c)?;
            proof["conservedTracerProjection"]=json!({"actualChannels":dye_count,
                "nativeCurveProvedAffineOnEveryOriginalInterval":true,"sourceExtensiveStatesVerified":true,
                "reopenedStandardColorAccessorsVerified":true,"nativeExtensiveTrajectoryPreserved":true});
            Ok((bytes,proof))
        })?;
        let receipt=crate::native_program::value_bytes(&result.1,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(u64::try_from(result.0.capacity())?.checked_add(receipt).ok_or("E_LIMIT: retained standard Asterion dye output")?)?;
        return Ok(result);
    }
    if !timeline["closure"]["conservation"]["wetTopology"].is_null(){
        return Err(unsupported("wet subcomplex requires the actual non-harmonic material source authority"));
    }
    let limit=harmonic_policy(policy)?;
    let result=b.with_live_scope(|b|->Result<_>{
        use crate::owned_mechanics::interval::Range;
        let key=rows(&timeline["times"])?;
        let declared=rows(&timeline["materialChannels"]["times"])?;
        if timeline["materialChannels"]["schema"]!="asterion.native-material-timeline/1"
            ||timeline["materialChannels"].as_object().is_none_or(|v|v.len()!=3)||key.len()<2||key.len()!=declared.len(){
            return Err("E_BINDING: exact original harmonic and represented material clock".into());
        }
        b.reserve(u64::try_from(key.len())?.checked_mul(1024)
            .and_then(|v|v.checked_add(u64::try_from(tracks.len()).ok()?.checked_mul(1024)?))
            .ok_or("E_LIMIT: retained harmonic portable clock and curve authority")?)?;
        let times=glb_times(&timeline["times"])?;
        for ((key,declared),time) in key.iter().zip(declared).zip(times.iter().copied()){
            if !mechanical_glb::exact_clock_key(key,time,b,c)?||!mechanical_glb::exact_clock_key(declared,time,b,c)?{
                return Err(unsupported("harmonic material alternate requires the original equally represented native clock keys"));
            }
        }
        if !mechanical_glb::exact_clock_key(&timeline["duration"],*times.last().ok_or("E_CLOCK: actual terminal GLB time")?,b,c)?{
            return Err(unsupported("harmonic material alternate terminal duration differs from the original native clock"));
        }
        let mut converted=Vec::new();let mut bound=0f64;let mut harmonic=0usize;
        for row in tracks{
            b.charge(64,c)?;
            if row["interpolation"]=="harmonic-periodic"{
                let (samples,error)=crate::scene_asset::material_timeline::portable_harmonic_keys(row,&timeline["duration"],&times,b,c)?;
                bound=bound.max(error);harmonic+=1;
                converted.push(json!({"component":row["component"],"material":row["material"],"property":row["property"],
                    "interpolation":"linear","values":samples}));
            }else if row["interpolation"]==CONSERVED_DYE_INTERPOLATION{
                converted.push(projected_dye(row,b)?);
            }else{
                let resident=crate::native_program::value_bytes(row,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(resident)?;b.charge(resident.div_ceil(16)+1,c)?;
                converted.push(row.clone());
            }
        }
        if bound>limit{return Err(unsupported("native harmonic curvature exceeds the signed portable factor error at original frame cadence"));}
        let projected=json!({"schema":"asterion.native-material-timeline/1","times":native["times"],"channels":converted});
        let (bytes,mut proof)=extend_linear(source,&projected,core,b,c)?;
        let encoding=number(&proof["decodedFullIntervalAbsoluteFactorErrorBound"])?;
        let total=Range::exact(bound).add(Range::exact(encoding));
        if !total.defined||total.high>limit{
            return Err(unsupported("reopened GLB factor curves exceed the signed native harmonic error grant"));
        }
        proof["harmonicApproximation"]=json!({"actualHarmonicChannels":harmonic,"nativeHarmonicLawUnmodified":true,
            "equivalentNativeLaw":false,"portableInterpolation":"piecewise-linear-on-original-exact-clock-keys",
            "wholeIntervalNativeChordErrorBound":bound,"reopenedFullIntervalAbsoluteNativeFactorErrorBound":total.high,
            "signedMaximumAbsoluteNativeFactorError":limit,"reference":"exact-real-authored-harmonic-factor",
            "samplesReopenedIndependently":true,"foreignRendererPixelParity":false});
        if dye_count>0{proof["conservedTracerProjection"]=json!({"actualChannels":dye_count,
            "nativeCurveProvedAffineOnEveryOriginalInterval":true,"sourceExtensiveStatesVerified":true,
            "reopenedStandardColorAccessorsVerified":true,"nativeExtensiveTrajectoryPreserved":true});}
        Ok((bytes,proof))
    })?;
    let retained=crate::native_program::value_bytes(&result.1,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(u64::try_from(result.0.capacity())?.checked_add(retained).ok_or("E_LIMIT: retained directed portable harmonic output")?)?;
    Ok(result)
}

fn materialize_default_dielectric_lane(base:&mut Value,tracks:&[Value],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut needed=false;
    for track in tracks{
        b.charge(32,c)?;
        if track["property"]!="dielectric-ior"{continue;}
        needed=true;
        let material=index(&track["material"])?;
        let slot=base["materials"].as_array_mut().and_then(|materials|materials.get_mut(material))
            .ok_or("E_BINDING: active actual base dielectric catalog slot")?;
        if slot["extensions"]["KHR_materials_ior"]["ior"].is_null(){
            // The core metallic-roughness material already observes the
            // Khronos implicit 1.5 dielectric index. Give that exact existing
            // authority an addressable real extension field for the curve.
            b.reserve(1024)?;
            slot["extensions"]["KHR_materials_ior"]["ior"]=json!(1.5);
        }
        if crate::scene_asset::ordinary_ior(&slot["extensions"]["KHR_materials_ior"]["ior"])?<1.{
            return Err(unsupported("the conventional static legacy dielectric sentinel cannot gain a timed lane"));
        }
    }
    if needed{
        if base["extensionsUsed"].is_null(){base["extensionsUsed"]=json!([]);}
        let used=base["extensionsUsed"].as_array_mut().ok_or("E_TYPE: conventional material extension catalog")?;
        if !used.iter().any(|v|v=="KHR_materials_ior"){used.push(json!("KHR_materials_ior"));}
    }
    Ok(())
}

fn extend_linear(source:&Value,native:&Value,core:&[u8],b:&mut Budget,c:&AtomicBool)->Result<(Vec<u8>,Value)>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let blob=parsed(core)?;
        let bin=blob.bin.as_deref().ok_or("E_EXPORT: verified base GLB binary")?;
        let key=rows(&source["timeline"]["times"])?;
        let declared=rows(&native["times"])?;
        let tracks=rows(&native["channels"])?;
        if native["schema"]!="asterion.native-material-timeline/1"||native.as_object().is_none_or(|v|v.len()!=3)
            ||key.len()<2||key.len()!=declared.len()||tracks.is_empty(){
            return Err("E_TYPE: actual complete material animation and source clock".into());
        }
        let workspace=u64::try_from(blob.json.len())?.checked_mul(24)
            .and_then(|v|v.checked_add(u64::try_from(tracks.len()).ok()?.checked_mul(6144)?))
            .and_then(|v|v.checked_add(u64::try_from(key.len()).ok()?.checked_mul(u64::try_from(tracks.len()).ok()?.checked_mul(84)?.checked_add(32)?)?))
            .and_then(|v|v.checked_add(32768)).ok_or("E_LIMIT: pointer GLB source and verifier workspace")?;
        b.reserve(workspace)?;b.charge(u64::try_from(blob.json.len())?.checked_mul(4).ok_or("E_LIMIT: material scene reopen work")?,c)?;
        let mut base:Value=serde_json::from_slice(&blob.json)?;
        materialize_default_dielectric_lane(&mut base,tracks,b,c)?;
        let mut doc=base.clone();
        let seed=super::primary_glb_clip::stage(&mut doc,&source["timeline"],b,c)?;
        let times=glb_times(&source["timeline"]["times"])?;
        for ((key,declared),time) in key.iter().zip(declared).zip(times.iter().copied()){
            if !mechanical_glb::exact_clock_key(key,time,b,c)?||!mechanical_glb::exact_clock_key(declared,time,b,c)?{
                return Err(unsupported("native material and GLB must agree on every exact clock key"));
            }
        }
        let mut tail=Vec::new();
        let append=|doc:&mut Value,tail:&mut Vec<u8>,samples:&[f32],kind:&str,width:usize,clock:bool|->Result<usize>{
            let views=doc["bufferViews"].as_array_mut().ok_or("E_EXPORT: actual base buffer views")?;
            let first=bin.len().checked_add(tail.len()).ok_or("E_LIMIT: exact appended material view offset")?;
            let length=samples.len().checked_mul(4).ok_or("E_LIMIT: pointer channel samples")?;
            let view=views.len();views.push(json!({"buffer":0,"byteOffset":first,"byteLength":length}));
            tail.try_reserve_exact(length)?;
            for value in samples{tail.extend_from_slice(&value.to_le_bytes());}
            let accessors=doc["accessors"].as_array_mut().ok_or("E_EXPORT: actual base accessors")?;
            let i=accessors.len();let mut accessor=json!({"bufferView":view,"componentType":5126,"count":samples.len()/width,"type":kind});
            if clock{accessor["min"]=json!([samples[0]]);accessor["max"]=json!([samples[samples.len()-1]]);}
            accessors.push(accessor);Ok(i)
        };
        let clock=append(&mut doc,&mut tail,&times,"SCALAR",1,true)?;
        let mut claimed=BTreeSet::new();
        let mut scoped=Slots::new();
        for group in targets(native,b,c)?{
            let row=group.first;
            let (original,field,_)=output_shape(row)?;
            let mode=group.interpolation()?;
            let slot=target_slot(&base,&mut doc,&mut scoped,row,original,b,c)?;
            if !claimed.insert((slot,field.suffix())){return Err("E_CONFLICT: repeated actual animated material target".into());}
            let material=&base["materials"][original];
            let width=field.width();
            group.check_keys(times.len())?;
            let sample_count=times.len().checked_mul(width).and_then(|v|v.checked_mul(if mode=="CUBICSPLINE"{3}else{1}))
                .ok_or("E_LIMIT: conventional factor sample extent")?;
            let mut projected=Vec::new();projected.try_reserve_exact(sample_count)?;
            for n in 0..times.len(){
                b.charge(32,c)?;
                let range=group.read_key(material,n)?.map(|v|v as f32);
                let mut incoming=[0.;4];let mut outgoing=[0.;4];
                if mode=="CUBICSPLINE"&&group.combined.is_some(){
                    for k in 0..width{
                        if !group.moving_linear_axis(k)?{continue;}
                        let slope=|a:f32,z:f32,start:f32,end:f32|->Result<f32>{
                            let value=((f64::from(z)-f64::from(a))/(f64::from(end)-f64::from(start)))as f32;
                            if !value.is_finite(){return Err(unsupported("native blended color and opacity tangent exceeds the portable curve domain"));}
                            Ok(value)
                        };
                        if n>0{
                            incoming[k]=slope(group.read_key(material,n-1)?[k]as f32,range[k],times[n-1],times[n])?;
                        }
                        if n+1<times.len(){
                            outgoing[k]=slope(range[k],group.read_key(material,n+1)?[k]as f32,times[n],times[n+1])?;
                        }
                    }
                }
                if mode=="CUBICSPLINE"{projected.extend_from_slice(&incoming[..width]);}
                projected.extend_from_slice(&range[..width]);
                if mode=="CUBICSPLINE"{projected.extend_from_slice(&outgoing[..width]);}
            }
            let output=append(&mut doc,&mut tail,&projected,field.ty(),width,false)?;
            let pointer=format!("/materials/{slot}{}",field.suffix());
            let samplers=doc["animations"][0]["samplers"].as_array_mut().ok_or("E_EXPORT: actual animation samplers")?;
            let sampler=samplers.len();samplers.push(json!({"input":clock,"output":output,"interpolation":mode}));
            let channels=doc["animations"][0]["channels"].as_array_mut().ok_or("E_EXPORT: actual animation channels")?;
            let mut target=json!({"path":"pointer","extensions":{}});
            target["extensions"][EXT]=json!({"pointer":pointer});
            channels.push(json!({"sampler":sampler,"target":target}));
        }
        for field in ["extensionsUsed","extensionsRequired"]{doc[field]=extension_list(&base,native,field)?;}
        doc["buffers"][0]["byteLength"]=json!(bin.len().checked_add(tail.len()).ok_or("E_LIMIT: actual GLB material buffers")?);
        let final_bytes=serialize(&doc,bin,&tail,b,c)?;
        let observation=verify_seeded(source,native,&base,&seed,bin,&final_bytes,b,c)?;
        Ok((final_bytes,observation))
    })();
    b.live_bytes=baseline;
    if let Ok((bytes,observation))=&result{
        let retained=u64::try_from(bytes.capacity())?.checked_add(crate::native_program::value_bytes(observation,
            b.max_bytes.saturating_sub(b.live_bytes),0)?).ok_or("E_LIMIT: retained animated GLB and witness")?;
        b.reserve(retained)?;
    }
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;

    #[test]
    fn actual_native_dye_is_weighted_by_water_volume_and_only_affine_cases_lower_to_glb()->Result<()>{
        use crate::scene_asset::{self,NativeAsset,NativeView,RenderBudget};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut source=json!({"joints":[],"components":[{"id":"water","material":0,
            "vertices":[[-1,-1,0],[1,-1,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "materials":[{"id":"dye","base_color":[0,0,0,1],"doubleSided":true,"roughness":0.5}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
                "channels":[],"cloth":[],"times":[a,z],"duration":z,
                "closure":{"conservation":{"initialState":[[1.,0.,0.5]],"frames":[{"time":z,"state":[[3.,0.,0.]]}]}},
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
                    {"component":"water","material":0,"property":"base-color-linear-rgb",
                        "interpolation":CONSERVED_DYE_INTERPOLATION,"values":[[0.5,0.,0.],[0.,0.,0.]],
                        "conservedTracer":{"schema":"asterion.conserved-liquid-material-projection/1","cell":0,
                            "clearLinearRGB":[0.,0.,0.],"fullLinearRGB":[1.,0.,0.],"waterAndDyeMetres":[[1.,0.5],[3.,0.]]}}]}}});
        let view=json!({"time":0.5,"animation":0,"loopAnimation":false,"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":55.},
            "lighting":{"ambient":[0.1,0.1,0.1],"directional":[],"exposure":1.,"toneMap":"linear"}});
        let budget=RenderBudget::default();
        let raster=scene_asset::rasterize_native_scene(&source,&view,32,32,&budget,
            &|_,_,_|Err("E_EVIDENCE: fixture has no exterior resources".into()),&c)?;
        let observed=&raster.metadata["sampledMaterialObservation"]["channels"][0];
        assert_eq!(observed["actualConservedTracerProjection"],true);
        assert_eq!(observed["sampledActual"][0],0.125);
        let mut substituted=source.clone();
        substituted["timeline"]["closure"]["conservation"]["frames"][0]["state"][0][0]=json!(2.);
        assert!(scene_asset::rasterize_native_scene(&substituted,&view,32,32,&budget,
            &|_,_,_|Err("E_EVIDENCE: fixture has no exterior resources".into()),&c).is_err());
        assert!(super::super::glb(&source,&mut b,&c).unwrap_err().is::<mechanical_glb::Unavailable>());
        source["timeline"]["closure"]["conservation"]["frames"][0]["state"][0][0]=json!(1.);
        source["timeline"]["materialChannels"]["channels"][0]["conservedTracer"]["waterAndDyeMetres"][1][0]=json!(1.);
        let (bytes,proof)=super::super::glb(&source,&mut b,&c)?;
        assert_eq!(proof["materialFactorCurveObservation"]["conservedTracerProjection"]["nativeCurveProvedAffineOnEveryOriginalInterval"],true);
        let reopened=NativeAsset::load(&bytes,&Value::Null,json!({}),&budget,&c)?;
        let sampled=reopened.render(32,32,&NativeView::from_value(&view)?,&budget,&c)?.material_at(0,0,0)?;
        assert_eq!(sampled["baseLinearRgba"][0],0.25);
        Ok(())
    }
    #[test]
    fn authored_gloss_and_tint_keep_actual_midpoint_after_conventional_export()->Result<()>{
        use crate::scene_asset::{NativeAsset,NativeView,RenderBudget};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<28);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let source=json!({"joints":[],"components":[{"id":"surface","material":0,
            "vertices":[[-1,-1,0],[1,-1,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "materials":[{"id":"glaze","baseColor":[0,0,0,1],"doubleSided":true,
                "extensions":{"KHR_materials_specular":{"specularFactor":0,"specularColorFactor":[2,0,0]},
                    "KHR_materials_clearcoat":{"clearcoatFactor":0.25,"clearcoatRoughnessFactor":0.75}}}],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
                    {"component":"surface","material":0,"property":"specular-strength","interpolation":"linear","values":[[0],[1]]},
                    {"component":"surface","material":0,"property":"specular-linear-rgb","interpolation":"smooth-c1","values":[[2,0,0],[0,0,1]]},
                    {"component":"surface","material":0,"property":"clearcoat-strength","interpolation":"linear","values":[[0.25],[0.75]]},
                    {"component":"surface","material":0,"property":"clearcoat-roughness","interpolation":"smooth-c1","values":[[0.75],[0.25]]}]}}});
        let (encoded,proof)=super::super::glb(&source,&mut b,&c)?;
        assert_eq!(proof["materialFactorCurveObservation"]["actualChannels"],4);
        let budget=RenderBudget::default();
        let reopened=NativeAsset::load(&encoded,&Value::Null,json!({}),&budget,&c)?;
        let mut view=NativeView::default();view.animation=Some(0);view.loop_animation=false;view.time=0.5;
        let observed=reopened.render(64,64,&view,&budget,&c)?.material_at(0,0,0)?;
        assert_eq!(observed["standardSpecular"]["strength"],0.5);
        assert_eq!(observed["standardSpecular"]["linearColor"],json!([1.,0.,0.5]));
        assert_eq!(observed["standardClearcoat"]["weight"],0.5);
        assert_eq!(observed["standardClearcoat"]["roughness"],0.5);
        Ok(())
    }
    #[test]
    fn actual_step_mask_visibility_keeps_native_color_and_cutoff_authorities_separate()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut mesh=json!({"joints":[{"id":"wheel","translation":[0.,0.,0.],
            "rotationAxisLift":{"schema":"asterion.native-joint-axis-lift/1","axis":2,"maximumAbsRadians":7.}}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"surface","material":0,"vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "materials":[{"id":"paint","base_color":[1.,0.5,0.25,0.75],
                "gltf":{"name":"paint","alphaMode":"MASK","alphaCutoff":0.5}}],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
                    {"component":"surface","material":0,"property":"surface-visibility","interpolation":"step","values":[[0.],[1.]]},
                    {"component":"surface","material":0,"property":"base-color-linear-rgb","interpolation":"smooth-c1","values":[[1.,0.5,0.25],[0.2,0.3,1.]]}]},
                "coordinatePath":{
                    "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear",
                    "states":[{"coordinates":[0.],"velocity":[0.]},{"coordinates":[0.5],"velocity":[0.5]}],
                    "bindings":[{"kind":"joint","id":"wheel","path":"rotation-axis-lift","axis":2,"frame":"local","unit":"rad","maximumAbsRadians":7.}],
                    "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        let (encoded,receipt)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(receipt["materialFactorCurveObservation"]["actualChannels"],2);
        let actual=parsed(&encoded)?;
        let mut doc:Value=serde_json::from_slice(&actual.json)?;
        let channels=rows(&doc["animations"][0]["channels"])?;
        let i=channels.iter().find(|row|row["target"]["extensions"][EXT]["pointer"]=="/materials/0/alphaCutoff")
            .ok_or("fixture actual independent alpha cutoff target").and_then(|row|row["sampler"].as_u64().ok_or("fixture actual cutoff sampler"))?;
        let i=usize::try_from(i)?;
        assert!(channels.iter().any(|row|row["target"]["extensions"][EXT]["pointer"]=="/materials/0/pbrMetallicRoughness/baseColorFactor"));
        assert_eq!(doc["animations"][0]["samplers"][i]["interpolation"],"STEP");
        let binary=actual.bin.as_deref().ok_or("fixture actual standard visibility buffers")?;
        let output=samples(&doc,binary,&doc["animations"][0]["samplers"][i]["output"],2,"SCALAR",1,0,&mut b,&c)?;
        assert_eq!([f32_at(output,0),f32_at(output,1)],[2.,0.5]);
        let mut base=mesh.clone();base["timeline"]["materialChannels"]=Value::Null;
        let (base_bytes,_)=super::super::glb(&base,&mut b,&c)?;let base=parsed(&base_bytes)?;
        let base_doc:Value=serde_json::from_slice(&base.json)?;
        doc["animations"][0]["samplers"][i]["interpolation"]=json!("LINEAR");
        let altered=serialize(&doc,binary,&[],&mut b,&c)?;
        assert!(verify(&mesh,&base_doc,base.bin.as_deref().ok_or("fixture original buffer")?,&altered,&mut b,&c).is_err());
        mesh["timeline"]["materialChannels"]["channels"][0]["values"][1]=json!([0.5]);
        assert!(super::super::glb(&mesh,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_harmonic_factor_alternate_requires_signed_whole_cell_error_and_reopens_curve()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mesh=json!({"joints":[{"id":"wheel","translation":[0.,0.,0.],
            "rotationAxisLift":{"schema":"asterion.native-joint-axis-lift/1","axis":2,"maximumAbsRadians":7.}}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"surface","material":0,"vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "materials":[{"id":"paint","base_color":[1.,0.5,0.25,1.],"roughness":0.5,
                "gltf":{"name":"paint","pbrMetallicRoughness":{"roughnessFactor":0.5}}}],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
                    {"component":"surface","material":0,"property":"roughness-factor","interpolation":"harmonic-periodic",
                     "period":{"numerator":8,"denominator":1},"offset":[0.5],
                     "terms":[{"order":1,"sin":[0.1],"cos":[0.]}]}]},
                "coordinatePath":{
                    "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear",
                    "states":[{"coordinates":[0.],"velocity":[0.]},{"coordinates":[0.5],"velocity":[0.5]}],
                    "bindings":[{"kind":"joint","id":"wheel","path":"rotation-axis-lift","axis":2,"frame":"local","unit":"rad","maximumAbsRadians":7.}],
                    "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        let grant=|error:f64|json!({"schema":"asterion.native-harmonic-material-glb-policy/1","maximumAbsoluteNativeFactorError":error});
        assert!(super::super::glb(&mesh,&mut b,&c).unwrap_err().is::<mechanical_glb::Unavailable>());
        assert!(super::super::glb_with_material_policy(&mesh,&grant(0.001),&mut b,&c)
            .unwrap_err().is::<mechanical_glb::Unavailable>());
        let (encoded,receipt)=super::super::glb_with_material_policy(&mesh,&grant(0.01),&mut b,&c)?;
        let proof=&receipt["materialFactorCurveObservation"]["harmonicApproximation"];
        assert_eq!(proof["equivalentNativeLaw"],false);
        assert!(number(&proof["reopenedFullIntervalAbsoluteNativeFactorErrorBound"])?<0.01);
        let binary=parsed(&encoded)?;let doc:Value=serde_json::from_slice(&binary.json)?;
        let channel=rows(&doc["animations"][0]["channels"])?.iter().find(|row|
            row["target"]["extensions"][EXT]["pointer"]=="/materials/0/pbrMetallicRoughness/roughnessFactor")
            .ok_or("fixture actual standard roughness factor path")?;
        let sampler=&doc["animations"][0]["samplers"][index(&channel["sampler"])?];
        assert_eq!(sampler["interpolation"],"LINEAR");
        let raw=binary.bin.as_deref().ok_or("fixture actual animated roughness data")?;
        let keys=samples(&doc,raw,&sampler["output"],2,"SCALAR",1,0,&mut b,&c)?;
        let midpoint=(f64::from(f32_at(keys,0))+f64::from(f32_at(keys,1)))*0.5;
        let actual=0.5+0.1*libm::sin(std::f64::consts::PI/8.);
        assert!((actual-midpoint).abs()<number(&proof["reopenedFullIntervalAbsoluteNativeFactorErrorBound"])?);
        assert_eq!(mesh["timeline"]["materialChannels"]["channels"][0]["interpolation"],"harmonic-periodic");
        Ok(())
    }

    #[test]
    fn mechanically_verified_glb_keeps_actual_independent_roughness_keys_and_tangents()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let mut mesh=json!({"joints":[{"id":"wheel","translation":[0.,0.,0.],
            "rotationAxisLift":{"schema":"asterion.native-joint-axis-lift/1","axis":2,"maximumAbsRadians":7.}}],
            "matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "components":[{"id":"surface","material":0,"vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}],
            "materials":[{"id":"paint","base_color":[1.,1.,1.,1.],"metallic":0.,"roughness":0.75}],
            "inverse_bind_matrices":[[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]],
            "timeline":{"channels":[],"cloth":[],"times":[a,z],"duration":z,
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
                    {"component":"surface","material":0,"property":"roughness-factor","interpolation":"smooth-c1","values":[[0.75],[0.25]]}]},
                "coordinatePath":{
                    "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                    "states":[{"coordinates":[1.5],"velocity":[2.5]},{"coordinates":[4.],"velocity":[2.5]}],
                    "bindings":[{"kind":"joint","id":"wheel","path":"rotation-axis-lift","axis":2,"frame":"local","unit":"rad","maximumAbsRadians":7.}],
                    "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]}}});
        let (actual,witness)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(witness["materialFactorCurveObservation"]["actualChannels"],1);
        assert_eq!(witness["materialFactorCurveObservation"]["decodedFullIntervalAbsoluteFactorErrorBound"],0.0);
        let mut original=mesh.clone();original["timeline"]["materialChannels"]=Value::Null;
        let (core,_)=super::super::glb(&original,&mut b,&c)?;
        let base=parsed(&core)?;
        let base_doc:Value=serde_json::from_slice(&base.json)?;
        let base_bin=base.bin.as_deref().ok_or("fixture core GLB buffer")?;
        let reopened=parsed(&actual)?;
        let mut altered:Value=serde_json::from_slice(&reopened.json)?;
        let binary=reopened.bin.as_deref().ok_or("fixture animated GLB buffer")?;
        let material=rows(&base_doc["animations"][0]["channels"])?.len();
        altered["animations"][0]["channels"][material]["target"]["extensions"][EXT]["pointer"]=
            json!("/materials/0/pbrMetallicRoughness/metallicFactor");
        let escaped=serialize(&altered,binary,&[],&mut b,&c)?;
        assert!(verify(&mesh,&base_doc,base_bin,&escaped,&mut b,&c).is_err());
        let mut corrupted=binary.to_vec();
        let tangent=corrupted.len()-4;
        corrupted[tangent..].copy_from_slice(&0.125f32.to_le_bytes());
        let decoded:Value=serde_json::from_slice(&reopened.json)?;
        let edited=serialize(&decoded,&corrupted,&[],&mut b,&c)?;
        assert!(verify(&mesh,&base_doc,base_bin,&edited,&mut b,&c).is_err());
        let mut shared=mesh["components"][0].clone();shared["id"]=json!("unrelated");
        mesh["components"].as_array_mut().unwrap().push(shared);
        let (shared,witness)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(witness["materialFactorCurveObservation"]["independentlyScopedMaterialCopies"],1);
        let shared=parsed(&shared)?;
        let document:Value=serde_json::from_slice(&shared.json)?;
        assert_eq!(document["meshes"][0]["primitives"][0]["material"],1);
        assert_eq!(document["meshes"][1]["primitives"][0]["material"],0);
        assert_eq!(document["materials"][0],document["materials"][1]);
        mesh["timeline"]["materialChannels"]["channels"]=json!([
            {"component":"surface","material":0,"property":"base-color-linear-rgb",
                "interpolation":"linear","values":[[0.5,0.25,1.],[0.25,1.,0.5]]},
            {"component":"surface","material":0,"property":"emissive-linear-rgb",
                "interpolation":"smooth-c1","values":[[0.,0.25,0.],[0.25,0.,0.5]]}]);
        let (renderable,witness)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(witness["materialFactorCurveObservation"]["actualChannels"],2);
        let reopened=parsed(&renderable)?;
        let document:Value=serde_json::from_slice(&reopened.json)?;
        let last=rows(&document["accessors"])?;
        assert_eq!(last[last.len()-1]["type"],"VEC3");
        assert_eq!(last[last.len()-2]["type"],"VEC4");
        mesh["materials"][0]["gltf"]=json!({"name":"paint","alphaMode":"BLEND"});
        mesh["timeline"]["materialChannels"]["channels"].as_array_mut().unwrap().push(json!({
            "component":"surface","material":0,"property":"blend-opacity","interpolation":"linear","values":[[0.4],[0.8]]}));
        let (_,together)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(together["materialFactorCurveObservation"]["actualChannels"],2);
        mesh["timeline"]["materialChannels"]["channels"][2]["interpolation"]=json!("smooth-c1");
        let (_,mixed)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(mixed["materialFactorCurveObservation"]["actualChannels"],2);
        assert!(number(&mixed["materialFactorCurveObservation"]["decodedFullIntervalAbsoluteFactorErrorBound"])?<1e-6);
        mesh["components"].as_array_mut().unwrap().truncate(1);
        mesh["components"][0]["uv"]=json!([[0.,0.],[1.,0.],[0.,1.]]);
        let encoded=super::super::png(&[220,118,230,255],1,1)?;
        use sha2::{Digest,Sha256};
        let digest=format!("{:x}",Sha256::digest(&encoded));
        mesh["sourceGltf"]=json!({"document":{"textures":[{"source":0}]},"images":[{"index":0,
            "state":"materialized","mime":"image/png","bytes":{"nativeBytes":encoded},"sha256":digest}]});
        mesh["materials"][0]["gltf"]=json!({"normalTexture":{"index":0,"scale":1.},
            "occlusionTexture":{"index":0,"strength":1.}});
        mesh["timeline"]["materialChannels"]["channels"]=json!([
            {"component":"surface","material":0,"property":"normal-map-scale","interpolation":"linear","values":[[-0.75],[0.5]]},
            {"component":"surface","material":0,"property":"occlusion-map-strength","interpolation":"smooth-c1","values":[[0.],[1.]]}]);
        let(standard,proof)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(proof["materialFactorCurveObservation"]["actualChannels"],2);
        let reopened=parsed(&standard)?;
        let doc:Value=serde_json::from_slice(&reopened.json)?;
        let channels=rows(&doc["animations"][0]["channels"])?;
        for expected in ["/materials/0/normalTexture/scale","/materials/0/occlusionTexture/strength"]{
            assert!(channels.iter().any(|row|row["target"]["extensions"][EXT]["pointer"]==expected));
        }
        mesh["materials"][0]["gltf"].as_object_mut().unwrap().remove("normalTexture");
        assert!(super::super::glb(&mesh,&mut b,&c).is_err());
        mesh.as_object_mut().unwrap().remove("sourceGltf");
        mesh["materials"][0].as_object_mut().unwrap().remove("gltf");
        mesh["materials"][0]["normalTexture"]=json!({"shape":[1,1,4],"values":[220,118,230,255],"strength":1.,
            "offset":[0.125,-0.25],"scale":[0.5,2.0],"rotation":0.0,"sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"mirror"}});
        mesh["materials"][0]["occlusionTexture"]=json!({"shape":[1,1,1],"values":[15],"strength":0.25});
        let (inline,inline_proof)=super::super::glb(&mesh,&mut b,&c)?;
        assert_eq!(inline_proof["materialFactorCurveObservation"]["actualChannels"],2);
        let reopened=parsed(&inline)?;
        let doc:Value=serde_json::from_slice(&reopened.json)?;
        let gain=&doc["materials"][0]["normalTexture"];
        assert_eq!(gain["extensions"]["KHR_texture_transform"]["offset"],json!([0.125,-0.25]));
        assert_eq!(gain["extensions"]["KHR_texture_transform"]["scale"],json!([0.5,2.0]));
        let sampler=index(&doc["textures"][index(&gain["index"])?]["sampler"])?;
        assert_eq!(doc["samplers"][sampler]["wrapS"],33071);assert_eq!(doc["samplers"][sampler]["wrapT"],33648);
        assert!(doc["extensionsUsed"].as_array().unwrap().iter().any(|v|v=="KHR_texture_transform"));
        Ok(())
    }
}
