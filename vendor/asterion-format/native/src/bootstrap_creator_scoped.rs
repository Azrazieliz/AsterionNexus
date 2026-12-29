//! Actual scoped supervision of independently observed learned repairs.
//! The complete raw model serialization supplies teacher-forced context;
//! only tokens entirely owned by confirmed replacement subtrees contribute
//! loss. No native merged proposal, removed value or unrelated model error
//! is a target. Existing -100 cross-entropy ignore_index does the masking.
use super::*;
const IGNORE:i64=-100;
fn identity(claim:&Value,b:&mut Numeric,c:&std::sync::atomic::AtomicBool)->Result<String>{
    crate::operative::digest_metered("creator-local-source-repair-address/1",&json!({
        "path":claim["path"],"sourceRoot":claim["sourceRoot"],"left":claim["left"],"right":claim["right"],"metric":claim["metric"],
        "association":claim["observations"][0]["association"]}),&mut|n|b.charge(n,c))
}
fn independent_test(test:&Value)->Result<()>{
    if test["operationalTestPassed"]!=true{return Err("E_EVIDENCE: actual independent operation test".into())}
    for key in ["fileSha256","observationSha256","workSha256"]{
        let value:Digest=nonempty(test,key)?.parse()?;
        if value==Digest::default(){return Err("E_EVIDENCE: actual independently tested scoped source identity".into())}
    }
    Ok(())
}
pub(super) const PARTIAL_SOURCE:&str="asterion.creator-masked-original-relation-course/1";
pub(super) const PARTIAL_COMPLETION:&str="asterion.creator-masked-cross-original-completion-course/1";
pub(super) fn partial_scope(scope:&Value)->bool{matches!(scope["schema"].as_str(),Some(PARTIAL_SOURCE|PARTIAL_COMPLETION))}
/// This scope has no independent Knowledge operation pass or owner
/// acceptance. The signed source allocation permits study of its exact
/// original observations, not the uninterpreted remainder of the model.
pub(super) fn partial_target(context:&Value,target:&Value,scope:&Value,b:&mut Budget<'_>)->Result<(Value,BTreeSet<String>)>{
    exact(scope,&["schema","sourceBinding"])?;
    if !partial_scope(scope){return Err("E_EVIDENCE: exact partial-original construction course".into())}
    let binding=&scope["sourceBinding"];
    exact(binding,&["fileSha256","workSha256","observationSha256","nativeClosureVerified","operationalAcceptanceGranted"])?;
    if binding["nativeClosureVerified"]!=true||binding["operationalAcceptanceGranted"]!=false{return Err("E_PERMISSION: partial Creator lesson is not qualified Knowledge".into())}
    for key in ["fileSha256","observationSha256","workSha256"]{
        let value:Digest=nonempty(binding,key)?.parse()?;
        if value==Digest::default(){return Err("E_EVIDENCE: exact retained original construction identity".into())}
    }
    let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(16<<20),b.limits.work.saturating_sub(b.work));
    let out=if scope["schema"]==PARTIAL_COMPLETION{
        crate::native_program::creator_grounding::partial_bridge_targets(target,context,&mut numeric,b.cancellation())
    }else{crate::native_program::creator_grounding::partial_relation_targets(target,context,&mut numeric,b.cancellation())};
    b.record_observed(numeric.work,0,false)?;
    out?.ok_or_else(||"E_EVIDENCE: no independently addressable partial source relation".into())
}
fn confirmed_paths(context:&Value,target:&Value,scope:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if scope["schema"]=="asterion.creator-scoped-cross-source-repair/1"{
        exact(scope,&["schema","reopen","independentTest"])?;
        independent_test(&scope["independentTest"])?;
        let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(16<<20),b.limits.work.saturating_sub(b.work));
        let result=crate::native_program::creator_cross_source_teaching::verify(target,context,&scope["reopen"],&mut numeric,b.cancellation());
        b.record_observed(numeric.work,0,false)?;
        return result
    }
    exact(scope,&["schema","repair","sourceClaim","confirmed","independentTest"])?;
    if scope["schema"]!="asterion.creator-scoped-source-repair/1"||
        scope["sourceClaim"]["state"]!="supported"||scope["repair"]["unrelatedOriginalStructurePreserved"]!=true||
        scope["repair"]["independentlyAccepted"]!=false||scope["independentTest"]["operationalTestPassed"]!=true{
        return Err("E_EVIDENCE: actual scoped Creator repair witness".into())
    }
    independent_test(&scope["independentTest"])?;
    let repair=&scope["repair"];let claim=&scope["sourceClaim"];
    let diagnosis=&context["task"]["sourceGroundingDiagnostics"]["observation"];
    if diagnosis["state"]!="contradicted"||diagnosis["exactSourceContradiction"]!=true{
        return Err("E_EVIDENCE: no actual previously contradicted source relation".into())
    }
    let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(16<<20),b.limits.work.saturating_sub(b.work));
    let verified=(||->Result<BTreeSet<String>>{
        let c=b.cancellation();
        let id=identity(claim,&mut numeric,c)?;
        if repair["id"]!=id||identity(diagnosis,&mut numeric,c)?!=id||
            repair["learnedTreeDigest"]!=crate::operative::digest_metered("creator-local-repair-learned/1",target,&mut|n|numeric.charge(n,c))?||
            repair["correctiveContextDigest"]!=crate::operative::digest_metered("creator-local-repair-context/1",context,&mut|n|numeric.charge(n,c))?{
            return Err("E_EVIDENCE: scoped Creator actual learned tree/context/claim identity mismatch".into())
        }
        let size=crate::native_program::value_bytes(target,numeric.max_bytes,0)?;
        numeric.reserve(size.checked_mul(3).ok_or("E_LIMIT: scoped Creator raw tree")?)?;
        let material=crate::owned_decode::creator_tree::materialize_proposal(target)?;
        let confirmed=scope["confirmed"].as_object().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: scoped replacement paths")?;
        let mut paths=BTreeSet::new();
        for(path,final_value)in confirmed{
            numeric.charge(path.len()as u64+1,c)?;
            if !repair["patches"].as_array().into_iter().flatten().any(|p|p["path"]==*path&&p["remove"]==false)||
                !context["task"]["sourceGroundingDiagnostics"]["actualPriorFields"].as_array().into_iter().flatten().any(|p|p["path"]==*path)||
                material.pointer(path)!=Some(final_value){
                return Err("E_EVIDENCE: scoped replacement differs from exact independently tested final subtree".into())
            }
            paths.insert(path.clone());
        }
        // Reopen the *actual raw learned output* with its exact corrective
        // source scope. A plausible splice is not evidence if the decoder
        // changed the measured role, source anchor or relation scope.
        let frontier=json!({"complete":true,"values":[{"value":target}]});
        use crate::native_program::creator_grounding as g;
        let actual=match target["derivative"].as_str(){
            Some("K01")=>g::ground_character_region_sets(&frontier,context,&mut numeric,c)?,
            Some("K02")=>g::ground_operational_methodology(&frontier,context,&mut numeric,c)?,
            Some("K03")=>g::ground_theme_layout(&frontier,context,&mut numeric,c)?,
            Some("K04")=>g::ground_methodology(&frontier,context,&mut numeric,c)?,
            Some("K05")=>g::ground_artist(&frontier,context,&mut numeric,c)?,
            Some("K06")=>g::ground_composed_motion(&frontier,context,&mut numeric,c)?,
            _=>return Err("E_EVIDENCE: independent scoped Knowledge derivative".into())
        };
        let mut matched=false;
        for measured in actual["bounded_search"]["sourceGrounding"]["claims"].as_array().into_iter().flatten(){
            if measured["state"]=="supported"&&identity(measured,&mut numeric,c)?==id{matched=true;break}
        }
        if !matched{return Err("E_EVIDENCE: actual learned raw replacement lacks exact source support".into())}
        Ok(paths)
    })();
    b.record_observed(numeric.work,0,false)?;verified
}
fn path(parent:&str,key:&str)->String{format!("{parent}/{}",key.replace('~',"~0").replace('/',"~1"))}
fn scoped_rows(rows:&[Value],at:&mut usize,parent:&str,paths:&BTreeSet<String>,active:bool,selected:&mut BTreeSet<usize>,found:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    let i=*at;*at=at.checked_add(1).ok_or("E_LIMIT: scoped Creator row index")?;
    let node=rows.get(i).ok_or("E_TREE: compact Creator child extent")?;
    b.charge(parent.len()as u64+1,0)?;
    let begins=paths.contains(parent);
    if begins{found.insert(parent.into());}
    let active=active||begins;if active{selected.insert(i);}
    if let Some(keys)=node["o"].as_array(){
        for key in keys{let k=key.as_str().ok_or("E_TREE: exact scoped Creator object field")?;scoped_rows(rows,at,&path(parent,k),paths,active,selected,found,b)?;}
    }else if let Some(count)=node["a"].as_u64(){
        for j in 0..count{scoped_rows(rows,at,&path(parent,&j.to_string()),paths,active,selected,found,b)?;}
    }
    Ok(())
}
/// A missing scalar is not learned if only its value row is supervised:
/// the native decoder predicts the object key roster before child rows.
/// Locate just the independently established key's JSON token bytes inside
/// that roster. Unverified sibling keys, commas and structural choices are
/// not target loss. Existing scoped recovery masks keep their exact ABI.
fn field_rows(rows:&[Value],at:&mut usize,parent:&str,paths:&BTreeSet<String>,
    selected:&mut std::collections::BTreeMap<usize,BTreeSet<String>>,found:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    let i=*at;*at=at.checked_add(1).ok_or("E_LIMIT: exact partial field row")?;
    let node=rows.get(i).ok_or("E_TREE: exact partial field extent")?;
    b.charge(parent.len()as u64+1,0)?;
    if let Some(keys)=node["o"].as_array(){
        for value in keys{
            let key=value.as_str().ok_or("E_TREE: exact compact object field")?;
            let next=path(parent,key);
            if paths.contains(&next){selected.entry(i).or_default().insert(key.into());found.insert(next.clone());}
            field_rows(rows,at,&next,paths,selected,found,b)?;
        }
    }else if let Some(count)=node["a"].as_u64(){
        for j in 0..count{field_rows(rows,at,&path(parent,&j.to_string()),paths,selected,found,b)?;}
    }
    Ok(())
}
pub(super) fn masks(compact:&Value,answer:&str,labels:&[i64],lex:&Value,paths:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Vec<i64>>{
    masks_with_fields(compact,answer,labels,lex,paths,false,b)
}
pub(super) fn masks_with_fields(compact:&Value,answer:&str,labels:&[i64],lex:&Value,paths:&BTreeSet<String>,include_fields:bool,b:&mut Budget<'_>)->Result<Vec<i64>>{
    let rows=compact["nodes"].as_array().ok_or("E_TREE: compact Creator node roster")?;
    let mut selected=BTreeSet::new();let mut found=BTreeSet::new();let mut at=0usize;
    scoped_rows(rows,&mut at,"",paths,false,&mut selected,&mut found,b)?;
    if at!=rows.len()||found!=*paths||selected.is_empty(){return Err("E_EVIDENCE: exact scope absent in compact learned target".into())}
    let mut headers=std::collections::BTreeMap::new();
    if include_fields{
        let mut field_found=BTreeSet::new();let mut offset=0usize;
        field_rows(rows,&mut offset,"",paths,&mut headers,&mut field_found,b)?;
        if offset!=rows.len()||field_found!=*paths{return Err("E_EVIDENCE: exact missing field roster absent".into())}
    }
    let prefix=format!("{{\"derivative\":{},\"nodes\":[",serde_json::to_string(&compact["derivative"])?);
    if !answer.starts_with(&prefix){return Err("E_INTEGRITY: exact compact Creator serialization".into())}
    let mut cursor=prefix.len();let mut ranges=Vec::<(usize,usize)>::new();
    for(i,row)in rows.iter().enumerate(){
        let raw=serde_json::to_vec(row)?;let start=cursor.checked_add(usize::from(i>0)).ok_or("E_LIMIT: compact scoped offsets")?;
        let end=start.checked_add(raw.len()).ok_or("E_LIMIT: compact scoped row extent")?;
        if answer.as_bytes().get(start..end)!=Some(raw.as_slice()){return Err("E_INTEGRITY: exact compact row bytes".into())}
        if selected.contains(&i){
            if let Some(last)=ranges.last_mut().filter(|p|p.1.checked_add(1)==Some(start)){last.1=end;}
            else{ranges.push((start,end));}
        }
        if let Some(fields)=headers.get(&i){
            let mut field_at=start+6; // exact compact object header: {"o":[
            if answer.as_bytes().get(start..field_at)!=Some(br#"{"o":["#){return Err("E_INTEGRITY: exact missing-field key serialization".into())}
            for (j,key) in row["o"].as_array().ok_or("E_TREE: missing field object header")?.iter().enumerate(){
                if j>0{field_at+=1;}
                let raw=serde_json::to_vec(key)?;let stop=field_at.checked_add(raw.len()).ok_or("E_LIMIT: exact compact field extent")?;
                if answer.as_bytes().get(field_at..stop)!=Some(raw.as_slice()){return Err("E_INTEGRITY: exact missing-field key bytes".into())}
                if fields.contains(key.as_str().ok_or("E_TREE: exact compact field key")?){ranges.push((field_at,stop));}
                field_at=stop;
            }
        }
        cursor=end;
    }
    if answer.as_bytes().get(cursor..)!=Some(b"]}"){return Err("E_INTEGRITY: exact compact target ending".into())}
    if include_fields{
        ranges.sort_unstable();
        let mut merged=Vec::<(usize,usize)>::new();
        for(a,z)in ranges{if let Some(last)=merged.last_mut().filter(|p|p.1>=a){last.1=last.1.max(z);}else{merged.push((a,z));}}
        ranges=merged;
    }
    let bos=lex["bos"].as_i64().ok_or("E_MODEL: Creator tokenizer BOS")?;
    let eos=lex["eos"].as_i64().ok_or("E_MODEL: Creator tokenizer EOS")?;
    if labels.first()!=Some(&bos)||labels.last()!=Some(&eos){return Err("E_INTEGRITY: exact scoped Creator token boundaries".into())}
    let pieces=lex["pieces"].as_object().ok_or("E_MODEL: Creator tokenizer byte pieces")?;
    let mut out=vec![IGNORE;labels.len()-1];let mut offset=0usize;let mut range=0usize;
    for(i,token)in labels.iter().enumerate().skip(1).take(labels.len()-2){
        let piece=pieces.get(&token.to_string()).and_then(Value::as_array).filter(|a|!a.is_empty()).ok_or("E_MODEL: literal Creator token piece")?;
        let end=offset.checked_add(piece.len()).ok_or("E_LIMIT: scoped Creator token extent")?;
        let bytes=answer.as_bytes().get(offset..end).ok_or("E_INTEGRITY: scoped Creator token bytes")?;
        for (byte,actual) in bytes.iter().zip(piece){if actual.as_u64()!=Some(*byte as u64){return Err("E_INTEGRITY: exact scoped Creator byte piece mismatch".into())}}
        while range<ranges.len()&&ranges[range].1<=offset{range+=1;}
        if ranges.get(range).is_some_and(|(a,z)|*a<=offset&&end<=*z){out[i-1]=*token;}
        offset=end;b.charge(piece.len()as u64+1,0)?;
    }
    if offset!=answer.len()||out.iter().all(|v|*v==IGNORE){return Err("E_EVIDENCE: no exact scoped learned target tokens".into())}
    Ok(out)
}
pub(super) fn targets(context:&Value,target:&Value,scope:&Value,compact:&Value,answer:&str,labels:&[i64],lex:&Value,b:&mut Budget<'_>)->Result<Vec<i64>>{
    let paths=confirmed_paths(context,target,scope,b)?;
    masks(compact,answer,labels,lex,&paths,b)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn missing_source_field_key_and_exact_value_are_trained_without_sibling_keys()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=crate::operative::Budget::new(crate::operative::Limits::default(),&cancel);
        let material=json!({"assertions":[],"content":{},"data":{"theme":{"unknown":"unsupervised-alternative","literal":"gate"}},"derivative":"K03",
            "discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        let tree=crate::owned_decode::creator_tree::type_proposal(&material)?;
        let compact=crate::owned_decode::creator_tree::compact_blueprint(&tree)?;
        let answer=serde_json::to_string(&compact)?;
        let pieces=(0..=255u16).map(|v|((8+v).to_string(),json!([v]))).collect::<serde_json::Map<_,_>>();
        let mut labels=vec![1i64];labels.extend(answer.bytes().map(|v|v as i64+8));labels.push(2);
        let lex=json!({"bos":1,"eos":2,"pieces":pieces});
        let paths=BTreeSet::from(["/data/theme/literal".to_owned()]);
        let masked=masks_with_fields(&compact,&answer,&labels,&lex,&paths,true,&mut b)?;
        let active=masked.into_iter().filter(|v|*v!=IGNORE).map(|v|(v-8)as u8).collect::<Vec<_>>();
        assert_eq!(String::from_utf8(active)?,r#""literal"{"s":"gate"}"#);
        Ok(())
    }
    #[test]fn only_confirmed_subtree_tokens_receive_loss_including_unicode_and_cross_boundary_merges()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=crate::operative::Budget::new(crate::operative::Limits::default(),&c);
        let material=json!({"assertions":[],"content":{},"data":{"theme":{"bad":"incorrect unrelated","repaired":{"meaning":"café 雨"},"tail":"unverified"}},
            "derivative":"K03","discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        let typed=crate::owned_decode::creator_tree::type_proposal(&material)?;
        let compact=crate::owned_decode::creator_tree::compact_blueprint(&typed)?;
        let answer=serde_json::to_string(&compact)?;
        let first=answer.find("{\"o\":[\"meaning\"]}").unwrap();
        let end=answer.find("{\"s\":\"café 雨\"}").unwrap()+"{\"s\":\"café 雨\"}".len();
        let mut pieces=(0..=255u16).map(|v|((8+v).to_string(),json!([v]))).collect::<serde_json::Map<_,_>>();
        // Actual BPE piece crosses preceding unconfirmed comma into the
        // selected subtree. It must not receive target loss.
        pieces.insert("900".into(),json!(&answer.as_bytes()[first-1..first+1]));
        let mut labels=vec![1i64];let mut at=0;
        while at<answer.len(){if at==first-1{labels.push(900);at+=2}else{labels.push(answer.as_bytes()[at]as i64+8);at+=1;}}
        labels.push(2);
        let lex=json!({"bos":1,"eos":2,"pieces":pieces});
        let paths=BTreeSet::from(["/data/theme/repaired".to_owned()]);
        let targets=masks(&compact,&answer,&labels,&lex,&paths,&mut b)?;
        assert_eq!(targets.last(),Some(&IGNORE));
        assert_eq!(targets[labels.iter().position(|v|*v==900).unwrap()-1],IGNORE);
        let mut expected=Vec::new();
        for byte in answer.as_bytes()[first+1..end].iter(){expected.push(*byte as i64+8);}
        assert_eq!(targets.iter().copied().filter(|v|*v!=IGNORE).collect::<Vec<_>>(),expected);
        Ok(())
    }
}
