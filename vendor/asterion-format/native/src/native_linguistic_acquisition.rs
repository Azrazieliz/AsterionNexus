//! Evidence-grounded induction of synchronous syntax and productive morphology.
//! Source text is supplied by the preceding original-byte decoding operation;
//! parsed roles and feature annotations retain their explicit inferred status.
//! No built-in language, fixed repertoire of sentences or external model is used.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Map,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

fn text(v:&Value)->Result<&str>{v.as_str().ok_or_else(||"E_TYPE: actual linguistic text".into())}
fn name(v:&Value)->Result<&str>{text(v).and_then(|v|if v.is_empty(){Err("E_TYPE: nonempty linguistic identity".into())}else{Ok(v)})}
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: linguistic sequence".into())}
fn object(v:&Value)->Result<&Map<String,Value>>{v.as_object().ok_or_else(||"E_TYPE: linguistic record".into())}
fn size(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact linguistic extent")?)?)}
fn measure(v:&Value,budget:&mut Budget)->Result<()>{budget.reserve(crate::native_program::value_bytes(v,budget.max_bytes,0)?)?;Ok(())}
fn interval(v:&Value,extent:usize)->Result<(usize,usize)>{let pair=array(v)?;
    if pair.len()!=2{return Err("E_TYPE: half-open original-text character span".into());}
    let(a,z)=(size(&pair[0])?,size(&pair[1])?);if a>=z||z>extent{return Err("E_RANGE: literal linguistic span".into());}Ok((a,z))}
fn features(value:&Value,domains:&mut BTreeMap<String,BTreeSet<String>>,budget:&mut Budget,c:&AtomicBool)->Result<()> {
    for(key,value)in object(value)?{budget.charge(key.len()as u64+1,c)?;let value=name(value)?;domains.entry(key.clone()).or_default().insert(value.into());}Ok(())
}
fn signatures(nodes:&[Value],index:usize,lexical:&Value)->Result<(Value,Value,Value)>{
    let node=&nodes[index];let mut variables=BTreeMap::<(String,String),String>::new();
    let mut resolve=|fields:&Value|->Result<Value>{let mut out=Map::new();for(key,value)in object(fields)?{
        let pair=(key.clone(),name(value)?.to_owned());let next=format!("$f{}",variables.len());let variable=variables.entry(pair).or_insert(next);
        out.insert(key.clone(),json!(variable));}Ok(Value::Object(out))};
    let requires=resolve(&node["features"])?;let mut children=Vec::new();
    for edge in array(&node["children"])?{let child=nodes[..index].iter().find(|row|row["id"]==edge["id"]).ok_or("E_SCOPE: child precedes its syntactic parent")?;
        children.push(json!({"role":name(&edge["role"])?,"category":name(&child["category"])?,"features":resolve(&child["features"])?}));}
    let lexical=if node["lexeme"].is_null(){json!({})}else{resolve(lexical)?};
    Ok((requires,json!(children),lexical))
}
fn spans(node:&Value,extent:usize)->Result<Vec<(usize,usize)>>{
    let rows=array(&node["spans"])?;if rows.is_empty(){return Err("E_SCOPE: syntactic node needs its actual source yields".into());}
    let result=rows.iter().map(|r|interval(r,extent)).collect::<Result<Vec<_>>>()?;
    if result.windows(2).any(|p|p[0].1>p[1].0){return Err("E_SCOPE: disjoint ordered syntactic yields".into());}Ok(result)
}
// Two observations with the same literal/role structure may exhibit
// different feature agreement patterns. An equality accidental in one work
// must not restrict productive use when another independent work exhibits
// unequal values. Intersect the feature equivalence partitions rather than
// memorizing each observed assignment pattern as a separate grammar rule.
// This does not discover unobserved syntax or certify grammatical meaning.
fn feature_maps(shape:&Value)->Result<Vec<&Map<String,Value>>>{
    let mut maps=vec![object(&shape["requires"])?];
    for child in array(&shape["children"])?{maps.push(object(&child["features"])?);}
    maps.push(object(&shape["lexicalFeatures"])?);maps.push(object(&shape["exports"])?);Ok(maps)
}
fn normalize_variables(shape:&mut Value,mut variable:impl FnMut(&Value)->Result<Value>)->Result<()>{
    let mut visit=|fields:&mut Value|->Result<()>{
        for value in fields.as_object_mut().ok_or("E_TYPE: induced feature signature")?.values_mut(){*value=variable(value)?;}Ok(())};
    visit(&mut shape["requires"])?;
    for child in shape["children"].as_array_mut().ok_or("E_TYPE: induced child signatures")?{visit(&mut child["features"])?;}
    visit(&mut shape["lexicalFeatures"])?;visit(&mut shape["exports"])?;Ok(())
}
fn structural_rule(rule:&Value)->Result<Value>{
    let mut shape=rule.clone();normalize_variables(&mut shape,|_|Ok(json!("$")))?;Ok(shape)
}
fn intersect_rule(left:&Value,right:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Value>{
    if structural_rule(left)?!=structural_rule(right)?{return Err("E_SCOPE: unrelated linguistic structures".into());}
    let maps=feature_maps(right)?;
    let mut values=maps.iter().flat_map(|m|m.values());
    let mut pairs=BTreeMap::<(String,String),String>::new();
    let mut merged=left.clone();
    normalize_variables(&mut merged,|value|{
        budget.charge(1,c)?;
        let peer=values.next().ok_or("E_INVARIANT: feature correspondence")?;
        let pair=(name(value)?.to_owned(),name(peer)?.to_owned());let next=format!("$f{}",pairs.len());
        Ok(json!(pairs.entry(pair).or_insert(next)))
    })?;
    if values.next().is_some(){return Err("E_INVARIANT: complete feature correspondence".into());}Ok(merged)
}
type LearnedRule=(Value,u64,BTreeSet<String>);
fn generalize_rules(rules:BTreeMap<String,LearnedRule>,budget:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,LearnedRule>>{
    let mut by_shape=BTreeMap::<String,Vec<(String,LearnedRule)>>::new();
    for (id,rule) in rules{
        budget.charge(1,c)?;
        let shape=structural_rule(&rule.0)?;
        let key=crate::operative::digest("induced-synchronous-structure",&shape)?;
        by_shape.entry(key).or_default().push((id,rule));
    }
    let mut result=BTreeMap::new();
    for variants in by_shape.into_values(){
        let supporting_works=variants.iter().flat_map(|(_,(_,_,works))|works.iter().cloned()).collect::<BTreeSet<_>>();
        // A single work may contain exceptions or annotation errors. Require
        // independence across actual work identities before relaxing equality.
        if variants.len()<2||supporting_works.len()<2{
            result.extend(variants);continue;
        }
        let mut shape=variants[0].1.0.clone();
        for (_,variant) in variants.iter().skip(1){shape=intersect_rule(&shape,&variant.0,budget,c)?;}
        let id=crate::operative::digest("induced-synchronous-rule",&shape)?;
        result.insert(id,(shape,u64::try_from(supporting_works.len())?,supporting_works));
    }Ok(result)
}

/// Replace the actual aligned children and lexical anchor with typed slots.
/// All remaining characters stay exact literal syntax (including whitespace).
fn yield_rule(nodes:&[Value],index:usize,characters:&[char],budget:&mut Budget,c:&AtomicBool)->Result<Value>{
    let node=&nodes[index];let parents=spans(node,characters.len())?;let mut intervals=Vec::<(usize,usize,Value)>::new();
    let mut roles=BTreeSet::new();
    for edge in array(&node["children"])?{let role=name(&edge["role"])?;if !roles.insert(role){return Err("E_SCOPE: unique syntactic child roles".into());}
        let child=nodes[..index].iter().find(|row|row["id"]==edge["id"]).ok_or("E_SCOPE: aligned child identity")?;
        for(i,(a,z))in spans(child,characters.len())?.into_iter().enumerate(){intervals.push((a,z,json!({"child":role,"segment":i})));}
    }
    if !node["lexeme"].is_null(){let(a,z)=interval(&node["lexicalSpan"],characters.len())?;intervals.push((a,z,json!({"lexical":true})));}
    intervals.sort_by_key(|row|(row.0,row.1));
    if intervals.windows(2).any(|p|p[0].1>p[1].0)||intervals.iter().any(|(a,z,_)|!parents.iter().any(|(p,q)|p<=a&&z<=q)){
        return Err("E_SCOPE: child/lexical yields overlap or leave their parent correspondence".into());
    }
    let mut segments=Vec::new();
    for(a,z)in parents{let mut atoms=Vec::new();let mut cursor=a;
        for(x,y,atom)in intervals.iter().filter(|(x,y,_)|a<=*x&&*y<=z){budget.charge((y-cursor)as u64+1,c)?;
            if cursor<*x{atoms.push(json!({"text":characters[cursor..*x].iter().collect::<String>()}));}
            atoms.push(atom.clone());cursor=*y;
        }
        if cursor<z{budget.charge((z-cursor)as u64+1,c)?;atoms.push(json!({"text":characters[cursor..z].iter().collect::<String>()}));}
        segments.push(Value::Array(atoms));
    }Ok(Value::Array(segments))
}
fn source_scope(rows:&[Value],policy:&Value,budget:&mut Budget,c:&AtomicBool)->Result<(Vec<usize>,Vec<usize>,BTreeSet<String>)>{
    let maximum=size(&policy["maximumObservations"])?;if rows.is_empty()||rows.len()>maximum{return Err("E_LIMIT: admitted linguistic observation count".into());}
    let mut ids=BTreeSet::new();let mut works=BTreeMap::new();let mut roots=BTreeMap::new();let mut fit=Vec::new();let mut selection=Vec::new();
    for(index,row)in rows.iter().enumerate(){budget.charge(1,c)?;
        let id=name(&row["id"])?;let work=name(&row["sourceWork"])?;let partition=name(&row["partition"])?;
        if !ids.insert(id)||!matches!(partition,"fit"|"selection")||works.insert(work,partition).is_some_and(|p|p!=partition){return Err("E_SCOPE: independent linguistic work partitions and identities".into());}
        let evidence=array(&row["sourceRoots"])?;if evidence.is_empty(){return Err("E_SCOPE: retained original linguistic evidence".into());}
        for root in evidence{let root=name(root)?;if roots.insert(root.to_owned(),partition).is_some_and(|p|p!=partition){return Err("E_SCOPE: linguistic original bytes cross evidence partitions".into());}}
        if partition=="fit"{fit.push(index);}else{selection.push(index);}
    }
    let fit_min=size(&policy["minimumFitWorks"])?;let selected_min=size(&policy["minimumSelectionWorks"])?;
    if fit_min==0||selected_min==0||works.iter().filter(|(_,p)|**p=="fit").count()<fit_min||works.iter().filter(|(_,p)|**p=="selection").count()<selected_min{
        return Err("E_SCOPE: source-disjoint linguistic fit and selection are required".into());
    }
    Ok((fit,selection,roots.into_keys().collect()))
}

pub fn acquire(rows:&Value,policy:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=array(rows)?;let(fit,selection,evidence)=source_scope(rows,policy,budget,c)?;
    let mut rules=BTreeMap::<String,(Value,u64,BTreeSet<String>)>::new();let mut lexemes=BTreeMap::<String,Value>::new();
    let mut domains=BTreeMap::<String,BTreeSet<String>>::new();let mut categories=BTreeSet::new();let mut rule_total=BTreeMap::<String,u64>::new();
    let limits=&policy["grammarLimits"];let maximum_nodes=size(&limits["maximumNodes"])?;
    let maximum_rules=size(&policy["maximumRules"])?;let maximum_lexemes=size(&policy["maximumLexemes"])?;
    let maximum_text=size(&limits["maximumTextBytes"])?;let scale=size(&policy["costScale"])?;
    if maximum_nodes==0||maximum_rules==0||maximum_lexemes==0||maximum_text==0||scale==0{return Err("E_RANGE: positive linguistic acquisition profile".into());}
    for &source in &fit{
        let row=&rows[source];let literal=text(&row["text"])?;if literal.is_empty()||literal.len()>maximum_text{return Err("E_LIMIT: actual linguistic source text".into());}
        budget.reserve(literal.len()as u64*4+65536)?;let characters=literal.chars().collect::<Vec<_>>();
        let nodes=array(&row["tree"]["nodes"])?;if nodes.is_empty()||nodes.len()>maximum_nodes{return Err("E_LIMIT: complete aligned linguistic tree".into());}
        let mut identities=BTreeSet::new();let mut parents=BTreeMap::<&str,usize>::new();
        for(index,node)in nodes.iter().enumerate(){budget.charge(1,c)?;let id=name(&node["id"])?;let category=name(&node["category"])?;
            if !identities.insert(id){return Err("E_IDENTITY: duplicate aligned linguistic node".into());}
            for edge in array(&node["children"])?{let child=name(&edge["id"])?;if !identities.contains(child)||child==id||parents.insert(child,index).is_some(){return Err("E_SCOPE: actual rooted semantic/syntactic tree".into());}}
            categories.insert(category.to_owned());features(&node["features"],&mut domains,budget,c)?;
            let lexical_features=if node["lexeme"].is_null(){json!({})}else{node["lexicalFeatures"].clone()};
            if !node["lexeme"].is_null(){
                features(&lexical_features,&mut domains,budget,c)?;let lexeme=name(&node["lexeme"])?;let(a,z)=interval(&node["lexicalSpan"],characters.len())?;
                let surface=characters[a..z].iter().collect::<String>();
                let form_shape=json!({"features":lexical_features,"text":surface});let form_id=crate::operative::digest("induced-lexical-form",&form_shape)?;
                let entry=lexemes.entry(lexeme.to_owned()).or_insert_with(||json!({"id":lexeme,"lemma":node["lemma"],"language":node["language"],"category":category,"forms":[]}));
                if entry["lemma"]!=node["lemma"]||entry["language"]!=node["language"]||entry["category"]!=category{return Err("E_IDENTITY: lexical identity changed lemma, language or category".into());}
                let forms=entry["forms"].as_array_mut().ok_or("E_TYPE: induced lexical forms")?;
                if !forms.iter().any(|f|f["id"]==form_id){let form=json!({"id":form_id,"features":lexical_features,"text":surface,"cost":0});measure(&form,budget)?;forms.push(form);}
                if lexemes.len()>maximum_lexemes{return Err("E_LIMIT: acquired lexicon extent".into());}
            }
            let(requires,children,lexical)=signatures(nodes,index,&lexical_features)?;
            let shape=json!({"category":category,"requires":requires,"children":children,"lexicalFeatures":lexical,
                "exports":requires,"segments":yield_rule(nodes,index,&characters,budget,c)?});
            let id=crate::operative::digest("induced-synchronous-rule",&shape)?;
            let(_,count,works)=rules.entry(id).or_insert_with(||(shape,0,BTreeSet::new()));
            // Count a repeated construction at most once per source work.
            if works.insert(name(&row["sourceWork"])?.to_owned()){
                *count=count.checked_add(1).ok_or("E_LIMIT: linguistic evidence count")?;
                let total=rule_total.entry(category.to_owned()).or_default();*total=total.checked_add(1).ok_or("E_LIMIT: linguistic category count")?;
            }
            if rules.len()>maximum_rules{return Err("E_LIMIT: acquired grammar extent".into());}budget.reserve(4096)?;
        }
        let root=nodes.last().ok_or("E_TYPE: aligned tree")?;
        if row["tree"]["root"]!=root["id"]||parents.len()+1!=nodes.len()||spans(root,characters.len())?!=vec![(0,characters.len())]{return Err("E_SCOPE: complete connected original linguistic tree".into());}
    }
    let rules=generalize_rules(rules,budget,c)?;
    // Rule probability mass is recomputed after merging differently observed
    // agreement patterns, counting each independent work once per rule.
    rule_total.clear();
    for (rule,count,_) in rules.values(){let total=rule_total.entry(name(&rule["category"])?.to_owned()).or_default();
        *total=total.checked_add(*count).ok_or("E_LIMIT: generalized linguistic category count")?;}
    let mut acquired=Vec::new();
    for(id,(mut rule,count,works))in rules{let total=*rule_total.get(name(&rule["category"])?).ok_or("E_INVARIANT: acquired linguistic category mass")?;
        let cost=(-(count as f64/total as f64).ln()*scale as f64).round();
        if !cost.is_finite()||cost<0.||cost>u64::MAX as f64{return Err("E_NUMERIC: exact grammar cost quantization".into());}
        rule["id"]=json!(id);rule["cost"]=json!(cost as u64);rule["sourceWorks"]=json!(works);rule["sourceCount"]=json!(count);acquired.push(rule);
    }
    let mut grammar=json!({"schema":"asterion.synchronous-grammar/1","limits":limits,"featureDomains":domains,"categories":categories,
        "lexemes":lexemes.into_values().collect::<Vec<_>>(),"rules":acquired,"evidence":evidence,
        "source":"native-aligned-tree-induction","independentlyAccepted":false});
    grammar["revision"]=json!(crate::operative::digest("acquired-synchronous-grammar",&grammar)?);
    measure(&grammar,budget)?;let mut comparisons=Vec::new();let mut matched=0usize;
    for index in selection{
        let row=&rows[index];let result=super::grammar::realize(&grammar,&row["tree"],&row["events"],budget,c)?;
        let exact=result["state"]=="realized"&&result["text"]==row["text"];if exact{matched+=1;}
        let comparison=json!({"observation":row["id"],"sourceWork":row["sourceWork"],"exactSurface":exact,"result":result});measure(&comparison,budget)?;comparisons.push(comparison);
    }
    let minimum=policy["minimumSelectionExactFraction"].as_f64().filter(|x|x.is_finite()&&*x>=0.&&*x<=1.).ok_or("E_RANGE: independent linguistic selection fraction")?;
    let fraction=matched as f64/comparisons.len()as f64;let accepted=fraction>=minimum;
    Ok(json!({"state":if accepted{"fitted"}else{"unresolved"},"grammar":grammar,"selection":comparisons,"exactFraction":fraction,
        "heldoutParametersUpdated":false,"independentSemanticAndEditorialAcceptance":"required","canonicalWrite":false}))
}

/// The longest common contiguous Unicode-character span identifies a stem;
/// productive prefix/suffix replacements are induced across separate lemmas.
fn affix(lemma:&str,surface:&str,minimum:usize,budget:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let a=lemma.chars().collect::<Vec<_>>();let b=surface.chars().collect::<Vec<_>>();
    budget.reserve((b.len()as u64+1)*16+(a.len()as u64+b.len()as u64)*4)?;
    let mut previous=vec![0usize;b.len()+1];let mut current=vec![0usize;b.len()+1];let(mut best,mut end_a,mut end_b)=(0,0,0);
    for(i,x)in a.iter().enumerate(){current.fill(0);for(j,y)in b.iter().enumerate(){budget.charge(1,c)?;if x==y{current[j+1]=previous[j]+1;
        if current[j+1]>best{best=current[j+1];end_a=i+1;end_b=j+1;}}}std::mem::swap(&mut previous,&mut current);}
    if best<minimum{return Ok(None);}
    Ok(Some(json!({"removePrefix":a[..end_a-best].iter().collect::<String>(),"removeSuffix":a[end_a..].iter().collect::<String>(),
        "addPrefix":b[..end_b-best].iter().collect::<String>(),"addSuffix":b[end_b..].iter().collect::<String>(),"minimumStemCharacters":minimum})))
}
fn inflect(lemma:&str,rule:&Value)->Result<Option<String>>{
    let prefix=text(&rule["removePrefix"])?;let suffix=text(&rule["removeSuffix"])?;
    let Some(stem)=lemma.strip_prefix(prefix).and_then(|v|v.strip_suffix(suffix))else{return Ok(None)};
    if stem.chars().count()<size(&rule["minimumStemCharacters"])?{return Ok(None);}
    Ok(Some(format!("{}{}{}",text(&rule["addPrefix"])?,stem,text(&rule["addSuffix"])?)))
}
pub fn acquire_morphology(rows:&Value,policy:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=array(rows)?;let(fit,selection,evidence)=source_scope(rows,policy,budget,c)?;
    let minimum=size(&policy["minimumStemCharacters"])?;let support=size(&policy["minimumDistinctLemmas"])?;
    let maximum=size(&policy["maximumRules"])?;if minimum==0||support<2||maximum==0{return Err("E_RANGE: productive morphology needs independent lemma evidence".into());}
    let mut patterns=BTreeMap::<String,(Value,BTreeSet<String>,BTreeSet<String>)>::new();
    for index in fit{let row=&rows[index];let lemma=name(&row["lemma"])?;let Some(transform)=affix(lemma,name(&row["surface"])?,minimum,budget,c)?else{continue};
        let rule=json!({"category":name(&row["category"])?,"language":name(&row["language"])?,"features":object(&row["features"])?,"transform":transform});
        let id=crate::operative::digest("induced-morphological-rule",&rule)?;
        let(_,lemmas,works)=patterns.entry(id).or_insert_with(||(rule,BTreeSet::new(),BTreeSet::new()));lemmas.insert(lemma.into());works.insert(name(&row["sourceWork"])?.into());
        if patterns.len()>maximum{return Err("E_LIMIT: acquired morphology pattern extent".into());}budget.reserve(4096)?;
    }
    let rules=patterns.into_iter().filter(|(_,(_,lemmas,_))|lemmas.len()>=support).map(|(id,(mut rule,lemmas,works))|{
        rule["id"]=json!(id);rule["lemmas"]=json!(lemmas);rule["sourceWorks"]=json!(works);rule}).collect::<Vec<_>>();
    let mut result=json!({"schema":"asterion.morphology/1","rules":rules,"evidence":evidence,"independentlyAccepted":false});
    result["revision"]=json!(crate::operative::digest("acquired-morphology",&result)?);measure(&result,budget)?;
    let mut comparisons=Vec::new();let mut exact=0usize;
    for index in selection{let row=&rows[index];let forms=apply_morphology(&result,row,budget,c)?;
        let values=array(&forms["alternatives"])?;let matches=values.len()==1&&values[0]["text"]==row["surface"];
        if matches{exact+=1;}let observation=json!({"id":row["id"],"exact":matches,"novelLemma":!array(&result["rules"])?.iter().any(|r|r["lemmas"].as_array().is_some_and(|v|v.contains(&row["lemma"]))),"result":forms});
        measure(&observation,budget)?;comparisons.push(observation);
    }
    let minimum=policy["minimumSelectionExactFraction"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.).ok_or("E_RANGE: morphology selection criterion")?;
    let fraction=exact as f64/comparisons.len()as f64;
    Ok(json!({"state":if fraction>=minimum{"fitted"}else{"unresolved"},"morphology":result,"selection":comparisons,
        "exactFraction":fraction,"canonicalWrite":false,"independentLinguisticAcceptance":"required"}))
}
pub fn apply_morphology(morphology:&Value,request:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Value>{
    if morphology["schema"]!="asterion.morphology/1"{return Err("E_TYPE: acquired native morphology".into());}
    let lemma=name(&request["lemma"])?;let mut alternatives=BTreeMap::<String,Vec<Value>>::new();
    for rule in array(&morphology["rules"])?{budget.charge(lemma.len()as u64+1,c)?;
        if rule["features"]!=request["features"]||rule["language"]!=request["language"]||rule["category"]!=request["category"]{continue;}
        if let Some(surface)=inflect(lemma,&rule["transform"])?{budget.reserve(surface.len()as u64+512)?;
            alternatives.entry(surface).or_default().push(rule["id"].clone());}
    }
    Ok(json!({"state":match alternatives.len(){0=>"unresolved",1=>"realized",_=>"ambiguous"},
        "alternatives":alternatives.into_iter().map(|(text,rules)|json!({"text":text,"rules":rules})).collect::<Vec<_>>(),
        "morphologyRevision":morphology["revision"],"canonicalWrite":false}))
}

#[cfg(test)]
mod future_acceptance {
    use super::*;
    fn example(id:&str,subject:&str,verb:&str,partition:&str)->Value{
        let literal=format!("{subject} {verb}");let split=subject.chars().count();let end=literal.chars().count();
        json!({"id":id,"sourceWork":id,"sourceRoots":[id],"partition":partition,"text":literal,"events":["event"],"tree":{"root":"sentence","nodes":[
            {"id":"subject","category":"noun","features":{"number":"singular"},"children":[],"lexeme":subject,"lemma":subject,"language":"en","lexicalFeatures":{"number":"singular"},"lexicalSpan":[0,split],"spans":[[0,split]],"event":null},
            {"id":"predicate","category":"verb","features":{"number":"singular"},"children":[],"lexeme":verb,"lemma":verb,"language":"en","lexicalFeatures":{"number":"singular"},"lexicalSpan":[split+1,end],"spans":[[split+1,end]],"event":null},
            {"id":"sentence","category":"clause","features":{"number":"singular"},"children":[{"role":"subject","id":"subject"},{"role":"predicate","id":"predicate"}],"lexeme":null,"spans":[[0,end]],"event":"event"}]}})
    }
    #[test]fn induces_reusable_structure_for_a_heldout_combination(){
        let rows=json!([example("fit-a","cat","sleeps","fit"),example("fit-b","dog","runs","fit"),example("selection","cat","runs","selection")]);
        let policy=json!({"maximumObservations":10,"minimumFitWorks":2,"minimumSelectionWorks":1,"maximumRules":50,"maximumLexemes":50,"costScale":1000,
            "minimumSelectionExactFraction":1.,"grammarLimits":{"maximumNodes":20,"maximumStatesPerNode":100,"maximumCombinations":10000,"maximumSegments":8,"maximumTextBytes":4096}});
        let result=acquire(&rows,&policy,&mut Budget::new(64<<20,10_000_000),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"fitted");assert_eq!(result["exactFraction"],1.);
        assert_eq!(result["selection"][0]["result"]["text"],"cat runs");
        assert_eq!(result["heldoutParametersUpdated"],false);
    }
    #[test]fn morphology_transfers_to_an_unseen_lemma(){
        let row=|id:&str,lemma:&str,surface:&str,partition:&str|json!({"id":id,"sourceWork":id,"sourceRoots":[id],"partition":partition,
            "lemma":lemma,"surface":surface,"language":"en","category":"verb","features":{"tense":"past"}});
        let rows=json!([row("a","walk","walked","fit"),row("b","jump","jumped","fit"),row("c","talk","talked","selection")]);
        let policy=json!({"maximumObservations":10,"minimumFitWorks":2,"minimumSelectionWorks":1,"maximumRules":10,
            "minimumStemCharacters":2,"minimumDistinctLemmas":2,"minimumSelectionExactFraction":1.});
        let result=acquire_morphology(&rows,&policy,&mut Budget::new(64<<20,10_000_000),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"fitted");assert_eq!(result["selection"][0]["novelLemma"],true);
        let realized=apply_morphology(&result["morphology"],&row("d","look","looked","selection"),&mut Budget::new(4<<20,10000),&AtomicBool::new(false)).unwrap();
        assert_eq!(realized["alternatives"][0]["text"],"looked");
    }
    #[test]fn overlapping_original_text_alignment_is_rejected(){
        let mut row=example("fit","cat","runs","fit");row["tree"]["nodes"][1]["spans"]=json!([[2,8]]);
        let nodes=array(&row["tree"]["nodes"]).unwrap();let chars=text(&row["text"]).unwrap().chars().collect::<Vec<_>>();
        assert!(yield_rule(nodes,2,&chars,&mut Budget::new(4<<20,10000),&AtomicBool::new(false)).is_err());
    }
    #[test]fn independent_feature_partitions_generalize_without_dropping_stable_agreement(){
        let shape=|subject:&str,predicate:&str|json!({"category":"clause","requires":{"number":"$f0"},
            "children":[{"role":"subject","category":"noun","features":{"number":subject}},
                        {"role":"predicate","category":"verb","features":{"number":predicate}}],
            "lexicalFeatures":{},"exports":{"number":"$f0"},"segments":[[{"child":"subject","segment":0},{"text":" "},{"child":"predicate","segment":0}]]});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let equal=shape("$f0","$f0");let distinct=shape("$f0","$f1");
        let mut rules=BTreeMap::new();rules.insert("same".into(),(equal,1,BTreeSet::from(["work-one".into()])));
        rules.insert("different".into(),(distinct,1,BTreeSet::from(["work-two".into()])));
        let fitted=generalize_rules(rules,&mut b,&cancel).unwrap();assert_eq!(fitted.len(),1);
        let (rule,count,works)=fitted.values().next().unwrap();assert_eq!(*count,2);assert_eq!(works.len(),2);
        assert_eq!(rule["requires"]["number"],rule["children"][0]["features"]["number"]);
        assert_ne!(rule["requires"]["number"],rule["children"][1]["features"]["number"]);
        assert_eq!(rule["requires"]["number"],rule["exports"]["number"]);
    }

    #[test]fn acquires_a_new_combination_of_independently_varying_features(){
        let with_numbers=|mut row:Value,subject:&str,predicate:&str|{
            for (index,number) in [(0,subject),(1,predicate)]{
                row["tree"]["nodes"][index]["features"]["number"]=json!(number);
                row["tree"]["nodes"][index]["lexicalFeatures"]["number"]=json!(number);
            }
            // Two independent list members, not subject/verb agreement.
            row["tree"]["nodes"][1]["category"]=json!("noun");
            row["tree"]["nodes"][2]["category"]=json!("pair");
            row["tree"]["nodes"][2]["children"][0]["role"]=json!("left");
            row["tree"]["nodes"][2]["children"][1]["role"]=json!("right");
            row
        };
        let rows=json!([
            with_numbers(example("fit-a","cat","dogs","fit"),"singular","plural"),
            with_numbers(example("fit-b","birds","lamp","fit"),"plural","singular"),
            with_numbers(example("selection","birds","dogs","selection"),"plural","plural")]);
        let policy=json!({"maximumObservations":10,"minimumFitWorks":2,"minimumSelectionWorks":1,"maximumRules":50,"maximumLexemes":50,"costScale":1000,
            "minimumSelectionExactFraction":1.,"grammarLimits":{"maximumNodes":20,"maximumStatesPerNode":100,"maximumCombinations":10000,"maximumSegments":8,"maximumTextBytes":4096}});
        let result=acquire(&rows,&policy,&mut Budget::new(64<<20,10_000_000),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"fitted");assert_eq!(result["selection"][0]["result"]["text"],"birds dogs");
        assert_eq!(result["heldoutParametersUpdated"],false);
    }

}
