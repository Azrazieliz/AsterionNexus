//! Same acquired surface graph and byte vocabulary; add actual original
//! complete static layout/local page lessons as an independent source edition.
use super::*;
pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{
        "professional-hierarchy-v8"=>"professional-source-brief-v7",
        "large-hierarchy-v8"=>"large-source-brief-v7",
        "studio-hierarchy-v8"=>"studio-source-brief-v7",
        _=>return Err("E_TYPE: actual hierarchy source edition".into()),
    };
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: actual V7 original source".into());}
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: actual source graph")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact original hierarchy graph")?;
    if source["nativeSourceBriefTraining"]!="actual-authored-and-measured-surface-brief/7"{return Err("E_INTEGRITY: actual source brief prerequisite".into());}
    let (layout,_)=crate::owned_geometry_hierarchy::schemas(&source["geometryProduction"]["schema"])?;
    let names=layout["properties"]["parts"]["items"]["properties"]["name"]["maxLength"].as_u64().ok_or("E_MODEL: actual hierarchy name extent")?;
    source["nativeHierarchyTraining"]=json!(crate::owned_geometry_hierarchy::MARKER);
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|v|v.len()==1).ok_or("E_MODEL: actual hierarchy recipe")?;
    recipes[0]["selection"]["geometryViewStudy"]["hierarchyNameCapacity"]=json!(names);
    recipes[0]["selection"]["geometryViewStudy"]["hierarchicalSurfaceCurriculum"]=json!(crate::owned_geometry_hierarchy::MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeHierarchyCurriculum"]=json!(crate::owned_geometry_hierarchy::MARKER);
    b.charge(4096,0)?;Ok(())
}
