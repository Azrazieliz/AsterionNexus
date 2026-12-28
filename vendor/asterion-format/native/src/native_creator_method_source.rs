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
/// Acquired operation mappings are independent of edge-order interpretation.
/// Every field is an exact, unanimous source-role span. A partial mapping,
/// alternate operation, conflicting argument, or missing completion witness
/// remains unavailable; the producer never guesses a native action from prose.
#[derive(Default)]
struct OperationBinding {
    arguments:BTreeMap<String,Value>,
    observations:BTreeMap<String,Value>,
    completion:Option<Value>,
    conflicted:bool,
}
fn insert_unique(map:&mut BTreeMap<String,Value>,key:String,value:Value)->bool{
    if let Some(previous)=map.get(&key){return previous==&value}
    map.insert(key,value);true
}
type Anchor=(String,usize,usize);
type BindingKey=(Anchor,Anchor,Anchor);
fn operation_bindings(source:&str,graph:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Anchor,Vec<Value>>>{
    let mut groups=BTreeMap::<BindingKey,OperationBinding>::new();
    for record in graph["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let fields=&record["jointFields"];
        if fields.get("operation").is_none()||fields.get("exception").is_some()||fields.get("condition").is_some(){continue}
        let Some((procedure,(pa,pz)))=agreed_span(record,"procedure",source,graph,b,c)?else{continue};
        let Some((step,(sa,sz)))=agreed_span(record,"step",source,graph,b,c)?else{continue};
        let Some((op,(oa,oz)))=agreed_span(record,"operation",source,graph,b,c)?else{continue};
        let mut spans=[(pa,pz),(sa,sz),(oa,oz)];spans.sort_unstable();
        if spans.windows(2).any(|p|p[0].1>p[1].0){continue}
        b.reserve((procedure.len()+step.len()+op.len()) as u64+512)?;
        let work=groups.entry(((procedure.into(),pa,pz),(step.into(),sa,sz),(op.into(),oa,oz))).or_default();
        // These are optional independent role records. An incomplete record
        // does not become an omitted input: reject its entire mapping.
        if ["port","from","selector"].iter().any(|f|fields.get(*f).is_some()){
            let port=agreed_span(record,"port",source,graph,b,c)?;
            let from=agreed_span(record,"from",source,graph,b,c)?;
            let selector=agreed_span(record,"selector",source,graph,b,c)?;
            if let (Some((port,ps)),Some((from,fs)),Some((selector,ss)))=(port,from,selector){
                if !matches!(from,"fact"|"literal")||(from=="literal"&&serde_json::from_str::<Value>(selector).is_err()){
                    work.conflicted=true;
                }else{
                    let value=json!({"port":port,"portSpan":ps,"from":from,"fromSpan":fs,"selector":selector,"selectorSpan":ss});
                    b.reserve(crate::native_program::value_bytes(&value,b.max_bytes,0)?+128)?;
                    if !insert_unique(&mut work.arguments,port.into(),value){work.conflicted=true;}
                }
            }else{work.conflicted=true;}
        }
        if ["field","resultPointer"].iter().any(|f|fields.get(*f).is_some()){
            let field=agreed_span(record,"field",source,graph,b,c)?;
            let pointer=agreed_span(record,"resultPointer",source,graph,b,c)?;
            if let (Some((field,fs)),Some((pointer,ps)))=(field,pointer){
                if !pointer.starts_with('/') {work.conflicted=true;}
                else{
                    let value=json!({"field":field,"fieldSpan":fs,"resultPointer":pointer,"resultPointerSpan":ps});
                    b.reserve(crate::native_program::value_bytes(&value,b.max_bytes,0)?+128)?;
                    if !insert_unique(&mut work.observations,field.into(),value){work.conflicted=true;}
                }
            }else{work.conflicted=true;}
        }
        if ["completionPointer","completionOperator","completionValue"].iter().any(|f|fields.get(*f).is_some()){
            let pointer=agreed_span(record,"completionPointer",source,graph,b,c)?;
            let operator=agreed_span(record,"completionOperator",source,graph,b,c)?;
            let expected=agreed_span(record,"completionValue",source,graph,b,c)?;
            if let (Some((pointer,ps)),Some((operator,os)),Some((expected,vs)))=(pointer,operator,expected){
                if !pointer.starts_with('/')||!matches!(operator,"eq"|"ne"|"gt"|"ge"|"lt"|"le"|"present")||
                    serde_json::from_str::<Value>(expected).is_err(){work.conflicted=true;}
                else{
                    let value=json!({"resultPointer":pointer,"resultPointerSpan":ps,"operator":operator,
                        "operatorSpan":os,"value":expected,"valueSpan":vs});
                    b.reserve(crate::native_program::value_bytes(&value,b.max_bytes,0)?+128)?;
                    if work.completion.as_ref().is_some_and(|p|p!=&value){work.conflicted=true;}
                    else{work.completion=Some(value);}
                }
            }else{work.conflicted=true;}
        }
    }
    // Even two individually coherent operation candidates for the same
    // literal step are ambiguous to today's step-id graph. Never choose by
    // count, lexical order or proximity.
    let mut candidates=BTreeMap::<(Anchor,String),Vec<Option<Value>>>::new();
    for ((anchor,(step,sa,sz),(operation,oa,oz)),work) in groups{
        let binding=if work.conflicted{None}else{work.completion.map(|completion|json!({
            "step":step,"stepSpan":[sa,sz],"operation":operation,"operationSpan":[oa,oz],
            "arguments":work.arguments.into_values().collect::<Vec<_>>(),
            "observations":work.observations.into_values().collect::<Vec<_>>(),"completion":completion
        }))};
        candidates.entry((anchor,step)).or_default().push(binding);
    }
    let mut result=BTreeMap::<Anchor,Vec<Value>>::new();
    for ((anchor,_),mut choices) in candidates{
        b.charge(1,c)?;
        if choices.len()==1{if let Some(value)=choices.pop().flatten(){result.entry(anchor).or_default().push(value);}}
    }
    Ok(result)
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
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{summarize_policy(context,false,false,b,c)}
pub(super) fn summarize_branching(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{summarize_policy(context,true,false,b,c)}
pub(super) fn summarize_bound(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{summarize_policy(context,true,true,b,c)}
fn summarize_policy(context:&Value,branches_enabled:bool,bound:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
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
    let mut branches=BTreeMap::<(String,usize,usize),BTreeMap<(String,usize,usize),Vec<Edge>>>::new();
    for record in graph["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        // Never combine conditional or exception-bearing alternative roles
        // into unconditional procedure order.
        if record["jointFields"].get("exception").is_some(){continue}
        let conditional=record["jointFields"].get("condition").is_some();
        if conditional&&!branches_enabled{continue}
        let Some((procedure,(a,z)))=agreed_span(record,"procedure",source,graph,b,c)?else{continue};
        let Some((before,(ba,bz)))=agreed_span(record,"before",source,graph,b,c)?else{continue};
        let Some((after,(aa,az)))=agreed_span(record,"after",source,graph,b,c)?else{continue};
        let distinct=|(a,z):(usize,usize),(x,y):(usize,usize)|z<=x||y<=a;
        if !distinct((a,z),(ba,bz))||!distinct((a,z),(aa,az))||!distinct((ba,bz),(aa,az)){continue}
        let item=json!({"sourceRoot":root,"procedureSpan":[a,z],"beforeSpan":[ba,bz],"afterSpan":[aa,az],
            "window":record["window"],"objectPointer":record["objectPointer"],"basis":"joint-acquired-role-complete-frontier-agreement"});
        let size=crate::native_program::value_bytes(&item,b.max_bytes,0)?;
        b.reserve(size.checked_add((before.len()+after.len()+procedure.len())as u64+512).ok_or("E_LIMIT: actual written procedure graph")?)?;
        if conditional{
            // Exact occurrence only: equal labels in different cases cannot
            // silently become the same guard. Never assume exhaustiveness,
            // negation or exclusive cases from a learned literal.
            let Some((condition,(ca,cz)))=agreed_span(record,"condition",source,graph,b,c)?else{continue};
            if !distinct((ca,cz),(a,z))||!distinct((ca,cz),(ba,bz))||!distinct((ca,cz),(aa,az)){continue}
            let mut witness=item;witness["conditionSpan"]=json!([ca,cz]);
            if bound{
                // Exact separately typed source fields within the acquired
                // conditional clause, not a parser of arbitrary prose.
                let field=agreed_span(record,"conditionField",source,graph,b,c)?;
                let operator=agreed_span(record,"conditionOperator",source,graph,b,c)?;
                let value=agreed_span(record,"conditionValue",source,graph,b,c)?;
                if let (Some((field,fs)),Some((operator,os)),Some((value,vs)))=(field,operator,value){
                    let mut spans=[fs,os,vs];spans.sort_unstable();
                    if spans.iter().all(|(a,z)|ca<=*a&&*z<=cz)&&spans.windows(2).all(|p|p[0].1<=p[1].0){
                        witness["conditionBinding"]=json!({"field":field,"operator":operator,"value":value,
                            "fieldSpan":fs,"operatorSpan":os,"valueSpan":vs});
                    }
                }
            }
            let extent=(condition.len()as u64).checked_add(256).ok_or("E_LIMIT: actual written branch")?;
            b.reserve(extent)?;
            branches.entry((procedure.to_owned(),a,z)).or_default().entry((condition.to_owned(),ca,cz))
                .or_default().push(Edge{before:before.to_owned(),after:after.to_owned(),witness});
            continue
        }
        groups.entry((procedure.to_owned(),a,z)).or_default().entry((before.to_owned(),after.to_owned(),ba,bz,aa,az))
            .or_insert(Edge{before:before.to_owned(),after:after.to_owned(),witness:item});
    }
    let mut bindings=if bound&&goals["optionalAuthoredProcedureSynthesis"]["operationBindings"].is_string(){operation_bindings(source,graph,b,c)?}else{BTreeMap::new()};
    if groups.is_empty()&&branches.is_empty()&&bindings.is_empty(){return Ok(None)}
    for key in branches.keys().chain(bindings.keys()){groups.entry(key.clone()).or_default();}
    let mut procedures=Vec::new();
    for((name,a,z),edges)in groups{
        let rows=edges.into_values().collect::<Vec<_>>();
        let mut procedure=json!({"procedure":name,"procedureSourceSpan":[a,z],"ordering":order(&rows,b,c)?});
        if let Some(actual)=bindings.remove(&(name.clone(),a,z)){procedure["operationBindings"]=json!(actual);}
        if branches_enabled{
            let mut cases=Vec::new();
            for((condition,ca,cz),branch)in branches.remove(&(name,a,z)).unwrap_or_default(){
                // Compute a genuinely different plan under each explicitly
                // evidenced guard, including shared prerequisites. Cycles
                // stay local to that case, never contaminate the shared plan.
                let all=rows.iter().chain(branch.iter()).cloned().collect::<Vec<_>>();
                b.charge(u64::try_from(all.len())?,c)?;
                let ordering=order(&all,b,c)?;
                let extent=crate::native_program::value_bytes(&ordering,b.max_bytes,0)?;
                b.reserve(extent.checked_add(256).ok_or("E_LIMIT: retained conditional procedure schedule")?)?;
                let mut result=json!({"condition":condition,"conditionSourceSpan":[ca,cz],
                    "orderingIfApplicable":ordering,"applicabilityEstablished":false});
                if bound{
                    // Every acquired guarded edge must agree on exactly
                    // the same typed conditional occurrence.
                    if let Some(first)=branch.first().map(|e|&e.witness["conditionBinding"]).filter(|v|v.is_object()){
                        if branch.iter().all(|e|e.witness["conditionBinding"]==*first){result["conditionBinding"]=first.clone();}
                    }
                }
                cases.push(result);
            }
            procedure["conditionalOrdering"]=json!(cases);procedure["conditionsExhaustive"]=json!(false);
            procedure["conditionsMutuallyExclusive"]=json!(false);
        }
        procedures.push(procedure);
    }
    Ok(Some(json!({"schema":if bound{"asterion.creator-authored-procedure-synthesis/3"}else if branches_enabled{"asterion.creator-authored-procedure-synthesis/2"}else{"asterion.creator-authored-procedure-synthesis/1"},"sourceRoot":root,
        "procedures":procedures,"scope":"explicit exact source literal role bindings, not document reading order",
        "independentlyAccepted":false,"canonicalTruth":false,"semanticEntailmentEstablished":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn acquired_operation_bindings_keep_exact_args_and_observed_completion()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="Method transform native.normalize amplitude literal 2 verified /result/ok eq true native.other";
        let span=|s:&str|{let a=source.find(s).unwrap();json!([[a,a+s.len()]])};
        let make=|operation:&str,window:&str|{
            let fields=json!({"procedure":"Method","step":"transform","operation":operation,"port":"amplitude",
                "from":"literal","selector":"2","field":"verified","resultPointer":"/result/ok",
                "completionPointer":"/result/ok","completionOperator":"eq","completionValue":"true"});
            let spans=fields.as_object().unwrap().iter().map(|(key,value)|(key.clone(),span(value.as_str().unwrap()))).collect::<serde_json::Map<_,_>>();
            let row=json!({"window":window,"objectPointer":"/binding","jointFields":fields,"exactRoleSpans":spans});
            let roles=row["jointFields"].as_object().unwrap().iter().map(|(key,value)|json!({
                "path":format!("/binding/{key}"),"value":value,"unanimousCompleteFrontier":true,
                "candidateLiteralLocations":[{"originalByteSpan":row["exactRoleSpans"][key][0],"allAlternativesSupport":true}]})).collect::<Vec<_>>();
            (row,json!({"window":window,"allAlternativesComplete":true,"typedRoleHypotheses":roles}))
        };
        let (one,r)=make("native.normalize","w/0");
        let graph=json!({"jointSourceIncidence":[one.clone()],"localAcquiredRoleGraphs":[r.clone()]});
        let bindings=operation_bindings(source,&graph,&mut b,&cancel)?;
        let value=&bindings.values().next().unwrap()[0];
        assert_eq!(value["operation"],"native.normalize");
        assert_eq!(value["arguments"][0]["selector"],"2");
        assert_eq!(value["completion"]["value"],"true");
        let (conflict,rc)=make("native.other","w/1");
        assert!(operation_bindings(source,&json!({"jointSourceIncidence":[one,conflict],"localAcquiredRoleGraphs":[r,rc]}),&mut b,&cancel)?.is_empty());
        Ok(())
    }
    #[test]fn unconditional_exact_source_method_exposes_actual_owned_planner()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="Method inspect prepare";let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let span=|s:&str|{let a=source.find(s).unwrap();json!([a,a+s.len()])};
        let report=json!({"schema":"asterion.creator-authored-procedure-synthesis/3","sourceRoot":root,
            "canonicalTruth":false,"independentlyAccepted":false,"procedures":[{"procedure":"Method","procedureSourceSpan":span("Method"),
            "ordering":{"strictEdges":[{"before":"inspect","after":"prepare","sourceWitness":{"sourceRoot":root,
                "procedureSpan":span("Method"),"beforeSpan":span("inspect"),"afterSpan":span("prepare")}}]},
            "conditionalOrdering":[]}]});
        let mut candidate=json!({"derivative":"K02","data":{"methodology":{"writtenPolicy":{"source":source}}},"mechanisms":[],"operations":{},"exports":{}});
        let context=json!({"ownerExportPolicy":{},"task":{"authoredProcedureSynthesis":report}});
        assert!(enact(&mut candidate.clone(),&context,&mut b,&c)?.is_null());
        let installed=enact_transfer(&mut candidate,&context,&mut b,&c)?;
        assert_eq!(installed["operation"],"methodology.plan-procedure");
        assert!(candidate["exports"]["methodology.plan-procedure"].is_object());
        let mut meter=crate::operative::Budget::new(crate::operative::Limits::default(),&c);
        let actual=crate::native_program::methodology_procedure::plan(source,&candidate["data"]["authoredProcedureIntent"],
            &json!({}),&json!([{"procedureSourceSpan":span("Method"),"step":"inspect"}]),&mut meter)?;
        assert_eq!(actual["procedures"][0]["readyUnderKnownFacts"],json!(["prepare"]));
        assert_eq!(actual["procedures"][0]["executionEstablished"],false);
        Ok(())
    }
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
    #[test]fn conditional_cases_apply_shared_prerequisites_without_merging_opposing_branches()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="Method inspect prepare apply compare wet dry";let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let record=|a:&str,z:&str,condition:Option<&str>,index:usize| {
            let mut fields=json!({"procedure":"Method","before":a,"after":z});
            if let Some(condition)=condition{fields["condition"]=json!(condition);}
            let spans=fields.as_object().unwrap().iter().map(|(key,value)| {
                let literal=value.as_str().unwrap();let start=source.find(literal).unwrap();
                (key.clone(),json!([[start,start+literal.len()]]))
            }).collect::<serde_json::Map<_,_>>();
            json!({"window":format!("w/{index}"),"alternative":0,"objectPointer":"/step","jointFields":fields,"exactRoleSpans":spans})
        };
        let rows=vec![record("inspect","prepare",None,0),record("prepare","apply",Some("wet"),1),
            record("apply","compare",Some("wet"),2),record("compare","apply",Some("dry"),3)];
        let graph=rows.iter().map(|row|{
            let roles=row["jointFields"].as_object().unwrap().iter().map(|(key,value)|json!({
                "path":format!("/step/{key}"),"value":value,"unanimousCompleteFrontier":true,
                "candidateLiteralLocations":[{"originalByteSpan":row["exactRoleSpans"][key][0],"allAlternativesSupport":true}]
            })).collect::<Vec<_>>();
            json!({"window":row["window"],"allAlternativesComplete":true,"typedRoleHypotheses":roles})
        }).collect::<Vec<_>>();
        let q=json!({"task":{"objective":{"goals":{"writtenMethodology":true,"authoredDocumentSha256":root}},"evidence":[{
            "root":root,"sha256":root,"bytes":source.len(),"native":{"claimsCanonicalTruth":false,
            "authoredWriting":{"schema":"asterion.authored-methodology-source/1","sha256":root,"bytes":source.len(),"observation":0},
            "observations":[{"selection":{"text":source}}],"semanticRelations":{"textual":{"jointSourceIncidence":rows,"localAcquiredRoleGraphs":graph}}}}]}});
        let old=summarize(&q,&mut b,&c)?.unwrap();
        assert!(old["procedures"][0].get("conditionalOrdering").is_none());
        let new=summarize_branching(&q,&mut b,&c)?.unwrap();
        let p=&new["procedures"][0];assert_eq!(p["ordering"],old["procedures"][0]["ordering"]);
        let cases=p["conditionalOrdering"].as_array().unwrap();assert_eq!(cases.len(),2);
        assert_eq!(cases[0]["condition"],"dry");assert_eq!(cases[0]["orderingIfApplicable"]["scheduleFrontiers"],json!([["compare","inspect"],["apply","prepare"]]));
        assert_eq!(cases[1]["condition"],"wet");assert_eq!(cases[1]["orderingIfApplicable"]["scheduleFrontiers"],json!([["inspect"],["prepare"],["apply"],["compare"]]));
        assert_eq!(p["conditionsExhaustive"],false);assert_eq!(p["conditionsMutuallyExclusive"],false);
        assert_eq!(cases[1]["applicabilityEstablished"],false);Ok(())
    }

}

/// Install the actual source-owned procedure task operation, not a new
/// learned success claim. The live signed profile is reopened each time.
pub(super) fn enact(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    enact_policy(candidate,context,false,b,c)
}
/// Newly authored Methodologies expose their actual executable capabilities
/// even if they contain no conditional clause. If the learned, source-
/// anchored policy already explicitly addresses the new scoped event-order
/// operand, bind that exact policy to the evaluator edition which supports
/// it; no invented author rule, scope, step, or source text.
pub(super) fn enact_transfer(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K02"{return Ok(Value::Null)}
    let policy=&candidate["data"]["methodology"]["writtenPolicy"];
    let mut upgraded=false;
    fn uses_event_order(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.charge(1,c)?;
        let p=&v["procedure"]["trace"];
        if p["from"]=="native"&&p["path"].as_str().is_some_and(|s|s.starts_with("/writing/semantic/eventOrder/")&&s.len()>"/writing/semantic/eventOrder/".len()){return Ok(true)}
        match v{
            Value::Object(m)=>for child in m.values(){if uses_event_order(child,b,c)?{return Ok(true)}},
            Value::Array(a)=>for child in a{if uses_event_order(child,b,c)?{return Ok(true)}},
            _=>{}
        }Ok(false)
    }
    if policy["schema"]=="asterion.written-method-rules/6"&&uses_event_order(&policy["rules"],b,c)?{
        if let Some(source)=policy["source"].as_str(){
            b.charge(source.len()as u64,c)?;
            let digest=format!("{:x}",Sha256::digest(source.as_bytes()));
            let goals=&context["task"]["objective"]["goals"];
            let originals=context["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==digest&&r["sha256"]==digest)
                .filter(|r|r["native"]["authoredWriting"]["schema"]=="asterion.authored-methodology-source/1"&&r["native"]["authoredWriting"]["sha256"]==digest)
                .filter(|r|r["native"]["observations"].as_array().into_iter().flatten().any(|o|o["selection"]["text"]==source)).count();
            if goals["writtenMethodology"]==true&&goals["authoredDocumentSha256"]==digest&&originals==1{
                candidate["data"]["methodology"]["writtenPolicy"]["schema"]=json!("asterion.written-method-rules/7");
                upgraded=true;
            }
        }
    }
    let mut receipt=enact_policy(candidate,context,true,b,c)?;
    if upgraded{
        if !receipt.is_object(){receipt=json!({"schema":"asterion.creator-authored-procedure-operation/1",
            "state":"source-derived-operational-methodology-interface","independentlyAccepted":false,"canonicalTruth":false});}
        receipt["writtenRuleEvaluator"]="asterion.written-method-rules/7".into();
        receipt["authorRulesAndLiteralUnchanged"]=json!(true);
    }
    Ok(receipt)
}
fn enact_policy(candidate:&mut Value,context:&Value,transfer:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K02"{return Ok(Value::Null)}
    let report=&context["task"]["authoredProcedureSynthesis"];
    if report["schema"]!="asterion.creator-authored-procedure-synthesis/3"||
        report["procedures"].as_array().is_none_or(|rows|!rows.iter().any(|r|
            (transfer&&(r["ordering"]["strictEdges"].as_array().is_some_and(|edges|!edges.is_empty())||
                r["operationBindings"].as_array().is_some_and(|bindings|!bindings.is_empty())))||
            r["conditionalOrdering"].as_array().is_some_and(|cases|cases.iter().any(|c|c["conditionBinding"].is_object())))){return Ok(Value::Null)}
    let Some(source)=candidate["data"]["methodology"]["writtenPolicy"]["source"].as_str()else{return Ok(Value::Null)};
    b.charge(source.len()as u64,c)?;
    if report["sourceRoot"]!=format!("{:x}",Sha256::digest(source.as_bytes())){return Ok(Value::Null)}
    let op="methodology.plan-procedure";let role="creator-authored-procedure-planner";
    let policy=&context["ownerExportPolicy"];
    if !policy.is_object()||!candidate["operations"].is_object()||!candidate["exports"].is_object()||
        candidate["operations"].get(op).is_some()||candidate["exports"].get(op).is_some()||
        candidate["mechanisms"].as_array().is_none_or(|rows|rows.iter().any(|row|row["key"]==role)){return Ok(Value::Null)}
    let roles=|keys:&[&str]|json!(keys.iter().map(|key|(*key,json!({"semantic_id":format!("asterion:methodology/{key}"),
        "native_type":format!("methodology:{key}"),"schema_revision":"asterion.native/1","shape":[],"unit":null,"frame":null,"orientation":null,
        "range":{"lower":null,"upper":null},"statuses":["known","unknown","conflicted","inapplicable"]}))).collect::<BTreeMap<_,_>>());
    let contract=json!({"id":"asterion.methodology.plan-procedure/1","version":1,"owner_revision":"self",
        "inputs":roles(&["facts","completed"]),"outputs":roles(&["schema","sourceSha256","procedures","scope","receiverModified","canonicalTruth","independentlyAccepted"]),
        "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1","fidelity":{},"reference_checks":[],
        "applicability":"owned-methodology-plan-procedure"});
    let reference=json!({"nativeRef":role});
    let query=json!({"op":"native.query","request":{"op":"record","fields":{"operation":{"op":"const","value":"get"},
        "kind":{"op":"const","value":"objects"},"revision":{"op":"const","value":"self"},
        "id":{"op":"const","value":{"nativeRef":"$profile"}},"limit":{"op":"const","value":1}}}});
    let get=|p:&str|json!({"op":"get","value":{"op":"var","name":"profile"},"path":p});
    let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":{"op":"let","bindings":[{"name":"profile","value":query}],"body":{"op":"methodology.plan-source-procedure",
            "source":get("/records/0/payload/data/methodology/writtenPolicy/source"),
            "procedure":get("/records/0/payload/data/authoredProcedureIntent"),
            "facts":{"op":"input","path":"/facts"},"completed":{"op":"input","path":"/completed"}}}});
    let mut proposed=candidate.clone();
    proposed["data"]["authoredProcedureIntent"]=report.clone();
    proposed["mechanisms"].as_array_mut().unwrap().push(json!({"key":role,"kernel":"native.program","mode":"deterministic","program":program,"contract":contract}));
    proposed["operations"][op]=reference.clone();
    proposed["exports"][op]=json!({"object":reference,"contract":contract,"policy":policy,"closureRoots":[
        {"table":"mechanisms","id":reference},{"table":"objects","id":{"nativeRef":"$profile"}}]});
    b.reserve(crate::native_program::value_bytes(&proposed,b.max_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: acquired Methodology proposal")?)?;
    *candidate=proposed;
    Ok(json!({"schema":"asterion.creator-authored-procedure-operation/1","state":"source-derived-owned-procedure-operation",
        "sourceRoot":report["sourceRoot"],"operation":op,"independentlyAccepted":false,"canonicalTruth":false}))
}
