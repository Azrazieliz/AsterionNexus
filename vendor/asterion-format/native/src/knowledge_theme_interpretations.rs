//! Connected molecular interpretations of one immutable authored atom set.
//! Signed Methodology relation declarations bind actual atom fragment
//! predicates, and specify typed causal/spatial orders. Search explores
//! different relation structures, never shuffles labels, scores or atoms.
use super::{Budget,Result,Value,json,operative,map};
use std::collections::{BTreeMap,BTreeSet};

const SCHEMA:&str="asterion.theme-interpretation/1";

struct Instance{
    declaration:String,
    semantic:String,
    kind:String,
    ports:BTreeMap<String,String>,
    orders:Vec<(String,String,String)>,
    signature:String,
}
impl Instance{
    fn row(&self)->Value{
        json!({"declaration":self.declaration,"semantic":self.semantic,"type":self.kind,"ports":self.ports,
            "orders":self.orders.iter().map(|(axis,from,to)|json!({"axis":axis,"before":from,"after":to})).collect::<Vec<_>>()})
    }
}
fn matching(atom:&Value,requirements:&Value,b:&mut Budget<'_>)->Result<bool>{
    let predicates=requirements.as_object().filter(|v|!v.is_empty()).ok_or("E_TYPE: owned atom affordance predicates")?;
    for (pointer,value) in predicates{
        b.charge(pointer.len()as u64+1,0)?;
        if !pointer.starts_with('/')||pointer=="/"{return Err("E_TYPE: authored native atom affordance pointer".into());}
        if atom["native"].pointer(pointer)!=Some(value){return Ok(false);}
    }
    Ok(true)
}
fn enumerate(
    declaration:&str,semantic:&str,kind:&str,options:&[(String,Vec<String>)],orders:&[(String,String,String)],
    i:usize,bound:&mut BTreeMap<String,String>,used:&mut BTreeSet<String>,instances:&mut Vec<Instance>,
    seen:&mut BTreeSet<String>,held:&mut u64,b:&mut Budget<'_>
)->Result<()>{
    b.branch()?;
    if i==options.len(){
        let directed=orders.iter().map(|(axis,from,to)|Ok((axis.clone(),bound.get(from).ok_or("E_REFERENT: relation order source")?.clone(),
            bound.get(to).ok_or("E_REFERENT: relation order target")?.clone()))).collect::<Result<Vec<_>>>()?;
        let shape=json!({"semantic":semantic,"type":kind,"ports":bound,"orders":directed});
        let signature=operative::digest_metered("theme-native-relation-instance/1",&shape,&mut|n|b.charge(n,0))?;
        if seen.insert(signature.clone()){
            let bytes=crate::native_program::value_bytes(&shape,b.limits.memory_bytes,0)?;
            *held=held.checked_add(bytes+512).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: Theme relation instances")?;
            instances.push(Instance{declaration:declaration.into(),semantic:semantic.into(),kind:kind.into(),ports:bound.clone(),orders:directed,signature});
        }
        return Ok(());
    }
    let (role,atoms)=&options[i];
    for atom in atoms{
        b.check()?;
        if !used.insert(atom.clone()){continue;}
        bound.insert(role.clone(),atom.clone());
        enumerate(declaration,semantic,kind,options,orders,i+1,bound,used,instances,seen,held,b)?;
        bound.remove(role);used.remove(atom);
    }
    Ok(())
}
fn instances(authority:&Value,atoms:&BTreeMap<&str,&Value>,b:&mut Budget<'_>)->Result<Vec<Instance>>{
    let declarations=map(&authority["relations"],b)?;
    let mut result=Vec::new();let mut seen=BTreeSet::new();let mut held=0;
    for (id,rule) in declarations{
        b.branch()?;
        let semantic=operative::field(rule,"semantic")?;
        let kind=operative::field(rule,"type")?;
        let ports=rule["ports"].as_object().filter(|rows|rows.len()>=2).ok_or("E_TYPE: typed Theme relation roles")?;
        if ports.len()as u32>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: Theme role binding depth".into());}
        let mut options=Vec::new();
        for (role,predicate) in ports{
            if role.is_empty(){return Err("E_TYPE: Theme relation role".into());}
            let mut candidates=Vec::new();
            for (&atom,value) in atoms{
                if matching(value,&predicate["requires"],b)?{candidates.push(atom.into());}
            }
            options.push((role.clone(),candidates));
        }
        if options.iter().any(|(_,v)|v.is_empty()){continue;}
        // Bind the smallest domain first to discard impossible branches
        // early. This changes neither authored semantics nor the atom pool.
        options.sort_by(|a,z|a.1.len().cmp(&z.1.len()).then_with(||a.0.cmp(&z.0)));
        let mut orders=Vec::new();
        for order in rule["orders"].as_array().into_iter().flatten(){
            let axis=operative::field(order,"axis")?;
            if !matches!(axis,"time"|"horizontal"|"vertical"|"depth"){return Err("E_TYPE: actual causal/spatial order axis".into());}
            let from=operative::field(order,"before")?;let to=operative::field(order,"after")?;
            if from==to||!ports.contains_key(from)||!ports.contains_key(to){return Err("E_REFERENT: Theme order ports".into());}
            orders.push((axis.into(),from.into(),to.into()));
        }
        if semantic=="causal"&&!orders.iter().any(|(axis,_,_)|axis=="time"){
            return Err("E_TYPE: causal interpretation needs its authored time order".into());
        }
        if semantic=="spatial"&&!orders.iter().any(|(axis,_,_)|axis!="time"){
            return Err("E_TYPE: ordered spatial interpretation needs its authored spatial axis".into());
        }
        enumerate(id,semantic,kind,&options,&orders,0,&mut BTreeMap::new(),&mut BTreeSet::new(),&mut result,&mut seen,&mut held,b)?;
    }
    result.sort_by(|a,z|a.signature.cmp(&z.signature));Ok(result)
}

fn components(atoms:&[&str],edges:&[&Instance],b:&mut Budget<'_>)->Result<usize>{
    let index=atoms.iter().enumerate().map(|(i,&id)|(id,i)).collect::<BTreeMap<_,_>>();
    let mut parent=(0..atoms.len()).collect::<Vec<_>>();
    fn root(parent:&mut [usize],mut i:usize)->usize{
        while parent[i]!=i{parent[i]=parent[parent[i]];i=parent[i];}i
    }
    let mut count=atoms.len();
    for edge in edges{
        let mut members=edge.ports.values();
        let first=members.next().ok_or("E_TYPE: empty Theme relation")?;
        for member in members{
            b.charge(atoms.len()as u64+1,0)?;
            let a=root(&mut parent,*index.get(first.as_str()).ok_or("E_REFERENT: relation atom")?);
            let z=root(&mut parent,*index.get(member.as_str()).ok_or("E_REFERENT: relation atom")?);
            if a!=z{parent[z]=a;count-=1;}
        }
    }
    Ok(count)
}
fn coherent(edges:&[&Instance],b:&mut Budget<'_>)->Result<bool>{
    // Distinct spatial axes have independent orders. For each axis a
    // topological sort proves there is a feasible strict relative ordering.
    // A directed causal cycle or contradictory spatial order is rejected.
    let mut graph=BTreeMap::<&str,BTreeMap<&str,BTreeSet<&str>>>::new();
    for edge in edges{
        for (axis,from,to) in &edge.orders{
            b.branch()?;
            let group=graph.entry(axis).or_default();
            group.entry(from).or_default().insert(to);group.entry(to).or_default();
        }
    }
    for nodes in graph.values(){
        let mut degree=nodes.keys().map(|&id|(id,0usize)).collect::<BTreeMap<_,_>>();
        for targets in nodes.values(){for target in targets{b.charge(1,0)?;*degree.get_mut(target).ok_or("E_INTEGRITY: Theme order target")?+=1;}}
        let mut ready=degree.iter().filter_map(|(&id,&n)|(n==0).then_some(id)).collect::<BTreeSet<_>>();
        let mut visited=0;
        while let Some(node)=ready.pop_first(){
            b.branch()?;visited+=1;
            for target in &nodes[node]{let degree=degree.get_mut(target).unwrap();*degree-=1;if *degree==0{ready.insert(target);}}
        }
        if visited!=nodes.len(){return Ok(false);}
    }
    Ok(true)
}

fn search<'a>(
    all:&'a [Instance],atoms:&[&str],required:&BTreeSet<String>,start:usize,chosen:&mut Vec<&'a Instance>,
    desired:usize,results:&mut Vec<Value>,held:&mut u64,b:&mut Budget<'_>
)->Result<()>{
    b.branch()?;
    if results.len()>=desired{return Ok(());}
    let present=chosen.iter().map(|r|r.declaration.clone()).collect::<BTreeSet<_>>();
    let missing=required.iter().any(|id|!present.contains(id.as_str()));
    let parts=components(atoms,chosen,b)?;
    if parts==1&&!missing{
        let relations=chosen.iter().map(|edge|edge.row()).collect::<Vec<_>>();
        let signature=operative::digest_metered("theme-interpretation-graph/1",&json!(relations),&mut |n|b.charge(n,0))?;
        let row=json!({"schema":SCHEMA,"state":"authored-relational-construction","relationshipDigest":signature,
            "components":atoms,"relations":relations,"strictOrdersConsistent":true,
            "connected":true,"artisticQualityVerified":false});
        *held=held.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?+512)
            .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: Theme interpretation graphs")?;
        results.push(row);return Ok(());
    }
    if chosen.len()as u32>=b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: Theme interpretation search depth".into());}
    for i in start..all.len(){
        b.check()?;
        chosen.push(&all[i]);
        // Keep only edges that connect another component or satisfy an
        // outstanding authored obligation. Redundant permutations cannot
        // manufacture another interpretation.
        let connects=components(atoms,chosen,b)?<parts;
        let obligation=required.contains(&all[i].declaration)&&!present.contains(all[i].declaration.as_str());
        if (connects||obligation)&&coherent(chosen,b)?{
            search(all,atoms,required,i+1,chosen,desired,results,held,b)?;
        }
        chosen.pop();
        if results.len()>=desired{break;}
    }
    Ok(())
}
pub(super) fn interpretations(method:&Value,selection:&Value,count:usize,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
    let authority=&method["themeInterpretation"];
    if authority.is_null(){return Ok(None);}
    if authority["schema"]!="asterion.theme-interpretation-authority/1"{return Err("E_TYPE: authored Theme interpretation authority".into());}
    let atoms=map(&selection["atoms"],b)?;
    if atoms.is_empty(){return Err("E_INCOMPLETE: frozen Theme atom roots".into());}
    let declarations=map(&authority["relations"],b)?;
    let required=authority["requiredRelations"].as_array().into_iter().flatten().map(|v|{
        let id=v.as_str().ok_or("E_TYPE: authored required Theme relation")?;
        if !declarations.contains_key(id){return Err("E_REFERENT: required Theme relation declaration".into());}
        Ok(id.to_owned())
    }).collect::<Result<BTreeSet<_>>>()?;
    let instances=instances(authority,&atoms,b)?;
    let atoms=atoms.keys().copied().collect::<Vec<_>>();
    let mut result=Vec::new();let mut held=0;
    search(&instances,&atoms,&required,0,&mut Vec::new(),count,&mut result,&mut held,b)?;
    Ok(Some(result))
}

// Resolve molecule ports to their exact frozen atoms. Local heavy-atom
// names, relation IDs and presentation titles are not creative evidence.
fn component_atoms(value:&Value,b:&mut Budget<'_>)->Result<BTreeMap<String,BTreeSet<String>>>{
    let atoms=map(&value["atoms"],b)?;
    let heavy=if value["heavyAtoms"].is_null(){BTreeMap::new()}else{map(&value["heavyAtoms"],b)?};
    let mut result=BTreeMap::new();
    for component in value["molecule"]["components"].as_array().ok_or("E_TYPE: molecule components")?{
        b.branch()?;let id=component.as_str().ok_or("E_TYPE: molecule component")?;
        let members=if atoms.contains_key(id){BTreeSet::from([id.to_owned()])}else{
            heavy.get(id).ok_or("E_REFERENT: missing molecular component")?["members"].as_array()
                .ok_or("E_TYPE: heavy atom member roster")?.iter().map(|v|v.as_str().map(str::to_owned)
                    .ok_or_else(||"E_TYPE: frozen atom identity".into())).collect::<Result<BTreeSet<_>>>()?
        };
        result.insert(id.to_owned(),members);
    }
    Ok(result)
}
fn semantic_role(role:&str)->Option<&'static str>{
    // These are structural role aliases, not atom-word interpretation.
    // Unknown arbitrary labels do not fabricate a directional difference.
    match role{
        "cause"|"trigger"=>Some("cause"),"effect"|"consequence"=>Some("effect"),
        "agent"|"actor"=>Some("agent"),"patient"|"recipient"=>Some("recipient"),
        "source"|"from"=>Some("source"),"target"|"to"=>Some("target"),
        "subject"=>Some("subject"),"object"=>Some("object"),
        "container"|"enclosure"=>Some("container"),"content"|"contained"=>Some("contained"),
        "support"=>Some("support"),"supported"=>Some("supported"),
        "before"=>Some("before"),"after"=>Some("after"),
        "left"=>Some("left"),"right"=>Some("right"),"above"=>Some("above"),"below"=>Some("below"),
        "foreground"|"near"=>Some("foreground"),"background"|"far"=>Some("background"),
        _=>None,
    }
}
pub(super) fn witness(value:&Value,expected:&Value,b:&mut Budget<'_>)->Result<Value>{
    let members=component_atoms(value,b)?;
    let rows=value["molecule"]["relations"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    let mut semantic=Vec::new();let mut structural=BTreeSet::<String>::new();
    let mut connectivity=Vec::<BTreeSet<String>>::new();
    for relation in rows{
        b.branch()?;
        let ports=relation["ports"].as_object().ok_or("E_TYPE: molecule relation ports")?;
        let mut endpoints=Vec::new();let mut typed=BTreeMap::<String,Vec<BTreeSet<String>>>::new();
        let mut together=BTreeSet::new();
        for (role,port) in ports{
            let id=port.as_str().ok_or("E_TYPE: molecular relation component")?;
            let atoms=members.get(id).ok_or("E_REFERENT: molecule relation port")?;
            together.extend(atoms.iter().cloned());
            endpoints.push(atoms.clone());
            if let Some(role)=semantic_role(role){typed.entry(role.into()).or_default().push(atoms.clone());}
        }
        if together.len()<2{continue;}
        endpoints.sort();for v in typed.values_mut(){v.sort();}
        let facts=json!({"endpoints":endpoints,"directionalRoles":typed});
        let digest=operative::digest_metered("theme-structural-relation/1",&facts,&mut |n|b.charge(n,0))?;
        if structural.insert(digest){
            let mut observed=facts;
            observed["nativeType"]=relation.get("type").or_else(||relation.get("kind")).cloned().unwrap_or(Value::Null);
            semantic.push(observed);
        }
        connectivity.push(together);
    }
    // A genuinely connected realization needs actual inter-atom relation
    // support, not a component label or co-occurrence in one roster.
    let all=map(&value["atoms"],b)?.keys().map(|id|(*id).to_owned()).collect::<BTreeSet<_>>();
    let mut reached=all.first().cloned().into_iter().collect::<BTreeSet<_>>();
    loop{
        let old=reached.len();
        for edge in &connectivity{
            b.charge(edge.len()as u64+1,0)?;
            if !reached.is_disjoint(edge){reached.extend(edge.iter().cloned());}
        }
        if reached.len()==old{break;}
    }
    let connected=reached==all;
    let typed=expected["state"]=="authored-relational-construction";
    if typed{
        if expected["schema"]!=SCHEMA||expected["connected"]!=true||expected["strictOrdersConsistent"]!=true||
            expected["relationshipDigest"]!=operative::digest_metered("theme-interpretation-graph/1",&expected["relations"],&mut |n|b.charge(n,0))?{
            return Err("E_INTEGRITY: exact planned Theme relation graph".into());
        }
        for relation in expected["relations"].as_array().ok_or("E_TYPE: planned Theme relationships")?{
            b.branch()?;
            let wanted=relation["ports"].as_object().ok_or("E_TYPE: planned Theme role mapping")?;
            let mut matched=false;
            for actual in rows{
                b.charge(wanted.len()as u64+1,0)?;
                let valid=(||{
                if actual["type"]!=relation["type"]&&actual["kind"]!=relation["type"]{return false;}
                let Some(ports)=actual["ports"].as_object()else{return false;};
                if ports.len()!=wanted.len(){return false;}
                let mut roles=BTreeSet::new();
                wanted.iter().all(|(role,atom)|{
                    let Some(id)=ports.get(role).and_then(Value::as_str)else{return false;};
                    let Some(atom)=atom.as_str()else{return false;};
                    // A planned ordered relation cannot collapse two roles
                    // into one broad heavy component.
                    roles.insert(id)&&members.get(id).is_some_and(|set|set.contains(atom))
                })
                })();
                if valid{matched=true;break;}
            }
            if !matched{return Err("E_INCOMPLETE: Theme realization did not preserve its planned typed relationship".into());}
        }
    }
    if typed&&!connected{return Err("E_INCOMPLETE: planned Theme relationships did not connect all frozen atoms".into());}
    semantic.sort_by(|a,z|a.to_string().cmp(&z.to_string()));
    Ok(json!({"schema":"asterion.theme-realized-interpretation/1","structuralDigest":operative::digest_metered(
        "theme-structural-meaning/1",&json!(structural),&mut |n|b.charge(n,0))?,"relationFacts":semantic,
        "distinctInterAtomRelations":structural.len(),"connected":connected,"authoredInterpretationPreserved":typed,
        "authoredRelationshipDigest":if typed{expected["relationshipDigest"].clone()}else{Value::Null},
        "artisticQualityVerified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn atom(id:&str,role:&str)->Value{json!({"id":id,"name":id,"native":{"fragment":{"role":role}}})}
    #[test]fn same_frozen_atoms_admit_distinct_connected_causal_meanings(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let selection=json!({"atoms":{"a":atom("a","event"),"b":atom("b","event"),"c":atom("c","event")}});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"cause":{
            "semantic":"causal","type":"causes","ports":{"cause":{"requires":{"/fragment/role":"event"}},"effect":{"requires":{"/fragment/role":"event"}}},
            "orders":[{"axis":"time","before":"cause","after":"effect"}]}}}});
        let alternatives=interpretations(&method,&selection,4,&mut b).unwrap().unwrap();
        assert_eq!(alternatives.len(),4);
        let mut witnessed=BTreeSet::new();
        for row in &alternatives{
            let composition=json!({"atoms":selection["atoms"],"heavyAtoms":{},"molecule":{"components":["a","b","c"],"relations":row["relations"]}});
            let proof=witness(&composition,row,&mut b).unwrap();
            assert!(proof["connected"]==true&&proof["authoredInterpretationPreserved"]==true);
            witnessed.insert(proof["structuralDigest"].as_str().unwrap().to_owned());
        }
        assert_eq!(witnessed.len(),4);
        let invalid=json!({"atoms":selection["atoms"],"heavyAtoms":{},"molecule":{"components":["a","b","c"],"relations":[]}});
        assert!(witness(&invalid,&alternatives[0],&mut b).is_err());
    }
    #[test]fn strict_spatial_cycle_cannot_be_a_theme_interpretation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let selection=json!({"atoms":{"a":atom("a","a"),"b":atom("b","b"),"c":atom("c","c")}});
        let rule=|a:&str,z:&str|json!({"semantic":"spatial","type":"above","ports":{
            "above":{"requires":{"/fragment/role":a}},"below":{"requires":{"/fragment/role":z}}},
            "orders":[{"axis":"vertical","before":"above","after":"below"}]});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{
            "ab":rule("a","b"),"bc":rule("b","c"),"ca":rule("c","a")},"requiredRelations":["ab","bc","ca"]}});
        assert_eq!(interpretations(&method,&selection,5,&mut b).unwrap().unwrap(),Vec::<Value>::new());
        assert!(interpretations(&json!({}),&selection,5,&mut b).unwrap().is_none());
    }
    #[test]fn renaming_molecule_components_or_relation_labels_is_not_new_structure(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut composition=json!({"atoms":{"a":atom("a","event"),"b":atom("b","event")},"heavyAtoms":{},
            "molecule":{"components":["a","b"],"relations":[{"id":"one","type":"label-one","ports":{"cause":"a","effect":"b"}}]}});
        let one=witness(&composition,&Value::Null,&mut b).unwrap();
        composition["molecule"]["relations"][0]["id"]=json!("two");
        composition["molecule"]["relations"][0]["type"]=json!("label-two");
        let two=witness(&composition,&Value::Null,&mut b).unwrap();
        assert_eq!(one["structuralDigest"],two["structuralDigest"]);
        composition["molecule"]["relations"][0]["ports"]=json!({"cause":"b","effect":"a"});
        let three=witness(&composition,&Value::Null,&mut b).unwrap();
        assert_ne!(one["structuralDigest"],three["structuralDigest"]);
    }
}
