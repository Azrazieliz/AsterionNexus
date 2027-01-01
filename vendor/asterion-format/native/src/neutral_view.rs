//! Fixed derivative surfaces in the existing native viewer. Every visible card,
//! selection and action is resolved from the same pinned objects as native calls.
//! This module is a renderer/interaction binding, never a creative authority.
use crate::{native_session::NativeSession,operative::Snapshot,scene::{Frame,Hit,typography::{self,Face}},
    scene_asset::{NativeAsset,NativeView,RenderBudget},Result};
use serde_json::{json,Value};
use serde::Deserialize;
use std::{collections::{BTreeMap,BTreeSet,VecDeque},sync::{Arc,atomic::{AtomicBool,Ordering}}};
use tiny_skia::{Color,Pixmap};
#[path="neutral_view/media.rs"]mod media;
pub(crate) use media::AcousticSpectrum;
pub(crate) use media::color as illustration_paint_color;
#[path="neutral_view/knowledge.rs"]mod knowledge;
#[path="neutral_view/identification.rs"]mod identification;
#[path="neutral_view/recognition_pages.rs"]mod recognition_pages;

/// Read and compare actual result-owned evidence pages under the originating
/// request budget. A page's transport identity is not its semantic evidence.
pub(crate) fn compare_recognition_pages<T>(s:&NativeSession,left:&Value,left_path:&str,right:&Value,right_path:&str,
    caller:&mut crate::operative::Budget<'_>,compare:impl FnOnce(&Value,&Value,&mut crate::operative::Budget<'_>)->Result<T>)->Result<T>{
    let grant=media::Grant::from_caller(s,caller,s.available_memory()?.min(caller.limits.memory_bytes))?;
    let result=(||{
        let cancel=caller.cancellation();
        let a=recognition_pages::load(left,left_path,&grant,cancel)?;
        let _a=grant.hold(value_memory(&[&a])?)?;
        let z=recognition_pages::load(right,right_path,&grant,cancel)?;
        let _z=grant.hold(value_memory(&[&z])?)?;
        let _normalized=grant.hold(value_memory(&[&a,&z])?.checked_mul(2).ok_or("E_LIMIT: normalized evidence comparison")?)?;
        grant.with_budget(|b|compare(&a,&z,b))
    })();
    grant.finish(caller)?;result
}

#[path="neutral_view/studies.rs"]mod studies;
#[path="neutral_view/music.rs"]mod music;

/// Deterministic independent raster projection of retained native 2D
/// construction. All external layer bytes must be supplied by the invoking
/// file's scoped resolver; this kernel has no host-path or network authority.
pub fn rasterize_illustration(native:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool)->Result<image::RgbaImage>{
    media::rasterize_illustration(native,extent,resolve,cancel)
}
pub fn rasterize_illustration_bounded(native:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool,
    maximum_memory:u64,maximum_work:u64)->Result<(image::RgbaImage,u64,u64)>{
    media::rasterize_illustration_bounded(native,extent,resolve,cancel,maximum_memory,maximum_work)
}

pub(crate) fn rasterize_illustration_observed(native:&Value,extent:Option<[u32;2]>,resolve:&dyn Fn(&str,usize,&AtomicBool)->Result<Vec<u8>>,cancel:&AtomicBool,
    maximum_memory:u64,maximum_work:u64,work:&mut u64)->Result<(image::RgbaImage,u64)>{
    media::rasterize_illustration_observed(native,extent,resolve,cancel,maximum_memory,maximum_work,work)
}

pub(crate) fn rasterize_illustration_vectors_only(native:&Value,cancel:&AtomicBool,
    maximum_memory:u64,maximum_work:u64,work:&mut u64)->Result<(image::RgbaImage,u64)>{
    media::rasterize_illustration_mode(native,None,&|_,_,_|Err("E_PERMISSION: isolated element vectors cannot read resources".into()),
        cancel,maximum_memory,maximum_work,work,true)
}
pub(crate) fn registered_plate_bitmap(value:&Value,maximum:u64,work:&mut u64,maximum_work:u64,cancel:&AtomicBool)
    ->Result<(Vec<u8>,[u32;2])>{
    media::registered_bitmap(value,maximum,work,maximum_work,cancel)
}

#[path="neutral_view/editorial.rs"] pub(crate) mod editorial;

// Host-neutral surface roles, matched to NexusVisual. Never reinterpret
// authored palettes, identification evidence, or publication typography.
const BG:[u8;3]=[14,16,19];
const CARD:[u8;3]=[23,27,32];
const RAISED:[u8;3]=[34,42,49];
const LINE:[u8;3]=[52,62,71];
const INK:[u8;3]=[243,245,246];
const MUTED:[u8;3]=[189,200,208];
const ACCENT:[u8;3]=[194,223,239];
const SELECTED:[u8;3]=[66,57,88];
const ERROR:[u8;3]=[255,180,171];
const ATLAS_TABS:[(&str,&str);6]=[("identity","Identity"),("illustrations","Illustrations"),("details","Details"),("attire","Attire"),("weapons","Weapons"),("items","Items")];
fn atlas_role(tab:&str,role:&str)->bool{
    match tab{
        "identity"=>matches!(role,"character.model"|"character.identity"),
        "illustrations"=>matches!(role,"character.canonical"|"character.clinical"),
        "details"=>role=="character.details",
        "attire"=>role=="character.clothing",
        "weapons"=>role=="character.weapons",
        "items"=>role=="character.equipment",
        _=>false
    }
}
fn atlas_tab(tab:&str)->&str{match tab{"model"=>"identity","studies"=>"illustrations",other=>other}}
fn reveal_section(left:f32,cell:f32,width:f32,offset:f32,extent:f32)->f32{
    let desired=if left<8.{offset+left-8.}
        else if left+cell>width-8.{offset+left+cell-width+8.}
        else{offset};
    desired.clamp(0.,extent)
}

/// Disposable decoded image cache. Pins and exact native content are part of
/// every key; eviction never changes a file-owned representation or authority.
struct NativeMediaEntry{key:String,image:Arc<image::RgbaImage>,reusable:Option<String>}
#[derive(Default)]
pub struct NativeMediaCache{images:VecDeque<NativeMediaEntry>,bytes:usize}
impl NativeMediaCache{
    /// Count actual backing capacities, index slots and Arc/header overhead.
    /// The eviction byte counter covers pixels only and is not a memory grant.
    pub fn resident_bytes(&self)->Result<u64>{let mut bytes=(std::mem::size_of::<Self>()as u64)
        .checked_add((self.images.capacity()as u64).checked_mul(std::mem::size_of::<NativeMediaEntry>()as u64).ok_or("E_RESOURCE_EXHAUSTED: media cache index extent")?)
        .and_then(|n|n.checked_add(64)).ok_or("E_RESOURCE_EXHAUSTED: media cache index memory")?;
        for entry in &self.images{bytes=bytes.checked_add(entry.key.capacity()as u64)
            .and_then(|n|n.checked_add(entry.reusable.as_ref().map_or(0,|proof|proof.capacity()as u64)))
            .and_then(|n|n.checked_add(entry.image.as_raw().capacity()as u64))
            .and_then(|n|n.checked_add(std::mem::size_of::<image::RgbaImage>()as u64+192)).ok_or("E_RESOURCE_EXHAUSTED: media cache retained memory")?;}
        Ok(bytes)
    }
    pub fn clear(&mut self){self.images.clear();self.bytes=0;}
    fn get(&mut self,key:&str)->Option<Arc<image::RgbaImage>>{
        let at=self.images.iter().position(|entry|entry.key==key)?;let entry=self.images.remove(at)?;
        let value=Arc::clone(&entry.image);self.images.push_back(entry);Some(value)
    }
    fn rebind(&mut self,key:&str,current_proof:&str)->Option<Arc<image::RgbaImage>>{
        let at=self.images.iter().position(|entry|entry.reusable.as_deref()==Some(current_proof))?;
        let mut entry=self.images.remove(at)?;entry.key=key.to_owned();
        let image=Arc::clone(&entry.image);self.images.push_back(entry);Some(image)
    }
    pub(crate) fn retain_reopenable_static_only(&mut self){
        self.images.retain(|entry|entry.reusable.is_some());
        // LRU insertion limits both count and total pixels.
        self.bytes=self.images.iter().map(|entry|entry.image.as_raw().len()).sum();
    }
    fn insert(&mut self,key:String,value:Arc<image::RgbaImage>,reusable:Option<String>)->bool{
        let bytes=value.as_raw().len();const LIMIT:usize=128<<20;
        if bytes>LIMIT{return false;}
        while self.bytes.saturating_add(bytes)>LIMIT||self.images.len()>=32{
            if let Some(old)=self.images.pop_front(){self.bytes=self.bytes.saturating_sub(old.image.as_raw().len());}else{break;}
        }
        self.bytes+=bytes;self.images.push_back(NativeMediaEntry{key,image:value,reusable});true
    }
}
#[cfg(test)]
mod native_image_cache_rebind{
    use super::*;
    #[test]
    fn exact_current_source_proof_can_rebind_only_its_static_bitmap(){
        let mut cache=NativeMediaCache::default();
        let cold=Arc::new(image::RgbaImage::new(4,4));
        let other=Arc::new(image::RgbaImage::new(2,2));
        assert!(cache.insert("old:plain".into(),Arc::clone(&cold),Some("owner:descriptor:exact-original".into())));
        assert!(cache.insert("old:timeline".into(),other,None));
        cache.retain_reopenable_static_only();
        assert_eq!(cache.images.len(),1);
        assert!(cache.rebind("new:plain","owner:descriptor:other-original").is_none());
        let next=cache.rebind("new:plain","owner:descriptor:exact-original").unwrap();
        assert!(Arc::ptr_eq(&cold,&next));
        assert!(cache.get("old:timeline").is_none());
        assert!(cache.get("new:plain").is_some());
    }
}
fn check(c:&AtomicBool)->Result<()>{if c.load(Ordering::Acquire){Err("E_CANCELLED: native view".into())}else{Ok(())}}
fn body(v:&Value)->&Value{v.get("payload").or_else(||v.get("value")).or_else(||v.get("native")).unwrap_or(v)}
fn object<'a>(snapshot:&'a Value,id:&str)->Result<&'a Value>{
    if let Some(value)=snapshot["objects"].get(id){return Ok(value);}
    if let Some(projection)=snapshot.get("projection"){
        if projection["objects"]["complete"]!=true&&!projection["objects"]["absent"].as_array().is_some_and(|ids|ids.iter().any(|value|value==id)){
            return Err("E_SCOPE_UNLOADED: native view object was not acquired by this pinned projection".into());
        }
    }
    Err("E_UNAVAILABLE: native object is absent from the queried source".into())
}
fn label(v:&Value)->&str{v["title"].as_str().or_else(||v["name"].as_str()).or_else(||v["label"].as_str()).unwrap_or("")}
fn selected(s:&NativeSession)->Option<&str>{s.view_state["selected"].as_str().or_else(||s.view_state["selected"]["object"].as_str())}
fn action(snapshot:&Value,method:&str)->Value{json!({"method":method,"expected":snapshot["revision"],"namespace":snapshot["namespace"]})}
fn select_action(snapshot:&Value,id:&str)->Value{let mut q=action(snapshot,"viewSelect");q["object"]=json!(id);q}
fn guard(s:&NativeSession,q:&Value)->Result<()>{
    if q.get("expected").or_else(||q.get("revision")).is_some_and(|p|p!=s.source.revision()){
        return Err("E_REVISION_CONFLICT: view selection changed revision".into());
    }
    if q.get("namespace").is_some_and(|p|p!=s.source.namespace()){return Err("E_SCOPE: view namespace".into());}Ok(())
}
fn view_snapshot(s:&NativeSession,q:&Value,grant:&media::Grant<'_>)->Result<Value>{
    grant.with_budget(|budget|s.snapshot_view_bounded(q,budget))
}
fn describe(snapshot:&Value,q:&Value,grant:&media::Grant<'_>)->Result<Value>{
    grant.with_budget(|budget|crate::derivatives::describe_bounded(snapshot,q,budget))
}
fn selected_card(snapshot:&Value,q:&Value,grant:&media::Grant<'_>)->Result<Value>{
    grant.with_budget(|budget|crate::derivatives::select_bounded(snapshot,q,budget))
}
fn card_for(snapshot:&Value,id:&str,grant:&media::Grant<'_>)->Result<Value>{
    let mut selection=selected_card(snapshot,&json!({"method":"derivativeSelect","object":id}),grant)?;
    Ok(selection["content"].take())
}
fn is_mesh(snapshot:&Value,card:&Value)->bool{
    let native=&card["native"];
    card["medium"]=="mesh"||native["format"]=="glb"||native["mime"]=="model/gltf-binary"||native["vertices"].is_array()||native["positions"].is_array()||native["parts"].as_array().or_else(||native["components"].as_array()).is_some_and(|p|p.iter().any(|v|v["vertices"].is_array()||v["positions"].is_array()))||
        media::resource_id(native).ok().is_some_and(|id|body(&snapshot["resources"][id])["mime"]=="model/gltf-binary")
}
fn is_image(snapshot:&Value,card:&Value)->bool{
    let native=&card["native"];
    matches!(card["medium"].as_str(),Some("illustration"|"animation"|"animation-study"))||native["frames"].is_array()||native["paths"].is_array()||native["regions"].is_array()||native["layers"].is_array()||native["mime"].as_str().is_some_and(|s|s.starts_with("image/"))||
        media::resource_id(native).ok().is_some_and(|id|body(&snapshot["resources"][id])["mime"].as_str().is_some_and(|s|s.starts_with("image/")))
}

fn value_memory(values:&[&Value])->Result<u64>{values.iter().try_fold(0u64,|sum,value|sum.checked_add(crate::native_program::value_bytes(value,u64::MAX,0)?).ok_or_else(||"E_RESOURCE_EXHAUSTED: retained view projection".into()))}
fn frame_memory(f:&Frame)->Result<u64>{let mut bytes=(f.pixels.data().len()as u64).checked_add(std::mem::size_of::<Frame>()as u64+256).ok_or("E_LIMIT: retained viewport")?;
    let mut add=|value:u64|->Result<()>{bytes=bytes.checked_add(value).ok_or("E_RESOURCE_EXHAUSTED: native frame interaction memory")?;Ok(())};
    add((f.hits.capacity()as u64).checked_mul(std::mem::size_of::<Hit>()as u64).ok_or("E_LIMIT: native hit capacity")?)?;
    for hit in &f.hits{add(value_memory(&[&hit.action])?)?;}
    add((f.semantics.capacity()as u64).checked_mul(std::mem::size_of::<crate::scene::AccessibleNode>()as u64).ok_or("E_LIMIT: native accessibility capacity")?)?;
    for node in &f.semantics{add(node.label.capacity()as u64+64)?;if let Some(action)=&node.action{add(value_memory(&[action])?)?;}}
    if let Some(message)=&f.diagnostic{add(message.capacity()as u64+64)?;}Ok(bytes)
}
fn available(s:&NativeSession,held:u64)->Result<u64>{s.available_memory()?.checked_sub(held).filter(|n|*n>=65536).ok_or_else(||"E_RESOURCE_EXHAUSTED: native viewer live context and caches".into())}
fn request_limits(s:&NativeSession,q:&Value)->Result<crate::operative::Limits>{
    let mut limits=q.get("budget").map(crate::operative::Limits::deserialize).transpose()?.unwrap_or_else(||s.host_limits.clone());
    if limits.work>s.host_limits.work||limits.read_bytes>s.host_limits.read_bytes||limits.output_bytes>s.host_limits.output_bytes||
        limits.memory_bytes>s.host_limits.memory_bytes||limits.depth>s.host_limits.depth||limits.branches>s.host_limits.branches{
        return Err("E_PERMISSION: native view request exceeds the host grant".into());
    }
    limits.memory_bytes=limits.memory_bytes.min(s.available_memory()?);Ok(limits)
}
fn asset(s:&NativeSession,snapshot:&Value,id:&str,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<(String,Arc<NativeAsset>,RenderBudget)>{
    check(c)?;let native=body(object(snapshot,id)?);let budget=RenderBudget::from_value(s.view_state.get("sceneBudget"))?;
    let resource=media::resource_id(native).ok();let key=format!("{}:{id}:{}",s.source.revision(),resource.unwrap_or("native-explicit-mesh"));
    if let Some(found)=s.scene_cache.borrow().find(&key){return Ok((key,found,budget));}
    s.scene_cache.borrow_mut().clear();let _cap=grant.cap(available(s,held)?)?;
    let mut descriptor_bytes=value_memory(&[native])?.checked_add(32768).ok_or("E_LIMIT: native descriptor memory")?;
    if let Some(values)=native["semanticBindings"].as_array(){for binding in values{let target=binding["target"].as_str().ok_or("E_TYPE: semantic target")?;let record=object(snapshot,target)?;
        descriptor_bytes=descriptor_bytes.checked_add(value_memory(&[binding,&record["authority"],&record["type"],&snapshot["revision"],&snapshot["namespace"]])?)
            .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: native binding expansion")?;}}
    let _descriptor=grant.hold(descriptor_bytes.checked_mul(2).ok_or("E_LIMIT: native descriptor construction")?)?;
    let(native_extent,encoded)=crate::native_program::canonical_extent(object(snapshot,id)?,grant.memory(),0)?;
    if native_extent.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).is_none_or(|n|n>grant.memory()){return Err("E_RESOURCE_EXHAUSTED: native view identity scratch".into());}
    grant.charge(encoded.checked_mul(4).ok_or("E_LIMIT: native view identity work")?)?;
    let mut descriptor=native.clone();let mut bindings=Vec::new();
    if let Some(values)=native["semanticBindings"].as_array(){
        for binding in values{
            let target=binding["target"].as_str().ok_or("E_TYPE: semantic target")?;
            let record=object(snapshot,target)?;let mut bound=binding.clone();
            bound["revision"]=snapshot["revision"].clone();bound["namespace"]=snapshot["namespace"].clone();
            bound["type"]=record["type"].clone();bound["authority"]=record["authority"].clone();bindings.push(bound);
        }
    }
    descriptor["semanticBindings"]=json!(bindings);
    let origin=json!({"address":id,"revision":snapshot["revision"],"namespace":snapshot["namespace"],"objectHash":crate::operative::digest("native-view-object",object(snapshot,id)?)?});
    let preparation_work=grant.work_remaining()/2;let read_work=grant.work_remaining()-preparation_work;let reads=grant.work_cap(read_work)?;
    let observed=std::cell::Cell::new(0);
    let result=(||->Result<NativeAsset>{
        if let Some(resource)=resource{let raw=grant.all(resource,budget.resource_bytes,c)?;let _raw=grant.hold(raw.capacity()as u64+64)?;
            let mut bounded=budget.clone();bounded.decoded_bytes=bounded.decoded_bytes.min(usize::try_from(grant.memory())?);
            bounded.fragment_work=bounded.fragment_work.min(preparation_work);
            NativeAsset::load_observed(&raw,&descriptor,origin,&bounded,c,&observed)
        }else{let mut bounded=budget.clone();bounded.decoded_bytes=bounded.decoded_bytes.min(usize::try_from(grant.memory())?);
            bounded.fragment_work=bounded.fragment_work.min(preparation_work);
            NativeAsset::from_mesh_resources_observed(&descriptor,origin,&bounded,&|id,limit,c|grant.scoped_all(id,limit,c),c,&observed)}
    })();
    drop(reads);grant.with_budget(|budget|budget.record_observed(observed.get(),0,true))?;
    let result=Arc::new(result?);check(c)?;
    if result.resident_bytes()?>grant.memory(){return Err("E_RESOURCE_EXHAUSTED: actual decoded native asset retention".into());}
    s.scene_cache.borrow_mut().retain(key.clone(),Arc::clone(&result));
    Ok((key,result,budget))
}
fn mesh_frame(s:&NativeSession,grant:&media::Grant<'_>,held:u64,key:&str,asset:&NativeAsset,w:u32,h:u32,view:&NativeView,mut budget:RenderBudget,c:&AtomicBool)->Result<Arc<crate::scene_asset::NativeRendered>>{
    if let Some(frame)=s.scene_cache.borrow().find_frame(key,w,h,view)?{available(s,held)?;grant.charge(1)?;return Ok(frame);}
    s.scene_cache.borrow_mut().clear_frame();let extra=available(s,held)?;let source=asset.resident_bytes()?;
    budget.decoded_bytes=budget.decoded_bytes.min(usize::try_from(extra.checked_add(source).ok_or("E_LIMIT: native frame admission")?)?);
    budget.fragment_work=budget.fragment_work.min(grant.work_remaining());
    let mut used=0;
    let rendered=s.scene_cache.borrow_mut().frame_observed(key,asset,w,h,view,&budget,c,&mut used);
    grant.with_budget(|budget|budget.record_observed(used,0,true))?;
    let rendered=rendered?;
    if available(s,held).is_err(){s.scene_cache.borrow_mut().clear_frame();return Err("E_RESOURCE_EXHAUSTED: actual native frame retention".into());}Ok(rendered)
}
fn view(s:&NativeSession,q:&Value)->Result<NativeView>{
    let mut state=s.view_state.clone();
    for key in ["yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","time","animation","loopAnimation"]{
        if let Some(value)=q.get(key){state[key]=value.clone();}
    }
    if let Some(node)=q.get("authoredCameraNode"){state["authoredCameraNode"]=node.clone();}
    else if q["object"].is_string()&&q["object"]!=state["authoredCameraObject"]{
        state["authoredCameraNode"]=Value::Null;
    }
    if q.get("animation").is_none()&&q["object"].is_string()&&q["object"]!=s.view_state["media"]{state["animation"]=Value::Null;state["time"]=json!(0);}
    if q.get("time").is_none()&&state["animation"].is_u64(){state["time"]=json!(s.view_state["animationStart"].as_f64().unwrap_or(0.)+s.view_state["timeMs"].as_u64().unwrap_or_else(||s.view_state["tick"].as_u64().unwrap_or(0).saturating_mul(50)) as f64/1000.);}
    if q.get("feature").is_none()&&state["feature"].is_null(){state["feature"]=s.view_state["selected"]["feature"].clone();}
    NativeView::from_value(&state)
}
fn frame(w:u32,h:u32)->Result<Frame>{
    if w==0||h==0||u64::from(w)*u64::from(h)>8_388_608{return Err("E_LIMIT: native viewport".into());}
    let mut pixels=Pixmap::new(w,h).ok_or("E_LIMIT: native viewport allocation")?;pixels.fill(Color::from_rgba8(BG[0],BG[1],BG[2],255));
    Ok(Frame{pixels,hits:Vec::new(),semantics:Vec::new(),diagnostic:None})
}
fn text(f:&mut Frame,x:f32,y:f32,size:f32,value:&str,color:[u8;3],width:f32,face:Face){
    if width>0.&&y>=-size&&y<f.pixels.height() as f32+size{typography::draw(f,x,y,size,value,color,width,face);}
}
fn button(f:&mut Frame,r:[f32;4],label:&str,q:Value,active:bool){
    f.rect(r,if active{SELECTED}else{RAISED});
    if active { f.rect([r[0],r[1],3.,r[3]],ACCENT); }
    text(f,r[0]+12.,r[1]+r[3]*0.64,14.,label,if active{INK}else{ACCENT},r[2]-22.,Face::Sans);
    f.semantic(r,"button",label,Some(q.clone()));f.hits.push(Hit{rect:r,action:q});
}
/// Painting admission for native chrome and direct media controls. Actual
/// frame interactions are counted before each allocation; reusable caches are
/// counted by the session. These scopes do not alter any file-owned content.
struct Ui<'a,'b,'c>{session:&'a NativeSession,grant:&'b media::Grant<'c>,held:u64,cancel:&'a AtomicBool}
impl<'a,'b,'c> Ui<'a,'b,'c>{
    fn fill(&self,f:&mut Frame,r:[f32;4],color:[u8;3])->Result<()>{
        self.grant.charge(pixel_extent(f,r,r)?.checked_mul(8).ok_or("E_LIMIT: native UI fill work")?)?;f.rect(r,color);Ok(())
    }
    fn blit(&self,f:&mut Frame,pixels:&[u8],w:u32,h:u32,r:[f32;4],clip:[f32;4])->Result<()>{
        self.grant.charge(pixel_extent(f,r,clip)?.checked_mul(128).ok_or("E_LIMIT: native UI composite work")?)?;blit(f,pixels,w,h,r,clip,self.cancel)
    }
    fn scopes(&self,f:&Frame,extra:u64)->Result<(media::MemoryScope<'c>,media::MemoryScope<'c>)>{
        check(self.cancel)?;let bytes=frame_memory(f)?;
        self.grant.charge(bytes.saturating_sub(f.pixels.data().len()as u64).div_ceil(32)+1)?;
        let cap=self.grant.cap(available(self.session,self.held.checked_add(bytes).ok_or("E_LIMIT: UI live frame")?)?)?;
        let allocation=self.grant.hold(extra)?;Ok((cap,allocation))
    }
    fn shape_bytes(value:&str)->Result<u64>{(value.len()as u64).checked_mul(256).and_then(|n|n.checked_add(2<<20)).ok_or_else(||"E_LIMIT: native UI shaping memory".into())}
    fn text(&self,f:&mut Frame,x:f32,y:f32,size:f32,value:&str,color:[u8;3],width:f32,face:Face)->Result<()>{
        if width<=0.||y< -size||y>=f.pixels.height()as f32+size{return Ok(());}
        if !size.is_finite()||!(4. ..=96.).contains(&size){return Err("E_RANGE: native UI text size".into());}
        let _memory=self.scopes(f,Self::shape_bytes(value)?)?;
        let per_glyph=(f64::from(size).ceil()as u64).checked_mul(f64::from(size).ceil()as u64).and_then(|n|n.checked_mul(16)).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: native glyph work")?;
        self.grant.charge((value.len()as u64).checked_add(1).and_then(|n|n.checked_mul(per_glyph)).ok_or("E_LIMIT: native text paint work")?)?;
        text(f,x,y,size,value,color,width,face);Ok(())
    }
    fn measured(&self,f:&Frame,value:&str,size:f32,face:Face)->Result<f32>{
        let _memory=self.scopes(f,Self::shape_bytes(value)?)?;
        self.grant.charge((value.len()as u64).checked_mul(256).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: navigation shaping work")?)?;
        Ok(typography::measured(value,size,face))
    }
    fn paragraph(&self,f:&mut Frame,r:[f32;4],value:&str,size:f32,color:[u8;3])->Result<f32>{
        if r[2]<=0.||r[3]<=0.{return Ok(0.);}let mut y=r[1]+size;
        let _memory=self.scopes(f,2<<20)?;
        typography::visit_native_lines(value,size,r[2],Face::Sans,self.cancel,&|work|self.grant.charge(work),&mut|line|{
            if y<=r[1]+r[3]{self.text(f,r[0],y,size,line,color,r[2],Face::Sans)?;}y+=size*1.48;Ok(())
        })?;Ok(y-r[1]+8.)
    }
    fn interaction(&self,f:&mut Frame,r:[f32;4],request:Value,semantic:Option<(&'static str,&str)>)->Result<()>{
        let hit_capacity=if f.hits.len()==f.hits.capacity(){Some(f.hits.capacity().max(4).checked_mul(2).ok_or("E_LIMIT: native hit capacity")?)}else{None};
        let semantic_capacity=if semantic.is_some()&&f.semantics.len()==f.semantics.capacity(){Some(f.semantics.capacity().max(4).checked_mul(2).ok_or("E_LIMIT: native semantic capacity")?)}else{None};
        let mut bytes=value_memory(&[&request])?.checked_mul(if semantic.is_some(){2}else{1}).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: native UI action memory")?;
        if let Some((_,label))=semantic{bytes=bytes.checked_add(label.len()as u64*2+128).ok_or("E_LIMIT: native accessible label")?;}
        for(n,width)in[(hit_capacity,std::mem::size_of::<Hit>()),(semantic_capacity,std::mem::size_of::<crate::scene::AccessibleNode>())]{if let Some(n)=n{bytes=bytes.checked_add((n as u64).checked_mul(width as u64).ok_or("E_LIMIT: native interaction extent")?).ok_or("E_LIMIT: native interaction memory")?;}}
        let _memory=self.scopes(f,bytes)?;self.grant.charge(bytes.div_ceil(16)+1)?;
        if let Some(n)=hit_capacity{f.hits.try_reserve_exact(n-f.hits.len())?;}if let Some(n)=semantic_capacity{f.semantics.try_reserve_exact(n-f.semantics.len())?;}
        if let Some((role,label))=semantic{if r[2]>0.&&r[3]>0.&&!label.is_empty(){f.semantics.push(crate::scene::AccessibleNode{rect:r,role,label:label.into(),action:Some(request.clone())});}}
        f.hits.push(Hit{rect:r,action:request});Ok(())
    }
    fn button(&self,f:&mut Frame,r:[f32;4],label:&str,request:Value,active:bool)->Result<()>{
        let knowledge=matches!(self.session.source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Knowledge(1..=6)));
        if !knowledge{self.fill(f,r,if active{SELECTED}else{RAISED})?;}
        if active{self.fill(f,if knowledge{[r[0]+12.,r[1]+r[3]-3.,(r[2]-24.).max(1.),1.]}else{[r[0],r[1],3.,r[3]]},ACCENT)?;}
        self.text(f,r[0]+12.,r[1]+r[3]*0.64,14.,label,if active{INK}else{ACCENT},r[2]-22.,Face::Sans)?;
        self.interaction(f,r,request,Some(("button",label)))
    }
    fn error(&self,f:&mut Frame,r:[f32;4],message:&str)->Result<()>{
        self.paragraph(f,[r[0]+16.,r[1]+16.,r[2]-32.,r[3]-32.],message,14.,ERROR)?;
        let capacity=f.semantics.capacity().max(4).checked_mul(2).ok_or("E_LIMIT: status capacity")?;
        let _memory=self.scopes(f,(capacity as u64).checked_mul(std::mem::size_of::<crate::scene::AccessibleNode>()as u64).and_then(|n|n.checked_add(message.len()as u64+256)).ok_or("E_LIMIT: status memory")?)?;
        f.semantics.try_reserve_exact(1)?;f.semantics.push(crate::scene::AccessibleNode{rect:r,role:"status",label:message.into(),action:None});Ok(())
    }
}
fn visible(f:&Frame,r:[f32;4])->bool{r[1]+r[3]>90.&&r[1]<f.pixels.height() as f32-36.}
fn image_rect(image:&image::RgbaImage,r:[f32;4],state:&Value)->[f32;4]{
    let zoom=state["imageZoom"].as_f64().unwrap_or(1.).clamp(0.1,20.) as f32;
    let scale=(r[2]/image.width() as f32).min(r[3]/image.height() as f32)*zoom;
    let w=image.width() as f32*scale;let h=image.height() as f32*scale;
    [r[0]+(r[2]-w)*0.5+state["imagePanX"].as_f64().unwrap_or(0.) as f32,
        r[1]+(r[3]-h)*0.5+state["imagePanY"].as_f64().unwrap_or(0.) as f32,w,h]
}
fn pixel_extent(f:&Frame,r:[f32;4],clip:[f32;4])->Result<u64>{
    if r.iter().chain(&clip).any(|v|!v.is_finite()){return Err("E_NUMERIC: finite native viewport rectangle".into());}
    let left=r[0].max(clip[0]).max(0.).ceil();let right=(r[0]+r[2]).min(clip[0]+clip[2]).min(f.pixels.width()as f32).floor();
    let top=r[1].max(clip[1]).max(0.).ceil();let bottom=(r[1]+r[3]).min(clip[1]+clip[3]).min(f.pixels.height()as f32).floor();
    ((right-left).max(0.)as u64).checked_mul((bottom-top).max(0.)as u64).ok_or_else(||"E_LIMIT: native viewport pixel work".into())
}
fn blit(f:&mut Frame,rgba:&[u8],w:u32,h:u32,r:[f32;4],clip:[f32;4],c:&AtomicBool)->Result<()>{
    if w==0||h==0||rgba.len()!=w as usize*h as usize*4||r[2]<=0.||r[3]<=0.{return Err("E_INTEGRITY: native raster extent".into());}
    let fw=f.pixels.width();let fh=f.pixels.height();
    let left=r[0].max(clip[0]).max(0.).ceil() as u32;let right=(r[0]+r[2]).min(clip[0]+clip[2]).min(fw as f32).floor().max(0.) as u32;
    let top=r[1].max(clip[1]).max(0.).ceil() as u32;let bottom=(r[1]+r[3]).min(clip[1]+clip[3]).min(fh as f32).floor().max(0.) as u32;
    let dst=f.pixels.data_mut();
    for y in top..bottom{if y%32==0{check(c)?;}for x in left..right{
        let sx=(((x as f32+0.5-r[0])/r[2]*w as f32)-0.5).clamp(0.,w as f32-1.);
        let sy=(((y as f32+0.5-r[1])/r[3]*h as f32)-0.5).clamp(0.,h as f32-1.);
        let (ix,iy)=(sx.floor() as u32,sy.floor() as u32);let (fx,fy)=(sx-ix as f32,sy-iy as f32);
        let taps=[(ix,iy,(1.-fx)*(1.-fy)),((ix+1).min(w-1),iy,fx*(1.-fy)),(ix,(iy+1).min(h-1),(1.-fx)*fy),((ix+1).min(w-1),(iy+1).min(h-1),fx*fy)];
        // Native media and scene rasters have straight alpha. Interpolate
        // premultiplied samples so hidden RGB at transparent edges cannot
        // bleed into the visible artwork; tiny-skia keeps that representation.
        let mut sample=[0.;4];for(tx,ty,weight)in taps{let at=((ty*w+tx)*4)as usize;let alpha=rgba[at+3]as f32/255.;
            for k in 0..3{sample[k]+=rgba[at+k]as f32*alpha*weight;}sample[3]+=rgba[at+3]as f32*weight;}
        let at=((y*fw+x)*4) as usize;let alpha=sample[3]/255.;for k in 0..3{dst[at+k]=(sample[k]+dst[at+k] as f32*(1.-alpha)).round().clamp(0.,255.) as u8;}
        dst[at+3]=(sample[3]+dst[at+3]as f32*(1.-alpha)).round().clamp(0.,255.)as u8;
    }}Ok(())
}
fn draw_image(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],expanded:bool,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    draw_image_linked(s,snapshot,card,f,r,expanded,grant,held,c,None,None)
}
fn draw_image_linked(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],expanded:bool,grant:&media::Grant<'_>,held:u64,c:&AtomicBool,paired_asset:Option<&str>,study_sample:Option<u64>)->Result<()>{
    let live=held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: image viewport retention")?;let _cap=grant.cap(available(s,live)?)?;
    let time_ms=study_sample.unwrap_or_else(||s.view_state["timeMs"].as_u64().unwrap_or_else(||s.view_state["tick"].as_u64().unwrap_or(0).saturating_mul(50)));
    let animated=study_sample.is_some()||matches!(card["medium"].as_str(),Some("animation"|"animation-study"))||card["native"]["frames"].is_array()||s.view_state["media"]==card["id"];
    let(native_bytes,encoded)=crate::native_program::canonical_extent(&card["native"],grant.memory(),0)?;
    if native_bytes.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).is_none_or(|n|n>grant.memory()){return Err("E_RESOURCE_EXHAUSTED: image source identity scratch".into());}
    grant.charge(encoded.checked_mul(4).ok_or("E_LIMIT: image source hash work")?)?;
    let descriptor=crate::operative::digest("native-image-view",&card["native"])?;
    let key=format!("{}:{}:{}:{}",s.source.revision(),card["id"],descriptor,if animated{time_ms}else{0});
    let cached=s.media_cache.borrow_mut().get(&key);
    let(image,cached)=if let Some(image)=cached{(image,true)}else{
        let portable=if animated{None}else{media::authenticated_static_jpeg(grant,&card["native"],c)?};
        let (fresh,reusable,cache_hit)=if let Some((raw,sha))=portable{
            let proof=format!("{}:{}:{}",s.source.namespace(),descriptor,sha);
            // Authority is current signed source bytes, not a legacy hit or
            // an untrusted rendered result. A changed input cannot rebind.
            let previous=s.media_cache.borrow_mut().rebind(&key,&proof);
            if let Some(image)=previous{(image,None,true)}else{
                (Arc::new(media::decode_authenticated_static_jpeg(grant,&raw,c)?),Some(proof),false)
            }
        }else{(Arc::new(media::image_granted(grant,&card["native"],time_ms,c)?),None,false)};
        if cache_hit{(fresh,true)}else{
            let proof_bytes=reusable.as_ref().map_or(0,|proof|proof.capacity()as u64);
            if (fresh.as_raw().capacity()as u64).checked_add(key.capacity()as u64+4096).and_then(|n|n.checked_add(proof_bytes))
                .is_none_or(|n|n>available(s,live).unwrap_or(0)){return Err("E_RESOURCE_EXHAUSTED: decoded native image retention".into());}
            let saved=s.media_cache.borrow_mut().insert(key,Arc::clone(&fresh),reusable);(fresh,saved)
        }
    };
    let transient=if cached{0}else{(image.as_raw().capacity()as u64).checked_add(512).ok_or("E_LIMIT: transient native image")?};
    let image_held=held.checked_add(transient).ok_or("E_LIMIT: retained native image view")?;
    let _image_cap=grant.cap(available(s,live.checked_add(transient).ok_or("E_LIMIT: native image live extent")?)?)?;
    let ui=Ui{session:s,grant,held:image_held,cancel:c};
    let zoom_matches=s.view_state["atlasTab"]=="illustrations"||s.view_state["imageZoomObject"].is_null()||
        s.view_state["imageZoomObject"]==card["id"];
    let state=if expanded&&zoom_matches{&s.view_state}else{&Value::Null};let image_bounds=image_rect(&image,r,state);
    ui.blit(f,image.as_raw(),image.width(),image.height(),image_bounds,r)?;
    let mut q=action(snapshot,"imagePick");q["object"]=card["id"].clone();q["imageRect"]=json!(image_bounds);q["imageExtent"]=json!([image.width(),image.height()]);
    if let Some(id)=paired_asset{q["pairedAsset"]=json!(id);}
    if let Some(path)=card["nativePath"].as_str(){q["nativePath"]=json!(path);q["studyProjection"]=card["studyProjection"].clone();}
    q["pan"]=json!(expanded);q["imageZoom"]=state["imageZoom"].as_f64().unwrap_or(1.).into();q["imagePanX"]=state["imagePanX"].as_f64().unwrap_or(0.).into();q["imagePanY"]=state["imagePanY"].as_f64().unwrap_or(0.).into();
    ui.interaction(f,r,q,Some(("image",card["title"].as_str().unwrap_or("Native illustration"))))?;
    if let Some(feature)=s.view_state["selected"]["feature"].as_str(){
        let bindings=image_bindings(snapshot,card["id"].as_str().ok_or("E_TYPE: image ID")?,&card["native"],grant)?;
        let retained=bindings.iter().try_fold((bindings.capacity()as u64)*std::mem::size_of::<Value>()as u64,|sum,value|->Result<u64>{sum.checked_add(value_memory(&[value])?).ok_or_else(||"E_LIMIT: image bindings retention".into())})?;
        let _bindings=grant.hold(retained)?;
        for binding in &bindings{grant.charge(1)?;
            if binding["feature"]!=feature{continue;}
            let locator=&binding["locator"];let points=locator["points"].as_array().or_else(||locator["polygon"].as_array());
            if let Some(points)=points{
                let normalized=locator["coordinateSpace"]=="normalized";
                if points.len()>16384{return Err("E_RESOURCE_EXHAUSTED: complete native highlight path".into());}
                let _path=grant.hold((points.len()as u64).checked_mul(256).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: native outline memory")?)?;
                grant.charge((points.len()as u64).checked_mul(u64::from(f.pixels.height())).and_then(|n|n.checked_mul(32)).and_then(|n|n.checked_add(u64::from(f.pixels.width()).checked_mul(u64::from(f.pixels.height()))?.checked_mul(16)?)).ok_or("E_LIMIT: native outline work")?)?;
                let mut mapped=Vec::new();mapped.try_reserve_exact(points.len()+1)?;for p in points{check(c)?;let [x,y]=real_array::<2>(p)?;
                    let point=[f64::from(image_bounds[0])+x*f64::from(image_bounds[2])/if normalized{1.}else{f64::from(image.width())},f64::from(image_bounds[1])+y*f64::from(image_bounds[3])/if normalized{1.}else{f64::from(image.height())}];
                    if point.iter().any(|value|!value.is_finite()||value.abs()>f64::from(f32::MAX)){return Err("E_NUMERIC: native image correspondence transform".into());}mapped.push(point.map(|v|v as f32));}
                if let Some(first)=mapped.first().copied(){mapped.push(first);}f.path(&mapped,ACCENT,false);
            }else if locator["kind"]=="point"{
                let [x,y]=real_array::<2>(&locator["point"])?;
                let [sx,sy]=if locator["coordinateSpace"]=="normalized"{[1.,1.]}else{[f64::from(image.width()),f64::from(image.height())]};
                let x=image_bounds[0]+(x/sx)as f32*image_bounds[2];let y=image_bounds[1]+(y/sy)as f32*image_bounds[3];
                if [x,y].into_iter().all(f32::is_finite)&&x>=r[0]&&x<r[0]+r[2]&&y>=r[1]&&y<r[1]+r[3]{
                    grant.charge(64)?;
                    f.path(&[[x-5.,y],[x+5.,y]],ACCENT,false);
                    f.path(&[[x,y-5.],[x,y+5.]],ACCENT,false);
                }
            }
        }
    }Ok(())
}
fn draw_mesh(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    draw_mesh_linked(s,snapshot,card,f,r,grant,held,c,None)
}
fn draw_mesh_linked(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool,paired_asset:Option<&str>)->Result<()>{
    let live=held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: mesh viewport retention")?;
    let id=card["id"].as_str().ok_or("E_TYPE: mesh object")?;let (key,asset,budget)=asset(s,snapshot,id,grant,live,c)?;let view=view(s,&json!({"object":id}))?;
    let w=r[2].floor().max(1.) as u32;let h=r[3].floor().max(1.) as u32;
    let rendered=mesh_frame(s,grant,live,&key,&asset,w,h,&view,budget,c)?;
    let ui=Ui{session:s,grant,held,cancel:c};ui.blit(f,rendered.rgba(),w,h,[r[0],r[1],w as f32,h as f32],r)?;
    let mut q=action(snapshot,"scenePick");q["object"]=json!(id);q["width"]=json!(w);q["height"]=json!(h);q["view"]=view.value();q["view"]["object"]=json!(id);q["orbit"]=json!(q["view"]["authoredCameraNode"].is_null());
    if let Some(id)=paired_asset{q["pairedAsset"]=json!(id);}
    let mut label="Interactive native mesh".to_owned();
    if q["view"]["mode"]=="material"{
        let _detail_memory=ui.scopes(f,8192)?;
        let selected=&s.view_state["selected"];
        let same_revision=selected["namespace"]==snapshot["namespace"]&&selected["revision"]==snapshot["revision"];
        let same_object=selected["object"]==id||paired_asset.is_some_and(|pair|selected["object"]==pair&&selected["meshObject"]==id);
        let mut detail=Value::Null;
        if same_revision&&same_object{
            let indices=["node","primitive","triangle"].map(|field|selected[field].as_u64().and_then(|v|usize::try_from(v).ok()));
            if let [Some(node),Some(primitive),Some(triangle)]=indices{
                grant.charge(asset.describe()["components"].as_array().map_or(0,Vec::len) as u64*24+192)?;
                detail=rendered.material_at(node,primitive,triangle)?;
            }
        }
        let title=match detail["activeLaw"].as_str(){
            Some("ordinary-metallic-roughness")=>"Surface material",Some("native-lambertian")=>"Diffuse reflector",
            Some("native-absorbing-volume")=>"Absorbing volume",Some("native-ideal-mirror")=>"Mirror",
            Some("native-rough-conductor")=>"Rough metal",Some("unlit")=>"Unlit color",_=>"Tap a surface to inspect its material",
        };
        let factors=match(detail["roughness"].as_f64(),detail["dielectricIor"].as_f64(),detail["metalness"].as_f64()){
            (Some(roughness),Some(ior),Some(metal))=>format!("Roughness {roughness:.2}  ·  Index {ior:.2}  ·  Metal {metal:.2}"),
            (Some(roughness),_,_)=>format!("Roughness {roughness:.2}"),
            _=>String::new(),
        };
        let mapping=if let (Some(width),Some(height),Some(set))=(detail["baseTexture"]["width"].as_u64(),
            detail["baseTexture"]["height"].as_u64(),detail["baseTexture"]["uvSet"].as_u64()){
            format!("Base texture {width} × {height}, UV set {set}")
        }else{String::new()};
        label=format!("{title}. {factors}. {mapping}. Inspection without scene lighting.");
        if r[2]>=150.&&r[3]>=82.{
            let bottom=r[1]+r[3];let three_lines=!mapping.is_empty();let h=if three_lines{65.}else if factors.is_empty(){31.}else{48.};
            ui.fill(f,[r[0],bottom-h,r[2],h],CARD)?;
            ui.text(f,r[0]+8.,bottom-h+18.,13.,title,INK,r[2]-16.,Face::Sans)?;
            if !factors.is_empty(){ui.text(f,r[0]+8.,bottom-h+35.,12.,&factors,ACCENT,r[2]-16.,Face::Sans)?;}
            if three_lines{ui.text(f,r[0]+8.,bottom-h+52.,12.,&mapping,INK,r[2]-16.,Face::Sans)?;}
        }
    }
    ui.interaction(f,r,q,Some(("image",&label)))
}
fn swatch_rows(card:&Value)->Option<&Vec<Value>>{
    let value=body(&card["palette"]);
    value.as_array().or_else(||value["swatches"].as_array()).or_else(||value["colors"].as_array())
}
fn swatches_per_page(width:f32)->usize{((width/46.).floor() as usize).clamp(1,8)}
fn legend_rows(card:&Value)->(&str,Option<&Vec<Value>>){
    let value=body(&card["legend"]);
    (value.as_str().or_else(||value["text"].as_str()).unwrap_or(""),
        value.as_array().or_else(||value["entries"].as_array()))
}
fn palette_panel_height(card:&Value,width:f32)->f32{
    let (legend,entries)=legend_rows(card);
    let complex=legend.len() as f32>width/8. || entries.is_some_and(|rows|rows.len()>1||
        rows.first().and_then(content_text).is_some_and(|text|text.len()as f32>width/8.));
    84.+if swatch_rows(card).is_some_and(|rows|rows.len()>swatches_per_page(width)){30.}else{0.}
       +if complex{32.}else{0.}
}
fn palette(snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],ui:&Ui<'_,'_,'_>,paired_asset:Option<&str>)->Result<f32>{
    let mut y=r[1];
    if let Some(swatches)=swatch_rows(card){
        let page_size=swatches_per_page(r[2]);
        let pages=swatches.len().div_ceil(page_size).max(1);
        let id=paired_asset.or_else(||card["id"].as_str()).ok_or("E_TYPE: card identity")?;
        let active=selected(ui.session)==Some(id);
        let page=if active{ui.session.view_state["palettePage"].as_u64().unwrap_or(0).min(pages as u64-1) as usize}else{0};
        let start=page*page_size;let end=(start+page_size).min(swatches.len());
        let shown=&swatches[start..end];
        let width=(r[2]/shown.len().max(1) as f32).min(160.);let mut x=r[0];
        let mut registered=std::collections::BTreeMap::<&str,&str>::new();
        let related=snapshot["data"]["character"]["correspondences"].as_array();
        let records=related.into_iter().flatten();
        let mut matched=0u64;
        for edge in records.clone(){
            ui.grant.charge(1)?;
            if edge["representation"]==card["id"]&&edge["scope"]=="independent-equipment-original-registration"&&
                edge["locator"]["swatch"].is_string(){matched=matched.checked_add(1).ok_or("E_LIMIT: plate swatch association count")?;}
        }
        let _palette_links=ui.grant.hold(matched.checked_mul(160).and_then(|n|n.checked_add(128))
            .ok_or("E_LIMIT: registered plate swatch view workspace")?)?;
        if matched!=0{for edge in records{
            ui.grant.charge(1)?;
            if edge["representation"]==card["id"]&&edge["scope"]=="independent-equipment-original-registration"{
                if let Some(swatch)=edge["locator"]["swatch"].as_str(){
                    let feature=edge["feature"].as_str().ok_or("E_TYPE: registered plate swatch association")?;
                    if registered.insert(swatch,feature).is_some(){
                        return Err("E_AMBIGUOUS: registered plate swatch selects several equipment features".into());
                    }
                }
            }
        }}
        for swatch in shown{ui.grant.charge(1)?;
            let rgb=if let Some(v)=swatch["rgb"].as_array(){if v.len()<3{return Err("E_TYPE: palette color".into());}std::array::from_fn(|k|v[k].as_u64().unwrap_or(256).min(256) as u16)}else{
                let hex=swatch["hex"].as_str().or_else(||swatch["color"].as_str()).ok_or("E_TYPE: palette color")?.trim_start_matches('#');
                if hex.len()!=6{return Err("E_TYPE: palette color".into());}let mut rgb=[0u16;3];for(k,pair)in hex.as_bytes().chunks_exact(2).enumerate(){rgb[k]=u16::from_str_radix(std::str::from_utf8(pair)?,16)?;}rgb};
            if rgb.iter().any(|v|*v>255){return Err("E_TYPE: palette channel".into());}ui.fill(f,[x,y,width-8.,16.],rgb.map(|v|v as u8))?;
            let title=label(swatch);ui.text(f,x,y+34.,12.,title,MUTED,width-8.,Face::Sans)?;
            let observed_feature=swatch["id"].as_str().and_then(|id|registered.get(id).copied());
            if let Some(feature)=swatch["feature"].as_str().or_else(||swatch["target"].as_str()).or(observed_feature){
                let id=paired_asset.or_else(||card["id"].as_str()).ok_or("E_TYPE: card identity")?;
                let mut q=select_action(snapshot,id);q["feature"]=json!(feature);q["pane"]=json!("representation");
                // A related swatch selects the same feature in both genuine
                // representations. Keep the paired card open during review.
                ui.interaction(f,[x,y,width-8.,40.],q,Some(("button",title)))?;
            }x+=width;
        }
        if !shown.is_empty(){y+=45.;}
        if pages>1 && y+26.<=r[1]+r[3]{
            let button_width=(r[2]-6.)/2.;
            for (prev,label) in [(true,"Previous colours"),(false,"Next colours")]{
                if (prev&&page==0)||(!prev&&page+1==pages){continue;}
                let mut request=if active{action(snapshot,"viewPalette")}else{
                    let mut request=select_action(snapshot,id);request["pane"]=json!("representation");request
                };
                if active{request["object"]=json!(id);request["page"]=json!(if prev{page-1}else{page+1});}
                let x=if prev{r[0]}else{r[0]+button_width+6.};
                ui.button(f,[x,y,button_width,24.],label,request,false)?;
            }
            y+=28.;
        }
    }
    let (legend,entries)=legend_rows(card);
    if !legend.is_empty()||entries.is_some_and(|v|!v.is_empty()){
        let id=paired_asset.or_else(||card["id"].as_str()).ok_or("E_TYPE: legend owner identity")?;
        let active=selected(ui.session)==Some(id);
        let room=(r[1]+r[3]-y).max(0.);
        let simple=room<48.;
        let text_room=if simple{room}else{room-25.};
        let line_height=17.76f32;
        let per_page=if text_room>=12.{((text_room-12.)/line_height).floor()as usize+1}else{0};
        if per_page>0{
            let _lined=ui.scopes(f,2<<20)?;
            let raw_page=if active{ui.session.view_state["legendPage"].as_u64().unwrap_or(0)as usize}else{0};
            let mut line_count=0usize;
            let mut draw=|page:usize,count:&mut usize|->Result<()>{
                let base=page.checked_mul(per_page).ok_or("E_LIMIT: actual legend page")?;
                let end=base.checked_add(per_page).ok_or("E_LIMIT: actual legend line bound")?;
                let mut piece=|value:&str|->Result<()>{
                    typography::visit_native_lines(value,12.,r[2],Face::Sans,ui.cancel,&|work|ui.grant.charge(work),&mut|line|{
                        if (base..end).contains(count){
                            ui.text(f,r[0],y+12.+((*count-base) as f32)*line_height,12.,line,MUTED,r[2],Face::Sans)?;
                        }
                        *count=count.checked_add(1).ok_or("E_LIMIT: original legend line count")?;Ok(())
                    })?;Ok(())
                };
                if !legend.is_empty(){piece(legend)?;}
                else if let Some(entries)=entries{for entry in entries{
                    ui.grant.charge(1)?;
                    piece(content_text(entry).unwrap_or_else(||label(entry)))?;
                }}
                Ok(())
            };
            draw(raw_page,&mut line_count)?;
            let pages=line_count.div_ceil(per_page).max(1);
            let page=raw_page.min(pages-1);
            if page!=raw_page{let mut measured=0;draw(page,&mut measured)?;}
            drop(draw);
            if !simple&&pages>1{
                let width=(r[2]-6.)/2.;let top=r[1]+r[3]-24.;
                for (prev,label) in [(true,"Previous legend"),(false,"Next legend")]{
                    if (prev&&page==0)||(!prev&&page+1==pages){continue;}
                    let mut request=if active{action(snapshot,"viewPalette")}else{
                        let mut request=select_action(snapshot,id);request["pane"]=json!("representation");request
                    };
                    if active{request["object"]=json!(id);request["legendPage"]=json!(if prev{page-1}else{page+1});}
                    let x=if prev{r[0]}else{r[0]+width+6.};
                    ui.button(f,[x,top,width,22.],label,request,false)?;
                }
            }
            y+=room;
        }
    }
    Ok(y-r[1])
}
fn content_text(value:&Value)->Option<&str>{value.as_str().or_else(||value["text"].as_str()).or_else(||value["description"].as_str()).or_else(||value["summary"].as_str())}
fn identity(snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],ui:&Ui<'_,'_,'_>)->Result<()>{
    let v=&card["native"];let canonical=&card["canonicalIdentity"];let mut y=r[1];
    if let (Some(originals),Some(facts))=(canonical["retainedOriginalEvidenceCount"].as_u64(),canonical["attributedIdentityFactCount"].as_u64()){
        let summary=format!("{} originals · {} attributed facts",originals,facts);
        ui.text(f,r[0],y+13.,12.,&summary,ACCENT,r[2],Face::Sans)?;y+=22.;
    }
    let fields=[(&canonical["name"],"Canonical name"),(&canonical["seriesReference"]["name"],"Series"),(&canonical["seriesCode"],"Series ID"),(&canonical["canonicalId"],"Character ID"),(&canonical["aliases"],"Aliases"),
        (&v["name"],"Name"),(&v["canonicalForm"],"Native identity"),(&v["species"],"Species"),(&v["transformation"],"Identity"),(&v["series"],"Series"),(&v["taxonomyIds"],"Canonical identifiers"),
        (&v["personality"],"Personality"),(&v["lore"],"Lore"),(&v["powers"],"Powers"),(&v["status"],"Status")];
    for (value,title) in fields{
        if value.is_null(){continue;}if y+38.>r[1]+r[3]{break;}
        let length=if let Some(value)=value.as_str(){value.len()}else if let Some(values)=value.as_array(){let mut length=0usize;for value in values{ui.grant.charge(1)?;
            if let Some(text)=value.as_str().or_else(||value["label"].as_str()).or_else(||value["text"].as_str()){length=length.checked_add(text.len()).and_then(|n|n.checked_add(2)).ok_or("E_LIMIT: identity label extent")?;}}length}else{continue};
        let _display=ui.scopes(f,(length as u64).checked_mul(2).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: identity text memory")?)?;
        let display=if let Some(value)=value.as_str(){std::borrow::Cow::Borrowed(value)}else{
            let mut display=String::with_capacity(length);for text in value.as_array().into_iter().flatten().filter_map(|v|v.as_str().or_else(||v["label"].as_str()).or_else(||v["text"].as_str())){if !display.is_empty(){display.push_str(", ");}display.push_str(text);}std::borrow::Cow::Owned(display)};
        ui.text(f,r[0],y+12.,11.,title,ACCENT,r[2],Face::Sans)?;y+=18.;
        y+=ui.paragraph(f,[r[0],y,r[2],(r[1]+r[3]-y).min(72.).max(0.)],&display,14.,INK)?;
    }
    if let Some(samples)=card["voiceSamples"].as_array(){
        if !samples.is_empty()&&y+70.<=r[1]+r[3]{ui.text(f,r[0],y+18.,16.,"Voice",INK,r[2],Face::Sans)?;y+=30.;}
        else{return Ok(());}
        for sample in samples{if y+38.>r[1]+r[3]{break;}
            let playing=ui.session.view_state["media"]==sample["id"]&&ui.session.view_state["playing"]==true;
            let mut q=action(snapshot,"mediaSelect");q["object"]=sample["id"].clone();q["playing"]=json!(!playing);
            let name=sample["title"].as_str().unwrap_or("Attributed recording");
            ui.button(f,[r[0],y,r[2],32.],&format!("{}  {name}",if playing{"Pause"}else{"Play"}),q,playing)?;y+=40.;
            if ui.session.view_state["media"]==sample["id"]&&y+24.<r[1]+r[3]{
                if let Some(duration)=ui.session.view_state["mediaDurationMs"].as_u64().filter(|n|*n>0){
                    let time=ui.session.view_state["timeMs"].as_u64().unwrap_or(0).min(duration);
                    let bar=[r[0]+4.,y+7.,(r[2]-8.).max(1.),18.];ui.fill(f,[bar[0],bar[1]+8.,bar[2],1.],LINE)?;
                    ui.fill(f,[bar[0],bar[1]+8.,bar[2]*time as f32/duration as f32,1.],ACCENT)?;
                    let mut q=action(snapshot,"mediaScrub");q["object"]=sample["id"].clone();q["durationMs"]=json!(duration);
                    ui.interaction(f,bar,q,Some(("slider","Voice position")))?;y+=24.;
                }
            }
        }
    }Ok(())
}
fn information(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    if r[2]<1.||r[3]<1.{return Ok(());}
    let active=held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: contextual panel outer memory")?;let _cap=grant.cap(available(s,active)?)?;
    let panel_bytes=(r[2].ceil()as u64).checked_mul(r[3].ceil()as u64).and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: contextual panel memory")?;
    let _panel=grant.hold(panel_bytes)?;
    grant.charge(panel_bytes.checked_mul(4).ok_or("E_LIMIT: contextual panel initialization work")?)?;
    let state=&snapshot["viewState"];let id=&card["id"];
    let scrollable=id==&state["selected"]["object"]||id==&state["selected"]["feature"]||id==&state["graphFocus"];
    let field=if id==&state["graphFocus"]{"graphDetailScroll"}else{"detailScroll"};
    let offset=if scrollable{state[field].as_f64().unwrap_or(0.).max(0.)as f32}else{0.};
    let mut panel=frame(r[2].ceil()as u32,r[3].ceil()as u32)?;
    let background=if matches!(snapshot["profile"].as_str(),Some("K01"|"K02"|"K03"|"K04"|"K05"|"K06")){BG}else{CARD};
    panel.pixels.fill(Color::from_rgba8(background[0],background[1],background[2],255));
    let height=knowledge::draw(snapshot,card,&mut panel,r[2],offset,grant,c)?;
    let interaction=frame_memory(&panel)?.saturating_sub(panel.pixels.data().len()as u64);
    let _interactions=grant.hold(interaction.checked_mul(2).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: contextual hit transfer memory")?)?;
    if scrollable{let mut q=action(snapshot,"viewPan");q["area"]=json!(field);q["offset"]=json!(offset);q["max"]=json!((height-r[3]).max(0.));panel.hits.insert(0,Hit{rect:[0.,0.,r[2],r[3]],action:q});}
    else if height>r[3]{let mut q=select_action(snapshot,id.as_str().ok_or("E_TYPE: context object")?);q["pane"]=json!("knowledge");Ui{session:s,grant,held:active,cancel:c}.button(&mut panel,[0.,(r[3]-36.).max(0.),r[2],34.],"Read complete knowledge",q,false)?;}
    Ui{session:s,grant,held,cancel:c}.blit(f,panel.pixels.data(),panel.pixels.width(),panel.pixels.height(),r,r)?;
    let transfer=(f.hits.len()as u64).checked_add(panel.hits.len()as u64).and_then(|n|n.checked_mul(std::mem::size_of::<Hit>()as u64))
        .and_then(|n|n.checked_add((f.semantics.len()as u64).checked_add(panel.semantics.len()as u64)?.checked_mul(std::mem::size_of::<crate::scene::AccessibleNode>()as u64)?)).ok_or("E_LIMIT: contextual interaction transfer capacity")?;
    let _transfer=grant.hold(transfer)?;grant.charge(transfer.div_ceil(16)+1)?;f.hits.try_reserve_exact(panel.hits.len())?;f.semantics.try_reserve_exact(panel.semantics.len())?;
    let clip=|b:[f32;4]|->[f32;4]{let left=b[0].max(0.);let top=b[1].max(0.);let right=(b[0]+b[2]).min(r[2]);let bottom=(b[1]+b[3]).min(r[3]);[r[0]+left,r[1]+top,(right-left).max(0.),(bottom-top).max(0.)]};
    for mut hit in panel.hits{hit.rect=clip(hit.rect);if hit.rect[2]>0.&&hit.rect[3]>0.{f.hits.push(hit);}}
    for mut node in panel.semantics{node.rect=clip(node.rect);if node.rect[2]>0.&&node.rect[3]>0.{f.semantics.push(node);}}Ok(())
}
fn audio_card(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let _cap=grant.cap(available(s,held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: audible viewport retention")?)?)?;
    let id=card["id"].as_str().ok_or("E_TYPE: audible object")?;let info=media::info_granted(grant,snapshot,id,c)?;
    let ui=Ui{session:s,grant,held:held.checked_add(value_memory(&[&info])?).ok_or("E_LIMIT: media information retention")?,cancel:c};
    let duration=info["durationMs"].as_u64().ok_or("E_TYPE: audible duration")?;
    let playing=s.view_state["playing"]==true&&s.view_state["media"]==id;
    let mut q=action(snapshot,"mediaSelect");q["object"]=json!(id);q["playing"]=json!(!playing);
    ui.button(f,[r[0],r[1]+8.,100.,36.],if playing{"Pause"}else{"Play"},q,playing)?;
    ui.text(f,r[0]+116.,r[1]+32.,14.,&format!("{}:{:02}",duration/60_000,(duration/1000)%60),MUTED,r[2]-120.,Face::Sans)?;
    // Timeline segments are authored musical/phonetic intervals, not a
    // decorative waveform unrelated to the sound.
    let segments=card["native"]["segments"].as_array().or_else(||card["native"]["structure"].as_array());
    let timeline=[r[0],r[1]+64.,r[2],54.];ui.fill(f,timeline,BG)?;
    if let Some(segments)=segments{for segment in segments{grant.charge(1)?;
        let start=segment["startMs"].as_u64().ok_or("E_TYPE: interval start")?;let end=segment["endMs"].as_u64().ok_or("E_TYPE: interval end")?;
        if start>=end||end>duration{return Err("E_INTEGRITY: musical or phonetic interval".into());}
        let x=timeline[0]+start as f32/duration.max(1) as f32*timeline[2];let width=(end-start) as f32/duration.max(1) as f32*timeline[2];
        ui.fill(f,[x,timeline[1],width-1.,timeline[3]],RAISED)?;ui.text(f,x+4.,timeline[1]+31.,12.,label(segment),INK,width-8.,Face::Sans)?;
        let mut q=action(snapshot,"mediaSeek");q["object"]=json!(id);q["milliseconds"]=json!(start);
        ui.interaction(f,[x,timeline[1],width,timeline[3]],q,None)?;
    }}
    let cursor=s.view_state["timeMs"].as_u64().unwrap_or_else(||s.view_state["tick"].as_u64().unwrap_or(0).saturating_mul(50));
    let cursor=if s.view_state["mediaLoop"]==true{cursor%duration.max(1)}else{cursor.min(duration.saturating_sub(1))};
    if s.view_state["media"]==id{ui.fill(f,[timeline[0]+cursor as f32/duration.max(1) as f32*timeline[2],timeline[1],2.,timeline[3]],ACCENT)?;}
    let mut scrub=action(snapshot,"mediaScrub");scrub["object"]=json!(id);scrub["durationMs"]=json!(duration);ui.interaction(f,timeline,scrub,None)?;
    let mut top=r[1]+130.;
    if let Some(attribution)=card["native"]["attribution"].as_str(){
        top+=ui.paragraph(f,[r[0],top,r[2],40.],attribution,13.,MUTED)?.min(40.)+8.;}
    if music::available(&card["native"])&&top+30.<=r[1]+r[3]{
        music::draw(s,snapshot,card,f,[r[0],top,r[2],r[1]+r[3]-top],grant,ui.held,c)?;}
    Ok(())
}
/// Render the existing signed clinical pair through ordinary K01 image,
/// swatch, legend, hit-testing and full-resolution selection machinery.
/// The private preview is a sibling of the canonical card, never its source.
fn clinical_pair(s:&NativeSession,snapshot:&Value,panel:&Value,f:&mut Frame,r:[f32;4],
        grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let marker=&snapshot["privateClinicalDraft"];
    let data=&panel["native"];
    if snapshot["profile"]!="K01"||snapshot["authorityStatus"]!="authorized"||
        panel["handle"]["type"]!="character:unaccepted-native-clinical-panel"||
        marker["panel"]!=panel["id"]||marker["canonical"]!=false||marker["slot"]!="character.clinical"||
        data["source"]["revision"]!=marker["parent"]||data["source"]["namespace"]!=snapshot["namespace"]||
        data["canonical"]!=false||data["layout"]!="retained-two-native-editable-viewports"||
        data["independentAnatomicalAndPaletteAcceptance"]!="pending"{
        return Err("E_AUTHORITY: the clinical pair must be an unaccepted study on this signed Character".into());
    }
    let views=data["studies"].as_array().filter(|v|v.len()==2).ok_or("E_INCOMPLETE: private clinical pair")?;
    if views[0]["study"]==views[1]["study"]||views[0]["resource"]==views[1]["resource"]{
        return Err("E_INTEGRITY: two actual private clinical studies are required".into());
    }
    let stacked=r[2]<660.;
    let ui=Ui{session:s,grant,held,cancel:c};
    for (i,view) in views.iter().enumerate(){
        check(c)?;grant.charge(1024)?;
        let role=["fit","heldout"][i];
        let bounds=[if i==0{10u32}else{512},10,478,980];
        if view["role"]!=role||view["bounds"]!=json!(bounds){
            return Err("E_INTEGRITY: private anatomical study order and viewport bounds".into());
        }
        let [x,y,w,h]=bounds.map(|value|value as f32/1000.);
        let rect=if stacked{[r[0],r[1]+(r[3]+12.)*0.5*i as f32,r[2],(r[3]-12.)*0.5]}
            else{[r[0]+x*r[2],r[1]+y*r[3],w*r[2],h*r[3]]};
        if rect[2]<124.||rect[3]<240.{return Err("E_LIMIT: enlarge the private clinical pair or open an individual study".into());}
        if rect[1]>=f.pixels.height()as f32||rect[1]+rect[3]<=0.{continue;}
        let id=view["study"].as_str().ok_or("E_TYPE: private clinical drawing ID")?;
        let _scope=grant.cap(available(s,held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: clinical atlas frame")?)?)?;
        let child=card_for(snapshot,id,grant)?;
        let size=value_memory(&[&child])?;
        let _card=grant.hold(size)?;
        let live=held.checked_add(size).ok_or("E_LIMIT: clinical study retention")?;
        let native=&child["native"];
        let attachment=view["resource"].as_str().ok_or("E_TYPE: private clinical resource ID")?;
        let resource=&snapshot["resources"][attachment];
        let extent=value_memory(&[&native["palette"],&native["legend"]])?;
        grant.charge(extent.max(1))?;
        let paints=swatch_rows(&child).filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: study pigments")?;
        if child["handle"]["type"]!="character:unaccepted-native-clinical-view"||
            native["sourceCandidate"]!=data["source"]||native["camera"]["view"]!=role||
            native["empiricalAcceptance"]!=false||native["editableDrawingDigest"]!=view["editableDrawingDigest"]||
            native["resource"]!=attachment||resource["origin"]!="asterion-developed-unaccepted-clinical-study"||
            resource["mime"]!="image/png"||resource["width"]!=native["width"]||resource["height"]!=native["height"]||
            view["canvas"]!=json!([native["width"],native["height"]])||
            native["palette"]!=native["native"]["palette"]||native["legend"]!=native["native"]["legend"]||
            legend_rows(&child).1.is_none_or(|entries|entries.len()!=paints.len()){
            return Err("E_INTEGRITY: private atlas lost a drawing, original PNG, pigment or legend binding".into());
        }
        let title=if i==0{"Draft · Fit view"}else{"Draft · Held-out view"};
        ui.fill(f,rect,CARD)?;
        let mut select=select_action(snapshot,id);select["pane"]=json!("representation");
        ui.interaction(f,rect,select,Some(("group",title)))?;
        ui.text(f,rect[0]+16.,rect[1]+29.,18.,title,INK,rect[2]-32.,Face::Sans)?;
        draw_content(s,snapshot,&child,f,[rect[0]+16.,rect[1]+48.,rect[2]-32.,rect[3]-64.],false,grant,live,c)?;
    }
    Ok(())
}
fn draw_content(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],expanded:bool,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    draw_content_at(s,snapshot,card,f,r,expanded,0,grant,held,c)
}
/// A Motion card shows its actual owned trajectory on the source clock.
/// Sampling density is a viewport choice, not a limit on the field. Missing
/// intervals remain gaps; a responsive driver is not rendered as a fake loop.
fn motion_graph(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,mut r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<bool>{
    let value=&card["native"];
    let admits=|v:&Value|matches!(v["basis"].as_str(),Some("harmonic"|"periodic-cubic"|"finite-linear"|"finite-hermite"|"observed-finite-hermite"|"observed-periodic-hermite"));
    let named=value["motion"]["drivers"].as_object().or_else(||value["drivers"].as_object());
    let focus=s.view_state["graphFocus"].as_str();
    let chosen=if !admits(value){named.and_then(|rows|
        rows.iter().find(|(name,v)|focus==Some(name.as_str())&&admits(v)).or_else(||rows.iter().find(|(_,v)|admits(v))))}else{None};
    let native=chosen.map(|(_,v)|v).unwrap_or(value);
    let study=card["handle"]["type"]=="motion:trajectory-study"&&native["samples"].is_array();
    let basis=native["basis"].as_str().unwrap_or("");
    if !study&&!admits(native){return Ok(false);}
    if r[2]<80.||r[3]<100.{return Ok(false);}
    let ui=Ui{session:s,grant,held,cancel:c};
    if let Some((name,_))=chosen{
        let rows=named.ok_or("E_TYPE: actual motion drivers")?;
        let mut previous=None;let mut next=None;let mut found=false;
        for (candidate,other) in rows{
            grant.charge(1)?;
            if !admits(other){continue;}
            if candidate==name{found=true;continue;}
            if found{next=Some(candidate);break;}else{previous=Some(candidate);}
        }
        let edge=38.;
        ui.text(f,r[0]+edge+6.,r[1]+20.,13.,name,INK,(r[2]-edge*2.-12.).max(1.),Face::Sans)?;
        for (target,x,caption)in [(previous,r[0],"‹"),(next,r[0]+r[2]-edge,"›")]{
            if let Some(target)=target{let mut q=action(snapshot,"viewGraph");q["focus"]=json!(target);
                ui.button(f,[x,r[1],edge,30.],caption,q,false)?;}
        }
        r[1]+=38.;r[3]=(r[3]-38.).max(1.);
    }
    let (start,end)=if study{
        let rows=native["samples"].as_array().ok_or("E_TYPE: actual Motion study samples")?;
        let start=rows.first().and_then(|row|row["time"].as_f64()).ok_or("E_TYPE: actual study start")?;
        let end=rows.last().and_then(|row|row["time"].as_f64()).ok_or("E_TYPE: actual study end")?;
        (start,end)
    }else if matches!(basis,"finite-linear"|"finite-hermite"){
        let rows=native["segments"].as_array().ok_or("E_TYPE: actual finite intervals")?;
        (rows.first().and_then(|p|p["start"].as_f64()).ok_or("E_TYPE: finite start")?,
         rows.last().and_then(|p|p["end"].as_f64()).ok_or("E_TYPE: finite end")?)
    }else if basis=="observed-finite-hermite"{
        let n=native["controls"].as_array().ok_or("E_TYPE: observed controls")?.len();
        let fps=native["samplesPerSecond"].as_f64().filter(|v|*v>0.).ok_or("E_TYPE: observed clock")?;
        (0.,n.saturating_sub(1)as f64/fps)
    }else{
        (0.,native["period"][0].as_f64().ok_or("E_TYPE: Motion period")?/
             native["period"][1].as_f64().filter(|v|*v>0.).ok_or("E_TYPE: Motion period denominator")?)
    };
    if !start.is_finite()||!end.is_finite()||end<=start{return Ok(false);}
    let count=(r[2] as usize).clamp(16,256);
    let palette=[[195,176,246],[102,199,210],[245,174,112],[143,215,164],[244,118,169],[214,210,119]];
    // Each plotted channel is separately metered and independently scaled
    // using the observed extrema; no fabricated value bridges a gap.
    let first=if study{native["samples"].as_array().into_iter().flatten().find_map(|row|row["value"].as_array().map(Vec::len))}
        else{let t=start+(end-start)*0.000001;crate::knowledge_native::driver_at(native,t).ok().map(|v|v.0.len())}.unwrap_or(0);
    if first==0{return Ok(false);}
    let per_channel=(count as u64).checked_mul(32).ok_or("E_LIMIT: trajectory viewport")?;
    let _scratch=grant.hold(per_channel.saturating_add(4096))?;
    let chart=[r[0]+34.,r[1]+43.,(r[2]-44.).max(1.),(r[3]-76.).max(1.)];
    ui.text(f,r[0],r[1]+15.,14.,if study{"Retained native trajectory"}else if matches!(basis,"finite-linear"|"finite-hermite"|"observed-finite-hermite"){"Finite trajectory (no wrap)"}else{"Complete native cycle"},INK,r[2],Face::Sans)?;
    let units=native["units"].as_str().or_else(||native["frame"].as_str()).unwrap_or("native channels");
    ui.text(f,r[0],r[1]+35.,11.,units,MUTED,r[2],Face::Sans)?;
    for line in 0..=4{let y=chart[1]+chart[3]*line as f32/4.;f.path(&[[chart[0],y],[chart[0]+chart[2],y]],[52,49,65],false);}
    for dimension in 0..first{
        check(c)?;let mut points=Vec::<(f64,Option<f64>)>::new();
        if study{
            let rows=native["samples"].as_array().ok_or("E_TYPE: retained trajectory")?;
            // Retain original time/value samples; downsample only the viewport.
            let stride=rows.len().div_ceil(count).max(1);
            for (index,row) in rows.iter().enumerate(){if index%stride!=0&&index+1!=rows.len(){continue;}
                grant.charge(1)?;let Some(time)=row["time"].as_f64()else{continue;};
                points.push((time,row["value"][dimension].as_f64().filter(|n|n.is_finite())));
            }
        }else{
            for i in 0..count{check(c)?;let t=start+(end-start)*i as f64/(count-1)as f64;
                grant.charge(1+native["harmonics"].as_array().map_or(0,Vec::len) as u64+native["segments"].as_array().map_or(0,Vec::len) as u64)?;
                points.push((t,crate::knowledge_native::driver_at(native,t).ok().and_then(|x|x.0.get(dimension).copied())));
            }
        }
        let (mut lo,mut hi)=(f64::INFINITY,f64::NEG_INFINITY);
        for (_,v) in &points{if let Some(v)=v{lo=lo.min(*v);hi=hi.max(*v);}}
        if !lo.is_finite()||!hi.is_finite(){continue;}
        let span=(hi-lo).abs().max(f64::EPSILON);let mut path=Vec::new();
        for (t,v) in points{
            if let Some(value)=v{
                path.push([chart[0]+chart[2]*((t-start)/(end-start))as f32,
                    chart[1]+chart[3]*(1.-((value-lo)/span)as f32)]);
            }else if !path.is_empty(){f.path(&path,palette[dimension%palette.len()],false);path.clear();}
        }
        if !path.is_empty(){f.path(&path,palette[dimension%palette.len()],false);}
    }
    ui.text(f,chart[0],r[1]+r[3]-10.,12.,&format!("{start:.3} s"),MUTED,chart[2]*0.5,Face::Sans)?;
    ui.text(f,chart[0]+chart[2]*0.57,r[1]+r[3]-10.,12.,&format!("{end:.3} s"),MUTED,chart[2]*0.43,Face::Sans)?;
    Ok(true)
}
fn draw_content_at(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],expanded:bool,depth:usize,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    if depth>32{return Err("E_LIMIT: representation reference depth".into());}
    let ui=Ui{session:s,grant,held,cancel:c};
    let medium=card["medium"].as_str().unwrap_or("native");let v=&card["native"];
    if card["handle"]["type"]=="character:unaccepted-native-clinical-panel"{
        return clinical_pair(s,snapshot,card,f,r,grant,held,c);
    }
    if studies::applicable(card){return studies::draw(s,snapshot,card,f,r,expanded,depth,grant,held,c);}
    if identification::applicable(v){return identification::draw(s,snapshot,card,f,r,expanded,grant,held,c);}
    if editorial::available(v){return editorial::draw(s,snapshot,card,f,r,grant,held,c);}
    if is_mesh(snapshot,card){return draw_mesh(s,snapshot,card,f,r,grant,held,c);}
    if matches!(medium,"audio"|"audio-study")||v["audio"].is_object()||v["mime"].as_str().is_some_and(|mime|mime.starts_with("audio/")){
        return audio_card(s,snapshot,card,f,r,grant,held,c);}
    if medium=="identity"{return identity(snapshot,card,f,r,&ui);}
    if medium=="independent-asset"{
        let pair_id=card["id"].as_str().ok_or("E_TYPE: independent asset identity")?;
        let mut area=r;
        if expanded&&r[3]>=96.{
            let gap=8.;let width=(r[2]-gap)*0.5;
            for (index,(dimension,title)) in [("illustration","Open 2D illustration"),("mesh","Open 3D model")].into_iter().enumerate(){
                let id=card[dimension]["id"].as_str().ok_or("E_INCOMPLETE: independent asset representation")?;
                let mut request=select_action(snapshot,id);request["pairedAsset"]=json!(pair_id);request["pane"]=json!("representation");
                ui.button(f,[r[0]+index as f32*(width+gap),r[1],width,32.],title,request,false)?;
            }
            area[1]+=40.;area[3]-=40.;
        }
        // Portrait phones need both retained originals in their own full-width
        // regions. Landscape retains side-by-side correspondence. The child
        // records, selections and representations are unchanged.
        let gap=12.;let stacked=area[2]<560.&&area[3]>area[2]*1.12;
        let (image_area,mesh_area)=if stacked{
            let height=(area[3]-gap)*0.5;
            ([area[0],area[1],area[2],height],[area[0],area[1]+height+gap,area[2],height])
        }else{
            let half=((area[2]-gap)*0.5).max(1.);
            ([area[0],area[1],half,area[3]],[area[0]+half+gap,area[1],half,area[3]])
        };
        let pair=card["id"].as_str().filter(|_|expanded);
        let illustration=&card["illustration"];
        let below=if illustration["palette"].is_null()&&illustration["legend"].is_null(){0.}
            else{palette_panel_height(illustration,image_area[2]).min((image_area[3]-36.).max(0.))};
        draw_image_linked(s,snapshot,illustration,f,[image_area[0],image_area[1],image_area[2],(image_area[3]-below).max(1.)],expanded,grant,held,c,pair,None)?;
        if below>0.{palette(snapshot,illustration,f,[image_area[0],image_area[1]+image_area[3]-below+8.,image_area[2],(below-8.).max(0.)],&ui,Some(pair_id))?;}
        return draw_mesh_linked(s,snapshot,&card["mesh"],f,mesh_area,grant,held,c,pair);
    }
    if is_image(snapshot,card){
        let palette_height=if card["palette"].is_null()&&card["legend"].is_null(){0.}
            else{palette_panel_height(card,r[2]).min((r[3]-12.).max(0.))};
        draw_image(s,snapshot,card,f,[r[0],r[1],r[2],(r[3]-palette_height).max(1.)],expanded,grant,held,c)?;
        if palette_height>0.{palette(snapshot,card,f,[r[0],r[1]+r[3]-palette_height+8.,r[2],palette_height-8.],&ui,None)?;}
        return Ok(());
    }
    if music::available(v){return music::draw(s,snapshot,card,f,r,grant,held,c);}
    if (medium=="motion"||card["handle"]["type"]=="motion:trajectory-study")&&motion_graph(s,snapshot,card,f,r,grant,held,c)?{return Ok(());}
    if matches!(card["handle"]["type"].as_str(),Some("theme:relation"|"motion:interaction"))&&v["ports"].is_object(){
        // A typed relation owns participants, not an invented spatial graph.
        // Display each actual role and navigate to its exact local object.
        let mut y=r[1];
        for(role,participant)in v["ports"].as_object().into_iter().flatten(){
            grant.charge(1)?;
            if y+40.>r[1]+r[3]{break;}
            let id=participant.as_str().or_else(||participant["object"].as_str());
            if let Some(id)=id{
                let target=object(snapshot,id).ok().map(body);
                let name=target.map(label).filter(|v|!v.is_empty()).unwrap_or(id);
                let caption=format!("{role}: {name}");
                if participant["namespace"].as_str().is_none_or(|ns|ns==snapshot["namespace"].as_str().unwrap_or("")){
                    let mut select=select_action(snapshot,id);select["pane"]=json!("knowledge");
                    ui.button(f,[r[0],y,r[2],34.],&caption,select,false)?;
                }else{ui.text(f,r[0],y+22.,14.,&caption,INK,r[2],Face::Sans)?;}
                y+=42.;
            }
        }
        if y+34.<r[1]+r[3]{
            let mut select=select_action(snapshot,card["id"].as_str().ok_or("E_TYPE: Theme relation")?);
            select["pane"]=json!("knowledge");
            ui.button(f,[r[0],y,r[2],34.],"Inspect relationship and evidence",select,false)?;
        }
        return Ok(());
    }
    let linked_representations=match medium{"theme-system"=>&v["representations"],"style-grammar"=>&v["examples"],_=>&Value::Null};
    if linked_representations.as_array().is_some_and(|rows|!rows.is_empty()){
        let mut y=r[1];
        // Paint a real linked native representation in its own viewport.
        // Missing or unmaterialized media remains a link, never a synthetic
        // spatial diagram, fake outline or invented image.
        let mut previewed=None;
        if r[3]>160.{
            for representation in linked_representations.as_array().into_iter().flatten(){
                grant.charge(1)?;
                let Some(id)=representation.as_str().or_else(||representation["object"].as_str())else{continue;};
                if id==card["id"].as_str().unwrap_or("")||object(snapshot,id).is_err(){continue;}
                let child=card_for(snapshot,id,grant)?;
                if !(is_mesh(snapshot,&child)||is_image(snapshot,&child)){continue;}
                let bytes=value_memory(&[&child])?;let _child=grant.hold(bytes)?;
                let area=[r[0],r[1],r[2],r[3]*0.55];
                draw_content_at(s,snapshot,&child,f,area,expanded,depth+1,grant,held.checked_add(bytes).ok_or("E_LIMIT: linked native representation retention")?,c)?;
                let mut select=select_action(snapshot,id);select["pane"]=json!("representation");
                ui.button(f,[r[0],r[1]+area[3]+3.,r[2],30.],"Inspect representation",select,false)?;
                y=r[1]+area[3]+42.;previewed=Some(id);break;
            }
        }
        for (index,representation) in linked_representations.as_array().into_iter().flatten().enumerate(){
            grant.charge(1)?;
            if y+40.>r[1]+r[3]{break;}
            let Some(id)=representation.as_str().or_else(||representation["object"].as_str())else{continue;};
            if Some(id)==previewed{continue;}
            let caption=object(snapshot,id).ok().map(body).map(label).filter(|name|!name.is_empty()).map(str::to_owned)
                .unwrap_or_else(||format!("Native {} {}",if medium=="style-grammar"{"style evidence"}else{"system representation"},index+1));
            let mut select=select_action(snapshot,id);select["pane"]=json!("representation");
            ui.button(f,[r[0],y,r[2],34.],&caption,select,false)?;y+=42.;
        }
        if y+34.<r[1]+r[3]{
            let mut select=select_action(snapshot,card["id"].as_str().ok_or("E_TYPE: native linked Knowledge object")?);
            select["pane"]=json!("knowledge");
            ui.button(f,[r[0],y,r[2],34.],if medium=="style-grammar"{"Inspect rule and evidence"}else{"Inspect system and dependencies"},select,false)?;
        }
        return Ok(());
    }
    if matches!(medium,"taxonomy"|"relations")||v["nodes"].is_array()||v["nodes"].is_object(){return graph(s,snapshot,card,f,r,&s.view_state,grant,held,c);}
    if v["representation"].as_str().is_some(){
        let id=v["representation"].as_str().ok_or("E_TYPE: representation")?;
        if id==card["id"].as_str().unwrap_or(""){return Err("E_INTEGRITY: self-referential representation".into());}
        let _projection=grant.cap(available(s,held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: referenced representation frame")?)?)?;
        let child=card_for(snapshot,id,grant)?;let retained=held.checked_add(value_memory(&[&child])?).ok_or("E_LIMIT: referenced representation retention")?;
        return draw_content_at(s,snapshot,&child,f,r,expanded,depth+1,grant,retained,c);
    }
    information(s,snapshot,card,f,r,grant,held,c)
}
fn card(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    grant.charge(1)?;if !visible(f,r){return Ok(());}check(c)?;
    let ui=Ui{session:s,grant,held,cancel:c};
    if !matches!(snapshot["profile"].as_str(),Some("K01"|"K02"|"K03"|"K04"|"K05"|"K06")){ui.fill(f,r,CARD)?;}
    let id=card["id"].as_str().ok_or("E_TYPE: native card ID")?;let title=card["title"].as_str().unwrap_or("");
    let mut q=select_action(snapshot,id);
    if card["medium"]=="identity"{q["pane"]=json!("knowledge");}
    ui.interaction(f,r,q,Some(("group",title)))?;
    let temporal=!studies::applicable(card)&&matches!(card["medium"].as_str(),Some("animation"|"animation-study"));
    ui.text(f,r[0]+18.,r[1]+29.,18.,title,INK,r[2]-if temporal{140.}else{36.},Face::Sans)?;
    if temporal{let mut q=action(snapshot,"mediaSelect");q["object"]=json!(id);q["playing"]=json!(s.view_state["media"]!=id||s.view_state["playing"]!=true);
        ui.button(f,[r[0]+r[2]-110.,r[1]+10.,94.,30.],if s.view_state["media"]==id&&s.view_state["playing"]==true{"Pause"}else{"Play"},q,false)?;}
    if card["medium"]=="theme-version"{let version=card["native"]["version"].as_str().or_else(||card["native"]["id"].as_str()).unwrap_or(id);
        let mut q=action(snapshot,"viewVersion");q["version"]=json!(version);ui.button(f,[r[0]+r[2]-130.,r[1]+10.,114.,30.],"Open version",q,false)?;}
    let mut inner=[r[0]+16.,r[1]+48.,r[2]-32.,r[3]-64.];
    if card["medium"]=="identity"{
        // The small identity overview is not the whole signed record.
        // Reserve an always-visible route to the scrollable complete record.
        inner[3]=(inner[3]-44.).max(0.);
        let mut details=select_action(snapshot,id);details["pane"]=json!("knowledge");
        ui.button(f,[inner[0],inner[1]+inner[3]+6.,inner[2],34.],"Read complete identity",details,false)?;
    }
    if let Err(e)=draw_content(s,snapshot,card,f,inner,false,grant,held,c){if c.load(Ordering::Acquire){return Err(e);}ui.error(f,inner,&e.to_string())?;}
    Ok(())
}

// K01's atlas is a media workspace, not a row of derivative administration
// cards. All drawing, picking, palette/legend navigation and correspondence
// still use the same exact native objects and revision-bound actions.
fn atlas_surface(s:&NativeSession,snapshot:&Value,value:&Value,f:&mut Frame,mut r:[f32;4],_tab:&str,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<f32>{
    grant.charge(1)?;check(c)?;
    let ui=Ui{session:s,grant,held,cancel:c};
    let id=value["id"].as_str().ok_or("E_TYPE: Character atlas object")?;
    let title=value["title"].as_str().unwrap_or("");
    let role=value["role"].as_str().unwrap_or("");
    let identity=role=="character.identity";
    let model=role=="character.model";
    let mut q=select_action(snapshot,id);if identity{q["pane"]=json!("knowledge");}
    // Native typography measures the complete wrapped title; extend the
    // scrollable row instead of stealing image or model viewport height.
    let title_height=if model{0.}else{
        (ui.paragraph(f,[r[0]+8.,r[1]+4.,r[2]-16.,f32::MAX],title,17.,INK)?+8.).max(36.)
    };
    if !model{r[3]+=(title_height-36.).max(0.);}
    if !visible(f,r){return Ok(r[3]);}
    ui.interaction(f,r,q.clone(),Some(("group",title)))?;
    let mut media=r;
    if !model{media=[r[0]+8.,r[1]+title_height,r[2]-16.,(r[3]-title_height).max(1.)];}
    if identity{
        ui.interaction(f,[media[0],media[1],media[2],36.],q,Some(("button","Character information")))?;
        ui.text(f,media[0],media[1]+22.,14.,"Character information  ›",ACCENT,media[2],Face::Sans)?;
        media[1]+=42.;media[3]=(media[3]-42.).max(1.);
    }
    // A real model is directly orbitable; original illustrations and paired
    // item geometry retain their own selection and magnification targets.
    // Expanded pairs resolve links by exact pinned child ID.
    if let Err(e)=draw_content(s,snapshot,value,f,media,!model&&!identity,grant,held,c){
        if c.load(Ordering::Acquire){return Err(e);}ui.error(f,media,&e.to_string())?;
    }
    Ok(r[3])
}

fn graph(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],state:&Value,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let value=&card["native"];let raw=&value["nodes"];
    let remaining=available(s,held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: graph viewport memory")?)?;let mut index_bytes=2048u64;
    let _graph_cap=grant.cap(remaining)?;let mut index_scope=None;
    let mut admit=|id:&str|->Result<()>{index_bytes=index_bytes.checked_add((id.len()as u64).checked_mul(2).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: graph identity extent")?).filter(|n|*n<=remaining/2).ok_or("E_RESOURCE_EXHAUSTED: graph index and visible selection memory")?;
        drop(index_scope.take());index_scope=Some(grant.cap(remaining-index_bytes)?);grant.charge(id.len()as u64+1)};
    // The graph indexes source objects by reference; it does not duplicate
    // complete native meshes, taxonomies or evidence into a UI authority.
    let mut nodes=BTreeMap::new();if let Some(m)=raw.as_object(){for(id,v)in m{admit(id)?;nodes.insert(id.clone(),v);}}
    else if let Some(a)=raw.as_array(){for v in a{let id=v["id"].as_str().ok_or("E_TYPE: graph node identity")?;admit(id)?;if nodes.insert(id.into(),v).is_some(){return Err("E_IDENTITY: duplicate graph node".into());}}}
    // A relation workspace can contain authoritative semantic object handles
    // directly, without copying those objects into a visual graph authority.
    let edges=value["edges"].as_array().or_else(||value["relations"].as_array()).or_else(||card["relations"].as_array()).map(Vec::as_slice).unwrap_or(&[]);
    for edge in edges{grant.charge(1)?;
        for key in ["from","to","subject","target"]{if let Some(id)=edge[key].as_str(){if let Ok(record)=object(snapshot,id){if !nodes.contains_key(id){admit(id)?;nodes.insert(id.into(),body(record));}}}}
        for target in edge["ports"].as_object().into_iter().flat_map(|m|m.values()){if let Some(id)=target.as_str().or_else(||target["object"].as_str()){if let Ok(record)=object(snapshot,id){if !nodes.contains_key(id){admit(id)?;nodes.insert(id.into(),body(record));}}}}
    }
    if nodes.is_empty(){return Err("E_INCOMPLETE: graph contains no native nodes".into());}
    // Every node and edge is admitted through the current session grant;
    // large taxonomies are browsed by the visible offset, not a content cap.
    let focus=state["graphFocus"].as_str();let mut display=BTreeSet::new();
    if let Some(focus)=focus{for edge in edges{grant.charge(1)?;
        for(from,to)in[("from","to"),("to","from")]{if edge[from]==focus{if let Some(id)=edge[to].as_str(){if !display.contains(id){admit(id)?;display.insert(id.to_owned());}}}}
    }}
    drop(admit);
    let search_input=state["graphSearch"].as_str().unwrap_or("");
    let search_bytes=(search_input.len()as u64).checked_mul(8).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: graph search retention")?;
    let _search=grant.hold(search_bytes)?;grant.charge(search_input.len()as u64*4+1)?;let search=search_input.to_lowercase();
    for(id,node)in &nodes{
        grant.charge(1)?;
        if !search.is_empty(){let length=label(node).len().checked_add(id.len()).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: graph search label extent")?;
            let _text=grant.hold((length as u64).checked_mul(12).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: graph search workspace")?)?;
            grant.charge((length as u64).checked_mul(8).ok_or("E_LIMIT: graph search work")?)?;
            let mut searchable=String::with_capacity(length.checked_mul(4).ok_or("E_LIMIT: graph normalized label")?);
            for(index,ch)in label(node).chars().chain(std::iter::once(' ')).chain(id.chars()).enumerate(){if index%256==0{check(c)?;}searchable.extend(ch.to_lowercase());}
            if !searchable.contains(&search){continue;}
        }
        if focus.is_none()||focus==Some(id.as_str())||node["parent"]==focus.unwrap_or("")||node["parents"].as_array().is_some_and(|a|a.iter().any(|v|v==focus.unwrap_or(""))){display.insert(id.clone());}
    }
    let retained_index=index_bytes.checked_add(search_bytes).ok_or("E_LIMIT: graph retained index and search")?;
    let ui=Ui{session:s,grant,held:held.checked_add(retained_index).ok_or("E_LIMIT: graph UI retention")?,cancel:c};
    let offset=usize::try_from(state["graphOffset"].as_u64().unwrap_or(0)).unwrap_or(usize::MAX)
        .min(display.len().saturating_sub(1));
    let list_width=if focus.is_some()&&r[2]>=620.{r[2]*0.42}else{r[2]};
    let mut search_request=action(snapshot,"viewMenu");search_request["kind"]=json!("search");search_request["object"]=card["id"].clone();
    ui.button(f,[r[0],r[1],list_width,30.],if search.is_empty(){"Search native knowledge"}else{&search},search_request,false)?;
    let mut y=r[1]+42.;
    if let Some(focus)=focus{let mut q=action(snapshot,"viewGraph");q["focus"]=Value::Null;ui.button(f,[r[0],y,list_width,30.],"All branches",q,false)?;y+=42.;
        if let Some(node)=nodes.get(focus){ui.text(f,r[0],y+16.,15.,label(node),INK,list_width,Face::Sans)?;y+=26.;}}
    let detail_below=focus.is_some()&&r[2]<620.;let list_height=if detail_below{r[3]*0.44}else{r[3]-42.};
    let rows=((list_height-(y-r[1])-38.)/56.).floor().max(1.) as usize;
    grant.charge((rows as u64).checked_mul((nodes.len()+edges.len())as u64).ok_or("E_LIMIT: graph visible relationship work")?)?;
    for id in display.iter().skip(offset).take(rows){let Some(node)=nodes.get(id)else{continue;};let has_children=nodes.values().any(|n|n["parent"]==id.as_str())||edges.iter().any(|e|e["from"]==id.as_str());
        let mut q=action(snapshot,"viewGraph");q["focus"]=json!(id);q["object"]=card["id"].clone();q["node"]=json!(id);
        ui.button(f,[r[0],y,list_width,42.],label(node),q,focus==Some(id.as_str()))?;
        if has_children{ui.text(f,r[0]+list_width-26.,y+27.,16.,"›",ACCENT,18.,Face::Sans)?;}y+=54.;
    }
    let page_y=r[1]+list_height-32.;let half=(list_width-6.)/2.;
    if offset>0{let mut q=action(snapshot,"viewGraph");q["offset"]=json!(offset.saturating_sub(rows));
        ui.button(f,[r[0],page_y,half,30.],"Previous",q,false)?;}
    if offset.saturating_add(rows)<display.len(){let mut q=action(snapshot,"viewGraph");q["offset"]=json!(offset.saturating_add(rows));
        ui.button(f,[r[0]+half+6.,page_y,half,30.],"More",q,false)?;}
    if let Some(id)=focus{if let Some(node)=nodes.get(id){
        let detail=if detail_below{[r[0],r[1]+list_height+18.,r[2],r[3]-list_height-18.]}else{[r[0]+list_width+24.,r[1],r[2]-list_width-24.,r[3]]};
        let _projection=grant.cap(available(s,held.checked_add(retained_index).and_then(|n|n.checked_add(frame_memory(f).ok()?)).ok_or("E_LIMIT: graph selection workspace")?)?)?;
        let mut selected=if object(snapshot,id).is_ok(){card_for(snapshot,id,grant)?}else{
            let size=value_memory(&[node])?.checked_mul(2).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: inline graph projection")?;
            let _copy=grant.hold(size)?;grant.charge(size.div_ceil(32))?;json!({"id":id,"native":node,"title":label(node),"actions":{}})
        };
        let _selected=grant.hold(value_memory(&[&selected])?)?;
        let mut relation_bytes=4096u64;let mut related=Vec::new();
        for edge in edges{grant.charge(1)?;if edge["from"]==id||edge["to"]==id||edge["subject"]==id||edge["target"]==id||edge["ports"].as_object().is_some_and(|p|p.values().any(|v|v==id||v["object"]==id)){
            relation_bytes=relation_bytes.checked_add(value_memory(&[edge])?).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: graph selected relations")?;
            let _copy=grant.hold(relation_bytes)?;related.try_reserve(1)?;related.push(edge.clone());
        }}
        let _relations=grant.hold(relation_bytes)?;selected["native"]["relations"]=Value::Array(related);
        if let Some(representation)=node["representation"].as_str(){
            if representation!=card["id"].as_str().unwrap_or("")&&representation!=id{
                let visual=card_for(snapshot,representation,grant)?;
                if matches!(visual["medium"].as_str(),Some("illustration"|"mesh"|"audio"|"animation")){
                    let mut retained=held.checked_add(value_memory(&[&selected,&visual])?).ok_or("E_LIMIT: graph selection retention")?;
                    retained=retained.checked_add(retained_index).ok_or("E_LIMIT: graph index retention")?;
                    draw_content_at(s,snapshot,&visual,f,[detail[0],detail[1],detail[2],detail[3]*0.55],false,1,grant,retained,c)?;
                    information(s,snapshot,&selected,f,[detail[0],detail[1]+detail[3]*0.60,detail[2],detail[3]*0.40],grant,retained,c)?;
                }else{let retained=held.checked_add(retained_index).and_then(|n|n.checked_add(value_memory(&[&selected,&visual]).ok()?)).ok_or("E_LIMIT: graph context retention")?;information(s,snapshot,&selected,f,detail,grant,retained,c)?;}
            }else{let retained=held.checked_add(retained_index).and_then(|n|n.checked_add(value_memory(&[&selected]).ok()?)).ok_or("E_LIMIT: graph context retention")?;information(s,snapshot,&selected,f,detail,grant,retained,c)?;}
        }else{let retained=held.checked_add(retained_index).and_then(|n|n.checked_add(value_memory(&[&selected]).ok()?)).ok_or("E_LIMIT: graph context retention")?;information(s,snapshot,&selected,f,detail,grant,retained,c)?;}
    }}
    Ok(())
}

// Keep the whole rendered control, hit rectangle and accessible node
// together. At short landscape heights preserve the media viewport.
fn footer_heights(h:f32)->(f32,f32){
    if h>=520. { (56.,48.) } else { (34.,28.) }
}

fn expanded(s:&NativeSession,snapshot:&Value,id:&str,f:&mut Frame,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let _projection=grant.cap(available(s,held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: expanded selection frame")?)?)?;
    let selected=selected_card(snapshot,&json!({"object":id,"feature":s.view_state["selected"]["feature"],"nativePath":s.view_state["selected"]["nativePath"]}),grant)?;let card=&selected["content"];
    let w=f.pixels.width() as f32;let h=f.pixels.height() as f32;let mut back=action(snapshot,"viewSelect");
    back["object"]=s.view_state["pairedParent"].clone();back["pane"]=json!("representation");
    let (footer,action_h)=footer_heights(h);
    let controls_y=h-footer-action_h;
    let atlas=snapshot["profile"]=="K01"&&s.view_state["atlasTab"].is_string();
    let quiet=matches!(snapshot["profile"].as_str(),Some("K01"|"K02"|"K03"|"K04"|"K05"|"K06"));
    let side=if w>=900.{300.}else{0.};
    let margin=if quiet{8.}else{24.};let top=if atlas{140.}else{150.};
    let content=[margin,top,w-margin*2.-side-if side>0.{20.}else{0.},(controls_y-top).max(1.)];
    if !quiet{grant.charge(pixel_extent(f,content,content)?.checked_mul(8).ok_or("E_LIMIT: expanded content fill")?)?;f.rect(content,CARD);}
    let inner=if quiet{content}else{[content[0]+12.,content[1]+12.,content[2]-24.,content[3]-24.]};
    let context={
        let selection_bytes=value_memory(&[&selected])?;let selected_native=s.view_state["selected"]["feature"].as_str().and_then(|id|object(snapshot,id).ok()).map(body).unwrap_or(&Value::Null);
        let needed=value_memory(&[card,&selected["context"],&selected["featureRecord"],&selected["featureRelations"],&selected["correspondence"],selected_native])?.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: expanded native context")?;
        let _cap=grant.cap(available(s,held.checked_add(selection_bytes).and_then(|n|n.checked_add(frame_memory(f).ok()?)).ok_or("E_LIMIT: expanded view retention")?)?)?;let _copy=grant.hold(needed)?;grant.charge(needed.div_ceil(16)+1)?;
        let mut context=card.clone();context["native"]=selected["context"].clone();
        if !selected["featureRecord"].is_null(){context["native"]=selected["featureRecord"]["native"].clone();context["id"]=selected["featureRecord"]["id"].clone();}
        if let Some(feature)=s.view_state["selected"]["feature"].as_str(){if let Ok(record)=object(snapshot,feature){context["native"]=body(record).clone();context["id"]=json!(feature);}}
        context["featureRelations"]=selected["featureRelations"].clone();context["correspondence"]=selected["correspondence"].clone();context
    };
    let knowledge=s.view_state["detailPane"]=="knowledge";
    let retained=held.checked_add(value_memory(&[&selected,&context])?).ok_or("E_LIMIT: expanded native selection retention")?;
    let ui=Ui{session:s,grant,held:retained,cancel:c};
    if atlas{
        ui.interaction(f,[8.,96.,48.,40.],back,Some(("button","Back")))?;
        ui.text(f,20.,122.,20.,"‹",INK,36.,Face::Sans)?;
        ui.text(f,56.,122.,18.,card["title"].as_str().unwrap_or(""),INK,w-64.,Face::Sans)?;
    }else{ui.button(f,[24.,98.,84.,48.],"Back",back,false)?;ui.text(f,124.,129.,20.,card["title"].as_str().unwrap_or(""),INK,w-148.,Face::Sans)?;}
    let result=if knowledge{information(s,snapshot,&context,f,inner,grant,retained,c)}else{draw_content(s,snapshot,card,f,inner,true,grant,retained,c)};
    if let Err(e)=result{if c.load(Ordering::Acquire){return Err(e);}ui.error(f,inner,&e.to_string())?;}
    let has_text=crate::operative::text::available(&card["native"]);
    let has_view=has_text||(!studies::applicable(card)&&(identification::applicable(&card["native"])||is_mesh(snapshot,card)||is_image(snapshot,card)||matches!(card["medium"].as_str(),Some("audio"|"audio-study"|"independent-asset"))));
    let narrow=w<340.;let menu_width=if narrow{(w-58.)*0.5}else{112.};
    if has_view{let mut menu=action(snapshot,if has_text{"nativeText"}else{"viewMenu"});menu["object"]=json!(id);
        if has_text{menu["operation"]=json!("read");menu["open"]=json!(true);}
        ui.button(f,[24.,controls_y,menu_width,action_h],if has_text{if narrow{"Read"}else{"Read and select"}}else if narrow{"View"}else{"View options"},menu,false)?;}
    let mut details=select_action(snapshot,id);details["feature"]=s.view_state["selected"]["feature"].clone();details["nativePath"]=s.view_state["selected"]["nativePath"].clone();details["pane"]=json!(if knowledge{"representation"}else{"knowledge"});
    let details_x=if has_view{34.+menu_width}else{24.};ui.button(f,[details_x,controls_y,(w-details_x-24.).min(150.),action_h],if narrow{if knowledge{"Content"}else{"Details"}}else if knowledge{"Representation"}else{"Knowledge"},details,knowledge)?;
    if side>0.{
        let side_rect=[w-24.-side,150.,side,content[3]];ui.fill(f,side_rect,CARD)?;
        ui.text(f,side_rect[0]+18.,side_rect[1]+30.,18.,"Selection",INK,side-36.,Face::Sans)?;
        information(s,snapshot,&context,f,[side_rect[0]+18.,side_rect[1]+52.,side-36.,side_rect[3]*0.60],grant,retained,c)?;
        let mut y=side_rect[1]+side_rect[3]*0.67;
        for related in selected["related"].as_array().into_iter().flatten().take(8){
            let Some(id)=related["id"].as_str()else{continue;};if y+34.>side_rect[1]+side_rect[3]{break;}
            ui.button(f,[side_rect[0]+18.,y,side-36.,30.],label(&related["native"]),select_action(snapshot,id),false)?;y+=38.;
        }
    }
    Ok(())
}

pub fn render(s:&NativeSession,w:u32,h:u32,c:&AtomicBool)->Result<Frame>{
    if w<260||h<200{return Err("E_LIMIT: native interface viewport".into());}
    let scale=s.view_state["textScale"].as_u64().unwrap_or(100)as f64/100.;
    if !scale.is_finite()||!(0.75..=2.).contains(&scale){return Err("E_RANGE: native interface scale".into());}
    if (scale-1.).abs()<f64::EPSILON{return render_layout(s,w,h,c).map(|(frame,_)|frame);}
    let logical=[(f64::from(w)/scale).ceil()as u32,(f64::from(h)/scale).ceil()as u32];
    let(mut source,used_work)=render_layout(s,logical[0],logical[1],c)?;
    let source_bytes=frame_memory(&source)?;
    let output_bytes=u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(65536))
        .and_then(|n|n.checked_add((source.hits.len()as u64).checked_mul(std::mem::size_of::<Hit>()as u64+4096)?))
        .and_then(|n|n.checked_add((source.semantics.len()as u64).checked_mul(std::mem::size_of::<crate::scene::AccessibleNode>()as u64)?)).ok_or("E_LIMIT: scaled viewport memory")?;
    if output_bytes>available(s,source_bytes)?{return Err("E_RESOURCE_EXHAUSTED: simultaneous source and scaled viewport memory".into());}
    let grant=media::Grant::new(s,available(s,source_bytes)?,s.host_limits.work.saturating_sub(used_work),c)?;
    grant.charge(u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: scaled frame initialization work")?)?;
    let mut result=frame(w,h)?;result.hits.try_reserve_exact(source.hits.len())?;result.semantics.try_reserve_exact(source.semantics.len())?;
    Ui{session:s,grant:&grant,held:source_bytes,cancel:c}.blit(&mut result,source.pixels.data(),logical[0],logical[1],[0.,0.,w as f32,h as f32],[0.,0.,w as f32,h as f32])?;
    let factor=[w as f32/logical[0]as f32,h as f32/logical[1]as f32];
    for mut hit in source.hits.drain(..){grant.charge(128)?;hit.rect=[hit.rect[0]*factor[0],hit.rect[1]*factor[1],hit.rect[2]*factor[0],hit.rect[3]*factor[1]];hit.action["inputScale"]=json!(factor);result.hits.push(hit);}
    for mut node in source.semantics.drain(..){grant.charge(16)?;node.rect=[node.rect[0]*factor[0],node.rect[1]*factor[1],node.rect[2]*factor[0],node.rect[3]*factor[1]];result.semantics.push(node);}
    result.diagnostic=source.diagnostic;Ok(result)
}
fn render_layout(s:&NativeSession,w:u32,h:u32,c:&AtomicBool)->Result<(Frame,u64)>{
    let grant=media::Grant::new(s,s.available_memory()?,s.host_limits.work,c)?;
    let _metadata=grant.hold(196608)?;let profile=s.source.reader.manifest().manifest.profile.ok_or("E_PROFILE: native derivative")?.to_string();
    let definition=crate::derivatives::profile(&profile)?;
    let sections=definition["sections"].as_array().ok_or("E_PROFILE: fixed sections")?;
    if sections.is_empty(){return Err("E_MACHINE_ONLY: Identification Taxonomy exposes native queries and operations".into());}
    let section=if let Some(id)=s.view_state["section"].as_str(){sections.iter().find(|value|value["id"]==id).ok_or("E_SCOPE: derivative section")?}
        else{sections.get(usize::try_from(s.view_state["section"].as_u64().unwrap_or(0))?).ok_or("E_SCOPE: derivative section")?};
    let mut scope=json!({"method":"derivativeDescribe","section":section["id"]});
    if let Some(id)=selected(s){scope["object"]=json!(id);scope["feature"]=s.view_state["selected"]["feature"].clone();scope["nativePath"]=s.view_state["selected"]["nativePath"].clone();}
    let snapshot=view_snapshot(s,&scope,&grant)?;let _snapshot=grant.hold(value_memory(&[&snapshot])?)?;
    let descriptor=describe(&snapshot,&if selected(s).is_some(){json!({"headerOnly":true})}else{json!({"section":section["id"]})},&grant)?;
    let _descriptor=grant.hold(value_memory(&[&descriptor])?)?;
    if descriptor["humanFacing"]==false{return Err("E_MACHINE_ONLY: Identification Taxonomy exposes native queries and operations".into());}
    let matched=if section["id"]=="evolution"&&selected(s).is_none(){
        grant.with_budget(|budget|s.matched_evolution_study(budget))?
    }else{None};
    let review_bytes=matched.as_ref().map(|view|value_memory(&[view])).transpose()?.unwrap_or(0);
    let _review=grant.hold(review_bytes)?;
    let held=value_memory(&[&snapshot,&descriptor])?.checked_add(196608).and_then(|n|n.checked_add(review_bytes))
        .ok_or("E_LIMIT: retained layout metadata")?;
    let ui=Ui{session:s,grant:&grant,held,cancel:c};
    if u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(65536)).is_none_or(|n|n>available(s,held).unwrap_or(0)){return Err("E_RESOURCE_EXHAUSTED: native layout framebuffer".into());}
    grant.charge(u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: native layout initialization work")?)?;
    let mut f=frame(w,h)?;let width=w as f32;let height=h as f32;
    let sections=descriptor["sections"].as_array().ok_or("E_PROFILE: fixed sections")?;
    let current=if let Some(id)=s.view_state["section"].as_str(){sections.iter().position(|v|v["id"]==id).ok_or("E_SCOPE: derivative section")?}else{s.view_state["section"].as_u64().unwrap_or(0) as usize};
    let section=sections.get(current).ok_or("E_SCOPE: derivative section")?;
    let title=descriptor["title"].as_str().unwrap_or("Asterion");
    let scroll=s.view_state["scroll"].as_f64().unwrap_or(0.).max(0.) as f32;
    let (footer,_)=footer_heights(height);
    let atlas=descriptor["profile"]=="K01"&&s.view_state["atlasTab"].is_string();
    let mut pan=action(&snapshot,"viewPan");pan["offset"]=json!(scroll);ui.interaction(&mut f,[0.,94.,width,(height-footer-96.).max(0.)],pan,None)?;
    if let Some(id)=selected(s){expanded(s,&snapshot,id,&mut f,&grant,held,c)?;}
    else{
        let cards=section["cards"].as_array().ok_or("E_PROFILE: native cards")?;let mut y=112.-scroll;let gap=20.;let available=width-48.;
        if descriptor["profile"]=="K01"&&s.view_state["atlasTab"].is_string(){
            let tab=atlas_tab(s.view_state["atlasTab"].as_str().unwrap_or("identity"));
            let clinical=s.view_state["atlasIllustration"]=="clinical";
            y=98.-scroll;
            if tab=="illustrations"{
                let cell=(width-32.)/2.;
                for(index,(variant,label))in [("canonical","Canonical"),("clinical","Clinical")].into_iter().enumerate(){
                    let rect=[16.+index as f32*cell,y,cell,32.];
                    let mut q=action(&snapshot,"viewSection");q["section"]=json!("atlas");q["atlasTab"]=json!("illustrations");q["atlasIllustration"]=json!(variant);
                    ui.button(&mut f,rect,label,q,(variant=="clinical")==clinical)?;
                }
                y+=42.;
            }
            let mut shown=0usize;
            // Rendering order comes from the signed role, not the incidental
            // object order in the stored manifest.
            let groups:Vec<&str>=if tab=="identity"{vec!["character.model","character.identity"]}else{
                vec!["character.canonical","character.clinical","character.details","character.clothing","character.weapons","character.equipment"]};
            for role in groups{
                if !atlas_role(tab,role)||tab=="illustrations"&&(role=="character.clinical")!=clinical{continue;}
                for value in cards.iter().filter(|v|v["role"]==role){
                    grant.charge(1)?;
                    let row=if role=="character.model"{((height-footer-98.)*0.63).max(140.)}
                            else if role=="character.identity"{(height-footer-98.).max(300.)}
                            else{(height-footer-155.).max(200.)};
                    let actual=atlas_surface(s,&snapshot,value,&mut f,[8.,y,width-16.,row],tab,&grant,held,c)?;
                    y+=actual+12.;shown+=1;
                }
            }
            if tab=="illustrations"&&clinical&&section["privateClinicalPanel"].is_object(){
                let row=if available>=660.{540.}else{1052.};
                let rect=[24.,y,available,row];
                if visible(&f,rect){clinical_pair(s,&snapshot,&section["privateClinicalPanel"],&mut f,rect,&grant,held,c)?;}
                y+=row+gap;shown+=1;
            }
            if shown==0{
                ui.text(&mut f,24.,y+24.,16.,"No retained representation is available.",MUTED,available,Face::Sans)?;
                y+=50.;
            }
        }else if descriptor["profile"]=="K01"{
            let model=cards.iter().find(|c|c["role"]=="character.model");let identity=cards.iter().find(|c|c["role"]=="character.identity");
            if width>=700.{let left=available*0.60;let row=480.;
                if let Some(card_value)=model{card(s,&snapshot,card_value,&mut f,[24.,y,left-gap*0.5,row],&grant,held,c)?;}
                if let Some(card_value)=identity{card(s,&snapshot,card_value,&mut f,[24.+left+gap*0.5,y,available-left-gap*0.5,row],&grant,held,c)?;}y+=row+gap;
            }else{for card_value in [model,identity].into_iter().flatten(){let row=if card_value["medium"]=="identity"{440.}else{420.};card(s,&snapshot,card_value,&mut f,[24.,y,available,row],&grant,held,c)?;y+=row+gap;}}
            // A reviewed ordinary pair still has exactly one clinical
            // singleton. Move only its reciprocal detail alongside it.
            grant.charge((cards.len()as u64).checked_mul(2).ok_or("E_LIMIT: clinical companion lookup")?)?;
            let peer=cards.iter().find(|v|v["role"]=="character.clinical"&&v["native"]["clinicalPerspective"]=="fit")
                .and_then(|fit|cards.iter().find(|v|v["role"]=="character.details"&&v["native"]["clinicalPerspective"]=="heldout"&&
                    v["id"]==fit["native"]["clinicalPeer"]&&v["native"]["clinicalPeer"]==fit["id"]))
                .and_then(|v|v["id"].as_str());
            let groups:&[[&str;2]]=if peer.is_some(){
                &[["character.canonical",""],["","character.clinical"],["character.details",""],["character.clothing","character.weapons"],["character.equipment",""]]
            }else{
                &[["character.canonical","character.clinical"],["character.details",""],["character.clothing","character.weapons"],["character.equipment",""]]
            };
            for roles in groups{
                grant.charge((cards.len()as u64).checked_mul(4).ok_or("E_LIMIT: character card layout work")?)?;
                let grouped=|value:&&Value|if peer.is_some()&&value["id"].as_str()==peer{
                    roles[1]=="character.clinical"
                }else{roles.iter().any(|role|!role.is_empty()&&value["role"]==*role)};
                let count=cards.iter().filter(grouped).count();
                let columns=if width>=700.{2}else{1};let cw=(available-gap*(columns-1) as f32)/columns as f32;
                for (i,card_value) in cards.iter().filter(grouped).enumerate(){card(s,&snapshot,card_value,&mut f,[24.+(i%columns) as f32*(cw+gap),y+(i/columns) as f32*540.,cw,520.],&grant,held,c)?;}
                y+=count.div_ceil(columns) as f32*540.;
                if roles[1]=="character.clinical"&&section["privateClinicalPanel"].is_object(){
                    let row=if available>=660.{540.}else{1052.};
                    let rect=[24.,y,available,row];
                    if visible(&f,rect){
                        clinical_pair(s,&snapshot,&section["privateClinicalPanel"],&mut f,rect,&grant,held,c)?;
                    }
                    y+=row+gap;
                }
            }
        }else{
            if let Some(view)=matched.as_ref(){
                let _labels=grant.hold(review_bytes.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: Evolution labels")?)?;
                let before=view["baseline"].as_str().ok_or("E_INTEGRITY: matched baseline")?;
                let after=view["candidate"].as_str().ok_or("E_INTEGRITY: matched candidate")?;
                let disposition=match view["disposition"].as_str(){
                    Some("eligible")=>"Eligible under the frozen policy",
                    Some("deferred_for_insufficient_independent_evidence")=>"Insufficient independent evidence",
                    _=>"Failed or unverified requirement",
                };
                let message=format!("Independent review: {:.12} to {:.12}. Coverage {}. {}. {} Lower paired loss is better. Examples below are separate development evidence.",
                    before,after,view["coverage"],disposition,if view["initialExperiment"]==true{"Initial comparison only; promotion prohibited."}else{"No promotion implied."});
                y+=ui.paragraph(&mut f,[24.,y,available,height.max(560.)],&message,15.,INK)?;
                for row in view["metrics"].as_array().ok_or("E_INTEGRITY: matched measures")?{
                    grant.charge(1)?;
                    let label=format!("{} / {}: {} (change {}, upper bound {}, {} groups). Metric bound {}.",
                        row["metric"].as_str().unwrap_or(""),row["stratum"].as_str().unwrap_or(""),row["direction"].as_str().unwrap_or(""),
                        row["pairedMean"],row["upperBound"],row["groups"],if row["pass"]==true{"met"}else{"not met"});
                    y+=ui.paragraph(&mut f,[24.,y,available,height.max(560.)],&label,14.,INK)?;
                }
                y+=gap;
            }
            if descriptor["profile"]=="E09"&&section["id"]=="laboratory"&&s.research_view_capability()["available"]==true{
                let _scope=grant.hold(8192)?;
                let mut research=action(&snapshot,"nativeResearchSurface");research["revision"]=snapshot["revision"].clone();
                ui.button(&mut f,[24.,y,available,44.],"Research series and review characters",research,false)?;
                y+=64.;
            }
            // Section order and role multiplicity come from the validated
            // profile. Large complete works lead; specific systems and studies
            // expand into their native workspace rather than an inspector grid.
            for card_value in cards{
                let medium=card_value["medium"].as_str().unwrap_or("");let row=match medium{
                    "illustration"|"animation"|"animation-study"|"mesh"|"result"=>520.,"audio"|"audio-study"=>240.,
                    "taxonomy"=>620.,"relations"|"theme-system"=>420.,"production"=>380.,_=>340.};
                card(s,&snapshot,card_value,&mut f,[24.,y,available,row],&grant,held,c)?;y+=row+gap;
            }
        }
        let missing=descriptor["missing"].as_array().ok_or("E_PROFILE: missing role projection")?;
        if !missing.is_empty(){let length=missing.iter().filter_map(|v|v["role"].as_str()).try_fold(32usize,|sum,value|sum.checked_add(value.len()).and_then(|n|n.checked_add(2)).ok_or("E_LIMIT: native missing-content message"))?;
            let _message=ui.scopes(&f,(length as u64).checked_mul(2).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: native message allocation")?)?;
            let mut message=String::with_capacity(length);message.push_str("Incomplete native content: ");for(index,role)in missing.iter().filter_map(|v|v["role"].as_str()).enumerate(){if index!=0{message.push_str(", ");}message.push_str(role);}
            // Keep missing-role diagnostics available to the host without exposing internal role names in the ordinary character atlas.
            if !atlas&&y<height-40.{ui.error(&mut f,[24.,y,available,100.],&message)?;}f.diagnostic=Some(message);}
        if let Some(hit)=f.hits.iter_mut().find(|h|h.action["method"]=="viewPan"){hit.action["max"]=json!((y+scroll-height+72.).max(0.));}
    }
    // Persistent header is painted last and owns its input extent.
    ui.fill(&mut f,[0.,0.,width,94.],BG)?;ui.fill(&mut f,[24.,93.,width-48.,1.],LINE)?;
    ui.interaction(&mut f,[0.,0.,width,94.],json!({"method":"viewState"}),None)?;
    ui.text(&mut f,24.,30.,22.,title,INK,width-48.,Face::Sans)?;let mut x=24.;
    let mut navigation_width=0.;for section in sections{navigation_width+=(ui.measured(&f,section["title"].as_str().unwrap_or(""),14.,Face::Sans)?+26.).max(80.)+8.;}
    if atlas{
        let widths=ATLAS_TABS.iter().map(|(_,label)|ui.measured(&f,label,13.,Face::Sans).map(|w|w+20.)).collect::<Result<Vec<_>>>()?;
        let total:f32=widths.iter().sum();let extent=(total-width+16.).max(0.);
        let offset=s.view_state["atlasMenuScroll"].as_f64().unwrap_or(0.).clamp(0.,f64::from(extent)) as f32;
        let mut swipe=action(&snapshot,"viewAtlasPan");swipe["offset"]=json!(offset);swipe["max"]=json!(extent);
        ui.interaction(&mut f,[0.,40.,width,54.],swipe,None)?;
        let mut left=8.-offset;
        for ((id,label),cell) in ATLAS_TABS.iter().zip(widths){
            let clipped_left=left.max(0.);let right=(left+cell).min(width);let visible_width=(right-clipped_left).max(0.);
            if visible_width>0.{
                let mut request=action(&snapshot,"viewSection");request["section"]=json!("atlas");request["atlasTab"]=json!(id);
                request["atlasMenuScroll"]=json!(reveal_section(left,cell,width,offset,extent));
                request["atlasMenuExtent"]=json!(extent);
                ui.interaction(&mut f,[clipped_left,40.,visible_width,54.],request,Some(("button",*label)))?;
                let active=s.view_state["atlasTab"]==*id;
                if left>=0.{ui.text(&mut f,left+10.,70.,13.,label,if active{INK}else{MUTED},(right-left-10.).max(0.),Face::Sans)?;}
                if active{ui.fill(&mut f,[clipped_left+4.,88.,(visible_width-8.).max(1.),1.],ACCENT)?;}
            }
            left+=cell;
        }
    }else if navigation_width>width-48.&&matches!(descriptor["profile"].as_str(),Some("K02"|"K03"|"K04"|"K05"|"K06")){
        let labels=sections.iter().map(|section|ui.measured(&f,section["title"].as_str().unwrap_or(""),13.,Face::Sans).map(|w|w+16.)).collect::<Result<Vec<_>>>()?;
        let total:f32=labels.iter().sum();let extent=(total-width+16.).max(0.);
        let offset=s.view_state["atlasMenuScroll"].as_f64().unwrap_or(0.).clamp(0.,f64::from(extent)) as f32;
        let mut swipe=action(&snapshot,"viewAtlasPan");swipe["offset"]=json!(offset);swipe["max"]=json!(extent);
        ui.interaction(&mut f,[0.,40.,width,54.],swipe,None)?;
        let mut left=8.-offset;
        for ((i,section),cell)in sections.iter().enumerate().zip(labels){
            let clipped=left.max(0.);let right=(left+cell).min(width);let visible_width=(right-clipped).max(0.);
            let label=section["title"].as_str().unwrap_or("");
            if visible_width>0.{
                let mut q=action(&snapshot,"viewSection");q["section"]=section["id"].clone();
                q["atlasMenuScroll"]=json!(reveal_section(left,cell,width,offset,extent));
                q["atlasMenuExtent"]=json!(extent);
                ui.interaction(&mut f,[clipped,40.,visible_width,54.],q,Some(("button",label)))?;
                if left>=0.{ui.text(&mut f,left+8.,70.,13.,label,if i==current{INK}else{MUTED},(right-left-8.).max(0.),Face::Sans)?;}
                if i==current{ui.fill(&mut f,[clipped+4.,88.,(visible_width-8.).max(1.),1.],ACCENT)?;}
            }
            left+=cell;
        }
    }else if navigation_width>width-48.{let mut q=action(&snapshot,"viewMenu");q["kind"]=json!("sections");ui.button(&mut f,[24.,40.,width-48.,48.],section["title"].as_str().unwrap_or("Sections"),q,true)?;}
    else{for (i,section) in sections.iter().enumerate(){let label=section["title"].as_str().unwrap_or("");let bw=(ui.measured(&f,label,14.,Face::Sans)?+26.).max(80.);
        let mut q=action(&snapshot,"viewSection");q["section"]=section["id"].clone();ui.button(&mut f,[x,40.,bw,48.],label,q,i==current)?;x+=bw+8.;}}
    ui.fill(&mut f,[0.,height-footer,width,footer],BG)?;ui.interaction(&mut f,[0.,height-footer,width,footer],json!({"method":"viewState"}),None)?;
    let mut q=action(&snapshot,"conversationPrompt");q["selection"]=s.view_state["selected"].clone();q["version"]=s.view_state["version"].clone();
    ui.button(&mut f,[24.,height-footer+4.,(width-48.).min(280.),footer-8.],"Ask about or change this file",q,false)?;
    Ok((f,grant.work_used()))
}

/// Object-specific raster used by the same browser/native host frame endpoint.
pub fn render_object(s:&NativeSession,q:&Value,w:u32,h:u32,c:&AtomicBool)->Result<Frame>{
    guard(s,q)?;let caller=crate::operative::Budget::new(request_limits(s,q)?,c);
    let grant=media::Grant::from_caller(s,&caller,available(s,value_memory(&[q])?)?)?;
    let snapshot=view_snapshot(s,q,&grant)?;let _snapshot=grant.hold(value_memory(&[&snapshot])?)?;
    let id=q["object"].as_str().ok_or("E_TYPE: frame object")?;
    let card=card_for(&snapshot,id,&grant)?;let _card=grant.hold(value_memory(&[&card])?)?;let held=value_memory(&[&snapshot,&card,q])?;
    if u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(65536)).is_none_or(|n|n>available(s,held).unwrap_or(0)){return Err("E_RESOURCE_EXHAUSTED: native object framebuffer".into());}
    grant.charge(u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: native object initialization work")?)?;
    let mut f=frame(w,h)?;let r=[0.,0.,w as f32,h as f32];
    if is_mesh(&snapshot,&card){
        let live=held.checked_add(frame_memory(&f)?).ok_or("E_LIMIT: object framebuffer retention")?;
        let(key,asset,budget)=asset(s,&snapshot,id,&grant,live,c)?;let view=view(s,q)?;
        let rendered=mesh_frame(s,&grant,live,&key,&asset,w,h,&view,budget,c)?;
        Ui{session:s,grant:&grant,held,cancel:c}.blit(&mut f,rendered.rgba(),w,h,r,r)?;
    }else{draw_content(s,&snapshot,&card,&mut f,r,true,&grant,held,c)?;}
    Ok(f)
}

fn image_bindings(snapshot:&Value,id:&str,native:&Value,grant:&media::Grant<'_>)->Result<Vec<Value>>{
    let mut values=Vec::new();
    let mut retained=0u64;
    let mut append=|parts:&[&Value],make:&dyn Fn()->Value|->Result<()>{
        if values.len()>=65536{return Err("E_RESOURCE_EXHAUSTED: native image correspondence count".into());}
        let record=value_memory(parts)?.checked_mul(2).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: image binding projection")?;
        let replacement=if values.len()==values.capacity(){Some(values.capacity().max(4).checked_mul(2).ok_or("E_LIMIT: image binding array capacity")?)}else{None};
        let array=(values.capacity()as u64).checked_add(replacement.unwrap_or(0)as u64).and_then(|n|n.checked_mul(std::mem::size_of::<Value>()as u64)).ok_or("E_LIMIT: image binding array memory")?;
        let _memory=grant.hold(retained.checked_add(record).and_then(|n|n.checked_add(array)).ok_or("E_LIMIT: image binding live projection")?)?;grant.charge(record.div_ceil(16)+1)?;
        if let Some(capacity)=replacement{values.try_reserve_exact(capacity-values.len())?;}
        let value=make();retained=retained.checked_add(value_memory(&[&value])?).ok_or("E_LIMIT: image binding retained projection")?;values.push(value);Ok(())
    };
    for v in native["semanticBindings"].as_array().into_iter().flatten(){
        let feature=v["target"].as_str().or_else(||v["feature"].as_str()).ok_or("E_TYPE: image semantic binding")?;
        append(&[v],&||json!({"feature":feature,"locator":v["locator"],"scope":v["scope"],"evidence":v["evidence"]}))?;
    }
    for edge in snapshot["data"]["character"]["correspondences"].as_array().into_iter().flatten(){grant.charge(1)?;if edge["representation"]==id{append(&[edge],&||edge.clone())?;}}
    for region in native["regions"].as_array().into_iter().flatten(){if let Some(feature)=region["feature"].as_str(){
        append(&[region],&||json!({"feature":feature,"locator":{"kind":"polygon","points":region.get("points").or_else(||region.get("polygon")),"coordinateSpace":"pixels"},"scope":region["scope"],"evidence":region["evidence"]}))?;
    }}
    drop(append);Ok(values)
}
fn real_array<const N:usize>(value:&Value)->Result<[f64;N]>{let row=value.as_array().filter(|row|row.len()==N).ok_or("E_TYPE: exact native coordinate extent")?;
    let mut result=[0.;N];for(index,value)in row.iter().enumerate(){result[index]=value.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite native coordinate")?;}Ok(result)}

fn media_animation_index(state:&Value,id:&str,requested:Option<u64>)->u64{
    // A clip index belongs to this playable object, not the next mesh selected.
    requested.or_else(||if state["media"]==id{state["animation"].as_u64()}else{None}).unwrap_or(0)
}
fn bind_media_clock(state:&mut Value,id:&str,info:&Value,seek:Option<u64>)->Result<()>{
    let changed=state["media"]!=id||state["animation"]!=info["animation"]||
        state["animationStart"]!=info["startSeconds"]||!state["mediaRange"].is_null()||state["animationStudyPair"].is_object();
    if let Some(time)=seek.or_else(||changed.then_some(0)){
        let next=state["mediaGeneration"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: media generation")?;
        state["tick"]=json!(time/50);state["timeMs"]=json!(time);state["mediaGeneration"]=json!(next);
    }
    state["media"]=json!(id);state["mediaDurationMs"]=info["durationMs"].clone();state["mediaRange"]=Value::Null;state["animationStudyPair"]=Value::Null;
    state["animation"]=info["animation"].clone();state["animationStart"]=info["startSeconds"].clone();
    Ok(())
}
fn media_info(s:&NativeSession,snapshot:&Value,id:&str,animation:Option<u64>,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<Value>{
    let card=card_for(snapshot,id,grant)?;let card_bytes=value_memory(&[&card])?;let _card=grant.hold(card_bytes)?;
    let held=held.checked_add(card_bytes).ok_or("E_LIMIT: media card retention")?;
    if is_mesh(snapshot,&card){
        let(_,asset,_)=asset(s,snapshot,id,grant,held,c)?;let index=usize::try_from(media_animation_index(&s.view_state,id,animation))?;
        let clips=asset.describe()["animation"]["clips"].as_array().ok_or("E_UNAVAILABLE: native animated mesh clips")?;
        let clip=clips.get(index).ok_or("E_RANGE: native animation clip")?;
        let seconds=clip["end"].as_f64().ok_or("E_TYPE: animation end")?-clip["start"].as_f64().ok_or("E_TYPE: animation start")?;
        if !seconds.is_finite()||seconds<=0.{return Err("E_RANGE: native animation duration".into());}
        let bytes=crate::native_program::value_bytes(&asset.describe()["animation"]["clips"],grant.memory(),0)?.checked_add(8192).ok_or("E_LIMIT: media clip projection")?;
        let _memory=grant.cap(available(s,held)?)?;let _copy=grant.hold(bytes)?;grant.charge(bytes.div_ceil(32))?;
        return Ok(json!({"object":id,"revision":snapshot["revision"],"playable":true,"medium":"animation","animation":index,"startSeconds":clip["start"],
            "durationMs":(seconds*1000.).ceil()as u64,"clips":clips}));
    }
    media::info_granted(grant,snapshot,id,c)
}
fn view_menu(s:&NativeSession,snapshot:&Value,q:&Value,grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<Value>{
    let kind=q["kind"].as_str().unwrap_or("representation");
    if kind=="sections"{let _metadata=grant.hold(196608)?;let profile=snapshot["profile"].as_str().ok_or("E_PROFILE: native derivative")?;let descriptor=crate::derivatives::profile(profile)?;
        grant.charge(4096)?;let options=descriptor["sections"].as_array().ok_or("E_PROFILE: sections")?.iter().map(|section|{let mut request=action(snapshot,"viewSection");request["section"]=section["id"].clone();json!({"label":section["title"],"request":request})}).collect::<Vec<_>>();
        return Ok(json!({"nativeMenu":{"title":"Sections","revision":snapshot["revision"],"options":options}}));}
    let id=q["object"].as_str().or_else(||selected(s)).ok_or("E_TYPE: menu object")?;
    let card=card_for(snapshot,id,grant)?;let card_bytes=value_memory(&[&card])?;let _card=grant.hold(card_bytes)?;
    let held=held.checked_add(card_bytes).ok_or("E_LIMIT: native menu card retention")?;
    if identification::applicable(&card["native"])&&(kind=="identification"||kind=="representation"){
        return identification::menu(s,snapshot,q,&card,grant,c);
    }
    if kind=="search"{
        return Ok(json!({"nativeSearchPrompt":{"title":"Find native knowledge","revision":snapshot["revision"],"object":id,
            "value":s.view_state["graphSearch"],"selection":s.view_state["selected"]}}));
    }
    // The complete actual options are retained; large authored clip lists
    // either fit the caller's grant or fail explicitly before cloning them.
    let mut options=Vec::new();let mut retained_options=8192u64;let menu_memory=grant.memory();let mut options_scope=None;
    let mut push=|caption:&str,request:Value|->Result<()>{
        let size=value_memory(&[&request])?.checked_mul(2).and_then(|n|n.checked_add(caption.len()as u64*2+4096)).ok_or("E_LIMIT: native menu entry")?;
        retained_options=retained_options.checked_add(size).ok_or("E_LIMIT: native menu retention")?;
        let _cap=grant.cap(available(s,held)?)?;let _allocation=grant.hold(size)?;grant.charge(size.div_ceil(32))?;
        options.try_reserve(1)?;let mut item=serde_json::Map::new();item.insert("label".into(),Value::String(caption.into()));item.insert("request".into(),request);options.push(Value::Object(item));
        drop(_allocation);drop(_cap);drop(options_scope.take());options_scope=Some(grant.cap(menu_memory.checked_sub(retained_options).ok_or("E_RESOURCE_EXHAUSTED: retained menu options")?)?);Ok(())
    };
    if is_mesh(snapshot,&card){
        let(_,asset,_)=asset(s,snapshot,id,grant,held,c)?;
        let picked=&s.view_state["selected"];
        if let Some(control)=card["native"]["glbSurfaceFinishControl"].as_str().filter(|_|picked["object"]==id&&
            picked["namespace"]==snapshot["namespace"]&&picked["revision"]==snapshot["revision"]&&
            picked["node"].is_u64()&&picked["primitive"].is_u64()){
            let mut request=action(snapshot,"viewOperation");request["object"]=json!(control);request["action"]=json!("produce");
            push("Adjust picked surface finish",request)?;
        }
        for mode in asset.describe()["viewerModes"].as_array().into_iter().flatten(){let mut request=action(snapshot,"viewMode");request["mode"]=mode.clone();
            push(match mode.as_str(){Some("surface")=>"Lit surface",Some("material")=>"Inspect surface materials",Some("topology")=>"Triangle topology",Some("uv")=>"Texture coordinates",_=>"Cross-section"},request)?;}
        if let Some(cameras)=asset.describe()["authoredCameraNodes"].as_array().filter(|v|!v.is_empty()){
            let mut orbit=action(snapshot,"viewMode");orbit["object"]=json!(id);orbit["authoredCameraNode"]=Value::Null;
            push("Free orbit",orbit)?;
            for row in cameras{
                let Some(node)=row["node"].as_u64()else{return Err("E_INTEGRITY: original native camera node identity".into());};
                let mut request=action(snapshot,"viewMode");request["object"]=json!(id);request["authoredCameraNode"]=json!(node);
                let label=row["name"].as_str().filter(|name|!name.is_empty()).unwrap_or("Original camera");
                let _label=grant.hold(label.len()as u64*2+128)?;
                push(&format!("{label} · camera {}",node+1),request)?;
            }
        }
        for(factor,label)in [(0.8,"Zoom out"),(1.25,"Zoom in")]{let mut request=action(snapshot,"viewOrbit");request["zoom"]=json!((s.view_state["zoom"].as_f64().unwrap_or(1.)*factor).clamp(0.1,20.));push(label,request)?;}
        if s.view_state["selected"]["node"].is_u64(){let mut request=action(snapshot,"viewIsolate");request["isolation"]=json!([{"node":s.view_state["selected"]["node"],"primitive":s.view_state["selected"]["primitive"]}]);push("Isolate selected surface",request)?;}
        if s.view_state["isolation"].as_array().is_some_and(|a|!a.is_empty()){let mut request=action(snapshot,"viewIsolate");request["isolation"]=json!([]);push("Show complete object",request)?;}
        for(axis,label)in [("x","Cut across X"),("y","Cut across Y"),("z","Cut across Z")]{let mut request=action(snapshot,"viewMode");request["mode"]=json!("cross-section");request["sectionAxis"]=json!(axis);push(label,request)?;}
        for(position,label)in [(0.25,"Cut at 25%"),(0.5,"Cut at 50%"),(0.75,"Cut at 75%")]{let mut request=action(snapshot,"viewMode");request["mode"]=json!("cross-section");request["sectionPosition"]=json!(position);push(label,request)?;}
        for clip in asset.describe()["animation"]["clips"].as_array().into_iter().flatten(){let mut request=action(snapshot,"mediaSelect");request["object"]=json!(id);request["animation"]=clip["index"].clone();request["playing"]=json!(true);
            let name=clip["name"].as_str().unwrap_or("authored animation");let _label=grant.hold(name.len()as u64*2+128)?;push(&format!("Play {name}"),request)?;}
    }else if is_image(snapshot,&card){
        for(zoom,label)in [(0.5,"Half fit"),(1.,"Fit illustration"),(2.,"2× detail"),(4.,"4× detail"),(8.,"8× detail")]{let mut request=action(snapshot,"viewImage");request["imageZoom"]=json!(zoom);request["imagePanX"]=json!(0);request["imagePanY"]=json!(0);push(label,request)?;}
        let info=media::info_granted(grant,snapshot,id,c)?;
        if info["playable"]==true{let mut request=action(snapshot,"mediaSelect");request["object"]=json!(id);request["playing"]=json!(s.view_state["playing"]!=true);
            push(if s.view_state["playing"]==true{"Pause"}else{"Play"},request)?;}
    }else if card["medium"]=="independent-asset"{
        for(key,label)in [("illustration","Explore illustration"),("mesh","Explore model")]{if let Some(child)=card[key]["id"].as_str(){
            let mut request=select_action(snapshot,child);request["pairedAsset"]=json!(id);request["pane"]=json!("representation");push(label,request)?;
        }}
        if selected(s)==Some(id)&&card["mesh"]["id"].is_string(){
            let yaw=s.view_state["yaw"].as_f64().unwrap_or(0.35);
            for (step,label) in [(-0.4,"Rotate model left"),(0.4,"Rotate model right")]{
                let mut request=action(snapshot,"viewOrbit");request["yaw"]=json!((yaw+step).rem_euclid(std::f64::consts::TAU));
                push(label,request)?;
            }
            if s.view_state["selected"]["meshObject"]==card["mesh"]["id"]&&s.view_state["selected"]["node"].is_u64(){
                let mut request=action(snapshot,"viewIsolate");
                request["isolation"]=json!([{"node":s.view_state["selected"]["node"],"primitive":s.view_state["selected"]["primitive"]}]);
                push("Isolate selected model surface",request)?;
            }
            if s.view_state["isolation"].as_array().is_some_and(|v|!v.is_empty()){
                let mut request=action(snapshot,"viewIsolate");request["isolation"]=json!([]);
                push("Show complete model",request)?;
            }
        }
    }else if matches!(card["medium"].as_str(),Some("audio"|"audio-study")){
        let info=media::info_granted(grant,snapshot,id,c)?;if info["playable"]==true{let mut request=action(snapshot,"mediaSelect");request["object"]=json!(id);request["playing"]=json!(s.view_state["media"]!=id||s.view_state["playing"]!=true);
            push(if s.view_state["media"]==id&&s.view_state["playing"]==true{"Pause"}else{"Play"},request)?;}
    }
    drop(push);drop(options_scope);let _result=grant.hold(retained_options)?;
    let mut menu=serde_json::Map::new();menu.insert("title".into(),json!("Explore representation"));menu.insert("revision".into(),snapshot["revision"].clone());menu.insert("options".into(),Value::Array(options));
    let mut result=serde_json::Map::new();result.insert("nativeMenu".into(),Value::Object(menu));Ok(Value::Object(result))
}
fn in_polygon(p:[f64;2],points:&[[f64;2]])->bool{
    if points.len()<3{return false;}let mut inside=false;let mut j=points.len()-1;
    for i in 0..points.len(){let a=points[i];let b=points[j];if (a[1]>p[1])!=(b[1]>p[1])&&p[0]<(b[0]-a[0])*(p[1]-a[1])/(b[1]-a[1])+a[0]{inside=!inside;}j=i;}inside
}
fn image_pick(snapshot:&Value,q:&Value,grant:&media::Grant<'_>,state:&mut Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: illustration object")?;let native=body(object(snapshot,id)?);
    if identification::applicable(native){return identification::pick(snapshot,q,grant,state,c);}
    let extent=real_array::<2>(&q["imageExtent"])?;
    let rect=real_array::<4>(&q["imageRect"])?;
    let x=q["x"].as_f64().ok_or("E_TYPE: image point")?;let y=q["y"].as_f64().ok_or("E_TYPE: image point")?;
    if !extent.iter().chain(rect.iter()).chain([&x,&y]).all(|n|n.is_finite())||extent.iter().any(|n|*n<=0.)||rect[2]<=0.||rect[3]<=0.{return Err("E_RANGE: image viewport".into());}
    let point=[(x-rect[0])/rect[2]*extent[0],(y-rect[1])/rect[3]*extent[1]];
    if point.iter().any(|value|!value.is_finite()){return Err("E_NUMERIC: native image point transform".into());}
    if point[0]<0.||point[1]<0.||point[0]>=extent[0]||point[1]>=extent[1]{return Ok(json!({"selection":null}));}
    if let Some(path)=q["nativePath"].as_str(){
        if !path.starts_with("/layers/")||native.pointer(path).is_none_or(|value|!value.is_object())||
            !matches!(q["studyProjection"].as_str(),Some("isolate"|"cumulative")){
            return Err("E_REFERENT: selected rendering pass is absent from the actual source".into());
        }
        state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"nativePath":path,
            "point":point,"coordinateSpace":"parent-image-pixels","projection":q["studyProjection"]});
        return Ok(json!({"selection":state["selected"],"state":"actual-native-pass-point","feature":Value::Null}));
    }
    if snapshot["objects"][id]["type"]=="character:unaccepted-native-clinical-view"{
        // Neither the E01 paint role nor a generated region's proposed
        // feature is an enrolled K01 landmark. Still permit full native
        // point inspection in both imagePick and object-frame resultPick.
        if native["width"].as_f64()!=Some(extent[0])||native["height"].as_f64()!=Some(extent[1]){
            return Err("E_STALE: clinical pixel selection requires the actual retained canvas".into());
        }
        if state["selected"]["object"]!=id{
            state["palettePage"]=json!(0);state["legendPage"]=json!(0);state["detailPane"]=json!("representation");
            state["imagePanX"]=json!(0);state["imagePanY"]=json!(0);state["imageZoom"]=json!(1.);
        }
        state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],
            "point":point,"coordinateSpace":native["frame"],"feature":null});
        return Ok(json!({"selection":state["selected"],"state":"unaccepted-clinical-study-point",
            "canonicalMutation":false,"matches":[]}));
    }
    let bindings=image_bindings(snapshot,id,native,grant)?;
    let binding_bytes=bindings.iter().try_fold((bindings.capacity()as u64)*std::mem::size_of::<Value>()as u64,|sum,value|->Result<u64>{sum.checked_add(value_memory(&[value])?).ok_or_else(||"E_LIMIT: image binding retention".into())})?;
    let _bindings=grant.hold(binding_bytes.checked_mul(2).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: image pick projection memory")?)?;
    let mut matches=Vec::new();
    matches.try_reserve_exact(bindings.len())?;
    for binding in bindings{grant.charge(1)?;
        let locator=&binding["locator"];let point=if locator["coordinateSpace"]=="normalized"{[point[0]/extent[0],point[1]/extent[1]]}else{point};
        let hit=match locator["kind"].as_str(){
            Some("polygon"|"region")=>{let points=locator["points"].as_array().or_else(||locator["polygon"].as_array()).ok_or("E_TYPE: native region polygon")?;
                if points.len()>16384{return Err("E_RESOURCE_EXHAUSTED: complete native region extent".into());}
                let _points=grant.hold((points.len()as u64).checked_mul(32).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: native region workspace")?)?;grant.charge((points.len()as u64)*64+1)?;
                let mut polygon=Vec::new();polygon.try_reserve_exact(points.len())?;for p in points{check(c)?;polygon.push(real_array::<2>(p)?);}in_polygon(point,&polygon)},
            Some("rectangle")=>{let b=real_array::<4>(&locator["bounds"])?;let end=[b[0]+b[2],b[1]+b[3]];
                if b[2]<0.||b[3]<0.||end.iter().any(|v|!v.is_finite()){return Err("E_RANGE: native rectangle extent".into());}point[0]>=b[0]&&point[1]>=b[1]&&point[0]<=end[0]&&point[1]<=end[1]},
            Some("point")=>{let p=real_array::<2>(&locator["point"])?;let radius=if locator["tolerance"].is_null(){0.}else{locator["tolerance"].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_RANGE: native point tolerance")?};(point[0]-p[0]).hypot(point[1]-p[1])<=radius},
            _=>return Err("E_UNSUPPORTED: native image correspondence locator".into()),
        };if hit{matches.push(binding);}
    }
    let selection=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"point":point,
        "feature":if matches.len()==1{matches[0]["feature"].clone()}else{Value::Null}});
    let status=if matches.len()>1{"ambiguous"}else if matches.is_empty(){"native-point-unbound"}else{"resolved"};
    let mut response=serde_json::Map::new();response.insert("selection".into(),selection.clone());response.insert("matches".into(),Value::Array(matches));response.insert("state".into(),json!(status));
    state["selected"]=selection;Ok(Value::Object(response))
}

/// Pure host presentation controls do not read a semantic table or media
/// chunk. Validation precedes the single replacement of presentation state,
/// and both candidate and returned copies fit one live session reservation.
fn state_request(s:&mut NativeSession,q:&Value,method:&str,work:&mut crate::operative::Budget<'_>)->Result<Option<Value>>{
    let clearing=method=="viewSelect"&&q["object"].is_null();
    if !clearing&&!matches!(method,"viewSection"|"viewOrbit"|"viewMode"|"viewIsolate"|"viewImage"|"viewPalette"|"viewScroll"|"viewGraph"|"toggle"|"tick"|"textScale"){return Ok(None);}
    let c=work.cancellation();check(c)?;let bytes=value_memory(&[&s.view_state,q])?.checked_mul(4).and_then(|n|n.checked_add(65536+196608)).ok_or("E_LIMIT: presentation state projection")?;
    if bytes>work.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: native presentation state grant".into());}work.charge(bytes.div_ceil(16)+1,0)?;
    let _memory=s.reserve_external(bytes)?;let mut state=s.view_state.clone();
    match method{
        "viewSelect"=>{state["selected"]=Value::Null;state["pairedParent"]=Value::Null;},
        "viewSection"=>{let profile=s.source.reader.manifest().manifest.profile.ok_or("E_PROFILE: native derivative")?.to_string();let definition=crate::derivatives::profile(&profile)?;
            let id=q["section"].as_str().ok_or("E_TYPE: section")?;
            let id=if profile=="K05"&&id=="voice"{"grammar"}else{id};work.charge(4096,0)?;
            if !definition["sections"].as_array().is_some_and(|sections|sections.iter().any(|value|value["id"]==id)){return Err("E_SCOPE: derivative section".into());}
            // A tap on an exact rendered tab carries the viewport-derived
            // reveal offset. This is separate from viewScroll, which must
            // remain freely browsable without snapping to active selection.
            if let Some(value)=q.get("atlasMenuScroll"){
                let maximum=q["atlasMenuExtent"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=10_000_000.).ok_or("E_RANGE: section menu extent")?;
                let offset=value.as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=maximum).ok_or("E_RANGE: section menu reveal offset")?;
                state["atlasMenuScroll"]=json!(offset);
            }
            if let Some(tab)=q.get("atlasTab"){
                let tab=atlas_tab(tab.as_str().ok_or("E_TYPE: Character atlas tab")?);
                if profile!="K01"||id!="atlas"||!ATLAS_TABS.iter().any(|entry|entry.0==tab){return Err("E_SCOPE: Character atlas tab".into());}
                if let Some(previous)=state["atlasTab"].as_str().map(str::to_owned){
                    if previous==tab{
                        if let Some(variant)=q["atlasIllustration"].as_str(){
                            if tab!="illustrations"||!matches!(variant,"canonical"|"clinical"){return Err("E_SCOPE: Character native illustration".into());}
                            state["atlasIllustration"]=json!(variant);state["selected"]=Value::Null;state["pairedParent"]=Value::Null;state["scroll"]=json!(0);
                        }
                        check(c)?;let response=state.clone();work.output(&response)?;s.view_state=state;return Ok(Some(response));
                    }
                    let mut presentation=serde_json::Map::new();
                    for key in ["selected","pairedParent","scroll","detailScroll","imageZoom","imagePanX","imagePanY","imageZoomObject","palettePage","legendPage","detailPane","atlasIllustration","yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","authoredCameraNode","authoredCameraObject","studyOwner","studyIndex","studyMode","graphFocus","graphSearch","graphOffset","graphDetailScroll"]{
                        presentation.insert(key.to_owned(),state[key].clone());
                    }
                    state["atlasVisits"][previous.as_str()]=Value::Object(presentation);
                }
                let previous=state["atlasVisits"][tab].clone();
                state["atlasTab"]=json!(tab);
                state["section"]=json!(id);
                for key in ["selected","pairedParent","scroll","detailScroll","imageZoom","imagePanX","imagePanY","imageZoomObject","palettePage","legendPage","detailPane","atlasIllustration","yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","authoredCameraNode","authoredCameraObject","studyOwner","studyIndex","studyMode","graphFocus","graphSearch","graphOffset","graphDetailScroll"]{
                    if previous[key].is_null(){state.as_object_mut().ok_or("E_TYPE: presentation state")?.remove(key);}else{state[key]=previous[key].clone();}
                }
            }else{
                if let Some(previous)=state["section"].as_str().map(str::to_owned){
                    if previous==id{check(c)?;let response=state.clone();work.output(&response)?;s.view_state=state;return Ok(Some(response));}
                    let mut presentation=serde_json::Map::new();
                    for key in ["selected","pairedParent","scroll","detailScroll","detailPane","imageZoom","imagePanX","imagePanY","imageZoomObject","palettePage","legendPage","yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","authoredCameraNode","authoredCameraObject","studyOwner","studyIndex","studyMode","graphFocus","graphSearch","graphOffset","graphDetailScroll"]{
                        presentation.insert(key.to_owned(),state[key].clone());
                    }
                    state["sectionVisits"][previous.as_str()]=Value::Object(presentation);
                }
                let previous=state["sectionVisits"][id].clone();
                state["section"]=json!(id);
                for key in ["selected","pairedParent","scroll","detailScroll","detailPane","imageZoom","imagePanX","imagePanY","imageZoomObject","palettePage","legendPage","yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","authoredCameraNode","authoredCameraObject","studyOwner","studyIndex","studyMode","graphFocus","graphSearch","graphOffset","graphDetailScroll"]{if previous[key].is_null(){state.as_object_mut().ok_or("E_TYPE: presentation state")?.remove(key);}else{state[key]=previous[key].clone();}}
            }},
        "viewOrbit"|"viewMode"|"viewIsolate"=>{let validated=view(s,q)?;let value=validated.value();
            for key in["yaw","pitch","zoom","mode","uvSet","sectionAxis","sectionPosition","isolation","feature","time","animation","loopAnimation"]{state[key]=value[key].clone();}
            if method=="viewOrbit"{state["authoredCameraNode"]=Value::Null;state["authoredCameraObject"]=Value::Null;}
            else if q.get("authoredCameraNode").is_some(){
                if value["authoredCameraNode"].is_u64()&&q["object"].as_str().is_none(){
                    return Err("E_SCOPE: original camera selection requires the exact opened object".into());
                }
                state["authoredCameraNode"]=value["authoredCameraNode"].clone();
                state["authoredCameraObject"]=if value["authoredCameraNode"].is_null(){Value::Null}else{q["object"].clone()};
            }},
        "viewImage"=>{if q["object"].is_string(){state["imageZoomObject"]=q["object"].clone();}
            else if state["selected"]["object"].is_string(){state["imageZoomObject"]=state["selected"]["object"].clone();}
            for key in["imageZoom","imagePanX","imagePanY"]{if let Some(value)=q.get(key){let number=value.as_f64().filter(|n|n.is_finite()&&n.abs()<1_000_000.).ok_or("E_RANGE: image view")?;
            if key=="imageZoom"&&!(0.1..=20.).contains(&number){return Err("E_RANGE: image zoom".into());}state[key]=json!(number);}}},
        "viewPalette"=>{
            let id=q["object"].as_str().ok_or("E_TYPE: actual palette owner")?;
            if selected(s)!=Some(id){return Err("E_STALE: palette owner is no longer the active representation".into());}
            let (field,value)=match(q.get("page"),q.get("legendPage")){
                (Some(v),None)=>("palettePage",v),(None,Some(v))=>("legendPage",v),
                _=>return Err("E_TYPE: select one actual palette or legend page".into()),
            };
            let page=value.as_u64().filter(|v|*v<=100_000).ok_or("E_LIMIT: actual palette page")?;
            state[field]=json!(page);
        },
        "viewScroll"=>{let offset=q["offset"].as_f64().filter(|n|n.is_finite()&&*n>=0.&&*n<=10_000_000.).ok_or("E_RANGE: view scroll")?;
            let field=match q["area"].as_str(){None|Some("scroll")=>"scroll",Some("detailScroll")=>"detailScroll",Some("graphDetailScroll")=>"graphDetailScroll",Some("atlasMenuScroll")=>"atlasMenuScroll",_=>return Err("E_SCOPE: scroll panel".into())};state[field]=json!(offset);},
        "viewGraph"=>{if let Some(value)=q.get("focus"){if !value.is_null()&&value.as_str().is_none_or(|value|value.len()>4096){return Err("E_TYPE: bounded graph focus identity".into());}state["graphFocus"]=value.clone();state["graphOffset"]=json!(0);state["graphDetailScroll"]=json!(0);}
            if let Some(value)=q.get("search"){if value.as_str().is_none_or(|v|v.len()>4096){return Err("E_LIMIT: graph search".into());}state["graphSearch"]=value.clone();}
            if let Some(value)=q.get("offset"){if value.as_u64().is_none_or(|v|usize::try_from(v).is_err()){return Err("E_LIMIT: graph page".into());}state["graphOffset"]=value.clone();}},
        "toggle"=>{if state["media"].is_null(){return Err("E_UNAVAILABLE: no selected playable media".into());}state["playing"]=json!(state["playing"]!=true);},
        "tick"=>{let tick=q["tick"].as_u64().filter(|v|*v<=u32::MAX as u64).ok_or("E_RANGE: media tick")?;
            if !state["animationStudyPair"].is_object()||state["playing"]==true{
                let remainder=if state["animationStudyPair"].is_object(){state["timeMs"].as_u64().unwrap_or(0)%50}else{0};
                state["tick"]=json!(tick);state["timeMs"]=json!(tick*50+remainder);
            }},
        "textScale"=>{let percent=q["percent"].as_u64().filter(|v|(75..=200).contains(v)).ok_or("E_RANGE: text scale")?;state["textScale"]=json!(percent);},
        _=>return Err("E_INVARIANT: presentation-only dispatch".into()),
    }
    check(c)?;let response=state.clone();work.output(&response)?;s.view_state=state;Ok(Some(response))
}

pub fn request(s:&mut NativeSession,q:&Value,c:&AtomicBool)->Result<Value>{
    let mut budget=crate::operative::Budget::new(request_limits(s,q)?,c);request_bounded(s,q,&mut budget)
}
pub fn request_bounded(s:&mut NativeSession,q:&Value,budget:&mut crate::operative::Budget<'_>)->Result<Value>{
    let c=budget.cancellation();guard(s,q)?;check(c)?;let method=q["method"].as_str().ok_or("E_TYPE: view operation")?;
    if let Some(value)=state_request(s,q,method,budget)?{return Ok(value);}
    if !matches!(method,"resultPick"|"resultPresentation"|"sceneDescribe"|"scenePick"|"imagePick"|"viewSelect"|"viewVersion"|"viewMenu"|"mediaInfo"|"mediaWaveform"|"mediaSelect"|"mediaSeek"|"audio"|"viewOperation"|"viewStudy"|"mediaCompare"|"viewScore"|"mediaStem"|"viewEditorial"|"viewRecognitionEvidence"){
        return Err("E_OPERATION: native view method".into());
    }
    let state_bytes=value_memory(&[&s.view_state,q])?.checked_mul(4).and_then(|n|n.checked_add(196608)).ok_or("E_LIMIT: native view request state")?;
    if state_bytes.checked_add(65536).is_none_or(|n|n>budget.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: view request and working memory grant".into());}
    let _state=s.reserve_external(state_bytes)?;let mut state=s.view_state.clone();
    let result={
        let grant=media::Grant::from_caller(s,budget,s.available_memory()?.min(budget.limits.memory_bytes-state_bytes))?;
        let output=(||->Result<Value>{grant.charge(state_bytes.div_ceil(32))?;
        let mut scope=q.clone();
        if matches!(method,"imagePick"|"scenePick"|"viewSelect"){if let Some(value)=q.get("pairedAsset"){
            let pair=value.as_str().ok_or("E_TYPE: paired independent asset identity")?;
            if selected(s)!=Some(pair){return Err("E_STALE: equipment pair is not the selected native card".into());}
            // Load the actual parent and its two closure children, never a
            // caller-provided representation substitute.
            scope["object"]=json!(pair);
        }}
        if scope["object"].is_null(){
            let object=if matches!(method,"audio"|"mediaSeek"){s.view_state["media"].as_str()}else{selected(s)};
            if let Some(id)=object{scope["object"]=json!(id);}
        }
        if method=="viewMenu"&&q["kind"]=="sections"{scope["headerOnly"]=json!(true);scope["object"]=Value::Null;}
        if method=="viewVersion"{scope["section"]=json!("overview");scope["object"]=Value::Null;}
        let snapshot=view_snapshot(s,&scope,&grant)?;let snapshot_bytes=value_memory(&[&snapshot])?;let _snapshot=grant.hold(snapshot_bytes)?;
        let held=snapshot_bytes;let output=request_readonly(s,&snapshot,q,method,&grant,held,&mut state,c)?;
        let _result=grant.hold(value_memory(&[&output])?)?;grant.with_budget(|budget|budget.output(&output))?;check(c)?;Ok(output)})();
        grant.finish(budget)?;output?
    };
    check(c)?;s.view_state=state;Ok(result)
}

fn paired_asset<'a>(snapshot:&Value,q:&'a Value,child:&str,dimension:&str,grant:&media::Grant<'_>)->Result<Option<&'a str>>{
    let Some(pair)=q["pairedAsset"].as_str() else{return Ok(None);};
    let card=card_for(snapshot,pair,grant)?;
    let _scope=grant.hold(value_memory(&[&card])?)?;
    if card["medium"]!="independent-asset"||card[dimension]["id"]!=child{
        return Err("E_SCOPE: picked surface is not the exact child of the selected equipment pair".into());
    }
    Ok(Some(pair))
}
fn request_readonly(s:&NativeSession,snapshot:&Value,q:&Value,method:&str,grant:&media::Grant<'_>,held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    match method{
        "viewStudy"|"mediaCompare"=>studies::request(s,snapshot,q,method,grant,held,state,c),
        "viewRecognitionEvidence"=>recognition_pages::request(s,snapshot,q,grant,held,state,c),
        "viewEditorial"=>editorial::request(s,snapshot,q,grant,held,state,c),
        "viewScore"|"mediaStem"=>music::request(s,snapshot,q,method,grant,held,state,c),
        "resultPick"=>{
            // Select the representation as it was actually rendered, not a
            // nominal screenshot rectangle or a fabricated semantic feature.
            let id=q["object"].as_str().ok_or("E_TYPE: retained result object")?;
            let width=u32::try_from(q["width"].as_u64().ok_or("E_TYPE: result viewport width")?)?;
            let height=u32::try_from(q["height"].as_u64().ok_or("E_TYPE: result viewport height")?)?;
            let x=q["x"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<f64::from(width)).ok_or("E_RANGE: result pixel x")?;
            let y=q["y"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<f64::from(height)).ok_or("E_RANGE: result pixel y")?;
            let card=card_for(snapshot,id,grant)?;let bytes=value_memory(&[&card])?;let _card=grant.hold(bytes)?;
            let held=held.checked_add(bytes).ok_or("E_LIMIT: retained result selection")?;
            let mut result=if is_mesh(snapshot,&card){
                request_readonly(s,snapshot,q,"scenePick",grant,held,state,c)?
            }else{
                let pixels=u64::from(width).checked_mul(u64::from(height)).ok_or("E_LIMIT: result viewport")?;
                let _frame=grant.hold(pixels.checked_mul(4).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: result pick frame")?)?;
                grant.charge(pixels.checked_mul(8).ok_or("E_LIMIT: result pick work")?)?;
                let mut rendered=frame(width,height)?;
                draw_content(s,snapshot,&card,&mut rendered,[0.,0.,width as f32,height as f32],true,grant,held,c)?;
                let action=rendered.hits.iter().rev().find(|hit|{
                    let r=hit.rect;let kind=hit.action["method"].as_str();
                    (matches!(kind,Some("imagePick"))||(kind==Some("viewSelect")&&hit.action["feature"].is_string()))&&
                    x>=f64::from(r[0])&&y>=f64::from(r[1])&&x<f64::from(r[0]+r[2])&&y<f64::from(r[1]+r[3])
                }).map(|hit|hit.action.clone());
                drop(rendered);drop(_frame);
                if let Some(mut action)=action{
                    action["x"]=json!(x);action["y"]=json!(y);
                    if action["method"]=="imagePick"{image_pick(snapshot,&action,grant,state,c)?}
                    else{request_readonly(s,snapshot,&action,"viewSelect",grant,held,state,c)?}
                }else{json!({"selection":null,"state":"no-native-target-at-point"})}
            };
            if result["selection"].is_null(){state["selected"]=Value::Null;result["target"]=Value::Null;}
            else{result["target"]=state["selected"].clone();}
            Ok(result)
        },
        "resultPresentation"=>{
            let id=q["object"].as_str().ok_or("E_TYPE: retained presentation object")?;
            let card=card_for(snapshot,id,grant)?;let bytes=value_memory(&[&card])?;let _card=grant.hold(bytes)?;
            let mesh=is_mesh(snapshot,&card);let image=is_image(snapshot,&card);
            let native=&card["native"];
            let audio=matches!(card["medium"].as_str(),Some("audio"|"audio-study"))||native["audio"].is_object()||native["mime"].as_str().is_some_and(|m|m.starts_with("audio/"));
            let held=held.checked_add(bytes).ok_or("E_LIMIT: retained presentation descriptor")?;
            let playable=if mesh{
                let(_,asset,_)=asset(s,snapshot,id,grant,held,c)?;
                asset.describe()["animation"]["clips"].as_array().is_some_and(|clips|!clips.is_empty())
            }else{image||audio};
            let mut out=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"title":card["title"],"medium":card["medium"],"mesh":mesh,"image":image,"text":crate::operative::text::available(native),"playable":false});
            // This descriptor advertises a source selector, not a decoded
            // frame or correction grant. inspect-frame reopens and validates
            // the actual retained source (including journal and read rights).
            if snapshot["profile"]=="E04"&&native["role"]=="executable.results"&&
                (native["native2D"]==true||native["native3D"]==true)&&
                ["frameCount","width","height"].iter().all(|&key|native[key].as_u64().is_some_and(|n|n>0&&n<=i32::MAX as u64)){
                let bytes=value_memory(&[&native["construction"],&native["resource"]])?;
                let _copy=grant.hold(bytes)?;grant.charge(bytes.div_ceil(32)+4)?;
                out["retainedAnimation"]=json!({"spatial":native["native3D"]==true,"frameCount":native["frameCount"],
                    "width":native["width"],"height":native["height"],"construction":native["construction"],"resource":native["resource"]});
            }
            if mesh{
                let(_,asset,_)=asset(s,snapshot,id,grant,held,c)?;
                let description=asset.describe();
                for key in ["viewerModes","components"]{
                    let bytes=value_memory(&[&description[key]])?;
                    let _copy=grant.hold(bytes)?;grant.charge(bytes.div_ceil(32)+1)?;
                    out[key]=description[key].clone();
                }
            }
            if playable{
                let info=media_info(s,snapshot,id,Some(0),grant,held,c)?;
                for key in ["playable","durationMs","animation","startSeconds","clips","medium","timeUnit","frames"]{if let Some(value)=info.get(key){out[key]=value.clone();}}
            }
            Ok(out)
        },
        "sceneDescribe"=>{let id=q["object"].as_str().or_else(||selected(s)).ok_or("E_TYPE: mesh object")?;
            let(_,asset,_)=asset(s,snapshot,id,grant,held,c)?;let bytes=value_memory(&[asset.describe()])?;
            let _cap=grant.cap(available(s,held)?)?;let _copy=grant.hold(bytes)?;grant.charge(bytes.div_ceil(32))?;Ok(asset.describe().clone())},
        "scenePick"=>{
            let id=q["object"].as_str().or_else(||selected(s)).ok_or("E_TYPE: mesh object")?.to_owned();
            let pair=paired_asset(snapshot,q,&id,"mesh",grant)?;
            let width=u32::try_from(q["width"].as_u64().ok_or("E_TYPE: viewport width")?)?;let height=u32::try_from(q["height"].as_u64().ok_or("E_TYPE: viewport height")?)?;
            let pixel=|name:&str,extent:u32|->Result<u32>{let value=q[name].as_f64().filter(|n|n.is_finite()&&*n>=0.&&*n<extent as f64).ok_or("E_RANGE: pixel coordinate")?;Ok(value.floor() as u32)};
            let mut result={let(key,asset,budget)=asset(s,snapshot,&id,grant,held,c)?;let view=view(s,q.get("view").unwrap_or(q))?;
                let frame=mesh_frame(s,grant,held,&key,&asset,width,height,&view,budget,c)?;
                let _cap=grant.cap(available(s,held)?)?;let _copy=grant.hold(value_memory(&[asset.describe()])?.checked_add(65536).ok_or("E_LIMIT: native scene pick projection")?)?;
                asset.pick(&frame,pixel("x",width)?,pixel("y",height)?,c)?};
            result["object"]=json!(id);result["namespace"]=snapshot["namespace"].clone();
            result["revision"]=snapshot["revision"].clone();result["feature"]=Value::Null;
            if !result["selection"].is_null(){let bindings=result["selection"]["semanticBindings"].as_array().ok_or("E_TYPE: selection bindings")?;
                let feature=if bindings.len()==1{bindings[0]["target"].clone()}else{Value::Null};
                result["feature"]=feature.clone();state["selected"]=json!({"object":pair.unwrap_or(&id),"namespace":snapshot["namespace"],"revision":snapshot["revision"],
                    "node":result["selection"]["node"],"primitive":result["selection"]["primitive"],"triangle":result["selection"]["triangle"],
                    "feature":feature});
                if let Some(pair)=pair{result["pairedAsset"]=json!(pair);state["selected"]["meshObject"]=json!(id);}
            }else if state["selected"]["object"]==id&&state["selected"]["node"].is_u64(){
                state["selected"]=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"]});
            }Ok(result)
        },
        "imagePick"=>{
            let child=q["object"].as_str().ok_or("E_TYPE: illustration object")?;
            let pair=paired_asset(snapshot,q,child,"illustration",grant)?;
            let mut result=image_pick(snapshot,q,grant,state,c)?;
            if let Some(pair)=pair.filter(|_|result["selection"].is_object()){
                result["pairedAsset"]=json!(pair);
                state["selected"]["illustrationObject"]=json!(child);
                state["selected"]["object"]=json!(pair);
            }
            Ok(result)
        },
        "viewSelect"=>{
            let paired_parent=if let Some(parent)=q["pairedAsset"].as_str(){
                let pair=card_for(snapshot,parent,grant)?;
                let child=q["object"].as_str().ok_or("E_TYPE: independent asset child")?;
                if pair["medium"]!="independent-asset"||(pair["illustration"]["id"]!=child&&pair["mesh"]["id"]!=child){
                    return Err("E_SCOPE: selected object is not a representation of the retained pair".into());
                }
                json!(parent)
            }else if q["object"]==state["selected"]["object"]{state["pairedParent"].clone()}else{Value::Null};
            let result=selected_card(snapshot,q,grant)?;let _result=grant.hold(value_memory(&[&result])?)?;
            if identification::applicable(&result["content"]["native"]){identification::select(&result["content"]["native"],q,state,snapshot)?;}
            let mut handle=result["selection"].clone();for key in ["feature","node","frame","time","nativePath"]{if let Some(value)=q.get(key){handle[key]=value.clone();}}
            if q["primitive"].is_u64()||q["triangle"].is_u64(){
                let node=usize::try_from(q["node"].as_u64().ok_or("E_TYPE: restored source node")?)?;
                let primitive=usize::try_from(q["primitive"].as_u64().ok_or("E_TYPE: restored source primitive")?)?;
                let triangle=usize::try_from(q["triangle"].as_u64().ok_or("E_TYPE: restored source triangle")?)?;
                let selected=&result["content"];
                let mesh=if selected["medium"]=="independent-asset"{
                    selected["mesh"]["id"].as_str().ok_or("E_SCOPE: retained independent mesh")?
                }else{selected["id"].as_str().ok_or("E_TYPE: selected source mesh")?};
                if q.get("meshObject").is_some()&&q["meshObject"]!=mesh{return Err("E_SCOPE: restored equipment mesh is not the selected native member".into());}
                let held=held.checked_add(value_memory(&[&result])?).ok_or("E_LIMIT: restored mesh selection retention")?;
                let(_,asset,_)=asset(s,snapshot,mesh,grant,held,c)?;
                if !asset.contains_source_triangle(node,primitive,triangle){return Err("E_SCOPE: restored triangle is absent from the exact source".into());}
                handle["primitive"]=json!(primitive);handle["triangle"]=json!(triangle);
                if selected["medium"]=="independent-asset"{handle["meshObject"]=json!(mesh);}
            }
            if let Some(id)=q["illustrationObject"].as_str(){
                if result["content"]["medium"]!="independent-asset"||result["content"]["illustration"]["id"]!=id{
                    return Err("E_SCOPE: restored equipment illustration is not the selected native member".into());
                }
                handle["illustrationObject"]=json!(id);
            }
            if let Some(pane)=q.get("pane"){if !matches!(pane.as_str(),Some("representation"|"knowledge")){return Err("E_TYPE: selection pane".into());}state["detailPane"]=pane.clone();}
            if result["content"]["medium"]=="independent-asset"&&state["selected"]["object"]!=handle["object"]{
                // Mesh indices and highlighted material edges belong to the
                // preceding asset, never to the next independent element.
                state["isolation"]=json!([]);state["feature"]=Value::Null;
            }
            if state["selected"]["object"]!=handle["object"]{state["palettePage"]=json!(0);state["legendPage"]=json!(0);}
            if state["selected"]!=handle{state["detailScroll"]=json!(0);state["imagePanX"]=json!(0);state["imagePanY"]=json!(0);}
            state["pairedParent"]=paired_parent;state["selected"]=handle;Ok(result)},
        "viewVersion"=>{let id=q["version"].as_str().ok_or("E_TYPE: Theme version")?;
            let result=grant.with_budget(|budget|crate::derivatives::resolve_theme_bounded(snapshot,id,budget))?;
            if result["state"]!="resolved"{return Err("E_CONFLICT: Theme version resolution".into());}
            if state["version"]!=id{state["sectionVisits"]=Value::Null;state["selected"]=Value::Null;state["pairedParent"]=Value::Null;
                state["scroll"]=json!(0);state["detailScroll"]=json!(0);state["graphFocus"]=Value::Null;
                state["graphOffset"]=json!(0);state["section"]=json!("overview");}
            state["version"]=json!(id);Ok(result)},
        "viewMenu"=>view_menu(s,snapshot,q,grant,held,c),
        "mediaInfo"=>media_info(s,snapshot,q["object"].as_str().ok_or("E_TYPE: media object")?,None,grant,held,c),
        "mediaWaveform"=>media::waveform_in(grant,snapshot,q,c),
        "mediaSelect"=>{let id=q["object"].as_str().ok_or("E_TYPE: media object")?;
            let animation=q.get("animation").map(|v|v.as_u64().ok_or("E_TYPE: animation clip index")).transpose()?;
            let info=media_info(s,snapshot,id,animation,grant,held,c)?;
            if info["playable"]!=true{return Err("E_CAPABILITY: selected media is not playable".into());}
            bind_media_clock(state,id,&info,None)?;state["playing"]=json!(q["playing"]!=false);
            state["mediaLoop"]=q.get("loop").cloned().unwrap_or(json!(info["medium"]=="animation"));Ok(info)},
        "mediaSeek"=>{let id=q["object"].as_str().or_else(||s.view_state["media"].as_str()).ok_or("E_TYPE: media object")?.to_owned();let info=media_info(s,snapshot,&id,None,grant,held,c)?;
            let time=q["milliseconds"].as_u64().ok_or("E_TYPE: media time")?;if time>=info["durationMs"].as_u64().ok_or("E_TYPE: duration")?{return Err("E_RANGE: media time".into());}
            bind_media_clock(state,&id,&info,Some(time))?;Ok(state.clone())},
        "audio"=>media::audio_in(grant,snapshot,q,c),
        "viewOperation"=>{let id=q["object"].as_str().ok_or("E_TYPE: operation object")?;let card=card_for(snapshot,id,grant)?;let _card=grant.hold(value_memory(&[&card])?)?;
            let name=q["action"].as_str().ok_or("E_TYPE: action name")?;
            let binding=card["actions"].get(name).filter(|v|v["state"]=="bound").ok_or("E_UNAVAILABLE: native action binding")?;
            let _result=grant.hold(value_memory(&[binding])?.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: native action projection")?)?;
            if binding["binding"]["taskOperation"].is_string()||binding["declaration"]["payload"]["continuationProtocol"]=="asterion.continuation/1"{
                return Ok(json!({"operationRequest":{"method":"derivativeTask","operation":"prepare","object":id,"action":name,
                    "namespace":snapshot["namespace"],"revision":snapshot["revision"],"expected":snapshot["revision"]},"declaration":binding["declaration"]}));
            }
            if card["native"]["inputSlots"].is_array()||card["native"]["parameterControls"].is_array()||card["native"]["producerRole"].is_string(){
                return Ok(json!({"operationRequest":{"method":"derivativeAction","operation":"prepare","object":id,"action":name,
                    "namespace":snapshot["namespace"],"revision":snapshot["revision"],"expected":snapshot["revision"]},"declaration":binding["declaration"]}));
            }
            Ok(json!({"operationRequest":{"method":"nativeInvoke","operation":binding["operation"],"inputs":binding["binding"]["inputs"],"expected":snapshot["revision"]},"declaration":binding["declaration"]}))},
        _=>Err("E_OPERATION: native view method".into()),
    }
}

#[cfg(test)]
mod presentation_clip_clock_contract {
    use super::*;
    #[test]
    fn exact_mesh_selection_carries_only_the_selected_clips_clock() -> Result<()> {
        let first=json!({"animation":3,"startSeconds":1.25});
        let second=json!({"animation":1,"startSeconds":10.75});
        let only=json!({"animation":0,"startSeconds":2.5});
        let mut state=json!({"media":"first","mediaRange":null,"animation":3,
            "animationStart":1.25,"tick":62,"timeMs":3125,"mediaGeneration":7});
        assert_eq!(media_animation_index(&state,"first",None),3);
        assert_eq!(media_animation_index(&state,"second",None),0);
        assert_eq!(media_animation_index(&state,"first",Some(1)),1);
        bind_media_clock(&mut state,"first",&first,None)?;
        assert_eq!(state["timeMs"],3125);assert_eq!(state["mediaGeneration"],7);
        bind_media_clock(&mut state,"first",&second,None)?;
        assert_eq!(state["timeMs"],0);assert_eq!(state["tick"],0);
        assert_eq!(state["animation"],1);assert_eq!(state["animationStart"],10.75);
        assert_eq!(state["mediaGeneration"],8);
        bind_media_clock(&mut state,"second",&only,Some(313))?;
        assert_eq!(state["media"],"second");assert_eq!(state["timeMs"],313);
        assert_eq!(state["tick"],6);assert_eq!(state["animation"],0);
        assert_eq!(state["animationStart"],2.5);assert_eq!(state["mediaGeneration"],9);
        bind_media_clock(&mut state,"audio",&json!({"medium":"audio"}),None)?;
        assert!(state["animation"].is_null());assert!(state["animationStart"].is_null());
        assert_eq!(state["mediaGeneration"],10);
        Ok(())
    }
}

#[cfg(test)]
mod gallery_atlas_tests {
    use super::*;
    use crate::{native_session::native_value,neutral::{self,cbor,ChunkKind,ChunkWrite,
        container::{Writer,ReadLimits},identity::{NamespaceId,SemanticId,Profile,Genesis,
        RevisionManifest,Export,AuthorityScope,SignedManifest,TrustedKeys},merkle::MerkleMap,
        closure::{Closure,Edge}}};
    use std::{collections::{BTreeMap,BTreeSet},sync::Arc};

    #[test]
    fn gallery_atlas_tabs_preserve_exact_native_selection_and_bottom_navigation()->Result<()>{
        // Independently authored neutral test fixtures, not a purported
        // character study or evidence about actual creative quality.
        let directory=tempfile::tempdir()?;
        let path=directory.path().join("atlas-projection.asterion");
        let key=ed25519_dalek::SigningKey::from_bytes(&[71;32]);
        let namespace=NamespaceId([74,74,74,74,74,74,0x40,74,0x80,74,74,74,74,74,74,74]);
        let identity=|tag:u8|{let mut local=[tag;16];local[6]=0x40;local[8]=0x80;SemanticId{namespace,local}};
        let root=identity(1);let authored=identity(2);
        let mut writer=Writer::create(&path,ReadLimits::default())?;
        let genesis=Genesis::bind(namespace,"Neutral atlas routing fixture",&key)?;
        let genesis_hash=writer.put(ChunkKind::AUTHORITY,&genesis.bytes()?)?;
        let root_record=json!({"id":root.to_string(),"kind":"Object","type":"native:profile","payload":{
            "title":"Neutral atlas routing fixture","content":{"character.identity":[authored.to_string()]},
            "data":{},"operations":{}}});
        let authored_record=json!({"id":authored.to_string(),"kind":"Object","type":"character:identity","payload":{
            "title":"Independently authored routing counterexample","canonicalForm":"routing-test","name":"Routing test"}});
        let mut map=MerkleMap::default();let mut root_hash=None;
        for (id,value) in [(root,&root_record),(authored,&authored_record)]{
            let hash=writer.put(ChunkKind::OBJECT,&cbor::encode(&native_value(value)?,Default::default())?)?;
            map=map.insert(&mut writer,&id.key(),hash)?;
            if id==root{root_hash=Some(hash);}
        }
        let contract=writer.put(ChunkKind::NATIVE,&cbor::encode(&cbor::Value::Null,Default::default())?)?;
        let root_ref=writer.reference(root_hash.ok_or("fixture profile")?)?;
        let closure=writer.put(ChunkKind::CLOSURE,&Closure{operation:"asterion.profile".into(),roots:vec![Edge{
            target:root_ref,class:neutral::identity::DependencyClass::Operative,scope:"asterion.profile".into(),
        }]}.bytes()?)?;
        let mut manifest=RevisionManifest::new(namespace,genesis_hash,Some(Profile::Knowledge(1)))?;
        manifest.semantic_roots.insert("objects".into(),map.root.ok_or("fixture object root")?);
        manifest.exports.insert("asterion.profile".into(),Export{object:root,contract,closure,policy:cbor::Value::Null});
        let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?,|m|trust.authorize(m),&AtomicBool::new(false))?;
        drop(writer);
        let keys=BTreeMap::from([(namespace.to_string(),vec![key.verifying_key().to_bytes().iter().map(|v|format!("{v:02x}")).collect::<String>()])]);
        let mut session=NativeSession::open(&path,&json!({"trustedKeys":keys}))?;
        let cancel=Arc::new(AtomicBool::new(false));
        let tab=|id:&str|json!({"method":"viewSection","section":"atlas","atlasTab":id});
        session.request(&tab("model"),cancel.clone())?;
        let frame=render(&session,400,720,&cancel)?;
        let tabs=frame.hits.iter().filter(|h|h.action["method"]=="viewSection"&&h.action["atlasTab"].is_string()).collect::<Vec<_>>();
        assert_eq!(tabs.iter().map(|h|h.action["atlasTab"].as_str().unwrap()).collect::<Vec<_>>(),
            vec!["identity","illustrations","details","attire","weapons","items"]);
        assert!(tabs.iter().all(|h|h.rect[1]>=40.&&h.rect[1]<94.));
        let narrow=render(&session,260,720,&cancel)?;
        let menu=narrow.hits.iter().find(|h|h.action["method"]=="viewAtlasPan").ok_or("horizontal atlas menu")?;
        assert!(menu.action["max"].as_f64().unwrap_or(0.)>0.);
        let shifted=crate::scene::gesture(&narrow.hits,[250.,65.],[60.,65.]).ok_or("horizontal atlas gesture")?;
        assert_eq!(shifted["area"],"atlasMenuScroll");
        session.request(&shifted,cancel.clone())?;
        let shifted=render(&session,260,720,&cancel)?;
        assert!(shifted.hits.iter().any(|h|h.action["atlasTab"]=="items"));
        let identity_tab=tabs.iter().find(|h|h.action["atlasTab"]=="identity").ok_or("identity tab")?;
        // Visual evidence is a real native renderer output from this signed
        // anonymous fixture; it is not an Android/physical-device capture
        // or a substitute for an authored character representation.
        let capture=|session:&NativeSession,label:&str,w:u32,h:u32|->Result<()>{
            if let Some(output)=std::env::var_os("NEXUS_GALLERY_NATIVE_VISUALS"){
                let output=std::path::PathBuf::from(output);
                std::fs::create_dir_all(&output)?;
                let rendered=render(session,w,h,&cancel)?;
                image::save_buffer(output.join(format!("{label}.png")),rendered.pixels.data(),
                    w,h,image::ColorType::Rgba8)?;
            }
            Ok(())
        };
        capture(&session,"atlas-scrolled-menu-portrait",396,858)?;
        session.request(&identity_tab.action,cancel.clone())?;
        let restored=session.request(&json!({"method":"viewState"}),cancel.clone())?;
        assert_eq!(restored["atlasMenuScroll"].as_f64(),Some(0.));
        let portrait=render(&session,396,858,&cancel)?;
        let identity=portrait.hits.iter().find(|h|h.action["atlasTab"]=="identity").ok_or("visible restored Identity")?;
        assert!(identity.rect[0]>=7.&&identity.rect[2]>=identity_tab.rect[2]-0.5);
        assert!(session.request(&json!({"method":"viewSection","section":"atlas","atlasTab":"identity",
            "atlasMenuScroll":11.,"atlasMenuExtent":10.}),cancel.clone()).is_err());
        capture(&session,"atlas-identity-portrait",396,858)?;
        capture(&session,"atlas-identity-landscape",858,396)?;
        let result=session.request(&json!({"method":"viewSelect","object":authored.to_string()}),cancel.clone())?;
        assert_eq!(result["selection"]["object"],authored.to_string());
        session.request(&json!({"method":"viewScroll","offset":12}),cancel.clone())?;
        session.request(&tab("items"),cancel.clone())?;
        let state=session.request(&json!({"method":"viewState"}),cancel.clone())?;
        assert_eq!(state["atlasTab"],"items");assert!(state["selected"].is_null());
        session.request(&tab("identity"),cancel.clone())?;
        let state=session.request(&json!({"method":"viewState"}),cancel.clone())?;
        assert_eq!(state["selected"]["object"],authored.to_string());
        assert_eq!(state["scroll"].as_f64(),Some(12.0));
        session.request(&tab("illustrations"),cancel.clone())?;
        session.request(&json!({"method":"viewSection","section":"atlas","atlasTab":"illustrations","atlasIllustration":"clinical"}),cancel.clone())?;
        session.request(&json!({"method":"viewImage","imageZoom":2.5,"imagePanX":12.,"imagePanY":-4.}),cancel.clone())?;
        session.request(&tab("weapons"),cancel.clone())?;
        session.request(&tab("illustrations"),cancel.clone())?;
        let state=session.request(&json!({"method":"viewState"}),cancel.clone())?;
        assert_eq!(state["atlasIllustration"],"clinical");
        assert_eq!(state["imageZoom"],2.5);
        assert_eq!(state["imagePanX"],12.);
        assert!(session.request(&tab("invented"),cancel).is_err());
        Ok(())
    }
}
