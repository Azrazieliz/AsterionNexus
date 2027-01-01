//! Persistent, provenance-bearing, finite relational inference. Predicates,
//! types, rules, identities and contexts are file-owned data. Explicit
//! negation is paraconsistent; absence is unknown. A belief/hypothesis is
//! never promoted to an observed fact. This pure kernel grants no authority.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Map,Value};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};

const SCHEMA:&str="asterion.semantic-memory/1";
type Substitution=BTreeMap<String,Value>;
#[derive(Clone)]
struct Fact{atom:Value,key:String,tier:u8,proof:Value,additional_source_proofs:Vec<Value>}
type RelationKey=(String,String,bool);
fn relation_key(atom:&Value)->RelationKey{
    (atom["predicate"].as_str().unwrap_or_default().into(),atom["scope"].as_str().unwrap_or_default().into(),atom["negative"]==true)
}
fn index_fact(index:&mut BTreeMap<RelationKey,Vec<usize>>,fact:&Fact,i:usize,held:&mut u64,b:&mut Budget<'_>)->Result<()>{
    let key=relation_key(&fact.atom);
    let bytes=if index.contains_key(&key){16}else{key.0.len()as u64+key.1.len()as u64+192};
    *held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: exact scoped semantic relation index")?;
    b.charge(bytes.div_ceil(8)+1,0)?;
    index.entry(key).or_default().push(i);Ok(())
}

fn text<'a>(value:&'a Value,key:&str)->Result<&'a str>{
    value[key].as_str().filter(|s|!s.is_empty()&&!s.chars().any(char::is_control))
        .ok_or_else(||format!("E_TYPE: semantic {key}").into())
}
fn rows<'a>(value:&'a Value,key:&str)->Result<&'a Vec<Value>>{
    value[key].as_array().ok_or_else(||format!("E_TYPE: semantic {key} array").into())
}
fn account(value:&Value,held:&mut u64,b:&mut Budget<'_>)->Result<()> {
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    *held=held.checked_add(bytes.checked_mul(4).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: semantic record extent")?)
        .filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: semantic memory resident frontier")?;
    b.charge(bytes.div_ceil(8)+1,0)
}
fn atom_key(atom:&Value)->Result<String>{operative::digest("semantic-ground-atom/1",atom)}
fn signature<'a>(atom:&Value,signatures:&'a Map<String,Value>)->Result<&'a Vec<Value>>{
    let predicate=text(atom,"predicate")?;
    let signature=signatures.get(predicate).ok_or("E_TYPE: semantic predicate has no declared typed signature")?;
    let types=signature.as_array().ok_or("E_TYPE: semantic predicate argument types")?;
    if types.iter().any(|t|t.as_str().is_none_or(str::is_empty)){return Err("E_TYPE: semantic predicate role type".into());}
    if atom.as_object().is_none_or(|o|o.len()!=4)||atom["negative"].as_bool().is_none()||
        atom["scope"].as_str().is_none_or(str::is_empty)||rows(atom,"arguments")?.len()!=types.len(){
        return Err("E_TYPE: exact scoped semantic atom".into());
    }
    Ok(types)
}
fn check_atom(atom:&Value,signatures:&Map<String,Value>,variables:Option<&Map<String,Value>>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let types=signature(atom,signatures)?;let mut used=BTreeSet::new();
    for(term,kind)in rows(atom,"arguments")?.iter().zip(types){
        b.charge(1,0)?;
        let fields=term.as_object().ok_or("E_TYPE: explicitly typed semantic term")?;
        if let Some(name)=term["var"].as_str(){
            if fields.len()!=1||variables.and_then(|v|v.get(name))!=Some(kind){return Err("E_TYPE: undeclared semantic rule variable".into());}
            used.insert(name.to_owned());continue;
        }
        if fields.len()!=2||term["type"]!=*kind{return Err("E_TYPE: semantic term type differs from predicate role".into());}
        let concrete=if fields.contains_key("entity"){
            term["entity"].as_str().is_some_and(|s|!s.is_empty())
        }else if fields.contains_key("claim"){
            term["claim"].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()))
        }else if fields.contains_key("literal"){
            !term["literal"].is_object()&&!term["literal"].is_array()
        }else{false};
        if !concrete{return Err("E_TYPE: semantic term requires an identity, proposition reference or literal".into());}
    }
    Ok(used)
}
fn match_atom(pattern:&Value,actual:&Value,bindings:&Substitution)->Option<Substitution>{
    if pattern["predicate"]!=actual["predicate"]||pattern["negative"]!=actual["negative"]||pattern["scope"]!=actual["scope"]{return None;}
    let mut result=bindings.clone();
    for(left,right)in pattern["arguments"].as_array()?.iter().zip(actual["arguments"].as_array()?){
        if let Some(name)=left["var"].as_str(){
            if result.get(name).is_some_and(|old|old!=right){return None;}
            result.insert(name.to_owned(),right.clone());
        }else if left!=right{return None;}
    }
    Some(result)
}
fn substitute(pattern:&Value,bindings:&Substitution)->Result<Value>{
    let mut result=pattern.clone();
    for term in result["arguments"].as_array_mut().ok_or("E_TYPE: semantic rule arguments")?{
        if let Some(name)=term["var"].as_str(){*term=bindings.get(name).ok_or("E_TYPE: unsafe unbound semantic conclusion")?.clone();}
    }
    Ok(result)
}
fn opposite(atom:&Value)->Value{
    let mut result=atom.clone();result["negative"]=json!(atom["negative"]==false);result
}
fn truth(atom:&Value,facts:&[Fact],tier:u8)->Value{
    let opposite=opposite(atom);
    let positive=facts.iter().filter(|f|f.tier==tier&&f.atom==*atom).map(|f|f.key.clone()).collect::<Vec<_>>();
    let negative=facts.iter().filter(|f|f.tier==tier&&f.atom==opposite).map(|f|f.key.clone()).collect::<Vec<_>>();
    json!({"value":match(positive.is_empty(),negative.is_empty()){(false,true)=>"supported",(true,false)=>"refuted",(false,false)=>"inconsistent",_=>"unknown"},
        "supports":positive,"opposes":negative})
}
fn snapshot_payload(state:&Value)->Value{
    let mut payload=json!({"schema":SCHEMA,"signatures":state["signatures"],"facts":state["facts"],"rules":state["rules"],"parent":state["parent"]});
    // Historical snapshots retain their exact prior digest. Explicitly
    // revised contexts remember source-specific retractions across reopen.
    if let Some(retractions)=state.get("retractions"){payload["retractions"]=retractions.clone();}
    payload
}
fn source_record(record:&Value,b:&mut Budget<'_>)->Result<()> {
    text(record,"id")?;
    let origin=text(record,"origin")?;
    if !matches!(origin,"observed"|"source-assertion"|"hypothesis"|"authoritative-source"){
        return Err("E_TYPE: explicit semantic evidence status; inferred facts cannot be injected as observations".into());
    }
    let sources=rows(record,"sources")?;
    if sources.is_empty()||sources.iter().any(|v|v.as_str().is_none_or(str::is_empty)){
        return Err("E_EVIDENCE: semantic premise needs actual retained source references".into());
    }
    // Authentication belongs to the calling signed file/host. The kernel
    // retains attributed authority and cannot elevate it to a trust grant.
    if origin=="authoritative-source"&&record["authority"].as_str().is_none_or(str::is_empty){
        return Err("E_EVIDENCE: authoritative source attribution is missing".into());
    }
    b.charge(sources.len()as u64+1,0)
}
fn mutate(base:&mut Vec<Value>,add:&Value,remove:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let mut invalidated=Vec::new();
    if let Some(ids)=remove.as_array(){
        let names=ids.iter().map(|v|v.as_str().ok_or("E_TYPE: semantic retraction identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if names.len()!=ids.len(){return Err("E_CONFLICT: repeated semantic retraction".into());}
        for id in &names{if !base.iter().any(|row|row["id"]==*id){return Err("E_STALE: semantic retraction no longer exists".into());}}
        base.retain(|row|{let removed=names.contains(row["id"].as_str().unwrap_or_default());if removed{invalidated.push(row["id"].as_str().unwrap_or_default().into());}!removed});
    }else if !remove.is_null(){return Err("E_TYPE: semantic retractions".into());}
    if let Some(rows)=add.as_array(){for row in rows{
        b.branch()?;source_record(row,b)?;
        if base.iter().any(|prior|prior["id"]==row["id"]){return Err("E_CONFLICT: replace semantic records by explicit retract and append".into());}
        base.push(row.clone());
    }}else if !add.is_null(){return Err("E_TYPE: semantic additions".into());}
    Ok(invalidated)
}

/// A state is an ordinary immutable native value suitable for the existing
/// Knowledge/revision storage. Mutation uses an exact parent revision; all
/// conclusions are recomputed from surviving base evidence, so retracting an
/// earlier event removes dependent conclusions without orphaned truth caches.
pub(crate) fn reason(state:&Value,request:&Value,b:&mut Budget<'_>)->Result<Value>{
    if !request.is_object(){return Err("E_TYPE: semantic reasoning request object".into());}
    let mut held=0;account(state,&mut held,b)?;account(request,&mut held,b)?;
    let creating=state.is_null();
    if !creating&&(state["schema"]!=SCHEMA||state["revision"]!=operative::digest("semantic-memory-revision/1",&snapshot_payload(state))?){
        return Err("E_INTEGRITY: semantic memory revision differs from its retained contents".into());
    }
    let mut next=if creating{json!({"schema":SCHEMA,"signatures":{},"facts":[],"rules":[],"parent":Value::Null})}else{snapshot_payload(state)};
    let changing=["addFacts","removeFacts","addRules","removeRules","signatures"].iter().any(|key|request.get(*key).is_some());
    if changing&&!creating&&request["baseRevision"]!=state["revision"]{return Err("E_STALE: exact semantic memory parent revision required".into());}
    if changing{next["parent"]=if creating{Value::Null}else{state["revision"].clone()};}
    if let Some(signatures)=request["signatures"].as_object(){
        let destination=next["signatures"].as_object_mut().ok_or("E_TYPE: semantic signatures")?;
        for(name,types)in signatures{
            if name.is_empty()||types.as_array().is_none_or(|rows|rows.iter().any(|kind|kind.as_str().is_none_or(str::is_empty))){return Err("E_TYPE: semantic signature declaration".into());}
            if destination.get(name).is_some_and(|prior|prior!=types){return Err("E_INCOMPATIBLE: semantic predicate signature requires a new identity".into());}
            destination.insert(name.clone(),types.clone());
        }
    }else if !request["signatures"].is_null(){return Err("E_TYPE: semantic signature map".into());}
    let mut invalidated=mutate(next["facts"].as_array_mut().ok_or("E_TYPE: retained semantic facts")?,&request["addFacts"],&request["removeFacts"],b)?;
    invalidated.extend(mutate(next["rules"].as_array_mut().ok_or("E_TYPE: retained semantic rules")?,&request["addRules"],&request["removeRules"],b)?);
    let mut retractions=BTreeSet::<String>::new();
    if let Some(previous)=next.get("retractions"){
        for id in previous.as_array().ok_or("E_TYPE: retained semantic source retractions")?{
            let id=id.as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: exact retracted semantic source identity")?;
            if !retractions.insert(id.to_owned()){return Err("E_CONFLICT: repeated retained semantic retraction".into());}
        }
    }
    retractions.extend(invalidated.iter().cloned());
    for key in ["addFacts","addRules"]{for row in request[key].as_array().into_iter().flatten(){
        // Only an explicit caller mutation can restore an exact retracted
        // source. Merely reopening a retained Knowledge handle cannot.
        retractions.remove(text(row,"id")?);
    }}
    if next.get("retractions").is_some()||!retractions.is_empty(){next["retractions"]=json!(retractions);}
    let signatures=next["signatures"].as_object().ok_or("E_TYPE: semantic signatures")?;
    for(name,types)in signatures{
        if name.is_empty()||types.as_array().is_none_or(|rows|rows.iter().any(|kind|kind.as_str().is_none_or(str::is_empty))){return Err("E_TYPE: retained semantic signature declaration".into());}
    }
    for key in ["facts","joins"]{
        if request["limits"].get(key).is_some_and(|v|v.as_u64().is_none()){
            return Err("E_TYPE: semantic resource limits must be explicit unsigned quantities".into());
        }
    }
    let maximum_facts=request["limits"]["facts"].as_u64().unwrap_or(b.limits.memory_bytes/1024);
    let maximum_joins=request["limits"]["joins"].as_u64().unwrap_or(b.limits.work.saturating_sub(b.work));
    if maximum_facts==0||maximum_joins==0{return Err("E_RESOURCE_EXHAUSTED: semantic reasoning grant has no available frontier".into());}
    let mut facts=Vec::<Fact>::new();let mut known=BTreeMap::<(String,u8),usize>::new();let mut index=BTreeMap::<RelationKey,Vec<usize>>::new();let mut record_ids=BTreeSet::new();
    for row in rows(&next,"facts")?{
        b.branch()?;source_record(row,b)?;check_atom(&row["atom"],signatures,None,b)?;
        if !record_ids.insert(text(row,"id")?){return Err("E_CONFLICT: repeated retained semantic record identity".into());}
        account(row,&mut held,b)?;
        let tier=match row["origin"].as_str(){Some("hypothesis")=>2,Some("source-assertion")=>1,_=>0};let key=atom_key(&row["atom"])?;
        let proof=json!({"kind":"source","record":row["id"],"sources":row["sources"],"origin":row["origin"]});
        if let Some(&i)=known.get(&(key.clone(),tier)){
            // One logical fact can have several independent source records.
            // Retain every exact witness, not several copies of the fact.
            account(&proof,&mut held,b)?;
            facts[i].additional_source_proofs.push(proof);
        }else{
            if facts.len()as u64>=maximum_facts{return Err("E_RESOURCE_EXHAUSTED: semantic base evidence exceeds granted fact capacity".into());}
            let i=facts.len();
            let fact=Fact{atom:row["atom"].clone(),key:key.clone(),tier,proof,additional_source_proofs:vec![]};
            index_fact(&mut index,&fact,i,&mut held,b)?;
            known.insert((key,tier),i);facts.push(fact);
        }
    }
    for rule in rows(&next,"rules")?{
        b.branch()?;source_record(rule,b)?;
        if !record_ids.insert(text(rule,"id")?){return Err("E_CONFLICT: semantic premise and rule identities must be unique".into());}
        let variables=rule["variables"].as_object().ok_or("E_TYPE: explicitly typed semantic rule variables")?;
        let premises=rows(rule,"premises")?;
        if premises.is_empty(){return Err("E_TYPE: semantic rules require explicit evidence premises".into());}
        let mut bound=BTreeSet::new();
        for premise in premises{bound.extend(check_atom(premise,signatures,Some(variables),b)?);}
        let used=check_atom(&rule["conclusion"],signatures,Some(variables),b)?;
        if !used.is_subset(&bound)||variables.keys().any(|name|!bound.contains(name)){
            return Err("E_TYPE: range-restricted semantic rules cannot invent unobserved identities".into());
        }
    }
    let mut joins=0u64;let mut complete=true;let mut rounds=0u64;
    'closure:loop{
        b.check()?;let mut additions=Vec::<Fact>::new();let mut added=BTreeSet::new();
        for rule in rows(&next,"rules")?{
            let mut frontier=vec![(Substitution::new(),Vec::<(String,u8)>::new(),match rule["origin"].as_str(){Some("hypothesis")=>2u8,Some("source-assertion")=>1u8,_=>0u8})];
            let mut frontier_retained=256u64;
            for premise in rows(rule,"premises")?{
                let mut following=Vec::new();let mut frontier_bytes=0;
                let relation=relation_key(premise);
                for(bindings,proof,tier)in &frontier{
                    for &id in index.get(&relation).into_iter().flatten(){
                        let fact=&facts[id];
                        if joins>=maximum_joins{complete=false;break 'closure;}
                        joins+=1;b.charge(1,0)?;
                        if let Some(bound)=match_atom(premise,&fact.atom,bindings){
                            let mut support=proof.clone();support.push((fact.key.clone(),fact.tier));
                            let row=json!({"bindings":bound,"proof":support});account(&row,&mut frontier_bytes,b)?;
                            if held.checked_add(frontier_retained).and_then(|n|n.checked_add(frontier_bytes)).is_none_or(|n|n>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: concurrent semantic join frontiers".into());}
                            following.push((bound,support,(*tier).max(fact.tier)));
                        }
                    }
                }
                frontier=following;frontier_retained=frontier_bytes;if frontier.is_empty(){break;}
            }
            for(bindings,support,tier)in frontier{
                let atom=substitute(&rule["conclusion"],&bindings)?;let key=atom_key(&atom)?;
                if known.contains_key(&(key.clone(),tier))||!added.insert((key.clone(),tier)){continue;}
                if (facts.len()+additions.len())as u64>=maximum_facts{complete=false;break 'closure;}
                let proof=json!({"kind":"rule","rule":rule["id"],"premises":support.iter().map(|(key,_)|key).collect::<Vec<_>>(),
                    "premiseTiers":support.iter().map(|(_,tier)|*tier).collect::<Vec<_>>(),"bindings":bindings,"sources":rule["sources"]});
                account(&json!({"atom":atom,"proof":proof}),&mut held,b)?;
                additions.push(Fact{atom,key,tier,proof,additional_source_proofs:vec![]});
            }
        }
        if additions.is_empty(){break;}
        for fact in additions{let i=facts.len();index_fact(&mut index,&fact,i,&mut held,b)?;known.insert((fact.key.clone(),fact.tier),i);facts.push(fact);}rounds+=1;
    }
    let mut answers=Vec::new();
    if let Some(queries)=request["queries"].as_array(){for query in queries{
        b.branch()?;check_atom(query,signatures,None,b)?;
        account(query,&mut held,b)?;b.charge(facts.len()as u64*6+1,0)?;
        answers.push(json!({"atom":query,"established":truth(query,&facts,0),"attributed":truth(query,&facts,1),"hypothetical":truth(query,&facts,2),"closureComplete":complete}));
    }}else if !request["queries"].is_null(){return Err("E_TYPE: semantic query atoms".into());}
    let mut quantified=Vec::new();
    if let Some(queries)=request["quantified"].as_array(){for query in queries{
        b.branch()?;let mode=text(query,"mode")?;
        if !matches!(mode,"all"|"any"){return Err("E_TYPE: explicit finite semantic quantifier".into());}
        let variables=query["variables"].as_object().ok_or("E_TYPE: quantified semantic variables")?;
        let used=check_atom(&query["template"],signatures,Some(variables),b)?;
        if variables.keys().any(|name|!used.contains(name)){return Err("E_TYPE: unused quantified variable".into());}
        let domain=rows(query,"domain")?;let domain_complete=query["domainComplete"].as_bool().ok_or("E_TYPE: explicit quantifier domain completeness")?;
        let tier=match query["evidenceTier"].as_str().unwrap_or("established"){"established"=>0,"attributed"=>1,"hypothesis"=>2,_=>return Err("E_TYPE: quantified evidence tier".into())};
        let(mut positive,mut negative)=if mode=="all"{(true,false)}else{(false,true)};
        let mut instances=Vec::new();let mut unique=BTreeSet::new();
        for binding in domain{
            let binding= binding.as_object().ok_or("E_TYPE: exact quantified domain binding")?;
            if binding.len()!=variables.len()||binding.keys().any(|name|!variables.contains_key(name)){
                return Err("E_TYPE: quantified domain does not bind exactly the declared variables".into());
            }
            let bound=binding.iter().map(|(key,value)|(key.clone(),value.clone())).collect::<Substitution>();
            let atom=substitute(&query["template"],&bound)?;check_atom(&atom,signatures,None,b)?;
            let key=atom_key(&atom)?;if !unique.insert(key){return Err("E_CONFLICT: duplicate finite quantifier instance".into());}
            b.charge(facts.len()as u64*2+1,0)?;let actual=truth(&atom,&facts,tier);
            let supports=matches!(actual["value"].as_str(),Some("supported"|"inconsistent"));
            let refutes=matches!(actual["value"].as_str(),Some("refuted"|"inconsistent"));
            if mode=="all"{positive&=supports;negative|=refutes;}else{positive|=supports;negative&=refutes;}
            let witness=json!({"atom":atom,"truth":actual});account(&witness,&mut held,b)?;instances.push(witness);
        }
        if !domain_complete{if mode=="all"{positive=false;}else{negative=false;}}
        quantified.push(json!({"mode":mode,"domainComplete":domain_complete,"closureComplete":complete,"instances":instances,
            "evidenceTier":tier,"vacuous":domain.is_empty(),"value":match(positive,negative){(true,false)=>"supported",(false,true)=>"refuted",(true,true)=>"inconsistent",_=>"unknown"}}));
    }}else if !request["quantified"].is_null(){return Err("E_TYPE: semantic quantified queries".into());}
    let mut contradictions=Vec::new();
    for fact in facts.iter().filter(|f|f.atom["negative"]==false){
        b.charge(1,0)?;
        if known.contains_key(&(atom_key(&opposite(&fact.atom))?,fact.tier)){
            b.charge(facts.len()as u64*2+1,0)?;
            contradictions.push(json!({"atom":fact.atom,"evidenceTier":fact.tier,"truth":truth(&fact.atom,&facts,fact.tier)}));
        }
    }
    let derivations=facts.iter().map(|fact|{
        let mut row=json!({"atom":fact.atom,"key":fact.key,"evidenceTier":fact.tier,"proof":fact.proof});
        if !fact.additional_source_proofs.is_empty(){row["additionalSourceProofs"]=json!(fact.additional_source_proofs);}
        row
    }).collect::<Vec<_>>();
    let revision=operative::digest("semantic-memory-revision/1",&next)?;next["revision"]=json!(revision);
    let result=json!({"schema":"asterion.semantic-reasoning/1","memory":next,"answers":answers,"quantified":quantified,"conclusions":derivations,
        "contradictions":contradictions,"retractedSources":invalidated,"dependentConclusionsRecomputed":true,
        "complete":complete,"rounds":rounds,"joins":joins,"canonicalWrite":false,"independentAcceptance":false,
        "evidenceTiers":{"0":"observed-or-attributed-authoritative-source","1":"source-assertion-dependent","2":"hypothesis-dependent"},
        "trust":"attributed evidence; authentication and canonical authority remain with the signed caller"});
    crate::native_program::value_bytes(&result,b.limits.memory_bytes/2,0)?;Ok(result)
}

/// Compare separately supplied output observations with a relational
/// specification. This pure comparison cannot authenticate an observer.
/// Independent authority must bind the actual export, observer invocation
/// and this report through the existing signed qualification machinery.
pub(crate) fn observe(memory:&Value,request:&Value,b:&mut Budget<'_>)->Result<Value>{
    let producer=text(request,"producerRevision")?;let observer=text(request,"observerRevision")?;
    let output=text(request,"outputDigest")?;
    if producer==observer||output.len()!=64||!output.bytes().all(|c|c.is_ascii_hexdigit()){
        return Err("E_EVIDENCE: independent semantic observer and exact materialized output digest required".into());
    }
    let claims=rows(request,"observations")?;let intended=rows(request,"requirements")?;
    let mut additions=Vec::new();
    for(index,atom)in claims.iter().enumerate(){
        additions.push(json!({"id":format!("{observer}:{output}:{index}"),"origin":"observed","sources":[output,observer],"atom":atom}));
    }
    let evidence=reason(&Value::Null,&json!({"signatures":memory["signatures"],"addFacts":additions,"queries":intended,"limits":request["limits"]}),b)?;
    let compatibility=reason(memory,&json!({"queries":claims,"limits":request["limits"]}),b)?;
    let supported=evidence["answers"].as_array().ok_or("E_INTEGRITY: semantic observation answers")?.iter()
        .filter(|row|row["established"]["value"]=="supported").count();
    Ok(json!({"schema":"asterion.semantic-output-observation/1","outputDigest":output,"producerRevision":producer,
        "observerRevision":observer,"observedRequirements":evidence["answers"],"memoryCompatibility":compatibility["answers"],
        "requirementsSupported":supported,"requirementsTotal":intended.len(),
        "allObserved":supported==intended.len()&&!intended.is_empty(),"independenceAuthenticated":false,
        "requiresIndependentInvocationReceipt":true,"independentAcceptance":false,"canonicalWrite":false}))
}

/// Compose exact revision-bound memories without guessing entity alignment.
/// Same predicate identities require the same argument types; contrary
/// assertions remain present and are exposed by paraconsistent closure.
pub(crate) fn compose(sources:&Value,request:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut held=0;account(sources,&mut held,b)?;
    let sources=sources.as_array().ok_or("E_TYPE: pinned semantic source memories")?;
    if !request.is_object()||["addFacts","addRules","removeFacts","removeRules","signatures","baseRevision"].iter().any(|key|request.get(*key).is_some()){
        return Err("E_SCOPE: semantic composition cannot silently mutate a contributing source".into());
    }
    // A retained working context has a content revision, not an invented
    // signed-file identity. Preserve its records and ordinary parent chain.
    // Reopening the same source adds no duplicate premises or revision churn.
    let context=request.get("context").unwrap_or(&Value::Null);account(context,&mut held,b)?;
    if !context.is_null()&&(context["schema"]!=SCHEMA||context["revision"]!=operative::digest("semantic-memory-revision/1",&snapshot_payload(context))?){
        return Err("E_INTEGRITY: retained semantic composition context changed".into());
    }
    let mut signatures=if context.is_null(){Map::new()}else{context["signatures"].as_object().ok_or("E_TYPE: retained semantic context signatures")?.clone()};
    let mut existing=BTreeMap::new();
    if !context.is_null(){for key in ["facts","rules"]{for row in rows(context,key)?{
        if existing.insert(text(row,"id")?,row).is_some(){return Err("E_CONFLICT: repeated retained semantic context identity".into());}
    }}}
    let retracted=context["retractions"].as_array().into_iter().flatten().map(|id|
        id.as_str().ok_or("E_TYPE: retained semantic retraction identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    let mut facts=Vec::new();let mut rules=Vec::new();let mut pins=Vec::new();let mut withheld=Vec::new();
    let mut seen=BTreeSet::new();
    for source in sources{
        b.branch()?;let pin=&source["pin"];let namespace=text(pin,"namespace")?;let revision=text(pin,"revision")?;
        let locator=operative::digest("semantic-source-locator/1",&json!({"object":pin["object"],"pointer":pin["pointer"]}))?;
        if revision.len()!=64||!revision.bytes().all(|c|c.is_ascii_hexdigit())||!seen.insert((namespace,revision,locator.clone())){
            return Err("E_EVIDENCE: exact unique semantic source revision required".into());
        }
        let memory=&source["memory"];
        if memory["schema"]!=SCHEMA||memory["revision"]!=operative::digest("semantic-memory-revision/1",&snapshot_payload(memory))?{
            return Err("E_INTEGRITY: composed semantic source memory changed".into());
        }
        for(name,types)in memory["signatures"].as_object().ok_or("E_TYPE: composed semantic signatures")?{
            if signatures.get(name).is_some_and(|prior|prior!=types){return Err("E_INCOMPATIBLE: cross-file semantic predicate roles conflict".into());}
            signatures.insert(name.clone(),types.clone());
        }
        for(key,destination)in [("facts",&mut facts),("rules",&mut rules)]{
            for record in rows(memory,key)?{
                source_record(record,b)?;let mut record=record.clone();
                let prefix=if pin.get("object").is_some()||pin.get("pointer").is_some(){format!("{namespace}@{revision}/{locator}")}else{format!("{namespace}@{revision}")};
                record["id"]=json!(format!("{prefix}:{}",text(&record,"id")?));
                if retracted.contains(text(&record,"id")?){withheld.push(record["id"].clone());continue;}
                record["sources"].as_array_mut().ok_or("E_TYPE: composed source provenance")?.push(json!({"pin":pin,"memoryRevision":memory["revision"]}).to_string().into());
                if let Some(prior)=existing.get(text(&record,"id")?){
                    if **prior!=record{return Err("E_INTEGRITY: retained source identity changed its exact attributed semantic record".into());}
                    continue;
                }
                account(&record,&mut held,b)?;destination.push(record);
            }
        }
        pins.push(json!({"pin":pin,"memoryRevision":memory["revision"]}));
    }
    let mut operation=request.clone();
    operation.as_object_mut().unwrap().remove("context");
    let signatures=Value::Object(signatures);
    if context.is_null()||!facts.is_empty()||!rules.is_empty()||context["signatures"]!=signatures{
        operation["signatures"]=signatures;operation["addFacts"]=json!(facts);operation["addRules"]=json!(rules);
        if !context.is_null(){operation["baseRevision"]=context["revision"].clone();}
    }
    let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: composed memories and reasoning frontier")?;
    let mut result=b.with_memory_cap(available,|b|reason(context,&operation,b))?;result["sourcePins"]=json!(pins);
    result["contextRevision"]=context["revision"].clone();result["withheldRetractedSourceRecords"]=json!(withheld);Ok(result)
}

/// Source-authored typed observations in retained original text can seed
/// operational Knowledge. Their exact original bytes remain the evidence;
/// the annotation is attributed source content, never independent truth.
pub(crate) fn from_written_loaded(b:&mut Budget<'_>,load:&mut impl crate::knowledge_relations::WrittenReader)->Result<Value>{
    let count=load.count();
    let mut signatures=Map::new();let mut facts=Vec::new();let mut rules=Vec::new();let mut held=0;
    for i in 0..count{
        load.scan(i,b,&mut |root,offset,line,boundary,b|{
            b.charge(line.len()as u64+1,0)?;
            if boundary.kind!=crate::knowledge_relations::WrittenKind::TypedDirective{return Ok(())}
            if !boundary.line_end{return Err("E_INVARIANT: incomplete semantic declaration".into())}
            if let Some(serialized)=line.trim().strip_prefix("@semantic "){
                let declaration:Value=serde_json::from_str(serialized)?;
                for(name,types)in declaration["signatures"].as_object().ok_or("E_TYPE: authored semantic signatures")?{
                    if signatures.get(name).is_some_and(|prior|prior!=types){return Err("E_INCOMPATIBLE: written semantic predicate roles conflict".into());}
                    signatures.insert(name.clone(),types.clone());
                }
                for(key,destination)in [("facts",&mut facts),("rules",&mut rules)]{
                    if let Some(items)=declaration[key].as_array(){for(index,row)in items.iter().enumerate(){
                        if !row.is_object(){return Err("E_TYPE: written semantic declaration record".into());}
                        let mut record=row.clone();record["id"]=json!(format!("{root}:{}:{key}:{index}",boundary.line_start));
                        record["origin"]=json!(if record["origin"]=="hypothesis"{"hypothesis"}else{"source-assertion"});
                        record["sources"]=json!([root,format!("{root}:utf8-bytes:{}:{}",boundary.line_start,offset.checked_add(line.len()as u64).ok_or("E_LIMIT: written semantic span")?)]);
                        account(&record,&mut held,b)?;destination.push(record);
                    }}else if !declaration[key].is_null(){return Err("E_TYPE: written semantic facts or rules".into());}
                }
            }
            Ok(())
        })?;
    }
    if signatures.is_empty()&&facts.is_empty()&&rules.is_empty(){return Ok(Value::Null);}
    reason(&Value::Null,&json!({"signatures":signatures,"addFacts":facts,"addRules":rules}),b)
}

#[cfg(test)]
mod indexed_provenance_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn entity(name:&str)->Value{json!({"type":"person","entity":name})}
    fn atom(predicate:&str,scope:&str,a:Value,z:Value)->Value{json!({"predicate":predicate,"scope":scope,"negative":false,"arguments":[a,z]})}
    fn source(id:&str,origin:&str,atom:Value)->Value{json!({"id":id,"origin":origin,"sources":[format!("passage:{id}")],"atom":atom})}
    #[test]
    fn exact_scoped_relation_index_retains_independent_proofs_and_dependency_tiers()->Result<()>{
        let cancel=AtomicBool::new(false);
        let alias=atom("alias","scene-one",entity("Neri"),entity("N-17"));
        let relationship=atom("knows","scene-one",entity("N-17"),entity("Ivo"));
        let wanted=atom("knows","scene-one",entity("Neri"),entity("Ivo"));
        let independent=atom("knows","scene-two",entity("Neri"),entity("Ivo"));
        let mut opposing=wanted.clone();opposing["negative"]=json!(true);
        let mut records=vec![source("alias-attestation-a","observed",alias.clone()),
            source("alias-attestation-b","observed",alias.clone()),source("alias-hypothesis","hypothesis",alias.clone()),
            source("relation","observed",relationship),source("same-label-other-scope","observed",independent.clone()),
            source("mistaken-attribution","source-assertion",opposing)];
        // Real unrelated scoped propositions cannot exhaust the join grant.
        for i in 0..400{records.push(source(&format!("other-{i}"),"observed",
            atom("knows","unrelated",entity(&format!("person-{i}")),entity("Ivo"))));}
        let a=json!({"var":"a"});let x=json!({"var":"x"});let z=json!({"var":"z"});
        let rule=json!({"id":"scoped-alias-rule","origin":"observed","sources":["authored:scope-rule"],
            "variables":{"a":"person","x":"person","z":"person"},
            "premises":[atom("alias","scene-one",a.clone(),x.clone()),atom("knows","scene-one",x,z.clone())],
            "conclusion":atom("knows","scene-one",a,z)});
        let request=json!({"signatures":{"alias":["person","person"],"knows":["person","person"]},
            "addFacts":records,"addRules":[rule],"queries":[wanted,independent],"limits":{"joins":64}});
        // Admit the actual 400 unrelated retained records across the three
        // distinct revision computations; do not make a one-million-unit
        // interactive query default masquerade as an adequate fixture grant.
        // The small explicit 64-join frontier stays unchanged.
        let extent=crate::native_program::value_bytes(&request,256<<20,0)?;
        let grant=extent.checked_mul(32).ok_or("E_LIMIT: semantic fixture work extent")?;
        let mut b=Budget::new(operative::Limits{work:grant,..Default::default()},&cancel);
        let initial=reason(&Value::Null,&request,&mut b)?;
        assert_eq!(initial["complete"],true);
        assert_eq!(initial["answers"][0]["established"]["value"],"supported");
        assert_eq!(initial["answers"][0]["attributed"]["value"],"refuted");
        let facts=initial["conclusions"].as_array().unwrap();
        let base=facts.iter().find(|f|f["atom"]==alias&&f["evidenceTier"]==0).unwrap();
        assert_eq!(base["proof"]["record"],"alias-attestation-a");
        assert_eq!(base["additionalSourceProofs"][0]["record"],"alias-attestation-b");
        let inferred=facts.iter().find(|f|f["atom"]==wanted&&f["evidenceTier"]==2).unwrap();
        assert_eq!(inferred["proof"]["premiseTiers"],json!([2,0]));
        let first=reason(&initial["memory"],&json!({"baseRevision":initial["memory"]["revision"],
            "removeFacts":["alias-attestation-a"],"queries":[wanted,independent],"limits":{"joins":64}}),&mut b)?;
        assert_eq!(first["answers"],initial["answers"]);
        let next=reason(&first["memory"],&json!({"baseRevision":first["memory"]["revision"],
            "removeFacts":["alias-attestation-b"],"queries":[wanted,independent],"limits":{"joins":64}}),&mut b)?;
        assert_eq!(next["answers"][0]["established"]["value"],"unknown");
        assert_eq!(next["answers"][0]["hypothetical"]["value"],"supported");
        assert_eq!(next["answers"][1],initial["answers"][1]);
        Ok(())
    }
}
