//! Read the actual acquired K07 proposal tree without creating a package.
//! The projection supplies human-editable semantic fields, no allocation,
//! aliases postings, recognition confidence or canonical assignments.
use crate::{owned_inference::Budget,owned_decode::creator_tree,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn field(v:&Value)->Option<&str>{v.as_str().filter(|s|!s.trim().is_empty())}
fn display_strings(v:&Value,key:&str,b:&mut Budget,c:&AtomicBool)->Result<(Vec<String>,bool)>{
    let Some(rows)=v.as_array()else{return Ok((Vec::new(),v.is_null()))};
    let mut out=BTreeSet::new();let mut readable=true;
    for row in rows{
        b.charge(1,c)?;
        let actual=if row.is_string(){field(row)}else{field(&row[key])};
        if let Some(actual)=actual{
            b.reserve(actual.len()as u64+64)?;out.insert(actual.to_owned());
        }else{readable=false}
    }Ok((out.into_iter().collect(),readable))
}
pub(super) fn view(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let owner=&context["task"]["objective"]["selectedFamily"];
    let family=owner["canonicalNamespace"].as_str().filter(|s|!s.is_empty()).ok_or("E_SCOPE: exact selected taxonomy family")?;
    let names=owner["names"].as_array().filter(|a|!a.is_empty()).ok_or("E_SCOPE: exact family labels")?;
    let scope=owner["recognitionScope"].as_str().filter(|s|matches!(*s,"subject"|"image")).ok_or("E_SCOPE: actual selected taxonomy recognition scope")?;
    let roots=owner["sourcePin"].as_object().ok_or("E_SCOPE: exact selected taxonomy family source")?;
    if ["namespace","revision","sha256"].iter().any(|k|roots.get(*k).and_then(Value::as_str).is_none_or(str::is_empty)){
        return Err("E_SCOPE: exact selected taxonomy source pin".into())
    }
    let mut proposals=Vec::new();let mut incomplete=Vec::new();
    for (i,row)in decoded["values"].as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;
        let tree=&row["value"];
        let digest=crate::operative::digest_metered("creator-taxonomy-learned-tree/1",tree,&mut|n|b.charge(n,c))?;
        let Ok(candidate)=creator_tree::materialize_proposal(tree)else{incomplete.push(json!({"ordinal":i,"treeDigest":digest,"reason":"unreadable-native-tree"}));continue};
        if candidate["derivative"]!="K07"{
            incomplete.push(json!({"ordinal":i,"treeDigest":digest,"reason":"different-native-proposal-domain"}));continue
        }
        let term=&candidate["data"]["taxonomy"]["proposedTerm"];
        let Some(name)=field(&term["name"])else{incomplete.push(json!({"ordinal":i,"treeDigest":digest,"reason":"missing-learned-term-name"}));continue};
        let family_match=if let Some(label)=field(&term["family"]){label==family||names.iter().any(|x|x==label)}
            else{term["family"].as_array().is_some_and(|a|!a.is_empty()&&a.iter().all(|name|name==family||names.contains(name)))};
        let scope_match=term["recognitionScope"]==scope;
        let (aliases,aliases_readable)=display_strings(&term["aliases"],"text",b,c)?;
        let (broader,broader_readable)=display_strings(&term["broader"],"term",b,c)?;
        // No raw generated operation, identifier or writer request crosses
        // this display boundary. An uncertain family or role remains visible,
        // but cannot be silently attributed to the selected family.
        let record=json!({"ordinal":i,"typedProposalDigest":digest,"name":name,"definition":field(&term["definition"]),
            "aliases":aliases,"broaderTerms":broader,"actualProposedFamily":term["family"],"actualProposedScope":term["recognitionScope"],
            "familyMatchesSelected":family_match,"scopeMatchesSelected":scope_match,"aliasesReadable":aliases_readable,
            "broaderReadable":broader_readable,"familyAuthorityEstablished":false,"canonicalWrite":false});
        let extent=crate::native_program::value_bytes(&record,b.max_bytes,0)?;
        b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Creator taxonomy draft projection")?)?;
        proposals.push(record);
    }
    Ok(json!({"schema":"asterion.creator-taxonomy-draft-view/1","complete":decoded["complete"]==true,
        "proposalOnly":true,"canonicalWrite":false,"qualityAccepted":false,"selectedFamily":owner,
        "actualDecoderDigest":crate::operative::digest_metered("creator-taxonomy-native-proposal-output/1",decoded,&mut|n|b.charge(n,c))?,
        "proposals":proposals,"unresolvedCandidates":incomplete}))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_learned_tree_term_projection_never_returns_writer_payload()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32<<20,1_000_000);
        let context=json!({"task":{"objective":{"selectedFamily":{"canonicalNamespace":"HC","names":["Hair"],"recognitionScope":"subject",
            "sourcePin":{"namespace":"owner","revision":"a".repeat(64),"sha256":"b".repeat(64)}}}}});
        let proposal=|scope:&str|json!({"derivative":"K07","data":{"taxonomy":{"proposedTerm":{"family":["Hair"],"recognitionScope":scope,
            "name":"layered braid","definition":"A braid whose strands overlap in layers.","aliases":[{"text":"layered plait","locale":"en"}],
            "broader":[{"relation":"broader","term":"braid"}]}}},"objects":[],"assertions":[],"content":{},"discovery":{},"exports":{"write":"untrusted"},
            "mechanisms":[],"operations":{"allocate":"untrusted"},"relations":[],"uncertainty":[]});
        let out=json!({"complete":true,"values":[{"value":creator_tree::type_proposal(&proposal("subject"))?},
            {"value":creator_tree::type_proposal(&proposal("image"))?}]});
        let result=view(&out,&context,&mut b,&c)?;
        assert_eq!(result["proposals"][0]["aliases"],json!(["layered plait"]));
        assert_eq!(result["proposals"][0]["broaderTerms"],json!(["braid"]));
        assert_eq!(result["proposals"][0]["scopeMatchesSelected"],true);
        assert_eq!(result["proposals"][1]["scopeMatchesSelected"],false);
        assert!(result.to_string().find("untrusted").is_none());
        assert_eq!(result["canonicalWrite"],false);Ok(())
    }
}
