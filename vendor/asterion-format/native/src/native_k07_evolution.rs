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
fn aliases(v:&Value)->Result<Vec<String>>{
    if v.is_null(){return Ok(vec![])}
    let rows=v.as_array().filter(|a|a.len()<=64).ok_or("E_TYPE: canonical aliases")?;
    let mut out=Vec::new();
    for row in rows{
        let text=row.as_str().ok_or("E_TYPE: canonical alias")?.trim();
        if text.is_empty()||text.len()>2048||text.chars().any(char::is_control){return Err("E_TYPE: canonical alias".into());}
        if !out.iter().any(|a|a==text){out.push(text.to_owned());}
    }
    Ok(out)
}
fn belongs(row:&Value,series:&str)->bool{
    row["scope"]==series||row["series_code"]==series||row["series"]==series||
        row["relationships"].as_array().is_some_and(|rows|rows.iter().any(|r|r["target"]["canonicalNamespace"]=="SE"&&r["target"]["canonicalId"]==series))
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
    }
    Ok(result)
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
            "get-character"=>return query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":label(request,"canonicalId")?}),b),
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
                action["entry"]=json!({"canonicalName":label(request,"name")?,"aliases":aliases(&request["aliases"])?,
                    "attributes":{},"scope":"","locale":"und","relationships":[],"range":null});
                if let Some(definition)=request["definition"].as_str().filter(|v|!v.trim().is_empty()){
                    if definition.len()>8192{return Err("E_LIMIT: tag definition".into());}
                    action["entry"]["definition"]=json!(definition);
                }
            },
            "add-series"=>{
                let source=&request["source"];
                action["canonicalNamespace"]=json!("SE");action["evidence"]=json!(evidence(source,false)?);
                action["entry"]=json!({"canonicalName":label(request,"name")?,"aliases":aliases(&request["aliases"])?});
            },
            "register-character"=>{
                let series=label(request,"series")?;
                let reply=query(self,json!({"canonicalNamespace":"SE","mode":"get","canonicalId":series}),b)?;
                let rows=reply["entries"].as_array().ok_or("E_TYPE: series lookup")?;
                if rows.len()!=1||rows[0]["lifecycle"]=="retired"{return Ok(json!({"state":"series-review-required","published":false}));}
                let name=label(request,"name")?;
                let source=&request["source"];
                let source_id=qid(source,"character")?;
                let source_work=qid(source,"work")?;
                action["evidence"]=json!(evidence(source,true)?);
                let mut labels=aliases(&request["aliases"])?;
                labels.retain(|a|a!=&name);
                let mut candidates=std::collections::BTreeMap::<String,Value>::new();
                // Exact aliases are evaluated in the selected series, rather
                // than equating a namesake from a different series.
                for text in std::iter::once(&name).chain(labels.iter()){
                    let match_rows=query(self,json!({"canonicalNamespace":"CH","mode":"resolve","name":text,"scope":"*","locale":"*"}),b)?;
                    for row in match_rows["entries"].as_array().ok_or("E_TYPE: character lookup")?{
                        if belongs(row,&series){candidates.insert(label(row,"canonicalId")?,row.clone());}
                    }
                }
                // A previously retained exact provider identity continues to
                // refer to the same entry even after a source label changes.
                if let Some(id)=request["priorCanonical"].as_str(){
                    let old=query(self,json!({"canonicalNamespace":"CH","mode":"get","canonicalId":id}),b)?;
                    if let Some(row)=old["entries"].as_array().and_then(|rows|rows.first()){
                        let prior=&row["sourceRecord"];
                        if belongs(row,&series)&&prior["provider"]=="wikidata"&&prior["work"]==source_work&&prior["character"]==source_id{
                            candidates.insert(id.to_owned(),row.clone());
                        }
                    }
                }
                if !candidates.is_empty(){
                    let rows=candidates.values().collect::<Vec<_>>();
                    let conflict=rows.len()!=1||rows[0]["lifecycle"]=="retired"||{
                        let prior=&rows[0]["sourceRecord"];
                        prior["provider"]=="wikidata"&&(prior["character"]!=source_id||prior["work"]!=source_work)
                    };
                    if conflict{return Ok(json!({"state":"character-review-required","candidates":rows,"published":false}));}
                    return Ok(json!({"state":"existing","canonicalId":rows[0]["canonicalId"],"published":false}));
                }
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
    #[test]fn membership_and_evidence_do_not_equate_namesakes_or_invent_provenance()->Result<()>{
        let same=json!({"canonicalId":"CH000001","scope":"SE1000","canonicalName":"Same name","character":{"namespace":"independent-K01"}});
        assert!(belongs(&same,"SE1000"));assert!(!belongs(&same,"SE1001"));
        assert!(belongs(&json!({"relationships":[{"target":{"canonicalNamespace":"SE","canonicalId":"SE1000"}}]}),"SE1000"));
        let source=json!({"provider":"wikidata","work":"Q100","character":"Q200","relationship":"P674",
            "responseSha256":"a".repeat(64),"labelSha256":"b".repeat(64)});
        assert_eq!(evidence(&source,true)?.len(),4);
        let mut wrong=source.clone();wrong["relationship"]=json!("P31");
        assert!(evidence(&wrong,true).is_err());
        wrong=source;wrong["character"]=json!("Q0");
        assert!(evidence(&wrong,true).is_err());Ok(())
    }
}
