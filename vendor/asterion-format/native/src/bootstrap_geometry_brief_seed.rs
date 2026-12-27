//! Versioned natural-instruction source curriculum. Exact V6 geometry
//! parameters and prior source contracts are retained.
use super::*;
const MARKER:&str="actual-authored-and-measured-surface-brief/7";
pub(super) fn derive(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    let base=match tier{
        "professional-source-brief-v7"=>"professional-assembly-surface-v6",
        "large-source-brief-v7"=>"large-assembly-surface-v6",
        "studio-source-brief-v7"=>"studio-assembly-surface-v6",
        _=>return Err("E_TYPE: actual original surface brief edition".into()),
    };
    if definition["profile"]!="E03"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact V6 source for natural surface curriculum".into());}
    let architecture=definition["architecture"].as_str().ok_or("E_MODEL: actual source architecture")?.to_owned();
    let source=definition["programs"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["operation"]==architecture))
        .and_then(|r|r["program"]["body"]["bindings"].as_array_mut()).and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source"))
        .and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact native E03 source curriculum")?;
    if source["nativeAssemblySurfaceTraining"]!="actual-shared-world-source-assembly/6"||
        source["ownedAssets"]["tokenizer"]["merges"]!=json!([]){return Err("E_INTEGRITY: exact original assembly and native byte tokenizer".into());}
    source["nativeSourceBriefTraining"]=json!(MARKER);
    let recipes=definition["geometryRolePreparations"]["native-surface"].as_array_mut().filter(|v|v.len()==1).ok_or("E_MODEL: actual source brief recipe")?;
    let selection=&mut recipes[0]["selection"]["geometryViewStudy"];
    if selection["kind"]!="surface-reference"||selection["role"]!="surface-assembly"{return Err("E_INTEGRITY: actual retained assembly route".into());}
    selection["sourceBriefCurriculum"]=json!(MARKER);
    definition["sourceTier"]["id"]=json!(tier);
    definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeSourceBriefCurriculum"]=json!(MARKER);
    b.charge(4096,0)?;Ok(())
}
