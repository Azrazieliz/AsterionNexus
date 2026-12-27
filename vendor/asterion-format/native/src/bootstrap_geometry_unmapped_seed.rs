//! Exactly versioned source curriculum expansion for native E03 geometry
//! that does not carry an authored texture chart. Older source editions
//! and numerical parameter allocations remain unchanged.
use super::*;
const MARKER:&str="actual-original-unmapped-surface/4";
pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{
        "professional-unmapped-pbr-rig-v4"=>"professional-pbr-rig-reference-v3",
        "large-unmapped-pbr-rig-v4"=>"large-pbr-rig-reference-v3",
        "studio-unmapped-pbr-rig-v4"=>"studio-pbr-rig-reference-v3",
        _=>return Err("E_TYPE: actual UV-less source edition".into()),
    };
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact E03 PBR V3 source for independent geometry acquisition".into());}
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|r|r.len()==1).ok_or("E_MODEL: exact E03 native-surface preparation")?;
    let selection=&mut recipes[0]["selection"]["geometryViewStudy"];
    if selection["kind"]!="surface-reference"||selection["role"]!="surface-uv"||selection["materialMapCurriculum"]!="glTF-PBR-map-role/3"{
        return Err("E_INTEGRITY: exact prior native-surface chart curriculum".into());
    }
    selection["role"]=json!("surface-geometry");
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: exact E03 source architecture provider")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["operation"]==architecture))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|v|v.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact actual E03 source declaration")?;
    if source["nativeMaterialMapTraining"]!="glTF-PBR-map-role/3"||source["nativeRiggedSurfaceTraining"]!="actual-original-bind-palette/2"{
        return Err("E_INTEGRITY: actual E03 existing material and rig source contract".into());
    }
    let schema=&mut source["geometryProduction"]["schema"]["properties"];
    if schema["surfaceConstruction"]["properties"]["components"]["items"]["properties"]["uvMode"]["enum"]!=json!(["recover","preserve"]){
        return Err("E_INTEGRITY: existing native UV realization contract".into());
    }
    let component=&mut schema["components"]["items"];
    if !component["properties"]["uv"].is_object(){return Err("E_MODEL: actual optional original chart schema".into());}
    let required=component["required"].as_array_mut().ok_or("E_MODEL: actual editable component fields")?;
    if !required.iter().any(|v|v=="uv"){return Err("E_INTEGRITY: exact historical required chart declaration".into());}
    required.retain(|v|v!="uv");
    // Missing chart is still checked by actual production surface
    // preparation: `preserve` requires a complete chart; `recover` invokes
    // the already implemented native topology/atlas recovery solver.
    source["nativeUnmappedSurfaceTraining"]=json!(MARKER);
    definition["sourceTier"]["id"]=json!(tier);
    definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeUnmappedSurfaceCurriculum"]=json!(MARKER);
    b.charge(4096,0)?;Ok(())
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn new_native_source_only_enlarges_actual_geometry_acquisition_domain()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&c);
        let raw=super::super::geometry_seed_bundle::load("professional-reference-v1",20<<20,&mut b)?;
        let mut definition:Value=serde_json::from_slice(&raw)?;
        super::super::geometry_rig_seed::derive(&mut definition,"professional-rig-reference-v2",&mut b)?;
        super::super::geometry_pbr_seed::derive(&mut definition,"professional-pbr-rig-reference-v3",&mut b)?;
        let old=definition.clone();derive(&mut definition,"professional-unmapped-pbr-rig-v4",&mut b)?;
        assert_eq!(old["sourceTier"]["declaredTrainableParameters"],definition["sourceTier"]["declaredTrainableParameters"]);
        assert_eq!(definition["geometryRolePreparations"]["native-surface"][0]["selection"]["geometryViewStudy"]["role"],"surface-geometry");
        assert_eq!(old["geometryRolePreparations"]["surface-flow"],definition["geometryRolePreparations"]["surface-flow"]);
        let actual=&definition["programs"].as_array().unwrap().iter().find(|p|p["operation"]==definition["architecture"]).unwrap()["program"]["body"]["bindings"];
        let src=actual.as_array().unwrap().iter().find(|r|r["name"]=="source").unwrap().pointer("/value/args/0/value").unwrap();
        let fields=src["geometryProduction"]["schema"]["properties"]["components"]["items"]["required"].as_array().unwrap();
        assert!(!fields.iter().any(|v|v=="uv"));assert!(fields.iter().any(|v|v=="vertices"));
        Ok(())
    }
}
