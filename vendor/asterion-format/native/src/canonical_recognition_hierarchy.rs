//! Signed K07 subject-term generalization. A broader and narrower term
//! can provide partial retrieval support, but common ancestry never makes
//! distinct sibling traits equivalent. No linguistic inference or posterior.
use super::{recognition_term,Result,Value};
use serde_json::json;
use std::collections::{BTreeMap,BTreeSet,VecDeque};

pub(super) type Terms=BTreeMap<String,BTreeMap<String,bool>>;
const INDEX_SCHEMA:&str="asterion.k07-recognition-hierarchy-index/1";
fn eligible(row:&Value)->bool{
    row["lifecycle"]!="retired"&&row["recognitionBroader"].as_array().is_some_and(|v|!v.is_empty())
}
/// This small signed index lists actual term IDs, not inferred neighbors.
/// Initial construction scans the existing term map once; each subsequent
/// canonical tag write updates only that term. Every read reopens each
/// indexed term and independently checks its signed relation evidence.
pub(super) fn update_index(taxonomy:&mut Value,id:&str,family:&str,mut charge:impl FnMut(u64)->Result<()>)->Result<()>{
    let terms=taxonomy["terms"].as_object().ok_or("E_TYPE: actual canonical term map")?;
    let mut families=if taxonomy["recognitionBroaderIndex"]["schema"]==INDEX_SCHEMA{
        let raw=&taxonomy["recognitionBroaderIndex"]["families"];
        if let Some(rows)=raw.as_object(){for ids in rows.values(){charge(ids.as_array().map_or(1,|v|v.len()as u64+1))?;}}
        serde_json::from_value::<BTreeMap<String,BTreeSet<String>>>(raw.clone())?
    }else{
        let mut result=BTreeMap::<String,BTreeSet<String>>::new();
        for (id,row) in terms{
            charge(1)?;
            if eligible(row){if let Some(family)=row["family"].as_str(){
                result.entry(family.into()).or_default().insert(id.clone());
            }}
        }
        result
    };
    charge(1)?;
    let row=terms.get(id).ok_or("E_REFERENT: canonical term hierarchy change")?;
    if eligible(row){families.entry(family.into()).or_default().insert(id.into());}
    else if let Some(rows)=families.get_mut(family){rows.remove(id);}
    families.retain(|_,ids|!ids.is_empty());
    taxonomy["recognitionBroaderIndex"]=serde_json::json!({"schema":INDEX_SCHEMA,"families":families});
    Ok(())
}

#[derive(Default)]
struct Hierarchy{up:BTreeMap<String,BTreeSet<String>>,down:BTreeMap<String,BTreeSet<String>>}
impl Hierarchy{
    fn connect(&mut self,child:&str,parent:&str){
        self.up.entry(child.into()).or_default().insert(parent.into());
        self.up.entry(parent.into()).or_default();
        self.down.entry(parent.into()).or_default().insert(child.into());
        self.down.entry(child.into()).or_default();
    }
    fn acyclic(&self,charge:&mut impl FnMut(u64)->Result<()>)->Result<bool>{
        let mut degree=self.up.iter().map(|(id,up)|(id.as_str(),up.len())).collect::<BTreeMap<_,_>>();
        let mut ready=degree.iter().filter_map(|(&id,&n)|(n==0).then_some(id)).collect::<VecDeque<_>>();
        let mut seen=0;
        while let Some(node)=ready.pop_front(){
            charge(1)?;seen+=1;
            for child in &self.down[node]{charge(1)?;
                let count=degree.get_mut(child.as_str()).ok_or("E_INTEGRITY: taxonomy hierarchy adjacency")?;
                *count-=1;if *count==0{ready.push_back(child);}
            }
        }
        Ok(seen==degree.len())
    }
}
/// Replacing an active term's broader links must not create a directed
/// cycle through existing independently evidenced ancestors. Unrelated old
/// imported cycles do not prevent the owner from repairing this term.
pub(super) fn validate_replacement(taxonomy:&Value,child:&str,edges:&Value,memory:u64,
    mut charge:impl FnMut(u64)->Result<()>)->Result<()>{
    let family=recognition_term(taxonomy,child)?;
    let edges=edges.as_array().ok_or("E_TYPE: explicit broader relationship replacement")?;
    let mut pending=VecDeque::new();let mut seen=BTreeSet::new();let mut held=0u64;
    let mut reserve=|id:&str|->Result<()>{held=held.checked_add(id.len()as u64+128).filter(|n|*n<=memory).ok_or("E_RESOURCE_EXHAUSTED: broader replacement traversal")?;Ok(())};
    for edge in edges{
        charge(1)?;
        let parent=edge["term"].as_str().ok_or("E_TYPE: actual broader parent")?;
        if parent==child||recognition_term(taxonomy,parent)?!=family||edge["evidence"].as_array().is_none_or(|v|v.is_empty()){
            return Err("E_SCOPE: active distinct same-family broader parent and source evidence".into());
        }
        reserve(parent)?;pending.push_back(parent.to_owned());
    }
    while let Some(current)=pending.pop_front(){
        charge(1)?;
        if current==child{return Err("E_RELATION: broader relationship would create a cycle".into());}
        if !seen.insert(current.clone()){continue;}
        let row=taxonomy["terms"].get(&current).ok_or("E_INTEGRITY: actual broader term")?;
        let Some(retained)=row["evidence"].as_array()else{continue;};
        for edge in row["recognitionBroader"].as_array().into_iter().flatten(){
            charge(1)?;
            let Some(parent)=edge["term"].as_str()else{continue;};
            if recognition_term(taxonomy,parent).ok()!=Some(family){continue;}
            let Some(evidence)=edge["evidence"].as_array().filter(|v|!v.is_empty())else{continue;};
            let mut witnessed=true;
            for witness in evidence{
                let mut found=false;
                for actual in retained{charge(1)?;if actual==witness{found=true;break;}}
                if !found{witnessed=false;break;}
            }
            if witnessed&&!seen.contains(parent){reserve(parent)?;pending.push_back(parent.to_owned());}
        }
    }
    Ok(())
}
/// The exact term entry may optionally declare
/// recognitionBroader: [{term: same-family active canonical ID, evidence:
/// [already retained exact term evidence IDs]}]. This is deliberately not
/// inferred from hierarchical allocation IDs, spelling or numeric ranges.
pub(super) fn expand(taxonomy:&Value,observed:&BTreeMap<String,BTreeSet<String>>,memory:u64,
    mut charge:impl FnMut(u64)->Result<()>)->Result<Terms>{
    let mut expanded=observed.iter().map(|(family,terms)|(family.clone(),terms.iter().map(|id|(id.clone(),true)).collect())).collect::<Terms>();
    if observed.is_empty(){return Ok(expanded);}
    let mut graphs=BTreeMap::<String,Hierarchy>::new();
    let mut held=0u64;
    let mut reserve=|bytes:u64|->Result<()>{
        held=held.checked_add(bytes).filter(|n|*n<=memory).ok_or("E_RESOURCE_EXHAUSTED: K07 generalization workspace")?;
        Ok(())
    };
    let mut visit=|child:&str,row:&Value|->Result<()>{
        charge(1)?;
        let Some(family)=row["family"].as_str().filter(|v|observed.contains_key(*v))else{return Ok(());};
        if recognition_term(taxonomy,child).ok()!=Some(family) {return Ok(());}
        let Some(edges)=row["recognitionBroader"].as_array()else{return Ok(());};
        let Some(retained)=row["evidence"].as_array()else{return Ok(());};
        for edge in edges{
            charge(1)?;
            let Some(parent)=edge["term"].as_str()else{continue;};
            if parent==child||recognition_term(taxonomy,parent).ok()!=Some(family){continue;}
            let Some(evidence)=edge["evidence"].as_array().filter(|v|!v.is_empty())else{continue;};
            let mut witnessed=true;
            for id in evidence{
                charge(1)?;
                if id.as_str().is_none_or(str::is_empty){witnessed=false;break;}
                let mut present=false;
                for root in retained{charge(1)?;if root==id{present=true;break;}}
                if !present{witnessed=false;break;}
            }
            if !witnessed{continue;}
            reserve((child.len()+parent.len()+family.len())as u64*8+1024)?;
            graphs.entry(family.into()).or_default().connect(child,parent);
        }
        Ok(())
    };
    if taxonomy["recognitionBroaderIndex"]["schema"]==INDEX_SCHEMA{
        for family in observed.keys(){
            if let Some(ids)=taxonomy["recognitionBroaderIndex"]["families"][family].as_array(){
                for id in ids.iter().filter_map(Value::as_str){
                    if let Some(row)=taxonomy["terms"].get(id){visit(id,row)?;}
                }
            }
        }
    }else if let Some(terms)=taxonomy["terms"].as_object(){for (id,row) in terms{visit(id,row)?;}}
    else if let Some(terms)=taxonomy["terms"].as_array(){for row in terms{
        if let Some(id)=row["canonicalID"].as_str().or_else(||row["id"].as_str()){visit(id,row)?;}
    }}
    drop(visit);
    for(family,terms)in observed{
        let Some(graph)=graphs.get(family)else{continue;};
        // Contradictory generalization authority cannot poison exact
        // retrieval. Defer that family's expansion until it is reconciled.
        if !graph.acyclic(&mut charge)?{continue;}
        let result=expanded.get_mut(family).unwrap();
        for term in terms{
            for adjacency in [&graph.up,&graph.down]{
                // Independent directed traversals: never walk up and then
                // down into a different sibling branch.
                let mut seen=BTreeSet::<String>::new();let mut queue=VecDeque::from([term.clone()]);
                while let Some(id)=queue.pop_front(){
                    charge(1)?;
                    if let Some(neighbors)=adjacency.get(&id){
                        for neighbor in neighbors{
                            charge(1)?;
                            if !seen.insert(neighbor.clone()){continue;}
                            if !result.contains_key(neighbor){reserve(neighbor.len()as u64*2+128)?;result.insert(neighbor.clone(),false);}
                            queue.push_back(neighbor.clone());
                        }
                    }
                }
            }
        }
    }
    Ok(expanded)
}

/// Exact distinct families dominate any number of broader/narrower matches.
/// A prior reviewed identity preserves its existing independent scheduling
/// priority; compatibility does not elevate a confidence probability.
pub(super) fn rank(counts:BTreeMap<String,(BTreeSet<String>,BTreeSet<String>)>,reviewed:&BTreeSet<String>)->Vec<(bool,usize,usize,String)>{
    let mut ranked=counts.into_iter().map(|(id,(exact,related))|{
        let total=exact.union(&related).count();
        (reviewed.contains(&id),exact.len(),total,id)
    }).collect::<Vec<_>>();
    ranked.sort_by(|a,b|b.0.cmp(&a.0).then_with(||b.1.cmp(&a.1)).then_with(||b.2.cmp(&a.2)).then_with(||a.3.cmp(&b.3)));
    ranked
}

/// Keep independent observed, empirically qualified learned and early
/// retrieval-only support separate. They are scheduling evidence for the
/// same subject, not a posterior or an exclusion policy. Distinct taxonomy
/// families combine once even when several alternative terms support them.
#[derive(Default)]
pub(super) struct TierSupport{
    exact:[BTreeSet<String>;3],
    compatible:[BTreeSet<String>;3],
}
impl TierSupport{
    pub(super) fn record(&mut self,family:&str,tier:usize,exact:bool)->bool{
        if exact{self.exact[tier].insert(family.into())}else{self.compatible[tier].insert(family.into())}
    }
    fn score(&self,reviewed:bool)->[usize;7]{
        let strong_exact=self.exact[0].union(&self.exact[1]).collect::<BTreeSet<_>>();
        let mut strong_total=strong_exact.clone();
        strong_total.extend(self.compatible[0].iter());strong_total.extend(self.compatible[1].iter());
        let direct_total=self.exact[0].union(&self.compatible[0]).count();
        let weak_exact=self.exact[2].iter().filter(|f|!strong_total.contains(f)).count();
        let weak_total=self.exact[2].union(&self.compatible[2]).filter(|f|!strong_total.contains(f)).count();
        [usize::from(reviewed),strong_exact.len(),self.exact[0].len(),strong_total.len(),direct_total,weak_exact,weak_total]
    }
    pub(super) fn evidence(&self,reviewed:bool)->Value{
        let describe=|i:usize|json!({"exactFamilies":self.exact[i],"compatibleFamilies":self.compatible[i]});
        json!({"reviewedIdentityPriority":reviewed,"observed":describe(0),"qualifiedLearned":describe(1),
            "retrievalOnly":describe(2),"distinctStrongExactFamilies":self.score(reviewed)[1],
            "posterior":false,"exclusionAuthority":false,"requiresCharacterGraphComparison":true})
    }
}
pub(super) fn rank_tiered(counts:&BTreeMap<String,TierSupport>,reviewed:&BTreeSet<String>)->Vec<String>{
    let mut ranked=counts.iter().map(|(id,support)|(support.score(reviewed.contains(id)),id)).collect::<Vec<_>>();
    ranked.sort_by(|a,b|b.0.cmp(&a.0).then_with(||a.1.cmp(b.1)));
    ranked.into_iter().map(|(_,id)|id.clone()).collect()
}

#[cfg(test)]mod tests{
    #[test]fn learned_compatibility_adds_distinct_families_without_becoming_an_observation(){
        let mut counts=BTreeMap::<String,TierSupport>::new();
        let mut add=|id:&str,rows:&[(&str,usize,bool)]|{
            let support=counts.entry(id.into()).or_default();
            for (family,tier,exact) in rows{support.record(family,*tier,*exact);}
        };
        add("observed-only",&[("HC",0,true)]);
        add("complement",&[("HC",0,true),("SP",1,true)]);
        add("same-family",&[("HC",0,true),("HC",1,true)]);
        add("weak-noise",&[("HC",2,true),("SP",2,true),("EC",2,true),("OF",2,true)]);
        add("altered-character",&[("SP",1,true),("EC",1,true)]);
        add("reviewed-identity",&[]);
        let reviewed=BTreeSet::from(["reviewed-identity".into()]);
        let ranked=rank_tiered(&counts,&reviewed);
        assert_eq!(&ranked[..3],["reviewed-identity","complement","altered-character"]);
        assert_eq!(counts["same-family"].evidence(false)["distinctStrongExactFamilies"],1);
        assert_eq!(counts["altered-character"].evidence(false)["observed"]["exactFamilies"],json!([]));
        assert_eq!(ranked.last().unwrap(),"weak-noise");
    }

    use super::*;
    use serde_json::json;
    #[test]fn exact_source_relations_support_only_ancestor_or_descendant_and_preserve_exact_priority(){
        let taxonomy=json!({"families":{"HC":{"scope":"subject"},"EX":{"scope":"image"}},"terms":{
            "broad":{"family":"HC"},
            "warm":{"family":"HC","evidence":["owner-a"],"recognitionBroader":[{"term":"broad","evidence":["owner-a"]}]},
            "other":{"family":"HC","evidence":["owner-b"],"recognitionBroader":[{"term":"broad","evidence":["owner-b"]}]},
            "deep":{"family":"HC","evidence":["owner-c"],"recognitionBroader":[{"term":"warm","evidence":["owner-c"]}]},
            "forged":{"family":"HC","evidence":["different"],"recognitionBroader":[{"term":"warm","evidence":["not-retained"]}]},
            "retired":{"family":"HC","lifecycle":"retired","evidence":["x"],"recognitionBroader":[{"term":"warm","evidence":["x"]}]},
            "wrong":{"family":"EX","evidence":["x"],"recognitionBroader":[{"term":"warm","evidence":["x"]}]}
        }});
        let terms=BTreeMap::from([("HC".to_owned(),BTreeSet::from(["warm".to_owned()]))]);
        let actual=expand(&taxonomy,&terms,1<<20,|_|Ok(())).unwrap();
        assert_eq!(actual["HC"],BTreeMap::from([("warm".into(),true),("broad".into(),false),("deep".into(),false)]));
        let generic=BTreeMap::from([("HC".to_owned(),BTreeSet::from(["broad".to_owned()]))]);
        assert_eq!(expand(&taxonomy,&generic,1<<20,|_|Ok(())).unwrap()["HC"].len(),4);
        let mut conflicting=taxonomy.clone();conflicting["terms"]["broad"]["evidence"]=json!(["cycle"]);
        conflicting["terms"]["broad"]["recognitionBroader"]=json!([{"term":"deep","evidence":["cycle"]}]);
        assert_eq!(expand(&conflicting,&terms,1<<20,|_|Ok(())).unwrap()["HC"],BTreeMap::from([("warm".into(),true)]));
    }
    #[test]fn owner_refinement_changes_current_compatible_postings_without_sibling_or_cycle_claims(){
        let mut taxonomy=json!({"families":{"HC":{"scope":"subject"},"EX":{"scope":"image"}},"terms":{
            "warm":{"family":"HC"},"cool":{"family":"HC"},"red":{"family":"HC","evidence":["old"],
                "recognitionBroader":[{"term":"warm","evidence":["old"]}]},
            "scarlet":{"family":"HC","evidence":["old"],"recognitionBroader":[{"term":"red","evidence":["old"]}]},
            "unrelated":{"family":"HC","evidence":["old"],"recognitionBroader":[{"term":"cool","evidence":["old"]}]},
            "image":{"family":"EX"}
        }});
        let observed=BTreeMap::from([("HC".to_owned(),BTreeSet::from(["red".to_owned()]))]);
        assert_eq!(expand(&taxonomy,&observed,1<<20,|_|Ok(())).unwrap()["HC"],
            BTreeMap::from([("red".into(),true),("warm".into(),false),("scarlet".into(),false)]));
        let change=json!([{"term":"cool","evidence":["owner-correction"]}]);
        assert!(validate_replacement(&taxonomy,"red",&change,1<<20,|_|Ok(())).is_ok());
        assert!(validate_replacement(&taxonomy,"red",&json!([{"term":"scarlet","evidence":["owner-correction"]}]),1<<20,|_|Ok(())).is_err());
        assert!(validate_replacement(&taxonomy,"red",&json!([{"term":"image","evidence":["owner-correction"]}]),1<<20,|_|Ok(())).is_err());
        taxonomy["terms"]["red"]["recognitionBroader"]=change;taxonomy["terms"]["red"]["evidence"]=json!(["old","owner-correction"]);
        update_index(&mut taxonomy,"red","HC",|_|Ok(())).unwrap();
        assert_eq!(expand(&taxonomy,&observed,1<<20,|_|Ok(())).unwrap()["HC"],
            BTreeMap::from([("red".into(),true),("cool".into(),false),("scarlet".into(),false)]));
        assert!(validate_replacement(&taxonomy,"red",&json!([]),1<<20,|_|Ok(())).is_ok());
        taxonomy["terms"]["red"]["recognitionBroader"]=json!([]);
        update_index(&mut taxonomy,"red","HC",|_|Ok(())).unwrap();
        assert_eq!(expand(&taxonomy,&observed,1<<20,|_|Ok(())).unwrap()["HC"],
            BTreeMap::from([("red".into(),true),("scarlet".into(),false)]));
    }
    #[test]fn weak_family_support_never_outranks_exact_or_double_counts_family(){
        let set=|rows:&[&str]|rows.iter().map(|s|s.to_string()).collect::<BTreeSet<_>>();
        let counts=BTreeMap::from([
            ("exact".into(),(set(&["HC"]),set(&["HC","EC"]))),
            ("compatible".into(),(set(&[]),set(&["HC","EC","SP"]))),
            ("duplicate".into(),(set(&["HC"]),set(&["HC"]))),
            ("reviewed".into(),(set(&[]),set(&[]))),
        ]);
        let actual=rank(counts,&set(&["reviewed"]));
        assert_eq!(actual.iter().map(|r|r.3.as_str()).collect::<Vec<_>>(),["reviewed","exact","duplicate","compatible"]);
        assert_eq!(actual[1].2,2);
        assert_eq!(actual[2].2,1);
    }

    #[test]fn sparse_index_reuses_actual_term_rows_and_updates_without_rewalking_population(){
        let mut taxonomy=json!({"families":{"HC":{"scope":"subject"}},"terms":{
            "broad":{"family":"HC"},
            "child":{"family":"HC","evidence":["owner-a"],"recognitionBroader":[{"term":"broad","evidence":["owner-a"]}]}
        }});
        for i in 0..400{taxonomy["terms"][format!("unrelated-{i}")]=json!({"family":"HC"});}
        let mut work=0;
        update_index(&mut taxonomy,"child","HC",|n|{work+=n;Ok(())}).unwrap();
        assert!(work>400);
        let terms=BTreeMap::from([("HC".to_owned(),BTreeSet::from(["broad".to_owned()]))]);
        work=0;
        assert_eq!(expand(&taxonomy,&terms,1<<20,|n|{work+=n;Ok(())}).unwrap()["HC"].len(),2);
        assert!(work<30);
        taxonomy["terms"]["child"]["lifecycle"]=json!("retired");
        work=0;
        update_index(&mut taxonomy,"child","HC",|n|{work+=n;Ok(())}).unwrap();
        assert!(work<10);
        assert_eq!(expand(&taxonomy,&terms,1<<20,|_|Ok(())).unwrap()["HC"].len(),1);
    }

}
