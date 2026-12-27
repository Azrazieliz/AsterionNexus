//! E03 hierarchy is a capability acquired by actual numerical learning,
//! not inferred from a fresh source tier declaration. Compact per-role
//! commitments to completed, original-bound lessons.
use crate::{Result,operative};
use serde_json::{json,Value};
pub(crate) const PARAMETER:&str="parameter/native_structure.logits.weight";
pub(crate) const ROLES:[&str;2]=["layout","page"];
fn learned(root:&Value,evidence:&Value)->bool{
    root.is_string()&&evidence.as_array().is_some_and(|roots|roots.contains(root))
}
pub(crate) fn actual_teacher(sample:&Value,stage:&str,step:u64,checkpoint:&Value)->Result<Option<(String,Value)>>{
    if stage!="native-surface"{return Ok(None);}
    let evidence=&checkpoint["parameters"][PARAMETER]["acquisition"]["evidence"];
    if !learned(&sample["sampleDigest"],evidence){return Ok(None);}
    let Some(prepared)=sample["preparation"].as_array()else{return Ok(None)};
    for entry in prepared{
        let source=&entry["sourceObservation"];
        let observation=&source["spatialObservation"];
        let appearance=&observation["appearanceSurfaceTarget"];
        let lesson=&appearance["nativeHierarchy"];
        if lesson["schema"]!=crate::owned_geometry_hierarchy::MARKER||appearance["actualOriginalDerived"]!=true||
            appearance["explicitReferenceDropout"]!=true||source["modality"]!="geometry"||
            source["claimsCanonicalTruth"]!=false||observation["sourceUnmodified"]!=true||
            lesson["completeOriginalStaticGeometry"]!=true||source["sha256"]!=observation["originalSha256"]||
            !learned(&source["sha256"],&sample["evidence"]){continue;}
        let mode=lesson["mode"].as_str().unwrap_or("");
        let target=&lesson["actualTarget"];
        let valid=match mode{
            "layout"=>target["parts"].as_array().is_some_and(|rows|rows.len()>=2)&&
                target["materials"].as_array().is_some_and(|rows|!rows.is_empty()),
            "page"=>target["component"]["vertices"].as_array().is_some_and(|rows|rows.len()>=3)&&
                target["component"]["triangles"].as_array().is_some_and(|rows|!rows.is_empty())&&target["requirements"].is_object(),
            _=>false,
        };
        if !valid{continue;} // direct-route negative lesson is not hierarchy capability.
        return Ok(Some((mode.to_owned(),json!({"schema":crate::owned_geometry_hierarchy::MARKER,"mode":mode,
            "sampleDigest":sample["sampleDigest"],"originalSha256":source["sha256"],"step":step,
            "teacherDigest":operative::digest("e03-consumed-actual-hierarchy-teacher/1",lesson)?}))));
    }
    Ok(None)
}
pub(crate) fn actual_articulated_teacher(sample:&Value,stage:&str,step:u64,checkpoint:&Value)->Result<Option<(String,Value)>>{
    if stage!="native-surface"{return Ok(None);}
    let evidence=&checkpoint["parameters"][PARAMETER]["acquisition"]["evidence"];
    if !learned(&sample["sampleDigest"],evidence){return Ok(None);}
    let Some(prepared)=sample["preparation"].as_array()else{return Ok(None)};
    for entry in prepared{
        let source=&entry["sourceObservation"];let observation=&source["spatialObservation"];
        let appearance=&observation["appearanceSurfaceTarget"];let lesson=&appearance["nativeArticulatedHierarchy"];
        if lesson["schema"]!=crate::owned_geometry_articulated_hierarchy::MARKER||appearance["actualOriginalDerived"]!=true||
            appearance["explicitReferenceDropout"]!=true||source["modality"]!="geometry"||source["claimsCanonicalTruth"]!=false||
            observation["sourceUnmodified"]!=true||lesson["completeOriginalSharedBindGeometry"]!=true||
            source["sha256"]!=observation["originalSha256"]||!learned(&source["sha256"],&sample["evidence"]){continue;}
        let mode=lesson["mode"].as_str().unwrap_or("");let target=&lesson["actualTarget"];
        let valid=match mode{
            "layout"=>target["parts"].as_array().is_some_and(|r|r.len()>=2&&r.iter().all(|r|r["jointPalette"].as_array().is_some_and(|v|!v.is_empty())))&&
                target["joints"].as_array().is_some_and(|r|!r.is_empty())&&target["materials"].as_array().is_some_and(|r|!r.is_empty()),
            "page"=>target["component"]["vertices"].as_array().is_some_and(|r|r.len()>=3)&&target["component"]["triangles"].as_array().is_some_and(|r|!r.is_empty())&&
                target["component"]["weights"].as_array().is_some_and(|r|!r.is_empty())&&target["component"]["joint_indices"].as_array().is_some_and(|r|!r.is_empty())&&target["requirements"].is_object(),
            _=>false,
        };
        if valid{return Ok(Some((mode.to_owned(),json!({"schema":crate::owned_geometry_articulated_hierarchy::MARKER,"mode":mode,
            "sampleDigest":sample["sampleDigest"],"originalSha256":source["sha256"],"step":step,
            "teacherDigest":operative::digest("e03-consumed-actual-articulated-teacher/1",lesson)?}))));}
    }
    Ok(None)
}
fn inherited_for(current:&Value,previous:&Value,checkpoint:&Value,marker:&str)->Value{
    let evidence=&checkpoint["parameters"][PARAMETER]["acquisition"]["evidence"];
    let mut roots=serde_json::Map::new();
    for role in ROLES{
        if let Some(teacher)=[&current[role],&previous[role]].into_iter().find(|t|
            t["schema"]==marker&&t["mode"]==role&&learned(&t["sampleDigest"],evidence)){
            roots.insert(role.to_owned(),teacher.clone());
        }
    }
    Value::Object(roots)
}
pub(crate) fn inherited(current:&Value,previous:&Value,checkpoint:&Value)->Value{
    inherited_for(current,previous,checkpoint,crate::owned_geometry_hierarchy::MARKER)
}
pub(crate) fn inherited_articulated(current:&Value,previous:&Value,checkpoint:&Value)->Value{
    inherited_for(current,previous,checkpoint,crate::owned_geometry_articulated_hierarchy::MARKER)
}
pub(crate) fn eligible(current:&Value,previous:&Value,checkpoint:&Value)->bool{
    inherited(current,previous,checkpoint).as_object().is_some_and(|rows|ROLES.iter().all(|key|rows.contains_key(*key)))
}
pub(crate) fn eligible_articulated(current:&Value,previous:&Value,checkpoint:&Value)->bool{
    inherited_articulated(current,previous,checkpoint).as_object().is_some_and(|rows|ROLES.iter().all(|key|rows.contains_key(*key)))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn only_complete_original_bound_consumed_page_and_layout_become_witnesses()->Result<()>{
  let marker=crate::owned_geometry_hierarchy::MARKER;
  let mut observed=json!({"sampleDigest":"sample-root","evidence":["sample-root","original-root"],
    "preparation":[{"sourceObservation":{"modality":"geometry","claimsCanonicalTruth":false,"sha256":"original-root",
      "spatialObservation":{"originalSha256":"original-root","sourceUnmodified":true,"appearanceSurfaceTarget":{"actualOriginalDerived":true,
        "explicitReferenceDropout":true,"nativeHierarchy":{"schema":marker,"completeOriginalStaticGeometry":true,"mode":"page",
          "actualTarget":{"component":{"vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]},"requirements":{"component":"c"}}}}}}}]});
  let cp=json!({"parameters":{(PARAMETER):{"acquisition":{"evidence":["sample-root"]}}}});
  assert_eq!(actual_teacher(&observed,"native-surface",7,&cp)?.unwrap().0,"page");
  assert!(actual_teacher(&observed,"geometry",7,&cp)?.is_none());
  assert!(actual_teacher(&observed,"native-surface",7,&Value::Null)?.is_none());
  let h=&mut observed["preparation"][0]["sourceObservation"]["spatialObservation"]["appearanceSurfaceTarget"]["nativeHierarchy"];
  h["mode"]=json!("layout");h["actualTarget"]=json!({"parts":[{"name":"a"},{"name":"b"}],"materials":[{"id":"m"}]});
  assert_eq!(actual_teacher(&observed,"native-surface",8,&cp)?.unwrap().0,"layout");
  observed["preparation"][0]["sourceObservation"]["sha256"]=json!("forged");
  assert!(actual_teacher(&observed,"native-surface",8,&cp)?.is_none());
  Ok(())
 }
 #[test]fn publication_requires_both_actually_consumed_source_teachers(){
  let marker=crate::owned_geometry_hierarchy::MARKER;
  let layout=json!({"schema":marker,"mode":"layout","sampleDigest":"layout-root"});
  let page=json!({"schema":marker,"mode":"page","sampleDigest":"page-root"});
  let mut cp=json!({"parameters":{(PARAMETER):{"acquisition":{"evidence":["layout-root"]}}}});
  assert!(!eligible(&json!({"layout":layout,"page":page}),&Value::Null,&cp));
  cp["parameters"][PARAMETER]["acquisition"]["evidence"]=json!(["layout-root","page-root"]);
  assert!(eligible(&json!({"page":page}),&json!({"layout":layout}),&cp));
  assert!(!eligible(&json!({"page":page}),&json!({"layout":{"schema":marker,"mode":"direct-route","sampleDigest":"layout-root"}}),&cp));
 }
}
