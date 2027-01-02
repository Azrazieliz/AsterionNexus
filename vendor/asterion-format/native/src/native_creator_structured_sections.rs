//! Same-original read-only structured source construction. Observation roles
//! are actual original field addresses, not invented independent examples.
//! Each local proposal must be a complete acquired typed decode of its own
//! field. Only exact source correspondence permits a complete combined
//! *unaccepted* proposal; this is not semantic invention or admission.
use super::*;

const SCHEMA:&str="asterion.creator-structured-section/1";
struct Source<'a>{row:&'a Value,root:&'a str,profile:&'a str,domain:&'static str,observations:&'a Vec<Value>}
fn source<'a>(context:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Source<'a>>>{
    let task=&context["task"];let objective=&task["objective"];let constraints=&objective["constraints"];
    if task.get("structuredConstructionScope").is_some()||constraints["ownerWrite"]!=false||constraints["canonicalWrite"]!=false{return Ok(None)}
    let Some(profile)=objective["goals"]["profile"].as_str()else{return Ok(None)};
    let domain=match profile{"K01"=>"character","K02"=>"methodology","K03"=>"theme","K04"=>"style","K05"=>"artist","K06"=>"motion",_=>return Ok(None)};
    let Some(row)=task["evidence"].as_array().filter(|r|r.len()==1).and_then(|r|r.first())else{return Ok(None)};
    if row["sourceKind"]!="authorized-read-only-structured-source"||row.get("native").is_some(){return Ok(None)}
    let Some(root)=row["root"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')))else{return Ok(None)};
    if row["sha256"]!=root||row["sourceRoot"]!=root{return Ok(None)}
    // Unknown evidence fields may carry dependencies or provenance not
    // covered by this simple addressable-source projection. Do not split it.
    if row.as_object().is_none_or(|v|v.keys().any(|k|!matches!(k.as_str(),"root"|"sha256"|"sourceRoot"|"sourceKind"|"observations"))){return Ok(None)}
    let Some(observations)=row["observations"].as_array().filter(|r|r.len()>1)else{return Ok(None)};
    let mut roles=BTreeSet::new();
    for observation in observations{
        b.charge(1,c)?;
        let Some(role)=observation["observedRole"].as_str().filter(|v|!v.is_empty())else{return Ok(None)};
        if observation.as_object().is_none_or(|m|m.len()!=2||!m.contains_key("value"))||!roles.insert(role){return Ok(None)}
    }
    Ok(Some(Source{row,root,profile,domain,observations}))
}
fn digest<T:AsRef<str>>(scope:T,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    crate::operative::digest_metered(scope.as_ref(),value,&mut|n|b.charge(n,c))
}
fn proof(s:&Source,i:usize,roster:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let row=&s.observations[i];let role=row["observedRole"].as_str().unwrap();
    Ok(json!({"schema":SCHEMA,"sourceRoot":s.root,"profile":s.profile,"originalObservationIndex":i,
        "originalObservationCount":s.observations.len(),"observedRole":role,"originalPointer":format!("/task/evidence/0/observations/{i}"),
        "proposalPointer":path_to(&format!("/data/{}",s.domain),role),"originalObservationDigest":digest("creator-structured-original-observation/1",row,b,c)?,
        "originalObservationRosterDigest":roster,"independentOriginal":false}))
}
fn patch(s:&Source,i:usize,proof:&Value)->Value{
    let mut row=s.row.clone();row["observations"]=json!([s.observations[i]]);
    // Full address/digest receipt stays beside the modeled context, avoiding
    // repeating opaque hash strings in every acquired source input.
    json!({"evidence":[row],"structuredConstructionScope":{"observedRole":proof["observedRole"],
        "originalObservationIndex":i,"originalObservationCount":s.observations.len(),"completeOriginalRetainedForGrounding":true,
        "mode":"exact-read-only-section-projection","canonicalWrite":false}})
}
pub(super) fn partition_structured(context:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(s)=source(context,b,c)?else{return Ok(None)};
    let full=token_count(context,tokenizer,b,c)?;if full<=trained{return Ok(None)}
    let roster=digest("creator-structured-original-observation-roster/1",&s.row["observations"],b,c)?;
    let mut groups=Vec::new();let mut maximum=0;
    for i in 0..s.observations.len(){
        let receipt=proof(&s,i,&roster,b,c)?;let local=patch(&s,i,&receipt);
        let actual=b.with_live_scope(|b|{
            let extent=crate::native_program::value_bytes(context,b.max_bytes,0)?;
            b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: structured section context")?)?;
            let mut projected=context.clone();for(k,v)in local.as_object().unwrap(){projected["task"][k]=v.clone();}
            token_count(&projected,tokenizer,b,c)
        })?;
        maximum=maximum.max(actual);
        let extent=crate::native_program::value_bytes(&local,b.max_bytes,0)?;b.reserve(extent.checked_add(1024).ok_or("E_LIMIT: structured section partition")?)?;
        groups.push(json!({"roots":[s.root],"taskPatch":local,"partitionReceipt":receipt,"actualContextTokenCount":actual}));
    }
    if maximum>=full{return Ok(None)}
    Ok(Some(json!({"groups":groups,"sourceRoots":[s.root],"partitioned":true,"fullTokenCount":full,"maximumLocalTokenCount":maximum,
        "trainedContextSlots":trained,"sameOriginalStructuredSectionPartition":true,"completeOriginalRetained":true})))
}
// Only the already selected section's structural address constrains the
// grammar. No observed source scalar, value or expected answer is copied.
pub(super) fn section_schema(schema:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let task=&context["task"];let Some(scope)=task.get("structuredConstructionScope")else{return Ok(schema.clone())};
    let objective=&task["objective"];let constraints=&objective["constraints"];
    let row=task["evidence"].as_array().filter(|v|v.len()==1).and_then(|v|v.first()).ok_or("E_EVIDENCE: structured section source")?;
    let observation=row["observations"].as_array().filter(|v|v.len()==1).and_then(|v|v.first()).ok_or("E_EVIDENCE: structured section observation")?;
    let role=observation["observedRole"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: structured section role")?;
    let root=row["root"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')))
        .ok_or("E_EVIDENCE: exact structured section source root")?;
    if observation.as_object().is_none_or(|m|m.len()!=2||!m.contains_key("value")){return Err("E_EVIDENCE: exact structured section observation field".into())}
    let index=scope["originalObservationIndex"].as_u64().ok_or("E_EVIDENCE: structured section ordinal")?;
    let count=scope["originalObservationCount"].as_u64().ok_or("E_EVIDENCE: structured section count")?;
    if scope["mode"]!="exact-read-only-section-projection"||scope["observedRole"]!=role||count<2||index>=count||
        scope["completeOriginalRetainedForGrounding"]!=true||scope["canonicalWrite"]!=false||constraints["ownerWrite"]!=false||constraints["canonicalWrite"]!=false||
        row["sourceKind"]!="authorized-read-only-structured-source"||row["sha256"]!=root||row["sourceRoot"]!=root||
        schema["semanticBlueprintTree"]!=true||schema["properties"]["derivative"]["const"]!=objective["goals"]["profile"]{
        return Err("E_EVIDENCE: exact read-only structured section scope".into())
    }
    let domain=schema["knowledgeDomain"].as_str().ok_or("E_MODEL: structured section domain")?;
    let extent=crate::native_program::value_bytes(schema,b.max_bytes,0)?;b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: structured section grammar")?)?;
    b.charge(extent.div_ceil(8)+role.len()as u64+1,c)?;
    let object=|keys:&[&str]|json!({"type":"object","properties":{"o":{"type":"array","minItems":keys.len(),"maxItems":keys.len(),
        "prefixItems":keys.iter().map(|key|json!({"const":key})).collect::<Vec<_>>()}}});
    let mut result=schema.clone();result["properties"]["nodes"]["prefixItems"]=json!([object(&["data","derivative"]),object(&[domain]),object(&[role])]);
    Ok(result)
}
/// Versioned scoped output-type contract. Older signed V1 instructions
/// retain address-only grammar. A generic caller may declare the structural
/// type at an exact role independently of its semantic source value; unknown
/// roles remain unconstrained. No source observation value or target tree is
/// examined to choose this type (including object keys, counts or literals).
pub(super) fn section_schema_v2(schema:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=section_schema(schema,context,b,c)?;
    let task=&context["task"];let Some(scope)=task.get("structuredConstructionScope")else{return Ok(result)};
    let objective=&task["objective"];let Some(contract)=objective["constraints"].get("structuredOutputTypes")else{return Ok(result)};
    if contract.as_object().is_none_or(|v|v.len()!=3)||contract["schema"]!="asterion.creator-structured-output-types/1"||
        contract["profile"]!=objective["goals"]["profile"]{
        return Err("E_SCHEMA: exact scoped Creator output-type contract".into())
    }
    let fields=contract["fields"].as_object().filter(|v|!v.is_empty()).ok_or("E_SCHEMA: scoped Creator output fields")?;
    let tag=|kind:&str|match kind{"object"=>Some("o"),"array"=>Some("a"),"string"=>Some("s"),"integer"=>Some("i"),
        "number"=>Some("n"),"boolean"=>Some("b"),"null"=>Some("z"),_=>None};
    for (field,kind) in fields{
        b.charge(field.len() as u64+1,c)?;
        if field.trim().is_empty()||kind.as_str().and_then(tag).is_none(){return Err("E_SCHEMA: declared Creator output field type".into())}
    }
    let role=scope["observedRole"].as_str().ok_or("E_SCHEMA: scoped Creator output role")?;
    let Some(kind)=fields.get(role)else{return Ok(result)};
    let expected=tag(kind.as_str().unwrap()).unwrap();
    let node=&schema["properties"]["nodes"];
    // Intersect the independently declared type with the *actual* signed
    // compiler grammar. Do not invent a fresh unconstrained field schema or
    // weaken its string/numeric/array bounds.
    let choices=node["items"]["oneOf"].as_array().ok_or("E_SCHEMA: existing compact Creator node alternatives")?;
    let mut matches=choices.iter().filter(|choice|choice["type"]=="object"&&choice["properties"].as_object()
        .is_some_and(|properties|properties.len()==1&&properties.contains_key(expected)));
    let selected=matches.next().ok_or("E_SCHEMA: declared Creator output type conflicts with compiler grammar")?;
    if matches.next().is_some(){return Err("E_SCHEMA: ambiguous compact Creator type".into())}
    let prefix=node["prefixItems"].as_array().ok_or("E_SCHEMA: existing compact Creator prefix")?;
    if prefix.len()>4||prefix.get(3).is_some_and(|existing|existing!=selected){return Err("E_SCHEMA: conflicting Creator field prefix".into())}
    // Previously constrained address children must remain exact. The root
    // prefix is narrowed by V1 to the same three known structural rows.
    let rows=result["properties"]["nodes"]["prefixItems"].as_array().ok_or("E_SCHEMA: scoped Creator address prefix")?;
    for i in 1..prefix.len().min(3){if prefix[i]!=rows[i]{return Err("E_SCHEMA: conflicting Creator address contract".into())}}
    let min=node["minItems"].as_u64().unwrap_or(0).max(4);
    if node["maxItems"].as_u64().is_none_or(|max|max<min){return Err("E_SCHEMA: declared Creator type exceeds compiler extent".into())}
    let extent=crate::native_program::value_bytes(selected,b.max_bytes,0)?;b.reserve(extent.checked_add(64).ok_or("E_LIMIT: typed Creator field schema")?)?;
    b.charge(extent.div_ceil(8)+1,c)?;
    result["properties"]["nodes"]["prefixItems"].as_array_mut().ok_or("E_SCHEMA: scoped Creator type prefix")?.push(selected.clone());
    result["properties"]["nodes"]["minItems"]=json!(min);
    Ok(result)
}
fn structural_empty(root:&Value)->bool{
    root.as_object().is_some_and(|m|m.len()==11)&&["assertions","mechanisms","objects","relations","uncertainty"].iter().all(|k|root[*k]==json!([]))&&
        ["content","discovery","exports","operations"].iter().all(|k|root[*k]==json!({}))
}
fn incomplete(reason:&str,section:&Value,validated:&[Value])->Value{
    let mut result=miss(reason,json!({"section":section,"validatedSectionReceipts":validated,"sameOriginal":true,"canonicalWrite":false}));
    result["bounded_search"]["composition"]["structuredSections"]=json!(true);result
}
pub(super) fn compose_structured(fragments:&Value,expected:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let s=source(context,b,c)?.ok_or("E_INTEGRITY: exact structured source required")?;
    let parts=rows(fragments)?;
    if expected!=&json!([s.root])||parts.len()!=s.observations.len(){return Err("E_INTEGRITY: complete structured section roster".into())}
    let roster=digest("creator-structured-original-observation-roster/1",&s.row["observations"],b,c)?;
    // Validate all receipt addresses first: never accept a reordered,
    // duplicate or truncated roster even if its first decoder is incomplete.
    let mut expected_receipts=Vec::new();
    for(i,part)in parts.iter().enumerate(){
        let exact=proof(&s,i,&roster,b,c)?;
        if part["roots"]!=json!([s.root])||part["partitionReceipt"]!=exact{return Err("E_INTEGRITY: structured section receipt".into())}
        expected_receipts.push(exact);
    }
    let mut combined:Option<Value>=None;let mut validated=Vec::new();
    for(i,part)in parts.iter().enumerate(){
        b.charge(1,c)?;let exact=&expected_receipts[i];let decoded=&part["decoded"];
        let Some(values)=decoded["values"].as_array().filter(|rows|decoded["complete"]==true&&rows.len()==1)else{
            return Ok(incomplete("unresolved-structured-section-frontier",exact,&validated))
        };
        let tree=&values[0]["value"];
        let extent=crate::native_program::value_bytes(tree,b.max_bytes,0)?;b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: structured section typed readback")?)?;
        let Ok(material)=creator_tree::materialize_proposal(tree)else{return Ok(incomplete("invalid-structured-section-tree",exact,&validated))};
        let role=s.observations[i]["observedRole"].as_str().unwrap();
        let field=&material["data"][s.domain];
        // This is an exact-source projection objective only. Do not silently
        // discard extra observations, identities or executable mechanisms.
        if material["derivative"]!=s.profile||!structural_empty(&material)||
            material["data"].as_object().is_none_or(|v|v.len()!=1)||field.as_object().is_none_or(|v|v.len()!=1)||
            field.get(role)!=s.observations[i].get("value"){
            return Ok(incomplete("structured-section-source-disagreement",exact,&validated))
        }
        let receipt=json!({"section":exact,"typedProposalDigest":digest("creator-structured-section-typed-proposal/1",tree,b,c)?,
            "decodePolicy":decoded["decode_policy"],"sourceFieldExact":true,"canonicalWrite":false,"independentlyAccepted":false});
        b.reserve(crate::native_program::value_bytes(&receipt,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: structured section receipt")?)?;
        validated.push(receipt);
        if let Some(full)=&mut combined{full["data"][s.domain][role]=field[role].clone();}else{combined=Some(material);}
    }
    let combined=combined.ok_or("E_INTEGRITY: empty structured section proposal")?;
    let extent=crate::native_program::value_bytes(&combined,b.max_bytes,0)?;b.reserve(extent.checked_mul(6).ok_or("E_LIMIT: complete structured section tree")?)?;
    let typed=creator_tree::type_proposal(&combined)?;
    if creator_tree::materialize_proposal(&typed)?!=combined{return Err("E_INTEGRITY: combined structured section readback".into())}
    let composition=json!({"state":"exactly-composed-same-original-structured-sections","sourceRoots":[s.root],"fragmentReceipts":validated,
        "sameOriginal":true,"independentOriginals":false,"completeObservedFieldCoverage":true,"canonicalWrite":false,"independentlyAccepted":false});
    Ok(json!({"complete":true,"values":[{"value":typed,"composition":composition}],"decode_policy":"same-original-structured-section-composition/1",
        "bounded_search":{"composition":composition}}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_tokenizer_reduces_same_original_structured_context_without_losing_observations()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let tokenizer=json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]});
        let root="a".repeat(64);let observed=json!([{"observedRole":"surface","value":{"notion":"木".repeat(256)}},
            {"observedRole":"connection","value":{"notion":"φ".repeat(384)}},{"observedRole":"layout","value":["text".repeat(160),null]}]);
        let context=json!({"task":{"objective":{"goals":{"profile":"K03"},"constraints":{"canonicalWrite":false,"ownerWrite":false}},
            "evidence":[{"root":root,"sha256":root,"sourceRoot":root,"sourceKind":"authorized-read-only-structured-source","observations":observed}]}});
        let plan=partition_structured(&context,&tokenizer,400,&mut b,&c)?.unwrap();
        assert_eq!(plan["sourceRoots"],json!([root]));assert_eq!(plan["partitioned"],true);
        assert!(plan["maximumLocalTokenCount"].as_u64().unwrap()<plan["fullTokenCount"].as_u64().unwrap());
        let groups=rows(&plan["groups"])?;let mut recovered=Vec::new();
        for (i,group)in groups.iter().enumerate(){assert_eq!(group["roots"],json!([root]));
            assert_eq!(group["partitionReceipt"]["originalObservationIndex"],i);assert_eq!(group["partitionReceipt"]["independentOriginal"],false);
            let item=&group["taskPatch"]["evidence"][0]["observations"][0];recovered.push(item.clone());}
        assert_eq!(json!(recovered),observed);
        let mut malformed=context.clone();malformed["task"]["evidence"][0]["observations"][1]["observedRole"]=json!("surface");
        assert!(partition_structured(&malformed,&tokenizer,400,&mut b,&c)?.is_none());Ok(())
    }
    #[test]fn explicit_scoped_output_types_constrain_actual_compiler_grammar_without_held_value()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let variants=[("object","o",json!({"type":"array","items":{"type":"string","maxLength":20},"maxItems":16})),
            ("array","a",json!({"type":"integer","minimum":0,"maximum":16})),("string","s",json!({"type":"string","maxLength":20})),
            ("integer","i",json!({"type":"integer"})),("number","n",json!({"type":"number"})),
            ("boolean","b",json!({"type":"boolean"})),("null","z",json!({"type":"null"}))];
        let alternatives=variants.iter().map(|(_,tag,rule)|json!({"type":"object","properties":{(*tag):rule}})).collect::<Vec<_>>();
        // Independent profiles/roles never require one named methodology or
        // access to the observed value. Test deliberately conflicting source
        // values; the declared structural type stays identical. A later exact
        // source-grounding comparison must still reject mismatched values.
        for (profile,domain) in [("K02","methodology"),("K05","artist"),("K06","motion")]{
            let root="a".repeat(64);let source=json!({"task":{"objective":{"goals":{"profile":profile},"constraints":{"canonicalWrite":false,"ownerWrite":false}},
                "evidence":[{"root":root,"sha256":root,"sourceRoot":root,"sourceKind":"authorized-read-only-structured-source","observations":[
                    {"observedRole":"unfamiliar-role","value":"never-copy-this-source-value"},{"observedRole":"other","value":null}]}]}});
            let data=super::source(&source,&mut b,&c)?.unwrap();let roster=digest("creator-structured-original-observation-roster/1",&data.row["observations"],&mut b,&c)?;
            let r=proof(&data,0,&roster,&mut b,&c)?;let local=patch(&data,0,&r);let mut scope=source.clone();
            for(k,v)in local.as_object().unwrap(){scope["task"][k]=v.clone();}
            let base=json!({"semanticBlueprintTree":true,"compactNativeTree":true,"knowledgeDomain":domain,"type":"object","properties":{
                "derivative":{"const":profile},"nodes":{"type":"array","items":{"oneOf":alternatives},"minItems":3,"maxItems":64,"prefixItems":[]}}});
            let legacy=section_schema(&base,&scope,&mut b,&c)?;assert_eq!(legacy,section_schema_v2(&base,&scope,&mut b,&c)?);
            for (i,(kind,tag,_)) in variants.iter().enumerate(){
                scope["task"]["objective"]["constraints"]["structuredOutputTypes"]=json!({"schema":"asterion.creator-structured-output-types/1","profile":profile,"fields":{"unfamiliar-role":kind}});
                let typed=section_schema_v2(&base,&scope,&mut b,&c)?;
                assert_eq!(typed["properties"]["nodes"]["prefixItems"][3],alternatives[i]);assert_eq!(typed["properties"]["nodes"]["minItems"],4);
                assert!(!typed.to_string().contains("never-copy-this-source-value"));
                let mut other=scope.clone();other["task"]["evidence"][0]["observations"][0]["value"]=json!({"not-a-target":1.0});
                assert_eq!(typed,section_schema_v2(&base,&other,&mut b,&c)?);
                let values=[json!({"o":[]}),json!({"a":0}),json!({"s":"different"}),json!({"i":9}),json!({"n":3.25}),json!({"b":true}),json!({"z":null})];
                for (j,value) in values.iter().enumerate(){
                    let candidate=json!({"derivative":profile,"nodes":[{"o":["data","derivative"]},{"o":[domain]},{"o":["unfamiliar-role"]},value,{"s":profile}]});
                    assert_eq!(crate::owned_decode::valid(&candidate,&typed),i==j,"declared {kind} compact tag {tag} vs alternative {j}");
                }
            }
            scope["task"]["objective"]["constraints"]["structuredOutputTypes"]=json!({"schema":"asterion.creator-structured-output-types/1","profile":profile,"fields":{"other":"object"}});
            assert_eq!(legacy,section_schema_v2(&base,&scope,&mut b,&c)?);
            scope["task"]["objective"]["constraints"]["structuredOutputTypes"]["fields"]=json!({"unfamiliar-role":"object"});
            let mut conflict=base.clone();conflict["properties"]["nodes"]["items"]["oneOf"]=json!([alternatives[1]]);
            assert!(section_schema_v2(&conflict,&scope,&mut b,&c).is_err());
            conflict=base.clone();conflict["properties"]["nodes"]["maxItems"]=json!(3);
            assert!(section_schema_v2(&conflict,&scope,&mut b,&c).is_err());
            scope["task"]["objective"]["constraints"]["structuredOutputTypes"]["profile"]=json!("bad-profile");
            assert!(section_schema_v2(&base,&scope,&mut b,&c).is_err());
            // V1 remains unchanged even when a new caller supplies a map.
            assert_eq!(legacy,section_schema(&base,&scope,&mut b,&c)?);
        }Ok(())
    }
    #[test]fn structured_sections_preserve_types_scope_and_complete_actual_roster()->Result<()>{
        let root="1".repeat(64);let context=json!({"task":{"objective":{"goals":{"profile":"K02"},"constraints":{"ownerWrite":false,"canonicalWrite":false}},
            "evidence":[{"root":root,"sha256":root,"sourceRoot":root,"sourceKind":"authorized-read-only-structured-source","observations":[
                {"observedRole":"controls/precision","value":{"ratio":1.0,"unknown":null}},
                {"observedRole":"selection","value":["a","b",false]}]}]}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);let s=source(&context,&mut b,&c)?.unwrap();
        let roster=digest("creator-structured-original-observation-roster/1",&s.row["observations"],&mut b,&c)?;
        let proposal=|i:usize,value:Value|{let role=s.observations[i]["observedRole"].as_str().unwrap();creator_tree::type_proposal(&json!({
            "data":{"methodology":{(role):value}},"derivative":"K02","assertions":[],"mechanisms":[],"objects":[],"relations":[],"uncertainty":[],"content":{},"discovery":{},"exports":{},"operations":{}}))};
        let mut fragments=Vec::new();for i in 0..2{let receipt=proof(&s,i,&roster,&mut b,&c)?;
            let local=patch(&s,i,&receipt);assert_eq!(local["evidence"][0]["observations"],json!([s.observations[i]]));
            let mut projected=context.clone();for(k,v)in local.as_object().unwrap(){projected["task"][k]=v.clone();}
            let base=json!({"semanticBlueprintTree":true,"knowledgeDomain":"methodology","properties":{"derivative":{"const":"K02"},"nodes":{"prefixItems":[]}}});
            let grammar=section_schema(&base,&projected,&mut b,&c)?;
            assert_eq!(grammar["properties"]["nodes"]["prefixItems"][2]["properties"]["o"]["prefixItems"][0]["const"],s.observations[i]["observedRole"]);
            assert!(!grammar.to_string().contains("ratio"));
            fragments.push(json!({"roots":[root],"partitionReceipt":receipt,"decoded":{"complete":true,"decode_policy":"fixture-real-wire",
                "values":[{"value":proposal(i,s.observations[i]["value"].clone())?}]}}));}
        let expected=json!([root]);let composed=compose_structured(&json!(fragments),&expected,&context,&mut b,&c)?;
        assert_eq!(composed["complete"],true);let result=creator_tree::materialize_proposal(&composed["values"][0]["value"])?;
        assert_eq!(result["data"]["methodology"]["controls/precision"]["ratio"].as_f64(),Some(1.0));
        assert!(result["data"]["methodology"]["controls/precision"]["ratio"].is_f64());
        assert_eq!(result["data"]["methodology"]["selection"],json!(["a","b",false]));
        assert_eq!(composed["values"][0]["composition"]["independentOriginals"],false);
        assert_eq!(composed["values"][0]["composition"]["independentlyAccepted"],false);
        let mut wrong=fragments.clone();wrong[0]["decoded"]["values"][0]["value"]=proposal(0,json!({"ratio":1,"unknown":null}))?;
        assert_eq!(compose_structured(&json!(wrong),&expected,&context,&mut b,&c)?["complete"],false);
        let mut incomplete_rows=fragments.clone();incomplete_rows[1]["decoded"]["complete"]=json!(false);
        let incomplete=compose_structured(&json!(incomplete_rows),&expected,&context,&mut b,&c)?;
        assert_eq!(incomplete["complete"],false);assert_eq!(incomplete["values"],json!([]));
        let mut swapped=fragments.clone();swapped.swap(0,1);assert!(compose_structured(&json!(swapped),&expected,&context,&mut b,&c).is_err());
        let mut owner_write=context.clone();owner_write["task"]["objective"]["constraints"]["ownerWrite"]=json!(true);
        assert!(source(&owner_write,&mut b,&c)?.is_none());Ok(())
    }
}
