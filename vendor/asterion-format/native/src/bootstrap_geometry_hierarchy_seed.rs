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

/// V9 retains the V8 static and direct surfaces while studying actual shared
/// original bind palettes and weighted local pages on the same numerical graph.
pub(super) fn derive_articulated(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=tier.strip_suffix("-articulated-hierarchy-v9").filter(|v|matches!(*v,"professional"|"large"|"studio")).ok_or("E_TYPE: actual V9 direct articulated source")?;
    let previous=format!("{base}-hierarchy-v8");
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=previous{return Err("E_INTEGRITY: actual retained V8 source".into());}
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: native articulated graph")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact articulated source graph")?;
    if source["nativeHierarchyTraining"]!=crate::owned_geometry_hierarchy::MARKER||source["nativeRiggedSurfaceTraining"]!="actual-original-bind-palette/2"{
        return Err("E_INTEGRITY: actual native articulated groundwork".into());}
    crate::owned_geometry_articulated_hierarchy::schemas(&source["geometryProduction"]["schema"])?;
    source["nativeArticulatedHierarchyTraining"]=json!(crate::owned_geometry_articulated_hierarchy::MARKER);
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|v|v.len()==1).ok_or("E_MODEL: actual articulated role preparation")?;
    let study=&mut recipes[0]["selection"]["geometryViewStudy"];
    if study["hierarchicalSurfaceCurriculum"]!=crate::owned_geometry_hierarchy::MARKER{return Err("E_INTEGRITY: actual retained V8 surface selection".into());}
    study["articulatedHierarchyCurriculum"]=json!(crate::owned_geometry_articulated_hierarchy::MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(previous);
    definition["sourceTier"]["nativeArticulatedHierarchyCurriculum"]=json!(crate::owned_geometry_articulated_hierarchy::MARKER);
    b.charge(4096,0)?;Ok(())
}

/// V10 adds actual global rest-bind visual evidence to V9, without
/// changing a single already learned parameter or source graph tensor.
pub(super) fn derive_articulated_reference(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=tier.strip_suffix("-reference-articulation-v10").filter(|v|matches!(*v,"professional"|"large"|"studio")).ok_or("E_TYPE: actual V10 reference source")?;
    let previous=format!("{base}-articulated-hierarchy-v9");
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=previous{return Err("E_INTEGRITY: actual retained V9 source".into());}
    let provider=definition["architecture"].as_str().ok_or("E_MODEL: actual reference articulation graph")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==provider))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: actual reference articulation source")?;
    if source["nativeArticulatedHierarchyTraining"]!=crate::owned_geometry_articulated_hierarchy::MARKER||
        source["nativeReferenceSurfaceTraining"]!="actual-image-conditioned-native-surface/1"{
        return Err("E_INTEGRITY: actual V9 and reference source foundation".into())
    }
    let marker=crate::owned_geometry_articulated_hierarchy::REFERENCE_MARKER;
    source["nativeArticulatedReferenceTraining"]=json!(marker);
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|r|r.len()==1).ok_or("E_MODEL: actual reference articulation recipe")?;
    let study=&mut recipes[0]["selection"]["geometryViewStudy"];
    if study["articulatedHierarchyCurriculum"]!=crate::owned_geometry_articulated_hierarchy::MARKER{return Err("E_INTEGRITY: actual V9 source recipe".into());}
    study["articulatedReferenceCurriculum"]=json!(marker);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(previous);
    definition["sourceTier"]["nativeArticulatedReferenceCurriculum"]=json!(marker);
    b.charge(4096,0)?;Ok(())
}
