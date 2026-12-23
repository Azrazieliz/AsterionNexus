//! Evidence adapter for the owner-supplied Fusion JSON archive. The archive's
//! original documents and the authority-reviewed projection are different
//! inputs. Neither a Nexus installation nor any external writer is required.
use super::*;

pub(super) fn sha(text: &str) -> bool {
    text.len() == 64 && text.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

/// A roster revision is a signed owner input, not a string ID guessed
/// from a workbook filename or date. Workbook bytes remain owner-side;
/// the archive verifier independently checks the exact admitted raw JSON.
fn roster_source(member:&Value)->Result<&Value>{
    let source=member.get("characterRoster").filter(|source|source.is_object()).ok_or("E_EVIDENCE: explicit Character roster lineage and revision required")?;
    let lineage=operative::field(source,"lineage")?;
    if source.as_object().map_or(0,serde_json::Map::len)!=3||
        lineage.is_empty()||lineage.len()>128||!lineage.bytes().all(|b|b.is_ascii_alphanumeric()||matches!(b,b'_'|b'-'|b'.'|b':'))||
        source["scope"]!="identity-only"||!operative::field(source,"revision").is_ok_and(sha){
        return Err("E_EVIDENCE: exact owner Character roster lineage, revision and identity-only scope".into());
    }
    Ok(source)
}

fn same_roster_lineage(previous:&Value,current:&Value)->Result<()>{
    if !previous.is_null()&&previous["lineage"]!=current["lineage"]{
        return Err("E_CONFLICT: Character ID appears in different roster lineages; admit an owner-reconciled source without renumbering".into());
    }
    Ok(())
}

pub(super) fn preserve_roster_lineage(previous:&Value,current:&Value)->Result<()>{
    same_roster_lineage(&previous["payload"]["sourceRecord"]["rosterSource"],&current["rosterSource"])
}

pub(super) fn manifest(value: &Value) -> Result<()> {
    let members = value.as_object().filter(|m| !m.is_empty()).ok_or("E_SCHEMA: exact Fusion JSON member manifest")?;
    let mut precedence=BTreeSet::new();let mut population_count=0u64;let mut original=false;
    for (name, entry) in members {
        if name.is_empty() || name.len() > 1024 || name.contains('\\') || name.contains('\0')
            || name.split('/').any(|part| matches!(part, "" | "." | ".."))
            || !entry["sha256"].as_str().is_some_and(sha)
            || !entry["bytes"].as_u64().is_some_and(|bytes| bytes > 0) {
            return Err("E_SCHEMA: exact relative Fusion JSON member, extent and SHA-256".into());
        }
        let role=operative::field(entry,"role")?;
        if entry.get("characterRoster").is_some(){roster_source(entry)?;}
        let container=entry.get("container").and_then(Value::as_str).unwrap_or("original-zip");
        if !matches!(container,"original-zip"|"correction-file")||(role=="original"&&container!="original-zip"){
            return Err("E_SCHEMA: explicit original ZIP or separately pinned correction source".into());
        }
        if let Some(values)=entry.get("authorityValues"){
            let values=values.as_object().filter(|v|v.len()<=4096).ok_or("E_SCHEMA: bounded exact authority values")?;
            for pointer in values.keys(){
                if pointer.len()>4096||(!pointer.is_empty()&&!pointer.starts_with('/')){return Err("E_SCHEMA: actual authority value JSON pointer".into());}
            }
        }
        if role=="supporting-evidence"{
            if entry.get("populations").is_some(){return Err("E_SCHEMA: supporting evidence is not a canonical population".into());}
            continue;
        }
        if !matches!(role,"original"|"owner-correction"|"legacy-retained"){
            return Err("E_SCHEMA: explicit legacy evidence role required".into());
        }
        original|=role=="original";
        let sequence=entry["precedence"].as_u64().ok_or("E_SCHEMA: owner-authorized source precedence")?;
        if !precedence.insert(sequence){return Err("E_CONFLICT: ambiguous canonical source precedence".into());}
        let groups=entry["populations"].as_array().filter(|v|!v.is_empty()&&v.len()<=1024)
            .ok_or("E_SCHEMA: explicit original JSON population locations")?;
        let mut pointers=BTreeSet::new();
        for group in groups{
            let pointer=operative::field(group,"pointer")?;
            if pointer.len()>2048||(!pointer.is_empty()&&!pointer.starts_with('/'))||!pointers.insert(pointer)||
                !matches!(group["kind"].as_str(),Some("array"|"object"))||
                !group["idField"].as_str().is_some_and(|field|!field.is_empty()&&field.len()<=256&&!field.contains('\0')){
                return Err("E_SCHEMA: exact source record layout and identity field required".into());
            }
            let count=group["count"].as_u64().ok_or("E_SCHEMA: exact original population count")?;
            if group["kind"]=="object"&&count!=1{return Err("E_SCHEMA: single original object count".into());}
            population_count=population_count.checked_add(count).ok_or("E_LIMIT: raw population count")?;
        }
    }
    if !original||population_count==0{return Err("E_INCOMPLETE: original owner population required".into());}
    Ok(())
}

// A source-bound layout, not a taxonomy or a substitute archive. It carries
// only integrity pins, population locations and observed counts from the
// owner-provided original ZIP. It contains no rows, inferred counters, family
// semantics or allocation rules. Different archives use the general manifest.
const OWNER_ORIGINAL_LAYOUT: &str = include_str!("fusion_original_layout_v1.json");

pub(super) fn pinned_original_layout(source:&Value, header:&Value,
    budget:&RefCell<&mut Budget<'_>>)->Result<()> {
    // Match before parsing the layout so unrelated owner-approved input stays
    // on the general manifest path. The included metadata is immutable code.
    const OWNER_ARCHIVE_SHA:&str="f895e4ee3083f91203205f1d4269cdfb7da81b4648408078f643bf5f67dd9bf3";
    if source["archiveSha256"]!=OWNER_ARCHIVE_SHA{return Ok(());}
    budget.borrow_mut().charge(OWNER_ORIGINAL_LAYOUT.len() as u64/8+1,0)?;
    let layout=parse(OWNER_ORIGINAL_LAYOUT.as_bytes())?;
    if layout["archiveSha256"]!=OWNER_ARCHIVE_SHA{
        return Err("E_INTEGRITY: compiled Fusion original layout does not match its pin".into());
    }
    require_pinned_layout(source,header,&layout)
}

fn require_pinned_layout(source:&Value,header:&Value,layout:&Value)->Result<()>{
    let original=layout["members"].as_object().ok_or("E_SCHEMA: original layout members")?;
    let submitted=header["legacyMembers"].as_object().ok_or("E_SCHEMA: exact Fusion JSON member manifest")?;
    for (name,expected) in original{
        let member=submitted.get(name).ok_or("E_INCOMPLETE: original Fusion ZIP member missing from signed header")?;
        if member["role"]!="original"||member.get("container").and_then(Value::as_str).unwrap_or("original-zip")!="original-zip"||
            member["sha256"]!=expected["sha256"]||member["bytes"]!=expected["bytes"]{
            return Err(format!("E_INTEGRITY: original Fusion member pin changed: {name}").into());
        }
        let groups=member["populations"].as_array().ok_or("E_SCHEMA: original Fusion member populations")?;
        let expected_groups=expected["populations"].as_array().ok_or("E_SCHEMA: compiled Fusion member populations")?;
        if groups.len()!=expected_groups.len()||!expected_groups.iter().all(|group|groups.contains(group)){
            return Err(format!("E_INTEGRITY: original Fusion member layout or population changed: {name}").into());
        }
    }
    if submitted.iter().any(|(name,member)|!original.contains_key(name)
        &&member.get("container").and_then(Value::as_str).unwrap_or("original-zip")=="original-zip"){
        return Err("E_INTEGRITY: another member cannot be attributed to the pinned original ZIP".into());
    }
    let last_original=original.keys().filter_map(|name|submitted.get(name).and_then(|entry|entry["precedence"].as_u64())).max()
        .ok_or("E_SCHEMA: original Fusion member precedence")?;
    if submitted.values().any(|entry|entry["role"]=="owner-correction"&&
        entry["precedence"].as_u64().is_none_or(|rank|rank<=last_original)){
        return Err("E_INTEGRITY: a subsequent owner correction cannot precede original Fusion evidence".into());
    }
    let count=source["entryCount"].as_u64().ok_or("E_SCHEMA: signed final population extent")?;
    if count<layout["entryCount"].as_u64().ok_or("E_SCHEMA: original Fusion population extent")?{
        return Err("E_INCOMPLETE: signed final population omits original Fusion identities".into());
    }
    let namespaces=header["namespaces"].as_array().ok_or("E_SCHEMA: signed native canonical namespaces")?;
    for (code,floor) in layout["namespaceCounts"].as_object().ok_or("E_SCHEMA: original Fusion namespace counts")?{
        let minimum=floor.as_u64().ok_or("E_SCHEMA: original Fusion namespace count")?;
        if !namespaces.iter().any(|entry|entry["code"]==code.as_str()&&entry["count"].as_u64().is_some_and(|n|n>=minimum)){
            return Err(format!("E_INCOMPLETE: signed population omits original Fusion {code} identities").into());
        }
    }
    // A correction can add independently witnessed identities and definitions
    // in a separate member. It cannot change the pins/shape of this archive.
    Ok(())
}

/// The owner-approved semantic header is independently bound to actual
/// retained JSON values (including separate authoritative correction files).
/// A population maximum is not evidence of an exact allocation counter.
pub(super) fn authority_bindings(header:&Value)->Result<()>{
    let bindings=header["authorityEvidence"].as_object().ok_or("E_INCOMPLETE: exact counter, family and recognition authority evidence")?;
    let definitions=header["namespaces"].as_array().ok_or("E_SCHEMA: native canonical namespaces")?;
    let mut required=BTreeSet::from(["/taxonomy/families".to_owned(),"/recognitionOrder".to_owned()]);
    for (i,_) in definitions.iter().enumerate(){
        for field in ["definition","highWater","branchHighWater"]{
            required.insert(format!("/namespaces/{i}/{field}"));
        }
    }
    for target in &required{
        if !bindings.contains_key(target){return Err(format!("E_INCOMPLETE: authoritative header field {target} lacks its exact raw evidence").into());}
    }
    for(target,binding)in bindings{
        if target.len()>4096{return Err("E_RESOURCE: authority evidence target pointer".into());}
        let expected=header.pointer(target).ok_or("E_SCHEMA: authority binding target not found in header")?;
        let member=operative::field(binding,"member")?;
        let pointer=operative::field(binding,"pointer")?;
        let raw=header["legacyMembers"].get(member).and_then(|m|m["authorityValues"].get(pointer))
            .ok_or("E_INCOMPLETE: authority evidence is not pinned to a declared raw JSON value")?;
        let normalized=match binding.get("transform").and_then(Value::as_str).unwrap_or("exact"){
            "exact"=>raw.clone(),
            "next-ordinal"=>{
                let next=raw.as_u64().filter(|n|*n>0).ok_or("E_SCHEMA: actual next allocation ordinal")?;
                json!(next-1)
            },
            "next-canonical-id"=>{
                let mut parts=target.split('/');
                if parts.next()!=Some("")||parts.next()!=Some("namespaces"){return Err("E_SCHEMA: exact base allocator binding target".into());}
                let index=parts.next().ok_or("E_SCHEMA")?.parse::<usize>()?;
                if parts.next()!=Some("highWater")||parts.next().is_some(){return Err("E_SCHEMA: next canonical ID binds base allocator only".into());}
                let namespace=operative::field(definitions.get(index).ok_or("E_SCHEMA: allocator namespace")?,"code")?;
                let ordinal=raw.as_str().and_then(|id|id.strip_prefix(namespace)).filter(|n|!n.is_empty()&&n.bytes().all(|b|b.is_ascii_digit()))
                    .ok_or("E_IDENTITY: actual next canonical ID has a different namespace or spelling")?.parse::<u64>()?;
                if ordinal==0{return Err("E_IDENTITY: next canonical ordinal cannot be zero".into());}
                json!(ordinal-1)
            },
            _=>return Err("E_SCHEMA: unsupported owner counter interpretation".into()),
        };
        if &normalized!=expected{return Err(format!("E_INTEGRITY: authoritative header field {target} differs from actual source evidence").into());}
    }Ok(())
}

/// A fixed-size index key binds the actual member and RFC 6901 record locator.
/// The stored record includes both original strings, which are checked on use.
fn origin_key(member:&str,pointer:&str)->Vec<u8>{
    let mut hash=Sha256::new();hash.update((member.len()as u64).to_be_bytes());hash.update(member.as_bytes());
    hash.update((pointer.len()as u64).to_be_bytes());hash.update(pointer.as_bytes());hash.finalize().to_vec()
}
fn visit_population(document:&Value,member:&Value,mut accept:impl FnMut(&str,&Value,&str)->Result<()>)->Result<u64>{
    if member["role"]=="supporting-evidence"{return Ok(0);}
    let mut total=0u64;
    for group in member["populations"].as_array().ok_or("E_SCHEMA: original record populations")?{
        let pointer=operative::field(group,"pointer")?;let field=operative::field(group,"idField")?;
        let selected=document.pointer(pointer).ok_or("E_INTEGRITY: pinned source population pointer not found")?;
        let mut visit=|locator:&str,row:&Value|->Result<()>{
            if !row.is_object()||operative::field(row,field)?.is_empty(){return Err("E_IDENTITY: original JSON record has no exact canonical identity".into());}
            accept(locator,row,field)?;total=total.checked_add(1).ok_or("E_LIMIT: exact source population")?;Ok(())
        };
        match group["kind"].as_str(){
            Some("array")=>{
                let rows=selected.as_array().ok_or("E_SCHEMA: expected original JSON record array")?;
                if Some(rows.len()as u64)!=group["count"].as_u64(){return Err("E_INTEGRITY: original JSON record count differs from pin".into());}
                for(i,row)in rows.iter().enumerate(){visit(&format!("{pointer}/{i}"),row)?;}
            },
            Some("object")=>{if group["count"]!=1{return Err("E_SCHEMA: single source object count".into());}visit(pointer,selected)?;},
            _=>return Err("E_SCHEMA: source population layout".into()),
        }
    }Ok(total)
}
pub(super) fn all_members_retained(state:&Value)->Result<()>{
    if state["legacySourceCount"]!=json!(state["legacyMembers"].as_object().ok_or("E_INTEGRITY: legacy source manifest")?.len()){
        return Err("E_INCOMPLETE: retain every original and subsequent correction member before projection".into());
    }Ok(())
}
pub(super) fn complete(store:&Store<'_, '_, '_>,state:&Value)->Result<()>{
    all_members_retained(state)?;
    if state["legacyRawRowCount"]!=state["legacyConsumedRowCount"]||
        state["legacyRawRowCount"].as_u64().is_none_or(|n|n==0)||
        read_map(store,&state["legacyPendingRows"])?.root.is_some(){
        return Err("E_INCOMPLETE: normalized population did not consume every independently enumerated original and correction record".into());
    }Ok(())
}

#[path="canonical_legacy_stream.rs"] mod stream;

pub(super) fn retain(store: &mut Store<'_, '_, '_>, state: &mut Value, action: &Value) -> Result<Option<Digest>> {
    let name=operative::field(action,"member")?;
    let entry=state["legacyMembers"].get(name).ok_or("E_AUTHORITY: Fusion JSON member not in the owner-pinned manifest")?.clone();
    let length=entry["bytes"].as_u64().ok_or("E_SCHEMA: exact original Fusion JSON extent")?;
    if length==0{return Err("E_SCHEMA: empty original JSON member".into());}
    let mut admitted=read_map(store,&state["legacySources"])?;
    if state["nextOrdinal"]!=0{return Err("E_CONFLICT: raw population is frozen when projection begins".into());}
    let previous=admitted.get(store,name.as_bytes())?;
    let pending=read_map(store,&state["legacyPendingRows"])?;
    let (root,pending,count)=match (action.get("memberJson"),action.get("memberFd")){
        (Some(text),None)=>{
            let raw=text.as_str().ok_or("E_SCHEMA: exact original JSON bytes")?.as_bytes();
            stream::retain(store,std::io::Cursor::new(raw),name,&entry,pending,previous.is_some())?
        },
        (None,Some(fd))=>{
            #[cfg(target_os="android")]
            {
                let fd=i32::try_from(fd.as_u64().ok_or("E_TYPE: actual host-granted original JSON descriptor")?)?;
                if fd<3{return Err("E_AUTHORITY: migration requires an owned live host descriptor".into());}
                let input=std::fs::File::open(format!("/proc/self/fd/{fd}"))?;
                stream::retain(store,input,name,&entry,pending,previous.is_some())?
            }
            #[cfg(not(target_os="android"))]
            {let _=fd;return Err("E_PERMISSION: a live archive descriptor is only admitted by the Android host".into());}
        },
        _=>return Err("E_TYPE: exactly one original JSON source is required".into()),
    };
    if previous.is_some(){return Ok(None);}
    let raw=root.ok_or("E_INTEGRITY: exact streamed source evidence root")?;
    state["legacyPendingRows"]=map_ref(store,pending)?;
    state["legacyRawRowCount"]=json!(state["legacyRawRowCount"].as_u64().ok_or("E_INTEGRITY: original row progress")?
        .checked_add(count).ok_or("E_LIMIT: original raw population")?);
    admitted=admitted.insert(store,name.as_bytes(),raw)?;
    state["legacySources"]=map_ref(store,admitted)?;
    state["legacySourceCount"]=json!(state["legacySourceCount"].as_u64().ok_or("E_INTEGRITY: legacy evidence progress")?
        .checked_add(1).ok_or("E_LIMIT: legacy evidence count")?);
    Ok(Some(raw))
}

// serde_json::Value normally accepts repeated keys with last-write semantics;
// an archive evidence locator cannot attest which such value was intended.
use serde::de::{Deserialize, Deserializer, MapAccess, SeqAccess, Visitor};
use std::fmt;
struct Strict(Value);
impl<'de> Deserialize<'de> for Strict {
        fn deserialize<D: Deserializer<'de>>(d: D) -> std::result::Result<Self, D::Error> {
            struct V;
            impl<'de> Visitor<'de> for V {
                type Value = Strict;
                fn expecting(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result { out.write_str("unambiguous JSON") }
                fn visit_bool<E: serde::de::Error>(self, value: bool) -> std::result::Result<Strict, E> { Ok(Strict(json!(value))) }
                fn visit_i64<E: serde::de::Error>(self, value: i64) -> std::result::Result<Strict, E> { Ok(Strict(json!(value))) }
                fn visit_u64<E: serde::de::Error>(self, value: u64) -> std::result::Result<Strict, E> { Ok(Strict(json!(value))) }
                fn visit_f64<E: serde::de::Error>(self, value: f64) -> std::result::Result<Strict, E> { Ok(Strict(json!(value))) }
                fn visit_str<E: serde::de::Error>(self, value: &str) -> std::result::Result<Strict, E> { Ok(Strict(json!(value))) }
                fn visit_unit<E: serde::de::Error>(self) -> std::result::Result<Strict, E> { Ok(Strict(Value::Null)) }
                fn visit_seq<A: SeqAccess<'de>>(self, mut a: A) -> std::result::Result<Strict, A::Error> {
                    let mut out = Vec::new(); while let Some(Strict(value)) = a.next_element()? { out.push(value); }
                    Ok(Strict(Value::Array(out)))
                }
                fn visit_map<A: MapAccess<'de>>(self, mut a: A) -> std::result::Result<Strict, A::Error> {
                    let mut out = serde_json::Map::new();
                    while let Some((key, Strict(value))) = a.next_entry()? {
                        if out.insert(key, value).is_some() {
                            return Err(serde::de::Error::custom("duplicate legacy JSON key"));
                        }
                    }
                    Ok(Strict(Value::Object(out)))
                }
            }
            d.deserialize_any(V)
        }
    }
pub(super) fn parse(bytes: &[u8]) -> Result<Value> {
    let Strict(value) = serde_json::from_slice(bytes)?;
    Ok(value)
}

pub(super) fn origins(store: &mut Store<'_, '_, '_>, state: &mut Value, entry: &Value,
    cached: &mut Option<(String, Value)>) -> Result<Value> {
    let links = entry["legacyOrigins"].as_array().filter(|rows| !rows.is_empty() && rows.len() <= 32)
        .ok_or("E_INCOMPLETE: canonical projection needs original JSON or correction evidence")?;
    let admitted = read_map(store, &state["legacySources"])?;
    let mut pending=read_map(store,&state["legacyPendingRows"])?;
    let expected=operative::field(entry,"canonicalId")?;
    let namespace=operative::field(entry,"canonicalNamespace")?;
    if !expected.starts_with(namespace){return Err("E_IDENTITY: projected namespace and canonical identifier disagree".into());}
    let mut prior=None;let mut latest_name=None;let mut latest_aliases=None;let mut selected_roster=Value::Null;
    for link in links {
        let name = operative::field(link, "member")?;
        let pointer = operative::field(link, "pointer")?;
        if pointer.len() > 4096 || link.get("record").is_none() {
            return Err("E_SCHEMA: exact Fusion JSON record pointer and projection evidence".into());
        }
        let raw_root=admitted.get(store,name.as_bytes())?.ok_or("E_INCOMPLETE: retain the exact original or correction member before using its rows")?;
        let key=origin_key(name,pointer);
        let hash=pending.get(store,&key)?.ok_or("E_CONFLICT: source record was not independently enumerated or was already consumed")?;
        let source=raw_json(store,hash)?;
        if let Some(record)=source.get("record"){
            // The streamed parser itself extracted and stored this exact
            // record from the checked source, not a supplied projection.
            if Some(record)!=link.get("record"){return Err("E_INTEGRITY: streamed raw record differs from cited evidence".into());}
        }else{
            // Read old, bounded staging history without changing its bytes.
            if cached.as_ref().is_none_or(|(member,_)|member!=name){
                *cached=None;
                let document=store.get(raw_root)?;
                if document.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: streamed source lacks its indexed raw record".into());}
                store.budget.borrow_mut().charge(document.bytes.len()as u64/8+1,0)?;
                *cached=Some((name.into(),parse(&document.bytes)?));
            }
            if cached.as_ref().and_then(|(_,data)|data.pointer(pointer))!=link.get("record"){
                return Err("E_INTEGRITY: admitted Fusion JSON differs from cited raw record".into());
            }
        }
        if source["member"]!=name||source["pointer"]!=pointer||source["canonicalId"]!=expected{
            return Err("E_IDENTITY: original source record cannot be renumbered, misattributed or assigned to another identity".into());
        }
        let order=(source["precedence"].as_u64().ok_or("E_INTEGRITY: source precedence")?,pointer.to_owned());
        if prior.as_ref().is_some_and(|p|p>=&order){return Err("E_CONFLICT: original and correction records must follow the pinned owner precedence".into());}
        prior=Some(order);
        if namespace=="CH"{
            let member=state["legacyMembers"].get(name).ok_or("E_INTEGRITY: retained owner roster member not in the signed header")?;
            let current=roster_source(member)?;
            same_roster_lineage(&selected_roster,current)?;
            selected_roster=current.clone();
        }
        let raw=&link["record"];
        if let Some(name)=raw["canonical_name"].as_str().or_else(||raw["canonicalName"].as_str()).or_else(||raw["canonical_title"].as_str())
            .or_else(||raw["character_name"].as_str()).or_else(||if namespace=="CH"{raw["name"].as_str()}else{None}){
            latest_name=Some(name);
        }
        if let Some(aliases)=raw["aliases"].as_array().or_else(||raw["aliases_json"].as_array()){
            latest_aliases=Some(aliases);
        }
        pending=pending.remove(store,&key)?;
    }
    let payload=&entry["payload"];
    if namespace=="CH"&&latest_name.is_none(){return Err("E_EVIDENCE: an authorized Character roster identity needs its witnessed name".into());}
    if let Some(name)=latest_name{
        let projected=if namespace=="SE"{&payload["canonical_name"]}else{&payload["canonicalName"]};
        if projected!=name{return Err("E_IDENTITY: projection contradicts latest authoritative canonical name".into());}
    }
    if let Some(aliases)=latest_aliases{
        let projected=payload["aliases"].as_array().ok_or("E_SCHEMA: exact canonical aliases")?;
        for alias in aliases{
            if !projected.contains(alias)&&!alias.as_str().is_some_and(|name|projected.iter().any(|a|a["text"]==name)){
                return Err("E_INCOMPLETE: projection omitted an alias in the latest authoritative source".into());
            }
        }
    }
    state["legacyPendingRows"]=map_ref(store,pending)?;
    state["legacyConsumedRowCount"]=json!(state["legacyConsumedRowCount"].as_u64().ok_or("E_INTEGRITY: consumed source count")?
        .checked_add(links.len()as u64).ok_or("E_LIMIT: consumed raw population")?);
    Ok(selected_roster)
}

pub(super) fn next_chain(prior: &Value, ordinal: u64, hash: &str) -> Result<String> {
    operative::digest("fusion-json-canonical-projection-chain/v1", &json!({"prior":prior,"first":ordinal,"pageSha256":hash}))
}

#[cfg(test)]
mod future_legacy_evidence_fixtures {
    use super::*;
    #[test] fn declared_fusion_array_sections_are_independently_enumerated(){
        let member=json!({"role":"original","precedence":0,"populations":[
            {"pointer":"/eye_states","kind":"array","idField":"tag_id","count":1},
            {"pointer":"/mouth_states","kind":"array","idField":"tag_id","count":1}]});
        let doc=json!({"eye_states":[{"tag_id":"EY001"}],"mouth_states":[{"tag_id":"MO001"}]});
        let mut rows=Vec::new();
        assert_eq!(visit_population(&doc,&member,|p,row,f|{rows.push((p.to_owned(),row[f].clone()));Ok(())}).unwrap(),2);
        assert_eq!(rows,vec![("/eye_states/0".to_owned(),json!("EY001")),("/mouth_states/0".to_owned(),json!("MO001"))]);
        assert!(visit_population(&json!({"eye_states":[],"mouth_states":[{"tag_id":"MO001"}]}),&member,|_,_,_|Ok(())).is_err());
    }
    #[test] fn known_owner_layout_cannot_omit_a_group_or_replace_a_member(){
        let layout=parse(OWNER_ORIGINAL_LAYOUT.as_bytes()).unwrap();
        let mut members=layout["members"].as_object().unwrap().clone();
        for (i,entry) in members.values_mut().enumerate(){
            entry["role"]=json!("original");entry["precedence"]=json!(i);
        }
        let namespaces=layout["namespaceCounts"].as_object().unwrap().iter()
            .map(|(code,count)|json!({"code":code,"count":count})).collect::<Vec<_>>();
        let source=json!({"entryCount":2899});
        let mut header=json!({"legacyMembers":members,"namespaces":namespaces});
        require_pinned_layout(&source,&header,&layout).unwrap();
        let key="Jsons/Eye_and_Mouth_States_50_Entries-1.json";
        header["legacyMembers"][key]["populations"].as_array_mut().unwrap().pop();
        assert!(require_pinned_layout(&source,&header,&layout).is_err());
        header["legacyMembers"][key]["populations"]=layout["members"][key]["populations"].clone();
        header["legacyMembers"]["correction.json"]=json!({"role":"owner-correction","container":"correction-file","precedence":30});
        require_pinned_layout(&source,&header,&layout).unwrap();
        header["legacyMembers"]["correction.json"]["precedence"]=json!(1);
        assert!(require_pinned_layout(&source,&header,&layout).is_err());
        header["legacyMembers"]["correction.json"]["precedence"]=json!(30);
        header["legacyMembers"][key]["sha256"]=json!("0".repeat(64));
        assert!(require_pinned_layout(&source,&header,&layout).is_err());
    }
    #[test] fn an_equal_character_id_across_workbooks_is_not_same_lineage(){
        let first=json!({"characterRoster":{"lineage":"owner-roster-A","revision":"a".repeat(64),"scope":"identity-only"}});
        let corrected=json!({"characterRoster":{"lineage":"owner-roster-A","revision":"b".repeat(64),"scope":"identity-only"}});
        let other=json!({"characterRoster":{"lineage":"owner-roster-B","revision":"c".repeat(64),"scope":"identity-only"}});
        assert!(same_roster_lineage(roster_source(&first).unwrap(),roster_source(&corrected).unwrap()).is_ok());
        assert!(same_roster_lineage(roster_source(&first).unwrap(),roster_source(&other).unwrap()).is_err());
        assert!(roster_source(&json!({"characterRoster":{"lineage":"owner-roster-A","revision":"latest","scope":"identity-only"}})).is_err());
    }
    #[test] fn exact_original_records_and_page_order() {
        assert!(parse(br#"{"id":"CH000001","id":"CH000002"}"#).is_err());
        let original = parse(br#"{"cast":[{"id":"CH000001","aliases":["original"],"counter":2}]}"#).unwrap();
        assert_eq!(original.pointer("/cast/0/id"), Some(&json!("CH000001")));
        let initial = Value::Null;
        let one = next_chain(&initial, 0, &"1".repeat(64)).unwrap();
        assert_ne!(next_chain(&json!(one), 1, &"2".repeat(64)).unwrap(),
            next_chain(&json!(next_chain(&initial, 0, &"2".repeat(64)).unwrap()), 1, &"1".repeat(64)).unwrap());
        assert!(manifest(&json!({"../legacy.json":{"sha256":"1".repeat(64),"bytes":10}})).is_err());
    }
}
