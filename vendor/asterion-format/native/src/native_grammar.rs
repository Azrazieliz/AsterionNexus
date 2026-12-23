//! Finite weighted synchronous tree transduction with feature unification
//! and discontinuous yields. Rules, lexical paradigms and semantic trees are
//! supplied by the owning file. No built-in language or stock output.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

type Features=BTreeMap<String,String>;
struct Node<'a>{id:&'a str,category:&'a str,features:Features,children:BTreeMap<&'a str,usize>,lexeme:Option<&'a str>}
struct Rule<'a>{id:&'a str,category:&'a str,value:&'a Value,cost:u64}
#[derive(Clone)]
struct State{features:Features,segments:Vec<String>,cost:u64,rule:String,form:Option<String>,children:Vec<(usize,usize)>}
type StateKey=(Features,Vec<usize>);
fn string(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_TYPE: grammar identity".into())}
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: grammar sequence".into())}
fn object(v:&Value)->Result<&serde_json::Map<String,Value>>{v.as_object().ok_or_else(||"E_TYPE: grammar record".into())}
fn integer(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_TYPE: exact nonnegative grammar cost or extent".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(integer(v)?)?)}
fn features(v:&Value,domains:&Value)->Result<Features>{
    let mut result=Features::new();
    for(k,x)in object(v)?{
        let domain=domains.get(k).ok_or("E_SCOPE: undeclared grammatical feature")?;
        if x.is_null(){continue;}
        let s=string(x)?;
        if !array(domain)?.iter().any(|a|a.as_str()==Some(s)){return Err("E_SCOPE: value outside owned grammatical feature domain".into());}
        result.insert(k.clone(),s.into());
    }
    Ok(result)
}
fn unify(pattern:&Value,actual:&Features,variables:&mut Features,budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
    for(k,v)in object(pattern)?{
        budget.charge(1,cancel)?;
        let Some(a)=actual.get(k)else{return Ok(false)};
        let p=string(v)?;
        if let Some(name)=p.strip_prefix('$'){
            if name.is_empty(){return Err("E_TYPE: empty unification variable".into());}
            if let Some(bound)=variables.get(name){if bound!=a{return Ok(false);}}
            else{variables.insert(name.into(),a.clone());}
        }else if p!=a{return Ok(false);}
    }Ok(true)
}
fn resolve(pattern:&Value,variables:&Features,domains:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Option<Features>>{
    let mut result=Features::new();
    for(k,v)in object(pattern)?{
        budget.charge(1,cancel)?;
        let s=string(v)?;
        let value=if let Some(var)=s.strip_prefix('$'){let Some(bound)=variables.get(var)else{return Ok(None)};bound.as_str()}else{s};
        let domain=domains.get(k).ok_or("E_SCOPE: undeclared output feature")?;
        if !array(domain)?.iter().any(|x|x.as_str()==Some(value)){return Ok(None);}
        result.insert(k.clone(),value.to_owned());
    }Ok(Some(result))
}
fn state_bytes(s:&State)->Result<u64>{
    let mut n=1024u64;
    for(k,v)in &s.features{n=n.checked_add((k.len()+v.len())as u64*4+384).ok_or("E_LIMIT: grammar chart features")?;}
    for segment in &s.segments{n=n.checked_add(segment.len()as u64+128).ok_or("E_LIMIT: grammar chart segment")?;}
    n.checked_add(s.rule.len()as u64+s.form.as_ref().map_or(0,|v|v.len()as u64))
        .and_then(|n|n.checked_add((s.children.len()as u64).checked_mul(64)?)).ok_or_else(||"E_LIMIT: grammar chart state".into())
}
fn key(s:&State)->StateKey{(s.features.clone(),s.segments.iter().map(String::len).collect())}
fn better(a:&State,b:&State)->bool{
    a.cost<b.cost||a.cost==b.cost&&(&a.segments,&a.rule,&a.form,&a.children)<(&b.segments,&b.rule,&b.form,&b.children)
}
fn append(target:&mut String,text:&str,bytes:&mut usize,maximum:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
    let Some(next)=bytes.checked_add(text.len()).filter(|n|*n<=maximum)else{return Ok(false)};
    budget.charge((text.len()as u64).saturating_add(1),cancel)?;
    target.push_str(text);*bytes=next;Ok(true)
}
fn instantiate(rule:&Rule<'_>,node:&Node<'_>,choice:&[(usize,usize)],charts:&[Vec<State>],nodes:&[Node<'_>],
    forms:&[Value],domains:&Value,maximum_text:usize,maximum_segments:usize,frontier:&mut BTreeMap<StateKey,State>,
    budget:&mut Budget,cancel:&AtomicBool,maximum_states:usize,combinations:&mut u64,maximum_combinations:u64)->Result<()>{
    let mut base=Features::new();
    if !unify(&rule.value["requires"],&node.features,&mut base,budget,cancel)?{return Ok(());}
    let mut child_states=BTreeMap::new();let mut total=rule.cost;
    let specifications=array(&rule.value["children"])?;
    if specifications.len()!=node.children.len()||choice.len()!=node.children.len(){return Ok(());}
    for requirement in specifications{
        budget.charge(1,cancel)?;
        let role=string(&requirement["role"])?;
        let Some(&child)=node.children.get(role)else{return Ok(())};
        if nodes[child].category!=string(&requirement["category"])?{return Ok(());}
        let Some(&(_,state_index))=choice.iter().find(|(i,_)|*i==child)else{return Ok(())};
        let state=&charts[child][state_index];
        if !unify(&requirement["features"],&state.features,&mut base,budget,cancel)?{return Ok(());}
        total=total.checked_add(state.cost).ok_or("E_LIMIT: exact grammar derivation cost")?;
        if child_states.insert(role,state).is_some(){return Err("E_SCOPE: duplicate synchronous rule role".into());}
    }
    let lexical_count=if node.lexeme.is_some(){forms.len()}else{1};
    for fi in 0..lexical_count{
        budget.charge(1,cancel)?;
        *combinations=combinations.checked_add(1).filter(|n|*n<=maximum_combinations).ok_or("E_BUDGET: complete synchronous grammar combination frontier")?;
        let mut variables=base.clone();let mut cost=total;
        let (form_id,lexical)=if node.lexeme.is_some(){
            let form=&forms[fi];let actual=features(&form["features"],domains)?;
            if !unify(&rule.value["lexicalFeatures"],&actual,&mut variables,budget,cancel)?{continue;}
            cost=cost.checked_add(integer(&form["cost"])?).ok_or("E_LIMIT: exact lexical derivation cost")?;
            (Some(string(&form["id"])?),Some(form["text"].as_str().ok_or("E_TYPE: lexical surface")?))
        }else{
            if !object(&rule.value["lexicalFeatures"])?.is_empty(){continue;}
            (None,None)
        };
        let Some(exported)=resolve(&rule.value["exports"],&variables,domains,budget,cancel)?else{continue};
        let ys=array(&rule.value["segments"])?;
        if ys.is_empty()||ys.len()>maximum_segments{return Err("E_SCOPE: synchronous rule yield arity".into());}
        let mut segments=Vec::new();let mut used=BTreeSet::new();let mut used_lexeme=false;let mut extent=0usize;let mut admissible=true;
        for segment in ys{
            let mut text=String::new();
            for atom in array(segment)?{
                budget.charge(1,cancel)?;
                let a=object(atom)?;
                let piece=if let Some(v)=a.get("text"){
                    if a.len()!=1{return Err("E_TYPE: literal yield atom".into());}v.as_str().ok_or("E_TYPE: literal grammar yield")?
                }else if let Some(v)=a.get("child"){
                    if a.len()!=2||!a.contains_key("segment"){return Err("E_TYPE: synchronous child yield atom".into());}
                    let role=string(v)?;let index=count(&atom["segment"])?;
                    let Some(state)=child_states.get(role)else{admissible=false;break};
                    let Some(value)=state.segments.get(index)else{admissible=false;break};
                    if !used.insert((role,index)){admissible=false;break;}
                    value.as_str()
                }else if a.len()==1&&atom["lexical"]==true{
                    if used_lexeme||lexical.is_none(){admissible=false;break;}
                    used_lexeme=true;lexical.unwrap()
                }else{return Err("E_TYPE: unsupported synchronous yield atom".into())};
                if !append(&mut text,piece,&mut extent,maximum_text,budget,cancel)?{admissible=false;break;}
            }
            if !admissible{break;}segments.push(text);
        }
        let expected=child_states.values().map(|state|state.segments.len()).sum::<usize>();
        if !admissible||expected!=used.len()||used_lexeme!=lexical.is_some(){continue;}
        let candidate=State{features:exported,segments,cost,rule:rule.id.into(),form:form_id.map(str::to_owned),children:choice.to_vec()};
        let k=key(&candidate);
        if frontier.get(&k).is_some_and(|previous|!better(&candidate,previous)){continue;}
        if !frontier.contains_key(&k)&&frontier.len()>=maximum_states{return Err("E_BUDGET: complete feature/length chart frontier".into());}
        budget.reserve(state_bytes(&candidate)?)?;
        if let Some(previous)=frontier.insert(k,candidate){budget.release(state_bytes(&previous)?);}
    }Ok(())
}

pub fn realize(grammar:&Value,tree:&Value,events:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    if grammar["schema"]!="asterion.synchronous-grammar/1"{return Err("E_TYPE: owned synchronous grammar schema".into());}
    let limits=&grammar["limits"];let max_nodes=count(&limits["maximumNodes"])?;let max_states=count(&limits["maximumStatesPerNode"])?;
    let max_combinations=integer(&limits["maximumCombinations"])?;let max_segments=count(&limits["maximumSegments"])?;
    let max_text=count(&limits["maximumTextBytes"])?;
    if max_nodes==0||max_states==0||max_combinations==0||max_segments==0||max_text==0{return Err("E_RANGE: positive bounded grammar profile".into());}
    let domains=&grammar["featureDomains"];object(domains)?;
    let categories:BTreeSet<_>=array(&grammar["categories"])?.iter().map(string).collect::<Result<_>>()?;
    let rows=array(&tree["nodes"])?;
    if rows.is_empty()||rows.len()>max_nodes{return Err("E_BUDGET: complete semantic tree node extent".into());}
    // Reserve all structural maps and maximum transient string assembly before
    // building any chart. Each retained state is separately charged.
    let structural=crate::native_program::value_bytes(grammar,budget.max_bytes,0)?
        .checked_add(crate::native_program::value_bytes(tree,budget.max_bytes,0)?)
        .and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add((max_text as u64).checked_mul(4)?))
        .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: grammar workspace")?;
    budget.reserve(structural)?;
    let mut nodes=Vec::<Node<'_>>::new();let mut ids=BTreeMap::new();let mut parents=vec![0usize;rows.len()];let mut actual_events=BTreeSet::new();
    for row in rows{
        budget.charge(1,cancel)?;let id=string(&row["id"])?;let category=string(&row["category"])?;
        if !categories.contains(category)||ids.insert(id,nodes.len()).is_some(){return Err("E_SCOPE: unique semantic tree identity/category".into());}
        let mut children=BTreeMap::new();
        for edge in array(&row["children"])?{
            budget.charge(1,cancel)?;
            let child=*ids.get(string(&edge["id"])?).ok_or("E_SCOPE: child must precede parent in semantic tree")?;
            if child>=nodes.len()||parents[child]!=0||children.insert(string(&edge["role"])?,child).is_some(){return Err("E_SCOPE: rooted semantic tree, no shared or repeated child".into());}
            parents[child]=1;
        }
        if !row["event"].is_null()&&!actual_events.insert(string(&row["event"])?){return Err("E_SCOPE: duplicate semantic event anchor".into());}
        let lexeme=if row["lexeme"].is_null(){None}else{Some(string(&row["lexeme"])?)};
        nodes.push(Node{id,category,features:features(&row["features"],domains)?,children,lexeme});
    }
    let root=nodes.len()-1;
    if nodes[root].id!=string(&tree["root"])?||parents[root]!=0||parents[..root].iter().any(|x|*x!=1){return Err("E_SCOPE: complete connected semantic tree".into());}
    let expected_events:BTreeSet<_>=array(events)?.iter().map(string).collect::<Result<_>>()?;
    if expected_events.len()!=array(events)?.len()||actual_events!=expected_events{return Err("E_SCOPE: semantic tree must retain every actual planned event anchor".into());}
    let mut lexicon=BTreeMap::new();
    for item in array(&grammar["lexemes"])?{
        budget.charge(1,cancel)?;let mut forms=array(&item["forms"])?.clone();
        // A newly admitted lexical identity can use an existing productive
        // paradigm directly. No language-model or receiver parameter is fitted.
        if grammar["morphology"]["schema"]=="asterion.morphology/1"&&!item["lemma"].is_null(){
            let mut requested=BTreeSet::new();
            for rule in array(&grammar["morphology"]["rules"])?{
                budget.charge(1,cancel)?;
                if rule["category"]!=item["category"]||rule["language"]!=item["language"]{continue;}
                let key=crate::operative::digest("morphological-features",&rule["features"])?;
                if !requested.insert(key){continue;}
                let request=json!({"lemma":item["lemma"],"category":item["category"],"language":item["language"],"features":rule["features"]});
                let realization=super::linguistic_acquisition::apply_morphology(&grammar["morphology"],&request,budget,cancel)?;
                // Ambiguous productive evidence never silently replaces an
                // attested form. Alternatives remain available to an explicit
                // owned linguistic decision rather than arbitrary ordering.
                if realization["state"]!="realized"{continue;}
                let text=&realization["alternatives"][0]["text"];
                if forms.iter().any(|form|form["features"]==rule["features"]){continue;}
                let form=json!({"id":crate::operative::digest("productive-lexical-form",&json!({"lexeme":item["id"],"request":request,"text":text,"revision":grammar["morphology"]["revision"]}))?,
                    "features":rule["features"],"text":text,"cost":0,"morphologyRevision":grammar["morphology"]["revision"]});
                budget.reserve(crate::native_program::value_bytes(&form,budget.max_bytes,0)?)?;forms.push(form);
            }
        }
        if forms.is_empty()||lexicon.insert(string(&item["id"])?,forms).is_some(){return Err("E_SCOPE: unique acquired lexical paradigms".into());}
    }
    let mut rules=Vec::new();let mut rule_ids=BTreeSet::new();
    for value in array(&grammar["rules"])?{
        budget.charge(1,cancel)?;let id=string(&value["id"])?;let category=string(&value["category"])?;
        if !rule_ids.insert(id)||!categories.contains(category){return Err("E_SCOPE: unique acquired synchronous rule".into());}
        rules.push(Rule{id,category,value,cost:integer(&value["cost"])?});
    }
    rules.sort_by_key(|r|r.id);
    let mut charts=Vec::<Vec<State>>::new();let mut combinations=0u64;let mut chart_size=0u64;
    for node in &nodes{
        let child_order:Vec<_>=node.children.values().copied().collect();
        let dimensions:Vec<_>=child_order.iter().map(|i|charts[*i].len()).collect();
        let forms=node.lexeme.map(|id|lexicon.get(id).ok_or("E_SCOPE: unknown acquired lexical paradigm")).transpose()?.map_or(&[][..],|v|v.as_slice());
        let mut frontier=BTreeMap::new();
        for rule in rules.iter().filter(|r|r.category==node.category){
            budget.charge(1,cancel)?;
            let mut cursor=vec![0usize;dimensions.len()];
            loop{
                combinations=combinations.checked_add(1).filter(|n|*n<=max_combinations).ok_or("E_BUDGET: complete synchronous grammar combination frontier")?;
                budget.charge(1,cancel)?;
                let choice:Vec<_>=child_order.iter().copied().zip(cursor.iter().copied()).collect();
                instantiate(rule,node,&choice,&charts,&nodes,forms,domains,max_text,max_segments,&mut frontier,budget,cancel,max_states,&mut combinations,max_combinations)?;
                let mut carry=true;for i in (0..cursor.len()).rev(){cursor[i]+=1;if cursor[i]<dimensions[i]{carry=false;break;}cursor[i]=0;}
                if carry{break;}
            }
        }
        if frontier.is_empty(){return Ok(json!({"state":"unresolved","reason":"no-acquired-grammar-derivation","node":node.id,"canonicalWrite":false}));}
        chart_size=chart_size.checked_add(frontier.len()as u64).ok_or("E_LIMIT: grammar state count")?;
        charts.push(frontier.into_values().collect());
    }
    let selected=charts[root].iter().enumerate().filter(|(_,s)|s.segments.len()==1&&!s.segments[0].is_empty())
        .reduce(|a,b|if better(b.1,a.1){b}else{a});
    let Some((index,best))=selected else{return Ok(json!({"state":"unresolved","reason":"no-complete-surface-yield","canonicalWrite":false}));};
    let mut stack=vec![(root,index)];let mut derivation=Vec::new();
    while let Some((node,index))=stack.pop(){
        budget.charge(1,cancel)?;let state=&charts[node][index];
        derivation.push(json!({"node":nodes[node].id,"rule":state.rule,"form":state.form,"features":state.features,"cost":state.cost,
            "segments":state.segments.iter().map(String::len).collect::<Vec<_>>()}));
        stack.extend(state.children.iter().rev().copied());
    }
    Ok(json!({"state":"realized","text":best.segments[0],"cost":best.cost,"derivation":derivation,"grammarRevision":grammar["revision"],
        "chartStates":chart_size,"examinedCombinations":combinations,"completeFiniteChart":true,
        "semanticAnchorCount":actual_events.len(),"canonicalWrite":false,"epistemic":"native-grammar-surface-candidate"}))
}
