//! Authored hierarchical Theme construction. A heavy atom is a local typed
//! connected subgraph of the *same* frozen atoms, not their co-occurrence,
//! an arbitrary label, or a replacement for their constituent meanings.
use super::{Budget,Result,Value,json,operative,map};
use std::collections::{BTreeMap,BTreeSet};

pub(super) const SCHEMA:&str="asterion.theme-molecular-construction/1";
pub(super) const SHARED_SCHEMA:&str="asterion.theme-molecular-construction/2";
fn ports(row:&Value)->Result<BTreeMap<String,String>>{
    row["ports"].as_object().filter(|v|v.len()>=2).ok_or("E_TYPE: molecular relationship ports")?.iter()
        .map(|(role,value)|Ok((role.clone(),value.as_str().filter(|v|!v.is_empty()).ok_or("E_REFERENT: exact atom port")?.to_owned()))).collect()
}
fn members(row:&Value)->Result<BTreeSet<String>>{Ok(ports(row)?.into_values().collect())}
fn fact(row:&Value)->Result<Value>{
    // Signed relation meaning, not the declaration's local name or the
    // realization object's identifier, determines a heavy component.
    Ok(json!({"semantic":row["semantic"],"type":row.get("type").or_else(||row.get("kind")).ok_or("E_TYPE: native relationship type")?,
        "ports":ports(row)?,"orders":row["orders"],"sceneEffect":row["sceneEffect"]}))
}
fn facts(rows:&[Value],b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut result=rows.iter().map(|row|{
        b.branch()?;fact(row)
    }).collect::<Result<Vec<_>>>()?;
    result.sort_by(|a,z|a.to_string().cmp(&z.to_string()));result.dedup();Ok(result)
}
fn connected(atoms:&BTreeSet<String>,rows:&[Value],b:&mut Budget<'_>)->Result<bool>{
    let edges=rows.iter().map(members).collect::<Result<Vec<_>>>()?;
    if edges.iter().any(|e|!e.is_subset(atoms)){return Ok(false);}
    let mut reached=atoms.first().cloned().into_iter().collect::<BTreeSet<_>>();
    loop{
        let old=reached.len();
        for edge in &edges{
            b.charge(edge.len()as u64+1,0)?;
            if !reached.is_disjoint(edge){reached.extend(edge.iter().cloned());}
        }
        if reached.len()==old{break;}
    }
    Ok(&reached==atoms)
}
#[derive(Clone)]
struct Group{digest:String,kind:String,atoms:BTreeSet<String>,relations:Vec<Value>}
fn group_signature(kind:&str,atoms:&BTreeSet<String>,rows:&[Value],b:&mut Budget<'_>)->Result<String>{
    operative::digest_metered("theme-heavy-atom-meaning/1",&json!({"type":kind,"members":atoms,"internalRelations":facts(rows,b)?}),&mut|n|b.charge(n,0))
}
/// Select one exact instance per required authored declaration. All actual
/// edges within the resulting constituent set become internal relationships;
/// there is no grouping when the selected relations do not connect it.
fn enumerate(kind:&str,options:&[Vec<usize>],relations:&[Value],at:usize,chosen:&mut Vec<usize>,
    groups:&mut BTreeMap<String,Group>,held:&mut u64,shared:bool,b:&mut Budget<'_>)->Result<()>{
    b.branch()?;
    if at==options.len(){
        let mut atoms=BTreeSet::new();
        for &i in chosen.iter(){atoms.extend(members(&relations[i])?);}
        if atoms.len()<2||!shared&&atoms.len()>3{return Ok(());}
        let mut inside=Vec::new();
        for row in relations{
            b.branch()?;
            if members(row)?.is_subset(&atoms){inside.push(row.clone());}
        }
        if !connected(&atoms,&inside,b)?{return Ok(());}
        let digest=group_signature(kind,&atoms,&inside,b)?;
        if !groups.contains_key(&digest){
            let bytes=crate::native_program::value_bytes(&json!(inside),b.limits.memory_bytes,0)?;
            *held=held.checked_add(bytes+512).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: eligible heavy atom constructions")?;
            groups.insert(digest.clone(),Group{digest,kind:kind.into(),atoms,relations:inside});
        }
        return Ok(());
    }
    for &i in &options[at]{
        b.branch()?;chosen.push(i);
        // Legacy signed studies preserve their historical bound. Shared
        // membership studies are bounded by actual work/retention instead.
        let admissible=if shared{true}else{
            let mut members_seen=BTreeSet::new();
            for &index in chosen.iter(){members_seen.extend(members(&relations[index])?);}
            members_seen.len()<=3
        };
        if admissible{enumerate(kind,options,relations,at+1,chosen,groups,held,shared,b)?;}
        chosen.pop();
    }
    Ok(())
}
pub(super) fn plan(authority:&Value,atoms:&[&str],relations:&[Value],b:&mut Budget<'_>)->Result<Option<Value>>{
    let definitions=&authority["heavyAtomRules"];if definitions.is_null(){return Ok(None);}
    let shared=match authority.get("componentMembership").and_then(Value::as_str){
        Some("shared")=>true,None|Some("exclusive")=>false,
        _=>return Err("E_TYPE: authored molecular component membership policy".into())
    };
    let definitions=map(definitions,b)?;
    let actual=atoms.iter().map(|s|(*s).to_owned()).collect::<BTreeSet<_>>();
    let mut groups=BTreeMap::<String,Group>::new();let mut held=0u64;
    let known=map(&authority["relations"],b)?;
    for (_,rule) in definitions{
        b.branch()?;
        let kind=operative::field(rule,"type")?;
        let required=rule["requiresRelations"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: heavy atom relation declaration roster")?;
        let mut options=Vec::new();let mut seen=BTreeSet::new();
        for declaration in required{
            let id=declaration.as_str().ok_or("E_REFERENT: heavy atom relation declaration")?;
            if !seen.insert(id)||!known.contains_key(id){return Err("E_REFERENT: distinct actual heavy atom relation declarations".into());}
            let choices=relations.iter().enumerate().filter(|(_,r)|r["declaration"]==id).map(|(i,_)|i).collect::<Vec<_>>();
            options.push(choices);
        }
        if options.iter().any(Vec::is_empty){continue;}
        if options.len()as u32>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: heavy atom relation binding depth".into());}
        options.sort_by_key(Vec::len);
        enumerate(kind,&options,relations,0,&mut Vec::new(),&mut groups,&mut held,shared,b)?;
    }
    if groups.is_empty(){return Ok(None);}
    let eligible=groups.len();
    let mut ordered=groups.into_values().collect::<Vec<_>>();
    // Retain every distinct admissible authored shared group; last-writer
    // ownership would silently conflate two different entity occurrences.
    // Legacy files without the policy keep their disjoint interpretation.
    ordered.sort_by(|a,z|z.atoms.len().cmp(&a.atoms.len()).then_with(||z.relations.len().cmp(&a.relations.len())).then_with(||a.digest.cmp(&z.digest)));
    let mut owner=BTreeMap::<String,String>::new();
    let mut heavy=serde_json::Map::new();
    for group in ordered{
        b.branch()?;
        if !shared&&group.atoms.iter().any(|atom|owner.contains_key(atom)){continue;}
        if !group.atoms.is_subset(&actual){return Err("E_INTEGRITY: heavy atom outside frozen selection".into());}
        let id=format!("heavy/{}",group.digest);
        if actual.contains(&id){return Err("E_IDENTITY: heavy atom identity collision".into());}
        for atom in &group.atoms{owner.insert(atom.clone(),id.clone());}
        heavy.insert(id.clone(),json!({"id":id,"type":group.kind,"members":group.atoms,"internalRelations":group.relations,
            "meaningDigest":group.digest}));
    }
    let mut components=actual.iter().filter(|id|!owner.contains_key(*id)).cloned().collect::<Vec<_>>();
    components.extend(heavy.keys().cloned());components.sort();
    let mut outer=Vec::new();
    for row in relations{
        b.branch()?;let atomic=ports(row)?;
        let mapped=if shared{
            // Exact internal relations were already retained in their entity.
            // Otherwise a signed atomic relation relates ordinary atoms;
            // it cannot select one shared component occurrence by guessing.
            if heavy.values().any(|group|group["internalRelations"].as_array().is_some_and(|rows|rows.contains(row))){continue;}
            for atom in atomic.values(){if !components.contains(atom){components.push(atom.clone());}}
            atomic.clone()
        }else{
            atomic.iter().map(|(role,atom)|(role.clone(),owner.get(atom).unwrap_or(atom).clone())).collect::<BTreeMap<_,_>>()
        };
        if mapped.values().collect::<BTreeSet<_>>().len()==1&&mapped!=atomic{continue;}
        let mut external=row.clone();external["ports"]=json!(mapped);external["atomPorts"]=json!(atomic);
        outer.push(external);
    }
    components.sort();components.dedup();
    let schema=if shared{SHARED_SCHEMA}else{SCHEMA};
    Ok(Some(json!({"schema":schema,"heavyAtoms":heavy,"molecule":{"hierarchySchema":schema,"components":components,"relations":outer},
        "eligibleHeavyAtoms":eligible,"partitionPolicy":if shared{"nonexclusive-source-bound-semantic-groups"}else{"deterministic-disjoint-semantic-groups"},"optimalPartitionProven":false,
        "distinctInterpretationEvidence":false})))
}
pub(super) struct Expanded{pub rows:Vec<Value>,pub groups:BTreeSet<String>}
/// Reopen actual hierarchical content, proving exact atom membership and
/// endpoint semantics before any independent scene effect can consume it.
pub(super) fn expanded(value:&Value,b:&mut Budget<'_>)->Result<Option<Expanded>>{
    let marker=&value["molecule"]["hierarchySchema"];
    if marker.is_null(){return Ok(None);}
    let shared=marker==SHARED_SCHEMA;
    if marker!=SCHEMA&&!shared{return Err("E_TYPE: native Theme molecule hierarchy".into());}
    let actual=map(&value["atoms"],b)?.keys().map(|s|(*s).to_owned()).collect::<BTreeSet<_>>();
    let heavy=map(&value["heavyAtoms"],b)?;
    let mut members_by_component=BTreeMap::<String,BTreeSet<String>>::new();
    let mut seen=BTreeSet::<String>::new();let mut groups=BTreeSet::<String>::new();
    let components=value["molecule"]["components"].as_array().ok_or("E_TYPE: hierarchical molecule components")?;
    let mut rows=Vec::new();
    for component in components{
        b.branch()?;let id=component.as_str().ok_or("E_REFERENT: molecule component")?;
        let roster=if actual.contains(id){BTreeSet::from([id.to_owned()])}else{
            let row=heavy.get(id).ok_or("E_REFERENT: hierarchical heavy atom")?;
            let kind=operative::field(row,"type")?;
            let roster=row["members"].as_array().ok_or("E_TYPE: actual heavy atom constituents")?.iter().map(|v|
                v.as_str().map(str::to_owned).ok_or_else(||"E_REFERENT: heavy atom constituent".into())).collect::<Result<BTreeSet<_>>>()?;
            if roster.len()<2||!shared&&roster.len()>3||row["members"].as_array().unwrap().len()!=roster.len()||!roster.is_subset(&actual){
                return Err("E_INTEGRITY: distinct frozen heavy atom constituents".into());}
            let internal=row["internalRelations"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: actual heavy atom relations")?;
            if !connected(&roster,internal,b)?{return Err("E_INCOMPLETE: actual connected heavy atom".into());}
            let digest=group_signature(kind,&roster,internal,b)?;
            if row["meaningDigest"]!=digest||!groups.insert(digest){return Err("E_INTEGRITY: exact heavy atom meaning".into());}
            rows.extend(internal.iter().cloned());roster
        };
        for atom in &roster{if !seen.insert(atom.clone())&&!shared{return Err("E_CONFLICT: atom belongs to more than one molecular component".into());}}
        if members_by_component.insert(id.to_owned(),roster).is_some(){return Err("E_CONFLICT: repeated molecular component".into());}
    }
    if seen!=actual||heavy.keys().any(|id|!members_by_component.contains_key(*id)){return Err("E_INCOMPLETE: hierarchical molecule does not account for its frozen atoms".into());}
    for row in value["molecule"]["relations"].as_array().ok_or("E_TYPE: outer molecule relations")?{
        b.branch()?;let component=ports(row)?;
        let atoms=row["atomPorts"].as_object().ok_or("E_TYPE: exact outer relation atom ports")?;
        if component.len()!=atoms.len()||component.values().collect::<BTreeSet<_>>().len()<2{
            return Err("E_CONFLICT: outer relationship must connect distinct actual molecular components".into());}
        for (role,id) in &component{
            let atom=atoms.get(role).and_then(Value::as_str).ok_or("E_REFERENT: exact outer relation endpoint")?;
            if !members_by_component.get(id).is_some_and(|members|members.contains(atom)){
                return Err("E_CONFLICT: outer relationship changed its constituent atom role".into());}
        }
        let mut flat=row.clone();flat["ports"]=json!(atoms);flat.as_object_mut().unwrap().remove("atomPorts");
        rows.push(flat);
    }
    Ok(Some(Expanded{rows,groups}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn atom(id:&str,role:&str)->Value{
        json!({"id":id,"name":id,"native":{"fragment":{"role":role},"sceneBinding":{"regionId":id,
            "boundsPath":format!("/props/{id}/bounds"),"scope":"image-plane","layout":"free-image-plane"}}})
    }
    fn relation(kind:&str,a:&str,z:&str,scene:Value,axis:&str)->Value{
        json!({"semantic":if axis=="time"{"causal"}else{"spatial"},"type":kind,
            "ports":{"source":{"requires":{"/fragment/role":a}},"target":{"requires":{"/fragment/role":z}}},
            "orders":[{"axis":axis,"before":"source","after":"target"}],"sceneEffect":scene})
    }
    #[test]fn nonexclusive_heavy_groups_preserve_large_and_shared_rosters_and_atomic_relations()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let edge=|id:&str,a:&str,z:&str|json!({"declaration":id,"type":id,"ports":{"source":a,"target":z}});
        let relations=vec![edge("ab","a","b"),edge("bc","b","c"),edge("cd","c","d"),
            edge("ce","c","e"),edge("de","d","e")];
        let policy=json!({"componentMembership":"shared","relations":{"ab":{},"bc":{},"cd":{},"ce":{},"de":{}},
            "heavyAtomRules":{"wide":{"type":"connected-frame","requiresRelations":["ab","bc","cd"]},
            "another":{"type":"attached-panel","requiresRelations":["ce"]}}});
        let hierarchy=plan(&policy,&["a","b","c","d","e"],&relations,&mut b)?.unwrap();
        assert_eq!(hierarchy["schema"],SHARED_SCHEMA);
        let heavy=hierarchy["heavyAtoms"].as_object().unwrap();
        assert_eq!(heavy.len(),2);
        assert!(heavy.values().any(|g|g["members"]==json!(["a","b","c","d"])));
        assert_eq!(heavy.values().filter(|g|g["members"].as_array().unwrap().contains(&json!("c"))).count(),2);
        assert!(hierarchy["molecule"]["relations"].as_array().unwrap().iter().any(|r|r["ports"]==json!({"source":"d","target":"e"})));
        let atoms=json!({"a":{"id":"a"},"b":{"id":"b"},"c":{"id":"c"},"d":{"id":"d"},"e":{"id":"e"}});
        let value=json!({"atoms":atoms,"heavyAtoms":hierarchy["heavyAtoms"],"molecule":hierarchy["molecule"]});
        super::super::validate(&value,&mut b)?;
        let reopened:Value=serde_json::from_slice(&serde_json::to_vec(&value)?)?;
        let original=expanded(&value,&mut b)?.unwrap();let restored=expanded(&reopened,&mut b)?.unwrap();
        assert_eq!(original.groups,restored.groups);assert_eq!(original.rows,restored.rows);
        assert!(restored.rows.iter().any(|r|r["type"]=="de"&&r["ports"]==json!({"source":"d","target":"e"})));
        let mut bad=reopened;let id=bad["heavyAtoms"].as_object().unwrap().keys().next().unwrap().clone();
        bad["heavyAtoms"][id]["members"].as_array_mut().unwrap().push(json!("undrawn"));
        assert!(super::super::validate(&bad,&mut b).is_err());
        Ok(())
    }
    #[test]fn same_frozen_authored_molecule_can_enact_two_learned_spatial_interpretations()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let selection=json!({"atoms":{"lamp":atom("lamp","light"),"wall":atom("wall","support"),"water":atom("water","liquid")}});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","requiredRelations":["mount","shine"],
            "relations":{"mount":relation("mounted","light","support",Value::Null,"horizontal"),
                "shine":relation("illuminates","light","liquid",json!({"schema":"asterion.theme-scene-effect/1",
                    "kind":"light-ratio","from":"source","to":"target","ratio":[0.8,1.5]}),"time")},
            "heavyAtomRules":{"fixture":{"type":"mounted-fixture","requiresRelations":["mount"]}}}});
        let mut plan=super::super::interpretations::interpretations(&method,&selection,1,&mut b)?.unwrap().remove(0);
        plan["operationalClosurePolicy"]=json!("strict-ordered-effects/3");
        let draft=|effect:Value|{
            let mut rows=plan["relations"].as_array().unwrap().clone();
            rows.iter_mut().find(|r|r["type"]=="illuminates").unwrap()["learnedSceneEffects"]=json!([effect]);
            // Additional independently proposed external relation must
            // survive authored heavy grouping, not be discarded.
            rows.push(json!({"type":"reflection-depth","ports":{"foreground":"wall","background":"water"}}));
            json!({"atoms":selection["atoms"],"scores":{"D":6},"heavyAtoms":{},"molecule":{
                "components":["lamp","wall","water"],"relations":rows},"sceneRealization":plan["sceneRealization"]})
        };
        let realized=|raw:Value,b:&mut Budget<'_>|->Result<Value>{
            let with_scene=super::super::materialize_learned_scene(&raw,&selection,&json!({"D":6}),b)?.unwrap();
            let grouped=super::super::materialize_authored_molecule_elaboration(&with_scene,&selection,&json!({"D":6}),&plan,b)?.unwrap();
            assert_eq!(grouped["sceneRealization"],plan["sceneRealization"]);
            assert_eq!(grouped["heavyAtoms"],plan["molecularConstruction"]["heavyAtoms"]);
            assert!(grouped["molecule"]["relations"].as_array().unwrap().iter().any(|r|r["type"]=="reflection-depth"));
            Ok(grouped)
        };
        let a=realized(draft(json!({"schema":"asterion.theme-scene-effect/1","kind":"align-y","from":"source","to":"target","maximumOffset":0.0})),&mut b)?;
        let z=realized(draft(json!({"schema":"asterion.theme-scene-effect/1","kind":"separate-y","from":"source","to":"target","minimum":0.12})),&mut b)?;
        let wa=super::super::interpretation_witness(&a,&plan,&mut b)?;
        let wz=super::super::interpretation_witness(&z,&plan,&mut b)?;
        assert_eq!(wa["authoredMolecularConstructionPreserved"],true);
        assert_eq!(wz["authoredSceneEffectsPreserved"],true);
        assert_ne!(wa["operationalInterpretation"]["effectiveMeaningDigest"],wz["operationalInterpretation"]["effectiveMeaningDigest"]);
        let native=json!({"props":{"lamp":{"bounds":[0.1,0.2,0.2,0.3]},"wall":{"bounds":[0.2,0.2,0.4,0.4]},
            "water":{"bounds":[0.65,0.5,0.85,0.7]}}});
        let pa=super::super::project_scene(&a,&native,&mut b)?.unwrap();
        let pz=super::super::project_scene(&z,&native,&mut b)?.unwrap();
        assert_eq!(pa["state"],"actual-source-bound-theme-realization");
        assert_eq!(pz["state"],"actual-source-bound-theme-realization");
        assert_eq!(pa["authoredAndLearnedSceneEffectsSolvedJointly"],true);
        assert_eq!(pz["learnedMolecularSceneEffects"],1);
        assert_ne!(pa["artworkObservation"]["regions"],pz["artworkObservation"]["regions"]);
        assert!(pa["artworkObservation"]["relations"].as_array().unwrap().iter().any(|r|r["kind"]=="align-y"));
        assert!(pz["artworkObservation"]["relations"].as_array().unwrap().iter().any(|r|r["kind"]=="separate-y"));
        let mut tampered=a.clone();
        let mut fields=tampered["learnedSceneRealization"]["effects"].as_object_mut().unwrap().values_mut();
        fields.next().unwrap()["maximumOffset"]=json!(0.9);
        assert!(super::super::validate(&tampered,&mut b).is_err());
        Ok(())
    }
    #[test]fn authored_heavy_atom_realizes_internal_contact_and_external_light_without_changing_original_atoms(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let selection=json!({"atoms":{"lamp":atom("lamp","light"),"wall":atom("wall","support"),"water":atom("water","liquid")}});
        let contact=json!({"schema":"asterion.theme-scene-effect/1","kind":"touch","from":"source","to":"target","touchAxis":"horizontal"});
        let lighting=json!({"schema":"asterion.theme-scene-effect/1","kind":"light-ratio","from":"source","to":"target","ratio":[1.2,3.]});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1",
            "requiredRelations":["mount","shine"],"relations":{
                "mount":relation("mounted","light","support",contact,"horizontal"),
                "shine":relation("illuminates","light","liquid",lighting,"time")},
            "heavyAtomRules":{"fixture":{"type":"mounted-light-fixture","requiresRelations":["mount"]},
                "alias":{"type":"mounted-light-fixture","requiresRelations":["mount"]}}}});
        let alternatives=super::super::interpretations::interpretations(&method,&selection,4,&mut b).unwrap().unwrap();
        assert_eq!(alternatives.len(),1);let plan=&alternatives[0];let hierarchy=&plan["molecularConstruction"];
        assert_eq!(hierarchy["eligibleHeavyAtoms"],1);assert_eq!(hierarchy["heavyAtoms"].as_object().unwrap().len(),1);
        assert_eq!(hierarchy["molecule"]["components"].as_array().unwrap().len(),2);
        let (id,group)=hierarchy["heavyAtoms"].as_object().unwrap().iter().next().unwrap();
        assert_eq!(group["members"],json!(["lamp","wall"]));assert_eq!(group["internalRelations"][0]["type"],"mounted");
        assert_eq!(hierarchy["molecule"]["relations"][0]["ports"]["source"],id.as_str());
        assert_eq!(hierarchy["molecule"]["relations"][0]["atomPorts"]["source"],"lamp");
        let value=json!({"atoms":selection["atoms"],"scores":{"D":6},"heavyAtoms":hierarchy["heavyAtoms"],
            "molecule":hierarchy["molecule"],"sceneRealization":plan["sceneRealization"]});
        super::super::validate_frozen(&value,&selection,&json!({"D":6}),&mut b).unwrap();
        // The ordinary learned creator can emit a complete flat graph.
        // Authored grouping is then enacted without regenerating the scene
        // or asking the learned decoder to reproduce local component IDs.
        let mut learned=json!({"atoms":selection["atoms"],"scores":{"D":6},"heavyAtoms":{},
            "molecule":{"components":["lamp","wall","water"],"relations":plan["relations"],"nativeScene":"retained"},
            "sceneRealization":plan["sceneRealization"],"learnedConstruction":{"palette":"unchanged"}});
        for edge in learned["molecule"]["relations"].as_array_mut().unwrap(){
            if edge["type"]=="mounted"{edge["learnedNote"]=json!({"actual":"preserved"});}
        }
        let enacted=super::super::materialize_authored_molecule(&learned,&selection,&json!({"D":6}),plan,&mut b).unwrap().unwrap();
        assert_eq!(enacted["learnedConstruction"],learned["learnedConstruction"]);
        assert_eq!(enacted["molecule"]["nativeScene"],"retained");
        assert_eq!(enacted["heavyAtoms"][id]["internalRelations"][0]["learnedNote"]["actual"],"preserved");
        let extra=learned["molecule"]["relations"][0].clone();
        learned["molecule"]["relations"].as_array_mut().unwrap().push(extra);
        assert!(super::super::materialize_authored_molecule(&learned,&selection,&json!({"D":6}),plan,&mut b).unwrap().is_none());
        let witness=super::super::interpretations::witness(&value,plan,&mut b).unwrap();
        assert_eq!(witness["authoredMolecularConstructionPreserved"],true);
        assert_eq!(witness["connected"],true);assert_eq!(witness["distinctAuthoredTypedRelations"],2);
        let native=json!({"props":{"lamp":{"bounds":[0.05,0.2,0.15,0.4]},"wall":{"bounds":[0.5,0.2,0.7,0.5]},
            "water":{"bounds":[0.7,0.4,0.9,0.7]}}});
        let actual=super::super::project_scene(&value,&native,&mut b).unwrap().unwrap();
        assert_eq!(actual["state"],"actual-source-bound-theme-realization");
        let regions=actual["artworkObservation"]["regions"].as_array().unwrap();
        let lamp=regions.iter().find(|r|r["id"]=="lamp").unwrap();
        let wall=regions.iter().find(|r|r["id"]=="wall").unwrap();
        assert!((wall["bounds"][0].as_f64().unwrap()-lamp["bounds"][2].as_f64().unwrap()).abs()<1e-8);
        let relations=actual["artworkObservation"]["relations"].as_array().unwrap();
        assert!(relations.iter().any(|r|r["kind"]=="touch"&&r["from"]=="lamp"&&r["to"]=="wall"));
        assert!(relations.iter().any(|r|r["kind"]=="light-ratio"&&r["from"]=="lamp"&&r["to"]=="water"));
        assert_eq!(actual["qualityAccepted"],false);
        // A broad heavy atom's existence is not permission to redirect its
        // exact external constituent from lamp to wall.
        let mut bad=value.clone();bad["molecule"]["relations"][0]["atomPorts"]["source"]=json!("wall");
        assert!(super::super::interpretations::witness(&bad,plan,&mut b).is_err());
        let mut lost=value.clone();lost["heavyAtoms"][id]["internalRelations"]=json!([]);
        assert!(super::super::validate(&lost,&mut b).is_err());
        let mut renamed=value.clone();let group=renamed["heavyAtoms"].as_object_mut().unwrap().remove(id).unwrap();
        let new_id="another-local-heavy-id";
        renamed["heavyAtoms"][new_id]=group;renamed["heavyAtoms"][new_id]["id"]=json!(new_id);
        for c in renamed["molecule"]["components"].as_array_mut().unwrap(){if c==id.as_str(){*c=json!(new_id);}}
        renamed["molecule"]["relations"][0]["ports"]["source"]=json!(new_id);
        let proof=super::super::interpretations::witness(&renamed,plan,&mut b).unwrap();
        assert_eq!(proof["structuralDigest"],witness["structuralDigest"]);
        assert_eq!(proof["heavyAtomMeanings"],witness["heavyAtomMeanings"]);
    }
}
