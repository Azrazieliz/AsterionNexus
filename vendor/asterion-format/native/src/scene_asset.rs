//! Revision-pinned glTF operational assets. Parsing never resolves a URI or
//! touches a host path. Original GLB bytes, topology and material authority stay
//! in the package; the native viewport is one explicitly bounded renderer.
use crate::{component::check,component_binary::BinarySpan,executor::Environment,
    persistence::hash,scene::{AccessibleNode,Frame,Hit},session::{string,Session},Result};
use serde_json::{json,Value};
#[path = "scene_spatial_style_projection.rs"]
mod spatial_style_projection;
use std::{cell::Cell,collections::{BTreeMap,BTreeSet,VecDeque},io::Cursor,sync::{Arc,atomic::AtomicBool}};
#[path="scene_gltf_authored_camera.rs"]mod authored_camera;
#[path="scene_gltf_authored_lights.rs"]mod authored_lights;
#[path="scene_gltf_world_guard.rs"]pub(crate) mod original_world_guard;
#[path="scene_dynamic.rs"]mod dynamic;
#[path="scene_component_pose.rs"]pub(crate) mod component_pose;
#[path="scene_native.rs"]mod native;
#[path="scene_directional_shadow.rs"]mod directional_shadow;
#[path="scene_volume_absorption.rs"]mod volume_absorption;
#[path="scene_dielectric_slab.rs"]mod dielectric_slab;
#[path="scene_dielectric_acquisition.rs"]pub(crate) mod dielectric_acquisition;
#[path="scene_scattering_acquisition.rs"]pub(crate) mod scattering_acquisition;
#[path="scene_volume_acquisition.rs"]pub(crate) mod volume_acquisition;
#[path="scene_anisotropic_acquisition.rs"]pub(crate) mod anisotropic_acquisition;
#[path="scene_measured_mirror.rs"]pub(crate) mod measured_mirror;
#[path="scene_thin_optical_acquisition.rs"]pub(crate) mod thin_optical_acquisition;
#[path="scene_lambertian.rs"]mod lambertian;
#[path="scene_geometry_corpus_views.rs"] mod geometry_corpus_views;
pub(crate) use geometry_corpus_views::geometry_corpus_views;
pub(crate) fn sample_portable_pose(times:&[f32],values:&[f32],width:usize,rotation:bool,linear:bool,time:f64)->Result<Vec<f32>>{
    dynamic::sample_portable_pose(times,values,width,rotation,linear,time)
}

pub(crate) fn sample_portable_cubic_weights(times:&[f32],values:&[f32],width:usize,time:f64)->Result<Vec<f32>>{
    dynamic::sample_portable_cubic_weights(times,values,width,time)
}

pub(crate) fn sample_portable_cubic_pose(times:&[f32],values:&[f32],width:usize,rotation:bool,time:f64)->Result<Vec<f32>>{
    dynamic::sample_portable_cubic_pose(times,values,width,rotation,time)
}

pub(crate) fn sample_retained_pointer(path:&str,times:&[f32],values:&[f32],width:usize,cubic:bool,linear:bool,gain:f64,time:f64)->Result<Vec<f32>>{
    portable_material::sample_retained_pointer(path,times,values,width,cubic,linear,gain,time)
}

pub(crate) fn portable_native_texture_parameters(value:&Value)->Result<(Value,Value)>{
    native::Textures::portable_texture_parameters(value)
}

/// Editable owned GLB reads share the native render admission of KHR
/// pointer channels but do not load images, pose models or render pages.
pub(crate) fn reopen_editable_glb_document(raw:&[u8],json_bytes:&[u8],bin:&[u8],selected_scene:Option<&Value>,
    b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<(gltf::Document,Value,Value)>{
    let mut limits=crate::operative::Limits::default();
    limits.memory_bytes=b.max_bytes.saturating_sub(b.live_bytes);limits.work=b.max_work.saturating_sub(b.work);
    let mut syntax=crate::operative::Budget::new(limits,c);
    let measured=crate::operative::transactions::json_extent(json_bytes,&mut syntax);
    b.charge(syntax.work,c)?;let measured=measured?;
    let pointer_candidate=portable_material::might_have_pointers(json_bytes);
    b.reserve(measured.checked_mul(if pointer_candidate{8}else{4}).and_then(|n|n.checked_add(65536))
        .ok_or("E_LIMIT: retained editable GLB typed document, originals and pointer charts")?)?;
    b.charge(u64::try_from(json_bytes.len())?.checked_mul(if pointer_candidate{16}else{8})
        .ok_or("E_LIMIT: editable GLB document readback work")?,c)?;
    let admitted=if pointer_candidate{portable_material::prepare(json_bytes,c)?}else{None};
    let core=admitted.as_ref().map_or(json_bytes,|v|v.core_json.as_slice());
    let typed=read_material_document(core)?;
    let original:Value=serde_json::from_slice(json_bytes)?;
    if typed.buffers().any(|buffer|!matches!(buffer.source(),gltf::buffer::Source::Bin)){
        return Err("E_UNAVAILABLE: explicit external geometry buffer".into());
    }
    validate_buffers(&typed,bin,|work|b.charge(work,c))?;
    let scene=if let Some(index)=selected_scene{
        let index=usize::try_from(index.as_u64().ok_or("E_TYPE: actual editable GLB scene index")?)?;
        Some(typed.scenes().nth(index).ok_or("E_BINDING: explicitly selected editable GLB scene is absent")?)
    }else{typed.default_scene().or_else(||if typed.scenes().len()==1{typed.scenes().next()}else{None})};
    let view=if let Some(active)=scene{
        let scene=active.index();
        let camera=if json_bytes.windows(crate::owned_codec::view_camera_glb::NAME.len())
            .any(|v|v==crate::owned_codec::view_camera_glb::NAME.as_bytes()){
            let estimate=if json_bytes.windows(crate::owned_codec::view_camera_glb::DOLLY_ROOT.len())
                .any(|v|v==crate::owned_codec::view_camera_glb::DOLLY_ROOT.as_bytes()){
                (crate::scene_camera_dolly::MAX_KEYS as u64).checked_mul(1024)
                    .ok_or("E_LIMIT: retained actual editable camera curves")?
            }else{8192};
            b.reserve(estimate)?;b.charge(estimate.div_ceil(4),c)?;
            crate::owned_codec::view_camera_glb::read_scene_camera(&original,raw,scene,c)?
        }else{None};
        let uses_lights=typed.extensions_used().any(|ext|ext=="KHR_lights_punctual");
        if uses_lights{
            let observed=Cell::new(0u64);let remaining=b.max_work.saturating_sub(b.work);
            let checked=authored_lights::validate_light_references(&original,&|cost|{
                check(c)?;
                observed.set(observed.get().checked_add(cost).filter(|n|*n<=remaining)
                    .ok_or("E_RESOURCE_EXHAUSTED: exact original light extension admission")?);Ok(())
            });
            b.charge(observed.get(),c)?;checked?;
        }
        let pointer_tracks=if let Some(admission)=&admitted{portable_material::inspection(admission,&typed,bin,scene,b,c)?}else{Value::Null};
        let signed_lights=uses_lights&&(authored_lights::signed_directional(&original,scene)||
            admitted.as_ref().is_some_and(|v|v.has_direct_light_track));
        let light=if signed_lights{
            let keys=crate::owned_codec::timed_light_glb::declared_key_extent(&original,c)?;
            let estimate=u64::try_from(keys)?.checked_mul(1024).and_then(|n|n.checked_add(65536))
                .ok_or("E_LIMIT: retained actual editable directional light field")?;
            b.reserve(estimate)?;b.charge(estimate.div_ceil(4),c)?;
            crate::owned_codec::direct_light_glb::read_scene_lights(&original,raw,scene,c)?
        }else{None};
        let ordinary=if uses_lights&&!signed_lights{authored_lights::inspect(active,typed.nodes().len(),b,c)?}else{Value::Null};
        if let Some(admitted)=&admitted{
            if admitted.has_production_lens&&camera.as_ref().is_none_or(|v|v["cameraDolly"]["verticalFovDegrees"].is_null())||
                admitted.has_direct_light_track&&light.as_ref().is_none_or(|v|v["portableTimedRadiance"].as_array().is_none_or(Vec::is_empty)){
                return Err("E_BINDING: an actual required optical animation did not reopen from its binary accessors".into());
            }
        }
        if !pointer_tracks.is_null()||camera.is_some()||light.is_some()||!ordinary.is_null(){
            json!({"schema":"asterion.portable-authored-glb-appearance/1","scene":scene,
                "materialPointerClips":pointer_tracks,"productionCamera":camera,"directionalLighting":light,"originalPunctualLights":ordinary,
                "actualStandardAccessorsReopened":true,"originalBinaryPreserved":true})
        }else{Value::Null}
    }else if admitted.is_some(){
        return Err("E_BINDING: select an actual conventional scene before decoding material or optical pointers".into());
    }else{Value::Null};
    Ok((typed,original,view))
}

#[path="scene_material_timeline.rs"]pub(crate) mod material_timeline;
#[path="scene_gltf_material_pointer.rs"]mod portable_material;

type V3=[f32;3];type M4=[[f32;4];4];
fn add(a:V3,b:V3)->V3{[a[0]+b[0],a[1]+b[1],a[2]+b[2]]}
fn sub(a:V3,b:V3)->V3{[a[0]-b[0],a[1]-b[1],a[2]-b[2]]}
fn mul(a:V3,b:f32)->V3{[a[0]*b,a[1]*b,a[2]*b]}
fn dot(a:V3,b:V3)->f32{a[0]*b[0]+a[1]*b[1]+a[2]*b[2]}
fn cross(a:V3,b:V3)->V3{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn norm(a:V3)->V3{let n=a[0].hypot(a[1]).hypot(a[2]);if n>0.&&n.is_finite(){a.map(|v|v/n)}else{[0.,0.,1.]}}
fn matmul(a:M4,b:M4)->M4{std::array::from_fn(|c|std::array::from_fn(|r|(0..4).map(|k|a[k][r]*b[c][k]).sum()))}
fn position(m:M4,p:V3)->V3{std::array::from_fn(|r|m[0][r]*p[0]+m[1][r]*p[1]+m[2][r]*p[2]+m[3][r])}
fn direction(m:M4,p:V3)->V3{std::array::from_fn(|r|m[0][r]*p[0]+m[1][r]*p[1]+m[2][r]*p[2])}
fn affine_orientation(m:M4)->f32{dot([m[0][0],m[0][1],m[0][2]],
    cross([m[1][0],m[1][1],m[1][2]],[m[2][0],m[2][1],m[2][2]]))}
fn normal_matrix(m:M4)->Result<[V3;3]>{
    let a=[m[0][0],m[0][1],m[0][2]];let b=[m[1][0],m[1][1],m[1][2]];let c=[m[2][0],m[2][1],m[2][2]];
    let det=dot(a,cross(b,c));
    if !det.is_finite()||det.abs()<1e-20{return Err("E_MATERIALIZATION: singular node transform".into());}
    Ok([mul(cross(b,c),1./det),mul(cross(c,a),1./det),mul(cross(a,b),1./det)])
}
fn transformed_normal(m:[V3;3],n:V3)->V3{norm(add(add(mul(m[0],n[0]),mul(m[1],n[1])),mul(m[2],n[2])))}
const IDENTITY:M4=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];

#[derive(Clone,Debug)]
pub struct RenderBudget{pub resource_bytes:usize,pub decoded_bytes:usize,pub vertices:usize,pub triangles:usize,pub texture_pixels:usize,pub fragment_work:u64,pub nodes:usize}
impl Default for RenderBudget{fn default()->Self{Self{resource_bytes:128<<20,decoded_bytes:256<<20,vertices:1_000_000,triangles:2_000_000,texture_pixels:33_554_432,fragment_work:100_000_000,nodes:16_384}}}
impl RenderBudget{
    pub fn from_value(v:Option<&Value>)->Result<Self>{let mut b=Self::default();if let Some(v)=v{
        for(k,v)in v.as_object().ok_or("E_TYPE: scene budget")?{let n=v.as_u64().ok_or("E_TYPE: scene budget value")?;
            match k.as_str(){
                "resourceBytes" if (1..=512<<20).contains(&n)=>b.resource_bytes=n as usize,
                "decodedBytes" if (1..=1<<30).contains(&n)=>b.decoded_bytes=n as usize,
                "vertices" if (1..=8_000_000).contains(&n)=>b.vertices=n as usize,
                "triangles" if (1..=16_000_000).contains(&n)=>b.triangles=n as usize,
                "texturePixels" if (1..=67_108_864).contains(&n)=>b.texture_pixels=n as usize,
                "fragmentWork" if (1..=1_000_000_000).contains(&n)=>b.fragment_work=n,
                "nodes" if (1..=65_536).contains(&n)=>b.nodes=n as usize,
                _=>return Err("E_LIMIT: unknown or excessive scene budget".into()),
            }
        }}Ok(b)}
    pub fn describe(&self)->Value{json!({"resourceBytes":self.resource_bytes,"decodedBytes":self.decoded_bytes,"vertices":self.vertices,"triangles":self.triangles,
        "texturePixels":self.texture_pixels,"fragmentWork":self.fragment_work,"nodes":self.nodes})}
}

#[derive(Default)]
pub struct AssetCache{entries:VecDeque<(String,Arc<Asset>)>,frame:Option<(String,Arc<Rendered>)>}
#[derive(Clone)]
struct Geometry{positions:Vec<V3>,normals:Option<Vec<V3>>,tangents:Option<Vec<[f32;4]>>,uvs:BTreeMap<u32,Vec<[f32;2]>>,
    colors:Option<Vec<[f32;4]>>,triangles:Vec<[u32;3]>,attributes:Vec<String>,observed_face_roles:Option<Arc<Vec<String>>>,deformation:dynamic::Deformation}
#[derive(Clone)]
struct Instance{node:usize,node_name:String,mesh:usize,primitive:usize,material:usize,face_materials:Option<Vec<usize>>,geometry:Arc<Geometry>,world:M4,normal:[V3;3]}
impl Instance{
    fn face_material(&self,face:usize)->usize{self.face_materials.as_ref().map_or(self.material,|rows|rows[face])}
    fn observed_role(&self,face:usize)->Option<Value>{
        let role=self.geometry.observed_face_roles.as_ref()?.get(face)?;
        let state=match role.as_str(){"stereo-region-unobserved"=>"unknown","stereo-region-conflicted"=>"conflicted",_=>"observed-source-correspondence"};
        Some(json!({"state":state,"label":if state=="observed-source-correspondence"{Some(role)}else{None},
            "triangle":face,"taxonomyAuthority":false}))
    }
}
#[derive(Clone)]
struct Level{width:u32,height:u32,rgba:Arc<Vec<u8>>}
#[derive(Clone)]
struct TextureImage{linear:Vec<Level>,srgb:Vec<Level>}
#[derive(Clone)]
struct Texture{image:usize,texcoord:u32,wrap_s:gltf::texture::WrappingMode,wrap_t:gltf::texture::WrappingMode,
    mag:gltf::texture::MagFilter,min:gltf::texture::MinFilter,transform:[[f32;3];2]}
#[derive(Clone,Copy)]
struct RoughAxes{world:V3,alpha:[f32;2]}
#[derive(Clone)]
struct Specular{strength:f32,color:V3,strength_map:Option<Texture>,color_map:Option<Texture>}
impl Specular{
    fn checked(strength:f32,color:V3,strength_map:Option<Texture>,color_map:Option<Texture>)->Result<Self>{
        if !strength.is_finite()||!(0.0..=1.0).contains(&strength)||color.iter().any(|v|!v.is_finite()||*v<0.){
            return Err("E_RANGE: nonnegative standard dielectric specular color and normalized weight".into());
        }
        Ok(Self{strength,color,strength_map,color_map})
    }
}
const CLEARCOAT:&str="KHR_materials_clearcoat";
#[derive(Clone)]
struct Clearcoat{weight:f32,roughness:f32,weight_map:Option<Texture>,roughness_map:Option<Texture>,normal:Option<(Texture,f32)>}
impl Clearcoat{
    fn read(v:&Value,mut texture:impl FnMut(&Value)->Result<Texture>)->Result<Self>{
        if !v.is_object(){return Err("E_TYPE: actual standard clearcoat layer".into());}
        let factor=|key:&str|->Result<f32>{
            v.get(key).map(|x|x.as_f64().filter(|n|(0. ..=1.).contains(n)).map(|n|n as f32)
                .ok_or_else(||"E_RANGE: normalized standard clearcoat factor".into())).unwrap_or(Ok(0.))
        };
        let weight=factor("clearcoatFactor")?;let roughness=factor("clearcoatRoughnessFactor")?;
        let weight_map=v.get("clearcoatTexture").map(&mut texture).transpose()?;
        let roughness_map=v.get("clearcoatRoughnessTexture").map(&mut texture).transpose()?;
        let normal=v.get("clearcoatNormalTexture").map(|x|->Result<_>{
            let scale=x.get("strength").or_else(||x.get("scale").filter(|v|x.get("index").is_some()||v.is_number()))
                .map(|v|v.as_f64().filter(|n|n.is_finite()&&n.abs()<=f64::from(f32::MAX))
                .ok_or("E_RANGE: actual standard clearcoat normal scale")).transpose()?.unwrap_or(1.)as f32;
            Ok((texture(x)?,scale))
        }).transpose()?;
        Ok(Self{weight,roughness,weight_map,roughness_map,normal})
    }
}
#[derive(Clone)]
struct Material{base:[f32;4],metallic:f32,roughness:f32,dielectric_ior:f32,dielectric_f0:f32,emissive:V3,double_sided:bool,mask:Option<f32>,unlit:bool,blend:bool,
    base_texture:Option<Texture>,metal_texture:Option<Texture>,normal_texture:Option<(Texture,f32)>,
    occlusion_texture:Option<(Texture,f32)>,emissive_texture:Option<Texture>,specular:Option<Specular>,clearcoat:Option<Clearcoat>,ray_transmission:Option<V3>,dielectric_slab:Option<dielectric_slab::Law>,diffuse_reflectance:Option<lambertian::Law>,mirror_reflectance:Option<V3>,rough_conductor:Option<V3>,rough_axes:Option<RoughAxes>,volume_absorption:Option<volume_absorption::Law>,volume_density:f32}
impl Material{
    fn active_maps(&self)->impl Iterator<Item=&Texture>{
        [&self.base_texture,&self.metal_texture,&self.emissive_texture].into_iter().flatten()
            .chain(self.normal_texture.as_ref().map(|(texture,_)|texture))
            .chain(self.occlusion_texture.as_ref().map(|(texture,_)|texture))
            .chain(self.specular.iter().flat_map(|spec|[spec.strength_map.as_ref(),spec.color_map.as_ref()].into_iter().flatten()))
            .chain(self.clearcoat.iter().flat_map(|coat|
                [coat.weight_map.as_ref(),coat.roughness_map.as_ref(),coat.normal.as_ref().map(|(t,_)|t)].into_iter().flatten()))
    }
}
#[derive(Clone)]
struct Asset{description:Value,instances:Vec<Instance>,materials:Vec<Material>,images:Vec<TextureImage>,bounds:[V3;2],bindings:Value,rig:Option<Arc<dynamic::Rig>>}

/// Checked conservative retention, based on owned capacities rather than the
/// loader's nominal decoded-byte estimate. Arc allocation/header slack is
/// charged at each retained edge; sharing can only make this an overestimate.
/// The walk allocates no side table and never serializes retained metadata.
struct RetainedScene(u64);
impl RetainedScene{
    fn add(&mut self,bytes:u64)->Result<()>{self.0=self.0.checked_add(bytes).ok_or("E_RESOURCE_EXHAUSTED: retained native scene memory")?;Ok(())}
    fn allocation(&mut self,capacity:usize,width:usize)->Result<()>{if capacity!=0{self.add((capacity as u64).checked_mul(width as u64).and_then(|n|n.checked_add(64)).ok_or("E_RESOURCE_EXHAUSTED: native scene allocation extent")?)?;}Ok(())}
    fn vec<T>(&mut self,values:&Vec<T>)->Result<()>{self.allocation(values.capacity(),std::mem::size_of::<T>())}
    fn text(&mut self,value:&String)->Result<()>{self.allocation(value.capacity(),1)}
    fn value(&mut self,value:&Value)->Result<()>{self.add(crate::native_program::value_bytes(value,u64::MAX,0)?)}
    fn geometry(&mut self,value:&Geometry)->Result<()>{self.add(std::mem::size_of::<Geometry>()as u64+64)?;self.vec(&value.positions)?;
        if let Some(values)=&value.normals{self.vec(values)?;}if let Some(values)=&value.tangents{self.vec(values)?;}if let Some(values)=&value.colors{self.vec(values)?;}
        if !value.uvs.is_empty(){self.add(1024)?;}for values in value.uvs.values(){self.add(256)?;self.vec(values)?;}
        self.vec(&value.triangles)?;self.vec(&value.attributes)?;for text in &value.attributes{self.text(text)?;}
        if let Some(roles)=&value.observed_face_roles{self.add(64)?;self.vec(roles)?;for text in roles.iter(){self.text(text)?;}}
        self.add(value.deformation.resident_bytes()?)?;Ok(())}
    fn asset_clone_shell(&mut self,value:&Asset)->Result<()>{
        self.add(std::mem::size_of::<Asset>()as u64+64)?;self.value(&value.description)?;self.value(&value.bindings)?;
        self.vec(&value.instances)?;for instance in &value.instances{self.text(&instance.node_name)?;if let Some(rows)=&instance.face_materials{self.vec(rows)?;}}
        self.vec(&value.materials)?;
        self.vec(&value.images)?;for image in &value.images{for levels in [&image.linear,&image.srgb]{self.vec(levels)?;}}Ok(())
    }
    fn asset(&mut self,value:&Asset)->Result<()>{
        self.asset_clone_shell(value)?;
        for instance in &value.instances{self.geometry(&instance.geometry)?;}
        for material in &value.materials{if let Some(law)=&material.diffuse_reflectance{self.add(law.retained_bytes())?;}}
        for image in &value.images{for levels in [&image.linear,&image.srgb]{
            for level in levels{self.add(std::mem::size_of::<Vec<u8>>()as u64+64)?;self.vec(&level.rgba)?;}}}
        if let Some(rig)=&value.rig{self.add(64)?;self.add(rig.resident_bytes()?)?;}Ok(())}
    fn view(&mut self,value:&NativeView)->Result<()>{if let Some(selected)=&value.selected{self.text(selected)?;}self.vec(&value.isolation)?;
        self.vec(&value.lighting.directional)?;self.vec(&value.lighting.positional)}
    fn rendered(&mut self,value:&Rendered)->Result<()>{self.vec(&value.rgba)?;self.vec(&value.depth)?;self.vec(&value.ids)?;self.vec(&value.front_opacity)?;self.vec(&value.faces)}
}

fn checked_end(offset:usize,stride:usize,count:usize,element:usize,length:usize)->Result<()> {
    let end=if count==0{Some(offset)}else{count.checked_sub(1).and_then(|n|n.checked_mul(stride)).and_then(|n|n.checked_add(element)).and_then(|n|n.checked_add(offset))};
    if stride<element||end.is_none_or(|n|n>length){return Err("E_INTEGRITY: glTF accessor extent".into());}Ok(())
}
fn validate_buffers(doc:&gltf::Document,blob:&[u8],mut charge:impl FnMut(u64)->Result<()>)->Result<()> {
    for buffer in doc.buffers(){
        charge(1)?;
        if !matches!(buffer.source(),gltf::buffer::Source::Bin)||buffer.index()!=0{return Err("E_CAPABILITY: external glTF buffer URI".into());}
        if buffer.length()>blob.len(){return Err("E_INTEGRITY: GLB binary extent".into());}
    }
    for view in doc.views(){
        charge(1)?;
        if view.offset().checked_add(view.length()).is_none_or(|n|n>view.buffer().length()||n>blob.len()){
            return Err("E_INTEGRITY: glTF buffer view".into());
        }
    }
    for a in doc.accessors(){
        charge(1)?;
        if let Some(view)=a.view(){checked_end(a.offset(),view.stride().unwrap_or(a.size()),a.count(),a.size(),view.length())?;}
        if let Some(sparse)=a.sparse(){
            if sparse.count()>a.count(){return Err("E_INTEGRITY: sparse accessor count".into());}
            let indices=sparse.indices();let bytes=match indices.index_type(){gltf::accessor::sparse::IndexType::U8=>1,gltf::accessor::sparse::IndexType::U16=>2,gltf::accessor::sparse::IndexType::U32=>4};
            checked_end(indices.offset(),bytes,sparse.count(),bytes,indices.view().length())?;
            checked_end(sparse.values().offset(),a.size(),sparse.count(),a.size(),sparse.values().view().length())?;
            let start=indices.view().offset()+indices.offset();let mut prior=None;
            for (row,b) in blob[start..start+sparse.count()*bytes].chunks_exact(bytes).enumerate(){
                // Sparse bounds syntax is tiny even when the binary index
                // roster is huge or the same view is checked per accessor.
                if row%1024==0{charge(u64::try_from((sparse.count()-row).min(1024)*bytes)?)?;}
                let i=match bytes{1=>b[0]as u32,2=>u16::from_le_bytes(b.try_into()?)as u32,_=>u32::from_le_bytes(b.try_into()?)};
                if i as usize>=a.count()||prior.is_some_and(|p|i<=p){return Err("E_INTEGRITY: sparse accessor indices".into());}prior=Some(i);
            }
        }
    }Ok(())
}
fn srgb_decode(v:f32)->f32{if v<=0.04045{v/12.92}else{((v+0.055)/1.055).powf(2.4)}}
fn srgb_encode(v:f32)->f32{let v=v.max(0.);if v<=0.0031308{12.92*v}else{1.055*v.powf(1./2.4)-0.055}}
fn mipmaps(base:Level,srgb:bool,c:&AtomicBool)->Result<Vec<Level>>{
    let mut result=vec![base];
    while result.last().is_some_and(|l|l.width>1||l.height>1){
        let last=result.last().unwrap();let w=(last.width/2).max(1);let h=(last.height/2).max(1);let mut rgba=vec![0;(w*h*4)as usize];
        for y in 0..h{if y%32==0{check(c)?;}for x in 0..w{for channel in 0..4{
            let mut value=0.;let mut count=0.;
            // Area coverage includes the odd trailing row/column.
            let x0=x*last.width/w;let x1=(x+1)*last.width/w;
            let y0=y*last.height/h;let y1=(y+1)*last.height/h;
            for yy in y0..y1{for xx in x0..x1{let v=last.rgba[((yy*last.width+xx)*4+channel)as usize]as f32/255.;
                value+=if srgb&&channel<3{srgb_decode(v)}else{v};count+=1.;}}
            value/=count;if srgb&&channel<3{value=srgb_encode(value);}
            rgba[((y*w+x)*4+channel)as usize]=(value.clamp(0.,1.)*255.).round()as u8;
        }}}
        result.push(Level{width:w,height:h,rgba:Arc::new(rgba)});
    }Ok(result)
}
fn load_images(doc:&gltf::Document,blob:&[u8],budget:&RenderBudget,c:&AtomicBool,observed:&Cell<u64>)->Result<(Vec<TextureImage>,usize,u64)>{
    let mut out=vec![];let mut total=0usize;let mut decoded_bytes=0usize;let mut work=0u64;
    let mut charge=|amount:u64|->Result<()>{
        let next=work.checked_add(amount).filter(|n|*n<=budget.fragment_work).ok_or("E_RESOURCE_EXHAUSTED: GLB image decode and mip work")?;
        observed.set(observed.get().checked_add(amount).ok_or("E_LIMIT: GLB observed image work")?);
        work=next;Ok(())
    };
    for image in doc.images(){
        check(c)?;let (view,mime)=match image.source(){gltf::image::Source::View{view,mime_type}=>(view,mime_type),_=>return Err("E_CAPABILITY: external glTF image URI".into())};
        let format=match mime{"image/png"=>image::ImageFormat::Png,"image/jpeg"=>image::ImageFormat::Jpeg,_=>return Err("E_CAPABILITY: glTF image codec".into())};
        let raw=&blob[view.offset()..view.offset()+view.length()];
        charge((raw.len()as u64).checked_mul(4).ok_or("E_LIMIT: GLB image header work")?)?;
        let (w,h)=image::ImageReader::with_format(Cursor::new(raw),format).into_dimensions()?;
        let pixels=(w as usize).checked_mul(h as usize).filter(|n|*n>0).ok_or("E_LIMIT: texture dimensions")?;
        total=total.checked_add(pixels).filter(|n|*n<=budget.texture_pixels).ok_or("E_LIMIT: decoded texture pixels")?;
        let mut mip_pixels=0usize;let(mut mw,mut mh)=(w,h);
        while mw>1||mh>1{mw=(mw/2).max(1);mh=(mh/2).max(1);mip_pixels=mip_pixels.checked_add(mw as usize*mh as usize).ok_or("E_LIMIT: texture mip extent")?;}
        let output=pixels.checked_mul(4).ok_or("E_LIMIT: decoded texture conversion")?;
        let retained=output.checked_add(mip_pixels.checked_mul(8).ok_or("E_LIMIT: texture mip buffers")?).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: texture retention")?;
        let decode=budget.decoded_bytes.checked_sub(decoded_bytes).and_then(|n|n.checked_sub(output)).and_then(|n|n.checked_sub(65536))
            .filter(|n|pixels.checked_mul(8).is_some_and(|minimum|*n>=minimum)).ok_or("E_RESOURCE_EXHAUSTED: GLB decoder, prior textures and RGBA conversion")?;
        let next=decoded_bytes.checked_add(retained).filter(|n|*n<=budget.decoded_bytes).ok_or("E_LIMIT: decoded asset bytes")?;
        let mut reader=image::ImageReader::with_format(Cursor::new(raw),format);let mut limits=image::Limits::default();
        limits.max_alloc=Some(decode as u64);reader.limits(limits);
        check(c)?;charge((pixels as u64).checked_mul(256).ok_or("E_LIMIT: GLB image decode work")?)?;
        let rgba=reader.decode()?.into_rgba8();
        if rgba.width()!=w||rgba.height()!=h{return Err("E_INTEGRITY: decoded texture dimensions".into());}
        check(c)?;charge((mip_pixels as u64).checked_mul(128).ok_or("E_LIMIT: GLB image mip work")?)?;
        let base=Level{width:w,height:h,rgba:Arc::new(rgba.into_raw())};
        out.push(TextureImage{linear:mipmaps(base.clone(),false,c)?,srgb:mipmaps(base,true,c)?});decoded_bytes=next;
    }Ok((out,decoded_bytes,work))
}
fn supported_extensions(values:Option<&serde_json::Map<String,Value>>,allowed:&[&str])->Result<()>{
    for key in values.into_iter().flat_map(|values|values.keys()){if !allowed.contains(&key.as_str()){return Err(format!("E_CAPABILITY: glTF extension {key}").into());}}Ok(())
}
fn texture(texture:gltf::Texture,texcoord:u32)->Result<Texture>{
    supported_extensions(texture.extensions(),&[])?;
    let sampler=texture.sampler();Ok(Texture{image:texture.source().index(),texcoord,wrap_s:sampler.wrap_s(),wrap_t:sampler.wrap_t(),
        mag:sampler.mag_filter().unwrap_or(gltf::texture::MagFilter::Linear),
        min:sampler.min_filter().unwrap_or(gltf::texture::MinFilter::LinearMipmapLinear),transform:[[1.,0.,0.],[0.,1.,0.]]})
}
fn transformed_texture(mut texture:Texture,offset:[f32;2],scale:[f32;2],rotation:f32,texcoord:Option<u32>)->Result<Texture>{
    if offset.iter().chain(scale.iter()).any(|n|!n.is_finite())||!rotation.is_finite(){return Err("E_RANGE: glTF texture transform".into());}
    let(cos,sin)=(rotation.cos(),rotation.sin());texture.transform=[[cos*scale[0],-sin*scale[1],offset[0]],[sin*scale[0],cos*scale[1],offset[1]]];
    if let Some(set)=texcoord{texture.texcoord=set;}Ok(texture)
}
fn texture_info(info:gltf::texture::Info)->Result<Texture>{
    supported_extensions(info.extensions(),&["KHR_texture_transform"])?;
    let texture=texture(info.texture(),info.tex_coord())?;
    if let Some(transform)=info.texture_transform(){transformed_texture(texture,transform.offset(),transform.scale(),transform.rotation(),transform.tex_coord())}else{Ok(texture)}
}
fn texture_extension(texture:Texture,value:Option<&Value>)->Result<Texture>{
    let Some(value)=value else{return Ok(texture)};if !value.is_object(){return Err("E_TYPE: glTF texture-transform object".into());}
    let offset=value.get("offset").map(|v|serde_json::from_value::<[f32;2]>(v.clone())).transpose()?.unwrap_or([0.;2]);
    let scale=value.get("scale").map(|v|serde_json::from_value::<[f32;2]>(v.clone())).transpose()?.unwrap_or([1.;2]);
    let rotation=value.get("rotation").map(|v|v.as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).map(|n|n as f32).ok_or("E_TYPE: finite glTF texture angle")).transpose()?.unwrap_or(0.);
    let texcoord=value.get("texCoord").map(|v|->Result<u32>{Ok(u32::try_from(v.as_u64().ok_or("E_TYPE: glTF texture coordinate index")?)?)}).transpose()?;
    transformed_texture(texture,offset,scale,rotation,texcoord)
}
/// Khronos: https://github.com/KhronosGroup/glTF/tree/main/extensions/2.0/Khronos/KHR_materials_ior
/// Zero denotes the
/// specified fixed-Fresnel legacy interoperability mode, never a medium
/// with an estimated refractive index. No transmission model is implied.
pub(crate) fn ordinary_ior(value:&Value)->Result<f32>{
    let ior=value.as_f64().filter(|x|x.is_finite()&&(*x==0.||*x>=1.)&&*x<=f64::from(f32::MAX))
        .ok_or("E_RANGE: conventional dielectric IOR is either static legacy zero or finite >= 1")?;
    Ok(ior as f32)
}
fn dielectric_fresnel(ior:f32)->Result<f32>{
    if ior==0.{return Ok(1.);}
    if !ior.is_finite()||ior<1.{return Err("E_RANGE: actual conventional dielectric index".into());}
    let ior=f64::from(ior);
    Ok(((ior-1.)/(ior+1.)).powi(2) as f32)
}
pub(crate) fn read_material_document(core:&[u8])->Result<gltf::Document>{
    let mut root:gltf::json::Root=serde_json::from_slice(core)?;
    if root.extensions_required.iter().any(|name|name==CLEARCOAT)&&!root.extensions_used.iter().any(|name|name==CLEARCOAT){
        return Err("E_TYPE: exact clearcoat requirement must also be declared used".into());
    }
    // gltf 1.4 can deserialize specular but its required-extension
    // validator rejects it. Asterion owns the implementation; retain the
    // original document unchanged and independently admit the typed layer.
    const SPECULAR:&str="KHR_materials_specular";
    let required_specular=root.extensions_required.iter().any(|name|name==SPECULAR);
    if required_specular{
        if !root.extensions_used.iter().any(|name|name==SPECULAR){
            return Err("E_TYPE: required specular must also be declared used".into());
        }
        // Check the actual original texture indices before typed access,
        // which may assume references have already been validated.
        let original:Value=serde_json::from_slice(core)?;
        let mut layers=0usize;
        for row in original["materials"].as_array().into_iter().flatten(){
            if let Some(layer)=row.pointer("/extensions/KHR_materials_specular"){
                if !layer.is_object(){return Err("E_TYPE: actual required specular layer".into());}
                layers=layers.checked_add(1).ok_or("E_LIMIT: specular layers")?;
                for name in ["specularTexture","specularColorTexture"]{
                    if let Some(map)=layer.get(name){
                        let index=usize::try_from(map["index"].as_u64().ok_or("E_BINDING: required specular texture index")?)?;
                        if index>=root.textures.len(){return Err("E_BINDING: required specular texture is absent".into());}
                    }
                }
            }
        }
        if layers==0{return Err("E_SCOPE: required specular has no actual material layer".into());}
    }
    // Clearcoat is validated by its native layer reader. Specular below
    // uses the same factor and texture checks as the native renderer.
    // Unknown required extensions remain subject to glTF core validation.
    root.extensions_required.retain(|name|name!=CLEARCOAT&&name!=SPECULAR);
    let doc=gltf::Document::from_json(root)?;
    if required_specular{
        let mut count=0usize;
        for m in doc.materials(){
            if let Some(s)=m.specular(){
                Specular::checked(s.specular_factor(),s.specular_color_factor(),
                    s.specular_texture().map(texture_info).transpose()?,
                    s.specular_color_texture().map(texture_info).transpose()?)?;
                count=count.checked_add(1).ok_or("E_LIMIT: decoded specular layers")?;
            }
        }
        if count==0{return Err("E_SCOPE: no decoded required specular layer".into());}
    }
    Ok(doc)
}
fn coat_map(doc:&gltf::Document,info:&Value)->Result<Texture>{
    if !info.is_object(){return Err("E_TYPE: indexed standard clearcoat texture info".into());}
    let index=usize::try_from(info["index"].as_u64().ok_or("E_BINDING: standard clearcoat texture index")?)?;
    let source=doc.textures().nth(index).ok_or("E_BINDING: actual clearcoat texture is absent")?;
    if info.get("extensions").is_some_and(|v|v.as_object().is_none_or(|v|v.keys().any(|k|k!="KHR_texture_transform"))){
        return Err("E_CAPABILITY: exact clearcoat texture-transform metadata".into());
    }
    let coord=info.get("texCoord").map(|x|->Result<u32>{Ok(u32::try_from(x.as_u64().ok_or("E_TYPE: standard clearcoat texture coordinate set")?)?)})
        .transpose()?.unwrap_or(0);
    texture_extension(texture(source,coord)?,info.pointer("/extensions/KHR_texture_transform"))
}
fn material(m:gltf::Material,doc:&gltf::Document)->Result<Material>{
    supported_extensions(m.extensions(),&["KHR_materials_unlit","KHR_materials_emissive_strength","KHR_materials_ior","KHR_materials_specular",CLEARCOAT])?;
    let dielectric_ior=m.ior().unwrap_or(1.5);
    let dielectric_f0=dielectric_fresnel(dielectric_ior)?;
    let p=m.pbr_metallic_roughness();let strength=m.emissive_strength().unwrap_or(1.);let mut emissive=m.emissive_factor();
    if !strength.is_finite()||strength<0.{return Err("E_RANGE: GLB emissive strength".into());}
    for channel in &mut emissive{*channel*=strength;if !channel.is_finite()||*channel<0.{return Err("E_RANGE: GLB emissive radiance".into());}}
    let base=p.base_color_factor();let metallic=p.metallic_factor();let roughness=p.roughness_factor();
    if base.iter().chain([&metallic,&roughness]).any(|n|!n.is_finite()||!(0.0..=1.0).contains(n)){return Err("E_RANGE: GLB material factors".into());}
    let mask=if m.alpha_mode()==gltf::material::AlphaMode::Mask{let cutoff=m.alpha_cutoff().unwrap_or(0.5);if !cutoff.is_finite()||cutoff<0.{return Err("E_RANGE: GLB alpha cutoff".into());}Some(cutoff)}else{None};
    let specular=m.specular().map(|s|Specular::checked(s.specular_factor(),s.specular_color_factor(),
        s.specular_texture().map(texture_info).transpose()?,s.specular_color_texture().map(texture_info).transpose()?)).transpose()?;
    let clearcoat=m.extension_value(CLEARCOAT).map(|v|{
        if m.unlit()||!doc.extensions_used().any(|name|name==CLEARCOAT){
            return Err("E_SCOPE: exact original clearcoat requires an actually declared lit standard layer".into());
        }
        Clearcoat::read(v,|info|coat_map(doc,info))
    }).transpose()?;
    Ok(Material{base,metallic,roughness,dielectric_ior,dielectric_f0,emissive,double_sided:m.double_sided(),mask,unlit:m.unlit(),blend:m.alpha_mode()==gltf::material::AlphaMode::Blend,specular,clearcoat,ray_transmission:None,dielectric_slab:None,diffuse_reflectance:None,mirror_reflectance:None,rough_conductor:None,rough_axes:None,volume_absorption:None,volume_density:1.,
        base_texture:p.base_color_texture().map(texture_info).transpose()?,metal_texture:p.metallic_roughness_texture().map(texture_info).transpose()?,
        normal_texture:m.normal_texture().map(|t|->Result<_>{supported_extensions(t.extensions(),&["KHR_texture_transform"])?;let scale=t.scale();
            if !scale.is_finite(){return Err("E_RANGE: GLB normal scale".into());}Ok((texture_extension(texture(t.texture(),t.tex_coord())?,t.extension_value("KHR_texture_transform"))?,scale))}).transpose()?,
        occlusion_texture:m.occlusion_texture().map(|t|->Result<_>{supported_extensions(t.extensions(),&["KHR_texture_transform"])?;let strength=t.strength();
            if !strength.is_finite()||!(0.0..=1.0).contains(&strength){return Err("E_RANGE: GLB occlusion strength".into());}Ok((texture_extension(texture(t.texture(),t.tex_coord())?,t.extension_value("KHR_texture_transform"))?,strength))}).transpose()?,
        emissive_texture:m.emissive_texture().map(texture_info).transpose()?})
}
fn geometry(p:&gltf::Primitive,blob:&[u8],budget:&RenderBudget,available_bytes:usize,c:&AtomicBool)->Result<Geometry>{
    let count=p.get(&gltf::Semantic::Positions).ok_or("E_MATERIALIZATION: missing positions")?.count();
    if count>budget.vertices||p.indices().is_some_and(|a|a.count()>budget.triangles.saturating_mul(3)){
        return Err("E_LIMIT: geometry accessor budget".into());
    }
    let mut per_vertex=0usize;
    for (semantic,a) in p.attributes(){
        // A sparse accessor may advertise billions of zero-initialized entries
        // in a tiny source. Validate cardinality before any iterator allocates.
        if a.count()!=count{return Err("E_INTEGRITY: vertex attribute count".into());}
        per_vertex+=match semantic{gltf::Semantic::Positions|gltf::Semantic::Normals=>12,
            gltf::Semantic::Tangents|gltf::Semantic::Colors(0)=>16,gltf::Semantic::TexCoords(_)=>8,_=>0};
    }
    let index_count=p.indices().map_or(count,|a|a.count());
    let expanded=match p.mode(){gltf::mesh::Mode::Triangles=>index_count/3,_=>index_count.saturating_sub(2)};
    if expanded>budget.triangles||count.checked_mul(per_vertex).and_then(|n|n.checked_add(index_count*4)).and_then(|n|n.checked_add(expanded*12)).is_none_or(|n|n>available_bytes){
        return Err("E_LIMIT: decoded geometry bytes".into());
    }
    check(c)?;let reader=p.reader(|buffer|if buffer.index()==0{Some(blob)}else{None});
    let positions=reader.read_positions().ok_or("E_MATERIALIZATION: missing positions")?.collect::<Vec<_>>();
    if positions.len()>budget.vertices||positions.iter().flatten().any(|n|!n.is_finite()){return Err("E_LIMIT or E_TYPE: vertex positions".into());}
    let normals=reader.read_normals().map(|i|i.collect::<Vec<_>>());let tangents=reader.read_tangents().map(|i|i.collect::<Vec<_>>());
    let colors=reader.read_colors(0).map(|i|i.into_rgba_f32().collect::<Vec<_>>());let mut uvs=BTreeMap::new();let mut attributes=vec![];
    for (semantic,_) in p.attributes(){attributes.push(format!("{semantic:?}"));if let gltf::Semantic::TexCoords(set)=semantic{
        let uv=reader.read_tex_coords(set).ok_or("E_INTEGRITY: texture coordinates")?.into_f32().collect::<Vec<_>>();uvs.insert(set,uv);
    }}
    for (length,finite) in normals.iter().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite())))
        .chain(tangents.iter().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite()))))
        .chain(colors.iter().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite()))))
        .chain(uvs.values().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite())))){
        if length!=positions.len()||!finite{return Err("E_INTEGRITY: vertex attribute extent or value".into());}
    }
    let indices=reader.read_indices().map(|i|i.into_u32().collect::<Vec<_>>()).unwrap_or_else(||(0..positions.len()as u32).collect());
    if indices.iter().any(|i|*i as usize>=positions.len()){return Err("E_INTEGRITY: triangle index".into());}
    let triangles=match p.mode(){
        gltf::mesh::Mode::Triangles=>{if indices.len()%3!=0{return Err("E_INTEGRITY: triangle sequence".into());}indices.chunks_exact(3).map(|v|[v[0],v[1],v[2]]).collect::<Vec<_>>()},
        gltf::mesh::Mode::TriangleStrip=>indices.windows(3).enumerate().map(|(i,v)|if i%2==0{[v[0],v[1],v[2]]}else{[v[1],v[0],v[2]]}).collect(),
        gltf::mesh::Mode::TriangleFan=>indices.get(1..).unwrap_or(&[]).windows(2).map(|v|[indices[0],v[0],v[1]]).collect(),
        _=>return Err("E_CAPABILITY: non-surface glTF primitive".into()),
    };
    if triangles.len()>budget.triangles{return Err("E_LIMIT: triangle budget".into());}
    let deformation=dynamic::deformation(p,blob,count,available_bytes,c)?;
    Ok(Geometry{positions,normals,tangents,uvs,colors,triangles,attributes,observed_face_roles:None,deformation})
}

impl Asset{
    fn load(env:&Environment,address:&str,budget:&RenderBudget,c:&AtomicBool)->Result<Self>{
        check(c)?;let object=env.resolve(env.root_id(),address)?;
        if object["type"]!="asset:gltf"{return Err("E_TYPE: glTF asset descriptor".into());}
        if object["value"]["version"]!=1{return Err("E_COMPATIBILITY: glTF descriptor version".into());}
        let owner=address.split_once('/').ok_or("E_SCOPE")?.0;let (_,revision,_)=env.snapshot(owner)?;let value=&object["value"];
        let source=BinarySpan::open(env,owner,string(value,"binary")?)?;
        if source.interface!="model/gltf-binary/2"{return Err("E_TYPE: GLB semantic interface".into());}
        if source.byte_length>budget.resource_bytes as u64{return Err("E_LIMIT: GLB resource budget; original remains streamable".into());}
        let mut raw=Vec::with_capacity(source.byte_length as usize);source.range(0,source.byte_length,&mut raw,c)?;
        if hash(&raw)!=source.sha256{return Err("E_INTEGRITY: GLB span digest".into());}
        // Resolve legacy authority at its original boundary, then share the
        // native GLB parser/rasterizer with the neutral Checkpoint 19 route.
        let mut descriptor=value.clone();let mut resolved=vec![];
        if let Some(items)=value.get("semanticBindings"){
            for binding in items.as_array().filter(|a|a.len()<=65_536).ok_or("E_LIMIT: scene semantic bindings")?{
                let target=string(binding,"target")?;let authority=env.resolve(owner,target)?;
                let(package,id)=target.split_once('/').ok_or("E_SCOPE")?;let(_,pin,manifest)=env.snapshot(package)?;
                let mut binding=binding.clone();binding["revision"]=json!(pin);binding["objectHash"]=manifest["objects"][id].clone();
                binding["type"]=authority["type"].clone();binding["authority"]=authority["authority"].clone();resolved.push(binding);
            }
        }
        descriptor["semanticBindings"]=json!(resolved);
        Self::from_glb(&raw,&descriptor,json!({"address":address,"revision":revision,
            "objectHash":hash(crate::canonical(&object)?.as_bytes()),"binary":source.describe()}),budget,c,false,false,&Cell::new(0))
    }
    fn from_glb(raw:&[u8],value:&Value,origin:Value,budget:&RenderBudget,c:&AtomicBool,native_dynamic:bool,
        geometry_witness:bool,observed:&Cell<u64>)->Result<Self>{
        check(c)?;
        if raw.len()>budget.resource_bytes{return Err("E_LIMIT: GLB source bytes".into());}
        if raw.len()<20||&raw[..4]!=b"glTF"||u32::from_le_bytes(raw[4..8].try_into()?)!=2||u32::from_le_bytes(raw[8..12].try_into()?)as usize!=raw.len(){
            return Err("E_ENCODING: exact GLB 2 envelope required".into());
        }
        // Keep exact embedded data borrowed from the already admitted raw
        // container, so typed metadata, decoded geometry and images do not
        // coexist with a second unnecessary owned copy of its BIN chunk.
        let json_length=u32::from_le_bytes(raw[12..16].try_into()?)as usize;
        let json_end=20usize.checked_add(json_length).filter(|n|*n<=raw.len()).ok_or("E_ENCODING: GLB JSON chunk extent")?;
        if &raw[16..20]!=b"JSON"||json_length%4!=0{return Err("E_ENCODING: GLB first JSON chunk".into());}
        let mut inspection=crate::operative::Limits::default();inspection.memory_bytes=budget.decoded_bytes as u64;inspection.work=budget.fragment_work;
        let mut inspection=crate::operative::Budget::new(inspection,c);
        let json_owned=crate::operative::transactions::json_extent(&raw[20..json_end],&mut inspection);
        observed.set(observed.get().checked_add(inspection.work).ok_or("E_LIMIT: GLB observed syntax work")?);
        let json_owned=json_owned?;
        let binding_bytes=crate::native_program::value_bytes(&value["semanticBindings"],budget.decoded_bytes as u64,0)?;
        // Generic measured object slots conservatively cover the typed glTF
        // fields and the simultaneously materialized viewer descriptions.
        let pointer_candidate=portable_material::might_have_pointers(&raw[20..json_end]);
        let marker=b"KHR_lights_punctual";
        let light_candidate=raw[20..json_end].windows(marker.len()).any(|name|name==marker);
        let marker=crate::owned_codec::view_camera_glb::NAME.as_bytes();
        let camera_candidate=raw[20..json_end].windows(marker.len()).any(|name|name==marker);
        let marker=crate::owned_codec::stereo_roles::NAME.as_bytes();
        let stereo_roles_candidate=raw[20..json_end].windows(marker.len()).any(|name|name==marker);
        let marker=b"Asterion authored production camera dolly root";
        let camera_track_candidate=raw[20..json_end].windows(marker.len()).any(|name|name==marker);
        let camera_memory=if camera_track_candidate{u64::try_from(crate::scene_camera_dolly::MAX_KEYS)?.checked_mul(1024)
            .ok_or("E_LIMIT: retained portable camera track proof state")?}else{0};
        let view_scratch=if light_candidate||camera_candidate||stereo_roles_candidate{json_owned.checked_add(32768)
            .and_then(|v|v.checked_add(camera_memory)).ok_or("E_LIMIT: decoded GLB portable view working state")?}else{0};
        let pointer_scratch=if pointer_candidate{
            json_owned.checked_mul(5).and_then(|v|v.checked_add((json_length as u64).checked_mul(4)?))
                .ok_or("E_LIMIT: actual GLB pointer and core parser coexistence")?
        }else{0};
        let retained=json_owned.checked_mul(3)
            .and_then(|n|n.checked_add((json_length as u64).checked_mul(2)?)).and_then(|n|n.checked_add(binding_bytes.checked_mul(2)?))
            .and_then(|n|n.checked_add(65536)).and_then(|n|n.checked_add(pointer_scratch))
            .and_then(|n|n.checked_add(view_scratch)).ok_or("E_LIMIT: GLB document retention")?;
        let inspection_work=inspection.work.checked_mul(if pointer_candidate{8}else{4})
            .and_then(|v|v.checked_add(u64::try_from(json_length).ok()?))
            .and_then(|v|v.checked_add(if camera_candidate{inspection.work}else{0}))
            .and_then(|v|v.checked_add(if camera_track_candidate{(crate::scene_camera_dolly::MAX_KEYS as u64)*192}else{0}))
            .and_then(|v|v.checked_add(if light_candidate||camera_candidate||stereo_roles_candidate{inspection.work}else{0})).ok_or("E_LIMIT: GLB syntax, typed parsing and validation work")?;
        let mut admitted=budget.clone();admitted.decoded_bytes=usize::try_from((budget.decoded_bytes as u64).checked_sub(retained).ok_or("E_RESOURCE_EXHAUSTED: GLB document, binary and description memory")?)?;
        admitted.fragment_work=admitted.fragment_work.checked_sub(inspection_work).ok_or("E_RESOURCE_EXHAUSTED: GLB document inspection work")?;
        let budget=&admitted;
        check(c)?;observed.set(observed.get().checked_add(inspection_work-inspection.work).ok_or("E_LIMIT: GLB admitted typed parser work")?);
        let pointer=if pointer_candidate{portable_material::prepare(&raw[20..json_end],c)?}else{None};
        let split=gltf::binary::Glb::from_slice(raw)?;
        let document=read_material_document(pointer.as_ref().map_or(split.json.as_ref(),|pointer|pointer.core_json.as_slice()))?;
        let doc=&document;
        let stereo_roles_document=if stereo_roles_candidate{Some(serde_json::from_slice::<Value>(&split.json)?)}else{None};
        let blob=split.bin.as_deref().unwrap_or(&[]);
        if doc.nodes().count()>budget.nodes{return Err("E_LIMIT: scene nodes".into());}
        let mut unsupported=vec![];
        let mut buffer_work=0u64;
        if doc.buffers().any(|b|matches!(b.source(),gltf::buffer::Source::Uri(_))){
            unsupported.push(json!({"kind":"external-buffer","reason":"no ambient URI resolution"}));
        }else{
            validate_buffers(doc,blob,|work|{
                check(c)?;
                buffer_work=buffer_work.checked_add(work).filter(|n|*n<=budget.fragment_work)
                    .ok_or("E_RESOURCE_EXHAUSTED: original GLB buffer and sparse index validation work")?;
                observed.set(observed.get().checked_add(work).ok_or("E_LIMIT: actual GLB buffer validation work")?);
                Ok(())
            })?;
        }
        let mut checked_buffers=budget.clone();
        checked_buffers.fragment_work=checked_buffers.fragment_work.checked_sub(buffer_work)
            .ok_or("E_RESOURCE_EXHAUSTED: native scene after original buffer validation")?;
        let budget=&checked_buffers;
        let punctual=doc.extensions_used().any(|name|name=="KHR_lights_punctual");
        for extension in doc.extensions_used(){if !matches!(extension,"KHR_materials_unlit"|"KHR_texture_transform"|"KHR_materials_emissive_strength"|"KHR_materials_ior"|"KHR_materials_specular"|"KHR_lights_punctual"|CLEARCOAT){
            unsupported.push(json!({"kind":"extension","name":extension}));}}
        if !native_dynamic&&doc.skins().len()>0{unsupported.push(json!({"kind":"skinning","count":doc.skins().len()}));}
        let clip_count=pointer.as_ref().map_or_else(||doc.animations().len(),|v|v.clips.len());
        if !native_dynamic&&clip_count>0{unsupported.push(json!({"kind":"animation","count":clip_count}));}
        for mesh in doc.meshes(){for p in mesh.primitives(){
            if !native_dynamic&&p.morph_targets().len()>0{unsupported.push(json!({"kind":"morph-targets","mesh":mesh.index(),"primitive":p.index()}));}
            if !matches!(p.mode(),gltf::mesh::Mode::Triangles|gltf::mesh::Mode::TriangleStrip|gltf::mesh::Mode::TriangleFan){
                unsupported.push(json!({"kind":"non-surface-primitive","mesh":mesh.index(),"primitive":p.index()}));
            }
            if !native_dynamic&&p.material().alpha_mode()==gltf::material::AlphaMode::Blend{
                unsupported.push(json!({"kind":"alpha-blend","material":p.material().index()}));
            }
        }}
        if !geometry_witness{
            for image in doc.images(){if matches!(image.source(),gltf::image::Source::Uri{..}){unsupported.push(json!({"kind":"external-image","image":image.index()}));}}
        }
        let scene=if let Some(index)=value.get("scene"){
            doc.scenes().nth(index.as_u64().ok_or("E_TYPE: scene index")? as usize).ok_or("E_INDEX: scene")?
        }else if let Some(scene)=doc.default_scene(){scene}
        else if doc.scenes().len()==1{doc.scenes().next().ok_or("E_DEFINITION: scene")?}
        else{return Err("E_DEFINITION: select a scene explicitly when GLB has no default".into());};
        let mut bindings=vec![];
        if let Some(items)=value.get("semanticBindings"){
            for binding in items.as_array().filter(|a|a.len()<=65_536).ok_or("E_LIMIT: scene semantic bindings")?{
                let node=binding["node"].as_u64().ok_or("E_TYPE: semantic node")? as usize;
                let n=doc.nodes().nth(node).ok_or("E_INDEX: semantic node")?;
                if let Some(primitive)=binding.get("primitive").filter(|p|!p.is_null()){
                    let at=primitive.as_u64().ok_or("E_TYPE: semantic primitive")? as usize;
                    if n.mesh().is_none_or(|m|m.primitives().nth(at).is_none()){return Err("E_INDEX: semantic primitive".into());}
                }
                let target=string(binding,"target")?;
                let label=binding.get("label").map(|v|v.as_str().ok_or("E_TYPE: semantic label")).transpose()?.unwrap_or_else(||n.name().unwrap_or("Selected surface"));
                if label.len()>1024{return Err("E_LIMIT: semantic label".into());}
                let mut resolved=binding.clone();resolved["node"]=json!(node);resolved["target"]=json!(target);resolved["label"]=json!(label);
                bindings.push(resolved);
            }
        }
        let mut light_curve_keys=0usize;let light_reference_work=Cell::new(0u64);
        let (portable_lighting,portable_camera)=if punctual||camera_candidate{
            check(c)?;
            let raw_document:Value=serde_json::from_slice(&raw[20..json_end])?;
            if punctual{authored_lights::validate_light_references(&raw_document,&|cost|{
                check(c)?;
                light_reference_work.set(light_reference_work.get().checked_add(cost).filter(|n|*n<=budget.fragment_work)
                    .ok_or("E_RESOURCE_EXHAUSTED: original GLB light incidence admission")?);
                observed.set(observed.get().checked_add(cost).ok_or("E_LIMIT: actual source light parse work")?);Ok(())
            })?;}
            let lights=if punctual&&(authored_lights::signed_directional(&raw_document,scene.index())||
                pointer.as_ref().is_some_and(|v|v.has_direct_light_track)){
                light_curve_keys=crate::owned_codec::timed_light_glb::declared_key_extent(&raw_document,c)?;
                let work=u64::try_from(light_curve_keys)?.checked_mul(256).ok_or("E_LIMIT: direct light decode work")?;
                let memory=light_curve_keys.checked_mul(768).ok_or("E_LIMIT: retained direct light decode memory")?;
                if work.checked_add(light_reference_work.get()).is_none_or(|n|n>budget.fragment_work)||memory>budget.decoded_bytes{
                    return Err("E_RESOURCE_EXHAUSTED: decoded light tracks and scene working state".into());
                }
                observed.set(observed.get().checked_add(work).ok_or("E_LIMIT: actual brightening track decode work")?);
                crate::owned_codec::direct_light_glb::read_scene_lights(&raw_document,raw,scene.index(),c)?
            }else{None};
            let camera=if camera_candidate{crate::owned_codec::view_camera_glb::read_scene_camera(&raw_document,raw,scene.index(),c)?}else{None};
            (lights,camera)
        }else{(None,None)};
        if pointer.as_ref().is_some_and(|p|p.has_production_lens)&&
            portable_camera.as_ref().is_none_or(|v|v["cameraDolly"]["verticalFovDegrees"].is_null()){
            return Err("E_BINDING: active native GLB read cannot ignore its required production lens animation".into());
        }
        if pointer.as_ref().is_some_and(|p|p.has_direct_light_track)&&
            portable_lighting.as_ref().is_none_or(|v|v["portableTimedRadiance"].as_array().is_none_or(Vec::is_empty)){
            return Err("E_BINDING: active native GLB read cannot ignore a required timed directional light".into());
        }
        let mut light_admitted=budget.clone();
        light_admitted.decoded_bytes=budget.decoded_bytes.checked_sub(light_curve_keys.checked_mul(768)
            .ok_or("E_LIMIT: concurrent retained direct curve banks")?).ok_or("E_RESOURCE_EXHAUSTED: native asset and light banks")?;
        light_admitted.fragment_work=budget.fragment_work.checked_sub(u64::try_from(light_curve_keys)?.checked_mul(256)
            .ok_or("E_LIMIT: aggregate native asset direct light work")?).ok_or("E_RESOURCE_EXHAUSTED: native light decode work")?;
        light_admitted.fragment_work=light_admitted.fragment_work.checked_sub(light_reference_work.get())
            .ok_or("E_RESOURCE_EXHAUSTED: source light references and native scene work")?;
        let budget=&light_admitted;
        let mut description=json!({"address":origin["address"],"revision":origin["revision"],"objectHash":origin["objectHash"],
            "portableDirectionalLighting":portable_lighting,"portableProductionCamera":portable_camera,"binary":origin["binary"],"scene":{"index":scene.index(),"name":scene.name()},
            "scenes":doc.scenes().map(|s|json!({"index":s.index(),"name":s.name()})).collect::<Vec<_>>(),
            "nodes":doc.nodes().map(|n|json!({"index":n.index(),"name":n.name(),"mesh":n.mesh().map(|m|m.index()),
                "children":n.children().map(|c|c.index()).collect::<Vec<_>>(),"transform":n.transform().matrix()})).collect::<Vec<_>>(),
            "materials":serde_json::to_value(doc.as_json())?["materials"],"unsupported":unsupported,
            "renderSupported":unsupported.is_empty(),"semanticBindings":bindings,"budget":budget.describe(),
            "renderer":"native-gltf-static/1","lighting":"viewer GGX direct lights and ambient approximation; no baked image-based lighting or shadows",
            "preservation":"original GLB retained exactly; no conversion overwrites source",
            "quality":"rendering competency is separate from specialist intelligence and owner acceptance"});
        description["binary"]["wholeSpanDigestVerified"]=json!(true);
        description["preparationWork"]=json!(inspection_work);
        if !unsupported.is_empty(){return Ok(Self{description,instances:vec![],materials:vec![],images:vec![],bounds:[[0.;3];2],bindings:json!(bindings),rig:None});}
        let default_material=doc.materials().len();
        let material_count=default_material.checked_add(1).ok_or("E_LIMIT: complete original material catalog count")?;
        let material_bytes=material_count.checked_mul(std::mem::size_of::<Material>()).and_then(|n|n.checked_add(64))
            .ok_or("E_LIMIT: complete retained original material catalog bytes")?;
        let material_work=u64::try_from(material_count)?.checked_mul(512)
            .ok_or("E_LIMIT: complete original material catalog work")?;
        let mut image_budget=budget.clone();
        image_budget.decoded_bytes=image_budget.decoded_bytes.checked_sub(material_bytes).ok_or("E_LIMIT: retained original material catalog memory")?;
        image_budget.fragment_work=image_budget.fragment_work.checked_sub(material_work).ok_or("E_LIMIT: retained original material catalog work")?;
        let (images,image_bytes,image_work)=if geometry_witness{
            description["geometryWitnessOnly"]=json!(true);
            (Vec::new(),0,0)
        }else{load_images(doc,blob,&image_budget,c,observed)?};
        let mut materials=Vec::new();materials.try_reserve_exact(material_count)?;
        for source in doc.materials(){
            check(c)?;observed.set(observed.get().checked_add(512).ok_or("E_LIMIT: observed original material work")?);
            materials.push(material(source,doc)?);
        }
        observed.set(observed.get().checked_add(512).ok_or("E_LIMIT: observed default material work")?);
        materials.push(Material{base:[1.;4],metallic:1.,roughness:1.,dielectric_ior:1.5,dielectric_f0:0.04,emissive:[0.;3],double_sided:false,mask:None,unlit:false,blend:false,
            base_texture:None,metal_texture:None,normal_texture:None,occlusion_texture:None,emissive_texture:None,specular:None,clearcoat:None,ray_transmission:None,dielectric_slab:None,diffuse_reflectance:None,mirror_reflectance:None,rough_conductor:None,rough_axes:None,volume_absorption:None,volume_density:1.});
        let mut cache=BTreeMap::new();let mut instances=vec![];let mut nodes=BTreeSet::new();let mut camera_nodes=Vec::new();let mut light_nodes=Vec::new();
        let mut stack=scene.nodes().map(|n|(n,IDENTITY,0usize)).collect::<Vec<_>>();let mut total_vertices=0usize;let mut total_triangles=0usize;let mut geometry_work=material_work;
        let mut bounds=[[f32::INFINITY;3],[f32::NEG_INFINITY;3]];let mut geometry_bytes=material_bytes;
        while let Some((node,parent,depth))=stack.pop(){
            check(c)?;
            if depth>256||!nodes.insert(node.index()){return Err("E_INTEGRITY: cyclic or multiply-parented scene node".into());}
            let world=matmul(parent,node.transform().matrix());
            if world.iter().flatten().any(|n|!n.is_finite()){return Err("E_TYPE: nonfinite node transform".into());}
            for child in node.children(){stack.push((child,world,depth+1));}
            if let Some(camera)=node.camera(){
                geometry_bytes=geometry_bytes.checked_add(4096+node.name().or_else(||camera.name()).map_or(0,str::len))
                    .filter(|n|*n<=budget.decoded_bytes.saturating_sub(image_bytes)).ok_or("E_LIMIT: retained original camera catalogue")?;
                geometry_work=geometry_work.checked_add(512).filter(|n|n.checked_add(image_work).is_some_and(|sum|sum<=budget.fragment_work))
                    .ok_or("E_LIMIT: actual original optical catalogue work")?;
                observed.set(observed.get().checked_add(512).ok_or("E_LIMIT: observed optical catalogue work")?);
                camera_nodes.push(authored_camera::catalogue(&node,camera,world));
            }
            if punctual&&description["portableDirectionalLighting"].is_null(){
                if let Some(light)=node.light(){
                    geometry_bytes=geometry_bytes.checked_add(4096+node.name().or_else(||light.name()).map_or(0,str::len))
                        .filter(|n|*n<=budget.decoded_bytes.saturating_sub(image_bytes)).ok_or("E_LIMIT: retained original punctual light catalogue")?;
                    geometry_work=geometry_work.checked_add(512).filter(|n|n.checked_add(image_work).is_some_and(|sum|sum<=budget.fragment_work))
                        .ok_or("E_LIMIT: actual original light catalogue work")?;
                    observed.set(observed.get().checked_add(512).ok_or("E_LIMIT: observed light catalogue work")?);
                    light_nodes.push(authored_lights::catalogue(&node,light,world)?);
                }
            }
            if let Some(mesh)=node.mesh(){
                let normal=normal_matrix(world)?;
                for p in mesh.primitives(){
                    let count=p.get(&gltf::Semantic::Positions).ok_or("E_MATERIALIZATION: missing positions")?.count();
                    let indices=p.indices().map_or(count,|accessor|accessor.count());
                    let prior=geometry_work;
                    geometry_work=geometry_work.checked_add((count as u64).checked_mul(512).ok_or("E_LIMIT: GLB vertex preparation work")?)
                        .and_then(|n|n.checked_add((indices as u64).checked_mul(1024)?)).and_then(|n|n.checked_add(2048))
                        .filter(|n|n.checked_add(image_work).is_some_and(|sum|sum<=budget.fragment_work)).ok_or("E_RESOURCE_EXHAUSTED: GLB geometry and image work")?;
                    check(c)?;observed.set(observed.get().checked_add(geometry_work-prior).ok_or("E_LIMIT: GLB observed geometry work")?);
                    let key=(mesh.index(),p.index());
                    let geometry=if let Some(g)=cache.get(&key){Arc::clone(g)}else{
                        let mut g=geometry(&p,blob,budget,budget.decoded_bytes.saturating_sub(image_bytes+geometry_bytes),c)?;
                        let piece=g.positions.len().checked_mul(12+g.normals.as_ref().map_or(0,|_|12)+
                            g.tangents.as_ref().map_or(0,|_|16)+g.colors.as_ref().map_or(0,|_|16)+g.uvs.len()*8)
                            .and_then(|n|n.checked_add(g.triangles.len().checked_mul(12)?)).and_then(|n|n.checked_add(g.deformation.bytes()))
                            .ok_or("E_LIMIT: decoded viewport piece geometry")?;
                        if let Some(doc)=&stereo_roles_document{
                            // Scope and budgets are shared with the actual native
                            // viewport build. Nothing in optional extras asserts
                            // taxonomy or a new acquisition authority.
                            let k=budget.decoded_bytes.saturating_sub(image_bytes.saturating_add(geometry_bytes).saturating_add(piece));
                            let needed=g.triangles.len().checked_mul(12).and_then(|n|n.checked_add(4096))
                                .ok_or("E_LIMIT: actual stereo viewport index scratch")?;
                            if needed>k{return Err("E_LIMIT: actual stereo viewport index scratch".into());}
                            let original_indices=g.triangles.iter().flatten().copied().collect::<Vec<_>>();
                            let mut meter=crate::owned_inference::Budget::new((k-needed)as u64,
                                budget.fragment_work.saturating_sub(image_work.saturating_add(geometry_work)));
                            let labels=crate::owned_codec::stereo_roles::reopen(doc,key.0,key.1,&g.positions,Some(&original_indices),&mut meter,c);
                            observed.set(observed.get().checked_add(meter.work).ok_or("E_LIMIT: GLB stereo role work")?);
                            geometry_work=geometry_work.checked_add(meter.work).ok_or("E_LIMIT: GLB stereo role work")?;
                            if let Some(labels)=labels?{
                                let role_atoms=labels["faceLabels"].as_array().ok_or("E_BINDING: exact conventional stereo face role incidence")?;
                                let retained=role_atoms.len().checked_mul(256).and_then(|v|v.checked_add(1024))
                                    .ok_or("E_LIMIT: actual retained stereo roles")?;
                                let parallel=usize::try_from(meter.live_bytes)?.checked_add(retained).ok_or("E_LIMIT: live viewport role decoding")?;
                                if needed.checked_add(parallel).is_none_or(|v|v>k){return Err("E_LIMIT: live viewport role decoding".into());}
                                geometry_bytes=geometry_bytes.checked_add(retained).ok_or("E_LIMIT: retained viewport stereo roles")?;
                                g.observed_face_roles=Some(Arc::new(role_atoms.iter().map(|atom|
                                    atom.as_str().ok_or_else(||"E_BINDING: exact conventional stereo role atom".into()).map(str::to_owned))
                                    .collect::<Result<Vec<_>>>()?));
                            }
                        }
                        geometry_bytes=geometry_bytes.checked_add(piece).ok_or("E_LIMIT: aggregate viewport geometry")?;
                        if geometry_bytes+image_bytes>budget.decoded_bytes{return Err("E_LIMIT: decoded geometry and deformation".into());}
                        let g=Arc::new(g);cache.insert(key,Arc::clone(&g));g
                    };
                    total_vertices=total_vertices.checked_add(geometry.positions.len()).filter(|n|*n<=budget.vertices).ok_or("E_LIMIT: instantiated scene vertices")?;
                    total_triangles=total_triangles.checked_add(geometry.triangles.len()).filter(|n|*n<=budget.triangles).ok_or("E_LIMIT: instantiated scene triangles")?;
                    let mat=p.material().index().unwrap_or(default_material);let m=&materials[mat];
                    for tex in m.active_maps(){
                        if !geometry.uvs.contains_key(&tex.texcoord){return Err("E_MATERIALIZATION: texture coordinate binding missing".into());}
                    }
                    for (at,p) in geometry.positions.iter().enumerate(){if at%4096==0{check(c)?;}let p=position(world,*p);
                        if p.iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: transformed coordinate overflow".into());}
                        for k in 0..3{bounds[0][k]=bounds[0][k].min(p[k]);bounds[1][k]=bounds[1][k].max(p[k]);}}
                    instances.push(Instance{node:node.index(),node_name:node.name().unwrap_or("Surface").into(),mesh:mesh.index(),primitive:p.index(),material:mat,face_materials:None,geometry,world,normal});
                }
            }
        }
        if instances.is_empty()||bounds.iter().flatten().any(|v|!v.is_finite())||sub(bounds[1],bounds[0]).iter().any(|v|!v.is_finite()){
            return Err("E_MATERIALIZATION: scene has no finite surface bounds".into());
        }
        description["primitives"]=json!(instances.iter().map(|i|json!({"node":i.node,"mesh":i.mesh,"primitive":i.primitive,"material":i.material,
            "vertices":i.geometry.positions.len(),"triangles":i.geometry.triangles.len(),"attributes":i.geometry.attributes})).collect::<Vec<_>>());
        camera_nodes.sort_by_key(|camera|camera["node"].as_u64().unwrap_or(u64::MAX));
        description["authoredCameraNodes"]=Value::Array(camera_nodes);
        light_nodes.sort_by_key(|light|light["node"].as_u64().unwrap_or(u64::MAX));
        if !light_nodes.is_empty(){
            description["lighting"]=json!("active original directional, point and spot lights; inverse-square and authored cone/range response");
        }
        description["authoredPunctualNodes"]=Value::Array(light_nodes);
        description["vertices"]=json!(total_vertices);description["triangles"]=json!(total_triangles);description["bounds"]=json!(bounds);
        description["decodedGeometryBytes"]=json!(geometry_bytes);
        description["decodedImageBytes"]=json!(image_bytes);
        description["mediaDecodeWork"]=json!(image_work);description["documentInspectionWork"]=json!(inspection_work);
        description["preparationWork"]=json!(inspection_work.checked_add(image_work).and_then(|n|n.checked_add(geometry_work)).ok_or("E_LIMIT: GLB preparation work")?);
        description["textures"]=json!(images.iter().map(|i|json!({"width":i.linear[0].width,"height":i.linear[0].height,"mipLevels":i.linear.len()})).collect::<Vec<_>>());
        let own_preparation=inspection_work.checked_add(image_work).and_then(|n|n.checked_add(geometry_work)).ok_or("E_LIMIT: GLB preparation work")?;
        drop(cache);drop(nodes);
        let mut asset=Self{description,instances,materials,images,bounds,bindings:json!(bindings),rig:None};
        drop(bindings);
        if native_dynamic{
            let mut rig_budget=budget.clone();
            rig_budget.fragment_work=rig_budget.fragment_work.checked_sub(image_work).and_then(|n|n.checked_sub(geometry_work))
                .ok_or("E_RESOURCE_EXHAUSTED: GLB rig after image and geometry work")?;
            let before=observed.get();
            let mut retained=RetainedScene(0);retained.asset(&asset)?;
            let limit=budget.decoded_bytes.checked_sub(usize::try_from(retained.0)?).ok_or("E_LIMIT: GLB scene and retained rig memory")?;
            let mut rig=dynamic::Rig::load(doc,blob,&rig_budget,limit,c,observed)?;
            if let Some(pointer)=&pointer{
                let work_limit=before.checked_add(rig_budget.fragment_work).ok_or("E_LIMIT: actual GLB pointer rig work grant")?;
                let optic_clock=if pointer.has_direct_light_track{
                    let mut end=0f64;let mut observed_radiance=false;
                    let curves=asset.description["portableDirectionalLighting"]["portableTimedRadiance"].as_array()
                        .ok_or("E_BINDING: actual admitted portable optics clock")?;
                    for curve in curves{
                        if curve["kind"]!="radiance"{continue;}
                        let keys=curve["times"].as_array().filter(|v|v.len()>=2)
                            .ok_or("E_CLOCK: actual decoded directional illumination key clock")?;
                        let first=keys[0].as_f64().filter(|n|*n==0.).ok_or("E_CLOCK: actual directional illumination starts at zero")?;
                        let last=keys[keys.len()-1].as_f64().filter(|n|n.is_finite()&&*n>first)
                            .ok_or("E_CLOCK: finite actual decoded light track duration")?;
                        end=end.max(last);observed_radiance=true;
                    }
                    if !observed_radiance{return Err("E_BINDING: a required radiance pointer has no real active optical clock".into());}
                    Some([0.,end])
                }else{None};
                rig=rig.attach_portable_material(pointer,doc,blob,&asset.materials,&asset.instances,optic_clock,limit,observed,work_limit,c)?;
                asset.description["nativeMaterialPointerPlayback"]=json!({"supported":true,"extension":"KHR_animation_pointer",
                    "sourceAuthority":"original embedded animation buffers; never rewritten"});
            }
            let rig=Arc::new(rig);
            asset.description["preparationWork"]=json!(own_preparation.checked_add(observed.get().checked_sub(before).ok_or("E_INVARIANT: GLB rig observation")?).ok_or("E_LIMIT: GLB preparation work")?);
            asset.description["animation"]=rig.describe();asset.description["renderer"]=json!("native-gltf/2");asset.rig=Some(rig);
        }
        Ok(asset)
    }
}

fn wrapped(x:i64,size:u32,mode:gltf::texture::WrappingMode)->usize{
    let size=i64::from(size);match mode{
        gltf::texture::WrappingMode::ClampToEdge=>x.clamp(0,size-1)as usize,
        gltf::texture::WrappingMode::Repeat=>x.rem_euclid(size)as usize,
        gltf::texture::WrappingMode::MirroredRepeat=>{let i=x.rem_euclid(size*2);if i<size{i as usize}else{(size*2-i-1)as usize}},
    }
}
fn texel(level:&Level,x:i64,y:i64,texture:&Texture,srgb:bool)->[f32;4]{
    let offset=(wrapped(y,level.height,texture.wrap_t)*level.width as usize+wrapped(x,level.width,texture.wrap_s))*4;
    std::array::from_fn(|c|{let v=level.rgba[offset+c]as f32/255.;if srgb&&c<3{srgb_decode(v)}else{v}})
}
fn sample_level(level:&Level,uv:[f32;2],texture:&Texture,srgb:bool,linear:bool)->[f32;4]{
    // Reduce normalized coordinates before converting to pixel indices. Valid
    // finite float UVs may otherwise saturate i64 and overflow the +1 taps.
    let bounded=|v:f32,mode:gltf::texture::WrappingMode|->f32{match mode{
        gltf::texture::WrappingMode::ClampToEdge=>v.clamp(0.,1.),
        gltf::texture::WrappingMode::Repeat=>v.rem_euclid(1.),
        gltf::texture::WrappingMode::MirroredRepeat=>v.rem_euclid(2.),
    }};
    let x=bounded(uv[0],texture.wrap_s)*level.width as f32;let y=bounded(uv[1],texture.wrap_t)*level.height as f32;
    if !linear{return texel(level,x.floor()as i64,y.floor()as i64,texture,srgb);}
    let x=x-0.5;let y=y-0.5;let a=x.floor()as i64;let b=y.floor()as i64;let fx=x-x.floor();let fy=y-y.floor();
    let p=texel(level,a,b,texture,srgb);let q=texel(level,a+1,b,texture,srgb);
    let r=texel(level,a,b+1,texture,srgb);let s=texel(level,a+1,b+1,texture,srgb);
    std::array::from_fn(|c|(p[c]*(1.-fx)+q[c]*fx)*(1.-fy)+(r[c]*(1.-fx)+s[c]*fx)*fy)
}
#[derive(Clone,Copy)]
struct Coord{uv:[f32;2],dx:[f32;2],dy:[f32;2]}
fn sample(image:&TextureImage,texture:&Texture,coord:Coord,srgb:bool)->[f32;4]{
    use gltf::texture::{MagFilter,MinFilter};
    let linear=|v:[f32;2]|std::array::from_fn(|k|texture.transform[k][0]*v[0]+texture.transform[k][1]*v[1]);
    let mut uv=linear(coord.uv);
    for (k,wrap) in [texture.wrap_s,texture.wrap_t].into_iter().enumerate(){
        uv[k]+=texture.transform[k][2];
        if !uv[k].is_finite(){
            // A legal finite offset and transform can overflow during f32
            // composition. Reduce the widened coordinate in sampler space,
            // without saturating an offset onto the wrong repeat texel.
            let [a,b,t]=texture.transform[k].map(f64::from);
            let wide=a*f64::from(coord.uv[0])+b*f64::from(coord.uv[1])+t;
            uv[k]=match wrap{
                gltf::texture::WrappingMode::ClampToEdge=>wide.clamp(0.,1.),
                gltf::texture::WrappingMode::Repeat=>wide.rem_euclid(1.),
                gltf::texture::WrappingMode::MirroredRepeat=>wide.rem_euclid(2.),
            } as f32;
        }
    }
    let coord=Coord{uv,dx:linear(coord.dx),dy:linear(coord.dy)};
    let levels=if srgb{&image.srgb}else{&image.linear};let base=&levels[0];
    let length=|d:[f32;2]|((d[0]*base.width as f32).powi(2)+(d[1]*base.height as f32).powi(2)).sqrt();
    let lod=length(coord.dx).max(length(coord.dy)).max(1e-8).log2();
    if lod<=0.{return sample_level(base,coord.uv,texture,srgb,texture.mag==MagFilter::Linear);}
    let (linear,mips,blend)=match texture.min{
        MinFilter::Nearest=>(false,false,false),MinFilter::Linear=>(true,false,false),
        MinFilter::NearestMipmapNearest=>(false,true,false),MinFilter::LinearMipmapNearest=>(true,true,false),
        MinFilter::NearestMipmapLinear=>(false,true,true),MinFilter::LinearMipmapLinear=>(true,true,true),
    };
    if !mips{return sample_level(base,coord.uv,texture,srgb,linear);}
    let lod=lod.clamp(0.,(levels.len()-1)as f32);
    if !blend{return sample_level(&levels[lod.round()as usize],coord.uv,texture,srgb,linear);}
    let lo=lod.floor()as usize;let hi=(lo+1).min(levels.len()-1);let f=lod-lo as f32;
    let a=sample_level(&levels[lo],coord.uv,texture,srgb,linear);let b=sample_level(&levels[hi],coord.uv,texture,srgb,linear);
    std::array::from_fn(|c|a[c]*(1.-f)+b[c]*f)
}
#[derive(Clone,Copy)]
struct Screen{xy:[f32;2],inverse_depth:f32,camera_depth:f32,world:V3,normal:V3}
struct Triangle<'a>{screen:[Screen;3],indices:[usize;3],geometry:&'a Geometry,instance:&'a Instance,material:usize,
    derivative_x:[f32;3],derivative_y:[f32;3],front:bool,basis:[[f32;3];3]}
impl Triangle<'_>{
    fn uv(&self,set:u32)->[[f32;2];3]{let uvs=&self.geometry.uvs[&set];let values=self.indices.map(|i|uvs[i]);
        std::array::from_fn(|vertex|std::array::from_fn(|axis|(0..3).map(|i|f64::from(values[i][axis])*f64::from(self.basis[vertex][i])).sum::<f64>()as f32))}
    fn coord(&self,set:u32,weights:[f32;3],lambda:[f32;3])->Coord{
        let values=self.uv(set);
        let uv=std::array::from_fn(|axis|(0..3).map(|i|f64::from(values[i][axis])*f64::from(weights[i])).sum::<f64>()
            .clamp(-f64::from(f32::MAX),f64::from(f32::MAX))as f32);
        let denominator=(0..3).map(|i|lambda[i]*self.screen[i].inverse_depth).sum::<f32>();
        let derivative=|d:[f32;3]|-> [f32;2]{
            let dd=(0..3).map(|i|d[i]*self.screen[i].inverse_depth).sum::<f32>();
            std::array::from_fn(|axis|((0..3).map(|i|d[i]*values[i][axis]*self.screen[i].inverse_depth).sum::<f32>()-uv[axis]*dd)/denominator)
        };
        Coord{uv,dx:derivative(self.derivative_x),dy:derivative(self.derivative_y)}
    }
    fn color(&self,weights:[f32;3])->[f32;4]{
        if let Some(colors)=&self.geometry.colors{std::array::from_fn(|c|(0..3).map(|i|colors[self.indices[i]][c]*weights[i]).sum())}else{[1.;4]}
    }
}
enum LightingSample{Direct(V3),Positional{direction:V3,distance:f64},DiffuseEnvironment{shading:V3,geometric:V3},IdealMirror{outgoing:V3,geometric:V3},
    RoughConductor{outgoing:V3,geometric:V3,f0:V3,roughness:f32,axes:Option<RoughAxes>}}
fn shaded(asset:&Asset,triangle:&Triangle,weights:[f32;3],lambda:[f32;3],eye:V3,orthographic_outgoing:Option<V3>,
    lighting:&NativeLighting,environment:bool,mirror_surface:bool,material_preview:bool,camera_transmission:V3,camera_scattering:[f64;3],native_diffuse:Option<V3>,
    disable_normal_map:bool,
    mut light_sample:impl FnMut(V3,LightingSample)->Result<V3>)->Result<Option<[u8;4]>>{
    let original=std::array::from_fn(|i|(0..3).map(|k|triangle.basis[k][i]*weights[k]).sum());
    let material=&asset.materials[triangle.material];let vertex=triangle.color(original);
    let mut base=std::array::from_fn::<_,4,_>(|c|material.base[c]*vertex[c]);
    let tex=|texture:&Texture,srgb:bool|sample(&asset.images[texture.image],texture,triangle.coord(texture.texcoord,weights,lambda),srgb);
    if let Some(texture)=&material.base_texture{let t=tex(texture,true);for c in 0..4{base[c]*=t[c];}}
    if material.mask.is_some_and(|cutoff|base[3]<cutoff){return Ok(None);}
    if let Some(slab)=material.dielectric_slab{
        // Native inspection shows actual normal-incidence throughput. In
        // surface rendering, the sheet participates in the transport ray,
        // never as a duplicate alpha-over raster fragment.
        return Ok((material_preview||!mirror_surface).then(||{
            let rgb=slab.transmission(1.).map(|x|(srgb_encode(x).clamp(0.,1.)*255.).round() as u8);
            [rgb[0],rgb[1],rgb[2],255]
        }));
    }
    if material.blend&&base[3]<=0.{return Ok(None);}
    if material_preview{
        // A separate inspection view visualizes actual material inputs, not
        // a screenshot of the scene's illumination. Native BRDFs display
        // their own diffuse chart or authored normal-incidence reflectance.
        let rgb=native_diffuse.or(material.mirror_reflectance).or(material.rough_conductor).unwrap_or([base[0],base[1],base[2]]);
        return Ok(Some([(srgb_encode(rgb[0]).clamp(0.,1.)*255.).round()as u8,(srgb_encode(rgb[1]).clamp(0.,1.)*255.).round()as u8,
            (srgb_encode(rgb[2]).clamp(0.,1.)*255.).round()as u8,if material.blend{(base[3].clamp(0.,1.)*255.).round()as u8}else{255}]));
    }
    let native_reflection=if !mirror_surface{None}else{
        material.mirror_reflectance.map(|value|(Some(value),None)).or(material.rough_conductor.map(|value|(None,Some(value))))
    };
    if let Some((mirror,rough))=native_reflection{
        let world=std::array::from_fn(|k|(0..3).map(|i|triangle.screen[i].world[k]*weights[i]).sum());
        let outgoing=orthographic_outgoing.unwrap_or_else(||norm(sub(eye,world)));
        let [o,x,y]=triangle.screen.map(|corner|corner.world.map(f64::from));
        let delta=|z:[f64;3]|std::array::from_fn(|i|z[i]-o[i]);
        let mut geometric=directional_shadow::wide_surface_normal(delta(x),delta(y),true)?;
        if dot(geometric,outgoing)<0.{geometric=mul(geometric,-1.);}
        let (observed,multiplier)=if let Some(f0)=rough{
            (light_sample(world,LightingSample::RoughConductor{outgoing,geometric,f0,roughness:material.roughness,axes:material.rough_axes})?,[1.;3])
        }else{
            (light_sample(world,LightingSample::IdealMirror{outgoing,geometric})?,mirror.unwrap_or([0.;3]))
        };
        let mut emission=material.emissive;
        if let Some(texture)=&material.emissive_texture{
            let t=tex(texture,true);for k in 0..3{emission[k]*=t[k];}
        }
        let channels:[u8;3]=std::array::from_fn(|k|{
            let value=(((f64::from(multiplier[k])*f64::from(observed[k])+f64::from(emission[k]))
                *f64::from(camera_transmission[k])+camera_scattering[k])*f64::from(lighting.exposure)).max(0.);
            let tone=if lighting.aces{((value*(2.51*value+0.03))/(value*(2.43*value+0.59)+0.14)).clamp(0.,1.)}else{value.clamp(0.,1.)};
            (srgb_encode(tone as f32).clamp(0.,1.)*255.).round()as u8
        });
        return Ok(Some([channels[0],channels[1],channels[2],255]));
    }
    if let Some(albedo)=native_diffuse{
        // The same actual signed opaque boundary governs camera and bounce
        // paths. Conventional fallback base/metal values are not a second
        // lobe. Use the posed geometric plane, as on independent hit replay.
        let world=std::array::from_fn(|k|(0..3).map(|i|triangle.screen[i].world[k]*weights[i]).sum());
        let [a,b,d]=triangle.screen.map(|corner|corner.world.map(f64::from));
        let delta=|p:[f64;3]|std::array::from_fn(|i|p[i]-a[i]);
        let outgoing=orthographic_outgoing.unwrap_or_else(||norm(sub(eye,world)));
        let mut geometric=directional_shadow::wide_surface_normal(delta(b),delta(d),true)?;
        if dot(geometric,outgoing)<0.{geometric=mul(geometric,-1.);}
        let mut irradiance:[f64;3]=std::array::from_fn(|i|f64::from(lighting.ambient[i])
            +f64::from(lighting.hemisphere[i])*f64::from(geometric[1]*0.5+0.5));
        if environment{
            let sample=light_sample(world,LightingSample::DiffuseEnvironment{shading:geometric,geometric})?;
            for i in 0..3{irradiance[i]+=f64::from(sample[i]);}
        }
        for (direction,source) in &lighting.directional{
            let cosine=f64::from(dot(geometric,*direction).clamp(0.,1.));
            if cosine==0.||*source==[0.;3]{continue;}
            let visible=light_sample(world,LightingSample::Direct(*direction))?;
            for i in 0..3{irradiance[i]+=f64::from(source[i])*f64::from(visible[i])*cosine/std::f64::consts::PI;}
        }
        for light in &lighting.positional{
            let Some((direction,source,distance))=light.incident(world)?else{continue;};
            let cosine=f64::from(dot(geometric,direction).clamp(0.,1.));
            if cosine==0.{continue;}
            let visible=light_sample(world,LightingSample::Positional{direction,distance})?;
            for i in 0..3{irradiance[i]+=source[i]*f64::from(visible[i])*cosine/std::f64::consts::PI;}
        }
        let mut emission=material.emissive;
        if let Some(texture)=&material.emissive_texture{
            let t=tex(texture,true);for i in 0..3{emission[i]*=t[i];}
        }
        let channels:[u8;3]=std::array::from_fn(|i|{
            let value=(((f64::from(albedo[i])*irradiance[i]+f64::from(emission[i]))
                *f64::from(camera_transmission[i])+camera_scattering[i])*f64::from(lighting.exposure)).max(0.);
            let tone=if lighting.aces{((value*(2.51*value+0.03))/(value*(2.43*value+0.59)+0.14)).clamp(0.,1.)}else{value.clamp(0.,1.)};
            (srgb_encode(tone as f32).clamp(0.,1.)*255.).round()as u8
        });
        return Ok(Some([channels[0],channels[1],channels[2],255]));
    }

    let mut normal=norm(std::array::from_fn(|c|(0..3).map(|i|triangle.screen[i].normal[c]*weights[i]).sum()));
    if !triangle.front{normal=mul(normal,-1.);}
    let pre_bump=normal;
    let mapped_normal=|normal:V3,texture:&Texture,scale:f32|{
        let sampled=tex(texture,false);
        // Pre-scale before the Euclidean norm so a finite authored
        // normal-map gain does not collapse through binary32 overflow.
        let tangent_sample=[(sampled[0]*2.-1.)*scale,(sampled[1]*2.-1.)*scale,sampled[2]*2.-1.];
        let largest=tangent_sample.iter().map(|v|v.abs()).fold(0.,f32::max);
        let n=if largest>0.&&largest.is_finite(){norm(tangent_sample.map(|v|v/largest))}else{norm(tangent_sample)};
        let (tangent,bitangent)=if let Some(tangents)=&triangle.geometry.tangents{
            let t=std::array::from_fn::<_,4,_>(|c|(0..3).map(|i|tangents[triangle.indices[i]][c]*original[i]).sum());
            let t3=direction(triangle.instance.world,[t[0],t[1],t[2]]);let tangent=norm(sub(t3,mul(normal,dot(normal,t3))));
            let sign=affine_orientation(triangle.instance.world).signum();
            (tangent,mul(cross(normal,tangent),t[3].signum()*sign))
        }else{
            let uv=triangle.uv(texture.texcoord);
            let e1=sub(triangle.screen[1].world,triangle.screen[0].world);let e2=sub(triangle.screen[2].world,triangle.screen[0].world);
            let d1=[uv[1][0]-uv[0][0],uv[1][1]-uv[0][1]];let d2=[uv[2][0]-uv[0][0],uv[2][1]-uv[0][1]];
            let determinant=d1[0]*d2[1]-d1[1]*d2[0];
            if determinant.abs()>1e-12{
                let t=mul(sub(mul(e1,d2[1]),mul(e2,d1[1])),1./determinant);
                let b=mul(sub(mul(e2,d1[0]),mul(e1,d2[0])),1./determinant);
                let tangent=norm(sub(t,mul(normal,dot(normal,t))));(tangent,mul(cross(normal,tangent),dot(cross(normal,tangent),b).signum()))
            }else{let tangent=norm(cross(if normal[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]},normal));(tangent,cross(normal,tangent))}
        };
        norm(add(add(mul(tangent,n[0]),mul(bitangent,n[1])),mul(normal,n[2])))
    };
    if let Some((texture,scale))=material.normal_texture.as_ref().filter(|_|!disable_normal_map){
        normal=mapped_normal(normal,texture,*scale);
    }
    let mut rgb=[base[0],base[1],base[2]];
    if !material.unlit{
        let mut metallic=material.metallic;let mut roughness=material.roughness;
        if let Some(texture)=&material.metal_texture{let t=tex(texture,false);metallic*=t[2];roughness*=t[1];}
        metallic=metallic.clamp(0.,1.);roughness=roughness.clamp(0.04,1.);
        let world=std::array::from_fn(|c|(0..3).map(|i|triangle.screen[i].world[c]*weights[i]).sum());
        let view=orthographic_outgoing.unwrap_or_else(||norm(sub(eye,world)));let ndv=dot(normal,view).max(0.0001);
        let coat=material.clearcoat.as_ref().and_then(|coat|{
            let weight=coat.weight*coat.weight_map.as_ref().map_or(1.,|t|tex(t,false)[0]);
            if weight==0.{return None;}
            let roughness=(coat.roughness*coat.roughness_map.as_ref().map_or(1.,|t|tex(t,false)[1])).clamp(0.04,1.);
            let normal=coat.normal.as_ref().map_or(pre_bump,|(map,scale)|mapped_normal(pre_bump,map,*scale));
            let cosine=dot(normal,view).abs().clamp(0.,1.);
            let layer_weight=weight*(0.04+0.96*(1.-cosine).powi(5));
            Some((normal,cosine.max(0.0001),roughness,layer_weight))
        });
        let base_weight=1.-coat.map_or(0.,|(_,_,_,weight)|weight);
        let mut coat_light=[0f64;3];
        // Khronos KHR_materials_specular: separate ordinary dielectric
        // reflection from the metallic lobe. Strength consumes alpha in
        // linear space; RGB tint consumes decoded sRGB texture channels.
        let (dielectric_f0,dielectric_f90)=if let Some(spec)=&material.specular{
            let alpha=spec.strength_map.as_ref().map_or(1.,|map|tex(map,false)[3]);
            let color=spec.color_map.as_ref().map_or([1.;4],|map|tex(map,true));
            let strength=alpha*spec.strength;
            (std::array::from_fn(|k|
                ((f64::from(color[k])*f64::from(spec.color[k])*f64::from(material.dielectric_f0)).min(1.)as f32)*strength),strength)
        }else{([material.dielectric_f0;3],1.)};
        let f0=std::array::from_fn::<_,3,_>(|c|dielectric_f0[c]*(1.-metallic)+rgb[c]*metallic);
        let occlusion=material.occlusion_texture.as_ref().map_or(1.,|(texture,strength)|1.+strength*(tex(texture,false)[0]-1.));
        let mut light=std::array::from_fn::<_,3,_>(|c|f64::from((rgb[c]*(1.-metallic)+f0[c]*0.2)*(lighting.ambient[c]+lighting.hemisphere[c]*(normal[1]*0.5+0.5))*occlusion));
        if environment{
            let [a,z,q]=triangle.screen.map(|v|v.world);
            let mut outward=norm(cross(sub(z,a),sub(q,a)));
            if dot(outward,pre_bump)<0.{outward=mul(outward,-1.);}
            let diffuse=light_sample(world,LightingSample::DiffuseEnvironment{shading:normal,geometric:outward})?;
            let remaining=1.-dielectric_f0.into_iter().fold(0.,f32::max);
            for k in 0..3{light[k]+=f64::from(diffuse[k]*rgb[k]*
                (if material.specular.is_some(){remaining}else{1.-f0[k]})*(1.-metallic));}
        }
        let mut illuminate=|l:V3,radiance:[f64;3],source:LightingSample|->Result<()>{
            let ndl=dot(normal,l).max(0.);
            let coat_ndl=coat.map_or(0.,|(normal,_,_,_)|dot(normal,l).max(0.));
            if ndl==0.&&coat_ndl==0.||radiance==[0.;3]{return Ok(());}
            let transmission=light_sample(world,source)?;if transmission==[0.;3]{return Ok(());}
            let half=norm(add(view,l));
            if let Some((n,nv,r,weight))=coat.filter(|_|coat_ndl>0.){
                let nh=dot(n,half).max(0.);let a2=r.powi(4);
                let d=a2/(std::f32::consts::PI*(nh*nh*(a2-1.)+1.).powi(2)).max(1e-8);
                let k=(r+1.).powi(2)/8.;
                let g=coat_ndl/(coat_ndl*(1.-k)+k)*nv/(nv*(1.-k)+k);
                let reflection=f64::from(weight*coat_ndl*d*g/(4.*coat_ndl*nv).max(1e-8));
                for c in 0..3{coat_light[c]+=reflection*radiance[c]*f64::from(transmission[c]);}
            }
            if ndl==0.{return Ok(());}
            let ndh=dot(normal,half).max(0.);let vdh=dot(view,half).max(0.);
            let a=roughness*roughness;let a2=a*a;let d=a2/(std::f32::consts::PI*(ndh*ndh*(a2-1.)+1.).powi(2)).max(1e-8);
            let k=(roughness+1.).powi(2)/8.;let g=(ndl/(ndl*(1.-k)+k))*(ndv/(ndv*(1.-k)+k));
            let grazing=(1.-vdh).powi(5);
            let dielectric=dielectric_f0.map(|f0|f0+(dielectric_f90-f0)*grazing);
            let remaining=1.-dielectric.into_iter().fold(0.,f32::max);
            for c in 0..3{let fresnel=if material.specular.is_some(){
                    dielectric[c]*(1.-metallic)+(rgb[c]+(1.-rgb[c])*grazing)*metallic
                }else{f0[c]+(1.-f0[c])*grazing};
                let diffuse=(if material.specular.is_some(){remaining}else{1.-fresnel})*(1.-metallic)*rgb[c]/std::f32::consts::PI;
                let specular=fresnel*d*g/(4.*ndl*ndv).max(1e-8);
                light[c]+=f64::from((diffuse+specular)*ndl)*radiance[c]*f64::from(transmission[c]);}
            Ok(())
        };
        for (direction,radiance) in &lighting.directional{
            illuminate(*direction,radiance.map(f64::from),LightingSample::Direct(*direction))?;
        }
        for source in &lighting.positional{
            if let Some((direction,radiance,distance))=source.incident(world)?{
                illuminate(direction,radiance,LightingSample::Positional{direction,distance})?;
            }
        }
        let mut emission=material.emissive;if let Some(texture)=&material.emissive_texture{let t=tex(texture,true);for c in 0..3{emission[c]*=t[c];}}
        for c in 0..3{let x=((((light[c]+f64::from(emission[c]))*f64::from(base_weight)+coat_light[c])*f64::from(camera_transmission[c])
            +camera_scattering[c])*f64::from(lighting.exposure)).max(0.);rgb[c]=if lighting.aces{((x*(2.51*x+0.03))/(x*(2.43*x+0.59)+0.14)).clamp(0.,1.)as f32}else{x.clamp(0.,1.)as f32};}
    }
    if material.unlit{for i in 0..3{
        // Unlit RGB is an authored display-linear surface, not a relit
        // BRDF. In-scatter is physical radiance with its own exposure.
        rgb[i]=(f64::from(rgb[i])*f64::from(camera_transmission[i])
            +camera_scattering[i]*f64::from(lighting.exposure)).clamp(0.,1.)as f32;
    }}
    Ok(Some([(srgb_encode(rgb[0]).clamp(0.,1.)*255.).round()as u8,(srgb_encode(rgb[1]).clamp(0.,1.)*255.).round()as u8,
        (srgb_encode(rgb[2]).clamp(0.,1.)*255.).round()as u8,if material.blend{(base[3].clamp(0.,1.)*255.).round()as u8}else{255}]))
}

#[derive(Clone,Copy,Debug,Eq,PartialEq)]
pub enum NativeMode{Surface,Material,Topology,Uv,CrossSection}
#[derive(Clone,Debug)]
pub struct NativeCamera{pub position:[f32;3],pub target:[f32;3],pub up:[f32;3],pub vertical_fov_degrees:f32,pub near:f32,pub far:f32,pub orthographic_height:Option<f32>,fixed_look_direction:Option<[f32;3]>,sampled_right:Option<[f32;3]>,animated_perspective:bool,authored_aspect:Option<f32>,ordinary_authored:bool}
fn vector3(value:&Value)->Result<V3>{let array=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: camera/light vector extent")?;
    let mut out=[0.;3];for(k,v)in array.iter().enumerate(){out[k]=v.as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).ok_or("E_TYPE: finite camera/light vector")?as f32;}Ok(out)}
impl NativeCamera{
    fn from_value(v:&Value)->Result<Self>{let scalar=|name:&str|->Result<f32>{Ok(v[name].as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).ok_or("E_TYPE: explicit finite camera scalar")?as f32)};
        let projection=v["projection"].as_str().ok_or("E_TYPE: explicit camera projection")?;
        let orthographic_height=match projection{"perspective"=>None,"orthographic"=>Some(scalar("height")?),_=>return Err("E_CAPABILITY: camera projection".into())};
        let ordinary_authored=v["ordinaryAuthoredCamera"]==true;
        let infinite=ordinary_authored&&orthographic_height.is_none()&&v["infiniteFar"]==true&&v["far"].is_null();
        let authored_aspect=v.get("authoredAspectRatio").filter(|n|!n.is_null()).map(|_|scalar("authoredAspectRatio")).transpose()?;
        let out=Self{position:vector3(&v["position"])?,target:vector3(&v["target"])?,up:vector3(&v["up"])?,
            vertical_fov_degrees:if orthographic_height.is_none(){scalar("verticalFovDegrees")?}else{45.},near:scalar("near")?,far:if infinite{f32::INFINITY}else{scalar("far")?},orthographic_height,
            fixed_look_direction:v.get("fixedLookDirection").filter(|v|!v.is_null()).map(vector3).transpose()?,
            sampled_right:v.get("sampledCameraRight").filter(|v|!v.is_null()).map(vector3).transpose()?,
            animated_perspective:v["animatedPerspectiveSample"]==true,authored_aspect,ordinary_authored};
        let valid_near=if ordinary_authored&&orthographic_height.is_some(){out.near>=0.}else{out.near>0.};
        let valid_fov=if ordinary_authored{0.<out.vertical_fov_degrees&&out.vertical_fov_degrees<180.}
            else{(0.01..179.).contains(&out.vertical_fov_degrees)};
        if !valid_near||out.far<=out.near||out.orthographic_height.is_some_and(|h|h<=0.)||!valid_fov||
            authored_aspect.is_some_and(|aspect|!ordinary_authored||aspect<=0.){
            return Err("E_RANGE: explicit camera frustum".into());
        }
        let direction=out.fixed_look_direction.unwrap_or_else(||sub(out.target,out.position));let basis=cross(direction,out.up);
        if direction.iter().chain(basis.iter()).any(|n|!n.is_finite())||dot(direction,direction)<=1e-20||dot(basis,basis)<=1e-20{return Err("E_RANGE: degenerate camera direction/up".into());}
        if out.animated_perspective&&out.orthographic_height.is_some(){
            return Err("E_BINDING: a perspective optical curve cannot control an orthographic source".into());
        }
        if let Some(right)=out.sampled_right{
            if out.fixed_look_direction.is_none()||[right,out.up,direction].into_iter().any(|a|(dot(a,a)-1.).abs()>4e-6)
                ||[dot(right,out.up),dot(right,direction),dot(out.up,direction)].into_iter().any(|x|x.abs()>4e-6)
                ||dot(cross(direction,out.up),right)<1.-4e-6{
                return Err("E_BINDING: independently replayable sampled camera requires an orthonormal right-handed basis".into());
            }
        }
        Ok(out)
    }
    fn value(&self)->Value{
        let mut out=json!({"position":self.position,"target":self.target,"up":self.up,"near":self.near,"far":self.far,
            "projection":if self.orthographic_height.is_some(){"orthographic"}else{"perspective"},"height":self.orthographic_height,
            "verticalFovDegrees":self.vertical_fov_degrees});
        if let Some(direction)=self.fixed_look_direction{out["fixedLookDirection"]=json!(direction);}
        if let Some(right)=self.sampled_right{out["sampledCameraRight"]=json!(right);}
        if self.ordinary_authored{
            out["ordinaryAuthoredCamera"]=json!(true);out["authoredAspectRatio"]=json!(self.authored_aspect);
            if self.far.is_infinite(){out["far"]=Value::Null;out["infiniteFar"]=json!(true);}
        }
        if self.animated_perspective{out["animatedPerspectiveSample"]=json!(true);}
        out
    }
    fn with_dolly_eye(&mut self,eye:[f32;3]){
        self.fixed_look_direction=Some(self.fixed_look_direction.unwrap_or_else(||sub(self.target,self.position)));
        self.position=eye;
    }
    fn with_optical_sample(&mut self,fov:Option<f32>)->Result<()>{
        if let Some(degrees)=fov{
            if self.orthographic_height.is_some()||!(0.01..179.).contains(&degrees){
                return Err("E_BINDING: actual animated field of view must match a finite perspective camera".into());
            }
            self.vertical_fov_degrees=degrees;self.animated_perspective=true;
        }
        Ok(())
    }
    fn with_track_sample(&mut self,eye:[f32;3],basis:Option<[[f64;3];3]>){
        self.with_dolly_eye(eye);
        if let Some([right,up,forward])=basis.map(production_rotating_axes){
            self.sampled_right=Some(right.map(|axis|axis as f32));
            self.up=up.map(|axis|axis as f32);
            self.fixed_look_direction=Some(forward.map(|axis|axis as f32));
        }
    }
}
#[derive(Clone,Debug)]
pub struct NativeLighting{pub ambient:[f32;3],pub hemisphere:[f32;3],pub directional:Vec<([f32;3],[f32;3])>,
    positional:Vec<authored_lights::Positional>,ordinary_authored:bool,pub exposure:f32,pub aces:bool}
impl Default for NativeLighting{fn default()->Self{Self{ambient:[0.1;3],hemisphere:[0.12;3],directional:vec![(norm([0.45,0.8,0.65]),[3.1,2.95,2.8]),(norm([-0.7,0.2,0.3]),[0.65,0.85,1.15])],
    positional:Vec::new(),ordinary_authored:false,exposure:1.,aces:true}}}
impl NativeLighting{
    fn dark()->Self{Self{ambient:[0.;3],hemisphere:[0.;3],directional:Vec::new(),positional:Vec::new(),ordinary_authored:true,exposure:1.,aces:false}}
    fn from_value(v:&Value)->Result<Self>{
        if v["shadows"]==true||v.get("environmentMap").is_some()||v.get("globalIllumination").is_some_and(|x|*x!=false&& !x.is_null()){
            return Err("E_CAPABILITY: untyped shadows, environment convolution and global illumination are not admitted by the native raster".into());
        }
        let ordinary_authored=v["originalPunctualState"]==true;
        let mut out=Self{ambient:vector3(&v["ambient"])?,hemisphere:v.get("hemisphere").map(vector3).transpose()?.unwrap_or([0.;3]),directional:Vec::new(),
        positional:Vec::new(),ordinary_authored,
        exposure:v["exposure"].as_f64().filter(|n|n.is_finite()&&*n>0.&&*n<=1e6).ok_or("E_RANGE: explicit light exposure")?as f32,
        aces:match v["toneMap"].as_str(){Some("aces")=>true,Some("linear")=>false,_=>return Err("E_TYPE: explicit tone mapping".into())}};
        if out.ambient.iter().chain(out.hemisphere.iter()).any(|n|*n<0.||*n>1e6){return Err("E_RANGE: nonnegative bounded ambient radiance".into());}
        let maximum=if ordinary_authored{65_536}else{64};
        let lights=v["directional"].as_array().filter(|v|v.len()<=maximum).ok_or("E_RESOURCE_EXHAUSTED: bounded directional light array")?;
        for light in lights{let direction=vector3(&light["direction"])?;let radiance=vector3(&light["radiance"])?;
            let length=direction[0].hypot(direction[1]).hypot(direction[2]);
            if !length.is_finite()||length<=1e-10||radiance.iter().any(|n|*n<0.||!ordinary_authored&&*n>1e6){return Err("E_RANGE: nonzero light direction and nonnegative radiance".into());}
            out.directional.push((norm(direction),radiance));
        }
        if let Some(positional)=v.get("positional"){
            let rows=positional.as_array().filter(|v|v.len()<=maximum.saturating_sub(lights.len()))
                .ok_or("E_LIMIT: admitted positional light state extent")?;
            out.positional.try_reserve_exact(rows.len())?;
            for row in rows{out.positional.push(authored_lights::Positional::from_value(row)?);}
        }Ok(out)
    }
    fn from_portable_value(v:&Value,view:&NativeView)->Result<Self>{
        let mut lighting=Self::from_value(v)?;
        if view.animation!=Some(0){return Ok(lighting);}
        if let Some(tracks)=v["portableTimedRadiance"].as_array(){for row in tracks{
            let slot=usize::try_from(row["lightSlot"].as_u64().ok_or("E_BINDING: actual reopened light slot")?)?;
            let light=lighting.directional.get_mut(slot).ok_or("E_BINDING: actual active portable light")?;
            let times=row["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: actual reopened light times")?;
            let start=times[0].as_f64().ok_or("E_CLOCK: actual first reopened light time")?;
            let end=times[times.len()-1].as_f64().ok_or("E_CLOCK: actual final reopened light time")?;
            if end<=start{return Err("E_CLOCK: positive reopened light extent".into());}
            let time=if view.loop_animation{start+(view.time-start).rem_euclid(end-start)}else{view.time.clamp(start,end)};
            let left=times.partition_point(|v|v.as_f64().is_some_and(|t|t<=time)).saturating_sub(1);
            let step=row["interpolation"]=="step"||left+1==times.len();
            let u=if step{0.}else{
                let x=times[left].as_f64().ok_or("E_CLOCK: actual portable light interval start")?;
                let y=times[left+1].as_f64().ok_or("E_CLOCK: actual portable light interval end")?;
                ((time-x)/(y-x)).clamp(0.,1.)
            };
            match row["kind"].as_str(){
                Some("orientation")=>{
                    let keys=row["orientations"].as_array().filter(|v|v.len()==times.len()).ok_or("E_SHAPE: actual reopened light orientations")?;
                    let a=light_timeline::orientation(&keys[left])?;
                    let q=if step{crate::scene_camera_dolly::normalized(a)?}else{
                        crate::scene_camera_dolly::shortest_rotation(a,light_timeline::orientation(&keys[left+1])?,u)?
                    };
                    light.0=crate::scene_camera_dolly::camera_basis(q)[2].map(|v|v as f32);
                },
                Some("radiance")=>{
                    let values=row["radiances"].as_array().filter(|v|v.len()==times.len()).ok_or("E_SHAPE: actual reopened radiance values")?;
                    let a=vector3(&values[left])?;
                    light.1=if step{a}else{
                        let z=vector3(&values[left+1])?;
                        std::array::from_fn(|k|(f64::from(a[k])*(1.-u)+f64::from(z[k])*u)as f32)
                    };
                },
                _=>return Err("E_TYPE: actual reopened direct light channel".into()),
            }
        }}
        Ok(lighting)
    }
    fn value(&self)->Value{
        let mut result=json!({"ambient":self.ambient,"hemisphere":self.hemisphere,
            "directional":self.directional.iter().map(|(direction,radiance)|json!({"direction":direction,"radiance":radiance})).collect::<Vec<_>>(),
            "exposure":self.exposure,"toneMap":if self.aces{"aces"}else{"linear"}});
        if self.ordinary_authored{result["originalPunctualState"]=json!(true);}
        if !self.positional.is_empty(){result["positional"]=json!(self.positional.iter().map(authored_lights::Positional::value).collect::<Vec<_>>());}
        result
    }
}
#[derive(Clone,Debug)]
pub struct NativeView{
    pub yaw:f32,pub pitch:f32,pub zoom:f32,pub mode:NativeMode,pub uv_set:u32,
    pub section_axis:usize,pub section_position:f32,pub selected:Option<String>,
    pub isolation:Vec<(usize,Option<usize>)>,pub time:f64,pub animation:Option<usize>,pub loop_animation:bool,legacy:bool,
    pub camera:Option<NativeCamera>,pub lighting:NativeLighting,pub background:Option<[u8;4]>,lighting_explicit:bool,
    directional_shadow:Option<directional_shadow::Policy>,
    observer_disabled_normal_map:Option<usize>,
    authored_camera_node:Option<usize>,
    exact_material_step_time:Option<[u64;2]>,
}
impl Default for NativeView{
    fn default()->Self{Self{yaw:0.35,pitch:0.15,zoom:1.,mode:NativeMode::Surface,uv_set:0,
        section_axis:1,section_position:0.5,selected:None,isolation:vec![],time:0.,animation:None,loop_animation:true,legacy:false,
        camera:None,lighting:NativeLighting::default(),background:None,lighting_explicit:false,directional_shadow:None,observer_disabled_normal_map:None,authored_camera_node:None,exact_material_step_time:None}}
}
impl NativeView{
    pub fn from_value(v:&Value)->Result<Self>{
        let mut out=Self::default();
        let scalar=|name:&str,default:f32|->Result<f32>{
            v.get(name).map_or(Ok(default),|v|v.as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).map(|n|n as f32).ok_or_else(||format!("E_TYPE: camera {name}").into()))
        };
        out.yaw=scalar("yaw",out.yaw)?;out.pitch=scalar("pitch",out.pitch)?;out.zoom=scalar("zoom",out.zoom)?;
        if out.pitch.abs()>1.55||!(0.1..=20.).contains(&out.zoom){return Err("E_RANGE: camera pitch or zoom".into());}
        out.mode=match v["mode"].as_str().unwrap_or("surface"){
            "surface"=>NativeMode::Surface,"material"=>NativeMode::Material,"topology"=>NativeMode::Topology,"uv"=>NativeMode::Uv,"cross-section"=>NativeMode::CrossSection,
            _=>return Err("E_UNSUPPORTED: native mesh view".into()),
        };
        out.uv_set=u32::try_from(v["uvSet"].as_u64().unwrap_or(0))?;
        out.section_axis=match v["sectionAxis"].as_str().unwrap_or("y"){"x"=>0,"y"=>1,"z"=>2,_=>return Err("E_TYPE: cross-section axis".into())};
        out.section_position=scalar("sectionPosition",out.section_position)?;
        if !(0.0..=1.0).contains(&out.section_position){return Err("E_RANGE: cross-section position".into());}
        out.selected=v["feature"].as_str().map(str::to_owned);
        out.time=v.get("time").map_or(Ok(0.0),|v|v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: finite native animation time"))?;
        if out.time<0.||out.time>1e12{return Err("E_RANGE: native animation time".into());}
        out.animation=v.get("animation").filter(|v|!v.is_null()).map(|v|->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: animation index")?)?)}).transpose()?;
        out.loop_animation=v["loopAnimation"]!=false;
        out.camera=v.get("camera").filter(|v|!v.is_null()).map(NativeCamera::from_value).transpose()?;
        out.authored_camera_node=v.get("authoredCameraNode").filter(|v|!v.is_null()).map(|v|->Result<usize>{
            Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual authored camera node")?)?)
        }).transpose()?;
        if out.authored_camera_node.is_some()&&out.camera.is_some(){
            return Err("E_SCOPE: select the original camera node or an explicit viewport override, not both".into());
        }
        if let Some(lighting)=v.get("lighting"){
            out.lighting=NativeLighting::from_value(lighting)?;
            out.directional_shadow=lighting.get("directionalShadow").filter(|v|!v.is_null()).map(directional_shadow::Policy::read).transpose()?;
            out.lighting_explicit=v["lightingAuthority"]!="portable-asset";
        }
        if let Some(background)=v.get("background").filter(|v|!v.is_null()){
            let values=background.as_array().filter(|a|a.len()==4).ok_or("E_TYPE: explicit RGBA background")?;let mut rgba=[0;4];
            for(k,value)in values.iter().enumerate(){rgba[k]=u8::try_from(value.as_u64().ok_or("E_TYPE: background byte")?)?;}out.background=Some(rgba);
        }
        if let Some(isolation)=v["isolation"].as_array(){
            if isolation.len()>1024{return Err("E_LIMIT: isolated mesh regions".into());}
            for item in isolation{
                let node=item.as_u64().or_else(||item["node"].as_u64()).ok_or("E_TYPE: isolated node")?;
                let primitive=item.get("primitive").filter(|p|!p.is_null()).map(|p|p.as_u64().ok_or("E_TYPE: isolated primitive")).transpose()?;
                out.isolation.push((usize::try_from(node)?,primitive.map(usize::try_from).transpose()?));
            }
        }else if v.get("isolation").is_some(){return Err("E_TYPE: isolation array".into());}
        Ok(out)
    }
    pub(crate) fn without_observed_normal_map(mut self,slot:usize)->Self{
        self.observer_disabled_normal_map=Some(slot);self
    }
    pub fn value(&self)->Value{
        let mut lighting=self.lighting.value();
        if let Some(shadow)=self.directional_shadow{lighting["directionalShadow"]=shadow.value();}
        let mut out=json!({"yaw":self.yaw,"pitch":self.pitch,"zoom":self.zoom,
        "mode":match self.mode{NativeMode::Surface=>"surface",NativeMode::Material=>"material",NativeMode::Topology=>"topology",NativeMode::Uv=>"uv",NativeMode::CrossSection=>"cross-section"},
        "uvSet":self.uv_set,"sectionAxis":(["x","y","z"][self.section_axis]),"sectionPosition":self.section_position,
        "feature":self.selected,"isolation":self.isolation.iter().map(|(node,primitive)|json!({"node":node,"primitive":primitive})).collect::<Vec<_>>(),
        "time":self.time,"animation":self.animation,"loopAnimation":self.loop_animation,
        "camera":self.camera.as_ref().map(NativeCamera::value),"lighting":lighting,
        "lightingAuthority":if self.lighting.ordinary_authored{"original-glb-punctual"}else if self.lighting_explicit{"viewer-override"}else{"portable-asset"},"background":self.background});
        if let Some(slot)=self.observer_disabled_normal_map{out["observerDisabledNormalMapSlot"]=json!(slot);}
        if let Some(node)=self.authored_camera_node{
            out[if self.camera.is_none(){"authoredCameraNode"}else{"resolvedAuthoredCameraNode"}]=json!(node);
        }
        out
    }
    fn includes(&self,instance:&Instance)->bool{self.isolation.is_empty()||self.isolation.iter().any(|(node,primitive)|*node==instance.node&&primitive.is_none_or(|p|p==instance.primitive))}
}

struct Camera{eye:V3,right:V3,up:V3,forward:V3,scale:f32,width:u32,height:u32,near:f32,far:f32,orthographic:bool,active_aperture:[u32;4]}
impl Camera{
    fn new(bounds:[V3;2],width:u32,height:u32,yaw:f32)->Result<Self>{
        let extent=sub(bounds[1],bounds[0]);let center=add(bounds[0],mul(extent,0.5));let radius=extent[0].hypot(extent[1]).hypot(extent[2])*0.5;
        let distance=radius*3.1;let eye=add(center,[yaw.sin()*distance,distance*0.22,yaw.cos()*distance]);
        if !radius.is_finite()||radius<=0.||eye.iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: camera coordinate range".into());}
        let forward=norm(sub(center,eye));let right=norm(cross(forward,[0.,1.,0.]));let up=cross(right,forward);
        Ok(Self{eye,right,up,forward,scale:(width.min(height)as f32)*0.5/(22.5f32.to_radians().tan()),width,height,near:(radius*1e-6).max(f32::MIN_POSITIVE),far:f32::MAX,orthographic:false,active_aperture:[0,0,width,height]})
    }
    fn configured(bounds:[V3;2],width:u32,height:u32,view:&NativeView)->Result<Self>{
        if let Some(camera)=&view.camera{
            let (right,up,forward)=if let Some(right)=camera.sampled_right{
                (right,camera.up,camera.fixed_look_direction.ok_or("E_BINDING: sampled camera basis lacks forward axis")?)
            }else{
                let forward=norm(camera.fixed_look_direction.unwrap_or_else(||sub(camera.target,camera.position)));
                let right=norm(cross(forward,camera.up));(right,cross(right,forward),forward)
            };
            let w=width as f32;let h=height as f32;
            let (fitted_width,fitted_height)=if let Some(aspect)=camera.authored_aspect{
                if w/h>aspect{(h*aspect,h)}else{(w,w/aspect)}
            }else{(w,h)};
            let clipping=|extent:f32,full:f32|{
                let start=((full-extent)*0.5-0.5).ceil().max(0.)as u32;
                let end=((full+extent)*0.5-0.5).ceil().min(full)as u32;
                [start,end]
            };
            let [left,right_edge]=clipping(fitted_width,w);let [top,bottom]=clipping(fitted_height,h);
            if left>=right_edge||top>=bottom{return Err("E_MATERIALIZATION: authored optical aperture is subpixel at this viewport".into());}
            let scale=if let Some(height_world)=camera.orthographic_height{fitted_height/height_world}
                else if camera.animated_perspective{crate::scene_camera_dolly::lens_scale(height,camera.vertical_fov_degrees)?}
                else{fitted_height*0.5/((camera.vertical_fov_degrees*0.5).to_radians().tan())};
            if !scale.is_finite()||scale<=0.{return Err("E_NUMERIC: camera projection scale".into());}
            return Ok(Self{eye:camera.position,right,up,forward,scale,width,height,near:camera.near,far:camera.far,orthographic:camera.orthographic_height.is_some(),active_aperture:[left,top,right_edge,bottom]});
        }
        let extent=sub(bounds[1],bounds[0]);let center=add(bounds[0],mul(extent,0.5));
        let radius=extent[0].hypot(extent[1]).hypot(extent[2])*0.5;
        let distance=radius*3.1/view.zoom;
        let eye=add(center,[view.yaw.sin()*view.pitch.cos()*distance,view.pitch.sin()*distance,view.yaw.cos()*view.pitch.cos()*distance]);
        if !radius.is_finite()||radius<=0.||eye.iter().any(|v|!v.is_finite()){return Err("E_MATERIALIZATION: camera coordinate range".into());}
        let forward=norm(sub(center,eye));let right=norm(cross(forward,[0.,1.,0.]));let up=cross(right,forward);
        Ok(Self{eye,right,up,forward,scale:(width.min(height)as f32)*0.5/(22.5f32.to_radians().tan()),width,height,near:(radius*1e-6).max(f32::MIN_POSITIVE),far:f32::MAX,orthographic:false,active_aperture:[0,0,width,height]})
    }
    fn volume_ray_basis(&self)->Result<[[f64;3];3]>{
        // Inverse of the actual retained projection basis. Do not assume
        // the independently rounded camera axes are exactly orthogonal.
        let [x,y,z]=[self.right,self.up,self.forward].map(|row|row.map(f64::from));
        let cross=|a:[f64;3],v:[f64;3]|[a[1]*v[2]-a[2]*v[1],a[2]*v[0]-a[0]*v[2],a[0]*v[1]-a[1]*v[0]];
        let xyz=[cross(y,z),cross(z,x),cross(x,y)];
        let det=(0..3).map(|k|x[k]*xyz[0][k]).sum::<f64>();
        if !det.is_finite()||det==0.{return Err("E_BINDING: finite nonsingular actual camera volume ray basis".into());}
        let basis=xyz.map(|axis|axis.map(|v|v/det));
        if basis.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual camera background world ray basis".into());}
        Ok(basis)
    }
    fn background_volume_ray(&self,basis:[[f64;3];3],x:u32,y:u32)->([f64;3],[f64;3]){
        let u=(f64::from(x)+0.5-f64::from(self.width)*0.5)/f64::from(self.scale);
        let v=(f64::from(self.height)*0.5-f64::from(y)-0.5)/f64::from(self.scale);
        let offset=std::array::from_fn::<_,3,_>(|axis|basis[0][axis]*u+basis[1][axis]*v);
        if self.orthographic{
            (std::array::from_fn(|axis|f64::from(self.eye[axis])+offset[axis]),basis[2])
        }else{(self.eye.map(f64::from),std::array::from_fn(|axis|basis[2][axis]+offset[axis]))}
    }
    fn project(&self,world:V3,normal:V3)->Option<Screen>{let p=sub(world,self.eye);let depth=dot(p,self.forward);
        if !depth.is_finite()||(if self.orthographic{depth<0.}else{depth<=0.}){return None;}
        let inverse=if self.orthographic{1.}else{1./depth};let xy=[self.width as f32*0.5+self.scale*dot(p,self.right)*inverse,self.height as f32*0.5-self.scale*dot(p,self.up)*inverse];
        if xy.iter().any(|n|!n.is_finite()){return None;}
        Some(Screen{xy,inverse_depth:inverse,camera_depth:depth,world,normal})}
    fn clipped(&self,vertices:[Screen;3])->Result<Vec<([Screen;3],[[f32;3];3])>>{
        let mut polygon=vertices.into_iter().enumerate().map(|(i,screen)|(screen.world,screen.normal,std::array::from_fn(|k|if i==k{1.}else{0.}))).collect::<Vec<_>>();
        for(plane,keep_greater)in[(self.near,true),(self.far,false)]{
            if plane.is_infinite(){continue;}
            let mut next=Vec::with_capacity(6);
            for index in 0..polygon.len(){let a=polygon[index];let z=polygon[(index+1)%polygon.len()];
                let da=f64::from(dot(sub(a.0,self.eye),self.forward))-f64::from(plane);let dz=f64::from(dot(sub(z.0,self.eye),self.forward))-f64::from(plane);
                if !da.is_finite()||!dz.is_finite(){return Err("E_NUMERIC: camera clipping distance".into());}
                let inside_a=if keep_greater{da>=0.}else{da<=0.};let inside_z=if keep_greater{dz>=0.}else{dz<=0.};
                if inside_a{next.push(a);}
                if inside_a!=inside_z{let t=da/(da-dz);let blend=|left:V3,right:V3|std::array::from_fn(|k|(f64::from(left[k])*(1.-t)+f64::from(right[k])*t)as f32);
                    next.push((blend(a.0,z.0),blend(a.1,z.1),blend(a.2,z.2)));}
            }
            if next.len()>6{return Err("E_INTERNAL: bounded camera clipping polygon".into());}polygon=next;
        }
        let mut triangles=Vec::with_capacity(4);
        for i in 1..polygon.len().saturating_sub(1){let points=[polygon[0],polygon[i],polygon[i+1]];
            let screens=points.map(|v|self.project(v.0,v.1));let[Some(a),Some(b),Some(c)]=screens else{return Err("E_NUMERIC: clipped camera projection extent".into());};
            triangles.push(([a,b,c],points.map(|v|v.2)));
        }Ok(triangles)
    }
}
pub(crate) fn production_rotating_axes([right,up,back]:[[f64;3];3])->[[f64;3];3]{
    [right,up,back.map(|x|-x)].map(|v|v.map(|x|f64::from(x as f32)))
}
pub(crate) fn production_camera_basis(value:&Value)->Result<[[f32;3];3]>{
    let camera=NativeCamera::from_value(value)?;
    let view=NativeView{camera:Some(camera),..NativeView::default()};
    let c=Camera::configured([[0.;3];2],1,1,&view)?;
    Ok([c.right,c.up,c.forward])
}
/// Bind the explicit surface projection used by the production viewport.
pub(crate) struct EventCamera{
    pub eye:[f64;3],pub right:[f64;3],pub up:[f64;3],pub forward:[f64;3],
    pub scale:f64,pub near:f64,pub far:f64,pub width:f64,pub height:f64,pub vertical_fov_degrees:f32,pub orthographic:bool,
}
pub(crate) fn event_camera(view:&Value,extent:&Value)->Result<EventCamera>{
    let view=NativeView::from_value(view)?;
    let explicit=view.camera.as_ref().ok_or("E_SCOPE: continuous spatial visibility requires the actual explicit native camera")?;
    if view.mode!=NativeMode::Surface||!view.isolation.is_empty(){
        return Err("E_SCOPE: continuous spatial visibility requires the same unisolated surface view".into());
    }
    let extent=extent.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual spatial visibility viewport extent")?;
    let width=u32::try_from(extent[0].as_u64().ok_or("E_TYPE: actual visibility viewport width")?)?;
    let height=u32::try_from(extent[1].as_u64().ok_or("E_TYPE: actual visibility viewport height")?)?;
    if width==0||height==0||explicit.near<=0.||f64::from(width as f32)!=f64::from(width)||f64::from(height as f32)!=f64::from(height){
        return Err("E_TYPE: positive projection-exact viewport extent and camera near plane".into());
    }
    let actual=Camera::configured([[0.;3];2],width,height,&view)?;
    if !actual.scale.is_finite()||actual.scale<=0.{return Err("E_RANGE: finite positive production viewport scale".into());}
    Ok(EventCamera{eye:actual.eye.map(f64::from),right:actual.right.map(f64::from),up:actual.up.map(f64::from),
        forward:actual.forward.map(f64::from),scale:f64::from(actual.scale),near:f64::from(actual.near),far:f64::from(actual.far),
        width:f64::from(width),height:f64::from(height),vertical_fov_degrees:explicit.vertical_fov_degrees,orthographic:actual.orthographic})
}
fn edge(a:[f32;2],b:[f32;2],p:[f32;2])->f32{(p[0]-a[0])*(b[1]-a[1])-(p[1]-a[1])*(b[0]-a[0])}
struct Rendered{rgba:Vec<u8>,depth:Vec<f32>,ids:Vec<u32>,front_opacity:Vec<u8>,faces:Vec<(u32,usize)>,width:u32,height:u32,work:u64,
    light_transport:Option<directional_shadow::Observation>}
struct Transparent{pixel:usize,depth:f32,color:[u8;4],face:u32}
fn render(asset:&Asset,width:u32,height:u32,yaw:f32,budget:&RenderBudget,c:&AtomicBool)->Result<Rendered>{
    render_native(asset,width,height,&NativeView{yaw,legacy:true,..NativeView::default()},budget,c)
}
fn render_native(asset:&Asset,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool)->Result<Rendered>{
    let mut work=0;
    render_native_observed(asset,width,height,view,budget,c,1,&mut work)
}
// Exact Asterion semantic selection is a native face address, not a
// display-only highlight for every triangle of the named component.
struct SemanticMarks(BTreeMap<(usize,Option<usize>),Option<BTreeSet<usize>>>);
impl SemanticMarks{
    fn selection(asset:&Asset,selected:Option<&str>,work:&mut u64,limit:u64,c:&AtomicBool)->Result<Self>{
        let mut catalog=BTreeMap::new();
        let Some(selected)=selected else{return Ok(Self(catalog))};
        for binding in asset.bindings.as_array().ok_or("E_TYPE: native semantic selection catalog")?{
            check(c)?;
            *work=work.checked_add(128).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: native semantic highlight indexing")?;
            if binding["target"]!=selected{continue;}
            let node=usize::try_from(binding["node"].as_u64().ok_or("E_BINDING: actual semantic selection node")?)?;
            let optional=|field:&str|->Result<Option<usize>>{
                binding.get(field).filter(|v|!v.is_null()).map(|v|->
                    Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_BINDING: actual semantic selection index")?)?)}).transpose()
            };
            let primitive=optional("primitive")?;
            let triangle=optional("triangle")?;
            let entry=catalog.entry((node,primitive)).or_insert_with(||Some(BTreeSet::new()));
            if let Some(triangle)=triangle{
                if let Some(faces)=entry{faces.insert(triangle);}
            }else{*entry=None;}
        }
        Ok(Self(catalog))
    }
    fn contains(&self,node:usize,primitive:usize,triangle:usize)->bool{
        [None,Some(primitive)].into_iter().any(|id|self.0.get(&(node,id))
            .is_some_and(|scope|scope.as_ref().is_none_or(|faces|faces.contains(&triangle))))
    }
}
fn render_native_observed(asset:&Asset,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool,fragment_cost:u64,work:&mut u64)->Result<Rendered>{
    if fragment_cost==0{return Err("E_LIMIT: positive cost per raster fragment".into());}
    if asset.description["renderSupported"]!=true{return Err(format!("E_CAPABILITY: unsupported glTF features {}",asset.description["unsupported"]).into());}
    let lighting=&asset.description["portableDirectionalLighting"];
    let lit;
    let view=if !view.lighting_explicit&&!lighting.is_null(){
        let mut native=view.clone();
        native.lighting=NativeLighting::from_portable_value(lighting,view)?;
        lit=native;&lit
    }else{view};
    let count=(width as usize).checked_mul(height as usize).filter(|n|*n>0&&*n<=u32::MAX as usize/4).ok_or("E_LIMIT: asset viewport address extent")?;
    let mut retained=RetainedScene(0);retained.asset(asset)?;let resident=usize::try_from(retained.0)?;
    let transformed=asset.instances.iter().map(|i|i.geometry.positions.len()).max().unwrap_or(0).checked_mul(std::mem::size_of::<Option<Screen>>()).ok_or("E_LIMIT: transformed vertex memory")?;
    let semantic_bytes=if view.selected.is_some(){
        asset.bindings.as_array().ok_or("E_TYPE: native semantic selection catalog")?.len()
            .checked_mul(768).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: retained indexed semantic marks")?
    }else{0};
    let fixed=resident.checked_add(count.checked_mul(13).ok_or("E_LIMIT: raster buffers and front-fragment opacity")?).and_then(|n|n.checked_add(transformed))
        .and_then(|n|n.checked_add(semantic_bytes)).and_then(|n|n.checked_add(asset.instances.len()*std::mem::size_of::<(u32,usize)>()))
        .filter(|n|*n<=budget.decoded_bytes).ok_or("E_LIMIT: aggregate native view memory")?;
    let marks=SemanticMarks::selection(asset,view.selected.as_deref(),work,budget.fragment_work,c)?;
    // Transparent fragments and exact ray scratch can coexist. Admit
    // disjoint pools rather than counting only the resident shadow tree.
    let active_shadow=view.directional_shadow.filter(|_|view.mode==NativeMode::Surface);
    if view.mode==NativeMode::Surface&&active_shadow.is_none()&&asset.materials.iter().any(|v|v.volume_absorption.is_some()||v.dielectric_slab.is_some()){
        return Err("E_SCOPE: actual volume or angular dielectric appearance needs its signed native transport view".into());
    }
    let shadow_bytes=if active_shadow.is_some(){(budget.decoded_bytes-fixed)/2}else{0};
    let mut shadow=active_shadow.map(|policy|directional_shadow::Shadow::new(asset,view,policy,
        shadow_bytes,work,budget.fragment_work,c)).transpose()?;
    let mut rgba=vec![0u8;count*4];for y in 0..height{let t=y as f32/height as f32;
        for pixel in rgba[(y*width*4)as usize..((y+1)*width*4)as usize].chunks_exact_mut(4){pixel.copy_from_slice(&view.background.unwrap_or([(24.+t*9.)as u8,(31.+t*10.)as u8,(43.+t*14.)as u8,255]));}}
    let mut depth=vec![f32::INFINITY;count];let mut ids=vec![u32::MAX;count];let mut front_opacity=vec![0u8;count];let mut faces=vec![];let mut face_id=0u32;
    let mut transparent=Vec::<Transparent>::new();
    let transparent_limit=(budget.decoded_bytes-fixed-shadow_bytes)/std::mem::size_of::<Transparent>();
    if view.mode==NativeMode::Uv&&!asset.instances.iter().any(|i|view.includes(i)&&i.geometry.uvs.contains_key(&view.uv_set)){
        return Err("E_UNAVAILABLE: requested UV set in selected surfaces".into());
    }
    let camera=if view.legacy{Camera::new(asset.bounds,width,height,view.yaw)?}else{Camera::configured(asset.bounds,width,height,view)?};
    for (instance_index,instance) in asset.instances.iter().enumerate(){
        check(c)?;
        if !view.includes(instance){continue;}
        if view.mode==NativeMode::Uv&&!instance.geometry.uvs.contains_key(&view.uv_set){continue;}
        faces.push((face_id,instance_index));let geometry=&instance.geometry;
        let mut transformed=Vec::with_capacity(geometry.positions.len());
        for (i,p) in geometry.positions.iter().enumerate(){if i%4096==0{check(c)?;}
            let world=position(instance.world,*p);let normal=geometry.normals.as_ref().map_or([0.;3],|n|transformed_normal(instance.normal,n[i]));
            if view.mode==NativeMode::Uv{
                let uv=geometry.uvs.get(&view.uv_set).ok_or("E_UNAVAILABLE: requested UV set")?[i];
                transformed.push(Some(Screen{xy:[16.+uv[0]*(width as f32-32.),16.+(1.-uv[1])*(height as f32-32.)],inverse_depth:1.,camera_depth:1.,world,normal}));
            }else{
                // World attributes survive even when a vertex is behind the
                // eye; the actual triangle is clipped before projection.
                transformed.push(Some(Screen{xy:[0.;2],inverse_depth:0.,camera_depth:dot(sub(world,camera.eye),camera.forward),world,normal}));
            }}
        let w=instance.world;let mirror=dot([w[0][0],w[0][1],w[0][2]],cross([w[1][0],w[1][1],w[1][2]],[w[2][0],w[2][1],w[2][2]]))<0.;
        for (triangle_index,indices) in geometry.triangles.iter().enumerate(){
            if triangle_index%128==0{check(c)?;}let current=face_id;face_id=face_id.checked_add(1).ok_or("E_LIMIT: face identity")?;
            let selected=if marks.0.is_empty(){false}else{
                *work=work.checked_add(64).filter(|v|*v<=budget.fragment_work).ok_or("E_RESOURCE_EXHAUSTED: native triangle selection lookup")?;
                marks.contains(instance.node,instance.primitive,triangle_index)
            };
            let indices=indices.map(|i|i as usize);let points=indices.map(|i|transformed[i]);
            let [Some(a),Some(b),Some(d)]=points else{continue};let mut source_screen=[a,b,d];
            if geometry.normals.is_none(){let p=indices.map(|i|geometry.positions[i]);let normal=transformed_normal(instance.normal,norm(cross(sub(p[1],p[0]),sub(p[2],p[0]))));for s in &mut source_screen{s.normal=normal;}}
            let projections=if view.mode==NativeMode::Uv{vec![(source_screen,[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]])]}else{camera.clipped(source_screen)?};
            for(screen,basis)in projections{let[a,b,d]=screen;
            let area=edge(a.xy,b.xy,d.xy);if !area.is_finite()||area.abs()<1e-6{continue;}
            let material=instance.face_material(triangle_index);
            let front=(area>0.)^mirror;if !front&&!asset.materials[material].double_sided&&view.mode!=NativeMode::Uv&&view.mode!=NativeMode::CrossSection{continue;}
            let [left,top,right,bottom]=if view.mode==NativeMode::Uv{[0,0,width,height]}else{camera.active_aperture};
            let minx=a.xy[0].min(b.xy[0]).min(d.xy[0]).floor().max(left as f32)as u32;let maxx=a.xy[0].max(b.xy[0]).max(d.xy[0]).ceil().min(right as f32)as u32;
            let miny=a.xy[1].min(b.xy[1]).min(d.xy[1]).floor().max(top as f32)as u32;let maxy=a.xy[1].max(b.xy[1]).max(d.xy[1]).ceil().min(bottom as f32)as u32;
            if minx>=maxx||miny>=maxy{continue;}
            let width_work=u64::from(maxx-minx);
            let box_work=(width_work*u64::from(maxy-miny)).checked_mul(fragment_cost).ok_or("E_LIMIT: asset raster work")?;
            work.checked_add(box_work).filter(|n|*n<=budget.fragment_work).ok_or("E_LIMIT: asset raster work")?;
            let derivative_x=[(d.xy[1]-b.xy[1])/area,(a.xy[1]-d.xy[1])/area,(b.xy[1]-a.xy[1])/area];
            let derivative_y=[(b.xy[0]-d.xy[0])/area,(d.xy[0]-a.xy[0])/area,(a.xy[0]-b.xy[0])/area];
            let triangle=Triangle{screen,indices,geometry,instance,material,derivative_x,derivative_y,front,basis};
            for y in miny..maxy{if y%32==0{check(c)?;}for x in minx..maxx{
                // Ray-kernel and other independently metered work already uses
                // the shared units; only a raster candidate pays the fragment tariff.
                *work=work.checked_add(fragment_cost).filter(|n|*n<=budget.fragment_work)
                    .ok_or("E_LIMIT: actual native visible raster work")?;
                let p=[x as f32+0.5,y as f32+0.5];let lambda=[edge(b.xy,d.xy,p)/area,edge(d.xy,a.xy,p)/area,edge(a.xy,b.xy,p)/area];
                if lambda.iter().any(|v|*v< -1e-6){continue;}
                let inverse=(0..3).map(|i|lambda[i]*screen[i].inverse_depth).sum::<f32>();let z=if camera.orthographic{(0..3).map(|i|lambda[i]*screen[i].camera_depth).sum::<f32>()}else{1./inverse};let at=(y*width+x)as usize;
                if !z.is_finite()||z>=depth[at]{continue;}let weights=std::array::from_fn(|i|lambda[i]*screen[i].inverse_depth/inverse);
                let world:V3=std::array::from_fn(|k|(0..3).map(|i|screen[i].world[k]*weights[i]).sum());
                if view.mode==NativeMode::CrossSection{
                    let cut=asset.bounds[0][view.section_axis]+view.section_position*(asset.bounds[1][view.section_axis]-asset.bounds[0][view.section_axis]);
                    if world[view.section_axis]>cut{continue;}
                }
                let (camera_transmission,camera_scattering)=if let Some(shadow)=&mut shadow{
                    if asset.materials[material].volume_absorption.is_some()||asset.materials[material].dielectric_slab.is_some(){([1.;3],[0.;3])}else{
                        let (direction,parameter)=if camera.orthographic{
                            (camera.forward.map(|v|-f64::from(v)),f64::from(z))
                        }else{(std::array::from_fn(|k|f64::from(camera.eye[k])-f64::from(world[k])),1.)};
                        if shadow.has_camera_scattering(){
                            let origin=if camera.orthographic{
                                std::array::from_fn(|k|direction[k].mul_add(parameter,f64::from(world[k])))
                            }else{camera.eye.map(f64::from)};
                            shadow.camera_participating(asset,&view.lighting,origin,direction.map(|v|-v),parameter,
                                work,budget.fragment_work,c)?
                        }else{
                            (shadow.camera_transmission(world,direction,parameter,work,budget.fragment_work,c)?,[0.;3])
                        }
                    }
                }else{([1.;3],[0.;3])};
                let native_diffuse=if matches!(view.mode,NativeMode::Surface|NativeMode::Material){
                    if let Some(law)=&asset.materials[material].diffuse_reflectance{
                        *work=work.checked_add(law.sample_work()).filter(|v|*v<=budget.fragment_work)
                            .ok_or("E_LIMIT: actual native visible diffuse chart work")?;
                        let actual=std::array::from_fn(|i|(0..3).map(|k|f64::from(triangle.basis[k][i])*f64::from(weights[k])).sum());
                        Some(law.sample(actual)?)
                    }else{None}
                }else{None};
                if let Some(mut color)=shaded(asset,&triangle,weights,lambda,camera.eye,
                    camera.orthographic.then_some(mul(camera.forward,-1.)),&view.lighting,
                    active_shadow.is_some_and(directional_shadow::Policy::has_environment),view.mode==NativeMode::Surface,view.mode==NativeMode::Material,camera_transmission,camera_scattering,native_diffuse,
                    view.observer_disabled_normal_map==Some(material),|point,kind|{
                    match kind{
                        LightingSample::Direct(direction)=>if let Some(shadow)=&mut shadow{
                            shadow.visibility(asset,current,point,direction,work,budget.fragment_work,c)
                        }else{Ok([1.;3])},
                        LightingSample::Positional{direction,distance}=>if let Some(shadow)=&mut shadow{
                            shadow.positional_visibility(asset,current,point,direction,distance,work,budget.fragment_work,c)
                        }else{Ok([1.;3])},
                        LightingSample::DiffuseEnvironment{shading,geometric}=>shadow.as_mut()
                            .ok_or("E_INVARIANT: actual admitted diffuse environment scene")?
                            .diffuse_environment(asset,current,point,shading,geometric,work,budget.fragment_work,c),
                        LightingSample::IdealMirror{outgoing,geometric}=>shadow.as_mut()
                            .ok_or("E_SCOPE: ideal mirrors require the actual admitted native optical surface scene")?
                            .mirror(asset,current,point,outgoing,geometric,work,budget.fragment_work,c),
                        LightingSample::RoughConductor{outgoing,geometric,f0,roughness,axes}=>shadow.as_mut()
                            .ok_or("E_SCOPE: rough conductors require the actual admitted native optical surface scene")?
                            .rough_conductor(asset,current,point,outgoing,geometric,f0,roughness,axes,work,budget.fragment_work,c),
                    }
                })?{
                    if color[3]==0{continue;}
                    let wire=(0..3).any(|i|lambda[i]/derivative_x[i].hypot(derivative_y[i]).max(1e-12)<0.8);
                    if matches!(view.mode,NativeMode::Topology|NativeMode::Uv)&&wire{color=[130,221,205,255];}
                    if selected{for k in 0..3{color[k]=((u16::from(color[k])*3+u16::from([111u8,221,197][k]))/4)as u8;}}
                    if asset.materials[material].blend&&color[3]<255{
                        if transparent.len()>=transparent_limit.min(1_000_000){return Err("E_LIMIT: exact transparent fragment memory".into());}
                        if transparent.len()==transparent.capacity(){let next=transparent.capacity().saturating_add(4096).min(transparent_limit.min(1_000_000));transparent.try_reserve_exact(next-transparent.len())?;}
                        transparent.push(Transparent{pixel:at,depth:z,color,face:current});
                    }else{rgba[at*4..at*4+4].copy_from_slice(&color);depth[at]=z;ids[at]=current;front_opacity[at]=color[3];}
                }
            }}
            }
        }
    }
    if let Some(shadow)=shadow.as_mut().filter(|shadow|shadow.has_camera_background_absorption()){
        if !camera.far.is_finite(){return Err("E_SCOPE: optical background transport requires a finite authored far boundary".into());}
        let basis=camera.volume_ray_basis()?;
        for y in 0..height{for x in 0..width{
            *work=work.checked_add(12).filter(|v|*v<=budget.fragment_work).ok_or("E_LIMIT: actual camera background sample work")?;
            if x%512==0{check(c)?;}
            let i=(y*width+x)as usize;
            if depth[i].is_finite()||rgba[i*4+3]==0{continue;}
            if shadow.has_camera_scattering(){
                let [left,top,right,bottom]=camera.active_aperture;
                if x<left||x>=right||y<top||y>=bottom{continue;}
            }
            let (origin,direction)=camera.background_volume_ray(basis,x,y);
            let (transport,inscattered)=if shadow.has_camera_scattering(){
                shadow.participating_background(asset,&view.lighting,origin,direction,f64::from(camera.far),
                    work,budget.fragment_work,c)?
            }else{
                (shadow.background_transmission(origin,direction,f64::from(camera.far),work,budget.fragment_work,c)?,[0.;3])
            };
            for k in 0..3{
                let target=&mut rgba[i*4+k];
                if transport[k]!=1.||inscattered[k]!=0.{
                    let linear=srgb_decode(f32::from(*target)/255.);
                    let value=(f64::from(linear)*f64::from(transport[k])+inscattered[k]*f64::from(view.lighting.exposure)).clamp(0.,1.);
                    *target=(srgb_encode(value as f32).clamp(0.,1.)*255.).round()as u8;
                }
            }
        }}
    }
    if !transparent.is_empty(){
        check(c)?;let sort_work=(transparent.len() as u64).checked_mul(u64::from(usize::BITS-transparent.len().leading_zeros())).ok_or("E_LIMIT: transparency sort")?;
        *work=work.checked_add(sort_work).filter(|n|*n<=budget.fragment_work).ok_or("E_LIMIT: exact transparency work")?;
        transparent.sort_unstable_by(|a,b|a.pixel.cmp(&b.pixel).then_with(||b.depth.total_cmp(&a.depth)).then_with(||a.face.cmp(&b.face)));
        for(i,fragment)in transparent.iter().enumerate(){if i%4096==0{check(c)?;}
            if fragment.depth>=depth[fragment.pixel]{continue;}let at=fragment.pixel*4;let alpha=f32::from(fragment.color[3])/255.;let behind=f32::from(rgba[at+3])/255.;let output_alpha=alpha+behind*(1.-alpha);
            for k in 0..3{let foreground=srgb_decode(f32::from(fragment.color[k])/255.);let background=srgb_decode(f32::from(rgba[at+k])/255.);
                rgba[at+k]=(srgb_encode((foreground*alpha+background*behind*(1.-alpha))/output_alpha.max(f32::MIN_POSITIVE)).clamp(0.,1.)*255.).round() as u8;}
            rgba[at+3]=(output_alpha.clamp(0.,1.)*255.).round()as u8;
            // Far-to-near order leaves the actually visible nearest surface
            // as the selection target without discarding deeper contributors.
            ids[fragment.pixel]=fragment.face;depth[fragment.pixel]=fragment.depth;front_opacity[fragment.pixel]=fragment.color[3];
        }
    }
    Ok(Rendered{rgba,depth,ids,front_opacity,faces,width,height,work:*work,
        light_transport:shadow.as_ref().map(directional_shadow::Shadow::observation)})
}

/// Same native GLB parser, material renderer and topology used by the legacy
/// host, supplied with verified neutral-file bytes and actual semantic bindings.
pub struct NativeAsset{asset:Arc<Asset>,source:String,retained_expression:Option<expression_surface::Retained>}
pub struct NativeRendered{rendered:Rendered,source:String,view:NativeView,evaluated:Arc<Asset>}
impl NativeRendered{
    pub fn resident_bytes(&self)->Result<u64>{let mut retained=RetainedScene(std::mem::size_of::<Self>()as u64+64);retained.text(&self.source)?;
        retained.rendered(&self.rendered)?;retained.view(&self.view)?;retained.asset(&self.evaluated)?;Ok(retained.0)}
    pub fn rgba(&self)->&[u8]{&self.rendered.rgba}
    /// Camera-forward distance in source world units. Uncovered pixels are
    /// positive infinity and have face ID u32::MAX; they are never fake depth.
    pub fn depth(&self)->&[f32]{&self.rendered.depth}
    pub fn face_ids(&self)->&[u32]{&self.rendered.ids}
    /// Alpha of the actual nearest contributing raster fragment before
    /// compositing. Zero is reserved for pixels with no mesh contributor.
    pub(crate) fn front_fragment_opacity(&self)->&[u8]{&self.rendered.front_opacity}
    pub(crate) fn rendered_surface_count(&self)->usize{self.rendered.faces.len()}
    pub(crate) fn rendered_surface(&self,i:usize)->Option<(u32,usize,usize,&str)>{
        let &(first,index)=self.rendered.faces.get(i)?;
        let instance=self.evaluated.instances.get(index)?;
        Some((first,instance.geometry.triangles.len(),instance.node,&instance.node_name))
    }
    pub(crate) fn rendered_surface_primitive(&self,i:usize)->Option<(u32,usize,usize,usize)>{
        let &(first,index)=self.rendered.faces.get(i)?;
        let instance=self.evaluated.instances.get(index)?;
        Some((first,instance.geometry.triangles.len(),instance.mesh,instance.primitive))
    }
    pub(crate) fn rendered_surface_triangle(&self,draw:usize,face:usize)->Option<[u32;3]>{
        let &(_,index)=self.rendered.faces.get(draw)?;
        self.evaluated.instances.get(index)?.geometry.triangles.get(face).copied()
    }
    /// Small, live record for the exact posed material governing the
    /// selected surface. No texels or package metadata are copied.
    pub(crate) fn material_at(&self,node:usize,primitive:usize,triangle:usize)->Result<Value>{
        let Some(instance)=self.evaluated.instances.iter().find(|row|row.node==node&&row.primitive==primitive)else{return Ok(Value::Null);};
        if triangle>=instance.geometry.triangles.len(){return Ok(Value::Null);}
        let slot=instance.face_material(triangle);
        let material=self.evaluated.materials.get(slot).ok_or("E_INTEGRITY: active selected actual material slot")?;
        let map=|texture:Option<&Texture>|->Result<Value>{
            let Some(texture)=texture else{return Ok(Value::Null);};
            let level=self.evaluated.images.get(texture.image).and_then(|image|image.linear.first())
                .ok_or("E_INTEGRITY: inspected material image is not actually bound")?;
            Ok(json!({"uvSet":texture.texcoord,"width":level.width,"height":level.height}))
        };
        let law=if material.dielectric_slab.is_some(){"native-parallel-dielectric-slab-transmission"}
            else if matches!(material.volume_absorption,Some(volume_absorption::Law::Participating{..})){"native-single-scattering-volume"}
            else if material.volume_absorption.is_some(){"native-absorbing-volume"}else if material.mirror_reflectance.is_some(){"native-ideal-mirror"}
            else if material.rough_conductor.is_some(){"native-rough-conductor"}else if material.diffuse_reflectance.is_some(){"native-lambertian"}
            else if material.unlit{"unlit"}else{"ordinary-metallic-roughness"};
        let ordinary=law=="ordinary-metallic-roughness";
        Ok(json!({"slot":slot,"activeLaw":law,"baseLinearRgba":material.base,"emissiveLinearRgb":material.emissive,
            "metalness":ordinary.then_some(material.metallic),"roughness":(ordinary||material.rough_conductor.is_some()).then_some(material.roughness),
            "dielectricIor":(ordinary&&material.dielectric_ior>=1.).then_some(material.dielectric_ior),
            "dielectricNormalFresnel":ordinary.then_some(material.dielectric_f0),"legacyConstantFresnel":ordinary&&material.dielectric_ior==0.,
            "nativeDielectricSlabTransmission":material.dielectric_slab.map(dielectric_slab::Law::describe),
            "opacityMode":if material.dielectric_slab.is_some(){"native-optical"}else if material.blend{"blend"}
                else if material.mask.is_some(){"mask"}else{"opaque"},
            "maskCutoff":material.mask,"doubleSided":material.double_sided,"baseTexture":map(material.base_texture.as_ref())?,
            "normalTexture":map(material.normal_texture.as_ref().map(|(texture,_)|texture))?,
            "metallicRoughnessTexture":map(material.metal_texture.as_ref())?,
            "occlusionTexture":map(material.occlusion_texture.as_ref().map(|(texture,_)|texture))?,
            "emissiveTexture":map(material.emissive_texture.as_ref())?,
            "standardSpecular":if let Some(value)=&material.specular{
                json!({"strength":value.strength,"linearColor":value.color,"strengthTexture":map(value.strength_map.as_ref())?,
                    "colorTexture":map(value.color_map.as_ref())?})
            }else{Value::Null},
            "standardClearcoat":if let Some(coat)=&material.clearcoat{json!({"weight":coat.weight,"roughness":coat.roughness,
                "weightMap":map(coat.weight_map.as_ref())?,"roughnessMap":map(coat.roughness_map.as_ref())?,
                "normalMap":map(coat.normal.as_ref().map(|(texture,_)|texture))?})
            }else{Value::Null},
            "source":"actual current rendered geometry and posed material; base factors alone do not describe illuminated appearance"}))
    }
    pub fn fragment_work(&self)->u64{self.rendered.work}
    pub fn width(&self)->u32{self.rendered.width}
    pub fn height(&self)->u32{self.rendered.height}
    pub fn view(&self)->Value{self.view.value()}
}
impl NativeAsset{
    pub fn resident_bytes(&self)->Result<u64>{
        let mut total=RetainedScene(std::mem::size_of::<Self>()as u64+64);
        total.text(&self.source)?;total.asset(&self.asset)?;
        total.0.checked_add(u64::try_from(self.retained_expression.as_ref().map_or(0,|v|v.bytes))?)
            .ok_or_else(||"E_LIMIT: cached native expression pose residency".into())
    }
    /// Deterministic host admission units for actual decoded image/mip work.
    /// These are declared conservative units, never measured CPU timings.
    pub fn media_decode_work(&self)->u64{self.asset.description["mediaDecodeWork"].as_u64().unwrap_or(0)}
    pub fn preparation_work(&self)->u64{self.asset.description["preparationWork"].as_u64().unwrap_or(0)}
    /// Direct explicit-mesh representation. No GLB conversion becomes a new
    /// authority; semantic coordinates and the authored material state remain
    /// the source of the viewport and exact picking.
    pub fn from_mesh(value:&Value,origin:Value,budget:&RenderBudget,c:&AtomicBool)->Result<Self>{
        Self::from_mesh_resources(value,origin,budget,&|_,_,_|Err("E_DEPENDENCY: an owned texture requires its scoped resource resolver".into()),c)
    }
    pub fn from_mesh_resources(value:&Value,origin:Value,budget:&RenderBudget,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,c:&AtomicBool)->Result<Self>{
        Self::from_mesh_resources_observed(value,origin,budget,resolve,c,&Cell::new(0))
    }
    pub(crate) fn from_mesh_resources_observed(value:&Value,origin:Value,budget:&RenderBudget,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,
        c:&AtomicBool,work:&Cell<u64>)->Result<Self>{
        check(c)?;let(native_bytes,encoded_bytes)=crate::native_program::canonical_extent(value,budget.decoded_bytes as u64,0)?;
        if native_bytes.checked_mul(2).and_then(|n|n.checked_add(encoded_bytes.checked_mul(2)?)).is_none_or(|n|n>budget.decoded_bytes as u64){return Err("E_LIMIT: native geometry identity scratch".into());}
        let parts=value["parts"].as_array().or_else(||value["components"].as_array()).map(|v|v.iter().collect::<Vec<_>>()).unwrap_or_else(||vec![value]);
        if parts.is_empty()||parts.len()>budget.nodes{return Err("E_LIMIT: explicit mesh parts".into());}
        let identity_work=encoded_bytes.checked_mul(4).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: native scene identity work")?;
        let part_work=|part:&Value|->Result<u64>{
            let vertices=part.get("vertices").or_else(||part.get("positions")).and_then(Value::as_array).ok_or("E_TYPE: explicit positions")?.len();
            let triangles=part.get("faces").or_else(||part.get("triangles")).and_then(Value::as_array).ok_or("E_TYPE: explicit triangle topology")?.len();
            let mut work=(vertices as u64).checked_mul(512)
                .and_then(|n|n.checked_add((triangles as u64).checked_mul(1024)?)).and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: native geometry work")?;
            if let Some(rows)=part["weights"].as_array(){for row in rows{if let Some(row)=row.as_array(){work=work.checked_add((row.len()as u64)
                .checked_mul(128).ok_or("E_LIMIT: native influence work")?).ok_or("E_LIMIT: native skin work")?;}}}
            if let Some(name)=part["material"].as_str(){
                let catalog=value["materials"].as_array().ok_or("E_SCOPE: actual named native material catalog")?;
                let lookup=u64::try_from(name.len())?.checked_add(48)
                    .and_then(|n|n.checked_mul(catalog.len() as u64)).ok_or("E_LIMIT: native named material incidence work")?;
                work=work.checked_add(lookup).ok_or("E_LIMIT: native material preparation work")?;
            }
            Ok(work)
        };
        let has_graph=component_pose::Hierarchy::requested(&parts);
        let graph_allocation=if has_graph{parts.len().checked_mul(512).ok_or("E_LIMIT: native component graph allocation")?}else{0};
        if graph_allocation>budget.decoded_bytes{return Err("E_LIMIT: native component graph resident state".into());}
        let graph_work=if has_graph{parts.iter().try_fold(0u64,|n,part|->Result<u64>{
            check(c)?;n.checked_add(2304).and_then(|n|n.checked_add(part["id"].as_str().map_or(0,|v|v.len()) as u64))
                .and_then(|n|n.checked_add(part["parentComponent"].as_str().map_or(0,|v|v.len()) as u64))
                .ok_or_else(||"E_LIMIT: native component graph workload".into())
        })?}else{0};
        let preparation=parts.iter().try_fold(identity_work.checked_add(graph_work).ok_or("E_LIMIT: native component graph preparation")?,|total,part|->Result<u64>{
            check(c)?;total.checked_add(part_work(part)?).ok_or_else(||"E_LIMIT: native geometry work".into())
        })?;
        let mut admitted=budget.clone();admitted.fragment_work=budget.fragment_work.checked_sub(preparation).ok_or("E_RESOURCE_EXHAUSTED: native scene preparation work")?;
        let budget=&admitted;check(c)?;work.set(identity_work);
        let source=crate::operative::digest("native-explicit-mesh",value)?;
        if has_graph{work.set(work.get().checked_add(graph_work).ok_or("E_LIMIT: native component graph consumed work")?);}
        let graph=component_pose::Hierarchy::read(&parts,&|_|check(c))?;
        let (worlds,attachments)=if let Some(graph)=&graph{
            let mut worlds=vec![IDENTITY;parts.len()];let mut attachments=vec![false;parts.len()];
            for &index in &graph.order{
                check(c)?;let local=dynamic::component_rest_matrix(parts[index])?;
                let world=if let Some(parent)=graph.parents[index]{
                    attachments[index]=true;attachments[parent]=true;matmul(worlds[parent],local)
                }else{local};
                if world.iter().flatten().any(|entry|!entry.is_finite()){return Err("E_RANGE: composed native object transform".into());}
                worlds[index]=world;
            }
            (worlds,attachments)
        }else{(Vec::new(),Vec::new())};
        let mut instances=Vec::new();let mut materials=Vec::new();let mut bounds=[[f32::INFINITY;3],[f32::NEG_INFINITY;3]];let mut bytes=graph_allocation;
        let mut object_nodes=BTreeSet::new();
        let mut vertices=0usize;let mut triangles=0usize;let mut textures=native::Textures::new(resolve,budget,work);let mut identities=BTreeSet::new();
        for (index,part) in parts.iter().enumerate(){
            check(c)?;
            work.set(work.get().checked_add(part_work(part)?).ok_or("E_LIMIT: admitted native component work")?);
            let position_values=part.get("vertices").or_else(||part.get("positions")).ok_or("E_TYPE: explicit positions")?;
            let face_values=part.get("faces").or_else(||part.get("triangles")).ok_or("E_TYPE: explicit triangle topology")?;
            let count=position_values.as_array().ok_or("E_TYPE: explicit positions")?.len();let face_count=face_values.as_array().ok_or("E_TYPE: explicit triangles")?.len();
            vertices=vertices.checked_add(count).filter(|n|*n<=budget.vertices).ok_or("E_LIMIT: explicit vertices")?;
            triangles=triangles.checked_add(face_count).filter(|n|*n<=budget.triangles).ok_or("E_LIMIT: explicit triangles")?;
            let uv_sets=part["uvSets"].as_object().or_else(||part["texcoords"].as_object());
            if part["uvSets"].is_object()&&part["texcoords"].is_object()&&part["uvSets"]!=part["texcoords"]{return Err("E_CONFLICT: native texture-coordinate map aliases differ".into());}
            let uv_alias=part.get("uvs").or_else(||part.get("uv")).filter(|v|!v.is_null());
            let uv_count=uv_sets.map_or(0,|v|v.len()).checked_add(usize::from(uv_alias.is_some())).ok_or("E_LIMIT: UV set count")?;
            let color_values=if part["colors"].is_object(){part["colors"].get("0")}else{part.get("colors").filter(|v|!v.is_null())};
            for key in ["normals","tangents","uvs","uv"]{if let Some(v)=part.get(key).filter(|v|!v.is_null()){if v.as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: explicit attribute extent".into());}}}
            if color_values.is_some_and(|v|v.as_array().is_none_or(|v|v.len()!=count)){return Err("E_SHAPE: native color-set extent".into());}
            if let Some(sets)=part["colors"].as_object(){for(set,values)in sets{let index=set.parse::<u32>()?;if index.to_string()!=*set{return Err("E_IDENTITY: canonical native color set".into());}
                let values=values.as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: native color set vertex extent")?;
                for(index,row)in values.iter().enumerate(){if index%4096==0{check(c)?;}let channels=row.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: native color vector")?;
                    if channels.iter().any(|v|v.as_f64().is_none_or(|v|!v.is_finite()||!(0.0..=1.0).contains(&v))){return Err("E_RANGE: native color set".into());}}}}
            let per_vertex=12usize.checked_add(usize::from(!part["normals"].is_null())*12).and_then(|n|n.checked_add(usize::from(!part["tangents"].is_null())*16))
                .and_then(|n|n.checked_add(usize::from(color_values.is_some())*16)).and_then(|n|n.checked_add(uv_count.checked_mul(8)?)).ok_or("E_LIMIT: explicit vertex attribute bytes")?;
            bytes=bytes.checked_add(count.checked_mul(per_vertex).and_then(|n|n.checked_add(face_count.checked_mul(12)?)).ok_or("E_LIMIT: explicit geometry allocation")?)
                .filter(|n|*n<=budget.decoded_bytes.saturating_sub(textures.bytes)).ok_or("E_LIMIT: explicit decoded bytes")?;
            let authored=&part["reconstructionEvidence"]["semanticAttachments"];
            let restored=&part["editableRoleProvenance"];
            let established=authored["authority"]=="signed-naming-on-actual-two-original-surface-correspondence"&&authored["canonicalFact"]==false;
            let reimported=restored["state"]=="exact-original-face-label-incidence"&&restored["taxonomyAuthority"]==false&&
                restored["originalAcquisitionAuthorityEstablished"]==false&&restored["faceLabels"]==part["faceLabels"];
            let observed_face_roles=if established||reimported{
                let labels=part["faceLabels"].as_array().filter(|v|v.len()==face_count).ok_or("E_BINDING: exact observed face-role incidence")?;
                let role_bytes=face_count.checked_mul(256).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: retained viewport face roles")?;
                bytes=bytes.checked_add(role_bytes).filter(|n|*n<=budget.decoded_bytes.saturating_sub(textures.bytes))
                    .ok_or("E_LIMIT: actual decoded geometry and selected stereo semantics")?;
                let mut ids=Vec::new();ids.try_reserve_exact(face_count)?;
                for (i,label) in labels.iter().enumerate(){
                    if i%1024==0{check(c)?;}
                    ids.push(label.as_str().filter(|s|!s.is_empty()&&s.len()<=128).ok_or("E_BINDING: valid observed face-role label")?.to_owned());
                }
                Some(Arc::new(ids))
            }else{None};
            let positions=native::floats::<3>(position_values,c)?;let faces=native::indices::<3>(face_values,c)?;
            if positions.is_empty()||faces.is_empty()||positions.iter().flatten().any(|n|!n.is_finite())||faces.iter().flatten().any(|i|*i as usize>=positions.len()){
                return Err("E_INTEGRITY: explicit mesh topology or coordinates".into());
            }
            let normals=part.get("normals").filter(|v|!v.is_null()).map(|v|native::floats::<3>(v,c)).transpose()?;
            let tangents=part.get("tangents").filter(|v|!v.is_null()).map(|v|native::floats::<4>(v,c)).transpose()?;
            let colors=color_values.map(|v|native::floats::<4>(v,c)).transpose()?;
            let mut uvs=BTreeMap::new();
            if let Some(sets)=uv_sets{for(set,points)in sets{let index=set.parse::<u32>()?;if index.to_string()!=*set{return Err("E_IDENTITY: canonical native UV set".into());}
                if points.as_array().is_none_or(|v|v.len()!=count){return Err("E_SHAPE: native UV extent".into());}uvs.insert(index,native::floats::<2>(points,c)?);}}
            if let Some(points)=uv_alias{let alias=native::floats::<2>(points,c)?;if let Some(original)=uvs.get(&0){if original!=&alias{return Err("E_CONFLICT: native first UV aliases differ".into());}}else{uvs.insert(0,alias);}}
            for(length,finite)in normals.iter().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite())))
                .chain(tangents.iter().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite()))))
                .chain(colors.iter().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite()))))
                .chain(uvs.values().map(|v|(v.len(),v.iter().flatten().all(|n|n.is_finite())))){
                if length!=positions.len()||!finite{return Err("E_INTEGRITY: explicit attribute extent".into());}
            }
            if normals.as_ref().is_some_and(|v|v.iter().any(|n|dot(*n,*n)<=1e-20))||tangents.as_ref().is_some_and(|v|v.iter().any(|t|t[0]*t[0]+t[1]*t[1]+t[2]*t[2]<=1e-20||(t[3].abs()-1.).abs()>1e-5))||
                colors.as_ref().is_some_and(|v|v.iter().flatten().any(|n|!(0.0..=1.0).contains(n))){return Err("E_INTEGRITY: native normals, tangents or colors".into());}
            let deformation=dynamic::native_deformation(part,count,budget.decoded_bytes.saturating_sub(bytes+textures.bytes),c)?;bytes+=deformation.bytes();
            let source_material=&part["material"];
            let base_slot=native::material_slot(value,source_material,|_|check(c))?;
            let material_value=if let Some(index)=base_slot{&value["materials"][index]}else{source_material};
            let material_residency=2*std::mem::size_of::<Material>()+64;
            bytes=bytes.checked_add(material_residency).filter(|n|*n<=budget.decoded_bytes.saturating_sub(textures.bytes))
                .ok_or("E_LIMIT: retained native material catalog before texture decoding")?;
            let material=textures.material_for(value,material_value,bytes,c)?;
            for tex in material.active_maps(){
                if !uvs.contains_key(&tex.texcoord){return Err("E_MATERIALIZATION: native texture requires its actual UV set".into());}}
            let mat=materials.len();materials.push(material);
            let face_materials=if part["faceMaterials"].is_null(){None}else{
                let assignments=part["faceMaterials"].as_array().filter(|rows|rows.len()==face_count).ok_or("E_SHAPE: complete native face material incidence")?;
                bytes=bytes.checked_add(face_count.checked_mul(96).ok_or("E_LIMIT: face material workspace")?)
                    .filter(|n|*n<=budget.decoded_bytes.saturating_sub(textures.bytes)).ok_or("E_LIMIT: native face material allocation")?;
                let mut local=BTreeMap::new();let mut mapped=Vec::with_capacity(face_count);
                if let Some(base)=base_slot{local.insert(base,mat);}
                for (face,row) in assignments.iter().enumerate(){
                    if face%128==0{check(c)?;}
                    let id=usize::try_from(row.as_u64().ok_or("E_TYPE: actual native face material index")?)?;
                    let resolved=if let Some(&known)=local.get(&id){known}else{
                        bytes=bytes.checked_add(material_residency+256).filter(|n|*n<=budget.decoded_bytes.saturating_sub(textures.bytes))
                            .ok_or("E_LIMIT: native face material catalog")?;
                        let pinned=value["materials"].get(id).ok_or("E_SCOPE: native face material index")?;
                        let material=textures.material_for(value,pinned,bytes,c)?;
                        for tex in material.active_maps(){
                            if !uvs.contains_key(&tex.texcoord){return Err("E_MATERIALIZATION: native face texture requires its actual UV set".into());}
                        }
                        let resolved=materials.len();materials.push(material);local.insert(id,resolved);resolved
                    };
                    mapped.push(resolved);
                }
                Some(mapped)
            };
            let world=if has_graph{worlds[index]}else{dynamic::component_rest_matrix(part)?};
            if attachments.get(index)==Some(&true)&&deformation.has_skin(){
                return Err("E_CONFLICT: explicit object hierarchy cannot parent or be parented by a skinned part".into());
            }
            for p in &positions{let p=position(world,*p);for k in 0..3{bounds[0][k]=bounds[0][k].min(p[k]);bounds[1][k]=bounds[1][k].max(p[k]);}}
            let mut attributes=vec!["POSITION".into()];if normals.is_some(){attributes.push("NORMAL".into());}for set in uvs.keys(){attributes.push(format!("TEXCOORD_{set}"));}
            let geometry=Arc::new(Geometry{positions,normals,tangents,uvs,colors,triangles:faces,attributes,observed_face_roles,deformation});
            let node=part["node"].as_u64().map(usize::try_from).transpose()?.unwrap_or(index);let primitive=part["primitive"].as_u64().map(usize::try_from).transpose()?.unwrap_or(0);
            if node>=budget.nodes||!identities.insert((node,primitive))||has_graph&&!object_nodes.insert(node){return Err("E_IDENTITY: native component node/primitive".into());}
            instances.push(Instance{node,node_name:part["name"].as_str().or_else(||part["id"].as_str()).unwrap_or("Surface").into(),mesh:index,primitive,material:mat,face_materials,geometry,world,normal:normal_matrix(world)?});
        }
        drop(graph);drop(worlds);drop(attachments);drop(object_nodes);
        bytes-=graph_allocation;
        let mut bindings=value["semanticBindings"].as_array().cloned().unwrap_or_default();
        for binding in &mut bindings{if binding["node"].is_null(){let component=binding["component"].as_str().ok_or("E_TYPE: native semantic component")?;let index=parts.iter().position(|p|p["id"]==component).ok_or("E_SCOPE: semantic component")?;binding["node"]=json!(instances[index].node);binding["primitive"]=json!(instances[index].primitive);}
            let node=usize::try_from(binding["node"].as_u64().ok_or("E_TYPE: explicit semantic node")?)?;
            let triangle=binding.get("triangle").filter(|v|!v.is_null()).map(|v|->
                Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: native semantic triangle index")?)?)}).transpose()?;
            if !instances.iter().any(|i|i.node==node&&(binding["primitive"].is_null()||binding["primitive"]==i.primitive)&&
                triangle.is_none_or(|at|at<i.geometry.triangles.len()))||binding["target"].as_str().is_none(){
                return Err("E_SCOPE: explicit semantic binding to an actual native face or component".into());
            }}
        let mut rig_budget=budget.clone();rig_budget.fragment_work=rig_budget.fragment_work.checked_sub(textures.work)
            .ok_or("E_RESOURCE_EXHAUSTED: native rig after texture work")?;
        let rig=dynamic::Rig::native(value,&parts,&instances,&materials,&rig_budget,budget.decoded_bytes.saturating_sub(bytes+textures.bytes),c,work)?.map(Arc::new);
        let mut modes=vec!["surface","material","topology","cross-section"];if instances.iter().any(|i|!i.geometry.uvs.is_empty()){modes.push("uv");}
        let mut description=json!({"address":origin["address"],"revision":origin["revision"],"objectHash":origin["objectHash"],"source":source,
            "renderSupported":true,"renderer":"native-explicit-mesh/1","viewerModes":modes,"vertices":vertices,"triangles":triangles,
            "bounds":bounds,"decodedGeometryBytes":bytes,"decodedImageBytes":textures.bytes,"mediaDecodeWork":textures.work,
            "preparationWork":work.get(),"textures":textures.sources,"semanticBindings":bindings,
            "nodes":instances.iter().map(|i|json!({"index":i.node,"name":i.node_name,"mesh":i.mesh,"transform":i.world})).collect::<Vec<_>>(),
            "components":instances.iter().map(|i|json!({"id":{"node":i.node,"primitive":i.primitive},"node":i.node,"primitive":i.primitive,"label":i.node_name,"uvSets":i.geometry.uvs.keys().collect::<Vec<_>>()})).collect::<Vec<_>>(),
            "primitives":instances.iter().map(|i|json!({"node":i.node,"mesh":i.mesh,"primitive":i.primitive,"material":i.material,"vertices":i.geometry.positions.len(),"triangles":i.geometry.triangles.len(),"attributes":i.geometry.attributes})).collect::<Vec<_>>()});
        if let Some(rig)=&rig{description["animation"]=rig.describe();}
        if !value["timeline"]["coordinateProofBinding"]["expressionPoseComponents"].is_null(){
            description["requiresBoundOriginalExpressionPose"]=Value::Bool(true);
        }
        if let Some(measured)=value.pointer("/extras/asterionMeasuredAbsorption"){
            let id=measured["component"].as_str().ok_or("E_BINDING: actual measured recipient shell identity")?;
            let coefficient=vector3(&measured["inverseMetresLinearRGB"])?;
            let mut shells=parts.iter().zip(&instances).filter(|(part,_)|part["id"].as_str()==Some(id));
            let (_,shell)=shells.next().ok_or("E_BINDING: actual measured component is absent from native inspection")?;
            if measured["schema"]!="asterion.observed-native-homogeneous-absorption/1"||
                measured["exactGeometryPathUsedByRenderer"]!=true||shells.next().is_some()||
                shell.geometry.triangles.iter().enumerate().any(|(face,_)|
                    materials[shell.face_material(face)].volume_absorption!=Some(volume_absorption::Law::Homogeneous(coefficient))){
                return Err("E_BINDING: native measured-volume inspection must name the exact retained qualified optical material".into());
            }
            let preview=&measured["renderLighting"];
            NativeLighting::from_value(preview)?;
            let shadow=directional_shadow::Policy::read(&preview["directionalShadow"])?;
            if preview["directionalShadow"]["volumeAbsorption"]!=measured["nativeVolumePolicy"]||
                preview["directionalShadow"]["attenuateCameraBackground"]!=true{
                return Err("E_BINDING: native inspection must retain its calibrated straight-through volume policy".into());
            }
            description["measuredNativeVolumePreview"]=json!({"ambient":preview["ambient"],"directional":preview["directional"],
                "exposure":preview["exposure"],"toneMap":preview["toneMap"],"directionalShadow":shadow.value()});
        }
        if let Some(measured)=value.pointer("/extras/asterionMeasuredAffineAbsorption"){
            if description.get("measuredNativeVolumePreview").is_some(){
                return Err("E_CONFLICT: native viewport cannot silently substitute one measured absorbing law for another".into());
            }
            let id=measured["component"].as_str().ok_or("E_BINDING: actual measured affine recipient shell identity")?;
            let law=&measured["actualNativeVolumeAbsorption"];
            let base=vector3(&law["inverseMetresLinearRGB"])?;
            let origin=vector3(&law["originWorldMetres"])?;
            let g=law["gradientInverseSquareMetresLinearRGB"].as_array().filter(|v|v.len()==3)
                .ok_or("E_BINDING: complete measured affine volume gradient")?;
            let gradients=[vector3(&g[0])?,vector3(&g[1])?,vector3(&g[2])?];
            let mut shells=parts.iter().zip(&instances).filter(|(part,_)|part["id"].as_str()==Some(id));
            let (_,shell)=shells.next().ok_or("E_BINDING: measured affine absorber is absent from native inspection")?;
            if measured["schema"]!="asterion.observed-native-affine-absorption/1"||measured["worldChordMomentRank"]!=4||
                measured["heldoutUsedForFitting"]!=false||measured["exactGeometryPathUsedByRenderer"]!=true||
                law["schema"]!="asterion.native-world-affine-absorption-coefficient/1"||shells.next().is_some()||
                shell.geometry.triangles.iter().enumerate().any(|(face,_)|
                    materials[shell.face_material(face)].volume_absorption!=Some(volume_absorption::Law::Affine{base,origin,gradients})){
                return Err("E_BINDING: measured native affine preview needs the actual observed material on its exact shell".into());
            }
            let light=&measured["renderLighting"];NativeLighting::from_value(light)?;
            let shadow=directional_shadow::Policy::read(&light["directionalShadow"])?;
            if light["directionalShadow"]["volumeAbsorption"]!=measured["nativeVolumePolicy"]||
                light["directionalShadow"]["attenuateCameraBackground"]!=true||
                measured["nativeVolumePolicy"]["schema"]!="asterion.native-posed-affine-absorption/1"{
                return Err("E_BINDING: measured affine preview changed its calibrated world chord policy".into());
            }
            description["measuredNativeVolumePreview"]=json!({"ambient":light["ambient"],"directional":light["directional"],
                "exposure":light["exposure"],"toneMap":light["toneMap"],"directionalShadow":shadow.value()});
            let actual=volume_absorption::posed_boundary_digest(shell,c)?;
            if measured["actualWorldBoundarySha256"]!=actual.as_str(){
                return Err("E_BINDING: actual measured affine boundary coordinates changed from the metered specimen".into());
            }
            description["measuredNativeAffineShell"]=json!({"component":id,"node":shell.node,"primitive":shell.primitive,
                "boundarySha256":actual,"nativeVolumePolicy":measured["nativeVolumePolicy"]});
        }
        if let Some(measured)=value.pointer("/extras/asterionMeasuredDirectionalConductor"){
            let target=measured["component"].as_str().ok_or("E_BINDING: measured conductor component")?;
            let mut instances_matching=parts.iter().zip(&instances).filter(|(part,_)|part["id"].as_str()==Some(target));
            let (_,part)=instances_matching.next().ok_or("E_BINDING: measured conductor preview needs the actual optical component")?;
            let tangent=vector3(&measured["actualUvTangentWorld"])?;
            let f0=vector3(&measured["normalFresnelLinearRgb"])?;
            let alpha=serde_json::from_value::<[f32;2]>(measured["alpha"].clone())?;
            if measured["schema"]!="asterion.observed-native-directional-conductor/1"||measured["nativeRenderedOriginalRadianceVerified"]!=true||
                instances_matching.next().is_some()||part.geometry.triangles.iter().enumerate().any(|(face,_)|{
                    let m=&materials[part.face_material(face)];
                    m.rough_conductor!=Some(f0)||m.rough_axes.is_none_or(|p|p.world!=tangent||p.alpha!=alpha)
                }){
                return Err("E_BINDING: actual independently observed native conductor axes must agree at preview".into());
            }
            let light=&measured["renderLighting"];NativeLighting::from_value(light)?;
            directional_shadow::Policy::read(&light["directionalShadow"])?;
            let geometry_work=(part.geometry.positions.len() as u64).checked_add(part.geometry.triangles.len()as u64)
                .and_then(|n|n.checked_mul(80)).ok_or("E_LIMIT: retained world-UV material boundary observation")?;
            work.set(work.get().checked_add(geometry_work).filter(|n|*n<=budget.fragment_work)
                .ok_or("E_RESOURCE_EXHAUSTED: actual retained world-UV material boundary observation")?);
            let surface=volume_absorption::posed_boundary_digest(part,c)?;
            description["measuredNativeConductorFrame"]=json!({"node":part.node,"primitive":part.primitive,"boundarySha256":surface,
                "worldTangent":tangent,"alpha":alpha,"normalFresnelLinearRgb":f0});
            description["measuredNativeConductorPreview"]=light.clone();
        }
        if let Some(measured)=value.pointer("/extras/asterionMeasuredIdealMirror"){
            let target=measured["component"].as_str().ok_or("E_BINDING: calibrated ideal mirror component")?;
            let mut mirrors=parts.iter().zip(&instances).filter(|(p,_)|p["id"].as_str()==Some(target));
            let (_,mirror)=mirrors.next().ok_or("E_BINDING: actual measured ideal mirror absent")?;
            let color=vector3(&measured["linearRgbMirrorReflectance"])?;
            if measured["schema"]!="asterion.observed-native-ideal-mirror/1"||measured["heldoutUsedForFitting"]!=false||
                measured["actualReflectedRayUsedByRenderer"]!=true||mirrors.next().is_some()||
                description.get("measuredNativeConductorPreview").is_some()||description.get("measuredNativeVolumePreview").is_some()||
                mirror.geometry.triangles.iter().enumerate().any(|(face,_)|materials[mirror.face_material(face)].mirror_reflectance!=Some(color)){
                return Err("E_BINDING: calibrated mirror must use the exact observed native pane and reflectance authority".into());
            }
            let lighting=&measured["renderLighting"];NativeLighting::from_value(lighting)?;
            let shadow=directional_shadow::Policy::read(&lighting["directionalShadow"])?;
            if shadow.value()["allowIdealMirrorTransport"]!=true||!shadow.has_environment(){
                return Err("E_BINDING: retain the measured reflected environment and actual native mirror law".into());
            }
            description["measuredNativeMirrorPreview"]=lighting.clone();
        }
        if let Some(measured)=value.pointer("/extras/asterionMeasuredDielectricSlab"){
            let target=measured["component"].as_str().ok_or("E_BINDING: actual measured dielectric pane identity")?;
            let mut matching=parts.iter().zip(&instances).filter(|(p,_)|p["id"].as_str()==Some(target));
            let (_,pane)=matching.next().ok_or("E_BINDING: actual measured dielectric pane is absent")?;
            let law=dielectric_slab::Law::read(&measured["nativeMaterialLaw"])?;
            if measured["schema"]!=dielectric_acquisition::PROOF||measured["heldoutUsedForFitting"]!=false||
                measured["actualCameraTransportVerified"]!=true||matching.next().is_some()||
                ["measuredNativeMirrorPreview","measuredNativeConductorPreview","measuredNativeVolumePreview"].iter()
                    .any(|key|description.get(*key).is_some())||
                pane.geometry.triangles.iter().enumerate().any(|(face,_)|materials[pane.face_material(face)].dielectric_slab!=Some(law)){
                return Err("E_BINDING: actual measured dielectric preview must use the exact independently proven native law and pane".into());
            }
            if measured["renderLighting"]!=dielectric_acquisition::lighting(){
                return Err("E_BINDING: actual measured dielectric preview needs the exact native angular ray profile".into());
            }
            description["measuredNativeDielectricSlabPreview"]=measured["renderLighting"].clone();
        }
        if let Some(measured)=value.pointer("/extras/asterionMeasuredScattering"){
            let target=measured["component"].as_str().ok_or("E_BINDING: original scattering specimen identity")?;
            let mut matching=parts.iter().zip(&instances).filter(|(p,_)|p["id"].as_str()==Some(target));
            let (part,specimen)=matching.next().ok_or("E_BINDING: retained measured scattering specimen is absent")?;
            // The authored catalog slot and the decoded per-instance material index
            // are separate namespaces; bind both to the retained calibration.
            let slot=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: actual measured scattering material slot")?)?;
            let lighting=&measured["renderLighting"];
            let shadow=directional_shadow::Policy::read(&lighting["directionalShadow"])?;
            if measured["schema"]!=scattering_acquisition::PROOF||measured["heldoutUsedForFitting"]!=false||
                measured["actualCameraTransportVerified"]!=true||matching.next().is_some()||
                ["measuredNativeMirrorPreview","measuredNativeConductorPreview","measuredNativeVolumePreview","measuredNativeDielectricSlabPreview"]
                    .iter().any(|key|description.get(*key).is_some())||
                materials.get(specimen.material).is_none_or(|m|!matches!(m.volume_absorption,Some(volume_absorption::Law::Participating{..})))||
                value["materials"][slot]["nativeVolumeAbsorption"]!=measured["nativeMaterialLaw"]||
                specimen.geometry.triangles.iter().enumerate().any(|(face,_)|specimen.face_material(face)!=specimen.material)||
                shadow.value()["volumeAbsorption"]["singleScatteringSamplesPerChord"].as_u64().is_none(){
                return Err("E_BINDING: actual measured participating medium must retain its exact original shell, material and calibrated native preview".into());
            }
            NativeLighting::from_value(lighting)?;
            description["measuredNativeScatteringPreview"]=lighting.clone();
        }
        let rig_bytes=usize::try_from(description["animation"]["decodedBytes"].as_u64().unwrap_or(0))?;
        let mut asset=Arc::new(Asset{description,instances,materials,images:textures.images,bounds,bindings:json!(bindings),rig});
        let retained_expression=if let Some((original,_))=expression_surface::retained_parts(value)?{
            let used=bytes.checked_add(textures.bytes).and_then(|n|n.checked_add(rig_bytes))
                .ok_or("E_LIMIT: simultaneous native asset and expression packet")?;
            let remaining=budget.decoded_bytes.checked_sub(used).ok_or("E_LIMIT: reopened expression pose memory")?;
            let prior=work.get();
            let mut meter=crate::owned_inference::Budget::new(u64::try_from(remaining)?,
                budget.fragment_work.checked_sub(prior).ok_or("E_LIMIT: retained expression pose preparation work")?);
            let captured=(||->Result<_>{
                meter.charge(checked_expression_topology_work(&asset)?,c)?;
                bind_rendered_topology(value,&asset,original,c)?;
                bind_rendered_joint_authority(value,original,&mut meter,c)?;
                expression_surface::Retained::capture(value,&asset,&mut meter,c)
            })();
            work.set(prior.checked_add(meter.work).ok_or("E_LIMIT: actual retained expression pose preparation work")?);
            let retained=captured?;
            Arc::get_mut(&mut asset).ok_or("E_INVARIANT: unique actual native asset before cache publication")?
                .description["preparationWork"]=json!(work.get());
            retained
        }else{None};
        Ok(Self{asset,source,retained_expression})
    }
    pub fn load(raw:&[u8],descriptor:&Value,origin:Value,budget:&RenderBudget,c:&AtomicBool)->Result<Self>{
        Self::load_observed(raw,descriptor,origin,budget,c,&Cell::new(0))
    }
    pub(crate) fn load_observed(raw:&[u8],descriptor:&Value,mut origin:Value,budget:&RenderBudget,c:&AtomicBool,work:&Cell<u64>)->Result<Self>{
        check(c)?;
        if raw.len()>budget.resource_bytes{return Err("E_LIMIT: GLB source bytes".into());}
        let hash_work=(raw.len()as u64).div_ceil(16)+1;
        let mut bounded=budget.clone();bounded.fragment_work=bounded.fragment_work.checked_sub(hash_work).ok_or("E_RESOURCE_EXHAUSTED: GLB source hash work")?;
        work.set(hash_work);let source=hash(raw);
        origin["binary"]=json!({"byteLength":raw.len(),"sha256":source,"source":"pinned native resource bytes","wholeSpanDigestVerified":true});
        let mut asset=Asset::from_glb(raw,descriptor,origin,&bounded,c,true,false,work)?;
        asset.description["preparationWork"]=json!(work.get());
        asset.description["components"]=json!(asset.instances.iter().map(|i|json!({"id":{"node":i.node,"primitive":i.primitive},
            "node":i.node,"primitive":i.primitive,"label":i.node_name,"uvSets":i.geometry.uvs.keys().collect::<Vec<_>>()})).collect::<Vec<_>>());
        asset.description["viewerModes"]=json!(["surface","material","topology","cross-section"]);
        if asset.instances.iter().any(|i|!i.geometry.uvs.is_empty()){
            asset.description["viewerModes"].as_array_mut().ok_or("E_INTERNAL: view modes")?.push(json!("uv"));
        }
        asset.description["inspection"] = json!({"orbit":"yaw and pitch","zoom":true,"isolation":"authored node/primitive",
            "topology":"actual triangle boundaries","material":"unlit inspection of actual base textures, vertex color or native reflectance; not computed illumination","uv":"native UV coordinates","crossSection":"fragment clip at a selected native plane; no source geometry mutation"});
        Ok(Self{asset:Arc::new(asset),source,retained_expression:None})
    }
    fn load_geometry_witness(raw:&[u8],scene:usize,budget:&RenderBudget,c:&AtomicBool,work:&Cell<u64>)->Result<Self>{
        check(c)?;
        let hash_cost=u64::try_from(raw.len())?.div_ceil(16)+1;
        let mut bounded=budget.clone();bounded.fragment_work=bounded.fragment_work.checked_sub(hash_cost)
            .ok_or("E_RESOURCE_EXHAUSTED: original geometry witness hash work")?;
        work.set(hash_cost);let source=hash(raw);
        let origin=json!({"binary":{"byteLength":raw.len(),"sha256":source,"source":"independent original geometry witness"}});
        let asset=Asset::from_glb(raw,&json!({"scene":scene}),origin,&bounded,c,true,true,work)?;
        Ok(Self{asset:Arc::new(asset),source,retained_expression:None})
    }
    pub fn describe(&self)->&Value{&self.asset.description}
    /// A restored view may identify a source triangle only if it still
    /// exists in this exact decoded asset. No edit or computation grant.
    pub(crate) fn contains_source_triangle(&self,node:usize,primitive:usize,triangle:usize)->bool{
        self.asset.instances.iter().any(|instance|instance.node==node&&instance.primitive==primitive&&
            triangle<instance.geometry.triangles.len())
    }
    /// Stash only exact source-derived general-rig clock metadata with the
    /// sole decoded scene before it enters the metered disposable cache.
    pub(crate) fn retain_general_rig_clock(&mut self,clock:Value)->Result<()>{
        Arc::get_mut(&mut self.asset).ok_or("E_INTERNAL: general rig preparation is already shared")?.description["nativeGeneralRigClock"]=clock;
        Ok(())
    }
    pub fn render(&self,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool)->Result<NativeRendered>{
        let mut work=0;
        self.render_observed(width,height,view,budget,c,1,&mut work)
    }
    pub(crate) fn render_observed(&self,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool,fragment_cost:u64,work:&mut u64)->Result<NativeRendered>{
        let Some(retained)=&self.retained_expression else{
            return self.render_observed_expression(width,height,view,budget,c,fragment_cost,work,None);
        };
        if view.animation.is_some_and(|slot|slot!=0){
            return Err("E_BINDING: reopened expression pose must select its original retained clip".into());
        }
        // Ordinary open/thumbnail rendering has no explicit animation
        // slot yet. Present the real first phase, never the rest mesh.
        // Native expression preservation is source-clock playback, not
        // an assertion that user preference can create a valid loop.
        let mut retained_view=view.clone();
        retained_view.animation=Some(0);retained_view.loop_animation=false;
        let view=&retained_view;
        let mut bounded=budget.clone();
        bounded.decoded_bytes=bounded.decoded_bytes.checked_sub(retained.bytes)
            .ok_or("E_LIMIT: retained original expression authority and renderer memory")?;
        let observer_memory=bounded.decoded_bytes/8;bounded.decoded_bytes-=observer_memory;
        let mut meter=crate::owned_inference::Budget::new(u64::try_from(observer_memory)?,bounded.fragment_work);
        let binding=expression_surface::Bound::read(&retained.authority,&retained.geometry,retained.policy(),&self.asset,&mut meter,c);
        *work=meter.work;
        let binding=binding?.ok_or("E_BINDING: missing reopened original expression geometry")?;
        let topology_work=checked_expression_topology_work(&self.asset)?;
        meter.charge(topology_work.checked_mul(2).ok_or("E_LIMIT: reopened original expression topology checks")?,c)?;
        *work=meter.work;
        bind_rendered_topology(&retained.authority,&self.asset,&retained.geometry,c)?;
        bounded.fragment_work=bounded.fragment_work.checked_sub(meter.work).ok_or("E_LIMIT: retained expression admission work")?;
        let mut projected=0;
        let rendered=self.render_observed_expression(width,height,view,&bounded,c,fragment_cost,&mut projected,Some(&binding));
        *work=meter.work.checked_add(projected).ok_or("E_LIMIT: retained expression raster work")?;
        let rendered=rendered?;
        meter.charge(projected,c)?;
        bind_rendered_topology(&retained.authority,&rendered.evaluated,&retained.geometry,c)?;
        let mut points=rendered.evaluated.instances.iter().flat_map(|instance|
            instance.geometry.positions.iter().map(move |vertex|position(instance.world,*vertex)));
        let observed=crate::owned_mechanics::pose_binding::verify(&retained.authority,&retained.geometry,view.time,retained.policy(),|_|{
            points.next().ok_or_else(||"E_BINDING: missing reopened evaluated expression vertex".into())
        },&mut meter,c);
        *work=meter.work;observed?;
        if points.next().is_some(){return Err("E_BINDING: extra unverified reopened original expression vertex".into());}
        Ok(rendered)
    }
    fn render_observed_expression(&self,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool,fragment_cost:u64,work:&mut u64,
        expressions:Option<&expression_surface::Bound<'_>>)->Result<NativeRendered>{
        if expressions.is_none()&&self.asset.description["requiresBoundOriginalExpressionPose"]==true{
            return Err("E_BINDING: this pose requires the pinned original source expressions, not fallback rest vertices".into());
        }
        if self.asset.description["geometryWitnessOnly"]==true{
            return Err("E_SCOPE: an independent geometry witness is not an appearance renderer".into());
        }
        let fragment_cost=fragment_cost.checked_add(u64::try_from(view.lighting.positional.len())?.checked_mul(256)
            .ok_or("E_LIMIT: explicit positional light fragment work")?).ok_or("E_LIMIT: combined view fragment cost")?;
        let fragment_cost=fragment_cost.checked_add(if self.asset.materials.iter().any(|m|m.specular.is_some()){384}else{0})
            .ok_or("E_LIMIT: authored dielectric texture response fragment work")?;
        let light_source=&self.asset.description["portableDirectionalLighting"];
        let measured_volume=&self.asset.description["measuredNativeVolumePreview"];
        let use_measured_volume=!view.legacy&&view.directional_shadow.is_none()&&measured_volume.is_object();
        let measured_conductor=self.asset.description.get("measuredNativeConductorPreview")
            .or_else(||self.asset.description.get("measuredNativeMirrorPreview"))
            .or_else(||self.asset.description.get("measuredNativeScatteringPreview"))
            .unwrap_or(&self.asset.description["measuredNativeDielectricSlabPreview"]);
        let use_measured_conductor=!view.legacy&&view.directional_shadow.is_none()&&measured_conductor.is_object();
        let camera_source=&self.asset.description["portableProductionCamera"];
        let use_lighting=!view.lighting_explicit&&!light_source.is_null();
        // Preserve the actual recorded frustum. A differently shaped
        // inspection viewport rather than the production aspect keeps
        // its own controls; no silent stretching or crop is certified.
        let use_camera=view.camera.is_none()&&view.authored_camera_node.is_none()&&!view.legacy&&height!=0&&
            camera_source["aspectRatio"].as_f64().is_some_and(|aspect|
                (f64::from(width)/f64::from(height)-aspect).abs()<=aspect*2e-6);
        let portable;
        let mut camera_work=0u64;
        let mut lighting_work=0u64;
        let mut view_budget=budget.clone();
        let (view,mut fragment_cost)=if use_lighting||use_camera||use_measured_volume||use_measured_conductor{
            let mut effective=view.clone();
            if use_measured_volume{
                if !view.lighting_explicit{effective.lighting=NativeLighting::from_value(measured_volume)?;}
                effective.directional_shadow=Some(directional_shadow::Policy::read(&measured_volume["directionalShadow"])?);
                if effective.background.is_none(){effective.background=Some([220,220,220,255]);}
            }
            if use_measured_conductor{
                if !view.lighting_explicit{effective.lighting=NativeLighting::from_value(measured_conductor)?;}
                effective.directional_shadow=Some(directional_shadow::Policy::read(&measured_conductor["directionalShadow"])?);
            }
            if use_camera{
                let mut camera=NativeCamera::from_value(&camera_source["camera"])?;
                if !camera_source["cameraDolly"].is_null()&&view.animation==Some(0){
                    let count=crate::scene_camera_dolly::Dolly::count(&camera_source["cameraDolly"])?;
                    camera_work=u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: native portable camera curve work")?;
                    let bytes=count.checked_mul(192).ok_or("E_LIMIT: portable camera sample allocation")?;
                    let mut retained=RetainedScene(0);retained.asset(&self.asset)?;
                    if usize::try_from(retained.0)?.checked_add(bytes).is_none_or(|n|n>budget.decoded_bytes){
                        return Err("E_RESOURCE_EXHAUSTED: simultaneous portable camera and retained scene memory".into());
                    }
                    view_budget.fragment_work=budget.fragment_work.checked_sub(camera_work).ok_or("E_RESOURCE_EXHAUSTED: native portable camera curve work")?;
                    *work=camera_work;
                    let track=crate::scene_camera_dolly::Dolly::read(&camera_source["cameraDolly"],c)?;
                    camera.with_track_sample(track.sample(view.time)?,track.sample_basis(view.time,None)?);
                    camera.with_optical_sample(track.sample_lens(view.time,None)?)?;
                }
                effective.camera=Some(camera);
            }
            let mut cost=fragment_cost;
            if use_lighting{
                let curves=if view.animation==Some(0){light_source["portableTimedRadiance"].as_array().map_or(0,Vec::len)}else{0};
                lighting_work=u64::try_from(curves)?.checked_mul(512).ok_or("E_LIMIT: timed portable sampling work")?;
                let cumulative=camera_work.checked_add(lighting_work).ok_or("E_LIMIT: retained camera and lighting work")?;
                view_budget.fragment_work=budget.fragment_work.checked_sub(cumulative)
                    .ok_or("E_RESOURCE_EXHAUSTED: camera and timed portable light sampling")?;
                *work=cumulative;
                effective.lighting=NativeLighting::from_portable_value(light_source,view)?;
                effective.lighting_explicit=true;
                let lights=u64::try_from(effective.lighting.directional.len())?;
                cost=cost.checked_add(lights.checked_mul(128).ok_or("E_LIMIT: portable direct-light raster work")?)
                    .ok_or("E_LIMIT: combined actual lighting and view work")?;
            }
            portable=effective;(&portable,cost)
        }else{(view,fragment_cost)};
        for (node,primitive) in &view.isolation{
            if !self.asset.instances.iter().any(|i|i.node==*node&&primitive.is_none_or(|p|i.primitive==p)){
                return Err("E_SCOPE: isolated region is absent from the selected mesh".into());
            }
        }
        let authored_row=if let Some(node)=view.authored_camera_node{
            let rows=self.asset.description["authoredCameraNodes"].as_array().ok_or("E_SCOPE: source owns no original conventional camera nodes")?;
            let at=rows.binary_search_by_key(&(node as u64),|row|row["node"].as_u64().unwrap_or(u64::MAX))
                .map_err(|_|"E_SCOPE: requested authored camera is absent from the actual selected source scene")?;
            let extra=u64::from(usize::BITS-rows.len().leading_zeros()).checked_mul(64).and_then(|n|n.checked_add(8192))
                .ok_or("E_LIMIT: authored camera scene and polar basis work")?;
            camera_work=camera_work.checked_add(extra).ok_or("E_LIMIT: simultaneous camera evaluation")?;
            *work=camera_work.checked_add(lighting_work).ok_or("E_LIMIT: ordinary camera and timed optics work")?;
            view_budget.fragment_work=budget.fragment_work.checked_sub(*work).ok_or("E_RESOURCE_EXHAUSTED: actual authored camera work")?;
            view_budget.decoded_bytes=budget.decoded_bytes.checked_sub(8192).ok_or("E_RESOURCE_EXHAUSTED: authored camera sampling workset")?;
            Some(&rows[at])
        }else{None};
        let pose_work=Cell::new(0);let mut posed_camera=None;
        let light_rows=self.asset.description["authoredPunctualNodes"].as_array()
            .filter(|lights|!lights.is_empty()&&!view.lighting_explicit);
        if self.asset.materials.iter().any(|m|m.clearcoat.is_some()){
            let lights=view.lighting.directional.len().checked_add(view.lighting.positional.len())
                .and_then(|n|n.checked_add(light_rows.map_or(0,Vec::len))).ok_or("E_LIMIT: actual clearcoat incident light catalog")?;
            let coat_cost=u64::try_from(lights)?.checked_mul(128).and_then(|n|n.checked_add(768))
                .ok_or("E_LIMIT: authored clearcoat layer texture and microfacet work")?;
            fragment_cost=fragment_cost.checked_add(coat_cost).ok_or("E_LIMIT: layered material raster admission")?;
        }
        let mut posed_lights=Vec::new();
        if let Some(rows)=light_rows{
            let count=u64::try_from(rows.len())?;
            lighting_work=lighting_work.checked_add(count.checked_mul(8192).ok_or("E_LIMIT: actual posed original lighting work")?)
                .ok_or("E_LIMIT: aggregate authored light work")?;
            let persistent=rows.len().checked_mul(1024).ok_or("E_LIMIT: original punctual evaluation memory")?;
            view_budget.decoded_bytes=view_budget.decoded_bytes.checked_sub(persistent)
                .ok_or("E_RESOURCE_EXHAUSTED: actual light state alongside the posed scene")?;
            *work=lighting_work.checked_add(camera_work).ok_or("E_LIMIT: original light and camera work")?;
            view_budget.fragment_work=budget.fragment_work.checked_sub(*work).ok_or("E_RESOURCE_EXHAUSTED: original light and camera work")?;
            fragment_cost=fragment_cost.checked_add(count.checked_mul(256).ok_or("E_LIMIT: actual positional light fragment work")?)
                .ok_or("E_LIMIT: raster and actual original light fragment work")?;
            if self.asset.rig.is_some(){
                posed_lights.try_reserve_exact(rows.len())?;
                for row in rows{posed_lights.push(authored_lights::PosedLight{
                    node:usize::try_from(row["node"].as_u64().ok_or("E_BINDING: actual original light ordinal")?)?,
                    slot:usize::try_from(row["light"].as_u64().ok_or("E_BINDING: exact original authored light slot")?)?,
                    world:IDENTITY,sample:authored_lights::LightSample::default()});}
            }
        }
        let camera_identity=view.authored_camera_node.zip(authored_row).map(|(node,row)|->Result<(usize,usize)>{
            Ok((node,usize::try_from(row["index"].as_u64().ok_or("E_BINDING: actual authored optical slot")?)?))
        }).transpose()?;
        let evaluated=if self.asset.rig.is_some(){dynamic::evaluate_observed_optics(&self.asset,view,&view_budget,c,&pose_work,
            camera_identity,&mut posed_camera,&mut posed_lights,expressions).map(Arc::new)}else{Ok(Arc::clone(&self.asset))};
        *work=pose_work.get().checked_add(camera_work).and_then(|v|v.checked_add(lighting_work))
            .ok_or("E_LIMIT: camera, timed lighting and posed scene work")?;let evaluated=evaluated?;
        let ordinary_view;
        let view=if authored_row.is_some()||light_rows.is_some(){
            let mut effective=view.clone();
            if let Some(source)=authored_row{
                let (world,lens)=match posed_camera{Some(actual)=>actual,None=>(serde_json::from_value(source["restWorld"].clone())?,None)};
                effective.camera=Some(authored_camera::sampled(source,world,lens)?);
            }
            if let Some(rows)=light_rows{
                effective.lighting=authored_lights::lighting(rows,&posed_lights,c)?;
                effective.lighting_explicit=true;
            }
            ordinary_view=effective;&ordinary_view
        }else{view};
        if let Some(slot)=view.observer_disabled_normal_map{
            let material=evaluated.materials.get(slot).ok_or("E_BINDING: observer material slot is absent from the actual posed scene")?;
            if material.unlit||material.normal_texture.as_ref().is_none_or(|(_,scale)|*scale==0.)||
                material.diffuse_reflectance.is_some()||material.mirror_reflectance.is_some()||material.rough_conductor.is_some(){
                return Err("E_EVIDENCE: shading intervention requires the actual active nonzero conventional normal map".into());
            }
        }
        let mut bounded=budget.clone();bounded.fragment_work=budget.fragment_work.checked_sub(*work)
            .ok_or("E_RESOURCE_EXHAUSTED: posed and raster work")?;
        bounded.decoded_bytes=bounded.decoded_bytes.min(view_budget.decoded_bytes);
        if self.asset.rig.as_ref().is_some_and(|rig|rig.samples_material(view)){
            let mut original=RetainedScene(0);original.asset(&self.asset)?;
            // The immutable catalog and track, disposable posed materials
            // and raster are concurrently live. Shared geometry may be
            // conservatively charged at both ownership edges.
            bounded.decoded_bytes=bounded.decoded_bytes.checked_sub(usize::try_from(original.0)?)
                .ok_or("E_RESOURCE_EXHAUSTED: original scene retained during animated material raster")?;
        }
        let mut raster_work=0;
        let rendered=render_native_observed(&evaluated,width,height,view,&bounded,c,fragment_cost,&mut raster_work);
        *work=work.checked_add(raster_work).ok_or("E_LIMIT: posed and raster work")?;
        let rendered=rendered?;check(c)?;
        Ok(NativeRendered{rendered,source:self.source.clone(),view:view.clone(),evaluated})
    }
    pub fn pick(&self,frame:&NativeRendered,x:u32,y:u32,c:&AtomicBool)->Result<Value>{
        check(c)?;
        if frame.source!=self.source||x>=frame.rendered.width||y>=frame.rendered.height{return Err("E_CONFLICT: viewport source or selection bounds".into());}
        let rendered=&frame.rendered;let face=rendered.ids[(y*rendered.width+x)as usize];
        let mut result=json!({"source":self.source,"pixel":[x,y],"view":frame.view.value(),"viewport":[rendered.width,rendered.height],
            "selection":null,"authority":"exact native mesh topology and authored semantic bindings"});
        if face==u32::MAX{return Ok(result);}
        let &(first,index)=rendered.faces.iter().rev().find(|(first,_)|*first<=face).ok_or("E_INTEGRITY: native face identity")?;
        let asset=&frame.evaluated;
        let instance=&asset.instances[index];let triangle=(face-first)as usize;
        let indices=*instance.geometry.triangles.get(triangle).ok_or("E_INTEGRITY: native triangle identity")?;
        let positions=indices.map(|i|position(instance.world,instance.geometry.positions[i as usize]));
        let bindings=asset.bindings.as_array().ok_or("E_TYPE: semantic bindings")?.iter()
            .filter(|binding|binding["node"]==instance.node&&(binding["primitive"].is_null()||binding["primitive"]==instance.primitive)&&
                (binding["triangle"].is_null()||binding["triangle"]==triangle)).cloned().collect::<Vec<_>>();
        let camera=Camera::configured(asset.bounds,rendered.width,rendered.height,&frame.view)?;
        let weights=if frame.view.mode==NativeMode::Uv{
            let uv=instance.geometry.uvs.get(&frame.view.uv_set).ok_or("E_UNAVAILABLE: UV set")?;
            let screen=indices.map(|i|[16.+uv[i as usize][0]*(rendered.width as f32-32.),16.+(1.-uv[i as usize][1])*(rendered.height as f32-32.)]);
            let area=edge(screen[0],screen[1],screen[2]);let p=[x as f32+0.5,y as f32+0.5];
            [edge(screen[1],screen[2],p)/area,edge(screen[2],screen[0],p)/area,edge(screen[0],screen[1],p)/area]
        }else{
            let depth=rendered.depth[(y*rendered.width+x)as usize];if !depth.is_finite(){return Err("E_INTEGRITY: visible surface depth".into());}
            let scale=if camera.orthographic{1.}else{depth}/camera.scale;
            let point=add(add(add(camera.eye,mul(camera.forward,depth)),mul(camera.right,(x as f32+0.5-rendered.width as f32*0.5)*scale)),mul(camera.up,(rendered.height as f32*0.5-y as f32-0.5)*scale));
            let a=sub(positions[1],positions[0]);let d=sub(positions[2],positions[0]);let p=sub(point,positions[0]);
            let dot64=|a:V3,b:V3|a.iter().zip(b).map(|(x,y)|f64::from(*x)*f64::from(y)).sum::<f64>();
            let(aa,ad,dd,pa,pd)=(dot64(a,a),dot64(a,d),dot64(d,d),dot64(p,a),dot64(p,d));let determinant=aa*dd-ad*ad;
            if !determinant.is_finite()||determinant<=0.{return Err("E_NUMERIC: picked triangle basis".into());}
            let u=(dd*pa-ad*pd)/determinant;let v=(aa*pd-ad*pa)/determinant;[(1.-u-v)as f32,u as f32,v as f32]
        };
        if weights.iter().any(|w|!w.is_finite()){return Err("E_INTEGRITY: picked barycentric coordinates".into());}
        let point:V3=std::array::from_fn(|k|(0..3).map(|i|positions[i][k]*weights[i]).sum());
        let uv=instance.geometry.uvs.iter().map(|(set,uv)|(set.to_string(),json!(std::array::from_fn::<_,2,_>(|k|(0..3).map(|i|uv[indices[i]as usize][k]*weights[i]).sum::<f32>())))).collect::<serde_json::Map<_,_>>();
        result["selection"]=json!({"node":instance.node,"name":instance.node_name,"mesh":instance.mesh,"primitive":instance.primitive,
            "triangle":triangle,"indices":indices,"positions":positions,"barycentric":weights,"point":point,"uvSets":uv,
            "material":instance.face_material(triangle),"materialState":frame.material_at(instance.node,instance.primitive,triangle)?,
            "semanticBindings":bindings,"semanticState":if bindings.is_empty(){"unbound geometry"}else{"authored correspondence"}});
        if let Some(role)=instance.observed_role(triangle){result["selection"]["observedFaceRole"]=role;}
        if frame.view.mode==NativeMode::Uv{
            // UV islands may overlap. The viewport's visible triangle remains
            // precise; no uniqueness claim is made from the UV projection.
            result["selection"]["projectionUniqueness"]=json!("UV projection can overlap; triangle and source coordinates remain explicit");
        }
        Ok(result)
    }
}

/// A conventional projection of actual native scene state. These buffers carry
/// no independently invented geometry, identity, animation or material model.
/// The caller owns the source and retains it for refinement after export.
pub struct SceneRaster{pub width:u32,pub height:u32,pub rgba:Vec<u8>,pub depth:Vec<f32>,pub face_ids:Vec<u32>,pub(crate) front_fragment_opacity:Vec<u8>,pub metadata:Value,pub work:u64}
pub fn rasterize_native_scene(native:&Value,settings:&Value,width:u32,height:u32,budget:&RenderBudget,
    resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool)->Result<SceneRaster>{
    let mut work=0;
    rasterize_native_scene_observed(native,settings,width,height,budget,resolve,cancel,&mut work)
}
pub(crate) fn rasterize_native_scene_observed(native:&Value,settings:&Value,width:u32,height:u32,budget:&RenderBudget,
    resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool,observed:&mut u64)->Result<SceneRaster>{
    rasterize_native_scene_bound(native,settings,width,height,budget,resolve,cancel,observed,None)
}

// Enumerate the decoded, posed primitives used by the renderer, not its
// visible fragment IDs (which cannot witness occluded/offscreen surfaces).
// The collision compiler and renderer can accept different geometry aliases;
// equality of an upstream scene identifier cannot replace these comparisons.
fn checked_expression_topology_work(asset:&Asset)->Result<u64>{
    asset.instances.iter().try_fold(0u64,|sum,instance|
        sum.checked_add(128)?.checked_add((instance.geometry.positions.len()as u64).checked_mul(64)?)?
            .checked_add((instance.geometry.triangles.len()as u64).checked_mul(128)?))
        .ok_or_else(||"E_LIMIT: reopened original expression topology work".into())
}
fn bind_rendered_topology(native:&Value,rendered:&Asset,proof:&Value,c:&AtomicBool)->Result<()>{
    if proof["schema"]!="asterion.mechanical-collision-geometry/1"||proof["frame"]!="world"||proof["positionUnit"]!="m"{
        return Err("E_BINDING: rendered collision geometry schema or frame".into());
    }
    let parts=native["parts"].as_array().or_else(||native["components"].as_array()).ok_or("E_BINDING: explicitly enumerated rendered components")?;
    let vertices=proof["vertices"].as_array().ok_or("E_BINDING: collision vertex universe")?;
    let faces=proof["triangles"].as_array().ok_or("E_BINDING: collision triangle universe")?;
    if parts.len()!=rendered.instances.len()||parts.is_empty(){return Err("E_BINDING: incomplete rendered component universe".into());}
    let mut ids=BTreeSet::new();
    let(mut vertex_base,mut face_base)=(0usize,0usize);
    for instance in &rendered.instances{
        check(c)?;
        let part=parts.get(instance.mesh).ok_or("E_BINDING: rendered component index")?;
        let id=part["id"].as_str().filter(|id|!id.is_empty()).ok_or("E_BINDING: rendered component identity")?;
        // Renderer instance order is checked, so equal anonymous geometry in
        // two components cannot make an omitted component appear covered.
        if !ids.insert(id){return Err("E_BINDING: duplicate rendered component identity".into());}
        for (index,_) in instance.geometry.positions.iter().enumerate(){
            if index%1024==0{check(c)?;}
            let key=vertex_base.checked_add(index).ok_or("E_LIMIT: rendered vertex index")?;
            let row=vertices.get(key).ok_or("E_BINDING: missing rendered vertex from collision universe")?;
            if row["source"]["component"]!=id||row["source"]["vertex"].as_u64()!=Some(index as u64){
                return Err("E_BINDING: collision vertex does not identify the rendered component vertex".into());
            }
        }
        for (index,triangle) in instance.geometry.triangles.iter().enumerate(){
            if index%1024==0{check(c)?;}
            let key=face_base.checked_add(index).ok_or("E_LIMIT: rendered triangle index")?;
            let row=faces.get(key).ok_or("E_BINDING: missing rendered triangle from collision universe")?;
            let indices=row["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: collision face arity")?;
            if row["source"]["component"]!=id||row["source"]["triangle"].as_u64()!=Some(index as u64){
                return Err("E_BINDING: collision triangle does not identify the rendered component face".into());
            }
            for (corner,local) in triangle.iter().enumerate(){
                let global=vertex_base.checked_add(*local as usize).ok_or("E_LIMIT: rendered face corner")?;
                if indices[corner].as_u64()!=Some(global as u64){
                    return Err("E_BINDING: collision face differs from the actual oriented rendered face".into());
                }
            }
        }
        vertex_base=vertex_base.checked_add(instance.geometry.positions.len()).ok_or("E_LIMIT: rendered vertex universe")?;
        face_base=face_base.checked_add(instance.geometry.triangles.len()).ok_or("E_LIMIT: rendered triangle universe")?;
    }
    if vertex_base!=vertices.len()||face_base!=faces.len(){return Err("E_BINDING: extra primitives outside the rendered universe".into());}
    Ok(())
}
#[path="scene_pose_surface_observation.rs"]mod posed_surface_observation;
#[path="scene_expression_surface.rs"]mod expression_surface;
#[path="scene_surface_probe.rs"]pub(crate) mod semantic_surface_probe;
fn bind_rendered_joint_authority(native:&Value,geometry:&Value,b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<()>{
    let observed=native["joints"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    let proved=geometry["jointEnvelopes"].as_array().ok_or("E_BINDING: complete signed joint envelope enumeration")?;
    if observed.len()!=proved.len(){return Err("E_BINDING: missing or extra joint in the rendered geometry scope".into());}
    for(actual,expected)in observed.iter().zip(proved){
        let size=crate::native_program::value_bytes(&actual["jointEnvelope"],b.max_bytes,0)?;
        b.charge(size.div_ceil(8)+64,c)?;
        if actual["id"]!=expected["id"]||actual["axis"]!=expected["hingeAxis"]||actual["limits"]!=expected["hingeLimits"]
            ||actual["jointEnvelope"]!=expected["authoredEnvelope"]{
            return Err("E_BINDING: continuous joint scope differs from the native rendered rig".into());
        }
    }
    Ok(())
}
#[path="scene_light_timeline.rs"]pub(crate) mod light_timeline;
#[path="scene_light_calibration.rs"]pub(crate) mod light_calibration;
pub(crate) fn rasterize_native_scene_normal_control(native:&Value,settings:&Value,width:u32,height:u32,budget:&RenderBudget,
    resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool,observed:&mut u64,slot:usize)->Result<SceneRaster>{
    rasterize_native_scene_observation(native,settings,width,height,budget,resolve,cancel,observed,None,Some(slot))
}
pub(crate) fn rasterize_native_scene_bound(native:&Value,settings:&Value,width:u32,height:u32,budget:&RenderBudget,
    resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool,observed:&mut u64,collision:Option<(&Value,&Value)>)->Result<SceneRaster>{
    rasterize_native_scene_observation(native,settings,width,height,budget,resolve,cancel,observed,collision,None)
}
fn rasterize_native_scene_observation(native:&Value,settings:&Value,width:u32,height:u32,budget:&RenderBudget,
    resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool,observed:&mut u64,collision:Option<(&Value,&Value)>,normal_control:Option<usize>)->Result<SceneRaster>{
    check(cancel)?;
    let reopened=expression_surface::retained_parts(native)?;
    let collision=match (collision,reopened){
        (Some((actual,policy)),Some((_,retained_policy)))=>{
            if policy!=retained_policy{
                return Err("E_BINDING: live E04 policy differs from its immutable retained native pose".into());
            }
            // Both immutable persisted and external geometry are checked
            // against the same metered full-content pin. Do not duplicate
            // work with an unmetered deep JSON comparison here.
            Some((actual,policy))
        },
        (Some(explicit),None)=>Some(explicit),
        (None,embedded)=>embedded,
    };
    if !settings["camera"].is_object()||!settings["lighting"].is_object()||!settings["background"].is_array(){return Err("E_TYPE: independent scene projection requires explicit camera, lighting and RGBA background".into());}
    let mut view=NativeView::from_value(settings)?;
    // E04's direct and staged producers already wire the exact retained
    // rational source instant here for fixed-basis camera and light tracks.
    // Bind that same instant only for an explicitly sampled native STEP
    // material, preserving ordinary floating interactive/portable playback.
    let mut material_clock_work=0u64;
    if view.animation==Some(0)&&!view.loop_animation&&!settings["cameraSourceTime"].is_null(){
        for row in native["timeline"]["materialChannels"]["channels"].as_array().into_iter().flatten(){
            check(cancel)?;
            material_clock_work=material_clock_work.checked_add(32).filter(|used|*used<=budget.fragment_work)
                .ok_or("E_RESOURCE_EXHAUSTED: exact material source clock discovery")?;
            *observed=material_clock_work;
            if row["property"]=="surface-visibility"{
                view.exact_material_step_time=Some(material_timeline::retained_step_sample(&settings["cameraSourceTime"],view.time)?);
                break;
            }
        }
    }
    if let Some(slot)=normal_control{view=view.without_observed_normal_map(slot);}
    let mut camera_work=0u64;
    let mut camera_observation=Value::Null;
    if !settings["cameraDolly"].is_null(){
        let authored=&settings["cameraDolly"];
        let count=crate::scene_camera_dolly::Dolly::count(authored)?;
        let scratch=count.checked_mul(192).ok_or("E_LIMIT: actual native moving camera workspace")?;
        camera_work=u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: actual native moving camera work")?;
        let prior=camera_work.checked_add(material_clock_work).ok_or("E_LIMIT: retained camera and material clock work")?;
        if prior>budget.fragment_work||scratch>budget.decoded_bytes{
            return Err("E_RESOURCE_EXHAUSTED: bounded native camera curve parsing".into());
        }
        check(cancel)?;
        *observed=prior;
        let dolly=crate::scene_camera_dolly::Dolly::read(authored,cancel)?;
        let times=native["timeline"]["times"].as_array().filter(|v|v.len()>=2)
            .ok_or("E_BINDING: moving camera requires an actual retained native scene clock")?;
        dolly.validate_extent(&times[0],&times[times.len()-1])?;
        let camera=view.camera.as_mut().ok_or("E_BINDING: native camera path has no original clip-space basis")?;
        if camera.position!=dolly.keys[0].eye{return Err("E_BINDING: source camera path starts from a different eye".into());}
        let source_clock=crate::scene_camera_dolly::exact_time(&settings["cameraSourceTime"])?;
        if source_clock[0] as f64/source_clock[1] as f64!=view.time{
            return Err("E_CLOCK: native rendered camera clock does not match the retained source sample".into());
        }
        let eye=if dolly.interpolation==crate::scene_camera_dolly::Interpolation::Step{
            dolly.step_eye(source_clock)
        }else{dolly.sample(view.time)?};
        if let Some(source)=dolly.sample_basis(0.,Some([0,1]))?{
            let original=camera.fixed_look_direction.unwrap_or_else(||sub(camera.target,camera.position));
            let original=norm(original);let right=norm(cross(original,camera.up));let up=cross(right,original);
            let back=original.map(|a|-a);
            if [right,up,back].into_iter().zip(source).any(|(axis,source)|
                axis.iter().zip(source).any(|(&a,b)|(f64::from(a)-b).abs()>3e-6)){
                return Err("E_BINDING: initial authored orientation differs from the actual original production camera".into());
            }
        }
        if dolly.keys[0].fov.is_some_and(|fov|fov!=camera.vertical_fov_degrees||camera.orthographic_height.is_some()){
            return Err("E_BINDING: initial optical key needs the original actual perspective lens".into());
        }
        let basis=dolly.sample_basis(view.time,Some(source_clock))?;
        let fov=dolly.sample_lens(view.time,Some(source_clock))?;
        camera.with_track_sample(eye,basis);
        camera.with_optical_sample(fov)?;
        camera_observation=json!({"state":"exact-authored-clock-camera-transform-sampled","actualEye":eye,"keyCount":count,
            "interpolation":authored["interpolation"],"actualSampledOrientation":basis,"sampledOpticalFieldDegrees":fov,"sourceClockBound":true});
    }
    let light_keys=light_timeline::count(&settings["lighting"])?;
    let mut light_observation=Value::Null;
    let mut light_bytes=0usize;
    let light_work=u64::try_from(light_keys)?.checked_mul(128).ok_or("E_LIMIT: native timed light sampling work")?;
    if light_keys>0{
        let prior=camera_work.checked_add(light_work).and_then(|n|n.checked_add(material_clock_work))
            .ok_or("E_LIMIT: concurrent native camera, light and material source clock work")?;
        light_bytes=view.lighting.directional.len().checked_mul(1024).and_then(|n|n.checked_add(2048))
            .ok_or("E_LIMIT: retained light and ambient observation memory")?;
        if view.animation!=Some(0)||view.loop_animation{return Err("E_SCOPE: timed lights need actual nonlooping explicit clip playback".into());}
        if prior>budget.fragment_work||light_bytes>budget.decoded_bytes{return Err("E_RESOURCE_EXHAUSTED: timed light observation".into());}
        *observed=prior;
        light_observation=light_timeline::sample(&settings["lighting"],&native["timeline"],&settings["cameraSourceTime"],
            view.time,&mut view.lighting.directional,&mut view.lighting.ambient,cancel)?;
    }
    if collision.is_some()&&(view.animation!=Some(0)||view.loop_animation||!native["timeline"]["coordinatePath"].is_object()){
        return Err("E_BINDING: a collision-bound render must sample the retained native mechanics timeline".into());
    }
    let fixed=u64::from(width).checked_mul(u64::from(height)).and_then(|n|n.checked_mul(8)).and_then(|n|n.checked_add(32768))
        .and_then(|n|n.checked_add(camera_work)).and_then(|n|n.checked_add(light_work)).and_then(|n|n.checked_add(material_clock_work))
        .ok_or("E_LIMIT: independent scene work extent")?;
    let per_fragment=512u64.checked_add((view.lighting.directional.len()as u64).checked_mul(128).ok_or("E_LIMIT: scene light work")?).ok_or("E_LIMIT: scene fragment work")?;
    let mut bounded=budget.clone();bounded.fragment_work=budget.fragment_work.checked_sub(fixed).ok_or("E_RESOURCE_EXHAUSTED: scene decoding and geometry work")?;
    bounded.decoded_bytes=bounded.decoded_bytes.checked_sub(light_bytes).ok_or("E_RESOURCE_EXHAUSTED: simultaneous light observation and scene storage")?;
    // Keep observer scratch outside the renderer's admitted decoded memory:
    // the posed asset and raster remain live during the comparison.
    let observe_material=!native["timeline"]["materialChannels"].is_null()&&view.animation.is_some();
    let surface_probes=&settings["nativeSurfacePointProbes"];
    let style_projection=&settings["nativeStyleProjection"];
    let observer_memory=if collision.is_some()||observe_material||!surface_probes.is_null()||!style_projection.is_null(){bounded.decoded_bytes/8}else{0};
    bounded.decoded_bytes-=observer_memory;
    let preparation=Cell::new(0);
    let asset=NativeAsset::from_mesh_resources_observed(native,json!({"source":"owned native scene state"}),&bounded,resolve,cancel,&preparation);
    *observed=preparation.get().checked_add(camera_work).ok_or("E_LIMIT: admitted production camera and scene parse work")?;
    let asset=asset?;
    if let Some(retained)=asset.retained_expression.as_ref(){
        bounded.decoded_bytes=bounded.decoded_bytes.checked_sub(retained.bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: retained expression packet plus E04 rendering")?;
    }
    let binding_work=if collision.is_some(){asset.asset.instances.iter().try_fold(0u64,|sum,instance|{
        sum.checked_add(256)?.checked_add((instance.geometry.positions.len()as u64).checked_mul(96)?)?
            .checked_add((instance.geometry.triangles.len()as u64).checked_mul(192)?)
    }).ok_or("E_LIMIT: rendered topology binding work")?}else{0};
    let fixed=fixed.checked_add(preparation.get()).and_then(|n|n.checked_add(binding_work)).ok_or("E_LIMIT: scene preparation work")?;
    let mut expression_budget=crate::owned_inference::Budget::new(observer_memory as u64,
        budget.fragment_work.checked_sub(fixed).ok_or("E_LIMIT: original expression preparation work")?);
    let expression=match collision{
        Some((geometry,policy))=>expression_surface::Bound::read(native,geometry,policy,&asset.asset,&mut expression_budget,cancel)?,
        None=>None,
    };
    if expression.is_some(){bind_rendered_topology(native,&asset.asset,collision.ok_or("E_INVARIANT: original pose geometry")?.0,cancel)?;}
    let fixed=fixed.checked_add(expression_budget.work).ok_or("E_LIMIT: original expression preparation work")?;
    bounded.decoded_bytes=bounded.decoded_bytes.checked_sub(usize::try_from(expression_budget.live_bytes)?)
        .ok_or("E_RESOURCE_EXHAUSTED: simultaneous expression pose identities")?;
    bounded.fragment_work=budget.fragment_work.checked_sub(fixed).ok_or("E_RESOURCE_EXHAUSTED: scene decode and raster work")?;
    check(cancel)?;*observed=fixed;
    let mut projection=0;
    let frame=asset.render_observed_expression(width,height,&view,&bounded,cancel,per_fragment,&mut projection,expression.as_ref());
    let work=fixed.checked_add(projection).ok_or("E_LIMIT: scene total work")?;
    *observed=work;let frame=frame?;
    let mut position_agreement=Value::Null;let mut sampled_shading=Value::Null;let mut sampled_material=Value::Null;
    let mut meter=crate::owned_inference::Budget::new(observer_memory as u64,
        budget.fragment_work.checked_sub(work).ok_or("E_RESOURCE_EXHAUSTED: scene observer work")?);
    if let Some((geometry,policy))=collision{
        bind_rendered_topology(native,&frame.evaluated,geometry,cancel)?;
        let mut points=frame.evaluated.instances.iter().flat_map(|instance|
            instance.geometry.positions.iter().map(move |vertex|position(instance.world,*vertex)));
        let receipt=bind_rendered_joint_authority(native,geometry,&mut meter,cancel).and_then(|_|{
            crate::owned_mechanics::pose_binding::verify(native,geometry,view.time,policy,|_|{
                points.next().ok_or_else(||"E_BINDING: missing evaluated renderer position".into())
            },&mut meter,cancel)
        });
        *observed=work.checked_add(meter.work).ok_or("E_LIMIT: mechanical comparison work")?;
        position_agreement=receipt?;
        if points.next().is_some(){return Err("E_BINDING: unchecked evaluated renderer position".into());}
        drop(points);
        let shading=posed_surface_observation::observe(native,&frame.evaluated,policy,&mut meter,cancel);
        *observed=work.checked_add(meter.work).ok_or("E_LIMIT: mechanical shading observation work")?;
        sampled_shading=shading?;
    }
    if observe_material{
        let sampled=material_timeline::observe(native,&asset.asset,&frame.evaluated,&view,&mut meter,cancel);
        *observed=work.checked_add(meter.work).ok_or("E_LIMIT: mechanical material comparison work")?;
        sampled_material=sampled?;
    }
    let sampled_points=if surface_probes.is_null(){Value::Null}else{
        let observation=semantic_surface_probe::observe(native,surface_probes,&frame,settings["includeActualMaterialCoordinates"]==true,&mut meter,cancel);
        *observed=work.checked_add(meter.work).ok_or("E_LIMIT: exposed material point observation work")?;
        observation?
    };
    let posed_style=if style_projection.is_null(){Value::Null}else{
        let observation=spatial_style_projection::observe(native,settings,style_projection,&frame,&mut meter,cancel);
        *observed=work.checked_add(meter.work).ok_or("E_LIMIT: exposed K04 posed projection work")?;
        observation?
    };
    let work=*observed;
    let faces=frame.rendered.faces.iter().map(|(first,index)|{let instance=&frame.evaluated.instances[*index];json!({"first":first,"count":instance.geometry.triangles.len(),
        "node":instance.node,"component":instance.node_name,"mesh":instance.mesh,"primitive":instance.primitive,"material":instance.material})}).collect::<Vec<_>>();
    let actual_scattering=frame.evaluated.materials.iter().any(|material|
        matches!(material.volume_absorption,Some(volume_absorption::Law::Participating{..})));
    let metadata=json!({"schema":"asterion.native-raster/1","source":asset.source,"width":width,"height":height, "view":view.value(),"cameraDollyObservation":camera_observation,"timedDirectLightingObservation":light_observation,"faces":faces,
        "semanticBindings":frame.evaluated.bindings,"collisionTopologyBinding":collision.map(|_|"all-posed-indexed-primitives-including-invisible"),"collisionPositionBinding":position_agreement,"sampledPosedShadingObservation":sampled_shading,"sampledMaterialObservation":sampled_material,"sampledSurfacePointObservation":sampled_points,"posedStyleProjection":posed_style,"depth":{"units":"source world units","axis":"camera forward","uncovered":"positive infinity"},
        "faceIdUncovered":u32::MAX,
        "renderer":if view.directional_shadow.is_some_and(directional_shadow::Policy::has_environment){
            "direct GGX, explicit ambient, posed shadows and explicitly admitted sampled diffuse irradiance"
        }else if view.directional_shadow.is_some(){"direct GGX, explicit ambient and bounded posed directional visibility"}
            else{"direct GGX and explicit ambient; no shadows or global illumination"},
        "directionalShadowObservation":frame.view.directional_shadow.map(directional_shadow::Policy::describe),
        "effectiveParticipatingView":actual_scattering.then(||frame.view.value()),
        "nativeLightTransportReceipt":frame.rendered.light_transport.map(directional_shadow::Observation::value),
        "authoredNativeRGBSurfaceTransmission":frame.evaluated.materials.iter().any(|v|v.ray_transmission.is_some()),
        "authoredNativeParallelDielectricSlabTransmission":frame.evaluated.materials.iter().any(|v|v.dielectric_slab.is_some()),
        "authoredNativeGeometricMirror":frame.evaluated.materials.iter().any(|v|v.mirror_reflectance.is_some()),
        "authoredNativeLambertianBoundary":frame.evaluated.materials.iter().any(|v|v.diffuse_reflectance.is_some()),
        "authoredNativeTriangularDiffuseField":frame.evaluated.materials.iter()
            .any(|v|v.diffuse_reflectance.as_ref().is_some_and(lambertian::Law::is_chart)),
        "authoredNativeGgxConductor":frame.evaluated.materials.iter().any(|v|v.rough_conductor.is_some()),
        "authoredNativeAnisotropicConductor":frame.evaluated.materials.iter().any(|v|v.rough_axes.is_some()),
        "authoredNativeVolumeAbsorption":frame.evaluated.materials.iter().any(|v|v.volume_absorption.is_some()),
        "authoredNativeParticipatingMedia":actual_scattering,
        "authoredNativeWorldAffineVolumeAbsorption":frame.evaluated.materials.iter()
            .any(|v|matches!(v.volume_absorption,Some(volume_absorption::Law::Affine{..}))),
        "posedVisibleLightTransportOnly":true,
        "work":work,
        "workPolicy":"bounded native geometry plus conservative arithmetic per visited fragment","sourceProjectionOnly":true});
    check(cancel)?;let Rendered{rgba,depth,ids,front_opacity,..}=frame.rendered;
    Ok(SceneRaster{width,height,rgba,depth,face_ids:ids,front_fragment_opacity:front_opacity,metadata,work})
}

/// One decoded model and one raster per session. Clearing a disposable cache
/// cannot remove source knowledge or make an accepted file dependent on it.
#[derive(Default)]
pub struct NativeAssetCache{
    asset:Option<(String,Arc<NativeAsset>)>,frame:Option<(String,Arc<NativeRendered>)>,
}
impl NativeAssetCache{
    /// Full currently retained geometry, rigs, image pyramids, source metadata
    /// and frame buffers. Shared Arc targets are conservatively counted per
    /// owning edge so neither a cached pose nor a shared texture is omitted.
    pub fn resident_bytes(&self)->Result<u64>{let mut retained=RetainedScene(std::mem::size_of::<Self>()as u64);
        if let Some((key,value))=&self.asset{retained.text(key)?;retained.add(std::mem::size_of::<NativeAsset>()as u64+64)?;retained.text(&value.source)?;retained.asset(&value.asset)?;}
        if let Some((key,value))=&self.frame{retained.text(key)?;retained.add(std::mem::size_of::<NativeRendered>()as u64+64)?;retained.text(&value.source)?;
            retained.rendered(&value.rendered)?;retained.view(&value.view)?;retained.asset(&value.evaluated)?;}
        Ok(retained.0)
    }
    pub fn find(&self,key:&str)->Option<Arc<NativeAsset>>{self.asset.as_ref().filter(|(k,_)|k==key).map(|(_,a)|Arc::clone(a))}
    /// Construction and scoped resource callbacks run before taking the cache
    /// borrow, so their caller can account the session without reentrancy.
    pub fn retain(&mut self,key:String,asset:Arc<NativeAsset>){self.frame=None;self.asset=Some((key,asset));}
    pub fn clear_frame(&mut self){self.frame=None;}
    pub fn find_frame(&self,key:&str,width:u32,height:u32,view:&NativeView)->Result<Option<Arc<NativeRendered>>>{
        let wanted=format!("{key}:{width}:{height}:{}",serde_json::to_string(&view.value())?);
        Ok(self.frame.as_ref().filter(|(key,_)|key==&wanted).map(|(_,frame)|Arc::clone(frame)))
    }
    pub fn load(&mut self,key:&str,raw:&[u8],descriptor:&Value,origin:Value,budget:&RenderBudget,c:&AtomicBool)->Result<Arc<NativeAsset>>{
        if let Some(asset)=self.find(key){return Ok(asset);}
        self.asset=None;self.frame=None;
        let asset=Arc::new(NativeAsset::load(raw,descriptor,origin,budget,c)?);
        self.asset=Some((key.into(),Arc::clone(&asset)));Ok(asset)
    }
    pub fn load_mesh(&mut self,key:&str,descriptor:&Value,origin:Value,budget:&RenderBudget,c:&AtomicBool)->Result<Arc<NativeAsset>>{
        if let Some(asset)=self.find(key){return Ok(asset);}self.asset=None;self.frame=None;
        let asset=Arc::new(NativeAsset::from_mesh(descriptor,origin,budget,c)?);self.asset=Some((key.into(),Arc::clone(&asset)));Ok(asset)
    }
    pub fn load_mesh_resources(&mut self,key:&str,descriptor:&Value,origin:Value,budget:&RenderBudget,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,c:&AtomicBool)->Result<Arc<NativeAsset>>{
        if let Some(asset)=self.find(key){return Ok(asset);}self.asset=None;self.frame=None;
        let asset=Arc::new(NativeAsset::from_mesh_resources(descriptor,origin,budget,resolve,c)?);self.asset=Some((key.into(),Arc::clone(&asset)));Ok(asset)
    }
    pub fn frame(&mut self,key:&str,asset:&NativeAsset,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool)->Result<Arc<NativeRendered>>{
        let mut work=0;
        self.frame_observed(key,asset,width,height,view,budget,c,&mut work)
    }
    pub(crate) fn frame_observed(&mut self,key:&str,asset:&NativeAsset,width:u32,height:u32,view:&NativeView,budget:&RenderBudget,c:&AtomicBool,
        work:&mut u64)->Result<Arc<NativeRendered>>{
        let cache_key=format!("{key}:{width}:{height}:{}",serde_json::to_string(&view.value())?);
        if let Some((existing,frame))=&self.frame{if existing==&cache_key{return Ok(Arc::clone(frame));}}
        self.frame=None;let frame=Arc::new(asset.render_observed(width,height,view,budget,c,1,work)?);
        check(c)?;self.frame=Some((cache_key,Arc::clone(&frame)));Ok(frame)
    }
    pub(crate) fn preparation_state(&self)->Value{json!({"compiledScene":self.asset.is_some(),"rasterFrame":self.frame.is_some()})}
    pub(crate) fn empty_preparation_evidence()->Value{
        json!({"compiledSource":null,"raster":null})
    }
    /// Observe actual retained native scene/raster cache entries, not a second
    /// producer pass or a caller assertion. This is CPU renderer workspace
    /// evidence; it does not describe Vulkan tensor compilation or driver memory.
    pub(crate) fn preparation_evidence(&self,b:&mut crate::operative::Budget<'_>)->Result<Value>{
        use sha2::{Digest,Sha256};
        let scene=self.asset.as_ref().map(|(_,asset)|asset.source.as_str());
        let Some((_,frame))=&self.frame else{return Ok(json!({"compiledSource":scene,"raster":null}));};
        if Some(frame.source.as_str())!=scene{
            return Err("E_INTEGRITY: cached native raster does not bind its compiled scene".into());
        }
        let raster=&frame.rendered;
        let pixels=usize::try_from(u64::from(raster.width)*u64::from(raster.height))?;
        let rgba_bytes=pixels.checked_mul(4).ok_or("E_LIMIT: cached native raster extent")?;
        if pixels==0||raster.rgba.len()!=rgba_bytes||raster.depth.len()!=pixels||
            raster.ids.len()!=pixels||raster.front_opacity.len()!=pixels{
            return Err("E_INTEGRITY: exact native cached raster plane extents".into());
        }
        let work=(pixels as u64).checked_mul(16).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: cached native raster witness work")?;
        b.charge(work,0)?;
        let mut rgba=Sha256::new();let mut depth=Sha256::new();
        let mut face=Sha256::new();let mut front=Sha256::new();
        for row in raster.rgba.chunks(16384){b.check()?;rgba.update(row);}
        for row in raster.front_opacity.chunks(4096){b.check()?;front.update(row);}
        let mut encoded=[0u8;4096];
        for row in raster.depth.chunks(1024){
            b.check()?;
            for (dst,src) in encoded.chunks_exact_mut(4).zip(row){dst.copy_from_slice(&src.to_bits().to_le_bytes());}
            depth.update(&encoded[..row.len()*4]);
        }
        for row in raster.ids.chunks(1024){
            b.check()?;
            for (dst,src) in encoded.chunks_exact_mut(4).zip(row){dst.copy_from_slice(&src.to_le_bytes());}
            face.update(&encoded[..row.len()*4]);
        }
        Ok(json!({"compiledSource":scene,"raster":{"extent":[raster.width,raster.height],
            "rgbaSha256":format!("{:x}",rgba.finalize()),"depthF32LeSha256":format!("{:x}",depth.finalize()),
            "faceU32LeSha256":format!("{:x}",face.finalize()),"frontOpacitySha256":format!("{:x}",front.finalize())}}))
    }
    pub fn clear(&mut self){self.asset=None;self.frame=None;}
}

fn asset(s:&Session,address:&str,c:&AtomicBool)->Result<(String,Arc<Asset>)>{
    check(c)?;
    let key=format!("{}:{address}",s.revision);
    if let Some((_,asset))=s.scene_cache.borrow().entries.iter().find(|(k,_)|*k==key){return Ok((key,Arc::clone(asset)));}
    // Drop the previous decoded asset before allocating its replacement. A
    // session never retains an unbounded collection of decoded texture sets.
    {let mut cache=s.scene_cache.borrow_mut();cache.entries.clear();cache.frame=None;}
    let asset=Arc::new(Asset::load(&s.env()?,address,&s.scene_budget,c)?);
    check(c)?;s.scene_cache.borrow_mut().entries.push_back((key.clone(),Arc::clone(&asset)));
    Ok((key,asset))
}
fn frame(s:&Session,key:&str,asset:&Asset,width:u32,height:u32,c:&AtomicBool)->Result<Arc<Rendered>>{
    if !s.yaw.is_finite(){return Err("E_TYPE: camera orbit".into());}
    let key=format!("{key}:{width}:{height}:{:08x}",s.yaw.to_bits());
    check(c)?;
    if let Some((existing,frame))=&s.scene_cache.borrow().frame{if *existing==key{return Ok(Arc::clone(frame));}}
    s.scene_cache.borrow_mut().frame=None;
    let rendered=Arc::new(render(asset,width,height,s.yaw,&s.scene_budget,c)?);
    check(c)?;s.scene_cache.borrow_mut().frame=Some((key,Arc::clone(&rendered)));
    Ok(rendered)
}

/// Render the document-authored asset with the same pinned runtime used by
/// machine inspection and selection. No host paths or external URIs are opened.
pub fn draw(s:&Session,f:&mut Frame,address:&str,rect:[f32;4],c:&AtomicBool)->Result<()>{
    if rect.iter().any(|v|!v.is_finite())||rect[2]<1.||rect[3]<1.{return Err("E_RANGE: scene viewport rectangle".into());}
    let width=rect[2].round()as u32;let height=rect[3].round()as u32;
    let (key,asset)=asset(s,address,c)?;let rendered=frame(s,&key,&asset,width,height,c)?;
    let (x,y)=(rect[0].round()as i64,rect[1].round()as i64);let (fw,fh)=(f.pixels.width()as i64,f.pixels.height()as i64);
    for row in 0..i64::from(height){
        if row%32==0{check(c)?;}let py=y+row;if py<0||py>=fh{continue;}
        let start=0i64.max(-x);let end=i64::from(width).min(fw-x);if start>=end{continue;}
        let dst=((py*fw+x+start)*4)as usize;let src=((row*i64::from(width)+start)*4)as usize;let len=((end-start)*4)as usize;
        f.pixels.data_mut()[dst..dst+len].copy_from_slice(&rendered.rgba[src..src+len]);
    }
    let action=json!({"method":"scenePick","address":address,"expected":s.revision,"width":width,"height":height,"view":format!("{:08x}",s.yaw.to_bits())});
    f.hits.push(Hit{rect:[x as f32,y as f32,width as f32,height as f32],action:action.clone()});
    let label=asset.description["scene"]["name"].as_str().unwrap_or("3D asset");
    f.semantics.push(AccessibleNode{rect,role:"image",label:format!("{label}; select a visible surface to inspect its authored meaning"),action:None});
    let mut visible=BTreeMap::<usize,([u32;4],[u32;2],f32)>::new();
    for (at,face) in rendered.ids.iter().enumerate(){
        if at%65536==0{check(c)?;}if *face==u32::MAX{continue;}
        let p=[at as u32%width,at as u32/width];let distance=(p[0]as f32-width as f32/2.).powi(2)+(p[1]as f32-height as f32/2.).powi(2);
        let at=rendered.faces.partition_point(|(first,_)|*first<=*face)-1;let instance=rendered.faces[at].1;
        if visible.len()>=1024&&!visible.contains_key(&instance){continue;}
        let entry=visible.entry(instance).or_insert(([p[0],p[1],p[0],p[1]],p,distance));
        entry.0[0]=entry.0[0].min(p[0]);entry.0[1]=entry.0[1].min(p[1]);entry.0[2]=entry.0[2].max(p[0]);entry.0[3]=entry.0[3].max(p[1]);
        if distance<entry.2{entry.1=p;entry.2=distance;}
    }
    for (index,(bounds,pixel,_)) in visible{
        if f.semantics.len()>=1024{break;}let instance=&asset.instances[index];
        let label=asset.bindings.as_array().unwrap().iter().find(|b|b["node"]==instance.node&&(b["primitive"].is_null()||b["primitive"]==instance.primitive))
            .and_then(|b|b["label"].as_str()).unwrap_or(&instance.node_name);
        let mut action=action.clone();action["x"]=json!(pixel[0]);action["y"]=json!(pixel[1]);
        f.semantics.push(AccessibleNode{rect:[x as f32+bounds[0]as f32,y as f32+bounds[1]as f32,(bounds[2]-bounds[0]+1)as f32,(bounds[3]-bounds[1]+1)as f32],
            role:"button",label:format!("Select {label}"),action:Some(action)});
    }
    Ok(())
}

fn pick(s:&Session,q:&Value,c:&AtomicBool)->Result<Value>{
    if q["expected"]!=s.revision{return Err("E_CONFLICT: stale asset selection".into());}
    if q["view"]!=format!("{:08x}",s.yaw.to_bits()){return Err("E_CONFLICT: stale asset camera".into());}
    let width=q["width"].as_u64().filter(|n|(1..=4096).contains(n)).ok_or("E_RANGE: viewport width")? as u32;
    let height=q["height"].as_u64().filter(|n|(1..=4096).contains(n)).ok_or("E_RANGE: viewport height")? as u32;
    let x=q["x"].as_u64().filter(|n|*n<u64::from(width)).ok_or("E_RANGE: selection x")? as u32;
    let y=q["y"].as_u64().filter(|n|*n<u64::from(height)).ok_or("E_RANGE: selection y")? as u32;
    let address=string(q,"address")?;let (key,asset)=asset(s,address,c)?;
    let rendered=frame(s,&key,&asset,width,height,c)?;let face=rendered.ids[(y*width+x)as usize];
    let mut result=json!({"address":address,"revision":s.revision,"assetRevision":asset.description["revision"],
        "binary":asset.description["binary"],"pixel":[x,y],"viewport":[rendered.width,rendered.height],
        "rasterWork":rendered.work,"budget":s.scene_budget.describe(),"selection":null});
    if face==u32::MAX{return Ok(result);}
    let &(first,index)=rendered.faces.iter().rev().find(|(first,_)|*first<=face).ok_or("E_INTEGRITY: rendered primitive identity")?;
    let instance=&asset.instances[index];let triangle=(face-first)as usize;
    let indices=instance.geometry.triangles.get(triangle).ok_or("E_INTEGRITY: rendered triangle identity")?;
    let bindings=asset.bindings.as_array().ok_or("E_TYPE: semantic bindings")?.iter()
        .filter(|binding|binding["node"]==instance.node&&(binding["primitive"].is_null()||binding["primitive"]==instance.primitive)&&
            (binding["triangle"].is_null()||binding["triangle"]==triangle)).cloned().collect::<Vec<_>>();
    result["selection"]=json!({"node":instance.node,"name":instance.node_name,"mesh":instance.mesh,"primitive":instance.primitive,
        "triangle":triangle,"indices":indices,"material":instance.face_material(triangle),"semanticBindings":bindings,
        "authority":"authored bindings only; no inferred semantic identity"});
    if let Some(role)=instance.observed_role(triangle){result["selection"]["observedFaceRole"]=role;}
    Ok(result)
}

/// Inspection and host-selected render budgets do not grant component execution
/// or mutate the source. Selection is transient workspace state only.
pub fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    match string(q,"method")?{
        "sceneDescribe"=>{let(_,asset)=asset(s,string(q,"address")?,c)?;Ok(asset.description.clone())},
        "sceneBudget"=>{
            let budget=RenderBudget::from_value(q.get("budget"))?;check(c)?;
            s.scene_budget=budget;*s.scene_cache.borrow_mut()=AssetCache::default();
            Ok(json!({"budget":s.scene_budget.describe(),"authority":"host request","sourceChanged":false}))
        },
        "scenePick"=>{let result=pick(s,q,c)?;check(c)?;s.workspace_results.insert("asset-selection".into(),result.clone());Ok(result)},
        _=>Err("E_CAPABILITY: asset scene method".into()),
    }
}

#[cfg(test)]
mod tests{
    #[test]
    fn original_sparse_index_validation_charges_binary_work_before_observation()->super::Result<()>{
        let document=super::read_material_document(br#"{"asset":{"version":"2.0"},"buffers":[{"byteLength":12}],"bufferViews":[{"buffer":0,"byteLength":2},{"buffer":0,"byteOffset":4,"byteLength":8}],"accessors":[{"componentType":5126,"count":3,"type":"SCALAR","sparse":{"count":2,"indices":{"bufferView":0,"componentType":5121},"values":{"bufferView":1}}}]}"#)?;
        let mut original=[0u8;12];original[1]=2;
        let mut spent=0u64;
        let failed=super::validate_buffers(&document,&original,|cost|{
            spent=spent.checked_add(cost).filter(|n|*n<=4).ok_or("test work grant")?;Ok(())
        });
        assert!(failed.unwrap_err().to_string().contains("test work grant"));
        spent=0;
        super::validate_buffers(&document,&original,|cost|{spent+=cost;Ok(())})?;
        assert_eq!(spent,6); // buffer, views, accessor and two binary indices
        original[1]=0;
        assert!(super::validate_buffers(&document,&original,|_|Ok(())).is_err());
        Ok(())
    }
    use super::*;
    fn explicit_fixture_view()->Value{json!({"mode":"uv","camera":{"position":[0,0,3],"target":[0,0,0],"up":[0,1,0],
        "projection":"orthographic","height":3,"near":0.1,"far":10},"lighting":{"ambient":[1,1,1],"exposure":1,"toneMap":"linear","directional":[]},
        "background":[0,0,0,0]})}
    fn explicit_fixture_mesh()->Value{json!({"positions":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]],
        "uvs":[[0,0],[1,0],[0,1]]})}
    #[test]
    fn picked_native_face_selectors_do_not_leak_into_the_other_sheet(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let mut source=json!({"components":[{"id":"coat",
            "vertices":[[-1.,-1.,0.],[1.,-1.,0.],[-1.,1.,0.],[1.,1.,0.]],"triangles":[[0,1,2],[1,3,2]],
            "uv":[[0.,0.],[1.,0.],[0.,1.],[1.,1.]]}],
            "semanticBindings":[{"component":"coat","triangle":0,"target":"outer"},
                                {"component":"coat","triangle":1,"target":"lining"}]});
        let asset=NativeAsset::from_mesh(&source,json!({}),&budget,&c).unwrap();
        let view=NativeView::from_value(&explicit_fixture_view()).unwrap();
        let frame=asset.render(64,64,&view,&budget,&c).unwrap();
        for (face,target) in [(0u32,"outer"),(1,"lining")]{
            let pixel=frame.rendered.ids.iter().position(|&i|i==face).unwrap();
            let picked=asset.pick(&frame,(pixel%64)as u32,(pixel/64)as u32,&c).unwrap();
            let selector=&picked["selection"];
            let node=selector["node"].as_u64().unwrap() as usize;
            let primitive=selector["primitive"].as_u64().unwrap() as usize;
            let triangle=selector["triangle"].as_u64().unwrap() as usize;
            assert!(asset.contains_source_triangle(node,primitive,triangle));
            assert!(!asset.contains_source_triangle(node,primitive,usize::MAX));
            assert!(!asset.contains_source_triangle(usize::MAX,primitive,triangle));
            assert_eq!(picked["selection"]["semanticBindings"].as_array().unwrap().len(),1);
            assert_eq!(picked["selection"]["semanticBindings"][0]["target"],target);
        }
        let mut mark_view=view.clone();mark_view.selected=Some("outer".into());
        let marked=asset.render(64,64,&mark_view,&budget,&c).unwrap();
        assert_eq!(marked.rendered.ids,frame.rendered.ids);
        let mut tinted=0;
        for (i,&face) in frame.rendered.ids.iter().enumerate(){
            let at=4*i;
            let diff=marked.rgba()[at..at+4]!=frame.rgba()[at..at+4];
            if face==0&&diff{tinted+=1;}else if face!=0{assert!(!diff);}
        }
        assert!(tinted>0);
        source["semanticBindings"][0]["triangle"]=json!(99);
        assert!(NativeAsset::from_mesh(&source,json!({}),&budget,&c).is_err());
    }
    #[test]
    fn independently_verified_expression_scene_saves_and_reopens_native_pose_without_sidecar(){
        let cancel=AtomicBool::new(false);let render=RenderBudget::default();
        let mut numeric=crate::owned_inference::Budget::new(1<<28,1<<31);
        let key=|n|json!({"numerator":n,"denominator":1});
        let a=key(0);let z=key(1);
        let driver=[[-1.,-1.,0.],[0.,-1.,0.],[-1.,0.,0.]];
        let moving=[[2.,0.,0.],[3.,0.,0.],[2.,1.,0.]];
        let bindings=(0..3).flat_map(|vertex|(0..3).map(move |axis|
            json!({"kind":"component","id":"driver","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let n=driver.into_iter().flatten().collect::<Vec<_>>();
        let pose=json!({"coordinates":n,"velocity":(vec![0.;9])});
        let mut positions=Vec::new();
        for vertex in 0..3{
            let p=(0..3).map(|axis|json!({"op":"coordinate","index":3*vertex+axis})).collect::<Vec<_>>();
            positions.push(json!({"id":vertex,"position":p,"source":{"component":"driver","vertex":vertex}}));
        }
        for (vertex,p) in moving.iter().enumerate(){
            let h=json!({"op":"mul","args":[0.5,{"op":"sin","args":[{"op":"time"}]}]});
            positions.push(json!({"id":vertex+3,"position":[json!(p[0]),json!(p[1]),h],
                "source":{"component":"panel","vertex":vertex}}));
        }
        let original=json!({"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
            "sourceBindings":bindings,"jointEnvelopes":[],"expressionPoseComponents":["panel"],"vertices":positions,
            "triangles":[{"id":0,"vertices":[0,1,2],"thickness":0.,"source":{"component":"driver","triangle":0}},
                {"id":1,"vertices":[3,4,5],"thickness":0.,"source":{"component":"panel","triangle":0}}],
            "surfacePhysics":{"driver":{"domain":"surface","thickness":0.},"panel":{"domain":"surface","thickness":0.}}});
        let clock=json!({"start":a,"end":z,"units":"s"});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "warmStart":false,"residualTolerance":1e-8,"maximumIterations":4,"maximumExpressionNodes":128,"maximumExpressionDepth":16,
            "continuous":{"maximumIntervals":16,"maximumDepth":5,"minimumParameterWidth":0.001,"scaledTolerance":1e-8},
            "collision":{"maximumVertices":6,"maximumTriangles":2,"maximumPairs":1,"maximumCoverageCells":4,"leafTriangles":2,
                "maximumIntervals":16,"maximumDepth":5,"minimumParameterWidth":0.001}});
        let values=json!({"time":0.,"dt":1.,"clock":clock,"damping":0.,"trajectory":{"interpolation":"linear"},
            "state":pose,"inverseMass":{"diagonal":(vec![1.;9])},"forces":(vec![0.;9]),"coordinateUnits":(vec!["m";9]),"forceUnits":(vec!["N";9]),
            "constraints":[],"collisionGeometry":original});
        let solved=crate::owned_mechanics::execute(&program,&values,&mut numeric,&cancel).unwrap();
        assert_eq!(solved["converged"],true);
        let position_policy=json!({"maximumExpressionNodes":128,"maximumExpressionDepth":16,"absoluteMetres":1e-5,"relative":4e-6});
        let mut timeline=json!({"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
            "channels":[],"cloth":[],"times":[a,z],"duration":z,"periodic":false,
            "coordinatePath":{"schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear","bindings":bindings,
                "retainedExpressionPositionPolicy":position_policy,"states":[pose,solved["state"]],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":clock}]}});
        let witness=crate::owned_mechanics::pose_binding::verify_continuous_binding(
            &timeline,&json!([solved]),&original,&mut numeric,&cancel).unwrap();
        timeline["coordinateProofBinding"]=witness;
        timeline["retainedExpressionPoseGeometry"]=original;
        let scene=json!({"components":[{"id":"driver","vertices":driver,"triangles":[[0,1,2]],"material":0},
                {"id":"panel","vertices":moving,"triangles":[[0,1,2]],"material":0}],
            "joints":[],"frame":"world","lengthUnit":"m","matrixConvention":"row-major",
            "skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "materials":[{"id":"solid","base_color":[0.2,0.6,0.4,1.],"metallic":0.,"roughness":0.8}],"timeline":timeline});
        let bytes=serde_json::to_vec(&scene).unwrap();
        let reopen:Value=serde_json::from_slice(&bytes).unwrap();
        let view=NativeView::from_value(&json!({"animation":0,"time":0.5,"loopAnimation":false})).unwrap();
        let asset=NativeAsset::from_mesh(&reopen,Value::Null,&render,&cancel).unwrap();
        let first=asset.render(32,32,&NativeView::default(),&render,&cancel).unwrap();
        assert_eq!(first.evaluated.instances[1].geometry.positions[0][2],0.);
        let actual=asset.render(32,32,&view,&render,&cancel).unwrap();
        let panel=&actual.evaluated.instances[1];
        assert_eq!(panel.world,IDENTITY);
        assert!((f64::from(panel.geometry.positions[0][2])-0.5*libm::sin(0.5)).abs()<1e-6);
        assert_eq!(panel.geometry.triangles,vec![[0,1,2]]);
        let mut changed=reopen.clone();
        changed["timeline"]["retainedExpressionPoseGeometry"]["vertices"][3]["position"][2]=json!(0.);
        assert!(NativeAsset::from_mesh(&changed,Value::Null,&render,&cancel).is_err());
        let mut changed=reopen;
        changed["timeline"]["coordinatePath"]["retainedExpressionPositionPolicy"]["absoluteMetres"]=json!(1.);
        assert!(NativeAsset::from_mesh(&changed,Value::Null,&render,&cancel).is_err());
    }

    #[test]
    fn exact_observed_face_scope_reopens_in_native_and_conventional_viewports(){
        let c=AtomicBool::new(false);let render=RenderBudget::default();
        let stamps=["a".repeat(64),"b".repeat(64)];
        let source=json!({"frame":"metric-source","lengthUnit":"m","joints":[],
            "materials":[{"id":"surface","base_color":[0.6,0.6,0.6,1.],"metallic":0.0,"roughness":1.0}],
            "components":[{"id":"panel","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[-1.,1.,0.],[1.,1.,0.]],
                "triangles":[[0,1,2],[1,3,2]],"uv":[[0.,0.],[1.,0.],[0.,1.],[1.,1.]],"material":0,
                "faceLabels":["seen-panel","stereo-region-unobserved"],"reconstructionEvidence":{"semanticAttachments":{
                    "authority":"signed-naming-on-actual-two-original-surface-correspondence","canonicalFact":false}}}],
            "extras":{"asterionStereoObservedRegions":{"schema":"asterion.stereo-observed-face-labels/1",
                "component":"panel","sourceSha256":stamps,"faceLabels":["seen-panel","stereo-region-unobserved"],"taxonomyAuthority":false}}});
        let view=NativeView::from_value(&explicit_fixture_view()).unwrap();
        let inspect=|asset:NativeAsset|{
            let frame=asset.render(64,64,&view,&render,&c).unwrap();
            let pick=|face|{
                let pixel=frame.rendered.ids.iter().position(|v|*v==face).unwrap();
                asset.pick(&frame,(pixel%64)as u32,(pixel/64)as u32,&c).unwrap()
            };
            let seen=pick(0);
            let unknown=pick(1);
            assert_eq!(seen["selection"]["observedFaceRole"]["label"],"seen-panel");
            assert_eq!(seen["selection"]["observedFaceRole"]["taxonomyAuthority"],false);
            assert_eq!(unknown["selection"]["observedFaceRole"]["state"],"unknown");
            assert!(unknown["selection"]["observedFaceRole"]["label"].is_null());
        };
        inspect(NativeAsset::from_mesh(&source,json!({}),&render,&c).unwrap());
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let encoded=crate::owned_codec::encode(&codec,&json!({"actual":source}),
            &mut crate::owned_inference::Budget::new(1<<24,1<<28),&c).unwrap();
        let bytes=encoded["bytes"]["nativeBytes"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()as u8).collect::<Vec<_>>();
        inspect(NativeAsset::load(&bytes,&Value::Null,json!({}),&render,&c).unwrap());
    }

    fn authored_material_fixture()->Value{
        let times=json!([{"numerator":0,"denominator":1},{"numerator":1,"denominator":3},{"numerator":1,"denominator":1}]);
        json!({"materials":[{"baseColor":[0.2,0.2,0.2,1.],"alphaMode":"BLEND","doubleSided":true}],
            "components":[
                {"id":"acted","vertices":[[-1.,0.,0.],[-0.1,0.,0.],[-1.,0.9,0.]],"triangles":[[0,1,2]],"faceMaterials":[0]},
                {"id":"protected","vertices":[[0.1,0.,0.],[1.,0.,0.],[0.1,0.9,0.]],"triangles":[[0,1,2]],"material":0}],
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"times":times,"duration":times[2],
                "materialChannels":{"schema":"asterion.native-material-timeline/1","times":times,"channels":[
                    {"component":"acted","material":0,"property":"base-color-linear-rgb","interpolation":"smooth-c1","values":[[1.,0.,0.],[0.,0.,1.],[1.,0.,0.]]},
                    {"component":"acted","material":0,"property":"blend-opacity","interpolation":"linear","values":[[1.],[0.5],[1.]]},
                    {"component":"acted","material":0,"property":"emissive-linear-rgb","interpolation":"smooth-c1","values":[[0.,0.,0.],[0.,0.,0.25],[0.,0.,0.]]}]}}})
    }
    #[test]
    fn actual_material_visibility_keeps_the_exact_left_side_of_a_rounded_clock_cutoff()->Result<()>{
        let c=AtomicBool::new(false);
        let mut mesh=authored_material_fixture();
        mesh["materials"][0]["alphaMode"]=json!("MASK");
        mesh["materials"][0]["alphaCutoff"]=json!(0.5);
        mesh["timeline"]["materialChannels"]["channels"]=json!([{"component":"acted","material":0,
            "property":"surface-visibility","interpolation":"step","values":[[1.],[1.],[0.]]}]);
        let mut view=explicit_fixture_view();view["mode"]=json!("surface");
        view["animation"]=json!(0);view["loopAnimation"]=json!(false);view["time"]=json!(1.);
        let near=json!({"numerator":(1u64<<54)-1,"denominator":1u64<<54});
        view["cameraSourceTime"]=near.clone();
        let budget=RenderBudget::default();
        let resolve=|_:&str,_:usize,_:&AtomicBool|Err("no fixture resources".into());
        let mut work=0;
        let before=rasterize_native_scene_observed(&mesh,&view,48,48,&budget,&resolve,&c,&mut work)?;
        view["cameraSourceTime"]=json!({"numerator":1,"denominator":1});
        let at=rasterize_native_scene_observed(&mesh,&view,48,48,&budget,&resolve,&c,&mut work)?;
        let observed=&before.metadata["sampledMaterialObservation"]["channels"][0];
        assert_eq!(observed["exactVisibilitySourceClock"],near);
        assert_eq!(observed["discreteMaskVisibility"],true);
        assert_eq!(at.metadata["sampledMaterialObservation"]["channels"][0]["discreteMaskVisibility"],false);
        assert!(before.face_ids.contains(&0)&&!at.face_ids.contains(&0));
        assert!(before.face_ids.contains(&1)&&at.face_ids.contains(&1));
        Ok(())
    }
    #[test]
    fn actual_cpu_scene_cache_eviction_rebuilds_every_raster_plane()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=crate::operative::Budget::new(crate::operative::Limits::default(),&cancel);
        let budget=RenderBudget::default();
        let data=json!({"materials":[{"baseColor":[0.5,0.2,0.1,1.],"doubleSided":true}],
            "components":[{"id":"test","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],
                "triangles":[[0,1,2]],"material":0}]});
        let view=NativeView::from_value(&json!({"camera":{"projection":"perspective","position":[0.,0.,3.],
            "target":[0.,0.,0.],"up":[0.,1.,0.],"near":0.01,"far":10.,"verticalFovDegrees":55.}}))?;
        let mut cache=NativeAssetCache::default();
        let asset=cache.load_mesh("exact-native-fixture",&data,json!({}),&budget,&cancel)?;
        // Before the ordinary viewport runs, only the prepared scene exists.
        assert!(cache.preparation_evidence(&mut b)?["raster"].is_null());
        let frame=cache.frame("exact-native-fixture",&asset,24,16,&view,&budget,&cancel)?;
        let first=cache.preparation_evidence(&mut b)?;
        let pick=asset.pick(&frame,12,8,&cancel)?;
        assert!(pick["selection"].is_object());
        assert_eq!(first["raster"]["extent"],json!([24,16]));
        assert_eq!(first["raster"]["rgbaSha256"],hash(frame.rgba()));
        assert_eq!(first["compiledSource"],pick["source"]);
        drop(frame);drop(asset);cache.clear();
        assert_eq!(cache.preparation_evidence(&mut b)?,NativeAssetCache::empty_preparation_evidence());
        let asset=cache.load_mesh("exact-native-fixture",&data,json!({}),&budget,&cancel)?;
        let frame=cache.frame("exact-native-fixture",&asset,24,16,&view,&budget,&cancel)?;
        assert_eq!(cache.preparation_evidence(&mut b)?,first);
        assert_eq!(asset.pick(&frame,12,8,&cancel)?,pick);
        Ok(())
    }
    #[test]
    fn actual_material_mode_displays_mapped_base_and_pick_reads_live_optics() -> Result<()>{
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let data=json!({"materials":[{"id":"actual-paint","base_color":[1.,1.,1.,1.],"ior":2.,"roughness":0.625,"metallic":0.25,
            "baseTexture":{"shape":[1,1,4],"values":[220,40,60,255],"uvSet":1,
                "sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"clamp"}}}],
            "components":[{"id":"test","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uvSets":{"1":[[0.,0.],[1.,0.],[0.5,1.]]},"material":0}]});
        let asset=NativeAsset::from_mesh(&data,json!({}),&budget,&c)?;
        let state=|mode:&str,radiance:f64|json!({"mode":mode,"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":55.},
            "lighting":{"ambient":[0.,0.,0.],"hemisphere":[0.,0.,0.],"directional":[{"direction":[0.,0.,1.],"radiance":[radiance,radiance,radiance]}],
                "exposure":1.,"toneMap":"linear"}});
        let first=asset.render(64,64,&NativeView::from_value(&state("material",1.))?,&budget,&c)?;
        let second=asset.render(64,64,&NativeView::from_value(&state("material",0.15))?,&budget,&c)?;
        assert_eq!(first.rgba(),second.rgba());
        assert_eq!(&first.rgba()[(32*64+32)*4..(32*64+32)*4+4],&[220,40,60,255]);
        let lit=asset.render(64,64,&NativeView::from_value(&state("surface",0.15))?,&budget,&c)?;
        assert_ne!(first.rgba(),lit.rgba());
        let chosen=asset.pick(&first,32,32,&c)?;
        let sample=&chosen["selection"]["materialState"];
        assert_eq!(sample["dielectricIor"],2.);
        assert_eq!(sample["roughness"],0.625);
        assert_eq!(sample["baseTexture"]["uvSet"],1);
        assert_eq!(sample["activeLaw"],"ordinary-metallic-roughness");
        Ok(())
    }

    #[test]
    fn actual_native_material_harmonic_is_not_sampled_key_blending()->Result<()>{
        let mut source=authored_material_fixture();
        let times=json!([{"numerator":0,"denominator":1},{"numerator":1,"denominator":1},{"numerator":6,"denominator":1}]);
        source["timeline"]["times"]=times.clone();source["timeline"]["duration"]=times[2].clone();
        source["timeline"]["materialChannels"]=json!({"schema":"asterion.native-material-timeline/1",
            "times":times,"channels":[{"component":"acted","material":0,"property":"base-color-linear-rgb",
                "interpolation":"harmonic-periodic","period":{"numerator":3,"denominator":1},
                "offset":[0.60,0.2,0.2],"terms":[{"order":1,"sin":[0.,0.,0.],"cos":[0.08,0.,0.]}]}]});
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let resolve=|_:&str,_:usize,_:&AtomicBool|Err("no fixture resources".into());
        let mut view=explicit_fixture_view();view["mode"]=json!("surface");
        view["animation"]=json!(0);view["loopAnimation"]=json!(false);
        let mut work=0;
        let first=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
        view["time"]=json!(1.5);
        let mid=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
        let observed=&mid.metadata["sampledMaterialObservation"];
        assert_eq!(observed["closedValueAndDerivative"],true);
        assert_eq!(observed["channels"][0]["actualHarmonicSourceLaw"],true);
        assert!((observed["channels"][0]["sampledActual"][0].as_f64().unwrap()-0.52).abs()<2e-7);
        view["time"]=json!(6);
        let end=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
        assert_eq!(first.rgba,end.rgba);
        let mut changed=false;
        for (i,&id) in first.face_ids.iter().enumerate(){
            let a=&first.rgba[i*4..(i+1)*4];let z=&mid.rgba[i*4..(i+1)*4];
            if id==0{changed|=a!=z;}else if id==1{assert_eq!(a,z);}
        }
        assert!(changed);
        source["timeline"]["materialChannels"]["channels"][0]["terms"][0]["cos"][0]=json!(0.6);
        assert!(rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work).is_err());
        Ok(())
    }

    #[test]
    fn actual_material_curves_recolor_only_the_owned_face_and_observe_the_real_blend()->Result<()>{
        let source=authored_material_fixture();let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let mut view=explicit_fixture_view();view["mode"]=json!("surface");view["animation"]=json!(0);view["loopAnimation"]=json!(false);
        let mut work=0;
        let resolve=|_:&str,_:usize,_:&AtomicBool|Err("no fixture resources".into());
        let first=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
        view["time"]=json!(1./6.);
        let middle=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
        view["time"]=json!(1./3.);
        let key=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
        let receipt=&middle.metadata["sampledMaterialObservation"];
        assert_eq!(receipt["state"],"observed-agreement");
        assert_eq!(receipt["channels"][0]["sampledActual"],json!([0.5,0.,0.5]));
        assert_eq!(receipt["channels"][1]["sampledActual"],json!([0.75]));
        assert_eq!(receipt["channels"][2]["sampledActual"],json!([0.,0.,0.125]));
        assert_eq!(receipt["closedValueAndDerivative"],false);
        assert_eq!(first.face_ids,middle.face_ids);
        assert_eq!(first.face_ids,key.face_ids);
        let mut acted=0;let mut protected=0;
        for(i,id)in first.face_ids.iter().copied().enumerate(){let start=4*i;
            match id{
                0=>{acted+=1;assert_ne!(&first.rgba[start..start+4],&key.rgba[start..start+4]);
                    assert_eq!(first.rgba[start+3],255);assert_eq!(key.rgba[start+3],128);},
                1=>{protected+=1;assert_eq!(&first.rgba[start..start+4],&key.rgba[start..start+4]);},
                _=>(),
            }
        }
        assert!(acted>0&&protected>0);
        let mut bad=source.clone();bad["timeline"]["materialChannels"]["times"][1]=json!({"numerator":1,"denominator":2});
        assert!(rasterize_native_scene_observed(&bad,&view,48,48,&budget,&resolve,&c,&mut work).is_err());
        let mut bad=source.clone();bad["timeline"]["duration"]=json!({"numerator":9007199254740993u64,"denominator":9007199254740992u64});
        let failure=rasterize_native_scene_observed(&bad,&view,48,48,&budget,&resolve,&c,&mut work);
        assert!(failure.err().expect("aliased f64 duration must not pass exact rational check").to_string().contains("exact native duration"));
        let mut bad=source.clone();bad["materials"][0]["alphaMode"]=json!("OPAQUE");
        assert!(rasterize_native_scene_observed(&bad,&view,48,48,&budget,&resolve,&c,&mut work).is_err());
        Ok(())
    }
    #[test]
    fn named_palette_binding_renders_and_animates_the_same_exact_component_as_its_original_slot()->Result<()>{
        let cancel=AtomicBool::new(false);let budget=RenderBudget::default();
        let resolve=|_:&str,_:usize,_:&AtomicBool|Err("no fixture resources".into());
        let mut indexed=authored_material_fixture();
        indexed["materials"][0]["id"]=json!("owned-glaze");
        indexed["materials"][0]["baseColor"]=json!([0.2,0.6,0.4,1.]);
        indexed["components"][0].as_object_mut().ok_or("material fixture component")?.remove("faceMaterials");
        indexed["components"][0]["material"]=json!(0);
        let mut named=indexed.clone();named["components"][0]["material"]=json!("owned-glaze");
        let rest=NativeAsset::from_mesh(&named,json!({}),&budget,&cancel)?;
        assert_eq!(rest.asset.materials[rest.asset.instances[0].face_material(0)].base,[0.2,0.6,0.4,1.]);
        let mut view=explicit_fixture_view();view["mode"]=json!("surface");view["animation"]=json!(0);
        view["loopAnimation"]=json!(false);view["time"]=json!(1./6.);
        let mut left=0;let mut right=0;
        let expected=rasterize_native_scene_observed(&indexed,&view,48,48,&budget,&resolve,&cancel,&mut left)?;
        let actual=rasterize_native_scene_observed(&named,&view,48,48,&budget,&resolve,&cancel,&mut right)?;
        assert_eq!(actual.face_ids,expected.face_ids);
        assert!(actual.face_ids.contains(&0)&&actual.face_ids.contains(&1));
        assert_eq!(actual.rgba,expected.rgba);
        assert_eq!(actual.metadata["sampledMaterialObservation"],expected.metadata["sampledMaterialObservation"]);
        assert_eq!(actual.metadata["sampledMaterialObservation"]["channels"][0]["sampledActual"],json!([0.5,0.,0.5]));
        named["components"][0]["material"]=json!("unbound-material");
        assert!(NativeAsset::from_mesh(&named,json!({}),&budget,&cancel).is_err());
        Ok(())
    }
    #[test]
    fn authored_pbr_and_uv_channels_match_independent_static_poses_and_leave_shared_catalog_neighbor_exact()->Result<()>{
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let resolve=|_:&str,_:usize,_:&AtomicBool|Err("no fixture resources".into());
        let mut base=authored_material_fixture();
        base["materials"][0]=json!({"baseColor":[0.45,0.42,0.38,1.],"metallic":0.2,"roughness":0.25,"doubleSided":true,
            "baseTexture":{"shape":[1,2,4],"values":[220,70,30,255,45,95,200,255],"offset":[-0.25,0.],
                "sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"clamp"}},
            "normalTexture":{"shape":[1,1,4],"values":[215,123,238,255],"strength":0.0},
            "occlusionTexture":{"shape":[1,1,4],"values":[25,255,255,255],"strength":0.0}});
        for component in [0,1]{
            base["components"][component]["uvs"]=json!([[0.5,0.5],[0.5,0.5],[0.5,0.5]]);
        }
        let mut view=explicit_fixture_view();view["mode"]=json!("surface");view["animation"]=json!(0);view["loopAnimation"]=json!(false);
        view["lighting"]=json!({"ambient":[0.15,0.15,0.15],"exposure":1,"toneMap":"linear",
            "directional":[{"direction":[-0.18,0.12,1.],"radiance":[1.4,1.4,1.4]}]});
        let cases=[
            ("metallic-factor","GGX-metallic-factor-before-blue-texture-channel",json!([[0.2],[0.8],[0.2]]),json!([0.5])),
            ("roughness-factor","GGX-roughness-factor-before-green-texture-channel-and-renderer-floor",json!([[0.25],[0.75],[0.25]]),json!([0.5])),
            ("base-color-uv-offset","base-sampler-absolute-UV-offset-before-wrap-and-filter",json!([[-0.25,0.],[0.25,0.],[-0.25,0.]]),json!([0.,0.])),
            ("normal-map-scale","actual-normal-map-tangent-space-axis-scale-before-normalization",json!([[0.],[1.],[0.]]),json!([0.5])),
            ("occlusion-map-strength","actual-occlusion-map-strength-on-ambient-and-hemisphere-light",json!([[0.],[1.],[0.]]),json!([0.5])),
        ];
        let mut work=0;
        for (property,path,values,midpoint) in cases{
            let mut source=base.clone();
            source["timeline"]["materialChannels"]["channels"]=json!([
                {"component":"acted","material":0,"property":property,"interpolation":"smooth-c1","values":values}]);
            view["time"]=json!(0);
            let first=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
            view["time"]=json!(1./6.);
            let middle=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
            view["time"]=json!(1./3.);
            let key=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
            view["time"]=json!(1);
            let end=rasterize_native_scene_observed(&source,&view,48,48,&budget,&resolve,&c,&mut work)?;
            let observed=&middle.metadata["sampledMaterialObservation"];
            assert_eq!(observed["state"],"observed-agreement");
            assert_eq!(observed["channels"][0]["rendererPath"],path);
            assert_eq!(observed["channels"][0]["sampledActual"],midpoint);
            assert_eq!(observed["closedValueAndDerivative"],true);
            assert_eq!(observed["renderedVisibilityEveryFactorProved"],false);
            assert_eq!(observed["continuousRasterTrajectoryProved"],false);
            assert_eq!(first.rgba,end.rgba);
            assert_eq!(first.face_ids,middle.face_ids);
            assert_eq!(first.face_ids,key.face_ids);
            assert_eq!(first.depth.iter().map(|n|n.to_bits()).collect::<Vec<_>>(),key.depth.iter().map(|n|n.to_bits()).collect::<Vec<_>>());
            let mut changed=false;let mut protected=0;
            for (p,face) in key.face_ids.iter().copied().enumerate(){
                if face==0{changed|=first.rgba[4*p..4*p+4]!=key.rgba[4*p..4*p+4];}
                if face==1{protected+=1;assert_eq!(first.rgba[4*p..4*p+4],middle.rgba[4*p..4*p+4]);
                    assert_eq!(first.rgba[4*p..4*p+4],key.rgba[4*p..4*p+4]);}
            }
            assert!(changed&&protected>0,"{property} must independently affect actual targeted fragments");
            // Independent oracle uses no temporal material channel. Split
            // static instances' catalog references and set the explicit
            // analytic half-key only on the originally addressed surface.
            let mut oracle=base.clone();oracle.as_object_mut().unwrap().remove("timeline");
            let mut evaluated=base["materials"][0].clone();
            match property{
                "metallic-factor"=>evaluated["metallic"]=json!(0.5),
                "roughness-factor"=>evaluated["roughness"]=json!(0.5),
                "normal-map-scale"=>evaluated["normalTexture"]["strength"]=json!(0.5),
                "occlusion-map-strength"=>evaluated["occlusionTexture"]["strength"]=json!(0.5),
                _=>evaluated["baseTexture"]["offset"]=json!([0.,0.]),
            }
            oracle["materials"].as_array_mut().unwrap().push(evaluated);
            oracle["components"][0]["faceMaterials"][0]=json!(1);
            let mut static_view=view.clone();static_view.as_object_mut().unwrap().remove("animation");
            let expected=rasterize_native_scene_observed(&oracle,&static_view,48,48,&budget,&resolve,&c,&mut work)?;
            assert_eq!(middle.rgba,expected.rgba);
            assert_eq!(middle.face_ids,expected.face_ids);
            let mut bad=source.clone();
            if property=="base-color-uv-offset"{bad["materials"][0].as_object_mut().unwrap().remove("baseTexture");}
            else{bad["materials"][0]["unlit"]=json!(true);}
            assert!(rasterize_native_scene_observed(&bad,&view,48,48,&budget,&resolve,&c,&mut work).is_err());
        }
        Ok(())
    }
    #[test]
    fn conventional_glb_does_not_silently_drop_authored_material_curves()->Result<()>{
        let mut scene=authored_material_fixture();
        scene["timeline"]["coordinatePath"]=json!({});
        let request=json!({"media":scene});
        let cancel=AtomicBool::new(false);let mut budget=crate::owned_inference::Budget::new(1<<20,1<<20);
        let result=crate::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"media","optionalMechanicalExport":true}),
            &request,&mut budget,&cancel)?;
        assert_eq!(result["state"],"unavailable");assert_eq!(result["artifact"],Value::Null);
        assert!(crate::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"media"}),
            &request,&mut budget,&cancel).is_err());
        Ok(())
    }
    #[test]
    fn native_material_texture_checks_each_source_pin_even_with_warm_pixels()->Result<()>{
        use image::ImageEncoder;
        let mut png=Vec::new();
        image::codecs::png::PngEncoder::new(&mut png)
            .write_image(&[210,72,48,255],1,1,image::ExtendedColorType::Rgba8)?;
        let pinned=hash(&png);
        let wrong=if pinned.starts_with('0'){"1".repeat(64)}else{"0".repeat(64)};
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let calls=Cell::new(0usize);
        let resolve=|id:&str,limit:usize,_:&AtomicBool|->Result<Vec<u8>>{
            assert_eq!(id,"material-original");assert!(png.len()<=limit);
            calls.set(calls.get()+1);Ok(png.clone())
        };
        let draw=|material:Value|->Result<NativeAsset>{
            let mut mesh=explicit_fixture_mesh();mesh["material"]=material;
            NativeAsset::from_mesh_resources(&mesh,json!({}),&budget,&resolve,&c)
        };
        let source=json!({"resource":"material-original"});
        let mut exact=source.clone();exact["sha256"]=json!(&pinned);
        let mut other=source.clone();other["sha256"]=json!(&wrong);
        let good=draw(json!({"baseTexture":source,"emissiveTexture":exact}))?;
        assert_eq!(calls.get(),1,"matching pins reuse the already verified texture bytes");
        assert_eq!(good.asset.images.len(),1);
        assert!(draw(json!({"baseTexture":source,"emissiveTexture":other})).err()
            .ok_or("warm pixels bypassed the second material source pin")?.to_string().contains("cached native texture source digest"));
        assert_eq!(calls.get(),2,"a conflict on warmed pixels does not resolve a second time");
        assert!(draw(json!({"baseTexture":other})).err().ok_or("cold resource ignored its source pin")?
            .to_string().contains("resolved native texture source digest"));
        assert_eq!(calls.get(),3);
        assert!(draw(json!({"baseTexture":{"resource":"material-original","sha256":true}})).is_err());
        assert_eq!(calls.get(),3,"malformed pins fail before source resolution");
        Ok(())
    }
    #[test]
    fn cancelled_scene_resource_preserves_prepared_geometry_and_texture_debits()->Result<()>{
        use std::sync::atomic::Ordering;
        let material=json!({"baseTexture":{"rgba":[[[1,0,0,1]]]},"emissiveTexture":{"resource":"cancelled"}});
        let mut mesh=explicit_fixture_mesh();mesh["material"]=material.clone();
        let budget=RenderBudget::default();
        let(_,encoded)=crate::native_program::canonical_extent(&mesh,budget.decoded_bytes as u64,0)?;
        let(_,texture)=crate::native_program::canonical_extent(&material["baseTexture"],budget.decoded_bytes as u64,0)?;
        let mut work=0;let c=AtomicBool::new(false);
        let result=rasterize_native_scene_observed(&mesh,&explicit_fixture_view(),64,64,&budget,&|id,_,cancel|{
            assert_eq!(id,"cancelled");cancel.store(true,Ordering::Release);Err("E_CANCELLED: scoped texture fixture".into())
        },&c,&mut work);
        assert!(result.err().ok_or("cancelled scene promoted a buffer")?.to_string().starts_with("E_CANCELLED:"));
        assert_eq!(work,encoded*4+32768+3*512+1024+2048+texture*4+64);
        Ok(())
    }
    #[test]
    fn native_fragment_tariff_does_not_scale_independently_metered_environment_rays()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=RenderBudget::default();
        let asset=NativeAsset::from_mesh(&json!({"vertices":[[-0.375,-0.375,0],[0.375,-0.375,0],[0,0.375,0]],
            "triangles":[[0,1,2]]}),json!({}),&budget,&cancel)?;
        let view=NativeView::from_value(&json!({
            "camera":{"position":[0,0,3],"target":[0,0,0],"up":[0,1,0],
                "projection":"orthographic","height":1,"near":0.1,"far":5},
            "lighting":{"ambient":[0,0,0],"exposure":1,"toneMap":"linear","directional":[],
                "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1",
                    "maximumRays":16,"maximumIntersectionsPerRay":1,"surfaceBiasMetres":0,
                    "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1",
                        "worldUp":[0,0,1],"skyRadiance":[1,1,1],"groundRadiance":[0,0,0],"samples":16}}}
        }))?;
        let mut baseline=0;
        let first=asset.render_observed(1,1,&view,&budget,&cancel,1,&mut baseline)?;
        let receipt=first.rendered.light_transport.ok_or("expected actual environment transport")?.value();
        assert_eq!(first.face_ids(),&[0]);
        assert_eq!(receipt["tracedRays"],16);
        assert_eq!(receipt["actualRayTriangleHits"],0);
        budget.fragment_work=baseline+384;
        let mut billed=0;
        let second=asset.render_observed(1,1,&view,&budget,&cancel,385,&mut billed)?;
        assert_eq!(billed,budget.fragment_work);
        assert_eq!(second.rgba(),first.rgba());
        assert_eq!(second.rendered.light_transport.ok_or("expected metered environment transport")?.value(),receipt);
        budget.fragment_work-=1;
        let mut underspent=0;
        assert!(asset.render_observed(1,1,&view,&budget,&cancel,385,&mut underspent).is_err());
        assert!(underspent<=budget.fragment_work);
        Ok(())
    }
    #[test]
    fn rejected_second_projection_keeps_first_visited_fragments_and_no_raster()->Result<()>{
        let mut mesh=explicit_fixture_mesh();mesh["triangles"]=json!([[0,1,2],[0,1,2]]);
        let mut budget=RenderBudget::default();let c=AtomicBool::new(false);
        let(_,encoded)=crate::native_program::canonical_extent(&mesh,budget.decoded_bytes as u64,0)?;
        let fixed=64*64*8+32768+encoded*4+32768+3*512+2*1024+2048;
        budget.fragment_work=fixed+32*32*512;
        let mut work=0;
        let result=rasterize_native_scene_observed(&mesh,&explicit_fixture_view(),64,64,&budget,&|_,_,_|Err("unexpected resource".into()),&c,&mut work);
        assert!(result.err().ok_or("over-budget scene promoted a buffer")?.to_string().contains("asset raster work"));
        assert_eq!(work,budget.fragment_work);
        Ok(())
    }
    #[test]
    fn malformed_glb_keeps_the_completed_digest_and_syntax_tariffs()->Result<()>{
        let mut malformed=br#"{"known":[1,2],"broken":]}"#.to_vec();
        while malformed.len()%4!=0{malformed.push(b' ');}
        let mut raw=b"glTF".to_vec();raw.extend_from_slice(&2u32.to_le_bytes());
        raw.extend_from_slice(&u32::try_from(20+malformed.len())?.to_le_bytes());
        raw.extend_from_slice(&u32::try_from(malformed.len())?.to_le_bytes());raw.extend_from_slice(b"JSON");raw.extend_from_slice(&malformed);
        let work=Cell::new(0);let budget=RenderBudget::default();
        assert!(NativeAsset::load_observed(&raw,&Value::Null,Value::Null,&budget,&AtomicBool::new(false),&work).is_err());
        assert!(work.get()>(raw.len()as u64).div_ceil(16)+1);
        Ok(())
    }
    #[test]
    fn rejected_posed_component_retains_the_already_admitted_rig_setup()->Result<()>{
        let mut mesh=explicit_fixture_mesh();
        mesh["joints"]=json!([{"id":"fixture-root"}]);
        mesh["inverse_bind_matrices"]=json!([IDENTITY]);
        let cancel=AtomicBool::new(false);
        let mut budget=RenderBudget::default();let asset=NativeAsset::from_mesh(&mesh,json!({}),&budget,&cancel)?;
        // Admission includes the entire mutable posed-scene shell, not
        // just the old JSON metadata tariff. First prove that a denied
        // initialization does not bill a speculative clone. Then admit
        // precisely the complete setup and deny its following component.
        let mut cloned=RetainedScene(0);
        cloned.asset_clone_shell(&asset.asset)?;
        let setup=2*512+cloned.0.div_ceil(8);
        let view=NativeView::from_value(&explicit_fixture_view())?;
        budget.fragment_work=setup-1;
        let mut denied=0;
        assert!(asset.render_observed(64,64,&view,&budget,&cancel,1,&mut denied).is_err());
        assert_eq!(denied,0);
        budget.fragment_work=setup;
        let mut work=0;
        let result=asset.render_observed(64,64,&view,&budget,&cancel,1,&mut work);
        assert!(result.err().ok_or("over-budget pose promoted a viewport")?.to_string().contains("posed scene numerical work"));
        assert_eq!(work,budget.fragment_work);
        Ok(())
    }
    #[test]
    fn filtering_obeys_color_space_wrap_modes_and_mip_average(){
        let c=AtomicBool::new(false);let base=Level{width:2,height:1,rgba:Arc::new(vec![0,0,0,255,255,255,255,255])};
        let linear=mipmaps(base.clone(),false,&c).unwrap();let srgb=mipmaps(base,true,&c).unwrap();
        assert_eq!(linear[1].rgba[0],128);assert_eq!(srgb[1].rgba[0],188);
        let mut t=Texture{image:0,texcoord:0,wrap_s:gltf::texture::WrappingMode::Repeat,wrap_t:gltf::texture::WrappingMode::Repeat,
            mag:gltf::texture::MagFilter::Linear,min:gltf::texture::MinFilter::LinearMipmapLinear,transform:[[1.,0.,0.],[0.,1.,0.]]};
        assert!((sample_level(&linear[0],[0.5,0.5],&t,true,true)[0]-0.5).abs()<1e-6);
        assert_eq!(sample_level(&linear[0],[1.25,0.5],&t,false,false)[0],0.);
        t.wrap_s=gltf::texture::WrappingMode::MirroredRepeat;
        assert_eq!(sample_level(&linear[0],[1.25,0.5],&t,false,false)[0],1.);
        t.wrap_s=gltf::texture::WrappingMode::ClampToEdge;
        assert_eq!(sample_level(&linear[0],[f32::MAX,-f32::MAX],&t,false,true)[0],1.);
        t.wrap_s=gltf::texture::WrappingMode::Repeat;
        assert!(sample_level(&linear[0],[f32::MAX,-f32::MAX],&t,false,true).iter().all(|v|v.is_finite()));
        let image=TextureImage{linear,srgb};let coord=Coord{uv:[0.5,0.5],dx:[8.,0.],dy:[0.,8.]};
        assert!((sample(&image,&t,coord,true)[0]-0.5).abs()<0.004);
    }
    #[test]
    fn nonuniform_normal_transform_is_inverse_transpose_and_singular_is_explicit(){
        let mut m=IDENTITY;m[0][0]=2.;m[1][1]=1.;m[2][2]=0.5;
        let actual=transformed_normal(normal_matrix(m).unwrap(),norm([1.,1.,1.]));let expected=norm([0.5,1.,2.]);
        for i in 0..3{assert!((actual[i]-expected[i]).abs()<1e-6);}
        m[0][0]=0.;assert!(normal_matrix(m).is_err());
        assert!(Camera::new([[-f32::MAX;3],[f32::MAX;3]],10,10,0.).is_err());
        let tiny=Camera::new([[-1e-10,-1e-10,0.],[1e-10,1e-10,0.]],200,200,0.).unwrap();
        let a=tiny.project([-1e-10,0.,0.],[0.,0.,1.]).unwrap();let b=tiny.project([1e-10,0.,0.],[0.,0.,1.]).unwrap();
        assert!(b.xy[0]-a.xy[0]>80.,"auto fit must not impose world-unit minimum size");
    }
}

#[cfg(test)]
mod wp04_topology_source_tests {
    use super::*;
    #[test]
    fn actual_rendered_faces_do_not_accept_omission_or_an_alternate_alias() {
        let c=AtomicBool::new(false);
        let mesh=json!({"components":[{
            "id":"surface","vertices":[[0,0,0],[1,0,0],[0,1,0],[0,0,1]],
            "triangles":[[0,1,2]],"faces":[[0,2,3]]
        }]});
        let asset=NativeAsset::from_mesh(&mesh,json!({}),&RenderBudget::default(),&c).unwrap();
        let mut proof=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":(0..4).map(|i|json!({"source":{"component":"surface","vertex":i}})).collect::<Vec<_>>(),
            "triangles":[{"source":{"component":"surface","triangle":0},"vertices":[0,1,2]}]
        });
        assert!(bind_rendered_topology(&mesh,&asset.asset,&proof,&c).is_err());
        proof["triangles"][0]["vertices"]=json!([0,2,3]);
        assert!(bind_rendered_topology(&mesh,&asset.asset,&proof,&c).is_ok());
        proof["triangles"]=json!([]);
        assert!(bind_rendered_topology(&mesh,&asset.asset,&proof,&c).is_err());
    }
}
