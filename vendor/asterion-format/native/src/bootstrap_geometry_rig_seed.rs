//! Exact source evolution of the already verified reference-surface V1
//! topology. The new bind-rig curriculum changes preparation and native
//! JSON schema only: no old source IDs, numerical graph, or bank size.
use super::*;

pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{
        "professional-rig-reference-v2"=>"professional-reference-v1",
        "large-rig-reference-v2"=>"large-reference-v1",
        "studio-rig-reference-v2"=>"studio-reference-v1",
        _=>return Err("E_TYPE: versioned E03 native rig surface source".into())
    };
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact E03 reference V1 source for rig evolution".into());}
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut()
        .filter(|r|r.len()==1).ok_or("E_INTEGRITY: actual original native surface recipe")?;
    let selector=&mut recipes[0]["selection"]["geometryViewStudy"];
    if selector["kind"]!="surface-reference"||selector["role"]!="static-uv"{
        return Err("E_INTEGRITY: actual prior E03 static reference surface recipe".into());
    }
    selector["role"]=json!("surface-uv");
    let architecture=definition["architecture"].as_str().ok_or("E_INTEGRITY: source architecture provider")?.to_owned();
    let row=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
        .ok_or("E_INTEGRITY: exact E03 source provider")?;
    let bindings=row["program"]["body"]["bindings"].as_array_mut().ok_or("E_INTEGRITY: actual E03 source bindings")?;
    let architecture_graph=bindings.iter().find(|r|r["name"]=="architecture").and_then(|r|r.pointer("/value/args/0/value"))
        .ok_or("E_INTEGRITY: actual E03 numerical topology")?;
    if architecture_graph["programs"]["native-surface"]["inputs"].get("reference_images").is_none(){
        return Err("E_INTEGRITY: V1 reference-conditioned actual native surface role absent".into());}
    let source=bindings.iter_mut().find(|r|r["name"]=="source").and_then(|r|r.pointer_mut("/value/args/0/value"))
        .ok_or("E_INTEGRITY: actual signed E03 source declaration")?;
    if source["nativeReferenceSurfaceTraining"]!="actual-image-conditioned-native-surface/1"||source.get("nativeRiggedSurfaceTraining").is_some(){
        return Err("E_INTEGRITY: exact fresh E03 rig curriculum derivation base".into());
    }
    let joint=&mut source["geometryProduction"]["schema"]["properties"]["joints"]["items"];
    let required=joint["required"].as_array_mut().ok_or("E_INTEGRITY: actual editable native joint schema")?;
    if !required.iter().any(|v|v=="axis")||!required.iter().any(|v|v=="limits")||
        !["id","parent","translation","rotation","scale"].iter().all(|key|required.iter().any(|v|v==*key)){
        return Err("E_INTEGRITY: prior native joint schema changed".into());
    }
    // Ordinary glTF doesn't assert articulation axis/limits. Keep the
    // existing fully typed fields when known; they are not prerequisites
    // for a valid independently observed rest rig.
    required.retain(|v|v!="axis"&&v!="limits");
    source["nativeRiggedSurfaceTraining"]=json!("actual-original-bind-palette/2");
    definition["sourceTier"]["id"]=json!(tier);
    definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeRigSurfaceCurriculum"]=json!("actual-original-bind-palette/2");
    b.charge(4096,0)?;
    Ok(())
}
