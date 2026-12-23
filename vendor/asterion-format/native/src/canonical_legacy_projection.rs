//! Direct reconciliation of the retained Fusion JSON field conventions.
//! This operates on verified raw origins inside the existing K07 stage,
//! not an external taxonomy service. Owner-defined namespace definitions
//! still control scopes, semantics, relation roles, and new allocation.
use super::*;

const TAG_FIELDS:&[&str]=&["attribute","category","parent_tag","parent_tag_id","parent_id","parent_species_id","species_parent_id",
    "parent_action","parent_outfit","parent_weapon","related_species","primary_eye_state","primary_mouth_state","verified",
    "species_rules","species_trait_requirements","species_trait_requirement","trait_requirement","tag_scope","scope","applies_to",
    "definition","description","recognition_rule","recognition_rules","recognition_profile","recognition_profile_json"];
// The owner rejected the abandoned workbook's manual classifications.
// Only witnessed roster fields cross into the native Character registry.
const CH_FIELDS:&[&str]=&["primary_series_code","series_code","parent_character_id","identity_group_id","entry_type",
    "base_character_id","transformation","transformation_id","transformation_of","workbook_relationship_target",
    "workbook_relationship_type","authorized_selection","selection_status","roster_decision"];
const CH_PAYLOAD_FIELDS:&[&str]=&["canonicalId","identity","canonicalName","locale","scope","aliases","relationships","lifecycle"];

// These fallback pairs come from the historical ReferenceKnowledgeImporter,
// not inferred namespace rules. A correction that names one side updates
// that logical relation; the older alternative cannot defeat the correction.
const CHARACTER_FALLBACKS:&[(&str,&str,&str)]=&[("primary_series_code","series_code","primary-series")];

const TAG_PARENT_FIELDS:&[&str]=&["parent_tag","parent_tag_id","parent_id","parent_species_id",
    "species_parent_id","parent_action","parent_outfit","parent_weapon"];

fn write_exact(target:&mut Value,key:&str,source:&Value)->Result<()>{
    let object=target.as_object_mut().ok_or("E_SCHEMA: native legacy projection target")?;
    if let Some(value)=object.get(key){
        if value!=source{return Err(format!("E_INTEGRITY: native projection contradicts authoritative legacy field {key}").into());}
    }else{object.insert(key.to_owned(),source.clone());}Ok(())
}
fn latest(entry:&Value,kind:&str,budget:&RefCell<&mut Budget<'_>>)->Result<Value>{
    let origins=entry["legacyOrigins"].as_array().ok_or("E_EVIDENCE: independently verified legacy origins")?;
    let mut fields=serde_json::Map::new();
    for origin in origins{
        let record=origin["record"].as_object().ok_or("E_SCHEMA: exact original or correction row")?;
        let size=crate::native_program::value_bytes(&origin["record"],budget.borrow().limits.memory_bytes,0)?;
        budget.borrow_mut().charge(size.div_ceil(16)+1,0)?;
        // Some historical rows store metadata as serialized JSON, while
        // direct archive rows can carry an object. Retain the original
        // spelling and reconcile only a single strict, verified object.
        let mut row=match record.get("metadata_json"){
            None|Some(Value::Null)=>serde_json::Map::new(),
            Some(Value::Object(meta))=>meta.clone(),
            Some(Value::String(meta))=>{
                budget.borrow_mut().charge((meta.len() as u64).div_ceil(8)+1,0)?;
                super::legacy::parse(meta.as_bytes())?.as_object().cloned()
                    .ok_or("E_SCHEMA: embedded legacy metadata JSON must be an object")?
            },
            _=>return Err("E_SCHEMA: legacy metadata_json has no admitted object representation".into()),
        };
        let names=["canonical_name","canonicalName","canonical_title","character_name"];
        // The independent origin check uses the authoritative name on the
        // actual row, not incidental display names inside metadata.
        for key in names{row.remove(key);}
        if kind=="character"{row.remove("name");}
        row.extend(record.iter().map(|(key,value)|(key.clone(),value.clone())));
        if kind=="character"{
            for &(preferred,fallback,_) in CHARACTER_FALLBACKS{
                if row.contains_key(preferred)||row.contains_key(fallback){
                    fields.remove(preferred);fields.remove(fallback);
                }
            }
        }
        if kind=="tag"&&TAG_PARENT_FIELDS.iter().any(|key|row.contains_key(*key)){
            for &key in TAG_PARENT_FIELDS{fields.remove(key);}
        }
        let name=names.iter()
            .find_map(|key|row.get(*key).and_then(Value::as_str))
            .or_else(||if kind=="character"{row.get("name").and_then(Value::as_str)}else{None}).map(str::to_owned);
        fields.extend(row);
        if let Some(name)=name{fields.insert("canonical_name".into(),json!(name));}
    }
    Ok(Value::Object(fields))
}

fn names(source:&Value,payload:&mut Value,series:bool)->Result<()>{
    let name=source["canonical_name"].as_str().or_else(||source["canonicalName"].as_str())
        .or_else(||source["canonical_title"].as_str()).or_else(||source["character_name"].as_str());
    if let Some(name)=name{write_exact(payload,if series{"canonical_name"}else{"canonicalName"},&json!(name))?;}
    Ok(())
}
fn bool_value(value:&Value)->Result<bool>{
    if let Some(value)=value.as_bool(){return Ok(value);}
    match value.as_str(){
        Some("Yes"|"yes"|"true")=>Ok(true),Some("No"|"no"|"false")=>Ok(false),
        _=>Err("E_SCHEMA: unsupported historical verification value; explicit owner correction required".into()),
    }
}
fn missing(value:&str)->bool{matches!(value,""|"/"|"0")}
fn ids(value:&Value)->Result<Vec<String>>{
    if value.is_null(){return Ok(Vec::new());}
    let mut result=Vec::new();
    if let Some(value)=value.as_str(){
        if !missing(value){result.push(value.to_owned());}
    }else if let Some(values)=value.as_array(){
        for value in values{
            let value=value.as_str().ok_or("E_SCHEMA: exact legacy canonical identity list")?;
            if !missing(value){result.push(value.to_owned());}
        }
    }else{return Err("E_SCHEMA: canonical identity or identity list".into());}
    if result.len()>MAX_LINKS{return Err("E_RESOURCE: legacy identity list extent".into());}Ok(result)
}
fn namespace_for(taxonomy:&Value,id:&str)->Result<String>{
    if id.starts_with("SE"){return Ok("SE".into());}
    let map=taxonomy["canonicalIndex"]["namespaces"].as_object().ok_or("E_INTEGRITY: admitted namespace definitions")?;
    let code=map.keys().filter(|code|id.strip_prefix(code.as_str()).is_some_and(|tail|tail.as_bytes().first().is_some_and(u8::is_ascii_digit)))
        .max_by_key(|code|code.len()).ok_or("E_IDENTITY: legacy referenced canonical ID lacks an admitted namespace")?;
    Ok(code.clone())
}
#[derive(Default)]
struct ExactLinks(BTreeMap<String,BTreeSet<Reference>>);
impl ExactLinks{
    fn record(&mut self,def:&Definition,taxonomy:&Value,field:&str,default_role:&str,id:&str,
        targets:Vec<String>,required:bool)->Result<()>{
        let role=def.authority_contract["legacyRelationBindings"].get(field).and_then(Value::as_str).unwrap_or(default_role);
        if !def.relationships.contains_key(role){
            if required&&targets.iter().any(|target|target!=id){
                return Err(format!("E_INCOMPLETE: actual legacy {field} relation needs an authority-defined native role").into());
            }
            return Ok(());
        }
        let expected=self.0.entry(role.to_owned()).or_default();
        for target in targets.into_iter().filter(|target|target!=id){
            expected.insert(Reference{canonical_namespace:namespace_for(taxonomy,&target)?,canonical_id:target});
        }
        Ok(())
    }
    fn apply(self,payload:&mut Value)->Result<()>{
        let supplied=links(payload)?;
        let output=payload["relationships"].as_array_mut().ok_or("E_SCHEMA: native legacy relation projection")?;
        for (role,expected) in self.0{
            let recorded=supplied.iter().filter(|link|link.role==role).map(|link|link.target.clone()).collect::<BTreeSet<_>>();
            if !recorded.is_subset(&expected){
                return Err(format!("E_INTEGRITY: projected {role} contradicts the latest exact legacy relationship").into());
            }
            for target in expected.difference(&recorded){
                output.push(json!({"role":role,"target":target}));
            }
        }
        if output.len()>MAX_LINKS{return Err("E_RESOURCE: exact legacy relationships".into());}
        Ok(())
    }
}
fn merge_tag(source:&Value,def:&Definition,taxonomy:&Value,payload:&mut Value,id:&str)->Result<()>{
    if payload.get("attributes").is_none(){payload["attributes"]=json!({});}
    for key in TAG_FIELDS{
        if let Some(value)=source.get(*key){write_exact(&mut payload["attributes"],key,value)?;}
        else if TAG_PARENT_FIELDS.contains(key)&&TAG_PARENT_FIELDS.iter().any(|field|source.get(*field).is_some())&&
            payload["attributes"].get(*key).is_some(){
            return Err("E_INTEGRITY: projected tag attributes retained a superseded parent spelling".into());
        }
    }
    let mut exact=ExactLinks::default();
    let mut parent=None;let mut recorded_parent_field=None;
    // ReferenceKnowledgeImporter uses the ordered first non-self parent,
    // with an SP-only fallback to a single recorded related species.
    for &field in TAG_PARENT_FIELDS{
        if source.get(field).is_some(){
            recorded_parent_field.get_or_insert(field);
            if let Some(target)=ids(&source[field])?.into_iter().find(|value|!value.eq_ignore_ascii_case(id)){
                parent=Some((field,target));break;
            }
        }
    }
    let species=ids(&source["related_species"])?;
    if parent.is_none()&&def.code=="SP"&&species.len()==1&&!species[0].eq_ignore_ascii_case(id){
        // Use the parent role, not the independently recorded species
        // association role named by the original field.
        parent=Some(("parent_tag",species[0].clone()));
    }
    if let Some((field,target))=parent{
        let implicit=def.parent(id)?.is_some_and(|parent|parent==target.as_str());
        exact.record(def,taxonomy,field,"parent-tag",id,vec![target],!implicit)?;
    }else if let Some(field)=recorded_parent_field.or_else(||(def.code=="SP"&&source.get("related_species").is_some()).then_some("parent_tag")){
        exact.record(def,taxonomy,field,"parent-tag",id,Vec::new(),false)?;
    }
    for(field,role)in [("primary_eye_state","primary-eye-state"),("primary_mouth_state","primary-mouth-state"),("related_species","related-species")]{
        if source.get(field).is_some(){
            // Concrete cross-record links from the original are operative.
            // A raw copy in attributes alone is not a native relationship.
            exact.record(def,taxonomy,field,role,id,ids(&source[field])?,true)?;
        }
    }
    exact.apply(payload)
}

fn merge_character(source:&Value,def:&Definition,taxonomy:&Value,payload:&mut Value,id:&str)->Result<()>{
    let object=payload.as_object_mut().ok_or("E_SCHEMA: legacy Character roster projection")?;
    object.retain(|key,_|CH_PAYLOAD_FIELDS.contains(&key.as_str()));
    // Keep established CH and SE relationships, not manually inferred links to
    // appearance tags or media. Canonical tag references come only from K01.
    let mut roster_links=Vec::new();
    for link in links(payload)?{
        if matches!(link.target.canonical_namespace.as_str(),"CH"|"SE"){
            roster_links.push(serde_json::to_value(link)?);
        }
    }
    payload["relationships"]=json!(roster_links);
    payload["attributes"]=json!({});payload["evidence"]=json!([]);
    for field in CH_FIELDS{if let Some(value)=source.get(*field){write_exact(payload,field,value)?;}}
    reconcile_character_links(source,def,taxonomy,payload,id)
}

/// The original raw rows stay in the immutable evidence chunks and the pinned
/// source page. Keep exact locators/digests in the active roster instead of
/// embedding the abandoned spreadsheet's classifications a second time.
pub(super) fn roster_origin(entry:&Value,payload:&Value,roster:&Value)->Result<Value>{
    let origins=entry["legacyOrigins"].as_array().ok_or("E_EVIDENCE: Character roster source locators")?;
    let locators=origins.iter().map(|origin|->Result<Value>{
        Ok(json!({"member":operative::field(origin,"member")?,"pointer":operative::field(origin,"pointer")?,
            "recordDigest":operative::digest("legacy-character-roster-source-row/v1",&origin["record"])?}))
    }).collect::<Result<Vec<_>>>()?;
    Ok(json!({"canonicalNamespace":entry["canonicalNamespace"],"canonicalId":entry["canonicalId"],
        "revision":entry["revision"],"payload":payload,"legacyOrigins":locators,"rosterSource":roster,"authority":"owner-roster-identity-only"}))
}

fn reconcile_character_links(source:&Value,def:&Definition,taxonomy:&Value,payload:&mut Value,id:&str)->Result<()>{
    let mut exact=ExactLinks::default();
    for &(preferred,fallback,role) in CHARACTER_FALLBACKS{
        if source.get(preferred).is_none()&&source.get(fallback).is_none(){continue;}
        let targets=ids(&source[preferred])?;
        if targets.is_empty()&&source.get(fallback).is_some(){
            exact.record(def,taxonomy,fallback,role,id,ids(&source[fallback])?,true)?;
        }else{exact.record(def,taxonomy,preferred,role,id,targets,true)?;}
    }
    if source.get("parent_character_id").is_some(){
        exact.record(def,taxonomy,"parent_character_id","parent-character",id,ids(&source["parent_character_id"])?,true)?;
    }
    exact.apply(payload)
}

fn pointer_parts(pointer:&str)->Result<Vec<String>>{
    if !pointer.starts_with('/')||pointer.len()>4096{return Err("E_SCHEMA: explicit legacy field pointer".into());}
    pointer[1..].split('/').map(|part|{
        let mut out=String::new();let mut chars=part.chars();
        while let Some(c)=chars.next(){
            if c=='~'{match chars.next(){Some('0')=>out.push('~'),Some('1')=>out.push('/'),_=>return Err("E_SCHEMA: invalid JSON pointer escape".into())}}
            else{out.push(c);}
        }
        if out.is_empty(){return Err("E_SCHEMA: empty native field component".into());}Ok(out)
    }).collect()
}
fn field_bindings(source:&Value,def:&Definition,payload:&mut Value)->Result<()>{
    if let Some(bindings)=def.authority_contract.get("legacyFieldBindings"){
        let map=bindings.as_object().filter(|m|m.len()<=1024).ok_or("E_SCHEMA: owner-defined exact legacy field bindings")?;
        for(pointer,binding)in map{
            pointer_parts(pointer)?;
            let raw=source.pointer(pointer);
            if raw.is_none(){
                if binding["required"]==true{return Err(format!("E_INCOMPLETE: required original field {pointer} absent").into());}
                continue;
            }
            if binding["mode"]=="evidence-only"{
                if binding["reason"].as_str().is_none_or(str::is_empty){return Err("E_EVIDENCE: owner-defined non-operative field disposition needs a reason".into());}
                continue;
            }
            if binding["mode"]!="exact"{return Err("E_SCHEMA: legacy field binding mode".into());}
            let target=operative::field(binding,"target")?;
            let parts=pointer_parts(target)?;
            // Exact source-field bindings cannot change identity, authority,
            // source receipts, allocations or independent K01 capabilities.
            if !matches!(parts.first().map(String::as_str),Some("attributes"|"legacyMetadata"|"recognitionRules"|"provenance"|"definitions"|"authorizedSelections")){
                return Err("E_PERMISSION: legacy field binding cannot replace reserved native identity or authority".into());
            }
            let mut cursor=&mut *payload;
            for part in &parts[..parts.len()-1]{
                let map=cursor.as_object_mut().ok_or("E_SCHEMA: native legacy field parent")?;
                cursor=map.entry(part.clone()).or_insert_with(||json!({}));
            }
            write_exact(cursor,parts.last().ok_or("E_SCHEMA")?,raw.ok_or("E_SCHEMA")?)?;
        }
    }Ok(())
}
pub(super) fn reconcile(entry:&Value,def:&Definition,taxonomy:&Value,payload:&mut Value,budget:&RefCell<&mut Budget<'_>>)->Result<()>{
    let source=latest(entry,&def.kind,budget)?;let id=operative::field(entry,"canonicalId")?;
    names(&source,payload,def.kind=="series")?;
    match def.kind.as_str(){
        "series"=>{
            if let Some(franchise)=source.get("franchise"){write_exact(payload,"franchise",franchise)?;}
            if let Some(verified)=source.get("verified"){write_exact(payload,"verified",&json!(bool_value(verified)?))?;}
        },
        "tag"=>merge_tag(&source,def,taxonomy,payload,id)?,
        "character"=>return merge_character(&source,def,taxonomy,payload,id),
        _=>{},
    }
    field_bindings(&source,def,payload)?;
    // Exact tag and series fields remain in sourceRecord. The Character roster
    // returns above and cannot consume generic legacy attribute bindings.
    // Do not invent missing definitions, counters,
    // family scopes, applicability, or recognition rules.
    Ok(())
}
pub(super) fn verify_term_references(record:&Value,catalog:&Catalog,taxonomy:&Value,store:&Store<'_,'_,'_>)->Result<()>{
    if record["type"]!="taxonomy:term"{return Ok(());}
    let id=operative::field(&record["payload"],"canonicalId")?;
    let fields=&record["payload"]["attributes"];
    for field in ["parent_tag","parent_tag_id","parent_id","parent_species_id","species_parent_id","parent_action","parent_outfit","parent_weapon",
        "primary_eye_state","primary_mouth_state","related_species"]{
        for target in ids(&fields[field])?{
            if target==id{continue;}
            let code=namespace_for(taxonomy,&target)?;
            catalog.relation_target(store,taxonomy,&Reference{canonical_namespace:code,canonical_id:target},false)?;
        }
    }Ok(())
}

#[cfg(test)]
mod future_projection_fixtures{
    use super::*;
    #[test]fn historical_values_and_exact_field_bindings_are_not_guesses(){
        let mut payload=json!({"attributes":{}});
        let def:Definition=serde_json::from_value(json!({"code":"EX","kind":"tag","minimumDigits":3,"allocationDigits":3,"maxDepth":0,
            "names":["Expression"],"relationships":{},"authorityContract":{"legacyFieldBindings":{"/definition":{"mode":"exact","target":"/attributes/definition","required":true}}}})).unwrap();
        field_bindings(&json!({"definition":"owner definition"}),&def,&mut payload).unwrap();
        assert_eq!(payload["attributes"]["definition"],"owner definition");
        assert!(field_bindings(&json!({"definition":"different"}),&def,&mut payload).is_err());
        assert_eq!(bool_value(&json!("Yes")).unwrap(),true);
        assert!(bool_value(&json!("unrecorded")).is_err());
    }
    #[test]fn a_later_fallback_correction_replaces_the_older_preferred_field(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits::default(),&cancel);
        let budget=RefCell::new(&mut budget);
        let entry=json!({"legacyOrigins":[
            {"record":{"primary_series_code":"SE0001","canonical_outfit_ids":["OF001"],"parent_character_id":"CH000001"}},
            {"record":{"metadata_json":"{\"series_code\":\"SE0002\",\"parent_character_id\":null}","outfit_ids":[]}}
        ]});
        let row=latest(&entry,"character",&budget).unwrap();
        assert_eq!(row["series_code"],"SE0002");
        assert!(row.get("primary_series_code").is_none());
        assert_eq!(row["outfit_ids"],json!([]));
        assert_eq!(row["canonical_outfit_ids"],json!(["OF001"]));
        assert!(row["parent_character_id"].is_null());
        let bad=json!({"legacyOrigins":[{"record":{"metadata_json":"{\"series_code\":\"SE0001\",\"series_code\":\"SE0002\"}"}}]});
        assert!(latest(&bad,"character",&budget).is_err());
    }

    #[test]fn projection_cannot_retain_a_contradictory_prior_character_link(){
        let def:Definition=serde_json::from_value(json!({"code":"CH","kind":"character","minimumDigits":6,"allocationDigits":6,
            "maxDepth":0,"names":["Character"],"authorityContract":{},"relationships":{
                "primary-series":{"targetKinds":["series"],"minimum":0,"maximum":1,"acyclic":false}
            }})).unwrap();
        let stale=json!({"role":"primary-series","target":{"canonicalNamespace":"SE","canonicalId":"SE0001"}});
        let mut payload=json!({"relationships":[stale]});
        let source=json!({"series_code":"SE0002"});
        assert!(reconcile_character_links(&source,&def,&json!({}),&mut payload,"CH000001").is_err());
        assert!(reconcile_character_links(&json!({"series_code":null}),&def,&json!({}),&mut payload,"CH000001").is_err());
        payload["relationships"]=json!([]);
        reconcile_character_links(&source,&def,&json!({}),&mut payload,"CH000001").unwrap();
        assert_eq!(payload["relationships"][0]["target"]["canonicalId"],"SE0002");
    }

    #[test]fn a_tag_parent_correction_supersedes_an_older_alias_without_changing_canonical_id(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits::default(),&cancel);
        let budget=RefCell::new(&mut budget);
        let entry=json!({"legacyOrigins":[
            {"record":{"parent_tag":"SP001"}},
            {"record":{"parent_species_id":"SP002","related_species":["SP004"]}}
        ]});
        let source=latest(&entry,"tag",&budget).unwrap();
        assert!(source.get("parent_tag").is_none());
        let def:Definition=serde_json::from_value(json!({"code":"SP","kind":"tag","minimumDigits":3,"allocationDigits":3,
            "maxDepth":0,"names":["Species"],"authorityContract":{},"relationships":{
                "parent-tag":{"targetKinds":["tag"],"minimum":0,"maximum":1,"acyclic":true},
                "related-species":{"targetKinds":["tag"],"minimum":0,"maximum":32,"acyclic":false}
            }})).unwrap();
        let taxonomy=json!({"canonicalIndex":{"namespaces":{"SP":{}}}});
        let stale=json!({"role":"parent-tag","target":{"canonicalNamespace":"SP","canonicalId":"SP001"}});
        assert!(merge_tag(&source,&def,&taxonomy,&mut json!({"relationships":[stale]}),"SP003").is_err());
        let mut payload=json!({"relationships":[]});
        merge_tag(&source,&def,&taxonomy,&mut payload,"SP003").unwrap();
        assert_eq!(payload["relationships"][0]["target"]["canonicalId"],"SP002");
        assert_eq!(payload["relationships"][1]["target"]["canonicalId"],"SP004");
        let mut fallback=json!({"relationships":[]});
        merge_tag(&json!({"related_species":["SP004"]}),&def,&taxonomy,&mut fallback,"SP003").unwrap();
        assert_eq!(fallback["relationships"][0]["target"]["canonicalId"],"SP004");
    }

    #[test]fn archive_expression_relationships_cannot_remain_only_raw_attributes(){
        let mut def:Definition=serde_json::from_value(json!({"code":"EX","kind":"tag","minimumDigits":3,"allocationDigits":3,
            "maxDepth":0,"names":["Expression"],"authorityContract":{},"relationships":{
                "primary-eye-state":{"targetKinds":["tag"],"minimum":0,"maximum":1,"acyclic":false}
            }})).unwrap();
        let taxonomy=json!({"canonicalIndex":{"namespaces":{"EY":{},"MO":{}}}});
        let source=json!({"primary_eye_state":"EY001","primary_mouth_state":"MO001"});
        let mut payload=json!({"relationships":[]});
        assert!(merge_tag(&source,&def,&taxonomy,&mut payload,"EX001").is_err());
        let rule=def.relationships.get("primary-eye-state").unwrap().clone();
        def.relationships.insert("primary-mouth-state".into(),rule);
        merge_tag(&source,&def,&taxonomy,&mut payload,"EX001").unwrap();
        assert_eq!(payload["relationships"][0]["target"]["canonicalId"],"EY001");
        assert_eq!(payload["relationships"][1]["target"]["canonicalId"],"MO001");
    }


    #[test]fn manual_workbook_values_cannot_become_operative_character_claims(){
        let def:Definition=serde_json::from_value(json!({"code":"CH","kind":"character","minimumDigits":6,"allocationDigits":6,
            "maxDepth":0,"names":["Character"],"authorityContract":{},"relationships":{
                "primary-series":{"targetKinds":["series"],"minimum":0,"maximum":1,"acyclic":false}
            }})).unwrap();
        let source=json!({"canonical_name":"Fixture","series_code":"SE0001","entry_type":"transformation",
            "authorized_selection":"selected","verified":"OK","attributes":{"HC":["HC001"]},"attribute_ids":["RT001"]});
        let mut payload=json!({"canonicalId":"CH000001","canonicalName":"Fixture","aliases":["Alias"],"relationships":[
            {"role":"appearance","target":{"canonicalNamespace":"HC","canonicalId":"HC001"}}],
            "attributes":{"HC":{"status":"known","values":["HC001"]}},"evidence":["manual"],"status":"OK"});
        merge_character(&source,&def,&json!({}),&mut payload,"CH000001").unwrap();
        assert_eq!(payload["series_code"],"SE0001");
        assert_eq!(payload["entry_type"],"transformation");
        assert_eq!(payload["authorized_selection"],"selected");
        assert_eq!(payload["aliases"],json!(["Alias"]));
        assert_eq!(payload["relationships"][0]["target"]["canonicalId"],"SE0001");
        assert_eq!(payload["attributes"],json!({}));assert_eq!(payload["evidence"],json!([]));
        assert!(payload.get("verified").is_none());assert!(payload.get("status").is_none());
        let entry=json!({"canonicalNamespace":"CH","canonicalId":"CH000001","revision":"source-v1",
            "legacyOrigins":[{"member":"roster.json","pointer":"/0","record":source}]});
        let origin=roster_origin(&entry,&payload,&json!({"lineage":"fixture","revision":"a".repeat(64),"scope":"identity-only"})).unwrap();
        assert_eq!(origin["legacyOrigins"][0]["pointer"],"/0");
        assert!(origin["legacyOrigins"][0].get("record").is_none());
    }

}
