//! Versioned E03 source teacher for actual multi-part editable original
//! assemblies. It derives from the exact V5 native surface grammar, with
//! unchanged numerical topology, and uses actual signed component/material
//! capacities rather than new arbitrary assembly ceilings.
use super::*;
const MARKER:&str="actual-shared-world-source-assembly/6";
pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{
        "professional-assembly-surface-v6"=>"professional-morph-surface-v5",
        "large-assembly-surface-v6"=>"large-morph-surface-v5",
        "studio-assembly-surface-v6"=>"studio-morph-surface-v5",
        _=>return Err("E_TYPE: actual native assembly source edition".into()),
    };
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact V5 native source for assembly evolution".into());}
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: actual assembly source provider")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact native E03 assembly source")?;
    if source["nativeMorphSurfaceTraining"]!="actual-original-morph-basis/5"{return Err("E_INTEGRITY: exact historical V5 morph source".into());}
    let schema=&source["geometryProduction"]["schema"]["properties"];
    let components=schema["components"]["maxItems"].as_u64().filter(|v|*v>=2).ok_or("E_MODEL: actual native component capacity")?;
    let materials=schema["materials"]["maxItems"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual native material capacity")?;
    source["nativeAssemblySurfaceTraining"]=json!(MARKER);
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|v|v.len()==1).ok_or("E_MODEL: actual source assembly surface recipe")?;
    let selection=&mut recipes[0]["selection"]["geometryViewStudy"];
    if selection["kind"]!="surface-reference"||selection["role"]!="surface-morph"{return Err("E_INTEGRITY: existing native morph source route".into());}
    selection["role"]=json!("surface-assembly");selection["assemblyComponentCapacity"]=json!(components);selection["assemblyMaterialCapacity"]=json!(materials);
    definition["sourceTier"]["id"]=json!(tier);
    definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeAssemblySurfaceCurriculum"]=json!(MARKER);
    b.charge(4096,0)?;Ok(())
}
