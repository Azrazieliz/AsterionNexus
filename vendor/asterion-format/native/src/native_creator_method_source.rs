//! Source-local procedure composition for unfamiliar written Methodologies.
//! Actual acquired role bindings supply edges, not generic keywords or the
//! document's physical reading order. Compose only a common exact procedure
//! anchor; separate occurrences and alternative roles remain unresolved.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[derive(Clone)]
struct Edge{before:String,after:String,witness:Value}
fn agreed_span<'a>(record:&Value,field:&str,source:&'a str,graph:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(&'a str,(usize,usize))>>{
    let Some(literal)=record["jointFields"][field].as_str().filter(|v|!v.is_empty())else{return Ok(None)};
    let Some(object)=record["objectPointer"].as_str()else{return Ok(None)};
    let path=format!("{object}/{}",field.replace('~',"~0").replace('/',"~1"));
    let Some(window)=graph["localAcquiredRoleGraphs"].as_array().into_iter().flatten().find(|w|w["window"]==record["window"]&&w["allAlternativesComplete"]==true)else{return Ok(None)};
    let Some(role)=window["typedRoleHypotheses"].as_array().into_iter().flatten().find(|r|r["path"]==path&&r["value"]==literal&&r["unanimousCompleteFrontier"]==true)else{return Ok(None)};
    let mut matches=BTreeSet::new();
    for span in record["exactRoleSpans"][field].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let(Some(a),Some(z))=(span[0].as_u64().and_then(|v|usize::try_from(v).ok()),span[1].as_u64().and_then(|v|usize::try_from(v).ok()))else{continue};
        if a>=z||source.get(a..z)!=Some(literal){continue}
        if role["candidateLiteralLocations"].as_array().into_iter().flatten().any(|s|s["originalByteSpan"]==*span&&s["allAlternativesSupport"]==true){matches.insert((a,z));}
    }
    // A repeated same name is not a unique procedure anchor.
    if matches.len()!=1{return Ok(None)}
    let(a,z)=*matches.first().unwrap();Ok(Some((&source[a..z],(a,z))))
}
fn order(edges:&[Edge],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut outgoing=BTreeMap::<String,BTreeSet<String>>::new();let mut incoming=BTreeMap::<String,usize>::new();
    for edge in edges{
        b.charge(1,c)?;
        incoming.entry(edge.before.clone()).or_default();incoming.entry(edge.after.clone()).or_default();
        if outgoing.entry(edge.before.clone()).or_default().insert(edge.after.clone()){*incoming.get_mut(&edge.after).unwrap()+=1}
    }
    let mut frontier=incoming.iter().filter(|(_,n)|**n==0).map(|(v,_)|v.clone()).collect::<BTreeSet<_>>();
    let mut layers=Vec::new();let mut covered=0;
    while !frontier.is_empty(){
        let current=std::mem::take(&mut frontier);covered+=current.len();
        for node in &current{for z in outgoing.get(node).into_iter().flatten(){
            b.charge(1,c)?;let n=incoming.get_mut(z).unwrap();*n-=1;if *n==0{frontier.insert(z.clone());}
        }}
        layers.push(current);
    }
    let complete=covered==incoming.len();
    Ok(json!({"state":if complete{"acyclic-provisional-procedure"}else{"cyclic-provisional-procedure"},
        "strictEdges":edges.iter().map(|e|json!({"before":e.before,"after":e.after,"sourceWitness":e.witness})).collect::<Vec<_>>(),
        "scheduleFrontiers":if complete{json!(layers)}else{Value::Null},
        "cycleOrBlockedSteps":incoming.into_iter().filter(|(_,n)|*n>0).map(|(node,_)|node).collect::<Vec<_>>(),
        "onlyExplicitEdgesPrescribeOrder":true,"authorIntentEstablished":false}))
}
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];if goals["writtenMethodology"]!=true{return Ok(None)}
    let Some(root)=goals["authoredDocumentSha256"].as_str()else{return Ok(None)};
    let mut rows=context["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root&&r["sha256"]==root);
    let Some(row)=rows.next()else{return Ok(None)};if rows.next().is_some(){return Ok(None)}
    let native=&row["native"];let authored=&native["authoredWriting"];
    if native["claimsCanonicalTruth"]!=false||authored["schema"]!="asterion.authored-methodology-source/1"||authored["sha256"]!=root||authored["bytes"]!=row["bytes"]{return Ok(None)}
    let Some(index)=authored["observation"].as_u64().and_then(|v|usize::try_from(v).ok())else{return Ok(None)};
    let Some(source)=native["observations"].as_array().and_then(|a|a.get(index)).and_then(|v|v["selection"]["text"].as_str())else{return Ok(None)};
    b.charge(source.len()as u64/8+1,c)?;
    if row["bytes"]!=source.len()||format!("{:x}",Sha256::digest(source.as_bytes()))!=root{return Ok(None)}
    let graph=&native["semanticRelations"]["textual"];
    let mut groups=BTreeMap::<(String,usize,usize),BTreeMap<(String,String,usize,usize,usize,usize),Edge>>::new();
    for record in graph["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        // Never combine conditional or exception-bearing alternative roles
        // into unconditional procedure order.
        if record["jointFields"].get("condition").is_some()||record["jointFields"].get("exception").is_some(){continue}
        let Some((procedure,(a,z)))=agreed_span(record,"procedure",source,graph,b,c)?else{continue};
        let Some((before,(ba,bz)))=agreed_span(record,"before",source,graph,b,c)?else{continue};
        let Some((after,(aa,az)))=agreed_span(record,"after",source,graph,b,c)?else{continue};
        let distinct=|(a,z):(usize,usize),(x,y):(usize,usize)|z<=x||y<=a;
        if !distinct((a,z),(ba,bz))||!distinct((a,z),(aa,az))||!distinct((ba,bz),(aa,az)){continue}
        let item=json!({"sourceRoot":root,"procedureSpan":[a,z],"beforeSpan":[ba,bz],"afterSpan":[aa,az],
            "window":record["window"],"objectPointer":record["objectPointer"],"basis":"joint-acquired-role-complete-frontier-agreement"});
        let size=crate::native_program::value_bytes(&item,b.max_bytes,0)?;
        b.reserve(size.checked_add((before.len()+after.len()+procedure.len())as u64+512).ok_or("E_LIMIT: actual written procedure graph")?)?;
        groups.entry((procedure.to_owned(),a,z)).or_default().entry((before.to_owned(),after.to_owned(),ba,bz,aa,az))
            .or_insert(Edge{before:before.to_owned(),after:after.to_owned(),witness:item});
    }
    if groups.is_empty(){return Ok(None)}
    let mut procedures=Vec::new();
    for((name,a,z),edges)in groups{
        let rows=edges.into_values().collect::<Vec<_>>();
        procedures.push(json!({"procedure":name,"procedureSourceSpan":[a,z],"ordering":order(&rows,b,c)?}));
    }
    Ok(Some(json!({"schema":"asterion.creator-authored-procedure-synthesis/1","sourceRoot":root,
        "procedures":procedures,"scope":"explicit exact source literal role bindings, not document reading order",
        "independentlyAccepted":false,"canonicalTruth":false,"semanticEntailmentEstablished":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn independent_edges_compose_without_implying_sibling_order_and_cycles_remain_unresolved()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let edge=|a:&str,z:&str|Edge{before:a.into(),after:z.into(),witness:Value::Null};
        let mut edges=vec![edge("inspect","apply"),edge("prepare","apply"),edge("apply","compare")];
        let plan=order(&edges,&mut b,&c)?;
        assert_eq!(plan["scheduleFrontiers"],json!([["inspect","prepare"],["apply"],["compare"]]));
        assert_eq!(plan["strictEdges"].as_array().unwrap().len(),3);
        edges.push(edge("compare","inspect"));assert!(order(&edges,&mut b,&c)?["scheduleFrontiers"].is_null());Ok(())
    }
    #[test]fn only_same_exact_procedure_occurrence_can_merge_edges()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="Method inspect prepare apply compare";let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let record=|a:&str,z:&str,index:u64|{let start=source.find(a).unwrap();let end=source.find(z).unwrap();
            json!({"window":format!("w/{index}"),"alternative":0,"objectPointer":"/step","jointFields":{"procedure":"Method","before":a,"after":z},
                "exactRoleSpans":{"procedure":[[0,6]],"before":[[start,start+a.len()]],"after":[[end,end+z.len()]]}})};
        let rows=vec![record("inspect","apply",0),record("prepare","apply",1),record("apply","compare",2)];
        let graph=rows.iter().map(|row|{
            let roles=["procedure","before","after"].iter().map(|key|json!({"path":format!("/step/{key}"),"value":row["jointFields"][*key],
                "unanimousCompleteFrontier":true,"candidateLiteralLocations":[{"originalByteSpan":row["exactRoleSpans"][*key][0],"allAlternativesSupport":true}]})).collect::<Vec<_>>();
            json!({"window":row["window"],"allAlternativesComplete":true,"typedRoleHypotheses":roles})
        }).collect::<Vec<_>>();
        let mut q=json!({"task":{"objective":{"goals":{"writtenMethodology":true,"authoredDocumentSha256":root}},"evidence":[{
            "root":root,"sha256":root,"bytes":source.len(),"native":{"claimsCanonicalTruth":false,
            "authoredWriting":{"schema":"asterion.authored-methodology-source/1","sha256":root,"bytes":source.len(),"observation":0},
            "observations":[{"selection":{"text":source}}],"semanticRelations":{"textual":{"jointSourceIncidence":rows,"localAcquiredRoleGraphs":graph}}}}]}});
        let actual=summarize(&q,&mut b,&c)?.unwrap();
        assert_eq!(actual["procedures"][0]["ordering"]["scheduleFrontiers"],json!([["inspect","prepare"],["apply"],["compare"]]));
        q["task"]["evidence"][0]["native"]["semanticRelations"]["textual"]["localAcquiredRoleGraphs"][1]["typedRoleHypotheses"][0]["unanimousCompleteFrontier"]=json!(false);
        let actual=summarize(&q,&mut b,&c)?.unwrap();
        assert_eq!(actual["procedures"][0]["ordering"]["strictEdges"].as_array().unwrap().len(),2);Ok(())
    }
}
