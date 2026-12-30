//! Direct owner-scoped living K07 maintenance. No E09 producer, acquisition
//! grant or K01 is needed to append an observed taxonomy term or roster
//! candidate. All writes still use the existing signed canonical allocator.
use super::*;

fn label(v:&Value,key:&str)->Result<String>{
    let s=operative::field(v,key)?.trim();
    if s.is_empty()||s.len()>2048||s.chars().any(char::is_control){return Err("E_TYPE: canonical label".into());}
    Ok(s.into())
}
fn qid(v:&Value,key:&str)->Result<String>{
    let s=label(v,key)?;
    if !s.strip_prefix('Q').is_some_and(|n|!n.is_empty()&&n.len()<=20&&n.as_bytes()[0]!=b'0'&&n.bytes().all(|c|c.is_ascii_digit())){
        return Err("E_TYPE: exact public Wikidata item".into());
    }
    Ok(s)
}
fn aliases(v:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    if v.is_null(){return Ok(vec![])}
    let rows=v.as_array().ok_or("E_TYPE: canonical aliases")?;
    let mut out=Vec::new();let mut seen=std::collections::BTreeSet::new();let mut live=0u64;
    for row in rows{
        let text=row.as_str().ok_or("E_TYPE: canonical alias")?.trim();
        if text.is_empty()||text.len()>2048||text.chars().any(char::is_control){return Err("E_TYPE: canonical alias".into());}
        b.charge(1,0)?;
        // Exact order is preserved; membership lookup is logarithmic, not
        // a quadratic duplicate scan. Real live metadata/work grants govern.
        if !seen.contains(text){
            live=live.checked_add((text.len() as u64).checked_mul(2).ok_or("E_RESOURCE: canonical aliases")?)
                .and_then(|v|v.checked_add(128)).ok_or("E_RESOURCE: canonical aliases")?;
            if live>b.limits.memory_bytes{return Err("E_RESOURCE: canonical alias working set".into());}
            seen.insert(text.to_owned());out.push(text.to_owned());
        }
    }
    Ok(out)
}
pub(crate) fn belongs(row:&Value,series:&str)->bool{
    row["scope"]==series||row["series_code"]==series||row["series"]==series||
        row["relationships"].as_array().is_some_and(|rows|rows.iter().any(|r|r["target"]["canonicalNamespace"]=="SE"&&r["target"]["canonicalId"]==series))
}
// These are typed source pointers in the existing evidence list, not
// mutable replacements for canonical identity or the linked K01.
pub(crate) fn roster_source_key(work:&str,character:&str)->String{format!("wikidata-roster:{work}:{character}")}
pub(crate) fn roster_bindings(row:&Value)->std::collections::BTreeSet<String>{
    let valid=|id:&str|id.strip_prefix('Q').is_some_and(|n|!n.is_empty()&&n.len()<=20&&n.as_bytes()[0]!=b'0'&&n.bytes().all(|c|c.is_ascii_digit()));
    let mut keys=std::collections::BTreeSet::new();
    let source=&row["sourceRecord"];
    if source["provider"]=="wikidata"{
        if let (Some(work),Some(character))=(source["work"].as_str(),source["character"].as_str()){
            if valid(work)&&valid(character){keys.insert(roster_source_key(work,character));}
        }
    }
    for value in row["evidence"].as_array().into_iter().flatten().filter_map(Value::as_str){
        if let Some((work,character))=value.strip_prefix("wikidata-roster:").and_then(|v|v.split_once(':')){
            if valid(work)&&valid(character){keys.insert(value.to_owned());}
        }
    }
    keys
}
pub(crate) fn conflicting_roster_source(row:&Value,work:&str,character:&str)->bool{
    let key=roster_source_key(work,character);
    roster_bindings(row).iter().any(|value|value.starts_with(&format!("wikidata-roster:{work}:"))&&value!=&key)
}
/// An authored, signed K01 may introduce a local series that has no
/// external public roster. Only its actual declared title can found a new
/// SE; a caller guess, unknown canonical code, existing spelling/retired
/// entry or already-associated Character cannot create a second series.
pub(crate) fn declared_series(identity:&Value)->Result<Option<String>>{
    let text=[&identity["series"],&identity["series"]["name"],&identity["series"]["canonicalId"],&identity["series"]["code"]]
        .into_iter().find_map(|v|v.as_str().filter(|s|!s.trim().is_empty()));
    text.map(|s|label(&json!({"series":s}),"series")).transpose()
}
fn series_code(value:&str)->bool{
    value.strip_prefix("SE").is_some_and(|v|!v.is_empty()&&v.split('-').all(|p|!p.is_empty()&&p.bytes().all(|x|x.is_ascii_digit())))
}
pub(crate) fn bound_series(reverse:&[Value],namespace:&str,local:&str)->Option<String>{
    if reverse.len()!=1{return None}
    let row=&reverse[0];let target=&row["character"];
    if row["lifecycle"]=="retired"||row["associationStatus"]!="associated"||
        target["namespace"]!=namespace||target["localIdentity"]!=local{return None}
    let mut codes=std::collections::BTreeSet::new();
    for v in [&row["scope"],&row["series_code"],&row["series"]]{
        if let Some(s)=v.as_str().filter(|s|series_code(s)){codes.insert(s.to_owned());}
    }
    for relation in row["relationships"].as_array().into_iter().flatten(){
        if relation["target"]["canonicalNamespace"]=="SE"{
            if let Some(s)=relation["target"]["canonicalId"].as_str().filter(|s|series_code(s)){codes.insert(s.to_owned());}
        }
    }
    (codes.len()==1).then(||codes.into_iter().next().unwrap())
}
pub(crate) fn source_declared_series(recorded:Option<&str>,selected:&str,existing:&[Value],reverse:&[Value])->bool{
    recorded.is_some_and(|name|name==selected&&!name.is_empty()&&!series_code(name)&&
        !name.strip_prefix("SE").is_some_and(|v|v.as_bytes().first().is_some_and(u8::is_ascii_digit)))
        &&existing.is_empty()&&reverse.is_empty()
}

/// A selected, already signed K01 provider identity is not a label. A
/// witnessed roster record survives localization or a changed display name.
/// No source authority is manufactured for an unmatched identifier.
pub(crate) fn intake_roster_key(series:&Value,local:&str)->Result<Option<(String,String)>>{
    let Ok(id)=qid(&json!({"id":local}),"id") else{return Ok(None)};
    if id!=local{return Ok(None)}
    Ok(prior_work_binding(series)?.map(|(work,_)|(work,id)))
}
/// Exact roster postings supersede spelling candidates; an existing K01
/// reverse association must, however, agree with that same exact identity.
/// This helper only selects currently signed records, never allocates one.
pub(crate) fn choose_intake_rows(reverse:&[Value],exact:&[Value],spelling:&[Value],series:&str,
    provider:Option<(&str,&str)>)->std::result::Result<Vec<Value>,Vec<Value>>{
    let conflicts=|row:&Value|row["lifecycle"]=="retired"||!belongs(row,series)||provider.is_some_and(|(work,id)|conflicting_roster_source(row,work,id));
    if !exact.is_empty(){
        let mut witnessed=exact.to_vec();
        for row in reverse{if !witnessed.iter().any(|other|other["canonicalId"]==row["canonicalId"]){witnessed.push(row.clone());}}
        if exact.len()!=1||reverse.len()>1||witnessed.len()!=1||conflicts(&exact[0])||reverse.iter().any(conflicts){return Err(witnessed)}
        return Ok(exact.to_vec());
    }
    if !reverse.is_empty(){
        if reverse.len()!=1||reverse.iter().any(conflicts){return Err(reverse.to_vec())}
        return Ok(reverse.to_vec());
    }
    let candidates=spelling.iter().filter(|row|belongs(row,series)&&row["lifecycle"]!="retired").cloned().collect::<Vec<_>>();
    if candidates.len()>1||candidates.iter().any(conflicts){return Err(candidates)}
    Ok(candidates)
}
// Current structured work observation is distinct from the imported
// canonical name/aliases and historical sourceRecord (which may be user data).
pub(crate) fn living_work_source(value:&Value)->Result<(String,u64)>{
    if value["provider"]!="wikidata"{return Err("E_SCOPE: exact roster work provider".into());}
    let work=qid(value,"work")?;
    let revision=value["workRevision"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: exact public work revision")?;
    let _:Digest=operative::field(value,"responseSha256")?.parse()?;
    label(value,"workLabel")?;
    Ok((work,revision))
}
pub(crate) fn prior_work_binding(row:&Value)->Result<Option<(String,u64)>>{
    if let Some(value)=row.get("livingRosterSource").filter(|v|!v.is_null()){
        return Ok(Some(living_work_source(value)?));
    }
    // Older add-series records retain a provider URL in owner provenance.
    // Recover that exact identity, but do not invent a provider revision.
    let mut ids=std::collections::BTreeSet::new();
    for entry in row["provenance"]["evidence"].as_array().into_iter().flatten().filter_map(Value::as_str){
        if let Some(id)=entry.strip_prefix("https://www.wikidata.org/wiki/"){
            if qid(&json!({"id":id}),"id").is_ok(){ids.insert(id.to_owned());}
        }
    }
    if ids.len()>1{return Err("E_CONFLICT: multiple source work bindings".into());}
    Ok(ids.into_iter().next().map(|id|(id,0)))
}
fn evidence(source:&Value,character:bool)->Result<Vec<String>>{
    if source["provider"]!="wikidata"{return Err("E_SCOPE: admitted structured roster source".into());}
    let work=qid(source,"work")?;
    let hash:Digest=operative::field(source,"responseSha256")?.parse()?;
    let mut result=vec![format!("https://www.wikidata.org/wiki/{work}"),format!("sha256:{hash}")];
    if character{
        let id=qid(source,"character")?;
        if !matches!(source["relationship"].as_str(),Some("P674"|"P1441")){return Err("E_EVIDENCE: explicit roster membership required".into());}
        result.push(format!("https://www.wikidata.org/wiki/{id}"));
        let label_hash:Digest=operative::field(source,"labelSha256")?.parse()?;
        result.push(format!("sha256:{label_hash}"));
        result.push(roster_source_key(&work,&id));
    }
    Ok(result)
}
pub(super) fn independent_attribute_request(request:&Value,taxonomy:&Value)->Result<(String,Value)>{
    let family=label(request,"family")?;
    let families=&taxonomy["families"];
    let resolved=families.get(&family).or_else(||families.as_array().and_then(|rows|rows.iter().find(|row|row["id"]==family||row["canonicalID"]==family)));
    if resolved.is_none_or(|row|row["scope"]!="subject"){return Err("E_SCOPE: independent Character subject family".into());}
    if request["clear"]==true{return Ok((family,Value::Null));}
    let values=request["values"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: explicit owner-observed canonical terms")?;
    let mut terms=std::collections::BTreeSet::new();
    for value in values{
        let id=value.as_str().ok_or("E_TYPE: exact canonical attribute term")?;
        let registry=&taxonomy["terms"];
        let row=registry.get(id).or_else(||registry.as_array().and_then(|rows|rows.iter().find(|row|row["id"]==id||row["canonicalID"]==id)));
        if row.is_none_or(|row|row["family"]!=family||row["lifecycle"]=="retired"){return Err("E_SCOPE: actual active subject term in selected family".into());}
        terms.insert(id);
    }
    let evidence=format!("owner-entry:{}",operative::digest("k07-living-index/v1",request)?);
    Ok((family,json!({"status":"known","values":terms,"evidence":[evidence],"applicability":"applicable","complete":false})))
}
/// An autonomous public investigation is an update of one exact existing
/// canonical entry. No candidate or a changed/ambiguous candidate must
/// never fall through into new Character allocation.
fn exact_existing_research(request:&Value,candidates:&std::collections::BTreeMap<String,Value>)->bool{
    if request.get("expectedCanonicalId").is_none()&&request.get("expectedEntryDigest").is_none(){return true;}
    let(Some(id),Some(digest))=(request["expectedCanonicalId"].as_str(),request["expectedEntryDigest"].as_str())else{return false;};
    candidates.len()==1&&candidates.get(id).is_some_and(|row|row["entryDigest"]==digest)
}

impl NativeSession{
    pub(super) fn evolve_k07(&mut self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let grant=self.task_runtime.as_ref().and_then(|v|v.get("k07LivingIndex")).ok_or("E_PERMISSION: owner-selected K07 evolution")?;
        let expected=self.source.revision().to_owned();
        if q["expected"]!=expected||grant["request"]!=q["request"]||grant["namespace"]!=self.source.namespace()
            ||!self.edit||self.signing.is_none()||self.output_only||self.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7)){
            return Err("E_SCOPE: exact owner K07 living index opening".into());
        }
        let request=&q["request"];
        let operation=operative::field(request,"operation")?;
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile")?.object;
        let root=self.source.record("objects",&profile.to_string(),b)?.ok_or("E_INCOMPLETE: K07 taxonomy")?;
        let taxonomy=&root["payload"]["data"]["taxonomy"];
        crate::canonical_catalog::require_mutable_native_view(taxonomy)?;
        if taxonomy["nativeMigration"]["mode"]!="local-k07"{
            return Err("E_SCOPE: retained active K07 writer required".into());
        }
        let query=|this:&Self,mut input:Value,b:&mut Budget<'_>|{
            input["revision"]=json!(expected);
            crate::canonical_catalog::query(&this.source.reader,&input,&this.lease(),this.now,b)
        };
        let resolve_series=|this:&Self,value:&str,b:&mut Budget<'_>| query(this,if value.starts_with("SE")&&value.as_bytes().get(2).is_some_and(u8::is_ascii_digit){
            json!({"canonicalNamespace":"SE","mode":"get","canonicalId":value})
        }else{json!({"canonicalNamespace":"SE","mode":"resolve","name":value})},b);
        match operation{
            "families"=>return query(self,json!({"mode":"namespaces"}),b),
            "resolve-series"=>return resolve_series(self,&label(request,"series")?,b),
            "roster-bindings-page"=>return query(self,json!({"canonicalNamespace":"CH","mode":"roster-bindings-page","work":qid(request,"work")?,"limit":128,"cursor":request["cursor"]}),b),
            "roster-postings-page"=>return query(self,json!({"canonicalNamespace":"CH","mode":"roster-postings-page","work":qid(request,"work")?,"series":label(request,"series")?,"limit":128,"cursor":request["cursor"]}),b),
            "roster-legacy-checks"=>return query(self,json!({"canonicalNamespace":"CH","mode":"roster-legacy-checks","work":qid(request,"work")?,"series":label(request,"series")?,"canonicalIds":request["canonicalIds"]}),b),
            "get-character"=>return query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":label(request,"canonicalId")?}),b),
            "get-tag"=>{
                let family=label(request,"family")?;let canonical=label(request,"canonicalId")?;
                let mut answer=query(self,json!({"canonicalNamespace":family,"mode":"get","canonicalId":canonical}),b)?;
                if let Some(rows)=answer["entries"].as_array_mut(){
                    for row in rows{
                        if row["kind"]=="tag"&&row["canonicalId"]==canonical&&taxonomy["terms"][&canonical]["family"]==family{
                            row["recognitionBroader"]=taxonomy["terms"][&canonical]["recognitionBroader"].clone();
                        }
                    }
                }
                return Ok(answer);
            },
            _=>{}
        }
        if grant["write"]!=true{return Err("E_PERMISSION: K07 write not selected".into());}
        let mut action=json!({"operation":"add","intent":"Maintain the owner-authorized living K07 index",
            "evidence":[format!("owner-entry:{}",operative::digest("k07-living-index/v1",request)?)]});
        match operation{
            "add-tag"=>{
                let family=label(request,"family")?;
                let rows=query(self,json!({"mode":"namespaces","name":family}),b)?;
                if !rows["entries"].as_array().is_some_and(|r|r.iter().any(|e|e["canonicalNamespace"]==family&&e["state"]=="active"&&e["definition"]["kind"]=="tag")){
                    return Err("E_SCOPE: select a signed active taxonomy tag family".into());
                }
                action["canonicalNamespace"]=json!(family);
                action["entry"]=json!({"canonicalName":label(request,"name")?,"aliases":aliases(&request["aliases"],b)?,
                    "attributes":{},"scope":"","locale":"und","relationships":[],"range":null});
                // Optional owner-declared broader subject concepts. Terms
                // are resolved in the actual active same family, never by
                // an app-created ontology or guessed string similarity.
                if let Some(broader)=request.get("broader").filter(|v|!v.is_null()){
                    let names=aliases(broader,b)?;
                    if !names.is_empty(){
                        let subject=taxonomy["families"].as_object().and_then(|v|v.get(&family))
                            .or_else(||taxonomy["families"].as_array().and_then(|rows|rows.iter().find(|row|row["canonicalID"]==family||row["id"]==family)));
                        if subject.is_none_or(|value|value["scope"]!="subject"){
                            return Err("E_SCOPE: broader recognition concepts require the same subject tag family".into());
                        }
                        let mut parents=std::collections::BTreeSet::new();
                        for name in names{
                            let matches=query(self,json!({"canonicalNamespace":family,"mode":"resolve","name":name,"scope":"*","locale":"*"}),b)?;
                            let rows=matches["entries"].as_array().ok_or("E_TYPE: actual broader subject concept")?;
                            if rows.len()!=1||rows[0]["lifecycle"]=="retired"{
                                return Ok(json!({"state":"broader-tag-review-required","name":name,"candidates":rows,"published":false}));
                            }
                            parents.insert(label(&rows[0],"canonicalId")?);
                        }
                        action["entry"]["recognitionBroader"]=json!(parents.into_iter().map(|term|
                            json!({"term":term,"evidence":action["evidence"]})).collect::<Vec<_>>());
                    }
                }
                if let Some(definition)=request["definition"].as_str().filter(|v|!v.trim().is_empty()){
                    if definition.len()>8192{return Err("E_LIMIT: tag definition".into());}
                    action["entry"]["definition"]=json!(definition);
                }
            },
            "refine-tag-relationships"=>{
                let family=label(request,"family")?;
                let canonical=label(request,"canonicalId")?;
                let reply=query(self,json!({"canonicalNamespace":family,"mode":"get","canonicalId":canonical}),b)?;
                let rows=reply["entries"].as_array().ok_or("E_TYPE: selected canonical tag")?;
                let terms=&taxonomy["terms"];
                let active_term=|id:&str|terms.get(id).filter(|row|row["family"]==family&&row["lifecycle"]!="retired");
                if rows.len()!=1||rows[0]["kind"]!="tag"||active_term(&canonical).is_none()||
                    taxonomy["families"].get(&family).is_none_or(|row|row["scope"]!="subject"){
                    return Ok(json!({"state":"tag-review-required","published":false}));
                }
                let row=&rows[0];
                if request["expectedEntryDigest"]!=row["entryDigest"]{
                    return Ok(json!({"state":"tag-revision-changed","canonicalId":canonical,"published":false}));
                }
                let mut parents=std::collections::BTreeSet::new();
                for raw in request["broader"].as_array().ok_or("E_TYPE: explicit broader relationship roster")?{
                    b.charge(1,0)?;
                    let name=label(&json!({"term":raw}),"term")?;
                    if active_term(&name).is_some(){parents.insert(name);continue;}
                    let matches=query(self,json!({"canonicalNamespace":family,"mode":"resolve","name":name,"scope":"*","locale":"*"}),b)?;
                    let candidates=matches["entries"].as_array().ok_or("E_TYPE: actual broader subject concept")?;
                    if candidates.len()!=1||candidates[0]["lifecycle"]=="retired"{
                        return Ok(json!({"state":"broader-tag-review-required","name":name,"candidates":candidates,"published":false}));
                    }
                    parents.insert(label(&candidates[0],"canonicalId")?);
                }
                let current=active_term(&canonical).ok_or("E_INTEGRITY: actual signed current tag projection")?;
                let edges=current["recognitionBroader"].as_array();
                let previous=edges.into_iter().flatten().filter_map(|edge|edge["term"].as_str()).collect::<std::collections::BTreeSet<_>>();
                let valid=edges.is_none_or(|rows|rows.iter().all(|edge|edge["evidence"].as_array().is_some_and(|e|!e.is_empty()&&e.iter().all(|w|current["evidence"].as_array().is_some_and(|r|r.contains(w))))));
                if valid&&previous==parents.iter().map(String::as_str).collect::<std::collections::BTreeSet<_>>(){
                    return Ok(json!({"state":"existing","canonicalId":canonical,"published":false}));
                }
                let edges=parents.into_iter().map(|term|json!({"term":term,"evidence":action["evidence"]})).collect::<Vec<_>>();
                let mut retained=row["evidence"].as_array().ok_or("E_TYPE: signed tag evidence")?.clone();
                for evidence in action["evidence"].as_array().unwrap(){if !retained.contains(evidence){retained.push(evidence.clone());}}
                action["operation"]=json!("update");action["canonicalNamespace"]=json!(family);
                action["canonicalId"]=json!(canonical);action["expectedEntryDigest"]=row["entryDigest"].clone();
                action["changes"]=json!({"evidence":retained});action["recognitionBroaderChange"]=json!(edges);
            },
            "conflict-character-association"=>{
                let canonical=label(request,"canonicalId")?;
                if request["expectedCatalogRevision"]!=expected{return Err("E_CONFLICT: signed K07 revision changed".into());}
                let reply=query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":canonical}),b)?;
                let rows=reply["entries"].as_array().filter(|v|v.len()==1).ok_or("E_MISSING: exact Character association")?;
                let row=&rows[0];
                if row["entryDigest"]!=request["expectedEntryDigest"]||row["lifecycle"]!="active"{
                    return Err("E_CONFLICT: exact active Character entry changed".into());
                }
                self.verify_autonomous_character_conflict(request,row,b)?;
                action["evidence"]=json!([format!("owner-source-correction:{}",operative::digest("k07-owner-source-conflict/v1",&request["correction"])?),
                    request["correction"]["reviewProof"],request["correction"]["originalSha256"]]);
                let mut retained=row["evidence"].as_array().ok_or("E_EVIDENCE: existing Character evidence")?.clone();
                for evidence in action["evidence"].as_array().unwrap(){if !retained.contains(evidence){retained.push(evidence.clone());}}
                action["operation"]=json!("update");action["canonicalNamespace"]=json!("CH");
                action["canonicalId"]=json!(canonical);action["expectedEntryDigest"]=row["entryDigest"].clone();
                action["changes"]=json!({"evidence":retained});action["independentCharacterConflict"]=request.clone();
            },
            "set-character-attribute"=>{
                let canonical=label(request,"canonicalId")?;
                let reply=query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":canonical}),b)?;
                let rows=reply["entries"].as_array().ok_or("E_TYPE: exact canonical Character")?;
                if rows.len()!=1||rows[0]["lifecycle"]=="retired"{return Ok(json!({"state":"character-review-required","published":false}));}
                let row=&rows[0];let (family,value)=independent_attribute_request(request,taxonomy)?;
                let (independent,_)=crate::canonical_catalog::character_attributes::prior(row)?;
                if independent.get(&family).map_or(value.is_null(),|prior|prior==&value){
                    return Ok(json!({"state":"existing","canonicalId":canonical,"published":false}));
                }
                let mut retained=row["evidence"].as_array().ok_or("E_TYPE: signed Character evidence")?.clone();
                for evidence in action["evidence"].as_array().unwrap(){if !retained.contains(evidence){retained.push(evidence.clone());}}
                action["operation"]=json!("update");action["canonicalNamespace"]=json!("CH");
                action["canonicalId"]=json!(canonical);action["expectedEntryDigest"]=row["entryDigest"].clone();
                action["changes"]=json!({"evidence":retained});
                action["independentAttributeChange"]=json!({"family":family,"value":value});
            },
            "add-series"=>{
                let source=&request["source"];
                if request["requireExactProviderIdentity"]==true{
                    let (work,_)=living_work_source(source)?;
                    let mut names=aliases(&request["aliases"],b)?;names.push(label(request,"name")?);
                    let mut candidates=std::collections::BTreeMap::<String,Value>::new();
                    for name in names{
                        let found=resolve_series(self,&name,b)?;
                        for row in found["entries"].as_array().ok_or("E_TYPE: actual series source lookup")?{
                            candidates.insert(label(row,"canonicalId")?,row.clone());
                        }
                    }
                    if !candidates.is_empty(){
                        if candidates.len()==1{
                            let row=candidates.values().next().unwrap();
                            if row["lifecycle"]=="active"&&prior_work_binding(row)?.is_some_and(|(prior,_)|prior==work){
                                return Ok(json!({"state":"existing","canonicalId":row["canonicalId"],"published":false}));
                            }
                        }
                        return Ok(json!({"state":"series-review-required","candidates":candidates.values().collect::<Vec<_>>(),"published":false}));
                    }
                }
                action["canonicalNamespace"]=json!("SE");action["evidence"]=json!(evidence(source,false)?);
                action["entry"]=json!({"canonicalName":label(request,"name")?,"aliases":aliases(&request["aliases"],b)?});
            },
            "refresh-series-source"=>{
                let series=label(request,"series")?;
                let reply=query(self,json!({"canonicalNamespace":"SE","mode":"get","canonicalId":series}),b)?;
                let rows=reply["entries"].as_array().ok_or("E_TYPE: exact series lookup")?;
                if rows.len()!=1||rows[0]["lifecycle"]=="retired"{return Ok(json!({"state":"series-review-required","published":false}));}
                let row=&rows[0];
                if request.get("expectedEntryDigest").is_some()&&request["expectedEntryDigest"]!=row["entryDigest"]{
                    return Ok(json!({"state":"source-revision-stale","canonicalId":series,"published":false}));
                }
                if request.get("expectedCharacter").is_some()||request.get("expectedCharacterDigest").is_some(){
                    let character=label(request,"expectedCharacter")?;
                    let exact=query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":character}),b)?;
                    let rows=exact["entries"].as_array().ok_or("E_TYPE: exact public research Character")?;
                    if rows.len()!=1||rows[0]["lifecycle"]!="active"||rows[0]["entryDigest"]!=request["expectedCharacterDigest"]||!belongs(&rows[0],&series){
                        return Ok(json!({"state":"character-review-required","published":false}));
                    }
                }
                let source=&request["source"];let (work,revision)=living_work_source(source)?;
                if let Some((prior,current))=prior_work_binding(row)?{
                    if prior!=work{return Ok(json!({"state":"series-source-conflict","canonicalId":series,"published":false}));}
                    if revision<current{return Ok(json!({"state":"source-revision-stale","canonicalId":series,"published":false}));}
                }
                let mut names=aliases(&request["aliases"],b)?;
                let observed_name=label(source,"workLabel")?;
                if !names.contains(&observed_name){names.push(observed_name);}
                let mut kept=row["aliases"].as_array().ok_or("E_TYPE: retained series aliases")?.clone();
                let mut conflicting=Vec::new();
                for text in &names{
                    if row["canonicalName"]==text.as_str()||kept.iter().any(|a|a==text.as_str()){continue;}
                    let matches=query(self,json!({"canonicalNamespace":"SE","mode":"resolve","name":text}),b)?;
                    if matches["entries"].as_array().ok_or("E_TYPE: actual series alias owners")?.iter().any(|entry|entry["canonicalId"]!=series){
                        conflicting.push(text.clone());
                    }else{kept.push(json!(text));}
                }
                let mut observed=source.clone();observed["observedAliases"]=json!(names);observed["conflictingAliases"]=json!(conflicting);
                let prior=&row["livingRosterSource"];
                // The provider response may differ in serialization at the
                // same revision; don't rewrite merely for a new response hash.
                if prior["work"]==work&&prior["workRevision"]==revision&&prior["observedAliases"]==observed["observedAliases"]&&
                    prior["conflictingAliases"]==observed["conflictingAliases"]&&row["aliases"].as_array()==Some(&kept){
                    return Ok(json!({"state":"existing","canonicalId":series,"published":false}));
                }
                action["operation"]=json!("update");action["canonicalNamespace"]=json!("SE");
                action["canonicalId"]=json!(series);action["expectedEntryDigest"]=row["entryDigest"].clone();
                action["evidence"]=json!(evidence(source,false)?);
                action["changes"]=json!({"aliases":kept});
                action["livingRosterSource"]=observed;
            },
            "register-character"=>{
                let series=label(request,"series")?;
                let reply=query(self,json!({"canonicalNamespace":"SE","mode":"get","canonicalId":series}),b)?;
                let rows=reply["entries"].as_array().ok_or("E_TYPE: series lookup")?;
                if rows.len()!=1||rows[0]["lifecycle"]=="retired"{return Ok(json!({"state":"series-review-required","published":false}));}
                if request.get("expectedSeriesDigest").is_some()&&request["expectedSeriesDigest"]!=rows[0]["entryDigest"]{
                    return Ok(json!({"state":"source-revision-stale","canonicalId":series,"published":false}));
                }
                let name=label(request,"name")?;
                let source=&request["source"];
                let source_id=qid(source,"character")?;
                let source_work=qid(source,"work")?;
                if prior_work_binding(&rows[0])?.is_some_and(|(work,_)|work!=source_work){
                    return Ok(json!({"state":"series-source-conflict","canonicalId":series,"published":false}));
                }
                action["evidence"]=json!(evidence(source,true)?);
                let mut labels=aliases(&request["aliases"],b)?;
                labels.retain(|a|a!=&name);
                let mut candidates=std::collections::BTreeMap::<String,Value>::new();
                let exact_key=roster_source_key(&source_work,&source_id);
                let bound=query(self,json!({"canonicalNamespace":"CH","mode":"roster-source","sourceKey":exact_key}),b)?;
                for row in bound["entries"].as_array().ok_or("E_TYPE: exact roster source lookup")?{
                    candidates.insert(label(row,"canonicalId")?,row.clone());
                }
                // Collect spelling owners independently. An exact provider
                // identity can survive a rename shared with another Character;
                // that does not authorize attaching the conflicting alias.
                let mut spelling=std::collections::BTreeMap::<String,Value>::new();
                let mut alias_owners=std::collections::BTreeMap::<String,std::collections::BTreeSet<String>>::new();
                for text in std::iter::once(&name).chain(labels.iter()){
                    let match_rows=query(self,json!({"canonicalNamespace":"CH","mode":"resolve","name":text,"scope":"*","locale":"*"}),b)?;
                    for row in match_rows["entries"].as_array().ok_or("E_TYPE: character lookup")?{
                        if belongs(row,&series){let id=label(row,"canonicalId")?;
                            alias_owners.entry(text.clone()).or_default().insert(id.clone());spelling.insert(id,row.clone());}
                    }
                }
                // A previously retained exact provider identity continues to
                // refer to the same entry even after a source label changes.
                let mut prior_ids=std::collections::BTreeSet::new();
                if let Some(id)=request["priorCanonical"].as_str(){prior_ids.insert(id);}
                for id in request["priorCandidates"].as_array().into_iter().flatten(){
                    prior_ids.insert(id.as_str().ok_or("E_TYPE: prior roster candidate")?);
                }
                for id in prior_ids{
                    let old=query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":id}),b)?;
                    if let Some(row)=old["entries"].as_array().and_then(|rows|rows.first()){
                        if roster_bindings(row).contains(&exact_key){
                            candidates.insert(id.to_owned(),row.clone());
                        }
                    }
                }
                if candidates.is_empty(){
                    // Independently discovered public identifiers cannot adopt a
                    // locally authored or namesake Character solely by spelling.
                    // The ordinary attended/roster route remains unchanged.
                    if request["requireExactProviderIdentity"]==true&&!spelling.is_empty(){
                        return Ok(json!({"state":"character-review-required","candidates":spelling.values().collect::<Vec<_>>(),"published":false}));
                    }
                    candidates=spelling;
                }
                if !exact_existing_research(request,&candidates){
                    return Ok(json!({"state":"character-review-required","candidates":candidates.values().collect::<Vec<_>>(),"published":false}));
                }
                if !candidates.is_empty(){
                    let rows=candidates.values().collect::<Vec<_>>();
                    let conflict=rows.len()!=1||rows[0]["lifecycle"]=="retired"||!belongs(rows[0],&series)||{
                        let prior=&rows[0]["sourceRecord"];
                        (prior["provider"]=="wikidata"&&(prior["character"]!=source_id||prior["work"]!=source_work))
                            ||conflicting_roster_source(rows[0],&source_work,&source_id)
                            ||(request["requireExactProviderIdentity"]==true&&(rows[0]["associationStatus"]=="conflicted"||rows[0]["status"]=="owner-source-correction-unresolved"))
                    };
                    if conflict{return Ok(json!({"state":"character-review-required","candidates":rows,"published":false}));}
                    let row=rows[0];
                    let old=row["evidence"].as_array().ok_or("E_TYPE: retained Character evidence")?;

                    // Record the exact observed series membership on the
                    // same canonical identity. A subsequent namesake cannot
                    // claim that entry; the linked K01 stays untouched.
                    let mut merged=old.clone();
                    for entry in action["evidence"].as_array().ok_or("E_TYPE: roster evidence")?{
                        if !merged.contains(entry){merged.push(entry.clone());}
                    }
                    action["operation"]=json!("update");action["canonicalNamespace"]=json!("CH");
                    action["canonicalId"]=row["canonicalId"].clone();
                    action["expectedEntryDigest"]=row["entryDigest"].clone();
                    let mut kept=row["aliases"].as_array().ok_or("E_TYPE: retained Character aliases")?.clone();
                    for text in std::iter::once(&name).chain(labels.iter()){
                        if alias_owners.get(text).is_some_and(|ids|ids.iter().any(|id|row["canonicalId"]!=id.as_str())){continue;}
                        if row["canonicalName"]==text.as_str()||kept.iter().any(|alias|alias==text.as_str()||alias["text"]==text.as_str()){continue;}
                        kept.push(json!({"text":text,"locale":row["locale"],"scope":row["scope"]}));
                    }
                    if &merged==old&&row["aliases"].as_array()==Some(&kept){
                        return Ok(json!({"state":"existing","canonicalId":row["canonicalId"],"published":false}));
                    }
                    action["changes"]=json!({"evidence":merged,"aliases":kept});
                }else{
                    let definitions=query(self,json!({"mode":"namespaces","name":"CH"}),b)?;
                    let def=definitions["entries"].as_array().and_then(|rows|rows.iter().find(|r|r["canonicalNamespace"]=="CH"))
                        .ok_or("E_INCOMPLETE: actual CH definition")?;
                    let mut links=Vec::new();
                    for(role,rule)in def["definition"]["relationships"].as_object().into_iter().flatten(){
                        if rule["targetKinds"].as_array().is_some_and(|v|v.iter().any(|k|k=="series"))&&rule["minimum"].as_u64().unwrap_or(0)>0&&rule["maximum"].as_u64().unwrap_or(0)>0{
                            links.push(json!({"role":role,"target":{"canonicalNamespace":"SE","canonicalId":series}}));
                        }
                    }
                    action["canonicalNamespace"]=json!("CH");
                    action["entry"]=json!({"canonicalName":name,"aliases":labels,"scope":series,"series_code":series,"locale":"und",
                        "attributes":{},"relationships":links,"associationStatus":"unassociated","sourceRecord":source,
                        "status":"source-observed-roster-membership"});
                }
            },
            _=>return Err("E_SCOPE: unsupported K07 living index operation".into()),
        }
        let memory=b.limits.memory_bytes;
        let result=self.maintain_canonical_inner(&expected,&action,b);
        b.limits.memory_bytes=memory;
        result
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn public_research_never_allocates_or_adopts_another_entry(){
        let mut candidates=std::collections::BTreeMap::new();
        let wanted=json!({"expectedCanonicalId":"CH1","expectedEntryDigest":"current"});
        assert!(exact_existing_research(&json!({}),&candidates)); // established roster API
        assert!(!exact_existing_research(&wanted,&candidates));
        candidates.insert("CH1".into(),json!({"entryDigest":"old"}));
        assert!(!exact_existing_research(&wanted,&candidates));
        candidates.insert("CH1".into(),json!({"entryDigest":"current"}));
        assert!(exact_existing_research(&wanted,&candidates));
        assert!(!exact_existing_research(&json!({"expectedCanonicalId":"CH2","expectedEntryDigest":"current"}),&candidates));
        assert!(!exact_existing_research(&json!({"expectedCanonicalId":"CH1"}),&candidates));
        candidates.insert("CH2".into(),json!({"entryDigest":"current"}));
        assert!(!exact_existing_research(&wanted,&candidates));
    }
    #[test]fn new_local_series_needs_exact_signed_declaration_and_no_current_owner()->Result<()>{
        let title=declared_series(&json!({"series":{"name":"  Original Universe  "}}))?.unwrap();
        assert_eq!(title,"Original Universe");
        assert!(source_declared_series(Some(&title),&title,&[],&[]));
        assert!(!source_declared_series(Some(&title),"Different Universe",&[],&[]));
        assert!(!source_declared_series(None,&title,&[],&[]));
        assert!(!source_declared_series(Some("SE123"),"SE123",&[],&[]));
        assert!(!source_declared_series(Some("SE123-bad"),"SE123-bad",&[],&[]));
        assert!(!source_declared_series(Some(&title),&title,&[json!({"lifecycle":"retired"})],&[]));
        assert!(!source_declared_series(Some(&title),&title,&[],&[json!({"canonicalId":"CH1"})]));
        assert_eq!(declared_series(&json!({"series":{"name":"","canonicalId":"SE123"}}))?,Some("SE123".into()));
        assert_eq!(declared_series(&json!({"series":""}))?,None);
        let row=json!({"canonicalId":"CH1","lifecycle":"active","associationStatus":"associated","scope":"SE123",
            "relationships":[{"target":{"canonicalNamespace":"SE","canonicalId":"SE123"}}],
            "character":{"namespace":"owner-k01","localIdentity":"local-char"}});
        assert_eq!(bound_series(&[row.clone()],"owner-k01","local-char"),Some("SE123".into()));
        assert_eq!(bound_series(&[row.clone()],"owner-k01","another-char"),None);
        assert_eq!(bound_series(&[row.clone(),row.clone()],"owner-k01","local-char"),None);
        let mut conflict=row;conflict["series_code"]=json!("SE999");
        assert_eq!(bound_series(&[conflict],"owner-k01","local-char"),None);
        Ok(())
    }
    #[test]fn work_source_observation_preserves_exact_binding_and_requires_actual_revision()->Result<()>{
        let mut source=json!({"provider":"wikidata","work":"Q100","workRevision":12,"workLabel":"New source label","responseSha256":"a".repeat(64)});
        assert_eq!(living_work_source(&source)?,("Q100".into(),12));
        let old=json!({"canonicalName":"Owner name","provenance":{"evidence":["https://www.wikidata.org/wiki/Q100","sha256:other"]}});
        assert_eq!(prior_work_binding(&old)?,Some(("Q100".into(),0)));
        let mut current=old.clone();current["livingRosterSource"]=source.clone();
        current["provenance"]["evidence"]=json!(["https://www.wikidata.org/wiki/Q200"]);
        assert_eq!(prior_work_binding(&current)?,Some(("Q100".into(),12)));
        assert_eq!(prior_work_binding(&json!({"canonicalName":"Owner name"}))?,None);
        assert!(prior_work_binding(&json!({"provenance":{"evidence":["https://www.wikidata.org/wiki/Q100","https://www.wikidata.org/wiki/Q200"]}})).is_err());
        source["workRevision"]=json!(0);assert!(living_work_source(&source).is_err());
        source["workRevision"]=json!(13);source["responseSha256"]=json!("not a hash");assert!(living_work_source(&source).is_err());
        Ok(())
    }
    #[test]fn signed_provider_binding_resolves_changed_names_without_swapping_k01_association()->Result<()>{
        let series=json!({"canonicalId":"SE1000","provenance":{"evidence":["https://www.wikidata.org/wiki/Q100"]}});
        let provider=intake_roster_key(&series,"Q200")?.unwrap();assert_eq!(provider,("Q100".into(),"Q200".into()));
        assert!(intake_roster_key(&series,"Alice")?.is_none());assert!(intake_roster_key(&series," Q200")?.is_none());
        let selected=json!({"canonicalId":"CH1","scope":"SE1000","canonicalName":"Original name","evidence":["wikidata-roster:Q100:Q200"]});
        let namesake=json!({"canonicalId":"CH2","scope":"SE1000","canonicalName":"New translated name","sourceRecord":{"provider":"wikidata","work":"Q100","character":"Q201"}});
        let choose=|reverse:&[Value],exact:&[Value],spelling:&[Value]|choose_intake_rows(reverse,exact,spelling,"SE1000",Some((&provider.0,&provider.1)));
        // Original row can be found when only another Character owns the
        // displayed name. Its linked K01 is not replaced by that namesake.
        assert_eq!(choose(&[],&[selected.clone()],&[namesake.clone()]).unwrap(),vec![selected.clone()]);
        assert_eq!(choose(&[selected.clone()],&[selected.clone()],&[]).unwrap(),vec![selected.clone()]);
        assert!(choose(&[namesake.clone()],&[selected.clone()],&[]).is_err());
        assert!(choose(&[],&[],&[namesake.clone()]).is_err());
        let mut retired=selected.clone();retired["lifecycle"]=json!("retired");assert!(choose(&[],&[retired],&[]).is_err());
        let mut other=selected.clone();other["scope"]=json!("SE1001");assert!(choose(&[],&[other],&[]).is_err());
        let mut double=selected.clone();double["canonicalId"]=json!("CH3");assert!(choose(&[],&[selected.clone(),double],&[]).is_err());
        let mut contradiction=selected.clone();contradiction["sourceRecord"]=namesake["sourceRecord"].clone();assert!(choose(&[],&[contradiction],&[]).is_err());
        assert!(choose(&[],&[],&[]).unwrap().is_empty());
        let legacy=json!({"canonicalId":"CH4","scope":"SE1000","canonicalName":"Legacy name"});
        assert_eq!(choose(&[],&[],&[legacy.clone()]).unwrap(),vec![legacy]);
        Ok(())
    }
    #[test]fn membership_and_evidence_do_not_equate_namesakes_or_invent_provenance()->Result<()>{
        let same=json!({"canonicalId":"CH000001","scope":"SE1000","canonicalName":"Same name","character":{"namespace":"independent-K01"}});
        assert!(belongs(&same,"SE1000"));assert!(!belongs(&same,"SE1001"));
        assert!(belongs(&json!({"relationships":[{"target":{"canonicalNamespace":"SE","canonicalId":"SE1000"}}]}),"SE1000"));
        let source=json!({"provider":"wikidata","work":"Q100","character":"Q200","relationship":"P674",
            "responseSha256":"a".repeat(64),"labelSha256":"b".repeat(64)});
        assert_eq!(evidence(&source,true)?.len(),5);
        let matched=json!({"evidence":[roster_source_key("Q100","Q200")]});
        assert!(!conflicting_roster_source(&matched,"Q100","Q200"));
        assert_eq!(roster_bindings(&matched),[roster_source_key("Q100","Q200")].into_iter().collect());
        assert_eq!(roster_bindings(&json!({"sourceRecord":source})),roster_bindings(&matched));
        assert!(roster_bindings(&json!({"evidence":["wikidata-roster:Q0:Q200","wikidata-roster:Q100:Q200:garbage"]})).is_empty());
        assert!(conflicting_roster_source(&matched,"Q100","Q201"));
        assert!(!conflicting_roster_source(&matched,"Q300","Q200"));
        let mut wrong=source.clone();wrong["relationship"]=json!("P31");
        assert!(evidence(&wrong,true).is_err());
        wrong=source;wrong["character"]=json!("Q0");
        assert!(evidence(&wrong,true).is_err());Ok(())
    }
}
