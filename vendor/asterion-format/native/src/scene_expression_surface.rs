//! Bind a renderer override to the exact original collision expressions
//! and retained path certified by the independent mechanics observer.
use super::{Asset,Result,Value};
use serde_json::json;
use crate::owned_inference::Budget;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

/// Minimal owned packet for the ordinary cached native viewer. Keep the
/// exact path and source expressions, not rendered keyframes or a
/// duplicate of the meshes and textures.
#[derive(Clone)]
pub(super) struct Retained {
    pub authority:Value,
    pub geometry:Value,
    pub bytes:usize,
}
pub(super) fn retained_parts(native:&Value)->Result<Option<(&Value,&Value)>>{
    let timeline=&native["timeline"];
    let geometry=&timeline["retainedExpressionPoseGeometry"];
    let policy=&timeline["coordinatePath"]["retainedExpressionPositionPolicy"];
    if geometry.is_null(){
        if !policy.is_null(){return Err("E_BINDING: retained expression policy has no original geometry".into());}
        return Ok(None);
    }
    if geometry["expressionPoseComponents"].as_array().is_none_or(Vec::is_empty)||!policy.is_object()||
        timeline["coordinateProofBinding"]["expressionPoseComponents"]!=geometry["expressionPoseComponents"]{
        return Err("E_BINDING: reopened original expression playback needs its scoped geometry and position policy".into());
    }
    Ok(Some((geometry,policy)))
}
impl Retained{
    pub fn capture(native:&Value,asset:&Asset,meter:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let Some((geometry,policy))=retained_parts(native)?else{return Ok(None);};
        let timeline=&native["timeline"];
        let components=native["parts"].as_array().or_else(||native["components"].as_array()).ok_or("E_BINDING: actual native component roster")?;
        let joints=&native["joints"];
        meter.with_live_scope(|b|->Result<()>{
            Bound::read(native,geometry,policy,asset,b,c)?.ok_or("E_BINDING: retained original renderer proof missing")?;
            Ok(())
        })?;
        let mut bytes=2048u64;
        for source in [geometry,&timeline["coordinatePath"],&timeline["coordinateProofBinding"],&timeline["times"],&timeline["duration"],joints]{
            let measure=crate::native_program::value_bytes(source,meter.max_bytes.saturating_sub(bytes),0)?;
            bytes=bytes.checked_add(measure).ok_or("E_LIMIT: retained original expression scope")?;
        }
        for component in components{
            meter.charge(16,c)?;
            let id=component["id"].as_str().ok_or("E_BINDING: retained expression component identifier")?;
            bytes=bytes.checked_add(u64::try_from(id.len())?).and_then(|v|v.checked_add(192)).ok_or("E_LIMIT: native expression component scopes")?;
        }
        meter.charge(bytes.div_ceil(8),c)?;meter.reserve(bytes)?;
        let authority=json!({"timeline":{"duration":timeline["duration"],"times":timeline["times"],
            "coordinatePath":timeline["coordinatePath"],"coordinateProofBinding":timeline["coordinateProofBinding"]},
            "components":components.iter().map(|entry|json!({"id":entry["id"]})).collect::<Vec<_>>(),"joints":joints});
        Ok(Some(Self{authority,geometry:geometry.clone(),bytes:usize::try_from(bytes)?}))
    }
    pub fn policy(&self)->&Value{&self.authority["timeline"]["coordinatePath"]["retainedExpressionPositionPolicy"]}
}

pub(super) struct Bound<'a>{
    pub policy:&'a Value,
    by_mesh:BTreeMap<usize,&'a [Value]>,
}
impl<'a> Bound<'a>{
    pub fn rows(&self,mesh:usize)->Option<&'a [Value]>{self.by_mesh.get(&mesh).copied()}
    pub fn read(native:&Value,geometry:&'a Value,policy:&'a Value,asset:&Asset,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let Some(request)=geometry.get("expressionPoseComponents").filter(|v|!v.is_null())else{return Ok(None);};
        let roster=request.as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: nonempty original expression-rendered component roster")?;
        let proof=&native["timeline"]["coordinateProofBinding"];
        if proof["complete"]!=true||proof["coversWholeTrajectory"]!=true||proof["expressionPoseComponents"]!=*request||asset.rig.is_none(){
            return Err("E_BINDING: original expression pose needs the same complete independently verified geometry and clock".into());
        }
        let track=&native["timeline"]["coordinatePath"];
        if let Some(retained)=track.get("retainedExpressionPositionPolicy").filter(|v|!v.is_null()){
            if retained!=policy{return Err("E_BINDING: renderer substituted the retained expression position policy".into());}
        }
        let pins=crate::owned_mechanics::pose_binding::expression_pose_pins(track,geometry,b,c)?;
        let expected=proof["expressionPosePins"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: original renderer pose pins")?;
        if expected.iter().zip(pins).any(|(v,pin)|v.as_str()!=Some(pin.as_str())){
            return Err("E_BINDING: renderer expression or actual solved clock was replaced".into());
        }
        let parts=native["parts"].as_array().or_else(||native["components"].as_array()).ok_or("E_BINDING: actual native component roster")?;
        let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: original collision vertices")?;
        b.reserve(u64::try_from(roster.len())?.checked_mul(256).ok_or("E_LIMIT: original expression component roster")?)?;
        let mut ids=BTreeSet::new();
        for row in roster{
            b.charge(32,c)?;
            let id=row.as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: original expression component identity")?;
            if !ids.insert(id){return Err("E_BINDING: duplicate expression component identity".into());}
        }
        let mut by_mesh=BTreeMap::new();let mut at=0usize;
        for instance in &asset.instances{
            b.charge(64,c)?;
            let id=parts.get(instance.mesh).and_then(|v|v["id"].as_str()).ok_or("E_BINDING: original expression surface mesh identity")?;
            let z=at.checked_add(instance.geometry.positions.len()).ok_or("E_LIMIT: original finite expression pose span")?;
            let rows=vertices.get(at..z).ok_or("E_BINDING: original expression surface vertices absent")?;
            if ids.remove(id)&&by_mesh.insert(instance.mesh,rows).is_some(){
                return Err("E_BINDING: expression pose component is not uniquely owned".into());
            }
            at=z;
        }
        if !ids.is_empty()||at!=vertices.len(){return Err("E_BINDING: exact original expression component universe".into());}
        Ok(Some(Self{policy,by_mesh}))
    }
}
