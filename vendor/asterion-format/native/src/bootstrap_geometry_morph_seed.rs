//! Versioned native E03 acquisition of original editable shape coefficients.
//! This changes the signed surface sequence grammar and teaching selection;
//! numerical graph and physical learned bank extent are identical to V4.
use super::*;
const MARKER:&str="actual-original-morph-basis/5";
pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{
        "professional-morph-surface-v5"=>"professional-unmapped-pbr-rig-v4",
        "large-morph-surface-v5"=>"large-unmapped-pbr-rig-v4",
        "studio-morph-surface-v5"=>"studio-unmapped-pbr-rig-v4",
        _=>return Err("E_TYPE: actual morph source edition".into()),
    };
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact E03 V4 source for editable morph evolution".into());}
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|r|r.len()==1).ok_or("E_MODEL: exact existing native-surface recipe")?;
    let selection=&mut recipes[0]["selection"]["geometryViewStudy"];
    if selection["kind"]!="surface-reference"||selection["role"]!="surface-geometry"{return Err("E_INTEGRITY: existing native source geometry curriculum".into());}
    selection["role"]=json!("surface-morph");
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: actual geometry source architecture")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact E03 source provider")?;
    if source["nativeUnmappedSurfaceTraining"]!="actual-original-unmapped-surface/4"{return Err("E_INTEGRITY: exact V4 source declaration".into());}
    let component=&mut source["geometryProduction"]["schema"]["properties"]["components"]["items"];
    let fields=component["properties"].as_object_mut().ok_or("E_MODEL: native component property roster")?;
    if ["morphTargets","morphWeights","tangents"].iter().any(|k|fields.contains_key(*k)){return Err("E_INTEGRITY: unexpected prior morph schema fields".into());}
    let positions=fields.get("vertices").filter(|v|v["items"]["minItems"]==3&&v["items"]["maxItems"]==3).ok_or("E_MODEL: existing exact source position vector schema")?.clone();
    let mut tangent=positions.clone();tangent["items"]["minItems"]=json!(4);tangent["items"]["maxItems"]=json!(4);
    fields.insert("tangents".into(),tangent);
    // Codec and native surface preparation independently require complete
    // base-attribute and per-vertex lane incidence, plus exact weights.
    // The same existing GLB exporter target extent is reflected here.
    fields.insert("morphTargets".into(),json!({"type":"array","minItems":1,"maxItems":256,"items":{
        "type":"object","additionalProperties":false,"required":[],"properties":{"positions":positions,"normals":positions,"tangents":positions}}}));
    fields.insert("morphWeights".into(),json!({"type":"array","minItems":1,"maxItems":256,"items":{"type":"number","maxDigits":24}}));
    source["nativeMorphSurfaceTraining"]=json!(MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeMorphSurfaceCurriculum"]=json!(MARKER);
    b.charge(4096,0)?;Ok(())
}
